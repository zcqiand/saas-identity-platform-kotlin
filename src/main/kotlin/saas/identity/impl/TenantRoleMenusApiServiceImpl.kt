package saas.identity.impl

import io.ktor.server.routing.RoutingCall
import java.time.OffsetDateTime
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import saas.identity.entity.SysMenuTable
import saas.identity.entity.SysRoleMenuTable
import saas.identity.entity.SysRoleTable
import saas.identity.shared.api.TenantRoleMenusApiDelegate
import saas.identity.shared.models.RoleMenuGrant
import saas.identity.shared.models.SetSysRoleMenusRequest

/**
 * M00.F04 角色菜单授权 3 op（nextjs roles/[roleId]/menus route 全镜像，域切片批 Task 1 REQ-2026-046）。语义锚点：GET/PUT
 * 前置角色存在性 404；PUT 整批替换=单事务差量写 （未知 menuId 前置 400，不触达写路径——2026-12-08 人裁② nextjs MENU_NOT_FOUND 同语义）；
 * DELETE 无条件清空（重复清空不 5xx）。 tenant 归属守卫：每 op requireBearer 后 requirePathTenant（nextjs
 * verifyPathTenant 镜像，fix round 1 人裁）。
 */
class TenantRoleMenusApiServiceImpl(private val db: R2dbcDatabase, private val jwt: JwtIssuer) :
    TenantRoleMenusApiDelegate {

  override suspend fun tenantRoleMenusListSysRoleMenus(
      tenantId: String,
      roleId: String,
      clientId: String?,
      call: RoutingCall,
  ): RoleMenuGrant {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val rid = requireRoleRow(tenantId, roleId)
    return suspendTransaction(db) { loadGrant(rid) }
  }

  override suspend fun tenantRoleMenusSetSysRoleMenus(
      tenantId: String,
      roleId: String,
      setSysRoleMenusRequest: SetSysRoleMenusRequest,
      clientId: String?,
      call: RoutingCall,
  ): RoleMenuGrant {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val rid = requireRoleRow(tenantId, roleId)
    val wanted =
        setSysRoleMenusRequest.menuIds.map { raw ->
          uuidOrNull(raw) ?: throw BadRequestError("invalid menuId: $raw")
        }
    return suspendTransaction(db) {
      // 未知 menuId 显式 400（缺失项原样回报，校验前置，不触达写路径）
      if (wanted.isNotEmpty()) {
        val existing =
            SysMenuTable.selectAll()
                .where { SysMenuTable.id inList wanted }
                .toList()
                .map { it[SysMenuTable.id] }
                .toSet()
        val missing = wanted.filter { it !in existing }
        if (missing.isNotEmpty()) {
          throw BadRequestError("unknown menuIds: ${missing.joinToString(", ")}")
        }
      }
      // 整批替换=单事务差量写（delete 差量 + insert 仅缺行，幂等可并发——nextjs 2026-09-12 修复同款）
      val distinct = wanted.distinct()
      if (distinct.isEmpty()) {
        SysRoleMenuTable.deleteWhere { SysRoleMenuTable.roleId eq rid }
      } else {
        SysRoleMenuTable.deleteWhere {
          (SysRoleMenuTable.roleId eq rid) and (SysRoleMenuTable.menuId notInList distinct)
        }
        val current =
            SysRoleMenuTable.selectAll()
                .where { SysRoleMenuTable.roleId eq rid }
                .toList()
                .map { it[SysRoleMenuTable.menuId] }
                .toSet()
        distinct
            .filter { it !in current }
            .forEach { fresh ->
              SysRoleMenuTable.insert {
                it[SysRoleMenuTable.roleId] = rid
                it[SysRoleMenuTable.menuId] = fresh
              }
            }
      }
      RoleMenuGrant(
          roleId = rid,
          tenantId = requireTenantId(tenantId),
          menuIds = setSysRoleMenusRequest.menuIds,
          updatedAt = iso(OffsetDateTime.now()),
      )
    }
  }

  override suspend fun tenantRoleMenusClearSysRoleMenus(
      tenantId: String,
      roleId: String,
      clientId: String?,
      call: RoutingCall,
  ) {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val rid = uuidOrNull(roleId) ?: return
    suspendTransaction(db) { SysRoleMenuTable.deleteWhere { SysRoleMenuTable.roleId eq rid } }
  }

  // —— 私有件 ——

  /** 角色行存在性守卫（tenantId × roleId 收口，不存在 404），返回 roleId Uuid。 */
  private suspend fun requireRoleRow(tenantId: String, roleId: String): Uuid {
    val tid = requireTenantId(tenantId)
    val rid = uuidOrNull(roleId) ?: throw NotFoundError(ROLE_NOT_FOUND)
    return suspendTransaction(db) {
          SysRoleTable.selectAll()
              .where { (SysRoleTable.tenantId eq tid) and (SysRoleTable.id eq rid) }
              .singleOrNull()
        }
        ?.let { rid } ?: throw NotFoundError(ROLE_NOT_FOUND)
  }

  private suspend fun loadGrant(rid: Uuid): RoleMenuGrant {
    val menuIds =
        SysRoleMenuTable.selectAll()
            .where { SysRoleMenuTable.roleId eq rid }
            .orderBy(SysRoleMenuTable.menuId to SortOrder.ASC)
            .toList()
            .map { it[SysRoleMenuTable.menuId].toString() }
    val roleRow =
        SysRoleTable.selectAll().where { SysRoleTable.id eq rid }.singleOrNull()
            ?: throw NotFoundError(ROLE_NOT_FOUND)
    return RoleMenuGrant(
        roleId = rid,
        tenantId = roleRow[SysRoleTable.tenantId],
        menuIds = menuIds,
        updatedAt = iso(OffsetDateTime.now()),
    )
  }

  private fun requireTenantId(tenantId: String): Uuid =
      uuidOrNull(tenantId) ?: throw NotFoundError(ROLE_NOT_FOUND)
}

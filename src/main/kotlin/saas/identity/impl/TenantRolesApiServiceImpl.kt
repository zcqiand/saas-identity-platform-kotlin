package saas.identity.impl

import io.ktor.server.routing.RoutingCall
import java.time.OffsetDateTime
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.r2dbc.update
import saas.identity.entity.SysRoleMenuTable
import saas.identity.entity.SysRoleTable
import saas.identity.entity.TenantMemberRoleTable
import saas.identity.shared.api.TenantRolesApiDelegate
import saas.identity.shared.models.CreateSysRoleRequest
import saas.identity.shared.models.SysRole
import saas.identity.shared.models.TenantRolesListSysRoles200Response
import saas.identity.shared.models.UpdateSysRoleRequest

/**
 * M00.F03 租户角色 5 op（nextjs tenants/roles route 全镜像，域切片批 Task 1 REQ-2026-046）。 语义锚点：分页 0 基 default
 * page=0/pageSize=20（显式值回显，pageSize clamp [1,100]）、 读路径按 tenantId 收口（clientId 过滤照 nextjs 不启用）、创建
 * status=1/isPreset=false、 删除连带清成员角色绑定与角色菜单授权（shared I05 语义）、重复删 404。 tenant 归属守卫：每 op
 * requireBearer 后 requirePathTenant（nextjs verifyPathTenant 镜像，fix round 1 人裁）。
 */
class TenantRolesApiServiceImpl(private val db: R2dbcDatabase, private val jwt: JwtIssuer) :
    TenantRolesApiDelegate {

  override suspend fun tenantRolesListSysRoles(
      tenantId: String,
      clientId: String?,
      page: Int?,
      pageSize: Int?,
      call: RoutingCall,
  ): TenantRolesListSysRoles200Response {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(ROLE_NOT_FOUND)
    val p = (page ?: DEFAULT_PAGE).coerceAtLeast(0)
    val ps = (pageSize ?: DEFAULT_PAGE_SIZE).coerceIn(MIN_PAGE_SIZE, MAX_PAGE_SIZE)
    return suspendTransaction(db) {
      val filter = SysRoleTable.tenantId eq tid
      val total = SysRoleTable.selectAll().where { filter }.count()
      val rows =
          SysRoleTable.selectAll()
              .where { filter }
              .orderBy(SysRoleTable.createdAt to SortOrder.ASC, SysRoleTable.id to SortOrder.ASC)
              .limit(ps)
              .offset(p.toLong() * ps)
              .toList()
      TenantRolesListSysRoles200Response(
          items = rows.map { toRole(it) },
          page = p,
          pageSize = ps,
          total = total,
      )
    }
  }

  override suspend fun tenantRolesGetSysRole(
      tenantId: String,
      roleId: String,
      call: RoutingCall,
  ): SysRole {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    return suspendTransaction(db) {
          findRoleRow(tenantId, roleId) ?: throw NotFoundError(ROLE_NOT_FOUND)
        }
        .let { toRole(it) }
  }

  override suspend fun tenantRolesCreateSysRole(
      tenantId: String,
      createSysRoleRequest: CreateSysRoleRequest,
      call: RoutingCall,
  ): SysRole {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(ROLE_NOT_FOUND)
    val now = OffsetDateTime.now()
    val newId = Uuid.random()
    return suspendTransaction(db) {
      SysRoleTable.insert {
        it[SysRoleTable.id] = newId
        it[SysRoleTable.tenantId] = tid
        it[clientId] = createSysRoleRequest.clientId
        it[roleCode] = createSysRoleRequest.roleCode
        it[roleName] = createSysRoleRequest.roleName
        it[description] = createSysRoleRequest.description
        // nextjs oracle：isPreset 缺省 false、status 固定 1
        it[isPreset] = createSysRoleRequest.isPreset ?: false
        it[status] = CREATED_STATUS
        it[createdAt] = now
        it[updatedAt] = now
      }
      val row =
          SysRoleTable.selectAll().where { SysRoleTable.id eq newId }.singleOrNull()
              ?: throw NotFoundError(ROLE_NOT_FOUND)
      toRole(row)
    }
  }

  override suspend fun tenantRolesUpdateSysRole(
      tenantId: String,
      roleId: String,
      updateSysRoleRequest: UpdateSysRoleRequest,
      call: RoutingCall,
  ): SysRole {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(ROLE_NOT_FOUND)
    val rid = uuidOrNull(roleId) ?: throw NotFoundError(ROLE_NOT_FOUND)
    return suspendTransaction(db) {
      val filter = (SysRoleTable.tenantId eq tid) and (SysRoleTable.id eq rid)
      SysRoleTable.selectAll().where { filter }.singleOrNull()
          ?: throw NotFoundError(ROLE_NOT_FOUND)
      SysRoleTable.update({ filter }) { st ->
        updateSysRoleRequest.roleName?.let { st[roleName] = it }
        updateSysRoleRequest.description?.let { st[description] = it }
        updateSysRoleRequest.status?.let { st[status] = it.toShort() }
        st[updatedAt] = OffsetDateTime.now()
      }
      val row =
          SysRoleTable.selectAll().where { filter }.singleOrNull()
              ?: throw NotFoundError(ROLE_NOT_FOUND)
      toRole(row)
    }
  }

  override suspend fun tenantRolesDeleteSysRole(
      tenantId: String,
      roleId: String,
      call: RoutingCall,
  ) {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(ROLE_NOT_FOUND)
    val rid = uuidOrNull(roleId) ?: throw NotFoundError(ROLE_NOT_FOUND)
    suspendTransaction(db) {
      val filter = (SysRoleTable.tenantId eq tid) and (SysRoleTable.id eq rid)
      SysRoleTable.selectAll().where { filter }.singleOrNull()
          ?: throw NotFoundError(ROLE_NOT_FOUND)
      // shared I05 语义：移除角色并清理成员角色绑定与菜单授权
      SysRoleMenuTable.deleteWhere { SysRoleMenuTable.roleId eq rid }
      TenantMemberRoleTable.deleteWhere { TenantMemberRoleTable.roleId eq rid }
      SysRoleTable.deleteWhere { SysRoleTable.id eq rid }
    }
  }

  // —— 私有件 ——

  private suspend fun findRoleRow(tenantId: String, roleId: String) =
      uuidOrNull(tenantId)?.let { tid ->
        uuidOrNull(roleId)?.let { rid ->
          suspendTransaction(db) {
            SysRoleTable.selectAll()
                .where { (SysRoleTable.tenantId eq tid) and (SysRoleTable.id eq rid) }
                .singleOrNull()
          }
        }
      }

  private fun toRole(row: org.jetbrains.exposed.v1.core.ResultRow): SysRole =
      SysRole(
          id = row[SysRoleTable.id],
          tenantId = row[SysRoleTable.tenantId],
          clientId = row[SysRoleTable.clientId],
          roleCode = row[SysRoleTable.roleCode],
          roleName = row[SysRoleTable.roleName],
          isPreset = row[SysRoleTable.isPreset],
          status = row[SysRoleTable.status].toInt(),
          createdAt = iso(row[SysRoleTable.createdAt]),
          updatedAt = iso(row[SysRoleTable.updatedAt]),
          description = row[SysRoleTable.description],
      )

  companion object {
    const val DEFAULT_PAGE = 0
    const val DEFAULT_PAGE_SIZE = 20
    const val MIN_PAGE_SIZE = 1
    const val MAX_PAGE_SIZE = 100
    const val CREATED_STATUS: Short = 1
  }
}

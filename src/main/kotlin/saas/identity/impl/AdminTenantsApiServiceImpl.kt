package saas.identity.impl

import io.ktor.server.routing.RoutingCall
import java.time.OffsetDateTime
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.r2dbc.update
import saas.identity.entity.SysRoleTable
import saas.identity.entity.TenantApplicationTable
import saas.identity.entity.TenantMemberRoleTable
import saas.identity.entity.TenantMemberTable
import saas.identity.entity.TenantTable
import saas.identity.shared.api.AdminTenantsApiDelegate
import saas.identity.shared.models.AdminTenantsListTenants200Response
import saas.identity.shared.models.CreateTenantRequest
import saas.identity.shared.models.Tenant
import saas.identity.shared.models.TenantStatus
import saas.identity.shared.models.UpdateTenantRequest

/**
 * M00.F01 admin tenants 5 op（list + create/get/update/delete，nextjs admin-tenants oracle 语义镜像， 域切片批
 * Task 6 REQ-2026-046）。 语义锚点：平台域守卫（每 op 首行 requireBearer 即可——nextjs verifyPathTenant(null) 镜像，JWT
 * 在场即放行，不比对 tenant_id；T3 AdminClients 平台面同款）； 分页 0 基缺省 page=0/pageSize=20 显值回显（fastapi tenants_impl
 * 缺省镜像）；status **两态真值映射** （2026-12-05 人裁 ADR-0057 两态收敛正典 = nextjs lib/status.ts
 * tenantStatusFromSmallint：1=active 其余=suspended；本 impl 初版读路径恒 active quirk 已拆除——CT I63
 * 种子锚绝对断言钉死停用租户读侧 必须 suspended，恒 active = 四方同病共泳假绿位，saas-go I63 同族）；create tenantKey 平台唯一
 * （uk_tenant_key，dup 409 PG 23505 oracle 镜像）、新行 status=active；patch 只动显式字段（全 null 短路回读现行行不触 DB 不刷
 * updatedAt——oracle「patch 只有 updatedAt」分支镜像）+ updatedAt 必刷； delete 幂等（重复 404）+
 * 级联清成员/角色绑定/角色/应用订阅（shared FK ON DELETE CASCADE 拓扑镜像， Exposed 无 FK 声明故手工清）。 单事务纪律：每 op 一个
 * suspendTransaction；typed errors thrown 永不 直接 respond（StatusPages 映射，Application.kt）。
 */
class AdminTenantsApiServiceImpl(private val db: R2dbcDatabase, private val jwt: JwtIssuer) :
    AdminTenantsApiDelegate {

  override suspend fun adminTenantsListTenants(
      page: Int?,
      pageSize: Int?,
      call: RoutingCall,
  ): AdminTenantsListTenants200Response {
    // 平台域 dev 简化：只要求有效 Bearer，不挂 TenantGuard（springboot 参照）
    requireBearer(call, jwt)
    val p = page ?: DEFAULT_PAGE
    val ps = pageSize ?: DEFAULT_PAGE_SIZE
    return suspendTransaction(db) {
      val total = TenantTable.selectAll().count()
      val rows =
          TenantTable.selectAll().limit(ps).offset(p.toLong() * ps).toList().map { row ->
            toModel(row)
          }
      AdminTenantsListTenants200Response(
          items = rows,
          page = p,
          pageSize = ps,
          total = total,
      )
    }
  }

  override suspend fun adminTenantsCreateTenant(
      createTenantRequest: CreateTenantRequest,
      call: RoutingCall,
  ): Tenant {
    requireBearer(call, jwt)
    val req = createTenantRequest
    val now = OffsetDateTime.now()
    return suspendTransaction(db) {
      // tenantKey 平台唯一（uk_tenant_key；oracle 23505 → 409 镜像，预检而非撞约束，Exposed 无唯一索引声明）
      val dup =
          TenantTable.selectAll().where { TenantTable.tenantKey eq req.tenantKey }.firstOrNull()
      if (dup != null) throw ConflictError("Tenant key already exists")
      val newId = Uuid.random()
      TenantTable.insert {
        it[TenantTable.id] = newId
        it[TenantTable.tenantKey] = req.tenantKey
        it[TenantTable.name] = req.name
        it[TenantTable.status] = tenantStatusToDb(TenantStatus.active)
        it[createdAt] = now
        it[updatedAt] = now
      }
      val row =
          TenantTable.selectAll().where { TenantTable.id eq newId }.singleOrNull()
              ?: throw NotFoundError(TENANT_NOT_FOUND)
      toModel(row)
    }
  }

  override suspend fun adminTenantsGetTenant(id: String, call: RoutingCall): Tenant {
    requireBearer(call, jwt)
    return suspendTransaction(db) {
      val (_, row) = resolveTenantRow(id)
      toModel(row)
    }
  }

  override suspend fun adminTenantsUpdateTenant(
      id: String,
      updateTenantRequest: UpdateTenantRequest,
      call: RoutingCall,
  ): Tenant {
    requireBearer(call, jwt)
    val req = updateTenantRequest
    return suspendTransaction(db) {
      val (tid, row) = resolveTenantRow(id)
      // 全 null 短路：回读现行行不触 DB、不刷 updatedAt（oracle「patch 只有 updatedAt」分支镜像）
      if (req.name == null && req.status == null) return@suspendTransaction toModel(row)
      TenantTable.update({ TenantTable.id eq tid }) { st ->
        req.name?.let { st[TenantTable.name] = it }
        req.status?.let { st[TenantTable.status] = tenantStatusToDb(it) }
        st[updatedAt] = OffsetDateTime.now()
      }
      val updated = TenantTable.selectAll().where { TenantTable.id eq tid }.singleOrNull()
      toModel(updated ?: row)
    }
  }

  override suspend fun adminTenantsDeleteTenant(id: String, call: RoutingCall) {
    requireBearer(call, jwt)
    suspendTransaction(db) {
      val (tid, _) = resolveTenantRow(id)
      // 级联清依赖（shared FK ON DELETE CASCADE 拓扑镜像：tenant_member / sys_role /
      // tenant_application 直挂 tenant，tenant_member_role 经 member 间接挂）：
      // 先清间接层再删本体，重复删 404 幂等
      val memberIds =
          TenantMemberTable.selectAll()
              .where { TenantMemberTable.tenantId eq tid }
              .toList()
              .map { it[TenantMemberTable.id] }
      if (memberIds.isNotEmpty()) {
        TenantMemberRoleTable.deleteWhere { TenantMemberRoleTable.memberId inList memberIds }
      }
      TenantMemberTable.deleteWhere { TenantMemberTable.tenantId eq tid }
      SysRoleTable.deleteWhere { SysRoleTable.tenantId eq tid }
      TenantApplicationTable.deleteWhere { TenantApplicationTable.tenantId eq tid }
      TenantTable.deleteWhere { TenantTable.id eq tid }
    }
  }

  /** id 寻址（契约 path {id} = tenant.id UUID 列）；坏 UUID / 寻不到 → 404（oracle "Tenant not found"）。 */
  private suspend fun resolveTenantRow(id: String): Pair<Uuid, ResultRow> {
    val tid = uuidOrNull(id) ?: throw NotFoundError(TENANT_NOT_FOUND)
    val row =
        TenantTable.selectAll().where { TenantTable.id eq tid }.firstOrNull()
            ?: throw NotFoundError(TENANT_NOT_FOUND)
    return tid to row
  }

  /** 行 → 契约模型：status 两态真值回填库值（ADR-0057 正典，禁恒 active 漂移）。 */
  private fun toModel(row: ResultRow): Tenant =
      Tenant(
          id = row[TenantTable.id],
          tenantKey = row[TenantTable.tenantKey],
          name = row[TenantTable.name],
          status = tenantStatusFromDb(row[TenantTable.status]),
          createdAt = iso(row[TenantTable.createdAt]),
          updatedAt = iso(row[TenantTable.updatedAt]),
      )

  companion object {

    // fastapi tenants_impl 缺省 page=0/pageSize=20（lab 消费形态显式传参不受影响）
    const val DEFAULT_PAGE = 0
    const val DEFAULT_PAGE_SIZE = 20
  }
}

/** admin tenants 404 语义共享文案（admin-tenants impl 单源；nextjs oracle "Tenant not found" 同源）。 */
internal const val TENANT_NOT_FOUND = "Tenant not found"

/**
 * tenant.status smallint 两态读映射：1=active，其余（0/停用）=suspended。 与 nextjs lib/status.ts
 * tenantStatusFromSmallint 同源（2026-12-05 人裁两态收敛批，suite ADR-0057）；历史值读侧一律 suspended （严格两态，非 1 即停用）。
 */
internal fun tenantStatusFromDb(value: Short): TenantStatus =
    if (value == 1.toShort()) TenantStatus.active else TenantStatus.suspended

/** tenantStatusFromDb 逆映射（写侧：active→1 / suspended→0，同正本防漂移）。 */
internal fun tenantStatusToDb(status: TenantStatus): Short =
    if (status == TenantStatus.active) 1.toShort() else 0.toShort()

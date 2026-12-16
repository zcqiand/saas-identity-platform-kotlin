package saas.identity.impl

import io.ktor.server.routing.RoutingCall
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.r2dbc.update
import saas.identity.entity.OauthClientTable
import saas.identity.entity.TenantApplicationTable
import saas.identity.shared.api.TenantApplicationsApiDelegate
import saas.identity.shared.models.SubscribeTenantApplicationRequest
import saas.identity.shared.models.TenantApplication
import saas.identity.shared.models.TenantApplicationsListTenantApplications200Response
import saas.identity.shared.models.UpdateTenantApplicationRequest

/**
 * M00.F05 租户应用订阅 4 op（fastapi tenant_applications_impl 镜像 = nextjs oracle 语义， saas-django 切片 T7
 * 正典旁证，域切片批 Task 5 REQ-2026-046）。 语义锚点：分页 0 基缺省 page=0/pageSize=20（显值回显，pageSize clamp [1,100]）、排序
 * created_at asc + id asc（django 正典家族定序）；subscribe 缺 status=1 + expireTime ISO 落库（非 ISO → 400）、FK
 * 目标先行校验 （未知 clientId → 404 "Unknown clientId"，禁盲插撞 DB FK 500）、dup 预检 400（CT I75 钉死非 nextjs
 * 档位，nextjs oracle 409 分叉不镜像；message 禁 DB 诊断上 wire）、缺 clientId 400（生成区 validate 无约束，oracle zod min1
 * 镜像）；update 寻址 (tenant_id, client_id) 字符串列（非 UUID id）、status 契约 int32 数字透传（nextjs normalizeStatus
 * 字符串别名族不进本栈——生成区模型 status 必填 Int，串形态反序列化即 400）、expireTime partial-update（null 不改——生成区模型 nullable
 * 无法区分「缺席」与「显式 null」，CT 不测显式清空，partial-update 为准）、miss → 404 "Subscription not found"；delete 幂等（首删
 * 200/204、重复 404，oracle 语义；rails ifPresent 静默 204 档位不镜像）。tenant 归属守卫：每 op requireBearer 后
 * requirePathTenant（T1 fix round 1 人裁统一模式）。行模型 expireTime null → 键省略（encodeDefaults=false 吃默认 null，
 * oracle `?? undefined` 同形状）。单事务纪律：每 op 一个 suspendTransaction。
 */
class TenantApplicationsApiServiceImpl(private val db: R2dbcDatabase, private val jwt: JwtIssuer) :
    TenantApplicationsApiDelegate {

  override suspend fun tenantApplicationsListTenantApplications(
      tenantId: String,
      page: Int?,
      pageSize: Int?,
      call: RoutingCall,
  ): TenantApplicationsListTenantApplications200Response {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(SUBSCRIPTION_NOT_FOUND)
    val p = (page ?: DEFAULT_PAGE).coerceAtLeast(0)
    val ps = (pageSize ?: DEFAULT_PAGE_SIZE).coerceIn(MIN_PAGE_SIZE, MAX_PAGE_SIZE)
    return suspendTransaction(db) {
      val total = TenantApplicationTable.selectAll().where { tenantScope(tid) }.count()
      val rows =
          TenantApplicationTable.selectAll()
              .where { tenantScope(tid) }
              // created_at asc + id asc（django 切片 T7 正典家族定序；nextjs 原样无序——
              // CT 不测序，取确定性档位）
              .orderBy(
                  TenantApplicationTable.createdAt to SortOrder.ASC,
                  TenantApplicationTable.id to SortOrder.ASC,
              )
              .limit(ps)
              .offset(p.toLong() * ps)
              .toList()
      TenantApplicationsListTenantApplications200Response(
          items = rows.map { toModel(it) },
          page = p,
          pageSize = ps,
          total = total,
      )
    }
  }

  override suspend fun tenantApplicationsSubscribeTenantApplication(
      tenantId: String,
      subscribeTenantApplicationRequest: SubscribeTenantApplicationRequest,
      call: RoutingCall,
  ): TenantApplication {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(SUBSCRIPTION_NOT_FOUND)
    // clientId min1：生成区 validate 无约束（tsp 无 minLength 生成进 openapi），oracle zod
    // min1 / django 显式检查镜像——空串绕过 FK 检查语义不对，这里实拦
    if (subscribeTenantApplicationRequest.clientId.isEmpty()) {
      throw BadRequestError("clientId is required")
    }
    val expire = parseExpireTime(subscribeTenantApplicationRequest.expireTime)
    return suspendTransaction(db) {
      // FK 目标先行校验（oracle + rails 同款：未知 clientId → 404，非盲插撞 DB FK 500）
      val client =
          OauthClientTable.selectAll()
              .where { OauthClientTable.clientId eq subscribeTenantApplicationRequest.clientId }
              .firstOrNull()
      if (client == null) throw NotFoundError(UNKNOWN_CLIENT_ID)
      // dup 预检 → 400 干净 message（CT I75 钉死非 nextjs 档位；nextjs 409 分叉不镜像）
      if (locate(tid, subscribeTenantApplicationRequest.clientId) != null) {
        throw BadRequestError("subscription already exists")
      }
      val newId = Uuid.random()
      TenantApplicationTable.insert {
        it[TenantApplicationTable.id] = newId
        it[TenantApplicationTable.tenantId] = tid
        it[clientId] = subscribeTenantApplicationRequest.clientId
        it[status] = SUBSCRIBED_STATUS
        it[expireTime] = expire
        it[createdAt] = OffsetDateTime.now()
      }
      val row =
          TenantApplicationTable.selectAll()
              .where { TenantApplicationTable.id eq newId }
              .firstOrNull() ?: throw NotFoundError(SUBSCRIPTION_NOT_FOUND)
      toModel(row)
    }
  }

  override suspend fun tenantApplicationsUpdateTenantApplication(
      tenantId: String,
      clientId: String,
      updateTenantApplicationRequest: UpdateTenantApplicationRequest,
      call: RoutingCall,
  ): TenantApplication {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(SUBSCRIPTION_NOT_FOUND)
    // partial-update：expireTime null 不改旧值（生成区模型 nullable 无法区分「缺席」与
    // 「显式 null」，oracle 显式 null 清空分叉不可达——见类注）
    val expire = parseExpireTime(updateTenantApplicationRequest.expireTime)
    return suspendTransaction(db) {
      val row = locate(tid, clientId) ?: throw NotFoundError(SUBSCRIPTION_NOT_FOUND)
      val rid = row[TenantApplicationTable.id]
      TenantApplicationTable.update({ TenantApplicationTable.id eq rid }) { st ->
        // status 契约 int32 数字透传（smallint 落列；字符串别名族不进本栈——生成区必填 Int）
        st[TenantApplicationTable.status] = updateTenantApplicationRequest.status.toShort()
        expire?.let { st[TenantApplicationTable.expireTime] = it }
      }
      val after =
          TenantApplicationTable.selectAll()
              .where { TenantApplicationTable.id eq rid }
              .firstOrNull() ?: throw NotFoundError(SUBSCRIPTION_NOT_FOUND)
      toModel(after)
    }
  }

  override suspend fun tenantApplicationsRemoveTenantApplication(
      tenantId: String,
      clientId: String,
      call: RoutingCall,
  ) {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(SUBSCRIPTION_NOT_FOUND)
    suspendTransaction(db) {
      val row = locate(tid, clientId) ?: throw NotFoundError(SUBSCRIPTION_NOT_FOUND)
      TenantApplicationTable.deleteWhere {
        TenantApplicationTable.id eq row[TenantApplicationTable.id]
      }
    }
  }

  // —— 私有件（suspend 但不开新事务：调用方必须已处于 suspendTransaction 内，禁嵌套事务）——

  /** SSOT 寻址契约：path {clientId} = tenant_application.client_id 字符串列（非 UUID id）。 */
  private suspend fun locate(tid: Uuid, clientId: String): ResultRow? =
      TenantApplicationTable.selectAll()
          .where { tenantScope(tid) and (TenantApplicationTable.clientId eq clientId) }
          .firstOrNull()

  /** 行 → 契约模型：status smallint 数字透传（禁字符串化）；expireTime null → 键省略。 */
  private fun toModel(row: ResultRow): TenantApplication =
      TenantApplication(
          id = row[TenantApplicationTable.id],
          tenantId = row[TenantApplicationTable.tenantId],
          clientId = row[TenantApplicationTable.clientId],
          status = row[TenantApplicationTable.status].toInt(),
          createdAt = iso(row[TenantApplicationTable.createdAt]),
          expireTime = row[TenantApplicationTable.expireTime]?.let { iso(it) },
      )

  private fun tenantScope(tid: Uuid) = TenantApplicationTable.tenantId eq tid

  companion object {
    const val DEFAULT_PAGE = 0
    const val DEFAULT_PAGE_SIZE = 20
    const val MIN_PAGE_SIZE = 1
    const val MAX_PAGE_SIZE = 100
    // 新订阅立即可用（oracle status=1 active 同语义）
    const val SUBSCRIBED_STATUS: Short = 1
  }
}

/** 订阅面 404 语义共享文案（update/delete 404 单源；nextjs oracle "Subscription not found" 同源）。 */
internal const val SUBSCRIPTION_NOT_FOUND = "Subscription not found"

/** subscribe FK 目标缺席 404 文案（oracle "Unknown clientId" 同源）。 */
internal const val UNKNOWN_CLIENT_ID = "Unknown clientId"

/**
 * django _parse_expire_time 镜像：ISO 字符串 → OffsetDateTime；空/null → null（落库 NULL）； 非 ISO →
 * 400（"expireTime must be ISO datetime"）。naive 无时区 → 视作 UTC（django replace(tzinfo=UTC) 同语义）。
 */
internal fun parseExpireTime(value: String?): OffsetDateTime? {
  if (value.isNullOrEmpty()) return null
  return runCatching { OffsetDateTime.parse(value) }
      .getOrElse {
        // naive 无时区串 → 视作 UTC（django replace(tzinfo=UTC) 同语义）
        runCatching { LocalDateTime.parse(value).atOffset(ZoneOffset.UTC) }
            .getOrElse { throw BadRequestError("Invalid body: expireTime must be ISO datetime") }
      }
}

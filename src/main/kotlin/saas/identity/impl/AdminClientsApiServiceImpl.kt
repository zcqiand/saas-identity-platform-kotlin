package saas.identity.impl

import io.ktor.server.routing.RoutingCall
import java.time.OffsetDateTime
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateStatement
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.r2dbc.update
import saas.identity.entity.OauthAccessTokenTable
import saas.identity.entity.OauthClientTable
import saas.identity.entity.OauthCodeTable
import saas.identity.entity.OauthRefreshTokenTable
import saas.identity.entity.SysMenuTable
import saas.identity.entity.TenantApplicationTable
import saas.identity.shared.api.AdminClientsApiDelegate
import saas.identity.shared.models.AdminClientsListClients200Response
import saas.identity.shared.models.AdminClientsSetClientStatusRequest
import saas.identity.shared.models.CreateOAuthClientRequest
import saas.identity.shared.models.OAuthClient
import saas.identity.shared.models.UpdateOAuthClientRequest

/**
 * M04.F01 应用维护 5 op + M04.F02.I01 启用/停用（nextjs admin-clients oracle 语义镜像，域切片批 Task 3 REQ-2026-046）。
 * 语义锚点：平台域守卫（每 op 首行 requireBearer 即可——nextjs verifyPathTenant(null) 镜像，JWT 在场即放行，不比对 tenant_id；T1
 * tenant-scoped 模式不适用本面）； 寻址契约 path {clientId} = oauth_client.client_id 字符串列（9/7 SSOT pivot，非 UUID
 * id）； 分页 0 基 default page=0/pageSize=20（显式值回显，pageSize clamp [1,100]）、排序 createdAt DESC （oracle
 * 原样，无次键）；create 缺省 atv=3600/rtv=86400/autoApprove=false/status=1 + secret plain: 前缀 + dup clientId
 * 409（PG 23505 镜像）；patch 只动显式字段（全 null 短路返回现行行不触 DB——oracle「patch 只有 updatedAt 时回读」镜像）+ updatedAt
 * 必刷；status 端点 smallint 数字透传； delete 幂等（重复 404）+
 * 级联清五依赖（sys_menu/oauth_code/oauth_access_token/oauth_refresh_token /tenant_application——shared FK
 * ON DELETE CASCADE 拓扑镜像，Exposed 无 FK 声明故手工清）。 单事务纪律：每 op 一个 suspendTransaction，行解析为事务内普通
 * fun（禁嵌套事务）。
 */
class AdminClientsApiServiceImpl(private val db: R2dbcDatabase, private val jwt: JwtIssuer) :
    AdminClientsApiDelegate {

  override suspend fun adminClientsListClients(
      page: Int?,
      pageSize: Int?,
      call: RoutingCall,
  ): AdminClientsListClients200Response {
    requireBearer(call, jwt)
    val p = (page ?: DEFAULT_PAGE).coerceAtLeast(0)
    val ps = (pageSize ?: DEFAULT_PAGE_SIZE).coerceIn(MIN_PAGE_SIZE, MAX_PAGE_SIZE)
    return suspendTransaction(db) {
      val total = OauthClientTable.selectAll().count()
      val rows =
          OauthClientTable.selectAll()
              .orderBy(OauthClientTable.createdAt to SortOrder.DESC)
              .limit(ps)
              .offset(p.toLong() * ps)
              .toList()
      AdminClientsListClients200Response(
          items = rows.map { toModel(it) },
          page = p,
          pageSize = ps,
          total = total,
      )
    }
  }

  override suspend fun adminClientsCreateClient(
      createOAuthClientRequest: CreateOAuthClientRequest,
      call: RoutingCall,
  ): OAuthClient {
    requireBearer(call, jwt)
    val req = createOAuthClientRequest
    val now = OffsetDateTime.now()
    return suspendTransaction(db) {
      // clientId 平台唯一（oracle 23505 → 409 镜像；预检而非撞约束，Exposed 无唯一索引声明）
      val dup =
          OauthClientTable.selectAll()
              .where { OauthClientTable.clientId eq req.clientId }
              .firstOrNull()
      if (dup != null) throw ConflictError("ClientId already exists")
      val newId = Uuid.random()
      OauthClientTable.insert {
        it[OauthClientTable.id] = newId
        it[OauthClientTable.clientId] = req.clientId
        // 契约 clientSecret 必填非空；家族口径 plain: 前缀（Phase 5 argon2 前置口径，AuthApi 同款）
        it[clientSecret] = PLAIN_PASSWORD_PREFIX + req.clientSecret
        it[OauthClientTable.clientName] = req.clientName
        it[OauthClientTable.grantTypes] = req.grantTypes
        it[OauthClientTable.redirectUris] = req.redirectUris
        it[OauthClientTable.scopes] = req.scopes
        it[accessTokenValidity] = req.accessTokenValidity ?: DEFAULT_ACCESS_TOKEN_VALIDITY
        it[refreshTokenValidity] = req.refreshTokenValidity ?: DEFAULT_REFRESH_TOKEN_VALIDITY
        it[autoApprove] = req.autoApprove ?: false
        it[OauthClientTable.status] = CREATED_CLIENT_STATUS
        it[createdAt] = now
        it[updatedAt] = now
      }
      val row =
          OauthClientTable.selectAll().where { OauthClientTable.id eq newId }.singleOrNull()
              ?: throw NotFoundError(CLIENT_NOT_FOUND)
      toModel(row)
    }
  }

  override suspend fun adminClientsGetClient(clientId: String, call: RoutingCall): OAuthClient {
    requireBearer(call, jwt)
    return suspendTransaction(db) { resolveClient(clientId) }
  }

  override suspend fun adminClientsUpdateClient(
      clientId: String,
      updateOAuthClientRequest: UpdateOAuthClientRequest,
      call: RoutingCall,
  ): OAuthClient {
    requireBearer(call, jwt)
    val req = updateOAuthClientRequest
    return suspendTransaction(db) {
      val existing = resolveClient(clientId)
      // 全 null 短路：回读现行行不触 DB、不刷 updatedAt（oracle「patch 只有 updatedAt」分支镜像）
      if (!patchTouchesAny(req)) return@suspendTransaction existing
      OauthClientTable.update({ OauthClientTable.clientId eq clientId }) { st ->
        applyPatchFields(st, req)
        st[updatedAt] = OffsetDateTime.now()
      }
      resolveClient(clientId)
    }
  }

  override suspend fun adminClientsSetClientStatus(
      clientId: String,
      adminClientsSetClientStatusRequest: AdminClientsSetClientStatusRequest,
      call: RoutingCall,
  ): OAuthClient {
    requireBearer(call, jwt)
    return suspendTransaction(db) {
      resolveClient(clientId)
      // smallint 数字透传（契约 int32；字符串别名归一是 nextjs zod 收紧面，契约为准不镜像）
      OauthClientTable.update({ OauthClientTable.clientId eq clientId }) { st ->
        st[OauthClientTable.status] = adminClientsSetClientStatusRequest.status.toShort()
        st[updatedAt] = OffsetDateTime.now()
      }
      resolveClient(clientId)
    }
  }

  override suspend fun adminClientsDeleteClient(clientId: String, call: RoutingCall) {
    requireBearer(call, jwt)
    suspendTransaction(db) {
      resolveClient(clientId)
      // 级联清五依赖（shared FK ON DELETE CASCADE 拓扑镜像）：先清依赖再删本体，重复删 404 幂等
      OauthClientTable.deleteWhere { OauthClientTable.clientId eq clientId }
      SysMenuTable.deleteWhere { SysMenuTable.clientId eq clientId }
      OauthCodeTable.deleteWhere { OauthCodeTable.clientId eq clientId }
      OauthAccessTokenTable.deleteWhere { OauthAccessTokenTable.clientId eq clientId }
      OauthRefreshTokenTable.deleteWhere { OauthRefreshTokenTable.clientId eq clientId }
      TenantApplicationTable.deleteWhere { TenantApplicationTable.clientId eq clientId }
    }
  }

  /** patch 是否触达任一字段（全 null 短路判定提为独立 fun——detekt CyclomaticComplexMethod ≤15， 语义不变）。 */
  private fun patchTouchesAny(req: UpdateOAuthClientRequest): Boolean =
      req.clientName != null ||
          req.grantTypes != null ||
          req.redirectUris != null ||
          req.scopes != null ||
          req.accessTokenValidity != null ||
          req.refreshTokenValidity != null ||
          req.autoApprove != null ||
          req.status != null

  /** patch 显式字段落列（null 跳过；status smallint 数字透传，契约 int32）。 */
  private fun applyPatchFields(st: UpdateStatement, req: UpdateOAuthClientRequest) {
    req.clientName?.let { st[OauthClientTable.clientName] = it }
    req.grantTypes?.let { st[OauthClientTable.grantTypes] = it }
    req.redirectUris?.let { st[OauthClientTable.redirectUris] = it }
    req.scopes?.let { st[OauthClientTable.scopes] = it }
    req.accessTokenValidity?.let { st[OauthClientTable.accessTokenValidity] = it }
    req.refreshTokenValidity?.let { st[OauthClientTable.refreshTokenValidity] = it }
    req.autoApprove?.let { st[OauthClientTable.autoApprove] = it }
    req.status?.let { st[OauthClientTable.status] = it.toShort() }
  }

  /** client_id 字符串列寻址（9/7 SSOT pivot）；寻不到 → 404（oracle "App not found" 文案）。 */
  private suspend fun resolveClient(clientId: String): OAuthClient {
    val row =
        OauthClientTable.selectAll().where { OauthClientTable.clientId eq clientId }.firstOrNull()
            ?: throw NotFoundError(CLIENT_NOT_FOUND)
    return toModel(row)
  }

  /** 行 → 契约模型：status smallint 数字透传（契约 int32，禁 "active" 字符串漂移）。 */
  private fun toModel(row: ResultRow): OAuthClient =
      OAuthClient(
          id = row[OauthClientTable.id],
          clientId = row[OauthClientTable.clientId],
          clientName = row[OauthClientTable.clientName],
          grantTypes = row[OauthClientTable.grantTypes],
          redirectUris = row[OauthClientTable.redirectUris],
          accessTokenValidity = row[OauthClientTable.accessTokenValidity],
          refreshTokenValidity = row[OauthClientTable.refreshTokenValidity],
          autoApprove = row[OauthClientTable.autoApprove],
          status = row[OauthClientTable.status].toInt(),
          createdAt = iso(row[OauthClientTable.createdAt]),
          updatedAt = iso(row[OauthClientTable.updatedAt]),
          scopes = row[OauthClientTable.scopes],
      )

  companion object {
    const val DEFAULT_PAGE = 0
    const val DEFAULT_PAGE_SIZE = 20
    const val MIN_PAGE_SIZE = 1
    const val MAX_PAGE_SIZE = 100
    // create 缺省镜像 oracle：active + atv 3600 / rtv 86400 / autoApprove false
    const val CREATED_CLIENT_STATUS: Short = 1
    const val DEFAULT_ACCESS_TOKEN_VALIDITY = 3600
    const val DEFAULT_REFRESH_TOKEN_VALIDITY = 86400
  }
}

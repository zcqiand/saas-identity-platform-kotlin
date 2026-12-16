package saas.identity.impl

import io.jsonwebtoken.Claims
import io.ktor.server.routing.RoutingCall
import kotlin.uuid.Uuid
import saas.identity.shared.models.TenantMemberStatus

/** me/oauth/admin 族共享安全面（fastapi security.py / oauth_impl 镜像，Phase 6）。 */

/** Bearer 提取 + 验签：无头/非 Bearer 前缀/空串/坏 token（过期·坏签名·格式错）→ InvalidCredentialsError（401）。 */
fun requireBearer(call: RoutingCall, jwt: JwtIssuer): Claims {
  val header = call.request.headers["Authorization"]
  if (header == null || !header.startsWith("Bearer ")) {
    throw InvalidCredentialsError("Bearer token required")
  }
  val token = header.substring("Bearer ".length).trim()
  if (token.isEmpty()) throw InvalidCredentialsError("Bearer token required")
  // 一切验签失败收敛 401（fastapi security.py PyJWTError → InvalidCredentialsError 镜像；终审 I1）
  return runCatching { jwt.decode(token) }
      .getOrElse { throw InvalidCredentialsError("invalid bearer token") }
}

/** fastapi uuid_or_none 镜像：坏 UUID 归 null（不抛），调用方按 op 语义转 400/401/空。 */
fun uuidOrNull(value: Any?): Uuid? = runCatching { Uuid.parse(value.toString()) }.getOrNull()

/**
 * tenant 归属守卫（nextjs verifyPathTenant 镜像，fix round 1 人裁；springboot/aspnetcore TenantGuard 同语义）：路径
 * tenantId 与 JWT tenant_id claim 比对，缺失或不一致 → InvalidCredentialsError（401）。所有 tenant-scoped 面（roles
 * / role-menus / T2 members / T5 applications）第一行 requireBearer 后必调。 边缘分折不追平：坏路径 UUID 时 ktor 路由不匹配
 * 404，nextjs 是 401——生成区路径解析语义差异。
 */
fun requirePathTenant(claims: Claims, tenantId: String) {
  val tokenTenantId = claims.get("tenant_id", String::class.java)
  if (tokenTenantId == null) throw InvalidCredentialsError("JWT missing tenant_id claim")
  if (tokenTenantId != tenantId) {
    throw InvalidCredentialsError("tenant_id mismatch: path=$tenantId token=$tokenTenantId")
  }
}

/** tenant-scoped 面 404 语义共享文案（role/role-menu 两 impl 单源，fix round 1 去重）。 */
internal const val ROLE_NOT_FOUND = "role not found"

/** tenant 成员面 404 语义共享文案（members impl 单源；fastapi「member not found: {id}」前缀同源）。 */
internal const val MEMBER_NOT_FOUND = "member not found"

/** 应用面 404 语义共享文案（admin-clients impl 单源；nextjs oracle "App not found" 同源）。 */
internal const val CLIENT_NOT_FOUND = "App not found"

/** plain: 密码家族约定（Phase 5 argon2 前置口径，AuthApi/TenantMembers/AdminClients 三 impl 单源）。 */
internal const val PLAIN_PASSWORD_PREFIX = "plain:"

/** fastapi oauth_impl._redirect_allowed 镜像：csv 白名单精确相等，或前缀 + '?' 边界（RFC 6749 §3.1.2，子路径不算）。 */
internal fun redirectAllowed(whitelistCsv: String, requested: String): Boolean =
    whitelistCsv.split(",").any { entry ->
      val candidate = entry.trim()
      candidate.isNotEmpty() &&
          (requested == candidate ||
              (requested.startsWith(candidate) &&
                  requested.length > candidate.length &&
                  requested[candidate.length] == '?'))
    }

/**
 * fastapi assemble.member_status_from_db 镜像：1=active / 2=invited / 3=suspended / 0 与未知=disabled。
 */
internal fun memberStatusFromDb(value: Short): TenantMemberStatus =
    when (value) {
      1.toShort() -> TenantMemberStatus.active
      2.toShort() -> TenantMemberStatus.invited
      3.toShort() -> TenantMemberStatus.suspended
      else -> TenantMemberStatus.disabled
    }

/** memberStatusFromDb 逆映射（seed 约定 ADR-0032 同值表，单源防漂移）：disabled=0。 */
internal fun memberStatusToDb(status: TenantMemberStatus): Short =
    when (status) {
      TenantMemberStatus.active -> 1.toShort()
      TenantMemberStatus.invited -> 2.toShort()
      TenantMemberStatus.suspended -> 3.toShort()
      TenantMemberStatus.disabled -> 0.toShort()
    }

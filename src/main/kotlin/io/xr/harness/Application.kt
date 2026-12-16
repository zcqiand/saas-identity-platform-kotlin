package io.xr.harness

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticResources
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.resources.Resources
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import java.net.URI
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import saas.identity.impl.AdminClientsApiServiceImpl
import saas.identity.impl.AdminTenantsApiServiceImpl
import saas.identity.impl.AuthApiServiceImpl
import saas.identity.impl.BadRequestError
import saas.identity.impl.ClientMenusApiServiceImpl
import saas.identity.impl.ClientsApiServiceImpl
import saas.identity.impl.ConflictError
import saas.identity.impl.ForbiddenError
import saas.identity.impl.InvalidCredentialsError
import saas.identity.impl.JwtIssuer
import saas.identity.impl.LockedAccountError
import saas.identity.impl.MeApiServiceImpl
import saas.identity.impl.NotFoundError
import saas.identity.impl.OauthApiServiceImpl
import saas.identity.impl.TenantApplicationsApiServiceImpl
import saas.identity.impl.TenantMembersApiServiceImpl
import saas.identity.impl.TenantRoleMenusApiServiceImpl
import saas.identity.impl.TenantRolesApiServiceImpl
import saas.identity.impl.TokenPair
import saas.identity.shared.api.AdminClientsApi
import saas.identity.shared.api.AdminTenantsApi
import saas.identity.shared.api.AuthApi
import saas.identity.shared.api.ClientMenusApi
import saas.identity.shared.api.ClientsApi
import saas.identity.shared.api.MeApi
import saas.identity.shared.api.OauthApi
import saas.identity.shared.api.TenantApplicationsApi
import saas.identity.shared.api.TenantMembersApi
import saas.identity.shared.api.TenantRoleMenusApi
import saas.identity.shared.api.TenantRolesApi
import saas.identity.shared.infrastructure.AppDelegates
import saas.identity.shared.infrastructure.BadParameterException
import saas.identity.shared.infrastructure.delegates
import saas.identity.shared.models.ErrorResponse

fun Application.harnessModule(cfg: AppConfig) {
  val db = R2dbcDatabase.connect(cfg.databaseUrl.toR2dbcUrl())
  val jwt = JwtIssuer(cfg.jwtSigningKey, cfg.jwtIssuer, cfg.jwtAudience, cfg.jwtTtlSeconds)

  // ignoreUnknownKeys=true：契约外字段剥离（nextjs zod strip / fastapi pydantic ignore-extra 家族口径；
  // 5.13-① 回归钉——PATCH body 只含已退役的 status 也必须 200 且状态不落任何层；T7 追认第二驱动——
  // CT M96.F02.I26/I27/I28 authorize/token/refresh body 携带契约外 tenantId（oauth.test.ts:31 形），
  // 拒收 = 400 malformed → CT 三 describe 连锁红，OauthUnknownKeysTest 回归钉）。缺省 Json.Default
  // 未知键抛 SerializationException → 400，与四后端契约面漂移）
  install(ContentNegotiation) {
    json(
        Json {
          encodeDefaults = false
          ignoreUnknownKeys = true
        }
    )
  }
  // 生成区 AuthApi 用 typed routing（post<Paths.…>），必须装 Resources 插件
  install(Resources)
  installCors(cfg)
  installErrorMapping()
  delegates(
      AppDelegates(
          adminClientsApiDelegate = AdminClientsApiServiceImpl(db, jwt),
          clientMenusApiDelegate = ClientMenusApiServiceImpl(db, jwt),
          clientsApiDelegate = ClientsApiServiceImpl(db),
          authApiDelegate = AuthApiServiceImpl(db, jwt),
          adminTenantsApiDelegate = AdminTenantsApiServiceImpl(db, jwt),
          meApiDelegate = MeApiServiceImpl(db, jwt),
          oauthApiDelegate = OauthApiServiceImpl(db, jwt, TokenPair(db)),
          tenantApplicationsApiDelegate = TenantApplicationsApiServiceImpl(db, jwt),
          tenantRolesApiDelegate = TenantRolesApiServiceImpl(db, jwt),
          tenantRoleMenusApiDelegate = TenantRoleMenusApiServiceImpl(db, jwt),
          tenantMembersApiDelegate = TenantMembersApiServiceImpl(db, jwt),
      )
  )
  routing {
    // 家族探活契约形状：GET /health → {"ok":true,"mode":"ktor"}。
    get("/health") {
      call.respondText("""{"ok":true,"mode":"ktor"}""", ContentType.Application.Json)
    }
    // Swagger 文档面（REQ-2026-003）：基础设施端点，不进契约面/功能树（与 /health 同模式，
    // springboot/aspnetcore「根路径跳文档」先例）。内容=shared 契约生成物
    // （resources/api-docs/，gen-shared.sh 落盘），零手写注解零漂移。
    get("/") { call.respondRedirect("/api-docs") }
    staticResources("/api-docs", "api-docs")
    // webjar 指纹 ×2（REQ-2026-003）：① basePackage 按 Java 包名点分，版本号 "5.34.0"
    // 写进 basePackage 会被劈成 5/34/0 → 404；② 版本段也不能写进 remotePath——tailcard
    // 只捕获 remotePath 之后的段。正确形态 = 路由挂前缀、版本走请求 URL
    // （/swagger-ui/5.34.0/...，webjar 原生布局）。bump swagger-ui-dist 时同 commit 改
    // build.gradle 依赖与本注释、api-docs/index.html 两处引用。
    staticResources("/swagger-ui", "META-INF/resources/webjars/swagger-ui-dist")
    AuthApi()
    AdminClientsApi()
    ClientMenusApi()
    ClientsApi()
    AdminTenantsApi()
    MeApi()
    OauthApi()
    TenantApplicationsApi()
    TenantRolesApi()
    TenantRoleMenusApi()
    TenantMembersApi()
  }
}

fun main() {
  val cfg = appConfigFromEnv()
  embeddedServer(Netty, port = cfg.serverPort) { harnessModule(cfg) }.start(wait = true)
}

/** CORS 白名单（SAAS_CORS_ALLOWED_ORIGINS，fastapi CORSMiddleware 同语义；lab-kotlin 镜像）。 */
private fun Application.installCors(cfg: AppConfig) {
  install(CORS) {
    cfg.corsOrigins.forEach { raw ->
      val origin = URI(raw)
      // ktor 3.6 allowHost 无 ports 参数（javap + 源码实证）：端口拼进 host 串
      // （host 按 Origin 头里的 host:port 形态匹配）；Origin 不带显式端口 = 默认端口
      val host = if (origin.port == -1) (origin.host ?: "") else "${origin.host}:${origin.port}"
      allowHost(host = host, schemes = listOf(origin.scheme))
    }
    // fastapi CORSMiddleware 口径（lab-kotlin 终审对齐）：allow_methods 含 CRUD 写动词
    // （ktor 默认只有 GET/POST/HEAD，跨域 PUT/PATCH/DELETE 会被浏览器拦）、
    // allow_credentials=true；headers 维持 Authorization/Content-Type 显式集
    allowMethod(HttpMethod.Put)
    allowMethod(HttpMethod.Patch)
    allowMethod(HttpMethod.Delete)
    allowCredentials = true
    allowHeader(HttpHeaders.Authorization)
    allowHeader(HttpHeaders.ContentType)
  }
}

/** 错误只走异常映射（Review Focus 1：impl 永不直接 respond，防双 respond 崩）。 */
private fun Application.installErrorMapping() {
  install(StatusPages) {
    // message 透传（家族口径：springboot e.getMessage() / rails e.message / fastapi exc.message
    // 全透传具体 message——5.112②③ 终审 defer minor 收口，kotlin 固定 "invalid credentials" 是超集漂移）
    exception<InvalidCredentialsError> { call, cause ->
      call.respond(
          HttpStatusCode.Unauthorized,
          ErrorResponse(
              code = "INVALID_CREDENTIALS",
              message = cause.message ?: "invalid credentials",
          ),
      )
    }
    // 423 空体（springboot body(null) 家族口径，LockedAccountResponse 契约模型未启用）
    exception<LockedAccountError> { call, _ -> call.respond(HttpStatusCode.Locked) }
    exception<ForbiddenError> { call, cause ->
      call.respond(
          HttpStatusCode.Forbidden,
          ErrorResponse(code = "FORBIDDEN", message = cause.message ?: "forbidden"),
      )
    }
    exception<BadRequestError> { call, cause ->
      call.respond(
          HttpStatusCode.BadRequest,
          ErrorResponse(code = "BAD_REQUEST", message = cause.message ?: "bad request"),
      )
    }
    // 409 唯一约束冲突（admin-clients dup clientId，PG 23505 oracle 镜像）
    exception<ConflictError> { call, cause ->
      call.respond(
          HttpStatusCode.Conflict,
          ErrorResponse(code = "CONFLICT", message = cause.message ?: "conflict"),
      )
    }
    // 生成区 validate()（delegatePattern 附带）对契约约束违反抛 BadParameterException——
    // 形状并入 BAD_REQUEST（家族统一错误形状；ktor-conventions 规则 2）
    exception<BadParameterException> { call, cause ->
      call.respond(
          HttpStatusCode.BadRequest,
          ErrorResponse(code = "BAD_REQUEST", message = cause.message ?: "bad request"),
      )
    }
    exception<BadRequestException> { call, _ ->
      call.respond(
          HttpStatusCode.BadRequest,
          ErrorResponse(code = "BAD_REQUEST", message = "malformed request body"),
      )
    }
    exception<NotFoundError> { call, cause ->
      call.respond(
          HttpStatusCode.NotFound,
          ErrorResponse(code = "NOT_FOUND", message = cause.message ?: "not found"),
      )
    }
    exception<Throwable> { call, _ ->
      call.respond(
          HttpStatusCode.InternalServerError,
          ErrorResponse(code = "INTERNAL", message = "internal error"),
      )
    }
  }
}

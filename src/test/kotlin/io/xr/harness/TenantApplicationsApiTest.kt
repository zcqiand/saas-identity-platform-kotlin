package io.xr.harness

import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import saas.identity.impl.JwtIssuer

/**
 * M00.F05 租户应用订阅 4 op（CT tenant-applications I74-I77；nextjs oracle 语义镜像
 * + saas-django 切片 T7 正典旁证，域切片批 Task 5 REQ-2026-046）。tenant-scoped 面： 每 op requireBearer 后
 *   requirePathTenant（T1 fix round 1 人裁统一模式，与 members/ roles/role-menus 同款）。语义锚点：list 分页 0 基缺省
 *   page=0/pageSize=20、pageSize clamp [1,100]、排序 created_at asc/id asc（django 正典家族定序）、wrapper
 *   {items,page,pageSize,total}；subscribe 缺 status=1、expireTime 落库回读、FK 目标 先行校验（未知 clientId →
 *   404）、dup 预检 400（CT I75 钉死非 nextjs 档位，禁 DB 诊断上 wire）、缺 clientId 400；update 寻址 (tenant_id,
 *   client_id) 字符串列、 status 契约 int32 数字透传禁字符串化、expireTime partial-update（不带不改）、 miss → 404
 *   "Subscription not found"、非 ISO expireTime → 400；delete 幂等 （首删 200/204、重复 404，oracle 语义）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TenantApplicationsApiTest {

  private lateinit var db: R2dbcDatabase
  private lateinit var cfg: AppConfig
  private lateinit var jwt: JwtIssuer

  @BeforeAll
  fun setUp() {
    ScratchDb.prepare()
    db = ScratchDb.r2dbcDb()
    cfg =
        AppConfig(
            serverPort = 5109,
            databaseUrl = ScratchDb.scratchPgUrl,
            jwtSigningKey = "dev-key-32-bytes-minimum-length!",
            jwtIssuer = "saas-identity-platform",
            jwtAudience = "saas-identity-platform-clients",
            jwtTtlSeconds = 3600,
            corsAllowedOrigins = TEST_CORS_ORIGINS,
        )
    jwt = JwtIssuer(cfg.jwtSigningKey, cfg.jwtIssuer, cfg.jwtAudience, cfg.jwtTtlSeconds)
  }

  @AfterAll
  fun tearDown() {
    ScratchDb.drop()
  }

  @BeforeEach fun reseed() = runBlocking { ScratchDb.truncateAndSeed(db) }

  private data class Reply(val status: HttpStatusCode, val body: String)

  /** 带 Bearer 探针（token 可换 tenant，租户归属守卫分叉用）。 */
  private fun call(method: String, path: String, body: String? = null, tenant: Int = 1): Reply {
    lateinit var reply: Reply
    runBlocking {
      testApplication {
        application { harnessModule(cfg) }
        val tokenTenant =
            when (tenant) {
              1 -> ScratchDb.TENANT1
              else -> ScratchDb.TENANT2
            }
        val token = jwt.issueAccessToken(ScratchDb.ALICE, tokenTenant)
        val resp =
            when (method) {
              "GET" -> client.get(path) { header("Authorization", "Bearer $token") }
              "POST" ->
                  client.post(path) {
                    header("Authorization", "Bearer $token")
                    contentType(ContentType.Application.Json)
                    body?.let { setBody(it) }
                  }
              "PATCH" ->
                  client.patch(path) {
                    header("Authorization", "Bearer $token")
                    contentType(ContentType.Application.Json)
                    body?.let { setBody(it) }
                  }
              "DELETE" -> client.delete(path) { header("Authorization", "Bearer $token") }
              else -> throw IllegalArgumentException("unsupported method $method")
            }
        reply = Reply(resp.status, resp.bodyAsText())
      }
    }
    return reply
  }

  /** 无 Authorization 头裸探针（401 断言面）。 */
  private fun callAnon(method: String, path: String, body: String? = null): Reply {
    lateinit var reply: Reply
    runBlocking {
      testApplication {
        application { harnessModule(cfg) }
        val resp =
            when (method) {
              "GET" -> client.get(path)
              "POST" ->
                  client.post(path) {
                    contentType(ContentType.Application.Json)
                    body?.let { setBody(it) }
                  }
              "PATCH" ->
                  client.patch(path) {
                    contentType(ContentType.Application.Json)
                    body?.let { setBody(it) }
                  }
              "DELETE" -> client.delete(path)
              else -> throw IllegalArgumentException("unsupported method $method")
            }
        reply = Reply(resp.status, resp.bodyAsText())
      }
    }
    return reply
  }

  private fun appsPath(tenantId: String = TENANT1_PATH): String =
      "/api/v1/tenants/$tenantId/applications"

  private fun appPath(clientId: String, tenantId: String = TENANT1_PATH): String =
      "${appsPath(tenantId)}/$clientId"

  private fun obj(body: String) = Json.parseToJsonElement(body).jsonObject

  // —— M00.F05.I01 列出租户应用（CT I74） ——

  /** 种子行：wrapper 分页 shape + 行五键 + status 数字 + expireTime null 缺省键省略。 */
  @Test
  @Fn(["M00.F05.I01"])
  fun listT1ReturnsSeedRowWithPagingShape() {
    val resp = call("GET", appsPath())
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    for (key in listOf("items", "page", "pageSize", "total")) {
      assertTrue(o.containsKey(key), "list 缺分页键 $key: ${resp.body}")
    }
    assertEquals(0, o["page"]!!.jsonPrimitive.int, "缺省 page=0（0 基）")
    assertEquals(20, o["pageSize"]!!.jsonPrimitive.int, "缺省 pageSize=20")
    assertEquals(1, o["total"]!!.jsonPrimitive.int, "T1 仅 saas-console 一条订阅")
    val items = o["items"]!!.jsonArray
    assertEquals(1, items.size)
    val first = items[0].jsonObject
    for (key in listOf("id", "tenantId", "clientId", "status", "createdAt")) {
      assertTrue(first.containsKey(key), "application 行缺 $key: $first")
    }
    assertEquals("saas-console", first["clientId"]!!.jsonPrimitive.content)
    assertEquals(TENANT1_PATH, first["tenantId"]!!.jsonPrimitive.content)
    assertEquals(1, first["status"]!!.jsonPrimitive.int, "status 契约 int32 数字透传")
    assertTrue(
        first["createdAt"]!!.jsonPrimitive.content.isNotEmpty(),
        "createdAt 契约 REQUIRED 不得为 null/空",
    )
    assertFalse(
        first.containsKey("expireTime"),
        "seed 行 expireTime=null → 键省略（oracle ?? undefined 镜像）",
    )
  }

  /** 分页切片 + 排序（created_at asc/id asc：seed 行在前）+ 显式 page/pageSize 回显。 */
  @Test
  @Fn(["M00.F05.I01"])
  fun listPaginationSlicesOrdered() {
    subscribe("second-app")
    val firstPage = call("GET", appsPath() + "?page=0&pageSize=1")
    assertEquals(HttpStatusCode.OK, firstPage.status)
    val o0 = obj(firstPage.body)
    assertEquals(2, o0["total"]!!.jsonPrimitive.int, "订阅 second-app 后 total=2")
    assertEquals(0, o0["page"]!!.jsonPrimitive.int)
    assertEquals(1, o0["pageSize"]!!.jsonPrimitive.int)
    val page0 = o0["items"]!!.jsonArray
    assertEquals(1, page0.size)
    assertEquals("saas-console", page0[0].jsonObject["clientId"]!!.jsonPrimitive.content)
    val secondPage = call("GET", appsPath() + "?page=1&pageSize=1")
    val page1 = obj(secondPage.body)["items"]!!.jsonArray
    assertEquals(1, page1.size)
    assertEquals(
        "second-app",
        page1[0].jsonObject["clientId"]!!.jsonPrimitive.content,
        "created_at asc：seed 行（早建）在前",
    )
  }

  /** pageSize clamp [1,100]（家族统一口径，django infra.pagination 单源）。 */
  @Test
  @Fn(["M00.F05.I01"])
  fun listPageSizeClampedToUpperBound() {
    val resp = call("GET", appsPath() + "?pageSize=200")
    assertEquals(HttpStatusCode.OK, resp.status)
    assertEquals(100, obj(resp.body)["pageSize"]!!.jsonPrimitive.int, "pageSize 200 → clamp 100")
  }

  /** 平台外 tenant-scoped 面：无 Bearer → 401 + INVALID_CREDENTIALS。 */
  @Test
  @Fn(["M00.F05.I01"])
  fun listNoBearerIs401() {
    val resp = callAnon("GET", appsPath())
    assertEquals(HttpStatusCode.Unauthorized, resp.status)
    assertEquals("INVALID_CREDENTIALS", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  /** 租户归属守卫：token tenant_id 与 path tenantId 不一致 → 401（requirePathTenant）。 */
  @Test
  @Fn(["M00.F05.I01"])
  fun listTenantMismatchIs401() {
    val resp = call("GET", appsPath(tenantId = TENANT1_PATH), tenant = 2)
    assertEquals(HttpStatusCode.Unauthorized, resp.status, "T2 token 打 T1 路径须 401")
    assertEquals("INVALID_CREDENTIALS", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M00.F05.I02 订阅应用（CT I75） ——

  /** 订阅 → 200/201 + 行五键 + status=1 + expireTime 落库回读（2030-01-01 前缀）。 */
  @Test
  @Fn(["M00.F05.I02"])
  fun subscribeReturnsRowWithExpireTime() {
    val resp =
        call(
            "POST",
            appsPath(),
            """{"clientId":"second-app","expireTime":"2030-01-01T00:00:00Z"}""",
        )
    assertTrue(
        resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.Created,
        "subscribe 期望 200/201 实得 ${resp.status} body=${resp.body}",
    )
    val o = obj(resp.body)
    for (key in listOf("id", "tenantId", "clientId", "status", "createdAt")) {
      assertTrue(o.containsKey(key), "application 行缺 $key: $o")
    }
    assertEquals("second-app", o["clientId"]!!.jsonPrimitive.content)
    assertEquals(TENANT1_PATH, o["tenantId"]!!.jsonPrimitive.content)
    assertEquals(1, o["status"]!!.jsonPrimitive.int, "create 缺省 status=1")
    assertTrue(
        o["expireTime"]!!.jsonPrimitive.content.startsWith("2030-01-01"),
        "expireTime 应落库回读: ${o["expireTime"]}",
    )
    assertTrue(o["createdAt"]!!.jsonPrimitive.content.isNotEmpty())
    // 回读：list total=2（CT I74 同款验证面）
    val list = call("GET", appsPath())
    assertEquals(2, obj(list.body)["total"]!!.jsonPrimitive.int)
  }

  /** FK 目标先行校验：未知 clientId → 404（禁盲插撞 DB FK 500，oracle+django 同款）。 */
  @Test
  @Fn(["M00.F05.I02"])
  fun subscribeUnknownClientIdIs404() {
    val resp = call("POST", appsPath(), """{"clientId":"no-such-app"}""")
    assertEquals(HttpStatusCode.NotFound, resp.status)
    assertEquals("NOT_FOUND", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  /** dup 预检 → 400 + 干净 message（CT I75 钉死非 nextjs 档位 400；禁 DB 诊断上 wire）。 */
  @Test
  @Fn(["M00.F05.I02"])
  fun subscribeDupIs400CleanMessage() {
    val resp = call("POST", appsPath(), """{"clientId":"saas-console"}""")
    assertEquals(HttpStatusCode.BadRequest, resp.status, "seed 行已订阅 saas-console → 400")
    assertEquals("BAD_REQUEST", obj(resp.body)["code"]!!.jsonPrimitive.content)
    val message = obj(resp.body)["message"]!!.jsonPrimitive.content
    assertTrue(message.isNotEmpty(), "400 message 有人读")
    assertFalse(
        Regex("constraint violation|duplicate key|uk_tenant_client|详细").containsMatchIn(message),
        "message 不得泄漏 DB 诊断: $message",
    )
  }

  /** 缺 clientId → 400（oracle zod min1 / django min len 镜像；生成区 validate 无约束）。 */
  @Test
  @Fn(["M00.F05.I02"])
  fun subscribeMissingClientIdIs400() {
    val resp = call("POST", appsPath(), "{}")
    assertEquals(HttpStatusCode.BadRequest, resp.status)
    assertEquals("BAD_REQUEST", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  /** 无 Bearer → 401。 */
  @Test
  @Fn(["M00.F05.I02"])
  fun subscribeNoBearerIs401() {
    val resp = callAnon("POST", appsPath(), """{"clientId":"second-app"}""")
    assertEquals(HttpStatusCode.Unauthorized, resp.status)
    assertEquals("INVALID_CREDENTIALS", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M00.F05.I03 更新应用订阅（CT I76） ——

  /** PATCH status+expireTime → 200 数字回读；再 PATCH 不带 expireTime → 旧值不变（partial-update）。 */
  @Test
  @Fn(["M00.F05.I03"])
  fun patchStatusAndExpireTimeRoundTrip() {
    val first =
        call(
            "PATCH",
            appPath("saas-console"),
            """{"status":0,"expireTime":"2030-01-01T00:00:00Z"}""",
        )
    assertEquals(HttpStatusCode.OK, first.status)
    val o = obj(first.body)
    assertEquals(0, o["status"]!!.jsonPrimitive.int, "patch 回读 status=0")
    assertTrue(
        o.containsKey("expireTime"),
        "patch 回读缺 expireTime 字段（SSOT TenantApplication.expireTime?）",
    )
    assertTrue(
        o["expireTime"]!!.jsonPrimitive.content.startsWith("2030-01-01"),
        "patch 带 expireTime 回读 2030-01-01: ${o["expireTime"]}",
    )
    val second = call("PATCH", appPath("saas-console"), """{"status":1}""")
    assertEquals(HttpStatusCode.OK, second.status)
    val o2 = obj(second.body)
    assertEquals(1, o2["status"]!!.jsonPrimitive.int)
    assertTrue(
        o2["expireTime"]!!.jsonPrimitive.content.startsWith("2030-01-01"),
        "patch 不带 expireTime 必须不改旧值（partial-update）: ${o2["expireTime"]}",
    )
  }

  /** 非 ISO expireTime → 400（django 正典 "expireTime must be ISO datetime" 镜像）。 */
  @Test
  @Fn(["M00.F05.I03"])
  fun patchInvalidExpireTimeIs400() {
    val resp = call("PATCH", appPath("saas-console"), """{"status":0,"expireTime":"not-a-date"}""")
    assertEquals(HttpStatusCode.BadRequest, resp.status)
    assertEquals("BAD_REQUEST", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  /** 无订阅行寻址 → 404 "Subscription not found"（oracle 语义，django _locate 同款）。 */
  @Test
  @Fn(["M00.F05.I03"])
  fun patchUnknownSubscriptionIs404() {
    val resp = call("PATCH", appPath("second-app"), """{"status":0}""")
    assertEquals(HttpStatusCode.NotFound, resp.status)
    assertEquals("NOT_FOUND", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  /** 无 Bearer → 401。 */
  @Test
  @Fn(["M00.F05.I03"])
  fun patchNoBearerIs401() {
    val resp = callAnon("PATCH", appPath("saas-console"), """{"status":0}""")
    assertEquals(HttpStatusCode.Unauthorized, resp.status)
    assertEquals("INVALID_CREDENTIALS", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M00.F05.I04 移除应用订阅（CT I77） ——

  /** 首删 200/204 + 重复删 404（幂等）+ 列表收空。 */
  @Test
  @Fn(["M00.F05.I04"])
  fun deleteSeedRowIdempotent() {
    val first = call("DELETE", appPath("saas-console"))
    assertTrue(
        first.status == HttpStatusCode.OK || first.status == HttpStatusCode.NoContent,
        "首删期望 200/204 实得 ${first.status}",
    )
    assertEquals(
        HttpStatusCode.NotFound,
        call("DELETE", appPath("saas-console")).status,
        "重复删 → 404（幂等契约）",
    )
    val list = call("GET", appsPath())
    assertEquals(0, obj(list.body)["total"]!!.jsonPrimitive.int, "删除后 T1 订阅应空")
  }

  /** 无订阅行删除 → 404（oracle 语义；rails 静默 204 档位 CT 容差内取 oracle）。 */
  @Test
  @Fn(["M00.F05.I04"])
  fun deleteUnknownIs404() {
    val resp = call("DELETE", appPath("second-app"))
    assertEquals(HttpStatusCode.NotFound, resp.status)
    assertEquals("NOT_FOUND", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  /** 无 Bearer → 401。 */
  @Test
  @Fn(["M00.F05.I04"])
  fun deleteNoBearerIs401() {
    val resp = callAnon("DELETE", appPath("saas-console"))
    assertEquals(HttpStatusCode.Unauthorized, resp.status)
    assertEquals("INVALID_CREDENTIALS", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— 夹具小件 ——

  /** 订阅一条（分页用例自建行，不碰 seed 行）。 */
  private fun subscribe(clientId: String) {
    val resp = call("POST", appsPath(), """{"clientId":"$clientId"}""")
    assertTrue(
        resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.Created,
        "夹具订阅期望 200/201 实得 ${resp.status} body=${resp.body}",
    )
  }
}

/** 种子夹具 UUID 字面（与 ScratchDb TENANT1 同值，path 串形态断言用）。 */
private const val TENANT1_PATH = "11111111-1111-1111-1111-111111111111"

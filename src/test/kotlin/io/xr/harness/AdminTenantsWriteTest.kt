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
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import saas.identity.entity.TenantTable
import saas.identity.impl.JwtIssuer

/**
 * M00.F01.I02-I05 admin tenants 写面 4 op + status 真值映射（CT admin-tenants I30/I31/I32/I33/I62/ I61/I63
 * 形状镜像，nextjs admin-tenants oracle 语义，域切片批 Task 6 REQ-2026-046）。 平台域守卫： admin 面 requireBearer
 * 首行（verifyPathTenant(null) 镜像——JWT 在场即可，不比对 tenant_id，T3 AdminClients 平台面同款）。status 真值：DB smallint
 * 两态（1=active/0=suspended，ADR-0057 正典 nextjs lib/status.ts），读路径回填库值——list「恒 active」quirk 拆除（saas-go
 * I63 同族）。 create：tenantKey 平台唯一 dup 409（PG 23505 oracle 镜像）、新行 status=active；get：未知 id 404
 * envelope；patch：只动显式字段 + updatedAt 必刷，status 契约字符串枚举往返真值；delete：幂等（首删精确 204、重复 404）+
 * 级联清成员/角色/应用订阅（shared FK ON DELETE CASCADE 拓扑镜像）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Suppress("TooManyFunctions")
class AdminTenantsWriteTest {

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

  /** 带 Bearer 探针（admin 面）。 */
  private fun call(method: String, path: String, body: String? = null): Reply {
    lateinit var reply: Reply
    runBlocking {
      testApplication {
        application { harnessModule(cfg) }
        val token = jwt.issueAccessToken(ScratchDb.ALICE, ScratchDb.TENANT1)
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

  private val adminBase: String = "/api/v1/admin/tenants"

  private fun adminPath(id: String): String = "$adminBase/$id"

  private fun createBody(tenantKey: String, name: String = "contract-test $tenantKey") =
      """{"tenantKey":"$tenantKey","name":"$name"}"""

  private fun obj(body: String) = Json.parseToJsonElement(body).jsonObject

  /** 建一个 tenant 并回显 id 字符串（寻址真值，写断言可反复打）。 */
  private fun createTenant(tag: String): String {
    val resp = call("POST", adminBase, createBody("ct-ten-$tag"))
    assertTrue(
        resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.Created,
        "建 tenant 期望 200/201 实得 ${resp.status} body=${resp.body}",
    )
    return obj(resp.body)["id"]!!.jsonPrimitive.content
  }

  private fun tenantStatusOf(id: String): String {
    val resp = call("GET", adminPath(id))
    assertEquals(HttpStatusCode.OK, resp.status, "get $id 期望 200 实得 ${resp.status}")
    return obj(resp.body)["status"]!!.jsonPrimitive.content
  }

  // —— M00.F01.I02 创建租户（CT I30） ——

  /** 创建 → 200/201 + 行骨架六键齐全 + 新租户 status=active（CT I30 钉死字符串枚举）。 */
  @Test
  @Fn(["M00.F01.I02"])
  fun createTenantReturnsActiveRow() {
    val resp = call("POST", adminBase, createBody("ct-ten-create"))
    assertTrue(
        resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.Created,
        "create 期望 200/201 实得 ${resp.status} body=${resp.body}",
    )
    val o = obj(resp.body)
    assertEquals("ct-ten-create", o["tenantKey"]!!.jsonPrimitive.content)
    assertEquals("active", o["status"]!!.jsonPrimitive.content)
    for (key in listOf("id", "tenantKey", "name", "status", "createdAt", "updatedAt")) {
      assertTrue(o.containsKey(key), "create 行缺 $key: $o")
    }
  }

  /** dup tenantKey → 409（PG 23505 oracle 镜像；tenantKey 平台唯一 uk_tenant_key）。 */
  @Test
  @Fn(["M00.F01.I02"])
  fun createTenantDuplicateTenantKeyIs409() {
    assertEquals(HttpStatusCode.OK, call("POST", adminBase, createBody("ct-ten-dup")).status)
    val second = call("POST", adminBase, createBody("ct-ten-dup"))
    assertEquals(HttpStatusCode.Conflict, second.status)
    assertEquals("CONFLICT", obj(second.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M00.F01.I03 租户详情（CT I31） ——

  /** 详情 → 200 + 行骨架（种子 t1 直打，status 真值 active）。 */
  @Test
  @Fn(["M00.F01.I03"])
  fun getTenantReturnsSeededRow() {
    val resp = call("GET", adminPath(ScratchDb.TENANT1.toString()))
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(ScratchDb.TENANT1.toString(), o["id"]!!.jsonPrimitive.content)
    assertEquals("t1", o["tenantKey"]!!.jsonPrimitive.content)
    assertEquals("租户一", o["name"]!!.jsonPrimitive.content)
    assertEquals("active", o["status"]!!.jsonPrimitive.content)
    assertTrue(o.containsKey("createdAt"), "detail 行缺 createdAt: $o")
    assertTrue(o.containsKey("updatedAt"), "detail 行缺 updatedAt: $o")
  }

  /** 不存在 id → 404 + envelope 形状（I62：code=NOT_FOUND + message 有人读，前端 catch 依赖）。 */
  @Test
  @Fn(["M00.F01.I03"])
  fun getTenantUnknownIs404Envelope() {
    val resp = call("GET", adminPath(DEAD_TENANT_ID))
    assertEquals(HttpStatusCode.NotFound, resp.status)
    val o = obj(resp.body)
    assertEquals("NOT_FOUND", o["code"]!!.jsonPrimitive.content)
    assertTrue(o["message"]!!.jsonPrimitive.content.isNotEmpty(), "404 envelope message 必填")
  }

  // —— M00.F01.I04 更新租户（CT I32） ——

  /** PATCH name → 200 + name 已改 + updatedAt 必填 + status 不受牵连（CT I32 面）。 */
  @Test
  @Fn(["M00.F01.I04"])
  fun patchTenantNameReturnsUpdatedRow() {
    val resp = call("PATCH", adminPath(ScratchDb.TENANT1.toString()), """{"name":"renamed-t1"}""")
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals("renamed-t1", o["name"]!!.jsonPrimitive.content)
    assertEquals(ScratchDb.TENANT1.toString(), o["id"]!!.jsonPrimitive.content)
    assertTrue(o.containsKey("updatedAt"), "patch 后 updatedAt 必填")
    assertEquals("active", o["status"]!!.jsonPrimitive.content)
  }

  /** PATCH status 往返 suspended→active 真值（写侧 suspended→0/active→1，读侧回填库值——契约字符串枚举，禁数字/恒 active）。 */
  @Test
  @Fn(["M00.F01.I04"])
  fun patchTenantStatusRoundTripTruth() {
    val id = createTenant("status")
    val off = call("PATCH", adminPath(id), """{"status":"suspended"}""")
    assertEquals(HttpStatusCode.OK, off.status)
    assertEquals("suspended", obj(off.body)["status"]!!.jsonPrimitive.content)
    // 库侧真值：smallint 0（禁恒 1 假绿）
    assertEquals(0.toShort(), dbStatus(id))
    val on = call("PATCH", adminPath(id), """{"status":"active"}""")
    assertEquals(HttpStatusCode.OK, on.status)
    assertEquals("active", obj(on.body)["status"]!!.jsonPrimitive.content)
    assertEquals(1.toShort(), dbStatus(id))
  }

  // —— M00.F01.I05 删除租户（CT I33） ——

  /**
   * 首删精确 204（shared 契约 + nextjs oracle 全靶同值，CT I33 严格钉；200 = void op 模板缺陷档）、重复删 404（幂等契约）；删后 GET
   * 404。
   */
  @Test
  @Fn(["M00.F01.I05"])
  fun deleteTenantFirstSucceedsRepeatIs404() {
    val id = createTenant("del")
    val first = call("DELETE", adminPath(id))
    assertEquals(
        HttpStatusCode.NoContent,
        first.status,
        "首删期望 204 实得 ${first.status}",
    )
    assertEquals(HttpStatusCode.NotFound, call("DELETE", adminPath(id)).status)
    assertEquals(HttpStatusCode.NotFound, call("GET", adminPath(id)).status)
  }

  /** delete 级联清成员/角色绑定/角色/应用订阅（shared FK ON DELETE CASCADE 拓扑镜像，Exposed 无 FK 声明故手工清）。 */
  @Test
  @Fn(["M00.F01.I05"])
  fun deleteTenantCascadesDependents() {
    // 种子 t1 挂 MEMBER1 + ROLE1 + 一条 saas-console 订阅
    val resp = call("DELETE", adminPath(ScratchDb.TENANT1.toString()))
    assertEquals(
        HttpStatusCode.NoContent,
        resp.status,
        "删 t1 期望 204 实得 ${resp.status}",
    )
    val counts = runBlocking {
      suspendTransaction(db) {
        Triple(
            saas.identity.entity.TenantMemberTable.selectAll()
                .where { saas.identity.entity.TenantMemberTable.tenantId eq ScratchDb.TENANT1 }
                .toList()
                .size,
            saas.identity.entity.SysRoleTable.selectAll()
                .where { saas.identity.entity.SysRoleTable.tenantId eq ScratchDb.TENANT1 }
                .toList()
                .size,
            saas.identity.entity.TenantApplicationTable.selectAll()
                .where { saas.identity.entity.TenantApplicationTable.tenantId eq ScratchDb.TENANT1 }
                .toList()
                .size,
        )
      }
    }
    assertEquals(Triple(0, 0, 0), counts, "tenant 删除须级联清成员/角色/订阅: $counts")
  }

  // —— status 真值映射（CT I63 种子锚两态绝对断言本仓同构） ——

  /** 种子两态经 detail op 绝对断言：t1=active、t3(停用)=suspended（ADR-0057 两态正典；detail 与列表窗口/排序解耦）。 */
  @Test
  @Fn(["M00.F01.I03"])
  fun seedTwoStateTruthViaDetail() {
    assertEquals("active", tenantStatusOf(ScratchDb.TENANT1.toString()))
    assertEquals("suspended", tenantStatusOf(ScratchDb.TENANT3.toString()))
  }

  /** list 读路径 status 真值：停用行回 suspended——「恒 active」quirk 拆除（saas-go I63 同族假绿位）。 */
  @Test
  @Fn(["M00.F01.I01"])
  fun listTwoStateTruthNotAlwaysActive() {
    val resp = call("GET", "$adminBase?page=0&pageSize=100")
    assertEquals(HttpStatusCode.OK, resp.status)
    val arr = obj(resp.body)["items"]!!.jsonArray
    assertTrue(arr.size >= 3, "list 应含种子三行: $arr")
    val statusByTenantKey = arr.associate {
      it.jsonObject["tenantKey"]!!.jsonPrimitive.content to
          it.jsonObject["status"]!!.jsonPrimitive.content
    }
    assertEquals("active", statusByTenantKey["t1"], "t1 应 active: $statusByTenantKey")
    assertEquals("suspended", statusByTenantKey["t3"], "t3 停用行应 suspended: $statusByTenantKey")
  }

  /** 显式分页回显：?page=1&pageSize=2 → page=1/pageSize=2 逐字回显（CT I61 显式分页契约面）。 */
  @Test
  @Fn(["M00.F01.I01"])
  fun listExplicitPaginationEcho() {
    val resp = call("GET", "$adminBase?page=1&pageSize=2")
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(1, o["page"]!!.jsonPrimitive.content.toInt())
    assertEquals(2, o["pageSize"]!!.jsonPrimitive.content.toInt())
  }

  // —— 夹具/盘面小件 ——

  /** 直读库侧 status smallint（两态真值断言用，禁恒 1 假绿）。 */
  private fun dbStatus(id: String): Short = runBlocking {
    suspendTransaction(db) {
      TenantTable.selectAll()
          .where { TenantTable.id eq kotlin.uuid.Uuid.parse(id) }
          .single()[TenantTable.status]
    }
  }

  private companion object {
    /** CT 同款死寻址（I62 404 envelope 断言）。 */
    const val DEAD_TENANT_ID = "00000000-0000-0000-0000-00000000dead"
  }
}

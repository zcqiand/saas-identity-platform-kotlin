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
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import saas.identity.entity.OauthClientTable
import saas.identity.impl.JwtIssuer

/**
 * M04.F01 应用维护 5 op + M04.F01.I06 公共 client 元数据 + M04.F02.I01 启用/停用（CT admin-clients-write
 * I44-I49/I63-I65 + clients public 形状；nextjs oracle 语义镜像）。 平台域守卫：admin 面 requireBearer
 * 首行（verifyPathTenant(null) 镜像——JWT 在场即可，不比对 tenant_id）；apps-public GET /clients/{clientId}
 * **无守卫**（Review Focus 3：匿名可读， 误加 requireBearer 即语义漂移——无 Bearer 200 形状断言钉死）。寻址契约：path 上的 {clientId}
 * 是 oauth_client.client_id 字符串列（非 UUID id，9/7 SSOT pivot）。0 基分页； create 缺省（atv 3600 / rtv 86400 /
 * autoApprove false / status=1 active）；dup clientId 409（PG 23505 镜像）；空 body 400（生成区
 * validate）；delete 幂等（首删 204/200、重复删 404）+
 * 级联清五依赖（menus/codes/access/refresh/tenant_application，shared FK cascade 镜像）；public 面只回 active
 * 行（status=1 过滤）且只露 {clientId,clientName,status} 三键。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Suppress("TooManyFunctions")
class AdminClientsApiTest {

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

  /** 无 Authorization 头裸探针（公开端点 200 + admin 401 断言面）。 */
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
              else -> throw IllegalArgumentException("unsupported method $method")
            }
        reply = Reply(resp.status, resp.bodyAsText())
      }
    }
    return reply
  }

  private val adminBase: String = "/api/v1/admin/clients"

  private fun adminPath(clientId: String): String = "$adminBase/$clientId"

  private fun publicPath(clientId: String): String = "/api/v1/clients/$clientId"

  private fun createBody(clientId: String, clientName: String = "contract-test $clientId") =
      """{"clientId":"$clientId","clientName":"$clientName","clientSecret":"ct-secret",""" +
          """"grantTypes":"authorization_code","redirectUris":"http://localhost:5101/callback"}"""

  private fun obj(body: String) = Json.parseToJsonElement(body).jsonObject

  /** 建一个 client 并回显 clientId 字符串（寻址列真值，写断言可反复打）。 */
  private fun createClient(tag: String): String {
    val resp = call("POST", adminBase, createBody("ct-app-$tag"))
    assertTrue(
        resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.Created,
        "建 client 期望 200/201 实得 ${resp.status} body=${resp.body}",
    )
    return obj(resp.body)["clientId"]!!.jsonPrimitive.content
  }

  // —— M04.F01.I01 应用列表（I44/I63 分页形状） ——

  /** 0 基 default：不传参 page=0/pageSize=20 回显；种子两行 total=2（家族口径，禁 lab 1 基）。 */
  @Test
  @Fn(["M04.F01.I01"])
  fun listClientsDefaultsPage0Size20() {
    val resp = call("GET", adminBase)
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(0, o["page"]!!.jsonPrimitive.int)
    assertEquals(20, o["pageSize"]!!.jsonPrimitive.int)
    assertEquals(2, o["total"]!!.jsonPrimitive.long)
    val arr = o["items"]!!.jsonArray
    assertTrue(arr.size == 2, "items 应含种子两行: $arr")
    val clientIds = arr.map { it.jsonObject["clientId"]!!.jsonPrimitive.content }
    assertTrue(clientIds.contains(ScratchDb.CLIENT_ID), "items 应含种子 saas-console: $clientIds")
    assertTrue(clientIds.contains(ScratchDb.SECOND_CLIENT_ID), "items 应含种子 second-app: $clientIds")
    // 行骨架：I44 六键齐全
    val first = arr[0].jsonObject
    for (key in listOf("id", "clientId", "clientName", "status", "createdAt", "updatedAt")) {
      assertTrue(first.containsKey(key), "app 行缺 $key: $first")
    }
  }

  /** 显式分页回显：?page=1&pageSize=2 → page=1/pageSize=2 逐字回显（I63，CT 显式分页契约面）。 */
  @Test
  @Fn(["M04.F01.I01"])
  fun listClientsExplicitPaginationEcho() {
    val resp = call("GET", "$adminBase?page=1&pageSize=2")
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(1, o["page"]!!.jsonPrimitive.int)
    assertEquals(2, o["pageSize"]!!.jsonPrimitive.int)
  }

  /** 平台域守卫：admin 面 Bearer 缺失 → 401（verifyPathTenant(null) 镜像；信封码家族口径）。 */
  @Test
  @Fn(["M04.F01.I01"])
  fun listClientsNoBearerIs401() {
    val resp = callAnon("GET", adminBase)
    assertEquals(HttpStatusCode.Unauthorized, resp.status)
    assertEquals("INVALID_CREDENTIALS", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M04.F01.I02 创建 OAuth 应用 ——

  /** 创建 → 200/201 + 行骨架 + status=1（active 立即可用，CT I45 status 数字断言）。 */
  @Test
  @Fn(["M04.F01.I02"])
  fun createClientReturnsActiveRow() {
    val resp = call("POST", adminBase, createBody("ct-app-create"))
    assertTrue(
        resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.Created,
        "create 期望 200/201 实得 ${resp.status} body=${resp.body}",
    )
    val o = obj(resp.body)
    assertEquals("ct-app-create", o["clientId"]!!.jsonPrimitive.content)
    assertEquals(1, o["status"]!!.jsonPrimitive.int)
    for (key in listOf("id", "clientName", "createdAt", "updatedAt")) {
      assertTrue(o.containsKey(key), "create 行缺 $key: $o")
    }
  }

  /** create 缺省镜像 oracle：atv 3600 / rtv 86400 / autoApprove false。 */
  @Test
  @Fn(["M04.F01.I02"])
  fun createClientDefaultsMirrorOracle() {
    val resp = call("POST", adminBase, createBody("ct-app-defaults"))
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(3600, o["accessTokenValidity"]!!.jsonPrimitive.int)
    assertEquals(86400, o["refreshTokenValidity"]!!.jsonPrimitive.int)
    assertEquals(false, o["autoApprove"]!!.jsonPrimitive.boolean)
  }

  /** dup clientId → 409（PG 23505 镜像；clientId 平台唯一）。 */
  @Test
  @Fn(["M04.F01.I02"])
  fun createClientDuplicateClientIdIs409() {
    assertEquals(HttpStatusCode.OK, call("POST", adminBase, createBody("ct-app-dup")).status)
    val second = call("POST", adminBase, createBody("ct-app-dup"))
    assertEquals(HttpStatusCode.Conflict, second.status)
    assertEquals("CONFLICT", obj(second.body)["code"]!!.jsonPrimitive.content)
  }

  /** 空 body → 400（I64：生成区 validate 面，impl 不重复造校验）。 */
  @Test
  @Fn(["M04.F01.I02"])
  fun createClientEmptyBodyIs400() {
    val resp = call("POST", adminBase, "{}")
    assertEquals(HttpStatusCode.BadRequest, resp.status)
    assertEquals("BAD_REQUEST", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M04.F01.I03 OAuth 应用详情 ——

  /** 寻址契约：{clientId} 是 client_id 字符串列（种子 saas-console 直打，非 UUID id）。 */
  @Test
  @Fn(["M04.F01.I03"])
  fun getClientByClientIdStringIs200() {
    val resp = call("GET", adminPath(ScratchDb.CLIENT_ID))
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(ScratchDb.CLIENT_ID, o["clientId"]!!.jsonPrimitive.content)
    assertEquals(1, o["status"]!!.jsonPrimitive.int)
    assertTrue(o.containsKey("id"), "detail 行缺 id: $o")
  }

  /** 不存在 → 404 + envelope 形状（I65：code=NOT_FOUND + message 有人读，前端 catch 依赖）。 */
  @Test
  @Fn(["M04.F01.I03"])
  fun getClientUnknownIs404Envelope() {
    val resp = call("GET", adminPath(DEAD_CLIENT_ID))
    assertEquals(HttpStatusCode.NotFound, resp.status)
    val o = obj(resp.body)
    assertEquals("NOT_FOUND", o["code"]!!.jsonPrimitive.content)
    assertTrue(o["message"]!!.jsonPrimitive.content.isNotEmpty(), "404 envelope message 必填")
  }

  // —— M04.F01.I04 更新 OAuth 应用 ——

  /** PATCH clientName → 200 + 行回读（name 已改 / updatedAt 在场 / status 不受牵连）。 */
  @Test
  @Fn(["M04.F01.I04"])
  fun patchClientNameReturnsUpdatedRow() {
    val resp = call("PATCH", adminPath(ScratchDb.CLIENT_ID), """{"clientName":"renamed-console"}""")
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals("renamed-console", o["clientName"]!!.jsonPrimitive.content)
    assertEquals(ScratchDb.CLIENT_ID, o["clientId"]!!.jsonPrimitive.content)
    assertTrue(o.containsKey("updatedAt"), "patch 后 updatedAt 必填")
    assertEquals(1, o["status"]!!.jsonPrimitive.int)
  }

  // —— M04.F02.I01 启用/停用应用 ——

  /** status 往返 active→disabled→active（smallint 数字 1→0→1 透传，终态还原种子态）。 */
  @Test
  @Fn(["M04.F02.I01"])
  fun statusRoundTripActiveDisabledActive() {
    val off = call("PATCH", "${adminPath(ScratchDb.CLIENT_ID)}/status", """{"status":0}""")
    assertEquals(HttpStatusCode.OK, off.status)
    assertEquals(0, obj(off.body)["status"]!!.jsonPrimitive.int)
    val on = call("PATCH", "${adminPath(ScratchDb.CLIENT_ID)}/status", """{"status":1}""")
    assertEquals(HttpStatusCode.OK, on.status)
    assertEquals(1, obj(on.body)["status"]!!.jsonPrimitive.int)
    // 停用中的 client 不存在时 status 端点 404（寻址同列）
    val dead = call("PATCH", "${adminPath(DEAD_CLIENT_ID)}/status", """{"status":1}""")
    assertEquals(HttpStatusCode.NotFound, dead.status)
  }

  // —— M04.F01.I05 删除 OAuth应用 ——

  /** 首删 204/200、重复删 404（幂等契约）；删后 GET 404。 */
  @Test
  @Fn(["M04.F01.I05"])
  fun deleteClientFirstSucceedsRepeatIs404() {
    val clientId = createClient("del")
    // 首删前挂一条依赖行（sys_menu）：delete 级联清五依赖镜像（shared FK cascade）
    insertMenuForClient(clientId)
    val first = call("DELETE", adminPath(clientId))
    assertTrue(
        first.status == HttpStatusCode.OK || first.status == HttpStatusCode.NoContent,
        "首删期望 200/204 实得 ${first.status}",
    )
    assertEquals(HttpStatusCode.NotFound, call("DELETE", adminPath(clientId)).status)
    assertEquals(HttpStatusCode.NotFound, call("GET", adminPath(clientId)).status)
    assertEquals(0, menuCountFor(clientId))
  }

  // —— M04.F01.I06 公共 client 元数据（apps-public，无守卫面） ——

  /** 无 Bearer → 200 形状断言（Review Focus 3：匿名可读，误加守卫即漂移）。 */
  @Test
  @Fn(["M04.F01.I06"])
  fun publicClientNoBearerReturns200Shape() {
    val resp = callAnon("GET", publicPath(ScratchDb.CLIENT_ID))
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(ScratchDb.CLIENT_ID, o["clientId"]!!.jsonPrimitive.content)
    assertEquals("saas console", o["clientName"]!!.jsonPrimitive.content)
    assertEquals(1, o["status"]!!.jsonPrimitive.int)
  }

  /** 只露三键：OAuth 字段（clientSecret/grantTypes/redirectUris）不出公开面。 */
  @Test
  @Fn(["M04.F01.I06"])
  fun publicClientExposesOnlyThreeKeys() {
    val resp = callAnon("GET", publicPath(ScratchDb.CLIENT_ID))
    assertEquals(HttpStatusCode.OK, resp.status)
    val keys = obj(resp.body).keys
    assertEquals(setOf("clientId", "clientName", "status"), keys, "公开面键集须恰三键: $keys")
  }

  /** 停用行不出公开面（oracle 只回 status=1 行）。 */
  @Test
  @Fn(["M04.F01.I06"])
  fun publicClientDisabledIs404() {
    insertClientWithStatus("ct-app-disabled", 0)
    val resp = callAnon("GET", publicPath("ct-app-disabled"))
    assertEquals(HttpStatusCode.NotFound, resp.status)
    assertEquals("NOT_FOUND", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  /** 未知 clientId → 404（envelope 同形）。 */
  @Test
  @Fn(["M04.F01.I06"])
  fun publicClientUnknownIs404() {
    val resp = callAnon("GET", publicPath("no-such-app"))
    assertEquals(HttpStatusCode.NotFound, resp.status)
    assertEquals("NOT_FOUND", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— 夹具/盘面小件 ——

  /** 直插停用 client（status=0，public 面过滤用例的分叉行）。 */
  private fun insertClientWithStatus(clientId: String, status: Short) = runBlocking {
    suspendTransaction(db) {
      val now = java.time.OffsetDateTime.parse("2026-01-01T00:00:00+00:00")
      OauthClientTable.insert {
        it[OauthClientTable.id] = kotlin.uuid.Uuid.random()
        it[OauthClientTable.clientId] = clientId
        it[clientSecret] = "plain:ct-secret"
        it[clientName] = "ct disabled app"
        it[grantTypes] = "authorization_code"
        it[redirectUris] = "http://localhost:5101/callback"
        it[scopes] = null
        it[accessTokenValidity] = 3600
        it[refreshTokenValidity] = 86400
        it[autoApprove] = false
        it[OauthClientTable.status] = status
        it[createdAt] = now
        it[updatedAt] = now
      }
    }
  }

  /** 直插一条挂在指定 client 上的 sys_menu 行（delete 级联清断言用）。 */
  private fun insertMenuForClient(clientId: String) = runBlocking {
    suspendTransaction(db) {
      val now = java.time.OffsetDateTime.parse("2026-01-01T00:00:00+00:00")
      saas.identity.entity.SysMenuTable.insert {
        it[id] = kotlin.uuid.Uuid.random()
        it[saas.identity.entity.SysMenuTable.clientId] = clientId
        it[parentId] = ScratchDb.ZERO_UUID
        it[title] = "级联清菜单"
        it[type] = 2
        it[path] = "/cascade"
        it[component] = null
        it[perms] = null
        it[icon] = null
        it[sortOrder] = 0
        it[status] = 1
        it[createdAt] = now
      }
    }
  }

  private fun menuCountFor(clientId: String): Int = runBlocking {
    suspendTransaction(db) {
      saas.identity.entity.SysMenuTable.selectAll()
          .where { saas.identity.entity.SysMenuTable.clientId eq clientId }
          .toList()
          .size
    }
  }

  private companion object {
    /** CT 同款死寻址（client_id 列上不可能存在的串）。 */
    const val DEAD_CLIENT_ID = "00000000-0000-0000-0000-00000000dead"
  }
}

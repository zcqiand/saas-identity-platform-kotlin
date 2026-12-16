package io.xr.harness

import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import saas.identity.impl.JwtIssuer

/**
 * M00.F04 角色菜单授权 3 op（CT tenant-role-menus-write 形状；nextjs oracle 语义镜像）。 PUT 整批替换 normalize 全等 / 未知
 * menuId 400 / DELETE 清空幂等。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TenantRoleMenusApiTest {

  private lateinit var cfg: AppConfig
  private lateinit var jwt: JwtIssuer
  private lateinit var db: R2dbcDatabase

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

  private fun call(method: String, path: String, body: String? = null): Reply {
    lateinit var reply: Reply
    runBlocking {
      testApplication {
        application { harnessModule(cfg) }
        val token = jwt.issueAccessToken(ScratchDb.ALICE, ScratchDb.TENANT1)
        val resp =
            when (method) {
              "GET" -> client.get(path) { header("Authorization", "Bearer $token") }
              "PUT" ->
                  client.put(path) {
                    header("Authorization", "Bearer $token")
                    contentType(ContentType.Application.Json)
                    body?.let { setBody(it) }
                  }
              else -> client.delete(path) { header("Authorization", "Bearer $token") }
            }
        reply = Reply(resp.status, resp.bodyAsText())
      }
    }
    return reply
  }

  private fun menusPath(roleId: kotlin.uuid.Uuid) =
      "/api/v1/tenants/${ScratchDb.TENANT1}/roles/$roleId/menus"

  private fun setBody(menuIds: List<kotlin.uuid.Uuid>) =
      """{"menuIds":[${menuIds.joinToString(",") { "\"$it\"" }}]}"""

  private fun obj(body: String) = Json.parseToJsonElement(body).jsonObject

  private fun menuIdsOf(body: String): List<String> =
      obj(body)["menuIds"]!!.jsonArray.map { it.jsonPrimitive.content }

  // —— tenant 归属守卫（nextjs verifyPathTenant 镜像，fix round 1 人裁）——

  /** alice token（tenant_id=TENANT1）打 TENANT2 路径 → 401；同租户路径守卫不误伤（200）。 */
  @Test
  @Fn(["M00.F04.I02"])
  fun tenantGuardBlocksForeignTenantMenuPath() {
    val foreign = call("GET", "/api/v1/tenants/${ScratchDb.TENANT2}/roles/${ScratchDb.ROLE1}/menus")
    assertEquals(HttpStatusCode.Unauthorized, foreign.status)
    assertEquals(HttpStatusCode.OK, call("GET", menusPath(ScratchDb.ROLE1)).status)
  }

  // —— M00.F04.I02 角色已授权菜单查询 ——

  @Test
  @Fn(["M00.F04.I02"])
  fun listRoleMenusReturnsGrantShape() {
    val resp = call("GET", menusPath(ScratchDb.ROLE1))
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    for (key in listOf("roleId", "tenantId", "menuIds", "updatedAt")) {
      assertTrue(o.containsKey(key), "RoleMenuGrant 缺 $key")
    }
    assertEquals(ScratchDb.ROLE1.toString(), o["roleId"]!!.jsonPrimitive.content)
    assertEquals(ScratchDb.TENANT1.toString(), o["tenantId"]!!.jsonPrimitive.content)
    val menuIds = menuIdsOf(resp.body)
    // seed：ROLE1 挂 root + child + 他端菜单 三条授权
    assertEquals(
        setOf(
            ScratchDb.MENU_ROOT.toString(),
            ScratchDb.MENU_CHILD.toString(),
            ScratchDb.MENU_OTHER_CLIENT.toString(),
        ),
        menuIds.toSet(),
    )
  }

  @Test
  @Fn(["M00.F04.I02"])
  fun listRoleMenusUnknownRoleIs404Envelope() {
    val resp = call("GET", menusPath(ScratchDb.ZERO_UUID))
    assertEquals(HttpStatusCode.NotFound, resp.status)
    assertEquals("NOT_FOUND", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M00.F04.I03 整批设置角色菜单 ——

  /** PUT 全量替换：旧授权清、新集合回显、GET 复查 normalize 全等（集合相等）。 */
  @Test
  @Fn(["M00.F04.I03"])
  fun setRoleMenusFullBatchReplacesGrant() {
    val wanted = listOf(ScratchDb.MENU_ORPHAN_CHILD, ScratchDb.MENU_ROOT)
    val resp = call("PUT", menusPath(ScratchDb.ROLE1), setBody(wanted))
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(ScratchDb.ROLE1.toString(), o["roleId"]!!.jsonPrimitive.content)
    assertEquals(ScratchDb.TENANT1.toString(), o["tenantId"]!!.jsonPrimitive.content)
    assertTrue(o.containsKey("updatedAt"))
    assertEquals(wanted.size, o["menuIds"]!!.jsonArray.size)
    for (mid in wanted) {
      assertTrue(menuIdsOf(resp.body).contains(mid.toString()), "回显缺 $mid")
    }
    // GET 复查：整批替换生效（旧 3 条只余交集 MENU_ROOT + 新增 orphan）
    val fetched = menuIdsOf(call("GET", menusPath(ScratchDb.ROLE1)).body)
    assertEquals(wanted.map { it.toString() }.toSet(), fetched.toSet())
  }

  @Test
  @Fn(["M00.F04.I03"])
  fun setRoleMenusUnknownMenuIdIs400() {
    val resp =
        call(
            "PUT",
            menusPath(ScratchDb.ROLE1),
            """{"menuIds":["00000000-0000-0000-0000-9ffffffffff9"]}""",
        )
    assertEquals(HttpStatusCode.BadRequest, resp.status)
    assertTrue(obj(resp.body).containsKey("code"))
  }

  @Test
  @Fn(["M00.F04.I03"])
  fun setRoleMenusUnknownRoleIs404() {
    val resp = call("PUT", menusPath(ScratchDb.ZERO_UUID), setBody(listOf(ScratchDb.MENU_ROOT)))
    assertEquals(HttpStatusCode.NotFound, resp.status)
    assertEquals("NOT_FOUND", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M00.F04.I04 清空角色菜单 ——

  @Test
  @Fn(["M00.F04.I04"])
  fun clearRoleMenusEmptiesGrantAndIsIdempotent() {
    val first = call("DELETE", menusPath(ScratchDb.ROLE1))
    assertTrue(
        first.status == HttpStatusCode.OK || first.status == HttpStatusCode.NoContent,
        "清空期望 200/204 实得 ${first.status}",
    )
    assertEquals(0, menuIdsOf(call("GET", menusPath(ScratchDb.ROLE1)).body).size)
    val second = call("DELETE", menusPath(ScratchDb.ROLE1))
    assertTrue(
        second.status.value < 500,
        "重复清空不应 5xx 实得 ${second.status}",
    )
  }
}

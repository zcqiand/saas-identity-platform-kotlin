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
import kotlinx.serialization.json.long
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
import saas.identity.entity.SysRoleMenuTable
import saas.identity.entity.TenantMemberRoleTable
import saas.identity.impl.JwtIssuer

/**
 * M00.F03 租户角色 5 op（CT tenant-roles-read/write 形状；nextjs oracle 语义镜像）。 分页 0 基（家族口径，禁 lab 1 基）；404
 * envelope 形状专测；delete 幂等 + 绑定清理。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Suppress("TooManyFunctions")
class TenantRolesApiTest {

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

  /** 统一探针：alice Bearer + JSON body（testApplication 块随 coroutine 关闭，body 块内取）。 */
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
              else -> client.delete(path) { header("Authorization", "Bearer $token") }
            }
        reply = Reply(resp.status, resp.bodyAsText())
      }
    }
    return reply
  }

  private fun rolesBase(): String = "/api/v1/tenants/${ScratchDb.TENANT1}/roles"

  private fun rolePath(roleId: kotlin.uuid.Uuid): String = "${rolesBase()}/$roleId"

  private fun createRoleBody(code: String, name: String) =
      """{"clientId":"${ScratchDb.CLIENT_ID}","roleCode":"$code","roleName":"$name"}"""

  private fun obj(body: String) = Json.parseToJsonElement(body).jsonObject

  // —— M00.F03.I01 角色列表 ——

  /** 0 基 default：不传参 page=0/pageSize=20 回显（家族口径，admin-tenants 同款）。 */
  @Test
  @Fn(["M00.F03.I01"])
  fun listRolesDefaultsPage0Size20() {
    val resp = call("GET", rolesBase())
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(0, o["page"]!!.jsonPrimitive.int)
    assertEquals(20, o["pageSize"]!!.jsonPrimitive.int)
    assertEquals(1, o["total"]!!.jsonPrimitive.long)
    val items = o["items"]!!.jsonArray
    assertEquals(1, items.size)
    val role = items[0].jsonObject
    for (key in
        listOf(
            "id",
            "tenantId",
            "clientId",
            "roleCode",
            "roleName",
            "isPreset",
            "status",
            "createdAt",
            "updatedAt",
        )) {
      assertTrue(role.containsKey(key), "seed role 缺 $key")
    }
    assertEquals(ScratchDb.CLIENT_ID, role["clientId"]!!.jsonPrimitive.content)
    assertTrue(role["isPreset"]!!.jsonPrimitive.content == "true")
  }

  /** 显式分页回显：?page=1&pageSize=2 原值回显且 items.length ≤ 2。 */
  @Test
  @Fn(["M00.F03.I01"])
  fun listRolesExplicitPaginationEchoesOriginalValues() {
    for (i in 1..3) {
      val resp = call("POST", rolesBase(), createRoleBody("ct-page-$i", "分页角色 $i"))
      assertEquals(HttpStatusCode.OK, resp.status)
    }
    val resp = call("GET", "${rolesBase()}?page=1&pageSize=2")
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(1, o["page"]!!.jsonPrimitive.int)
    assertEquals(2, o["pageSize"]!!.jsonPrimitive.int)
    assertEquals(4, o["total"]!!.jsonPrimitive.long)
    assertTrue(o["items"]!!.jsonArray.size <= 2, "items 超页")
    assertEquals(2, o["items"]!!.jsonArray.size)
  }

  // —— M00.F03.I02 创建角色 ——

  @Test
  @Fn(["M00.F03.I02"])
  fun createRolePersistsWithRequiredFields() {
    val resp = call("POST", rolesBase(), createRoleBody("ct-create-1", "创建角色一"))
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    for (key in listOf("id", "tenantId", "roleCode", "roleName")) {
      assertTrue(o.containsKey(key), "创建响应缺 $key")
    }
    assertEquals("ct-create-1", o["roleCode"]!!.jsonPrimitive.content)
    assertEquals(ScratchDb.TENANT1.toString(), o["tenantId"]!!.jsonPrimitive.content)
    assertEquals("false", o["isPreset"]!!.jsonPrimitive.content)
    assertEquals("1", o["status"]!!.jsonPrimitive.content)
    // 落库可查
    val fetched = call("GET", rolePath(kotlin.uuid.Uuid.parse(o["id"]!!.jsonPrimitive.content)))
    assertEquals(HttpStatusCode.OK, fetched.status)
    assertEquals("ct-create-1", obj(fetched.body)["roleCode"]!!.jsonPrimitive.content)
  }

  @Test
  @Fn(["M00.F03.I02"])
  fun createRoleTwiceYieldsDistinctIds() {
    val first = obj(call("POST", rolesBase(), createRoleBody("ct-dup-a", "角色A")).body)
    val second = obj(call("POST", rolesBase(), createRoleBody("ct-dup-b", "角色B")).body)
    assertTrue(first["id"]!!.jsonPrimitive.content != second["id"]!!.jsonPrimitive.content)
  }

  /** 空 body → 400（生成区 validate/反序列化路径，envelope 形状专测）。 */
  @Test
  @Fn(["M00.F03.I02"])
  fun createRoleEmptyBodyIs400Envelope() {
    val resp = call("POST", rolesBase(), "{}")
    assertEquals(HttpStatusCode.BadRequest, resp.status)
    val o = obj(resp.body)
    assertTrue(o.containsKey("code") && o.containsKey("message"), "400 envelope 形状缺字段")
  }

  // —— M00.F03.I03 角色详情 ——

  @Test
  @Fn(["M00.F03.I03"])
  fun getRoleByIdEchoesIdAndFields() {
    val resp = call("GET", rolePath(ScratchDb.ROLE1))
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(ScratchDb.ROLE1.toString(), o["id"]!!.jsonPrimitive.content)
    assertEquals(ScratchDb.TENANT1.toString(), o["tenantId"]!!.jsonPrimitive.content)
    assertEquals("admin", o["roleCode"]!!.jsonPrimitive.content)
  }

  @Test
  @Fn(["M00.F03.I03"])
  fun getRoleUnknownIs404Envelope() {
    val resp = call("GET", "/api/v1/tenants/${ScratchDb.TENANT1}/roles/$DEAD_ROLE_ID")
    assertEquals(HttpStatusCode.NotFound, resp.status)
    val o = obj(resp.body)
    assertEquals("NOT_FOUND", o["code"]!!.jsonPrimitive.content)
    assertTrue(o.containsKey("message"))
  }

  // —— M00.F03.I04 更新角色 ——

  @Test
  @Fn(["M00.F03.I04"])
  fun patchRoleUpdatesRoleNameAndPersists() {
    val resp =
        call(
            "PATCH",
            rolePath(ScratchDb.ROLE1),
            """{"roleName":"改名后的角色"}""",
        )
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertTrue(o.containsKey("updatedAt"), "patch 响应 updatedAt 必填")
    assertEquals("改名后的角色", o["roleName"]!!.jsonPrimitive.content)
    val fetched = call("GET", rolePath(ScratchDb.ROLE1))
    assertEquals("改名后的角色", obj(fetched.body)["roleName"]!!.jsonPrimitive.content)
  }

  @Test
  @Fn(["M00.F03.I04"])
  fun patchRoleUnknownIs404() {
    val resp =
        call(
            "PATCH",
            "/api/v1/tenants/${ScratchDb.TENANT1}/roles/$DEAD_ROLE_ID",
            """{"roleName":"noop"}""",
        )
    assertEquals(HttpStatusCode.NotFound, resp.status)
    assertEquals("NOT_FOUND", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M00.F03.I05 删除角色 ——

  @Test
  @Fn(["M00.F03.I05"])
  fun deleteRoleFirstSucceedsRepeatIs404() {
    val created = obj(call("POST", rolesBase(), createRoleBody("ct-del-1", "待删角色")).body)
    val roleId = kotlin.uuid.Uuid.parse(created["id"]!!.jsonPrimitive.content)
    val first = call("DELETE", rolePath(roleId))
    assertTrue(
        first.status == HttpStatusCode.OK || first.status == HttpStatusCode.NoContent,
        "首删期望 200/204 实得 ${first.status}",
    )
    val second = call("DELETE", rolePath(roleId))
    assertEquals(HttpStatusCode.NotFound, second.status)
    // 列表 total 复原（seed 1 行）
    val list = obj(call("GET", rolesBase()).body)
    assertEquals(1, list["total"]!!.jsonPrimitive.long)
  }

  /** 删除角色连带清理：成员角色绑定 + 角色菜单授权一并清（shared I05 语义）。 */
  @Test
  @Fn(["M00.F03.I05"])
  fun deleteRoleClearsMemberBindingsAndMenuGrants() {
    // seed：MEMBER1→ROLE1 绑定 + ROLE1 三条菜单授权
    assertEquals(3, roleMenuCount())
    assertEquals(1, memberRoleCount())
    val resp = call("DELETE", rolePath(ScratchDb.ROLE1))
    assertTrue(
        resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.NoContent,
        "删 seed 角色期望 200/204 实得 ${resp.status}",
    )
    assertEquals(0, roleMenuCount())
    assertEquals(0, memberRoleCount())
    assertEquals(HttpStatusCode.NotFound, call("GET", rolePath(ScratchDb.ROLE1)).status)
  }

  // —— tenant 归属守卫（nextjs verifyPathTenant 镜像，fix round 1 人裁）——

  /** alice token（tenant_id=TENANT1）打 TENANT2 路径 → 401；同租户路径守卫不误伤（200）。 */
  @Test
  @Fn(["M00.F03.I01"])
  fun tenantGuardBlocksForeignTenantPath() {
    val foreign = call("GET", "/api/v1/tenants/${ScratchDb.TENANT2}/roles")
    assertEquals(HttpStatusCode.Unauthorized, foreign.status)
    assertTrue(
        obj(foreign.body).containsKey("message"),
        "401 应带 message（family 401 envelope 形状）",
    )
    assertEquals(HttpStatusCode.OK, call("GET", rolesBase()).status)
  }

  private fun roleMenuCount(): Long = runBlocking {
    suspendTransaction(db) { SysRoleMenuTable.selectAll().count() }
  }

  private fun memberRoleCount(): Long = runBlocking {
    suspendTransaction(db) { TenantMemberRoleTable.selectAll().count() }
  }

  companion object {
    const val DEAD_ROLE_ID = "00000000-0000-0000-0000-00000000dead"
  }
}

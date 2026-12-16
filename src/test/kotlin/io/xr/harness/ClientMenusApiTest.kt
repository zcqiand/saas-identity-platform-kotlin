package io.xr.harness

import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import saas.identity.entity.SysMenuTable
import saas.identity.entity.SysRoleMenuTable
import saas.identity.impl.JwtIssuer

/**
 * M04.F04 菜单管理 7 op（CT client-menus-write I50-I56/I66；nextjs clients/[clientId]/menus oracle
 * 语义镜像，域切片批 Task 4 REQ-2026-046）。 平台域守卫：7 op 全部 requireBearer 首行——nextjs verifyPathTenant(null)
 * 镜像（JWT 在场即放行，不比对 tenant_id，T3 AdminClients 同款）。 寻址契约：path {clientId} 接受 UUID 或 app code（nextjs
 * client-resolver resolveClientRow 镜像——UUID 形态按 oauth_client.id 匹配，否则按 client_id 列匹配），sys_menu
 * 查询用解析行的 client_id 列值； {menuId} 按 sys_menu.id UUID 寻址。 列表=扁平数组（前端按 parentId 自构树），排序 sortOrder asc
 * / title asc；type smallint 映射 directory=1/menu=2/button=3；status 落库 smallint、响应数字透传（契约
 * int32，禁字符串化）。 create 缺省 parentId=零值 sentinel / sortOrder=0 / status=1；patch 只动显式字段（全 null
 * 短路回读）；delete 幂等 （重复 404）+ 级联清子菜单与角色菜单授权（shared FK ON DELETE CASCADE 拓扑镜像，Exposed 无 FK 声明故手工清）；
 * reorder 按数组下标写 sortOrder 并回该 app 全部菜单；parent null → 顶级零值 sentinel。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Suppress("TooManyFunctions")
class ClientMenusApiTest {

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

  /** 带 Bearer 探针（客户端菜单面全 op）。 */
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
              "PUT" ->
                  client.put(path) {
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
              else -> throw IllegalArgumentException("unsupported method $method")
            }
        reply = Reply(resp.status, resp.bodyAsText())
      }
    }
    return reply
  }

  /** scratch 种子 saas-console 的 oauth_client.id（UUID 形态寻址分叉用）。 */
  private val consoleClientUuid = "88888888-8888-8888-8888-888888888888"

  private fun menusPath(clientId: String): String = "/api/v1/clients/$clientId/menus"

  private fun menuPath(clientId: String, menuId: String): String = "${menusPath(clientId)}/$menuId"

  private fun obj(body: String) = Json.parseToJsonElement(body).jsonObject

  private fun arr(body: String) = Json.parseToJsonElement(body).jsonArray

  /** 建一条菜单并回 id（reorder/parent/delete 用例的自建行，不碰 seed 行）。 */
  private fun createMenu(
      title: String,
      parentId: String? = null,
      extra: String = "",
  ): String {
    val parentField = parentId?.let { """"parentId":"$it",""" } ?: ""
    val resp =
        call(
            "POST",
            menusPath(ScratchDb.CLIENT_ID),
            """{"title":"$title","type":"menu",${parentField}"path":"/ct"$extra}""",
        )
    assertTrue(
        resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.Created,
        "建 menu 期望 200/201 实得 ${resp.status} body=${resp.body}",
    )
    return obj(resp.body)["id"]!!.jsonPrimitive.content
  }

  // —— M04.F04.I01 菜单列表（CT I50） ——

  /** code 寻址：扁平数组 + 种子行齐 + 排序（sortOrder asc）+ 行骨架 + type 枚举 / status 数字。 */
  @Test
  @Fn(["M04.F04.I01"])
  fun listMenusByClientIdCodeReturnsSeedRows() {
    val resp = call("GET", menusPath(ScratchDb.CLIENT_ID))
    assertEquals(HttpStatusCode.OK, resp.status)
    val items = arr(resp.body)
    assertEquals(3, items.size, "saas-console 种子菜单应三条（root/child/orphan）: ${resp.body}")
    val titles = items.map { it.jsonObject["title"]!!.jsonPrimitive.content }
    assertTrue(
        titles.containsAll(listOf("工作台", "数据看板", "孤儿页")),
        "列表应含种子三行: $titles",
    )
    // 排序 sortOrder asc（0 孤儿页 / 1 工作台 / 2 数据看板）
    val sortOrders = items.map { it.jsonObject["sortOrder"]!!.jsonPrimitive.int }
    assertEquals(listOf(0, 1, 2), sortOrders, "列表应按 sortOrder asc 排: $sortOrders")
    val first = items[0].jsonObject
    for (key in
        listOf("id", "clientId", "parentId", "title", "type", "sortOrder", "status", "createdAt")) {
      assertTrue(first.containsKey(key), "menu 行缺 $key: $first")
    }
    assertEquals("saas-console", first["clientId"]!!.jsonPrimitive.content)
    // type 枚举串（契约 SSOT SysMenuType）+ status smallint 数字透传（禁字符串化）
    val types = items.map { it.jsonObject["type"]!!.jsonPrimitive.content }
    assertTrue(types.all { it in setOf("directory", "menu", "button") }, "type 须枚举串: $types")
    assertEquals(
        "directory",
        items[1].jsonObject["type"]!!.jsonPrimitive.content,
        "工作台 type=1 → directory",
    )
    assertTrue(items[0].jsonObject["status"]!!.jsonPrimitive.int in setOf(0, 1), "status 须数字")
  }

  /** UUID 寻址分叉：path 传 oauth_client.id 同样解析（resolveClientRow 镜像），行集与 code 寻址一致。 */
  @Test
  @Fn(["M04.F04.I01"])
  fun listMenusByClientUuidResolvesSameSet() {
    val resp = call("GET", menusPath(consoleClientUuid))
    assertEquals(HttpStatusCode.OK, resp.status)
    assertEquals(3, arr(resp.body).size, "UUID 寻址应解析到 saas-console 同一行集: ${resp.body}")
  }

  /** 未知 app → 404 + NOT_FOUND envelope（oracle "App not found"）。 */
  @Test
  @Fn(["M04.F04.I01"])
  fun listMenusUnknownAppIs404() {
    val resp = call("GET", menusPath("no-such-app"))
    assertEquals(HttpStatusCode.NotFound, resp.status)
    assertEquals("NOT_FOUND", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  /** 平台域守卫：无 Bearer → 401 + INVALID_CREDENTIALS 信封（verifyPathTenant(null) 镜像）。 */
  @Test
  @Fn(["M04.F04.I01"])
  fun listMenusNoBearerIs401() {
    val resp = callAnon("GET", menusPath(ScratchDb.CLIENT_ID))
    assertEquals(HttpStatusCode.Unauthorized, resp.status)
    assertEquals("INVALID_CREDENTIALS", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M04.F04.I02 创建菜单（CT I51 A+B） ——

  /** 创建 → 200/201 + 行骨架 + 缺省镜像 oracle：parentId 零值 sentinel / sortOrder 0 / status 1。 */
  @Test
  @Fn(["M04.F04.I02"])
  fun createMenuReturnsRowWithDefaults() {
    val resp =
        call(
            "POST",
            menusPath(ScratchDb.CLIENT_ID),
            """{"title":"contract-test alpha","type":"menu"}""",
        )
    assertTrue(
        resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.Created,
        "create 期望 200/201 实得 ${resp.status} body=${resp.body}",
    )
    val o = obj(resp.body)
    assertEquals("saas-console", o["clientId"]!!.jsonPrimitive.content)
    assertEquals("contract-test alpha", o["title"]!!.jsonPrimitive.content)
    assertEquals("menu", o["type"]!!.jsonPrimitive.content)
    assertEquals(1, o["status"]!!.jsonPrimitive.int, "create 缺省 status=1（active 立即可用）")
    assertEquals(0, o["sortOrder"]!!.jsonPrimitive.int, "create 缺省 sortOrder=0")
    assertEquals(
        ScratchDb.ZERO_UUID.toString(),
        o["parentId"]!!.jsonPrimitive.content,
        "create 缺省 parentId=零值 sentinel（顶级）",
    )
    for (key in listOf("id", "createdAt")) {
      assertTrue(o.containsKey(key), "create 行缺 $key: $o")
    }
    // 回读：GET 新 menu 200（CT I51 同款验证面）
    val id = o["id"]!!.jsonPrimitive.content
    val back = call("GET", menuPath(ScratchDb.CLIENT_ID, id))
    assertEquals(HttpStatusCode.OK, back.status)
    assertEquals(id, obj(back.body)["id"]!!.jsonPrimitive.content)
  }

  /** 显式字段全落：parentId 挂 seed root + path/component/perms/icon/sortOrder 回显（契约面含 component/perms）。 */
  @Test
  @Fn(["M04.F04.I02"])
  fun createMenuExplicitFieldsRoundTrip() {
    val resp =
        call(
            "POST",
            menusPath(ScratchDb.CLIENT_ID),
            """{"title":"contract-test full","type":"button",""" +
                """"parentId":"${ScratchDb.MENU_ROOT}","path":"/full","component":"FullPage",""" +
                """"perms":"menu:full","icon":"i-full","sortOrder":7}""",
        )
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals("button", o["type"]!!.jsonPrimitive.content)
    assertEquals(ScratchDb.MENU_ROOT.toString(), o["parentId"]!!.jsonPrimitive.content)
    assertEquals("/full", o["path"]!!.jsonPrimitive.content)
    assertEquals("FullPage", o["component"]!!.jsonPrimitive.content)
    assertEquals("menu:full", o["perms"]!!.jsonPrimitive.content)
    assertEquals("i-full", o["icon"]!!.jsonPrimitive.content)
    assertEquals(7, o["sortOrder"]!!.jsonPrimitive.int)
  }

  /** 空 body → 400（生成区 validate 面，impl 不重复造校验）。 */
  @Test
  @Fn(["M04.F04.I02"])
  fun createMenuEmptyBodyIs400() {
    val resp = call("POST", menusPath(ScratchDb.CLIENT_ID), "{}")
    assertEquals(HttpStatusCode.BadRequest, resp.status)
    assertEquals("BAD_REQUEST", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  /** 未知 app 上建菜单 → 404（create 同样过 client 解析守卫）。 */
  @Test
  @Fn(["M04.F04.I02"])
  fun createMenuUnknownAppIs404() {
    val resp =
        call(
            "POST",
            menusPath("no-such-app"),
            """{"title":"contract-test ghost","type":"menu"}""",
        )
    assertEquals(HttpStatusCode.NotFound, resp.status)
    assertEquals("NOT_FOUND", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M04.F04.I03 菜单详情（CT I52） ——

  /** 种子行直取：200 + id/title/type 回读（type=1 → directory）。 */
  @Test
  @Fn(["M04.F04.I03"])
  fun getMenuSeedRootReturns200() {
    val resp = call("GET", menuPath(ScratchDb.CLIENT_ID, ScratchDb.MENU_ROOT.toString()))
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(ScratchDb.MENU_ROOT.toString(), o["id"]!!.jsonPrimitive.content)
    assertEquals("工作台", o["title"]!!.jsonPrimitive.content)
    assertEquals("directory", o["type"]!!.jsonPrimitive.content)
  }

  // —— I66 404 envelope（CT I66 前端 catch 分支依赖） ——

  /** 不存在 menuId → 404 + envelope 形状（code=NOT_FOUND + message 有人读）。 */
  @Test
  @Fn(["M04.F04.I03"])
  fun getMenuUnknownIs404Envelope() {
    val resp = call("GET", menuPath(ScratchDb.CLIENT_ID, DEAD_MENU_ID))
    assertEquals(HttpStatusCode.NotFound, resp.status)
    val o = obj(resp.body)
    assertEquals("NOT_FOUND", o["code"]!!.jsonPrimitive.content)
    assertTrue(o["message"]!!.jsonPrimitive.content.isNotEmpty(), "404 envelope message 必填")
  }

  // —— M04.F04.I04 更新菜单（CT I53） ——

  /** PATCH title → 200 + title 已改 + status 不受牵连（sys_menu 无 updatedAt 列，契约行不回 updatedAt）。 */
  @Test
  @Fn(["M04.F04.I04"])
  fun patchMenuTitleReturnsUpdatedRow() {
    val resp =
        call(
            "PATCH",
            menuPath(ScratchDb.CLIENT_ID, ScratchDb.MENU_ROOT.toString()),
            """{"title":"renamed-menu"}""",
        )
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals("renamed-menu", o["title"]!!.jsonPrimitive.content)
    assertEquals(ScratchDb.MENU_ROOT.toString(), o["id"]!!.jsonPrimitive.content)
    assertEquals(1, o["status"]!!.jsonPrimitive.int, "patch title 不得牵连 status")
  }

  /** patch 只动显式字段：sortOrder=9 落列、title 原样；全 null 短路回读现行行（oracle 同分支）。 */
  @Test
  @Fn(["M04.F04.I04"])
  fun patchMenuTouchesOnlyExplicitFields() {
    val resp =
        call(
            "PATCH",
            menuPath(ScratchDb.CLIENT_ID, ScratchDb.MENU_ROOT.toString()),
            """{"sortOrder":9}""",
        )
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(9, o["sortOrder"]!!.jsonPrimitive.int)
    assertEquals("工作台", o["title"]!!.jsonPrimitive.content, "未显式字段不得漂移")
    val noop = call("PATCH", menuPath(ScratchDb.CLIENT_ID, ScratchDb.MENU_ROOT.toString()), "{}")
    assertEquals(HttpStatusCode.OK, noop.status)
    assertEquals("工作台", obj(noop.body)["title"]!!.jsonPrimitive.content)
  }

  /** status 往返 smallint 数字透传（1→0→1，契约 int32，禁字符串化）。 */
  @Test
  @Fn(["M04.F04.I04"])
  fun patchMenuStatusRoundTrip() {
    val off =
        call(
            "PATCH",
            menuPath(ScratchDb.CLIENT_ID, ScratchDb.MENU_ROOT.toString()),
            """{"status":0}""",
        )
    assertEquals(HttpStatusCode.OK, off.status)
    assertEquals(0, obj(off.body)["status"]!!.jsonPrimitive.int)
    val on =
        call(
            "PATCH",
            menuPath(ScratchDb.CLIENT_ID, ScratchDb.MENU_ROOT.toString()),
            """{"status":1}""",
        )
    assertEquals(HttpStatusCode.OK, on.status)
    assertEquals(1, obj(on.body)["status"]!!.jsonPrimitive.int)
  }

  // —— M04.F04.I05 删除菜单（CT I54） ——

  /** 首删 204/200、重复删 404（幂等）；级联清子菜单 + 角色菜单授权（shared FK cascade 镜像）。 */
  @Test
  @Fn(["M04.F04.I05"])
  fun deleteMenuCascadesChildrenAndRoleGrants() {
    val parent = createMenu("ct-del-parent")
    val child = createMenu("ct-del-child", parentId = parent)
    // 直插角色菜单授权行（父+子各一），级联清断言用
    grantRoleMenu(parent)
    grantRoleMenu(child)
    val first = call("DELETE", menuPath(ScratchDb.CLIENT_ID, parent))
    assertTrue(
        first.status == HttpStatusCode.OK || first.status == HttpStatusCode.NoContent,
        "首删期望 200/204 实得 ${first.status}",
    )
    assertEquals(
        HttpStatusCode.NotFound,
        call("DELETE", menuPath(ScratchDb.CLIENT_ID, parent)).status,
    )
    assertEquals(HttpStatusCode.NotFound, call("GET", menuPath(ScratchDb.CLIENT_ID, parent)).status)
    assertEquals(
        HttpStatusCode.NotFound,
        call("GET", menuPath(ScratchDb.CLIENT_ID, child)).status,
        "子菜单应随父级联清（shared FK ON DELETE CASCADE 镜像）",
    )
    assertEquals(0, roleGrantCount(parent), "父级角色授权应级联清")
    assertEquals(0, roleGrantCount(child), "子级角色授权应级联清")
  }

  /** 删除未知 menuId → 404（幂等契约的另一面）。 */
  @Test
  @Fn(["M04.F04.I05"])
  fun deleteUnknownMenuIs404() {
    val resp = call("DELETE", menuPath(ScratchDb.CLIENT_ID, DEAD_MENU_ID))
    assertEquals(HttpStatusCode.NotFound, resp.status)
  }

  // —— M04.F04.I06 同级排序（CT I55） ——

  /** reorder 按数组下标写 sortOrder（B 提到 A 前）→ 200 + Menu[] + 新顺序可回读。 */
  @Test
  @Fn(["M04.F04.I06"])
  fun reorderMenusWritesIndexSortOrderAndReturnsList() {
    val a = createMenu("ct-re-a")
    val b = createMenu("ct-re-b")
    val resp =
        call(
            "PUT",
            menuPath(ScratchDb.CLIENT_ID, b) + "/reorder",
            """{"orderedMenuIds":["$b","$a"]}""",
        )
    assertEquals(HttpStatusCode.OK, resp.status)
    val items = arr(resp.body)
    assertTrue(items.size >= 2, "reorder 应回该 app 全部菜单: ${resp.body}")
    val byId = items.associate { it.jsonObject["id"]!!.jsonPrimitive.content to it.jsonObject }
    assertEquals(0, byId[b]!!["sortOrder"]!!.jsonPrimitive.int, "B 应落 sortOrder=0")
    assertEquals(1, byId[a]!!["sortOrder"]!!.jsonPrimitive.int, "A 应落 sortOrder=1")
    // 种子行不受牵连（reorder 只动 orderedMenuIds 里的行）
    assertEquals(
        1,
        byId[ScratchDb.MENU_ROOT.toString()]!!["sortOrder"]!!.jsonPrimitive.int,
        "种子 root sortOrder 不得漂移",
    )
  }

  /** reorder 坏 UUID 数组元素 → 400（oracle zod uuid 校验镜像）。 */
  @Test
  @Fn(["M04.F04.I06"])
  fun reorderMenusInvalidIdIs400() {
    val resp =
        call(
            "PUT",
            menuPath(ScratchDb.CLIENT_ID, ScratchDb.MENU_ROOT.toString()) + "/reorder",
            """{"orderedMenuIds":["not-a-uuid"]}""",
        )
    assertEquals(HttpStatusCode.BadRequest, resp.status)
    assertEquals("BAD_REQUEST", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— M04.F04.I07 切换父级（CT I56） ——

  /** B 挂到 seed root 下 → 200 + parentId 回带；parentId null → 顶级零值 sentinel（oracle moveTo 镜像）。 */
  @Test
  @Fn(["M04.F04.I07"])
  fun moveMenuUnderParentAndBackToTop() {
    val b = createMenu("ct-move-b")
    val under =
        call(
            "PATCH",
            menuPath(ScratchDb.CLIENT_ID, b) + "/parent",
            """{"parentId":"${ScratchDb.MENU_ROOT}"}""",
        )
    assertEquals(HttpStatusCode.OK, under.status)
    assertEquals(
        ScratchDb.MENU_ROOT.toString(),
        obj(under.body)["parentId"]!!.jsonPrimitive.content,
        "moveTo 后 parentId 应回带目标父",
    )
    val top = call("PATCH", menuPath(ScratchDb.CLIENT_ID, b) + "/parent", """{"parentId":null}""")
    assertEquals(HttpStatusCode.OK, top.status)
    assertEquals(
        ScratchDb.ZERO_UUID.toString(),
        obj(top.body)["parentId"]!!.jsonPrimitive.content,
        "parentId null → 顶级零值 sentinel",
    )
  }

  /** moveTo 坏 parentId UUID → 400（oracle zod uuid 校验镜像）。 */
  @Test
  @Fn(["M04.F04.I07"])
  fun moveMenuInvalidParentIs400() {
    val resp =
        call(
            "PATCH",
            menuPath(ScratchDb.CLIENT_ID, ScratchDb.MENU_ROOT.toString()) + "/parent",
            """{"parentId":"not-a-uuid"}""",
        )
    assertEquals(HttpStatusCode.BadRequest, resp.status)
    assertEquals("BAD_REQUEST", obj(resp.body)["code"]!!.jsonPrimitive.content)
  }

  // —— 夹具/盘面小件 ——

  /** 直插一条角色菜单授权行（delete 级联清断言用）。 */
  private fun grantRoleMenu(menuId: String) = runBlocking {
    suspendTransaction(db) {
      SysRoleMenuTable.insert {
        it[roleId] = ScratchDb.ROLE1
        it[SysRoleMenuTable.menuId] = kotlin.uuid.Uuid.parse(menuId)
      }
    }
  }

  private fun roleGrantCount(menuId: String): Int = runBlocking {
    suspendTransaction(db) {
      SysRoleMenuTable.selectAll()
          .where { SysRoleMenuTable.menuId eq kotlin.uuid.Uuid.parse(menuId) }
          .toList()
          .size
    }
  }

  /** 盘面对账小件（级联清后孤儿行计数归零的直查面）。 */
  @Suppress("unused")
  private fun menuCountFor(clientId: String): Int = runBlocking {
    suspendTransaction(db) {
      SysMenuTable.selectAll().where { SysMenuTable.clientId eq clientId }.toList().size
    }
  }

  private companion object {
    /** CT 同款死寻址（sys_menu.id 上不可能存在的串）。 */
    const val DEAD_MENU_ID = "00000000-0000-0000-0000-00000000dead"
  }
}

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
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.jetbrains.exposed.v1.core.and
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
import saas.identity.entity.SysRoleTable
import saas.identity.entity.SysUserTable
import saas.identity.entity.TenantMemberRoleTable
import saas.identity.entity.TenantMemberTable
import saas.identity.impl.JwtIssuer

/**
 * M00.F02 租户成员 6 op + M01.F02.I01 分配角色（CT tenant-members-read/write 形状；fastapi members_impl 镜像 =
 * springboot TenantMembersController 语义）。0 基分页（家族口径，禁 lab 1 基）；5.13-① 回归钉（PATCH body 只含 status →
 * 200 且状态不变，契约外字段忽略）；5.59 D-2 回归钉（password 7 字符 → 400）；delete 幂等（首删 200/204、重复删 404）； sys_user
 * 跨租户共享（只断 membership，user 行保留）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Suppress("TooManyFunctions")
class TenantMembersApiTest {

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
              "PUT" ->
                  client.put(path) {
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

  private fun membersBase(): String = "/api/v1/tenants/${ScratchDb.TENANT1}/members"

  private fun memberPath(userId: kotlin.uuid.Uuid): String = "${membersBase()}/$userId"

  private fun createBody(username: String, email: String) =
      """{"username":"$username","email":"$email","password":"dev-password-123"}"""

  private fun obj(body: String) = Json.parseToJsonElement(body).jsonObject

  /** 建一个成员并返回 user id（可反复打的写断言用）。 */
  private fun createMember(tag: String): kotlin.uuid.Uuid {
    val resp = call("POST", membersBase(), createBody("ct-m-$tag", "ct-m-$tag@test.io"))
    assertTrue(
        resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.Created,
        "建成员期望 200/201 实得 ${resp.status} body=${resp.body}",
    )
    return kotlin.uuid.Uuid.parse(obj(resp.body)["id"]!!.jsonPrimitive.content)
  }

  // —— M00.F02.I01 成员列表 ——

  /** 0 基 default：不传参 page=0/pageSize=20 回显（家族口径）。 */
  @Test
  @Fn(["M00.F02.I01"])
  fun listMembersDefaultsPage0Size20() {
    val resp = call("GET", membersBase())
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(0, o["page"]!!.jsonPrimitive.int)
    assertEquals(20, o["pageSize"]!!.jsonPrimitive.int)
    assertEquals(1, o["total"]!!.jsonPrimitive.long)
    val items = o["items"]!!.jsonArray
    assertEquals(1, items.size)
    val member = items[0].jsonObject
    for (key in
        listOf(
            "id",
            "tenantId",
            "username",
            "email",
            "status",
            "roleIds",
            "createdAt",
            "updatedAt",
        )) {
      assertTrue(member.containsKey(key), "seed member 缺 $key")
    }
    assertEquals(ScratchDb.ALICE.toString(), member["id"]!!.jsonPrimitive.content)
    assertEquals("alice", member["username"]!!.jsonPrimitive.content)
    assertEquals("active", member["status"]!!.jsonPrimitive.content)
    val roleIds = member["roleIds"]!!.jsonArray
    assertTrue(roleIds.map { it.jsonPrimitive.content }.contains(ScratchDb.ROLE1.toString()))
  }

  /** 显式分页回显：?page=1&pageSize=2 原值回显且 items.length=2。 */
  @Test
  @Fn(["M00.F02.I01"])
  fun listMembersExplicitPaginationEchoesOriginalValues() {
    for (i in 1..3) {
      val resp = call("POST", membersBase(), createBody("ct-page-$i", "ct-page-$i@test.io"))
      assertTrue(
          resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.Created,
          "建成员期望 200/201 实得 ${resp.status}",
      )
    }
    val resp = call("GET", "${membersBase()}?page=1&pageSize=2")
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(1, o["page"]!!.jsonPrimitive.int)
    assertEquals(2, o["pageSize"]!!.jsonPrimitive.int)
    assertEquals(4, o["total"]!!.jsonPrimitive.long)
    assertEquals(2, o["items"]!!.jsonArray.size)
  }

  /** ?status= 过滤：invited 直插成员行只被 ?status=invited 命中，active 集不含（I71 契约面）。 */
  @Test
  @Fn(["M00.F02.I01"])
  fun listMembersStatusFilterSplitsActiveAndInvited() {
    insertInvitedCharlieMember()
    val invited = obj(call("GET", "${membersBase()}?status=invited").body)
    assertEquals(1, invited["total"]!!.jsonPrimitive.long)
    assertEquals(
        "charlie",
        invited["items"]!!.jsonArray[0].jsonObject["username"]!!.jsonPrimitive.content,
    )
    val active = obj(call("GET", "${membersBase()}?status=active").body)
    assertEquals(1, active["total"]!!.jsonPrimitive.long)
    val activeUsernames =
        active["items"]!!.jsonArray.map { it.jsonObject["username"]!!.jsonPrimitive.content }
    assertTrue(!activeUsernames.contains("charlie"), "active 过滤不应含 invited 成员")
    assertEquals("alice", activeUsernames[0])
  }

  // —— tenant 归属守卫（nextjs verifyPathTenant 镜像，T1 fix round 1 人裁统一模式）——

  /** alice token（tenant_id=TENANT1）打 TENANT2 路径 → 401；同租户路径守卫不误伤（200）。 */
  @Test
  @Fn(["M00.F02.I01"])
  fun tenantGuardBlocksForeignTenantMembersPath() {
    val foreign = call("GET", "/api/v1/tenants/${ScratchDb.TENANT2}/members")
    assertEquals(HttpStatusCode.Unauthorized, foreign.status)
    assertTrue(
        obj(foreign.body).containsKey("message"),
        "401 应带 message（family 401 envelope 形状）",
    )
    assertEquals(HttpStatusCode.OK, call("GET", membersBase()).status)
  }

  // —— M00.F02.I03 成员详情 ——

  @Test
  @Fn(["M00.F02.I03"])
  fun getMemberEchoesSeedAliceWithRoleIds() {
    val resp = call("GET", memberPath(ScratchDb.ALICE))
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertEquals(ScratchDb.ALICE.toString(), o["id"]!!.jsonPrimitive.content)
    assertEquals(ScratchDb.TENANT1.toString(), o["tenantId"]!!.jsonPrimitive.content)
    assertEquals("alice", o["username"]!!.jsonPrimitive.content)
    val roleIds = o["roleIds"]!!.jsonArray
    assertTrue(roleIds.map { it.jsonPrimitive.content }.contains(ScratchDb.ROLE1.toString()))
  }

  @Test
  @Fn(["M00.F02.I03"])
  fun getMemberUnknownIs404Envelope() {
    val resp = call("GET", memberPath(DEAD_USER_ID))
    assertEquals(HttpStatusCode.NotFound, resp.status)
    val o = obj(resp.body)
    assertEquals("NOT_FOUND", o["code"]!!.jsonPrimitive.content)
    assertTrue(o.containsKey("message"))
  }

  // —— M00.F02.I02 创建成员 ——

  @Test
  @Fn(["M00.F02.I02"])
  fun createMemberPersistsNewUserAndMembership() {
    val resp = call("POST", membersBase(), createBody("ct-create-1", "ct-create-1@test.io"))
    assertTrue(
        resp.status == HttpStatusCode.OK || resp.status == HttpStatusCode.Created,
        "创建成员期望 200/201 实得 ${resp.status} body=${resp.body}",
    )
    val o = obj(resp.body)
    for (key in
        listOf(
            "id",
            "tenantId",
            "username",
            "email",
            "status",
            "roleIds",
            "createdAt",
            "updatedAt",
        )) {
      assertTrue(o.containsKey(key), "创建响应缺 $key")
    }
    assertEquals(ScratchDb.TENANT1.toString(), o["tenantId"]!!.jsonPrimitive.content)
    assertEquals("ct-create-1", o["username"]!!.jsonPrimitive.content)
    assertEquals("active", o["status"]!!.jsonPrimitive.content)
    assertEquals(0, o["roleIds"]!!.jsonArray.size)
    // 落库可查（新挂成员立即可读）
    val userId = kotlin.uuid.Uuid.parse(o["id"]!!.jsonPrimitive.content)
    val fetched = call("GET", memberPath(userId))
    assertEquals(HttpStatusCode.OK, fetched.status)
    assertEquals("ct-create-1", obj(fetched.body)["username"]!!.jsonPrimitive.content)
  }

  @Test
  @Fn(["M00.F02.I02"])
  fun createMemberTwiceDistinctUsernamesYieldsDistinctIds() {
    val first = obj(call("POST", membersBase(), createBody("ct-dup-a", "ct-dup-a@test.io")).body)
    val second = obj(call("POST", membersBase(), createBody("ct-dup-b", "ct-dup-b@test.io")).body)
    assertTrue(first["id"]!!.jsonPrimitive.content != second["id"]!!.jsonPrimitive.content)
  }

  /** 空 body → 400（生成区 validate/反序列化路径，envelope 形状专测；CT I69）。 */
  @Test
  @Fn(["M00.F02.I02"])
  fun createMemberEmptyBodyIs400Envelope() {
    val resp = call("POST", membersBase(), "{}")
    assertEquals(HttpStatusCode.BadRequest, resp.status)
    val o = obj(resp.body)
    assertTrue(o.containsKey("code") && o.containsKey("message"), "400 envelope 形状缺字段")
  }

  /** 5.59 D-2 回归钉：password 6 字符（"short7"）< minLength(8) → 400（生成区 validate 挡，impl 不重复校验）。 */
  @Test
  @Fn(["M00.F02.I02"])
  fun createMemberShortPasswordIs400() {
    val resp =
        call(
            "POST",
            membersBase(),
            """{"username":"ct-pw-short","email":"ct-pw-short@test.io","password":"short7"}""",
        )
    assertEquals(HttpStatusCode.BadRequest, resp.status)
  }

  /** email 缺失 → 400（fastapi「username and email are required」镜像；springboot 参照）。 */
  @Test
  @Fn(["M00.F02.I02"])
  fun createMemberMissingEmailIs400() {
    val resp =
        call("POST", membersBase(), """{"username":"ct-no-email","password":"dev-password-123"}""")
    assertEquals(HttpStatusCode.BadRequest, resp.status)
  }

  /**
   * Minor-3 回归钉（评审 fix round 1）：username 撞 A 且 email 撞 B（or 查询双命中两行）→ 400 非 500—— Flow.singleOrNull
   * 遇多元素抛 IllegalStateException=500，oracle（fastapi 约束撞）语义是 400。
   */
  @Test
  @Fn(["M00.F02.I02"])
  fun createMemberCrossCollisionUsernameAndEmailIs400() {
    call("POST", membersBase(), createBody("ct-x-user", "ct-x-a@test.io"))
    call("POST", membersBase(), createBody("ct-x-other", "ct-x-b@test.io"))
    val resp = call("POST", membersBase(), createBody("ct-x-user", "ct-x-b@test.io"))
    assertEquals(HttpStatusCode.BadRequest, resp.status)
    val o = obj(resp.body)
    assertTrue(o.containsKey("code") && o.containsKey("message"), "400 envelope 形状缺字段")
  }

  // —— M00.F02.I04 更新成员 ——

  @Test
  @Fn(["M00.F02.I04"])
  fun patchMemberUpdatesEmailAndEchoesUpdatedAt() {
    val userId = createMember("patch")
    val resp = call("PATCH", memberPath(userId), """{"email":"patched@test.io"}""")
    assertEquals(HttpStatusCode.OK, resp.status)
    val o = obj(resp.body)
    assertTrue(o.containsKey("updatedAt"), "patch 响应 updatedAt 必填")
    assertEquals("patched@test.io", o["email"]!!.jsonPrimitive.content)
    val fetched = call("GET", memberPath(userId))
    assertEquals("patched@test.io", obj(fetched.body)["email"]!!.jsonPrimitive.content)
  }

  @Test
  @Fn(["M00.F02.I04"])
  fun patchMemberUnknownIs404Envelope() {
    val resp = call("PATCH", memberPath(DEAD_USER_ID), """{"mobile":"noop"}""")
    assertEquals(HttpStatusCode.NotFound, resp.status)
    val o = obj(resp.body)
    assertEquals("NOT_FOUND", o["code"]!!.jsonPrimitive.content)
    assertTrue(o.containsKey("message"))
  }

  /** 5.13-① 回归钉：PATCH body 只含 status（契约外字段）→ 200 且成员状态不变。 */
  @Test
  @Fn(["M00.F02.I04"])
  fun patchMemberBodyOnlyStatusIsIgnored() {
    val userId = createMember("st-ign")
    val before = obj(call("GET", memberPath(userId)).body)
    val statusBefore = before["status"]!!.jsonPrimitive.content
    val resp = call("PATCH", memberPath(userId), """{"status":"disabled"}""")
    assertEquals(HttpStatusCode.OK, resp.status)
    val after = obj(call("GET", memberPath(userId)).body)
    assertEquals(statusBefore, after["status"]!!.jsonPrimitive.content, "PATCH body.status 必须被忽略")
  }

  // —— M01.F02.I01 分配角色（PUT 整批替换）——

  /** 外来/未知 roleId 静默忽略（fastapi/springboot 语义）；整批替换：清旧插新，[] 清空。 */
  @Test
  @Fn(["M01.F02.I01"])
  fun assignRolesFullReplaceAndForeignRoleIgnored() {
    val userId = createMember("roles")
    val foreignRoleId = insertForeignRole()
    val resp =
        call(
            "PUT",
            "${memberPath(userId)}/roles",
            """{"roleIds":["${ScratchDb.ROLE1}","$foreignRoleId"]}""",
        )
    assertEquals(HttpStatusCode.OK, resp.status)
    val roleIds =
        obj(call("GET", memberPath(userId)).body)["roleIds"]!!.jsonArray.map {
          it.jsonPrimitive.content
        }
    assertTrue(roleIds.contains(ScratchDb.ROLE1.toString()), "GET 后 roleIds 应含本租户角色")
    assertTrue(!roleIds.contains(foreignRoleId.toString()), "外来租户 roleId 必须被忽略")
    // 整批替换：空数组清空
    assertEquals(
        HttpStatusCode.OK,
        call("PUT", "${memberPath(userId)}/roles", """{"roleIds":[]}""").status,
    )
    val after = obj(call("GET", memberPath(userId)).body)["roleIds"]!!.jsonArray
    assertEquals(0, after.size)
  }

  @Test
  @Fn(["M01.F02.I01"])
  fun assignRolesUnknownMemberIs404() {
    val resp =
        call("PUT", "${memberPath(DEAD_USER_ID)}/roles", """{"roleIds":["${ScratchDb.ROLE1}"]}""")
    assertEquals(HttpStatusCode.NotFound, resp.status)
  }

  // —— M00.F02.I08 状态切换 ——

  /** active → suspended → active 往返，终态还原（CT I41 形状）。 */
  @Test
  @Fn(["M00.F02.I08"])
  fun changeStatusRoundTripSuspendAndReactivate() {
    val userId = createMember("status")
    val off = call("PATCH", "${memberPath(userId)}/status", """{"status":"suspended"}""")
    assertEquals(HttpStatusCode.OK, off.status)
    assertEquals("suspended", obj(off.body)["status"]!!.jsonPrimitive.content)
    val on = call("PATCH", "${memberPath(userId)}/status", """{"status":"active"}""")
    assertEquals(HttpStatusCode.OK, on.status)
    assertEquals("active", obj(on.body)["status"]!!.jsonPrimitive.content)
  }

  @Test
  @Fn(["M00.F02.I08"])
  fun changeStatusUnknownMemberIs404() {
    val resp = call("PATCH", "${memberPath(DEAD_USER_ID)}/status", """{"status":"active"}""")
    assertEquals(HttpStatusCode.NotFound, resp.status)
  }

  // —— M00.F02.I05 删除成员 ——

  /** 首删 200/204、重复删 404（幂等契约）；sys_user 跨租户共享保留、角色绑定连带清。 */
  @Test
  @Fn(["M00.F02.I05"])
  fun deleteMemberFirstSucceedsRepeatIs404AndKeepsSysUser() {
    val userId = createMember("del")
    // 先挂一个角色绑定，删成员必须连带清（membership 级联）
    assertEquals(
        HttpStatusCode.OK,
        call("PUT", "${memberPath(userId)}/roles", """{"roleIds":["${ScratchDb.ROLE1}"]}""").status,
    )
    val first = call("DELETE", memberPath(userId))
    assertTrue(
        first.status == HttpStatusCode.OK || first.status == HttpStatusCode.NoContent,
        "首删期望 200/204 实得 ${first.status}",
    )
    assertEquals(HttpStatusCode.NotFound, call("DELETE", memberPath(userId)).status)
    assertEquals(HttpStatusCode.NotFound, call("GET", memberPath(userId)).status)
    // sys_user 全局共享：member 行删了 user 行仍在
    assertEquals(1, sysUserCount(userId))
    assertEquals(0, memberRoleCountFor(userId))
  }

  @Test
  @Fn(["M00.F02.I05"])
  fun deleteMemberUnknownIs404() {
    val resp = call("DELETE", memberPath(DEAD_USER_ID))
    assertEquals(HttpStatusCode.NotFound, resp.status)
  }

  // —— 夹具/盘面小件 ——

  /** 直插 invited 成员（CHARLIE→TENANT1，status=2）：status 过滤用例的分叉行。 */
  private fun insertInvitedCharlieMember() = runBlocking {
    suspendTransaction(db) {
      val now = java.time.OffsetDateTime.parse("2026-01-01T00:00:00+00:00")
      TenantMemberTable.insert {
        it[TenantMemberTable.id] = kotlin.uuid.Uuid.random()
        it[TenantMemberTable.tenantId] = ScratchDb.TENANT1
        it[TenantMemberTable.userId] = ScratchDb.CHARLIE
        it[TenantMemberTable.memberName] = "charlie"
        it[TenantMemberTable.isOwner] = false
        it[TenantMemberTable.status] = 2
        it[TenantMemberTable.createdAt] = now
        it[TenantMemberTable.updatedAt] = now
      }
    }
  }

  /** 直插 TENANT2 外来角色（assignRoles 静默忽略断言用）。 */
  private fun insertForeignRole(): kotlin.uuid.Uuid = runBlocking {
    suspendTransaction(db) {
      val rid = kotlin.uuid.Uuid.parse("abababab-abab-abab-abab-abababababab")
      val now = java.time.OffsetDateTime.parse("2026-01-01T00:00:00+00:00")
      SysRoleTable.insert {
        it[SysRoleTable.id] = rid
        it[SysRoleTable.tenantId] = ScratchDb.TENANT2
        it[clientId] = ScratchDb.CLIENT_ID
        it[roleCode] = "foreign"
        it[roleName] = "外来角色"
        it[isPreset] = false
        it[status] = 1
        it[createdAt] = now
        it[updatedAt] = now
      }
      rid
    }
  }

  private fun sysUserCount(userId: kotlin.uuid.Uuid): Int = runBlocking {
    suspendTransaction(db) {
      SysUserTable.selectAll().where { SysUserTable.id eq userId }.toList().size
    }
  }

  private fun memberRoleCountFor(userId: kotlin.uuid.Uuid): Int = runBlocking {
    suspendTransaction(db) {
      val memberRow =
          TenantMemberTable.selectAll()
              .where {
                (TenantMemberTable.tenantId eq ScratchDb.TENANT1) and
                    (TenantMemberTable.userId eq userId)
              }
              .singleOrNull()
      if (memberRow == null) {
        0
      } else {
        TenantMemberRoleTable.selectAll()
            .where { TenantMemberRoleTable.memberId eq memberRow[TenantMemberTable.id] }
            .toList()
            .size
      }
    }
  }

  companion object {
    val DEAD_USER_ID = kotlin.uuid.Uuid.parse("00000000-0000-0000-0000-00000000dead")
  }
}

package io.xr.harness

import io.ktor.client.request.header
import io.ktor.client.request.post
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
import saas.identity.entity.OauthCodeTable
import saas.identity.entity.OauthRefreshTokenTable
import saas.identity.impl.JwtIssuer

/**
 * CT M96.F02.I26/I27/I28 形状回归钉（contract-test oauth.test.ts:31 OAUTH_BODY 形）：
 * authorize/token/refresh 请求体携带契约外 `tenantId` 额外字段（shared tsp AuthorizeCodeRequest/TokenRequest
 * 均无该字段， CT 2026-09-15 收敛回归注释在案）→ 组合根 ContentNegotiation `ignoreUnknownKeys=true` 剥离不拒， 200
 * 照常签发/交换。未知键若拒 → 400 "malformed request body" → CT 三 describe 连锁红。 枚举值面不在此列（未知 grantType 仍
 * 400，OauthApiTest.tokenUnsupportedGrantIs400 已钉）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OauthUnknownKeysTest {

  private lateinit var db: R2dbcDatabase
  private lateinit var cfg: AppConfig
  private lateinit var jwt: JwtIssuer
  private val redirect = "http://localhost:5101/callback"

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

  private fun <T : Any> withApp(block: suspend (io.ktor.client.HttpClient) -> T): T {
    lateinit var result: T
    runBlocking {
      testApplication {
        application { harnessModule(cfg) }
        result = block(client)
      }
    }
    return result
  }

  private fun aliceToken(): String = jwt.issueAccessToken(ScratchDb.ALICE, ScratchDb.TENANT1)

  private fun authorize(bearer: String, body: String): Reply = withApp { client ->
    val r =
        client.post("/api/v1/oauth/authorize") {
          header("Authorization", "Bearer $bearer")
          contentType(ContentType.Application.Json)
          setBody(body)
        }
    Reply(r.status, r.bodyAsText())
  }

  private fun exchangeToken(bearer: String?, body: String): Reply = withApp { client ->
    val r =
        client.post("/api/v1/oauth/token") {
          if (bearer != null) header("Authorization", "Bearer $bearer")
          contentType(ContentType.Application.Json)
          setBody(body)
        }
    Reply(r.status, r.bodyAsText())
  }

  private suspend fun codeByCode(code: String): org.jetbrains.exposed.v1.core.ResultRow? =
      suspendTransaction(db) {
        OauthCodeTable.selectAll().where { OauthCodeTable.code eq code }.singleOrNull()
      }

  /** I26 形（oauth.test.ts:31）：body 契约外 tenantId → 200 {code,state}，code 行落库 scope/redirect 照常。 */
  @Test
  @Fn(["M04.F03.I01"])
  fun authorizeIgnoresExtraTenantIdField() {
    val resp =
        authorize(
            aliceToken(),
            """{"clientId":"saas-console","redirectUri":"$redirect",""" +
                """"responseType":"code","state":"contract-test","scope":"lab.read",""" +
                """"tenantId":"${ScratchDb.TENANT1}"}""",
        )
    assertEquals(HttpStatusCode.OK, resp.status)
    val obj = Json.parseToJsonElement(resp.body).jsonObject
    val code = obj["code"]!!.jsonPrimitive.content
    assertTrue(code.startsWith("ac_"))
    assertEquals("contract-test", obj["state"]!!.jsonPrimitive.content)
    val row = runBlocking { codeByCode(code) }!!
    assertEquals("lab.read", row[OauthCodeTable.scope])
    assertEquals(redirect, row[OauthCodeTable.redirectUri])
    assertEquals(ScratchDb.ALICE, row[OauthCodeTable.userId])
    // tenant 语义取 JWT claim，不取 body 额外字段（与 CT I27 注释「四家统一忽略 body tenantId」一致）
    assertEquals(ScratchDb.TENANT1, row[OauthCodeTable.tenantId])
  }

  /** I27 形：authorization_code body 契约外 tenantId → 200 全形状，code 一次性消费。 */
  @Test
  @Fn(["M04.F03.I02"])
  fun tokenExchangeIgnoresExtraTenantIdField() {
    val issued =
        authorize(
            aliceToken(),
            """{"clientId":"saas-console","redirectUri":"$redirect",""" +
                """"responseType":"code","state":"s","scope":"lab.read",""" +
                """"tenantId":"${ScratchDb.TENANT1}"}""",
        )
    assertEquals(HttpStatusCode.OK, issued.status)
    val code = Json.parseToJsonElement(issued.body).jsonObject["code"]!!.jsonPrimitive.content
    val resp = runBlocking {
      exchangeToken(
          null,
          """{"grantType":"authorization_code","code":"$code",""" +
              """"clientId":"saas-console","redirectUri":"$redirect",""" +
              """"tenantId":"${ScratchDb.TENANT1}"}""",
      )
    }
    assertEquals(HttpStatusCode.OK, resp.status)
    val obj = Json.parseToJsonElement(resp.body).jsonObject
    val access = obj["accessToken"]!!.jsonPrimitive.content
    val claims = jwt.decode(access)
    assertEquals(ScratchDb.ALICE.toString(), claims.subject)
    assertEquals("Bearer", obj["tokenType"]!!.jsonPrimitive.content)
    assertEquals(3600, obj["expiresIn"]!!.jsonPrimitive.content.toInt())
    assertEquals("lab.read", obj["scope"]!!.jsonPrimitive.content)
    assertEquals(0, runBlocking { codeRows() })
  }

  /** I28 形：refresh_token body 契约外 tenantId → 200 rotate（旧 rt 撤销 + scope 携带）。 */
  @Test
  @Fn(["M04.F03.I02"])
  fun refreshGrantIgnoresExtraTenantIdField() {
    val issued =
        authorize(
            aliceToken(),
            """{"clientId":"saas-console","redirectUri":"$redirect",""" +
                """"responseType":"code","state":"s","scope":"lab.read",""" +
                """"tenantId":"${ScratchDb.TENANT1}"}""",
        )
    assertEquals(HttpStatusCode.OK, issued.status)
    val code = Json.parseToJsonElement(issued.body).jsonObject["code"]!!.jsonPrimitive.content
    val first = runBlocking {
      exchangeToken(
          null,
          """{"grantType":"authorization_code","code":"$code",""" +
              """"clientId":"saas-console","redirectUri":"$redirect"}""",
      )
    }
    assertEquals(HttpStatusCode.OK, first.status)
    val rt1 = Json.parseToJsonElement(first.body).jsonObject["refreshToken"]!!.jsonPrimitive.content
    val resp = runBlocking {
      exchangeToken(
          null,
          """{"grantType":"refresh_token","refreshToken":"$rt1",""" +
              """"clientId":"saas-console","tenantId":"${ScratchDb.TENANT1}"}""",
      )
    }
    assertEquals(HttpStatusCode.OK, resp.status)
    val obj = Json.parseToJsonElement(resp.body).jsonObject
    val rt2 = obj["refreshToken"]!!.jsonPrimitive.content
    assertTrue(rt2 != rt1)
    assertEquals("lab.read", obj["scope"]!!.jsonPrimitive.content)
    val revoked = runBlocking { rtRowByToken(rt1) }!!
    assertEquals(true, revoked[OauthRefreshTokenTable.revoked])
    val fresh = runBlocking { rtRowByToken(rt2) }!!
    assertEquals(false, fresh[OauthRefreshTokenTable.revoked])
  }

  private suspend fun codeRows(): Long =
      suspendTransaction(db) { OauthCodeTable.selectAll().toList().size.toLong() }

  private suspend fun rtRowByToken(token: String): org.jetbrains.exposed.v1.core.ResultRow? =
      suspendTransaction(db) {
        OauthRefreshTokenTable.selectAll()
            .where { OauthRefreshTokenTable.refreshToken eq token }
            .singleOrNull()
      }
}

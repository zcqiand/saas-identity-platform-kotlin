package io.xr.harness

import io.ktor.client.request.post
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SessionsLogoutTest {

  private lateinit var db: R2dbcDatabase
  private lateinit var cfg: AppConfig

  @BeforeAll
  fun setUp() {
    ScratchDb.prepare()
    db = ScratchDb.r2dbcDb()
    cfg =
        AppConfig(
            5109,
            ScratchDb.scratchPgUrl,
            "dev-key-32-bytes-minimum-length!",
            "saas-identity-platform",
            "saas-identity-platform-clients",
            3600,
            TEST_CORS_ORIGINS,
        )
  }

  @AfterAll
  fun tearDown() {
    ScratchDb.drop()
  }

  @Test
  @Fn(["M01.F04.I06"])
  fun logoutIsNoOpSuccess() {
    // 确切码钉死 204（2026-12-16 原「只断言 2xx」档位收严）：shared tsp `op logout(): void`
    // 派生 openapi 204 + nextjs oracle route.ts `status: 204` + rails/go/fastapi 同值 +
    // CT auth.test.ts:107-108 statuses.size==1 全靶同值——本仓偏离任一档位都是 status 分叉。
    // T7 brief「204→200」前提经查与五源真值相悖（nextjs 实测 204 非 200），不执行（报告 §4 挂人裁）。
    var status: HttpStatusCode? = null
    runBlocking {
      testApplication {
        application { harnessModule(cfg) }
        status = client.post("/api/v1/auth/logout").status
      }
    }
    assertEquals(HttpStatusCode.NoContent, status, "logout 应 204 NoContent，实际 $status")
  }
}

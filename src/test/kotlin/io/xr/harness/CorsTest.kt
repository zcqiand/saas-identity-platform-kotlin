package io.xr.harness

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.options
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * CORS 白名单门（SAAS_CORS_ALLOWED_ORIGINS；fastapi CORSMiddleware 同语义，lab-kotlin 镜像）。
 * 基础设施面不进契约/功能树（/health 同模式），故不挂 fn。
 */
class CorsTest {

  private fun cfg(origins: String) =
      AppConfig(
          serverPort = 5109,
          // /health 不消费 DB，惰性建连零触发——占位串仅过 fail-fast 键校验
          databaseUrl = "postgresql://placeholder:placeholder@127.0.0.1:54321/placeholder",
          jwtSigningKey = "dev-key-32-bytes-minimum-length!",
          jwtIssuer = "saas-identity-platform",
          jwtAudience = "saas-identity-platform-clients",
          jwtTtlSeconds = 3600,
          corsAllowedOrigins = origins,
      )

  @Test
  fun `preflight whitelisted origin echoes allow origin`() {
    testApplication {
      application { harnessModule(cfg("http://localhost:5102")) }
      val resp =
          client.options("/health") {
            header(HttpHeaders.Origin, "http://localhost:5102")
            header(HttpHeaders.AccessControlRequestMethod, "GET")
          }
      assertEquals(HttpStatusCode.OK, resp.status)
      assertEquals("http://localhost:5102", resp.headers[HttpHeaders.AccessControlAllowOrigin])
    }
  }

  @Test
  fun `cross origin get with whitelisted origin carries allow origin`() {
    testApplication {
      application { harnessModule(cfg("http://localhost:5112")) }
      val resp = client.get("/health") { header(HttpHeaders.Origin, "http://localhost:5112") }
      assertEquals("http://localhost:5112", resp.headers[HttpHeaders.AccessControlAllowOrigin])
    }
  }

  @Test
  fun `non whitelisted origin gets no allow origin header`() {
    testApplication {
      application { harnessModule(cfg("http://localhost:5102")) }
      val resp = client.get("/health") { header(HttpHeaders.Origin, "http://evil.example.com") }
      assertNull(resp.headers[HttpHeaders.AccessControlAllowOrigin])
    }
  }
}

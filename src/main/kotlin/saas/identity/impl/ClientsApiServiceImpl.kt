package saas.identity.impl

import io.ktor.server.routing.RoutingCall
import kotlinx.coroutines.flow.firstOrNull
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import saas.identity.entity.OauthClientTable
import saas.identity.shared.api.ClientsApiDelegate
import saas.identity.shared.models.OAuthClientPublicInfo

/**
 * M04.F01.I06 公共 client 元数据（nextjs clients/[clientId] oracle 语义镜像，域切片批 Task 3 REQ-2026-046）。
 * **无守卫公开端点**（Review Focus 3：接入方登录页显示应用名，不能强制管理员 JWT——误加 requireBearer 即语义漂移，无 Bearer 200 测试钉死）；只回
 * active 行（status=1 过滤， 停用/未知一律 404）且只露三键 {clientId, clientName, status}（OAuth secret 字段不出公开面，
 * status smallint 数字透传）。
 */
class ClientsApiServiceImpl(private val db: R2dbcDatabase) : ClientsApiDelegate {

  override suspend fun clientsGetClient(
      clientId: String,
      call: RoutingCall,
  ): OAuthClientPublicInfo {
    return suspendTransaction(db) {
      val row =
          OauthClientTable.selectAll()
              .where {
                (OauthClientTable.clientId eq clientId) and (OauthClientTable.status eq 1.toShort())
              }
              .firstOrNull() ?: throw NotFoundError("App '$clientId' not found")
      OAuthClientPublicInfo(
          clientId = row[OauthClientTable.clientId],
          clientName = row[OauthClientTable.clientName],
          status = row[OauthClientTable.status].toInt(),
      )
    }
  }
}

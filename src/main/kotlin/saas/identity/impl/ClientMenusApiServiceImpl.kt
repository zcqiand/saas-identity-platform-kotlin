package saas.identity.impl

import io.ktor.server.routing.RoutingCall
import java.time.OffsetDateTime
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.statements.UpdateStatement
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.r2dbc.update
import saas.identity.entity.OauthClientTable
import saas.identity.entity.SysMenuTable
import saas.identity.entity.SysRoleMenuTable
import saas.identity.shared.api.ClientMenusApiDelegate
import saas.identity.shared.models.ClientMenusMoveSysMenuRequest
import saas.identity.shared.models.CreateSysMenuRequest
import saas.identity.shared.models.ReorderSysMenuRequest
import saas.identity.shared.models.SysMenu
import saas.identity.shared.models.SysMenuType
import saas.identity.shared.models.UpdateSysMenuRequest

/**
 * M04.F04 菜单管理 7 op（nextjs clients/[clientId]/menus oracle 语义镜像，域切片批 Task 4 REQ-2026-046）。
 * 语义锚点：平台域守卫（7 op 每op首行 requireBearer 即可——nextjs verifyPathTenant(null) 镜像，JWT 在场即放行， 不比对
 * tenant_id；T3 AdminClients 平台面同款）。 寻址契约双层：path {clientId} 接受 UUID 或 app code （nextjs
 * client-resolver resolveClientRow 镜像——UUID 形态按 oauth_client.id 匹配，否则按 client_id 列匹配， 寻不到 404 "App
 * not found"），sys_menu 查询一律用解析行的 client_id 列值（resolver 注记同款：查 sys_menu 必须用 client_id 列值，不用 id）；
 * {menuId} 按 sys_menu.id UUID 寻址（坏 UUID → 404，已知接受分折）。 列表=扁平数组 （前端按 parentId 自构树），排序 sortOrder asc
 * / title asc；type smallint 映射 directory=1/menu=2/button=3； status 落库 smallint、响应数字透传（契约 int32，禁
 * oracle detail/parent/reorder 的字符串化 quirk——T3 同裁定）。 create 缺省 parentId=零值 sentinel / sortOrder=0 /
 * status=1（oracle 镜像；title min/max 收紧是 nextjs 本地 防御性收紧超 TSP 契约，5.59 C-3 维持现状不镜像）。patch 只动显式字段（全
 * null 短路回读现行行——sys_menu 无 updatedAt 列故无刷列面；显式 null vs 缺省在 kotlinx 不可分，parentId 置顶级走 I07
 * 专端点）。delete 幂等 （重复 404）+ 级联清子菜单与角色菜单授权（shared FK ON DELETE CASCADE 拓扑镜像，Exposed 无 FK 声明故手工清）。
 * reorder 按数组下标写 sortOrder（不动 path {menuId}、不校验归属——oracle 原样）并回该 app 全部菜单；parent null → 顶级零值
 * sentinel，坏 UUID → 400。 单事务纪律：每 op 一个 suspendTransaction，行解析为事务内普通 fun。
 */
class ClientMenusApiServiceImpl(private val db: R2dbcDatabase, private val jwt: JwtIssuer) :
    ClientMenusApiDelegate {

  override suspend fun clientMenusListSysMenus(clientId: String, call: RoutingCall): List<SysMenu> {
    requireBearer(call, jwt)
    return suspendTransaction(db) {
      val code = resolveClientCode(clientId)
      SysMenuTable.selectAll()
          .where { SysMenuTable.clientId eq code }
          .orderBy(SysMenuTable.sortOrder to SortOrder.ASC, SysMenuTable.title to SortOrder.ASC)
          .toList()
          .map { toModel(it) }
    }
  }

  override suspend fun clientMenusCreateSysMenu(
      clientId: String,
      createSysMenuRequest: CreateSysMenuRequest,
      call: RoutingCall,
  ): SysMenu {
    requireBearer(call, jwt)
    val req = createSysMenuRequest
    return suspendTransaction(db) {
      val code = resolveClientCode(clientId)
      val newId = Uuid.random()
      SysMenuTable.insert {
        it[SysMenuTable.id] = newId
        it[SysMenuTable.clientId] = code
        it[parentId] = req.parentId ?: ROOT_PARENT
        it[title] = req.title
        it[type] = typeToDb(req.type)
        it[path] = req.path
        it[component] = req.component
        it[perms] = req.perms
        it[icon] = req.icon
        it[sortOrder] = req.sortOrder ?: DEFAULT_SORT_ORDER
        it[status] = CREATED_MENU_STATUS
        it[createdAt] = OffsetDateTime.now()
      }
      val row =
          SysMenuTable.selectAll().where { SysMenuTable.id eq newId }.singleOrNull()
              ?: throw NotFoundError(MENU_NOT_FOUND)
      toModel(row)
    }
  }

  override suspend fun clientMenusGetSysMenu(
      clientId: String,
      menuId: String,
      call: RoutingCall,
  ): SysMenu {
    requireBearer(call, jwt)
    return suspendTransaction(db) { resolveMenu(menuId) }
  }

  override suspend fun clientMenusUpdateSysMenu(
      clientId: String,
      menuId: String,
      updateSysMenuRequest: UpdateSysMenuRequest,
      call: RoutingCall,
  ): SysMenu {
    requireBearer(call, jwt)
    val req = updateSysMenuRequest
    return suspendTransaction(db) {
      val id = resolveMenu(menuId).id
      // 全 null 短路：回读现行行不触 DB（oracle「patch 只有空对象」分支镜像）
      if (patchTouchesAny(req)) {
        SysMenuTable.update({ SysMenuTable.id eq id }) { st -> applyPatchFields(st, req) }
      }
      resolveMenu(menuId)
    }
  }

  override suspend fun clientMenusDeleteSysMenu(
      clientId: String,
      menuId: String,
      call: RoutingCall,
  ) {
    requireBearer(call, jwt)
    suspendTransaction(db) {
      val id = resolveMenu(menuId).id
      // 级联清子菜单与角色菜单授权（shared FK ON DELETE CASCADE 拓扑镜像）：先清授权再清子行再删本体，重复删 404 幂等
      val childIds =
          SysMenuTable.selectAll()
              .where { SysMenuTable.parentId eq id }
              .toList()
              .map { it[SysMenuTable.id] }
      if (childIds.isNotEmpty()) {
        SysRoleMenuTable.deleteWhere { SysRoleMenuTable.menuId inList childIds }
        SysMenuTable.deleteWhere { SysMenuTable.id inList childIds }
      }
      SysRoleMenuTable.deleteWhere { SysRoleMenuTable.menuId eq id }
      SysMenuTable.deleteWhere { SysMenuTable.id eq id }
    }
  }

  override suspend fun clientMenusReorderSysMenus(
      clientId: String,
      menuId: String,
      reorderSysMenuRequest: ReorderSysMenuRequest,
      call: RoutingCall,
  ): List<SysMenu> {
    requireBearer(call, jwt)
    return suspendTransaction(db) {
      val code = resolveClientCode(clientId)
      // 坏 UUID 数组元素显式 400（oracle zod uuid 校验镜像）；未知 menuId 静默跳过（oracle update 无行即无操作）
      val ordered =
          reorderSysMenuRequest.orderedMenuIds.map { raw ->
            uuidOrNull(raw) ?: throw BadRequestError("invalid orderedMenuIds: $raw")
          }
      ordered.forEachIndexed { index, id ->
        SysMenuTable.update({ SysMenuTable.id eq id }) { st -> st[SysMenuTable.sortOrder] = index }
      }
      SysMenuTable.selectAll()
          .where { SysMenuTable.clientId eq code }
          .orderBy(SysMenuTable.sortOrder to SortOrder.ASC, SysMenuTable.title to SortOrder.ASC)
          .toList()
          .map { toModel(it) }
    }
  }

  override suspend fun clientMenusMoveSysMenu(
      clientId: String,
      menuId: String,
      clientMenusMoveSysMenuRequest: ClientMenusMoveSysMenuRequest,
      call: RoutingCall,
  ): SysMenu {
    requireBearer(call, jwt)
    val req = clientMenusMoveSysMenuRequest
    return suspendTransaction(db) {
      val id = resolveMenu(menuId).id
      // parentId null/缺省 → 顶级零值 sentinel（oracle moveTo 镜像）；显式串须合法 UUID（zod uuid 校验镜像）
      val parent =
          req.parentId?.let { uuidOrNull(it) ?: throw BadRequestError("invalid parentId: $it") }
              ?: ROOT_PARENT
      SysMenuTable.update({ SysMenuTable.id eq id }) { st -> st[parentId] = parent }
      resolveMenu(menuId)
    }
  }

  // —— 私有件 ——

  /** patch 是否触达任一字段（全 null 短路判定提为独立 fun——detekt CyclomaticComplexMethod ≤15）。 */
  private fun patchTouchesAny(req: UpdateSysMenuRequest): Boolean =
      req.parentId != null ||
          req.title != null ||
          req.type != null ||
          req.path != null ||
          req.component != null ||
          req.perms != null ||
          req.icon != null ||
          req.sortOrder != null ||
          req.status != null

  /** patch 显式字段落列（null 跳过；status smallint 数字透传，契约 int32）。 */
  private fun applyPatchFields(st: UpdateStatement, req: UpdateSysMenuRequest) {
    req.parentId?.let { st[SysMenuTable.parentId] = it }
    req.title?.let { st[SysMenuTable.title] = it }
    req.type?.let { st[SysMenuTable.type] = typeToDb(it) }
    req.path?.let { st[SysMenuTable.path] = it }
    req.component?.let { st[SysMenuTable.component] = it }
    req.perms?.let { st[SysMenuTable.perms] = it }
    req.icon?.let { st[SysMenuTable.icon] = it }
    req.sortOrder?.let { st[SysMenuTable.sortOrder] = it }
    req.status?.let { st[SysMenuTable.status] = it.toShort() }
  }

  companion object {
    /** 顶级 sentinel（shared ROOT_MENU_ID 同值：sys_menu.parent_id 缺省零值 UUID）。 */
    val ROOT_PARENT: Uuid = Uuid.parse("00000000-0000-0000-0000-000000000000")

    const val DEFAULT_SORT_ORDER = 0

    /** create 缺省 status=1（active 立即可用，oracle 镜像）。 */
    const val CREATED_MENU_STATUS: Short = 1
  }
}

/** 菜单面 404 语义文案（oracle "Menu not found" 同源；文件级 private——resolveMenu 单消费）。 */
private const val MENU_NOT_FOUND = "Menu not found"

/**
 * type smallint 映射（SSOT SysMenuType：directory=1 / menu=2 / button=3；未知值回 button——oracle 同形）。 文件级
 * internal fun（detekt TooManyFunctions ≤11：与实例态无关，出类即降类函数计数）。
 */
internal fun typeToDb(type: SysMenuType): Short =
    when (type) {
      SysMenuType.directory -> 1.toShort()
      SysMenuType.menu -> 2.toShort()
      SysMenuType.button -> 3.toShort()
    }

internal fun typeFromDb(value: Short): SysMenuType =
    when (value) {
      1.toShort() -> SysMenuType.directory
      2.toShort() -> SysMenuType.menu
      else -> SysMenuType.button
    }

/**
 * path {clientId} 解析（nextjs client-resolver.resolveClientRow 镜像）：UUID 形态按 oauth_client.id 匹配， 否则按
 * client_id 列匹配；寻不到 → 404（oracle "App not found"）。返回 client_id 列值——sys_menu.client_id 查询一律用列值而非
 * id（resolver 注记同款）。文件级 private suspend fun（detekt TooManyFunctions ≤11：与实例态无关，出类即降类函数计数）。
 */
private suspend fun resolveClientCode(clientId: String): String {
  val row =
      if (uuidOrNull(clientId) != null) {
        OauthClientTable.selectAll()
            .where { OauthClientTable.id eq Uuid.parse(clientId) }
            .singleOrNull()
            ?: OauthClientTable.selectAll()
                .where { OauthClientTable.clientId eq clientId }
                .singleOrNull()
      } else {
        OauthClientTable.selectAll().where { OauthClientTable.clientId eq clientId }.singleOrNull()
      }
  row ?: throw NotFoundError(CLIENT_NOT_FOUND)
  return row[OauthClientTable.clientId]
}

/** sys_menu.id UUID 寻址（坏 UUID → 404，已知接受分折）；寻不到 → 404（oracle "Menu not found" 文案）。 */
private suspend fun resolveMenu(menuId: String): SysMenu {
  val id = uuidOrNull(menuId) ?: throw NotFoundError(MENU_NOT_FOUND)
  val row =
      SysMenuTable.selectAll().where { SysMenuTable.id eq id }.singleOrNull()
          ?: throw NotFoundError(MENU_NOT_FOUND)
  return toModel(row)
}

/** 行 → 契约模型：type smallint → SSOT SysMenuType 枚举；status 数字透传（契约 int32，禁字符串化）。 */
private fun toModel(row: ResultRow): SysMenu =
    SysMenu(
        id = row[SysMenuTable.id],
        clientId = row[SysMenuTable.clientId],
        parentId = row[SysMenuTable.parentId],
        title = row[SysMenuTable.title],
        type = typeFromDb(row[SysMenuTable.type]),
        sortOrder = row[SysMenuTable.sortOrder],
        status = row[SysMenuTable.status].toInt(),
        createdAt = iso(row[SysMenuTable.createdAt]),
        path = row[SysMenuTable.path],
        component = row[SysMenuTable.component],
        perms = row[SysMenuTable.perms],
        icon = row[SysMenuTable.icon],
    )

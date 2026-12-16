package saas.identity.impl

import io.ktor.server.routing.RoutingCall
import java.time.OffsetDateTime
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.r2dbc.update
import saas.identity.entity.SysRoleTable
import saas.identity.entity.SysUserTable
import saas.identity.entity.TenantMemberRoleTable
import saas.identity.entity.TenantMemberTable
import saas.identity.shared.api.TenantMembersApiDelegate
import saas.identity.shared.models.CreateSysUserRequest
import saas.identity.shared.models.SetTenantMemberRolesRequest
import saas.identity.shared.models.TenantMemberStatus
import saas.identity.shared.models.TenantMemberUserView
import saas.identity.shared.models.TenantMembersChangeTenantUserStatusRequest
import saas.identity.shared.models.TenantMembersListTenantUsers200Response
import saas.identity.shared.models.UpdateSysUserRequest

/**
 * M00.F02 租户成员 6 op + M01.F02.I01 分配角色（fastapi members_impl 镜像 = springboot TenantMembersController
 * 语义，域切片批 Task 2 REQ-2026-046）。 语义锚点：分页 0 基 default page=0/pageSize=20（显式值回显，pageSize clamp
 * [1,100]）、列表排序 member.createdAt DESC + id ASC（user 行缺失静默滤掉）、创建（email 缺失/空 400；password 契约 optional
 * 但新建路径无密 400 ——「重建即复用」语义未实装，fastapi 同欠账）、status 双写 member+user（账号态联动，5.13-① 契约外字段不落任何层）、 PUT roles
 * 整批替换 + 外来/坏 roleId 静默忽略（只接受本租户 sys_role）、delete 只断 membership（sys_user 跨租户共享保留， 角色绑定连带清，重复删 404
 * 幂等契约）。 tenant 归属守卫：每 op requireBearer 后 requirePathTenant（T1 fix round 1 人裁统一 模式）。单事务纪律：每 op 一个
 * suspendTransaction，行解析/绑定查询为事务内普通 fun（禁嵌套事务）。
 */
class TenantMembersApiServiceImpl(private val db: R2dbcDatabase, private val jwt: JwtIssuer) :
    TenantMembersApiDelegate {

  override suspend fun tenantMembersListTenantUsers(
      tenantId: String,
      page: Int?,
      pageSize: Int?,
      status: TenantMemberStatus?,
      call: RoutingCall,
  ): TenantMembersListTenantUsers200Response {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(MEMBER_NOT_FOUND)
    val p = (page ?: DEFAULT_PAGE).coerceAtLeast(0)
    val ps = (pageSize ?: DEFAULT_PAGE_SIZE).coerceIn(MIN_PAGE_SIZE, MAX_PAGE_SIZE)
    return suspendTransaction(db) {
      // status 过滤 DB 级分页前（total = 过滤后计数，fastapi/springboot 参照）
      val memberFilter =
          if (status == null) {
            TenantMemberTable.tenantId eq tid
          } else {
            (TenantMemberTable.tenantId eq tid) and
                (TenantMemberTable.status eq memberStatusToDb(status))
          }
      val total = TenantMemberTable.selectAll().where { memberFilter }.count()
      val memberRows =
          TenantMemberTable.selectAll()
              .where { memberFilter }
              .orderBy(
                  TenantMemberTable.createdAt to SortOrder.DESC,
                  TenantMemberTable.id to SortOrder.ASC,
              )
              .limit(ps)
              .offset(p.toLong() * ps)
              .toList()
      // user 行批量取（防 N+1）；缺 user 行的 member 静默滤掉（fastapi 参照）
      val userIds = memberRows.map { it[TenantMemberTable.userId] }
      val users =
          if (userIds.isEmpty()) {
            emptyMap()
          } else {
            SysUserTable.selectAll()
                .where { SysUserTable.id inList userIds }
                .toList()
                .associateBy { it[SysUserTable.id] }
          }
      // roleIds 真值链：tenant_member_role（member id 关联），批量防 N+1
      val memberIds = memberRows.map { it[TenantMemberTable.id] }
      val roleMap =
          if (memberIds.isEmpty()) {
            emptyMap()
          } else {
            TenantMemberRoleTable.selectAll()
                .where { TenantMemberRoleTable.memberId inList memberIds }
                .toList()
                .groupBy(
                    { it[TenantMemberRoleTable.memberId] },
                    { it[TenantMemberRoleTable.roleId] },
                )
          }
      val items = memberRows.mapNotNull { mrow ->
        users[mrow[TenantMemberTable.userId]]?.let { urow ->
          toView(mrow, urow, roleMap[mrow[TenantMemberTable.id]] ?: emptyList())
        }
      }
      TenantMembersListTenantUsers200Response(items = items, page = p, pageSize = ps, total = total)
    }
  }

  override suspend fun tenantMembersCreateTenantUser(
      tenantId: String,
      createSysUserRequest: CreateSysUserRequest,
      call: RoutingCall,
  ): TenantMemberUserView {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(MEMBER_NOT_FOUND)
    val req = createSysUserRequest
    // username 由契约 minLength=1 挡；email 缺失/空 → 400（fastapi「username and email are required」镜像；
    // 生成区手改补丁后本检查为实拦——见 CreateSysUserRequest 同族 email 正则 null 守卫挂账）
    if (req.email.isNullOrEmpty()) throw BadRequestError("username and email are required")
    // password null/短密由生成区 validate 挡（(password ?: "").length < 8 → 400；generated plugin 路由面必调
    // validate，TenantMembersApi.kt:81）——impl 不重复校验（Minor-4，评审 fix round 1：原 null 400 分支为死代码）
    val now = OffsetDateTime.now()
    val newUserId = Uuid.random()
    val newMemberId = Uuid.random()
    return suspendTransaction(db) {
      // username/email 全局唯一（uk_sys_user_username/email）：命中既有 → 400（fastapi commit_or_bad_request
      // 撞约束同语义；「重建即复用」挂账另批，CT relink 比对面收窄不含 ktor）。Minor-3（评审 fix round 1）：
      // firstOrNull 非 singleOrNull——or 查询可能双命中（username 撞 A 且 email 撞 B），Flow.singleOrNull
      // 遇多元素抛 IllegalStateException=500，oracle（fastapi 约束撞）语义是 400
      val dup =
          SysUserTable.selectAll()
              .where {
                (SysUserTable.username eq req.username) or (SysUserTable.email eq req.email)
              }
              .firstOrNull()
      if (dup != null) throw BadRequestError("username or email already exists")
      SysUserTable.insert {
        it[SysUserTable.id] = newUserId
        it[SysUserTable.username] = req.username
        // ! 安全：null 密码已被生成区 validate 400 拦在前（见上注），不可达路径 fail-fast
        it[SysUserTable.password] = PLAIN_PASSWORD_PREFIX + req.password!!
        it[SysUserTable.email] = req.email
        it[SysUserTable.mobile] = req.mobile
        it[SysUserTable.status] = CREATED_USER_STATUS
        it[failedAttempts] = 0
        it[SysUserTable.createdAt] = now
        it[SysUserTable.updatedAt] = now
      }
      TenantMemberTable.insert {
        it[TenantMemberTable.id] = newMemberId
        it[TenantMemberTable.tenantId] = tid
        it[TenantMemberTable.userId] = newUserId
        it[memberName] = req.username
        it[isOwner] = false
        it[TenantMemberTable.status] = CREATED_MEMBER_STATUS
        it[TenantMemberTable.createdAt] = now
        it[TenantMemberTable.updatedAt] = now
      }
      TenantMemberUserView(
          id = newUserId,
          tenantId = tid,
          username = req.username,
          email = req.email,
          // 新挂成员立即可用（status=1 active，nextjs oracle 同语义）
          status = TenantMemberStatus.active,
          roleIds = emptyList(),
          createdAt = iso(now),
          updatedAt = iso(now),
      )
    }
  }

  override suspend fun tenantMembersGetTenantUser(
      tenantId: String,
      userId: String,
      call: RoutingCall,
  ): TenantMemberUserView {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(MEMBER_NOT_FOUND)
    return suspendTransaction(db) {
      val (mrow, urow) = resolveMember(tid, userId)
      toView(mrow, urow, roleIdsOf(mrow[TenantMemberTable.id]))
    }
  }

  override suspend fun tenantMembersDeleteTenantUser(
      tenantId: String,
      userId: String,
      call: RoutingCall,
  ) {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(MEMBER_NOT_FOUND)
    suspendTransaction(db) {
      val (mrow, _) = resolveMember(tid, userId)
      // 只断 membership：先清角色绑定再删 member 行；sys_user 保留（跨租户共享设计）
      TenantMemberRoleTable.deleteWhere {
        TenantMemberRoleTable.memberId eq mrow[TenantMemberTable.id]
      }
      TenantMemberTable.deleteWhere { TenantMemberTable.id eq mrow[TenantMemberTable.id] }
    }
  }

  override suspend fun tenantMembersUpdateTenantUser(
      tenantId: String,
      userId: String,
      updateSysUserRequest: UpdateSysUserRequest,
      call: RoutingCall,
  ): TenantMemberUserView {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(MEMBER_NOT_FOUND)
    return suspendTransaction(db) {
      val (mrow, urow) = resolveMember(tid, userId)
      // 只改 user.email/mobile（null 跳过）；status 唯一通道是 /status 端点（5.13-①：契约外字段
      // body.status 由生成区反序列化剥离——ignoreUnknownKeys=true，不落任何层）
      val uid = urow[SysUserTable.id]
      SysUserTable.update({ SysUserTable.id eq uid }) { st ->
        updateSysUserRequest.email?.let { st[SysUserTable.email] = it }
        updateSysUserRequest.mobile?.let { st[SysUserTable.mobile] = it }
        st[SysUserTable.updatedAt] = OffsetDateTime.now()
      }
      val afterUser =
          SysUserTable.selectAll().where { SysUserTable.id eq uid }.singleOrNull()
              ?: throw NotFoundError(notFoundMessage(userId))
      toView(mrow, afterUser, roleIdsOf(mrow[TenantMemberTable.id]))
    }
  }

  override suspend fun tenantMembersAssignTenantMemberRoles(
      tenantId: String,
      userId: String,
      setTenantMemberRolesRequest: SetTenantMemberRolesRequest,
      call: RoutingCall,
  ): TenantMemberUserView {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(MEMBER_NOT_FOUND)
    return suspendTransaction(db) {
      val (mrow, urow) = resolveMember(tid, userId)
      val requested = setTenantMemberRolesRequest.roleIds.mapNotNull { r -> uuidOrNull(r) }
      // 只接受本租户 sys_role：外来/未知 roleId 静默忽略（fastapi/springboot 参照）
      val kept =
          if (requested.isEmpty()) {
            emptyList()
          } else {
            SysRoleTable.selectAll()
                .where { (SysRoleTable.tenantId eq tid) and (SysRoleTable.id inList requested) }
                .toList()
                .map { it[SysRoleTable.id] }
          }
      // 全量替换：先清后插（PG junction 无 MERGE UPSERT，nextjs 同语义）
      TenantMemberRoleTable.deleteWhere {
        TenantMemberRoleTable.memberId eq mrow[TenantMemberTable.id]
      }
      kept.forEach { rid ->
        TenantMemberRoleTable.insert {
          it[TenantMemberRoleTable.memberId] = mrow[TenantMemberTable.id]
          it[TenantMemberRoleTable.roleId] = rid
        }
      }
      toView(mrow, urow, kept)
    }
  }

  override suspend fun tenantMembersChangeTenantUserStatus(
      tenantId: String,
      userId: String,
      tenantMembersChangeTenantUserStatusRequest: TenantMembersChangeTenantUserStatusRequest,
      call: RoutingCall,
  ): TenantMemberUserView {
    val claims = requireBearer(call, jwt)
    requirePathTenant(claims, tenantId)
    val tid = uuidOrNull(tenantId) ?: throw NotFoundError(MEMBER_NOT_FOUND)
    return suspendTransaction(db) {
      val (mrow, urow) = resolveMember(tid, userId)
      // 双写 member.status + user.status（fastapi/springboot 参照：成员可见性与账号状态联动）
      val dbStatus = memberStatusToDb(tenantMembersChangeTenantUserStatusRequest.status)
      val mid = mrow[TenantMemberTable.id]
      val uid = urow[SysUserTable.id]
      TenantMemberTable.update({ TenantMemberTable.id eq mid }) { st ->
        st[TenantMemberTable.status] = dbStatus
      }
      SysUserTable.update({ SysUserTable.id eq uid }) { st ->
        st[SysUserTable.status] = dbStatus
        st[SysUserTable.updatedAt] = OffsetDateTime.now()
      }
      val afterMember =
          TenantMemberTable.selectAll().where { TenantMemberTable.id eq mid }.singleOrNull()
              ?: throw NotFoundError(notFoundMessage(userId))
      toView(afterMember, urow, roleIdsOf(mid))
    }
  }

  // —— 私有件（suspend 但不开新事务：调用方必须已处于 suspendTransaction 内，禁嵌套事务）——

  /** {userId}（=sys_user.id）→ (member, user)；任一环节寻不到 → 404（fastapi _resolve_member 镜像）。 */
  private suspend fun resolveMember(tid: Uuid, userId: String): Pair<ResultRow, ResultRow> {
    val uid = uuidOrNull(userId) ?: throw NotFoundError(notFoundMessage(userId))
    val urow = SysUserTable.selectAll().where { SysUserTable.id eq uid }.singleOrNull()
    val mrow =
        TenantMemberTable.selectAll()
            .where { (TenantMemberTable.tenantId eq tid) and (TenantMemberTable.userId eq uid) }
            .singleOrNull()
    // user 先、member 后两段寻址共用一个 404 收口（detekt ThrowsCount ≤2）
    if (urow == null || mrow == null) throw NotFoundError(notFoundMessage(userId))
    return Pair(mrow, urow)
  }

  private suspend fun roleIdsOf(memberId: Uuid): List<Uuid> =
      TenantMemberRoleTable.selectAll()
          .where { TenantMemberRoleTable.memberId eq memberId }
          .toList()
          .map { it[TenantMemberRoleTable.roleId] }

  /** 扁平 TenantMemberUserView：status 读 member 行（S1）；时间戳 user 行优先（fastapi _flat_view 镜像）。 */
  private fun toView(
      mrow: ResultRow,
      urow: ResultRow,
      roleIds: List<Uuid>,
  ): TenantMemberUserView =
      TenantMemberUserView(
          id = urow[SysUserTable.id],
          tenantId = mrow[TenantMemberTable.tenantId],
          username = urow[SysUserTable.username],
          email = urow[SysUserTable.email],
          status = memberStatusFromDb(mrow[TenantMemberTable.status]),
          roleIds = roleIds.map { it.toString() },
          createdAt = iso(urow[SysUserTable.createdAt]),
          updatedAt = iso(urow[SysUserTable.updatedAt]),
      )

  companion object {
    const val DEFAULT_PAGE = 0
    const val DEFAULT_PAGE_SIZE = 20
    const val MIN_PAGE_SIZE = 1
    const val MAX_PAGE_SIZE = 100
    // 新建路径：sys_user.status=1（激活）+ tenant_member.status=1（active 立即可用，CT 契约面）
    const val CREATED_USER_STATUS: Short = 1
    const val CREATED_MEMBER_STATUS: Short = 1
    // plain: 密码家族约定（Phase 5 argon2 前置口径，AuthApiServiceImpl 同款）
    const val PLAIN_PASSWORD_PREFIX = "plain:"
  }
}

/** 404 文案小件提为文件级（detekt TooManyFunctions：类内函数数压回阈值内，语义不变）。 */
private fun notFoundMessage(userId: String): String = "$MEMBER_NOT_FOUND: $userId"

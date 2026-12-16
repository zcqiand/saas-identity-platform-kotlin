# 更新日志

格式照 `v<MAJOR>.<MINOR>.<PATCH>-<YYYYMMDD>`（tag 即放行：全量回归绿后打 tag）。

历史版本（tag 底账，明细见 git log）：

- `v0.2.3-20261210`（2026-12-10）— feat(cors): **CORS 中间件补装——SPA 直连面（switcher 七栈同步批收口，1.A⑮ ktor 槽 0%→满格）**：installCors（lab-kotlin 镜像，fastapi CORSMiddleware 同语义）+ AppConfig 第 7 键 SAAS_CORS_ALLOWED_ORIGINS（requireEnv fail-fast）+ ktor-server-cors 依赖；TDD 红目击（preflight 405/ACAO null 2F）→3 钉绿；env 契约 6→7 key（example/test/production 三件同批，L0.5 parity）；deploy 三处+origin 级 reconcile loop（fastapi 正典 6 origin：本域+vue/react/nextjs/flutter/angular）；ci.yml test env+smoke 容器同批灌键（新 fail-fast 键漏灌=CI 连红指纹前置避开）；全门 L0-L5 exit 0；tag v0.2.3-20261210 上线后 reconcile 生效。
- `v0.2.1-20261025`（2026-10-25）— docs(req): REQ-2026-003 收账——状态已完成（v0.2.0-20261025 首航全绿，prod 探针+hash 链闭合）
- `v0.2.0-20261025`（2026-10-25）— feat(docs): REQ-2026-003 swagger 文档面——shared openapi.yaml 派生零漂移 + webjar + 根跳转
- `v0.1.1-20261025`（2026-10-25）— fix(deploy): HEALTHCHECK --spider 发 HEAD 被 ktor /health 405——改 GET 真拉（首航指纹三）
- `v0.1.0-20261025`（2026-10-25）— fix(deploy): COPY 尾斜杠语义——dist 内容摊进 /app，ENTRYPOINT 改 /app/bin/app（CI 指纹二连）

## [Unreleased]

- fix(impl): **admin tenants DELETE 200→204 家族收敛（void op 模板缺陷族第二成员）** +
  T8 收官接线（域切片批 Task 8，REQ-2026-046，大切片批 spec
  `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）——
  ① T8 开工 CT 全量重盘（CONTRACT_TARGETS=nextjs,kotlin 双通道，saas_dev seeded）：
  首轮 **213/214，1 failed** = admin-tenants.test.ts I33 kotlin DELETE /admin/tenants/{id}
  期望 204 实得 200（CT 全靶严格 204、nextjs oracle 204；kotlin 独分歧）。定性 = AuthApi
  sessionsLogout 同族同形（void op 生成模板 `call.respond(Unit)` 串化 "{}" → 200，
  T7 CHANGELOG 债行家族第二成员）——修向 204，**生成区手改补丁一处（评审待认）**：
  AdminTenantsApi.kt adminTenantsDeleteTenant 路由 `call.respond(result)` →
  `respond(HttpStatusCode.NoContent)`，banner 注记在案（regen 会覆写，须修 ktor 生成器
  模板 void → respond(NoContent) 再重生，与 T7 债行同源同收口）；**既有测试改钉两处
  （非迁就）**：AdminTenantsWriteTest 首删/级联删原「200/204 容差」收严为精确 204
  （CT I33 全靶严格钉真值）。复跑 **214/214 全绿 0 failed**（exit 0，证据 log/json 落
  `_work/t8-ct-evidence/`）；本地全量 178 测 0 败（--rerun-tasks 强制真跑 + trace.json
  刷新）；gate L0-L5 exit 0。
  ② 镜像 GA 翻转两波（开发中→已上线③，凭 CT 214/214 0 failed 验收记录，tree_change
  --apply 免批通道）+ **contract-baseline job 接线**（照 saas-django ci.yml:156-269
  正典 kotlin 替换：PG16 saas_p2_test、7 键 env（SERVER_PORT=5109 + JWT 四件 +
  CORS + CONTRACT_CLEANUP_PG_URL）、无 DJANGO_* 键、本仓 `./gradlew --no-daemon run`
  探活 grep `'"ok":true'`（ktor 形状）、nextjs sibling 先 install 再 migrate、CT 步
  CONTRACT_TARGETS=nextjs,kotlin、deploy.needs 双闸）。
  **first-flight 收官**：run **49848584872**（commit 9c77f72，2026-12-17）—
  **test + contract-baseline 双绿**（contract-baseline 2m50s、deploy skipped=tag-only
  正确形态；CT 面全量 `CONTRACT_TARGETS=nextjs,kotlin` 0 failed）。三仓批
  （saas-django / lab-kotlin / saas-kotlin）contract-baseline 接线至此全在架。
- fix(impl): **语义修复双点——oauth 契约外字段剥离正式钉 + logout 200→204 家族收敛**
  （域切片批 Task 7，REQ-2026-046，大切片批 spec
  `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）——
  ① oauth authorize/token/refresh body 契约外 `tenantId` 剥离（CT M96.F02.I26/I27/I28
  四方比对，oauth.test.ts:31 OAUTH_BODY 形）：组合根 Json ignoreUnknownKeys=true 已随
  Task 2 落地（66f5201），本任务补正式回归钉 **OauthUnknownKeysTest** 三测（authorize
  200 {code,state} 且 code 行落库 scope/redirect/claim 租户照常；authorization_code 换对
  全形状 + code 一次性消费；refresh rotate 撤旧签新 + scope 携带——tenant 语义恒取 JWT
  claim 不取 body 额外字段）+ **形式 pre-flight 复核**（T1-T6 全挂载后全测试面 grep
  「malformed request body」/未知键拒绝断言零命中，无测试依赖未知键拒收；枚举值面不受
  该键影响——tokenUnsupportedGrantIs400 同配置绿；基线 175 测全绿 + 红目击实验双证）。
  TDD 红目击：临回退 Json.Default 复跑三测全 400（2026-12-16 测试 XML 留档），复即绿。
  ② logout 状态码家族收敛：**实测现行为 200（body "{}"）非 brief 所记 204**——生成模板
  `call.respond(Unit)` 把 Unit 经 ContentNegotiation 串化（SessionsLogoutTest 收严断言
  红目击 expected 204 实得 200 OK）——五源真值核（shared openapi.yaml 204 / nextjs
  route.ts:17 `status: 204` / rails `head :no_content` / go `WriteHeader(204)` / fastapi
  None→204；CT auth.test.ts:107-108 statuses.size==1 全靶同值断言）→ 修向 **204**，
  非 brief 字面的 200（brief「per nextjs oracle 200」前提经查不成立；若家族整体翻 200
  属 shared 契约面变更，人裁另批）。**生成区手改补丁一处（评审待认）**：AuthApi.kt
  sessionsLogout 路由 `call.respond(result)` → `respond(HttpStatusCode.NoContent)`——
  void op 生成模板 respond(Unit) 形状缺陷（T2/T4/T6 validate 族之外**新家族**），banner
  注记在案，regen 会覆写，须修 ktor 生成器模板（void → respond(NoContent)）再重生。
  **既有测试改钉一处（非迁就）**：SessionsLogoutTest 原「只断言 2xx」档位收严为精确
  204（原注释自设「非 204 → 停下报告」闸门，本次按五源真值落钉）。全量 **178 测
  0 败**；gate L0-L5 exit 0；镜像无新行不动树（M04.F03.I01/I02、M01.F04.I06 行已在且
  GA，fn map would-be 行报 task-7-report.md §6）。
- feat(impl): **M00.F01 admin tenants 写面 4 op + status 两态真值映射落地**（域切片批
  Task 6，REQ-2026-046，大切片批 spec
  `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）——
  AdminTenantsApiServiceImpl 补 create/get/patch/delete（nextjs admin-tenants oracle
  语义镜像：平台域守卫 4 op 全部 requireBearer 首行——verifyPathTenant(null) 镜像
  JWT 在场即放行，**不挂 requirePathTenant**（T3 AdminClients 平台面同款）；寻址契约
  path {id} = tenant.id UUID 列，坏 UUID → 404；**status 两态真值映射**——2026-12-05
  人裁 ADR-0057 收敛正典 = nextjs lib/status.ts tenantStatusFromSmallint（1=active
  其余=suspended），读路径（list/detail）回填库值，写侧 active→1/suspended→0，
  **本 impl 初版「读路径恒 active」quirk 拆除**（CT I63 种子锚绝对断言钉死停用租户读
  侧必须 suspended，恒 active = 四方同病共泳假绿位，saas-go I63 同族）；create
  tenantKey 平台唯一 dup 预检 409（PG 23505 oracle 镜像，uk_tenant_key）、新行
  status=active；patch 只动显式字段（全 null 短路回读现行行不触 DB 不刷
  updatedAt——oracle「patch 只有 updatedAt」分支镜像）+ updatedAt 必刷；delete 幂等
  （首删 200/204、重复删 404，oracle 语义；rails ifPresent 静默 204 档位不镜像）+
  级联清成员/角色绑定/角色/应用订阅（shared FK ON DELETE CASCADE 拓扑镜像，Exposed
  无 FK 声明故手工清）；既有 list（0 基合规）只改 status 真值映射其余不动。
  **既有测试改钉一处**（非迁就）：AdminTenantsListTest listTenantsLabConsumptionShape
  原钉 items[2] 恒 active（quirk 假绿位），改钉 = 按 tenantKey 查两态真值
  （t1=active/t3=suspended），修测试钉真值语义。**生成区手改补丁一处**
  （UpdateTenantRequest.validate()，评审待认）：optional+minLength 组合生成器缺陷
  （T2 email 判空族第三形态）——模板对 optional name 的校验未判空，`(name ?: "")`
  把缺席折成空串恒不过 minLength，PATCH 只带 status 的合法请求全被误拒 400；补丁 =
  两处长度检查加 `name != null &&` 判空守卫（invalid-string → 400 语义保留），regen
  会覆写，须先修 shared 生成管线（optional+minLength 组合判空）再重生成本仓。
  TDD：11 新测先红（10 败实证 2026-12-16T23:20:33+0800 red.json 在案，红因两类齐全
  = APINotImplemented 500 七测 + status 恒 active 一测，显式分页回显为回归钉即绿），
  phase red→green phase.py 凭证据手动翻转；后绿，全量 175 测 0 败；gate L0-L5
  exit 0。镜像登记免批（tree_change 类①）function-tree M00.F01（I02-I05）共 4 I 行
  （F 行已在、I01 已在，新行整体留开发中，GA 翻转留收官任务）。
- feat(impl): **M00.F05 租户应用订阅 4 op 落地**（域切片批 Task 5，REQ-2026-046，大切片批
  spec `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）——
  TenantApplicationsApiServiceImpl（nextjs tenants/[tenantId]/applications oracle 语义
  镜像 + saas-django 切片 T7 正典旁证：**tenant-scoped 面**每 op requireBearer 后
  requirePathTenant（T1 fix round 1 人裁统一模式）；list 0 基分页缺省 page=0/pageSize=20
  显值回显、pageSize clamp [1,100]、排序 created_at asc + id asc（django 正典家族定序，
  CT 不测序取确定性档位）、wrapper {items,page,pageSize,total}、expireTime null → 键省略
  （encodeDefaults=false 吃默认 null，oracle `?? undefined` 同形状）；subscribe 缺
  status=1 + expireTime ISO 落库（非 ISO → 400 "expireTime must be ISO datetime"，
  naive 无时区视作 UTC）、FK 目标先行校验（未知 clientId → 404 "Unknown clientId"，
  禁盲插撞 DB FK 500）、dup 预检 400 干净 message（CT I75 钉死非 nextjs 档位，nextjs
  oracle 409 分叉不镜像）、缺 clientId 400（生成区 validate 无约束，oracle zod min1
  镜像）、响应 200；update 寻址 (tenant_id, client_id) 字符串列（非 UUID id）、status
  契约 int32 数字透传（生成区必填 Int，nextjs normalizeStatus 字符串别名族不进本栈）、
  expireTime partial-update（null 不改——生成区 nullable 模型无法区分「缺席」与「显式
  null」，oracle 显式 null 清空分叉不可达）、miss → 404 "Subscription not found"；
  delete 幂等（首删 200/204、重复删 404，oracle 语义；rails ifPresent 静默 204 档位
  不镜像）；Application.kt 挂 TenantApplicationsApi。TDD：17 新测先红（17 败实证
  2026-12-16T22:50:42+0800 red.json 在案，phase red→green phase.py 凭证据手动翻转）
  后绿，全量 164 测 0 败；gate L0-L5 exit 0。镜像登记免批（tree_change 类①）
  function-tree M00.F05 F 行 + I01-I04 共 5 行（整体留开发中，GA 翻转留收官任务）。
- feat(impl): **M04.F04 菜单管理 7 op 落地**（域切片批 Task 4，REQ-2026-046，大切片批
  spec `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）——
  ClientMenusApiServiceImpl（nextjs clients/[clientId]/menus oracle 语义镜像：平台域守卫
  7 op 全部 requireBearer 首行——verifyPathTenant(null) 镜像 JWT 在场即放行，**不挂
  requirePathTenant**（T3 AdminClients 平台面同款）；寻址契约双层：path {clientId} 接受
  UUID 或 app code（nextjs client-resolver resolveClientRow 镜像——UUID 形态按
  oauth_client.id 匹配否则按 client_id 列匹配），sys_menu 查询一律用解析行 client_id
  列值；list 扁平数组排序 sortOrder asc/title asc；type smallint 映射
  directory=1/menu=2/button=3；create 缺省 parentId=零值 sentinel/sortOrder=0/status=1；
  patch 只动显式字段全 null 短路回读；delete 幂等（重复 404）+ 级联清子菜单与角色菜单
  授权（shared FK ON DELETE CASCADE 拓扑镜像手工清一层）；reorder 按数组下标写
  sortOrder 回该 app 全部菜单（path {menuId} 不动不校验归属——oracle 原样）；parent
  null → 顶级零值 sentinel，坏 UUID 400）；Application.kt 挂 ClientMenusApi。
  TDD：18 新测先红（18 败实证 2026-12-16T22:08:21+0800 red.json 在案，phase red→green
  phase.py 手动翻转）后绿，全量 147 测 0 败；gate L0-L5 exit 0。镜像登记免批
  （tree_change 类①）function-tree M04.F04（I01-I07）共 7 I 行（F 行已在，
  M04.F04 整体留开发中，GA 翻转留收官任务）。**偏差记录三则**：①nextjs oracle
  detail/parent 响应 status 字符串化（"active"/"disabled"）——契约 int32，ktor
  契约为准透传数字（T3 同裁定），不镜像；②生成区手改补丁
  CreateSysMenuRequest/UpdateSysMenuRequest.validate() parentId null 守卫——
  optional+uuid 组合生成器缺陷（裸 `Uuid.parse(parentId.toString())` 对缺省 null 直接
  400，全 create/PATCH 无 parentId 假红根因，UpdateSysUserRequest.validate() email
  null 守卫同族），regen 会覆写须修 shared 生成管线再重生（评审待认在册）；
  ③nextjs reorder 用 resolveClientId 后按 oauth_client.id（UUID）查 sys_menu——与
  resolver 自身注记「查 sys_menu 必须用 client_id 列值」相悖（code 形态数据回空），
  ktor 用解析行 client_id 列值查询（与 list/create 一致、feature 真可用），oracle
  字面查询 quirk 不镜像。另：nextjs create/patch 的 title min(2)max(64) 是本地防御性
  收紧超 TSP 契约（5.59 C-3 维持现状），生成区 validate 无该约束，不镜像。
- feat(impl): **M04.F01 应用维护 5 op + M04.F01.I06 公共 client 元数据 + M04.F02.I01
  启用/停用落地**（域切片批 Task 3，REQ-2026-046，大切片批 spec
  `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）——
  AdminClientsApiServiceImpl（nextjs admin-clients oracle 语义镜像：平台域守卫
  requireBearer 首行——verifyPathTenant(null) 镜像 JWT 在场即放行，**不挂
  requirePathTenant**（T1 tenant-scoped 模式不适用平台面）；寻址契约 path
  {clientId} = oauth_client.client_id 字符串列（9/7 SSOT pivot）；list 0 基分页
  page=0/pageSize=20 显值回显、pageSize clamp [1,100]、排序 createdAt DESC
  （oracle 原样无次键）；create 缺省 atv 3600/rtv 86400/autoApprove false/status=1
  + secret plain: 前缀 + dup clientId 409（PG 23505 镜像，Errors.kt 新增
  ConflictError + Application.kt StatusPages 409 CONFLICT 信封）；patch 只动显式
  字段（全 null 短路回读现行行不触 DB 不刷 updatedAt——oracle 同分支镜像）+
  updatedAt 必刷；status 端点 smallint 数字透传往返；delete 幂等（重复删 404）+
  级联清五依赖（sys_menu/oauth_code/oauth_access_token/oauth_refresh_token/
  tenant_application——shared FK ON DELETE CASCADE 拓扑镜像，Exposed 无 FK 声明
  故手工清））+ ClientsApiServiceImpl（**无守卫公开端点**（Review Focus 3）：只回
  active 行 status=1 过滤、只露 {clientId,clientName,status} 三键，无 Bearer 200
  形状断言钉死）。Security.kt 补 CLIENT_NOT_FOUND 单源 + PLAIN_PASSWORD_PREFIX
  上收单源（TenantMembers impl 同批去重）；Application.kt 挂 AdminClientsApi +
  ClientsApi。TDD：16 新测先红（16 败实证 2026-12-16T21:38:43+0800 red.json 在
  案）后绿，全量 128 测 0 败；gate L0-L5 exit 0。镜像登记免批（tree_change 类①）
  function-tree M04.F01（I01-I06）+ M04.F02.I01 共 7 I 行 + 2 F 行，GA 翻转留收官
  任务。**偏差记录**：nextjs oracle GET/PATCH detail 响应 status 转字符串
  "active"/"disabled"（statusFromSmallint）——契约模型 OAuthClient.status 是
  int32，ktor 契约为准透传 smallint 数字（CT I45/I49 断言面为数字，比对面
  drop ["code","message",...] 骨架比对不受影响），不镜像 oracle 字符串化 quirk。
  fn map would-be 行报 task-3-report.md §6。
- feat(impl): **M00.F02 租户成员 6 op + M01.F02 角色成员 1 op 落地**（域切片批
  Task 2，REQ-2026-046，大切片批 spec
  `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）——
  TenantMembersApiServiceImpl（fastapi members_impl 镜像 = springboot
  TenantMembersController 语义：list 0 基分页 page=0/pageSize=20 显值回显、
  pageSize clamp [1,100]、status DB 级过滤照 total 计数、排序
  member.createdAt DESC + id ASC、userless member 静默滤掉；create email 缺失/空
  400 + password 无密 400（复用语义未实装，CT relink 比对面不含 ktor）+ dup
  预检 400 + sys_user/tenant_member 双行 plain: 前缀 status=1；update 只动
  email/mobile；status 双写 member+user；PUT roles 整批替换 + 外来/坏 roleId
  静默忽略（只认本租户 sys_role）；delete 只断 membership（sys_user 保留、
  绑定连带清、重复删 404 幂等）），7 op 全部 requireBearer 后 requirePathTenant
  （T1 fix round 1 统一模式）；Security.kt 补 memberStatusToDb 逆映射 +
  MEMBER_NOT_FOUND 单源；Application.kt 挂 TenantMembersApi + Json
  ignoreUnknownKeys=true（契约外字段剥离，5.13-① 第一层）。TDD：20 新测先红
  （17 败实证，red.json 在案）后绿，全量 111 测 0 败；gate L0-L5 exit 0。
  镜像登记免批（tree_change 类①）function-tree M00.F02（I01-I05/I08，I06/I07
  已废弃不镜像）+ M01.F02.I01 共 7 I 行，GA 翻转留收官任务。**两枚指纹挂账
  评审待认**：①生成区手改补丁 UpdateSysUserRequest.validate() email 正则
  null 守卫（optional+email 组合生成器缺陷，全 PATCH 无 email 400 假红根因；
  regen 会覆写，须修 shared 生成管线再重生——**同一裸 `matches(email.toString())`
  缺陷模式全仓共 5 处生成模型**：UpdateSysUserRequest.kt:71 / CreateSysUserRequest.kt:71
  / SysUser.kt:77 / CurrentUser.kt:47 / TenantMemberUserView.kt:89（另
  TenantMembersListTenantUsers200Response.kt:36 链式 items.forEach{it.validate()}），
  本批只手改 UpdateSysUserRequest（活缺陷面），其余 4 处休眠面**不**本批手改、
  随 shared 生成器模板修复全家族 regen 波一并退役）；② Json
  ignoreUnknownKeys=true 是 Application.kt 全局面配置（缺省抛
  SerializationException→400，与四后端 zod strip/pydantic ignore-extra
  契约面漂移）。fn map would-be 行报 task-2-report.md §6。
  **Fix round 1（评审人裁三修复+两记录）**：Minor-3 dup 预检 firstOrNull 替
  singleOrNull（or 查询双命中——username 撞 A 且 email 撞 B——Flow.singleOrNull
  抛 IllegalStateException=500，oracle fastapi 约束撞=400；新回归钉
  createMemberCrossCollisionUsernameAndEmailIs400 先红 2026-12-16T21:22:35+0800
  red.json 在案后绿）；Minor-4 删 impl password null 死代码分支（生成区
  validate `(password ?: "").length < 8` 已 400 null/短密，generated plugin
  路由面必调 validate；email 检查保留且生成区补丁后为实拦）；Minor-5 测试注释
  字面量对齐（"short7"=6 字符）。全量 112 测 0 败；gate L0-L5 exit 0。
- feat(impl): **M00.F03 租户角色 5 op + M00.F04 角色菜单授权 3 op 落地**（域切片批
  Task 1，REQ-2026-046，大切片批 spec
  `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）——
  TenantRolesApiServiceImpl（list 0 基分页 page=0/pageSize=20 显值回显、pageSize
  clamp [1,100]、clientId 过滤照 nextjs oracle 不启用；create status=1/isPreset
  缺省 false；patch role_name/description/status；delete 连带清 sys_role_menu +
  tenant_member_role，重复删 404）+ TenantRoleMenusApiServiceImpl（GET 回显、
  PUT 整批差量替换=单事务、未知 menuId 前置 400 不触达写路径、DELETE 幂等清空），
  三钉纪律（每 op 首行 requireBearer / 只返回或抛 typed error / Exposed
  suspendTransaction(db)）；Application.kt 挂 TenantRolesApi +
  TenantRoleMenusApi。TDD：17 新测先红（404 未挂载实证）后绿，全量 89 测 0 败；
  gate L0-L5 exit 0。镜像登记免批（tree_change 类①）function-tree M00.F03/F04
  共 8 I 行（F04.I01 已废弃不镜像），GA 翻转留收官任务。fn map 行集为模型不可写
  面——would-be 行（M00.F03/F04 全族 + 两 impl 文件/两测试文件/Application.kt）
  已报人批（task-1-report.md §fn-map）。**Fix round 1（评审人裁）**：补 tenant
  归属守卫——8 op 全部 requireBearer 后 requirePathTenant（Security.kt 新增，
  nextjs verifyPathTenant 镜像：token tenant_id ≠ 路径 tenantId 或 claim 缺失 →
  401；坏路径 UUID ktor 404 vs nextjs 401 边缘分折注释在案不追平）；此前
  AdminTenants 先例不适用（该面 nextjs 亦平台域 bearer-only，roles/menus 非同一
  形态）；裁定为后续 tenant-scoped 面（T2 members / T5 applications）统一模式。
  同批 ROLE_NOT_FOUND 去重单源至 Security.kt。TDD：2 守卫测先红（401 期望
  得 200/404，red.json 20:27:53Z 在案）后绿，全量 91 测 0 败；gate L0-L5
  exit 0。
- refactor(contract 回放 2026-12-08 人裁①③批)：**invitations 退役 + oauth authorize
  scope 必填**，shared 0aa9bf7（Phase A）回放本仓——纯生成区回放（gen-shared.sh
  regen），手写 impl 零改动。
  ①shared op `POST /tenants/{tenantId}/members/invitations`（M00.F02.I06）移除
  （nextjs 缺失 405 阻塞 flutter，人裁按退役处理）：生成区 Paths.kt 删 invitations
  路径常量、TenantMembersApi 无 invite 方法；本仓手写侧无 invitations 实现（探明
  零删除面）。②shared `AuthorizeCodeRequest.scope` optional→required
  （`@minLength(1)`）：生成模型 `val scope: kotlin.String`（原 `String?`）——ktor
  ContentNegotiation 反序列化缺字段即 400，OauthApiServiceImpl 落库侧直接消费
  非空 scope（原 nullable 形即家族「缺/空 400」语义，本批由生成面钉死）。
  resources/api-docs/openapi.yaml 副本随 regen 同步。兄弟仓同步清单（同批回放）：
  shared（主批）/ nextjs（零改动）/ aspnetcore 66b1801 / springboot d28add2 /
  rails / laravel / fastapi / contract-test / flutter（codegen + 邀请 UI 移除）；
  go / django 探明零改动。
- chore(rename): 系统显示名统一（suite 全家族批）——「实验室管理系统」→「建筑工程实验室管理系统」；「身份平台」名称位（标题/品牌/包描述/UI 标签）→「SaaS 多租户多应用身份平台」，行文短称保留。同批兄弟仓同节奏提交。

# 功能清单（Function Tree）— SaaS 多租户多应用身份平台 Kotlin/Ktor 端

> **全体系唯一锚点。** 需求、流程、设计、测试都引用这里的 ID。
> 不在这里的 ID 是悬空引用，L5 门会拦。**改功能，先改这份表。**

## 编号规则

| 层级 | 名称 | 格式 | 含义 |
|---|---|---|---|
| 一级 | 功能模块 | `M01` | 业务域边界，通常对应一级菜单 |
| 二级 | 功能 | `M01.F01` | 一个完整业务步骤 / 独立闭环流程 / 数据管理页面 |
| 三级 | 功能子项 | `M0x.F0y.I0z` | 技术交付单元 / 权限挂载点。对应一个 API 接口、页面组件、图表区块或权限控制点 |

**硬规则**

1. 编号单调递增，永不复用。废弃改状态，不删行。
2. 子项编号必须以父级为前缀。
3. 一个子项 = 一个权限点。权限码即 ID，不另起一套编码。
4. 拆不出子项的功能 → 它其实是子项，往上并。子项超 20 个 → 它其实是模块，往下拆。

**状态**：`规划` | `开发中` | `已上线` | `已废弃`
**子项类型**：`页面` | `标签页` | `查询` | `按钮` | `报表` | `接口`
**交付**：`前端+后端` | `仅前端` | `仅后端` | `后端`

---

## 模块总览

| 模块 ID | 模块名称 | 说明 | 状态 |
|---|---|---|---|
| M00 | 租户管理 | 平台域租户维护与成员/角色/应用配置（镜像自 shared） | 已上线 |
| M01 | 用户管理 | 当前用户身份与跨租户成员关系（镜像自 shared） | 已上线 |
| M04 | 应用管理 | 应用/认证/菜单（镜像自 shared） | 已上线 |

---

## M00 租户管理

| 功能 ID | 功能名称 | 说明 | 状态 |
|---|---|---|---|
| M00.F01 | 租户维护 | 平台 admin 范围管理租户（与旧 M00.F01 同 op） | 已上线 |
| M00.F02 | 租户成员 | tenant-scoped 成员 CRUD + 邀请/接受/状态（旧 M01.F01 + 部分 M01.F02 + 旧 M01.F03） | 已上线 |
| M00.F03 | 租户角色 | tenant × client 作用域角色 CRUD（旧 M02.F01） | 已上线 |
| M00.F04 | 角色权限 | role↔permission 矩阵 + 角色菜单授权（旧 M02.F02 + 旧 M09.F01/F02） | 已上线 |
| M00.F05 | 租户应用 | `tenant_application` 订阅管理（旧 M04.F04） | 已上线 |

### M00.F01 租户维护

> 域切片批 Task 6（REQ-2026-046，大切片批 spec `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）：4 op 写面镜像自 shared BASE（status 两态真值映射，ADR-0057）。

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M00.F01.I01 | 租户列表 | 接口 | 前端+后端 | 平台 admin 分页查看全部租户（含名称/状态过滤；`admin-tenants.tsp:8`） | 已上线 |
| M00.F01.I02 | 创建租户 | 接口 | 前端+后端 | 注册新租户并绑定初始管理员与默认配置（契约面 `admin-tenants.tsp:19` createTenant；绑定副作用系 2026-09-12 人裁，不在 @doc） | 已上线 |
| M00.F01.I03 | 租户详情 | 接口 | 前端+后端 | 查看单个租户的完整配置（含状态/到期时间/订阅应用数；`admin-tenants.tsp:24`） | 已上线 |
| M00.F01.I04 | 更新租户 | 接口 | 前端+后端 | 修改租户名称、状态或到期时间等基础字段（`admin-tenants.tsp:29`） | 已上线 |
| M00.F01.I05 | 删除租户 | 接口 | 前端+后端 | 移除租户并级联清理其成员、角色与应用订阅（`admin-tenants.tsp:34`） | 已上线 |

### M00.F02 租户成员

> op 落表：`tenant_member` + `sys_user`（panorama §2.3；sys_user 全局共享，member 行 per-tenant）。
> 域切片批 Task 2（REQ-2026-046，大切片批 spec `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）：6 op 镜像自 shared BASE（I06 邀请/I07 接受邀请已废弃不进本仓——2026-12-08 人裁①邀请链全家族退役）。

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M00.F02.I01 | 成员列表 | 接口 | 前端+后端 | 查看租户内全部成员（分页+角色/状态过滤；`tenant-members.tsp:11`） | 已上线 |
| M00.F02.I02 | 创建成员 | 接口 | 前端+后端 | 在租户下创建成员记录，可一并绑定默认角色（`tenant-members.tsp:20`） | 已上线 |
| M00.F02.I03 | 成员详情 | 接口 | 前端+后端 | 查看成员完整信息（含所属租户、当前角色与状态；`tenant-members.tsp:24`） | 已上线 |
| M00.F02.I04 | 更新成员 | 接口 | 前端+后端 | 修改成员的姓名/邮箱/电话等基础字段（不动角色关系；`tenant-members.tsp:29`） | 已上线 |
| M00.F02.I05 | 删除成员 | 接口 | 前端+后端 | 解除成员与租户的关系（不删除全局用户记录；`tenant-members.tsp:38`） | 已上线 |
| M00.F02.I08 | 状态切换 | 接口 | 前端+后端 | 启用/停用成员账号（不影响全局用户记录；`tenant-members.tsp:61`） | 已上线 |

### M00.F03 租户角色

> op 落表：`sys_role`（panorama §2.1；作用域 = `tenant_id` × `client_id`）。
> 域切片批 Task 1（REQ-2026-046，大切片批 spec `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）：5 op 镜像自 shared BASE。

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M00.F03.I01 | 角色列表 | 接口 | 前端+后端 | 查看租户×client 作用域下全部角色（分页+过滤；`tenant-roles.tsp:8`） | 已上线 |
| M00.F03.I02 | 创建角色 | 接口 | 前端+后端 | 新建一个租户×client 作用域的自定义角色（`tenant-roles.tsp:17`） | 已上线 |
| M00.F03.I03 | 角色详情 | 接口 | 前端+后端 | 查看角色元信息（名称/描述/作用域；`tenant-roles.tsp:21`） | 已上线 |
| M00.F03.I04 | 更新角色 | 接口 | 前端+后端 | 修改角色名称或描述（不动权限与菜单绑定；`tenant-roles.tsp:26`） | 已上线 |
| M00.F03.I05 | 删除角色 | 接口 | 前端+后端 | 移除角色并清理所有成员角色绑定与权限关联（`tenant-roles.tsp:35`） | 已上线 |

### M00.F04 角色权限

> op 落表：`role_permissions` + `sys_role_menu`（panorama §2.1 / §2.3）。配置视角：role 这个身份能做什么（permission + 哪些菜单）。
> 域切片批 Task 1（REQ-2026-046）：3 op 镜像自 shared BASE（I01 已废弃不进本仓——契约端点已随 v0.3.0 重组退役）。

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M00.F04.I02 | 角色已授权菜单查询 | 接口 | 前端+后端 | 查看角色当前已分配的菜单 ID 列表（用于 UI 勾选回显；`tenant-role-menus.tsp:9`） | 已上线 |
| M00.F04.I03 | 整批设置角色菜单 | 接口 | 前端+后端 | 用菜单 ID 集合覆盖角色菜单授权（PUT 全量替换；`tenant-role-menus.tsp:17`） | 已上线 |
| M00.F04.I04 | 清空角色菜单 | 接口 | 前端+后端 | 清空角色所有菜单授权（角色登录后不再渲染菜单；`tenant-role-menus.tsp:26`） | 已上线 |

### M00.F05 租户应用

> op 落表：`tenant_application`（panorama §2.3；订阅 clientId 维度，FK → oauth_client.client_id）。
> 域切片批 Task 5（REQ-2026-046，大切片批 spec `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）：4 op 镜像自 shared BASE。

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M00.F05.I01 | 列出租户应用 | 接口 | 前端+后端 | 查看租户当前订阅的全部应用（含状态/到期时间；`tenant-applications.tsp:8`） | 已上线 |
| M00.F05.I02 | 订阅应用 | 接口 | 前端+后端 | 为租户启用应用订阅（绑定 clientId 与生效时间；`tenant-applications.tsp:16`） | 已上线 |
| M00.F05.I03 | 更新应用订阅 | 接口 | 前端+后端 | 修改订阅的状态或到期时间（`tenant-applications.tsp:23`） | 已上线 |
| M00.F05.I04 | 移除应用订阅 | 接口 | 前端+后端 | 取消应用订阅（不删除应用本体；`tenant-applications.tsp:32`） | 已上线 |

---

## M01 用户管理

| 功能 ID | 功能名称 | 说明 | 状态 |
|---|---|---|---|
| M01.F01 | 用户维护 | 当前用户 whoami（旧 M00.F02.I01） | 已上线 |
| M01.F02 | 角色成员 | 给 member 分配角色（member→role binding；与 M00.F02 字段维护是不同维度） | 已上线 |
| M01.F03 | 租户成员 | 当前用户的跨租户成员关系 + 切换（旧 M00.F02.I02-I03） | 已上线 |
| M01.F04 | SSO 登录 | 密码登录 + 失败锁定 + 登出（ktor 契约面；Phase 3 首个纵切） | 已上线 |

### M01.F01 用户维护

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M01.F01.I01 | 当前用户 whoami | 查询 | 前端+后端 | 返回当前会话用户的基础身份信息（id/email/displayName；`me.tsp:8`） | 已上线 |

### M01.F02 角色成员

> op 落表：`tenant_member_role`（panorama §2.3）。**与 M00.F02 字段维护不同维度**——M00.F02 管 member 自身字段/状态；M01.F02 管 member↔role 关系。
> 域切片批 Task 2（REQ-2026-046）：1 op 镜像自 shared BASE。

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M01.F02.I01 | 分配角色 | 接口 | 前端+后端 | 用角色 ID 集合全量覆盖该成员的当前角色绑定（`tenant-members.tsp:43`） | 已上线 |

### M01.F03 租户成员

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M01.F03.I01 | 列出我的租户成员关系 | 查询 | 前端+后端 | 查看当前用户在指定应用下所属的全部租户成员身份（`me.tsp:13`） | 已上线 |
| M01.F03.I02 | 切换当前租户 | 接口 | 前端+后端 | 把当前会话切换到指定租户，更新后续请求的 tenantId 上下文（`me.tsp:18`） | 已上线 |

### M01.F04 SSO 登录

> 鉴权入口：密码登录 + 失败锁定 + 登出。语义参照：fastapi auth_impl（锚 springboot AuthController）。
> I02 失败锁定于 2026-09-19 人裁并入 I01（I01 描述含「连续 5 次密码错→423」语义），本仓测试锚 I01。

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M01.F04.I01 | 密码登录 | 接口 | 前端+后端 | 邮箱+密码换取 access_token + refresh_token（HS256 JWT，token 对落库）；连续 5 次密码错锁 15 分钟，窗口内 423 空体；401 同语义不泄露存在性；availableTenants=active membership ∩ 客户端订阅（订阅空集不过滤） | 已上线 |
| M01.F04.I06 | 登出（本地清理 + 全局 SSO） | 接口 | 前端+后端 | `/auth/logout` 本地 no-op 成功（fastapi sessions_logout 镜像；全局 SSO 归 IdP 面） | 已上线 |

> I03（密码登录UI，仅前端）不进本后端树；I02/I04/I05/I07 见下方「已废弃功能子项」。

---

## M04 应用管理

| 功能 ID | 功能名称 | 说明 | 状态 |
|---|---|---|---|
| M04.F01 | 应用维护 | 应用 CRUD + 公共元数据（旧 M04.F01 + 旧 M04.F05） | 已上线 |
| M04.F02 | 应用启用/停用 | `status` 字段切换（旧 M04.F02） | 已上线 |
| M04.F03 | 身份认证 | OAuth authorize + token + refresh（旧 M04.F03.I07-I09） | 已上线 |
| M04.F04 | 菜单管理 | 菜单 CRUD + 结构 + 当前用户菜单（旧 M08 + 旧 M09 渲染部分） | 已上线 |

### M04.F01 应用维护

> op 落表：`oauth_client`（panorama §2.5；寻址契约 path {clientId} = client_id 字符串列，9/7 SSOT pivot）。
> 域切片批 Task 3（REQ-2026-046，大切片批 spec `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）：6 op 镜像自 shared BASE（5 op 平台域 bearer-only + I06 apps-public 无守卫公开端点）。

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M04.F01.I01 | OAuth 应用列表 | 接口 | 前端+后端 | 【平台】平台 admin 列出全部 OAuth 应用（分页+过滤；`admin-clients.tsp:8`） | 已上线 |
| M04.F01.I02 | 创建 OAuth 应用 | 接口 | 前端+后端 | 【平台】注册新 OAuth client（含 redirect_uri 白名单与密钥生成；`admin-clients.tsp:12`） | 已上线 |
| M04.F01.I03 | OAuth 应用详情 | 接口 | 前端+后端 | 【平台】查看应用完整配置（密钥仅回指纹，不返明文；`admin-clients.tsp:16`） | 已上线 |
| M04.F01.I04 | 更新 OAuth 应用 | 接口 | 前端+后端 | 【平台】修改名称/redirect_uri 白名单/允许的 scope 等（`admin-clients.tsp:21`） | 已上线 |
| M04.F01.I05 | 删除 OAuth 应用 | 接口 | 前端+后端 | 【平台】移除应用并吊销该 client 名下所有 access/refresh token（`admin-clients.tsp:26`） | 已上线 |
| M04.F01.I06 | 公共 client 元数据 | 接口 | 前端+后端 | 公开端点匿名可读 clientId/name/logo（供登录页应用选择；`clients.tsp:10`） | 已上线 |

### M04.F02 应用启用/停用

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M04.F02.I01 | 启用/停用应用 | 接口 | 前端+后端 | 【平台】切换 status 字段；禁用后该 client 的所有 OAuth/token 端点立即拒绝（`admin-clients.tsp:32`） | 已上线 |

### M04.F03 身份认证

> 鉴权入口：authorize 签发 + token 双 grant。Bearer-claims 制非 session（四家共同语义）。
> 语义参照：fastapi oauth_impl。

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M04.F03.I01 | 授权码签发 | 接口 | 前端+后端 | 校验 Bearer claims + redirect_uri 白名单后签发一次性 authorization_code（5 分钟，落 oauth_code；`oauth.tsp:10`） | 已上线 |
| M04.F03.I02 | OIDC token 端点（双 grant） | 接口 | 前端+后端 | `/oauth/token` 接收 authorization_code / refresh_token 双 grant，返回 access_token（可同时轮换 refresh_token；`oauth.tsp:15`；合并 I03） | 已上线 |

### M04.F04 菜单管理

> op 落表：`sys_menu` + `sys_role_menu`（panorama §2.1；寻址契约 path {clientId} 接受 UUID 或 app code——nextjs client-resolver resolveClientRow 镜像，sys_menu 查询一律用 client_id 列值）。
> 域切片批 Task 4（REQ-2026-046，大切片批 spec `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`）：7 op 镜像自 shared BASE（平台域 bearer-only——nextjs verifyPathTenant(null) 镜像，不挂 requirePathTenant）。

| 子项 ID | 名称 | 类型 | 交付 | 说明 | 状态 |
|---|---|---|---|---|---|
| M04.F04.I01 | 菜单列表 | 接口 | 前端+后端 | 查看应用下全部菜单（含层级结构；`client-menus.tsp:8`） | 已上线 |
| M04.F04.I02 | 创建菜单 | 接口 | 前端+后端 | 新建菜单项（含父子关系/icon/path/权限码；`client-menus.tsp:12`） | 已上线 |
| M04.F04.I03 | 菜单详情 | 接口 | 前端+后端 | 查看菜单完整字段（`client-menus.tsp:16`） | 已上线 |
| M04.F04.I04 | 更新菜单 | 接口 | 前端+后端 | 修改菜单名称/path/icon/权限码（不动父子结构；`client-menus.tsp:21`） | 已上线 |
| M04.F04.I05 | 删除菜单 | 接口 | 前端+后端 | 删除菜单并级联清理子菜单与角色菜单授权（`client-menus.tsp:30`） | 已上线 |
| M04.F04.I06 | 同级排序 | 接口 | 前端+后端 | 调整同级菜单的排序顺序（`client-menus.tsp:35`） | 已上线 |
| M04.F04.I07 | 切换父级 | 接口 | 前端+后端 | 把菜单移动到另一父级下（`client-menus.tsp:44`） | 已上线 |
| M04.F04.I08 | 当前用户有效菜单 | 查询 | 前端+后端 | 渲染当前用户在指定应用/租户下有权访问的菜单树（详见 me-menus.md；`me.tsp:26`） | 已上线 |

---

## 已废弃功能子项

> 所有 `已废弃` / `已迁移` 状态的功能子项统一汇总到这里，**按子项 ID 顺序排列**。
> 模块级（F 级及以上）的已废弃 / 已迁移状态保留在各模块章节内说明；本节只收 I 级。
>
> 列字段说明：
> - **模块归属**：该 I 所属 F 所在模块（用于跨模块检索）
> - **迁移去向**：若为「已迁移」，标注新 ID；若为「已废弃」，说明废弃原因

| 子项 ID | 名称 | 模块归属 | 迁移去向 | 状态 |
|---|---|---|---|---|
| M01.F04.I02 | 失败锁定 | M01 SSO 登录 | 并入 M01.F04.I01（2026-09-19 人裁：I01 描述已含 5 次→423 语义） | 已废弃 |
| M01.F04.I04 | OIDC Code 换取 | M01 SSO 登录 | 合并到 M04.F03.I02 authorization_code grant（saas-2026-09-16-001+003） | 已废弃 |
| M01.F04.I05 | refresh token | M01 SSO 登录 | 合并到 M04.F03.I02 refresh_token grant（saas-2026-09-16-001+003） | 已废弃 |
| M01.F04.I07 | 登出（全局 SSO） | M01 SSO 登录 | 合并到 M01.F04.I06（2026-09-19 人裁） | 已废弃 |

---

## 维护约定

- 谁改功能，谁改表，同一个 commit。
- `规划` → `开发中`：必须先有需求文档引用它。
- `开发中` → `已上线`：L5 会警告它缺设计映射与测试引用。警告不阻断，由人裁量。
- **已废弃 / 已迁移 I 级子项**：从原 F 段移到「已废弃功能子项」段，不删除行；F 级保留在新结构下。

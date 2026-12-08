# 更新日志

格式照 `v<MAJOR>.<MINOR>.<PATCH>-<YYYYMMDD>`（tag 即放行：全量回归绿后打 tag）。

历史版本（tag 底账，明细见 git log）：

- `v0.2.1-20261025`（2026-10-25）— docs(req): REQ-2026-003 收账——状态已完成（v0.2.0-20261025 首航全绿，prod 探针+hash 链闭合）
- `v0.2.0-20261025`（2026-10-25）— feat(docs): REQ-2026-003 swagger 文档面——shared openapi.yaml 派生零漂移 + webjar + 根跳转
- `v0.1.1-20261025`（2026-10-25）— fix(deploy): HEALTHCHECK --spider 发 HEAD 被 ktor /health 405——改 GET 真拉（首航指纹三）
- `v0.1.0-20261025`（2026-10-25）— fix(deploy): COPY 尾斜杠语义——dist 内容摊进 /app，ENTRYPOINT 改 /app/bin/app（CI 指纹二连）

## [Unreleased]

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

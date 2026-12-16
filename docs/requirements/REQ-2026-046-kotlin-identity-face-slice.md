# REQ-2026-046 saas-kotlin 身份面切片（三仓身份面补齐批·kotlin 仓）

| 项 | 值 |
|---|---|
| 提出人 | 用户 |
| 提出日期 | 2026-12-15 |
| 优先级 | P1 |
| 状态 | 已完成 |
| 关联 ADR | — |
| 批 spec | `docs/superpowers/specs/2026-12-15-identity-face-slice-batch-design.md`（2026-12-15 人批启动，三仓批：saas-django / lab-kotlin / saas-kotlin） |

## 1. 需求描述

REQ-2026-046 把「每仓 vs nextjs 基准一致性」做成 deploy 前置双闸（contract-baseline），
本仓（saas-identity-platform-kotlin，X09 ktor）为三仓身份面补齐批收官仓：CT 开工全量
重盘 78 failed → T1-T7 八域挂载 33 op + AdminTenants 补 4 op + status 两态真值 +
oauth 未知键剥离回归钉 + logout 200→204 家族收敛 → T8 收官（CT 0 failed 复盘 +
GA 翻转 + contract-baseline job 接线 + first-flight）。

实现面以 shared 契约生成物为准（API 面只认生成物），比对基准钉死 nextjs
（REQ-2026-046 oracle 裁定；probes[0] 时代结束）。

## 2. 验收标准

| 编号 | 场景 | 操作 | 预期（则） |
|---|---|---|---|
| AC-1 | 双靶 live（nextjs :5101 oracle + 本仓 :5109，saas_dev seeded） | CT 全量 `CONTRACT_TARGETS=nextjs,kotlin` | 0 failed（终态 214/214） |
| AC-2 | 本地全量 | `gradle test -Dharness.trace=true --rerun-tasks` | 全绿 0 败 + trace 刷新（ktor UP-TO-DATE 指纹防） |
| AC-3 | suite 门禁 | `gate.py -p saas-identity-platform-kotlin` | L0-L5 exit 0 |
| AC-4 | CI 面新增 contract-baseline job | push master 触发 | test + contract-baseline 双绿（deploy tag-only 不动） |
| AC-5 | 镜像树 | GA 翻转 | 身份面全部行 开发中→已上线③（免批凭本 REQ 验收记录） |

## 3. 任务拆解（批 spec T1-T8 本仓映射）

| 任务 | 内容 | 状态 |
|---|---|---|
| T1 | 八域挂载 33 op（M00.F02-F04 / M01.F01-F03 / M04.F01/F02/F04 等） | 已完成（2026-12-16） |
| T2-T5 | 成员/角色/菜单/订阅/应用域 impl + mirror 登记 | 已完成（2026-12-16） |
| T6 | AdminTenants 写面 4 op + status 两态真值映射（I63 quirk 拆除） | 已完成（2026-12-16） |
| T7 | oauth ignoreUnknownKeys 回归钉 + logout 204 家族收敛 | 已完成（2026-12-16） |
| T8 | CT 0 failed 复盘 + admin tenants DELETE 200→204 收敛 + GA 翻转 + contract-baseline 接线 + first-flight | 已完成（2026-12-17） |

## 4. 功能影响

身份面 51 行（M00/M01/M04 三域 + 10 feature + 38 op）镜像登记与实现均已在
`docs/functions/function-tree.md`（T1-T7 各域 mirror 免批落地，令牌均已焚）；
T8 执行 开发中→已上线③ GA 翻转（免批类 ③，凭 §5 验收记录）。

## 5. 人工验收记录（身份面切片批 T8 收官，2026-12-17）

| 项 | 值 |
|---|---|
| 证据 1 | CT 双靶 live `CONTRACT_TARGETS=nextjs,kotlin` 全量 **214/214、0 failed**（2026-12-17，双通道真后端 saas_dev seeded；首盘 213/214 1 failed=admin tenants DELETE 200 vs 204，同日收敛复跑 0 failed；取证 `_work/t8-ct-evidence/`） |
| 证据 2 | 本地全量 **178 测 0 败** + gate **L0-L5 exit 0**（66 条目引用完整，trace `--rerun-tasks` 真跑刷新；2026-12-17） |
| 证据 3 | spec 人批链：批 spec `2026-12-15-identity-face-slice-batch-design.md` 2026-12-15 人批启动；T1-T7 review 链全通过（progress.md 在案） |
| 结论 | **人工验收通过**（2026-12-17，凭上述机制证据 + spec 人批链；GA 翻转 mirror 免批类凭本记录执行） |

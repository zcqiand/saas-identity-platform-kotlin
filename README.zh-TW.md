# SaaS 多租戶多應用身份平臺 Kotlin/Ktor 端

[English](README.md) | [简体中文](README.zh-CN.md) | 繁體中文 | [日本語](README.ja.md)

SaaS 多租戶多應用身份平臺 Kotlin/Ktor 端（`saas-identity-platform-kotlin`）——一句話系統定位（待補）。

本倉為《（書稿資訊待補）》案例（待補）的可執行配套工程，是書稿程式碼塊的 **source of truth**。

## 快速開始

```bash
# 前置：gradle 在 PATH（本机 gradle-9.8.1，见 memory: gate-ops-ledger）
gradle ktfmtCheck       # L1 格式
gradle detekt           # L2 静态
gradle compileKotlin    # L3 编译
gradle test             # L4 测试
gradle run              # 本地起服务（mainClass io.xr.harness.ApplicationKt，SERVER_PORT=5109）
```

## 功能特性

按特性分點描述核心功能（見 `docs/functions/function-tree.md`）。

## 技術棧

| 技術 | 版本 |
| :--- | :--- |
| Kotlin / Ktor | 版本全集見 version-lock.json（gradle 9.8.1 / detekt / ktfmt / exposed…） |

> 依賴版本與 `version-lock.json` 的 `version_lock` 一致，不引入 lock 外的庫。

## 配套書籍及章節對映

| 章 | 主題 | 對應原始檔 |
| :--- | :--- | :--- |
| （待補） | | |

### 書一《Kotlin 從入門到專案實踐》（卷四）

- 書稿定位：xr-know-020，第 32、33、34 章正文程式碼塊掛本倉 `source=` 錨點
- 配套版本：`v0.2.1-20261025`（registry 凍結 tag，程式碼以此為準）

| 章 | 章題 | 對應原始檔 |
| :--- | :--- | :--- |
| 32 | 專案二啟動：SaaS 多租戶多應用身份平臺設計 | `src/main/kotlin/saas/identity/entity/TenantTable.kt` + `src/main/kotlin/saas/identity/entity/TenantMemberTable.kt` + `src/main/kotlin/saas/identity/entity/TenantMemberRoleTable.kt` + `src/main/kotlin/saas/identity/shared/models/Tenant.kt` + `src/main/kotlin/saas/identity/shared/models/TenantMembership.kt` + `src/main/kotlin/saas/identity/impl/AdminTenantsApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/MeApiServiceImpl.kt` |
| 33 | 專案二：租戶管理與資料隔離 | `src/main/kotlin/saas/identity/impl/AdminTenantsApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/MeApiServiceImpl.kt` + `src/main/kotlin/saas/identity/entity/TenantTable.kt` + `src/main/kotlin/saas/identity/entity/TenantMemberTable.kt` + `src/main/kotlin/saas/identity/shared/models/SwitchTenantResponse.kt` + `src/test/kotlin/io/xr/harness/AdminTenantsListTest.kt` + `src/test/kotlin/io/xr/harness/MeApiTest.kt` |
| 34 | 專案二：認證、SSO 與 RBAC 選單授權 | `src/main/kotlin/saas/identity/impl/AuthApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/OauthApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/MeApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/Password.kt` + `src/main/kotlin/saas/identity/impl/TokenPair.kt` + `src/main/kotlin/saas/identity/impl/JwtIssuer.kt` + `src/main/kotlin/saas/identity/entity/OauthCodeTable.kt` + `src/main/kotlin/saas/identity/entity/OauthAccessTokenTable.kt` + `src/main/kotlin/saas/identity/entity/OauthRefreshTokenTable.kt` + `src/main/kotlin/saas/identity/entity/SysMenuTable.kt` + `src/main/kotlin/saas/identity/entity/SysRoleMenuTable.kt` + `src/main/kotlin/saas/identity/shared/models/EffectiveMenuNode.kt` + `src/test/kotlin/io/xr/harness/AuthLoginTest.kt` + `src/test/kotlin/io/xr/harness/OauthApiTest.kt` + `src/test/kotlin/io/xr/harness/MeApiTest.kt` + `src/test/kotlin/io/xr/harness/IdpFlowTest.kt` |
## 快速連結

- [CLAUDE.md](CLAUDE.md) — 開發約定與編碼規範
- [系統架構.md](docs/ARCHITECTURE.md) — 結構 / 邊界 / 資料流 / 決策
- [功能規格.md](docs/functions/function-tree.md) — 功能名稱、描述與驗收標準
- [未來開發計劃](PLAN.md) — 待辦與迭代方向
- [更新日誌](CHANGELOG.md) — 版本變更記錄

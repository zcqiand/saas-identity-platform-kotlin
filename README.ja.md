# SaaS マルチテナント・マルチアプリケーション ID プラットフォーム Kotlin/Ktor クライアント

[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | 日本語

SaaS マルチテナント・マルチアプリケーション ID プラットフォーム Kotlin/Ktor クライアント(`saas-identity-platform-kotlin`)——システム位置づけの一文(未定)。

本リポジトリは『(書籍情報未定)』のケース(未定)の実行可能な付属プロジェクトであり、書籍コードブロックの **source of truth** です。

## クイックスタート

```bash
# 前提:gradle が PATH 上にあること(ローカルは gradle-9.8.1、memory: gate-ops-ledger 参照)
gradle ktfmtCheck       # L1 フォーマット
gradle detekt           # L2 静的解析
gradle compileKotlin    # L3 コンパイル
gradle test             # L4 テスト
gradle run              # ローカル起動(mainClass io.xr.harness.ApplicationKt、SERVER_PORT=5109)
```

## 機能特性

コア機能を機能ごとに列挙して説明します(`docs/functions/function-tree.md` 参照)。

## 技術スタック

| 技術 | バージョン |
| :--- | :--- |
| Kotlin / Ktor | バージョン一式は version-lock.json を参照(gradle 9.8.1 / detekt / ktfmt / exposed…) |

> 依存バージョンは `version-lock.json` の `version_lock` と一致させており、lock 外のライブラリは導入しません。

## 関連書籍および章マッピング

| 章 | 主題 | 対応ソースファイル |
| :--- | :--- | :--- |
| (未定) | | |

### 書一『Kotlin 基礎から実プロジェクトまで』(巻四)

- 書籍位置づけ:xr-know-020。第 32・33・34 章の本文コードブロックが本リポジトリの `source=` アンカーに紐付け
- 関連バージョン:`v0.2.1-20261025`(registry 凍結タグ。コードはこれに準拠)

| 章 | 章題 | 対応ソースファイル |
| :--- | :--- | :--- |
| 32 | プロジェクト二開始:SaaS マルチテナント・マルチアプリケーション ID プラットフォーム設計 | `src/main/kotlin/saas/identity/entity/TenantTable.kt` + `src/main/kotlin/saas/identity/entity/TenantMemberTable.kt` + `src/main/kotlin/saas/identity/entity/TenantMemberRoleTable.kt` + `src/main/kotlin/saas/identity/shared/models/Tenant.kt` + `src/main/kotlin/saas/identity/shared/models/TenantMembership.kt` + `src/main/kotlin/saas/identity/impl/AdminTenantsApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/MeApiServiceImpl.kt` |
| 33 | プロジェクト二:テナント管理とデータ分離 | `src/main/kotlin/saas/identity/impl/AdminTenantsApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/MeApiServiceImpl.kt` + `src/main/kotlin/saas/identity/entity/TenantTable.kt` + `src/main/kotlin/saas/identity/entity/TenantMemberTable.kt` + `src/main/kotlin/saas/identity/shared/models/SwitchTenantResponse.kt` + `src/test/kotlin/io/xr/harness/AdminTenantsListTest.kt` + `src/test/kotlin/io/xr/harness/MeApiTest.kt` |
| 34 | プロジェクト二:認証、SSO と RBAC メニュー認可 | `src/main/kotlin/saas/identity/impl/AuthApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/OauthApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/MeApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/Password.kt` + `src/main/kotlin/saas/identity/impl/TokenPair.kt` + `src/main/kotlin/saas/identity/impl/JwtIssuer.kt` + `src/main/kotlin/saas/identity/entity/OauthCodeTable.kt` + `src/main/kotlin/saas/identity/entity/OauthAccessTokenTable.kt` + `src/main/kotlin/saas/identity/entity/OauthRefreshTokenTable.kt` + `src/main/kotlin/saas/identity/entity/SysMenuTable.kt` + `src/main/kotlin/saas/identity/entity/SysRoleMenuTable.kt` + `src/main/kotlin/saas/identity/shared/models/EffectiveMenuNode.kt` + `src/test/kotlin/io/xr/harness/AuthLoginTest.kt` + `src/test/kotlin/io/xr/harness/OauthApiTest.kt` + `src/test/kotlin/io/xr/harness/MeApiTest.kt` + `src/test/kotlin/io/xr/harness/IdpFlowTest.kt` |
## クイックリンク

- [CLAUDE.md](CLAUDE.md) — 開発規約とコーディング規範
- [システムアーキテクチャ](docs/ARCHITECTURE.md) — 構造 / 境界 / データフロー / 意思決定
- [機能仕様](docs/functions/function-tree.md) — 機能名・説明・受入基準
- [今後の開発計画](PLAN.md) — TODO とイテレーション方針
- [更新履歴](CHANGELOG.md) — バージョン変更記録

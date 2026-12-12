# SaaS Multi-Tenant Multi-Application Identity Platform · Kotlin/Ktor Client

English | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md)

SaaS multi-tenant multi-application identity platform, Kotlin/Ktor client (`saas-identity-platform-kotlin`) — one-line system positioning (TBD).

This repo is the runnable companion project for the case in "(book info TBD)" (TBD), and is the **source of truth** for the book's code blocks.

## Quick Start

```bash
# Prereq: gradle on PATH (locally gradle-9.8.1, see memory: gate-ops-ledger)
gradle ktfmtCheck       # L1 format
gradle detekt           # L2 static
gradle compileKotlin    # L3 compile
gradle test             # L4 tests
gradle run              # Start server locally (mainClass io.xr.harness.ApplicationKt, SERVER_PORT=5109)
```

## Features

Core features described point by point (see `docs/functions/function-tree.md`).

## Tech Stack

| Tech | Version |
| :--- | :--- |
| Kotlin / Ktor | full version set in version-lock.json (gradle 9.8.1 / detekt / ktfmt / exposed…) |

> Dependency versions match `version_lock` in `version-lock.json`; do not introduce libraries outside the lock.

## Companion Book & Chapter Mapping

| Chapter | Topic | Source files |
| :--- | :--- | :--- |
| (TBD) | | |

### Book 1: "Kotlin: From Basics to Real-World Projects" (Volume 4)

- Book positioning: xr-know-020; the body code blocks of Chapters 32, 33 and 34 carry `source=` anchors to this repo
- Companion version: `v0.2.1-20261025` (registry frozen tag; the code is governed by it)

| Chapter | Chapter title | Source files |
| :--- | :--- | :--- |
| 32 | Project 2 kickoff: SaaS multi-tenant multi-application identity platform design | `src/main/kotlin/saas/identity/entity/TenantTable.kt` + `src/main/kotlin/saas/identity/entity/TenantMemberTable.kt` + `src/main/kotlin/saas/identity/entity/TenantMemberRoleTable.kt` + `src/main/kotlin/saas/identity/shared/models/Tenant.kt` + `src/main/kotlin/saas/identity/shared/models/TenantMembership.kt` + `src/main/kotlin/saas/identity/impl/AdminTenantsApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/MeApiServiceImpl.kt` |
| 33 | Project 2: Tenant management and data isolation | `src/main/kotlin/saas/identity/impl/AdminTenantsApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/MeApiServiceImpl.kt` + `src/main/kotlin/saas/identity/entity/TenantTable.kt` + `src/main/kotlin/saas/identity/entity/TenantMemberTable.kt` + `src/main/kotlin/saas/identity/shared/models/SwitchTenantResponse.kt` + `src/test/kotlin/io/xr/harness/AdminTenantsListTest.kt` + `src/test/kotlin/io/xr/harness/MeApiTest.kt` |
| 34 | Project 2: Authentication, SSO and RBAC menu authorization | `src/main/kotlin/saas/identity/impl/AuthApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/OauthApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/MeApiServiceImpl.kt` + `src/main/kotlin/saas/identity/impl/Password.kt` + `src/main/kotlin/saas/identity/impl/TokenPair.kt` + `src/main/kotlin/saas/identity/impl/JwtIssuer.kt` + `src/main/kotlin/saas/identity/entity/OauthCodeTable.kt` + `src/main/kotlin/saas/identity/entity/OauthAccessTokenTable.kt` + `src/main/kotlin/saas/identity/entity/OauthRefreshTokenTable.kt` + `src/main/kotlin/saas/identity/entity/SysMenuTable.kt` + `src/main/kotlin/saas/identity/entity/SysRoleMenuTable.kt` + `src/main/kotlin/saas/identity/shared/models/EffectiveMenuNode.kt` + `src/test/kotlin/io/xr/harness/AuthLoginTest.kt` + `src/test/kotlin/io/xr/harness/OauthApiTest.kt` + `src/test/kotlin/io/xr/harness/MeApiTest.kt` + `src/test/kotlin/io/xr/harness/IdpFlowTest.kt` |
## Quick Links

- [CLAUDE.md](CLAUDE.md) — development conventions and coding standards
- [Architecture](docs/ARCHITECTURE.md) — structure / boundaries / data flow / decisions
- [Function spec](docs/functions/function-tree.md) — feature names, descriptions and acceptance criteria
- [Future plans](PLAN.md) — backlog and iteration direction
- [Changelog](CHANGELOG.md) — version change history

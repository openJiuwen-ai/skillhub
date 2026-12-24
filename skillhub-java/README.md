# SkillHub (Java Edition)

SkillHub is an AI asset hosting, governance and distribution platform for private enterprise deployment. It manages six asset types: **Skill, SwarmSkill, Agent Plugin, MCP Connector, Expert and Expert Group**.

This repository includes a **Java 17 / Spring Boot modular backend** and a **Vue 3 Web frontend**, with interfaces for asset discovery, publication, moderation, version management, downloads and operations.

**中文说明**: [README_zh.md](README_zh.md) · **Documentation**: [docs/zh/README.md](docs/zh/README.md)

## Contents

- [Core capabilities](#core-capabilities)
- [Architecture](#architecture)
- [Technology and dependencies](#technology-and-dependencies)
- [Quick start](#quick-start)
- [Project modules](#project-modules)
- [Documentation](#documentation)
- [Security and contributions](#security-and-contributions)

## Core capabilities

- **Asset marketplace**: search, category/tag filters, card/list views, asset details and versions across six types. The browser reads ZIP packages for Markdown/source previews and version-specific downloads.
- **Publication and governance**: ZIP or directory import, package validation, drafts and submission, new versions, listing/offlining, deprecation and deletion. The moderation workspace covers built-in/external scans, decisions and history, with review-flow and scan-service configuration.
- **Identity and teams**: GitCode, GitHub and AgentOS OAuth integration, guest browsing, user roles/permissions, group records and access keys. Frontend menus and protected routes follow the current user's permissions.
- **Retrieval and distribution**: Embedding/Milvus vector retrieval, Lucene BM25 and RRF fusion, database fallback, derived-index maintenance, artifact metadata and presigned downloads.
- **Operations**: profiles, notifications and unread counts, individual/all-read actions, usage trends and CSV export, audit queries, user administration, site settings and task status.

Guests can browse the public marketplace list. Details, publication and downloads require login; downloads also check asset/version access. Complete backend HTTP workflows for membership/join/grant operations, interaction/rating writes and Git ingestion remain incomplete. Playground, recommendation or ClawHub configuration values do not imply implemented business endpoints.

## Architecture

```mermaid
flowchart LR
  Browser[Web browser] --> Web[web / Vue 3]
  Web -->|/api/v1 via dev proxy or gateway| API[skillhub-starter / Spring Boot]
  API --> DB[(MySQL)]
  API --> Cache[(Redis)]
  API --> Storage[S3-compatible storage]
  API --> OAuth[OAuth: AgentOS / GitCode / GitHub]
  API --> Search[Optional: Milvus / Embedding]
```

Frontend and backend are built and deployed separately. `skillhub-starter` assembles four business modules that collaborate through `skillhub-common` contracts and Spring events. The frontend uses a shared API prefix to access the backend.

## Technology and dependencies

| Component | Current implementation |
|---|---|
| Backend | Java 17, Spring Boot 3.5.14, Maven, MyBatis-Plus 3.5.12, Log4j2; see [pom.xml](pom.xml) |
| Frontend | Vue 3.5, Vite 6.2, Ant Design Vue 4.2, Pinia, Vue Router, Tailwind CSS; see [web/package.json](web/package.json) |
| Data and cache | MySQL 8, Redis 7 |
| Artifact storage | A private S3-compatible bucket, such as MinIO; enable for publication, drafts and downloads |
| Hybrid retrieval | Milvus, Lucene BM25 and an OpenAI-compatible Embedding service; controlled by a feature switch |
| Login | Configured GitCode, GitHub or AgentOS OAuth applications, with entry visibility controlled by site settings |

Local backend development requires JDK 17 and Maven. The frontend development baseline is Node.js 22 with npm, with dependencies locked in `web/package-lock.json`. Configuration templates are [`.env.example`](.env.example) for the backend and [web/env.example](web/env.example) for the frontend.

## Quick start

### 1. Configure the backend and database

Prepare MySQL and Redis, create the target database and import [db/init-ddl.sql](db/init-ddl.sql). For first-time setup, copy the template from the repository root; update missing fields instead if local configuration already exists:

```powershell
Copy-Item .env.example .env
```

Edit `.env` with database, Redis and required external-service settings. The backend loads `.env` from its **working directory**; process environment variables take precedence.

This example uses frontend port 3000, so set the backend callback origin to:

```ini
SKILLHUB_OAUTH_FRONTEND_ORIGIN=http://localhost:3000
```

The root template currently specifies port 3100 and must be updated for this example. Publication, drafts and downloads also require `SKILLHUB_STORAGE_ENABLED=true` with a configured private bucket and credentials. The root template explicitly disables storage and hybrid retrieval.

### 2. Build and start the backend

Run from the repository root:

```powershell
mvn clean package -DskipTests
java -jar skillhub-starter/target/skillhub-starter-1.0.0-SNAPSHOT.jar
```

The default port is **8100** and the default profile is `dev`; override them using `SKILLHUB_SERVER_PORT` and `SPRING_PROFILES_ACTIVE`. Health is available at `http://localhost:8100/actuator/health`; business APIs use `/api/v1`.

### 3. Start the Web frontend

Open another terminal, enter `web/` from the repository root, and copy the frontend template and install dependencies for first-time setup:

```powershell
cd web
Copy-Item env.example .env.development.local
npm ci
```

Edit `web/.env.development.local` for this example:

```ini
VITE_APP_PORT=3000
VITE_APP_API_URL=http://localhost:8100
VITE_APP_API_BASE=/api/v1
VITE_APP_PROXY_ENABLE=true
```

Then run inside `web/`:

```powershell
npm run dev
```

Visit **http://localhost:3000/#/dashboard**, using the actual port shown in the terminal. The proxy preserves `/api/v1`. The template leaves the backend origin empty; fill it in to create the development proxy. Frontend environment files belong under `web/`, separate from the backend root `.env`.

### 4. Configure login and verify integration

Configure OAuth credentials, the backend callback and the actual frontend origin. Restart the backend and check provider readiness through `/api/v1/auth/oauth/providers`. The login page follows site settings, and the authorization popup exchanges a one-time session through a same-origin channel.

Verify the guest marketplace first, then log in to exercise details, publication, moderation and downloads. Notifications support individual/all-read actions. See [OAuth configuration](docs/zh/运维指南/基础部署/OAuth登录配置.md) and the [frontend guide](web/README.md).

### 5. Production build and verification

Configure `.env.production.local` inside `web/`, or equivalent build environment variables, then run:

```powershell
npm run build
npm run preview
```

The output is `web/dist/`; `preview` serves a local preview. For production, host static files and forward `/api/v1` through a gateway. The Vite development proxy is not part of the build output. The frontend uses hash routing, but the OAuth callback path `/login` must still serve the same entry page and share the initiating page's origin.

Run normal backend tests with `mvn test` from the repository root. Module commands are documented individually; live-service tests require their explicit profile. A `-DskipTests` build does not verify tests. The frontend currently provides the `dev`, `build` and `preview` npm scripts.

## Project modules

| Path | Responsibility and documentation |
|---|---|
| [web](web/README.md) | Vue frontend: workspace, assets, publication, moderation, groups, notifications and operations |
| [skillhub-common](skillhub-common/README.md) | Shared infrastructure, data and cross-module contracts |
| [skillhub-iam](skillhub-iam/README.md) | OAuth, identity, permissions, groups and access keys |
| [skillhub-marketplace](skillhub-marketplace/README.md) | Asset management, package validation, drafts/publication, moderation and lifecycle |
| [skillhub-distribution](skillhub-distribution/README.md) | Downloads, hybrid retrieval and derived indexes |
| [skillhub-governance](skillhub-governance/README.md) | Audit, notifications, configuration, statistics and governance jobs |
| [skillhub-starter](skillhub-starter/README.md) | Assembly, environment configuration and executable JAR |

See [project structure](docs/zh/开发指南/项目结构.md) for module dependencies and table write ownership, and [web/README.md](web/README.md) for frontend layout, access modes and deployment settings.

## Documentation

| Topic | Entry |
|---|---|
| Overview and full navigation | [Chinese documentation](docs/zh/README.md) · [Navigation](docs/zh/SUMMARY.md) |
| Installation and startup | [Installation guide](docs/zh/安装指导/README.md) |
| Frontend usage and deployment | [Web frontend guide](web/README.md) |
| Asset workflows | [User guide](docs/zh/用户指南/README.md) |
| Modules and data models | [Development guide](docs/zh/开发指南/README.md) |
| Login, storage and retrieval | [Operations guide](docs/zh/运维指南/README.md) |
| HTTP integration | [API reference](docs/zh/API参考/README.md) |

## Security and contributions

Supply backend credentials at runtime and keep real `.env` files out of version control. All `VITE_` variables are browser-readable and must not contain passwords, OAuth client secrets or access tokens. Frontend access controls work alongside backend authentication and resource authorization.

For issue reports, include the page/API, reproduction steps and sanitized logs. Describe verification when contributing code or documentation, and synchronize affected API, configuration and schema descriptions.

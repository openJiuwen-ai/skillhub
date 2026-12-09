# openJiuwen Agentic Hub

[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)
[![Python](https://img.shields.io/badge/python-%3E%3D3.11.4-blue.svg)](marketplace/pyproject.toml)
[![Node](https://img.shields.io/badge/node-18%20%7C%2020%20LTS-green.svg)](frontend/package.json)

**Chinese**: [README_zh.md](https://github.com/openJiuwen-ai/skillhub/blob/main/README_zh.md)

**openJiuwen Agentic Hub** is an open-source marketplace for **Agent assets** (Skill, SwarmSkill, plugin, connector, expert, and expert group) in the openJiuwen ecosystem, intended for self-hosted team deployments.

**ClawHub compatibility** can be enabled so existing ClawHub-oriented CLIs and tools can integrate (exact routes and semantics follow this codebase).

## Contents

- [Features](#features)
- [Architecture](#architecture)
- [Stack & prerequisites](#stack--prerequisites)
- [Quick start](#quick-start)
- [Documentation](#documentation)
- [Security](#security)
- [Contributing](#contributing)
- [License](#license)

## Features

- **Marketplace**: publish and version the six Agent asset types (Skill, SwarmSkill, plugin, connector, expert, expert group); list, detail, and presigned download. The **Hot** tab ranks by `hot_score`. Assets published by the system admin account show an official badge. Optional **ClawHub-compatible** API.
- **CLI**: `agentichub` (package `openjiuwen-agentichub`) scaffolds, validates, packs, publishes, searches, and installs the six Agent asset types. See [`cli/README.md`](cli/README.md).
- **Web UI**: browse, publish, and review in the browser — see the [install docs](docs/zh/3.%20安装指导/README.md).

**Hosted offering**: **[agentichub.openjiuwen.com](https://agentichub.openjiuwen.com/)**. Use this repository when you need on-premises data, isolation, or internal integration.

## Architecture

```mermaid
flowchart LR
  subgraph clients [Clients]
    Browser[Web browser]
    CLI[CLI]
  end
  subgraph skillhub [This repo]
    FE[frontend / Nginx]
    API[marketplace / FastAPI]
  end
  subgraph deps [External]
    DB[(MySQL)]
    OBJ[(S3-compatible storage)]
    AUTH[Auth service]
  end
  Browser --> FE
  FE -->|proxy /api| API
  CLI --> API
  API --> DB
  API --> OBJ
  API --> AUTH
```

## Stack & prerequisites

| Piece | Notes |
|------|--------|
| **marketplace** | Python **≥ 3.11.4**, FastAPI / SQLAlchemy — [`marketplace/pyproject.toml`](marketplace/pyproject.toml) |
| **frontend** | React 18, Vite, MUI — **Node.js 18+ or 20 LTS** recommended |
| **Data** | **MySQL** (required); **MinIO** or **Huawei OBS** (S3-compatible, required) |
| **Auth** | Configurable auth endpoint (`AUTH_*` in `.env` — see **[`.env.example`](.env.example)**) |

Never commit secrets; copy `.env.example` to `.env` locally.

## Quick start

### Hosted

Use **[agentichub.openjiuwen.com](https://agentichub.openjiuwen.com/)** to browse Agent assets.

### Docker Compose (one command)

For a new default installation, use a local Linux-container Docker engine and Docker Compose 2.24.4 or later. Run this command from the repository root.

```bash
bash docker/compose-local.sh
```

The command prepares the encrypted MySQL and MinIO credentials and starts the stack. See the guide for platform setup, existing deployments, external services, and UID/GID remapping. [Docker Compose guide](docs/zh/3.%20安装指导/Docker方式安装/openJiuwen-Agentic-Hub安装指导-一键部署.md)

- Frontend: `http://localhost:9002`
- Backend health: `http://localhost:8100/api/health`

### Local development (minimal)

You need **MySQL** (DB created upfront), **S3-compatible storage** (e.g. MinIO), and a reachable **auth service**. Full steps (Windows-focused, also useful on Linux/macOS for commands): [Local installation guide](docs/zh/3.%20安装指导/本地安装/openJiuwen-Agentic-Hub安装指导.md).

```bash
# repo root
cp .env.example .env
# edit .env

cd marketplace
uv sync
source .venv/bin/activate   # Windows: .venv\Scripts\activate
python main.py
```

- Listen address: **`STORE_HOST` / `STORE_PORT`** (defaults to **127.0.0.1:8100**; set `STORE_HOST=0.0.0.0` to allow LAN access).
- Health: `http://127.0.0.1:<STORE_PORT>/api/health`

Optional UI (open a new terminal and run from the repository root):

```bash
cd frontend
npm install
npm run dev
```

Dev server defaults to port **9002**. Set **`BACKEND_PORT`** to the backend port exposed by **`STORE_PORT`**. **`BACKEND_URL`** must be an address the frontend process can reach (for local development, normally `127.0.0.1`); it is not the backend bind address **`STORE_HOST`**. See the [install doc §6](docs/zh/3.%20安装指导/本地安装/openJiuwen-Agentic-Hub安装指导.md).

### Docker

See [Docker install (Windows, Chinese)](docs/zh/3.%20安装指导/Docker方式安装/openJiuwen-Agentic-Hub安装指导.md) for backend and frontend image build/run.

### API & CLI

- **HTTP API**: [openJiuwen Agentic Hub API reference (Chinese)](docs/zh/7.%20API参考/openJiuwen-Agentic-Hub-接口参考.md) · [OpenAPI YAML](docs/zh/7.%20API参考/openJiuwen-Agentic-Hub-OpenAPI.md)
- **CLI**: [`cli/README.md`](cli/README.md)

### Ecosystem

[GitHub · openJiuwen-ai](https://github.com/openJiuwen-ai/)

## Documentation

### User guides (Chinese)

| Topic | Link |
|--------|------|
| Docs index | [docs/zh/README.md](docs/zh/README.md) |
| Getting started | [Quick start](docs/zh/2.%20快速开始.md) |
| Roles & permissions | [Roles and permissions](docs/zh/4.%20用户指南/角色与权限.md) |
| Tutorials & FAQ | [Tutorials and FAQ](docs/zh/4.%20用户指南/场景化指引与FAQ.md) |
| Environment (users) | [Environment configuration](docs/zh/4.%20用户指南/环境配置说明.md) |
| Changelog | [CHANGELOG.md](CHANGELOG.md) |

### Install & development

| Topic | Link |
|--------|------|
| Local install (Windows-focused) | [Installation guide](docs/zh/3.%20安装指导/本地安装/openJiuwen-Agentic-Hub安装指导.md) |
| Docker install | [Docker installation guide](docs/zh/3.%20安装指导/Docker方式安装/openJiuwen-Agentic-Hub安装指导.md) |
| API reference | [Detailed API reference](docs/zh/7.%20API参考/openJiuwen-Agentic-Hub-接口参考.md) |
| OpenAPI and error codes | [openJiuwen-Agentic-Hub-OpenAPI.md](docs/zh/7.%20API参考/openJiuwen-Agentic-Hub-OpenAPI.md) |
| CLI | [cli/README.md](cli/README.md) |
| Contributing | [CONTRIBUTING.md](CONTRIBUTING.md) |

## Security

If you expose openJiuwen Agentic Hub on the public internet or untrusted networks, review authentication, storage credentials, system tokens, and compatibility endpoints; use gateways, network policy, and least privilege.

**Vulnerability reports**: [SECURITY.md](SECURITY.md).

## Contributing

Issues and pull requests are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

**Apache License 2.0** — see [LICENSE](LICENSE).

This product serves solely as a workflow orchestration tool and does not embed any AI model capabilities. When users integrate AI models for specific business scenarios, they shall bear full responsibility for compliance obligations under the EU AI Act and other relevant regulatory frameworks.

# openJiuwen Agentic Hub 一键部署（Docker Compose）

本文说明如何用 Docker Compose 启动 openJiuwen Agentic Hub 全套服务。MySQL、Redis、MinIO、Backend、Frontend，以及凭据准备和 Bucket 初始化均在容器中运行。

适用场景：**仅用于开发自验证**（本地快速拉起全套服务试用与联调）。为兼容 Linux（backend 经 host-gateway 访问 MinIO），MinIO S3 API 端口绑定 `0.0.0.0`，请勿在不可信网络环境运行。生产或多副本部署见 [K8s 方式安装指导](../K8s方式安装/openJiuwen-Agentic-Hub安装指导.md)。如果宿主机已有 MySQL 或 MinIO 并希望复用，请使用 [Docker 方式安装指导](./openJiuwen-Agentic-Hub安装指导.md)。

## 1 环境要求

| 依赖 | 说明 |
|------|------|
| **Docker** | Docker 能运行 Linux 容器。确认 `docker info` 和 `docker compose version` 可用。 |
| **Bash** | 用同一个非 root 用户执行启动、更新和重建命令。 |
| **登录与鉴权** | 浏览公开内容无需 OAuth。登录、发布或审核 Skill 时按第 3 节配置。 |

Windows 用户在 Docker Desktop 中启用 Linux 容器和 WSL 2 后端，并为所用发行版开启 **Settings > Resources > WSL Integration**。进入该发行版的 Bash，使用其中的 Docker 客户端。将仓库、密钥和密文放在发行版的 Linux 文件系统中，例如当前用户的 `~/`。 [Docker Desktop 使用 WSL 2](https://docs.docker.com/desktop/features/wsl/)

部署到 A2 或其他要求隔离宿主 UID/GID 的 Linux 环境时，先按第 4.3 节配置 Docker daemon。

## 2 获取代码

以下示例把仓库检出到当前用户的 `$HOME`。如已准备好 checkout，直接进入对应的仓库根目录。

```bash
cd "$HOME"
git clone https://gitcode.com/openJiuwen/skillhub.git
cd skillhub
```

### 2.1 默认内置服务的一键新装

全新安装默认内置服务时，使用本机 Docker 和 Docker Compose 2.24.4 或更新版本。在仓库根目录执行以下命令。

```bash
bash docker/compose-local.sh
```

命令在缺少 `.env` 时复制默认模板，自动准备并校验加密凭据，等待服务就绪后显示访问地址。再次执行会使用该 Docker daemon 和 Compose 项目的同一份凭据。需要查看状态、最近日志、停止和移除这个本地项目的容器时，在同一命令后加 `ps`、`logs`、`stop` 或 `down`。

服务就绪后，打开命令输出的访问地址。只需浏览市场时可跳到第 6 节验证。

### 2.2 手工部署入口

已有手工部署或旧数据卷、调整过的 `.env`、外接依赖及启用了 UID/GID 重映射的 daemon 使用以下手工流程。由一键入口创建且尚未移交手工管理的项目，可继续用第 2.1 节命令启动。需要登录、发布或审核 Skill 时，按第 3 节配置 OAuth。

切换到 OAuth 等手工配置时，先执行 `bash docker/compose-local.sh handoff`。该命令停止这套服务、保留命名卷并结束一键入口对该项目的管理。使用同一个 Docker context 和项目名，在 `.env` 中按第 4.2 节填入交接命令输出的原密钥路径、原密文路径和当前用户 UID，然后沿用以下手工命令。

从仓库根目录在 Bash 中设置下列命令。新装内置服务可用项目名 `skillhub`。已有部署填原项目名，并在 `compose_files` 中按原顺序列出基础文件和全部覆盖文件。外接依赖的新装先按第 8 节添加覆盖文件，再准备凭据。

```bash
docker_context=$(docker context show)
project=skillhub
compose_files=(-f docker/docker-compose.yml)

docker_on_context() {
    docker --context "$docker_context" "$@"
}
dc() {
    COMPOSE_PROJECT_NAME="$project" docker_on_context compose -p "$project" "${compose_files[@]}" --env-file .env "$@"
}
```

确认 `id -u` 大于 0、Docker 服务端显示 `linux`，且 `docker_context` 指向目标 daemon。若 context 选错，先修改 `docker_context`。

```bash
id -u
printf 'Docker context %s\n' "$docker_context"
docker_on_context version --format 'client={{.Client.Os}} server={{.Server.Os}}'
docker_on_context compose version
```

后续在仓库根目录使用 `dc`。新开终端时，重新设置同一个 context、项目名和 Compose 文件列表。

## 3 准备 OAuth 应用和审核账号

需要通过 Web 页面登录、发布和审核 Skill 时，按 [OAuth 登录配置](../../6.%20运维指南/基础部署/OAuth登录配置.md) 完成准备（仅浏览公开内容可跳过本节）。完成后记录以下值，供第 4 节填写 `.env`：

需要使用企业内部账号登录（例如通过 Keycloak）时，不适用本节，请按[登录接入指南](../登录接入指南.md)配置。

- GitCode OAuth 应用的 Client ID 和 Client Secret（应用主页和回调地址使用 `http://localhost:9002`）
- 审核账号的 GitCode 登录名（需与发布账号不同，审核账号不能审核自己发布的资产）

## 4 配置 .env

首次部署时，从仓库根目录复制 **`.env.example`**。更新现有部署时，编辑已有的 **`.env`**。

```bash
cp .env.example .env
```

编辑 `.env`。MySQL 和 MinIO 凭据按第 4.2 节另行准备。

```ini
# ── 服务基础 ──
STORE_HOST=127.0.0.1
STORE_PORT=8100
MARKET_DEBUG=false

# ── 数据库 ──
# compose 会自动创建数据库和 skillhub 专用账号，无需手动建库
DB_TYPE=mysql
DB_HOST=localhost          # 本地开发值；compose 内部自动覆盖为 mysql
DB_PORT=3306               # MySQL 端口；compose 内部自动覆盖为 3306，宿主机映射端口见 MYSQL_HOST_PORT
DB_USER=skillhub            # compose 会创建并使用此账号
STORE_DB_NAME=openjiuwen_market
# 可选：宿主机映射端口（默认 3001，避免与宿主机 MySQL 3306 冲突）
# MYSQL_HOST_PORT=3001

# ── Redis ──
REDIS_HOST=                # 留空即可；compose 内部自动覆盖为 redis
REDIS_PORT=6379
# 可选：宿主机映射端口（默认 6379；与宿主机 Redis 冲突时改为其他端口）
# REDIS_HOST_PORT=6379

# ── 对象存储（MinIO） ──
STORAGE_TYPE=MinIO
MARKET_BUCKET_NAME=openjiuwen-market-test
# compose 会自动设置 MARKET_S3_ENDPOINT（基于 MINIO_API_PORT），
# .env 中的值不影响 Docker 部署，仅用于本地非 Docker 开发
# 可选：修改 MinIO API 端口（compose 中预签名 URL 端口会自动跟随此变量）
# MINIO_API_PORT=3003

# ── GitCode Web 登录（仅浏览公开内容时设为 false 并省略以下 OAuth 配置） ──
MARKET_GITCODE_OAUTH_ENABLED=true
MARKET_GITCODE_OAUTH_CLIENT_ID=你的GitCode客户端ID
MARKET_GITCODE_OAUTH_CLIENT_SECRET=你的GitCode客户端密钥
MARKET_GITCODE_OAUTH_REDIRECT_URI=http://localhost:9002/api/v1/auth/oauth/gitcode/callback
MARKET_GITCODE_OAUTH_SCOPE=user_info
MARKET_OAUTH_FRONTEND_ORIGIN=http://localhost:9002

# ── 审核管理员 ──
MARKET_REVIEW_ADMIN_USERNAMES=reviewer_login
```

几点说明：

- Compose 使用加密凭据包初始化 MySQL 用户和 MinIO，并自动创建数据库和 Bucket。
- `.env` 仍由宿主机保管。credentials 容器只读挂载该文件，把 Backend 需要的密钥发布到运行时文件；Backend 容器不再通过环境变量接收数据库口令、对象存储密钥、OAuth Client Secret、系统管理员 Token 等。
- `DB_HOST`、`DB_PORT`、`REDIS_HOST` 等在 `.env` 中填写本地开发值即可，compose 的 `environment` 段会自动覆盖为 Docker 内部服务名和端口。宿主机映射端口独立配置：`MYSQL_HOST_PORT`（默认 3001）、`REDIS_HOST_PORT`（默认 6379），与 `DB_PORT`/`REDIS_PORT` 解耦，避免本地开发值污染端口映射。
- `MARKET_S3_ENDPOINT` 由 compose 根据 `MINIO_API_PORT` 自动生成（默认 `http://minio:3003`），`.env` 中的值不影响 Docker 部署。Backend 容器通过 `extra_hosts` 将 `minio` 解析到宿主机网关，经映射端口访问 MinIO；浏览器需配置 hosts 映射才能使用预签名下载 URL（见第 4.1 节）。

### 4.1 浏览器下载预签名 URL（可选）

compose 已将 `MARKET_S3_ENDPOINT` 设为 `http://minio:3003`（端口跟随 `MINIO_API_PORT`），Backend 容器通过 `extra_hosts` 可正常访问 MinIO 进行上传/下载。但浏览器需要能解析 `minio` 主机名才能打开预签名下载 URL。

如需在浏览器中直接下载 Skill 包，只需在 hosts 文件中添加映射：

编辑运行浏览器的主机的 hosts 文件。Windows 浏览器使用 Windows 主机上的 `C:\Windows\System32\drivers\etc\hosts`，Linux 和 macOS 浏览器使用 `/etc/hosts`。添加以下一行。

   ```
   127.0.0.1 minio
   ```

> 不配置此项不影响发布、列表、搜索等核心功能，仅影响浏览器直接下载 Skill 包的预签名 URL。
>
> 如需使用外部 MinIO/OBS 并自定义 `MARKET_S3_ENDPOINT`，请使用 `docker/docker-compose.override.yml` 覆盖 backend 的 `environment` 段（参见第 8 节）。

### 4.2 准备加密凭据

在仓库根目录使用第 2 节的 context 和项目设置。以下示例使用 Docker 默认 UID 映射。目标 daemon 启用了 `userns-remap` 时，按本节的重映射说明设置凭据文件属主和 tmpfs GID。

内置 MySQL 首次部署时，使用密码管理器生成独立的 MySQL root、MySQL 应用和 MinIO 口令。内置 MySQL 的两个口令使用单行字符，避开引号和反斜杠。外接 MySQL 按第 8.1 节选择加密和发布模式，只提供应用所需的数据库凭据。轮换时继续使用对应模式。

1. 准备两个仅凭据管理员可访问的目录。已有部署沿用原文件所在的目录。下面的命令显示本次要在 `.env` 中设置的三个值。用输出中的实际绝对路径填入 `.env`，每项只保留一个有效设置。

   ```bash
   keydir="$HOME/.local/share/skillhub/keys"
   configdir="$HOME/.config/skillhub"
   ciphertext_name=compose.enc
   mkdir -p "$keydir" "$configdir"
   chmod 700 "$keydir" "$configdir"
   printf "SKILLHUB_CREDENTIALS_UID=%s\n" "$(id -u)"
   printf "SKILLHUB_CREDENTIALS_KEY_FILE='%s'\n" "$keydir/compose.key"
   printf "SKILLHUB_CREDENTIALS_FILE='%s'\n" "$configdir/$ciphertext_name"
   ```

2. 构建 Backend 镜像。运行加密命令时，在隐藏输入的提示中输入各项凭据。已有密钥时，加密命令沿用该密钥。生成新版本时，请指定新的密文文件路径。

   ```bash
   dc build backend
   docker_on_context run --rm -it --network none --user "$(id -u):$(id -g)" \
     --mount "type=bind,src=$keydir,dst=/keys" \
     --mount "type=bind,src=$configdir,dst=/config" \
     "skillhub-marketplace:$project" python /opt/skillhub/compose-credentials.py \
     encrypt --key /keys/compose.key --ciphertext "/config/$ciphertext_name"
   ```

3. 执行 `ls -ln "$keydir/compose.key" "$configdir/$ciphertext_name"`。确认两份文件的属主 UID 对应凭据发布 UID。权限应为 `0600` 或 `0400`，分别显示为 `-rw-------` 或 `-r--------`。分别保管密钥和密文的备份。保持宿主机 swap 已停用或已加密。

发布容器复用项目的 AES-GCM 加密实现。它从只读挂载读取密钥和密文，只在 Docker 的 tmpfs 卷写入解密内容。文件权限为 `0440`。MySQL 以 GID `999` 读取口令。Backend 共享 MySQL 应用口令和 S3 凭据。MinIO 和初始化容器只接收 S3 凭据。MinIO 启动时将配置写入自己的 tmpfs，文件权限为 `0600`。Docker 管理员及获准在相应容器读取文件的人员仍能访问运行时凭据，请相应限制 Docker 权限。

#### 停机轮换凭据

Backend 在启动时创建数据库连接池和静态 S3 客户端。现有进程可能继续持有旧口令或已认证的连接。单独替换密文包或重启 `credentials` 无法撤销旧凭据。

1. 设置新的 `ciphertext_name`，例如 `compose-next.enc`，按本节的加密命令生成新文件。此时保留 `.env` 正在使用的密文路径。安排停机，并用原参数执行 `dc stop backend`。停止其他使用旧凭据的客户端。保留 MySQL 服务，由数据库管理员通过受控入口更新已有账户的口令。外接 MySQL 只更新 SkillHub 应用账户。
2. 使用原 context、原项目名和全部原覆盖文件执行 `dc down`，保留数据卷。所有使用该凭据包的容器停止后，将 `SKILLHUB_CREDENTIALS_FILE` 改为新密文的绝对路径。执行 `dc config -q` 和 `dc up -d`，用同一组参数重建整套服务。内置 MinIO 和 Backend 在这次启动中使用同一份新密文包。
3. 验证新凭据可以认证和读写。确认数据库旧连接已断开，并在服务端撤销仍有效的旧凭据。验证旧值认证失败。恢复旧密文文件本身无法恢复服务端账户。

#### 启用 userns-remap 的宿主机

将两类 tmpfs 卷的宿主 GID 写入 `.env`。单段连续映射下，宿主 GID 等于 GID 映射起点加容器 GID。以起点 `165536` 为例：

```ini
SKILLHUB_MYSQL_HOST_GID=166535
SKILLHUB_S3_HOST_GID=185527
```

将宿主机上密钥和密文的所有者设为 `SKILLHUB_CREDENTIALS_UID` 在宿主机映射后的 UID。以 UID 映射起点 `165536`、容器 UID `1000` 为例，文件所有者为宿主 UID `166536`。目录和文件权限沿用上面的要求。在普通 Docker 的受控管理机上执行加密命令，再由管理员将两个文件分别交付到目标宿主。更改映射后，重建三个凭据 tmpfs 卷。

#### 迁移已有 Compose 部署

本节适用于保留内置命名卷的 Compose 部署，包括外接 MySQL 或 Redis、同时保留内置 MinIO 的混合部署。升级时沿用原来的内置与外接组合。外部数据由原服务备份。全部依赖均外接时，按第 8 节配置依赖并按本节准备或轮换凭据。

保留旧 checkout、`.env` 和部署时的覆盖文件，作为回滚资料受控保管。用新 checkout 准备候选版。按第 4.2 节为实际使用的服务准备凭据。使用内置 MySQL 时录入 MySQL root 和 `skillhub` 的当前有效口令。保留内置 MinIO 时准备新的访问键和口令。清理候选 `.env` 和覆盖文件中的旧明文及含口令的连接串。

新版默认遮蔽 Backend 的 MinIO、S3、AWS 和 OBS 旧凭据名。
旧覆盖文件若只对 `AWS_SECRET_ACCESS_KEY` 或 `OBS_SECRET_KEY` 使用 `!reset null`，将只保留密钥，丢失访问键。
停机前按第 8.2 节改用凭据文件或成对恢复独立外接凭据。不要复用内置 MinIO 凭据。迁移检查需要管理机安装 Python 3。

##### 设置迁移命令

按第 2 节确认目标 Docker context 和原项目名后，在同一 Bash 终端设置旧版和新版 checkout 路径。将各自使用的全部覆盖文件按原顺序加到对应的 `old_files` 或 `new_files`，每份文件使用一个 `-f`。

如果旧版曾从 PowerShell 启动，先在原入口核对 daemon 和项目名，再确认 WSL 中选中的是同一个 Docker Desktop daemon。旧 checkout 位于 Windows 驱动器时，`old_dir` 填该 checkout 在 WSL 中的路径。旧覆盖文件含 Windows 绝对路径时，用旧配置的副本换成 WSL 中对应的路径。停机前用 `old ps -a` 核对原项目的容器，按下节确认原卷。

```bash
set -eu
old_dir=/path/to/old-skillhub
new_dir=/path/to/new-skillhub
old_files=(-f "$old_dir/docker/docker-compose.yml")
new_files=(-f "$new_dir/docker/docker-compose.yml")

old() { docker_on_context compose -p "$project" "${old_files[@]}" --env-file "$old_dir/.env" "$@"; }
new() {
    COMPOSE_PROJECT_NAME="$project" docker_on_context compose -p "$project" "${new_files[@]}" --env-file "$new_dir/.env" "$@"
}
storage_services() {
    local service
    for service in mysql redis minio; do
        if grep -Fxq "$service" <<< "$1"; then
            printf '%s\n' "$service"
        fi
    done
}
checked_volume() (
    volume="${project}_$1-data"
    labels=$(docker_on_context volume inspect -f '{{index .Labels "com.docker.compose.project"}}/{{index .Labels "com.docker.compose.volume"}}' "$volume")
    if [ "$labels" != "$project/$1-data" ]; then
        printf '卷标签不符 %s (%s)\n' "$volume" "$labels" >&2
        exit 1
    fi
    printf '%s\n' "$volume"
)
check_data_mounts() (
    for service in $(cat "$backup_dir/data-services"); do
        volume=$(checked_volume "$service")
        cid=$("$1" ps --all --quiet "$service")
        data_dir=/data
        if [ "$service" = mysql ]; then data_dir=/var/lib/mysql; fi
        mount=$(docker_on_context inspect --type container -f "{{range .Mounts}}{{if eq .Destination \"$data_dir\"}}{{.Type}} {{.Name}}{{end}}{{end}}" "$cid")
        if [ "$mount" != "volume $volume" ]; then
            printf '容器 %s 使用的卷与预期不符 (%s)\n' "$service" "$mount" >&2
            exit 1
        fi
        printf '项目 %s 服务 %s 卷 %s -> %s\n' "$project" "$service" "$volume" "$data_dir"
    done
)
offline_volume() (
    volume=$(checked_volume "$1")
    options=$2
    shift 2
    attached=$(docker_on_context ps -q --filter "volume=$volume")
    if [ -n "$attached" ]; then
        printf '卷仍被运行中的容器使用 %s\n' "$volume" >&2
        exit 1
    fi
    docker_on_context run --rm -i --pull never --network none --user 0:0 \
        --mount "type=volume,src=$volume,dst=/data,volume-nocopy$options" \
        --entrypoint sh redis:7-alpine -ec "$@"
)
checksum() {
    if command -v sha256sum >/dev/null; then sha256sum "$@"; else shasum -a 256 "$@"; fi
}
verify_backup() (
    cd "$backup_dir"
    checksum -c SHA256SUMS
    test "$(cat project)" = "$backup_project"
    active_services=$("$1" config --services)
    if [ "$(cat data-services)" != "$(storage_services "$active_services")" ]; then
        printf '内置数据服务与备份清单不符\n' >&2
        exit 1
    fi
)
convert_minio() {
    if grep -Fxq minio "$backup_dir/data-services"; then
        offline_volume minio '' 'chown -R 1000:1000 /data; stat -c "MinIO volume %u:%g mode=%a" /data' < /dev/null
    fi
}
```

卷操作使用一次性 `redis:7-alpine` 容器。即使 Redis 外接，也要在执行备份或恢复的 daemon 上预载该镜像。若使用预构建镜像，按 `new config --images` 核对项目标签。`credentials` 和内置 `minio-init` 共用 `skillhub-marketplace:<项目名>`，前端镜像须从 Dockerfile 的 `compose` 目标构建。

按以下步骤核对数据服务的实际挂载。检查只输出卷名和容器内路径，避免将敏感配置打印到终端。以下命令适用于指南中的项目命名卷。使用自定义卷或宿主目录的部署按其实际挂载和备份流程迁移。

##### 停止旧服务并备份

暂停业务写入。按原部署实际使用的服务记录可核对的 MySQL 数据、Redis 键或 MinIO 对象。下面的命令从旧配置取得内置数据服务列表，核对旧容器实际挂载的卷，保存旧镜像供回滚，然后用旧版配置停机。备份目录含业务数据，按敏感资料保管。

```bash
# 检查新配置中的外接凭据是否成对，不输出凭据值。检查失败时先修正覆盖文件。
new config --format json | python3 -c '
import json, sys
env = json.load(sys.stdin)["services"]["backend"]["environment"]
for access, secret in [("AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY"), ("OBS_ACCESS_KEY", "OBS_SECRET_KEY")]:
    if bool(env.get(access)) != bool(env.get(secret)):
        sys.exit(f"请同时配置或移除 {access} 和 {secret}")
'
umask 077
old_services=$(old config --services)
data_services=$(storage_services "$old_services")
if [ -z "$data_services" ]; then
    printf '原项目没有内置数据卷，使用外接部署流程\n' >&2
    exit 1
fi
backup_dir=$(mktemp -d "${TMPDIR:-/tmp}/skillhub-upgrade.XXXXXXXX")
backup_project=$project
printf '%s\n' "$project" > "$backup_dir/project"
printf '%s\n' "$data_services" > "$backup_dir/data-services"
printf 'services:\n' > "$backup_dir/rollback.yml"
check_data_mounts old
for service in $old_services; do
    cid=$(old ps --all --quiet "$service")
    image=$(docker_on_context inspect --type container -f '{{.Image}}' "$cid")
    saved_image="$project-rollback-$service:${backup_dir##*.}"
    docker_on_context image tag "$image" "$saved_image"
    printf '  %s:\n    image: %s\n' "$service" "$saved_image" >> "$backup_dir/rollback.yml"
done
if grep -Fxq redis <<< "$data_services"; then
    old exec -T redis redis-cli SAVE < /dev/null
fi
old stop --timeout 120
checksum_files=(project rollback.yml data-services)
for service in $data_services; do
    offline_volume "$service" ',readonly' 'tar --numeric-owner -C /data -cpf - .' < /dev/null > "$backup_dir/$service.tar"
    checksum_files+=("$service.tar")
done
(cd "$backup_dir"; checksum "${checksum_files[@]}" > SHA256SUMS)
verify_backup old
old down
printf '备份目录 %s\n' "$backup_dir"
```

##### 在原 daemon 复用旧卷

在原 daemon 保持原项目名。执行 `new build`，或载入已构建的候选镜像。保留内置 MinIO 时，启动候选版前用一次性命令把整个旧 MinIO 卷交给容器内的 `1000:1000`。

```bash
backup_project=$project
verify_backup new
new create --no-build --pull never
check_data_mounts new
convert_minio
new up -d --no-build --pull never --wait --wait-timeout 180
```

##### 在 remap daemon 恢复旧卷

切换前，在原 daemon 按 `rollback.yml` 中的标签，用 `docker_on_context image save` 导出内置 MySQL 和 Redis 的原镜像。

在目标 Linux 主机按第 2 节设置 context 和项目名，按第 4.3 节启用重映射，再运行“设置迁移命令”的代码块。用 `docker_on_context image load` 导入原镜像，并按目标 Compose 文件要求设置标签。`new build` 只构建项目镜像。构建或载入项目镜像后，下方命令会检查 `new config --images` 列出的镜像均在目标 daemon 上可用。

将备份目录放到目标主机的受控位置，为 `backup_project` 填旧项目名。在空卷恢复备份及文件所有权。保留内置 MinIO 时，再转换该卷的所有权。

```bash
backup_dir=/path/to/copied-backup
backup_project=skillhub
verify_backup new
data_services=$(cat "$backup_dir/data-services")
images=$(new config --images)
for image in $images; do
    docker_on_context image inspect "$image" >/dev/null
done
new create --no-build --pull never
check_data_mounts new
for service in $data_services; do
    offline_volume "$service" '' '
        if [ -n "$(ls -A /data)" ]; then
            echo "目标卷必须为空" >&2
            exit 1
        fi
        tar --numeric-owner -C /data -xpf -
        stat -c "restored %u:%g mode=%a" /data
    ' < "$backup_dir/$service.tar"
done
convert_minio
new up -d --no-build --pull never --wait --wait-timeout 180
```

##### 验收和回滚

在恢复业务流量前执行第 6 节的健康检查。按原部署核对数据库账号和旧数据、Redis 键。保留内置 MinIO 的部署还须从原桶读回旧对象，并写入、读回和删除一个测试对象。轮换 S3 凭据时确认旧值已被拒绝。内置五个服务使用 UID/GID 重映射时，再执行第 6.4 节。确认迁移完成后，加密归档需要保留的回滚配置，清理含旧明文口令的配置文件和副本。

如果原 daemon 上的升级失败，继续停写。若终端已退出，重新设置原 context、项目名、覆盖文件和备份目录。以下命令恢复清单中原内置卷的内容和所有权，并以备份记录的镜像和旧配置启动。恢复会清除本次升级对这些卷的写入。确认目标项目和备份正确后再执行。

已经恢复业务写入的部署先重新停写，并备份切换后产生的新数据，再决定回滚路径。

```bash
backup_project=$project
verify_backup old
data_services=$(cat "$backup_dir/data-services")
new down
for service in $data_services; do
    offline_volume "$service" '' '
        find /data -mindepth 1 -maxdepth 1 -exec rm -rf -- {} +
        tar --numeric-owner -C /data -xpf -
    ' < "$backup_dir/$service.tar"
done
old -f "$backup_dir/rollback.yml" up -d --no-build --pull never --wait --wait-timeout 180
```

重映射切换失败时，先在目标 daemon 执行 `new down`。再按切换方式返回原 Docker 存储。

- 若在同一台主机就地启用了重映射，恢复切换前的 `/etc/docker/daemon.json`。原先有配置文件时，恢复后用 `dockerd --validate` 校验。原先没有配置文件时，移除本次新增文件。随后重启 `docker.service`。用 `docker info` 确认存储目录、驱动和安全模式与切换前一致。
- 若切换到了另一台 daemon，重新选择原 Docker context。

恢复原项目名、覆盖文件列表和备份目录。设置 `backup_project=$project`，执行 `verify_backup old`，然后用 `old -f "$backup_dir/rollback.yml" up -d --no-build --pull never --wait --wait-timeout 180` 在原卷上启动旧版。重新检查健康和旧数据。

### 4.3 为 Linux Docker 启用 UID/GID 重映射

需要隔离宿主 UID/GID 的部署应启用 `userns-remap`。以下重启命令仅用于专用 Ubuntu 22.04 x86_64 主机，例如 A2。要求本机系统级 `docker.service` 通过默认 Docker socket 提供 API，并读取 `/etc/docker/daemon.json`。Docker context 选择 CLI 的连接对象。`systemctl` 操作当前登录主机上的服务。远端、rootless 或自定义 daemon 按各自的维护流程操作。

在 Docker 宿主机执行以下只读检查。将第 2 节选定的 context、实际监听 socket 和 systemd 服务三者核对到同一 daemon。

```bash
check_a2_socket() {
    local endpoint
    endpoint=$(docker context inspect "$docker_context" --format '{{.Endpoints.docker.Host}}') || return
    case "$endpoint" in
        unix:///var/run/docker.sock|unix:///run/docker.sock) ;;
        *) printf 'A2 默认服务要求本机 Docker socket，当前是 %s\n' "$endpoint" >&2; return 1 ;;
    esac
}
(
    set -eu
    check_a2_socket
    sudo systemctl cat docker.service docker.socket
    sudo systemctl show docker.service --property=MainPID --property=ExecStart
    sudo systemctl show docker.socket --property=Listen --property=Service
    sudo ss -xlpn | grep -E '/(var/)?run/docker\.sock'
    sudo env -u DOCKER_CONTEXT -u DOCKER_HOST docker --host unix:///var/run/docker.sock info \
        --format 'daemon={{.Name}} id={{.ID}} arch={{.Architecture}} root={{.DockerRootDir}} driver={{.Driver}} security={{json .SecurityOptions}}'
)
```

核对 `docker.socket` 的实际监听路径为 `/run/docker.sock` 或等价的 `/var/run/docker.sock`，并确认它将 socket 交给实际运行的 `docker.service`。检查 `ExecStart` 和 drop-in，确认该服务使用默认配置路径，或显式指定同一个 `/etc/docker/daemon.json`。合并前确保服务启动参数和 JSON 中的选项没有重复。

启用重映射后，Docker 使用新的存储目录。升级既有部署时，先按第 4.2 节备份原 daemon 的内置卷和原镜像。记录上一段命令输出的存储目录、驱动和安全模式。将原 `/etc/docker/daemon.json` 备份到受控位置。如果原文件不存在，记录这一状态。核对 socket、配置路径和 unit 后，再合并配置并重启。

将以下键合并到该 daemon 的 `/etc/docker/daemon.json`。

```json
{
  "userns-remap": "default",
  "storage-driver": "overlay2",
  "features": {"containerd-snapshotter": false}
}
```

```bash
(
    set -eu
    check_a2_socket
    sudo dockerd --validate --config-file=/etc/docker/daemon.json
    sudo systemctl restart docker.service
    sudo env -u DOCKER_CONTEXT -u DOCKER_HOST docker --host unix:///var/run/docker.sock info \
        --format '{{.Architecture}} {{.Driver}} {{json .SecurityOptions}}'
    sudo awk -F: '$1=="dockremap" {print FILENAME, $2, $3}' /etc/subuid /etc/subgid
)
```

确认输出包含 `name=userns`，且 `dockremap` 的 UID 段和 GID 段各有至少 65,536 个 ID。按第 4.2 节配置凭据文件所有者和 tmpfs 卷的宿主 GID。

升级存量部署时，按第 4.2 节在 remap daemon 恢复旧卷。若使用宿主目录挂载，按该 daemon 的映射设置目录的宿主 UID 和 GID。部署内置五个服务后执行第 6.4 节。 [Docker daemon 配置路径](https://docs.docker.com/engine/daemon/) · [Docker UID 重映射](https://docs.docker.com/engine/security/userns-remap/) · [Docker 镜像存储](https://docs.docker.com/engine/storage/containerd/)

## 5 手工启动与重建

在仓库根目录使用第 2 节定义的 `dc`。已有部署沿用原 context、项目名及覆盖文件。外接依赖的部署先按第 8 节完成 Compose 文件列表，再执行以下命令。

如果无法从上游拉取 MinIO 基础镜像，先从已批准的镜像归档或内部仓库预载对应版本，并在 Docker daemon 中将它标记为 `minio/minio:RELEASE.2025-09-07T16-13-09Z`。

```bash
dc config -q && dc up -d --build
```

首次运行需要构建 Backend 和 Frontend 镜像，耗时取决于网络，后续启动秒级完成。

如果 PyPI 或 apt 下载缓慢，可在同一 Bash 终端为本次构建设置镜像源。

```bash
PIP_INDEX_URL=https://mirrors.aliyun.com/pypi/simple \
PIP_TRUSTED_HOST=mirrors.aliyun.com \
APT_MIRROR=mirrors.aliyun.com \
dc up -d --build
```

也可在 `.env` 末尾取消注释 `PIP_INDEX_URL`、`PIP_TRUSTED_HOST`、`APT_MIRROR` 三行并填写镜像地址。

执行 `dc ps -a`。确认 `credentials` 为 `healthy`，Backend 和 Frontend 正在运行。使用内置 MySQL 时，确认 `mysql` 为 `healthy`。使用内置 MinIO 时，确认 `minio-init` 为 `Exited (0)`。

如果 MySQL 日志提示 `SkillHub database initialization is incomplete`，先修正报错的 SQL 或挂载。已有数据的实例从已验证的备份恢复。尚未投入使用的实例可以保留故障卷供排查，并使用新的空数据卷重新初始化。

## 6 验证

### 6.1 健康检查

从发布端口的宿主机检查以下地址。使用 Windows PowerShell 时，将 `curl` 写成 `curl.exe`。如果在 `.env` 中调整了发布端口，使用实际端口。

```bash
curl -f http://localhost:8100/api/health
curl -f http://localhost:9002/health
curl -f http://localhost:9002/api/health
```

### 6.2 浏览器验证

浏览器访问 `http://localhost:9002`。页面能够正常打开且市场内容可以加载，说明 Frontend 与 Backend 已正常连通。全新部署的市场首页为空，属正常现象：

![市场首页](../../assets/img/一键部署-市场首页.png)

### 6.3 完整发布流程

使用准备的发布账号和审核账号，继续验证完整发布流程：

1. 使用发布账号登录并提交 Skill，确认状态为"审核中"。
2. 使用独立审核账号登录，在"待审核"中通过该 Skill。
3. 返回市场页面，确认该 Skill 已可见。

![发布后的市场首页](../../assets/img/一键部署-市场首页-已发布.png)

### 6.4 验证容器身份和宿主 UID/GID 重映射

在启用了 `userns-remap` 且运行内置五个服务的 Linux Docker 宿主机上执行。沿用第 2 节的 context 和项目设置，并确认 context 指向本机 daemon。命令读取容器 PID 1 的实际 UID、GID 和映射，并与宿主进程的身份核对。

```bash
(
    set -eu
    fail() { printf 'UID 验收失败 [%s] %s\n' "$service" "$*" >&2; exit 1; }
    identity() {
        awk '
            $1 == "Uid:" { uid = $3; uids++ }
            $1 == "Gid:" { gid = $3; gids++ }
            END {
                if (uids != 1 || gids != 1 || uid !~ /^[1-9][0-9]*$/ || gid !~ /^[1-9][0-9]*$/) exit 1
                print uid ":" gid
            }'
    }
    map_id() {
        awk -v id="$1" '
            NF != 3 || $1 !~ /^[0-9]+$/ || $2 !~ /^[0-9]+$/ || $3 !~ /^[1-9][0-9]*$/ { bad = 1; next }
            $2 == 0 { bad = 1 }
            $1 == 0 { roots++ }
            id >= $1 && id - $1 < $3 { mapped = $2 + id - $1; hits++ }
            END {
                if (bad || roots != 1 || hits != 1) exit 1
                printf "%.0f\n", mapped
            }'
    }
    for service in mysql redis minio backend frontend; do
        cid=$(dc ps -q "$service") || fail '读取 Compose 容器失败'
        [ -n "$cid" ] || fail '服务未运行'
        pid=$(docker_on_context inspect --type container -f '{{.State.Pid}}' "$cid") || fail '读取宿主 PID 失败'
        case "$pid" in ''|0|*[!0-9]*) fail '宿主 PID 无效' ;; esac
        container_status=$(docker_on_context exec "$cid" cat /proc/1/status) || fail '读取容器 PID 1 状态失败'
        inner=$(printf '%s\n' "$container_status" | identity) || fail '容器 UID/GID 缺失或为 0'
        host_status=$(sudo cat "/proc/$pid/status") || fail '读取宿主进程状态失败'
        host=$(printf '%s\n' "$host_status" | identity) || fail '宿主 UID/GID 缺失或为 0'
        uid_map=$(sudo cat "/proc/$pid/uid_map") || fail '读取 uid_map 失败'
        gid_map=$(sudo cat "/proc/$pid/gid_map") || fail '读取 gid_map 失败'
        uid=$(printf '%s\n' "$uid_map" | map_id "${inner%:*}") || fail 'uid_map 无有效重映射'
        gid=$(printf '%s\n' "$gid_map" | map_id "${inner#*:}") || fail 'gid_map 无有效重映射'
        [ "$host" = "$uid:$gid" ] || fail '宿主身份与映射不符'
        current_pid=$(docker_on_context inspect --type container -f '{{.State.Pid}}' "$cid") || fail '复查宿主 PID 失败'
        [ "$pid" = "$current_pid" ] || fail '验收期间容器进程发生变化'
        printf '[%s] 容器 PID 1 UID:GID=%s 宿主 PID=%s UID:GID=%s\nuid_map\n%s\ngid_map\n%s\n' \
            "$service" "$inner" "$pid" "$host" "$uid_map" "$gid_map"
    done
    printf '通过 5 个服务的 UID/GID 验收\n'
)
```

以退出码 0 和最后的通过消息为准。服务继承 daemon 的映射时，`HostConfig.UsernsMode` 可以为空。

## 7 可选能力

完成基础部署后，可按需启用下列能力。在 `.env` 中修改配置后，使用当前项目的 `dc up -d backend` 重建 Backend。

| 能力　　　　 | 说明　　　　　　　　　　　　　　　　　　　　　| 不启用时的表现　　　　　　　　|
| --------------| -----------------------------------------------| -------------------------------|
| **审查** | 发布前自动检测安全风险　　　　　　　　　　　　| 直接进入审核　　　　　　　|
| **检索系统** | 语义搜索，比关键词匹配更准　　　　　　　　　　| 搜索退化为关键词匹配　　　　　|
| **分类标签** | 新发布 Skill 自动打分类标签，用于首页类别展示 | 首页无类别，Skill 无分类标签　|
| **推荐系统** | 首页「推荐精选」个性化排序（上限 `MARKET_REC_LIST_TOP_K`）　　　　　　　　| 「推荐精选」与 `POST /recommend` 按下载量返回 200 |

### 7.1 审查

在 `.env` 中配置，模型接口需兼容 OpenAI Chat Completions：

```env
MARKET_SKILL_REVIEW_ENABLED=true
MARKET_SKILL_REVIEW_MODEL_BASE_URL=https://your-review-model-service/v1
MARKET_SKILL_REVIEW_MODEL_API_KEY=***
MARKET_SKILL_REVIEW_MODEL_NAME=test-review-model
MARKET_SKILL_REVIEW_MODEL_TIMEOUT_SECONDS=300
```

- 关闭（默认）：发布后直接进入审核
- 开启：先审查；通过后转为「待审核」，不通过则发布失败
- 开启时若未配齐模型参数，发布会被拒绝
- 覆盖普通 Skill 与 SwarmSkill

验证：重建 Backend 后提交 Skill，状态先显示「审查中」即生效。审查完成后可在「审查详情」页查看各维度检查结果与 AI 语义复核结论：

![审查详情](../../assets/img/一键部署-系统审查详情.png)

### 7.2 检索系统

开启语义搜索需要一个向量模型（Embedding）服务，接口兼容 OpenAI 的 `/v1/embeddings` 即可。

在 `.env` 中配置：

```env
# 向量模型（必需）
MARKET_RETRIEVAL_EMBEDDING_API_BASE_URL=https://your-embedding-service/v1
MARKET_RETRIEVAL_EMBEDDING_API_KEY=***
MARKET_RETRIEVAL_EMBEDDING_MODEL=test-embedding-model
MARKET_RETRIEVAL_EMBEDDING_BATCH_SIZE=16

# 检索策略（默认值，无需改动）
MARKET_RETRIEVAL_BUILD_METHOD=embedding_bm25
MARKET_RETRIEVAL_SEARCH_METHOD=embedding

# 定时任务
MARKET_RETRIEVAL_REBUILD_CRON=0 * * * *
MARKET_RETRIEVAL_REBUILD_ON_STARTUP=true
```

模型服务若运行在宿主机上，容器内用 `host.docker.internal` 访问；运行在其他机器上则填写对应地址。Redis 已由 compose 自动提供，无需额外配置。

验证：重建 Backend 后执行 `dc logs backend | grep -F 'retrieval index rebuild run end'`，有输出就表示索引建好了。然后在市场页面用一个**近义词**搜索——例如 Skill 描述写的是「旅行」，改搜「旅游」——能搜到说明语义检索已生效；只有搜原词才命中，说明仍在走关键词兜底，索引未生效。

![语义检索效果](../../assets/img/一键部署-语义检索.png)

### 7.3 Skill 分类标签

新发布的 Skill 由对话模型（LLM）自动分配分类标签，用于首页类别展示。它随检索模块一同启动，无需单独部署，模型接口兼容 OpenAI 即可。

在 `.env` 中配置：

```env
# 分类用的对话模型；不配时会自动复用检索系统的主模型配置
MARKET_RETRIEVAL_SKILL_TAG_LLM_MODEL=test-chat-model
MARKET_RETRIEVAL_SKILL_TAG_LLM_API_BASE_URL=https://your-chat-model-service/v1
MARKET_RETRIEVAL_SKILL_TAG_LLM_API_KEY=***

# 定时任务，默认每分钟执行一次，无需改动
MARKET_RETRIEVAL_SKILL_TAG_CRON=* * * * *
MARKET_RETRIEVAL_SKILL_TAG_ON_STARTUP=true
```

- 分类是增量进行的：只处理新发布、有变更或还没分类的 Skill，不会重复分类
- 如果没配模型或模型不可用，服务照常运行，只是不执行分类、首页没有类别展示，启动日志里会有明确报错

验证：发布一个 Skill，日志出现 `retrieval skill-tag refresh run end` 后，首页对应类别下就能看到该 Skill。

![分类标签效果](../../assets/img/一键部署-分类标签.png)

### 7.4 推荐系统

首页「推荐精选」走个性化推荐（上限 `MARKET_REC_LIST_TOP_K`）；「全部」与分类页仍按下载量。需 Milvus 与独立的 `MARKET_REC_EMBEDDING_*`。Redis 已由 compose 自动提供。在 `.env` 中配置：

```env
MARKET_RECOMMENDER_ENABLED=true
MARKET_REC_LIST_TOP_K=50
MARKET_REC_REBUILD_ON_STARTUP=true
MARKET_REC_MMR_LAMBDA=0.5
MARKET_REC_EMBEDDING_API_BASE_URL=https://your-embedding-service/v1
MARKET_REC_EMBEDDING_API_KEY=***
MARKET_REC_EMBEDDING_MODEL=your-embedding-model
MILVUS_HOST=host.docker.internal
MILVUS_PORT=19530
MILVUS_COLLECTION=skill_index
# MILVUS_USER=root
# MILVUS_PASSWORD=***
```

改完后重建 Backend。完整说明见[运维指南 / 推荐系统](../../6.%20运维指南/可选能力/推荐系统/README.md)。

## 8 跳过部分服务（使用外部依赖）

如果宿主机已有 MySQL、Redis 或 MinIO 并希望复用，可用 Compose 覆盖文件跳过对应容器并指向外部服务。新装可复制示例模板。已有部署沿用原覆盖文件。

```bash
cp docker/docker-compose.override.yml.example docker/docker-compose.override.yml
```

编辑覆盖文件，按模板取消注释并修改地址。使用外接示例中的 `!override` 时，Compose 需要 2.24.4 或更新版本。复用多个外部服务时，在同一个 `depends_on` 映射中保留 `credentials` 和仍由本编排启动的依赖。

在第 2 节的 `compose_files` 中保留基础文件，然后按原顺序列出每份覆盖文件。以下示例适用于只有基础文件的新装配置。在准备第 4.2 节的凭据前添加覆盖文件。

```bash
compose_files+=(-f docker/docker-compose.override.yml)
```

随后用同一个 `dc` 准备凭据，并按第 5 节启动。日常重建、停机和更新也沿用同一组参数。

| 场景 | 跳过容器 | Backend 配置 |
|------|----------|--------------|
| 外接 MySQL | mysql | `DB_HOST`、`DB_PORT`、`DB_USER`、`STORE_DB_NAME` |
| 外接 Redis | redis | `REDIS_HOST`、`REDIS_PORT` |
| 外接 MinIO 或 OBS | minio、minio-init | `STORAGE_TYPE`、`MARKET_CREDENTIALS_MODE`、`MARKET_S3_ENDPOINT`、`MARKET_S3_REGION`、`MARKET_BUCKET_NAME` |

### 8.1 配置外接 MySQL

启用覆盖模板的示例 A，并按本节开头的命令显式传入两个 Compose 文件。在 `.env` 设置 `SKILLHUB_MYSQL_MODE`。

| 模式 | 配置 |
|---|---|
| `external-password` | 填写 `DB_HOST`、`DB_PORT`、`DB_USER` 和 `STORE_DB_NAME`。将已获授权的应用口令录入加密包的 `MYSQL_PASSWORD`，可保留引号和反斜杠。 |
| `external-url` | 将原有效的 `STORE_DB_URL` 或 `MARKET_DB_URL` 整串录入加密包，在覆盖文件启用 `STORE_DB_URL_FILE: /run/skillhub/mysql-app/url`。两项都录入时优先使用 `STORE_DB_URL`。 |

沿用第 4.2 节的加密命令，在 `encrypt` 后加 `--mysql-mode external-password` 或 `--mysql-mode external-url`，生成新的密文文件。两个外接模式都无需提供 MySQL root 口令。已有带 root 占位的分项包可在 `external-password` 模式继续使用。需要给推荐系统等独立分项消费者留用连接时，在 `external-url` 模式同时录入其应用口令并保留对应分项。

迁移整串配置时，保留 URL 中已有的百分号编码及查询参数。录入后，从 `.env` 和所有 Compose 覆盖文件删除明文 URL、口令及对应插值赋值。确认只设置了凭据包和运行文件的路径，再启动整套服务。若 URL 文件缺失或有误，Backend 会报错并停止。

如果 URL 用 `ssl_ca` 指定 CA，将 CA 证书只读挂载到 Backend。URL 参数使用容器内路径，如 `ssl_ca=/run/skillhub/mysql-tls/ca.pem`。需要验证服务名称时保留 `ssl_check_hostname=true`，并用与服务证书匹配的主机名。 [覆盖模板](../../../../docker/docker-compose.override.yml.example)

### 8.2 配置外接对象存储

先在外部服务创建 Bucket。将 Bucket 名称填入 `MARKET_BUCKET_NAME`，将服务地址填入 `MARKET_S3_ENDPOINT`。后端会按配置访问已有 Bucket。

静态 OBS 使用以下 Backend 配置。示例为华北-北京四，实际值以桶所在区域为准。Endpoint 使用区域域名，Bucket 名称单独配置。

```yaml
environment:
  STORAGE_TYPE: OBS
  MARKET_CREDENTIALS_MODE: static
  MARKET_S3_REGION: cn-north-4
  MARKET_S3_ENDPOINT: https://obs.cn-north-4.myhuaweicloud.com
  MARKET_BUCKET_NAME: your-existing-bucket
```

将静态 OBS 的访问密钥和秘密密钥分别录入凭据包的 `MINIO_ROOT_USER` 和 `MINIO_ROOT_PASSWORD`。静态模式应显式设置 `MARKET_CREDENTIALS_MODE: static`，因为 OBS 缺省使用动态模式。 [OBS 区域域名与访问规则](https://support.huaweicloud.com/usermanual-obs/obs_41_0003.html)

外接 MinIO 使用 `STORAGE_TYPE: MinIO` 和 `MARKET_CREDENTIALS_MODE: static`。使用外部 MinIO 的地址、Bucket 和区域设置，并将应用使用的 S3 凭据录入同两个字段。

动态 OBS 保留区域、Endpoint 和 Bucket。按示例 C 启用外接拓扑，并在 `backend` 和 `credentials` 的 `environment` 中都设置 `MARKET_CREDENTIALS_MODE: dynamic`。主站通过现有 `HUAWEICLOUD_*` IAM 配置获取临时凭据。

按第 4.2 节生成密文时，将 `-e MARKET_CREDENTIALS_MODE=dynamic` 加到 `docker run` 的镜像参数之前。如果检索和推荐没有独立的静态凭据，将两个 `MINIO_ROOT_*` 的提示都留空。此前填过占位值时，按此步骤重建密文包。按覆盖模板将 Backend 的两个 `MARKET_S3_*_FILE` 置空。若已有独立静态使用者，录入其实际密钥对，并省略这两项置空，沿用只读文件。

检索没有显式 AK/SK 时沿用 SDK 链，例如只读挂载的 `AWS_SHARED_CREDENTIALS_FILE`。已有使用静态凭据的推荐任务继续录入实际的密钥对。

仅当检索依赖 AWS 环境凭据或分发客户端依赖 OBS 别名时，才在基础文件后的第一个覆盖文件中对所需的一组变量成对使用 `!reset null`，恢复 `env_file` 读取。
AWS 使用 `AWS_ACCESS_KEY_ID` 和 `AWS_SECRET_ACCESS_KEY`，OBS 使用 `OBS_ACCESS_KEY` 和 `OBS_SECRET_KEY`。
所选外接凭据会出现在容器环境和 `docker inspect` 中。请使用独立凭据。
内置 MinIO 继续使用加密包及服务文件。 [覆盖模板](../../../../docker/docker-compose.override.yml.example)

## 9 常用命令

使用第 2 节定义的 `dc`。外接部署的命令组须包含全部原覆盖文件。修改 `.env` 后用 `up` 应用配置。轮换凭据按第 4.2 节停机并重建整套服务。

```bash
# 查看所有服务状态
dc ps

# 查看日志
dc logs -f backend

# 重启某个服务
dc restart backend

# 修改 .env 后重建某个服务
dc up -d backend

# 停止全部服务（数据保留在数据卷中）
dc down
```

要清空当前项目的内置测试数据时，单独执行 `dc down -v`。该命令会删除该项目的 MySQL、Redis 和 MinIO 数据卷。

### 9.1 MySQL 容器日志轮转与已有部署升级

`docker/docker-compose.yml` 中的 `mysql` 服务配置了 `json-file` 驱动，参数为 `max-size: "100m"`、`max-file: "10"`、`compress: "true"`。MySQL 容器的日志文件达到约 100 MB 时轮转，最多保留 10 个文件（含当前文件），自动删除最旧文件并压缩轮转文件。可按排障所需的保留量调整 MySQL 的日志配置。需要长期保存的日志应另行采集归档。

从仍使用明文口令的版本升级时，按第 4.2 节迁移已有 Compose 部署。迁移重建 MySQL 容器时会应用日志配置。

已使用加密凭据且只更新日志配置时，在维护窗口重建 MySQL 容器。`dc restart mysql` 会沿用原日志配置。沿用当前部署的 Docker context、项目名、环境文件和全部覆盖文件，确认 `credentials` 为 `healthy` 后执行以下命令。

```bash
# 检查配置，通过后仅重建 MySQL，复用已有镜像和数据卷
dc config -q && dc up -d --no-deps --no-build --pull never --force-recreate mysql

# 查看 MySQL 状态和实际采用的日志配置
dc ps mysql
docker_on_context inspect --format '{{.Name}} {{json .HostConfig.LogConfig}}' "$(dc ps -a -q mysql)"
```

MySQL 容器的输出应包含 `Type: json-file`，以及 `max-size: 100m`、`max-file: 10`、`compress: true` 对应的字符串配置项。随后按第 6 节检查服务健康，并确认原有数据可读。可在测试环境持续产生超过轮转阈值的 MySQL 容器输出，确认旧日志按配置淘汰。

重建会导致数据库短暂不可用，并删除旧 MySQL 容器的日志及未持久化文件。请提前归档所需日志并备份数据。保留 `mysql-data` 数据卷，**不要执行 `down -v`**。

该策略只管理 Docker 收集的 MySQL 标准输出和标准错误。数据库数据文件、binlog 和慢查询文件需分别配置保留策略。轮转行为和参数见 [Docker 官方文档](https://docs.docker.com/engine/logging/drivers/json-file/)。

## 10 常见问题

**部署问题**

- **`dc up` 报端口 3001、6379、3003 或 9002 被占用。** 在 `.env` 中修改对应的发布端口，或停止占用端口的服务。对应变量为 `MYSQL_HOST_PORT`、`REDIS_HOST_PORT`、`MINIO_API_PORT`、`FRONTEND_PORT`。
- **Backend 反复重启，日志报 `Can't connect to MySQL server`。** 检查当前配置的 MySQL 连接。使用内置 MySQL 时，可用 `dc logs mysql` 查看启动日志。
- **MySQL 报 `Access denied`**。检查密文包中的 root 和应用口令是否与已有数据库账户匹配。按第 4.2 节更新密文，保留数据卷。
- **Frontend 页面空白或接口 502。** 确认 Backend 容器为 `running`。若 Backend 容器曾被重建，Frontend 内 Nginx 可能仍使用旧地址。执行 `dc restart frontend`。
- **`docker build` 时 PyPI 超时或 JSON 截断**：设置环境变量 `PIP_INDEX_URL=https://mirrors.aliyun.com/pypi/simple`、`PIP_TRUSTED_HOST=mirrors.aliyun.com` 后重新构建，见第 5 节。
- **构建时报 `deb.debian.org` 连接超时或 `Unable to locate package git`**：apt 源不可达，设置环境变量 `APT_MIRROR=mirrors.aliyun.com` 后重新构建，见第 5 节。
- **点击下载没有跳转或浏览器打不开下载地址**：预签名下载 URL 基于 `MARKET_S3_ENDPOINT` 生成。compose 已将其设为 `http://minio:3003`（端口跟随 `MINIO_API_PORT`），Backend 容器通过 `extra_hosts` 可正常访问。浏览器需配置 hosts 映射 `127.0.0.1 minio` 才能解析预签名 URL 中的 `minio` 主机名，详见第 4.1 节。

**OAuth 问题**

- **登录失败或回调 404。** 确认 `.env` 中设置了 `MARKET_GITCODE_OAUTH_ENABLED=true`。回调地址应与 GitCode 应用设置一致。`MARKET_OAUTH_FRONTEND_ORIGIN` 应与浏览器访问地址一致，含端口。改完后执行 `dc up -d backend`。

**检索问题**

- **日志 `retrieval: failed to create embedding client`**：`MARKET_RETRIEVAL_EMBEDDING_API_BASE_URL` 或 `MARKET_RETRIEVAL_EMBEDDING_API_KEY` 配置有误，或容器内访问不到该服务。
- **日志 `retrieval_search: index not ready for group=skill, fallback`**：索引尚未构建完成，接口已降级为数据库查询，等待构建完成即可。
- **搜索无结果**：确认 Embedding API 在容器内可正常调用，且日志已出现 `retrieval index rebuild run end`。
- **日志 `skill-tag 分类功能未启用`**：分类模型未配置或不可用，按第 7.3 节配置后重建 Backend 容器。

**推荐问题**

- **关闭推荐后 `POST /recommend` 仍按下载量排序**：这是预期。未设置 `MARKET_RECOMMENDER_ENABLED=true` 时返回 200 且 `source=install_count`。要个性化需打开开关并重建 Backend
- **一直像下载量排序**：用户无 Redis 行为序列，或 `redis_sync` / Milvus 未就绪；见[运维指南 / 推荐系统](../../6.%20运维指南/可选能力/推荐系统/README.md)

## 11 更多文档

| 文档 | 说明 |
|------|------|
| [Docker 方式安装指导](./openJiuwen-Agentic-Hub安装指导.md) | 手动构建运行单容器，支持复用宿主机 MySQL / MinIO |
| [本地安装指导](../本地安装/openJiuwen-Agentic-Hub安装指导.md) | 不使用 Docker，直接在本地运行 Python + Node.js |
| [openJiuwen Agentic Hub 接口参考](../../7.%20API参考/openJiuwen-Agentic-Hub-接口参考.md) | **推荐** - 端点总览、curl 示例、可见性规则 |
| [推荐系统 API](../../7.%20API参考/推荐系统API.md) | 个性化推荐 HTTP 接口 |
| [登录接入指南](../登录接入指南.md) | 内置登录与企业账号登录的接入方式 |
| [OAuth 登录配置](../../6.%20运维指南/基础部署/OAuth登录配置.md) | GitCode / GitHub OAuth 完整配置 |
| [故障排查](../../6.%20运维指南/基础部署/故障排查.md) | 更多部署问题排查 |
| [升级说明](../升级说明.md) | 升级前检查项和变更记录 |

#!/usr/bin/env bash
set -euo pipefail

fail() {
    printf 'SkillHub Compose: %s\n' "$*" >&2
    exit 1
}

usage() {
    printf 'Usage: bash docker/compose-local.sh [up|ps|logs|stop|down|handoff]\n'
    printf 'Start a new default Compose installation or manage one created by this command.\n'
    printf 'Use handoff to stop this installation and continue with manual Compose.\n'
}

action=${1:-up}
if [[ "$action" == "--help" || "$action" == "-h" ]]; then
    usage
    exit 0
fi
if (( $# > 1 )); then
    usage >&2
    exit 1
fi
case "$action" in
    up|ps|logs|stop|down|handoff) ;;
    *) usage >&2; exit 1 ;;
esac

repo=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)
project=${COMPOSE_PROJECT_NAME:-skillhub}
[[ "$project" =~ ^[a-z0-9][a-z0-9_-]*$ ]] || fail "Invalid Compose project name."
uid=$(id -u)
[[ "$uid" != 0 ]] || fail "Run this command as the local deployment user."

for setting in DOCKER_HOST COMPOSE_FILE COMPOSE_PROFILES SKILLHUB_CREDENTIALS_UID \
    SKILLHUB_CREDENTIALS_KEY_FILE SKILLHUB_CREDENTIALS_FILE \
    SKILLHUB_MYSQL_HOST_GID SKILLHUB_S3_HOST_GID; do
    [[ -z "${!setting:-}" ]] || fail "$setting is set. Use the Docker Compose guide for this deployment."
done
[[ "${SKILLHUB_MYSQL_MODE:-builtin}" == builtin &&
   "${MARKET_CREDENTIALS_MODE:-static}" == static &&
   "${STORAGE_TYPE:-MinIO}" == MinIO ]] || fail "Use the Docker Compose guide for external services."

context=$(docker context show)
endpoint=$(docker context inspect "$context" --format '{{.Endpoints.docker.Host}}')
[[ "$endpoint" == unix://* ]] || fail "Select a local Docker context with a Unix socket."

docker_on_context() {
    docker --context "$context" "$@"
}

daemon=$(docker_on_context info --format '{{.ID}} {{.OSType}} {{json .SecurityOptions}}')
read -r daemon_id daemon_os security_options <<< "$daemon"
[[ "$daemon_os" == linux && "$daemon_id" =~ ^[a-zA-Z0-9:-]+$ ]] || fail "Use a local Linux Docker engine."
case "$security_options" in
    *name=userns*|*name=rootless*) fail "Use the Docker Compose guide to deliver credentials on this engine." ;;
esac
daemon_id=${daemon_id//:/_}

config_dir="$HOME/.config/skillhub/compose/$daemon_id"
bundle_dir="$config_dir/$project"
key_dir="$HOME/.local/share/skillhub/keys/compose/$daemon_id/$project"
env_file="$repo/.env"
handed_off="$bundle_dir/handed-off"
prepare_container="$project-skillhub-prepare"
export SKILLHUB_LOCAL_PROJECT_OWNER="$daemon_id/$project/$uid"
export SKILLHUB_CREDENTIALS_UID="$uid"
export SKILLHUB_CREDENTIALS_KEY_FILE="$key_dir/compose.key"
export SKILLHUB_CREDENTIALS_FILE="$bundle_dir/compose.enc"

dc() {
    # Older Compose versions can use the environment for interpolation even with -p.
    COMPOSE_PROJECT_NAME="$project" docker_on_context compose -p "$project" -f "$repo/docker/docker-compose.yml" \
        -f "$repo/docker/docker-compose.local.yml" --env-file "$repo/.env.example" "$@"
}

check_owner() {
    [[ "$2" == "$SKILLHUB_LOCAL_PROJECT_OWNER" ]] ||
        fail "Resource $1 was not created by this launcher. Follow the existing Compose guide."
    if [[ "$action" == up && ! -e "$SKILLHUB_CREDENTIALS_FILE" && ! -L "$SKILLHUB_CREDENTIALS_FILE" ]]; then
        fail "Managed resources exist without an encrypted bundle. Restore the original credentials before startup."
    fi
}

check_project_resources() {
    local records name resource_project owner
    records=$(docker_on_context container ls -a --filter "label=com.docker.compose.project=$project" \
        --format '{{.Names}}|{{.Label "org.openjiuwen.skillhub.compose-local"}}')
    while IFS='|' read -r name owner; do
        [[ -n "$name" ]] || continue
        check_owner "$name" "$owner"
    done <<< "$records"

    local owned_data=0 has_runtime_credentials=false volume
    records=$(docker_on_context volume ls \
        --format '{{.Name}}|{{.Label "com.docker.compose.project"}}|{{.Label "com.docker.compose.volume"}}|{{.Label "org.openjiuwen.skillhub.compose-local"}}')
    while IFS='|' read -r name resource_project volume owner; do
        case "$name" in
            "${project}_mysql-data"|"${project}_redis-data"|"${project}_minio-data")
                check_owner "$name" "$owner"
                owned_data=$((owned_data + 1))
                ;;
            "${project}_mysql-root-credentials"|"${project}_mysql-app-credentials"|\
            "${project}_s3-credentials"|"${project}_backend-secrets")
                [[ "$resource_project" == "$project" && "$volume" == "${name#"${project}_"}" ]] ||
                    fail "Unexpected credential volume $name. Use the existing Compose guide."
                has_runtime_credentials=true
                ;;
            *)
                if [[ "$resource_project" == "$project" ]]; then
                    fail "Unexpected data volume $name. Use the existing Compose guide."
                fi
                ;;
        esac
    done <<< "$records"
    if [[ "$has_runtime_credentials" == true && "$owned_data" != 3 ]]; then
        fail "Credential volumes exist without this launcher's data volumes. Use the existing Compose guide."
    fi

    records=$(docker_on_context network ls \
        --format '{{.Name}}|{{.Label "com.docker.compose.project"}}|{{.Label "org.openjiuwen.skillhub.compose-local"}}')
    while IFS='|' read -r name resource_project owner; do
        if [[ "$name" == "${project}_default" || "$resource_project" == "$project" ]]; then
            check_owner "$name" "$owner"
        fi
    done <<< "$records"
}

private_directory() {
    mkdir -p "$1"
    [[ -d "$1" && ! -L "$1" && -O "$1" ]] || fail "Expected a directory owned by the deployment user at $1."
    chmod 700 "$1"
}

lock_project() {
    umask 077
    private_directory "$config_dir"
    lock_file="$config_dir/$project.lock"
    [[ ! -L "$lock_file" && ( ! -e "$lock_file" || -f "$lock_file" ) ]] || fail "Invalid project lock file."
    exec 9>>"$lock_file"
    # Hold the host-side lock through startup. Docker Desktop bind mounts may not enforce guest locks.
    case "$(uname -s)" in
        Darwin)
            /usr/bin/lockf -s /dev/fd/9 2>/dev/null || {
                # Older macOS lockf requires a command and returns EX_USAGE (64).
                [[ $? == 64 ]] || fail "Could not acquire the project lock."
                # Perl locks the inherited descriptor, which Bash keeps open.
                /usr/bin/perl -MFcntl=LOCK_EX -e 'flock(STDIN, LOCK_EX) or die "Could not acquire the project lock: $!\n"' <&9
            }
            ;;
        Linux) flock -x 9 ;;
        *) fail "Run on macOS or Linux (including a WSL 2 Linux filesystem)." ;;
    esac
}

check_default_env() {
    [[ -f "$env_file" && ! -L "$env_file" ]] && cmp -s "$env_file" "$repo/.env.example" ||
        fail "The local Compose command uses the default .env.example. Use the Docker Compose guide for an edited .env."
}

check_not_handed_off() {
    if [[ -e "$handed_off" || -L "$handed_off" ]]; then
        fail "This project was handed off to manual Compose. Use the existing Compose guide."
    fi
}

print_credential_paths() {
    printf 'Credential key path %s\nEncrypted bundle path %s\n' \
        "$SKILLHUB_CREDENTIALS_KEY_FILE" "$SKILLHUB_CREDENTIALS_FILE"
}

if [[ "$action" != up ]]; then
    [[ -f "$env_file" && -d "$key_dir" && -d "$bundle_dir" ]] ||
        fail "This checkout and project have not been prepared with the local Compose command."
    if [[ "$action" == stop || "$action" == down || "$action" == handoff ]]; then
        lock_project
    fi
    if [[ "$action" != handoff ]]; then
        check_not_handed_off
    fi
    check_project_resources
    case "$action" in
        logs) dc logs --tail 100 ;;
        handoff)
            # Record the transfer before removing containers, when their ownership can still be checked.
            [[ -f "$handed_off" ]] || (set -o noclobber; : > "$handed_off")
            dc down
            print_credential_paths
            ;;
        *) dc "$action" ;;
    esac
    exit
fi

for setting in STORE_DB_NAME MARKET_BUCKET_NAME; do
    value=${!setting:-}
    if [[ -n "$value" && "$setting=$value" != "$(grep -m 1 "^$setting=" "$repo/.env.example")" ]]; then
        fail "Use the existing Compose guide when overriding $setting."
    fi
done
[[ ! -e "$repo/docker/docker-compose.override.yml" && ! -e "$repo/docker/docker-compose.override.yaml" ]] ||
    fail "A Compose override is present. Use the Docker Compose guide."
if [[ -e "$env_file" || -L "$env_file" ]]; then
    check_default_env
fi

lock_project
check_not_handed_off

remove_interrupted_preparer() {
    local record container_id owner remaining
    record=$(docker_on_context container ls -a --no-trunc --filter "name=^/$prepare_container$" \
        --format '{{.ID}}|{{.Label "org.openjiuwen.skillhub.compose-local"}}')
    IFS='|' read -r container_id owner <<< "$record"
    [[ -n "$container_id" ]] || return 0
    [[ "$owner" == "$SKILLHUB_LOCAL_PROJECT_OWNER" ]] ||
        fail "The name $prepare_container is in use by another container."
    # An orphaned helper cannot publish files after the next attempt starts.
    if ! docker_on_context container rm -f "$container_id" >/dev/null 2>&1; then
        remaining=$(docker_on_context container ls -aq --filter "id=$container_id")
        [[ -z "$remaining" ]] || fail "Could not remove the interrupted credential helper."
    fi
}

check_project_resources
remove_interrupted_preparer

if [[ ! -e "$env_file" && ! -L "$env_file" ]]; then
    (
        temporary_env=$(mktemp "$repo/.env.skillhub.XXXXXXXX")
        trap 'rm -f "$temporary_env"' EXIT
        cat "$repo/.env.example" > "$temporary_env"
        ln "$temporary_env" "$env_file"
    )
fi
check_default_env

private_directory "$key_dir"
private_directory "$bundle_dir"
dc config -q
dc build
check_default_env
# The Backend image has Compose's project label. The helper is outside the service stack.
docker_on_context run --rm --name "$prepare_container" --pull never --network none \
    --label "com.docker.compose.project=" \
    --label "org.openjiuwen.skillhub.compose-local=$SKILLHUB_LOCAL_PROJECT_OWNER" --user "$uid:$(id -g)" \
    --mount "type=bind,src=$key_dir,dst=/keys" \
    --mount "type=bind,src=$bundle_dir,dst=/bundle" \
    --entrypoint python "skillhub-marketplace:$project" /opt/skillhub/compose-credentials.py \
    prepare-builtin --key /keys/compose.key --ciphertext /bundle/compose.enc
check_default_env
check_project_resources
# Label default durable volumes without changing their Compose model, so manual Compose can reuse them.
for volume in mysql-data redis-data minio-data; do
    docker_on_context volume create --driver local \
        --label "com.docker.compose.project=$project" --label "com.docker.compose.volume=$volume" \
        --label "org.openjiuwen.skillhub.compose-local=$SKILLHUB_LOCAL_PROJECT_OWNER" "${project}_$volume" >/dev/null
done
check_project_resources
check_default_env
dc up -d --no-build --wait || {
    code=$?
    printf 'Use compose-local.sh logs to inspect the failure. For incomplete MySQL initialization, follow the Compose recovery guide.\n' >&2
    exit "$code"
}
printf 'SkillHub is ready at http://127.0.0.1:%s\n' "${FRONTEND_PORT:-9002}"
print_credential_paths

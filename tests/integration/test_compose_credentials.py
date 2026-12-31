# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Check the shipped stack and launcher with synthetic secrets only. No Docker daemon needed."""

import json
import os
import shutil
import subprocess
from pathlib import Path

import pytest

DOCKER = shutil.which("docker")
COMPOSE = Path(__file__).resolve().parents[2] / "docker"
SECRETS = (
    "SYSTEM_ADMIN_TOKEN", "MARKET_AGENTOS_OAUTH_CLIENT_SECRET", "AGENTOS_OAUTH_CLIENT_SECRET",
    "DB_PASSWORD", "MARKET_DB_PASSWORD", "STORE_DB_URL", "MARKET_DB_URL",
    "MYSQL_PASSWORD", "MYSQL_ROOT_PASSWORD", "MYSQL_PWD",
    "MARKET_S3_ACCESS_KEY", "MARKET_S3_SECRET_KEY", "MINIO_ROOT_USER", "MINIO_ROOT_PASSWORD",
    "MINIO_ACCESS_KEY", "MINIO_SECRET_KEY", "OBS_ACCESS_KEY", "OBS_SECRET_KEY",
    "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "S3_ACCESS_KEY", "S3_SECRET_KEY",
)


@pytest.mark.skipif(
    not DOCKER or subprocess.run([DOCKER, "compose", "version"], capture_output=True, check=False).returncode != 0,
    reason="Docker Compose CLI not installed",
)
@pytest.mark.parametrize("mode", ["default", "local", "AWS", "OBS"])
def test_backend_only_exposes_explicit_external_credentials(tmp_path, mode):
    directory = tmp_path / "docker"
    directory.mkdir()
    args = [DOCKER, "compose", "--env-file", ".env"]
    files = ["docker-compose.yml"]
    if mode == "local":
        files.append("docker-compose.local.yml")
    for name in files:
        shutil.copyfile(COMPOSE / name, directory / name)
        args.extend(["-f", f"docker/{name}"])
    restored = set()
    if mode in ("AWS", "OBS"):
        template = (COMPOSE / "docker-compose.override.yml.example").read_text(encoding="utf-8")
        lines = [line.replace("#       # ", "      ", 1) for line in template.splitlines()
                 if line.startswith(f"#       # {mode}_") and "!reset null" in line]
        restored = {key for key in SECRETS if key.startswith(f"{mode}_")}
        overlay = (
            "services:\n  credentials:\n    environment:\n      MARKET_CREDENTIALS_MODE: dynamic\n"
            "  backend:\n    environment:\n      STORAGE_TYPE: OBS\n      MARKET_CREDENTIALS_MODE: dynamic\n"
            '      MARKET_S3_ACCESS_KEY_FILE: ""\n      MARKET_S3_SECRET_KEY_FILE: ""\n'
        )
        (directory / "external.yml").write_text(overlay + "\n".join(lines), encoding="utf-8")
        args.extend(["-f", "docker/external.yml"])
    env = (
        "SKILLHUB_CREDENTIALS_KEY_FILE=/test/key\nSKILLHUB_CREDENTIALS_FILE=/test/bundle\n"
        "SKILLHUB_LOCAL_PROJECT_OWNER=test\n"
    ) + "".join(f"{key}=synthetic-{index}-value\n" for index, key in enumerate(SECRETS))
    for name in (".env", ".env.example"):
        (tmp_path / name).write_text(env, encoding="utf-8")
    result = subprocess.check_output(
        [*args, "config", "--format", "json"], cwd=tmp_path, encoding="utf-8",
        env={k: os.environ[k] for k in ("HOME", "PATH", "SYSTEMROOT") if k in os.environ},
    )
    model = json.loads(result)
    backend = model["services"]["backend"]
    for index, key in enumerate(SECRETS):
        value = f"synthetic-{index}-value"
        if key in restored:
            assert backend["environment"][key] == value
        else:
            assert value not in result
    mounts = {mount["target"]: mount for mount in backend["volumes"]}
    for key in ("SYSTEM_ADMIN_TOKEN", "MARKET_AGENTOS_OAUTH_CLIENT_SECRET", "DB_PASSWORD",
                "MARKET_S3_ACCESS_KEY", "MARKET_S3_SECRET_KEY"):
        path = backend["environment"][f"{key}_FILE"]
        if restored and key.startswith("MARKET_S3_"):
            assert not path
            continue
        mount = mounts[path.rsplit("/", 1)[0]]
        assert mount["read_only"]
        assert model["volumes"][mount["source"]]["driver_opts"]["type"] == "tmpfs"


@pytest.mark.skipif(
    os.name != "posix" or os.getuid() == 0 or not shutil.which("bash", path="/usr/bin:/bin"),
    reason="Launcher requires Bash and a non-root Unix user",
)
@pytest.mark.parametrize(("volume", "project_label", "error"), [
    ("backend-secrets", "demo", None),
    ("backend-secrets", "other", "Unexpected credential volume"),
    ("unknown", "demo", "Unexpected data volume"),
])
def test_local_launcher_checks_credential_volumes(tmp_path, volume, project_label, error):
    launcher = tmp_path / "docker" / "compose-local.sh"
    launcher.parent.mkdir()
    shutil.copy(COMPOSE / launcher.name, launcher)
    (tmp_path / ".env").touch()
    (tmp_path / ".config/skillhub/compose/engine/demo").mkdir(parents=True)
    (tmp_path / ".local/share/skillhub/keys/compose/engine/demo").mkdir(parents=True)

    # Supply only Docker's inventory and verify the actual launcher reaches Compose.
    docker = tmp_path / "bin" / "docker"
    docker.parent.mkdir()
    docker.write_text("""#!/bin/sh
if [ "$1" = --context ]; then shift 2; fi
case "$1 $2" in
    "context show") echo local ;;
    "context inspect") echo unix:///test.sock ;;
    "info --format") echo 'engine linux []' ;;
    "container ls"|"network ls") ;;
    "volume ls") cat volumes ;;
    "compose -p") echo "$*" ;;
    *) exit 2 ;;
esac
""", encoding="utf-8")
    docker.chmod(0o700)
    data = "".join(
        f"demo_{v}|demo|{v}|engine/demo/{os.getuid()}\n" for v in ("mysql-data", "redis-data", "minio-data")
    )
    (tmp_path / "volumes").write_text(data + f"demo_{volume}|{project_label}|{volume}|\n", encoding="utf-8")
    result = subprocess.run(
        [str(launcher), "ps"], cwd=tmp_path, capture_output=True, encoding="utf-8", check=False,
        env={"HOME": str(tmp_path), "PATH": f"{docker.parent}:/usr/bin:/bin", "COMPOSE_PROJECT_NAME": "demo"},
    )
    if error:
        assert result.returncode == 1
        assert f"{error} demo_{volume}" in result.stderr
    else:
        assert result.returncode == 0, result.stderr
        assert result.stdout.strip().endswith(" ps")

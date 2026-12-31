# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Encrypt Compose credentials and publish them into service-scoped tmpfs mounts."""

import argparse
import getpass
import json
import logging
import os
import secrets
import stat
import sys
import tempfile
import threading
import time
import warnings
from pathlib import Path
from urllib.error import URLError
from urllib.request import urlopen

from botocore.exceptions import BotoCoreError, ClientError
from cryptography.exceptions import InvalidTag

from common.security.security_utils import SecurityUtils


logger = logging.getLogger(__name__)

MYSQL_ROOT = Path("/run/skillhub/mysql-root")
MYSQL_APP = Path("/run/skillhub/mysql-app")
S3 = Path("/run/skillhub/s3")
BACKEND = Path("/run/skillhub/backend")
COMPOSE_ENV = Path("/run/skillhub/compose.env")
READY = Path("/dev/shm/skillhub-credentials-ready")
BACKEND_SECRET_KEYS = (
    "SYSTEM_ADMIN_TOKEN",
    "MARKET_GITCODE_OAUTH_CLIENT_SECRET",
    "GITCODE_OAUTH_CLIENT_SECRET",
    "MARKET_GITHUB_OAUTH_CLIENT_SECRET",
    "GITHUB_OAUTH_CLIENT_SECRET",
    "MARKET_AGENTOS_OAUTH_CLIENT_SECRET",
    "AGENTOS_OAUTH_CLIENT_SECRET",
    "SKILLHUB_ENTERPRISE_SECRET",
    "MARKET_REDIS_PASSWORD",
    "REDIS_PASSWORD",
    "SERVER_AES_MASTER_KEY",
    "HUAWEICLOUD_PASSWORD",
    "MARKET_RETRIEVAL_EMBEDDING_API_KEY",
    "MARKET_RETRIEVAL_MODEL_API_KEY",
    "MARKET_RETRIEVAL_SKILL_TAG_LLM_API_KEY",
    "MARKET_SKILL_MODEL_DEFAULT_API_KEY",
    "SKILL_MODEL_DEFAULT_API_KEY",
    "MARKET_SKILL_REVIEW_MODEL_API_KEY",
    "SKILL_REVIEW_MODEL_API_KEY",
    "MARKET_REC_EMBEDDING_API_KEY",
    "MARKET_MILVUS_PASSWORD",
    "MILVUS_PASSWORD",
    "SCANNER_AGENTOS_AUTH_TOKEN",
    "SKILL_RUNNER_CONTROL_API_TOKEN",
    "MARKET_SKILL_RUNNER_CONTROL_API_TOKEN",
)
S3_FIELDS = ("MINIO_ROOT_USER", "MINIO_ROOT_PASSWORD")
MYSQL_FIELDS = ("MYSQL_ROOT_PASSWORD", "MYSQL_PASSWORD")
MYSQL_URL_FIELDS = ("STORE_DB_URL", "MARKET_DB_URL")
MYSQL_MODES = ("builtin", "external-password", "external-url")


class CredentialError(ValueError):
    pass


def mysql_url(values):
    return (values.get("STORE_DB_URL") or values.get("MARKET_DB_URL") or "").strip()


def validate(values, mysql_mode="builtin", s3_mode="static"):
    if mysql_mode == "builtin":
        required, optional = set(MYSQL_FIELDS), set()
    elif mysql_mode == "external-password":
        # An existing external bundle may still contain a root placeholder.
        required, optional = {"MYSQL_PASSWORD"}, {"MYSQL_ROOT_PASSWORD"}
    elif mysql_mode == "external-url":
        required, optional = set(), {*MYSQL_URL_FIELDS, "MYSQL_PASSWORD"}
    else:
        raise CredentialError("invalid MySQL credential mode")

    if s3_mode == "static":
        required.update(S3_FIELDS)
    elif s3_mode == "dynamic":
        optional.update(S3_FIELDS)
    else:
        raise CredentialError("MARKET_CREDENTIALS_MODE must be static or dynamic")

    if not isinstance(values, dict) or not required <= values.keys() <= required | optional:
        raise CredentialError("credential bundle fields do not match the configured modes")
    if (S3_FIELDS[0] in values) != (S3_FIELDS[1] in values):
        raise CredentialError("provide both static S3 fields or omit both in dynamic mode")
    for field, value in values.items():
        if not isinstance(value, str) or not value or any(ch in value for ch in "\x00\r\n"):
            raise CredentialError(f"{field} must be a nonempty single line")
    if mysql_mode == "builtin":
        for field in ("MYSQL_ROOT_PASSWORD", "MYSQL_PASSWORD"):
            if any(ch in values[field] for ch in "'\"\\"):
                raise CredentialError(f"{field} contains a quote or backslash unsupported by MySQL bootstrap")
    if mysql_mode == "external-url" and not mysql_url(values):
        raise CredentialError("external-url mode requires a STORE_DB_URL or MARKET_DB_URL")


def read_private(path):
    with path.open("rb") as source:
        info = os.fstat(source.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
            raise CredentialError(f"{path} must be a private file owned by UID {os.getuid()}")
        return source.read()


def security_with_key(key):
    if len(key) != 32:
        raise CredentialError("the encryption key must contain exactly 32 bytes")
    security = SecurityUtils(use_kms=False)
    security.master_key = key
    return security


def encrypt(key_path, ciphertext_path, mysql_mode="builtin", s3_mode="static"):
    warnings.simplefilter("error", getpass.GetPassWarning)
    optional = set(S3_FIELDS) if s3_mode == "dynamic" else set()
    if mysql_mode == "builtin":
        fields = (*MYSQL_FIELDS, *S3_FIELDS)
    elif mysql_mode == "external-password":
        fields = ("MYSQL_PASSWORD", *S3_FIELDS)
    else:
        fields = (*S3_FIELDS, *MYSQL_URL_FIELDS, "MYSQL_PASSWORD")
        optional.update((*MYSQL_URL_FIELDS, "MYSQL_PASSWORD"))
    values = {}
    for name in fields:
        if name in optional:
            value = getpass.getpass(f"{name} (Enter to skip): ")
            if value:
                values[name] = value
        else:
            values[name] = getpass.getpass(f"{name}: ")
    validate(values, mysql_mode, s3_mode)
    if not key_path.exists():
        with key_path.open("xb") as key_file:
            key_file.write(SecurityUtils.generate_random_key(32))
    security = security_with_key(read_private(key_path))
    ciphertext = security.encrypt_secret(json.dumps(values))
    with ciphertext_path.open("x", encoding="utf-8") as output:
        output.write(ciphertext)
    logger.info("Encrypted credential bundle written.")


def load_bundle(key_path, ciphertext_path, mysql_mode, s3_mode):
    security = security_with_key(read_private(key_path))
    ciphertext = read_private(ciphertext_path).decode("ascii")
    try:
        plaintext = security.decrypt_secret(ciphertext)
    except InvalidTag:
        raise CredentialError("credential bundle authentication failed") from None
    if not plaintext or plaintext == ciphertext:
        raise CredentialError("expected an encrypted credential bundle")
    values = json.loads(plaintext)
    validate(values, mysql_mode, s3_mode)
    security.clear_sensitive_state()
    return values


def write_new_private_file(path, contents):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as output:
        temporary_path = Path(output.name)
        try:
            output.write(contents)
            output.flush()
            os.fsync(output.fileno())
            # Publish a complete file without replacing an existing key or bundle.
            os.link(temporary_path, path)
            directory = os.open(path.parent, os.O_RDONLY)
            try:
                os.fsync(directory)
            finally:
                os.close(directory)
        finally:
            temporary_path.unlink(missing_ok=True)


def prepare_builtin(key_path, ciphertext_path):
    if os.path.lexists(ciphertext_path):
        try:
            load_bundle(key_path, ciphertext_path, "builtin", "static")
        except FileNotFoundError:
            raise CredentialError("restore the matching key for the existing credential bundle") from None
        logger.info("Using the existing encrypted Compose credentials.")
        return

    if not os.path.lexists(key_path):
        write_new_private_file(key_path, SecurityUtils.generate_random_key(32))

    values = {
        "MYSQL_ROOT_PASSWORD": secrets.token_urlsafe(24),
        "MYSQL_PASSWORD": secrets.token_urlsafe(24),
        "MINIO_ROOT_USER": "skillhub-" + secrets.token_hex(8),
        "MINIO_ROOT_PASSWORD": secrets.token_urlsafe(24),
    }
    validate(values)
    security = security_with_key(read_private(key_path))
    try:
        ciphertext = security.encrypt_secret(json.dumps(values))
        if json.loads(security.decrypt_secret(ciphertext)) != values:
            raise CredentialError("could not verify the new credential bundle")
        # The ciphertext is the final step. A retry before this point can reuse the key.
        write_new_private_file(ciphertext_path, ciphertext.encode("ascii"))
    finally:
        security.clear_sensitive_state()
    logger.info("Prepared encrypted Compose credentials.")


def parse_compose_env(path):
    values = {}
    if not path.is_file():
        return values
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in {"'", '"'}:
            value = value[1:-1]
        values[key] = value
    return values


def publish_backend_secrets():
    env_values = parse_compose_env(COMPOSE_ENV)
    BACKEND.mkdir(parents=True, exist_ok=True)
    for key in BACKEND_SECRET_KEYS:
        write_runtime_file(BACKEND / key, env_values.get(key, ""))


def write_runtime_file(path, value):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as output:
        temporary_path = Path(output.name)
        try:
            output.write(value.encode("utf-8"))
            output.flush()
            os.fchmod(output.fileno(), 0o440)
            temporary_path.replace(path)
        finally:
            temporary_path.unlink(missing_ok=True)


def publish(key_path, ciphertext_path, mysql_mode="builtin", s3_mode="static"):
    READY.unlink(missing_ok=True)
    if os.getuid() == 0:
        raise CredentialError("the credential publisher requires a non-root UID")
    mount_types = {}
    for line in Path("/proc/self/mountinfo").read_text().splitlines():
        fields, filesystem = line.split(" - ", 1)
        mount_types[fields.split()[4]] = filesystem.split()[0]
    if any(mount_types.get(str(directory)) != "tmpfs" for directory in (MYSQL_ROOT, MYSQL_APP, S3, BACKEND)):
        raise CredentialError("credential volumes must use tmpfs")

    values = load_bundle(key_path, ciphertext_path, mysql_mode, s3_mode)

    root_password = values["MYSQL_ROOT_PASSWORD"] if mysql_mode == "builtin" else None
    url = mysql_url(values) if mysql_mode == "external-url" else None
    # A URL-only deployment can omit credentials for the separate database consumers.
    app_password = values.get("MYSQL_PASSWORD", "")
    access_key = values.get("MINIO_ROOT_USER")
    secret_key = values.get("MINIO_ROOT_PASSWORD")
    # An external pair can be usable even when it is unsuitable for built-in MinIO.
    minio_config = None
    valid_minio_lengths = len(access_key or "") >= 3 and len(secret_key or "") >= 8
    if valid_minio_lengths and (access_key, secret_key) != ("minioadmin", "minioadmin"):
        minio_config = json.dumps({
            "version": "v2",
            "rootUser": access_key,
            "rootPassword": secret_key,
            "console-address": ":9001",
            "pools": [{"args": ["/data"]}],
        })
    for path, value in (
        (MYSQL_ROOT / "password", root_password),
        (MYSQL_APP / "password", app_password),
        (MYSQL_APP / "url", url),
        (S3 / "access-key", access_key),
        (S3 / "secret-key", secret_key),
        (S3 / "minio.json", minio_config),
    ):
        if value is None:
            path.unlink(missing_ok=True)
        else:
            write_runtime_file(path, value)
    publish_backend_secrets()
    READY.touch()


def init_minio():
    import boto3
    from botocore.config import Config

    access_key = SecurityUtils.get_decrypt_secret("MARKET_S3_ACCESS_KEY")
    secret_key = SecurityUtils.get_decrypt_secret("MARKET_S3_SECRET_KEY")
    if not access_key or not secret_key:
        raise CredentialError("MinIO credentials are required")

    endpoint = "http://minio:9000"
    for _ in range(45):
        try:
            with urlopen(f"{endpoint}/minio/health/ready", timeout=2):
                break
        except (URLError, TimeoutError):
            time.sleep(2)
    else:
        raise CredentialError("MinIO did not become ready")

    client = boto3.client(
        "s3",
        endpoint_url=endpoint,
        region_name="us-east-1",
        aws_access_key_id=access_key,
        aws_secret_access_key=secret_key,
        config=Config(s3={"addressing_style": "path"}, connect_timeout=5, read_timeout=5),
    )
    bucket = os.environ["MARKET_BUCKET_NAME"]
    try:
        client.head_bucket(Bucket=bucket)
    except ClientError as error:
        if error.response["ResponseMetadata"]["HTTPStatusCode"] != 404:
            raise
        try:
            client.create_bucket(Bucket=bucket)
        except client.exceptions.BucketAlreadyOwnedByYou:
            pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["encrypt", "prepare-builtin", "publish", "init-minio"])
    parser.add_argument("--key", type=Path, default=Path("/run/secrets/skillhub_key"))
    parser.add_argument("--ciphertext", type=Path, default=Path("/run/secrets/skillhub_ciphertext"))
    parser.add_argument("--mysql-mode", choices=MYSQL_MODES, default=os.getenv("SKILLHUB_MYSQL_MODE", "builtin"))
    args = parser.parse_args()
    os.umask(0o077)
    s3_mode = os.getenv("MARKET_CREDENTIALS_MODE", "").strip().lower() or "static"
    try:
        if args.command == "encrypt":
            encrypt(args.key, args.ciphertext, args.mysql_mode, s3_mode)
        elif args.command == "prepare-builtin":
            if args.mysql_mode != "builtin" or s3_mode != "static":
                raise CredentialError("automatic preparation requires built-in MySQL and MinIO")
            prepare_builtin(args.key, args.ciphertext)
        elif args.command == "publish":
            publish(args.key, args.ciphertext, args.mysql_mode, s3_mode)
            # Keep the tmpfs mounts alive after publishing.
            threading.Event().wait()
        else:
            init_minio()
    except CredentialError as error:
        parser.exit(1, f"{args.command}: {error}\n")
    except (OSError, ValueError, EOFError, getpass.GetPassWarning, BotoCoreError, ClientError):
        parser.exit(1, f"{args.command}: credential or storage operation failed\n")


if __name__ == "__main__":
    logger.addHandler(logging.StreamHandler(sys.stdout))
    logger.setLevel(logging.INFO)
    main()

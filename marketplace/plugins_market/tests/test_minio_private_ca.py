# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Exercise the actual botocore TLS handshake without a live MinIO deployment."""

import ipaddress
import ssl
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from urllib.parse import parse_qs, urlsplit

import pytest
from botocore.exceptions import SSLError
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from plugins_market.core.config import settings
from plugins_market.core.s3_storage_client import S3StorageClient, S3StorageConfig


class _Storage(BaseHTTPRequestHandler):
    def do_HEAD(self):
        self.send_response(200)
        self.end_headers()


def _server_context(tmp_path):
    now = datetime.now(timezone.utc)
    ca_key, server_key = (ec.generate_private_key(ec.SECP256R1()) for _ in range(2))
    issuer = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "Local test CA")])
    server = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "localhost")])
    template = (x509.CertificateBuilder().issuer_name(issuer)
                .not_valid_before(now - timedelta(minutes=1)).not_valid_after(now + timedelta(hours=1)))
    root = (template.subject_name(issuer).public_key(ca_key.public_key()).serial_number(1)
            .add_extension(x509.BasicConstraints(ca=True, path_length=None), critical=True)
            .sign(ca_key, hashes.SHA256()))
    san = x509.SubjectAlternativeName([x509.IPAddress(ipaddress.ip_address("127.0.0.1"))])
    leaf = (template.subject_name(server).public_key(server_key.public_key()).serial_number(2)
            .add_extension(san, critical=False).sign(ca_key, hashes.SHA256()))
    pem = serialization.Encoding.PEM
    (tmp_path / "ca.crt").write_bytes(root.public_bytes(pem))
    (tmp_path / "server.crt").write_bytes(leaf.public_bytes(pem))
    (tmp_path / "server.key").write_bytes(server_key.private_bytes(
        pem, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(tmp_path / "server.crt", tmp_path / "server.key")
    return context


def test_minio_private_ca_and_presigned_url(tmp_path, monkeypatch):
    monkeypatch.setenv("NO_PROXY", "127.0.0.1")
    monkeypatch.setenv("AWS_MAX_ATTEMPTS", "1")
    monkeypatch.setenv("MARKET_CREDENTIALS_MODE", "static")
    monkeypatch.setenv("MARKET_S3_USE_SSL", "true")
    monkeypatch.setenv("MARKET_S3_SSL_VERIFY", "true")
    monkeypatch.setenv("MARKET_BUCKET_NAME", "test-bucket")
    monkeypatch.setattr("plugins_market.core.s3_storage_client.SecurityUtils.get_decrypt_secret",
                        lambda *args, **kwargs: "test-only")
    monkeypatch.setattr(S3StorageClient, "_ensure_bucket_exists", lambda self: None)
    with ThreadingHTTPServer(("127.0.0.1", 0), _Storage) as http:
        http.socket = _server_context(tmp_path).wrap_socket(http.socket, server_side=True)
        origin = f"https://127.0.0.1:{http.server_port}"
        monkeypatch.setenv("MARKET_S3_ENDPOINT", origin)
        thread = Thread(target=http.serve_forever, daemon=True)
        thread.start()
        try:
            monkeypatch.setattr(settings, "s3_ca_bundle", "")
            with pytest.raises(SSLError):
                S3StorageClient(S3StorageConfig()).s3_client.head_bucket(Bucket="test-bucket")
            monkeypatch.setattr(settings, "s3_ca_bundle", str(tmp_path / "ca.crt"))
            client = S3StorageClient(S3StorageConfig())
            client.s3_client.head_bucket(Bucket="test-bucket")
            signed = urlsplit(client.presigned_get_url("skills/test.zip"))
            assert f"{signed.scheme}://{signed.netloc}" == origin
            assert signed.path == "/test-bucket/skills/test.zip"
            assert "X-Amz-Signature" in parse_qs(signed.query)
        finally:
            http.shutdown()
            thread.join(timeout=3)

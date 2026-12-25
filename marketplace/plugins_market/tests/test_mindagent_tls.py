# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""AgentOS token/userinfo 和 MinIO 直连使用真实的本地 TLS 服务。"""

import asyncio
import ssl
import subprocess
import sys
import threading
from contextlib import closing
from datetime import UTC, datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from ipaddress import ip_address
from pathlib import Path

import certifi
import httpx
import pytest
from botocore.exceptions import SSLError
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

from plugins_market.core.config import settings
from plugins_market.core.mindagent_transport import agentos_http_options
from plugins_market.core.oauth_user_profile import fetch_oauth_user_profile
from plugins_market.core.s3_storage_client import S3StorageClient, S3StorageConfig
from plugins_market.routers import oauth_provider as oauth


def _issue(name, *, signer=None, sans=None, expired=False):
    key = ec.generate_private_key(ec.SECP256R1())
    subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, name)])
    now = datetime.now(UTC)
    builder = (
        x509.CertificateBuilder()
        .serial_number(x509.random_serial_number())
        .subject_name(subject)
        .issuer_name(signer[0].subject if signer else subject)
        .public_key(key.public_key())
        .not_valid_before(now - timedelta(days=2))
        .not_valid_after(now + timedelta(days=-1 if expired else 1))
        .add_extension(x509.BasicConstraints(ca=sans is None, path_length=None), critical=True)
        .add_extension(x509.SubjectKeyIdentifier.from_public_key(key.public_key()), critical=False)
    )
    if signer:
        builder = builder.add_extension(
            x509.AuthorityKeyIdentifier.from_issuer_public_key(signer[1].public_key()), critical=False,
        )
    if sans:
        builder = builder.add_extension(x509.SubjectAlternativeName(sans), critical=False)
    return builder.sign(signer[1] if signer else key, hashes.SHA256()), key


class _Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def _respond(self, body=b""):
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_HEAD(self):
        self._respond()

    def do_POST(self):
        assert self.path == "/token"
        self.rfile.read(int(self.headers["Content-Length"]))
        self._respond(b'{"access_token":"test"}')

    def do_GET(self):
        self._respond(b'{"id":"local-user"}' if self.path == "/userinfo" else b"data")


@pytest.fixture
def tls_service(request, tmp_path, monkeypatch):
    case = request.param
    root = _issue("root")
    intermediate = _issue("region", signer=root)
    sans = [x509.IPAddress(ip_address("127.0.0.1")), x509.DNSName("localhost")]
    if case == "wrong_san":
        sans = [x509.IPAddress(ip_address("192.0.2.3"))]
    elif case == "cn_only":
        sans = []
    leaf, key = _issue("localhost", signer=intermediate, sans=sans, expired=case == "expired")
    pem = serialization.Encoding.PEM
    ca = tmp_path / "ca.pem"
    ca.write_bytes((_issue("other") if case == "wrong_ca" else root)[0].public_bytes(pem))
    identity = tmp_path / "identity.pem"
    identity.write_bytes(
        leaf.public_bytes(pem)
        + (b"" if case == "missing_chain" else intermediate[0].public_bytes(pem))
        + key.private_bytes(pem, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    )
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(identity)
    with ThreadingHTTPServer(("127.0.0.1", 0), _Handler) as server:
        server.socket = context.wrap_socket(server.socket, server_side=True)
        host = "localhost" if case in ("dns", "cn_only") else "127.0.0.1"
        url = f"https://{host}:{server.server_port}"
        monkeypatch.setattr(settings, "mindagent_frontend_ip", ip_address("192.0.2.2"))
        monkeypatch.setenv("MARKET_MINDAGENT_FRONTEND_IP", "192.0.2.2")
        monkeypatch.setattr(settings, "ssl_cert_file", str(ca))
        monkeypatch.setattr(settings, "agentos_oauth_token_url", url + "/token")
        monkeypatch.setattr(settings, "agentos_auth_user_api_url", url + "/userinfo")
        monkeypatch.setattr(settings, "s3_public_https_endpoint", "https://external.example")
        monkeypatch.setenv("MARKET_S3_ENDPOINT", url)
        monkeypatch.setenv("MARKET_S3_ACCESS_KEY", "test")
        monkeypatch.setenv("MARKET_S3_SECRET_KEY", "test")
        monkeypatch.setenv("NO_PROXY", "127.0.0.1,localhost")
        monkeypatch.setenv("AWS_MAX_ATTEMPTS", "1")
        thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.05})
        thread.start()
        try:
            yield case
        finally:
            server.shutdown()
            thread.join()


async def _authorize():
    return await oauth._complete_provider_authorization(
        oauth.OAuthProvider.agentos, {"code": "test"}, {"agentos_redirect_uri": "https://hub.example"}, None,
    )


@pytest.mark.parametrize("tls_service", ["ip", "dns"], indirect=True)
def test_private_ca_and_public_roots(tls_service):
    public_roots = ssl.create_default_context(cafile=certifi.where()).get_ca_certs(binary_form=True)
    trusted = agentos_http_options()["verify"].get_ca_certs(binary_form=True)
    assert set(public_roots) < set(trusted)
    assert asyncio.run(_authorize())["user"]["id"] == "local-user"
    storage = S3StorageClient(S3StorageConfig())
    assert storage.read_bytes("test") == b"data"
    storage.close()


@pytest.mark.parametrize("tls_service", ["ip"], indirect=True)
def test_market_background_clients_share_ca(tls_service, monkeypatch):
    from recommender.offline.package_sync.storage import create_s3_client as recommender_client
    from recommender.shared.config import load_config

    with closing(recommender_client(load_config().storage)) as client:
        assert client.head_bucket(Bucket="assets")["ResponseMetadata"]["HTTPStatusCode"] == 200
    # 两个 SDK 均以 shared.storage 为包名，按各自运行目录隔离导入。
    market = Path(__file__).resolve().parents[2]
    monkeypatch.setenv("SSL_CERT_FILE", settings.ssl_cert_file)
    monkeypatch.setenv("PYTHONPATH", str(market))
    monkeypatch.setenv("PYTHONUTF8", "1")
    probe = (
        "from shared.storage import create_s3_client\n"
        "from contextlib import closing\n"
        "with closing(create_s3_client()) as s3:\n"
        "    assert s3.head_bucket(Bucket='assets')['ResponseMetadata']['HTTPStatusCode'] == 200\n"
    )
    for sdk in ("dispatch", "retrieval"):
        subprocess.run([sys.executable, "-c", probe], cwd=market / sdk, check=True, timeout=30)


@pytest.mark.parametrize("tls_service", ["wrong_ca", "wrong_san", "expired", "missing_chain", "cn_only"], indirect=True)
def test_invalid_tls_is_not_retried_over_http(tls_service):
    with pytest.raises(httpx.ConnectError, match="CERTIFICATE_VERIFY_FAILED"):
        asyncio.run(_authorize())
    assert asyncio.run(fetch_oauth_user_profile("agentos", "test")) is None
    with pytest.raises(SSLError):
        S3StorageClient(S3StorageConfig())

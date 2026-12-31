# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Shared loopback check for rule downgrade and facet network scope."""

from __future__ import annotations

import ipaddress
from urllib.parse import urlsplit

_HTTP_SCHEMES = frozenset({"http", "https"})


def is_loopback_endpoint(
    endpoint: str,
    *,
    schemes: frozenset[str] | None = None,
) -> bool:
    """True when the parsed host is localhost, loopback, or unspecified.

    ``urlsplit`` supplies the host, so a ``127.`` prefix or userinfo cannot
    impersonate loopback. Only schemes in ``schemes`` qualify. The default is
    ``http`` and ``https``. Facet classification also passes ``ws`` and ``wss``.
    """
    allowed = _HTTP_SCHEMES if schemes is None else schemes
    try:
        parsed = urlsplit(endpoint)
    except ValueError:
        return False
    hostname = (parsed.hostname or "").lower()
    if parsed.scheme not in allowed or not hostname:
        return False
    if hostname == "localhost":
        return True
    try:
        address = ipaddress.ip_address(hostname)
    except ValueError:
        return False
    return bool(address.is_loopback or address.is_unspecified)

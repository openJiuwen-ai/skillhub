from __future__ import annotations

import re

from skill_review.domain.system_facets import SkillNetworkScope
from skill_review.engines.common.loopback import is_loopback_endpoint

_WEB_SCHEMES = frozenset({"http", "https", "ws", "wss"})


def classify_endpoint(endpoint: str) -> SkillNetworkScope:
    if is_loopback_endpoint(endpoint, schemes=_WEB_SCHEMES):
        return "loopback"
    if re.match(r"^(https?|wss?)://(10\.|192\.168\.|172\.(1[6-9]|2\d|3[0-1])\.)", endpoint, re.I):
        return "private_non_loopback"
    if re.match(r"^(https?|wss?)://", endpoint, re.I):
        return "public"
    return "unknown"

# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Pytest hooks: stub optional runtime deps missing in lightweight test env."""

from __future__ import annotations

import logging
import sys
from unittest.mock import MagicMock

import pytest

_logger = logging.getLogger(__name__)


def _ensure_skill_review_stub() -> None:
    """轻量环境缺 skill_review 时才 stub；真实包可导入时必须保留真实包。

    整包 stub（sys.modules["skill_review"] = MagicMock）会拦截真实子模块的深层
    导入：services.plugin 的 import 链（agentos_mapper -> skill_review.domain.
    check_catalog）会在收集期报 ModuleNotFoundError: 'skill_review' is not a
    package，导致 plugins_market/tests 全目录无法收集。
    """
    if "skill_review.model.openai_compatible" in sys.modules:
        return
    try:
        import skill_review.model.openai_compatible  # noqa: F401
        return
    except ImportError:
        # 轻量测试环境未安装 skill_review：回退 stub（原始设计语义）
        pass
    except Exception as exc:  # noqa: BLE001
        # 真实包存在但 import 期破损（依赖缺失/合并冲突破坏）：显式告警，防止
        # 静默回退 stub 造成测试假绿（G.ERR.07：不得无声抑制异常）
        _logger.warning("skill_review import failed (%r); falling back to MagicMock stub", exc)
    stub = MagicMock()
    sys.modules.setdefault("skill_review", stub)
    sys.modules.setdefault("skill_review.model", stub)
    sys.modules.setdefault("skill_review.model.openai_compatible", stub)


_ensure_skill_review_stub()


@pytest.fixture(autouse=True)
def _isolate_session_master_key(tmp_path_factory, monkeypatch):
    """会话层密钥文件隔离到临时目录，避免测试在仓库内生成密钥文件。"""
    from plugins_market.core import session_crypto
    from plugins_market.core.config import settings

    key_path = tmp_path_factory.mktemp("session-key") / "master_key"
    monkeypatch.setattr(settings, "session_master_key_file", str(key_path))
    session_crypto.reset_session_crypto_cache()
    yield
    session_crypto.reset_session_crypto_cache()

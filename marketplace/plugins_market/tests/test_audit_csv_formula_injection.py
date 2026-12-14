"""Regression tests for CSV formula injection protection in audit log export."""

from __future__ import annotations

import asyncio
import csv
import io
import os
from datetime import datetime
from types import SimpleNamespace
from unittest.mock import patch

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/skillhub_test")


def test_export_audit_logs_sanitizes_formula_in_version_and_fields():
    """CSV export must neutralize leading formula characters in resource_version and other fields."""
    from plugins_market.routers.audit import AuditLogFilterDeps, export_audit_logs

    fake_row = SimpleNamespace(
        created_at=datetime(2026, 12, 5, 10, 0, 0),
        operator_name="=SUM(1+1)",
        operator_id="user-1",
        resource_id="asset-1",
        resource_type="plugin",
        resource_version="=CMD|' /C calc'!A0",
        event_type="+custom_event",
        action="-custom_action",
        result="@custom_result",
        ip_address="127.0.0.1",
        extra={"skill_name": "demo-skill"},
        user_agent="pytest",
        detail="ok",
        duration_ms=12,
        event_id="=evt-1",
        request_id="req-1",
    )

    class _DummySession:
        def close(self):
            pass

    now_ms = int(datetime(2026, 12, 5, 12, 0, 0).timestamp() * 1000)
    filters = AuditLogFilterDeps(
        keyword=None,
        date_from_ms=now_ms - 3600_000,
        date_to_ms=now_ms,
        resource_type=None,
        action=None,
        result=None,
        asset_plugin_type=None,
        source_channel=None,
    )
    auth = SimpleNamespace(
        is_admin=True,
        is_market_moderation_admin=True,
        acting_user_id="admin-1",
        acting_user_name="admin",
        ip_address="127.0.0.1",
        user_agent="pytest",
    )

    async def _run():
        with (
            patch("plugins_market.routers.audit.count_audit_logs_for_admin", return_value=1),
            patch("plugins_market.routers.audit.audit_log"),
            patch("plugins_market.routers.audit.SessionLocal", return_value=_DummySession()),
            patch(
                "plugins_market.routers.audit.iter_audit_logs_for_export",
                return_value=iter([fake_row]),
            ),
            patch("plugins_market.routers.audit.fetch_asset_meta_map", return_value={}),
        ):
            resp = await export_audit_logs(filters=filters, db=_DummySession(), auth=auth)
            chunks = []
            async for chunk in resp.body_iterator:
                chunks.append(chunk.decode("utf-8") if isinstance(chunk, bytes) else chunk)
            return "".join(chunks)

    content = asyncio.run(_run()).lstrip("\ufeff")
    rows = list(csv.reader(io.StringIO(content)))
    assert len(rows) == 2
    data_row = rows[1]

    # Columns: 1=operator_name, 6=resource_version, 7=event_type, 8=action, 9=result, 14=event_id
    assert data_row[1].startswith("'")
    assert data_row[6].startswith("'=")
    assert data_row[7].startswith("'+")
    assert data_row[8].startswith("'-")
    assert data_row[9].startswith("'@")
    assert data_row[14].startswith("'=")

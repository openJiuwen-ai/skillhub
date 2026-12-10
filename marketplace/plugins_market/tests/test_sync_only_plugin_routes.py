# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Purely synchronous plugin routes must not be scheduled on the event loop."""

from __future__ import annotations

import ast
import inspect
from pathlib import Path

import plugins_market.routers.plugin as plugin_routes


# Issue #260: these handlers only do sync SQLAlchemy / Redis / S3 work.
SYNC_ONLY_ROUTES = (
    "list_plugins",
    "list_plugin_tags",
    "get_category_totals",
    "list_my_skill_moderation_audits",
    "get_artifact_download",
    "list_version_files",
    "get_plugin_version_detail",
    "moderate_skill",
    "delete_plugin_version",
    "list_my_git_sources",
    "delete_git_source_route",
)

# These handlers actually await and must stay coroutine functions.
KEEP_ASYNC_ROUTES = (
    "publish_plugin",
    "skill_import",
    "asset_import",
    "create_git_source_and_sync_route",
    "sync_git_source_route",
    "_import_uploaded_bundle",
)


def _source() -> ast.Module:
    path = Path(plugin_routes.__file__)
    return ast.parse(path.read_text(), filename=str(path))


def _func_node(tree: ast.Module, name: str) -> ast.AST:
    for node in tree.body:
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)) and node.name == name:
            return node
    raise AssertionError(f"route {name} not found")


def test_sync_only_routes_are_plain_functions():
    for name in SYNC_ONLY_ROUTES:
        fn = getattr(plugin_routes, name)
        assert not inspect.iscoroutinefunction(fn), name


def test_sync_only_routes_have_no_await():
    tree = _source()
    for name in SYNC_ONLY_ROUTES:
        node = _func_node(tree, name)
        awaits = [n for n in ast.walk(node) if isinstance(n, (ast.Await, ast.AsyncWith, ast.AsyncFor))]
        assert awaits == [], name


def test_routes_that_await_stay_coroutine_functions():
    tree = _source()
    for name in KEEP_ASYNC_ROUTES:
        fn = getattr(plugin_routes, name)
        assert inspect.iscoroutinefunction(fn), name
        node = _func_node(tree, name)
        assert any(isinstance(n, ast.Await) for n in ast.walk(node)), name

# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""tree/llm_runtime 输出上限与截断重试回归测试。

背景（测试环境 2026-12-18 故障现场）：skill-tag 分类换用 ModelArts 标准端点后
调用全部 200 OK，但 ``get_max_output_tokens`` 的 ``min(max_out, 4096)`` 钳制把
输出钉死在 4096 token——539 个技能的批量映射 JSON（约 1.5-2 万 token）必然
``finish_reason=length`` 截断，JSON 整体丢弃、分类零产出，且待分类队列逐轮
累积（539→659）。同时截断分支静默按正常返回处理，没有任何减批重试。
"""

from __future__ import annotations

from types import SimpleNamespace
from typing import Any

import retrieval  # noqa: F401 -- 注册 sys.path 使 bare import 可用
from indexing.tree.llm_runtime import TreeLLMRuntime


def _builder(
    *,
    model: str = "doubao-seed-2-0-code",
    ctx_cfg: int = 0,
    out_cfg: int = 0,
    batch_size_cache: Any = None,
    max_output_tokens_cache: Any = None,
) -> SimpleNamespace:
    """桩 builder：只带 llm_runtime 依赖的字段，计数器与锁用轻量替身。"""

    class _Lock:
        @staticmethod
        def __enter__() -> None:
            return None

        @staticmethod
        def __exit__(*args: Any) -> None:
            return None

    build = SimpleNamespace(
        num_retries=2,
        timeout=1.0,
        context_window=ctx_cfg,
        max_output_tokens=out_cfg,
    )
    manager_config = SimpleNamespace(build=build)
    return SimpleNamespace(
        model=model,
        manager_config=manager_config,
        batch_size_cache=batch_size_cache,
        max_output_tokens_cache=max_output_tokens_cache,
        consecutive_failures=0,
        llm_calls=0,
        retry_calls=0,
        cache_observability=False,
        prompt_fingerprints=set(),
        progress=None,
        progress_task=None,
        counter_lock=_Lock(),
        llm_semaphore=None,
        thread_local=SimpleNamespace(truncated=False),
        DEFAULT_CONTEXT_WINDOW=128000,
        DEFAULT_MAX_OUTPUT_TOKENS=32768,
        MAX_CONSECUTIVE_FAILURES=5,
        prompt_fingerprint_version=1,
        client=None,
        llm_seed=None,
    )


def test_max_output_tokens_not_clamped_to_4096() -> None:
    """模型分档返回的输出上限不得被钳制到 4096（本次故障根因）。"""
    builder = _builder(model="doubao-seed-2-0-code")
    runtime = TreeLLMRuntime(builder)
    # doubao 走 128k 档：输出上限 32768 —— 而不是 min(32768, 4096)=4096。
    assert runtime.get_max_output_tokens() == 32768


def test_max_output_tokens_explicit_override_wins() -> None:
    """配置显式 override 优先，不受兜底钳制影响。"""
    builder = _builder(out_cfg=8192)
    runtime = TreeLLMRuntime(builder)
    assert runtime.get_max_output_tokens() == 8192


def test_max_output_tokens_unknown_model_fallback_capped() -> None:
    """未知模型走默认档，兜底钳制仍生效（防越权申请超大输出窗口）。"""
    builder = _builder(model="some-unknown-model")
    runtime = TreeLLMRuntime(builder)
    assert runtime.get_max_output_tokens() == 32768
    builder2 = _builder(model="some-unknown-model")
    builder2.manager_config.build.max_output_tokens = 999999
    runtime2 = TreeLLMRuntime(builder2)
    assert runtime2.get_max_output_tokens() == 999999  # 显式配置自负其责


class _FakeCompletions:
    """chat.completions 桩：第一次返回 finish_reason=length，第二次正常。"""

    def __init__(self) -> None:
        self.calls = 0
        self.max_tokens_seen: list[int] = []

    def create(self, **kwargs: Any) -> Any:
        self.calls += 1
        self.max_tokens_seen.append(int(kwargs.get("max_tokens") or 0))
        if self.calls == 1:
            return SimpleNamespace(
                choices=[SimpleNamespace(
                    finish_reason="length",
                    message=SimpleNamespace(content='{"a": 1'),
                )]
            )
        return SimpleNamespace(
            choices=[SimpleNamespace(
                finish_reason="stop",
                message=SimpleNamespace(content='{"skill-1": {"category": "office-productivity"}}'),
            )]
        )


def test_truncation_retries_with_reduced_batch() -> None:
    """输出截断时减半批量重试，而不是静默把截断响应当正常结果返回。"""
    builder = _builder(batch_size_cache=800)
    fake = _FakeCompletions()
    builder.client = SimpleNamespace(chat=SimpleNamespace(completions=fake))

    class _Semaphore:
        @staticmethod
        def __enter__() -> None:
            return None

        @staticmethod
        def __exit__(*args: Any) -> None:
            return None

    builder.llm_semaphore = _Semaphore()
    runtime = TreeLLMRuntime(builder)
    result = runtime.call_llm("prompt")

    # 重试发生：两次调用；批量 800 → 400；返回的是第二次的完整 JSON。
    assert fake.calls == 2
    assert int(builder.batch_size_cache) == 400
    assert "skill-1" in result


def test_truncation_keeps_warning_when_batch_at_floor() -> None:
    """批量已到下限（50）时不重试，保持原有告警+原样返回行为。"""
    builder = _builder(batch_size_cache=50)
    fake = _FakeCompletions()
    builder.client = SimpleNamespace(chat=SimpleNamespace(completions=fake))

    class _Semaphore:
        @staticmethod
        def __enter__() -> None:
            return None

        @staticmethod
        def __exit__(*args: Any) -> None:
            return None

    builder.llm_semaphore = _Semaphore()
    runtime = TreeLLMRuntime(builder)
    result = runtime.call_llm("prompt")

    # 无重试：一次调用；截断原文原样返回，由上层解析按空映射失败告警。
    assert fake.calls == 1
    assert result == '{"a": 1'

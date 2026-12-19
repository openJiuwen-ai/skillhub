# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""tree/llm_runtime 输出上限与截断收缩回归测试。

背景（测试环境 2026-12-18 故障现场）：skill-tag 分类换用 ModelArts 标准端点后
调用全部 200 OK，但 ``get_max_output_tokens`` 的 ``min(max_out, 4096)`` 钳制把
输出钉死在 4096 token——539 个技能的批量映射 JSON（约 1.5-2 万 token）必然
``finish_reason=length`` 截断，JSON 整体丢弃、分类零产出，且待分类队列逐轮
累积（539→659）。同时截断分支静默按正常返回处理，没有任何减批收缩。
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
        truncation_shrunk_batch_size=0,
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


def test_max_output_tokens_gpt5_64k_tier_not_cut() -> None:
    """gpt-5 的 64k 输出分档不得被兜底钳制削到 32k。"""
    builder = _builder(model="gpt-5-mini")
    runtime = TreeLLMRuntime(builder)
    assert runtime.get_max_output_tokens() == 65536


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
    """chat.completions 桩：总是返回 finish_reason=length 的截断响应。"""

    def __init__(self) -> None:
        self.calls = 0

    def create(self, **kwargs: Any) -> Any:
        self.calls += 1
        return SimpleNamespace(
            choices=[SimpleNamespace(
                finish_reason="length",
                message=SimpleNamespace(content='{"a": 1'),
            )]
        )


def test_truncation_shrinks_batch_for_next_round_without_resend() -> None:
    """输出截断时不重发同 prompt（必然再截断），只收缩批量留给下一轮。

    prompt 由调用方在入口按当前批量构造，call_llm 内原样重发是逐字节相同
    的请求（temperature=0）——检视意见指出的无效重试。正确语义：截断时在
    counter_lock 内把 batch_size_cache 减半并按原行为返回截断文本，由上层
    下一轮以新批量重新分区重建 prompt。
    """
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

    # 不重发：只有一次真实调用；批量 800 → 400 留给下一轮；截断原文原样返回。
    assert fake.calls == 1
    assert int(builder.batch_size_cache) == 400
    assert result == '{"a": 1'


def test_truncation_keeps_warning_when_batch_at_floor() -> None:
    """批量已到下限（50）时不再收缩，保持原有告警+原样返回行为。"""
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


def test_batched_classify_reruns_truncated_leftovers_with_smaller_batch() -> None:
    """截断批次（空结果）由调用方按收缩后的批量重新切分重跑。"""
    from indexing.tree.grouping import TreeGroupingEngine

    skills = [{"id": f"s{i:03d}"} for i in range(12)]
    rounds: list[list[int]] = []

    class _Builder:
        deterministic_prompts = True

        def __init__(self) -> None:
            self._sizes = [8, 4, 4]
            self.executor = None
            import threading

            self.thread_local = threading.local()

        def auto_batch_size(self) -> int:
            # 模拟 llm_runtime 截断后的收缩：第 2 次起返回减半批量。
            return self._sizes[0] if len(self._sizes) == 1 else self._sizes.pop(0)

    def _fake_single(batch, groups, verbose=False, is_retry=False):
        rounds.append([len(batch)])
        if len(rounds) <= 2:
            builder_thread.truncated = True  # 模拟 llm_runtime 的截断标记
            return {}
        return {str(s.get("id")): "g1" for s in batch}

    builder = _Builder()
    grouping = TreeGroupingEngine(builder)
    grouping.classify_skills_single = _fake_single  # type: ignore[method-assign]
    builder_thread = builder.thread_local

    result = grouping.classify_skills(skills, {})

    # 第 1 轮 8+4 两批全空（截断）；收缩后第 2 轮 4+4+4 三批成功。
    assert rounds == [[8], [4], [4], [4], [4]]
    assert len(result) == 12


def test_single_batch_truncation_falls_back_to_batched_rerun() -> None:
    """539 现场路径：n <= batch_size 一整包直发截断全空，按新批量重切成功。

    539 <= auto_batch_size(1000) 走 classify_skills_single 一整包；截断后
    整包空返回、批量已收缩（1000→500），classify_skills 检测到后按新批量
    改走 batched_classify_skills 重切——这是主修复之外的兜底路径，锁死
    该行为防止回归到「单包截断直接丢失」。
    """
    import threading

    from indexing.tree.grouping import TreeGroupingEngine

    skills = [{"id": f"s{i:03d}"} for i in range(12)]
    calls: list[list[int]] = []

    class _Builder:
        deterministic_prompts = True

        def __init__(self) -> None:
            self._sizes = [12, 6]  # 入口批量 12（12<=12 走单包）；截断收缩后 6
            self.executor = None
            self.thread_local = threading.local()
            self.truncation_shrunk_batch_size = 0

        def auto_batch_size(self) -> int:
            return self._sizes[0] if len(self._sizes) == 1 else self._sizes.pop(0)

    def _fake_single(batch, groups, verbose=False, is_retry=False):
        calls.append([len(batch)])
        if len(calls) == 1:
            _builder.thread_local.truncated = True
            return {}  # 一整包 12 条截断全空
        return {str(s.get("id")): "g1" for s in batch}

    _builder = _Builder()
    grouping = TreeGroupingEngine(_builder)
    grouping.classify_skills_single = _fake_single  # type: ignore[method-assign]

    result = grouping.classify_skills(skills, {})

    # 单包 12 条截断全空 → 收缩后按批量 6 重切（6+6）成功。
    assert calls == [[12], [6], [6]]
    assert len(result) == 12

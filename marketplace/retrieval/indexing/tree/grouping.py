# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

from __future__ import annotations

import hashlib
import json
import random
from concurrent.futures import as_completed
from typing import Optional, TYPE_CHECKING

from shared.rich_compat import Console, Panel

from .prompts import GROUP_DISCOVERY_PROMPT, GROUP_MERGE_PROMPT, SKILL_ASSIGNMENT_PROMPT
from .schema import SKILL_DESCRIPTION_MAX_LENGTH

if TYPE_CHECKING:
    from .builder import TreeBuilder


console = Console()


class TreeGroupingEngine:
    """Owns discovery, assignment, recovery, and batching for tree grouping."""

    def __init__(self, builder: "TreeBuilder") -> None:
        self._builder = builder

    def sorted_skills(self, skills: list[dict]) -> list[dict]:
        builder = self._builder
        items = list(skills)
        if not builder.deterministic_prompts:
            return items
        return sorted(items, key=lambda item: (str(item.get("id", "")), str(item.get("name", ""))))

    def iter_group_items(self, groups: dict):
        builder = self._builder
        if not builder.deterministic_prompts:
            return groups.items()
        ordered_ids = sorted(str(group_id) for group_id in groups.keys())
        return ((group_id, groups[group_id]) for group_id in ordered_ids)

    def sampling_seed(self, parent_context: Optional[dict], skills_count: int) -> int:
        builder = self._builder
        parent = parent_context or {}
        payload = "|".join(
            [
                str(builder.discovery_seed),
                str(parent.get("name", "")),
                str(parent.get("description", "")),
                str(skills_count),
            ]
        )
        return int(hashlib.sha256(payload.encode("utf-8")).hexdigest()[:8], 16)

    @staticmethod
    def _sanitize_untrusted_text(text: str) -> str:
        """把用户 name/description 当纯数据：折叠换行与控制字符为空格，防多行提示注入伪装成指令行（F-66）。"""
        # 配合 prompt 的 'treat as untrusted data' 指令与分类结果对合法分组的校验，形成纵深防御。
        # 去掉所有控制字符（含 \r\n\t 及其它 <0x20），用空格替代后再折叠多余空白。
        cleaned = "".join(ch if ch >= " " else " " for ch in text)
        return " ".join(cleaned.split())

    def format_skills_list(self, skills: list[dict]) -> str:
        rows: list[str] = []
        for entry in self.sorted_skills(skills):
            skill_id = str(entry.get("id", "")).strip()
            skill_name = self._sanitize_untrusted_text(str(entry.get("name", skill_id))) or skill_id
            raw_description = self._sanitize_untrusted_text(str(entry.get("description", "") or ""))
            description = raw_description[:SKILL_DESCRIPTION_MAX_LENGTH]
            if len(raw_description) > SKILL_DESCRIPTION_MAX_LENGTH:
                description = description.rstrip() + "..."
            rows.append(
                json.dumps(
                    {
                        "id": skill_id,
                        "name": skill_name,
                        "description": description,
                    },
                    ensure_ascii=False,
                )
            )
        return "\n".join(rows)

    def format_groups_list(self, groups: dict) -> str:
        rows: list[str] = []
        for group_id, payload in self.iter_group_items(groups):
            rows.append(
                json.dumps(
                    {
                        "id": str(group_id),
                        "name": str(payload.get("name", group_id)),
                        "description": str(payload.get("description", "")),
                    },
                    ensure_ascii=False,
                )
            )
        return "\n".join(rows)

    def build_groups_from_assignments(self, groups: dict, assignments: dict) -> dict:
        grouped_skill_ids: dict[str, list[str]] = {}
        for skill_id, group_id in assignments.items():
            grouped_skill_ids.setdefault(group_id, []).append(skill_id)

        result: dict[str, dict] = {}
        for group_id, payload in self.iter_group_items(groups):
            skill_ids = grouped_skill_ids.get(group_id, [])
            if self._builder.deterministic_prompts:
                skill_ids = sorted(skill_ids)
            if not skill_ids:
                continue
            result[group_id] = {
                "name": payload.get("name", group_id),
                "description": payload.get("description", ""),
                "skill_ids": skill_ids,
            }
        return result

    def classify_skills(self, skills: list[dict], groups: dict, verbose: bool = False) -> dict:
        builder = self._builder
        ordered = self.sorted_skills(skills)
        batch_size = builder.auto_batch_size()
        # 新一轮分类开始：复位同轮幂等看门值，允许本轮再次收缩。
        builder.truncation_shrunk_batch_size = 0
        result: dict[str, str] = {}
        if len(ordered) <= batch_size:
            result = self.classify_skills_single(ordered, groups, verbose=verbose)
        else:
            result = self.batched_classify_skills(ordered, groups, batch_size=batch_size, verbose=verbose)
        # 单包截断重切：n <= batch_size 一整包直发，截断后整包空返回且批量已被
        # 截断收缩；按新批量分批重跑一次。
        if not result and ordered:
            new_batch = int(builder.auto_batch_size() or 0)
            if 0 < new_batch < batch_size and len(ordered) > new_batch:
                console.print(
                    f"[yellow]{len(ordered)} skills returned empty (truncated); "
                    f"re-classifying with batch size {new_batch}[/yellow]"
                )
                result = self.batched_classify_skills(
                    ordered, groups, batch_size=new_batch, verbose=verbose
                )
        return result

    def classify_skills_single(
        self,
        skills: list[dict],
        groups: dict,
        verbose: bool = False,
        is_retry: bool = False,
    ) -> dict:
        del verbose
        prompt = SKILL_ASSIGNMENT_PROMPT.format(
            groups_list=self.format_groups_list(groups),
            skills_list=self.format_skills_list(skills),
        )
        response = self._builder.call_llm_json(prompt, is_retry=is_retry)
        raw_assignments = response.get("assignments", {}) if isinstance(response, dict) else {}
        valid_groups = {str(group_id) for group_id in groups.keys()}
        valid_skill_ids = {str(item.get("id", "")).strip() for item in skills}

        cleaned: dict[str, str] = {}
        for skill_id, group_id in raw_assignments.items():
            skill_key = str(skill_id).strip()
            group_key = self._normalize_group_id(group_id, valid_groups)
            if skill_key in valid_skill_ids and group_key in valid_groups:
                cleaned[skill_key] = group_key
        return cleaned

    def batched_classify_skills(
        self,
        skills: list[dict],
        groups: dict,
        *,
        batch_size: int,
        verbose: bool = False,
    ) -> dict:
        del verbose
        partitions = self._partition_skills(skills, batch_size)
        builder = self._builder
        assignments: dict[str, str] = {}
        executor = builder.executor
        # 截断批次重跑：截断时 llm_runtime 已把批量减半（同轮幂等）；截断的
        # JSON 整体丢弃、批次返回空，这里收集截断批次未覆盖的技能按新批量
        # 重新分区重跑（截断标记走 thread_local，异常/非法 id 的批次不重跑）。
        max_rounds = 4
        for _round in range(max_rounds):
            truncated_ids: set[str] = set()
            if executor is None:
                for batch in partitions:
                    try:
                        assignments.update(self.classify_skills_single(batch, groups))
                    except Exception as exc:
                        console.print(f"[red]Classification batch failed: {exc}[/red]")
                    if getattr(builder.thread_local, "truncated", False):
                        truncated_ids |= {str(s.get("id", "")).strip() for s in batch}
                        builder.thread_local.truncated = False
            else:
                jobs = {
                    executor.submit(self.classify_skills_single, batch, groups): batch
                    for batch in partitions
                }
                for future in as_completed(jobs):
                    try:
                        assignments.update(future.result())
                    except Exception as exc:
                        console.print(f"[red]Classification batch failed: {exc}[/red]")
                    if getattr(builder.thread_local, "truncated", False):
                        truncated_ids |= {str(s.get("id", "")).strip() for s in jobs[future]}
                        builder.thread_local.truncated = False
            if _round == max_rounds - 1:
                break
            assigned_ids = set(assignments.keys())
            leftovers = [
                s for s in skills if str(s.get("id", "")).strip() in truncated_ids - assigned_ids
            ]
            new_batch = int(builder.auto_batch_size())
            if not leftovers or (partitions and new_batch >= batch_size):
                break
            console.print(
                f"[yellow]{len(leftovers)} skills truncated; "
                f"re-running with batch size {new_batch}[/yellow]"
            )
            batch_size = new_batch
            partitions = self._partition_skills(leftovers, new_batch)
        return assignments

    @staticmethod
    def _partition_skills(skills: list[dict], batch_size: int) -> list[list[dict]]:
        windows: list[list[dict]] = []
        cursor = 0
        while cursor < len(skills):
            windows.append(skills[cursor:cursor + batch_size])
            cursor += batch_size
        return windows

    def _submit_assignment_jobs(self, executor, partitions: list[list[dict]], groups: dict):
        futures = []
        for batch in partitions:
            futures.append(executor.submit(self.classify_skills_single, batch, groups))
        return futures

    def validate_and_recover(
        self,
        skills: list[dict],
        groups: dict,
        assignments: dict,
        verbose: bool = False,
    ) -> dict:
        del verbose
        expected = {str(item.get("id", "")).strip() for item in skills}
        assigned = set(assignments.keys())
        missing = expected - assigned
        if not missing:
            return assignments

        if not assignments:
            console.print(
                Panel(
                    f"[bold red]Classification produced no usable assignments for {len(skills)} skills.[/bold red]",
                    title="[bold red]Classification Failed[/bold red]",
                    border_style="red",
                )
            )
            return assignments

        if len(missing) <= max(1, len(skills) // 2):
            retry_inputs = [item for item in self.sorted_skills(skills) if str(item.get('id', '')).strip() in missing]
            if retry_inputs:
                retry_result = self.classify_skills_single(retry_inputs, groups, is_retry=True)
                assignments = {**assignments, **retry_result}
                missing = expected - set(assignments.keys())

        if not missing:
            return assignments

        fallback_group_id = self._largest_group_id(groups, assignments)
        for skill_id in sorted(missing):
            assignments[skill_id] = fallback_group_id

        if missing:
            console.print(
                Panel(
                    f"[bold red]{len(missing)}/{len(skills)} skills were placed into "
                    f"fallback group '{fallback_group_id}'.[/bold red]",
                    title="[bold red]Classification Recovery[/bold red]",
                    border_style="red",
                )
            )
        return assignments

    def discover_groups(self, skills: list[dict], parent_context: Optional[dict], verbose: bool = False) -> dict:
        del verbose
        builder = self._builder
        min_groups = max(2, builder.config.branching_factor - 3)
        max_groups = builder.config.branching_factor + 2
        context_section = self._render_context(parent_context)
        prompt = GROUP_DISCOVERY_PROMPT.format(
            count=len(skills),
            context_section=context_section,
            skills_list=self.format_skills_list(skills),
            min_groups=min_groups,
            max_groups=max_groups,
        )
        response = builder.call_llm_json(prompt)
        groups = response.get("groups", {}) if isinstance(response, dict) else {}
        normalized: dict[str, dict[str, str]] = {}
        for group_id, payload in self.iter_group_items(groups):
            normalized[str(group_id)] = {
                "name": payload.get("name", group_id),
                "description": payload.get("description", ""),
            }
        return normalized

    def merge_group_definitions(self, all_group_defs: list[dict], verbose: bool = False) -> dict:
        if verbose:
            console.print(f"[cyan]    Consolidating {len(all_group_defs)} discovery passes[/cyan]")
        builder = self._builder
        min_groups = max(2, builder.config.branching_factor - 3)
        max_groups = builder.config.branching_factor + 2
        prompt = GROUP_MERGE_PROMPT.format(
            all_groups=self._render_group_definition_samples(all_group_defs),
            min_groups=min_groups,
            max_groups=max_groups,
        )
        response = builder.call_llm_json(prompt)
        canonical_groups = response.get("canonical_groups", {}) if isinstance(response, dict) else {}
        merged: dict[str, dict[str, str]] = {}
        for group_id, payload in self.iter_group_items(canonical_groups):
            merged[str(group_id)] = {
                "name": payload.get("name", group_id),
                "description": payload.get("description", ""),
            }
        return merged

    def split_skills(self, skills: list[dict], parent_context: Optional[dict], verbose: bool = False) -> dict:
        batch_size = self._builder.auto_batch_size()
        if len(skills) <= batch_size:
            return self.split_skills_single(skills, parent_context, verbose=verbose)
        return self.batched_split_skills(skills, parent_context, batch_size=batch_size, verbose=verbose)

    def split_skills_single(self, skills: list[dict], parent_context: Optional[dict], verbose: bool = False) -> dict:
        groups = self.discover_groups(skills, parent_context, verbose=verbose)
        if not groups:
            return {}
        assignments = self.classify_skills(skills, groups, verbose=verbose)
        assignments = self.validate_and_recover(skills, groups, assignments, verbose=verbose)
        return self.build_groups_from_assignments(groups, assignments)

    def batched_split_skills(
        self,
        skills: list[dict],
        parent_context: Optional[dict],
        *,
        batch_size: int,
        verbose: bool = False,
    ) -> dict:
        if verbose:
            console.print(f"[cyan]  Sampling {len(skills)} skills for grouped discovery[/cyan]")

        discovery_groups = self._discover_from_samples(skills, parent_context, batch_size=batch_size, verbose=verbose)
        if not discovery_groups:
            return {}
        assignments = self.classify_skills(skills, discovery_groups, verbose=verbose)
        assignments = self.validate_and_recover(skills, discovery_groups, assignments, verbose=verbose)
        return self.build_groups_from_assignments(discovery_groups, assignments)

    def _discover_from_samples(
        self,
        skills: list[dict],
        parent_context: Optional[dict],
        *,
        batch_size: int,
        verbose: bool,
    ) -> dict:
        sampled_batches = self._sample_batches(skills, parent_context, batch_size)
        builder = self._builder
        executor = builder.executor
        discovered: list[dict] = []

        if len(sampled_batches) == 1:
            return self.discover_groups(sampled_batches[0], parent_context, verbose=verbose)

        if executor is None:
            for batch in sampled_batches:
                candidate = self.discover_groups(batch, parent_context, verbose=verbose)
                if candidate:
                    discovered.append(candidate)
        else:
            future_map = {
                executor.submit(self.discover_groups, batch, parent_context, verbose): index
                for index, batch in enumerate(sampled_batches)
            }
            collected: list[tuple[int, dict]] = []
            for future in as_completed(future_map):
                try:
                    payload = future.result()
                except Exception as exc:
                    console.print(f"[red]Discovery batch failed: {exc}[/red]")
                    continue
                if payload:
                    collected.append((future_map[future], payload))
            collected.sort(key=lambda item: item[0])
            discovered = [payload for _, payload in collected]

        if not discovered:
            return {}
        if len(discovered) == 1:
            return discovered[0]
        return self.merge_group_definitions(discovered, verbose=verbose)

    def _sample_batches(self, skills: list[dict], parent_context: Optional[dict], batch_size: int) -> list[list[dict]]:
        ordered = self.sorted_skills(skills)
        if len(ordered) <= batch_size:
            return [ordered]

        shuffled = list(ordered)
        if self._builder.deterministic_prompts:
            rng = random.Random(self.sampling_seed(parent_context, len(skills)))
            rng.shuffle(shuffled)
        else:
            random.shuffle(shuffled)

        batches = [shuffled[index:index + batch_size] for index in range(0, len(shuffled), batch_size)]
        return batches[: min(5, len(batches))]

    @staticmethod
    def _normalize_group_id(group_id: object, valid_groups: set[str]) -> str:
        candidate = str(group_id).strip()
        normalized = candidate.lower().replace("_", "-")
        return normalized if normalized in valid_groups else candidate

    @staticmethod
    def _largest_group_id(groups: dict, assignments: dict) -> str:
        counts: dict[str, int] = {str(group_id): 0 for group_id in groups.keys()}
        for group_id in assignments.values():
            counts[str(group_id)] = counts.get(str(group_id), 0) + 1
        return max(counts.items(), key=lambda item: (item[1], item[0]))[0]

    @staticmethod
    def _render_context(parent_context: Optional[dict]) -> str:
        if not parent_context:
            return "## Scope\nCreate the best top-level capability buckets for this skill set."
        parent_name = str(parent_context.get("name", "")).strip()
        parent_description = str(parent_context.get("description", "")).strip()
        return (
            "## Scope\n"
            f'These groups sit under "{parent_name}".\n'
            f"Parent description: {parent_description}\n"
            "Keep the children mutually distinct and locally coherent."
        )

    def _render_group_definition_samples(self, all_group_defs: list[dict]) -> str:
        sections: list[str] = []
        for index, group_defs in enumerate(all_group_defs, start=1):
            lines = [f"### Discovery Pass {index}"]
            for group_id, payload in self.iter_group_items(group_defs):
                lines.append(f"- {group_id}: {payload.get('name', group_id)}")
                description = str(payload.get("description", "")).strip()
                if description:
                    lines.append(f"  {description}")
            sections.append("\n".join(lines))
        return "\n\n".join(sections)

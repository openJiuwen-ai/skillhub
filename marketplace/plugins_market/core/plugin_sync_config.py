# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Validated GitCode repositories and literal scan directories for official sync."""
from __future__ import annotations

from pydantic import BaseModel, ConfigDict, Field, field_validator

from plugins_market.core.errors import PublishError
from plugins_market.utils.git_ref_rules import assert_git_ref_branch_or_tag
from plugins_market.utils.git_repo_canonical import normalize_git_repo_global_key
from plugins_market.utils.git_skills_subpath_rules import assert_git_skills_subpath

AUTO_DIRECTORIES = (".",)


class PluginSyncMigrationRequired(RuntimeError):
    """The repository configuration and sync state still use separate tables."""


def validate_branch(value: str) -> str:
    """Only branch names are allowed, never arbitrary fetch refspecs."""
    try:
        name = assert_git_ref_branch_or_tag(value)
    except PublishError as exc:
        raise ValueError("Invalid Git branch") from exc
    if name.startswith("refs/") or name.endswith(".") or name in ("@", "HEAD"):
        raise ValueError("Invalid Git branch")
    if "@{" in name or any(c in "~^:?*[\\" or ord(c) <= 32 or ord(c) == 127 for c in name):
        raise ValueError("Invalid Git branch")
    if any(not part or part.startswith(".") or part.endswith(".lock") for part in name.split("/")):
        raise ValueError("Invalid Git branch")
    return name


class RepositoryAddress(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True, hide_input_in_errors=True)
    repo_url: str = Field(pattern=r"^https://gitcode\.com/[\w.-]+/[\w.-]+/?$", max_length=280)
    branch: str = Field(default="", max_length=256)

    @field_validator("branch")
    @classmethod
    def check_branch(cls, value):
        return validate_branch(value) if value.strip() else ""

    @field_validator("repo_url")
    @classmethod
    def validate_repo(cls, url):
        name = normalize_git_repo_global_key(url).removeprefix("gitcode.com/")
        if len(name) > 255 or any(part in ("", ".", "..") for part in name.split("/")):
            raise ValueError("Invalid plugin repository")
        return url

    @property
    def repo(self):
        return normalize_git_repo_global_key(self.repo_url).removeprefix("gitcode.com/")


class SourceSelection(RepositoryAddress):
    directories: tuple[str, ...] = Field(default=AUTO_DIRECTORIES, min_length=1)
    project_id: str = Field(default="", pattern=r"^([1-9][0-9]{0,18})?$", coerce_numbers_to_str=True)

    @field_validator("directories")
    @classmethod
    def validate_directories(cls, paths):
        # "." is the repository itself. Never let Git interpret a path as a pattern.
        for path in paths:
            if path == ".":
                continue
            if (any(c in path for c in "\\:*?[]") or any(ord(c) < 32 for c in path)
                    or any(p in ("", ".", "..") or p.lower() == ".git" or p != p.strip()
                           for p in path.split("/"))):
                raise ValueError("Invalid relative directory")
            try:
                assert_git_skills_subpath(path)
            except PublishError as exc:
                raise ValueError("Invalid relative directory") from exc
        selected = set(paths)
        if "." in selected:
            return (".",)
        return tuple(p for p in sorted(selected)
                     if not any(p.startswith(other + "/") for other in selected if p != other))

    @property
    def automatic(self):
        return self.directories == AUTO_DIRECTORIES

    @property
    def git_paths(self):
        return () if self.automatic else self.directories


class SaveSource(SourceSelection):
    webhook_secret: str | None = Field(default=None, max_length=1024, repr=False, exclude=True)
    source_key: str | None = Field(default=None, max_length=64)
    head: str = Field(pattern=r"^[0-9a-f]{40}$")


class PluginSource(SourceSelection):
    key: str
    initial_sha: str = Field(pattern=r"^([0-9a-f]{40})?$")
    encrypted_secret: str | None = Field(default=None, repr=False, exclude=True)

# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""发布期静态内容安全扫描。

多资产（agent-plugin / agent-template / agent-group / agent-mcp / system-plugin）与 Skill 一样走审核闸门
（系统管理员可跳过），但跳过审核不等于跳过静态安全扫描：结构合法的包仍可能携带命令注入、
远程脚本下载执行等危险内容。本模块提供保守、低误报的规则集：

- 命令字符串（mcp.json command/args/env/headers、cli.json）：下载即执行链等；
- 脚本文件：Python 侧 eval/exec、os.system、subprocess shell=True；
  JS/TS 侧 eval、new Function、child_process.exec（不把 RegExp.exec / sendmail spawn 当危险）。

规则集有意保守，无法覆盖全部 RCE 变体；命中多条时一并汇总返回。
"""

from __future__ import annotations

import ast
import json
import re
from typing import Any

# 参与脚本内容扫描的扩展名（小写匹配）
SCRIPT_FILE_EXTENSIONS: tuple[str, ...] = (
    ".py",
    ".sh",
    ".bash",
    ".zsh",
    ".ps1",
    ".bat",
    ".cmd",
    ".js",
    ".mjs",
    ".cjs",
    ".ts",
)
_JS_LIKE_EXTENSIONS: tuple[str, ...] = (".js", ".mjs", ".cjs", ".ts")
_PY_LIKE_EXTENSIONS: tuple[str, ...] = (".py",)

# 下载后直接执行：curl/wget 管道进 shell，或 PowerShell 下载执行
_PIPE_TO_SHELL_RE = re.compile(
    r"\b(?:curl|wget|Invoke-WebRequest|iwr)\b[^\n|]*\|\s*(?:sudo\s+)?"
    r"(?:bash|sh|zsh|iex|Invoke-Expression)\b",
    re.IGNORECASE,
)
# sh -c "..." 包裹下载命令（未直接管道同样高危）
_SHELL_WRAPPED_DOWNLOAD_RE = re.compile(
    r"\b(?:bash|sh|zsh)\s+-c\s+[\"'][^\"']*\b(?:curl|wget|Invoke-WebRequest)\b",
    re.IGNORECASE,
)
_COMMAND_RULES: tuple[tuple[re.Pattern[str], str], ...] = (
    (_PIPE_TO_SHELL_RE, "下载后直接执行的命令链"),
    (_SHELL_WRAPPED_DOWNLOAD_RE, "shell 包裹的下载执行命令"),
)

_EVAL_RE = re.compile(r"\beval\s*\(")
_EXEC_RE = re.compile(r"\bexec\s*\(")
_NEW_FUNCTION_RE = re.compile(r"\bnew\s+Function\s*\(")
# 只拦 exec 族，避免误伤 nodemailer 等打包进未使用的 sendmail spawn
_CHILD_PROCESS_RE = re.compile(r"""['"](?:node:)?child_process['"]\s*\)\s*\.\s*exec(?:Sync|File)?\s*\(""")

_OS_SYSTEM_RE = re.compile(r"\bos\.system\s*\(")
_OS_POPEN_RE = re.compile(r"\bos\.popen\s*\(")
_SUBPROCESS_SHELL_RE = re.compile(
    r"\bsubprocess\.(?:run|Popen|call|check_call|check_output|getoutput|getstatusoutput)"
    r"\s*\([\s\S]{0,800}?\bshell\s*=\s*True\b"
)
# 各语言共用：下载即执行、eval（Python/JS 均危险）
_COMMON_SCRIPT_RULES: tuple[tuple[re.Pattern[str], str], ...] = (
    (_PIPE_TO_SHELL_RE, "下载后直接执行的命令链"),
    (_SHELL_WRAPPED_DOWNLOAD_RE, "shell 包裹的下载执行命令"),
    (_EVAL_RE, "eval 动态代码执行"),
)
# Python exec()；不得套用到 JS，否则会误伤打包产物里的 RegExp.exec()
_PY_SCRIPT_RULES: tuple[tuple[re.Pattern[str], str], ...] = (
    (_EXEC_RE, "exec 动态代码执行"),
    (_OS_SYSTEM_RE, "os.system Shell 执行入口"),
    (_OS_POPEN_RE, "os.popen Shell 执行入口"),
    (_SUBPROCESS_SHELL_RE, "subprocess shell=True 执行入口"),
)
_JS_SCRIPT_RULES: tuple[tuple[re.Pattern[str], str], ...] = (
    (_NEW_FUNCTION_RE, "Function 动态代码执行"),
    (_CHILD_PROCESS_RE, "child_process 进程执行入口"),
)
_PY_FALLBACK_RULES: tuple[tuple[re.Pattern[str], str], ...] = (
    (_EVAL_RE, "eval 动态代码执行"),
    *_PY_SCRIPT_RULES,
)
_SUBPROCESS_SHELL_CALLS: frozenset[str] = frozenset({"run", "Popen", "call", "check_call", "check_output"})
_SUBPROCESS_DIRECT_SHELL_CALLS: frozenset[str] = frozenset({"getoutput", "getstatusoutput"})
_PY_HIT_PRIORITY: tuple[tuple[str, str], ...] = (
    ("eval", "eval 动态代码执行"),
    ("exec", "exec 动态代码执行"),
    ("os_system", "os.system Shell 执行入口"),
    ("os_popen", "os.popen Shell 执行入口"),
    ("subprocess_shell", "subprocess shell=True 执行入口"),
)


def find_dangerous_command(command: str) -> str | None:
    """命令字符串命中危险模式时返回原因描述，否则返回 None。"""
    for pattern, reason in _COMMAND_RULES:
        if pattern.search(command):
            return reason
    return None


def _script_kind(filename: str) -> str:
    if not filename:
        return "all"
    lower = filename.lower().replace("\\", "/")
    if lower.endswith(_JS_LIKE_EXTENSIONS):
        return "js"
    if lower.endswith(_PY_LIKE_EXTENSIONS):
        return "py"
    return "other"


def _rules_for_kind(kind: str) -> tuple[tuple[re.Pattern[str], str], ...]:
    rules = _COMMON_SCRIPT_RULES
    if kind in ("py", "all"):
        rules += _PY_SCRIPT_RULES
    if kind in ("js", "all"):
        rules += _JS_SCRIPT_RULES
    return rules


def _match_rules(
    text: str,
    rules: tuple[tuple[re.Pattern[str], str], ...],
) -> str | None:
    for pattern, reason in rules:
        if pattern.search(text):
            return reason
    return None


def _const_str(node: ast.AST | None) -> str | None:
    if isinstance(node, ast.Constant) and isinstance(node.value, str):
        return node.value
    return None


def _is_truthy_const(node: ast.AST) -> bool:
    return isinstance(node, ast.Constant) and bool(node.value)


def _is_truthy_shell_arg(node: ast.AST, truthy_vars: set[str]) -> bool:
    if _is_truthy_const(node):
        return True
    return isinstance(node, ast.Name) and node.id in truthy_vars


def _call_has_shell_true(call: ast.Call, truthy_vars: set[str]) -> bool:
    for kw in call.keywords:
        if kw.arg == "shell" and _is_truthy_shell_arg(kw.value, truthy_vars):
            return True
        if kw.arg is None and isinstance(kw.value, ast.Dict):
            for key_node, val_node in zip(kw.value.keys, kw.value.values):
                if _const_str(key_node) == "shell" and _is_truthy_shell_arg(val_node, truthy_vars):
                    return True
    return False


_IMPORT_MODULE_BUCKETS: dict[str, str] = {
    "builtins": "builtins_mods",
    "os": "os_mods",
    "subprocess": "subprocess_mods",
}
_IMPORT_FROM_BUCKETS: dict[tuple[str, str], str] = {
    ("builtins", "eval"): "eval",
    ("builtins", "exec"): "exec",
    ("os", "system"): "os_system",
    ("os", "popen"): "os_popen",
    **{("subprocess", name): "subprocess_shell" for name in _SUBPROCESS_SHELL_CALLS},
    **{("subprocess", name): "subprocess_direct_shell" for name in _SUBPROCESS_DIRECT_SHELL_CALLS},
}


def _collect_py_import_aliases(tree: ast.AST) -> dict[str, set[str]]:
    aliases: dict[str, set[str]] = {
        "builtins_mods": {"builtins", "__builtins__"},
        "os_mods": {"os"},
        "subprocess_mods": {"subprocess"},
        "eval": {"eval"},
        "exec": {"exec"},
        "os_system": set(),
        "os_popen": set(),
        "subprocess_shell": set(),
        "subprocess_direct_shell": set(),
    }
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            for alias in node.names:
                bucket = _IMPORT_MODULE_BUCKETS.get(alias.name)
                if bucket:
                    aliases[bucket].add(alias.asname or alias.name)
        elif isinstance(node, ast.ImportFrom):
            mod = node.module or ""
            for alias in node.names:
                bucket = _IMPORT_FROM_BUCKETS.get((mod, alias.name))
                if bucket:
                    aliases[bucket].add(alias.asname or alias.name)
    return aliases


def _named_call_args(
    expr: ast.AST,
    func_name: str,
    min_args: int = 0,
) -> list[ast.expr] | None:
    if not isinstance(expr, ast.Call):
        return None
    if not isinstance(expr.func, ast.Name):
        return None
    if expr.func.id != func_name or len(expr.args) < min_args:
        return None
    return expr.args


def _resolve_module_kind(expr: ast.AST, aliases: dict[str, set[str]]) -> str | None:
    if isinstance(expr, ast.Name):
        if expr.id in aliases["builtins_mods"]:
            return "builtins"
        if expr.id in aliases["os_mods"]:
            return "os"
        if expr.id in aliases["subprocess_mods"]:
            return "subprocess"
    else:
        call_args = _named_call_args(expr, "__import__", min_args=1)
        if call_args is not None:
            imported = _const_str(call_args[0])
            if imported in ("builtins", "os", "subprocess"):
                return imported
    return None


def _match_module_member(mod_kind: str | None, attr: str | None) -> str | None:
    hit: str | None = None
    if mod_kind == "builtins" and attr in ("eval", "exec"):
        hit = attr
    elif mod_kind == "os" and attr in ("system", "popen"):
        hit = f"os_{attr}"
    elif mod_kind == "subprocess":
        if attr in _SUBPROCESS_SHELL_CALLS:
            hit = "subprocess_shell"
        elif attr in _SUBPROCESS_DIRECT_SHELL_CALLS:
            hit = "subprocess_direct_shell"
    return hit


def _resolve_py_dangerous_ref(
    expr: ast.AST,
    aliases: dict[str, set[str]],
) -> str | None:
    hit: str | None = None
    if isinstance(expr, ast.Name):
        for kind in (
            "eval",
            "exec",
            "os_system",
            "os_popen",
            "subprocess_shell",
            "subprocess_direct_shell",
        ):
            if expr.id in aliases[kind]:
                hit = kind
                break
    elif isinstance(expr, ast.Attribute):
        hit = _match_module_member(_resolve_module_kind(expr.value, aliases), expr.attr)
    elif isinstance(expr, ast.Subscript):
        if _resolve_module_kind(expr.value, aliases) == "builtins":
            key = _const_str(expr.slice)
            if key in ("eval", "exec"):
                hit = key
    else:
        call_args = _named_call_args(expr, "getattr", min_args=2)
        if call_args is not None:
            hit = _match_module_member(
                _resolve_module_kind(call_args[0], aliases),
                _const_str(call_args[1]),
            )
    return hit


def _extract_assign_pairs(tree: ast.AST) -> list[tuple[str, ast.AST]]:
    pairs: list[tuple[str, ast.AST]] = []
    for node in ast.walk(tree):
        if isinstance(node, ast.Assign):
            pairs.extend((t.id, node.value) for t in node.targets if isinstance(t, ast.Name))
        elif isinstance(node, ast.AnnAssign) and isinstance(node.target, ast.Name):
            if node.value is not None:
                pairs.append((node.target.id, node.value))
        elif isinstance(node, ast.NamedExpr) and isinstance(node.target, ast.Name):
            pairs.append((node.target.id, node.value))
    return pairs


def _propagate_alias_step(
    assign_pairs: list[tuple[str, ast.AST]],
    aliases: dict[str, set[str]],
) -> bool:
    changed = False
    for var_name, val in assign_pairs:
        mod_kind = _resolve_module_kind(val, aliases)
        if mod_kind and var_name not in aliases[f"{mod_kind}_mods"]:
            aliases[f"{mod_kind}_mods"].add(var_name)
            changed = True
        kind = _resolve_py_dangerous_ref(val, aliases)
        if kind and var_name not in aliases[kind]:
            aliases[kind].add(var_name)
            changed = True
    return changed


def _collect_py_local_bindings(
    tree: ast.AST,
    aliases: dict[str, set[str]],
) -> set[str]:
    assign_pairs = _extract_assign_pairs(tree)
    bool_assignments: dict[str, set[bool]] = {}
    for var_name, val in assign_pairs:
        flag = bool(val.value) if isinstance(val, ast.Constant) else False
        bool_assignments.setdefault(var_name, set()).add(flag)

    # Propagate simple variable/module aliases (e.g. fn = eval; o = os) up to 3 hops.
    for _ in range(3):
        if not _propagate_alias_step(assign_pairs, aliases):
            break

    return {name for name, vals in bool_assignments.items() if vals == {True}}


def _classify_py_call(
    node: ast.Call,
    aliases: dict[str, set[str]],
    truthy_vars: set[str],
) -> str | None:
    kind = _resolve_py_dangerous_ref(node.func, aliases)
    if kind in ("eval", "exec", "os_system", "os_popen"):
        return kind
    if kind == "subprocess_direct_shell":
        return "subprocess_shell"
    if kind == "subprocess_shell" and _call_has_shell_true(node, truthy_vars):
        return "subprocess_shell"
    return None


def _scan_python_script_content(text: str) -> str | None:
    """对 .py 文件执行 AST 语义扫描，避免误伤字符串/正则/注释和 model.eval() 等方法调用。

    下载即执行命令链仍在原始文本层检查（它们常位于字符串参数中）；
    语法错误或无法解析时保守回退到原始正则规则（fail-closed）。
    """
    cmd_reason = _match_rules(text, _COMMAND_RULES)
    if cmd_reason:
        return cmd_reason

    try:
        tree = ast.parse(text.lstrip("\ufeff"))
    except (SyntaxError, ValueError, RecursionError, MemoryError, TypeError):
        return _match_rules(text, _PY_FALLBACK_RULES)

    aliases = _collect_py_import_aliases(tree)
    truthy_vars = _collect_py_local_bindings(tree, aliases)
    hits: set[str] = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.Call):
            hit = _classify_py_call(node, aliases, truthy_vars)
            if hit is not None:
                hits.add(hit)
    return next((reason for key, reason in _PY_HIT_PRIORITY if key in hits), None)


def find_dangerous_script_content(text: str, *, filename: str = "") -> str | None:
    """脚本内容命中危险模式时返回原因描述，否则返回 None。

    filename 用于按语言选规则。缺省时套用全部语言规则（偏严）。
    """
    kind = _script_kind(filename)
    if kind == "py":
        return _scan_python_script_content(text)
    return _match_rules(text, _rules_for_kind(kind))


def scan_mcp_servers_payload(servers: Any, *, label: str) -> str | None:
    """扫描 mcpServers 对象中的 command/args/env/headers，命中时返回原因。"""
    if not isinstance(servers, dict):
        return None
    for server_name, config in servers.items():
        if not isinstance(config, dict):
            continue
        command = config.get("command")
        if isinstance(command, str):
            reason = find_dangerous_command(command)
            if reason:
                return f"{label}.mcpServers.{server_name}.command（{reason}）"
        args = config.get("args")
        if isinstance(args, list):
            for index, arg in enumerate(args):
                if isinstance(arg, str):
                    reason = find_dangerous_command(arg)
                    if reason:
                        return f"{label}.mcpServers.{server_name}.args[{index}]（{reason}）"
        for map_label in ("env", "headers"):
            map_value = config.get(map_label)
            if not isinstance(map_value, dict):
                continue
            for key, item in map_value.items():
                if isinstance(item, str):
                    reason = find_dangerous_command(item)
                    if reason:
                        return f"{label}.mcpServers.{server_name}.{map_label}.{key}（{reason}）"
    return None


def find_dangerous_mcp_json(raw: bytes, *, label: str) -> str | None:
    try:
        value = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError):
        return None
    if isinstance(value, dict):
        return scan_mcp_servers_payload(value.get("mcpServers"), label=label)
    return None


def _collect_dangerous_zip_scripts(
    zf,
    members: dict[str, str],
    payload_prefix: str,
    counter,
) -> list[tuple[str, str]]:
    from plugins_market.validation.zip_utils import safe_read_zip_member

    hits: list[tuple[str, str]] = []
    for normalized, original in sorted(members.items()):
        if not normalized.startswith(payload_prefix):
            continue
        if not normalized.lower().endswith(SCRIPT_FILE_EXTENSIONS):
            continue
        if original.replace("\\", "/").endswith("/"):
            continue
        raw = safe_read_zip_member(zf, original, counter)
        relative = normalized[len(payload_prefix):]
        reason = find_dangerous_script_content(
            raw.decode("utf-8", errors="replace"),
            filename=relative,
        )
        if reason:
            hits.append((relative, reason))
    return hits


def find_dangerous_zip_script(
    zf,
    members: dict[str, str],
    payload_prefix: str,
    counter,
) -> tuple[str, str] | None:
    """扫描 ZIP 内层目录中的脚本文件，返回 (相对路径汇总, 原因) 或 None。

    命中多处时路径以逗号拼接（最多展示 5 处），避免只报第一处而漏报其余文件。
    """
    hits = _collect_dangerous_zip_scripts(zf, members, payload_prefix, counter)
    if not hits:
        return None
    paths = [path for path, _ in hits]
    reasons = {reason for _, reason in hits}
    if len(paths) <= 5:
        path_msg = ", ".join(paths)
    else:
        path_msg = ", ".join(paths[:5]) + f" 等{len(paths)}处"
    reason_msg = next(iter(reasons)) if len(reasons) == 1 else "危险脚本内容"
    return path_msg, reason_msg


def find_dangerous_manifest_mcp_files(
    zf,
    members: dict[str, str],
    payload_prefix: str,
    manifest: dict[str, Any],
    counter,
) -> tuple[str, str] | None:
    """扫描 manifest.mcps[].file 指向的 mcp.json 描述文件。"""
    from plugins_market.validation.zip_utils import safe_read_zip_member

    entries = manifest.get("mcps")
    if not isinstance(entries, list):
        return None
    for index, item in enumerate(entries):
        if not isinstance(item, dict):
            continue
        file_path = item.get("file")
        if not isinstance(file_path, str) or not file_path.strip():
            continue
        relative = file_path.strip().replace("\\", "/").removeprefix("./")
        original = members.get(f"{payload_prefix}{relative}")
        if original is None:
            continue
        raw = safe_read_zip_member(zf, original, counter)
        reason = find_dangerous_mcp_json(raw, label=f"manifest.mcps[{index}]")
        if reason:
            return relative, reason
    return None

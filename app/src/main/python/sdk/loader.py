from __future__ import annotations

import ast
import asyncio
import importlib.util
import json
import re
import sys
import threading
import traceback
from contextlib import suppress
from pathlib import Path
from types import ModuleType
from typing import Any

from . import _state, dispatcher, notifications, overlay
from .context import Context
from .errors import SdkError

CONFIG_KEYS = (
    "ID",
    "NAME",
    "VERSION",
    "AUTHOR",
    "DESCRIPTION",
    "ENABLED",
    "APPS",
    "TRIGGERS",
    "COMMANDS",
    "REQS",
    "ENV",
    "SCHEDULE",
    "EVENTS",
    "ON_LAUNCH",
    "ON_LEAVE",
    "ALLOW_MULTIPLE",
)

ADAPTER_HOOK_READ_ONLY: dict[str, bool] = {
    "extract_context": True,
    "before_send": True,
    "confirm_send": True,
    "before_insert": False,
    "click_send": False,
}

_ID_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
_PKG_RE = re.compile(r"^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$")
_CMD_RE = re.compile(r"^[A-Za-z0-9_-]{1,48}$")
_ENV_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_.-]{0,63}$")
_MAX_FILE_BYTES = 2 * 1024 * 1024
_MAX_TRACE_CHARS = 16000

_lock = threading.RLock()
_errors: dict[str, str] = {}
_toasted_adapter_errors: set[tuple[str, str]] = set()
_adapter_cache: dict[str, tuple[int, int, ModuleType, type[Context] | None]] = {}
_task_cache: dict[str, tuple[int, int, ModuleType]] = {}
_task_paths: dict[str, Path] = {}


def _is_valid_id(value: str) -> bool:
    return bool(_ID_RE.match(value)) and ".." not in value


def _is_valid_prefix(value: str) -> bool:
    return 1 <= len(value) <= 32 and not any(ch.isalnum() or ch.isspace() for ch in value)


def _clean_str_list(raw: Any, predicate: Any = None, limit: int = 50) -> list[str]:
    if not isinstance(raw, (list, tuple)):
        return []
    out: list[str] = []
    for item in raw:
        if not isinstance(item, str):
            continue
        text = item.strip()
        if not text:
            continue
        if predicate is not None and not predicate(text):
            continue
        if text not in out:
            out.append(text)
        if len(out) >= limit:
            break
    return out


def read_meta(file_path: str | Path) -> dict[str, Any]:
    """Read top-level uppercase config globals via ast.literal_eval without executing code."""
    path = Path(file_path)
    if not path.is_file() or path.suffix.lower() != ".py":
        raise ValueError(f"Not a .py file: {path.name}")
    if path.stat().st_size > _MAX_FILE_BYTES:
        raise ValueError(f"File exceeds 2 MB limit: {path.name}")
    source_bytes = path.read_bytes()
    if b"\x00" in source_bytes:
        raise ValueError(f"Binary file rejected: {path.name}")
    source = source_bytes.decode("utf-8-sig")
    tree = ast.parse(source, filename=str(path))

    raw: dict[str, Any] = {}
    for node in tree.body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            key = node.targets[0].id
        elif isinstance(node, ast.AnnAssign) and isinstance(node.target, ast.Name) and node.value is not None:
            key = node.target.id
        else:
            continue
        if key not in CONFIG_KEYS:
            continue
        try:
            raw[key] = ast.literal_eval(node.value)
        except Exception as exc:
            raise ValueError(f"Config global {key} must be a literal ({exc})") from exc

    mod_id = str(raw.get("ID") or path.stem).strip()
    if not _is_valid_id(mod_id):
        raise ValueError(f"Invalid ID: {mod_id!r}")

    return {
        "id": mod_id,
        "name": str(raw.get("NAME") or mod_id).strip()[:80],
        "version": str(raw.get("VERSION") or "1.0.0").strip()[:32],
        "author": str(raw.get("AUTHOR") or "").strip()[:80],
        "description": str(raw.get("DESCRIPTION") or "").strip()[:300],
        "enabled": bool(raw.get("ENABLED", True)),
        "apps": _clean_str_list(raw.get("APPS"), lambda p: len(p) <= 255 and bool(_PKG_RE.match(p)), limit=100),
        "triggers": _clean_str_list(raw.get("TRIGGERS"), _is_valid_prefix, limit=8),
        "commands": _clean_str_list(raw.get("COMMANDS"), lambda c: bool(_CMD_RE.match(c)), limit=50),
        "reqs": _clean_str_list(raw.get("REQS"), limit=50),
        "env": _clean_str_list(raw.get("ENV"), lambda k: bool(_ENV_RE.match(k)), limit=64),
        "schedule": raw.get("SCHEDULE") if isinstance(raw.get("SCHEDULE"), (str, dict)) else None,
        "events": _clean_str_list(raw.get("EVENTS"), limit=32),
        "on_launch": _clean_str_list(
            raw.get("ON_LAUNCH"), lambda p: len(p) <= 255 and bool(_PKG_RE.match(p)), limit=50
        ),
        "on_leave": _clean_str_list(raw.get("ON_LEAVE"), lambda p: len(p) <= 255 and bool(_PKG_RE.match(p)), limit=50),
        "allow_multiple": bool(raw.get("ALLOW_MULTIPLE", False)),
        "file": path.name,
        "path": str(path),
    }


def read_meta_json(file_path: str) -> str:
    try:
        return json.dumps({"ok": True, "data": read_meta(file_path)}, ensure_ascii=False)
    except (OSError, UnicodeDecodeError, SyntaxError, ValueError) as exc:
        return json.dumps({"ok": False, "error": str(exc)}, ensure_ascii=False)


def _exec_file(path: Path, module_name: str) -> ModuleType:
    spec = importlib.util.spec_from_file_location(module_name, str(path))
    if spec is None or spec.loader is None:
        raise ImportError(f"Could not create loader spec for {path}")
    module = importlib.util.module_from_spec(spec)
    # Required in Python 3.13 so @dataclass with `from __future__ import annotations`
    # can resolve `sys.modules[cls.__module__].__dict__` during module execution.
    sys.modules[module_name] = module
    try:
        spec.loader.exec_module(module)
    except BaseException:
        sys.modules.pop(module_name, None)
        raise
    return module


def _iter_py_files(directory: Path) -> list[Path]:
    if not directory.is_dir():
        return []
    return sorted(
        p
        for p in directory.iterdir()
        if p.is_file() and p.suffix.lower() == ".py" and not p.name.startswith(("_", "."))
    )


def _record_error(key: str, trace: str) -> None:
    with _lock:
        _errors[key] = trace[-_MAX_TRACE_CHARS:]


def _toast_adapter_error_once(package_name: str, func_name: str, exc: Exception) -> None:
    key = (package_name, type(exc).__name__)
    if key in _toasted_adapter_errors:
        return
    _toasted_adapter_errors.add(key)
    with suppress(SdkError, RuntimeError, OSError):
        _state.invoke_nowait("toast", f"Adapter error ({func_name}): {type(exc).__name__}")


def _discover_context_class(module: ModuleType) -> type[Context] | None:
    explicit = getattr(module, "CONTEXT_CLASS", None)
    if isinstance(explicit, type) and issubclass(explicit, Context) and explicit is not Context:
        return explicit
    for obj in vars(module).values():
        if (
            isinstance(obj, type)
            and obj is not Context
            and issubclass(obj, Context)
            and obj.__module__ == module.__name__
        ):
            return obj
    return None


def _load_bucket(
    folder: Path,
    kind: str,
    is_builtin: bool,
    global_prefix: str = ".",
) -> list[dict[str, Any]]:
    out: list[dict[str, Any]] = []
    for path in _iter_py_files(folder):
        err_key = f"{kind}:{path.stem}"
        try:
            meta = read_meta(path)
        except Exception:  # noqa: BLE001 — isolate invalid module metadata
            _record_error(err_key, traceback.format_exc())
            continue
        meta["is_builtin"] = is_builtin
        meta["loaded"] = False
        if not meta["enabled"]:
            out.append(meta)
            continue
        try:
            with dispatcher.registration_scope(meta["id"], is_builtin):
                _exec_file(path, f"_lt_{kind}_{meta['id'].replace('-', '_').replace('.', '_')}")
            meta["loaded"] = True
        except Exception:  # noqa: BLE001 — isolate broken module execution
            dispatcher.clear_module(meta["id"])
            _record_error(err_key, traceback.format_exc())
        out.append(meta)
    return out


def _scan_tasks(root: Path) -> list[dict[str, Any]]:
    tasks_out: list[dict[str, Any]] = []
    for path in _iter_py_files(root / "tasks"):
        err_key = f"task:{path.stem}"
        try:
            meta = read_meta(path)
        except Exception:  # noqa: BLE001 — isolate invalid task metadata
            _record_error(err_key, traceback.format_exc())
            continue
        _task_paths[meta["id"]] = path
        tasks_out.append(meta)
    return tasks_out


def _reload_scope_sync(scope: str, global_prefix: str = ".") -> str:
    """Reload only one tab scope: `plugins`, `builtins`, `adapters`, `tasks`, or `all`."""
    norm = str(scope or "all").strip().lower()
    if norm == "all":
        return _reload_all_sync(global_prefix)
    root = Path(_state.get_root_dir())

    with _lock:
        if norm == "adapters":
            _adapter_cache.clear()
            _toasted_adapter_errors.clear()
            for k in [k for k in _errors if k == "adapter" or k.startswith("adapter:")]:
                _errors.pop(k, None)
            adapters_out = [p.stem for p in _iter_py_files(root / "adapters") if _PKG_RE.match(p.stem)]
            return json.dumps(
                {"ok": True, "scope": norm, "adapters": adapters_out, "errors": dict(_errors)}, ensure_ascii=False
            )

        if norm == "tasks":
            _task_cache.clear()
            _task_paths.clear()
            for k in [k for k in _errors if k.startswith("task:")]:
                _errors.pop(k, None)
            return json.dumps(
                {"ok": True, "scope": norm, "tasks": _scan_tasks(root), "errors": dict(_errors)}, ensure_ascii=False
            )

        if norm in ("plugins", "builtins"):
            is_builtin = norm == "builtins"
            folder = root / ("builtins" if is_builtin else "plugins")
            kind = "builtin" if is_builtin else "plugin"
            # Remove only commands/events registered by this bucket.
            stale_ids = dispatcher.module_ids_for_bucket(is_builtin)
            for mid in stale_ids:
                notifications.clear_module_callbacks(mid)
                overlay.clear_module_callbacks(mid)
                dispatcher.clear_module(mid)
            for k in [k for k in _errors if k.startswith(f"{kind}:")]:
                _errors.pop(k, None)
            out_list = _load_bucket(folder, kind, is_builtin, global_prefix)
            index = dispatcher.build_index(global_prefix)
            key_name = "builtins" if is_builtin else "plugins"
            return json.dumps(
                {
                    "ok": True,
                    "scope": norm,
                    key_name: out_list,
                    "triggers": index["triggers"],
                    "events": index["events"],
                    "errors": dict(_errors),
                },
                ensure_ascii=False,
            )

    return _reload_all_sync(global_prefix)


def _reload_all_sync(global_prefix: str = ".") -> str:
    root = Path(_state.get_root_dir())

    with _lock:
        _errors.clear()
        _toasted_adapter_errors.clear()
        _adapter_cache.clear()
        _task_cache.clear()
        _task_paths.clear()
        notifications.clear_callbacks()
        overlay.clear_callbacks()
        dispatcher.clear_all()

        builtins_out = _load_bucket(root / "builtins", "builtin", True, global_prefix)
        plugins_out = _load_bucket(root / "plugins", "plugin", False, global_prefix)
        adapters_out = [p.stem for p in _iter_py_files(root / "adapters") if _PKG_RE.match(p.stem)]
        tasks_out = _scan_tasks(root)

        index = dispatcher.build_index(global_prefix)
        return json.dumps(
            {
                "ok": True,
                "builtins": builtins_out,
                "plugins": plugins_out,
                "adapters": adapters_out,
                "tasks": tasks_out,
                "triggers": index["triggers"],
                "events": index["events"],
                "errors": dict(_errors),
            },
            ensure_ascii=False,
        )


async def reload_scope(scope: str, global_prefix: str = ".") -> str:
    return await asyncio.to_thread(_reload_scope_sync, scope, global_prefix)


async def reload_all(global_prefix: str = ".") -> str:
    return await asyncio.to_thread(_reload_all_sync, global_prefix)


def get_error_trace(module_id: str) -> str | None:
    with _lock:
        return _errors.get(module_id)


def get_adapter_error(package_name: str) -> str | None:
    """Return the last non-blank line of an adapter's load/runtime error trace, if any."""
    trace = get_error_trace(f"adapter:{package_name}")
    if not trace:
        return None
    return next((ln.strip() for ln in reversed(trace.splitlines()) if ln.strip()), None)


def _load_adapter_entry(package_name: str) -> tuple[ModuleType, type[Context] | None] | None:
    if not _PKG_RE.match(package_name):
        return None
    adapter_file = Path(_state.get_root_dir()) / "adapters" / f"{package_name}.py"
    if not adapter_file.is_file():
        return None
    stat = adapter_file.stat()
    key = (stat.st_mtime_ns, stat.st_size)
    with _lock:
        cached = _adapter_cache.get(package_name)
        if cached is not None and cached[0] == key[0] and cached[1] == key[1]:
            return cached[2], cached[3]
        module = _exec_file(adapter_file, f"_lt_adapter_{package_name.replace('.', '_')}")
        ctx_cls = _discover_context_class(module)
        _adapter_cache[package_name] = (key[0], key[1], module, ctx_cls)
        return module, ctx_cls


def get_context_class(package_name: str) -> type[Context]:
    """Return the adapter's Context subclass for `package_name`, or base Context on miss/error."""
    if not package_name or not _PKG_RE.match(package_name):
        return Context
    try:
        loaded = _load_adapter_entry(package_name)
    except Exception as exc:  # noqa: BLE001 — fallback to base Context on adapter failure
        _record_error(f"adapter:{package_name}", traceback.format_exc())
        _toast_adapter_error_once(package_name, "load_context", exc)
        return Context
    if loaded is None or loaded[1] is None:
        return Context
    return loaded[1]


async def call_adapter(package_name: str, func_name: str, *args: Any) -> str | None:
    read_only = ADAPTER_HOOK_READ_ONLY.get(func_name)
    if read_only is None:
        return None
    try:
        loaded = await asyncio.to_thread(_load_adapter_entry, package_name)
    except Exception as exc:  # noqa: BLE001 — isolate adapter load failure
        _record_error(f"adapter:{package_name}", traceback.format_exc())
        _toast_adapter_error_once(package_name, func_name, exc)
        return None
    if loaded is None:
        return None
    adapter_mod, ctx_cls = loaded
    fn = getattr(adapter_mod, func_name, None)
    if not callable(fn) and ctx_cls is not None:
        fn = getattr(ctx_cls, func_name, None)
    if not callable(fn):
        return None

    parent_scope = _state.get_scope()
    scope = _state.CallScope(
        owner_id=f"adapter:{package_name}:{func_name}",
        module_id=parent_scope.module_id,
        session_id=parent_scope.session_id,
        cmd=func_name,
        expected_package=package_name,
        adapter_mode=True,
        read_only=read_only,
    )
    try:
        with _state.use_scope(scope, clear_refs=True):
            result = await dispatcher._invoke_callable(fn, *args)
        if result is None:
            return None
        if isinstance(result, str):
            return result
        return json.dumps(result, ensure_ascii=False)
    except Exception as exc:  # noqa: BLE001 — isolate adapter hook failure
        _record_error(f"adapter:{package_name}", traceback.format_exc())
        _toast_adapter_error_once(package_name, func_name, exc)
        return None


def _resolve_task_path(task_id: str) -> Path | None:
    if not _is_valid_id(task_id):
        return None
    with _lock:
        mapped = _task_paths.get(task_id)
        if mapped is not None and mapped.is_file():
            return mapped
    tasks_dir = Path(_state.get_root_dir()) / "tasks"
    direct = tasks_dir / f"{task_id}.py"
    if direct.is_file():
        return direct
    for path in _iter_py_files(tasks_dir):
        try:
            meta = read_meta(path)
        except (OSError, UnicodeDecodeError, SyntaxError, ValueError):
            continue
        if meta["id"] == task_id:
            with _lock:
                _task_paths[task_id] = path
            return path
    return None


def _load_task(task_id: str) -> ModuleType | None:
    path = _resolve_task_path(task_id)
    if path is None:
        return None
    stat = path.stat()
    key = (stat.st_mtime_ns, stat.st_size)
    with _lock:
        cached = _task_cache.get(task_id)
        if cached is not None and cached[0] == key[0] and cached[1] == key[1]:
            return cached[2]
        module = _exec_file(path, f"_lt_task_{task_id.replace('-', '_').replace('.', '_')}")
        _task_cache[task_id] = (key[0], key[1], module)
        return module


async def run_task(job_id: str, task_id: str, args_json: str = "[]", kwargs_json: str = "{}") -> str:
    """Invoke `tasks/<task>.main(*args, **kwargs)` inside an isolated job CallScope."""
    try:
        module = await asyncio.to_thread(_load_task, task_id)
    except Exception as exc:  # noqa: BLE001 — return task load error as JSON payload
        trace = traceback.format_exc()
        _record_error(f"task:{task_id}", trace)
        return json.dumps(
            {"ok": False, "code": "load_error", "error": f"{type(exc).__name__}: {exc}"}, ensure_ascii=False
        )
    if module is None:
        return json.dumps({"ok": False, "code": "missing_task", "error": f"Task not found: {task_id}"})
    fn = getattr(module, "main", None)
    if not callable(fn):
        return json.dumps({"ok": False, "code": "missing_main", "error": f"Task {task_id} has no main()"})

    try:
        args = json.loads(args_json) if args_json else []
        kwargs = json.loads(kwargs_json) if kwargs_json else {}
        if not isinstance(args, list) or not isinstance(kwargs, dict):
            raise TypeError("Task args must be list and kwargs must be dict")
    except (json.JSONDecodeError, TypeError, ValueError) as exc:
        return json.dumps({"ok": False, "code": "invalid_args", "error": str(exc)})

    scope = _state.CallScope(
        owner_id=f"job:{job_id}",
        module_id=task_id,
        cmd=f"task:{task_id}",
    )
    try:
        with _state.use_scope(scope, clear_refs=True):
            await dispatcher._invoke_callable(fn, *args, **kwargs)
        return json.dumps({"ok": True})
    except Exception as exc:  # noqa: BLE001 — return task runtime error as JSON payload
        trace = traceback.format_exc()
        _record_error(f"task:{task_id}", trace)
        return _state.format_error_json(exc, trace=trace, max_trace_chars=_MAX_TRACE_CHARS)

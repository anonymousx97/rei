"""Pure-Python wheel installer (`*-none-any.whl`) for `filesDir/python/packages/`.

Supports `pkg`, `pkg==version`, and `pkg>=version`, recursively resolves pure-Python
`Requires-Dist` dependencies (skipping extras/platform markers), downloads wheels into RAM
(never `cacheDir`), rejects native C/Rust wheels with Gradle `pip{}` / Termux guidance,
and prevents zip-slip extraction.
"""

from __future__ import annotations

import io
import json
import os
import re
import shutil
import sys
import urllib.error
import urllib.request
import zipfile
from collections import deque
from typing import Any

from . import _state
from .errors import DependencyError

MAX_WHEEL_BYTES = 10 * 1024 * 1024
MAX_PACKAGES = 40
_REQ_RE = re.compile(
    r"^\s*([A-Za-z0-9][A-Za-z0-9._-]*)(?:\[[^\]]*\])?"
    r"(?:\s*(==|>=)\s*([A-Za-z0-9][A-Za-z0-9._+-]*))?\s*$"
)
_NATIVE_GUIDANCE = (
    "Only pure-Python (*-none-any.whl) wheels can be installed on device. "
    "For native C/Rust packages, add them to Gradle chaquopy.pip{} or run via Termux."
)


def _normalize_pkg(name: str) -> str:
    return re.sub(r"[-_.]+", "-", name).lower()


def _parse_version_tuple(raw: str) -> tuple[int, ...]:
    parts = re.findall(r"\d+", raw or "")
    return tuple(int(p) for p in parts[:5]) if parts else (0,)


def _parse_req(raw: str) -> tuple[str, str | None, str | None]:
    # Strip environment markers handled separately for Requires-Dist.
    head = str(raw or "").split(";", 1)[0].strip()
    m = _REQ_RE.match(head)
    if not m:
        raise ValueError(f"Unsupported requirement syntax: {raw!r} (use 'pkg', 'pkg==ver', or 'pkg>=ver')")
    return _normalize_pkg(m.group(1)), m.group(2), m.group(3)


def _should_skip_marker(raw_req: str) -> bool:
    if ";" not in raw_req:
        return False
    marker = raw_req.split(";", 1)[1].lower()
    if re.search(r"\bextra\s*==", marker):
        return True
    if re.search(r'\bsys_platform\s*==\s*["\'](win32|darwin|cygwin)["\']', marker):
        return True
    if re.search(r'\bos_name\s*==\s*["\']nt["\']', marker):
        return True
    if re.search(r'\bplatform_system\s*==\s*["\'](windows|darwin)["\']', marker):
        return True
    m_py = re.search(r'python_version\s*<\s*["\'](\d+)\.(\d+)["\']', marker)
    return bool(m_py and sys.version_info[:2] >= (int(m_py.group(1)), int(m_py.group(2))))


def _pick_pure_python_wheel(urls: list[dict[str, Any]]) -> dict[str, Any] | None:
    for item in urls:
        filename = str(item.get("filename") or "")
        if item.get("packagetype") == "bdist_wheel" and filename.endswith("-py3-none-any.whl"):
            return item
    for item in urls:
        filename = str(item.get("filename") or "")
        if item.get("packagetype") == "bdist_wheel" and filename.endswith("-none-any.whl"):
            return item
    return None


def _extract_wheel_safe(wheel_bytes: bytes, dest_dir: str) -> list[str]:
    base = os.path.realpath(dest_dir)
    os.makedirs(base, exist_ok=True)
    extracted: list[str] = []
    with zipfile.ZipFile(io.BytesIO(wheel_bytes), "r") as zf:
        for info in zf.infolist():
            name = info.filename
            if not name or name.endswith("/"):
                continue
            target = os.path.realpath(os.path.join(base, name))
            if not (target == base or target.startswith(base + os.sep)):
                raise ValueError(f"Blocked unsafe archive path: {name!r}")
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with zf.open(info, "r") as src, open(target, "wb") as dst:
                shutil.copyfileobj(src, dst)
            extracted.append(name)
    return extracted


def _fetch_json(url: str, timeout_s: float) -> dict[str, Any]:
    req = urllib.request.Request(url, headers={"User-Agent": "Rei/1.0"})
    with urllib.request.urlopen(req, timeout=timeout_s) as resp:
        return json.loads(resp.read().decode("utf-8"))


def _fetch_bytes(url: str, max_bytes: int, timeout_s: float) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "Rei/1.0"})
    with urllib.request.urlopen(req, timeout=timeout_s) as resp:
        data = resp.read(max_bytes + 1)
    if len(data) > max_bytes:
        raise ValueError(f"Wheel exceeds {max_bytes // (1024 * 1024)} MB limit")
    return data


def _resolve_packages_dir(packages_dir: str | None) -> str:
    if packages_dir:
        return packages_dir
    root = _state.get_root_dir()
    if root:
        return os.path.join(str(root), "packages")
    raise DependencyError(action="deps.resolve", reason="packages_dir not configured")


def _extract_sub_reqs(meta: dict[str, Any]) -> list[tuple[str, str]]:
    """Return `(raw_spec, normalized_pkg_name)` pairs for non-skipped transitive deps."""
    info = meta.get("info")
    raw_list = info.get("requires_dist") if isinstance(info, dict) else None
    if not isinstance(raw_list, list):
        return []
    out: list[tuple[str, str]] = []
    for item in raw_list:
        if not isinstance(item, str) or _should_skip_marker(item):
            continue
        head = item.split(";", 1)[0].strip()
        m = _REQ_RE.match(head.split(",", 1)[0].strip())
        if not m:
            continue
        pkg = m.group(1)
        spec = f"{pkg}{m.group(2)}{m.group(3)}" if (m.group(2) and m.group(3)) else pkg
        out.append((spec, _normalize_pkg(pkg)))
    return out


_RESOLVE_ERRORS = (
    json.JSONDecodeError,
    TypeError,
    urllib.error.URLError,
    TimeoutError,
    ValueError,
    zipfile.BadZipFile,
    OSError,
    DependencyError,
)


def _fetch_and_apply_req(
    raw: str,
    is_root: bool,
    *,
    download_to: str | None,
    timeout_s: float,
    visited: set[str],
    root_names: set[str],
    queue: deque[tuple[str, bool, tuple[str, str | None, str | None] | None]],
    installed: list[str],
    requested: list[dict[str, Any]],
    deps: list[dict[str, Any]],
    errors: list[str],
    parsed: tuple[str, str | None, str | None] | None = None,
) -> int:
    name, op, version = parsed if parsed is not None else _parse_req(raw)
    if name in visited:
        return 0
    visited.add(name)

    api_url = (
        f"https://pypi.org/pypi/{name}/{version}/json"
        if op == "==" and version
        else f"https://pypi.org/pypi/{name}/json"
    )
    meta = _fetch_json(api_url, timeout_s)
    found_ver = str((meta.get("info") or {}).get("version") or "")
    if op == ">=" and version and _parse_version_tuple(found_ver) < _parse_version_tuple(version):
        errors.append(f"{raw}: latest {found_ver} is older than required {version}")
        return 0

    wheel = _pick_pure_python_wheel(meta.get("urls") or [])
    if wheel is None:
        errors.append(f"{raw}: no pure-Python wheel found. {_NATIVE_GUIDANCE}")
        return 0

    filename = str(wheel.get("filename") or raw)
    added_bytes = 0
    if download_to is not None:
        wheel_url = str(wheel.get("url") or "")
        if not wheel_url.startswith("https://"):
            errors.append(f"{raw}: refusing non-HTTPS wheel URL")
            return 0
        _extract_wheel_safe(_fetch_bytes(wheel_url, MAX_WHEEL_BYTES, timeout_s), download_to)
        installed.append(filename)
    else:
        added_bytes = int(wheel.get("size") or 0)
        item = {
            "name": str((meta.get("info") or {}).get("name") or name),
            "version": found_ver,
            "filename": filename,
            "size_bytes": added_bytes,
        }
        (requested if (is_root or name in root_names) else deps).append(item)

    for sub_spec, sub_name in _extract_sub_reqs(meta):
        if sub_name not in visited:
            queue.append((sub_spec, False, None))
    return added_bytes


def _resolve_reqs(
    reqs: list[str],
    *,
    download_to: str | None = None,
    timeout_s: float = 20.0,
) -> dict[str, Any]:
    """Shared BFS wheel resolver for both `install_reqs()` and `preview_reqs()`."""
    errors: list[str] = []
    installed: list[str] = []
    requested: list[dict[str, Any]] = []
    deps: list[dict[str, Any]] = []
    total_bytes = 0
    visited: set[str] = set()
    root_names: set[str] = set()
    queue: deque[tuple[str, bool, tuple[str, str | None, str | None] | None]] = deque()
    for raw in reqs:
        try:
            parsed = _parse_req(raw)
        except ValueError as exc:
            errors.append(f"{raw}: {exc}")
            continue
        root_names.add(parsed[0])
        queue.append((raw, True, parsed))

    while queue:
        raw, is_root, parsed = queue.popleft()
        if len(visited) >= MAX_PACKAGES:
            errors.append(f"stopped after {MAX_PACKAGES} packages limit")
            break
        try:
            total_bytes += _fetch_and_apply_req(
                raw,
                is_root,
                download_to=download_to,
                timeout_s=timeout_s,
                visited=visited,
                root_names=root_names,
                queue=queue,
                installed=installed,
                requested=requested,
                deps=deps,
                errors=errors,
                parsed=parsed,
            )
        except _RESOLVE_ERRORS as exc:
            errors.append(f"{raw}: {exc}")

    if download_to is not None:
        if installed and download_to not in sys.path:
            sys.path.insert(0, download_to)
        return {"ok": not errors, "installed": installed, "errors": errors}
    return {
        "ok": not errors and bool(requested),
        "requested": requested,
        "deps": deps,
        "total_bytes": total_bytes,
        "errors": errors,
    }


def install_reqs(
    reqs: list[str],
    packages_dir: str | None = None,
    timeout_s: float = 20.0,
) -> dict[str, Any]:
    """Install pure-Python wheels and transitive `Requires-Dist` deps into `packages_dir`."""
    return _resolve_reqs(reqs, download_to=_resolve_packages_dir(packages_dir), timeout_s=timeout_s)


def preview_reqs(
    reqs: list[str],
    timeout_s: float = 20.0,
) -> dict[str, Any]:
    """Resolve pure-Python wheels and transitive deps without downloading them."""
    return _resolve_reqs(reqs, download_to=None, timeout_s=timeout_s)


def preview_reqs_json(reqs_json: str) -> str:
    try:
        reqs = json.loads(reqs_json) if reqs_json else []
        if not isinstance(reqs, list):
            raise TypeError("reqs_json must be a JSON array")
        result = preview_reqs([str(r) for r in reqs])
    except _RESOLVE_ERRORS as exc:
        result = {"ok": False, "requested": [], "deps": [], "total_bytes": 0, "errors": [str(exc)]}
    return json.dumps(result)


def install_reqs_json(reqs_json: str, packages_dir: str | None = None) -> str:
    try:
        reqs = json.loads(reqs_json) if reqs_json else []
        if not isinstance(reqs, list):
            raise TypeError("reqs_json must be a JSON array")
        result = install_reqs([str(r) for r in reqs], packages_dir=packages_dir)
    except _RESOLVE_ERRORS as exc:
        result = {"ok": False, "installed": [], "errors": [str(exc)]}
    return json.dumps(result)

# Pure-Python Dependencies (`sdk.deps`)

Source: [`app/src/main/python/sdk/deps.py`](../../../app/src/main/python/sdk/deps.py)

Installs pure-Python wheels (`*-py3-none-any.whl` / `*-none-any.whl`) over HTTPS from PyPI into `filesDir/python/packages/` via RAM (never `cacheDir`), with zip-slip protection and limits of **10 MB per wheel** and **40 packages** max. Rejects native C/Rust wheels.

## `install_reqs` & `preview_reqs`

Resolves `pkg`, `pkg==ver`, and `pkg>=ver` (plus pure-Python transitive `Requires-Dist`, skipping extras and non-Android markers). `preview_reqs()` inspects metadata without downloading.

```python
def install_reqs(
    reqs: list[str],               # e.g. ["yt-dlp", "requests>=2.31", "six==1.16.0"]
    packages_dir: str | None = None,# None -> "<python_root>/packages"
    timeout_s: float = 20.0,       # per-request HTTP timeout in seconds
) -> dict[str, Any]:               # {"ok": bool, "installed": list[str], "errors": list[str]}
    res = sdk.deps.install_reqs(["requests>=2.31"], timeout_s=20.0)

def preview_reqs(
    reqs: list[str],
    timeout_s: float = 20.0,
) -> dict[str, Any]:               # {"ok": bool, "requested": list[dict], "deps": list[dict], "total_bytes": int, "errors": list[str]}
    plan = sdk.deps.preview_reqs(["yt-dlp"])
```

## `install_reqs_json` & `preview_reqs_json`

JSON-string wrappers invoked by Kotlin (`PythonHost` / `rei_rpc.py`). Always return serialized JSON even on error.

```python
def install_reqs_json(
    reqs_json: str,                 # JSON array string, e.g. '["requests>=2.31"]'
    packages_dir: str | None = None,
) -> str:                           # JSON {"ok", "installed", "errors"}
    raw = sdk.deps.install_reqs_json('["requests>=2.31"]', "/data/user/0/com.anonymousx97.rei/files/python/packages")

def preview_reqs_json(
    reqs_json: str,
) -> str:                           # JSON {"ok", "requested", "deps", "total_bytes", "errors"}
    raw = sdk.deps.preview_reqs_json('["yt-dlp"]')
```

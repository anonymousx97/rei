# ANTI_STUPID.md

LLM-executable rules for this repo. Plain imperative constraints; check every rule against your diff before finishing.

## 0. Mandatory Gates
- `py_touched`: run `ruff check app/src/main/python` once on the directory (uses repo `ruff.toml`, `target-version = "py313"`) whenever any `.py` file is added or modified. Must exit `0` (`All checks passed!`).
- `self_audit`: verify your diff passes every rule below before replying.
- `honest_verify`: never claim `pytest` / Gradle / lint passed unless actually executed and exit `0`.

## 1. Scope & Diff Hygiene
- `no_speculative_code`: implement only what was asked. No "future-proof" abstractions, unused params, placeholder `pass`/`TODO` stubs, or dead fallbacks.
- `minimal_diff`: touch only files required for the task. Never create throwaway `.py` scripts in the repo.
- `verify_callers_and_tests`: grep `tests/python/` and Kotlin callers before changing formats, mime types, error codes, toast text, or return shapes.
- `preserve_contracts`: never rename public SDK exceptions (`sdk/errors.py`), move `COMMANDS = [...]` below imports (`builtins/*.py`), or rename `HostBridge`-matched wrappers (`rei_rpc.py`).

## 2. Contract-First (Read Producer Before Consumer)
- `read_producer`: inspect Kotlin producers (`HostBridge.kt`, `MediaNotificationListener.kt`, `TaskStore.kt`, `SessionContextOps.kt`, `DeviceController.kt`, `CardRenderer.kt`, `CardLayerRenderer.kt`) before writing `from_dict`, `.get(...)`, formats, or mime types.
- `internal_dict_gets`: for internal Kotlin-produced dicts, do NOT write `or ""` / `or 0` / `or None` / `.strip()` / redundant casts.
  - BAD: `(raw.get("title") or "").strip()`, `int(raw.get("n") or 0)`, `raw.get("x") or None`
  - GOOD: `raw.get("title", "")`, `raw.get("n", 0)`, `raw.get("x")`
- `fail_fast_at_edges`: keep `or ""` / `or 0` / `.strip()` / validation strictly for untrusted external inputs (PyPI JSON in `sdk/deps.py`, user headers in `sdk/loader.py`, raw user text). Validate once at the boundary; trust internal types inside.
- `single_source_of_truth`: never duplicate constants, default tables, or fallbacks already enforced by Kotlin (`app_name -> pkg`, `display_name -> card.<ext>`).
- `dataclass_for_shared_dict`: if a raw dict is read in 2+ functions, load it once into a frozen `@dataclass` with `from_dict()` and cohesive methods/properties.

## 3. Data-Driven Maps & Pythonic Simplicity
- `table_dispatch`: replace 3+ branch `if/elif` chains on exact keys with a **module-level** lookup `dict` (`TABLE.get(key, default)`).
  - Do NOT build dispatch dicts containing `lambda` closures on every call.
  - Do NOT force a map for a simple binary `if/else`.
  - Keep handler signatures uniform when dispatching callables (`fn(*a)` or `asyncio.to_thread(fn, *a)`).
  - Store callable references (`func`), never call them in the table (`func()`).
- `sets_for_membership`: use `frozenset`/`set` for repeated membership checks; avoid linear list scans inside loops.
- `early_return`: use guard clauses at function tops instead of deep nesting.
- `prefer_stdlib`: reuse Python 3.13 stdlib (`shutil.copyfileobj`, `contextlib.suppress`, `str.removeprefix`/`removesuffix`, `dataclasses`, `enum.StrEnum`, `pathlib`) over hand-rolled loops/boilerplate.
- `context_managers`: always use `with` / `async with` for files, sockets, locks, and scopes.
- `no_mutable_defaults`: never use `[]`, `{}`, or mutable objects as default args or `ContextVar` defaults (use `None` + fallback).
- `no_falsy_drop`: when compacting optional dicts, never drop `0` or `False` (`if v is not None and v != ""`, NOT `if v` or `if v not in (None, "", 0)`).
- `no_silent_attr_fallback`: never add `or node.desc` fallback on text-only fields unless required by the contract.
- `no_builtin_shadow`: never shadow `format`, `id`, `type`, `list`, `dict` (except matching existing API kwargs like `id=`).

## 4. Zero Bloat & Zero `C901` Gymnastics
- `no_passthrough_wrappers`: no single-line forwarding functions (`_invoke_handler`, `_hit_limit`).
- `no_string_dict_locals`: never replace typed local variables with `fields: dict[str, str | None]` to dodge `C901`.
- `no_ugly_c901_ternary`: never write `res = await fn() if cond else None` solely to shave 1 branch off `C901`; extract a cohesive step function.
- `no_rpc_oneliners`: never write N one-liner `_rpc_*` methods when a module-level map (`_SDK_ASYNC`, `_SDK_SYNC`) can dispatch directly.
- `no_redundant_casts`: never wrap already-typed params/returns in `str(x)`, `int(x)`, `bool(x)`, `dict(x or {})`, or `isinstance(x, str)` before `str(x)`.
- `no_duplicate_branch`: `if cond: return True; return False` -> `return bool(cond)`; identical `if a:` / `if b:` bodies -> `if a or b:`.
- `no_unused_quote_type`: write `-> str`, not `-> "str"`.

## 5. Performance, Concurrency & IPC
- `single_pass_partition`: never evaluate an expensive predicate (`any(_is_descendant(...))`) twice over the same list; partition in one loop.
- `parse_once`: never parse the same input string twice; pass the parsed tuple forward.
- `stream_copy`: use `shutil.copyfileobj(src, dst)`, not `dst.write(src.read())`.
- `lock_symmetry`: every reader AND writer of shared mutable state must hold the same lock (`_record_error` holds `_lock`). Never access another module's private locked container (`dispatcher._commands`); add a locked helper.
- `single_ipc_trace`: emit full tracebacks in one `logRecord(..., trace=...)` IPC call, never line-by-line frames.
- `reuse_suppress`: when `contextlib.suppress` is imported, use `with suppress(Err):` instead of `try: ... except Err: pass`.

## 6. Ruff & Exceptions
- `config_source`: keep `target-version = "py313"` and narrow `per-file-ignores` in root `ruff.toml`. Never disable rules globally to hide bad code.
- `noqa_policy`: `# noqa: BLE001` only at genuine isolation boundaries (dynamic plugin/adapter/task/RPC/exec/logging) with a short inline reason. Prefer narrow exception tuples everywhere else; never use bare `except:`.
- `strict_zip`: pass explicit `strict=True` (or `strict=False` when intentional) to `zip()`.

## 7. Post-Edit Checklist (all must be TRUE)
- [ ] `ruff check app/src/main/python` exited `0` (if any `.py` touched)
- [ ] 3+ exact-key `if/elif` chains replaced with module-level lookup dicts (no per-call lambdas)
- [ ] No new `or ""` / `or 0` / `or None` / `.strip()` on internal Kotlin-produced dicts
- [ ] No `0` / `False` dropped by compaction or dict filtering
- [ ] No single-line wrappers, string-keyed local dicts, or `C901`-only ternaries
- [ ] No unlocked writes to shared state or cross-module private dict reads
- [ ] No Kotlin/Python format, mime, or test mismatches
- [ ] No speculative code, placeholders, or throwaway files

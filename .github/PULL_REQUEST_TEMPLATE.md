## What does this PR do?

<!-- Brief description of the change -->

## Type of change

- [ ] Bug fix (Accessibility Service, Kotlin host, Python runtime, UI)
- [ ] Python SDK / built-in / adapter change
- [ ] Tasks / scheduler change
- [ ] UI / theme change
- [ ] Translation / localization
- [ ] Refactor (no behavior change)
- [ ] Documentation

## Testing

- [ ] `ruff check app/src/main/python` passes (if any `.py` file was touched)
- [ ] Diff checked against `ANTI_STUPID.md` (Python) / `ANTI_STUPID_KT.md` (Kotlin) — all rules pass
- [ ] `pytest tests/python -v` passes (or verified in CI)
- [ ] Tested on a real device (or noted below why CI/preview APK testing is pending)
- [ ] Verified Global Pause, App Allowlist, and `isPassword` blocking invariants still hold
- [ ] Verified main-thread callbacks stay non-blocking (no disk I/O, `prefs.all`, IPC, or Python on main thread)
- [ ] No new unnecessary external dependencies added

## Checklist

- [ ] Focused on one task
- [ ] No hardcoded secrets, tokens, or personal data
- [ ] `minSdk = 24` compatible (explicit `Build.VERSION.SDK_INT` guards where needed)
- [ ] Updated `docs/README.md` and affected `docs/py/` or `docs/kt/` docs if plugin/SDK/adapter/bridge APIs changed

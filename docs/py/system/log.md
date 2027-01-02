# Python Logging (`sdk.log`)

Source: [`app/src/main/python/sdk/log.py`](../../../app/src/main/python/sdk/log.py)

Bridges standard Python `logging` asynchronously (`call_nowait`, never blocking or writing to disk) into Kotlin's in-RAM `LogBuffer`. `DEBUG` records and exception tracebacks are stored with `verbose=True` so toggling **Verbose** in **Console** reveals them retroactively.

## `log`

Preconfigured `logging.Logger` named `"rei"` with a single `_HostBridgeLogHandler` attached (tags truncated to 32 chars, messages to 2000 chars).

```python
# Standard logging.Logger methods forwarded to Kotlin LogBuffer
sdk.log.debug("payload=%d", 42)          # includes caller module.func:line, verbose=True
sdk.log.info("started %s", "sync")
sdk.log.warning("retrying")
sdk.log.error("request failed")
try:
    1 / 0
except ZeroDivisionError:
    sdk.log.exception("failed")          # ERROR line + full traceback stored as verbose=True
```

## `install` & `get_logger`

Ensures the shared handler is attached and returns either the root `"rei"` logger or a named child inheriting the same handler (using `name` as the Console tag).

```python
def install() -> logging.Logger:
    root = sdk.log.install()

def get_logger(
    name: str | None = None,  # None or "rei" -> root logger; else "rei.<name>"
) -> logging.Logger:
    logger = sdk.get_logger("my-plugin")
    logger.warning("custom Console tag")
```

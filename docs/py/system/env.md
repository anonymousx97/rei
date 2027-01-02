# Encrypted Environment Variables (`sdk.env`)

Source: [`app/src/main/python/sdk/env.py`](../../../app/src/main/python/sdk/env.py)

Read-only access to per-plugin and per-task secrets stored in backup-excluded `module_env.xml` (AES-256-GCM via Android Keystore). Values are edited in the **Modules → Env** or **Tasks → Env** dialogs; reads are strictly scoped to the calling `module_id` and blocked when Global Pause is ON.

## `_EnvNamespace` (`sdk.env`)

Singleton exposing `get()` and `keys()`. Declare expected key names in top-level `ENV = ["API_KEY"]` so they appear in the Env editor.

```python
class _EnvNamespace:
    # Read one secret for the calling module/task (returns default if unset or no module_id)
    async def get(
        self,
        key: str,                     # matches ^[A-Za-z_][A-Za-z0-9_.-]{0,63}$
        default: str | None = None,
    ) -> str | None:
        api_key = await sdk.env.get("API_KEY")
        base_url = await sdk.env.get("BASE_URL", "https://example.com")

    # List all configured env keys for the calling module/task
    async def keys(self) -> list[str]:
        configured = await sdk.env.keys()
```

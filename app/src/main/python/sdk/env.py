from __future__ import annotations

from . import _state


class _EnvNamespace:
    """Read-only per-plugin / per-task encrypted environment variables."""

    async def get(self, key: str, default: str | None = None) -> str | None:
        scope = _state.get_scope()
        if not scope.module_id:
            return default
        value = await _state.invoke(
            "envGet",
            scope.module_id,
            str(key),
            action="env_get",
            check_paused=True,
        )
        return default if value is None else str(value)

    async def keys(self) -> list[str]:
        scope = _state.get_scope()
        if not scope.module_id:
            return []
        data = await _state.invoke(
            "envKeys",
            scope.module_id,
            action="env_keys",
            check_paused=True,
        )
        if not isinstance(data, list):
            return []
        return [str(k) for k in data]


env = _EnvNamespace()

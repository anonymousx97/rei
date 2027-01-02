from __future__ import annotations

import json
from typing import Any

from . import _state


class DeviceClient:
    """Built-in Android device controls gated by Global Pause + OS Settings grants."""

    async def _call(self, action: str, arg: Any = None) -> Any:
        raw_arg = None if arg is None else (arg if isinstance(arg, str) else json.dumps(arg))
        scope = _state.get_scope()
        return await _state.invoke(
            "deviceControl",
            scope.module_id,
            action,
            raw_arg,
            action=f"device.{action}",
            check_paused=True,
        )

    async def get_volume(self, stream: str = "music") -> dict[str, Any]:
        return await self._call("get_volume", stream)

    async def set_volume(self, stream: str, level: int) -> bool:
        return bool(await self._call("set_volume", {"stream": stream, "level": level}))

    async def get_ringer_mode(self) -> str:
        return await self._call("get_ringer_mode")

    async def set_ringer_mode(self, mode: str) -> bool:
        return bool(await self._call("set_ringer_mode", mode))

    async def get_dnd(self) -> str:
        return await self._call("get_dnd")

    async def set_dnd(self, mode: str) -> bool:
        return bool(await self._call("set_dnd", mode))

    async def get_brightness(self) -> int:
        return await self._call("get_brightness")

    async def set_brightness(self, level: int) -> bool:
        return bool(await self._call("set_brightness", level))

    async def get_auto_brightness(self) -> bool:
        return bool(await self._call("get_auto_brightness"))

    async def set_auto_brightness(self, enabled: bool) -> bool:
        return bool(await self._call("set_auto_brightness", enabled))

    async def get_screen_timeout(self) -> int:
        return await self._call("get_screen_timeout")

    async def set_screen_timeout(self, seconds: int) -> bool:
        return bool(await self._call("set_screen_timeout", seconds))

    async def get_auto_rotate(self) -> bool:
        return bool(await self._call("get_auto_rotate"))

    async def set_auto_rotate(self, enabled: bool) -> bool:
        return bool(await self._call("set_auto_rotate", enabled))

    async def set_flashlight(self, enabled: bool) -> bool:
        return bool(await self._call("set_flashlight", enabled))

    async def get_battery(self) -> dict[str, Any]:
        return await self._call("get_battery")

    async def get_network(self) -> dict[str, Any]:
        return await self._call("get_network")


device = DeviceClient()

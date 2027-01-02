# Device Controls (`sdk.device`)

Source: [`app/src/main/python/sdk/device.py`](../../../app/src/main/python/sdk/device.py), [`app/src/main/java/com/anonymousx97/rei/device/DeviceController.kt`](../../../app/src/main/java/com/anonymousx97/rei/device/DeviceController.kt)

Built-in Android device controls (always blocked when Global Pause is ON). Missing OS grants raise `PermissionDenied` with `write_settings_required` (**Modify System Settings**) or `dnd_access_required` (**Do Not Disturb Access**).

## `DeviceClient` (`sdk.device`)

Singleton wrapping Kotlin's `DeviceController` via `HostBridge.deviceControl()`.

```python
class DeviceClient:
    # Volume (no extra permission; set_volume may raise dnd_access_required on muted ring/notif)
    async def get_volume(
        self,
        stream: str = "music",  # "music"|"media"|"ring"|"ringer"|"notification"|"notif"|"alarm"|"call"|"voice"
    ) -> dict[str, Any]:        # {"stream": str, "level": int, "max": int}
        vol = await sdk.device.get_volume("music")

    async def set_volume(
        self,
        stream: str,            # same stream names as get_volume()
        level: int,             # clamped to 0..max
    ) -> bool:
        await sdk.device.set_volume("music", 8)

    # Ringer mode ("silent" requires DND Access)
    async def get_ringer_mode(self) -> str:  # "normal" | "vibrate" | "silent"
        mode = await sdk.device.get_ringer_mode()

    async def set_ringer_mode(
        self,
        mode: str,              # "normal" | "vibrate" | "silent" (DND Access required)
    ) -> bool:
        await sdk.device.set_ringer_mode("vibrate")

    # Do Not Disturb (set_dnd requires DND Access)
    async def get_dnd(self) -> str:  # "off" | "priority" | "alarms" | "none"
        dnd = await sdk.device.get_dnd()

    async def set_dnd(
        self,
        mode: str,              # "off"|"all" | "priority" | "alarms" | "none"|"total"
    ) -> bool:
        await sdk.device.set_dnd("priority")

    # Screen brightness & auto-brightness (set_* require Modify System Settings)
    async def get_brightness(self) -> int:  # 0..255
        level = await sdk.device.get_brightness()

    async def set_brightness(
        self,
        level: int,             # clamped to 0..255
    ) -> bool:
        await sdk.device.set_brightness(128)

    async def get_auto_brightness(self) -> bool:
        enabled = await sdk.device.get_auto_brightness()

    async def set_auto_brightness(
        self,
        enabled: bool,
    ) -> bool:
        await sdk.device.set_auto_brightness(True)

    # Screen timeout & auto-rotate (set_* require Modify System Settings)
    async def get_screen_timeout(self) -> int:  # seconds
        secs = await sdk.device.get_screen_timeout()

    async def set_screen_timeout(
        self,
        seconds: int,           # clamped to 5..3600 seconds
    ) -> bool:
        await sdk.device.set_screen_timeout(60)

    async def get_auto_rotate(self) -> bool:
        enabled = await sdk.device.get_auto_rotate()

    async def set_auto_rotate(
        self,
        enabled: bool,
    ) -> bool:
        await sdk.device.set_auto_rotate(False)

    # Flashlight torch (no extra permission; API 23+)
    async def set_flashlight(
        self,
        enabled: bool,
    ) -> bool:
        await sdk.device.set_flashlight(True)

    # Battery & network status (no extra permission; ACCESS_NETWORK_STATE for network)
    async def get_battery(self) -> dict[str, Any]:  # {"level": int, "charging": bool, "plugged": bool, "temp_c": float}
        bat = await sdk.device.get_battery()

    async def get_network(self) -> dict[str, Any]:  # {"connected": bool, "type": "wifi"|"cellular"|"ethernet"|"other"|"none"}
        net = await sdk.device.get_network()
```

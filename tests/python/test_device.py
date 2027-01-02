from __future__ import annotations

import asyncio
import json

import sdk


def test_device_controls_dispatch_and_return_typed_values(fake_bridge):
    async def _run():
        fake_bridge.next_responses["deviceControl"] = fake_bridge._ok({"stream": "music", "level": 7, "max": 15})
        assert await sdk.device.get_volume("music") == {"stream": "music", "level": 7, "max": 15}
        assert await sdk.device.set_volume("music", 10) is True
        assert await sdk.device.set_ringer_mode("silent") is True
        assert await sdk.device.set_dnd("priority") is True
        assert await sdk.device.set_auto_brightness(False) is True
        assert await sdk.device.set_brightness(180) is True
        assert await sdk.device.set_screen_timeout(120) is True
        assert await sdk.device.set_auto_rotate(False) is True
        assert await sdk.device.set_flashlight(True) is True

        fake_bridge.next_responses["deviceControl"] = fake_bridge._ok(
            {"level": 80, "charging": True, "plugged": True, "temp_c": 31.2}
        )
        assert (await sdk.device.get_battery())["level"] == 80

        fake_bridge.next_responses["deviceControl"] = fake_bridge._ok({"connected": True, "type": "wifi"})
        assert (await sdk.device.get_network())["type"] == "wifi"
        assert any(
            c[0] == "deviceControl" and c[1][1] == "set_brightness" and c[1][2] == "180" for c in fake_bridge.calls
        )
        assert any(
            c[0] == "deviceControl"
            and c[1][1] == "set_volume"
            and json.loads(c[1][2]) == {"stream": "music", "level": 10}
            for c in fake_bridge.calls
        )

    asyncio.run(_run())

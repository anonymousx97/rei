from __future__ import annotations

import asyncio
import json
from pathlib import Path

from sdk import loader


def test_read_meta_parses_globals_without_executing_code(tmp_path: Path):
    plugin = tmp_path / "good.py"
    marker = tmp_path / "executed.txt"
    plugin.write_text(
        f"""
ID = "good_plugin"
NAME = "Good Plugin"
VERSION = "1.2.3"
AUTHOR = "Dev"
DESCRIPTION = "Does things"
ENABLED = True
APPS = ["com.whatsapp"]
TRIGGERS = ["!"]
COMMANDS = ["go"]
REQS = ["httpx"]

open({str(marker)!r}, "w").write("boom")
""".lstrip(),
        encoding="utf-8",
    )

    meta = loader.read_meta(plugin)
    assert not marker.exists()
    assert meta["id"] == "good_plugin"
    assert meta["name"] == "Good Plugin"
    assert meta["apps"] == ["com.whatsapp"]
    assert meta["triggers"] == ["!"]
    assert meta["commands"] == ["go"]
    assert meta["reqs"] == ["httpx"]


def test_reload_all_isolates_syntax_errors_and_ignores_underscored_and_packages(fake_bridge, tmp_path: Path):
    (tmp_path / "plugins" / "_helper.py").write_text("ID = 'ignored'\n", encoding="utf-8")
    (tmp_path / "plugins" / ".hidden.py").write_text("ID = 'ignored2'\n", encoding="utf-8")
    (tmp_path / "packages" / "pkg.py").write_text("ID = 'ignored3'\n", encoding="utf-8")
    (tmp_path / "plugins" / "broken.py").write_text("ID = 'broken'\ndef bad(:\n", encoding="utf-8")
    (tmp_path / "plugins" / "ok.py").write_text(
        """
ID = "ok_plugin"
COMMANDS = ["ok"]
import sdk
s = sdk.app.session("*")
@s.cmd("ok")
async def ok(ctx):
    await ctx.insert("ok")
""".lstrip(),
        encoding="utf-8",
    )

    res = json.loads(asyncio.run(loader.reload_all(".")))
    assert res["ok"] is True
    plugin_ids = [p["id"] for p in res["plugins"]]
    assert "ok_plugin" in plugin_ids
    assert "ignored" not in plugin_ids
    assert "ignored2" not in plugin_ids
    assert "ignored3" not in plugin_ids
    assert "ok_plugin" in [t["module_id"] for t in res["triggers"]]
    assert "plugin:broken" in res["errors"]
    assert "SyntaxError" in res["errors"]["plugin:broken"]

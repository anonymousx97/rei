ID = "paste"
NAME = "Paste"
VERSION = "1.0.0"
AUTHOR = "Rei"
DESCRIPTION = "Paste from clipboard after preceding text."
ENABLED = True
COMMANDS = ["paste"]

import sdk
from sdk.errors import SdkError

s = sdk.app.session("*")


@s.cmd("paste", match="end", auto_clear=False)
async def paste(ctx):
    try:
        await ctx.paste(ctx.before)
    except SdkError as exc:
        sdk.toast("Clipboard is empty" if exc.reason == "empty" else "Could not replace text")

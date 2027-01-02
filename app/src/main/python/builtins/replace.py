ID = "replace"
NAME = "Replace"
VERSION = "1.0.0"
AUTHOR = "Rei"
DESCRIPTION = "Replace field text with clipboard content."
ENABLED = True
COMMANDS = ["replace"]

import sdk
from sdk.errors import SdkError

s = sdk.app.session("*")


@s.cmd("replace", match="end", auto_clear=False)
async def replace(ctx):
    try:
        await ctx.paste("", undo_text=ctx.before)
    except SdkError as exc:
        sdk.toast("Clipboard is empty" if exc.reason == "empty" else "Could not replace text")

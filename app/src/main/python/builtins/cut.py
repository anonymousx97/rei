ID = "cut"
NAME = "Cut"
VERSION = "1.0.0"
AUTHOR = "Rei"
DESCRIPTION = "Cut the preceding text to clipboard."
ENABLED = True
COMMANDS = ["cut"]

import sdk
from sdk.errors import SdkError

s = sdk.app.session("*")


@s.cmd("cut", match="end", auto_clear=False)
async def cut(ctx):
    trimmed = ctx.before.strip()
    if not trimmed:
        sdk.toast("Nothing to cut")
        return
    try:
        await ctx.set_text("", undo_text=ctx.before)
    except SdkError:
        sdk.toast("Could not replace text")
        return
    try:
        await sdk.clipboard.set(trimmed)
        sdk.toast("Cut to clipboard")
    except SdkError:
        sdk.toast("Clipboard operation failed")

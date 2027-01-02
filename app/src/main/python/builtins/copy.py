ID = "copy"
NAME = "Copy"
VERSION = "1.0.0"
AUTHOR = "Rei"
DESCRIPTION = "Copy the preceding text to clipboard."
ENABLED = True
COMMANDS = ["copy"]

import sdk
from sdk.errors import SdkError

s = sdk.app.session("*")


@s.cmd("copy", match="end", auto_clear=False)
async def copy(ctx):
    trimmed = ctx.before.strip()
    if not trimmed:
        sdk.toast("Nothing to copy")
        return
    try:
        await ctx.set_text(ctx.before)
    except SdkError:
        sdk.toast("Could not replace text")
        return
    try:
        await sdk.clipboard.set(trimmed)
        sdk.toast("Copied to clipboard")
    except SdkError:
        sdk.toast("Clipboard operation failed")

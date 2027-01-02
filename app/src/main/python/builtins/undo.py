ID = "undo"
NAME = "Undo"
VERSION = "1.0.0"
AUTHOR = "Rei"
DESCRIPTION = "Undo the last replacement and restore the original text."
ENABLED = True
COMMANDS = ["undo"]

import sdk
from sdk.errors import SdkError

s = sdk.app.session("*")


@s.cmd("undo", match="end", auto_clear=False)
async def undo(ctx):
    try:
        await ctx.undo(ctx.before)
    except SdkError as exc:
        sdk.toast("Nothing to undo" if exc.reason == "empty" else "Could not undo")

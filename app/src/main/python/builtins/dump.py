ID = "dump"
NAME = "Dump"
VERSION = "1.0.0"
AUTHOR = "Rei"
DESCRIPTION = "Capture the current screen layout to memory."
ENABLED = True
COMMANDS = ["dump"]

import sdk
from sdk.errors import SdkError

s = sdk.app.session("*")


@s.cmd("dump", match="end", auto_clear=False)
async def dump(ctx):
    try:
        count = await sdk.dump()
    except SdkError:
        sdk.toast("Could not dump screen")
        return
    try:
        await ctx.set_text(ctx.before)
    except SdkError:
        pass
    sdk.toast(f"Screen dumped ({count} nodes)")

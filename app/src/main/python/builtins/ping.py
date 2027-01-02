ID = "ping"
NAME = "Ping"
VERSION = "1.0.0"
AUTHOR = "Rei"
DESCRIPTION = "Replace with pong! (test trigger routing)."
ENABLED = True
COMMANDS = ["ping"]

import sdk

s = sdk.app.session("*")


@s.cmd("ping", match="end")
async def ping(ctx):
    await ctx.insert("pong! 👋")

ID = "exec-py"
NAME = "Python Exec"
VERSION = "1.0.0"
AUTHOR = "Rei"
DESCRIPTION = "Run Python snippets (e.g., .py [-s] <code>$)."
ENABLED = True
COMMANDS = ["py"]

import io
import traceback
from contextlib import redirect_stderr, redirect_stdout

import sdk
from sdk.errors import SendRejected

s = sdk.app.session("*")


async def _run_localized(code: str, ctx):
    body_code = code
    try:
        compile(code, "<exec>", "eval")
        body_code = f"return ({code})"
    except SyntaxError:
        pass

    indented = "\n    ".join(body_code.splitlines())
    ns = {"sdk": sdk, "ctx": ctx}
    local_defs = {}
    exec(
        "async def __exec(sdk, ctx):\n"
        "    m = ctx.message\n"
        "    r = ctx.reply_to_message\n"
        "    c = ctx.chat\n"
        "    cid = ctx.chat_id\n"
        "    is_reply = ctx.is_reply\n"
        "    dump = ctx.dump\n"
        f"    {indented}",
        ns,
        local_defs,
    )
    return await local_defs["__exec"](sdk, ctx)


@s.cmd("py", suffix="$", match="start")
async def exec_py(ctx):
    silent = "-s" in ctx.flags
    code = (ctx.filtered if silent else ctx.input).replace("\u00a0", " ").strip()

    if not code:
        await ctx.insert("exec nothing given")
        return

    buf = io.StringIO()
    rejected = False
    result_text = ""
    async with ctx.display():
        with redirect_stdout(buf), redirect_stderr(buf):
            try:
                value = await _run_localized(code, ctx)
                if value is not None:
                    result_text = repr(value)
            except SendRejected:
                rejected = True
            except Exception:  # noqa: BLE001 — user snippet errors are returned in output
                result_text = traceback.format_exc().strip()

    stdout_text = buf.getvalue().strip()
    body = "\n\n".join(part for part in (stdout_text, result_text) if part).strip()

    if rejected:
        # Kotlin already saved the real draft text to the deferred notification.
        return

    if ctx.acted or silent:
        if body:
            await ctx.insert(body)
        return

    parts = [f"```python\n{code}\n```"]
    if body:
        parts.append(f"```\n{body}\n```")
    await ctx.insert("\n".join(parts))

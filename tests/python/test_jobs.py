from __future__ import annotations

import asyncio
import json
from pathlib import Path

import pytest
import sdk
from sdk import loader


def test_task_metadata_and_run_task_executes_main(fake_bridge, tmp_path: Path):
    async def _run():
        task_file = tmp_path / "tasks" / "digest.py"
        task_file.write_text(
            """
ID = "daily_digest"
NAME = "Daily Digest"
ENABLED = True
SCHEDULE = "0 9 * * *"

import sdk

def main(*args, **kwargs):
    sdk.toast(f"{args}:{kwargs.get('tag')}")
""".lstrip(),
            encoding="utf-8",
        )

        reloaded = json.loads(await loader.reload_all("."))
        assert reloaded["ok"] is True
        assert len(reloaded["tasks"]) == 1
        assert reloaded["tasks"][0]["id"] == "daily_digest"
        assert reloaded["tasks"][0]["schedule"] == "0 9 * * *"

        out = json.loads(
            await loader.run_task(
                "job-42",
                "daily_digest",
                json.dumps(["inbox"]),
                json.dumps({"tag": "morning"}),
            )
        )
        assert out["ok"] is True
        assert ("toast", ("('inbox',):morning",)) in fake_bridge.calls
        assert "job:job-42" in fake_bridge.cleared_owners

    asyncio.run(_run())


def test_jobs_client_schedule_validate_json_and_controls(fake_bridge):
    async def _run():
        jid = await sdk.jobs.schedule("daily_digest", args=["a"], kwargs={"n": 2}, cron="0 9 * * *")
        assert jid == "job-1"
        sched_call = next(c[1][1] for c in fake_bridge.calls if c[0] == "jobSchedule")
        assert sched_call["task_id"] == "daily_digest"
        assert sched_call["kind"] == "cron"
        assert sched_call["value"] == "0 9 * * *"
        assert json.loads(sched_call["args_json"]) == ["a"]
        assert json.loads(sched_call["kwargs_json"]) == {"n": 2}

        # Non-JSON args must fail fast.
        with pytest.raises(TypeError):
            await sdk.jobs.schedule("daily_digest", args=[lambda: 1], after_s=10)

        assert await sdk.jobs.run("daily_digest", "now", flag=True) is True
        assert await sdk.jobs.pause(jid) is True
        assert await sdk.jobs.resume(jid) is True
        assert await sdk.jobs.cancel(jid) is True

        fake_bridge.next_responses["jobList"] = fake_bridge._ok(
            [{"id": "job-1", "task_id": "daily_digest", "kind": "cron", "value": "0 9 * * *", "run_count": 3}]
        )
        listed = await sdk.jobs.list()
        assert len(listed) == 1
        assert isinstance(listed[0], sdk.JobInfo)
        assert listed[0].run_count == 3

    asyncio.run(_run())


def test_task_events_app_transitions_and_scoped_reload(fake_bridge, tmp_path: Path):
    async def _run():
        task_file = tmp_path / "tasks" / "game.py"
        task_file.write_text(
            """
ID = "game_profile"
NAME = "Game Profile"
ENABLED = True
ALLOW_MULTIPLE = True
EVENTS = ["screen_unlock", "charging_connected"]
ON_LAUNCH = ["com.example.game"]
ON_LEAVE = ["com.example.game"]

async def main(**kwargs):
    return kwargs
""".lstrip(),
            encoding="utf-8",
        )
        scoped = json.loads(await loader.reload_scope("tasks", "."))
        assert scoped["ok"] is True
        assert scoped["scope"] == "tasks"
        t = scoped["tasks"][0]
        assert t["events"] == ["screen_unlock", "charging_connected"]
        assert t["on_launch"] == ["com.example.game"]
        assert t["on_leave"] == ["com.example.game"]
        assert t["allow_multiple"] is True

        await sdk.jobs.schedule("game_profile", on_launch="com.other.game", allow_multiple=True)
        sched = [c[1][1] for c in fake_bridge.calls if c[0] == "jobSchedule"][-1]
        assert sched["kind"] == "on_launch"
        assert sched["value"] == "com.other.game"
        assert sched["allow_multiple"] is True

    asyncio.run(_run())

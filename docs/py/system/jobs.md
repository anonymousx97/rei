# Jobs & Scheduler (`sdk.jobs`)

Source: [`app/src/main/python/sdk/jobs.py`](../../../app/src/main/python/sdk/jobs.py), [`app/src/main/python/sdk/media.py`](../../../app/src/main/python/sdk/media.py), [`app/src/main/java/com/anonymousx97/rei/task/TaskSchedule.kt`](../../../app/src/main/java/com/anonymousx97/rei/task/TaskSchedule.kt)

Controls Kotlin's reboot-safe `AlarmManager` task scheduler (`filesDir/python/tasks/<id>.py` with `main(*args, **kwargs)`), persisted in backup-excluded `tasks.xml`. Global Pause skips firing ticks without burst catch-up.

## `JobInfo`

Frozen dataclass returned by `sdk.jobs.list()`.

```python
@dataclass(frozen=True)
class JobInfo:
    id: str
    task_id: str
    kind: str                    # "every" | "after" | "at" | "cron" | "event" | "on_launch" | "on_leave"
    value: str                   # schedule/event/package string
    enabled: bool = True
    paused: bool = False
    next_run_at: int | None = None  # epoch ms
    last_run_at: int | None = None  # epoch ms
    run_count: int = 0
    last_error: str | None = None
    source: str = "plugin"       # "declared" | "plugin" | "user"

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> JobInfo:
        info = JobInfo.from_dict(raw_job_dict)
```

## `JobsClient` (`sdk.jobs`)

Singleton client for scheduling, running immediately, inspecting, pausing, resuming, and canceling tasks. All `args`/`kwargs` must be JSON-serializable.

```python
class JobsClient:
    # Schedule using EXACTLY ONE trigger kwarg: every_s | after_s | at | cron | event | on_launch | on_leave
    async def schedule(
        self,
        task_id: str,                        # task ID from filesDir/python/tasks/
        *,
        args: tuple[Any, ...] | list[Any] = (),
        kwargs: dict[str, Any] | None = None,
        cron: str | None = None,             # 5-field cron: "min hour dom month dow"
        allow_multiple: bool = False,        # False -> skips overlapping runs for same job_id
        id: str | None = None,               # optional stable job ID (default "job-<8-hex>")
    ) -> str:                                # saved job_id
        job_id = await sdk.jobs.schedule(
            "daily_digest",
            args=["inbox"],
            kwargs={"limit": 10},
            cron="0 9 * * *",
            allow_multiple=False,
        )

    # Interval / delay / one-shot timestamp triggers
    async def schedule(
        self,
        task_id: str,
        *,
        every_s: int | None = None,          # positive int; Kotlin enforces >= 5s
        after_s: int | None = None,          # positive int (>= 1s)
        at: float | None = None,             # future Unix epoch seconds
    ) -> str:
        await sdk.jobs.schedule("remind", args=["Buy eggs"], at=target_epoch_s)

    # System event & app-transition triggers (independent of Global Chat Allowlist)
    async def schedule(
        self,
        task_id: str,
        *,
        event: str | None = None,            # "boot"|"app_updated"|"screen_on"|"screen_off"|"screen_unlock"|"charging_connected"|"charging_disconnected"|"battery_low"|"network_available"|"network_lost"|"share_received"|"global_resume"
        on_launch: str | None = None,        # Android package name (5s settled debounce)
        on_leave: str | None = None,         # Android package name (5s settled debounce)
    ) -> str:
        await sdk.jobs.schedule("game_profile", on_launch="com.example.game")
        await sdk.jobs.schedule("morning_sync", event="screen_unlock")

    # Run a task immediately (async in background eventExecutor)
    async def run(
        self,
        task_id: str,
        *args: Any,                          # JSON-serializable positional args
        **kwargs: Any,                       # JSON-serializable keyword args
    ) -> bool:
        await sdk.jobs.run("daily_digest", "inbox", limit=10)

    # List all persisted jobs
    async def list(self) -> list[JobInfo]:
        all_jobs = await sdk.jobs.list()

    # Cancel, pause, or resume a job by ID
    async def cancel(self, job_id: str) -> bool:
        await sdk.jobs.cancel(job_id)

    async def pause(self, job_id: str) -> bool:
        await sdk.jobs.pause(job_id)

    async def resume(self, job_id: str) -> bool:
        await sdk.jobs.resume(job_id)
```

## `jobs_summary`

Returns a human-readable summary of active/pending background jobs and sessions (sweeps expired entries first).

```python
async def jobs_summary() -> str:
    text = await sdk.jobs_summary()
```

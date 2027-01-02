"""Bundled-only asyncio abstract Unix socket RPC client for the :python worker process.

Lives outside filesDir/python/sdk/ so custom SDK edits can never break IPC or bundled
SDK fallback. Connects directly to p1's LocalServerSocket (\\x00<socket_name>), verifies
peer UID via SO_PEERCRED, and multiplexes full-duplex JSON-line frames on a single
asyncio event loop with zero per-waiter OS threads.
"""

from __future__ import annotations

import asyncio
import gc
import importlib
import json
import os
import socket
import struct
import threading
import traceback
from contextlib import suppress
from typing import Any

MAX_FRAME_BYTES = 16 * 1024 * 1024
DEFAULT_TIMEOUT_S = 120.0
WORKER_PING_INTERVAL_S = 10.0
_SO_PEERCRED = getattr(socket, "SO_PEERCRED", 17)
_SDK_ASYNC: dict[str, tuple[str, str]] = {
    "dispatch_command": ("sdk.dispatcher", "dispatch_command"),
    "dispatch_event": ("sdk.dispatcher", "dispatch_event"),
    "dispatch_notification_callback": ("sdk.notifications", "dispatch_callback"),
    "dispatch_overlay_callback": ("sdk.overlay", "dispatch_callback"),
    "run_task": ("sdk.loader", "run_task"),
    "reload_all": ("sdk.loader", "reload_all"),
    "reload_scope": ("sdk.loader", "reload_scope"),
}
_SDK_SYNC: dict[str, tuple[str, str]] = {
    "read_meta": ("sdk.loader", "read_meta_json"),
}


def _err_json(code: str, reason: str = "") -> str:
    return json.dumps({"ok": False, "code": code, "reason": reason or code}, ensure_ascii=False)


class RpcBridge:
    """Async HostBridge proxy passed to sdk.init(), replacing RemoteHostBridge.kt."""

    def __init__(self, client: _RpcClient) -> None:
        self._client = client
        self._paused_cache: bool | None = None

    def set_paused_cache(self, paused: bool) -> None:
        self._paused_cache = bool(paused)

    @property
    def paused_cache(self) -> bool | None:
        return self._paused_cache

    def call_nowait(self, method: str, *args: Any) -> None:
        self._client.call_nowait("host", [method, list(args)])

    async def call_bool(self, method: str, *args: Any, default: bool = False) -> bool:
        res = await self._client.call("host", [method, list(args)])
        if res.get("ok") and res.get("d") is not None:
            return bool(res["d"])
        return default

    async def call(self, method: str, *args: Any, timeout_s: float = DEFAULT_TIMEOUT_S) -> str:
        res = await self._client.call("host", [method, list(args)], timeout_s=timeout_s)
        if not res.get("ok"):
            code = str(res.get("e") or "worker_died")
            mapped = "paused" if code == "paused" else "worker_died"
            return _err_json(mapped, code)
        data = res.get("d")
        if data is None:
            return _err_json("action_failed", "empty_response")
        return data if isinstance(data, str) else json.dumps(data, ensure_ascii=False)

    async def is_paused(self) -> bool:
        if self._paused_cache is not None:
            return self._paused_cache
        return await self.call_bool("isPaused", default=True)

    async def is_context_changed(self, session_id: str) -> bool:
        return await self.call_bool("isContextChanged", session_id, default=True)

    async def is_package_allowed(self, module_id: str | None, package_name: str | None) -> bool:
        return await self.call_bool("isPackageAllowed", module_id, package_name, default=False)

    # Convenience no-wait wrappers matching existing fire-and-forget bridge calls.
    def clearRefs(self, owner_id: str) -> None:
        self.call_nowait("clearRefs", owner_id)

    def toast(self, message: str) -> None:
        self.call_nowait("toast", message)

    def logRecord(self, tag: str, level: str, message: str, verbose: bool, trace: str | None = None) -> None:
        self.call_nowait("logRecord", tag, level, message, bool(verbose), trace)


class _RpcClient:
    def __init__(
        self,
        loop: asyncio.AbstractEventLoop,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
        host: Any,
    ) -> None:
        self._loop = loop
        self._reader = reader
        self._writer = writer
        self._host = host
        self._next_id = 1
        self._pending: dict[int, asyncio.Future[dict[str, Any]]] = {}
        self._tasks: set[asyncio.Task[Any]] = set()
        self._write_queue: asyncio.Queue[bytes | None] = asyncio.Queue()
        self._ping_task: asyncio.Task[None] | None = None
        self._closed = False
        self.bridge = RpcBridge(self)

    def _start_worker_pinger(self) -> None:
        if self._closed or (self._ping_task is not None and not self._ping_task.done()):
            return
        self._ping_task = self._loop.create_task(self._worker_ping_loop())

    async def _worker_ping_loop(self) -> None:
        try:
            while not self._closed:
                await asyncio.sleep(WORKER_PING_INTERVAL_S)
                if self._closed:
                    break
                if self.bridge.paused_cache is True:
                    continue
                self.call_nowait("worker_ping", [])
        except asyncio.CancelledError:
            pass

    def _enqueue_frame(self, payload: dict[str, Any]) -> None:
        if self._closed:
            return
        raw = (json.dumps(payload, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8")
        self._write_queue.put_nowait(raw)

    def call_nowait(self, method: str, args: list[Any]) -> None:
        if self._closed:
            return
        frame = {"t": "req", "id": 0, "m": method, "a": args}
        try:
            running = asyncio.get_running_loop()
        except RuntimeError:
            running = None
        if running is self._loop:
            self._enqueue_frame(frame)
        else:
            with suppress(RuntimeError):
                self._loop.call_soon_threadsafe(self._enqueue_frame, frame)

    def emit_log(self, tag: str, msg: str, verbose: bool = False) -> None:
        self.call_nowait("log", [str(tag), str(msg), bool(verbose)])

    async def call(self, method: str, args: list[Any], timeout_s: float = DEFAULT_TIMEOUT_S) -> dict[str, Any]:
        if self._closed:
            return {"t": "res", "ok": False, "e": "worker_died"}
        req_id = self._next_id
        self._next_id += 1
        fut: asyncio.Future[dict[str, Any]] = self._loop.create_future()
        self._pending[req_id] = fut
        self._enqueue_frame({"t": "req", "id": req_id, "m": method, "a": args})
        try:
            return await asyncio.wait_for(fut, timeout=timeout_s)
        except TimeoutError:
            self._pending.pop(req_id, None)
            return {"t": "res", "ok": False, "e": "rpc_timeout"}
        except asyncio.CancelledError:
            self._pending.pop(req_id, None)
            raise

    def fail_all_pending(self, code: str) -> None:
        err = {"t": "res", "ok": False, "e": code}
        for req_id, fut in list(self._pending.items()):
            self._pending.pop(req_id, None)
            if not fut.done():
                fut.set_result(err)

    async def _writer_loop(self) -> None:
        try:
            while True:
                data = await self._write_queue.get()
                if data is None:
                    break
                self._writer.write(data)
                await self._writer.drain()
        except (OSError, asyncio.CancelledError, RuntimeError):
            pass
        finally:
            self.close()

    def _handle_frame(self, msg: dict[str, Any]) -> None:
        msg_type = msg.get("t")
        if msg_type == "res":
            req_id = int(msg.get("id", -1))
            fut = self._pending.pop(req_id, None)
            if fut is not None and not fut.done():
                fut.set_result(msg)
        elif msg_type == "req":
            req_id = int(msg.get("id", 0))
            method = msg.get("m", "")
            args = msg.get("a")
            if not isinstance(args, list):
                args = []
            task = self._loop.create_task(self._handle_incoming(req_id, method, args))
            self._tasks.add(task)
            task.add_done_callback(self._tasks.discard)

    async def _reader_loop(self) -> None:
        try:
            while not self._closed:
                line = await self._reader.readline()
                if not line:
                    break
                text = line.decode("utf-8", errors="replace").strip()
                if not text:
                    continue
                try:
                    msg = json.loads(text)
                except (json.JSONDecodeError, ValueError, TypeError):
                    continue
                if isinstance(msg, dict):
                    self._handle_frame(msg)
        except (OSError, asyncio.CancelledError, RuntimeError):
            pass
        finally:
            self.close()

    async def _handle_incoming(self, req_id: int, method: str, args: list[Any]) -> None:
        if self._closed:
            return
        try:
            result = await self._dispatch(method, args)
            resp: dict[str, Any] = {"t": "res", "id": req_id, "ok": True, "d": result}
        except asyncio.CancelledError:
            if req_id > 0 and not self._closed:
                self._enqueue_frame({"t": "res", "id": req_id, "ok": False, "e": "paused"})
            raise
        except Exception as exc:  # noqa: BLE001 — RPC boundary reports errors over IPC
            self.bridge.logRecord(
                "Python",
                "ERROR",
                f"rpc {method} error: {type(exc).__name__}: {exc}",
                False,
                traceback.format_exc().rstrip(),
            )
            resp = {"t": "res", "id": req_id, "ok": False, "e": str(exc) or type(exc).__name__}
        if req_id > 0 and not self._closed:
            self._enqueue_frame(resp)

    def _java_str_list(self, items: Any) -> list[str]:
        if not isinstance(items, list):
            return []
        return [str(x) for x in items if x]

    def _sync_sdk_state(self, paused: bool, *, set_loop: bool = False) -> None:
        with suppress(ImportError, AttributeError, RuntimeError):
            from sdk import _state

            if set_loop:
                _state.set_loop(self._loop)
            _state.set_paused(paused)

    def _rpc_set_paused(self, a: list[Any]) -> bool:
        paused = bool(a[0]) if a else False
        self.bridge.set_paused_cache(paused)
        self._sync_sdk_state(paused)
        if paused:
            self.fail_all_pending("paused")
        return True

    async def _rpc_sdk_init(self, a: list[Any], *, reload: bool) -> dict[str, bool]:
        diverged = self._java_str_list(a[0] if a else [])
        initial_paused = bool(a[1]) if len(a) > 1 else False
        self.bridge.set_paused_cache(initial_paused)
        fn = self._host.reloadSdkForRpc if reload else self._host.bootstrapSdkForRpc
        ok = await asyncio.to_thread(fn, self.bridge, diverged)
        if ok:
            self._sync_sdk_state(initial_paused, set_loop=True)
            self._start_worker_pinger()
        return {"ok": bool(ok), "fallback": bool(self._host.isUsingFallbackSdk())}

    async def _rpc_call_sdk(self, a: list[Any]) -> str | None:
        mod = importlib.import_module(a[0])
        fn = getattr(mod, a[1])
        extra = a[2] if len(a) > 2 else ()
        res = fn(*extra)
        if asyncio.iscoroutine(res):
            res = await res
        return None if res is None else str(res)

    async def _rpc_deps(self, a: list[Any], *, install: bool) -> str:
        from sdk import deps

        reqs_json = json.dumps(self._java_str_list(a[0] if a else []))
        if install:
            return await asyncio.to_thread(deps.install_reqs_json, reqs_json, str(self._host.packagesDir.getPath()))
        return await asyncio.to_thread(deps.preview_reqs_json, reqs_json)

    async def _dispatch(self, method: str, a: list[Any]) -> Any:
        if target := _SDK_ASYNC.get(method):
            return await getattr(importlib.import_module(target[0]), target[1])(*a)
        if target := _SDK_SYNC.get(method):
            return await asyncio.to_thread(getattr(importlib.import_module(target[0]), target[1]), *a)
        if method == "eval_repl":
            return await asyncio.to_thread(self._host.evalReplJson, *a)
        if method == "collect_garbage":
            await asyncio.to_thread(gc.collect)
            return True
        if method == "call_adapter":
            from sdk import loader

            return await loader.call_adapter(a[0], a[1], *(a[2] if len(a) > 2 else ()))
        if method == "call_sdk":
            return await self._rpc_call_sdk(a)
        if method == "set_paused":
            return self._rpc_set_paused(a)
        if method in ("bootstrap_sdk", "reload_sdk"):
            return await self._rpc_sdk_init(a, reload=(method == "reload_sdk"))
        if method in ("preview_reqs", "install_reqs"):
            return await self._rpc_deps(a, install=(method == "install_reqs"))
        return None

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        if self._ping_task is not None and not self._ping_task.done():
            self._ping_task.cancel()
        self._ping_task = None
        self.fail_all_pending("worker_died")
        with suppress(asyncio.QueueFull, RuntimeError):
            self._write_queue.put_nowait(None)
        for task in list(self._tasks):
            task.cancel()
        with suppress(OSError, RuntimeError):
            self._writer.close()


_active_lock = threading.Lock()
_active_loop: asyncio.AbstractEventLoop | None = None
_active_stop: asyncio.Event | None = None


def stop() -> None:
    """Signal the active asyncio RPC loop (if any) to shut down cleanly."""
    with _active_lock:
        loop = _active_loop
        stop_ev = _active_stop
    if loop is not None and stop_ev is not None:
        with suppress(RuntimeError):
            loop.call_soon_threadsafe(stop_ev.set)


async def _serve_async(socket_name: str, host: Any, expected_uid: int) -> None:
    global _active_loop, _active_stop
    loop = asyncio.get_running_loop()
    stop_ev = asyncio.Event()
    with _active_lock:
        _active_loop = loop
        _active_stop = stop_ev

    sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    sock.setblocking(False)
    try:
        addr = b"\x00" + socket_name.encode("utf-8")
        await loop.sock_connect(sock, addr)
        try:
            raw_cred = sock.getsockopt(socket.SOL_SOCKET, _SO_PEERCRED, struct.calcsize("3i"))
            _pid, peer_uid, _gid = struct.unpack("3i", raw_cred)
            if expected_uid >= 0 and peer_uid != expected_uid:
                sock.close()
                return
        except OSError:
            sock.close()
            return

        reader, writer = await asyncio.open_unix_connection(sock=sock, limit=MAX_FRAME_BYTES)
        client = _RpcClient(loop, reader, writer, host)
        host.setLogSinkForRpc(client.emit_log)
        client.call_nowait("hello", [os.getpid()])

        reader_task = asyncio.create_task(client._reader_loop())
        writer_task = asyncio.create_task(client._writer_loop())
        stop_task = asyncio.create_task(stop_ev.wait())

        _done, pending = await asyncio.wait(
            {reader_task, writer_task, stop_task},
            return_when=asyncio.FIRST_COMPLETED,
        )
        client.close()
        for task in pending:
            task.cancel()
        await asyncio.gather(*pending, return_exceptions=True)
    finally:
        with _active_lock:
            if _active_loop is loop:
                _active_loop = None
                _active_stop = None
        with suppress(OSError):
            sock.close()


def serve(socket_name: str, host: Any, expected_uid: int = -1) -> None:
    """Blocking entry point intended for a single daemon thread in PythonWorkerService."""
    asyncio.run(_serve_async(socket_name, host, int(expected_uid)))

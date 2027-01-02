package com.anonymousx97.rei.py

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Process
import com.anonymousx97.rei.backgroundThreadFactory
import com.chaquo.python.Python

/**
 * Isolated `:python` worker [Service] hosting the single Chaquopy CPython 3.13 interpreter.
 * Connects back to the main process (`p1`) directly via Python's bundled `rei_rpc` `asyncio`
 * abstract Unix socket client, verifies peer UID via `SO_PEERCRED`, and can be hard-killed on
 * pause/restart without disturbing `AssistantService` or the UI.
 */
class PythonWorkerService : Service() {

    companion object {
        const val EXTRA_SOCKET_NAME = "extra_socket_name"
    }

    private val localBinder = Binder()
    private lateinit var host: PythonHost

    override fun onCreate() {
        super.onCreate()
        host = PythonHost(applicationContext)
    }

    override fun onBind(intent: Intent?): IBinder {
        val socketName = intent?.getStringExtra(EXTRA_SOCKET_NAME)?.takeIf { it.isNotBlank() }
        if (socketName != null) {
            backgroundThreadFactory("ReiPyLoop").newThread { serve(socketName) }.start()
        }
        return localBinder
    }

    override fun onDestroy() {
        stopRpcLoop()
        super.onDestroy()
    }

    private fun serve(socketName: String) {
        if (!host.ensureStarted()) return
        try {
            Python.getInstance()
                .getModule("rei_rpc")
                .callAttr("serve", socketName, host, Process.myUid())
        } catch (_: Throwable) {
        }
    }

    private fun stopRpcLoop() {
        if (!host.isStarted()) return
        try {
            Python.getInstance().getModule("rei_rpc").callAttr("stop")
        } catch (_: Throwable) {
        }
    }
}

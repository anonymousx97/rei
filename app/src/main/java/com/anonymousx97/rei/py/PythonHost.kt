package com.anonymousx97.rei.py

import android.content.Context
import com.anonymousx97.rei.manager.LogBuffer
import com.chaquo.python.PyException
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File

/**
 * Owns the single shared CPython 3.13 interpreter (Chaquopy 17.2.0) for the app process.
 *
 * Threading & lifecycle invariants:
 * - Initialization is synchronized once; normal calls take NO global Kotlin lock so
 *   concurrent Dispatchers.IO commands overlap freely under Python's GIL.
 * - Never shut down or restart CPython on Global Pause; cancel active jobs and let it sit idle.
 * - Only `evalRepl()` serializes on `replLock` so stdout capture never mixes across callers.
 * - If an edited `filesDir/python/sdk/` fails to boot, falls back cleanly to APK-bundled `sdk/`.
 */
internal class PythonHost(context: Context) {

    companion object {
        const val ROOT_DIR_NAME = "python"
        val STRUCTURAL_DIRS = listOf("sdk", "builtins", "plugins", "adapters", "tasks", "packages")

        private val CUSTOM_SDK_FINDER_DRIVER = """
            import importlib.util, os, sys
            class _ReiCustomSdkFinder:
                def __init__(self, sdk_dir):
                    self.sdk_dir = sdk_dir
                def find_spec(self, fullname, path, target=None):
                    if fullname != "sdk" and not fullname.startswith("sdk."):
                        return None
                    parts = fullname.split(".")[1:]
                    if not parts:
                        cand = os.path.join(self.sdk_dir, "__init__.py")
                        if os.path.isfile(cand):
                            return importlib.util.spec_from_file_location(
                                fullname, cand, submodule_search_locations=[self.sdk_dir]
                            )
                        return None
                    base = os.path.join(self.sdk_dir, *parts)
                    pkg_init = os.path.join(base, "__init__.py")
                    if os.path.isfile(pkg_init):
                        return importlib.util.spec_from_file_location(
                            fullname, pkg_init, submodule_search_locations=[base]
                        )
                    mod_file = base + ".py"
                    if os.path.isfile(mod_file):
                        return importlib.util.spec_from_file_location(fullname, mod_file)
                    return None
            sys.meta_path[:] = [f for f in sys.meta_path if type(f).__name__ != "_ReiCustomSdkFinder"]
            if _rei_enable_custom:
                sys.meta_path.insert(0, _ReiCustomSdkFinder(_rei_sdk_dir))
        """.trimIndent()

        /**
         * Formats an on-device Python file path relative to its entry point (dropping `python/`
         * and app data directory prefixes).
         */
        internal fun formatRelativePath(pythonRoot: File, filePath: String): String {
            if (filePath.isEmpty() || filePath.startsWith("<")) return filePath
            val norm = filePath.replace('\\', '/')
            val rootNorm = pythonRoot.path.replace('\\', '/').trimEnd('/') + "/"
            if (norm.startsWith(rootNorm)) return norm.removePrefix(rootNorm)
            try {
                val canonRoot = pythonRoot.canonicalPath.replace('\\', '/').trimEnd('/') + "/"
                val canonFile = File(filePath).canonicalPath.replace('\\', '/')
                if (canonFile.startsWith(canonRoot)) return canonFile.removePrefix(canonRoot)
            } catch (_: Throwable) {
            }
            val assetMarker = "AssetFinder/app/"
            val assetIdx = norm.indexOf(assetMarker)
            if (assetIdx >= 0) return norm.substring(assetIdx)
            val filesMarker = "/files/$ROOT_DIR_NAME/"
            val filesIdx = norm.indexOf(filesMarker)
            if (filesIdx >= 0) return norm.substring(filesIdx + filesMarker.length)
            return filePath
        }

        private val REPL_DRIVER = """
            import contextlib, io, traceback
            _buf = io.StringIO()
            _ok = True
            _res = None
            try:
                with contextlib.redirect_stdout(_buf):
                    try:
                        _compiled = compile(_code, "<repl>", "eval")
                        _res = eval(_compiled, _env, _env)
                    except SyntaxError:
                        _compiled = compile(_code, "<repl>", "exec")
                        exec(_compiled, _env, _env)
            except BaseException:
                _ok = False
                _res = traceback.format_exc()
            _out = _buf.getvalue()
            if _ok:
                _parts = []
                if _out:
                    _parts.append(_out.rstrip("\n"))
                if _res is not None:
                    _parts.append(repr(_res))
                _text = "\n".join(_parts) if _parts else "None"
            else:
                _text = (_out + _res).strip()
        """.trimIndent()
    }

    private val appContext = context.applicationContext ?: context
    val pythonRoot: File = File(appContext.filesDir, ROOT_DIR_NAME)
    val sdkDir: File = File(pythonRoot, "sdk")
    val builtinsDir: File = File(pythonRoot, "builtins")
    val pluginsDir: File = File(pythonRoot, "plugins")
    val adaptersDir: File = File(pythonRoot, "adapters")
    val tasksDir: File = File(pythonRoot, "tasks")
    val packagesDir: File = File(pythonRoot, "packages")

    private val initLock = Any()
    private val replLock = Any()

    @Volatile
    private var started = false

    @Volatile
    private var sdkReady = false

    @Volatile
    private var usingFallbackSdk = false

    private var replGlobals: PyObject? = null
    var logSink: ((tag: String, msg: String, verbose: Boolean) -> Unit)? = null

    private fun emitLog(tag: String, msg: String) {
        val sink = logSink
        if (sink != null) sink(tag, msg, false) else LogBuffer.log(tag, msg)
    }

    private fun emitVerbose(tag: String, msg: String) {
        val sink = logSink
        if (sink != null) sink(tag, msg, true) else LogBuffer.logVerbose(tag, msg)
    }

    private fun emitError(tag: String, msg: String, error: Throwable) {
        val sink = logSink
        if (sink != null) {
            sink(tag, "ERROR $msg: ${error.javaClass.name}: ${error.message.orEmpty()}", false)
            for (line in error.stackTraceToString().trimEnd('\r', '\n').split('\n')) {
                sink(tag, line.trimEnd('\r'), true)
            }
        } else {
            LogBuffer.logError(tag, msg, error)
        }
    }

    fun isStarted(): Boolean = started && Python.isStarted()

    fun isUsingFallbackSdk(): Boolean = usingFallbackSdk

    fun ensureDirs() {
        if (!pythonRoot.exists()) pythonRoot.mkdirs()
        for (name in STRUCTURAL_DIRS) {
            val dir = File(pythonRoot, name)
            if (!dir.exists()) dir.mkdirs()
        }
    }

    fun ensureStarted(): Boolean {
        if (started && Python.isStarted()) return true
        return synchronized(initLock) {
            if (started && Python.isStarted()) return@synchronized true
            try {
                ensureDirs()
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(appContext))
                }
                val py = Python.getInstance()
                val sysPath = py.getModule("sys")["path"]
                if (sysPath != null) {
                    prependIfMissing(sysPath, packagesDir.path)
                    prependIfMissing(sysPath, tasksDir.path)
                    prependIfMissing(sysPath, pythonRoot.path)
                }
                started = true
                emitLog("Python", "started (root=$ROOT_DIR_NAME)")
                true
            } catch (e: Throwable) {
                emitError("Python", "startup failed", e)
                false
            }
        }
    }

    /**
     * Imports `sdk` (preferring editable `filesDir/python/sdk/` if present) and calls
     * `sdk.init(hostBridge, rootDir)`. Falls back to APK-bundled `sdk/` if custom edits fail.
     */
    fun setLogSinkForRpc(pyCallback: PyObject?) {
        logSink = if (pyCallback == null) {
            null
        } else {
            { tag, msg, verbose ->
                try {
                    pyCallback.call(tag, msg, verbose)
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun bootstrapSdkForRpc(bridge: PyObject, divergedSdkFiles: PyObject?): Boolean =
        bootstrapSdk(bridge, divergedSdkFiles?.asList()?.mapNotNull { it?.toString() }.orEmpty())

    fun reloadSdkForRpc(bridge: PyObject, divergedSdkFiles: PyObject?): Boolean =
        reloadSdk(bridge, divergedSdkFiles?.asList()?.mapNotNull { it?.toString() }.orEmpty())

    fun evalReplJson(code: String): String {
        val (ok, text) = evalRepl(code)
        return org.json.JSONObject().put("ok", ok).put("text", text).toString()
    }

    fun bootstrapSdk(hostBridge: Any, divergedSdkFiles: List<String> = emptyList()): Boolean {
        if (!ensureStarted()) return false
        return synchronized(initLock) {
            if (sdkReady) return@synchronized true
            val py = Python.getInstance()
            val hasCustomSdk = File(sdkDir, "__init__.py").isFile
            try {
                installCustomSdkFinder(py, enable = hasCustomSdk)
                initSdkModule(py, hostBridge)
                usingFallbackSdk = false
                sdkReady = true
                val loadedSdkFile = readLoadedSdkFile(py, "sdk")
                val loadedCtxFile = readLoadedSdkFile(py, "sdk.context")
                val relSdk = formatRelativePath(pythonRoot, loadedSdkFile)
                val relCtx = formatRelativePath(pythonRoot, loadedCtxFile)
                val fromCustomDir = isUnderPythonRoot(loadedSdkFile)
                if (hasCustomSdk && !fromCustomDir) {
                    emitLog(
                        "Python",
                        "sdk WARNING custom sdk exists at sdk/__init__.py but loaded $relSdk (context=$relCtx)"
                    )
                } else {
                    val src = if (fromCustomDir) "custom" else "bundled"
                    emitLog("Python", "sdk loaded source=$src (sdk=$relSdk, context=$relCtx, hasCustom=$hasCustomSdk)")
                }
                if (divergedSdkFiles.isNotEmpty()) {
                    val status = if (fromCustomDir) "active" else "NOT active (shadowed)"
                    emitLog("Python", "sdk diverged file(s) $status: ${divergedSdkFiles.joinToString(",")}")
                }
                true
            } catch (e: Throwable) {
                if (!hasCustomSdk) {
                    emitError("Python", "bundled sdk init failed", e)
                    return@synchronized false
                }
                val reason = "${e.javaClass.simpleName}: ${e.message?.lineSequence()?.firstOrNull().orEmpty().take(160)}"
                val divergedNote = if (divergedSdkFiles.isNotEmpty()) {
                    ", diverged=${divergedSdkFiles.joinToString(",")}"
                } else {
                    ""
                }
                emitLog("Python", "sdk REJECTED custom sdk -> fallback=bundled (reason=$reason$divergedNote)")
                emitError("Python", "custom sdk failed; falling back to bundled sdk", e)
                try {
                    installCustomSdkFinder(py, enable = false)
                    removeSysPath(py, pythonRoot.path)
                    clearSdkFromSysModules(py)
                    initSdkModule(py, hostBridge)
                    usingFallbackSdk = true
                    sdkReady = true
                    val relFallback = formatRelativePath(pythonRoot, readLoadedSdkFile(py, "sdk"))
                    emitLog("Python", "sdk loaded source=bundled_fallback (sdk=$relFallback)")
                    true
                } catch (fallbackErr: Throwable) {
                    emitError("Python", "bundled sdk fallback failed", fallbackErr)
                    false
                }
            }
        }
    }

    fun reloadSdk(hostBridge: Any, divergedSdkFiles: List<String> = emptyList()): Boolean {
        if (!ensureStarted()) return false
        synchronized(replLock) {
            replGlobals = null
        }
        synchronized(initLock) {
            val py = Python.getInstance()
            val sysPath = py.getModule("sys")["path"]
            if (sysPath != null) {
                removeSysPath(py, pythonRoot.path)
                sysPath.callAttr("insert", 0, pythonRoot.path)
            }
            clearSdkFromSysModules(py)
            sdkReady = false
            usingFallbackSdk = false
        }
        collectGarbage()
        emitLog("Python", "soft restart: reloading sdk and modules")
        return bootstrapSdk(hostBridge, divergedSdkFiles)
    }

    fun setPaused(paused: Boolean) {
        if (!isStarted() || !sdkReady) return
        try {
            Python.getInstance().getModule("sdk._state").callAttr("set_paused", paused)
        } catch (_: Throwable) {
        }
    }

    fun reloadAll(globalPrefix: String): String? = callSdk("sdk.loader", "reload_all", globalPrefix)

    fun reloadScope(scope: String, globalPrefix: String): String? =
        callSdk("sdk.loader", "reload_scope", scope, globalPrefix)

    fun readMeta(filePath: String): String? = callSdk("sdk.loader", "read_meta_json", filePath)

    fun dispatchCommand(cmdId: String, ctxJson: String): String? =
        callSdk("sdk.dispatcher", "dispatch_command", cmdId, ctxJson)

    fun dispatchEvent(packageName: String, eventName: String, payloadJson: String): String? =
        callSdk("sdk.dispatcher", "dispatch_event", packageName, eventName, payloadJson)

    fun dispatchNotificationCallback(notifId: Int, eventKind: String, actionId: String = ""): String? =
        callSdk("sdk.notifications", "dispatch_callback", notifId, eventKind, actionId)

    fun dispatchOverlayCallback(
        overlayId: String,
        eventKind: String,
        nodeId: String = "",
        selectedIdsJson: String = "[]"
    ): String? =
        callSdk("sdk.overlay", "dispatch_callback", overlayId, eventKind, nodeId, selectedIdsJson)

    fun runTask(jobId: String, taskId: String, argsJson: String = "[]", kwargsJson: String = "{}"): String? =
        callSdk("sdk.loader", "run_task", jobId, taskId, argsJson, kwargsJson)

    fun callAdapter(packageName: String, func: String, vararg args: Any?): String? =
        callSdk("sdk.loader", "call_adapter", packageName, func, *args)

    fun previewReqs(reqs: List<String>): String? =
        callSdk("sdk.deps", "preview_reqs_json", org.json.JSONArray(reqs).toString())

    fun installReqs(reqs: List<String>): String? =
        callSdk("sdk.deps", "install_reqs_json", org.json.JSONArray(reqs).toString(), packagesDir.path)

    fun listInstalledPackages(): List<InstalledPackage> = PythonPackages.listInstalled(packagesDir)

    fun deletePackages(targets: List<InstalledPackage>): Int = PythonPackages.delete(packagesDir, targets)

    fun callSdk(moduleName: String, funcName: String, vararg args: Any?): String? {
        if (!ensureStarted()) return null
        return try {
            val module = Python.getInstance().getModule(moduleName)
            module.callAttr(funcName, *args)?.toString()
        } catch (e: PyException) {
            val pyType = e.message?.substringBefore(':')?.trim()?.take(48).orEmpty()
            val detail = if (pyType.isNotEmpty()) "${e.javaClass.simpleName}:$pyType" else e.javaClass.simpleName
            emitLog("Python", "call $moduleName.$funcName failed ($detail)")
            val fullMsg = e.message?.trimEnd('\r', '\n').orEmpty()
            if (fullMsg.isNotEmpty()) {
                for (line in fullMsg.split('\n')) {
                    emitVerbose("Python", line.trimEnd('\r'))
                }
            }
            for (line in e.stackTraceToString().trimEnd('\r', '\n').split('\n')) {
                emitVerbose("Python", line.trimEnd('\r'))
            }
            null
        } catch (e: Throwable) {
            emitError("Python", "call $moduleName.$funcName error", e)
            null
        }
    }

    fun evalRepl(code: String): Pair<Boolean, String> {
        if (!ensureStarted()) return false to "Python runtime failed to start"
        return synchronized(replLock) {
            try {
                val py = Python.getInstance()
                val env = replGlobals ?: py.builtins.callAttr("dict").also { dict ->
                    if (sdkReady) {
                        try {
                            dict.callAttr("__setitem__", "sdk", py.getModule("sdk"))
                        } catch (_: Throwable) {
                        }
                    }
                    replGlobals = dict
                }
                val driverNs = py.builtins.callAttr("dict")
                driverNs.callAttr("__setitem__", "_code", code)
                driverNs.callAttr("__setitem__", "_env", env)
                py.builtins.callAttr("exec", REPL_DRIVER, driverNs)
                val ok = driverNs.callAttr("get", "_ok")?.toBoolean() ?: false
                val text = driverNs.callAttr("get", "_text")?.toString() ?: "None"
                ok to text
            } catch (e: Throwable) {
                false to (e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun collectGarbage() {
        if (!isStarted()) return
        try {
            Python.getInstance().getModule("gc").callAttr("collect")
        } catch (_: Throwable) {
        }
    }

    private fun readLoadedSdkFile(py: Python, modName: String): String = try {
        val mod = py.getModule("sys")["modules"]?.callAttr("get", modName)
        mod?.get("__file__")?.toString() ?: "<not-loaded>"
    } catch (_: Throwable) {
        "<unavailable>"
    }

    private fun isUnderPythonRoot(filePath: String): Boolean {
        if (filePath.isEmpty() || filePath.startsWith("<")) return false
        return try {
            File(filePath).canonicalPath.startsWith(pythonRoot.canonicalPath + File.separator)
        } catch (_: Throwable) {
            false
        }
    }

    private fun installCustomSdkFinder(py: Python, enable: Boolean) {
        val ns = py.builtins.callAttr("dict")
        ns.callAttr("__setitem__", "_rei_sdk_dir", sdkDir.path)
        ns.callAttr("__setitem__", "_rei_enable_custom", enable)
        py.builtins.callAttr("exec", CUSTOM_SDK_FINDER_DRIVER, ns)
    }

    private fun initSdkModule(py: Python, hostBridge: Any) {
        val sdk = py.getModule("sdk")
        sdk.callAttr("init", hostBridge, pythonRoot.path)
    }

    private fun prependIfMissing(sysPath: PyObject, dirPath: String) {
        val count = sysPath.callAttr("count", dirPath)?.toInt() ?: 0
        if (count == 0) {
            sysPath.callAttr("insert", 0, dirPath)
        }
    }

    private fun removeSysPath(py: Python, dirPath: String) {
        val sysPath = py.getModule("sys")["path"] ?: return
        while ((sysPath.callAttr("count", dirPath)?.toInt() ?: 0) > 0) {
            sysPath.callAttr("remove", dirPath)
        }
    }

    private fun clearSdkFromSysModules(py: Python) {
        val modules = py.getModule("sys")["modules"] ?: return
        val keys = py.builtins.callAttr("list", modules.callAttr("keys"))?.asList().orEmpty()
        for (item in keys) {
            val name = item.toString()
            if (name == "sdk" || name.startsWith("sdk.")) {
                modules.callAttr("pop", name, null)
            }
        }
    }
}

package com.anonymousx97.rei.module

import android.content.Context
import com.anonymousx97.rei.manager.CommandManager
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.manager.SecurityGuard
import com.anonymousx97.rei.py.HostBridge
import com.anonymousx97.rei.py.PythonHost
import com.anonymousx97.rei.py.PythonWorkerClient
import com.anonymousx97.rei.session.TriggerMatchMode
import com.anonymousx97.rei.session.TriggerSpan
import com.anonymousx97.rei.session.TriggerSpanMatcher
import org.json.JSONObject
import java.io.File

internal data class ModuleCommandMatch(
    val cmdId: String,
    val moduleId: String,
    val commandName: String,
    val trigger: String,
    val isBuiltin: Boolean = false,
    val packageName: String = "*",
    val prefix: String = "",
    val usesGlobalPrefix: Boolean = false,
    val suffix: String? = null,
    val matchMode: TriggerMatchMode = TriggerMatchMode.END,
    val autoClear: Boolean = true,
    val span: TriggerSpan? = null
)

sealed class ModuleCommandResult {
    data class Output(val text: String?, val acted: Boolean = false) : ModuleCommandResult()
    data class Failed(val autoPaused: Boolean, val reason: String) : ModuleCommandResult()
    object Blocked : ModuleCommandResult()
}

internal data class DepInstallPlan(
    val ok: Boolean,
    val requested: List<String>,
    val deps: List<String>,
    val totalBytes: Long,
    val errors: List<String>
)

internal fun formatTriggerMapLines(triggers: List<ModuleCommandMatch>): List<String> {
    if (triggers.isEmpty()) return listOf("Triggers: (none)")
    val grouped = LinkedHashMap<Pair<String, String?>, MutableList<ModuleCommandMatch>>()
    val sorted = triggers.sortedWith(
        compareBy<ModuleCommandMatch> { it.prefix }
            .thenBy { if (it.suffix.isNullOrEmpty()) 0 else 1 }
            .thenBy { it.suffix.orEmpty() }
            .thenBy { if (it.isBuiltin) 0 else 1 }
            .thenBy { it.commandName }
    )
    for (t in sorted) {
        grouped.getOrPut(t.prefix to t.suffix) { ArrayList() }.add(t)
    }
    val lines = ArrayList<String>()
    for ((key, items) in grouped) {
        val (pfx, sfx) = key
        val header = if (sfx.isNullOrEmpty()) "Trigger [$pfx]:" else "Trigger [$pfx] ... [$sfx]:"
        lines.add(header)
        val builtins = items.filter { it.isBuiltin }.map { it.commandName }.distinct()
        val users = items.filter { !it.isBuiltin }.map {
            if (it.moduleId == it.commandName) it.commandName else "${it.commandName} (${it.moduleId})"
        }.distinct()
        if (builtins.isNotEmpty()) lines.add("  builtins: ${builtins.joinToString(", ")}")
        if (users.isNotEmpty()) lines.add("  user: ${users.joinToString(", ")}")
    }
    return lines
}

/**
 * Coordinates Python plugin/built-in metadata, overrides, trigger matching, and dispatch
 * via [PythonHost].
 *
 * Security and lifecycle invariants:
 * - Global Pause and Global App Allowlist are always enforced in Kotlin before module `apps`.
 * - Never call [reloadAll] or [executeCommand] on the main thread.
 * - Full Python tracebacks stay strictly in RAM (never persisted to disk).
 */
internal class ModuleRuntime(
    val store: ModuleStore,
    val overrides: ModuleOverridesStore,
    private val securityGuard: SecurityGuard,
    private val pythonHost: PythonWorkerClient
) {
    constructor(context: Context, securityGuard: SecurityGuard, pythonHost: PythonWorkerClient) : this(
        store = ModuleStore(File(context.applicationContext.filesDir, PythonHost.ROOT_DIR_NAME)),
        overrides = ModuleOverridesStore(context.applicationContext),
        securityGuard = securityGuard,
        pythonHost = pythonHost
    )

    companion object {
        const val REASON_LOAD_ERROR = "load_error"
        const val REASON_RUNTIME_ERROR = "runtime_error"
        const val REASON_CONSECUTIVE_ERRORS = "consecutive_errors"
    }

    private val stateLock = Any()
    private val ramTraces = HashMap<String, String>()
    @Volatile
    private var cachedSnapshots: List<InstalledModule> = emptyList()
    @Volatile
    private var cachedGlobalPrefix: String = "."
    @Volatile
    private var cachedGlobalPrefixes: List<String> = listOf(".")
    @Volatile
    private var cachedGlobalClosingTrigger: String = CommandManager.DEFAULT_CLOSING_TRIGGER
    @Volatile
    private var cachedBaseTriggers: List<ModuleCommandMatch> = emptyList()
    @Volatile
    private var cachedActiveIds: Set<String> = emptySet()
    @Volatile
    private var cachedTriggers: List<ModuleCommandMatch> = emptyList()
    @Volatile
    private var cachedEvents: Map<String, Set<String>> = emptyMap()
    @Volatile
    private var cachedHasWindowChanged: Boolean = false
    @Volatile
    private var cachedHasNonSuffix: Boolean = false
    @Volatile
    private var cacheInitialized = false
    var onTasksReloaded: ((org.json.JSONArray) -> Unit)? = null
    var onWorkerRespawn: (() -> Boolean)? = null

    fun isBuiltinModule(moduleId: String): Boolean = store.isBuiltinId(moduleId)

    fun isModulePackageAllowed(moduleId: String, packageName: String?): Boolean {
        if (securityGuard.isPaused()) return false
        val eff = cachedSnapshots.firstOrNull { it.effective.id == moduleId }?.effective
            ?: return false
        if (!eff.enabled) return false
        val scopeAllowed = if (isBuiltinModule(moduleId)) {
            when {
                securityGuard.isBuiltInGlobal(moduleId) ->
                    !packageName.isNullOrBlank() && packageName != securityGuard.ownPackageName
                !securityGuard.isBuiltInFollowAllowlist(moduleId) ->
                    packageName != null && packageName in securityGuard.getBuiltInApps(moduleId)
                else ->
                    securityGuard.isAllowed(packageName)
            }
        } else {
            securityGuard.isAllowed(packageName)
        }
        if (!scopeAllowed) return false
        return eff.apps.isEmpty() || (packageName != null && packageName in eff.apps)
    }

    /** Non-blocking snapshot read for UI initial composition; never touches disk or waits on locks. */
    fun peekModules(): List<InstalledModule> = cachedSnapshots

    fun refreshCache(globalPrefix: String = cachedGlobalPrefix): List<InstalledModule> {
        val built = buildSnapshots(globalPrefix)
        synchronized(stateLock) {
            cachedSnapshots = built
            cachedGlobalPrefix = globalPrefix
            cacheInitialized = true
        }
        return built
    }

    fun listModules(globalPrefix: String = cachedGlobalPrefix): List<InstalledModule> =
        if (!cacheInitialized || globalPrefix != cachedGlobalPrefix) {
            refreshCache(globalPrefix)
        } else {
            cachedSnapshots
        }

    fun updateGlobalPrefixes(globalPrefixes: List<String>, refreshCacheNow: Boolean = true) {
        val cleaned = normalizeGlobalPrefixes(globalPrefixes)
        val expanded = synchronized(stateLock) {
            if (cleaned == cachedGlobalPrefixes) return
            val primary = cleaned.first()
            val nextTriggers = expandTriggersLocked(cachedBaseTriggers, cachedActiveIds, cleaned, cachedGlobalClosingTrigger)
            cachedGlobalPrefixes = cleaned
            cachedGlobalPrefix = primary
            cachedTriggers = nextTriggers
            cachedHasNonSuffix = nextTriggers.any { it.suffix == null }
            nextTriggers
        }
        if (refreshCacheNow) {
            refreshCache(cleaned.first())
        }
        LogBuffer.log(
            "Modules",
            "triggers updated prefixes=[${cleaned.joinToString(",")}] count=${expanded.size}"
        )
        for (line in formatTriggerMapLines(expanded)) {
            LogBuffer.log("Modules", line)
        }
    }

    fun updateGlobalClosingTrigger(closingTrigger: String, refreshCacheNow: Boolean = false) {
        val cleaned = normalizeClosingTrigger(closingTrigger)
        val expanded = synchronized(stateLock) {
            if (cleaned == cachedGlobalClosingTrigger) return
            val nextTriggers = expandTriggersLocked(cachedBaseTriggers, cachedActiveIds, cachedGlobalPrefixes, cleaned)
            cachedGlobalClosingTrigger = cleaned
            cachedTriggers = nextTriggers
            cachedHasNonSuffix = nextTriggers.any { it.suffix == null }
            nextTriggers
        }
        if (refreshCacheNow) {
            refreshCache(cachedGlobalPrefix)
        }
        LogBuffer.log(
            "Modules",
            "closing trigger updated value=$cleaned count=${expanded.size}"
        )
        for (line in formatTriggerMapLines(expanded)) {
            LogBuffer.log("Modules", line)
        }
    }

    fun reloadAll(globalPrefix: String = cachedGlobalPrefix) {
        val prefixes = synchronized(stateLock) {
            if (globalPrefix == cachedGlobalPrefix && cachedGlobalPrefixes.isNotEmpty()) {
                cachedGlobalPrefixes
            } else {
                listOf(globalPrefix)
            }
        }
        reloadAll(prefixes)
    }

    fun reloadAll(
        globalPrefixes: List<String>,
        closingTrigger: String? = null,
        divergedFiles: List<String> = emptyList()
    ) {
        val cleanedPrefixes = normalizeGlobalPrefixes(globalPrefixes)
        val cleanedClosing = if (closingTrigger != null) normalizeClosingTrigger(closingTrigger) else cachedGlobalClosingTrigger
        val globalPrefix = cleanedPrefixes.first()
        store.seedAllDefaults()
        store.listModules()

        val raw = if (pythonHost.isStarted()) {
            pythonHost.reloadAll(globalPrefix)
        } else {
            null
        }

        val loadedIds = HashSet<String>()
        var newTriggers = ArrayList<ModuleCommandMatch>()
        var newEvents = HashMap<String, MutableSet<String>>()
        val newErrors = HashMap<String, String>()

        var reloadObj: JSONObject? = null
        if (raw != null) {
            try {
                val obj = JSONObject(raw)
                if (obj.optBoolean("ok", false)) {
                    reloadObj = obj
                    loadedIds.addAll(parseLoadedIds(obj))
                    obj.optJSONObject("errors")?.let { errObj ->
                        val keys = errObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val trace = errObj.optString(k, "").take(ModuleLimits.MAX_ERROR_TRACE_CHARS)
                            if (trace.isNotEmpty()) newErrors[k] = trace
                        }
                    }
                    newTriggers = parseTriggers(obj)
                    newEvents = parseEvents(obj)
                    obj.optJSONArray("tasks")?.let { tasksArr ->
                        try {
                            onTasksReloaded?.invoke(tasksArr)
                        } catch (e: Exception) {
                            LogBuffer.log("Task", "reconcile error (${e.javaClass.simpleName})")
                        }
                    }
                }
            } catch (e: Exception) {
                LogBuffer.logError("ModuleRuntime", "reload parse error", e)
            }
        }

        // Persist error flags and scan disk outside stateLock so onAccessibilityEvent never stalls.
        for ((errId, trace) in newErrors) {
            val modId = errId.substringAfter(':', errId)
            val reason = trace.lineSequence().lastOrNull { it.isNotBlank() }?.take(160) ?: "unknown"
            LogBuffer.log("Modules", "load REJECTED id=$modId reason=$reason")
            LogBuffer.logTrace("Modules", trace)
            if (ModuleLimits.isValidModuleId(modId)) {
                overrides.setPersistedErrorState(
                    modId,
                    ModuleErrorState(
                        consecutiveErrors = 1,
                        autoPaused = true,
                        reason = REASON_LOAD_ERROR
                    )
                )
            }
        }
        val divergedBuiltins = divergedFiles.filter { it.startsWith("${ModuleStore.BUILTINS_DIR}/") }
        if (divergedBuiltins.isNotEmpty()) {
            val failedKeys = newErrors.keys.map { it.substringAfter(':', it) }.toSet()
            val fileToId = ModuleStore.DEFAULT_BUILTINS.entries.associate { (id, fn) -> "${ModuleStore.BUILTINS_DIR}/$fn" to id }
            for (rel in divergedBuiltins) {
                val id = fileToId[rel]
                val stem = rel.substringAfterLast('/').removeSuffix(".py")
                val status = when {
                    (id != null && id in failedKeys) || stem in failedKeys -> "REJECTED"
                    id != null && id in loadedIds -> "loaded"
                    else -> "skipped/disabled"
                }
                LogBuffer.log("Modules", "diverged builtin $rel -> $status")
            }
        }
        val snapshots = buildSnapshots(globalPrefix, loadedIds, traceOverride = newErrors)
        val activeIds = snapshots
            .filter { it.effective.enabled && !it.errorState.autoPaused }
            .map { it.effective.id }
            .toHashSet()
        val expandedTriggers = expandTriggersLocked(newTriggers, activeIds, cleanedPrefixes, cleanedClosing)
        val hasWinChanged = newEvents.values.any { "window_changed" in it }
        synchronized(stateLock) {
            ramTraces.clear()
            ramTraces.putAll(newErrors)
            cachedSnapshots = snapshots
            cachedGlobalPrefix = globalPrefix
            cacheInitialized = true
            cachedGlobalPrefixes = cleanedPrefixes
            cachedGlobalClosingTrigger = cleanedClosing
            cachedBaseTriggers = newTriggers
            cachedActiveIds = activeIds
            cachedTriggers = expandedTriggers
            cachedEvents = newEvents
            cachedHasWindowChanged = hasWinChanged
            cachedHasNonSuffix = expandedTriggers.any { it.suffix == null }
        }
        LogBuffer.log(
            "Modules",
            "reloaded loaded=${loadedIds.size} triggers=${expandedTriggers.size} prefixes=[${cleanedPrefixes.joinToString(",")}] errors=${newErrors.size}"
        )
        reloadObj?.let { logLoadedFilesVerbose(it, divergedFiles.toSet(), newErrors.keys) }
        for (line in formatTriggerMapLines(expandedTriggers)) {
            LogBuffer.log("Modules", line)
        }
        overrides.bumpRevision()
    }

    fun reloadModule(moduleId: String, globalPrefix: String = cachedGlobalPrefix) {
        if (!ModuleLimits.isValidModuleId(moduleId)) return
        reloadAll(globalPrefix)
    }

    /** Reloads only one tab scope (`plugins`, `builtins`, `adapters`, `tasks`, or `all`). */
    fun reloadScope(scope: String, globalPrefix: String = cachedGlobalPrefix) {
        if (scope == "all") {
            reloadAll(globalPrefix)
            return
        }
        val raw = if (pythonHost.isStarted()) pythonHost.reloadScope(scope, globalPrefix) else null
        if (raw == null) return
        try {
            val obj = JSONObject(raw)
            if (!obj.optBoolean("ok", false)) return
            when (scope) {
                "tasks" -> {
                    obj.optJSONArray("tasks")?.let { tasksArr ->
                        try {
                            onTasksReloaded?.invoke(tasksArr)
                        } catch (e: Exception) {
                            LogBuffer.log("Task", "reconcile error (${e.javaClass.simpleName})")
                        }
                    }
                    LogBuffer.log("Modules", "reloaded scope=tasks")
                    overrides.bumpRevision()
                }
                "adapters" -> {
                    LogBuffer.log("Modules", "reloaded scope=adapters")
                    overrides.bumpRevision()
                }
                "plugins", "builtins" -> {
                    val newTriggers = parseTriggers(obj)
                    val newEvents = parseEvents(obj)
                    val loadedIds = parseLoadedIds(obj)
                    val errObj = obj.optJSONObject("errors")
                    val prefix = if (scope == "builtins") "builtin:" else "plugin:"
                    val mergedTraces = synchronized(stateLock) {
                        ramTraces.keys.removeAll { it.startsWith(prefix) }
                        if (errObj != null) {
                            val keys = errObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                val trace = errObj.optString(k, "").take(ModuleLimits.MAX_ERROR_TRACE_CHARS)
                                if (trace.isNotEmpty()) ramTraces[k] = trace
                            }
                        }
                        HashMap(ramTraces)
                    }
                    val snapshots = buildSnapshots(globalPrefix, loadedIds, traceOverride = mergedTraces)
                    val activeIds = snapshots
                        .filter { it.effective.enabled && !it.errorState.autoPaused }
                        .map { it.effective.id }
                        .toHashSet()
                    val expandedTriggers = expandTriggersLocked(newTriggers, activeIds, cachedGlobalPrefixes, cachedGlobalClosingTrigger)
                    val hasWinChanged = newEvents.values.any { "window_changed" in it }
                    synchronized(stateLock) {
                        cachedSnapshots = snapshots
                        cachedGlobalPrefix = globalPrefix
                        cacheInitialized = true
                        cachedBaseTriggers = newTriggers
                        cachedActiveIds = activeIds
                        cachedTriggers = expandedTriggers
                        cachedEvents = newEvents
                        cachedHasWindowChanged = hasWinChanged
                        cachedHasNonSuffix = expandedTriggers.any { it.suffix == null }
                    }
                    LogBuffer.log("Modules", "reloaded scope=$scope triggers=${expandedTriggers.size}")
                    logLoadedFilesVerbose(obj, emptySet(), mergedTraces.keys)
                    for (line in formatTriggerMapLines(expandedTriggers)) {
                        LogBuffer.log("Modules", line)
                    }
                    overrides.bumpRevision()
                }
            }
        } catch (e: Exception) {
            LogBuffer.logError("ModuleRuntime", "reloadScope($scope) parse error", e)
        }
    }

    fun onModuleInstalled(moduleId: String, globalPrefix: String = cachedGlobalPrefix) {
        overrides.clearRuntimeState(moduleId)
        synchronized(stateLock) { ramTraces.remove(moduleId) }
        reloadAll(globalPrefix)
    }

    fun setModuleEnabled(moduleId: String, enabled: Boolean, globalPrefix: String = cachedGlobalPrefix) {
        val current = overrides.getOverride(moduleId) ?: ModuleOverride()
        overrides.setOverride(moduleId, current.copy(enabled = enabled))
        if (enabled) {
            overrides.clearRuntimeState(moduleId)
            synchronized(stateLock) { ramTraces.remove(moduleId) }
        }
        reloadAll(globalPrefix)
    }

    fun saveOverride(
        moduleId: String,
        override: ModuleOverride?,
        globalPrefix: String = cachedGlobalPrefix
    ) {
        overrides.setOverride(moduleId, override)
        reloadAll(globalPrefix)
    }

    fun clearErrorAndRetry(moduleId: String, globalPrefix: String = cachedGlobalPrefix) {
        overrides.clearRuntimeState(moduleId)
        synchronized(stateLock) { ramTraces.remove(moduleId) }
        reloadAll(globalPrefix)
    }

    fun resetBuiltin(moduleId: String, globalPrefix: String = cachedGlobalPrefix): Boolean {
        val ok = store.resetBuiltin(moduleId)
        if (ok) {
            overrides.clearRuntimeState(moduleId)
            synchronized(stateLock) { ramTraces.remove(moduleId) }
            reloadAll(globalPrefix)
        }
        return ok
    }

    fun resetSdk(globalPrefix: String = cachedGlobalPrefix): Boolean {
        val ok = store.resetSdk()
        if (ok) {
            reloadAll(globalPrefix)
        }
        return ok
    }

    fun deleteModule(moduleId: String, globalPrefix: String = cachedGlobalPrefix): Boolean {
        val ok = store.deleteModule(moduleId)
        if (ok) {
            overrides.removeModuleCompletely(moduleId)
            synchronized(stateLock) { ramTraces.remove(moduleId) }
            reloadAll(globalPrefix)
        }
        return ok
    }

    fun hasNonSuffixDynamicTriggers(): Boolean = cachedHasNonSuffix

    fun getActiveTriggerLastChars(globalPrefix: String): Set<Char> {
        val triggers = cachedTriggers
        val out = HashSet<Char>()
        for (match in triggers) {
            val endChar = match.suffix?.lastOrNull() ?: match.trigger.lastOrNull()
            if (endChar != null) out.add(endChar)
        }
        return out
    }

    fun findCommand(
        text: String,
        packageName: String?,
        globalPrefix: String = cachedGlobalPrefix
    ): ModuleCommandMatch? {
        if (securityGuard.isCommandsBlocked() || text.isEmpty()) return null
        val candidates = cachedTriggers
        for (match in candidates) {
            if (match.packageName != "*" && match.packageName != packageName) continue
            if (!isModulePackageAllowed(match.moduleId, packageName)) continue
            val span = TriggerSpanMatcher.match(text, match.trigger, match.matchMode, match.suffix)
                ?: continue
            return match.copy(span = span)
        }
        return null
    }

    fun hasAnyWindowChangedListeners(): Boolean =
        !securityGuard.isPaused() && cachedHasWindowChanged

    fun hasEventListeners(packageName: String, eventName: String): Boolean {
        if (securityGuard.isPaused()) return false
        val events = cachedEvents
        return events[packageName]?.contains(eventName) == true ||
            events["*"]?.contains(eventName) == true
    }

    fun dispatchEvent(packageName: String, eventName: String, payloadJson: String) {
        if (securityGuard.isPaused()) return
        if (!hasEventListeners(packageName, eventName)) return
        val raw = pythonHost.dispatchEvent(packageName, eventName, payloadJson) ?: return
        parseDispatchEventResult(eventName, raw)
    }

    suspend fun dispatchEventSuspend(packageName: String, eventName: String, payloadJson: String) {
        if (securityGuard.isPaused()) return
        if (!hasEventListeners(packageName, eventName)) return
        val raw = pythonHost.dispatchEventSuspend(packageName, eventName, payloadJson) ?: return
        parseDispatchEventResult(eventName, raw)
    }

    private fun parseDispatchEventResult(eventName: String, raw: String) {
        try {
            val obj = JSONObject(raw)
            val errors = obj.optJSONArray("errors") ?: return
            for (i in 0 until errors.length()) {
                val err = errors.optJSONObject(i) ?: continue
                val modId = err.optString("module_id", "?")
                val msg = err.optString("error", "error").take(120)
                LogBuffer.log("Event", "handler error mod=$modId event=$eventName err=$msg")
            }
        } catch (e: Exception) {
            LogBuffer.log("Event", "dispatchEvent parse error (${e.javaClass.simpleName})")
        }
    }

    fun previewReqs(reqs: List<String>): DepInstallPlan {
        if (reqs.isEmpty()) return DepInstallPlan(false, emptyList(), emptyList(), 0L, listOf("No package specified"))
        val raw = pythonHost.previewReqs(reqs)
            ?: return DepInstallPlan(false, emptyList(), emptyList(), 0L, listOf("Python resolver unavailable"))
        return try {
            val obj = JSONObject(raw)
            fun readLabels(key: String): List<String> {
                val arr = obj.optJSONArray(key) ?: return emptyList()
                return buildList {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val n = item.optString("name", "")
                        val v = item.optString("version", "")
                        if (n.isNotEmpty()) add(if (v.isNotEmpty()) "$n $v" else n)
                    }
                }
            }
            val errs = obj.optJSONArray("errors")?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) add(arr.optString(i))
                }
            }.orEmpty()
            DepInstallPlan(
                ok = obj.optBoolean("ok", false),
                requested = readLabels("requested"),
                deps = readLabels("deps"),
                totalBytes = obj.optLong("total_bytes", 0L),
                errors = errs
            )
        } catch (e: Exception) {
            LogBuffer.log("Modules", "previewReqs invalid json (${e.javaClass.simpleName})")
            DepInstallPlan(false, emptyList(), emptyList(), 0L, listOf("Invalid resolver response"))
        }
    }

    fun installReqs(reqs: List<String>): Pair<Boolean, String> {
        if (reqs.isEmpty()) return true to "No requirements declared"
        val raw = pythonHost.installReqs(reqs) ?: return false to "Python installer unavailable"
        return try {
            val obj = JSONObject(raw)
            val ok = obj.optBoolean("ok", false)
            val installedArr = obj.optJSONArray("installed")
            val errorsArr = obj.optJSONArray("errors")
            val installed = buildList {
                if (installedArr != null) {
                    for (i in 0 until installedArr.length()) add(installedArr.optString(i))
                }
            }
            val errors = buildList {
                if (errorsArr != null) {
                    for (i in 0 until errorsArr.length()) add(errorsArr.optString(i))
                }
            }
            val msg = when {
                ok && installed.isNotEmpty() -> "Installed: ${installed.joinToString(", ")}"
                ok -> "Requirements already satisfied"
                errors.isNotEmpty() -> errors.joinToString("; ")
                else -> "Install failed"
            }
            ok to msg
        } catch (e: Exception) {
            LogBuffer.log("Modules", "installReqs invalid json (${e.javaClass.simpleName})")
            false to "Invalid installer response"
        }
    }

    fun executeCommand(
        cmdId: String,
        moduleId: String,
        ctxJson: String,
        allowRespawnRetry: Boolean = true
    ): ModuleCommandResult {
        if (securityGuard.isPaused()) return ModuleCommandResult.Blocked
        val raw = pythonHost.dispatchCommand(cmdId, ctxJson)
            ?: return recordRuntimeError(moduleId, REASON_RUNTIME_ERROR, null)
        val parsed = parseCommandRaw(cmdId, moduleId, raw, allowRespawnRetry)
        if (parsed != null) return parsed
        val refreshedCmdId = findRefreshedCmdId(cmdId, moduleId) ?: return ModuleCommandResult.Blocked
        return executeCommand(refreshedCmdId, moduleId, ctxJson, allowRespawnRetry = false)
    }

    suspend fun executeCommandSuspend(
        cmdId: String,
        moduleId: String,
        ctxJson: String,
        allowRespawnRetry: Boolean = true
    ): ModuleCommandResult {
        if (securityGuard.isPaused()) return ModuleCommandResult.Blocked
        val raw = pythonHost.dispatchCommandSuspend(cmdId, ctxJson)
            ?: return recordRuntimeError(moduleId, REASON_RUNTIME_ERROR, null)
        val parsed = parseCommandRaw(cmdId, moduleId, raw, allowRespawnRetry)
        if (parsed != null) return parsed
        val refreshedCmdId = findRefreshedCmdId(cmdId, moduleId) ?: return ModuleCommandResult.Blocked
        return executeCommandSuspend(refreshedCmdId, moduleId, ctxJson, allowRespawnRetry = false)
    }

    /** Returns `null` only when the caller should reload & retry after a worker respawn. */
    private fun parseCommandRaw(
        cmdId: String,
        moduleId: String,
        raw: String,
        allowRespawnRetry: Boolean
    ): ModuleCommandResult? = try {
        val obj = JSONObject(raw)
        if (obj.optBoolean("ok", false)) {
            val prev = overrides.getPersistedErrorState(moduleId)
            val hadRuntimeErr = prev.consecutiveErrors > 0 || prev.autoPaused
            if (hadRuntimeErr) {
                overrides.clearRuntimeState(moduleId)
            }
            val hadTrace = synchronized(stateLock) { ramTraces.remove(moduleId) != null }
            if (hadRuntimeErr || hadTrace) {
                refreshCache(cachedGlobalPrefix)
            }
            val returned = if (obj.isNull("returned")) null else obj.optString("returned", "")
            ModuleCommandResult.Output(
                text = returned?.takeIf { it.isNotEmpty() },
                acted = obj.optBoolean("acted", false)
            )
        } else {
            val code = obj.optString("code", REASON_RUNTIME_ERROR)
            if (code == HostBridge.CODE_SEND_REJECTED) {
                // User-initiated send rejection is not a script crash; never auto-pause the plugin.
                return ModuleCommandResult.Output(text = null, acted = true)
            }
            if (code == HostBridge.CODE_PAUSED || code == HostBridge.CODE_SERVICE_DISCONNECTED || code == "worker_died") {
                // Host pause / worker kill / disconnect is not a plugin bug; never auto-pause.
                return ModuleCommandResult.Blocked
            }
            if (allowRespawnRetry && (code == "worker_respawned" || code == "missing_command")) {
                return null
            }
            val errType = obj.optNonNullString("err_type")
            val trace = obj.optNonNullString("trace") ?: obj.optNonNullString("error")
            recordRuntimeError(moduleId, code, trace, errType)
        }
    } catch (e: Exception) {
        recordRuntimeError(moduleId, REASON_RUNTIME_ERROR, e.message, e.javaClass.simpleName)
    }

    private fun findRefreshedCmdId(cmdId: String, moduleId: String): String? {
        val cmdName = cachedTriggers.firstOrNull { it.cmdId == cmdId }?.commandName
        if (onWorkerRespawn?.invoke() != true) return null
        val refreshed = cachedTriggers.firstOrNull {
            it.moduleId == moduleId && (cmdName == null || it.commandName == cmdName)
        } ?: return null
        LogBuffer.log("Python", "worker respawned -> reloaded and retrying mod=$moduleId cmd=${refreshed.commandName}")
        return refreshed.cmdId
    }

    private fun recordRuntimeError(
        moduleId: String,
        reason: String,
        trace: String?,
        errType: String? = null
    ): ModuleCommandResult.Failed {
        val prev = overrides.getPersistedErrorState(moduleId)
        val nextCount = prev.consecutiveErrors + 1
        val autoPaused = nextCount >= ModuleLimits.MAX_AUTO_PAUSE_ERRORS
        val nextReason = if (autoPaused) REASON_CONSECUTIVE_ERRORS else reason
        val typeLabel = errType?.let { " err=$it" }.orEmpty()
        LogBuffer.log(
            "Modules",
            "runtime error id=$moduleId code=$reason$typeLabel count=$nextCount autoPaused=$autoPaused"
        )
        if (!trace.isNullOrBlank()) {
            LogBuffer.logTrace("Modules", trace)
        }
        overrides.setPersistedErrorState(
            moduleId,
            ModuleErrorState(
                consecutiveErrors = nextCount,
                autoPaused = autoPaused,
                reason = nextReason
            )
        )
        synchronized(stateLock) {
            if (!trace.isNullOrBlank()) {
                ramTraces[moduleId] = trace.take(ModuleLimits.MAX_ERROR_TRACE_CHARS)
            }
            if (autoPaused) {
                val nextActive = cachedActiveIds - moduleId
                val nextTriggers = cachedTriggers.filter { it.moduleId != moduleId }
                cachedActiveIds = nextActive
                cachedTriggers = nextTriggers
                cachedHasNonSuffix = nextTriggers.any { it.suffix == null }
            }
        }
        refreshCache(cachedGlobalPrefix)
        overrides.bumpRevision()
        return ModuleCommandResult.Failed(autoPaused = autoPaused, reason = nextReason)
    }

    private fun normalizeGlobalPrefixes(prefixes: List<String>): List<String> =
        prefixes.map { it.trim() }
            .filter { ModuleLimits.isValidTriggerPrefix(it) }
            .distinct()
            .ifEmpty { listOf(".") }

    private fun normalizeClosingTrigger(closing: String): String =
        closing.trim().takeIf { ModuleLimits.isValidTriggerPrefix(it) } ?: CommandManager.DEFAULT_CLOSING_TRIGGER

    private fun expandTriggersLocked(
        baseTriggers: List<ModuleCommandMatch>,
        activeIds: Set<String>,
        globalPrefixes: List<String>,
        globalClosingTrigger: String
    ): List<ModuleCommandMatch> {
        val out = ArrayList<ModuleCommandMatch>(baseTriggers.size)
        val seen = HashSet<Pair<String, String>>()
        for (base in baseTriggers) {
            if (base.moduleId !in activeIds) continue
            val effectiveSuffix = if (base.suffix == CommandManager.DEFAULT_CLOSING_TRIGGER) {
                globalClosingTrigger
            } else {
                base.suffix
            }
            if (base.usesGlobalPrefix) {
                for (pfx in globalPrefixes) {
                    val full = pfx + base.commandName
                    if (seen.add(base.cmdId to full)) {
                        out.add(base.copy(prefix = pfx, trigger = full, suffix = effectiveSuffix))
                    }
                }
            } else {
                if (seen.add(base.cmdId to base.trigger)) {
                    out.add(base.copy(suffix = effectiveSuffix))
                }
            }
        }
        out.sortByDescending { it.trigger.length }
        return out
    }

    private fun buildSnapshots(
        globalPrefix: String,
        loadedIds: Set<String>? = null,
        traceOverride: Map<String, String>? = null
    ): List<InstalledModule> {
        val records = store.listModules()
        val previouslyLoaded = loadedIds ?: cachedSnapshots.filter { it.loaded }.map { it.effective.id }.toSet()
        val traces = traceOverride ?: synchronized(stateLock) { HashMap(ramTraces) }
        val out = ArrayList<InstalledModule>(records.size)
        for (rec in records) {
            val id = rec.config.id
            val ov = overrides.getOverride(id)
            val eff = mergeModuleConfig(rec.config, ov)
            val persistedErr = overrides.getPersistedErrorState(id)
            val trace = traces[id] ?: traces["builtin:$id"] ?: traces["plugin:$id"]
            val errState = persistedErr.copy(lastTrace = trace)
            out.add(
                InstalledModule(
                    header = rec.config,
                    override = ov,
                    effective = eff,
                    file = rec.file,
                    errorState = errState,
                    loaded = id in previouslyLoaded && eff.enabled && !errState.autoPaused,
                    isBuiltin = rec.isBuiltin
                )
            )
        }
        return out
    }

    private fun logLoadedFilesVerbose(obj: JSONObject, diverged: Set<String>, errorKeys: Set<String>) {
        val failedStems = errorKeys.map { it.substringAfter(':', it) }.toSet()
        for ((bucketKey, dirName) in listOf("builtins" to ModuleStore.BUILTINS_DIR, "plugins" to ModuleStore.PLUGINS_DIR)) {
            val arr = obj.optJSONArray(bucketKey) ?: continue
            val bundled = ArrayList<String>()
            val divergedLoaded = ArrayList<String>()
            val userLoaded = ArrayList<String>()
            val disabled = ArrayList<String>()
            val rejected = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val file = item.optString("file", "").ifBlank { "${item.optString("id", "?")}.py" }
                val id = item.optString("id", "")
                val rel = "$dirName/$file"
                val loaded = item.optBoolean("loaded", false)
                val enabled = item.optBoolean("enabled", true)
                when {
                    !enabled -> disabled.add(file)
                    !loaded || id in failedStems || file.removeSuffix(".py") in failedStems -> rejected.add(file)
                    dirName == ModuleStore.BUILTINS_DIR && rel in diverged -> divergedLoaded.add(file)
                    dirName == ModuleStore.BUILTINS_DIR -> bundled.add(file)
                    else -> userLoaded.add(file)
                }
            }
            if (bundled.isNotEmpty()) LogBuffer.logVerbose("Modules", "$bucketKey [bundled]: ${bundled.joinToString(", ")}")
            if (divergedLoaded.isNotEmpty()) LogBuffer.logVerbose("Modules", "$bucketKey [diverged]: ${divergedLoaded.joinToString(", ")}")
            if (userLoaded.isNotEmpty()) LogBuffer.logVerbose("Modules", "$bucketKey [user]: ${userLoaded.joinToString(", ")}")
            if (disabled.isNotEmpty()) LogBuffer.logVerbose("Modules", "$bucketKey [disabled]: ${disabled.joinToString(", ")}")
            if (rejected.isNotEmpty()) LogBuffer.logVerbose("Modules", "$bucketKey [rejected]: ${rejected.joinToString(", ")}")
        }
        obj.optJSONArray("adapters")?.let { arr ->
            val bundled = ArrayList<String>()
            val divergedAdapters = ArrayList<String>()
            val user = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val pkg = arr.optString(i, "")
                if (pkg.isEmpty()) continue
                val file = "$pkg.py"
                val rel = "${ModuleStore.ADAPTERS_DIR}/$file"
                when {
                    rel in diverged -> divergedAdapters.add(file)
                    pkg in ModuleStore.DEFAULT_BUNDLED_ADAPTERS -> bundled.add(file)
                    else -> user.add(file)
                }
            }
            if (bundled.isNotEmpty()) LogBuffer.logVerbose("Modules", "adapters [bundled]: ${bundled.joinToString(", ")}")
            if (divergedAdapters.isNotEmpty()) LogBuffer.logVerbose("Modules", "adapters [diverged]: ${divergedAdapters.joinToString(", ")}")
            if (user.isNotEmpty()) LogBuffer.logVerbose("Modules", "adapters [user]: ${user.joinToString(", ")}")
        }
        obj.optJSONArray("tasks")?.let { arr ->
            val tasks = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val file = item.optString("file", "")
                if (file.isNotEmpty()) tasks.add(file)
            }
            if (tasks.isNotEmpty()) LogBuffer.logVerbose("Modules", "tasks [user]: ${tasks.joinToString(", ")}")
        }
    }

    private fun parseLoadedIds(obj: JSONObject): HashSet<String> {
        val loadedIds = HashSet<String>()
        for (bucketKey in listOf("builtins", "plugins")) {
            val arr = obj.optJSONArray(bucketKey) ?: continue
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id", "").trim()
                if (id.isNotEmpty() && item.optBoolean("loaded", false)) loadedIds.add(id)
            }
        }
        return loadedIds
    }

    private fun parseTriggers(obj: JSONObject): ArrayList<ModuleCommandMatch> {
        val out = ArrayList<ModuleCommandMatch>()
        val trigArr = obj.optJSONArray("triggers") ?: return out
        for (i in 0 until trigArr.length()) {
            val t = trigArr.optJSONObject(i) ?: continue
            val cmdId = t.optString("cmd_id", "")
            val modId = t.optString("module_id", "")
            val cmd = t.optString("cmd", "")
            val trig = t.optString("trigger", "")
            if (cmdId.isEmpty() || modId.isEmpty() || trig.isEmpty()) continue
            out.add(
                ModuleCommandMatch(
                    cmdId = cmdId,
                    moduleId = modId,
                    commandName = cmd,
                    trigger = trig,
                    isBuiltin = t.optBoolean("is_builtin", false),
                    packageName = t.optString("package", "*").ifBlank { "*" },
                    prefix = t.optString("prefix", ""),
                    usesGlobalPrefix = t.optBoolean("uses_global_prefix", false),
                    suffix = t.optNonNullString("suffix"),
                    matchMode = when (t.optString("match", "end").lowercase()) {
                        "start" -> TriggerMatchMode.START
                        "exact" -> TriggerMatchMode.EXACT
                        "any" -> TriggerMatchMode.ANY
                        else -> TriggerMatchMode.END
                    },
                    autoClear = t.optBoolean("auto_clear", true)
                )
            )
        }
        return out
    }

    private fun parseEvents(obj: JSONObject): HashMap<String, MutableSet<String>> {
        val out = HashMap<String, MutableSet<String>>()
        val evObj = obj.optJSONObject("events") ?: return out
        val pkgKeys = evObj.keys()
        while (pkgKeys.hasNext()) {
            val pkg = pkgKeys.next()
            val arr = evObj.optJSONArray(pkg) ?: continue
            val set = out.getOrPut(pkg) { HashSet() }
            for (i in 0 until arr.length()) {
                val evName = arr.optString(i, "").trim()
                if (evName.isNotEmpty()) set.add(evName)
            }
        }
        return out
    }

    private fun JSONObject.optNonNullString(name: String): String? =
        if (!has(name) || isNull(name)) null else optString(name, "").takeIf { it.isNotEmpty() }
}

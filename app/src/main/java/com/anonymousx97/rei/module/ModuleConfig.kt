package com.anonymousx97.rei.module

import java.io.File

object ModuleLimits {
    const val MAX_MODULES = 50
    const val MAX_FILE_BYTES = 2 * 1024 * 1024
    const val MAX_AUTO_PAUSE_ERRORS = 3
    const val MAX_ERROR_TRACE_CHARS = 16_000

    const val MAX_ID_LENGTH = 64
    const val MAX_NAME_LENGTH = 80
    const val MAX_VERSION_LENGTH = 32
    const val MAX_AUTHOR_LENGTH = 80
    const val MAX_DESCRIPTION_LENGTH = 300
    const val MAX_TRIGGERS = 8
    const val MAX_TRIGGER_PREFIX_LENGTH = 32
    const val MAX_COMMANDS = 50
    const val MAX_COMMAND_NAME_LENGTH = 48
    const val MAX_ENV_KEYS = 64

    const val DEFAULT_VERSION = "1.0.0"
    const val DEFAULT_ENABLED = true
    const val DEFAULT_REPLY_LOOKUP_MAX_MS = 2_500L

    private val ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,${MAX_ID_LENGTH - 1}}$")
    private val COMMAND_REGEX = Regex("^[A-Za-z0-9_-]{1,$MAX_COMMAND_NAME_LENGTH}$")
    private val PACKAGE_REGEX = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val ENV_KEY_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_.-]{0,63}$")

    fun isValidModuleId(id: String): Boolean =
        id.length in 1..MAX_ID_LENGTH &&
            !id.contains("..") &&
            ID_REGEX.matches(id)

    fun isValidEnvKey(key: String): Boolean = ENV_KEY_REGEX.matches(key)

    fun isValidCommandName(name: String): Boolean =
        COMMAND_REGEX.matches(name)

    fun isValidTriggerPrefix(prefix: String): Boolean =
        prefix.isNotEmpty() &&
            prefix.length <= MAX_TRIGGER_PREFIX_LENGTH &&
            prefix.none { it.isLetterOrDigit() || it.isWhitespace() }

    fun isValidPackageName(pkg: String): Boolean =
        pkg.length <= 255 && PACKAGE_REGEX.matches(pkg)

    fun isPathConfined(baseDir: File, target: File): Boolean {
        val basePath = baseDir.canonicalFile.path
        val targetPath = target.canonicalFile.path
        return targetPath.startsWith(basePath + File.separator)
    }

    fun containsNullByte(bytes: ByteArray): Boolean = bytes.any { it == 0.toByte() }
}

/**
 * Parsed Python plugin metadata from top-level globals (`ID`, `NAME`, `VERSION`, etc.).
 */
data class ModuleConfig(
    val id: String,
    val name: String = id,
    val version: String = ModuleLimits.DEFAULT_VERSION,
    val author: String = "",
    val description: String = "",
    val enabled: Boolean = ModuleLimits.DEFAULT_ENABLED,
    val apps: Set<String> = emptySet(),
    val triggers: List<String> = emptyList(),
    val commands: List<String> = emptyList(),
    val reqs: List<String> = emptyList(),
    val env: List<String> = emptyList()
)

/**
 * User edits persisted separately from `.py` source files.
 * Null means "inherit from script".
 */
data class ModuleOverride(
    val enabled: Boolean? = null,
    val apps: Set<String>? = null,
    val triggers: List<String>? = null
) {
    fun isEmpty(): Boolean =
        enabled == null &&
            apps == null &&
            triggers == null
}

/**
 * Effective config produced by merging `defaults <- script globals <- overrides`.
 */
data class EffectiveModuleConfig(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val enabled: Boolean,
    val apps: Set<String>,
    val triggers: List<String>,
    val commands: List<String>,
    val reqs: List<String>,
    val env: List<String> = emptyList()
) {
    fun fullTriggers(globalPrefix: String): List<String> {
        val prefixes = if (triggers.isNotEmpty()) triggers else listOf(globalPrefix)
        val out = LinkedHashSet<String>()
        for (prefix in prefixes) {
            if (prefix.isEmpty()) continue
            for (cmd in commands) {
                out.add(prefix + cmd)
            }
        }
        return out.toList()
    }
}

fun mergeModuleConfig(header: ModuleConfig, override: ModuleOverride?): EffectiveModuleConfig =
    EffectiveModuleConfig(
        id = header.id,
        name = header.name.ifBlank { header.id }.take(ModuleLimits.MAX_NAME_LENGTH),
        version = header.version.ifBlank { ModuleLimits.DEFAULT_VERSION }
            .take(ModuleLimits.MAX_VERSION_LENGTH),
        author = header.author.take(ModuleLimits.MAX_AUTHOR_LENGTH),
        description = header.description.take(ModuleLimits.MAX_DESCRIPTION_LENGTH),
        enabled = override?.enabled ?: header.enabled,
        apps = (override?.apps ?: header.apps)
            .filter { ModuleLimits.isValidPackageName(it) }
            .toSet(),
        triggers = (override?.triggers ?: header.triggers)
            .filter { ModuleLimits.isValidTriggerPrefix(it) }
            .distinct()
            .take(ModuleLimits.MAX_TRIGGERS),
        commands = header.commands
            .filter { ModuleLimits.isValidCommandName(it) }
            .distinct()
            .take(ModuleLimits.MAX_COMMANDS),
        reqs = header.reqs.filter { it.isNotBlank() }.distinct().take(ModuleLimits.MAX_COMMANDS),
        env = header.env.filter { ModuleLimits.isValidEnvKey(it) }.distinct().take(ModuleLimits.MAX_ENV_KEYS)
    )

data class ModuleErrorState(
    val consecutiveErrors: Int = 0,
    val autoPaused: Boolean = false,
    val reason: String? = null,
    val lastTrace: String? = null
)

data class InstalledModule(
    val header: ModuleConfig,
    val override: ModuleOverride?,
    val effective: EffectiveModuleConfig,
    val file: File,
    val errorState: ModuleErrorState = ModuleErrorState(),
    val loaded: Boolean = false,
    val isBuiltin: Boolean = false
)

enum class ConflictSource {
    MODULE,
    BUILT_IN,
    CUSTOM_COMMAND
}

data class ModuleConflict(
    val moduleId: String,
    val trigger: String,
    val conflictsWith: String,
    val source: ConflictSource,
    val otherId: String? = null
)

fun buildModuleTemplate(globalPrefix: String): String {
    val safePrefix = if (ModuleLimits.isValidTriggerPrefix(globalPrefix)) globalPrefix else "."
    val escapedPrefix = safePrefix.replace("\\", "\\\\").replace("\"", "\\\"")
    return """
        ID = "my_plugin"
        NAME = "My Plugin"
        VERSION = "1.0.0"
        AUTHOR = ""
        DESCRIPTION = "Short description"
        ENABLED = True
        APPS = []
        TRIGGERS = []
        COMMANDS = ["hello"]
        REQS = []

        import sdk

        s = sdk.app.session("*")

        @s.cmd("hello", prefix="$escapedPrefix", match="start")
        def hello(ctx):
            ctx.insert("hello!")
    """.trimIndent()
}

fun buildAdapterTemplate(packageName: String): String = """
    # App adapter for $packageName
    # Stored in filesDir/python/adapters/$packageName.py and auto-reloaded on save.
    #
    # Security invariants enforced by Kotlin HostBridge:
    # - extract_context() and before_send() run read-only.
    # - before_insert() may only scroll (SCROLL_BACKWARD/SCROLL_FORWARD) and perform swipe gestures.
    # - click_send() locates your Send button and triggers HostBridge.ctxCommitSend().
    # - Subclass sdk.Context to override read_messages(), find_messages(), scroll(), and reply_to().

    import sdk

    PKG = "$packageName"


    class AppContext(sdk.Context):
        @staticmethod
        def extract_context():
            return None

        @staticmethod
        def before_send():
            return None

        @staticmethod
        def click_send(session_id, module_id, expected_text, pre_state=None):
            return "no_send_button"

        @staticmethod
        def before_insert(origin_key, origin_kind, origin_subtitle, origin_sub_is_list, reply, budget_ms=2500):
            return "attached"

        def read_messages(self, snap=None):
            return []


    CONTEXT_CLASS = AppContext
""".trimIndent()

/**
 * Detects exact and prefix-overlapping trigger conflicts for enabled plugins against
 * other enabled plugins (when app scopes overlap), built-in commands, and custom commands.
 */
fun detectModuleConflicts(
    modules: List<EffectiveModuleConfig>,
    builtInTriggers: Set<String>,
    customTriggers: Set<String>,
    globalPrefix: String
): List<ModuleConflict> {
    val active = modules.filter { it.enabled && it.commands.isNotEmpty() }
    val triggersById = active.associate { it.id to it.fullTriggers(globalPrefix) }
    val conflicts = LinkedHashSet<ModuleConflict>()

    fun overlaps(a: String, b: String): Boolean =
        a == b || a.startsWith(b) || b.startsWith(a)

    fun appsOverlap(a: Set<String>, b: Set<String>): Boolean =
        a.isEmpty() || b.isEmpty() || a.any { it in b }

    for (mod in active) {
        val modTriggers = triggersById[mod.id].orEmpty()
        for (trig in modTriggers) {
            for (builtIn in builtInTriggers) {
                if (overlaps(trig, builtIn)) {
                    conflicts.add(
                        ModuleConflict(
                            moduleId = mod.id,
                            trigger = trig,
                            conflictsWith = builtIn,
                            source = ConflictSource.BUILT_IN
                        )
                    )
                }
            }
            for (custom in customTriggers) {
                if (overlaps(trig, custom)) {
                    conflicts.add(
                        ModuleConflict(
                            moduleId = mod.id,
                            trigger = trig,
                            conflictsWith = custom,
                            source = ConflictSource.CUSTOM_COMMAND
                        )
                    )
                }
            }
        }
        for (other in active) {
            if (other.id == mod.id || !appsOverlap(mod.apps, other.apps)) continue
            val otherTriggers = triggersById[other.id].orEmpty()
            for (trig in modTriggers) {
                for (otherTrig in otherTriggers) {
                    if (overlaps(trig, otherTrig)) {
                        conflicts.add(
                            ModuleConflict(
                                moduleId = mod.id,
                                trigger = trig,
                                conflictsWith = otherTrig,
                                source = ConflictSource.MODULE,
                                otherId = other.id
                            )
                        )
                    }
                }
            }
        }
    }
    return conflicts.toList()
}

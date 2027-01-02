package com.anonymousx97.rei.module

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.anonymousx97.rei.manager.SecurityGuard
import com.anonymousx97.rei.py.HostBridge
import com.anonymousx97.rei.py.PythonWorkerClient
import com.anonymousx97.rei.mem.MemStore
import com.anonymousx97.rei.service.ScreenBridge
import com.anonymousx97.rei.storage.ConfinedStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ModuleManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var pythonDir: File
    private lateinit var store: ModuleStore
    private lateinit var overrides: ModuleOverridesStore
    private lateinit var guard: SecurityGuard
    private lateinit var runtime: ModuleRuntime

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.getSharedPreferences(SecurityGuard.PREFS_NAME, 0).edit().clear().commit()
        context.getSharedPreferences(ModuleOverridesStore.OVERRIDES_PREFS_NAME, 0).edit().clear().commit()
        context.getSharedPreferences(ModuleOverridesStore.RUNTIME_PREFS_NAME, 0).edit().clear().commit()
        pythonDir = tempFolder.newFolder("python")
        store = ModuleStore(pythonDir)
        overrides = ModuleOverridesStore(context)
        guard = SecurityGuard(context)
        guard.setAppAllowed("com.whatsapp", true)
        guard.setAppAllowed("com.example.notes", true)
        val bridge = HostBridge(
            guard,
            ScreenBridge(rootProvider = { null }, globalActionRunner = { false }),
            MemStore(),
            ConfinedStorage(tempFolder.newFolder("ext"))
        )
        runtime = ModuleRuntime(
            store,
            overrides,
            guard,
            PythonWorkerClient(context, hostBridgeProvider = { bridge }, isPausedProvider = { guard.isPaused() })
        )
    }

    private fun pyPlugin(
        id: String,
        body: String,
        extraHeader: String = ""
    ): String = listOfNotNull(
        "ID = \"$id\"",
        extraHeader.takeIf { it.isNotBlank() },
        body
    ).joinToString("\n")

    @Test
    fun overrideMergeFollowsDefaultsThenGlobalsThenOverridesAndDefaultsSendOff() {
        val header = ModuleConfig(
            id = "merge-mod",
            apps = setOf("com.whatsapp"),
            triggers = listOf("!"),
            commands = listOf("hi")
        )

        val inherited = mergeModuleConfig(header, ModuleOverride(enabled = false))
        assertFalse(inherited.enabled)
        assertEquals(setOf("com.whatsapp"), inherited.apps)
        assertEquals(listOf("!"), inherited.triggers)

        val cleared = mergeModuleConfig(
            header,
            ModuleOverride(apps = emptySet(), triggers = emptyList())
        )
        assertTrue(cleared.apps.isEmpty())
        assertTrue(cleared.triggers.isEmpty())
        assertEquals(listOf(".hi"), cleared.fullTriggers("."))
    }

    @Test
    fun reSideloadPreservesOverridesAndNeverRewritesPythonFile() {
        val v1 = pyPlugin(
            id = "persist-mod",
            extraHeader = "VERSION = \"1.0.0\"\nAPPS = [\"com.whatsapp\"]\nTRIGGERS = [\"!\"]\nCOMMANDS = [\"hi\"]",
            body = "def hi(ctx): ctx.insert('v1')"
        )
        val res1 = store.installPythonBytes(v1.toByteArray(Charsets.UTF_8))
        assertTrue(res1 is ModuleInstallResult.Success)
        val modFile = File(pythonDir, "plugins/persist-mod.py")
        assertTrue(modFile.isFile)
        assertEquals(v1, modFile.readText(Charsets.UTF_8))

        runtime.saveOverride(
            "persist-mod",
            ModuleOverride(
                enabled = false,
                apps = setOf("com.example.notes"),
                triggers = listOf("#")
            ),
            globalPrefix = "."
        )
        assertEquals(v1, modFile.readText(Charsets.UTF_8))

        val v2 = pyPlugin(
            id = "persist-mod",
            extraHeader = "VERSION = \"2.0.0\"\nAPPS = [\"com.whatsapp\"]\nTRIGGERS = [\"!\"]\nCOMMANDS = [\"hi\"]",
            body = "def hi(ctx): ctx.insert('v2')"
        )
        val res2 = store.installPythonBytes(v2.toByteArray(Charsets.UTF_8))
        assertTrue(res2 is ModuleInstallResult.Success)
        runtime.onModuleInstalled("persist-mod", globalPrefix = ".")

        val installed = runtime.listModules(".").single { it.effective.id == "persist-mod" }
        assertEquals("2.0.0", installed.effective.version)
        assertFalse(installed.effective.enabled)
        assertEquals(setOf("com.example.notes"), installed.effective.apps)
        assertEquals(listOf("#"), installed.effective.triggers)
        assertEquals(v2, modFile.readText(Charsets.UTF_8))
    }

    @Test
    fun seedsBuiltinsSdkAdaptersAndAutoImportsDroppedFiles() {
        store.seedAllDefaults()
        assertTrue(File(pythonDir, "sdk/__init__.py").isFile)
        assertTrue(File(pythonDir, "builtins/ping.py").isFile)
        assertTrue(File(pythonDir, "builtins/exec_py.py").isFile)
        assertTrue(File(pythonDir, "adapters/com.whatsapp.py").isFile)

        val dropped = File(pythonDir, "dropped_tool.py")
        dropped.writeText("ID = \"dropped_tool\"\nCOMMANDS = [\"drop\"]\n")

        val listed = store.listModules()
        assertTrue(listed.any { it.config.id == "dropped_tool" && !it.isBuiltin })
        assertFalse(dropped.exists())
        assertTrue(File(pythonDir, "plugins/dropped_tool.py").isFile)

        // Modifying and resetting sdk and builtins restores defaults
        val sdkInit = File(pythonDir, "sdk/__init__.py")
        sdkInit.writeText("# broken")
        assertTrue(store.resetSdk())
        assertFalse(sdkInit.readText().startsWith("# broken"))

        val ping = File(pythonDir, "builtins/ping.py")
        ping.writeText("# modified")
        assertTrue(store.resetBuiltin("ping"))
        assertFalse(ping.readText().startsWith("# modified"))
    }

    @Test
    fun rejectsNullBytesAndReservedBuiltinIdsAndDeletesUserPlugins() {
        val bad = store.installPythonBytes("ID = \"bad\"\u0000".toByteArray(Charsets.UTF_8))
        assertTrue(bad is ModuleInstallResult.Error)

        val reserved = store.installPythonBytes("ID = \"ping\"".toByteArray(Charsets.UTF_8))
        assertTrue(reserved is ModuleInstallResult.Error)

        val ok = store.installPythonBytes("ID = \"temp_mod\"\nCOMMANDS = [\"t\"]".toByteArray(Charsets.UTF_8))
        assertTrue(ok is ModuleInstallResult.Success)
        assertNotNull(store.getModule("temp_mod"))
        assertTrue(runtime.deleteModule("temp_mod", "."))
        assertNull(store.getModule("temp_mod"))
        assertFalse(store.deleteModule("ping"))
    }

    @Test
    fun detectsConflictsAcrossPluginsBuiltinsAndCustomCommands() {
        val conflicts = detectModuleConflicts(
            modules = listOf(
                EffectiveModuleConfig(
                    id = "a",
                    name = "A",
                    version = "1.0.0",
                    author = "",
                    description = "",
                    enabled = true,
                    apps = setOf("com.whatsapp"),
                    triggers = emptyList(),
                    commands = listOf("ping", "custom"),
                    reqs = emptyList()
                )
            ),
            builtInTriggers = setOf(".ping"),
            customTriggers = setOf(".custom"),
            globalPrefix = "."
        )
        assertTrue(conflicts.any { it.source == ConflictSource.BUILT_IN && it.trigger == ".ping" })
        assertTrue(conflicts.any { it.source == ConflictSource.CUSTOM_COMMAND && it.trigger == ".custom" })
    }

    @Test
    fun formatsTriggerMapWithoutPrefixAndRelativePathsWithoutPythonDir() {
        val lines = formatTriggerMapLines(
            listOf(
                ModuleCommandMatch("1", "exec-py", "py", ".py", isBuiltin = true, prefix = ".", suffix = "$"),
                ModuleCommandMatch("2", "now", "now", ".now", isBuiltin = true, prefix = ".", suffix = "$"),
                ModuleCommandMatch("3", "ping", "ping", ".ping", isBuiltin = true, prefix = ".", suffix = null),
                ModuleCommandMatch("4", "my-mod", "ask", ".ask", isBuiltin = false, prefix = ".", suffix = null)
            )
        )
        assertEquals(
            listOf(
                "Trigger [.]:",
                "  builtins: ping",
                "  user: ask (my-mod)",
                "Trigger [.] ... [$]:",
                "  builtins: now, py"
            ),
            lines
        )

        val root = File("/data/user/0/com.anonymousx97.rei.pr1/files/python")
        assertEquals(
            "sdk/__init__.py",
            com.anonymousx97.rei.py.PythonHost.formatRelativePath(root, "${root.path}/sdk/__init__.py")
        )
        assertEquals(
            "AssetFinder/app/sdk/__init__.py",
            com.anonymousx97.rei.py.PythonHost.formatRelativePath(
                root,
                "/data/data/com.anonymousx97.rei.pr1/files/chaquopy/AssetFinder/app/sdk/__init__.py"
            )
        )
    }
}

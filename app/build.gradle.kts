import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

val appVersion = rootProject.file("version.txt").readText().trim().also { v ->
    require(Regex("""^\d+\.\d+\.\d+$""").matches(v)) {
        "Invalid version.txt '$v' — expected MAJOR.MINOR.PATCH (e.g. 1.0.0)"
    }
}

android {
    namespace = "com.anonymousx97.rei"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.anonymousx97.rei"
        minSdk = 24
        targetSdk = 36
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "$appVersion-dev"

        // Ship exactly the locales that exist in res/, and nothing else.
        //
        // Derived from the directory listing on purpose. The previous hand-written
        // `resourceConfigurations` allow-list of 7 locales silently discarded the 43
        // translations contributed in #104 — they sat in the repo, were kept green by CI lint,
        // and never reached a single user, while issue #100 was answered with "Done — Italian
        // added". Deriving the list means a new values-<locale>/ ships the moment it lands, so
        // that failure mode cannot come back.
        //
        // The filter is still worth having: without it AndroidX/Compose contributes its own
        // strings for ~30 further locales that SwiftSlate does not translate, for ~64KB of APK
        // in languages the app cannot actually speak.
        //
        // Deliberately NOT translated (removed in this commit): bn, gu, kn, ml, mr, pa, ta, te,
        // ur, fil. English is an official language in India, Pakistan and the Philippines and is
        // the default for technology there, so native-language phone UI is the exception rather
        // than the norm — especially among users who sideload an APK and paste an API key from
        // an English-only provider console. Hindi is kept as the one Indian language with broad
        // native-UI adoption. Re-add a directory and it ships automatically.
        val locales = file("src/main/res").listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") && it.name != "values-night" }
            .map { it.name.removePrefix("values-") }
        androidResources.localeFilters += (listOf("en") + locales)
    }

    androidResources {
        // Generates <locale-config> from the locales in res/ and references it from the
        // manifest, which is what lets Android 13+ users pick a per-app language in
        // Settings > Apps > SwiftSlate > Language. Without it a heavily localized app is
        // still stuck following the system language.
        generateLocaleConfig = true
    }

    signingConfigs {
        val ksFile = System.getenv("KEYSTORE_FILE")
        val ksPassword = System.getenv("KEYSTORE_PASSWORD")
        val ksAlias = System.getenv("KEY_ALIAS")
        val ksKeyPassword = System.getenv("KEY_PASSWORD")
        if (!ksFile.isNullOrBlank() && !ksPassword.isNullOrBlank() &&
            !ksAlias.isNullOrBlank() && !ksKeyPassword.isNullOrBlank()) {
            create("release") {
                storeFile = file(ksFile)
                storePassword = ksPassword
                keyAlias = ksAlias
                keyPassword = ksKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Installable side by side with a stable release: a different applicationId means
        // Android treats it as a separate app, so testing a pull request never touches the
        // installed stable build, its API keys, its commands or its accessibility setting.
        //
        // Shrunk and non-debuggable like release (a debuggable accessibility service is not
        // something to hand out), but signed with the local debug key so pull requests from
        // forks can build it without access to the release signing secrets.
        //
        // The label and icon are overridden in src/preview/res so the two are told apart on
        // the launcher and in Settings > Accessibility.
        create("preview") {
            initWith(getByName("release"))
            val prSuffix = (project.findProperty("previewAppIdSuffix") as String?)?.trim().orEmpty()
            if (prSuffix.isNotEmpty()) {
                applicationIdSuffix = prSuffix
            }
            val previewLabel = (project.findProperty("previewAppName") as String?)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "Rei Preview"
            resValue("string", "app_name", previewLabel)
            resValue("string", "accessibility_service_label", previewLabel)
            versionNameSuffix = "-preview"
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.jvmArgs(
                "--add-opens=java.base/java.lang=ALL-UNNAMED",
                "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
                "--add-opens=java.base/java.io=ALL-UNNAMED",
                "--add-opens=java.base/java.net=ALL-UNNAMED",
                "--add-opens=java.base/java.nio=ALL-UNNAMED",
                "--add-opens=java.base/java.security=ALL-UNNAMED",
                "--add-opens=java.base/java.text=ALL-UNNAMED",
                "--add-opens=java.base/java.util=ALL-UNNAMED",
                "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED"
            )
        }
    }
    sourceSets {
        getByName("main").resources.directories.add("src/main/python")
    }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/INDEX.LIST",
                "/META-INF/*.kotlin_module",
                "/META-INF/versions/**",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
                "kotlin/**",
                "META-INF/com.android.tools/**",
                "**/__pycache__/**",
                "**/*.pyc"
            )
        }
    }
}

abstract class BundlePythonSourcesTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val pythonDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun bundle() {
        val srcRoot = pythonDir.get().asFile
        val outRoot = outputDir.get().asFile
        outRoot.mkdirs()
        val outZip = File(outRoot, "rei_bundled_py.zip")
        ZipOutputStream(BufferedOutputStream(FileOutputStream(outZip))).use { zos ->
            for (sub in listOf("sdk", "builtins", "adapters")) {
                val dir = File(srcRoot, sub)
                if (!dir.isDirectory) continue
                val files = dir.listFiles().orEmpty()
                    .filter { it.isFile && it.extension == "py" }
                    .sortedBy { it.name }
                for (file in files) {
                    val entry = ZipEntry("$sub/${file.name}").apply { time = 0L }
                    zos.putNextEntry(entry)
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        }
    }
}

androidComponents {
    onVariants { variant ->
        val taskName = "bundlePythonSources${variant.name.replaceFirstChar { it.uppercase() }}"
        val bundleTask = tasks.register<BundlePythonSourcesTask>(taskName) {
            pythonDir.set(layout.projectDirectory.dir("src/main/python"))
        }
        variant.sources.resources?.addGeneratedSourceDirectory(
            bundleTask,
            BundlePythonSourcesTask::outputDir
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

chaquopy {
    defaultConfig {
        version = "3.13"
        pyc {
            // Keep readable .py sources in APK so PythonHost can seed editable
            // copies into filesDir/python/ on first run and on Reset.
            src = false
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.compose.material:material-icons-core")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("androidx.test:core-ktx:1.7.0")
}

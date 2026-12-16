import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val elizaBrowserRoot = rootProject.file("../../../../.eliza/packages/os/android/browser-surface")
val elizaBrowserSources = File(elizaBrowserRoot, "src/main/java")
val elizaBrowserFiles = listOf(
    "BrowserReadingWorld",
    "BrowserPageReading",
    "BrowserEffectWatch",
    "BrowserWebOrigin",
    "BrowserMainFrameGate",
    "BrowserProfilePolicy",
    "BrowserDownloads",
    "BrowserDownloadPolicy",
    "BrowserBlobCapture",
    "BrowserExternalHandoff",
    "BrowserExternalLinkPolicy",
    "BrowserExternalPage",
    "BrowserPageHandoffs",
    "BrowserSitePermissions",
    "BrowserSitePermissionRecord",
    "BrowserSitePrompt",
    "BrowserLoginFields",
    "BrowserFieldOrigin",
    "BrowserAutofillEligibility",
    "BrowserAutofillExtras",
    "BrowserHttpAuthOrigin",
    "BrowserHttpAuthAutofill",
    "BrowserHttpAuthAttempts",
    "BrowserTabHostConfig",
    "BrowserSessionPolicy",
).map { "ai/eliza/plugins/browsersurface/$it.java" }

val stagedElizaBrowser = layout.buildDirectory.dir("staged-src/eliza-browser")
val stageElizaBrowser by tasks.registering(Sync::class) {
    val source = elizaBrowserSources
    val required = elizaBrowserFiles
    from(providers.provider {
        for (name in required) check(source.resolve(name).isFile) {
            "Missing Eliza source $name. Run `pnpm eliza` at the repository root before building Browser."
        }
        source
    }) { include(required) }
    into(stagedElizaBrowser)
}

val alphaBrowserHelpersRoot = rootProject.file("../app/src/main/java")
val alphaBrowserHelperFiles = listOf(
    "ai/alphacompute/alphaphone/browser/SiteSearch.java",
    "ai/alphacompute/alphaphone/browser/BrowserDesktopSite.java",
    "ai/alphacompute/alphaphone/browser/TabNavigation.java",
)
val stagedAlphaBrowserHelpers = layout.buildDirectory.dir("staged-src/alpha-browser-helpers")
val stageAlphaBrowserHelpers by tasks.registering(Sync::class) {
    val source = alphaBrowserHelpersRoot
    val required = alphaBrowserHelperFiles
    from(providers.provider {
        for (name in required) check(source.resolve(name).isFile) {
            "Missing Alpha browser helper $name."
        }
        source
    }) { include(required) }
    into(stagedAlphaBrowserHelpers)
}

abstract class GenerateNativeBrowserControlAssets : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val controlModule: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val pageModules: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val readPage: RegularFileProperty

    @get:OutputDirectory
    abstract val assetsDir: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun generate() {
        val output = assetsDir.get().asFile
        output.mkdirs()
        Files.copy(
            readPage.get().asFile.toPath(),
            File(output, "read-page.js").toPath(),
            StandardCopyOption.REPLACE_EXISTING,
        )
        File(output, "control-channel.js").outputStream().use { stream ->
            execOperations.exec {
                workingDir = controlModule.get().asFile.parentFile
                commandLine(
                    "node",
                    "--input-type=module",
                    "--eval",
                    "import { nativeControlProgram } from './native-control-channel.mjs'; process.stdout.write(nativeControlProgram());",
                )
                standardOutput = stream
            }
        }
    }
}

val generateBrowserControlAssets by tasks.registering(GenerateNativeBrowserControlAssets::class) {
    controlModule.set(File(elizaBrowserRoot, "native-control-channel.mjs"))
    pageModules.from(
        File(elizaBrowserRoot, "../../browser/src/page-command.mjs"),
        File(elizaBrowserRoot, "../../browser/src/page-guidance.mjs"),
    )
    readPage.set(File(elizaBrowserRoot, "resources/read-page.js"))
    assetsDir.set(layout.buildDirectory.dir("generated/browserControlAssets"))
}

android {
    sourceSets.getByName("main").java.srcDir(stagedElizaBrowser)
    sourceSets.getByName("main").java.srcDir(stagedAlphaBrowserHelpers)
    sourceSets.getByName("main").assets.srcDir(generateBrowserControlAssets.map { it.assetsDir })

    namespace = "ai.alphacompute.nativeapp.browser"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.alphacompute.native.browser"
        minSdk = 29
        targetSdk = 36
        versionCode = rootProject.extra["alphaVersionCode"] as Int
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

tasks.named("preBuild") {
    dependsOn(stageElizaBrowser, stageAlphaBrowserHelpers, generateBrowserControlAssets)
}
tasks.withType<JavaCompile>().configureEach {
    dependsOn(stageElizaBrowser, stageAlphaBrowserHelpers)
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    dependsOn(stageElizaBrowser, stageAlphaBrowserHelpers)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":alpha-apps:common"))
    implementation(project(":alpha-ipc"))
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.16.0")

    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.robolectric)
    testImplementation(libs.coroutines.test)
}

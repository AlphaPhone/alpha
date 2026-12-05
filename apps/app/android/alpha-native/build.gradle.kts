import com.android.build.api.dsl.ApplicationExtension
import java.io.File

plugins {
    id("com.android.application") version "8.13.0" apply false
    id("com.android.library") version "8.13.0" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
}

// Shared SDK properties consumed by linked Phase 1 Groovy library modules (e.g. :alpha-ipc).
extra["compileSdkVersion"] = 36
extra["targetSdkVersion"] = 36
extra["minSdkVersion"] = 29
extra["junitVersion"] = "4.13.2"

fun resolveSharedDebugKeystore(projectDir: File): File? {
    val explicit = System.getenv("ALPHA_DEBUG_KEYSTORE")?.trim()
    if (!explicit.isNullOrEmpty()) {
        val candidate = File(explicit)
        if (candidate.isFile) return candidate
    }
    val coreDebug = File(projectDir, "../.android-user/debug.keystore").canonicalFile
    if (coreDebug.isFile) return coreDebug
    val userHomeDebug = File(System.getProperty("user.home"), ".android/debug.keystore")
    if (userHomeDebug.isFile) return userHomeDebug
    return null
}

// Keep linked Phase 1 library build outputs isolated inside alpha-native/build/, and sign all
// native application modules with Alpha's shared debug/release keystore so signature-level
// AGENT_IPC checks against AlphaCore pass identically to thin suite APKs.
subprojects {
    if (project.name in setOf(
            "alpha-ipc",
            "alpha-control",
            "alpha-notifications",
            "alpha-play-bridge",
            "alpha-theme-bridge",
        )
    ) {
        layout.buildDirectory.set(
            rootProject.layout.buildDirectory.dir("linked-modules/${project.name}"),
        )
    }

    plugins.withId("com.android.application") {
        extensions.configure(ApplicationExtension::class.java) {
            val sharedDebugKeystore = resolveSharedDebugKeystore(rootProject.projectDir)
            val releaseStorePath = System.getenv("ELIZAOS_KEYSTORE_PATH")?.trim()
            val hasReleaseKeystore = !releaseStorePath.isNullOrEmpty() && File(releaseStorePath).isFile

            signingConfigs {
                if (sharedDebugKeystore != null) {
                    getByName("debug") {
                        storeFile = sharedDebugKeystore
                        storePassword = "android"
                        keyAlias = "androiddebugkey"
                        keyPassword = "android"
                    }
                }
                if (hasReleaseKeystore) {
                    create("release") {
                        storeFile = File(releaseStorePath!!)
                        storePassword = System.getenv("ELIZAOS_KEYSTORE_PASSWORD")
                        keyAlias = System.getenv("ELIZAOS_KEY_ALIAS")
                        keyPassword = System.getenv("ELIZAOS_KEY_PASSWORD")
                    }
                }
            }

            buildTypes {
                getByName("debug") {
                    if (sharedDebugKeystore != null) {
                        signingConfig = signingConfigs.getByName("debug")
                    }
                }
                getByName("release") {
                    if (hasReleaseKeystore) {
                        signingConfig = signingConfigs.getByName("release")
                    }
                }
            }
        }
    }
}

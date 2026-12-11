import com.android.build.api.dsl.ApplicationExtension
import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.Project

plugins {
    id("com.android.application") version "8.13.0" apply false
    id("com.android.library") version "8.13.0" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
}

fun resolveAlphaVersionCode(project: Project): Int {
    val candidates = listOf(
        "alphaVersionCode" to project.findProperty("alphaVersionCode")?.toString(),
        "ALPHA_VERSION_CODE" to System.getenv("ALPHA_VERSION_CODE"),
        "ELIZAOS_VERSION_CODE" to System.getenv("ELIZAOS_VERSION_CODE"),
    )
    val selected = candidates.firstOrNull { !it.second.isNullOrBlank() } ?: return 1
    val raw = selected.second!!.trim()
    val parsed = raw.toIntOrNull()
    if (!raw.matches(Regex("^[1-9][0-9]*$")) || parsed == null || parsed < 1 || parsed > 2_100_000_000) {
        throw GradleException("${selected.first} must be a positive integer between 1 and 2100000000 (got: $raw)")
    }
    return parsed
}

// Shared SDK properties consumed by linked Phase 1 Groovy library modules (e.g. :alpha-ipc).
extra["compileSdkVersion"] = 36
extra["targetSdkVersion"] = 36
extra["minSdkVersion"] = 29
extra["junitVersion"] = "4.13.2"
extra["alphaVersionCode"] = resolveAlphaVersionCode(rootProject)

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

// Keep linked Phase 1 library build outputs isolated inside alpha-native/build/.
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
            val releaseStorePath = System.getenv("ELIZAOS_KEYSTORE_PATH")?.trim().orEmpty()
            val releaseStorePassword = System.getenv("ELIZAOS_KEYSTORE_PASSWORD")?.trim().orEmpty()
            val releaseKeyAlias = System.getenv("ELIZAOS_KEY_ALIAS")?.trim().orEmpty()
            val releaseKeyPassword = System.getenv("ELIZAOS_KEY_PASSWORD")?.trim().orEmpty()
            val anyReleaseSigningEnv = listOf(
                releaseStorePath,
                releaseStorePassword,
                releaseKeyAlias,
                releaseKeyPassword,
            ).any { it.isNotEmpty() }
            if (anyReleaseSigningEnv) {
                val missing = mutableListOf<String>()
                if (releaseStorePath.isEmpty()) missing += "ELIZAOS_KEYSTORE_PATH"
                if (releaseStorePassword.isEmpty()) missing += "ELIZAOS_KEYSTORE_PASSWORD"
                if (releaseKeyAlias.isEmpty()) missing += "ELIZAOS_KEY_ALIAS"
                if (releaseKeyPassword.isEmpty()) missing += "ELIZAOS_KEY_PASSWORD"
                if (missing.isNotEmpty()) {
                    throw GradleException(
                        "Incomplete release signing config; missing: ${missing.joinToString(", ")}",
                    )
                }
                if (!File(releaseStorePath).isFile) {
                    throw GradleException("ELIZAOS_KEYSTORE_PATH does not exist: $releaseStorePath")
                }
            }
            val hasReleaseKeystore = anyReleaseSigningEnv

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
                        storeFile = File(releaseStorePath)
                        storePassword = releaseStorePassword
                        keyAlias = releaseKeyAlias
                        keyPassword = releaseKeyPassword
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

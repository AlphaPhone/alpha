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
}

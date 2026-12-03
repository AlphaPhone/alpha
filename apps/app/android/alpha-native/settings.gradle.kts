pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "alpha-native"

// Core native design system, IPC client, and Seeker/AOSP OS Settings APK
include(":native-ui")
include(":native-ipc")
include(":alpha-os-settings")

// Pure native Ask Alpha System Bottom Sheet & Phone Use Live HUD overlay APK
include(":alpha-overlay")

// 4 flagship pure native Kotlin + Compose Material 3 apps + shared transport/theme base
include(
    ":alpha-apps:common",
    ":alpha-apps:assistant",
    ":alpha-apps:phone",
    ":alpha-apps:messages",
    ":alpha-apps:notes",
)

// Phase 1 pure Android OS libraries (zero Capacitor/WebView dependencies)
include(":alpha-ipc")
project(":alpha-ipc").projectDir = file("../alpha-ipc")

include(":alpha-control")
project(":alpha-control").projectDir = file("../alpha-control")

include(":alpha-notifications")
project(":alpha-notifications").projectDir = file("../alpha-notifications")

include(":alpha-play-bridge")
project(":alpha-play-bridge").projectDir = file("bridge-play")

include(":alpha-theme-bridge")
project(":alpha-theme-bridge").projectDir = file("bridge-theme")

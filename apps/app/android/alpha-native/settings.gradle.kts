pluginManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "alpha-native"

// Core native design system
include(":native-ui")

// Pure native Ask Alpha System Bottom Sheet & Phone Use Live HUD overlay APK
include(":alpha-overlay")

// Pure native Kotlin + Compose Material 3 apps + shared transport/theme base
include(
    ":alpha-apps:common",
    ":alpha-apps:chat-kit",
    ":alpha-apps:assistant",
    ":alpha-apps:phone",
    ":alpha-apps:messages",
    ":alpha-apps:notes",
    ":alpha-apps:camera",
    ":alpha-apps:photos",
    ":alpha-apps:files",
    ":alpha-apps:reminders",
    ":alpha-apps:inbox",
    ":alpha-apps:workflows",
    ":alpha-apps:contacts",
    ":alpha-apps:calendar",
    ":alpha-apps:clock",
    ":alpha-apps:telegram",
    ":alpha-apps:slack",
    ":alpha-apps:signal",
    ":alpha-apps:browser",
    ":alpha-apps:maps",
    ":alpha-apps:wallet",
)

include(":alpha-ipc")
project(":alpha-ipc").projectDir = file("../alpha-ipc")

// Phase 1 pure Android OS bridges & Settings APK (auto-included once Control v2 + Phase 1
// bridges from Slices 2-3 are present beside alpha-native/, keeping Slice 1 standalone on develop).
val hasPhase1Bridges =
    file("../alpha-notifications").isDirectory &&
        file("../alpha-play-bridge").isDirectory &&
        file("../alpha-theme-bridge").isDirectory &&
        file("../alpha-control/src/main/java/ai/alphacompute/control/ReversibleProfileController.java").isFile

if (hasPhase1Bridges) {
    include(":native-ipc")
    include(":alpha-os-settings")

    include(":alpha-control")
    project(":alpha-control").projectDir = file("../alpha-control")

    include(":alpha-notifications")
    project(":alpha-notifications").projectDir = file("../alpha-notifications")

    include(":alpha-play-bridge")
    project(":alpha-play-bridge").projectDir = file("bridge-play")

    include(":alpha-theme-bridge")
    project(":alpha-theme-bridge").projectDir = file("bridge-theme")
}

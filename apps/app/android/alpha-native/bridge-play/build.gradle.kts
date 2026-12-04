plugins {
    id("com.android.library")
}

val stagedMainDir = layout.buildDirectory.dir("staged-src/main/java")
val stagedTestDir = layout.buildDirectory.dir("staged-src/test/java")

// Stage Phase 1's pure Java AlphaPlayBridge + SandboxedPlayPolicy (and unit tests)
// inside alpha-native/build/ excluding only the Capacitor wrapper plugin.
val syncPureBridgeMain by tasks.registering(Sync::class) {
    from("../../alpha-play-bridge/src/main/java") {
        exclude("**/AlphaPlayBridgePlugin.java")
    }
    into(stagedMainDir)
}

val syncPureBridgeTest by tasks.registering(Sync::class) {
    from("../../alpha-play-bridge/src/test/java") {
        exclude("**/*PluginTest.java")
    }
    into(stagedTestDir)
}

android {
    namespace = "ai.alphacompute.playbridge"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
        consumerProguardFiles("../../alpha-play-bridge/consumer-rules.pro")
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("../../alpha-play-bridge/src/main/AndroidManifest.xml")
            java.setSrcDirs(listOf(stagedMainDir))
        }
        getByName("test") {
            java.setSrcDirs(listOf(stagedTestDir))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

tasks.named("preBuild") {
    dependsOn(syncPureBridgeMain, syncPureBridgeTest)
}

tasks.withType<JavaCompile>().configureEach {
    dependsOn(syncPureBridgeMain, syncPureBridgeTest)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

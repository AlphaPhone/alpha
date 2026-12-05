plugins {
    id("com.android.library")
}

val stagedMainDir = layout.buildDirectory.dir("staged-src/main/java")
val stagedTestDir = layout.buildDirectory.dir("staged-src/test/java")

// Stage Phase 1's pure Java AlphaThemeBridge + AlphaThemeCatalog (and unit tests)
// inside alpha-native/build/ excluding only the Capacitor wrapper plugin.
val syncPureBridgeMain by tasks.registering(Sync::class) {
    from("../../alpha-theme-bridge/src/main/java") {
        exclude("**/AlphaThemeBridgePlugin.java")
    }
    into(stagedMainDir)
}

val syncPureBridgeTest by tasks.registering(Sync::class) {
    from("../../alpha-theme-bridge/src/test/java") {
        exclude("**/*PluginTest.java")
    }
    into(stagedTestDir)
}

android {
    namespace = "ai.alphacompute.themebridge"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
        consumerProguardFiles("../../alpha-theme-bridge/consumer-rules.pro")
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("../../alpha-theme-bridge/src/main/AndroidManifest.xml")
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

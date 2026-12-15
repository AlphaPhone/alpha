plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val storageSources = rootProject.file("../../../../.eliza/packages/os/android/filesystem/src/main/java")
val browser = "ai/eliza/plugins/filesystem/browser/StorageBrowser.java"
val stagedStorage = layout.buildDirectory.dir("staged-src/files")
val stageStorage by tasks.registering(Sync::class) {
    val source = storageSources
    val required = listOf(browser)
    from(providers.provider {
        for (name in required) check(source.resolve(name).isFile) {
            "Missing Eliza source $name. Run `pnpm eliza` at the repository root before building Files."
        }
        source
    }) { include(required) }
    into(stagedStorage)
}

android {
    sourceSets.getByName("main").java.srcDir(stagedStorage)
    namespace = "ai.alphacompute.nativeapp.files"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.alphacompute.native.files"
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

tasks.named("preBuild") { dependsOn(stageStorage) }
tasks.withType<JavaCompile>().configureEach { dependsOn(stageStorage) }

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":alpha-apps:common"))
    implementation(project(":alpha-ipc"))
    implementation(project(":alpha-notifications"))

    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.robolectric)
    testImplementation(libs.coroutines.test)
}

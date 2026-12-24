plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val codecSource = rootProject.file("../../../../.eliza/packages/os/android/messages/src/main/java")
val messagingSources = listOf("MmsPdu", "ReviewedSmsSendCore", "SmsSendJournal")
    .map { "ai/eliza/plugins/messages/$it.java" }
val stagedMmsDir = layout.buildDirectory.dir("staged-src/mms")
val stageMmsCodec by tasks.registering(Sync::class) {
    val source = codecSource
    val required = messagingSources
    from(providers.provider {
        for (name in required) check(source.resolve(name).isFile) {
            "Missing Eliza source $name. Run `pnpm eliza` at the repository root before building Messages."
        }
        source
    }) { include(required) }
    into(stagedMmsDir)
}

android {
    sourceSets.getByName("main").java.srcDir(stagedMmsDir)
    namespace = "ai.alphacompute.nativeapp.messages"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.alphacompute.native.messages"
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

tasks.named("preBuild") { dependsOn(stageMmsCodec) }
tasks.withType<JavaCompile>().configureEach { dependsOn(stageMmsCodec) }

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
    testImplementation(libs.robolectric)
    testImplementation(libs.json)
    testImplementation(libs.coroutines.test)
}

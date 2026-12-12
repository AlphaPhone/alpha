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
    from(codecSource) { include(messagingSources) }
    into(stagedMmsDir)
    messagingSources.forEach { inputs.file(codecSource.resolve(it)).withPathSensitivity(PathSensitivity.RELATIVE) }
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

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

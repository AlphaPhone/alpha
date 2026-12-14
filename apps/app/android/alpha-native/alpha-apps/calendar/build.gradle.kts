plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val calendarSource = rootProject.file("../../../../.eliza/packages/os/android/calendar/src/main/java")
val guardSources = listOf(
    "ai/eliza/plugins/calendar/CalendarEventGuard.java",
    "ai/eliza/plugins/calendar/read/CalendarSourceIdentity.java",
    "ai/eliza/plugins/calendar/read/SelectedCalendarReader.java",
)
val stagedGuards = layout.buildDirectory.dir("staged-src/calendar")
val stageCalendarGuards by tasks.registering(Sync::class) {
    val source = calendarSource
    val required = guardSources
    from(providers.provider {
        for (name in required) check(source.resolve(name).isFile) {
            "Missing Eliza source $name. Run `pnpm eliza` at the repository root before building Calendar."
        }
        source
    }) { include(required) }
    into(stagedGuards)
}

android {
    sourceSets.getByName("main").java.srcDir(stagedGuards)
    namespace = "ai.alphacompute.nativeapp.calendar"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.alphacompute.native.calendar"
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
        unitTests.all {
            it.systemProperty(
                "robolectric.dependency.repo.url",
                "https://maven-central.storage-download.googleapis.com/maven2",
            )
        }
    }
}

tasks.named("preBuild") { dependsOn(stageCalendarGuards) }
tasks.withType<JavaCompile>().configureEach { dependsOn(stageCalendarGuards) }

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":alpha-apps:common"))
    implementation(project(":alpha-ipc"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

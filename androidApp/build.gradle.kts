import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import hyunh.artemis.buildlogic.CheckReleaseExcludesArtemis
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    // Room's annotation processor for the database scenarios.
    alias(libs.plugins.ksp)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}
dependencies {
    // Artemis is debug-only. debug gets the SDK, and release gets the no-op with the same public API.
    // App code is the same in both build types, and the release output contains no collection code or its dependencies.
    debugImplementation(project(":artemis-sdk"))
    releaseImplementation(project(":artemis-sdk-noop"))

    // Align release with the coroutines version pulled in by the SDK (debug only). Otherwise only debug moves to a
    // coroutines version higher than the one Compose picked, and debug and release run on different coroutines.
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.activity.compose)

    // Network scenarios. Starts a local HTTP server (MockWebServer) inside the app and sends requests with OkHttp.
    // Uses the latest OkHttp like a user app would. The SDK is compiled against the minimum version.
    implementation(libs.okhttp.latest)
    implementation(libs.okhttp.mockwebserver.latest)

    // Storage scenarios. Room (with an app-bundled SQLite for one database) and DataStore, used like a user app would.
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.sqlite.bundled)
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    // Android modules specify kotlin-test-junit directly (see the comment in artemis-sdk).
    testImplementation(libs.kotlin.test.junit)
}

android {
    namespace = "hyunh.artemis"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "hyunh.artemis"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        // Read the package name and version shown on screen from build-time values.
        buildConfig = true
    }
}
val checkReleaseExcludesArtemis = tasks.register<CheckReleaseExcludesArtemis>("checkReleaseExcludesArtemis") {
    group = "verification"
    description = "Checks that the release output contains no Artemis collection code or its dependencies."
    forbiddenPrefixes.set(
        listOf(
            "hyunh/artemis/sdk/internal/",
            "hyunh/artemis/proto/",
            "hyunh/artemis/core/",
            "com/google/protobuf/",
        ),
    )
    requiredClass.set("hyunh/artemis/MainActivity.class")
    artemisPrefix.set("hyunh/artemis/sdk/")
    // Provisional target of NFR-ISO-02 (under 50KB).
    maxArtemisBytes.set(50L * 1024)
    report.set(layout.buildDirectory.file("reports/checkReleaseExcludesArtemis.txt"))
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.artifacts.forScope(ScopedArtifacts.Scope.ALL)
            .use(checkReleaseExcludesArtemis)
            .toGet(
                ScopedArtifact.CLASSES,
                CheckReleaseExcludesArtemis::allJars,
                CheckReleaseExcludesArtemis::allDirectories,
            )
    }
}

tasks.named("check") {
    dependsOn(checkReleaseExcludesArtemis)
}

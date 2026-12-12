import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import java.util.zip.ZipFile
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
/**
 * Checks that the release output contains no Artemis collection code and none of its dependencies.
 *
 * release gets the no-op, so public API classes in the `hyunh.artemis.sdk` package are allowed. All of the SDK's
 * working code lives in `hyunh.artemis.sdk.internal`, so the check is that this package and core, proto and protobuf
 * are absent.
 *
 * It scans all release classes (app code + every dependency) right before dexing, which matches what goes into the
 * APK. No APK is packaged, so it is cheap enough to include in `check`. The goal is to catch leaks such as attaching
 * the SDK with `implementation` by mistake.
 *
 * The same class list is used to measure the size Artemis adds to release (NFR-ISO-02). The task fails if the total
 * uncompressed `.class` size of classes under [artemisPrefix] (the no-op's public API) exceeds [maxArtemisBytes]. In
 * the APK they are dexed and compressed, so the actual increase is smaller; this is a conservative limit. The only
 * thing the no-op pulls in is kotlin-stdlib, which a Kotlin app already has, so it is not counted. Any other pulled-in
 * dependency shows up in the forbidden prefix check above or in the public API match check.
 */
abstract class CheckReleaseExcludesArtemis : DefaultTask() {
    @get:Classpath
    abstract val allJars: ListProperty<RegularFile>

    @get:Classpath
    abstract val allDirectories: ListProperty<Directory>

    /** Path prefixes of classes that must not be in release. */
    @get:Input
    abstract val forbiddenPrefixes: ListProperty<String>

    /** Path prefix of the Artemis classes that remain in release (the no-op's public API). Their size is measured. */
    @get:Input
    abstract val artemisPrefix: Property<String>

    /** Upper limit, in bytes, of the total size of classes under [artemisPrefix]. */
    @get:Input
    abstract val maxArtemisBytes: Property<Long>

    /** An app class that must be present, so the check cannot pass by seeing nothing when its input is empty. */
    @get:Input
    abstract val requiredClass: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun run() {
        val classes = mutableListOf<Pair<String, String>>() // class path to source
        val sizes = mutableMapOf<String, Long>() // class path to uncompressed size
        allJars.get().forEach { jar ->
            ZipFile(jar.asFile).use { zip ->
                zip.entries().asSequence()
                    .filter { it.name.endsWith(".class") }
                    .forEach {
                        classes += it.name to jar.asFile.name
                        sizes[it.name] = it.size
                    }
            }
        }
        allDirectories.get().forEach { dir ->
            val root = dir.asFile
            root.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.forEach {
                val path = it.relativeTo(root).invariantSeparatorsPath
                classes += path to root.path
                sizes[path] = it.length()
            }
        }

        if (classes.none { it.first == requiredClass.get() }) {
            throw GradleException(
                "${requiredClass.get()} not found among release classes. The check input may be wired incorrectly.",
            )
        }

        val leaked = forbiddenPrefixes.get().associateWith { prefix ->
            classes.filter { it.first.startsWith(prefix) }
        }.filterValues { it.isNotEmpty() }

        if (leaked.isNotEmpty()) {
            val detail = leaked.entries.joinToString("\n") { (prefix, found) ->
                val sources = found.map { it.second }.distinct().joinToString(", ")
                "  $prefix — ${found.size} classes (from: $sources), e.g. ${found.first().first}"
            }
            throw GradleException("The release output contains Artemis classes:\n$detail")
        }

        val artemis = sizes.filterKeys { it.startsWith(artemisPrefix.get()) }
        val artemisBytes = artemis.values.sum()
        if (artemis.isEmpty()) {
            throw GradleException("No classes under ${artemisPrefix.get()} found among release classes. The no-op is not attached or the prefix is wrong.")
        }
        if (artemisBytes > maxArtemisBytes.get()) {
            val largest = artemis.entries.sortedByDescending { it.value }.take(5).joinToString { "${it.key} ${it.value}B" }
            throw GradleException(
                "Artemis classes add ${artemisBytes} bytes to release, over the limit of ${maxArtemisBytes.get()} bytes (NFR-ISO-02). Largest: $largest",
            )
        }

        report.get().asFile.writeText(
            "Checked ${classes.size} classes, no forbidden prefixes\n" +
                "${artemis.size} Artemis classes, ${artemisBytes} bytes (limit ${maxArtemisBytes.get()} bytes, uncompressed .class)\n",
        )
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

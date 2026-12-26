plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.maven.publish)
}

android {
    namespace = "hyunh.artemis.sdk"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
        // AGP defaults this to our compileSdk, which would force user apps onto the same compileSdk. The public API uses
        // no Android types, so require nothing beyond minSdk.
        aarMetadata {
            minCompileSdk = libs.versions.android.minSdk.get().toInt()
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.all {
            // Run each test class in a fresh JVM. Some tests check that the SDK uses no global threads, and the
            // end-to-end tests also run Host code (which uses Dispatchers.IO), which would taint that check in a shared JVM.
            it.forkEvery = 1
            // A test reads and checks the manifest directly. Without declaring it as an input, a change to the
            // manifest alone would skip the tests with cached results.
            it.inputs.file("src/main/AndroidManifest.xml")
                .withPathSensitivity(PathSensitivity.RELATIVE)
                .withPropertyName("sdkManifest")
            // Performance measurement tests run only with `-Partemis.benchmark=true`, because timings vary with the
            // environment and cannot decide pass or fail of the verification command.
            it.systemProperty("artemis.benchmark", providers.gradleProperty("artemis.benchmark").getOrElse("false"))
            // Probe tests that attach to a real device run only with `-Partemis.device=true`. They are kept out of the
            // verification command, which must decide without a device.
            val deviceProbe = providers.gradleProperty("artemis.device").getOrElse("false")
            it.systemProperty("artemis.device", deviceProbe)
            // Whether the probe also turns on and reads the Composition tree (restarting the app on the way).
            it.systemProperty("artemis.device.composition", providers.gradleProperty("artemis.device.composition").getOrElse("false"))
            // Texts of the elements the probe taps, in turn, before capturing (to open other screens).
            it.systemProperty("artemis.device.tap", providers.gradleProperty("artemis.device.tap").getOrElse(""))
            // Which database checks the database probe runs, comma-separated (all when empty).
            it.systemProperty("artemis.device.database", providers.gradleProperty("artemis.device.database").getOrElse(""))
            // Where real-device probe results (screenshots, etc.) are written.
            it.systemProperty("artemis.device.out", layout.buildDirectory.dir("layout-probe").get().asFile.path)
            // Device state is not captured as an input, so previous results are not reused when probing.
            it.outputs.upToDateWhen { deviceProbe != "true" }
            it.outputs.doNotCacheIf("real-device probe") { deviceProbe == "true" }
        }
    }
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    // Protocol types are used only inside the SDK. `implementation` keeps them off the user app's compile classpath.
    implementation(project(":artemis-proto"))

    // The interceptor uses OkHttp types in its public API. As compileOnly, it uses whatever OkHttp version the user app
    // already has, and the SDK never bumps the user app's OkHttp version. The version compiled against is the
    // minimum supported.
    compileOnly(libs.okhttp.min)

    // Layout capture reads Compose semantics. As compileOnly, apps without Compose are detected at runtime and skipped,
    // and apps with Compose use their own Compose version. The version compiled against is the minimum supported.
    compileOnly(libs.androidx.compose.ui.min)

    // Databases the app opened with its bundled SQLite are read with that same native copy; another copy in the same
    // process would damage them. As compileOnly, the app's own copy is used and only when the app already loaded it.
    // The version compiled against is the minimum supported.
    compileOnly(libs.androidx.sqlite.bundled.min)

    // In Android modules kotlin-test resolves to the default variant without a framework, so kotlin-test-junit is
    // specified directly. JUnit4 comes along with it.
    testImplementation(libs.kotlin.test.junit)
    // Tests walk fake compositions through the tooling interfaces of the minimum supported Compose runtime.
    testImplementation(libs.androidx.compose.runtime.min)
    // Checks that the interceptor compiled against the minimum version works with the latest OkHttp.
    testImplementation(libs.okhttp.latest)
    testImplementation(libs.okhttp.mockwebserver.latest)

    // End-to-end tests: attach the real Host connection loop (ConnectionController, TcpConnector) to the SDK server.
    // The SDK server is internal to this module, so the tests live here.
    testImplementation(project(":desktopApp"))
}

/** Generates the SDK version constant from VERSION_NAME in gradle.properties, so the version is written in one place. */
abstract class GenerateSdkVersion : DefaultTask() {
    @get:Input
    abstract val version: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val file = outputDir.get().file("hyunh/artemis/sdk/internal/Version.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            |// Generated from VERSION_NAME in gradle.properties. Do not edit.
            |package hyunh.artemis.sdk.internal
            |
            |internal const val SDK_VERSION = "${version.get()}"
            |""".trimMargin(),
        )
    }
}

val generateSdkVersion by tasks.registering(GenerateSdkVersion::class) {
    version.set(providers.gradleProperty("VERSION_NAME"))
    outputDir.set(layout.buildDirectory.dir("generated/source/sdkVersion"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.kotlin?.addGeneratedSourceDirectory(generateSdkVersion, GenerateSdkVersion::outputDir)
    }
}

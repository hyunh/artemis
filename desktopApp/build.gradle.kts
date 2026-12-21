import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

dependencies {
    implementation(project(":artemis-proto"))
    implementation(libs.ktor.network)

    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.swing)

    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
}

/** Generates the Host version constant from VERSION_NAME in gradle.properties, so the version is written in one place. */
abstract class GenerateHostVersion : DefaultTask() {
    @get:Input
    abstract val version: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val file = outputDir.get().file("hyunh/artemis/Version.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            |// Generated from VERSION_NAME in gradle.properties. Do not edit.
            |package hyunh.artemis
            |
            |const val HOST_VERSION = "${version.get()}"
            |""".trimMargin(),
        )
    }
}

val generateHostVersion by tasks.registering(GenerateHostVersion::class) {
    version.set(providers.gradleProperty("VERSION_NAME"))
    outputDir.set(layout.buildDirectory.dir("generated/source/hostVersion"))
}

kotlin {
    sourceSets.main {
        kotlin.srcDir(generateHostVersion)
    }
}

/**
 * Checks that THIRD_PARTY_NOTICES.txt covers everything packaged into the Host app, so a dependency cannot be added,
 * removed or replaced without its license notice.
 *
 * - Every library on the runtime classpath is listed by its coordinates, and nothing else is
 * - The notices of the native code inside Skiko were collected for the packaged Skiko version. Upgrading Skiko may change
 *   that code, so the notices must be reviewed again
 * - The packaged Java runtime is the one described, and its offer of source code is packaged with it
 */
abstract class CheckThirdPartyNotices : DefaultTask() {
    /** `group:name:version` of the libraries packaged into the app. */
    @get:Input
    abstract val libraries: SetProperty<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val notices: RegularFileProperty

    /** The `release` file of the JDK whose runtime is packaged. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jdkRelease: RegularFileProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val packagedLicenses: DirectoryProperty

    @get:Input
    abstract val packagedFiles: SetProperty<String>

    @TaskAction
    fun check() {
        val lines = notices.get().asFile.readLines()
        val listed = lines.mapNotNull { Regex("""^  ([\w.-]+:[\w.*-]+)$""").find(it)?.groupValues?.get(1) }.toSet()
        // The Skiko runtime has one artifact for each OS. They are listed as one.
        val packaged = libraries.get().map {
            it.substringBeforeLast(':').replace(Regex("skiko-awt-runtime-.+"), "skiko-awt-runtime-*")
        }.toSet()
        val skiko = libraries.get().single { it.startsWith("org.jetbrains.skiko:skiko-awt:") }.substringAfterLast(':')
        val release = jdkRelease.get().asFile.readLines().filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=').trim('"') }
        val expectedLines = listOf(
            "Skiko version: $skiko",
            "Java runtime: ${release["IMPLEMENTOR"]}, Java ${release["JAVA_VERSION"]?.substringBefore('.')}",
        )

        val failures = buildList {
            (packaged - listed).sorted().forEach { add("Packaged but not listed: $it") }
            (listed - packaged).sorted().forEach { add("Listed but not packaged: $it") }
            expectedLines.filter { it !in lines }.forEach { add("Missing line (review the notices of that component): $it") }
            packagedFiles.get().sorted().map { packagedLicenses.file(it).get().asFile }.filterNot { it.isFile && it.length() > 0 }
                .forEach { add("Not packaged into the app: ${it.name}") }
        }
        if (failures.isNotEmpty()) {
            throw GradleException("THIRD_PARTY_NOTICES.txt does not match the Host app:\n" + failures.joinToString("\n") { "  $it" })
        }
    }
}

// The JDK running Gradle, whose runtime is packaged into the app.
val packagedJdk = file(compose.desktop.application.javaHome)

/**
 * Collects the license files packaged into the app. The readme of the JDK is copied rather than quoted in the notices: it
 * holds the vendor's offer of the runtime's source code, with a code that differs for each OS and JDK update.
 */
val hostLicenses by tasks.registering(Sync::class) {
    from(rootProject.file("LICENSE")) { rename { "LICENSE.txt" } }
    from(rootProject.file("THIRD_PARTY_NOTICES.txt"))
    from(packagedJdk.resolve("readme.txt")) { rename { "JAVA_RUNTIME_README.txt" } }
    from(packagedJdk.resolve("DISCLAIMER")) { rename { "JAVA_RUNTIME_DISCLAIMER.txt" } }
    // Files under `common` are packaged on every OS, into the app's `resources` folder.
    into(layout.buildDirectory.dir("hostResources/common/licenses"))
}

val checkThirdPartyNotices by tasks.registering(CheckThirdPartyNotices::class) {
    group = "verification"
    description = "Checks that the third-party notices cover everything packaged into the Host app."
    libraries.set(
        configurations.runtimeClasspath.flatMap { it.incoming.artifacts.resolvedArtifacts }.map { artifacts ->
            artifacts.mapNotNull { it.id.componentIdentifier as? ModuleComponentIdentifier }
                .map { "${it.group}:${it.module}:${it.version}" }
        },
    )
    notices.set(rootProject.file("THIRD_PARTY_NOTICES.txt"))
    jdkRelease.set(packagedJdk.resolve("release"))
    packagedLicenses.set(layout.dir(hostLicenses.map { it.destinationDir }))
    packagedFiles.set(setOf("LICENSE.txt", "THIRD_PARTY_NOTICES.txt", "JAVA_RUNTIME_README.txt", "JAVA_RUNTIME_DISCLAIMER.txt"))
}

tasks.named("check") { dependsOn(checkThirdPartyNotices) }

// The Compose plugin does not track the app resources as an input of packaging, so without this an app built earlier would
// keep its old license files.
tasks.withType<AbstractJPackageTask>().configureEach {
    inputs.files(hostLicenses).withPropertyName("hostLicenses").withPathSensitivity(PathSensitivity.RELATIVE)
}

compose.desktop {
    application {
        mainClass = "hyunh.artemis.MainKt"

        nativeDistributions {
            // Each installer can only be built on its own OS. Release builds run on each OS from a release tag.
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Artemis"
            // Same version as the SDK, without a pre-release suffix: installers take only numbers (MAJOR.MINOR.PATCH),
            // and macOS requires a major version above 0. The Host shows the full version.
            packageVersion = providers.gradleProperty("VERSION_NAME").get().substringBefore('-')
            description = "Inspect the network traffic, layouts, databases and preferences of Android debug builds"
            vendor = "Hyunhae Lee"
            copyright = "Copyright (c) 2026 Hyunhae Lee. MIT License."
            licenseFile.set(rootProject.file("LICENSE"))
            appResourcesRootDir.set(layout.dir(hostLicenses.map { it.destinationDir.parentFile.parentFile }))
            // JDK modules the Host needs beyond java.base (from `suggestRuntimeModules`).
            modules("java.instrument", "java.management", "jdk.unsupported")

            // Drawn from icons/artemis.svg (artemis-small.svg for small sizes). Without these the Compose plugin packages
            // its default icon, the Kotlin logo.
            macOS {
                iconFile.set(project.file("icons/artemis.icns"))
                bundleID = "io.github.hyunh.artemis"
            }
            windows {
                iconFile.set(project.file("icons/artemis.ico"))
                menu = true
                shortcut = true
                // Fixed so that installing a newer version upgrades the installed one. Never change it.
                upgradeUuid = "EC10E599-2810-4BD1-A427-F9A97DBD6F70"
            }
            linux {
                iconFile.set(project.file("icons/artemis.png"))
                packageName = "artemis"
                shortcut = true
            }
        }
    }
}
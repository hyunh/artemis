import org.jetbrains.compose.desktop.application.dsl.TargetFormat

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
            description = "Inspect the network traffic and layouts of Android debug builds"
            vendor = "Hyunhae Lee"
            copyright = "Copyright (c) 2026 Hyunhae Lee. MIT License."
            licenseFile.set(rootProject.file("LICENSE"))
            // JDK modules the Host needs beyond java.base (from `suggestRuntimeModules`).
            modules("java.instrument", "java.management", "jdk.unsupported")

            macOS {
                bundleID = "io.github.hyunh.artemis"
            }
            windows {
                menu = true
                shortcut = true
                // Fixed so that installing a newer version upgrades the installed one. Never change it.
                upgradeUuid = "EC10E599-2810-4BD1-A427-F9A97DBD6F70"
            }
            linux {
                packageName = "artemis"
                shortcut = true
            }
        }
    }
}
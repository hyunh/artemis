package hyunh.artemis.buildlogic

import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.publish.PublishingExtension
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.KotlinBaseExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

/**
 * A module published to Maven Central (artemis-core, artemis-proto, artemis-sdk, artemis-sdk-noop). Apply it after the
 * module's Kotlin or Android plugin. Coordinates and POM metadata come from gradle.properties.
 *
 * - The module is compiled with the language and API version of the lowest supported user Kotlin and declares that
 *   kotlin-stdlib, so a user app on a supported Kotlin can compile against it and keeps its own kotlin-stdlib.
 * - Uploading to Maven Central is done by hand (`publishToMavenCentral`). Publications are signed only when a signing
 *   key is configured, so they can be published to the local `staging` repository without one to inspect them.
 */
class PublishConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.vanniktech.maven.publish")

        val consumerKotlin = libs.version("kotlin.consumer.min")
        val consumerLanguage = KotlinVersion.fromVersion(consumerKotlin.substringBeforeLast('.'))
        tasks.withType<KotlinCompilationTask<*>>().configureEach {
            compilerOptions {
                languageVersion.set(consumerLanguage)
                apiVersion.set(consumerLanguage)
            }
        }
        extensions.configure<KotlinBaseExtension>("kotlin") {
            coreLibrariesVersion = consumerKotlin
        }

        extensions.configure<MavenPublishBaseExtension> {
            publishToMavenCentral()
            if (providers.gradleProperty("signingInMemoryKey").isPresent) signAllPublications()
            // Android libraries publish only the release variant. The javadoc jar is empty: the Dokka run built into AGP
            // fails on sealed classes ("PermittedSubclasses requires ASM9"), and Maven Central accepts an empty one.
            pluginManager.withPlugin("com.android.library") {
                configure(AndroidSingleVariantLibrary(JavadocJar.Empty(), SourcesJar.Sources(), "release"))
            }
        }
        extensions.configure<PublishingExtension> {
            repositories {
                maven {
                    name = "staging"
                    url = uri(rootProject.layout.buildDirectory.dir("staging-repo"))
                }
            }
        }
    }
}

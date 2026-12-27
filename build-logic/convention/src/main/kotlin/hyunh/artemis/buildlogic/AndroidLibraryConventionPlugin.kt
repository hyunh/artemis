package hyunh.artemis.buildlogic

import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/** The Android libraries users add to their apps: artemis-sdk and artemis-sdk-noop, which must stay alike. */
class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")
        val minSdk = libs.version("android.minSdk").toInt()

        extensions.configure<LibraryExtension> {
            compileSdk = libs.version("android.compileSdk").toInt()
            defaultConfig.minSdk = minSdk
            // AGP defaults this to our compileSdk, which would force user apps onto the same compileSdk. The public API
            // uses no Android types, so require nothing beyond minSdk.
            defaultConfig.aarMetadata.minCompileSdk = minSdk
            compileOptions.sourceCompatibility = JavaVersion.VERSION_17
            compileOptions.targetCompatibility = JavaVersion.VERSION_17
        }
        extensions.configure<KotlinAndroidProjectExtension> {
            explicitApi()
            compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
        }
    }
}

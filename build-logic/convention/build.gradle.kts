import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent

plugins {
    `kotlin-dsl`
}

group = "hyunh.artemis.buildlogic"

dependencies {
    // Provided at run time by the build that applies these plugins, where they are declared in the root build script.
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.kotlin.gradlePlugin)
    compileOnly(libs.maven.publish.gradlePlugin)

    implementation(libs.asm)

    testImplementation(kotlin("test"))
}

tasks.validatePlugins {
    enableStricterValidation = true
    failOnWarning = true
}

// Same as the main build: failed tests print their cause, with or without `-q`.
tasks.withType<Test>().configureEach {
    listOf(testLogging.quiet, testLogging.lifecycle).forEach {
        it.events(TestLogEvent.FAILED)
        it.exceptionFormat = TestExceptionFormat.FULL
        it.showStackTraces = true
    }
}

gradlePlugin {
    plugins {
        register("androidLibrary") {
            id = "artemis.android.library"
            implementationClass = "hyunh.artemis.buildlogic.AndroidLibraryConventionPlugin"
        }
        register("publish") {
            id = "artemis.publish"
            implementationClass = "hyunh.artemis.buildlogic.PublishConventionPlugin"
        }
    }
}

plugins {
    `kotlin-dsl`
}

group = "hyunh.artemis.buildlogic"

dependencies {
    // Provided at run time by the build that applies these plugins, where they are declared in the root build script.
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.kotlin.gradlePlugin)
    compileOnly(libs.maven.publish.gradlePlugin)
}

tasks.validatePlugins {
    enableStricterValidation = true
    failOnWarning = true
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

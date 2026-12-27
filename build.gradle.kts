import hyunh.artemis.buildlogic.RequirementTraceTask
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent

plugins {
    base
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.multiplatform.library) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.protobuf) apply false
    alias(libs.plugins.maven.publish) apply false
    // Also puts build-logic on the class path of every build script, for its task types.
    id("artemis.publish") apply false
}

// Print the names, assertion messages and stack traces of failed tests to the console, so the cause of a failure can
// be found from the output of the single verification command (`./gradlew check`) alone.
// Apply the same settings to the QUIET and LIFECYCLE levels so the output is the same with or without `-q`.
subprojects {
    tasks.withType<Test>().configureEach {
        listOf(testLogging.quiet, testLogging.lifecycle).forEach {
            it.events(TestLogEvent.FAILED)
            it.exceptionFormat = TestExceptionFormat.FULL
            it.showStackTraces = true
        }
    }
}

val requirementTrace by tasks.registering(RequirementTraceTask::class) {
    group = "verification"
    description = "Cross-checks requirement IDs against test names."
    requirementDocs.from("docs/FunctionalRequirement.md", "docs/NonFunctionalRequirement.md")
    testSources.from(fileTree(rootDir) {
        include("*/src/test/**/*.kt", "*/src/*Test/**/*.kt")
    })
    manuallyVerified.set(emptySet())
    // Postponed during Phase 3: recomposition info (FR-LAY-09).
    deferred.set(setOf("FR-LAY-09"))
    // Every requirement of Phase 1 (P1) to Phase 5 (P5) must have a test.
    enforcedPriorities.set(setOf("P1", "P2", "P3", "P4", "P5"))
}

tasks.named("check") {
    dependsOn(requirementTrace)
    // build-logic is an included build, so its tests are not part of this build's check unless asked for.
    dependsOn(gradle.includedBuild("build-logic").task(":convention:check"))
}

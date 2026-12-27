import hyunh.artemis.buildlogic.CheckSameApiAsSdk
import hyunh.artemis.buildlogic.GenerateVersionConstant

plugins {
    id("artemis.android.library")
    id("artemis.publish")
}

// Artemis for release builds. Same public API as artemis-sdk, but does nothing.
// Users add artemis-sdk to debug and this module to release, keeping app code unchanged.
// It has no manifest provider, socket or capture code, and does not depend on core, proto or protobuf.
android {
    namespace = "hyunh.artemis.sdk.noop"
}

dependencies {
    // compileOnly for the same reason as in artemis-sdk: it does not bump the user app's OkHttp version.
    compileOnly(libs.okhttp.min)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.okhttp.latest)
    testImplementation(libs.okhttp.mockwebserver.latest)
}

// The version goes in a subpackage so it is not part of the public API compared with the SDK.
val generateSdkVersion by tasks.registering(GenerateVersionConstant::class) {
    version.set(providers.gradleProperty("VERSION_NAME"))
    packageName.set("hyunh.artemis.sdk.noop")
    constantName.set("SDK_VERSION")
    internalConstant.set(true)
    outputDir.set(layout.buildDirectory.dir("generated/source/sdkVersion"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.kotlin?.addGeneratedSourceDirectory(generateSdkVersion, GenerateVersionConstant::outputDir)
    }
}

val checkSameApiAsSdk by tasks.registering(CheckSameApiAsSdk::class) {
    group = "verification"
    description = "Checks that the public API matches artemis-sdk."
    // Compares the release variant of both modules. It points directly at another module's output location, so it
    // depends on the compile tasks.
    dependsOn(":artemis-sdk:compileReleaseKotlin", "compileReleaseKotlin")
    sdkClasses.set(rootProject.layout.projectDirectory.dir("artemis-sdk/build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"))
    noopClasses.set(layout.buildDirectory.dir("intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"))
    apiPackage.set("hyunh/artemis/sdk")
    report.set(layout.buildDirectory.file("reports/checkSameApiAsSdk.txt"))
    val accepted = rootProject.layout.projectDirectory.file("artemis-sdk/api/artemis-sdk.api")
    baselineTarget.set(accepted)
    baseline.set(providers.provider { accepted.takeIf { it.asFile.exists() } })
    update.set(false)
}

// Accepts the SDK's current public API: writes it to artemis-sdk/api/artemis-sdk.api for committing.
val updateSdkApi by rootProject.tasks.registering(CheckSameApiAsSdk::class) {
    group = "verification"
    description = "Writes the public API of artemis-sdk to the accepted API file."
    dependsOn(":artemis-sdk:compileReleaseKotlin", ":artemis-sdk-noop:compileReleaseKotlin")
    sdkClasses.set(rootProject.layout.projectDirectory.dir("artemis-sdk/build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"))
    noopClasses.set(layout.buildDirectory.dir("intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"))
    apiPackage.set("hyunh/artemis/sdk")
    report.set(layout.buildDirectory.file("reports/updateSdkApi.txt"))
    baselineTarget.set(rootProject.layout.projectDirectory.file("artemis-sdk/api/artemis-sdk.api"))
    update.set(true)
    outputs.upToDateWhen { false }
}

tasks.named("check") { dependsOn(checkSameApiAsSdk) }

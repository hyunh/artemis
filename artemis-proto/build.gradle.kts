import com.google.protobuf.gradle.id

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.protobuf)
    alias(libs.plugins.maven.publish)
}

// A pure JVM module. The lite runtime and generated code work unchanged on Android, so
// artemis-sdk (Android) and desktopApp (JVM) share this same module.
// The generated code is JVM-only, so it is kept apart from artemis-core (common code), and core's MessageCodec is
// implemented here.
kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // ProtobufMessageCodec exposes core's Message and MessageCodec as public API.
    api(project(":artemis-core"))

    // `api` because the generated code exposes these types as public API.
    api(libs.protobuf.javalite)
    api(libs.protobuf.kotlin.lite)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
}

protobuf {
    protoc {
        artifact = libs.protobuf.protoc.get().toString()
    }
    generateProtoTasks {
        all().configureEach {
            builtins {
                // The java builtin is registered by default, so only change its options.
                named("java") { option("lite") }
                id("kotlin") { option("lite") }
            }
        }
    }
}

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.maven.publish)
}

// Protocol logic shared by the SDK (Android) and the Host (JVM): framing, domain messages, handshake/heartbeat
// sessions.
//
// - jvm: the target the SDK and the Host actually use. Android consumes the jvm variant as is
//   (there is only common code, so no Android-specific variant is needed, and ktor-io also uses its jvm variant).
// - linuxX64: for verification, not for running. If JVM-only APIs creep into common code, this target fails to
//   compile. It can be cross-compiled from any host, so it ties contributors less to a particular environment.
kotlin {
    jvm {
        compilerOptions {
            jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        }
    }
    linuxX64()

    sourceSets {
        commonMain.dependencies {
            // `api` because the only stream types the transport layer sees (ByteReadChannel/ByteWriteChannel) are
            // public API.
            // ktor-io declares slf4j-api but none of its classes refer to it. Excluded so it is not pulled into user apps.
            api(libs.ktor.io.get().toString()) {
                exclude(group = "org.slf4j", module = "slf4j-api")
            }
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

// check skips the verification Native target's tests on non-Linux hosts such as macOS, since they cannot run there.
// Hook compilation directly into check so that main and test code are verified to compile for Native on any host.
tasks.named("check") {
    dependsOn("compileKotlinLinuxX64", "compileTestKotlinLinuxX64")
}

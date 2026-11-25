import com.google.protobuf.gradle.id

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.protobuf)
}

// 순수 JVM 모듈이다. lite 런타임과 생성 코드는 Android에서도 그대로 동작하므로
// artemis-sdk(Android)와 desktopApp(JVM)이 같은 모듈을 공유한다.
// 생성 코드가 JVM 전용이라 artemis-core(공통 코드)와 분리해 두고, core의 MessageCodec을 여기서 구현한다.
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
    // ProtobufMessageCodec이 core의 Message·MessageCodec을 공개 API로 노출한다.
    api(project(":artemis-core"))

    // 생성 코드가 이 타입들을 공개 API로 노출하므로 api로 둔다.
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
                // java 빌트인은 기본으로 등록되어 있으므로 옵션만 바꾼다.
                named("java") { option("lite") }
                id("kotlin") { option("lite") }
            }
        }
    }
}

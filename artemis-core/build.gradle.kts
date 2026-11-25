plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

// SDK(Android)와 Host(JVM)가 공유하는 프로토콜 로직: 프레이밍, 도메인 메시지, 핸드셰이크·heartbeat 세션.
//
// - jvm: SDK와 Host가 실제로 쓰는 타겟. Android는 jvm 변형을 그대로 소비한다
//   (공통 코드뿐이라 Android 전용 변형이 따로 필요 없고, ktor-io도 Android 변형 없이 jvm 변형을 쓴다).
// - linuxX64: 실행용이 아니라 검증용이다. 공통 코드에 JVM 전용 API가 섞이면 이 타겟의 컴파일이 깨진다.
//   어느 호스트에서든 크로스 컴파일할 수 있어 기여자 환경에 덜 묶인다.
kotlin {
    jvm {
        compilerOptions {
            jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        }
    }
    linuxX64()

    sourceSets {
        commonMain.dependencies {
            // 전송 계층이 보는 유일한 스트림 타입(ByteReadChannel/ByteWriteChannel)을 공개 API로 노출하므로 api로 둔다.
            api(libs.ktor.io)
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

// 검증용 Native 타겟은 macOS 등 Linux가 아닌 호스트에서 테스트를 실행할 수 없어 check가 건너뛴다.
// 메인·테스트 코드가 Native로 컴파일되는지는 어느 호스트에서든 확인하도록 check에 직접 건다.
tasks.named("check") {
    dependsOn("compileKotlinLinuxX64", "compileTestKotlinLinuxX64")
}

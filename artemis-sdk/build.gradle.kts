plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "hyunh.artemis.sdk"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    // 프로토콜 타입은 SDK 내부에서만 쓴다. 사용자 앱의 컴파일 클래스패스에 노출하지 않도록 implementation으로 둔다.
    implementation(project(":artemis-proto"))

    // 안드로이드 모듈에서는 kotlin-test가 프레임워크 없는 기본 변형으로 해석되므로
    // kotlin-test-junit을 직접 지정한다. JUnit4는 여기에 딸려 온다.
    testImplementation(libs.kotlin.test.junit)
}

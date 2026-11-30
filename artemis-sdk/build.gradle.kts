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
    testOptions {
        unitTests.all {
            // 테스트 클래스마다 새 JVM에서 돌린다. SDK가 전역 스레드를 쓰지 않는지 검사하는 테스트가 있는데,
            // 양끝 통합 테스트는 Host 코드(Dispatchers.IO 사용)를 함께 돌리므로 같은 JVM이면 그 검사를 오염시킨다.
            it.forkEvery = 1
            // 매니페스트를 직접 읽어 검사하는 테스트가 있다. 입력으로 선언하지 않으면 매니페스트만 바뀌었을 때
            // 테스트가 캐시된 결과로 건너뛰어진다.
            it.inputs.file("src/main/AndroidManifest.xml")
                .withPathSensitivity(PathSensitivity.RELATIVE)
                .withPropertyName("sdkManifest")
            // 성능 측정 테스트는 `-Partemis.benchmark=true`일 때만 돈다. 시간 측정은 환경에 따라 흔들려
            // 검증 명령의 통과·실패 판정에 쓸 수 없기 때문이다.
            it.systemProperty("artemis.benchmark", providers.gradleProperty("artemis.benchmark").getOrElse("false"))
            // 실기기에 붙는 확인용 테스트는 `-Partemis.device=true`일 때만 돈다. 기기 없이 판정해야 하는
            // 검증 명령에는 넣지 않는다.
            val deviceProbe = providers.gradleProperty("artemis.device").getOrElse("false")
            it.systemProperty("artemis.device", deviceProbe)
            // 실기기 확인 결과(스크린샷 등)를 남길 곳.
            it.systemProperty("artemis.device.out", layout.buildDirectory.dir("layout-probe").get().asFile.path)
            // 기기 상태는 입력으로 잡히지 않으므로, 확인할 때는 이전 결과를 재사용하지 않는다.
            it.outputs.upToDateWhen { deviceProbe != "true" }
            it.outputs.doNotCacheIf("실기기 확인") { deviceProbe == "true" }
        }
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

    // 인터셉터가 OkHttp 타입을 공개 API로 쓴다. compileOnly라 사용자 앱이 이미 쓰는 OkHttp 버전을 그대로 쓰고,
    // SDK가 사용자 앱의 OkHttp 버전을 끌어올리지 않는다. 컴파일하는 버전이 지원 하한이다.
    compileOnly(libs.okhttp.min)

    // 레이아웃 캡처가 Compose semantics를 읽는다. compileOnly라 Compose가 없는 앱에서는 실행 중에 확인하고
    // 건너뛰며, 있는 앱에서는 그 앱의 Compose 버전을 그대로 쓴다. 컴파일하는 버전이 지원 하한이다.
    compileOnly(libs.androidx.compose.ui.min)

    // 안드로이드 모듈에서는 kotlin-test가 프레임워크 없는 기본 변형으로 해석되므로
    // kotlin-test-junit을 직접 지정한다. JUnit4는 여기에 딸려 온다.
    testImplementation(libs.kotlin.test.junit)
    // 하한 버전으로 컴파일한 인터셉터가 최신 OkHttp에서 동작하는지 본다.
    testImplementation(libs.okhttp.latest)
    testImplementation(libs.okhttp.mockwebserver.latest)

    // 양끝 통합 테스트: 실제 Host 연결 루프(ConnectionController, TcpConnector)를 SDK 서버에 붙인다.
    // SDK 서버가 이 모듈의 internal이라 테스트는 이 모듈에 둔다.
    testImplementation(project(":desktopApp"))
}

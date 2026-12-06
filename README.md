# Artemis

Artemis는 안드로이드 앱의 디버그 빌드를 개발자 PC에서 들여다보는 도구다. 앱에 SDK를 붙이면 PC의 Host 앱이
USB(adb)로 앱에 연결해 다음을 실시간으로 보여준다.

- **네트워크** — OkHttp로 오간 HTTP 요청·응답. 목록, 필터(URL·메서드·상태), 헤더와 바디, JSON 정렬
- **레이아웃** — 지금 화면의 View 계층과 Compose semantics 트리, 스크린샷, 노드 속성. 스크린샷에서 눌러
  노드를 고를 수 있고, 다이얼로그·바텀시트 같은 별도 창도 함께 잡힌다

release 빌드에는 같은 API를 가진 빈 구현(no-op)이 들어가 아무 일도 하지 않는다. 수집한 데이터는 기기와 PC 밖으로
나가지 않는다.

```
안드로이드 앱 (debug)                      개발자 PC
┌──────────────────────┐   adb forward   ┌──────────────┐
│ 앱 코드              │◀───────────────▶│  Artemis Host │
│ + Artemis SDK        │  (USB / 무선)    │  (데스크톱 앱) │
└──────────────────────┘                 └──────────────┘
```

> 아직 Maven 저장소에 배포하지 않았다. 지금은 이 저장소를 내려받아 Gradle composite build로 포함해 쓴다
> ([내 앱에 붙이기](#내-앱에-붙이기)).

## 요구 사항

| 대상 | 요구 사항 |
|---|---|
| 앱 | Android 7.0(API 24) 이상, **Kotlin 2.3 이상** |
| 네트워크 수집 | OkHttp 4.12 이상 (앱이 쓰는 OkHttp를 그대로 쓴다) |
| Compose 화면 | Compose UI 1.6 이상 (앱이 쓰는 Compose를 그대로 쓴다. Compose가 없는 앱도 View 트리는 본다) |
| PC | macOS(확인함). Android SDK Platform-Tools(adb), 인터넷(첫 실행 때 JDK를 내려받는다) |
| 기기 | 개발자 옵션의 USB 디버깅 또는 무선 디버깅 |

SDK는 Kotlin 2.4로 컴파일되어 있다. Kotlin 컴파일러는 한 단계 위 버전까지만 읽을 수 있어, 앱의 Kotlin이 2.2 이하이면
컴파일이 실패한다("Module was compiled with an incompatible version of Kotlin").

## 빠르게 해 보기: 샘플 앱

이 저장소에는 SDK를 붙인 샘플 앱이 있다. 네트워크·레이아웃 시나리오를 버튼으로 실행할 수 있다.

```bash
git clone <이 저장소> artemis && cd artemis
./gradlew androidApp:installDebug   # 연결된 기기에 샘플 앱 설치
./gradlew desktopApp:run            # Host 실행
```

기기에서 샘플 앱을 열면 Host 상단이 "연결됨"이 되고 앱 정보가 보인다. 샘플 앱의 Network 영역 버튼을 누르면 Host의
네트워크 탭에 요청이 나타나고, Host의 레이아웃 탭에서 "캡처"를 누르면 지금 화면이 보인다.

## 내 앱에 붙이기

### 1. 저장소를 composite build로 포함한다

이 저장소를 앱 프로젝트 옆에 내려받고, 앱의 `settings.gradle.kts`에 다음을 더한다.

```kotlin
includeBuild("../artemis") {
    dependencySubstitution {
        substitute(module("hyunh.artemis:artemis-sdk")).using(project(":artemis-sdk"))
        substitute(module("hyunh.artemis:artemis-sdk-noop")).using(project(":artemis-sdk-noop"))
    }
}
```

확인한 조합은 AGP 9.1.1과 Kotlin 2.3.0이다. 앱의 Kotlin이 2.3보다 낮으면 올린다. AGP 9의 내장 Kotlin을 쓴다면 루트 `build.gradle.kts`에 Kotlin 플러그인을
올려 두기만 하면 된다.

```kotlin
plugins {
    id("com.android.application") version "9.1.1" apply false
    id("org.jetbrains.kotlin.jvm") version "2.3.0" apply false
}
```

### 2. 의존성을 추가한다

앱 모듈의 `build.gradle.kts`:

```kotlin
dependencies {
    debugImplementation("hyunh.artemis:artemis-sdk")
    releaseImplementation("hyunh.artemis:artemis-sdk-noop")
}
```

debug에는 동작하는 SDK가, release에는 같은 API의 no-op이 들어간다. 앱 코드는 빌드 타입마다 바꿀 필요가 없다.
초기화 코드도 필요 없다. SDK가 앱 시작 시 스스로 시작해 Host의 접속을 기다린다.

### 3. 네트워크를 보려면 OkHttp에 인터셉터를 추가한다

```kotlin
val client = OkHttpClient.Builder()
    // 다른 application 인터셉터(인증 헤더 등)보다 뒤에 추가한다. 그래야 그 인터셉터가 붙인 헤더도 보인다.
    .addInterceptor(ArtemisInterceptor())
    .build()
```

`addNetworkInterceptor`가 아니라 `addInterceptor`로 추가한다. 그래야 연결 전에 실패한 요청(DNS 실패 등)도 보이고,
압축이 풀린 바디를 본다. Host와 연결되지 않은 동안에는 아무것도 기록하지 않고 요청을 그대로 통과시킨다.

### 4. 실행하고 Host로 본다

1. 앱의 debug 빌드를 기기에서 실행한다
2. 이 저장소에서 `./gradlew desktopApp:run`으로 Host를 띄운다
3. Host 상단이 "연결됨"이 되면 앱에서 요청을 보내 본다. 네트워크 탭에 바로 나타난다

## 설정

필요할 때만 쓴다. 언제 불러도 되고, 다음에 수집하는 것부터 적용된다. release(no-op)에서는 효과가 없다.

```kotlin
Artemis.configure {
    network = true            // 네트워크 수집 (기본 켜짐)
    layout = true             // 레이아웃 캡처 허용 (기본 켜짐). 끄면 Host의 캡처 요청에 꺼져 있다고 답한다
    maxBodyBytes = 100_000    // Host로 보낼 바디의 상한 (기본 4MiB). 넘으면 앞부분만 보낸다
    maskHeader("X-Api-Key")   // 값을 가릴 헤더 추가
    unmaskHeader("Cookie")    // 기본 마스킹 대상에서 빼기
}
```

- `Authorization`, `Cookie`, `Set-Cookie`, `Proxy-Authorization`은 기본으로 값을 가린다. 가리는 일은 기기에서
  Host로 보내기 전에 한다
- 이미지·영상·오디오처럼 Host가 보여줄 수 없는 바디는 크기만 보낸다
- `Artemis.isEnabled`는 SDK가 붙은 빌드에서 `true`, no-op에서 `false`다

## Host 사용법

- **상단 막대** — 연결 상태(연결 대기 / 연결됨 / 끊김 / 재연결 중), 기기, 앱. 기기가 여러 대이거나, 한 기기에서
  SDK를 붙인 앱이 여러 개(듀얼 앱·업무 프로필의 같은 앱 포함)면 메뉴에서 고른다. 연결이 끊기면 자동으로 다시 붙는다
- **네트워크 탭** — 요청 목록과 필터. 행을 누르면 요청·응답의 헤더와 바디를 본다
- **레이아웃 탭** — "캡처"로 지금 화면을 가져온다. 왼쪽 트리나 가운데 스크린샷에서 노드를 고르면 오른쪽에 속성이
  보인다. 같은 곳을 다시 누르면 그 아래 겹친 노드로 넘어간다

Host는 adb를 `ANDROID_HOME`, `ANDROID_SDK_ROOT`, `PATH`, Android Studio의 기본 SDK 위치 순서로 찾는다.

## 문제 해결

| 증상 | 확인할 것 |
|---|---|
| "연결된 기기가 없습니다" | USB 케이블이 데이터 전송을 지원하는지, 기기의 USB 디버깅이 켜져 있는지, "USB 디버깅 허용" 대화상자를 허용했는지 |
| "앱이 실행 중이 아닙니다" | 앱의 **debug** 빌드를 실행했는지. release 빌드에는 no-op이 들어가 연결되지 않는다 |
| "앱이 연결 요청에 응답하지 않았습니다" / 재연결 중에서 멈춤 | 앱이 백그라운드에 있는지. Android는 백그라운드 앱을 몇 초 뒤 일시 정지시킨다. 앱을 화면에 띄우면 몇 초 안에 다시 붙는다. 디버거 중단점에 걸려 있어도 그렇다 |
| "앱이 여러 개 실행 중입니다" | 상단의 앱 메뉴에서 연결할 앱을 고른다 |
| 레이아웃 캡처가 "레이아웃 캡처를 껐다"는 사유로 실패 | 앱에서 `Artemis.configure { layout = false }`로 꺼 두었다 |
| Host를 두 개 띄웠더니 하나가 붙지 않음 | 앱 하나에는 Host 하나만 붙는다. 먼저 붙은 쪽이 유지된다 |

## 알려진 한계

- **Compose는 semantics 트리만 본다.** Composable 함수 이름으로 된 Composition 트리와 recomposition 정보는 아직
  지원하지 않는다
- **API 26~33에서는 다이얼로그 같은 별도 창의 스크린샷이 빠진다**(트리는 보인다). API 24~25는 스크린샷을 절반
  해상도로 찍는다. 이 경로들은 실기기에서 확인하지 않았다
- **SDK가 debug 빌드에 의존성을 끌어온다.** `protobuf-javalite` 4.36, `kotlinx-coroutines` 1.11, `ktor-io` 3.6,
  `kotlinx-io` 0.9, `slf4j-api` 2.0, `kotlin-stdlib` 2.4. 앱이 같은 라이브러리의 더 낮은 버전을 쓰면 debug 빌드에서만
  이 버전으로 올라간다. release(no-op)는 `kotlin-stdlib`만 끌어온다
- 노드가 수백 개인 화면은 캡처에 수백 ms가 걸릴 수 있다. 메인 스레드는 한 번에 8ms 남짓씩 나눠 써서 화면이 끊기지
  않게 한다
- Host는 macOS에서만 확인했다

## 개발

| 모듈 | 역할 |
|---|---|
| `artemis-core` | 프레이밍, 메시지, 세션(핸드셰이크·heartbeat). Kotlin Multiplatform |
| `artemis-proto` | Protobuf 스키마와 코덱 |
| `artemis-sdk` | 앱에 붙는 Android 라이브러리 |
| `artemis-sdk-noop` | release용 빈 구현. 공개 API가 SDK와 같다 |
| `desktopApp` | Host 데스크톱 앱(Compose Desktop) |
| `androidApp` | SDK를 붙인 샘플 앱 |

```bash
./gradlew check     # 전 모듈 테스트, lint, 요구사항-테스트 대조, release 검사. 이것 하나로 판정한다
git config core.hooksPath scripts/git-hooks   # 커밋 전에 check를 돌리는 hook (새로 클론했을 때 한 번)
```

## 라이선스

MIT. [LICENSE](LICENSE)를 본다.

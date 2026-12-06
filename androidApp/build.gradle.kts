import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}
dependencies {
    // Artemis는 디버그 전용이다. debug에는 SDK를, release에는 같은 공개 API를 가진 no-op을 붙인다.
    // 앱 코드는 두 빌드 타입에서 같고, release 산출물에는 수집 코드와 그 의존성이 들어가지 않는다.
    debugImplementation(project(":artemis-sdk"))
    releaseImplementation(project(":artemis-sdk-noop"))

    // SDK(debug 전용)가 끌어오는 코루틴 버전에 release도 맞춘다. 맞추지 않으면 debug만 Compose가 고른
    // 버전보다 높은 코루틴으로 올라가, debug와 release가 서로 다른 코루틴 위에서 돈다.
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.activity.compose)

    // 네트워크 시나리오. 앱 안에서 로컬 HTTP 서버(MockWebServer)를 띄우고 OkHttp로 요청한다.
    // 사용자 앱처럼 최신 OkHttp를 쓴다. SDK는 하한 버전으로 컴파일되어 있다.
    implementation(libs.okhttp.latest)
    implementation(libs.okhttp.mockwebserver.latest)

    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    // 안드로이드 모듈은 kotlin-test-junit을 직접 지정한다 (artemis-sdk 주석 참조).
    testImplementation(libs.kotlin.test.junit)
}

android {
    namespace = "hyunh.artemis"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "hyunh.artemis"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        // 화면에 표시하는 패키지명·버전을 빌드 시점 값으로 읽는다.
        buildConfig = true
    }
}
/**
 * release 산출물에 Artemis의 수집 코드와 그 의존성이 들어가지 않았는지 검사한다.
 *
 * release에는 no-op이 붙으므로 `hyunh.artemis.sdk` 패키지의 공개 API 클래스는 있어도 된다. SDK의 동작 코드는
 * 모두 `hyunh.artemis.sdk.internal`에 있으므로, 그 패키지와 core·proto·protobuf가 없는지로 판정한다.
 *
 * dex로 바뀌기 직전의 release 전체 클래스(앱 코드 + 모든 의존성)를 훑으므로 APK에 들어갈 내용과
 * 같다. APK를 패키징하지 않아 `check`에 넣어도 무겁지 않다. SDK를 실수로 `implementation`으로
 * 붙이는 식의 누출을 잡는 것이 목적이다.
 *
 * 같은 클래스 목록으로 release에 Artemis가 보태는 크기도 잰다(NFR-ISO-02). [artemisPrefix] 아래 클래스(no-op의
 * 공개 API)의 압축 전 `.class` 크기 합이 [maxArtemisBytes]를 넘으면 실패한다. APK에서는 dex로 바뀌고 압축되므로
 * 실제 증가분은 이보다 작다. 즉 보수적인 상한이다. no-op이 함께 끌어오는 것은 kotlin-stdlib뿐이고 Kotlin 앱이면 원래
 * 있는 것이라 세지 않는다. 다른 의존성이 끌려오면 위의 금지 접두나 공개 API 일치 검사에서 드러난다.
 */
abstract class CheckReleaseExcludesArtemis : DefaultTask() {
    @get:Classpath
    abstract val allJars: ListProperty<RegularFile>

    @get:Classpath
    abstract val allDirectories: ListProperty<Directory>

    /** release에 있으면 안 되는 클래스의 경로 접두. */
    @get:Input
    abstract val forbiddenPrefixes: ListProperty<String>

    /** release에 남는 Artemis 클래스(no-op의 공개 API)의 경로 접두. 크기를 잰다. */
    @get:Input
    abstract val artemisPrefix: Property<String>

    /** [artemisPrefix] 아래 클래스 크기 합의 상한(바이트). */
    @get:Input
    abstract val maxArtemisBytes: Property<Long>

    /** 검사 대상이 비어 있어 아무것도 못 보고 통과하는 일을 막기 위해, 반드시 있어야 하는 앱 클래스. */
    @get:Input
    abstract val requiredClass: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun run() {
        val classes = mutableListOf<Pair<String, String>>() // 클래스 경로 to 출처
        val sizes = mutableMapOf<String, Long>() // 클래스 경로 to 압축 전 크기
        allJars.get().forEach { jar ->
            ZipFile(jar.asFile).use { zip ->
                zip.entries().asSequence()
                    .filter { it.name.endsWith(".class") }
                    .forEach {
                        classes += it.name to jar.asFile.name
                        sizes[it.name] = it.size
                    }
            }
        }
        allDirectories.get().forEach { dir ->
            val root = dir.asFile
            root.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.forEach {
                val path = it.relativeTo(root).invariantSeparatorsPath
                classes += path to root.path
                sizes[path] = it.length()
            }
        }

        if (classes.none { it.first == requiredClass.get() }) {
            throw GradleException(
                "release 클래스에서 ${requiredClass.get()}를 찾지 못했다. 검사 대상이 잘못 연결되었을 수 있다.",
            )
        }

        val leaked = forbiddenPrefixes.get().associateWith { prefix ->
            classes.filter { it.first.startsWith(prefix) }
        }.filterValues { it.isNotEmpty() }

        if (leaked.isNotEmpty()) {
            val detail = leaked.entries.joinToString("\n") { (prefix, found) ->
                val sources = found.map { it.second }.distinct().joinToString(", ")
                "  $prefix — ${found.size}개 (출처: $sources), 예: ${found.first().first}"
            }
            throw GradleException("release 산출물에 Artemis 관련 클래스가 들어 있다:\n$detail")
        }

        val artemis = sizes.filterKeys { it.startsWith(artemisPrefix.get()) }
        val artemisBytes = artemis.values.sum()
        if (artemis.isEmpty()) {
            throw GradleException("release 클래스에서 ${artemisPrefix.get()} 아래 클래스를 찾지 못했다. no-op이 붙지 않았거나 접두가 잘못됐다.")
        }
        if (artemisBytes > maxArtemisBytes.get()) {
            val largest = artemis.entries.sortedByDescending { it.value }.take(5).joinToString { "${it.key} ${it.value}B" }
            throw GradleException(
                "release에 Artemis가 보태는 클래스가 ${artemisBytes}바이트로 상한 ${maxArtemisBytes.get()}바이트를 넘는다 (NFR-ISO-02). 큰 것: $largest",
            )
        }

        report.get().asFile.writeText(
            "${classes.size}개 클래스 검사, 금지 접두 없음\n" +
                "Artemis 클래스 ${artemis.size}개, ${artemisBytes}바이트 (상한 ${maxArtemisBytes.get()}바이트, 압축 전 .class 기준)\n",
        )
    }
}

val checkReleaseExcludesArtemis = tasks.register<CheckReleaseExcludesArtemis>("checkReleaseExcludesArtemis") {
    group = "verification"
    description = "release 산출물에 Artemis의 수집 코드와 그 의존성이 없는지 검사한다."
    forbiddenPrefixes.set(
        listOf(
            "hyunh/artemis/sdk/internal/",
            "hyunh/artemis/proto/",
            "hyunh/artemis/core/",
            "com/google/protobuf/",
        ),
    )
    requiredClass.set("hyunh/artemis/MainActivity.class")
    artemisPrefix.set("hyunh/artemis/sdk/")
    // NFR-ISO-02의 잠정 목표(50KB 미만).
    maxArtemisBytes.set(50L * 1024)
    report.set(layout.buildDirectory.file("reports/checkReleaseExcludesArtemis.txt"))
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.artifacts.forScope(ScopedArtifacts.Scope.ALL)
            .use(checkReleaseExcludesArtemis)
            .toGet(
                ScopedArtifact.CLASSES,
                CheckReleaseExcludesArtemis::allJars,
                CheckReleaseExcludesArtemis::allDirectories,
            )
    }
}

tasks.named("check") {
    dependsOn(checkReleaseExcludesArtemis)
}

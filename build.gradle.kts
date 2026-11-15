import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.multiplatform.library) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.protobuf) apply false
}

// 단일 검증 명령(`./gradlew check`)의 출력만으로 실패 원인을 알 수 있도록,
// 실패한 테스트의 이름과 assertion 메시지·스택을 콘솔에 남긴다.
// `-q` 유무와 관계없이 같은 내용이 나오도록 QUIET·LIFECYCLE 레벨에 똑같이 건다.
subprojects {
    tasks.withType<Test>().configureEach {
        listOf(testLogging.quiet, testLogging.lifecycle).forEach {
            it.events(TestLogEvent.FAILED)
            it.exceptionFormat = TestExceptionFormat.FULL
            it.showStackTraces = true
        }
    }
}

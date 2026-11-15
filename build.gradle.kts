import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent

plugins {
    base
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

/**
 * 요구사항 ID와 테스트 이름을 대조한다.
 *
 * - 요구사항: 요구사항 문서의 표 첫 칸에 정의된 `FR-*` / `NFR-*` ID
 * - 테스트: 백틱 함수 이름(`fun `FR-CON-03 ...``)에 들어간 ID
 *
 * 문서에 없는 ID를 쓴 테스트가 있으면 실패한다(오타·삭제된 요구사항).
 * 테스트가 없는 요구사항은 아직 구현 전일 수 있으므로 실패로 보지 않고 목록만 출력한다.
 */
abstract class RequirementTraceTask : DefaultTask() {
    @get:InputFiles
    abstract val requirementDocs: ConfigurableFileCollection

    @get:InputFiles
    abstract val testSources: ConfigurableFileCollection

    @TaskAction
    fun trace() {
        val idPattern = Regex("""\bN?FR-[A-Z]+-\d+\b""")
        val definitionRow = Regex("""^\|\s*(N?FR-[A-Z]+-\d+)\s*\|""")
        val backtickFun = Regex("""fun\s+`([^`]*)`""")

        val defined = requirementDocs.files.flatMap { doc ->
            doc.readLines().mapNotNull { definitionRow.find(it)?.groupValues?.get(1) }
        }.toSortedSet()
        if (defined.isEmpty()) throw GradleException("요구사항 문서에서 정의된 ID를 찾지 못했다: ${requirementDocs.files}")

        // ID -> 그 ID를 이름에 넣은 테스트 위치
        val tested = sortedMapOf<String, MutableList<String>>()
        testSources.files.forEach { file ->
            file.readLines().forEachIndexed { index, line ->
                backtickFun.findAll(line).forEach { match ->
                    idPattern.findAll(match.groupValues[1]).forEach { id ->
                        tested.getOrPut(id.value) { mutableListOf() } += "${file.name}:${index + 1}"
                    }
                }
            }
        }

        val unknown = tested.filterKeys { it !in defined }
        val untested = defined.filter { it !in tested }

        logger.lifecycle("요구사항 ${defined.size}개 중 테스트 있음 ${defined.size - untested.size}개, 없음 ${untested.size}개")
        if (untested.isNotEmpty()) {
            untested.groupBy { it.substringBeforeLast('-') }.forEach { (area, ids) ->
                logger.lifecycle("  테스트 없음 $area: ${ids.joinToString(" ") { it.substringAfterLast('-') }}")
            }
        }
        if (unknown.isNotEmpty()) {
            val detail = unknown.entries.joinToString("\n") { (id, locations) -> "  $id — ${locations.joinToString(", ")}" }
            throw GradleException("요구사항 문서에 없는 ID를 쓴 테스트가 있다:\n$detail")
        }
    }
}

val requirementTrace by tasks.registering(RequirementTraceTask::class) {
    group = "verification"
    description = "요구사항 ID와 테스트 이름을 대조한다."
    requirementDocs.from("docs/FunctionalRequirement.md", "docs/NonFunctionalRequirement.md")
    testSources.from(fileTree(rootDir) {
        include("*/src/test/**/*.kt", "*/src/*Test/**/*.kt")
    })
}

tasks.named("check") { dependsOn(requirementTrace) }

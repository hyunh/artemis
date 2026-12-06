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
 * 다음 경우 실패한다.
 * - 문서에 없는 ID를 쓴 테스트가 있다(오타·삭제된 요구사항)
 * - 구현을 마친 우선순위([enforcedPriorities])의 기능 요구사항에 테스트가 없다.
 *   자동 테스트로 확인할 수 없어 사람이 확인하는 요구사항은 [manuallyVerified]에, 구현을 미루기로 한 요구사항은
 *   [deferred]에 넣는다
 *
 * 요구사항 문서는 저장소에 들어 있지 않다. 문서가 하나도 없으면(새로 클론한 경우) 대조할 수 없으므로 건너뛰고 그
 * 사실만 알린다. 일부만 있으면 잘못된 상태이므로 실패한다.
 *
 * 그 밖에 테스트가 없는 요구사항(진행 중인 우선순위, 비기능)은 아직 구현 전일 수 있으므로 목록만 출력한다.
 */
abstract class RequirementTraceTask : DefaultTask() {
    @get:InputFiles
    abstract val requirementDocs: ConfigurableFileCollection

    @get:InputFiles
    abstract val testSources: ConfigurableFileCollection

    /** 테스트가 없어도 되는 강제 대상 요구사항. 자동 테스트로 확인할 수 없어 사람이 확인하는 것만 둔다. */
    @get:Input
    abstract val manuallyVerified: SetProperty<String>

    /**
     * 테스트가 없어도 되는 강제 대상 요구사항 중, 구현을 미루기로 결정한 것. 구현하지 않았으므로 수동 확인 목록에
     * 넣지 않는다. 테스트가 생기면 이 목록에서 빼야 한다.
     */
    @get:Input
    abstract val deferred: SetProperty<String>

    /** 테스트가 반드시 있어야 하는 기능 요구사항의 우선순위. 해당 Phase를 마치면 더한다. */
    @get:Input
    abstract val enforcedPriorities: SetProperty<String>

    @TaskAction
    fun trace() {
        val idPattern = Regex("""\bN?FR-[A-Z]+-\d+\b""")
        val definitionRow = Regex("""^\|\s*(N?FR-[A-Z]+-\d+)\s*\|""")
        // 기능 요구사항 표는 두 번째 칸이 우선순위다: | FR-CON-01 | P1 | ... |
        val priorityRow = Regex("""^\|\s*(FR-[A-Z]+-\d+)\s*\|\s*(P\d)\s*\|""")
        val backtickFun = Regex("""fun\s+`([^`]*)`""")

        val docs = requirementDocs.files
        val missing = docs.filterNot { it.isFile }
        if (missing.size == docs.size) {
            logger.lifecycle("요구사항 문서가 없어 대조를 건너뛴다: ${docs.joinToString { it.name }}")
            return
        }
        if (missing.isNotEmpty()) throw GradleException("요구사항 문서 일부가 없다: ${missing.joinToString { it.name }}")

        val defined = requirementDocs.files.flatMap { doc ->
            doc.readLines().mapNotNull { definitionRow.find(it)?.groupValues?.get(1) }
        }.toSortedSet()
        if (defined.isEmpty()) throw GradleException("요구사항 문서에서 정의된 ID를 찾지 못했다: ${requirementDocs.files}")
        val priorities = enforcedPriorities.get()
        val enforced = requirementDocs.files.flatMap { doc ->
            doc.readLines().mapNotNull { line ->
                priorityRow.find(line)?.groupValues?.takeIf { it[2] in priorities }?.get(1)
            }
        }.toSortedSet()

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
        val manual = manuallyVerified.get()
        val staleManual = manual.filter { it !in enforced || it in tested }
        val postponed = deferred.get()
        val staleDeferred = postponed.filter { it !in enforced || it in tested }
        val overlap = manual.intersect(postponed)
        val untestedEnforced = enforced.filter { it !in tested && it !in manual && it !in postponed }
        if (postponed.isNotEmpty()) logger.lifecycle("  구현을 미룬 요구사항(강제 제외): ${postponed.sorted().joinToString(" ")}")

        val failures = buildList {
            if (unknown.isNotEmpty()) {
                val detail = unknown.entries.joinToString("\n") { (id, locations) -> "  $id — ${locations.joinToString(", ")}" }
                add("요구사항 문서에 없는 ID를 쓴 테스트가 있다:\n$detail")
            }
            if (untestedEnforced.isNotEmpty()) {
                add("테스트가 없는 ${priorities.sorted().joinToString("·")} 요구사항이 있다: ${untestedEnforced.joinToString(" ")}")
            }
            if (staleManual.isNotEmpty()) {
                // 테스트가 생겼거나 P1이 아니게 된 항목은 예외 목록에서 빼야 한다. 남겨 두면 예외가 조용히 늘어난다.
                add("수동 확인 목록에 필요 없는 항목이 있다(테스트가 있거나 강제 대상이 아님): ${staleManual.joinToString(" ")}")
            }
            if (staleDeferred.isNotEmpty()) {
                // 구현해서 테스트가 생긴 항목을 남겨 두면, 나중에 테스트가 사라져도 잡지 못한다.
                add("미룬 요구사항 목록에 필요 없는 항목이 있다(테스트가 있거나 강제 대상이 아님): ${staleDeferred.joinToString(" ")}")
            }
            if (overlap.isNotEmpty()) {
                add("수동 확인 목록과 미룬 요구사항 목록에 함께 있다. 둘 중 하나여야 한다: ${overlap.sorted().joinToString(" ")}")
            }
        }
        if (failures.isNotEmpty()) throw GradleException(failures.joinToString("\n"))
    }
}

val requirementTrace by tasks.registering(RequirementTraceTask::class) {
    group = "verification"
    description = "요구사항 ID와 테스트 이름을 대조한다."
    requirementDocs.from("docs/FunctionalRequirement.md", "docs/NonFunctionalRequirement.md")
    testSources.from(fileTree(rootDir) {
        include("*/src/test/**/*.kt", "*/src/*Test/**/*.kt")
    })
    manuallyVerified.set(emptySet())
    // Phase 3에서 구현을 미루기로 결정한 것: Composition 트리(FR-LAY-07), recomposition 정보(FR-LAY-09).
    deferred.set(setOf("FR-LAY-07", "FR-LAY-09"))
    // Phase 1(P1)·Phase 2(P2)·Phase 3(P3)을 마쳤다.
    enforcedPriorities.set(setOf("P1", "P2", "P3"))
}

tasks.named("check") { dependsOn(requirementTrace) }

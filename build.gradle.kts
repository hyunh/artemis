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
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.protobuf) apply false
    alias(libs.plugins.maven.publish) apply false
}

/**
 * Shared settings for the modules published to Maven Central (artemis-core, artemis-proto, artemis-sdk,
 * artemis-sdk-noop). Coordinates and POM metadata come from gradle.properties.
 *
 * - They are compiled with the language and API version of the lowest supported user Kotlin and declare that
 *   kotlin-stdlib, so a user app on a supported Kotlin can compile against them and keeps its own kotlin-stdlib.
 * - Uploading to Maven Central is done by hand (`publishToMavenCentral`). Publications are signed only when a signing
 *   key is configured, so they can be published to the local `staging` repository without one to inspect them.
 */
subprojects {
    pluginManager.withPlugin("com.vanniktech.maven.publish") {
        val consumerKotlin = libs.versions.kotlin.consumer.min.get()
        val consumerLanguage = org.jetbrains.kotlin.gradle.dsl.KotlinVersion.fromVersion(consumerKotlin.substringBeforeLast('.'))
        tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
            compilerOptions {
                languageVersion.set(consumerLanguage)
                apiVersion.set(consumerLanguage)
            }
        }
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinBaseExtension>("kotlin") {
            coreLibrariesVersion = consumerKotlin
        }

        extensions.configure<com.vanniktech.maven.publish.MavenPublishBaseExtension> {
            publishToMavenCentral()
            if (providers.gradleProperty("signingInMemoryKey").isPresent) signAllPublications()
            // Android libraries publish only the release variant. The javadoc jar is empty: the Dokka run built into AGP
            // fails on sealed classes ("PermittedSubclasses requires ASM9"), and Maven Central accepts an empty one.
            pluginManager.withPlugin("com.android.library") {
                configure(
                    com.vanniktech.maven.publish.AndroidSingleVariantLibrary(
                        com.vanniktech.maven.publish.JavadocJar.Empty(),
                        com.vanniktech.maven.publish.SourcesJar.Sources(),
                        "release",
                    ),
                )
            }
        }
        extensions.configure<PublishingExtension> {
            repositories {
                maven {
                    name = "staging"
                    url = uri(rootProject.layout.buildDirectory.dir("staging-repo"))
                }
            }
        }
    }
}

// Print the names, assertion messages and stack traces of failed tests to the console, so the cause of a failure can
// be found from the output of the single verification command (`./gradlew check`) alone.
// Apply the same settings to the QUIET and LIFECYCLE levels so the output is the same with or without `-q`.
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
 * Cross-checks requirement IDs against test names.
 *
 * - Requirements: `FR-*` / `NFR-*` IDs defined in the first column of the tables in the requirement documents
 * - Tests: IDs contained in backtick function names (`fun `FR-CON-03 ...``)
 *
 * Fails when:
 * - A test uses an ID that is not in the documents (a typo or a removed requirement)
 * - A functional requirement of a completed priority ([enforcedPriorities]) has no test.
 *   Requirements that cannot be checked by automated tests and are verified by a person go in [manuallyVerified];
 *   requirements whose implementation was postponed go in [deferred]
 *
 * The requirement documents are not checked into the repository. If none of them exist (a fresh clone), the check
 * cannot be done, so it is skipped and only that fact is reported. If only some exist, the state is invalid and the
 * task fails.
 *
 * Other requirements without tests (priorities still in progress, non-functional ones) may not be implemented yet, so
 * they are only listed.
 */
abstract class RequirementTraceTask : DefaultTask() {
    @get:InputFiles
    abstract val requirementDocs: ConfigurableFileCollection

    @get:InputFiles
    abstract val testSources: ConfigurableFileCollection

    /**
     * Enforced requirements allowed to have no test. Only those verified by a person because automated tests cannot
     * check them.
     */
    @get:Input
    abstract val manuallyVerified: SetProperty<String>

    /**
     * Enforced requirements allowed to have no test because their implementation was postponed. They are not
     * implemented, so they do not belong in the manual verification list. Remove them from this list once they have a
     * test.
     */
    @get:Input
    abstract val deferred: SetProperty<String>

    /** Priorities of functional requirements that must have tests. Added when the corresponding phase is completed. */
    @get:Input
    abstract val enforcedPriorities: SetProperty<String>

    @TaskAction
    fun trace() {
        val idPattern = Regex("""\bN?FR-[A-Z]+-\d+\b""")
        val definitionRow = Regex("""^\|\s*(N?FR-[A-Z]+-\d+)\s*\|""")
        // In the functional requirement table, the second column is the priority: | FR-CON-01 | P1 | ... |
        val priorityRow = Regex("""^\|\s*(FR-[A-Z]+-\d+)\s*\|\s*(P\d)\s*\|""")
        val backtickFun = Regex("""fun\s+`([^`]*)`""")

        val docs = requirementDocs.files
        val missing = docs.filterNot { it.isFile }
        if (missing.size == docs.size) {
            logger.lifecycle("Requirement documents not found, skipping the trace: ${docs.joinToString { it.name }}")
            return
        }
        if (missing.isNotEmpty()) throw GradleException("Some requirement documents are missing: ${missing.joinToString { it.name }}")

        val defined = requirementDocs.files.flatMap { doc ->
            doc.readLines().mapNotNull { definitionRow.find(it)?.groupValues?.get(1) }
        }.toSortedSet()
        if (defined.isEmpty()) throw GradleException("No requirement IDs defined in the requirement documents: ${requirementDocs.files}")
        val priorities = enforcedPriorities.get()
        val enforced = requirementDocs.files.flatMap { doc ->
            doc.readLines().mapNotNull { line ->
                priorityRow.find(line)?.groupValues?.takeIf { it[2] in priorities }?.get(1)
            }
        }.toSortedSet()

        // ID -> locations of tests whose names contain that ID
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

        logger.lifecycle("Of ${defined.size} requirements, ${defined.size - untested.size} have tests and ${untested.size} do not")
        if (untested.isNotEmpty()) {
            untested.groupBy { it.substringBeforeLast('-') }.forEach { (area, ids) ->
                logger.lifecycle("  No tests $area: ${ids.joinToString(" ") { it.substringAfterLast('-') }}")
            }
        }
        val manual = manuallyVerified.get()
        val staleManual = manual.filter { it !in enforced || it in tested }
        val postponed = deferred.get()
        val staleDeferred = postponed.filter { it !in enforced || it in tested }
        val overlap = manual.intersect(postponed)
        val untestedEnforced = enforced.filter { it !in tested && it !in manual && it !in postponed }
        if (postponed.isNotEmpty()) logger.lifecycle("  Postponed requirements (not enforced): ${postponed.sorted().joinToString(" ")}")

        val failures = buildList {
            if (unknown.isNotEmpty()) {
                val detail = unknown.entries.joinToString("\n") { (id, locations) -> "  $id — ${locations.joinToString(", ")}" }
                add("Tests use IDs that are not in the requirement documents:\n$detail")
            }
            if (untestedEnforced.isNotEmpty()) {
                add("${priorities.sorted().joinToString("·")} requirements without tests: ${untestedEnforced.joinToString(" ")}")
            }
            if (staleManual.isNotEmpty()) {
                // Entries that gained a test or are no longer enforced must leave the exception list; otherwise
                // exceptions pile up silently.
                add("Unneeded entries in the manual verification list (they have tests or are not enforced): ${staleManual.joinToString(" ")}")
            }
            if (staleDeferred.isNotEmpty()) {
                // Keeping an entry that was implemented and gained a test would hide its test disappearing later.
                add("Unneeded entries in the postponed requirement list (they have tests or are not enforced): ${staleDeferred.joinToString(" ")}")
            }
            if (overlap.isNotEmpty()) {
                add("In both the manual verification and postponed lists; must be in only one: ${overlap.sorted().joinToString(" ")}")
            }
        }
        if (failures.isNotEmpty()) throw GradleException(failures.joinToString("\n"))
    }
}

val requirementTrace by tasks.registering(RequirementTraceTask::class) {
    group = "verification"
    description = "Cross-checks requirement IDs against test names."
    requirementDocs.from("docs/FunctionalRequirement.md", "docs/NonFunctionalRequirement.md")
    testSources.from(fileTree(rootDir) {
        include("*/src/test/**/*.kt", "*/src/*Test/**/*.kt")
    })
    manuallyVerified.set(emptySet())
    // Storage inspector (Phase 5), under way. Its requirements are enforced from the start and wait here until their
    // tests land; whoever adds the first test for an ID removes it. One set per area, so the two areas edit different
    // lines.
    val storageCommon = setOf("FR-STO-01", "FR-STO-02", "FR-STO-03", "FR-STO-04")
    val storageDatabase = setOf("FR-STO-10", "FR-STO-11", "FR-STO-12", "FR-STO-13", "FR-STO-14")
    val storagePreferences = setOf("FR-STO-20", "FR-STO-21", "FR-STO-22", "FR-STO-23")
    // Postponed during Phase 3: recomposition info (FR-LAY-09).
    deferred.set(setOf("FR-LAY-09") + storageCommon + storageDatabase + storagePreferences)
    // Phase 1 (P1) to Phase 4 (P4) are complete. Phase 5 (P5) is enforced while under way; see the storage sets above.
    enforcedPriorities.set(setOf("P1", "P2", "P3", "P4", "P5"))
}

tasks.named("check") { dependsOn(requirementTrace) }

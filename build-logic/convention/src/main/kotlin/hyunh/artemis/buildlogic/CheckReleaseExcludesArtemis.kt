package hyunh.artemis.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.util.zip.ZipFile

/**
 * Checks that the release output contains no Artemis collection code and none of its dependencies.
 *
 * release gets the no-op, so public API classes in the `hyunh.artemis.sdk` package are allowed. All of the SDK's
 * working code lives in `hyunh.artemis.sdk.internal`, so the check is that this package and core, proto and protobuf
 * are absent.
 *
 * It scans all release classes (app code + every dependency) right before dexing, which matches what goes into the
 * APK. No APK is packaged, so it is cheap enough to include in `check`. The goal is to catch leaks such as attaching
 * the SDK with `implementation` by mistake.
 *
 * The same class list is used to measure the size Artemis adds to release (NFR-ISO-02). The task fails if the total
 * uncompressed `.class` size of classes under [artemisPrefix] (the no-op's public API) exceeds [maxArtemisBytes]. In
 * the APK they are dexed and compressed, so the actual increase is smaller; this is a conservative limit. The only
 * thing the no-op pulls in is kotlin-stdlib, which a Kotlin app already has, so it is not counted. Any other pulled-in
 * dependency shows up in the forbidden prefix check above or in the public API match check.
 */
@DisableCachingByDefault(because = "Reading the class list costs about as much as restoring the report")
abstract class CheckReleaseExcludesArtemis : DefaultTask() {
    @get:Classpath
    abstract val allJars: ListProperty<RegularFile>

    @get:Classpath
    abstract val allDirectories: ListProperty<Directory>

    /** Path prefixes of classes that must not be in release. */
    @get:Input
    abstract val forbiddenPrefixes: ListProperty<String>

    /** Path prefix of the Artemis classes that remain in release (the no-op's public API). Their size is measured. */
    @get:Input
    abstract val artemisPrefix: Property<String>

    /** Upper limit, in bytes, of the total size of classes under [artemisPrefix]. */
    @get:Input
    abstract val maxArtemisBytes: Property<Long>

    /** An app class that must be present, so the check cannot pass by seeing nothing when its input is empty. */
    @get:Input
    abstract val requiredClass: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun run() {
        val classes = mutableListOf<ReleaseClasses.Entry>()
        allJars.get().forEach { jar ->
            ZipFile(jar.asFile).use { zip ->
                zip.entries().asSequence()
                    .filter { it.name.endsWith(".class") }
                    .forEach { classes += ReleaseClasses.Entry(it.name, jar.asFile.name, it.size) }
            }
        }
        allDirectories.get().forEach { dir ->
            val root = dir.asFile
            root.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.forEach {
                classes += ReleaseClasses.Entry(it.relativeTo(root).invariantSeparatorsPath, root.path, it.length())
            }
        }
        val result = ReleaseClasses.check(
            classes = classes,
            forbiddenPrefixes = forbiddenPrefixes.get(),
            artemisPrefix = artemisPrefix.get(),
            maxArtemisBytes = maxArtemisBytes.get(),
            requiredClass = requiredClass.get(),
        )
        result.failure?.let { throw GradleException(it) }
        report.get().asFile.writeText(result.report)
    }
}

internal object ReleaseClasses {
    /** A class file: its path, where it came from, and its uncompressed size. */
    class Entry(val path: String, val source: String, val size: Long)

    /** Either [failure] is set, or [report] holds what the check found. */
    class Result(val failure: String?, val report: String)

    fun check(classes: List<Entry>, forbiddenPrefixes: List<String>, artemisPrefix: String, maxArtemisBytes: Long, requiredClass: String): Result {
        // A class path seen twice counts once, with the size of the last one seen, as the release output holds one.
        val sizes = classes.associate { it.path to it.size }

        if (classes.none { it.path == requiredClass }) {
            return failure("$requiredClass not found among release classes. The check input may be wired incorrectly.")
        }

        val leaked = forbiddenPrefixes.associateWith { prefix -> classes.filter { it.path.startsWith(prefix) } }.filterValues { it.isNotEmpty() }
        if (leaked.isNotEmpty()) {
            val detail = leaked.entries.joinToString("\n") { (prefix, found) ->
                val sources = found.map { it.source }.distinct().joinToString(", ")
                "  $prefix — ${found.size} classes (from: $sources), e.g. ${found.first().path}"
            }
            return failure("The release output contains Artemis classes:\n$detail")
        }

        val artemis = sizes.filterKeys { it.startsWith(artemisPrefix) }
        val artemisBytes = artemis.values.sum()
        if (artemis.isEmpty()) {
            return failure("No classes under $artemisPrefix found among release classes. The no-op is not attached or the prefix is wrong.")
        }
        if (artemisBytes > maxArtemisBytes) {
            val largest = artemis.entries.sortedByDescending { it.value }.take(5).joinToString { "${it.key} ${it.value}B" }
            return failure(
                "Artemis classes add $artemisBytes bytes to release, over the limit of $maxArtemisBytes bytes (NFR-ISO-02). Largest: $largest",
            )
        }

        return Result(
            failure = null,
            report = "Checked ${classes.size} classes, no forbidden prefixes\n" +
                "${artemis.size} Artemis classes, $artemisBytes bytes (limit $maxArtemisBytes bytes, uncompressed .class)\n",
        )
    }

    private fun failure(message: String) = Result(message, "")
}

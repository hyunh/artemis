package hyunh.artemis.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Checks that THIRD_PARTY_NOTICES.txt covers everything packaged into the Host app, so a dependency cannot be added,
 * removed or replaced without its license notice.
 *
 * - Every library on the runtime classpath is listed by its coordinates, and nothing else is
 * - The notices of the native code inside Skiko were collected for the packaged Skiko version. Upgrading Skiko may change
 *   that code, so the notices must be reviewed again
 * - The packaged Java runtime is the one described, and its offer of source code is packaged with it
 */
@DisableCachingByDefault(because = "Produces no output; it only passes or fails")
abstract class CheckThirdPartyNotices : DefaultTask() {
    /** `group:name:version` of the libraries packaged into the app. */
    @get:Input
    abstract val libraries: SetProperty<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val notices: RegularFileProperty

    /** The `release` file of the JDK whose runtime is packaged. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jdkRelease: RegularFileProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val packagedLicenses: DirectoryProperty

    @get:Input
    abstract val packagedFiles: SetProperty<String>

    @TaskAction
    fun check() {
        val failures = ThirdPartyNotices.failures(
            notices = notices.get().asFile.readLines(),
            libraries = libraries.get(),
            jdkRelease = jdkRelease.get().asFile.readLines(),
        ) + packagedFiles.get().sorted().map { packagedLicenses.file(it).get().asFile }.filterNot { it.isFile && it.length() > 0 }
            .map { "Not packaged into the app: ${it.name}" }
        if (failures.isNotEmpty()) {
            throw GradleException("THIRD_PARTY_NOTICES.txt does not match the Host app:\n" + failures.joinToString("\n") { "  $it" })
        }
    }
}

internal object ThirdPartyNotices {
    private val listedLibrary = Regex("""^  ([\w.-]+:[\w.*-]+)$""")

    /**
     * What the [notices] lines lack or have too many of, for the packaged [libraries] (`group:name:version`) and the
     * packaged JDK's [jdkRelease] file.
     */
    fun failures(notices: List<String>, libraries: Set<String>, jdkRelease: List<String>): List<String> {
        val listed = notices.mapNotNull { listedLibrary.find(it)?.groupValues?.get(1) }.toSet()
        // The Skiko runtime has one artifact for each OS. They are listed as one.
        val packaged = libraries.map {
            it.substringBeforeLast(':').replace(Regex("skiko-awt-runtime-.+"), "skiko-awt-runtime-*")
        }.toSet()
        val skiko = libraries.single { it.startsWith("org.jetbrains.skiko:skiko-awt:") }.substringAfterLast(':')
        val release = jdkRelease.filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=').trim('"') }
        val expectedLines = listOf(
            "Skiko version: $skiko",
            "Java runtime: ${release["IMPLEMENTOR"]}, Java ${release["JAVA_VERSION"]?.substringBefore('.')}",
        )
        return buildList {
            (packaged - listed).sorted().forEach { add("Packaged but not listed: $it") }
            (listed - packaged).sorted().forEach { add("Listed but not packaged: $it") }
            expectedLines.filter { it !in notices }.forEach { add("Missing line (review the notices of that component): $it") }
        }
    }
}

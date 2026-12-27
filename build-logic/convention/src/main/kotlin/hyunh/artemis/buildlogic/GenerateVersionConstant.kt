package hyunh.artemis.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

/** Generates a constant holding VERSION_NAME from gradle.properties, so the version is written in one place. */
@CacheableTask
abstract class GenerateVersionConstant : DefaultTask() {
    @get:Input
    abstract val version: Property<String>

    @get:Input
    abstract val packageName: Property<String>

    @get:Input
    abstract val constantName: Property<String>

    /** Whether the constant is `internal` rather than public. */
    @get:Input
    abstract val internalConstant: Property<Boolean>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val file = outputDir.get().file("${packageName.get().replace('.', '/')}/Version.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(versionSource(packageName.get(), constantName.get(), internalConstant.get(), version.get()))
    }

    internal companion object {
        fun versionSource(packageName: String, constantName: String, internal: Boolean, version: String): String =
            """
            |// Generated from VERSION_NAME in gradle.properties. Do not edit.
            |package $packageName
            |
            |${if (internal) "internal " else ""}const val $constantName = "$version"
            |""".trimMargin()
    }
}

package hyunh.artemis.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File

/**
 * Checks that artemis-sdk-noop and artemis-sdk have the same public API.
 *
 * User apps add the SDK to debug and the no-op to release and compile the same code against both. If the app uses
 * public API present in only one of them, only that build type breaks, so the two modules' public APIs must always match.
 *
 * Reads the compiled classes and compares the public classes of [apiPackage] (excluding subpackages) and their public
 * and protected members, with the nullability Kotlin records on them (see [PublicApi]).
 *
 * Also compares the SDK's API with [baseline], the API as last accepted, so that a change to the API users compile
 * against is always made on purpose. With [update] set it writes the current API to [baseline] instead.
 */
@DisableCachingByDefault(because = "Its report is cheap to make, and with update set it writes a file in the repository")
abstract class CheckSameApiAsSdk : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sdkClasses: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val noopClasses: DirectoryProperty

    /** Class path of the package to compare (e.g. `hyunh/artemis/sdk`). */
    @get:Input
    abstract val apiPackage: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    /** The accepted public API, one line per class or member, committed to the repository. */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val baseline: RegularFileProperty

    /** Where [update] writes the API. The same file as [baseline]. */
    @get:Internal
    abstract val baselineTarget: RegularFileProperty

    /** Writes the current API to [baselineTarget] instead of comparing it with [baseline]. */
    @get:Input
    abstract val update: Property<Boolean>

    @TaskAction
    fun check() {
        val sdk = PublicApi.read(sdkClasses.get().asFile, apiPackage.get())
        val noop = PublicApi.read(noopClasses.get().asFile, apiPackage.get())
        if (sdk.isEmpty() || noop.isEmpty()) {
            throw GradleException("No public API found (SDK ${sdk.size}, no-op ${noop.size}). The class paths may be wired incorrectly.")
        }
        PublicApi.sdkNoopDifference(sdk, noop)?.let { throw GradleException(it) }
        val dump = sdk.joinToString("\n", postfix = "\n")
        report.get().asFile.writeText(dump)
        val target = baselineTarget.get().asFile
        if (update.get()) {
            target.parentFile.mkdirs()
            target.writeText(dump)
            return
        }
        val accepted = baseline.orNull?.asFile?.readLines()
            ?: throw GradleException("No accepted public API at $target. Run ./gradlew updateSdkApi and commit the file.")
        PublicApi.baselineDifference(sdk, accepted, target.name)?.let { throw GradleException(it) }
    }
}

/**
 * The public API of one package of compiled classes, one line per class or member.
 *
 * Kotlin `internal` members are public in bytecode but their names carry a `$`, so they are left out. `internal`
 * constructors keep their names, however, and are included; keep them in the same shape in the SDK and the no-op.
 */
internal object PublicApi {
    fun read(root: File, apiPackage: String): Set<String> {
        val dir = root.resolve(apiPackage)
        val classes = dir.listFiles { f -> f.isFile && f.name.endsWith(".class") }.orEmpty()
        return classes.flatMap { file ->
            val lines = mutableListOf<String>()
            ClassReader(file.readBytes()).accept(ApiVisitor(lines), ClassReader.SKIP_CODE)
            lines
        }.toSortedSet()
    }

    /** Why the SDK's and the no-op's APIs differ, or `null` when they are the same. */
    fun sdkNoopDifference(sdk: Set<String>, noop: Set<String>): String? {
        val onlySdk = sdk - noop
        val onlyNoop = noop - sdk
        if (onlySdk.isEmpty() && onlyNoop.isEmpty()) return null
        val detail = buildString {
            onlySdk.forEach { appendLine("  only in SDK:   $it") }
            onlyNoop.forEach { appendLine("  only in no-op: $it") }
        }
        return "artemis-sdk and artemis-sdk-noop have different public APIs:\n$detail"
    }

    /** Why the SDK's API differs from the [accepted] lines of [fileName], or `null` when it does not. */
    fun baselineDifference(sdk: Set<String>, accepted: List<String>, fileName: String): String? {
        val acceptedSet = accepted.filter { it.isNotBlank() }.toSortedSet()
        val added = sdk - acceptedSet
        val removed = acceptedSet - sdk
        if (added.isEmpty() && removed.isEmpty()) return null
        val detail = buildString {
            removed.forEach { appendLine("  - $it") }
            added.forEach { appendLine("  + $it") }
        }
        return "The public API of artemis-sdk differs from the accepted API in $fileName:\n$detail" +
            "If the change is intended, run ./gradlew updateSdkApi and commit the file."
    }

    // Not named `api`: ASM visitors have a field of that name, which would hide it in the nested visitors.
    private class ApiVisitor(private val lines: MutableList<String>) : ClassVisitor(Opcodes.ASM9) {
        private var className = ""
        private var public = false

        override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
            className = name
            public = access and Opcodes.ACC_PUBLIC != 0
            if (public) lines += "class $name : $superName ${interfaces.orEmpty().sorted()}"
        }

        override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
            if (!public || !isApi(access, name)) return null
            var nullability = ""
            return object : FieldVisitor(Opcodes.ASM9) {
                override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                    nullabilityOf(descriptor)?.let { nullability = " $it" }
                    return null
                }

                override fun visitEnd() {
                    lines += "field $className.$name $descriptor$nullability"
                }
            }
        }

        override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
            if (!public || !isApi(access, name)) return null
            var returns = ""
            val parameters = sortedMapOf<Int, String>()
            return object : MethodVisitor(Opcodes.ASM9) {
                override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                    nullabilityOf(descriptor)?.let { returns = " returns $it" }
                    return null
                }

                override fun visitParameterAnnotation(parameter: Int, descriptor: String, visible: Boolean): AnnotationVisitor? {
                    nullabilityOf(descriptor)?.let { parameters[parameter] = it }
                    return null
                }

                override fun visitEnd() {
                    val params = if (parameters.isEmpty()) "" else " params ${parameters.entries.joinToString(",") { "${it.key}:${it.value}" }}"
                    lines += "method $className.$name$descriptor$returns$params"
                }
            }
        }
    }

    /** `NotNull` or `Nullable` for the annotations Kotlin writes on declarations; `null` for any other annotation. */
    private fun nullabilityOf(annotation: String): String? = when (annotation) {
        "Lorg/jetbrains/annotations/NotNull;" -> "NotNull"
        "Lorg/jetbrains/annotations/Nullable;" -> "Nullable"
        else -> null
    }

    private fun isApi(access: Int, name: String): Boolean {
        val visible = access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED) != 0
        val generated = access and (Opcodes.ACC_SYNTHETIC or Opcodes.ACC_BRIDGE) != 0
        return visible && !generated && '$' !in name
    }
}

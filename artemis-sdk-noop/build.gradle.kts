plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.maven.publish)
}

// Artemis for release builds. Same public API as artemis-sdk, but does nothing.
// Users add artemis-sdk to debug and this module to release, keeping app code unchanged.
// It has no manifest provider, socket or capture code, and does not depend on core, proto or protobuf.
android {
    namespace = "hyunh.artemis.sdk.noop"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
        // AGP defaults this to our compileSdk, which would force user apps onto the same compileSdk. The public API uses
        // no Android types, so require nothing beyond minSdk.
        aarMetadata {
            minCompileSdk = libs.versions.android.minSdk.get().toInt()
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    // compileOnly for the same reason as in artemis-sdk: it does not bump the user app's OkHttp version.
    compileOnly(libs.okhttp.min)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.okhttp.latest)
    testImplementation(libs.okhttp.mockwebserver.latest)
}

/**
 * Generates the SDK version constant from VERSION_NAME in gradle.properties, so the version is written in one place and
 * matches artemis-sdk. It goes in a subpackage so it is not part of the public API compared with the SDK.
 */
abstract class GenerateSdkVersion : DefaultTask() {
    @get:Input
    abstract val version: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val file = outputDir.get().file("hyunh/artemis/sdk/noop/Version.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            |// Generated from VERSION_NAME in gradle.properties. Do not edit.
            |package hyunh.artemis.sdk.noop
            |
            |internal const val SDK_VERSION = "${version.get()}"
            |""".trimMargin(),
        )
    }
}

val generateSdkVersion by tasks.registering(GenerateSdkVersion::class) {
    version.set(providers.gradleProperty("VERSION_NAME"))
    outputDir.set(layout.buildDirectory.dir("generated/source/sdkVersion"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.kotlin?.addGeneratedSourceDirectory(generateSdkVersion, GenerateSdkVersion::outputDir)
    }
}

/**
 * Checks that this module and artemis-sdk have the same public API.
 *
 * User apps add the SDK to debug and this module to release and compile the same code against both. If the app uses
 * public API present in only one of them, only that build type breaks, so the two modules' public APIs must always match.
 *
 * Reads the compiled classes and compares the public classes of the `hyunh.artemis.sdk` package (excluding
 * subpackages) and their public and protected members, with the nullability Kotlin records on them. Kotlin `internal`
 * members are public in bytecode but their names carry a `$`, so they are excluded. `internal` constructors keep their
 * names, however, and are compared; keep them in the same shape in both modules.
 *
 * Also compares the SDK's API with [baseline], the API as last accepted, so that a change to the API users compile
 * against is always made on purpose. With [update] set it writes the current API to [baseline] instead.
 */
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
        val sdk = publicApi(sdkClasses.get().asFile)
        val noop = publicApi(noopClasses.get().asFile)
        if (sdk.isEmpty() || noop.isEmpty()) {
            throw GradleException("No public API found (SDK ${sdk.size}, no-op ${noop.size}). The class paths may be wired incorrectly.")
        }
        val onlySdk = sdk - noop
        val onlyNoop = noop - sdk
        if (onlySdk.isNotEmpty() || onlyNoop.isNotEmpty()) {
            val detail = buildString {
                onlySdk.forEach { appendLine("  only in SDK:   $it") }
                onlyNoop.forEach { appendLine("  only in no-op: $it") }
            }
            throw GradleException("artemis-sdk and artemis-sdk-noop have different public APIs:\n$detail")
        }
        val dump = sdk.joinToString("\n", postfix = "\n")
        report.get().asFile.writeText(dump)
        val target = baselineTarget.get().asFile
        if (update.get()) {
            target.parentFile.mkdirs()
            target.writeText(dump)
            return
        }
        val accepted = baseline.orNull?.asFile?.readLines()?.filter { it.isNotBlank() }?.toSortedSet()
            ?: throw GradleException("No accepted public API at $target. Run ./gradlew updateSdkApi and commit the file.")
        val added = sdk - accepted
        val removed = accepted - sdk
        if (added.isNotEmpty() || removed.isNotEmpty()) {
            val detail = buildString {
                removed.forEach { appendLine("  - $it") }
                added.forEach { appendLine("  + $it") }
            }
            throw GradleException(
                "The public API of artemis-sdk differs from the accepted API in ${target.name}:\n$detail" +
                    "If the change is intended, run ./gradlew updateSdkApi and commit the file.",
            )
        }
    }

    private fun publicApi(root: File): Set<String> {
        val dir = root.resolve(apiPackage.get())
        val classes = dir.listFiles { f -> f.isFile && f.name.endsWith(".class") }.orEmpty()
        return classes.flatMap { file ->
            val api = mutableListOf<String>()
            org.objectweb.asm.ClassReader(file.readBytes()).accept(
                object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                    private var className = ""
                    private var public = false

                    override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
                        className = name
                        public = access and org.objectweb.asm.Opcodes.ACC_PUBLIC != 0
                        if (public) api += "class $name : $superName ${interfaces.orEmpty().sorted()}"
                    }

                    override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): org.objectweb.asm.FieldVisitor? {
                        if (!public || !isApi(access, name)) return null
                        var nullability = ""
                        return object : org.objectweb.asm.FieldVisitor(org.objectweb.asm.Opcodes.ASM9) {
                            override fun visitAnnotation(descriptor: String, visible: Boolean): org.objectweb.asm.AnnotationVisitor? {
                                nullabilityOf(descriptor)?.let { nullability = " $it" }
                                return null
                            }

                            override fun visitEnd() {
                                api += "field $className.$name $descriptor$nullability"
                            }
                        }
                    }

                    override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): org.objectweb.asm.MethodVisitor? {
                        if (!public || !isApi(access, name)) return null
                        var returns = ""
                        val parameters = sortedMapOf<Int, String>()
                        return object : org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                            override fun visitAnnotation(descriptor: String, visible: Boolean): org.objectweb.asm.AnnotationVisitor? {
                                nullabilityOf(descriptor)?.let { returns = " returns $it" }
                                return null
                            }

                            override fun visitParameterAnnotation(parameter: Int, descriptor: String, visible: Boolean): org.objectweb.asm.AnnotationVisitor? {
                                nullabilityOf(descriptor)?.let { parameters[parameter] = it }
                                return null
                            }

                            override fun visitEnd() {
                                val params = if (parameters.isEmpty()) "" else " params ${parameters.entries.joinToString(",") { "${it.key}:${it.value}" }}"
                                api += "method $className.$name$descriptor$returns$params"
                            }
                        }
                    }
                },
                org.objectweb.asm.ClassReader.SKIP_CODE,
            )
            api
        }.toSortedSet()
    }

    /** `NotNull` or `Nullable` for the annotations Kotlin writes on declarations; `null` for any other annotation. */
    private fun nullabilityOf(annotation: String): String? = when (annotation) {
        "Lorg/jetbrains/annotations/NotNull;" -> "NotNull"
        "Lorg/jetbrains/annotations/Nullable;" -> "Nullable"
        else -> null
    }

    private fun isApi(access: Int, name: String): Boolean {
        val visible = access and (org.objectweb.asm.Opcodes.ACC_PUBLIC or org.objectweb.asm.Opcodes.ACC_PROTECTED) != 0
        val generated = access and (org.objectweb.asm.Opcodes.ACC_SYNTHETIC or org.objectweb.asm.Opcodes.ACC_BRIDGE) != 0
        return visible && !generated && '$' !in name
    }
}

val checkSameApiAsSdk by tasks.registering(CheckSameApiAsSdk::class) {
    group = "verification"
    description = "Checks that the public API matches artemis-sdk."
    // Compares the release variant of both modules. It points directly at another module's output location, so it
    // depends on the compile tasks.
    dependsOn(":artemis-sdk:compileReleaseKotlin", "compileReleaseKotlin")
    sdkClasses.set(rootProject.layout.projectDirectory.dir("artemis-sdk/build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"))
    noopClasses.set(layout.buildDirectory.dir("intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"))
    apiPackage.set("hyunh/artemis/sdk")
    report.set(layout.buildDirectory.file("reports/checkSameApiAsSdk.txt"))
    val accepted = rootProject.layout.projectDirectory.file("artemis-sdk/api/artemis-sdk.api")
    baselineTarget.set(accepted)
    baseline.set(providers.provider { accepted.takeIf { it.asFile.exists() } })
    update.set(false)
}

// Accepts the SDK's current public API: writes it to artemis-sdk/api/artemis-sdk.api for committing.
val updateSdkApi by rootProject.tasks.registering(CheckSameApiAsSdk::class) {
    group = "verification"
    description = "Writes the public API of artemis-sdk to the accepted API file."
    dependsOn(":artemis-sdk:compileReleaseKotlin", ":artemis-sdk-noop:compileReleaseKotlin")
    sdkClasses.set(rootProject.layout.projectDirectory.dir("artemis-sdk/build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"))
    noopClasses.set(layout.buildDirectory.dir("intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"))
    apiPackage.set("hyunh/artemis/sdk")
    report.set(layout.buildDirectory.file("reports/updateSdkApi.txt"))
    baselineTarget.set(rootProject.layout.projectDirectory.file("artemis-sdk/api/artemis-sdk.api"))
    update.set(true)
    outputs.upToDateWhen { false }
}

tasks.named("check") { dependsOn(checkSameApiAsSdk) }

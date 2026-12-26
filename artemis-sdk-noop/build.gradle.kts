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
 * subpackages) and their public and protected members. Kotlin `internal` members are public in bytecode but their
 * names carry a `$`, so they are excluded. `internal` constructors keep their names, however, and are compared; keep
 * them in the same shape in both modules.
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
        report.get().asFile.writeText(sdk.joinToString("\n", postfix = "\n"))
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
                        if (public && isApi(access, name)) api += "field $className.$name $descriptor"
                        return null
                    }

                    override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): org.objectweb.asm.MethodVisitor? {
                        if (public && isApi(access, name)) api += "method $className.$name$descriptor"
                        return null
                    }
                },
                org.objectweb.asm.ClassReader.SKIP_CODE,
            )
            api
        }.toSortedSet()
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
}

tasks.named("check") { dependsOn(checkSameApiAsSdk) }

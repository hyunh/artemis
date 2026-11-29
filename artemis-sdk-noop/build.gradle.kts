plugins {
    alias(libs.plugins.android.library)
}

// release 빌드용 Artemis. artemis-sdk와 같은 공개 API를 갖되 아무 일도 하지 않는다.
// 사용자는 debug에 artemis-sdk, release에 이 모듈을 붙이고 앱 코드는 그대로 둔다.
// 매니페스트 provider·소켓·수집 코드가 없고, core·proto·protobuf에도 의존하지 않는다.
android {
    namespace = "hyunh.artemis.sdk.noop"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    // artemis-sdk와 같은 이유로 compileOnly다. 사용자 앱의 OkHttp 버전을 끌어올리지 않는다.
    compileOnly(libs.okhttp.min)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.okhttp.latest)
    testImplementation(libs.okhttp.mockwebserver.latest)
}

/**
 * 이 모듈과 artemis-sdk의 공개 API가 같은지 검사한다.
 *
 * 사용자 앱은 debug에 SDK, release에 이 모듈을 붙이고 같은 코드로 컴파일한다. 한쪽에만 있는 공개 API를
 * 앱이 쓰면 그 빌드 타입만 깨지므로, 두 모듈의 공개 API는 늘 같아야 한다.
 *
 * 컴파일된 클래스를 읽어 `hyunh.artemis.sdk` 패키지(하위 패키지 제외)의 공개 클래스와 그 public·protected
 * 멤버를 비교한다. Kotlin `internal` 멤버는 바이트코드에서 public이지만 이름에 `$`가 붙으므로 제외한다.
 * 단 `internal` 생성자는 이름이 바뀌지 않아 비교에 들어간다. 두 모듈에서 같은 모양으로 둔다.
 */
abstract class CheckSameApiAsSdk : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sdkClasses: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val noopClasses: DirectoryProperty

    /** 비교할 패키지의 클래스 경로 (예: `hyunh/artemis/sdk`). */
    @get:Input
    abstract val apiPackage: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val sdk = publicApi(sdkClasses.get().asFile)
        val noop = publicApi(noopClasses.get().asFile)
        if (sdk.isEmpty() || noop.isEmpty()) {
            throw GradleException("공개 API를 찾지 못했다 (SDK ${sdk.size}개, no-op ${noop.size}개). 클래스 경로가 잘못 연결되었을 수 있다.")
        }
        val onlySdk = sdk - noop
        val onlyNoop = noop - sdk
        if (onlySdk.isNotEmpty() || onlyNoop.isNotEmpty()) {
            val detail = buildString {
                onlySdk.forEach { appendLine("  SDK에만 있음:   $it") }
                onlyNoop.forEach { appendLine("  no-op에만 있음: $it") }
            }
            throw GradleException("artemis-sdk와 artemis-sdk-noop의 공개 API가 다르다:\n$detail")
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
    description = "artemis-sdk와 공개 API가 같은지 검사한다."
    // 두 모듈 모두 release 변형을 비교한다. 다른 모듈의 산출물 위치를 직접 가리키므로 컴파일 태스크에 의존한다.
    dependsOn(":artemis-sdk:compileReleaseKotlin", "compileReleaseKotlin")
    sdkClasses.set(rootProject.layout.projectDirectory.dir("artemis-sdk/build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"))
    noopClasses.set(layout.buildDirectory.dir("intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"))
    apiPackage.set("hyunh/artemis/sdk")
    report.set(layout.buildDirectory.file("reports/checkSameApiAsSdk.txt"))
}

tasks.named("check") { dependsOn(checkSameApiAsSdk) }

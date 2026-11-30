package hyunh.artemis.sdk.internal.layout

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.WindowCapture
import hyunh.artemis.sdk.internal.ArtemisLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * 실제 화면을 캡처한다.
 *
 * 1. 메인 스레드에 한 번 들어가 창 목록·View 트리·Compose semantics를 값으로 복사하고, 스크린샷 복사(PixelCopy)를
 *    걸어 두고 바로 나온다. 트리와 스크린샷이 같은 시점을 보게 된다
 * 2. 호출한 스레드(메인 스레드가 아니다)에서 PixelCopy 결과를 기다려 JPEG로 인코딩하고, 트리를 노드 목록으로 만든다
 *
 * API 24~25에는 PixelCopy가 없어 창마다 메인 스레드에 한 번씩 더 들어가 절반 해상도로 그린다.
 */
internal class AndroidLayoutCapturer(
    private val log: ArtemisLog,
    private val packageName: String,
) : LayoutCapturer {
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val sdkInt = Build.VERSION.SDK_INT

    override suspend fun capture(): CapturedLayout {
        val started = System.nanoTime()
        val pass = onMainThread { snapshot() }
        if (pass.windows.isEmpty()) throw LayoutCaptureException("보이는 창이 없다. 앱이 화면에 떠 있지 않을 수 있다")

        var drawNanos = 0L
        val assembler = TreeAssembler()
        val unsupported = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val windows = pass.windows.map { window ->
            // 스크린샷이 실패해도 트리는 보낸다.
            val screenshot = try {
                when (val shot = window.shot) {
                    PendingShot.Unsupported -> null.also { unsupported += window.title }
                    PendingShot.Failed -> null.also { failed += window.title }
                    is PendingShot.Copy -> awaitCopy(shot, window.bounds) ?: null.also { failed += window.title }
                    is PendingShot.Software -> {
                        val drawStarted = System.nanoTime()
                        val bitmap = onMainThread { drawHalf(shot.root) }
                        drawNanos += System.nanoTime() - drawStarted
                        encode(bitmap, SOFTWARE_SCALE)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                log.warn("스크린샷을 만들지 못했다: ${window.title}", t)
                failed += window.title
                null
            }
            WindowCapture(window.title, window.bounds, screenshot, assembler.assemble(window.root))
        }

        val nodeCount = windows.sumOf { it.nodes.size }
        log.info(
            "레이아웃 캡처: 창 ${windows.size}개, 노드 ${nodeCount}개, 메인 스레드 ${pass.mainNanos.ms()}ms" +
                (if (drawNanos > 0) " + 그리기 ${drawNanos.ms()}ms" else "") +
                ", 전체 ${(System.nanoTime() - started).ms()}ms",
        )
        return CapturedLayout(pass.density, windows, pass.notes + screenshotNotes(sdkInt, unsupported, failed))
    }

    /** 메인 스레드에서 돈다. 값을 복사하고 스크린샷을 걸어 두기만 한다. */
    private fun snapshot(): MainPass {
        val started = System.nanoTime()
        val roots = windowRoots().filter {
            it.isAttachedToWindow && it.visibility == View.VISIBLE && it.windowVisibility == View.VISIBLE &&
                it.width > 0 && it.height > 0
        }
        val budget = NodeBudget()
        val notes = LinkedHashSet<String>()
        val snapshotter = ViewSnapshotter(budget, notes)
        val windows = bottomToTop(roots, ::windowType).mapNotNull { root ->
            val activity = activityOf(root)
            val isActivityWindow = activity != null && activity.window?.decorView === root
            val params = root.layoutParams as? WindowManager.LayoutParams
            val title = windowTitle(activity?.javaClass?.simpleName, isActivityWindow, params?.title?.toString(), packageName, windowType(root))
            val tree = snapshotter.snapshot(root) ?: return@mapNotNull null
            PendingWindow(title, tree.bounds, tree, startScreenshot(root, activity, isActivityWindow))
        }
        budget.note()?.let(notes::add)
        val density = roots.firstOrNull()?.resources?.displayMetrics?.density ?: Resources.getSystem().displayMetrics.density
        return MainPass(windows, density, notes.toList(), System.nanoTime() - started)
    }

    private fun windowType(root: View): Int = (root.layoutParams as? WindowManager.LayoutParams)?.type ?: 0

    /** 메인 스레드에서 돈다. 실패해도 트리는 보내야 하므로 예외를 던지지 않는다. */
    private fun startScreenshot(root: View, activity: Activity?, isActivityWindow: Boolean): PendingShot = try {
        when (screenshotMethod(sdkInt, isActivityWindow)) {
            ScreenshotMethod.PixelCopyView -> copyView(root)
            ScreenshotMethod.PixelCopyWindow -> copyWindow(checkNotNull(activity), root)
            ScreenshotMethod.SoftwareHalf -> PendingShot.Software(root)
            ScreenshotMethod.None -> PendingShot.Unsupported
        }
    } catch (t: Throwable) {
        log.warn("스크린샷을 시작하지 못했다", t)
        PendingShot.Failed
    }

    // screenshotMethod가 API 34 이상에서만 고른다. 부르는 곳이 한 군데뿐인 private 함수라 요구 레벨을 전파하지 않는다.
    @TargetApi(34)
    @SuppressLint("UseRequiresApi")
    private fun copyView(root: View): PendingShot {
        val result = CompletableDeferred<Bitmap?>()
        val request = PixelCopy.Request.Builder.ofWindow(root).build()
        // 결과는 PixelCopy의 스레드에서 바로 받는다. 기다리는 쪽에 넘기기만 한다.
        PixelCopy.request(request, Runnable::run) { copied ->
            result.complete(if (copied.status == PixelCopy.SUCCESS) copied.bitmap else null)
        }
        return PendingShot.Copy(result)
    }

    // screenshotMethod가 API 26 이상에서만 고른다. 부르는 곳이 한 군데뿐인 private 함수라 요구 레벨을 전파하지 않는다.
    @TargetApi(26)
    @SuppressLint("UseRequiresApi")
    private fun copyWindow(activity: Activity, root: View): PendingShot {
        val result = CompletableDeferred<Bitmap?>()
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(
            checkNotNull(activity.window),
            bitmap,
            { status -> result.complete(if (status == PixelCopy.SUCCESS) bitmap else null) },
            mainHandler,
        )
        return PendingShot.Copy(result)
    }

    /** 메인 스레드에서 돈다. */
    private fun drawHalf(root: View): Bitmap {
        val width = max(1, (root.width * SOFTWARE_SCALE).roundToInt())
        val height = max(1, (root.height * SOFTWARE_SCALE).roundToInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(SOFTWARE_SCALE, SOFTWARE_SCALE)
        root.draw(canvas)
        return bitmap
    }

    /** PixelCopy 결과를 기다려 인코딩한다. 실패하면 `null`. */
    private suspend fun awaitCopy(shot: PendingShot.Copy, bounds: Rect): Screenshot? {
        val bitmap = withTimeoutOrNull(COPY_TIMEOUT) { shot.result.await() } ?: return null
        val cropped = surfaceInset(bitmap.width, bitmap.height, bounds.width, bounds.height)?.let { (dx, dy) ->
            Bitmap.createBitmap(bitmap, dx, dy, bounds.width, bounds.height).also { bitmap.recycle() }
        } ?: bitmap
        return encode(cropped, 1f)
    }

    private fun encode(bitmap: Bitmap, scale: Float): Screenshot = try {
        val out = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) { "JPEG로 인코딩하지 못했다" }
        Screenshot(out.toByteArray(), bitmap.width, bitmap.height, scale)
    } finally {
        bitmap.recycle()
    }

    /**
     * 메인 스레드에서 [block]을 돌려 결과를 받는다. [block]의 예외는 메인 스레드에서 잡아 여기서 던진다.
     * 메인 스레드가 [MAIN_TIMEOUT] 안에 받아 주지 않으면 실패한다. 그 전에 취소되면 걸어 둔 작업을 거둔다.
     */
    private suspend fun <T : Any> onMainThread(block: () -> T): T =
        withTimeoutOrNull(MAIN_TIMEOUT) {
            suspendCancellableCoroutine { continuation ->
                val task = Runnable {
                    if (continuation.isActive) continuation.resumeWith(runCatching(block))
                }
                mainHandler.post(task)
                continuation.invokeOnCancellation { mainHandler.removeCallbacks(task) }
            }
        } ?: throw LayoutCaptureException("메인 스레드가 ${MAIN_TIMEOUT.inWholeSeconds}초 안에 응답하지 않았다")

    private fun Long.ms(): String = "%.1f".format(this / 1_000_000.0)

    private class MainPass(val windows: List<PendingWindow>, val density: Float, val notes: List<String>, val mainNanos: Long)

    private class PendingWindow(val title: String, val bounds: Rect, val root: RawView, val shot: PendingShot)

    private sealed interface PendingShot {
        class Copy(val result: CompletableDeferred<Bitmap?>) : PendingShot

        class Software(val root: View) : PendingShot

        data object Unsupported : PendingShot

        data object Failed : PendingShot
    }

    private companion object {
        val MAIN_TIMEOUT: Duration = 2.seconds
        val COPY_TIMEOUT: Duration = 2.seconds
        const val JPEG_QUALITY = 80
    }
}

/** 이 프로세스에 붙은 모든 창의 루트 View. 메인 스레드에서 부른다. */
private fun windowRoots(): List<View> =
    if (Build.VERSION.SDK_INT >= 29) WindowInspector.getGlobalWindowViews() else windowRootsByReflection()

/** API 28 이하에는 공개 API가 없어 프레임워크의 창 목록을 직접 읽는다. 읽지 못하면 실패로 끝난다. */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
private fun windowRootsByReflection(): List<View> {
    val global = Class.forName("android.view.WindowManagerGlobal")
    val instance = global.getMethod("getInstance").invoke(null)
    val views = global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance)
    return (views as List<*>).filterIsInstance<View>()
}

/**
 * 창이 속한 액티비티. 창 루트(DecorView)의 context는 액티비티가 아니므로 내용 View의 context에서 찾는다.
 * 다이얼로그 창도 그 다이얼로그를 띄운 액티비티가 나온다.
 */
private fun activityOf(root: View): Activity? {
    var context: Context? = (root.findViewById<View>(android.R.id.content) ?: root).context
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}

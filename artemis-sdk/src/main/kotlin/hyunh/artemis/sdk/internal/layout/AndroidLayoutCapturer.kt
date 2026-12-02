package hyunh.artemis.sdk.internal.layout

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
 * 2. 호출한 스레드(메인 스레드가 아니다)에서 PixelCopy 결과를 기다려 창들을 한 장에 합성하고, 창마다 자기 영역을
 *    JPEG로 인코딩한다. 트리를 노드 목록으로 만든다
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
        val unsupported = mutableListOf<String>()
        val failed = mutableListOf<String>()
        // 창마다 표면 이미지를 받는다. 스크린샷이 실패해도 트리는 보낸다.
        val images = ArrayList<Bitmap?>(pass.windows.size)
        val screenshots: List<Screenshot?>
        try {
            for (window in pass.windows) {
                images += try {
                    when (val shot = window.shot) {
                        PendingShot.Unsupported -> null.also { unsupported += window.title }
                        PendingShot.Failed -> null.also { failed += window.title }
                        is PendingShot.Copy -> withTimeoutOrNull(COPY_TIMEOUT) { shot.result.await() } ?: null.also { failed += window.title }
                        is PendingShot.Software -> {
                            val drawStarted = System.nanoTime()
                            onMainThread { drawHalf(shot.root) }.also { drawNanos += System.nanoTime() - drawStarted }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    log.warn("스크린샷을 만들지 못했다: ${window.title}", t)
                    failed += window.title
                    null
                }
            }
            val scale = if (pass.windows.any { it.shot is PendingShot.Software }) SOFTWARE_SCALE else 1f
            screenshots = composite(pass.windows, images, scale, failed)
        } finally {
            images.forEach { it?.recycle() }
        }

        val assembler = TreeAssembler()
        val windows = pass.windows.mapIndexed { index, window ->
            WindowCapture(window.title, window.bounds, screenshots[index], assembler.assemble(window.root))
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
            val dimAmount = params?.takeIf { it.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0 }?.dimAmount ?: 0f
            PendingWindow(title, tree.bounds, tree, startScreenshot(root, activity, isActivityWindow), dimAmount)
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

    /**
     * 창 표면 이미지([images], 창과 같은 순서)를 화면 크기의 한 장에 아래 창부터 합성하고, 창마다 자기 영역을 잘라
     * 인코딩한다. 메인 스레드 밖에서 돈다. [images]는 부르는 쪽이 정리한다.
     *
     * 위 창의 투명·반투명한 부분과 그림자, 다이얼로그 뒤를 어둡게 하는 효과가 아래 창과 섞이므로 잘라 낸 이미지는 그
     * 영역에 실제로 보이는 모습이다. 이미지가 없는 창은 스크린샷도 없다. 합성이 실패하면 모든 창이 스크린샷 없이 간다.
     */
    private fun composite(windows: List<PendingWindow>, images: List<Bitmap?>, scale: Float, failed: MutableList<String>): List<Screenshot?> {
        if (images.all { it == null }) return windows.map { null }
        singleWindow(windows, images, scale, failed)?.let { return it }
        val (width, height) = compositeSize(windows.map { it.bounds }, scale)
        var screen: Bitmap? = null
        return try {
            val target = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { screen = it }
            val canvas = Canvas(target)
            canvas.drawColor(Color.BLACK)
            windows.forEachIndexed { index, window ->
                val image = images[index] ?: return@forEachIndexed
                val dim = dimAlpha(window.dimAmount)
                if (dim > 0) canvas.drawColor(Color.argb(dim, 0, 0, 0))
                val (x, y) = imageOrigin(window.bounds, image.width, image.height, scale)
                drawImage(canvas, image, x, y)
            }
            // 같은 영역은 한 번만 인코딩한다. 화면 전체를 덮는 창(바텀시트 등)은 액티비티 창과 영역이 같다.
            val encoded = HashMap<Rect, Screenshot>()
            windows.mapIndexed { index, window ->
                if (images[index] == null) return@mapIndexed null
                try {
                    val area = checkNotNull(cropRect(window.bounds, scale, width, height)) { "창이 화면 밖에 있다" }
                    encoded.getOrPut(area) {
                        if (area.width == width && area.height == height) {
                            encode(target, scale, recycle = false)
                        } else {
                            encode(Bitmap.createBitmap(target, area.left, area.top, area.width, area.height), scale)
                        }
                    }
                } catch (t: Throwable) {
                    log.warn("스크린샷을 만들지 못했다: ${window.title}", t)
                    failed += window.title
                    null
                }
            }
        } catch (t: Throwable) {
            log.warn("스크린샷을 합성하지 못했다", t)
            windows.forEachIndexed { index, window -> if (images[index] != null) failed += window.title }
            windows.map { null }
        } finally {
            screen?.recycle()
        }
    }

    /**
     * 찍힌 창이 하나뿐이고 표면이 창과 크기가 같으면 합성할 것이 없으므로 그 이미지를 그대로 인코딩한다. 일반적인 화면
     * (창 하나)에서 합성 비용을 들이지 않는다. 해당하지 않으면 `null`.
     */
    private fun singleWindow(windows: List<PendingWindow>, images: List<Bitmap?>, scale: Float, failed: MutableList<String>): List<Screenshot?>? {
        val index = images.indexOfFirst { it != null }.takeIf { images.count { it != null } == 1 } ?: return null
        val image = images[index] ?: return null
        val bounds = windows[index].bounds
        if (imageOrigin(bounds, image.width, image.height, scale) != (bounds.left * scale).roundToInt() to (bounds.top * scale).roundToInt()) return null
        val shot = try {
            encode(image, scale, recycle = false)
        } catch (t: Throwable) {
            log.warn("스크린샷을 만들지 못했다: ${windows[index].title}", t)
            failed += windows[index].title
            null
        }
        return windows.indices.map { if (it == index) shot else null }
    }

    /** 소프트웨어 Canvas는 하드웨어 비트맵을 그리지 못하므로, 그런 이미지는 복사해 그린다. */
    private fun drawImage(canvas: Canvas, image: Bitmap, x: Int, y: Int) {
        val drawable = if (Build.VERSION.SDK_INT >= 26 && image.config == Bitmap.Config.HARDWARE) {
            image.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            image
        }
        try {
            canvas.drawBitmap(drawable, x.toFloat(), y.toFloat(), null)
        } finally {
            if (drawable !== image) drawable.recycle()
        }
    }

    /** JPEG로 인코딩한다. [recycle]이면 끝난 뒤 [bitmap]을 정리한다. */
    private fun encode(bitmap: Bitmap, scale: Float, recycle: Boolean = true): Screenshot = try {
        val out = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) { "JPEG로 인코딩하지 못했다" }
        Screenshot(out.toByteArray(), bitmap.width, bitmap.height, scale)
    } finally {
        if (recycle) bitmap.recycle()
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

    /** @property dimAmount 이 창이 뒤를 어둡게 하는 정도(0~1). 어둡게 하지 않으면 0 */
    private class PendingWindow(val title: String, val bounds: Rect, val root: RawView, val shot: PendingShot, val dimAmount: Float)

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

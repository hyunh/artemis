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
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.DeviceSettings
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.WindowCapture
import hyunh.artemis.sdk.internal.ArtemisLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Captures the real screen.
 *
 * 1. On the main thread, copies the window list, View trees and Compose semantics into values, and once the trees are
 *    fully read, starts the screenshot copies (PixelCopy). To avoid holding the main thread longer than [MAIN_SLICE] at
 *    a time, the work is split into slices by node and enters the main thread several times. With few nodes it
 *    finishes in one slice and the trees and screenshots see the same moment. If the screen was redrawn between
 *    slices, parts of the tree may hold values from different moments, which is reported as a note
 * 2. On the calling thread (not the main thread), waits for the PixelCopy results, composites the windows into one
 *    image and encodes each window's own area as JPEG. Turns the trees into node lists
 *
 * API 24-25 have no PixelCopy, so each window takes one more trip to the main thread to be drawn at half resolution.
 *
 * An auto-refresh capture ([CaptureOptions.live]) takes its screenshots at [CaptureOptions.screenshotScale] by having
 * PixelCopy scale them down into a smaller bitmap. A full-resolution copy delays the app's frames while the screen is
 * moving; a half-resolution one did not. Below API 34 it takes no screenshots ([liveScreenshotsAvailable]).
 */
internal class AndroidLayoutCapturer(
    private val log: ArtemisLog,
    private val packageName: String,
    /** Whether the Host has turned Composition tree recording on. */
    private val recorder: CompositionRecorder = CompositionRecorder.Unsupported,
) : LayoutCapturer {
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val sdkInt = Build.VERSION.SDK_INT

    /** Main thread only. */
    private val viewKeys = ViewKeys()
    private val surfaceSizes = SurfaceSizes()

    /** Capture thread only. Captures run one at a time. */
    private val sourceInfo = SourceInfoCache()

    override suspend fun capture(options: CaptureOptions): CapturedLayout {
        val started = System.nanoTime()
        val shots = shotPlan(options)
        val (pass, mainTime) = snapshotInSlices(shots)
        if (pass.windows.isEmpty()) throw LayoutCaptureException("No visible window. The app may not be on screen")

        var drawNanos = 0L
        val unsupported = mutableListOf<String>()
        val failed = mutableListOf<String>()
        // Collect a surface image per window. The trees are sent even if screenshots fail.
        val images = ArrayList<Bitmap?>(pass.windows.size)
        val screenshots: List<Screenshot?>
        try {
            for (window in pass.windows) {
                images += try {
                    when (val shot = window.shot) {
                        PendingShot.Unsupported -> null.also { unsupported += window.title }
                        PendingShot.Skipped -> null
                        PendingShot.Failed -> null.also { failed += window.title }
                        is PendingShot.Copy -> withTimeoutOrNull(COPY_TIMEOUT) { shot.result.await() }
                            ?.let { image -> shot.downscaleTo?.let { downscaled(image, it) } ?: image }
                            ?: null.also { failed += window.title }
                        is PendingShot.Software -> {
                            val drawStarted = System.nanoTime()
                            onMainThread { drawHalf(shot.root) }.also { drawNanos += System.nanoTime() - drawStarted }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    log.warn("Failed to create screenshot: ${window.title}", t)
                    failed += window.title
                    null
                }
            }
            val scale = if (pass.windows.any { it.shot is PendingShot.Software }) SOFTWARE_SCALE else shots.scale
            screenshots = composite(pass.windows, images, scale, failed)
        } finally {
            images.forEach { it?.recycle() }
            // Also release copy results abandoned on timeout or not awaited due to cancellation. Late arrivals are
            // released when they arrive. Releasing a bitmap already released above does nothing.
            pass.windows.forEach { (it.shot as? PendingShot.Copy)?.result?.recycleWhenDone() }
        }

        val assembler = TreeAssembler()
        val compositions = pass.compositions
        val composableBudget = NodeBudget(MAX_COMPOSABLES)
        val composables = ComposableAssembler(sourceInfo, composableBudget, assembler::nextId)
        val assembleStarted = System.nanoTime()
        var composableFailure: Throwable? = null
        val windows = pass.windows.mapIndexed { index, window ->
            val nodes = assembler.assemble(window.root)
            val drawn = compositions.compositionsIn(index)
            val composableNodes = if (drawn.isEmpty()) {
                emptyList()
            } else {
                try {
                    composables.assemble(nodes, compositions.roots, drawn)
                } catch (t: Throwable) {
                    log.warn("Failed to build the Composition tree", t)
                    composableFailure = t
                    emptyList()
                }
            }
            WindowCapture(window.title, window.bounds, screenshots[index], nodes, composableNodes)
        }
        val assembleNanos = System.nanoTime() - assembleStarted

        val nodeCount = windows.sumOf { it.nodes.size }
        val composableCount = windows.sumOf { it.composables.size }
        log.info(
            (if (options.live) "Layout capture (auto-refresh)" else "Layout capture") +
                ": ${windows.size} windows, ${nodeCount} nodes, main thread ${mainTime.totalNanos.ms()}ms" +
                " (${mainTime.slices} slices, longest ${mainTime.longestNanos.ms()}ms)" +
                (if (drawNanos > 0) " + drawing ${drawNanos.ms()}ms" else "") +
                (if (compositions.groups > 0) {
                    ", composition ${compositions.compositions.size} compositions, ${compositions.groups} groups" +
                        " (${compositions.retries} retries) → $composableCount composables in ${assembleNanos.ms()}ms"
                } else {
                    ""
                }) +
                ", total ${(System.nanoTime() - started).ms()}ms",
        )
        val notes = pass.notes + screenshotNotes(sdkInt, unsupported, failed) + listOfNotNull(
            shots.note,
            composableBudget.note()?.let { "Too many Composable nodes: cut at ${MAX_COMPOSABLES}. The remaining Composables are left out" },
            composableFailure?.let { "Could not build the Composition tree: ${it::class.java.simpleName} ${it.message.orEmpty()}".trim().clipped(200) },
        )
        return CapturedLayout(pass.density, windows, notes, compositions.status, pass.settings)
    }

    /** How this capture takes screenshots. */
    private class ShotPlan(val take: Boolean, val scale: Float, val note: String? = null)

    private fun shotPlan(options: CaptureOptions): ShotPlan = when {
        !options.live -> ShotPlan(take = true, scale = 1f)
        options.screenshotScale <= 0f -> ShotPlan(take = false, scale = 1f)
        !liveScreenshotsAvailable(sdkInt) -> ShotPlan(take = false, scale = 1f, note = liveScreenshotNote(sdkInt))
        else -> ShotPlan(take = true, scale = options.screenshotScale.coerceAtMost(1f))
    }

    /** [image] scaled to [scale] of its size. Releases [image]. Runs off the main thread. */
    private fun downscaled(image: Bitmap, scale: Float): Bitmap = try {
        val source = if (Build.VERSION.SDK_INT >= 26 && image.config == Bitmap.Config.HARDWARE) {
            image.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            image
        }
        try {
            val (width, height) = scaledSize(source.width, source.height, scale)
            Bitmap.createScaledBitmap(source, width, height, true)
        } finally {
            if (source !== image) source.recycle()
        }
    } finally {
        image.recycle()
    }

    /** Splits [snapshot] into slices, entering the main thread separately for each slice. */
    private suspend fun snapshotInSlices(shots: ShotPlan): Pair<MainPass, MainTime> {
        val work = SlicedWork(MAIN_SLICE.inWholeNanoseconds) { snapshot(this, shots) }
        var total = 0L
        var longest = 0L
        var slices = 0
        do {
            val (done, nanos) = onMainThread {
                val sliceStarted = System.nanoTime()
                work.step() to System.nanoTime() - sliceStarted
            }
            total += nanos
            longest = max(longest, nanos)
            slices++
        } while (!done)
        return work.result() to MainTime(total, longest, slices)
    }

    /** Runs on the main thread. Only copies values and starts screenshots. Pauses at [checkpoint] and resumes in the next slice. */
    private suspend fun snapshot(checkpoint: Checkpoint, shots: ShotPlan): MainPass {
        val roots = bottomToTop(windowRoots().filter(::isVisibleWindow), ::windowType)
        // Time of the frame each window was last drawn in. If it differs at the end, the screen was redrawn between slices.
        val drawnAt = roots.map { it.drawingTime }
        val budget = NodeBudget()
        val notes = LinkedHashSet<String>()
        val composeViews = ArrayList<ComposeViewRef>()
        val snapshotter = ViewSnapshotter(budget, notes, checkpoint, viewKeys, composeViews)
        val trees = ArrayList<Pair<View, RawView>>()
        for (root in roots) {
            val tree = snapshotter.snapshot(root) ?: continue
            for (i in composeViews.indices.reversed()) if (composeViews[i].window < 0) composeViews[i].window = trees.size else break
            trees += root to tree
        }
        // Views met in a window that was cut by the node limit belong to no window and are left out.
        composeViews.removeAll { it.window < 0 }
        val compositions = readCompositions(composeViews, checkpoint, notes)

        // From here on it finishes within one slice. Screenshots start after all trees are read, so the windows are captured
        // at the same moment.
        val windows = trees.map { (root, tree) ->
            val activity = activityOf(root)
            val isActivityWindow = activity != null && activity.window?.decorView === root
            val params = root.layoutParams as? WindowManager.LayoutParams
            val title = windowTitle(activity?.javaClass?.simpleName, isActivityWindow, params?.title?.toString(), packageName, windowType(root))
            val dimAmount = params?.takeIf { it.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0 }?.dimAmount ?: 0f
            val shot = if (shots.take) startScreenshot(root, activity, isActivityWindow, shots.scale) else PendingShot.Skipped
            PendingWindow(title, tree.bounds, tree, shot, dimAmount)
        }
        budget.note()?.let(notes::add)
        if (roots.indices.any { roots[it].drawingTime != drawnAt[it] }) notes += REDRAWN_NOTE
        val density = roots.firstOrNull()?.resources?.displayMetrics?.density ?: Resources.getSystem().displayMetrics.density
        return MainPass(windows, density, notes.toList(), compositions, settingsOf(trees.map { it.first }))
    }

    /** Runs on the main thread. Never throws: the rest of the capture is sent even if the Composition tree fails. */
    private suspend fun readCompositions(views: List<ComposeViewRef>, checkpoint: Checkpoint, notes: MutableCollection<String>): CompositionPass {
        if (views.isEmpty()) return CompositionPass(CompositionStatus.NoCompose)
        val recording = recorder.recording
        return try {
            snapshotCompositions(views, recording, checkpoint, notes)
        } catch (t: Throwable) {
            log.warn("Failed to read the Composition tree", t)
            notes += "Could not read the Composition tree: ${t::class.java.simpleName} ${t.message.orEmpty()}".trim().clipped(200)
            CompositionPass(if (recording) CompositionStatus.Recorded else CompositionStatus.Off)
        }
    }

    private fun windowType(root: View): Int = (root.layoutParams as? WindowManager.LayoutParams)?.type ?: 0

    /** Runs on the main thread. Never throws, since the trees must be sent even on failure. */
    private fun startScreenshot(root: View, activity: Activity?, isActivityWindow: Boolean, scale: Float): PendingShot = try {
        when (screenshotMethod(sdkInt, isActivityWindow)) {
            ScreenshotMethod.PixelCopyView -> copyView(root, scale)
            ScreenshotMethod.PixelCopyWindow -> copyWindow(checkNotNull(activity), root)
            ScreenshotMethod.SoftwareHalf -> PendingShot.Software(root)
            ScreenshotMethod.None -> PendingShot.Unsupported
        }
    } catch (t: Throwable) {
        log.warn("Failed to start screenshot", t)
        PendingShot.Failed
    }

    // screenshotMethod picks this only on API 34+. A private function with a single caller, so the required level is not
    // propagated.
    //
    // Below full resolution, PixelCopy scales the window surface into a smaller bitmap, which must keep the surface's
    // proportions. A surface can be larger than its window (the shadow margins of dialogs), and that size cannot be read
    // in advance. So the first copy of a window is taken at full size to learn its surface size, and scaled down
    // afterwards on the capture thread.
    @TargetApi(34)
    @SuppressLint("UseRequiresApi")
    private fun copyView(root: View, scale: Float): PendingShot {
        val result = CompletableDeferred<Bitmap?>()
        val builder = PixelCopy.Request.Builder.ofWindow(root)
        val surface = if (scale < 1f) surfaceSizes.of(root) else null
        if (surface != null) {
            val (width, height) = scaledSize(surface.first, surface.second, scale)
            builder.setDestinationBitmap(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888))
        }
        val rootWidth = root.width
        val rootHeight = root.height
        // The result is received directly on PixelCopy's thread and only handed to the waiting side.
        PixelCopy.request(builder.build(), Runnable::run) { copied ->
            val bitmap = if (copied.status == PixelCopy.SUCCESS) copied.bitmap else null
            if (bitmap != null && surface == null) surfaceSizes.remember(root, rootWidth, rootHeight, bitmap.width, bitmap.height)
            result.complete(bitmap)
        }
        return PendingShot.Copy(result, downscaleTo = if (scale < 1f && surface == null) scale else null)
    }

    // screenshotMethod picks this only on API 26+. A private function with a single caller, so the required level is not
    // propagated.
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

    /** Runs on the main thread. */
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
     * Composites the window surface images ([images], in window order) onto one screen-sized image starting from the
     * bottom window, then crops and encodes each window's own area. Runs off the main thread. The caller releases
     * [images].
     *
     * Transparent and translucent parts of upper windows, shadows and the dimming behind dialogs blend with the windows
     * below, so each cropped image is what is actually visible in that area. A window without an image gets no
     * screenshot. If compositing fails, every window goes without a screenshot.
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
            // Encode each area only once. Windows covering the whole screen (bottom sheets, etc.) share the activity window's area.
            val encoded = HashMap<Rect, Screenshot>()
            windows.mapIndexed { index, window ->
                if (images[index] == null) return@mapIndexed null
                try {
                    val area = checkNotNull(cropRect(window.bounds, scale, width, height)) { "window is off screen" }
                    encoded.getOrPut(area) {
                        if (area.width == width && area.height == height) {
                            encode(target, scale, recycle = false)
                        } else {
                            encode(Bitmap.createBitmap(target, area.left, area.top, area.width, area.height), scale)
                        }
                    }
                } catch (t: Throwable) {
                    log.warn("Failed to create screenshot: ${window.title}", t)
                    failed += window.title
                    null
                }
            }
        } catch (t: Throwable) {
            log.warn("Failed to composite screenshots", t)
            windows.forEachIndexed { index, window -> if (images[index] != null) failed += window.title }
            windows.map { null }
        } finally {
            screen?.recycle()
        }
    }

    /**
     * If only one window was captured and its surface is the same size as the window, there is nothing to composite, so
     * that image is encoded as is. Avoids the compositing cost on a typical screen (one window). `null` otherwise.
     */
    private fun singleWindow(windows: List<PendingWindow>, images: List<Bitmap?>, scale: Float, failed: MutableList<String>): List<Screenshot?>? {
        val index = images.indexOfFirst { it != null }.takeIf { images.count { it != null } == 1 } ?: return null
        val image = images[index] ?: return null
        val bounds = windows[index].bounds
        if (imageOrigin(bounds, image.width, image.height, scale) != (bounds.left * scale).roundToInt() to (bounds.top * scale).roundToInt()) return null
        val shot = try {
            encode(image, scale, recycle = false)
        } catch (t: Throwable) {
            log.warn("Failed to create screenshot: ${windows[index].title}", t)
            failed += windows[index].title
            null
        }
        return windows.indices.map { if (it == index) shot else null }
    }

    /** A software Canvas cannot draw hardware bitmaps, so such images are copied before drawing. */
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

    /** Encodes as JPEG. If [recycle], releases [bitmap] afterwards. */
    private fun encode(bitmap: Bitmap, scale: Float, recycle: Boolean = true): Screenshot = try {
        val out = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) { "failed to encode JPEG" }
        Screenshot(out.toByteArray(), bitmap.width, bitmap.height, scale)
    } finally {
        if (recycle) bitmap.recycle()
    }

    /**
     * Runs [block] on the main thread and returns its result. An exception from [block] is caught on the main thread
     * and thrown here. Fails if the main thread does not pick it up within [MAIN_TIMEOUT]. If cancelled before that, the
     * posted task is withdrawn.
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
        } ?: throw LayoutCaptureException("The main thread did not respond within ${MAIN_TIMEOUT.inWholeSeconds} seconds")

    @OptIn(ExperimentalCoroutinesApi::class) // getCompleted: called only after completion
    private fun CompletableDeferred<Bitmap?>.recycleWhenDone() {
        invokeOnCompletion { cause -> if (cause == null) runCatching { getCompleted()?.recycle() } }
    }

    private fun Long.ms(): String = "%.1f".format(this / 1_000_000.0)

    private class MainPass(
        val windows: List<PendingWindow>,
        val density: Float,
        val notes: List<String>,
        val compositions: CompositionPass,
        val settings: DeviceSettings?,
    )

    /**
     * The settings of the bottom activity window, which is what the screen is mostly drawn by, or of the bottom window if
     * no window is an activity's. `null` if they cannot be read; the capture goes on without them.
     */
    private fun settingsOf(roots: List<View>): DeviceSettings? = try {
        val root = roots.firstOrNull { activityOf(it)?.window?.decorView === it } ?: roots.firstOrNull()
        root?.let { readDeviceSettings(it, activityOf(it)?.resources ?: it.resources) }
    } catch (t: Throwable) {
        // Also a missing field or method on some device's framework, which is an Error rather than an Exception.
        log.warn("Could not read the device settings", t)
        null
    }

    /** Main thread time: total across slices, the longest slice, and the slice count. */
    private class MainTime(val totalNanos: Long, val longestNanos: Long, val slices: Int)

    /** @property dimAmount how much this window dims what is behind it (0-1); 0 if it does not dim */
    private class PendingWindow(val title: String, val bounds: Rect, val root: RawView, val shot: PendingShot, val dimAmount: Float)

    private sealed interface PendingShot {
        /** @property downscaleTo scale to shrink the copy to after it arrives; `null` if it arrives at the right size */
        class Copy(val result: CompletableDeferred<Bitmap?>, val downscaleTo: Float? = null) : PendingShot

        class Software(val root: View) : PendingShot

        data object Unsupported : PendingShot

        /** This capture takes no screenshots (an auto-refresh without them). Not reported per window. */
        data object Skipped : PendingShot

        data object Failed : PendingShot
    }

    /**
     * Surface size of each window root, learned from full-size copies. Valid while the root keeps the size it had then
     * (a resized window is learned again). Written on PixelCopy's thread, read on the main thread.
     */
    private class SurfaceSizes {
        private val sizes = WeakHashMap<View, IntArray>()

        fun of(root: View): Pair<Int, Int>? = synchronized(sizes) {
            sizes[root]?.takeIf { it[0] == root.width && it[1] == root.height }?.let { it[2] to it[3] }
        }

        fun remember(root: View, rootWidth: Int, rootHeight: Int, surfaceWidth: Int, surfaceHeight: Int) {
            synchronized(sizes) { sizes[root] = intArrayOf(rootWidth, rootHeight, surfaceWidth, surfaceHeight) }
        }
    }

    private companion object {
        val MAIN_TIMEOUT: Duration = 2.seconds

        /**
         * Main thread time per slice. Work does not pause while reading a node, so a slice can run slightly over; set
         * to half a frame (16ms).
         */
        val MAIN_SLICE: Duration = 8.milliseconds

        const val REDRAWN_NOTE = "The screen was redrawn during the capture. With many nodes the main thread is used in turns, so " +
            "parts of the tree may come from different moments"
        val COPY_TIMEOUT: Duration = 2.seconds
        const val JPEG_QUALITY = 80
    }
}

/** Root Views of all windows attached to this process. Called on the main thread. */
internal fun windowRoots(): List<View> =
    if (Build.VERSION.SDK_INT >= 29) WindowInspector.getGlobalWindowViews() else windowRootsByReflection()

/** API 28 and below have no public API, so the framework's window list is read directly. Fails if it cannot be read. */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
private fun windowRootsByReflection(): List<View> {
    val global = Class.forName("android.view.WindowManagerGlobal")
    val instance = global.getMethod("getInstance").invoke(null)
    val views = global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance)
    return (views as List<*>).filterIsInstance<View>()
}

/** Whether [root] is a window currently shown on screen. Called on the main thread. */
internal fun isVisibleWindow(root: View): Boolean =
    root.isAttachedToWindow && root.visibility == View.VISIBLE && root.windowVisibility == View.VISIBLE &&
        root.width > 0 && root.height > 0

/**
 * The activity a window belongs to. The window root's (DecorView) context is not the activity, so it is looked up from
 * the content View's context. For a dialog window, this gives the activity that showed the dialog.
 */
private fun activityOf(root: View): Activity? {
    var context: Context? = (root.findViewById<View>(android.R.id.content) ?: root).context
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}

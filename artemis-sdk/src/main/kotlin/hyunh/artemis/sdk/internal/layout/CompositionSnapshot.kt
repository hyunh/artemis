package hyunh.artemis.sdk.internal.layout

import androidx.compose.runtime.tooling.CompositionData
import hyunh.artemis.core.CompositionStatus
import java.util.Collections
import java.util.IdentityHashMap

/**
 * The Composition tree copied on the main thread for one capture.
 *
 * @property roots the Compose Views on screen, indexed by [RawComposition.root]
 * @property windows index of the window of each of [roots]
 */
internal class CompositionPass(
    val status: CompositionStatus,
    val roots: List<ComposeRoot> = emptyList(),
    val windows: IntArray = IntArray(0),
    val compositions: List<RawComposition> = emptyList(),
    val groups: Int = 0,
    val retries: Int = 0,
) {
    /** The compositions drawn in window [window]. */
    fun compositionsIn(window: Int): List<RawComposition> = compositions.filter { windows[it.root] == window }
}

/**
 * Copies the recorded compositions of [views] (the Compose Views on screen). Runs on the main thread inside the slices of
 * [SlicedWork]; [checkpoint] may pause between groups. Compositions that cannot be read are left out and reported in
 * [notes]; the rest of the capture is unaffected.
 *
 * Call only when [ComposeSupport.available] is true.
 *
 * @param recording whether the Host has turned recording on. When off, nothing is read even if some screens were recorded
 *   earlier
 */
internal suspend fun snapshotCompositions(
    views: List<ComposeViewRef>,
    recording: Boolean,
    checkpoint: Checkpoint,
    notes: MutableCollection<String>,
): CompositionPass {
    val recorded = views.count { ComposeInspection.isRecorded(it.view) }
    val status = compositionStatus(recording, views.size, recorded)
    if (!recording || recorded == 0) return CompositionPass(status)

    val roots = views.map { ComposeRoot(it.number, it.screenLeft, it.screenTop) }
    val windows = IntArray(views.size) { views[it].window }
    val rootLayouts = views.map { view -> runCatching { ComposeInspection.rootOf(view.view) }.getOrNull() }
    // A View's set also holds compositions drawn elsewhere (a dialog started from it), so the same composition may be in
    // several sets. Where each one is drawn is decided by its layouts, not by the set it came from.
    val all = Collections.newSetFromMap(IdentityHashMap<CompositionData, Boolean>())
    views.forEach { all += ComposeInspection.compositionsOf(it.view) }

    val reader = CompositionReader(ComposeInspection.layouts)
    val compositions = ArrayList<RawComposition>()
    var changing = 0
    var failed = 0
    var failure: Throwable? = null
    for (data in all) {
        when (val read = reader.read(data, checkpoint) { top -> rootLayouts.indexOfFirst { it != null && it === top } }) {
            is CompositionRead.Done -> compositions += read.composition
            CompositionRead.Nothing -> Unit
            is CompositionRead.Dropped -> if (read.changing) {
                changing++
            } else {
                failed++
                failure = read.error
            }
            CompositionRead.TooLarge -> {
                notes += "Composition 트리가 너무 커서 그룹 ${CompositionReader.MAX_GROUPS}개까지만 읽었다. 나머지 Composable은 빠졌다"
                break
            }
        }
    }
    if (changing > 0) {
        notes += "화면이 계속 바뀌어 Composition 트리의 일부(컴포지션 ${changing}개)를 읽지 못했다. 그 부분의 Composable은 빠졌고, " +
            "semantics 트리와 스크린샷은 그대로다"
    }
    failure?.let {
        notes += "Composition 트리의 일부(컴포지션 ${failed}개)를 읽지 못했다: ${it::class.java.simpleName} ${it.message.orEmpty()}".trim().clipped(200)
    }
    return CompositionPass(status, roots, windows, compositions, reader.groupsRead, reader.retries)
}

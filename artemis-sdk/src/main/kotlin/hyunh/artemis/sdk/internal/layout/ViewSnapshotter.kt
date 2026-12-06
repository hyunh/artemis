package hyunh.artemis.sdk.internal.layout

import android.content.res.Resources
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import hyunh.artemis.core.Insets
import hyunh.artemis.core.Rect
import hyunh.artemis.core.ViewAttributes

/**
 * View 트리를 값으로 복사한다. 메인 스레드에서 부르고, 값을 읽기만 한다. 가공은 메인 스레드 밖의 [TreeAssembler]가 한다.
 *
 * @param notes 캡처의 참고 사항을 더할 곳
 * @param checkpoint 노드를 하나 읽기 전마다 부른다. 메인 스레드를 오래 붙잡지 않도록 여기서 멈췄다 이어 할 수 있다
 */
internal class ViewSnapshotter(
    private val budget: NodeBudget,
    private val notes: MutableCollection<String>,
    private val checkpoint: Checkpoint,
) {
    private val composeAvailable = ComposeSupport.available
    private val onScreen = IntArray(2)

    /** [view]와 그 자손. 노드 수 상한에 닿았으면 `null`. */
    suspend fun snapshot(view: View): RawView? {
        checkpoint.checkpoint()
        if (!budget.take()) return null
        view.getLocationOnScreen(onScreen)
        val left = onScreen[0]
        val top = onScreen[1]
        val attributes = ViewAttributes(
            className = view.javaClass.name,
            resourceId = resourceName(view),
            padding = Insets(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom),
            margin = (view.layoutParams as? ViewGroup.MarginLayoutParams)
                ?.let { Insets(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin) },
            visibility = visibilityOf(view.visibility),
            alpha = view.alpha,
            background = when (val background = view.background) {
                null -> null
                is ColorDrawable -> colorString(background.color)
                else -> simpleName(background.javaClass.name)
            },
        )

        var role = roleOf(view)
        var semantics = emptyList<RawSemantics>()
        if (role == ViewRole.ComposeRoot) {
            try {
                var detached = 0
                semantics = ComposeSemantics.snapshot(view, budget, checkpoint) { detached++ }
                if (detached > 0) notes += "캡처하는 동안 화면에서 사라진 Compose 노드 ${detached}개를 뺐다"
            } catch (t: Throwable) {
                // 지원 하한과 다른 Compose 버전에서 API가 달라진 경우 등. View 트리는 그대로 보낸다.
                role = ViewRole.Plain
                notes += "Compose semantics를 읽지 못했다: ${t::class.java.simpleName} ${t.message.orEmpty()}".trim().clipped(200)
            }
        }

        val children = if (view is ViewGroup) {
            buildList {
                for (i in 0 until view.childCount) {
                    val child = view.getChildAt(i) ?: continue
                    snapshot(child)?.let(::add)
                }
            }
        } else {
            emptyList()
        }

        return RawView(
            bounds = Rect(left, top, left + view.width, top + view.height),
            attributes = attributes,
            role = role,
            children = children,
            semantics = semantics,
        )
    }

    private fun roleOf(view: View): ViewRole = when {
        !composeAvailable -> ViewRole.Plain
        ComposeSemantics.isComposeRoot(view) -> ViewRole.ComposeRoot
        view.javaClass.name == INTEROP_CONTAINER -> ViewRole.InteropContainer
        else -> ViewRole.Plain
    }

    /** `title`, 프레임워크 id는 `android:content`. 실행 중에 만든 id(`View.generateViewId`)는 이름이 없다. */
    private fun resourceName(view: View): String? {
        val id = view.id
        if (id == View.NO_ID || id ushr 24 == 0) return null
        return try {
            val resources = view.resources ?: return null
            val entry = resources.getResourceEntryName(id)
            if (resources.getResourcePackageName(id) == "android") "android:$entry" else entry
        } catch (_: Resources.NotFoundException) {
            null
        }
    }

    private companion object {
        /** Compose 안에 넣은 View들을 담는 컨테이너. Compose 내부 클래스라 이름으로 알아본다. */
        const val INTEROP_CONTAINER = "androidx.compose.ui.platform.AndroidViewsHandler"
    }
}

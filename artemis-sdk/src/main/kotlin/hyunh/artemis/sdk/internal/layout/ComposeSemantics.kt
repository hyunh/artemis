package hyunh.artemis.sdk.internal.layout

import android.annotation.SuppressLint
import android.view.View
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import hyunh.artemis.core.SemanticsAttributes

/** 앱에 Compose가 들어 있는지. 없으면 [ComposeSemantics]를 건드리지 않는다. */
internal object ComposeSupport {
    val available: Boolean by lazy {
        runCatching { Class.forName("androidx.compose.ui.platform.ViewRootForTest", false, ComposeSupport::class.java.classLoader) }
            .isSuccess
    }
}

/**
 * Compose semantics 트리를 복사한다.
 *
 * Compose 타입은 이 객체에서만 참조한다. Compose는 컴파일할 때만 있고 실행 중에는 앱이 가진 것을 쓰므로,
 * [ComposeSupport.available]이 참일 때만 부른다.
 *
 * 트리는 병합하지 않은(unmerged) semantics로 만든다. 노드가 모두 남고 영역이 세밀해서 화면의 한 점에 해당하는
 * 노드를 찾기 좋다. 자손을 병합하는 노드에는 병합된 값을 `Merged …` 속성으로 따로 붙인다.
 *
 * 메인 스레드에서는 노드마다 영역과 설정의 사본(`SemanticsConfiguration.copy`)만 만든다. 설정을 하나씩 훑어 문자열로
 * 바꾸는 일과 병합된 값을 만드는 일은 [RawSemantics.attributes]를 부르는 캡처 스레드에서 사본으로 한다. 둘 다 노드 수에
 * 비례해 비용이 커서, 메인 스레드에서 하면 일반적인 화면(노드 약 90개)에서도 한 프레임(16ms)을 넘었다.
 */
// ViewRootForTest는 테스트용으로 열어 둔 API다. 디버그 빌드에서 앱의 semantics를 읽는 것이 이 SDK의 목적과 같아 쓴다.
@SuppressLint("VisibleForTests")
internal object ComposeSemantics {
    fun isComposeRoot(view: View): Boolean = view is ViewRootForTest

    /**
     * [view]의 semantics 루트들. 메인 스레드에서 부른다. 노드마다 [budget]을 하나씩 쓰고, 다 쓰면 그 아래는 빠진다.
     * 노드를 읽기 전마다 [checkpoint]를 불러, 거기서 멈췄다 이어 할 수 있다. 좌표는 Compose 루트(=[view]) 기준이다.
     *
     * 멈춘 사이에 화면이 바뀌어(목록 스크롤 등) 앞서 받아 둔 자식 노드가 떨어져 나갔을 수 있다. 그런 노드는 읽을 수
     * 없으므로 그 노드와 자손만 빼고 [onDetached]로 알린다. 나머지 트리는 그대로 보낸다.
     */
    suspend fun snapshot(view: View, budget: NodeBudget, checkpoint: Checkpoint, onDetached: () -> Unit): List<RawSemantics> {
        val owner = (view as ViewRootForTest).semanticsOwner
        return listOfNotNull(copy(owner.unmergedRootSemanticsNode, budget, checkpoint, onDetached)?.toRaw())
    }

    /** 메인 스레드에서 떠 온 노드 하나. 설정은 사본이다. */
    private class Copied(
        val config: SemanticsConfiguration,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val children: List<Copied>,
    ) {
        fun toRaw(): RawSemantics = RawSemantics(left, top, right, bottom, { attributesOf(this) }, children.map { it.toRaw() })
    }

    private suspend fun copy(node: SemanticsNode, budget: NodeBudget, checkpoint: Checkpoint, onDetached: () -> Unit): Copied? {
        checkpoint.checkpoint()
        // 창 기준(boundsInWindow)은 노드마다 창 변환을 다시 계산해 더 느리다. 화면 좌표로 옮기는 것은 조립할 때 한다.
        // boundsInRoot는 조상의 클리핑을 반영해, 스크롤로 밖에 나간 노드가 크기 0으로 온다. View처럼 실제 위치와
        // 크기를 보내려고 위치와 크기를 따로 읽는다. 보이는지는 Host가 조상 영역과 견주어 판단한다.
        val read = try {
            if (node.layoutInfo.isAttached) {
                val position = node.positionInRoot
                val size = node.size
                Read(node.config.copy(), position.x, position.y, position.x + size.width, position.y + size.height, node.children)
            } else {
                null
            }
        } catch (_: IllegalStateException) {
            // 떨어져 나간 노드의 좌표를 읽으면 Compose가 이 예외를 던진다. 확인과 읽기 사이에 떨어진 경우다.
            null
        }
        if (read == null) {
            onDetached()
            return null
        }
        if (!budget.take()) return null
        return Copied(
            config = read.config,
            left = read.left,
            top = read.top,
            right = read.right,
            bottom = read.bottom,
            children = read.children.mapNotNull { copy(it, budget, checkpoint, onDetached) },
        )
    }

    /** 노드 하나에서 읽은 값. 자식은 아직 읽지 않은 노드다. */
    private class Read(
        val config: SemanticsConfiguration,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val children: List<SemanticsNode>,
    )

    /**
     * [node]가 자손을 병합할 때 Compose가 만드는 병합된 설정. Compose와 같은 규칙이다. 자손을 병합하는 자식에서 멈추고,
     * semantics를 지우는 노드(`clearAndSetSemantics`) 아래는 병합하지 않으며, 값은 속성마다 정해진 병합 규칙
     * (`SemanticsPropertyKey.merge`)으로 합친다. 노드 수 상한으로 빠진 자손은 반영되지 않는다.
     */
    private fun mergedConfigOf(node: Copied): SemanticsConfiguration {
        val merged = node.config.copy()
        mergeDescendants(node, merged)
        return merged
    }

    private fun mergeDescendants(node: Copied, into: SemanticsConfiguration) {
        if (node.config.isClearingSemantics) return
        for (child in node.children) {
            if (child.config.isMergingSemanticsOfDescendants) continue
            for ((key, value) in child.config) {
                @Suppress("UNCHECKED_CAST")
                val mergeKey = key as SemanticsPropertyKey<Any?>
                mergeKey.merge(into.getOrElseNullable(mergeKey) { null }, value)?.let { into[mergeKey] = it }
            }
            mergeDescendants(child, into)
        }
    }

    /** 메인 스레드 밖에서 부른다. 예외를 던지지 않는다. */
    private fun attributesOf(node: Copied): SemanticsAttributes = try {
        val config = node.config
        var text = emptyList<String>()
        var contentDescription: String? = null
        var testTag: String? = null
        var role: String? = null
        val properties = mutableListOf<Pair<String, String>>()
        for ((key, value) in config) {
            when (key) {
                SemanticsProperties.Text -> text = (value as? List<*>).orEmpty().map { it.toString().clipped() }
                SemanticsProperties.ContentDescription -> contentDescription = describe(value)
                SemanticsProperties.TestTag -> testTag = describe(value)
                SemanticsProperties.Role -> role = describe(value)
                else -> properties += key.name to describe(value)
            }
        }
        if (config.isMergingSemanticsOfDescendants) {
            properties += "MergeDescendants" to "true"
            for ((key, value) in mergedConfigOf(node)) {
                if (config.getOrElseNullable(key) { null } != value) properties += "Merged ${key.name}" to describe(value)
            }
        }
        SemanticsAttributes(text, contentDescription, testTag, role, properties)
    } catch (t: Throwable) {
        SemanticsAttributes(properties = listOf("Artemis" to "semantics를 읽지 못했다: ${t::class.java.simpleName}"))
    }

    /** 동작(클릭 등)은 람다 대신 이름표만 보인다. 값 하나를 읽다 실패하면 그 값만 빠진다. */
    private fun describe(value: Any?): String =
        runCatching { describeValue(readable(value)) }.getOrElse { "(${it::class.java.simpleName})" }

    private fun readable(value: Any?): Any? = when (value) {
        is AccessibilityAction<*> -> value.label ?: "(action)"
        is CustomAccessibilityAction -> value.label
        is List<*> -> value.map(::readable)
        is Function<*> -> "(function)"
        else -> value
    }
}

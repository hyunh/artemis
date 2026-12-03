package hyunh.artemis.sdk.internal.layout

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.createCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** 긴 작업이 중간중간 부르는 지점. 그 조각에 쓸 시간이 다 되었으면 여기서 멈췄다가 다음 조각에 이어 한다. */
internal fun interface Checkpoint {
    suspend fun checkpoint()
}

/**
 * 메인 스레드를 오래 붙잡지 않도록 작업을 조각으로 나눠 한다.
 *
 * [work]는 노드 하나를 읽을 때마다 [checkpoint]를 부른다. 한 조각에 [sliceNanos]를 넘게 썼으면 거기서 멈추고,
 * 다음 [step]에서 멈춘 곳부터 이어 한다. [step]은 부른 스레드에서 바로 돌며 다른 스레드로 넘기지 않으므로, 메인
 * 스레드에서만 부르면 [work] 전체가 메인 스레드에서 돈다. 조각 사이에 메인 스레드가 다른 일(프레임 그리기, 입력)을 한다.
 *
 * 한 스레드에서만 쓴다.
 */
internal class SlicedWork<T>(
    private val sliceNanos: Long,
    private val clock: () -> Long = System::nanoTime,
    work: suspend Checkpoint.() -> T,
) : Checkpoint {
    private var next: Continuation<Unit>?
    private var result: Result<T>? = null
    private var sliceStarted = 0L

    /** 지금까지 멈춘 횟수. 0이면 아직 한 조각으로 끝나고 있다. */
    var pauses = 0
        private set

    init {
        next = work.createCoroutine(
            this,
            object : Continuation<T> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(result: Result<T>) {
                    this@SlicedWork.result = result
                }
            },
        )
    }

    override suspend fun checkpoint() {
        if (clock() - sliceStarted < sliceNanos) return
        pauses++
        suspendCoroutine { next = it }
    }

    /** 다음 조각을 한다. 작업이 끝났으면 `true`. 끝난 뒤에 불러도 `true`다. */
    fun step(): Boolean {
        val continuation = next ?: return true
        next = null
        sliceStarted = clock()
        continuation.resume(Unit)
        return result != null
    }

    /** 끝난 작업의 결과. [work]가 던진 예외는 여기서 다시 던진다. */
    fun result(): T = checkNotNull(result) { "작업이 아직 끝나지 않았다" }.getOrThrow()
}

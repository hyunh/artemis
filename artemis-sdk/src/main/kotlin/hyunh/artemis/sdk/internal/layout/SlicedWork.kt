package hyunh.artemis.sdk.internal.layout

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.createCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** A point a long task calls now and then. If the slice's time is used up, it pauses here and resumes in the next slice. */
internal fun interface Checkpoint {
    suspend fun checkpoint()
}

/**
 * Splits work into slices so the main thread is not held for long.
 *
 * [work] calls [checkpoint] each time it reads a node. If a slice has used more than [sliceNanos], it pauses there,
 * and the next [step] resumes from where it stopped. [step] runs directly on the calling thread and never hands off to
 * another thread, so if it is only called on the main thread, all of [work] runs on the main thread. Between slices
 * the main thread does other work (drawing frames, input).
 *
 * Used from a single thread only.
 */
internal class SlicedWork<T>(
    private val sliceNanos: Long,
    private val clock: () -> Long = System::nanoTime,
    work: suspend Checkpoint.() -> T,
) : Checkpoint {
    private var next: Continuation<Unit>?
    private var result: Result<T>? = null
    private var sliceStarted = 0L

    /** Number of pauses so far. 0 means it is still finishing within one slice. */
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

    /** Runs the next slice. `true` if the work is done; also `true` when called after it is done. */
    fun step(): Boolean {
        val continuation = next ?: return true
        next = null
        sliceStarted = clock()
        continuation.resume(Unit)
        return result != null
    }

    /** Result of the finished work. An exception thrown by [work] is rethrown here. */
    fun result(): T = checkNotNull(result) { "work has not finished yet" }.getOrThrow()
}

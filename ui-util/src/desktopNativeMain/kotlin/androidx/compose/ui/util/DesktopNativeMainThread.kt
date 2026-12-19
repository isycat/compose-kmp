package androidx.compose.ui.util

import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/**
 * The main thread of a native desktop program, where its window's events and Compose's work run: what
 * Dispatchers.Main is where kotlinx.coroutines has one (macOS), which it has not on Linux or Windows. Work dispatched
 * from any thread waits in [dispatcher]'s queue until the program's event loop, on the main thread, [runs] it; the loop
 * is told of new work by [wake], so it can stop waiting for events.
 */
object DesktopNativeMainThread {
    private val lock = SynchronizedObject()
    private val queue = ArrayDeque<Runnable>()

    /** Called after work is queued, on the thread that queued it: the event loop's way to stop waiting. */
    @Volatile
    var wake: () -> Unit = {}

    val dispatcher: CoroutineDispatcher = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(lock) { queue.addLast(block) }
            wake()
        }

        override fun toString() = "DesktopNativeMainThread"
    }

    /** Whether work is waiting. */
    val hasWork: Boolean get() = synchronized(lock) { queue.isNotEmpty() }

    /**
     * Runs the work queued so far, in order, on the calling thread, which is the main thread. Work it queues waits for
     * the next call; a loop run inside a block (a modal's) takes the next work itself; a block that throws leaves the
     * rest queued.
     */
    fun runs() {
        var left = synchronized(lock) { queue.size }
        while (left-- > 0) {
            val block = synchronized(lock) { queue.removeFirstOrNull() } ?: return
            block.run()
        }
    }
}

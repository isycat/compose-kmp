package androidx.compose.ui.window

import androidx.compose.ui.util.DesktopNativeMainThread
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Runnable
import platform.posix.getenv
import platform.posix.usleep

/** Work queued for the main thread wakes its loop, however much is queued before the loop waits again. */
@OptIn(ObsoleteWorkersApi::class)
class X11WakeTest {
    @Test
    fun moreWorkThanAPipeHoldsIsQueuedInOneTurn() {
        if (getenv("DISPLAY") == null) return println("skipped: no display")
        X11.display
        var ran = 0
        // Queued on another thread: where that never comes to its end, the test does all the same.
        val other = Worker.start()
        other.executeAfter(0) { repeat(MANY) { queue { ran++ } } }
        val start = TimeSource.Monotonic.markNow()
        while (ran < MANY && start.elapsedNow() < 20.seconds) {
            DesktopNativeMainThread.runs()
            usleep(1000u)
        }
        assertEquals(MANY, ran, "what was queued before the loop waited")
        // The loop still waits, and is still woken, each time.
        repeat(20) { round ->
            while (DesktopNativeMainThread.hasWork) DesktopNativeMainThread.runs()
            other.executeAfter(20_000) { queue { ran++ } }
            val asked = TimeSource.Monotonic.markNow()
            while (ran == MANY + round) {
                if (!DesktopNativeMainThread.hasWork) X11.waitForWork(5_000)
                DesktopNativeMainThread.runs()
                assertTrue(asked.elapsedNow() < 4.seconds, "woken in round $round")
            }
        }
        other.requestTermination()
    }

    private fun queue(work: () -> Unit) = DesktopNativeMainThread.dispatcher.dispatch(EmptyCoroutineContext, Runnable { work() })

    private companion object {
        /** A pipe holds 65,536 bytes. */
        const val MANY = 100_000
    }
}

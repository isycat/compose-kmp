package androidx.compose.ui.window

import androidx.compose.ui.util.DesktopNativeMainThread
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import platform.windows.Sleep

/** The screen's refreshes where the compositor stops answering: the windows' frames go on by time. */
@OptIn(ExperimentalAtomicApi::class)
class RefreshesTest {
    @Volatile
    private var answers = false
    private val calls = AtomicInt(0)

    @Test
    fun theCallsGoOnWhileTheCompositorDoesNotAnswerAndFollowItAgainOnceItDoes() {
        val frames = CompositorFrames {
            // The third call hangs until the compositor is well again.
            if (calls.incrementAndFetch() == 3) while (!answers) Sleep(5u)
            true
        }
        val refreshes = Refreshes(frames)
        repeat(20) { refreshed(refreshes) }
        assertEquals(3, calls.load(), "no other call while one is unanswered")
        answers = true
        val start = TimeSource.Monotonic.markNow()
        while (calls.load() < 6 && start.elapsedNow() < 10.seconds) refreshed(refreshes)
        assertTrue(calls.load() >= 6, "the compositor is asked again")
    }

    @Test
    fun aFrameIsWaitedForNoLongerThanAsked() {
        val frames = CompositorFrames { while (!answers) Sleep(5u); true }
        val start = TimeSource.Monotonic.markNow()
        assertNull(frames.next(50u))
        assertNull(frames.next(50_000u), "at once, the first still out")
        assertTrue(start.elapsedNow() < 10.seconds)
        answers = true
    }

    private fun refreshed(refreshes: Refreshes) {
        var came = false
        refreshes.ask { came = true }
        val asked = TimeSource.Monotonic.markNow()
        while (!came) {
            DesktopNativeMainThread.runs()
            assertTrue(asked.elapsedNow() < 10.seconds, "a refresh after ${calls.load()} calls")
            Sleep(1u)
        }
    }
}

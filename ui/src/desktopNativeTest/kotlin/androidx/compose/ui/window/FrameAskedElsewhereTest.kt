@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.window

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.DesktopNativeMainThread
import kotlin.concurrent.Volatile
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.cinterop.toKString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.posix.getenv
import platform.posix.usleep

/** A part that asks on another thread to be drawn again (a picture ready there) is drawn, however soon the frame it asks for runs. */
@OptIn(ObsoleteWorkersApi::class)
class FrameAskedElsewhereTest {
    @Volatile
    private var ran = false

    @Test
    fun aFrameThatRunsWhileItIsStillBeingAskedForIsNotLost() {
        val main = Worker.current
        fun draw() = DesktopNativeMainThread.dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            renderWindows()
            ran = true
        })
        // The program's pacing: on another thread it returns only once the frame has run, as where the system stops that
        // thread for a moment.
        val came = waited(pacing = {
            if (Worker.current == main) draw()
            else {
                ran = false
                draw()
                val asked = TimeSource.Monotonic.markNow()
                while (!ran && asked.elapsedNow() < 2.seconds) usleep(200u)
            }
        }) ?: return
        assertTrue(came, "what was asked for on another thread is drawn")
    }

    @Test
    fun aFrameAskedForWhileTheLoopWaitsForEventsWakesIt() {
        val came = waited(pacing = null) ?: return
        assertTrue(came, "what was asked for on another thread is drawn")
    }

    /** Whether a part asking on another thread, three times, each with the window at rest, was drawn each time; null where no window can open. */
    private fun waited(pacing: (() -> Unit)?): Boolean? {
        if (getenv("DISPLAY") == null && getenv("TOOLKIT_PRIVATE_DISPLAY")?.toKString() != "1") return null.also { println("skipped: no display") }
        var came = 0
        val part = Part()
        windowFrames = pacing
        try {
            Window("Frames", DpSize(200.dp, 100.dp)) {
                Layout(modifier = PartElement(part)) { _, constraints -> layout(constraints.maxWidth, constraints.maxHeight) {} }
                LaunchedEffect(Unit) {
                    repeat(3) {
                        delay(300)
                        val asked = TimeSource.Monotonic.markNow()
                        // Nobody waits for it to end, and one wait here: what ends on the main thread wakes the loop itself.
                        launch(Dispatchers.Default) {
                            delay(200)
                            part.invalidateDraw()
                        }
                        delay(1_500)
                        if (part.drawn?.let { it - asked in Duration.ZERO..1.seconds } == true) came++
                    }
                    window.close()
                }
            }
            runWindows()
        } finally {
            windowFrames = null
        }
        return came == 3
    }

    private class Part : Modifier.Node(), DrawModifierNode {
        /** When it was drawn last. */
        var drawn: TimeSource.Monotonic.ValueTimeMark? = null
        override fun ContentDrawScope.draw() {
            drawn = TimeSource.Monotonic.markNow()
        }
    }

    private class PartElement(private val part: Part) : ModifierNodeElement<Part>() {
        override fun create() = part
        override fun update(node: Part) {}
        override fun equals(other: Any?) = other is PartElement && other.part === part
        override fun hashCode() = 0
    }
}

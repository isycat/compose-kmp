@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.window

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.cinterop.toKString
import kotlinx.coroutines.delay
import platform.posix.getenv

/** A window's picture ([NativeWindow.capture]) as it is drawn by the processor, and then through OpenGL. */
class WindowCaptureTest {
    private var color by mutableStateOf(Color.Red)

    @Test
    fun aWindowsPictureIsWhatItDraws() {
        // On Windows a window opens on the person's screen unless the run says that it has one of its own.
        if (getenv("DISPLAY") == null && getenv("TOOLKIT_PRIVATE_DISPLAY")?.toKString() != "1") return println("skipped: no display")
        var failure: Throwable? = null
        val drawnBy = ArrayList<Boolean>()
        var closed: NativeWindow? = null
        Window("Capture", DpSize(200.dp, 100.dp)) {
            Layout(
                modifier = Modifier.drawBehind {
                    drawRect(color)
                    drawRect(Color.Blue, Offset.Zero, Size(20f, 10f))
                },
            ) { _, constraints -> layout(constraints.maxWidth, constraints.maxHeight) {} }
            LaunchedEffect(Unit) {
                try {
                    closed = window
                    repeat(2) { withFrameNanos { } }
                    delay(200)
                    for (openGl in listOf(false, true)) {
                        if (openGl) {
                            WindowGraphics.need()
                            for (i in 0 until 100) if (window.compose.context == null) delay(50)
                        }
                        drawnBy += window.compose.context != null
                        for (now in listOf(Color.Green, Color.Yellow)) {
                            // Without waiting for a frame: its picture is of what it is told to show.
                            color = now
                            val picture = assertNotNull(window.capture(), "no picture")
                            assertEquals(true to true, (picture.width > 100) to (picture.height > 50), "its size")
                            assertEquals(Color.Blue.toArgb(), picture.getColor(4, 4), "the top left")
                            assertEquals(now.toArgb(), picture.getColor(picture.width - 3, picture.height - 3), "the rest")
                            picture.close()
                        }
                    }
                } catch (thrown: Throwable) {
                    failure = thrown
                } finally {
                    window.close()
                }
            }
        }
        runWindows()
        failure?.let { throw it }
        println("drawn through OpenGL: $drawnBy")
        assertEquals(true, drawnBy.last(), "OpenGL drew the last ones")
        assertNull(assertNotNull(closed).capture(), "none once closed")
    }
}

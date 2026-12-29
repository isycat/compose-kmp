package androidx.compose.ui.window

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.posix.getenv
import androidx.compose.ui.platform.x11.*

/** The icon a Linux window gives the system. */
class X11IconTest {
    /** Drawing it at every size takes a few milliseconds, which the first frame doesn't wait for. */
    @Test
    fun theIconIsDrawnAfterTheFirstFrameAtEverySize() {
        if (getenv("DISPLAY") == null) return println("skipped: no display")
        val done = ArrayList<String>()
        var given = emptyList<Int>()
        val icon = object : Painter() {
            override val intrinsicSize = Size(256f, 256f)
            override fun DrawScope.onDraw() {
                done += "icon"
                drawRect(Color.Red)
            }
        }
        Window("Icon", DpSize(200.dp, 100.dp), icon = icon) {
            Layout(Modifier.drawBehind { done += "frame" }) { _, _ -> layout(10, 10) {} }
            LaunchedEffect(Unit) {
                repeat(2) { withFrameNanos { } }
                given = sidesOf(nativeWindows.single().system.id)
                window.close()
            }
        }
        runWindows()
        assertEquals("frame", done.first())
        assertTrue("icon" in done)
        assertEquals(listOf(16, 24, 32, 48, 64, 128, 256), given)
    }

    /** The sizes of the icons in the window's _NET_WM_ICON, red all of them. */
    private fun sidesOf(window: ULong): List<Int> = memScoped {
        val display = X11.display
        val type = alloc<ULongVar>(); val format = alloc<IntVar>(); val count = alloc<ULongVar>(); val left = alloc<ULongVar>()
        val data = alloc<CPointerVar<UByteVar>>()
        XGetWindowProperty(display, window, XInternAtom(display, "_NET_WM_ICON", 0), 0, 1_000_000, 0, XA_CARDINAL, type.ptr, format.ptr, count.ptr, left.ptr, data.ptr)
        val values = data.value?.reinterpret<LongVar>() ?: return emptyList()
        val sides = ArrayList<Int>()
        var at = 0
        while (at < count.value.toInt()) {
            val side = values[at].toInt()
            assertEquals(side, values[at + 1].toInt())
            for (i in 0 until side * side) assertEquals(0xffff0000L, values[at + 2 + i] and 0xffffffffL)
            sides += side
            at += 2 + side * side
        }
        XFree(values)
        sides
    }
}

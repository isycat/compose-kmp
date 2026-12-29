@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.window

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.x11.*
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.invoke
import kotlinx.cinterop.reinterpret
import platform.posix.RTLD_NOW
import platform.posix.dlopen
import platform.posix.dlsym
import platform.posix.getenv

/** A window lets go of the pointer while a button is down in it, for a window manager to move the window ([letGoOfPointer]). */
@OptIn(InternalComposeUiApi::class)
class X11LetGoTest {
    @Test
    fun anotherProgramTakesThePointerAndTheInterfaceHearsTheButtonGoUp() {
        if (getenv("DISPLAY") == null) return println("skipped: no display")
        val press = dlopen("libXtst.so.6", RTLD_NOW)?.let { dlsym(it, "XTestFakeButtonEvent") } ?: return println("skipped: no XTest")
        val fake = press.reinterpret<CFunction<(CPointer<Display>?, UInt, Int, ULong) -> Int>>()
        val other = XOpenDisplay(null)
        val told = ArrayList<PointerEventType>()
        val taken = ArrayList<Int>()
        fun take() = XGrabPointer(other, XDefaultRootWindow(other), 0, ButtonReleaseMask.toUInt(), GrabModeAsync, GrabModeAsync, 0u, 0u, 0u)
        fun button(down: Boolean) {
            fake(other, 1u, if (down) 1 else 0, 0u)
            XSync(other, 0)
        }
        Window("Let go", DpSize(200.dp, 100.dp)) {
            Layout(Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val type = awaitPointerEvent().type
                        if (type == PointerEventType.Press || type == PointerEventType.Release) told += type
                        if (type != PointerEventType.Press) continue
                        taken += take()
                        window.letGoOfPointer()
                        taken += take()
                    }
                }
            }) { _, _ -> layout(200, 100) {} }
            LaunchedEffect(Unit) {
                repeat(5) { withFrameNanos { } }
                XWarpPointer(other, 0u, nativeWindows.single().system.id, 0, 0, 0u, 0u, 50, 50)
                XSync(other, 0)
                repeat(5) { withFrameNanos { } }
                button(down = true)
                for (frame in 0 until 300) if (told.size < 2) withFrameNanos { }
                button(down = false)
                repeat(5) { withFrameNanos { } }
                window.close()
            }
        }
        runWindows()
        XCloseDisplay(other)
        assertEquals(listOf(AlreadyGrabbed, GrabSuccess), taken, "held by the window, then free")
        assertEquals(listOf(PointerEventType.Press, PointerEventType.Release), told)
    }
}

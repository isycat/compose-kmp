package androidx.compose.ui.window

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.x11.*
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.getenv

/** The keys a Linux window says are held (`LocalWindowInfo`), by the events the X server sends it. */
class X11HeldKeysTest {
    @Test
    fun theWindowSaysWhichKeysAreHeld() {
        if (getenv("DISPLAY") == null) return println("skipped: no display")
        val said = ArrayList<String>()
        Window("Held keys", DpSize(200.dp, 100.dp)) {
            val info = LocalWindowInfo.current
            LaunchedEffect(Unit) {
                repeat(2) { withFrameNanos { } }
                val id = nativeWindows.single().system.id
                suspend fun after(what: String, expected: String, send: () -> Unit) {
                    send()
                    for (frame in 0 until 60) if (info.keyboardModifiers.words() != expected) withFrameNanos { }
                    said += "$what: ${info.keyboardModifiers.words()}"
                }
                // A key's own event says what was held before it.
                after("Shift pressed", "shift") { key(id, XK_Shift_L, 0u, pressed = true) }
                after("Control with it", "ctrl shift") { key(id, XK_Control_L, ShiftMask.toUInt(), pressed = true) }
                after("Shift let go", "ctrl") { key(id, XK_Shift_L, (ShiftMask or ControlMask).toUInt(), pressed = false) }
                after("Control let go", "") { key(id, XK_Control_L, ControlMask.toUInt(), pressed = false) }
                after("the pointer with Alt", "alt") { move(id, Mod1Mask.toUInt()) }
                after("the pointer without", "") { move(id, 0u) }
                window.close()
            }
        }
        runWindows()
        assertEquals(
            listOf("Shift pressed: shift", "Control with it: ctrl shift", "Shift let go: ctrl", "Control let go: ", "the pointer with Alt: alt", "the pointer without: "),
            said,
        )
    }

    private fun PointerKeyboardModifiers.words() = listOfNotNull("ctrl".takeIf { isCtrlPressed }, "shift".takeIf { isShiftPressed }, "alt".takeIf { isAltPressed }).joinToString(" ")

    private fun key(window: ULong, keysym: Int, state: UInt, pressed: Boolean) = memScoped {
        val event = alloc<XEvent>()
        event.xkey.apply {
            type = if (pressed) KeyPress else KeyRelease
            display = X11.display
            this.window = window
            root = XDefaultRootWindow(X11.display)
            same_screen = 1
            keycode = XKeysymToKeycode(X11.display, keysym.convert()).convert()
            this.state = state
        }
        XSendEvent(X11.display, window, 0, if (pressed) KeyPressMask else KeyReleaseMask, event.ptr)
        XFlush(X11.display)
    }

    private fun move(window: ULong, state: UInt) = memScoped {
        val event = alloc<XEvent>()
        event.xmotion.apply {
            type = MotionNotify
            display = X11.display
            this.window = window
            root = XDefaultRootWindow(X11.display)
            same_screen = 1
            x = 20
            y = 20
            this.state = state
        }
        XSendEvent(X11.display, window, 0, PointerMotionMask, event.ptr)
        XFlush(X11.display)
    }
}

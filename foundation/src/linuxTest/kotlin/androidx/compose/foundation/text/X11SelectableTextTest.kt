@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package androidx.compose.foundation.text

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.systemClipboard
import androidx.compose.ui.platform.x11.*
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.X11
import androidx.compose.ui.window.nativeWindows
import androidx.compose.ui.window.runWindows
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals

/** Text selected and copied in a Linux window, with the mouse and the keys sent to it as the X server sends them. */
class X11SelectableTextTest {
    @Test
    fun selectedTextIsOnTheClipboardAfterCtrlCAndAfterTheCopyKey() {
        if (getenv("DISPLAY") == null) return println("skipped: no display")
        val held = ArrayList<String?>()
        Window("Select", DpSize(300.dp, 200.dp)) {
            SelectionContainer { BasicText("words more") }
            LaunchedEffect(Unit) {
                suspend fun frames() = repeat(5) { withFrameNanos { } }
                frames()
                val id = nativeWindows.single().system.id
                suspend fun type(keysym: Int, state: UInt) {
                    for (pressed in listOf(true, false)) key(id, keysym, state, pressed)
                    frames()
                    held += systemClipboard?.text()
                    systemClipboard?.setText("other")
                }
                systemClipboard?.setText("other")
                pointer(id, MotionNotify, 1, 0u)
                pointer(id, ButtonPress, 1, 0u)
                for (x in listOf(20, 100, 250)) { pointer(id, MotionNotify, x, Button1Mask.toUInt()); frames() }
                pointer(id, ButtonRelease, 250, Button1Mask.toUInt())
                frames()
                type(XK_c, 0u)
                type(XK_c, ControlMask.toUInt())
                type(XF86_COPY, 0u)
                window.close()
            }
        }
        runWindows()
        assertEquals(listOf<String?>("other", "words more", "words more"), held)
    }

    private fun send(window: ULong, mask: Long, fill: XEvent.() -> Unit) = memScoped {
        val event = alloc<XEvent>().apply(fill)
        XSendEvent(X11.display, window, 0, mask, event.ptr)
        XFlush(X11.display)
    }

    private fun key(window: ULong, keysym: Int, state: UInt, pressed: Boolean) = send(window, if (pressed) KeyPressMask else KeyReleaseMask) {
        xkey.type = if (pressed) KeyPress else KeyRelease
        xkey.display = X11.display
        xkey.window = window
        xkey.root = XDefaultRootWindow(X11.display)
        xkey.same_screen = 1
        xkey.keycode = XKeysymToKeycode(X11.display, keysym.convert()).convert()
        xkey.state = state
    }

    private var time = 1_000uL

    private fun pointer(window: ULong, kind: Int, atX: Int, held: UInt) {
        time += 20u
        if (kind == MotionNotify) send(window, PointerMotionMask) {
            xmotion.type = kind; xmotion.display = X11.display; xmotion.window = window; xmotion.root = XDefaultRootWindow(X11.display)
            xmotion.same_screen = 1; xmotion.time = time; xmotion.x = atX; xmotion.y = 8; xmotion.state = held
        } else send(window, if (kind == ButtonPress) ButtonPressMask else ButtonReleaseMask) {
            xbutton.type = kind; xbutton.display = X11.display; xbutton.window = window; xbutton.root = XDefaultRootWindow(X11.display)
            xbutton.same_screen = 1; xbutton.time = time; xbutton.x = atX; xbutton.y = 8; xbutton.state = held; xbutton.button = 1u
        }
    }

    private companion object {
        /** XF86Copy of XF86keysym.h, the key named Copy. */
        const val XF86_COPY = 0x1008ff57
    }
}

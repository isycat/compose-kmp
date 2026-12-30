package androidx.compose.ui.window

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.x11.*
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.getenv

/** The numpad's keys in a Linux window, sent to it as the X server sends a keyboard's. */
class X11NumpadTest {
    @Test
    fun theNumpadsKeysAreDigitsWhereTheyTypeOnes() {
        if (getenv("DISPLAY") == null) return println("skipped: no display")
        val told = ArrayList<Told>()
        val numLock = X11.numLockMask
        assertNotEquals(0u, numLock, "the display maps Num Lock")
        val shift = ShiftMask.toUInt()
        Window("Numpad", DpSize(200.dp, 100.dp)) {
            val focus = remember { FocusRequester() }
            Layout(Modifier.onKeyEvent { told += Told(it.key, it.type, it.utf16CodePoint); true }.focusRequester(focus).focusTarget()) { _, _ -> layout(10, 10) {} }
            LaunchedEffect(Unit) {
                focus.requestFocus()
                repeat(2) { withFrameNanos { } }
                val id = nativeWindows.single().system.id
                // Shift turns digits back into the other keys, and changes nothing without Num Lock.
                for (keysym in KEYS.keys) for (state in listOf(numLock, 0u, numLock or shift, shift)) {
                    send(id, keysym, state, pressed = true)
                    send(id, keysym, state, pressed = false)
                }
                // Num Lock goes off while a key is held: its release is the same key's.
                send(id, XK_KP_End, numLock, pressed = true)
                send(id, XK_KP_End, 0u, pressed = false)
                val expected = KEYS.size * 8 + 2
                for (frame in 0 until 300) if (told.size < expected) withFrameNanos { }
                window.close()
            }
        }
        runWindows()
        val expected = KEYS.values.flatMap { (digit, plain, character) ->
            pressAndRelease(digit, character) + pressAndRelease(plain, null) + pressAndRelease(plain, null) + pressAndRelease(plain, null)
        } + pressAndRelease(Key.NumPad1, '1')
        assertEquals(expected.joinToString("\n"), told.joinToString("\n") { if (it.type == KeyEventType.KeyDown && it.codePoint >= 32) "$it" else "${it.copy(codePoint = 0)}" })
    }

    /** What a control asks as it is pressed: a click says nothing of the keys itself. */
    @Test
    fun theWindowTellsWhichKeysAreHeld() {
        if (getenv("DISPLAY") == null) return println("skipped: no display")
        val held = ArrayList<Boolean>()
        Window("Held keys", DpSize(200.dp, 100.dp)) {
            val focus = remember { FocusRequester() }
            val info = LocalWindowInfo.current
            Layout(Modifier.onKeyEvent { held += info.keyboardModifiers.isShiftPressed; true }.focusRequester(focus).focusTarget()) { _, _ -> layout(10, 10) {} }
            LaunchedEffect(Unit) {
                focus.requestFocus()
                repeat(2) { withFrameNanos { } }
                val id = nativeWindows.single().system.id
                for (state in listOf(ShiftMask.toUInt(), 0u)) send(id, XK_KP_End, state, pressed = true)
                for (frame in 0 until 300) if (held.size < 2) withFrameNanos { }
                nativeWindows.single().apply {
                    pointer(PointerEventType.Move, 5f, 5f, PointerKeyboardModifiers(isShiftPressed = true))
                    held += info.keyboardModifiers.isShiftPressed
                    focused(false)
                    held += info.keyboardModifiers.isShiftPressed
                }
                window.close()
            }
        }
        runWindows()
        assertEquals(listOf(true, false, true, false), held)
    }

    private data class Told(val key: Key, val type: KeyEventType, val codePoint: Int)

    private fun pressAndRelease(key: Key, types: Char?) = listOf(Told(key, KeyEventType.KeyDown, types?.code ?: 0), Told(key, KeyEventType.KeyUp, 0))

    private fun send(window: ULong, keysym: Int, state: UInt, pressed: Boolean) = memScoped {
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

    private companion object {
        /** By the unshifted keysym: the key with Num Lock, the one without, and what it types. */
        val KEYS = mapOf(
            XK_KP_Insert to Triple(Key.NumPad0, Key.NumPadInsert, '0'),
            XK_KP_End to Triple(Key.NumPad1, Key.NumPadMoveEnd, '1'),
            XK_KP_Down to Triple(Key.NumPad2, Key.NumPadDirectionDown, '2'),
            XK_KP_Next to Triple(Key.NumPad3, Key.NumPadPageDown, '3'),
            XK_KP_Left to Triple(Key.NumPad4, Key.NumPadDirectionLeft, '4'),
            XK_KP_Begin to Triple(Key.NumPad5, Key.Clear, '5'),
            XK_KP_Right to Triple(Key.NumPad6, Key.NumPadDirectionRight, '6'),
            XK_KP_Home to Triple(Key.NumPad7, Key.NumPadMoveHome, '7'),
            XK_KP_Up to Triple(Key.NumPad8, Key.NumPadDirectionUp, '8'),
            XK_KP_Prior to Triple(Key.NumPad9, Key.NumPadPageUp, '9'),
            XK_KP_Delete to Triple(Key.NumPadDot, Key.NumPadDelete, '.'),
        )
    }
}

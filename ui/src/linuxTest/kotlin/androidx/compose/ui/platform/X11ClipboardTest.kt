@file:OptIn(ExperimentalForeignApi::class, kotlin.native.concurrent.ObsoleteWorkersApi::class)

package androidx.compose.ui.platform

import androidx.compose.ui.platform.x11.*
import kotlinx.cinterop.*
import platform.posix.usleep
import kotlin.concurrent.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What another program, here one on an X11 connection of its own, holds on the clipboard. Needs a display; without one it checks nothing. */
class X11ClipboardTest {
    @Test
    fun aPictureIsReadWhole() = holding("image/png", png(1_000)) { assertContentEquals(png(1_000), it.picture()) }

    @Test
    fun aLargePictureIsReadInParts() = holding("image/png", png(1_000_000), part = 65_536) {
        assertContentEquals(png(1_000_000), it.picture())
        assertContentEquals(png(1_000_000), it.picture(), "once more")
        assertNull(it.text())
    }

    @Test
    fun textInPartsIsReadToo() = holding("UTF8_STRING", ByteArray(200_000) { 'a'.code.toByte() }, part = 65_536) {
        assertEquals("a".repeat(200_000), it.text())
        assertNull(it.picture())
    }

    @Test
    fun aPictureThatStopsHalfwayIsNone() = holding("image/png", png(200_000), part = 65_536, parts = 2) { assertNull(it.picture()) }

    /** A file laid out as a PNG is, [size] bytes of data in it. */
    private fun png(size: Int): ByteArray {
        fun chunk(name: String, data: ByteArray) =
            ByteArray(4) { (data.size ushr (24 - 8 * it)).toByte() } + name.encodeToByteArray() + data + ByteArray(4)
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        return signature + chunk("IDAT", ByteArray(size) { (it * 31).toByte() }) + chunk("IEND", ByteArray(0))
    }

    /** Runs [check] while another program holds [bytes] as [target], given in parts of [part] bytes, [parts] of them at most. */
    private fun holding(target: String, bytes: ByteArray, part: Int = Int.MAX_VALUE, parts: Int = Int.MAX_VALUE, check: (X11Clipboard) -> Unit) {
        XInitThreads()
        val display = XOpenDisplay(null) ?: return println("no X11 display: not checked")
        val state = AtomicInt(STARTING)
        val worker = Worker.start()
        val program = worker.execute(TransferMode.SAFE, { { hold(target, bytes, part, parts, state) } }) { it() }
        try {
            while (state.value == STARTING) usleep(1_000u)
            check(X11Clipboard(display))
        } finally {
            state.value = ENDED
            program.result
            worker.requestTermination().result
            XCloseDisplay(display)
        }
    }

    private fun hold(target: String, bytes: ByteArray, part: Int, parts: Int, state: AtomicInt) = memScoped {
        val display = XOpenDisplay(null)!!
        val window = XCreateSimpleWindow(display, XDefaultRootWindow(display), 0, 0, 1u, 1u, 0u, 0u, 0u)
        val wanted = XInternAtom(display, target, 0)
        val inParts = XInternAtom(display, "INCR", 0)
        XSetSelectionOwner(display, XInternAtom(display, "CLIPBOARD", 0), window, CurrentTime.toULong())
        XSync(display, 0)
        state.value = HOLDING
        val event = alloc<XEvent>()
        var sent = 0
        var left = 0
        while (state.value != ENDED) {
            if (XPending(display) == 0) {
                usleep(1_000u)
                continue
            }
            XNextEvent(display, event.ptr)
            if (event.type == SelectionRequest) {
                val request = event.xselectionrequest
                val reply = alloc<XEvent>()
                reply.xselection.type = SelectionNotify
                reply.xselection.requestor = request.requestor
                reply.xselection.selection = request.selection
                reply.xselection.target = request.target
                reply.xselection.time = request.time
                reply.xselection.property = if (request.target == wanted) request.property else 0uL
                if (request.target == wanted && bytes.size <= part) {
                    write(display, request.requestor, request.property, wanted, bytes)
                } else if (request.target == wanted) {
                    sent = 0
                    left = parts
                    XSelectInput(display, request.requestor, PropertyChangeMask)
                    val size = alloc<LongVar> { value = bytes.size.toLong() }
                    XChangeProperty(display, request.requestor, request.property, inParts, 32, PropModeReplace, size.ptr.reinterpret(), 1)
                }
                XSendEvent(display, request.requestor, 0, 0, reply.ptr)
            } else if (event.type == PropertyNotify && event.xproperty.state == PropertyDelete && left > 0 && sent <= bytes.size) {
                val end = minOf(bytes.size, sent + part)
                write(display, event.xproperty.window, event.xproperty.atom, wanted, bytes.copyOfRange(sent, end))
                // The empty part that ends it goes out once.
                sent = if (sent == bytes.size) bytes.size + 1 else end
                left--
            }
            XFlush(display)
        }
        XCloseDisplay(display)
        Unit
    }

    private fun write(display: CPointer<Display>, window: Window, property: Atom, type: Atom, bytes: ByteArray) {
        if (bytes.isEmpty()) {
            XChangeProperty(display, window, property, type, 8, PropModeReplace, null, 0)
        } else bytes.usePinned {
            XChangeProperty(display, window, property, type, 8, PropModeReplace, it.addressOf(0).reinterpret(), bytes.size)
        }
    }

    private companion object {
        const val STARTING = 0
        const val HOLDING = 1
        const val ENDED = 2
    }
}

@file:OptIn(ExperimentalForeignApi::class)

package androidx.compose.ui.window

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.FileUris
import androidx.compose.ui.platform.x11.*
import kotlinx.cinterop.*

/**
 * Files dragged onto [window] from another program, by the desktops' own protocol (XDND, version 5). The program they
 * come from tells the window where they are with client messages, and gives their names once the window asks for them;
 * it is answered whether they could be dropped there once they are known.
 */
internal class X11Drop(private val display: CPointer<Display>, private val window: Window, private val drag: FileDrag) {
    /** The protocol's names on the display. */
    class Atoms(display: CPointer<Display>) {
        val aware = XInternAtom(display, "XdndAware", 0)
        val enter = XInternAtom(display, "XdndEnter", 0)
        val position = XInternAtom(display, "XdndPosition", 0)
        val status = XInternAtom(display, "XdndStatus", 0)
        val leave = XInternAtom(display, "XdndLeave", 0)
        val drop = XInternAtom(display, "XdndDrop", 0)
        val finished = XInternAtom(display, "XdndFinished", 0)
        val selection = XInternAtom(display, "XdndSelection", 0)
        val types = XInternAtom(display, "XdndTypeList", 0)
        val copy = XInternAtom(display, "XdndActionCopy", 0)
        val uriList = XInternAtom(display, "text/uri-list", 0)
        val received = XInternAtom(display, "COMPOSE_DROP", 0)
        val inParts = XInternAtom(display, "INCR", 0)
    }

    /** How far the names of the files over the window are. */
    private enum class Names { NotAsked, Asked, Known, None }

    private val atoms = X11.dropAtoms

    /** The window the files are dragged from; 0 while there are none. */
    private var source: Window = 0UL
    private var names = Names.NotAsked
    private var at = Offset.Zero

    /** What the source waits for until the names are known: whether they could be dropped, and that they were. */
    private var statusDue = false
    private var dropDue = false

    /** The names so far, where the source gives them in parts (INCR). */
    private var parts: ByteArray? = null

    init {
        memScoped {
            val version = alloc<AtomVar>()
            version.value = VERSION.toULong()
            XChangeProperty(display, window, atoms.aware, XA_ATOM, 32, PropModeReplace, version.ptr.reinterpret(), 1)
        }
    }

    /** Handles a client message to the window; whether it was the protocol's. */
    fun message(event: XClientMessageEvent): Boolean {
        val from = event.data.l[0].toULong()
        when (event.message_type) {
            atoms.enter -> {
                ended()
                source = from
                names = if (offersFiles(event)) Names.NotAsked else Names.None
            }
            atoms.position -> if (from == source) {
                at = place(event.data.l[2])
                statusDue = true
                if (names == Names.NotAsked) ask(event.data.l[3].toULong()) else if (names != Names.Asked) status(drag.moved(at))
            }
            atoms.leave -> if (from == source) ended()
            atoms.drop -> if (from == source) {
                dropDue = true
                if (names == Names.NotAsked) ask(event.data.l[2].toULong()) else if (names != Names.Asked) finish()
            }
            else -> return false
        }
        return true
    }

    /** The answer to [ask]. */
    fun answered(event: XSelectionEvent) {
        if (event.selection != atoms.selection || names != Names.Asked) return
        if (event.property == 0UL) return known(null)
        val (type, bytes) = read()
        if (type == atoms.inParts) parts = ByteArray(0) else known(bytes)
    }

    /** A property of the window changed: the next part of the names, where they come in parts; an empty one ends them. */
    fun propertyChanged(event: XPropertyEvent) {
        val before = parts ?: return
        if (event.atom != atoms.received || event.state != PropertyNewValue) return
        val part = read().second
        if (part.isEmpty()) known(before) else parts = before + part
    }

    private fun ask(time: ULong) {
        names = Names.Asked
        XConvertSelection(display, atoms.selection, atoms.uriList, atoms.received, window, time)
        XFlush(display)
    }

    private fun known(list: ByteArray?) {
        parts = null
        val paths = list?.let { FileUris.paths(it.decodeToString()) }.orEmpty()
        names = if (paths.isEmpty()) Names.None else Names.Known
        val takes = drag.entered(paths, at)
        if (statusDue) status(takes)
        if (dropDue) finish()
    }

    /** Tells the source whether the files could be dropped where they are; it is to tell every move. */
    private fun status(takes: Boolean) {
        statusDue = false
        tell(atoms.status, if (takes) 1L else 0L, 0L, 0L, if (takes) atoms.copy.toLong() else 0L)
    }

    /** The files are dropped, and the source is told whether they were taken. */
    private fun finish() {
        val from = source
        val taken = drag.dropped(at)
        // Taking them may have closed the window, or run events of its own.
        if (source == from) source = 0UL
        dropDue = false
        tell(atoms.finished, if (taken) 1L else 0L, if (taken) atoms.copy.toLong() else 0L, to = from)
    }

    private fun ended() {
        source = 0UL
        statusDue = false
        dropDue = false
        parts = null
        drag.left()
    }

    /** Sends the source [type]; it may be gone by now, which X reports as an error that would end the program. */
    private fun tell(type: Atom, vararg values: Long, to: Window = source): Unit = memScoped {
        val event = alloc<XEvent>()
        event.xclient.type = ClientMessage
        event.xclient.display = display
        event.xclient.window = to
        event.xclient.message_type = type
        event.xclient.format = 32
        event.xclient.data.l[0] = window.toLong()
        for (i in 1..4) event.xclient.data.l[i] = values.getOrElse(i - 1) { 0L }
        mayFail { XSendEvent(display, to, 0, 0, event.ptr) }
    }

    private fun mayFail(action: () -> Unit) {
        XSync(display, 0)
        val handler = XSetErrorHandler(staticCFunction { _, _ -> 0 })
        action()
        XSync(display, 0)
        XSetErrorHandler(handler)
    }

    /** Whether the source offers a list of files: it names three types in its message, or all of them on its window. */
    private fun offersFiles(event: XClientMessageEvent): Boolean {
        if (event.data.l[1] and 1L == 0L) return (2..4).any { event.data.l[it].toULong() == atoms.uriList }
        var offered = false
        mayFail {
            property(source, atoms.types, delete = false) { _, format, data, count ->
                val types = data.reinterpret<AtomVar>()
                offered = format == 32 && (0 until count).any { types[it] == atoms.uriList }
            }
        }
        return offered
    }

    /** The names as they came, and their type; read, they are taken off the window, which asks for the next part. */
    private fun read(): Pair<Atom, ByteArray> {
        var read = 0UL to ByteArray(0)
        property(window, atoms.received, delete = true) { type, format, data, count ->
            read = type to if (format == 8) data.readBytes(count) else ByteArray(0)
        }
        return read
    }

    private fun property(of: Window, name: Atom, delete: Boolean, read: (type: Atom, format: Int, data: CPointer<UByteVar>, count: Int) -> Unit) = memScoped {
        val type = alloc<AtomVar>()
        val format = alloc<IntVar>()
        val count = alloc<ULongVar>()
        val after = alloc<ULongVar>()
        val data = alloc<CPointerVar<UByteVar>>()
        XGetWindowProperty(
            display, of, name, 0, Int.MAX_VALUE.toLong() / 4, if (delete) 1 else 0, AnyPropertyType.toULong(),
            type.ptr, format.ptr, count.ptr, after.ptr, data.ptr,
        )
        data.value?.let {
            read(type.value, format.value, it, count.value.toInt())
            XFree(it)
        }
    }

    /** A place on the screen, as the protocol packs it, in the window. */
    private fun place(packed: Long): Offset = memScoped {
        val x = alloc<IntVar>()
        val y = alloc<IntVar>()
        val child = alloc<WindowVar>()
        XTranslateCoordinates(
            display, XRootWindow(display, X11.screen), window,
            (packed shr 16).toShort().toInt(), packed.toShort().toInt(), x.ptr, y.ptr, child.ptr,
        )
        Offset(x.value.toFloat(), y.value.toFloat())
    }

    private companion object {
        const val VERSION = 5
    }
}

@file:OptIn(ExperimentalForeignApi::class)

package androidx.compose.ui.platform

import androidx.compose.ui.platform.x11.*
import kotlinx.cinterop.*
import platform.posix.POLLIN
import platform.posix.poll
import platform.posix.pollfd
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The X11 clipboard (the CLIPBOARD selection) as text and as a file list: what the program copies it offers from a window of
 * its own (text as UTF8_STRING and STRING; files as `text/uri-list`, which Dolphin, Thunar and the portals read, and
 * `x-special/gnome-copied-files`, which Nautilus and Nemo read), and what another program holds it asks for, waiting up to
 * a second for the answer.
 */
internal class X11Clipboard(private val display: CPointer<Display>) : DesktopNativeClipboard {
    val owner: Window = XCreateSimpleWindow(display, XDefaultRootWindow(display), 0, 0, 1u, 1u, 0u, 0u, 0u)
    private val clipboard = XInternAtom(display, "CLIPBOARD", 0)
    private val utf8 = XInternAtom(display, "UTF8_STRING", 0)
    private val targets = XInternAtom(display, "TARGETS", 0)
    private val received = XInternAtom(display, "COMPOSE_CLIPBOARD", 0)
    private val uriList = XInternAtom(display, "text/uri-list", 0)
    private val gnomeFiles = XInternAtom(display, "x-special/gnome-copied-files", 0)

    // What the program copied, by the target it answers to; empty where another program holds the clipboard.
    private var held: Map<Atom, ByteArray> = emptyMap()

    private fun hold(contents: Map<Atom, ByteArray>) {
        held = contents
        XSetSelectionOwner(display, clipboard, if (contents.isEmpty()) 0UL else owner, CurrentTime.toULong())
        XFlush(display)
    }

    override fun setText(text: String?) {
        hold(textTargets(text))
    }

    private fun textTargets(text: String?): Map<Atom, ByteArray> {
        val bytes = text?.encodeToByteArray() ?: return emptyMap()
        return mapOf(utf8 to bytes, XA_STRING to bytes)
    }

    override fun setFiles(paths: List<String>) = setFiles(paths, null)

    override fun setFiles(paths: List<String>, text: String?) {
        val uris = paths.map { FileUris.encode(it) }
        hold(
            if (uris.isEmpty()) emptyMap()
            else mapOf(
                uriList to uris.joinToString("") { "$it\r\n" }.encodeToByteArray(),
                gnomeFiles to ("copy\n" + uris.joinToString("\n")).encodeToByteArray(),
            ) + textTargets(text),
        )
    }

    override fun text(): String? = fetch(utf8)?.decodeToString()

    override fun files(): List<String> {
        val bytes = fetch(uriList) ?: fetch(gnomeFiles) ?: return emptyList()
        return FileUris.paths(bytes.decodeToString().removePrefix("copy\n").removePrefix("cut\n"))
    }

    // What the clipboard holds as [target]: ours kept here, another program's asked of it.
    private fun fetch(target: Atom): ByteArray? {
        val holder = XGetSelectionOwner(display, clipboard)
        if (holder == owner) return held[target]
        if (holder == 0UL) return null
        XConvertSelection(display, clipboard, target, received, owner, CurrentTime.toULong())
        XFlush(display)
        return memScoped {
            val event = alloc<XEvent>()
            val until = TimeSource.Monotonic.markNow() + 1.seconds
            while (XCheckTypedWindowEvent(display, owner, SelectionNotify, event.ptr) == 0) {
                if (until.hasPassedNow()) return null
                val fd = alloc<pollfd>()
                fd.fd = XConnectionNumber(display)
                fd.events = POLLIN.toShort()
                poll(fd.ptr, 1u, 50)
            }
            if (event.xselection.property == 0UL) return null
            val type = alloc<AtomVar>()
            val format = alloc<IntVar>()
            val count = alloc<ULongVar>()
            val after = alloc<ULongVar>()
            val data = alloc<CPointerVar<UByteVar>>()
            XGetWindowProperty(
                display, owner, received, 0, Int.MAX_VALUE.toLong() / 4, 1, AnyPropertyType.toULong(),
                type.ptr, format.ptr, count.ptr, after.ptr, data.ptr,
            )
            data.value?.let { pointer -> pointer.readBytes(count.value.toInt()).also { XFree(pointer) } }
        }
    }

    /** Answers another program's request for what this one holds, and lets go when another takes the clipboard. */
    fun handle(event: XEvent) {
        when (event.type) {
            SelectionClear -> held = emptyMap()
            SelectionRequest -> memScoped {
                val request = event.xselectionrequest
                val reply = alloc<XEvent>()
                reply.xselection.type = SelectionNotify
                reply.xselection.requestor = request.requestor
                reply.xselection.selection = request.selection
                reply.xselection.target = request.target
                reply.xselection.time = request.time
                reply.xselection.property = request.property
                val contents = held
                val answer = contents[request.target]
                when {
                    contents.isEmpty() -> reply.xselection.property = 0UL
                    request.target == targets -> {
                        val offered = allocArray<AtomVar>(contents.size + 1)
                        offered[0] = targets
                        contents.keys.forEachIndexed { i, atom -> offered[i + 1] = atom }
                        XChangeProperty(display, request.requestor, request.property, XA_ATOM, 32, PropModeReplace, offered.reinterpret(), contents.size + 1)
                    }
                    answer != null -> answer.usePinned { pinned ->
                        XChangeProperty(
                            display, request.requestor, request.property, request.target, 8, PropModeReplace,
                            if (answer.isEmpty()) null else pinned.addressOf(0).reinterpret(), answer.size,
                        )
                    }
                    else -> reply.xselection.property = 0UL
                }
                XSendEvent(display, request.requestor, 0, 0, reply.ptr)
                XFlush(display)
            }
        }
    }
}

@file:OptIn(ExperimentalForeignApi::class)

package androidx.compose.ui.platform

import kotlinx.cinterop.*
import platform.windows.*

/**
 * The Windows clipboard as text (CF_UNICODETEXT), as a file list (CF_HDROP, which Explorer copies and pastes) and as a
 * picture to read ("PNG", CF_DIBV5), opened for [owner], a window of the program's: what the program copies it puts there
 * whole, and what another program put there it reads at once.
 */
internal class Win32Clipboard(private val owner: HWND) : DesktopNativeClipboard {
    override fun setText(text: String?) {
        if (OpenClipboard(owner) == 0) return
        try {
            EmptyClipboard()
            if (text == null) return
            putText(text)
        } finally {
            CloseClipboard()
        }
    }

    /** Puts [text] on the clipboard, open and emptied, beside what it was given since. */
    private fun putText(text: String) {
        val units = text.length + 1
        val memory = GlobalAlloc(GMEM_MOVEABLE.toUInt(), (units * 2).convert()) ?: return
        val target = GlobalLock(memory)?.reinterpret<UShortVar>()
        if (target == null) {
            GlobalFree(memory)
            return
        }
        for (i in text.indices) target[i] = text[i].code.toUShort()
        target[text.length] = 0u
        GlobalUnlock(memory)
        // The clipboard owns the memory once it takes it; where it does not, it is ours to free.
        if (SetClipboardData(CF_UNICODETEXT.toUInt(), memory) == null) GlobalFree(memory)
    }

    override fun text(): String? {
        if (IsClipboardFormatAvailable(CF_UNICODETEXT.toUInt()) == 0 || OpenClipboard(owner) == 0) return null
        try {
            val memory = GetClipboardData(CF_UNICODETEXT.toUInt()) ?: return null
            val source = GlobalLock(memory)?.reinterpret<UShortVar>() ?: return null
            try {
                return source.reinterpret<WCHARVar>().toKString()
            } finally {
                GlobalUnlock(memory)
            }
        } finally {
            CloseClipboard()
        }
    }

    override fun setFiles(paths: List<String>) = setFiles(paths, null)

    override fun setFiles(paths: List<String>, text: String?) {
        if (OpenClipboard(owner) == 0) return
        try {
            EmptyClipboard()
            if (paths.isEmpty()) return
            // A DROPFILES header (20 bytes: where the names start, a point, two flags, the second says UTF-16), then each
            // path ending in a NUL and one more NUL ends the list.
            val names = paths.map { it.replace('/', '\\') }
            val units = names.sumOf { it.length + 1 } + 1
            val memory = GlobalAlloc((GMEM_MOVEABLE or GMEM_ZEROINIT).toUInt(), (DROPFILES_SIZE + units * 2).convert()) ?: return
            val target = GlobalLock(memory)?.reinterpret<ByteVar>()
            if (target == null) {
                GlobalFree(memory)
                return
            }
            target.reinterpret<UIntVar>()[0] = DROPFILES_SIZE.toUInt()
            target.reinterpret<UIntVar>()[4] = 1u
            val list = (target + DROPFILES_SIZE)!!.reinterpret<UShortVar>()
            var at = 0
            for (name in names) {
                for (c in name) list[at++] = c.code.toUShort()
                list[at++] = 0u
            }
            list[at] = 0u
            GlobalUnlock(memory)
            if (SetClipboardData(CF_HDROP.toUInt(), memory) == null) GlobalFree(memory)
            text?.let(::putText)
        } finally {
            CloseClipboard()
        }
    }

    override fun files(): List<String> {
        if (IsClipboardFormatAvailable(CF_HDROP.toUInt()) == 0 || OpenClipboard(owner) == 0) return emptyList()
        try {
            val memory = GetClipboardData(CF_HDROP.toUInt()) ?: return emptyList()
            val source = GlobalLock(memory)?.reinterpret<ByteVar>() ?: return emptyList()
            try {
                val start = source.reinterpret<UIntVar>()[0].toInt()
                val wide = source.reinterpret<UIntVar>()[4] != 0u
                val paths = ArrayList<String>()
                if (wide) {
                    val names = (source + start)!!.reinterpret<UShortVar>()
                    var at = 0
                    while (names[at] != 0.toUShort()) {
                        val name = StringBuilder()
                        while (names[at] != 0.toUShort()) name.append(names[at++].toInt().toChar())
                        at++
                        paths += name.toString()
                    }
                } else {
                    var at = start
                    while (source[at] != 0.toByte()) {
                        val name = StringBuilder()
                        while (source[at] != 0.toByte()) name.append((source[at++].toInt() and 0xff).toChar())
                        at++
                        paths += name.toString()
                    }
                }
                return paths.map { it.replace('\\', '/') }
            } finally {
                GlobalUnlock(memory)
            }
        } finally {
            CloseClipboard()
        }
    }

    // Browsers, Office and the Snipping Tool give a PNG beside the bitmap, which keeps the transparency many bitmaps lose.
    override fun picture(): ByteArray? {
        if (IsClipboardFormatAvailable(png) == 0 && IsClipboardFormatAvailable(CF_DIBV5.toUInt()) == 0) return null
        if (OpenClipboard(owner) == 0) return null
        val bitmap = try {
            data(png)?.let(ClipboardPictures::png)?.let { return it }
            data(CF_DIBV5.toUInt())
        } finally {
            CloseClipboard()
        }
        // Made into a PNG once the clipboard is free for other programs again.
        return bitmap?.let(ClipboardPictures::pngOfDib)
    }

    /** What the clipboard, open, holds as [format], as it lies in memory: its size may be rounded up. */
    private fun data(format: UInt): ByteArray? {
        val memory = GetClipboardData(format) ?: return null
        val source = GlobalLock(memory)?.reinterpret<ByteVar>() ?: return null
        try {
            val size = GlobalSize(memory)
            return if (size == 0uL || size > Int.MAX_VALUE.toULong()) null else source.readBytes(size.toInt())
        } finally {
            GlobalUnlock(memory)
        }
    }

    private val png = RegisterClipboardFormatW("PNG")

    private companion object {
        // The size of Win32's DROPFILES: a DWORD, a POINT of two LONGs, two BOOLs.
        const val DROPFILES_SIZE = 20
    }
}

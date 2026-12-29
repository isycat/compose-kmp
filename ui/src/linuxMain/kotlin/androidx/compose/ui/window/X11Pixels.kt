@file:OptIn(ExperimentalForeignApi::class)

package androidx.compose.ui.window

import androidx.compose.ui.platform.x11.*
import androidx.compose.ui.unit.IntRect
import kotlinx.cinterop.*

/** A window's picture in memory shared with the X11 server (MIT-SHM), or sent to it where they share none (a display over the network). */
internal class X11Pixels(
    private val display: CPointer<Display>,
    private val window: ULong,
    visual: CPointer<Visual>?,
    depth: Int,
    override val width: Int,
    override val height: Int,
) : WindowPixels {
    private val pixels = nativeHeap.alloc<window_pixels>()
    private val gc = XCreateGC(display, window, 0u, null)

    init {
        val opened = window_pixels_open(display, pixels.ptr, if (shares) 1 else 0, visual, depth.toUInt(), width.toUInt(), height.toUInt())
        check(opened != 0) { "No memory for the window's picture, $width by $height" }
        check(window_pixels_fit(pixels.ptr) != 0) { "The X11 display's colours are not 8 bits each" }
    }

    override val address = checkNotNull(pixels.image?.pointed?.data).rawValue
    override val rowBytes = pixels.image!!.pointed.bytes_per_line

    override fun show(areas: List<IntRect>) {
        for (area in areas) window_pixels_show(display, pixels.ptr, window, gc, area.left, area.top, area.width.toUInt(), area.height.toUInt())
        window_pixels_shown(display, pixels.ptr)
    }

    override fun close() {
        window_pixels_close(display, pixels.ptr)
        XFreeGC(display, gc)
        nativeHeap.free(pixels)
    }

    private companion object {
        /** Whether the server knows of shared memory. */
        val shares by lazy { X11.has("libXext.so.6") && XShmQueryExtension(X11.display) != 0 }
    }
}

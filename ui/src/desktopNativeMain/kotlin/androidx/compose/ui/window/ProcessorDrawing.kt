package androidx.compose.ui.window

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.DrawnPicture
import androidx.compose.ui.graphics.drawnPicture
import androidx.compose.ui.unit.IntRect
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.fetchAndIncrement
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.impl.NativePointer

// Windows drawn by the processor, where there is no graphics card to draw them: Skia draws right into the memory the
// system shows the window from, several threads at once.

/** Memory a window's picture is in, which the system shows it from: BGRA pixels, the top row first. */
internal interface WindowPixels {
    val address: NativePointer
    val rowBytes: Int
    val width: Int
    val height: Int

    /** Shows [areas] of the picture on the window. The memory may be written again once this returns. */
    fun show(areas: List<IntRect>)

    fun close()
}

/**
 * Draws a window's pictures into [pixels] by the processor, each time only what changed since the last. On the main thread,
 * which others help ([Hands]).
 */
@OptIn(InternalComposeUiApi::class)
internal class ProcessorDrawing(val pixels: WindowPixels) {
    // Each hand has a canvas of its own on the whole picture, and draws only its strip of it. Skia's shadows depend on
    // where on the canvas they fall, so a canvas on the strip alone, moved to it, would draw them otherwise.
    private val surfaces = List(Hands.count) {
        val info = ImageInfo(pixels.width, pixels.height, ColorType.BGRA_8888, ColorAlphaType.PREMUL, ColorSpace.sRGB)
        Surface.makeRasterDirect(info, pixels.address, pixels.rowBytes)
    }

    /** What [pixels] shows; null before there is anything. */
    private var picture: DrawnPicture? = null

    /**
     * Has [draw] draw the window's picture, and brings [pixels] to it: what of it may look otherwise than the picture before,
     * and nothing else, is drawn. Those areas.
     */
    fun draw(draw: (ComposeCanvas) -> Unit): List<IntRect> {
        val recorder = PictureRecorder()
        try {
            val canvas = recorder.beginRecording(Rect(0f, 0f, pixels.width.toFloat(), pixels.height.toFloat()))
            val now = drawnPicture(canvas, draw)
            val drawing = recorder.finishRecordingAsPicture()
            try {
                val areas = picture?.let { now.changedSince(it, pixels.width, pixels.height) } ?: listOf(IntRect(0, 0, pixels.width, pixels.height))
                // Until it is all drawn, the pixels are no picture's.
                picture = null
                play(drawing, areas)
                picture = now
                return areas
            } finally {
                drawing.close()
            }
        } finally {
            recorder.close()
        }
    }

    /** Draws [picture]'s [areas], which do not overlap, shared out among the hands where they are worth it. */
    private fun play(picture: Picture, areas: List<IntRect>) {
        val size = areas.sumOf { it.width.toLong() * it.height }
        if (surfaces.size == 1 || size < WORTH_SHARING) {
            for (area in areas) surfaces[0].canvas.play(picture, area)
            return
        }
        // More strips than hands, as some take far longer than others.
        val strip = (areas.sumOf { it.height } / (surfaces.size * 4)).coerceAtLeast(LEAST_ROWS)
        val strips = areas.flatMap { area ->
            (area.top until area.bottom step strip).map { IntRect(area.left, it, area.right, minOf(it + strip, area.bottom)) }
        }
        Hands.each(strips.size) { hand, i -> surfaces[hand].canvas.play(picture, strips[i]) }
    }

    private fun Canvas.play(picture: Picture, area: IntRect) {
        val before = save()
        try {
            clipRect(Rect(area.left.toFloat(), area.top.toFloat(), area.right.toFloat(), area.bottom.toFloat()))
            clear(0)
            drawPicture(picture)
        } finally {
            restoreToCount(before)
        }
    }

    /** The picture as it is now, a copy. */
    fun read(): Bitmap? = surfaces[0].read(pixels.width, pixels.height)

    fun close() {
        for (surface in surfaces) surface.close()
        pixels.close()
    }

    private companion object {
        /** Pixels from which on the threads' help outweighs handing it to them. */
        const val WORTH_SHARING = 128L * 128

        const val LEAST_ROWS = 16
    }
}

/** What is drawn on it, [width] by [height], as BGRA pixels in memory of their own; null where it cannot be read. */
internal fun Surface.read(width: Int, height: Int): Bitmap? {
    val bitmap = Bitmap()
    if (bitmap.allocPixels(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.PREMUL, ColorSpace.sRGB)) && readPixels(bitmap, 0, 0)) return bitmap.setImmutable()
    bitmap.close()
    return null
}

/** The main thread and those that help it draw, one a processor, of no more than [MOST]. */
@OptIn(ObsoleteWorkersApi::class, ExperimentalAtomicApi::class, kotlin.experimental.ExperimentalNativeApi::class)
internal object Hands {
    private const val MOST = 8
    val count = Platform.getAvailableProcessors().coerceIn(1, MOST)
    private val helpers by lazy { List(count - 1) { Worker.start(name = "Window drawing ${it + 1}") } }

    /** Runs [work] with each number below [times], shared out among the hands, each hand telling its own number, and waits for all of it. */
    fun each(times: Int, work: (hand: Int, i: Int) -> Unit) {
        val next = AtomicInt(0)
        fun run(hand: Int) {
            while (true) work(hand, next.fetchAndIncrement().also { if (it >= times) return })
        }
        val helped = helpers.take(times - 1).mapIndexed { i, helper -> helper.execute(TransferMode.SAFE, { { run(i + 1) } }) { runCatching(it) } }
        val own = runCatching { run(0) }
        // All of them have ended before any failure is told: what they draw is let go of then.
        for (result in helped.map { it.result } + own) result.getOrThrow()
    }
}

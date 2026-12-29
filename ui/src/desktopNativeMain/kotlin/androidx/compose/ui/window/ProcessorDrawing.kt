package androidx.compose.ui.window

import androidx.compose.ui.unit.IntRect
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.fetchAndIncrement
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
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

    /** Shows [area] of the picture on the window. The memory may be written again once this returns. */
    fun show(area: IntRect)

    fun close()
}

/** Draws into [pixels] by the processor. On the main thread, which others help ([Hands]). */
internal class ProcessorDrawing(val pixels: WindowPixels) {
    // Each hand has a canvas of its own on the whole picture, and draws only its strip of it. Skia's shadows depend on
    // where on the canvas they fall, so a canvas on the strip alone, moved to it, would draw them otherwise.
    private val surfaces = List(Hands.count) {
        val info = ImageInfo(pixels.width, pixels.height, ColorType.BGRA_8888, ColorAlphaType.PREMUL, ColorSpace.sRGB)
        Surface.makeRasterDirect(info, pixels.address, pixels.rowBytes)
    }

    /** Has [draw] draw the picture's [area], and nothing outside it. */
    fun draw(area: IntRect, draw: (Canvas) -> Unit) {
        if (surfaces.size == 1 || area.width.toLong() * area.height < WORTH_SHARING) return surfaces[0].canvas.within(area, draw)
        val recorder = PictureRecorder()
        try {
            draw(recorder.beginRecording(Rect(0f, 0f, pixels.width.toFloat(), pixels.height.toFloat())))
            val picture = recorder.finishRecordingAsPicture()
            try {
                // More strips than hands, as some take far longer than others.
                val strip = (area.height / (surfaces.size * 4)).coerceAtLeast(LEAST_ROWS)
                Hands.each((area.height + strip - 1) / strip) { hand, i ->
                    val top = area.top + i * strip
                    surfaces[hand].canvas.within(IntRect(area.left, top, area.right, minOf(top + strip, area.bottom))) { it.drawPicture(picture) }
                }
            } finally {
                picture.close()
            }
        } finally {
            recorder.close()
        }
    }

    private fun Canvas.within(area: IntRect, draw: (Canvas) -> Unit) {
        val before = save()
        try {
            clipRect(Rect(area.left.toFloat(), area.top.toFloat(), area.right.toFloat(), area.bottom.toFloat()))
            draw(this)
        } finally {
            restoreToCount(before)
        }
    }

    fun close() {
        for (surface in surfaces) surface.close()
        pixels.close()
    }

    private companion object {
        /** Pixels from which on the threads' help outweighs recording the picture and handing it to them. */
        const val WORTH_SHARING = 128L * 128

        const val LEAST_ROWS = 16
    }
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

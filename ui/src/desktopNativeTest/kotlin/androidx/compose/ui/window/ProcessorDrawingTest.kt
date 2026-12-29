package androidx.compose.ui.window

import androidx.compose.ui.unit.IntRect
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.free
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.readBytes
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.Point3
import org.jetbrains.skia.Rect
import org.jetbrains.skia.ShadowUtils

/** A window's pixels with no window. */
internal class TestPixels(override val width: Int, override val height: Int) : WindowPixels {
    private val memory = nativeHeap.allocArray<ByteVar>(width * height * 4)
    override val address = memory.rawValue
    override val rowBytes = width * 4
    val shown = ArrayList<IntRect>()
    override fun show(area: IntRect) { shown += area }
    override fun close() = nativeHeap.free(memory)
    fun read(): ByteArray = memory.readBytes(width * height * 4)
}

/** Pictures the processor draws, by several threads. */
@OptIn(ExperimentalAtomicApi::class)
class ProcessorDrawingTest {
    @Test
    fun stripsDrawnApartMakeTheSamePicture() {
        val width = 700
        val height = 500
        fun drawn(draw: ProcessorDrawing.() -> Unit): ByteArray {
            val pixels = TestPixels(width, height)
            val drawing = ProcessorDrawing(pixels)
            try {
                drawing.draw()
                return pixels.read()
            } finally {
                drawing.close()
            }
        }
        val whole = IntRect(0, 0, width, height)
        val shared = drawn { draw(whole, ::scene) }
        val alone = drawn { for (y in 0 until height step 20) draw(IntRect(0, y, width, y + 20), ::scene) }
        assertTrue(shared.any { it != 0.toByte() })
        assertContentEquals(alone, shared)
    }

    @Test
    fun nothingOutsideTheAreaIsDrawn() {
        val pixels = TestPixels(300, 300)
        val drawing = ProcessorDrawing(pixels)
        drawing.draw(IntRect(0, 0, 300, 300)) { it.clear(0) }
        drawing.draw(IntRect(20, 30, 280, 270)) { it.clear(-1) }
        val read = pixels.read()
        for (y in 0 until 300) for (x in 0 until 300) {
            assertEquals(if (x in 20 until 280 && y in 30 until 270) -1 else 0, read[(y * 300 + x) * 4].toInt(), "$x, $y")
        }
        drawing.close()
    }

    @Test
    fun handsDoAllOfItAndTellOfAFailure() {
        val done = AtomicInt(0)
        Hands.each(100) { _, _ -> done.incrementAndFetch() }
        assertEquals(100, done.load())
        assertFailsWith<IllegalStateException> { Hands.each(50) { _, i -> check(i != 30) } }
        Hands.each(100) { _, _ -> done.incrementAndFetch() }
        assertEquals(200, done.load())
    }

    @Test
    fun knowsWhenTheProcessorPlaysTheGraphicsCard() {
        for (name in listOf("llvmpipe (LLVM 20.1.2, 256 bits)", "softpipe", "GDI Generic", "D3D12 (Microsoft Basic Render Driver)")) assertEquals(OpenGl.EMULATED, OpenGl.of(name))
        for (name in listOf("NVIDIA GeForce RTX 4080/PCIe/SSE2", "Mesa Intel(R) UHD Graphics 620", "AMD Radeon Graphics (radeonsi)", null)) assertEquals(OpenGl.CARD, OpenGl.of(name))
    }

    private fun scene(canvas: Canvas) {
        canvas.clear(0xff202020.toInt())
        val paint = Paint()
        for (i in 0 until 40) {
            paint.color = 0x80000000.toInt() or i * 0x061309
            canvas.drawCircle(i * 17f, i * 12.3f, 30f + i, paint)
        }
        val card: Path = PathBuilder().addRect(Rect(200.5f, 150f, 500f, 400f)).detach()
        ShadowUtils.drawShadow(canvas, card, Point3(0f, 0f, 24f), Point3(350f, 0f, 600f), 800f, 0x40000000, 0x60000000, transparentOccluder = false, geometricOnly = false)
    }
}

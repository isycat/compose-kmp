@file:OptIn(InternalComposeUiApi::class)

package androidx.compose.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which of a window's frames draw it. */
class SceneFramesTest {
    private val red = 0xffff0000.toInt()
    private val blue = 0xff0000ff.toInt()

    @Test
    fun aFrameOnlyWaitedForDrawsNothing() {
        var ran = 0
        window({ LaunchedEffect(Unit) { while (true) withFrameNanos { ran++ } } }) {
            settle()
            val before = ran
            repeat(5) {
                assertTrue(wanted, "what waits for a frame gets one")
                assertFalse(frame())
            }
            assertEquals(before + 5, ran)
        }
    }

    @Test
    fun whatChangesInAFrameIsDrawnInIt() {
        var color by mutableStateOf(Color.Red)
        var ran = 0
        window({
            LaunchedEffect(Unit) { while (true) withFrameNanos { if (++ran == 10) color = Color.Blue } }
            Layout(Modifier.drawBehind { drawRect(color) }) { _, _ -> layout(10, 10) {} }
        }) {
            settle()
            while (ran < 9) assertFalse(frame())
            assertEquals(red, corner)
            assertTrue(frame())
            assertEquals(blue, corner)
            assertFalse(frame())
        }
    }

    @Test
    fun aChangeBetweenFramesAsksForOneThatDraws() {
        var width by mutableStateOf(0)
        window({ Layout(Modifier.drawBehind { drawRect(Color.Red) }) { _, _ -> layout(width, 10) {} } }) {
            settle()
            assertFalse(wanted, "at rest")
            assertEquals(0, corner)
            width = 10
            assertTrue(frame())
            assertEquals(red, corner)
        }
    }

    @Test
    fun aLostPictureIsDrawnAgain() = window({}) {
        settle()
        assertFalse(wanted, "at rest")
        frames.lost()
        assertTrue(wanted)
        assertTrue(frame())
        assertFalse(frame())
    }

    @Test
    fun whatLayoutWritesShowsInItsFrameAsAnAnimationStarts() {
        var side by mutableStateOf(10)
        var placed by mutableStateOf(0)
        val drawn = ArrayList<Pair<Int, Int>>()
        window({
            // Set going by the change itself, as a button's fading by the press that opens its menu.
            LaunchedEffect(side) { repeat(3) { withFrameNanos { } } }
            val composed = placed
            Layout(Modifier.onSizeChanged { placed = it.width }.drawBehind { drawn += size.width.toInt() to composed }) { _, _ -> layout(side, 10) {} }
        }) {
            settle()
            side = 20
            assertTrue(frame())
            assertEquals(20 to 20, drawn.last(), "drawn with the size of the frame before (laid out, composed)")
        }
    }

    @Test
    fun anAnimationThatLaysOutTakesOneTurnAFrame() {
        var ran = 0
        var at by mutableStateOf(0)
        // Written by layout every frame, read as it draws only.
        var stands by mutableStateOf(0f)
        window({
            LaunchedEffect(Unit) { while (true) withFrameNanos { at++; ran++ } }
            Layout(Modifier.layout { it, constraints -> it.measure(constraints).run { layout(width, height) { place(at, 0) } } }.onGloballyPositioned { stands = it.positionInRoot().x }.drawBehind { drawRect(Color.Red, Offset(stands, 0f)) }) { _, _ -> layout(10, 10) {} }
        }) {
            settle()
            val before = ran
            repeat(5) { assertTrue(frame()) }
            assertEquals(before + 5, ran)
        }
    }

    private class Shown(private val scene: androidx.compose.ui.scene.ComposeScene, private val recomposer: FrameRecomposer, val frames: SceneFrames, private val bitmap: Bitmap) {
        var wanted = true
        private var time = 0L

        val corner: Int get() = bitmap.getColor(5, 5)

        fun frame(): Boolean {
            wanted = false
            time += 16_000_000
            return frames.run(scene, recomposer, time) {
                val canvas = Canvas(bitmap)
                canvas.clear(0)
                scene.draw(canvas.asComposeCanvas())
            }
        }

        fun settle() {
            assertTrue(frame(), "the first frame draws")
            repeat(3) { frame() }
        }
    }

    private fun window(content: @Composable () -> Unit, test: Shown.() -> Unit) {
        registerSkikoComposeImplementation()
        var shown: Shown? = null
        val recomposer = FrameRecomposer(Dispatchers.Unconfined) { shown?.wanted = true }
        val frames = SceneFrames { shown?.wanted = true }
        val scene = CanvasLayersComposeScene(
            frameRecomposer = recomposer,
            platformContext = PlatformContext.Empty(),
            invalidateLayout = frames::invalidated,
            invalidateDraw = frames::invalidated,
        )
        val bitmap = Bitmap()
        try {
            scene.size = IntSize(100, 100)
            scene.setContent(content = content)
            bitmap.allocN32Pixels(100, 100)
            Shown(scene, recomposer, frames, bitmap).also { shown = it }.test()
        } finally {
            scene.close()
            recomposer.close()
            bitmap.close()
        }
    }
}

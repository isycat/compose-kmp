@file:OptIn(InternalComposeUiApi::class, ExperimentalNativeApi::class, NativeRuntimeApi::class)

package androidx.compose.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What a closed view showed leaves the memory, while the rest of its window stays. */
class ClosedViewTest {
    private class Document {
        var drawn = 0
    }

    /** Beside the state that says whether it shows: a state's own history may hold on to what it was. */
    private class Desk {
        var document: Document? = null
    }

    @Test
    fun aClosedViewIsLetGoOfWhereNothingElseChanges() = closes(lights = false)

    @Test
    fun aButtonThatStaysLetsGoOfAClosedView() = closes(lights = true)

    private fun closes(lights: Boolean) {
        val desk = Desk()
        var lit by mutableStateOf(false)
        var open by mutableStateOf(false)
        window({
            // One modifier more: its list before that goes to the next layout that comes, the view's.
            Box(if (lit) Modifier.drawBehind { }.onSizeChanged { } else Modifier.drawBehind { })
            if (open) View(desk.document!!)
        }) { frame ->
            lit = lights
            frame()
            val document = open(desk)
            open = true
            frame()
            assertThere(document)
            open = false
            desk.document = null
            frame()
            assertGone(document)
        }
    }

    @Test
    fun aLayoutThatStaysLetsGoOfTheModifiersItLost() {
        val desk = Desk()
        var step by mutableStateOf(0)
        window({
            val document = desk.document
            Box(if (step == 1) Modifier.onSizeChanged { document!!.drawn++ } else if (step == 0) Modifier.drawBehind { } else Modifier)
        }) { frame ->
            val document = open(desk)
            step = 1
            frame()
            assertThere(document)
            desk.document = null
            step = 2
            frame()
            assertGone(document)
        }
    }

    @Composable
    private fun Box(modifier: Modifier) = Layout(modifier) { _, _ -> layout(10, 10) {} }

    @Composable
    private fun View(document: Document) = Box(Modifier.drawBehind { document.drawn++ })

    /** A new document on the [desk], in a function of its own so that the test's holds none. */
    private fun open(desk: Desk): WeakReference<Document> = WeakReference(Document().also { desk.document = it })

    // Each in a function of its own too: one that asked for the document may hold it to its end.
    private fun assertThere(document: WeakReference<Document>) {
        assertNotNull(document.get())
    }

    private fun assertGone(document: WeakReference<Document>) {
        GC.collect()
        assertNull(document.get(), "the closed view's document is still in memory")
    }

    private fun window(content: @Composable () -> Unit, test: (frame: () -> Unit) -> Unit) {
        registerSkikoComposeImplementation()
        val recomposer = FrameRecomposer(Dispatchers.Unconfined) { }
        val frames = SceneFrames { }
        val scene = CanvasLayersComposeScene(
            frameRecomposer = recomposer,
            platformContext = PlatformContext.Empty(),
            invalidateLayout = frames::invalidated,
            invalidateDraw = frames::invalidated,
        )
        val bitmap = Bitmap()
        var time = 0L
        val frame = {
            // More than one, as what is let go of in a frame may be held until the next.
            repeat(3) {
                time += 16_000_000
                frames.run(scene, recomposer, time) {
                    val canvas = Canvas(bitmap)
                    canvas.clear(0)
                    scene.draw(canvas.asComposeCanvas())
                }
            }
        }
        try {
            scene.size = IntSize(100, 100)
            scene.setContent(content = content)
            bitmap.allocN32Pixels(100, 100)
            frame()
            test(frame)
        } finally {
            scene.close()
            recomposer.close()
            bitmap.close()
        }
    }
}

@file:OptIn(InternalComposeUiApi::class, ExperimentalNativeApi::class, NativeRuntimeApi::class)

package androidx.compose.ui.window

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas

/** What a closed view's modifiers held is let go, though another view of the window stays. */
class ClosedViewFreedTest {
    private class Design(val side: Int)

    private var marked by mutableStateOf(false)
    private var open by mutableStateOf(false)
    private var held: WeakReference<Design>? = null

    @Test
    fun aViewThatStaysHoldsNothingOfAClosedOne() {
        registerSkikoComposeImplementation()
        val recomposer = FrameRecomposer(Dispatchers.Unconfined) {}
        val frames = SceneFrames {}
        val scene = CanvasLayersComposeScene(
            frameRecomposer = recomposer,
            platformContext = PlatformContext.Empty(),
            invalidateLayout = frames::invalidated,
            invalidateDraw = frames::invalidated,
        )
        val bitmap = Bitmap()
        var time = 0L
        fun settle() = repeat(4) {
            time += 16_000_000
            frames.run(scene, recomposer, time) { scene.draw(Canvas(bitmap).asComposeCanvas()) }
        }
        try {
            scene.size = IntSize(100, 100)
            bitmap.allocN32Pixels(100, 100)
            scene.setContent {
                // The button that stays: its modifiers become more, and fewer again, as under the pointer.
                Layout(if (marked) Modifier.onSizeChanged {}.drawBehind {} else Modifier.drawBehind {}) { _, _ -> layout(10, 10) {} }
                if (open) {
                    // Made here, as a state would keep the value it had before.
                    val design = remember { Design(20).also { held = WeakReference(it) } }
                    Layout(Modifier.drawBehind { design.side }) { _, _ -> layout(10, 10) {} }
                }
            }
            settle()
            marked = true
            settle()
            open = true
            settle()
            GC.collect()
            assertTrue(isHeld(), "held while it is shown")
            open = false
            settle()
            GC.collect()
            assertFalse(isHeld(), "held after it is closed")
        } finally {
            scene.close()
            recomposer.close()
            bitmap.close()
        }
    }

    /** Apart, as a function that has asked for it holds it itself until it ends. */
    private fun isHeld() = held?.value != null
}

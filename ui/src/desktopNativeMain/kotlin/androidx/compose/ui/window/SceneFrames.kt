@file:OptIn(InternalComposeUiApi::class)

package androidx.compose.ui.window

import androidx.compose.runtime.Recomposer
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.hasInvalidations

/**
 * A window's frames, and which of them draw: each runs what waits for a frame (withFrameNanos, recomposition), and only one
 * in which something is to be laid out or drawn draws the window. [schedule] is asked for each frame wanted.
 */
internal class SceneFrames(private val schedule: () -> Unit) {
    private var running = false

    /** Whether the window's picture is out of date: at first, as there is none. */
    private var stale = true

    /** What tells whether laying out calls for composing again; made with the first frame's recomposer. */
    private var writes: LayoutWrites? = null

    /** The scene wants to lay out or draw (its invalidateLayout and invalidateDraw); within a frame, that frame does. */
    fun invalidated() {
        stale = true
        if (!running) schedule()
    }

    /** The window lost its picture, whatever the scene has to draw. */
    fun lost() {
        stale = true
        schedule()
    }

    /** Runs a frame at [nanoTime], [draw] in it where the picture is out of date; whether it was. */
    fun run(scene: ComposeScene, recomposer: FrameRecomposer, nanoTime: Long, draw: () -> Unit): Boolean {
        check(!running) { "a frame runs within a frame" }
        running = true
        val draws: Boolean
        try {
            recomposer.performFrame(nanoTime)
            draws = stale || scene.hasInvalidations()
            if (draws) {
                // State that layout wrote and a composition reads (a popup shows once its anchor is placed) is composed and
                // laid out again before the window draws, so what it changes shows in this frame and not the next. Once: an
                // animation running costs one turn a frame, unless a composition reads where it laid something out.
                val writes = writes ?: LayoutWrites(recomposer.compositionContext as Recomposer).also { writes = it }
                if (writes.readAfter { scene.measureAndLayout() }) {
                    recomposer.performFrame(nanoTime)
                    scene.measureAndLayout()
                }
                stale = false
                draw()
            }
        } finally {
            running = false
        }
        if (scene.hasInvalidations()) schedule()
        return draws
    }
}

package androidx.compose.ui.graphics

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntRect
import org.jetbrains.skia.Canvas as SkCanvas

// What others see of the notes in nonAndroidMain's Drawn.kt. Code shared by several systems is compiled against JetBrains'
// nonAndroidMain, which has none of them: so this only declares, and desktopNativeTargets, a part of each system's own
// sources, does it.

/** Whether layers note what they draw. Set once a window needs it; a layer drawn before counts as all changed until it is drawn anew. */
@InternalComposeUiApi
expect var notesDrawn: Boolean

/** A window's picture as noted: what it drew outside its layers, and each layer as it was then. */
@InternalComposeUiApi
expect class DrawnPicture {
    /**
     * Where this may differ from [before], in a window [width] by [height]: nothing outside these areas does. They do not
     * overlap.
     */
    fun changedSince(before: DrawnPicture, width: Int, height: Int): List<IntRect>
}

/** Notes what [draw] draws on [canvas]. */
@InternalComposeUiApi
expect fun drawnPicture(canvas: SkCanvas, draw: (Canvas) -> Unit): DrawnPicture

/**
 * Content drawn as one piece that changes a part of itself at a time, and says which: a canvas of its own that a window
 * then draws again there alone. Drawn with [drawChanging]; without a word from it, it counts as not changed.
 */
expect class ChangingContent() {
    /** [area] looks otherwise from now on, in the coordinates it is drawn in. The content is to be drawn again, as any that changes (invalidateDraw). */
    fun changed(area: Rect)

    /** All of it looks otherwise. */
    fun changed()
}

/**
 * Draws [content] with [draw], which draws inside [bounds] only, and the same at each version of [content]: whatever it
 * draws on [Canvas] or Skia's own canvas, the window draws again no more than [content] said has changed.
 * [key] is of all else its look depends on; where that is another, all of it counts as changed.
 */
expect fun Canvas.drawChanging(content: ChangingContent, bounds: Rect, key: Any? = null, draw: (Canvas) -> Unit)

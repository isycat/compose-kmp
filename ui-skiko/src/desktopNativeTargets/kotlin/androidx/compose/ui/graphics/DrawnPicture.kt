@file:OptIn(InternalComposeUiApi::class)

package androidx.compose.ui.graphics

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.LayerState
import androidx.compose.ui.unit.IntRect
import org.jetbrains.skia.Canvas as SkCanvas

@InternalComposeUiApi
actual var notesDrawn: Boolean
    get() = layersNote
    set(value) { layersNote = value }

@InternalComposeUiApi
actual class DrawnPicture internal constructor(internal val drawn: Drawn, internal val layers: Array<LayerState?>) {
    actual fun changedSince(before: DrawnPicture, width: Int, height: Int): List<IntRect> {
        val window = Changes(width, height)
        window.compare(before.drawn, before.layers, drawn, layers, Place.NONE, Area.EVERYWHERE) { Area.EVERYWHERE }
        return window.areas
    }
}

@InternalComposeUiApi
actual fun drawnPicture(canvas: SkCanvas, draw: (Canvas) -> Unit): DrawnPicture {
    val notes = DrawnNotes()
    DrawnNotes.current = notes
    try {
        draw(SkiaBackedCanvas().apply { internalSkiaCanvas = canvas; this.notes = notes })
    } finally {
        DrawnNotes.current = null
    }
    val drawn = notes.done()
    return DrawnPicture(drawn, LayerState.of(drawn))
}

actual class ChangingContent {
    internal val telling = Telling()

    actual fun changed(area: Rect) = telling.changed(Area.of(area.left, area.top, area.right, area.bottom))

    actual fun changed() = telling.changed(Area.EVERYWHERE)
}

actual fun Canvas.drawChanging(content: ChangingContent, bounds: Rect, key: Any?, draw: (Canvas) -> Unit) {
    val canvas = this as? SkiaBackedCanvas ?: return draw(this)
    val notes = canvas.notes
    notes?.changing(content.telling, Area.of(bounds.left, bounds.top, bounds.right, bounds.bottom), content.telling.look(key))
    canvas.notes = null
    val current = DrawnNotes.current
    DrawnNotes.current = null
    save()
    try {
        // What it draws beyond its bounds would stay behind.
        canvas.internalSkiaCanvas.clipRect(org.jetbrains.skia.Rect(bounds.left, bounds.top, bounds.right, bounds.bottom))
        draw(this)
    } finally {
        restore()
        canvas.notes = notes
        DrawnNotes.current = current
    }
}

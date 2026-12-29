package androidx.compose.ui.graphics.layer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Area
import androidx.compose.ui.graphics.Changes
import androidx.compose.ui.graphics.Drawn
import androidx.compose.ui.graphics.DrawnNotes
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Place
import androidx.compose.ui.graphics.covers
import androidx.compose.ui.unit.IntOffset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import org.jetbrains.skia.Paint as SkPaint
import org.jetbrains.skia.Rect as SkRect

/** The light a window's layers cast their shadows in. */
internal class Light {
    var version = 0
        private set
    private var z = 1f
    private var radius = 0f
    private var far = 0f

    fun set(centerX: Float, centerY: Float, centerZ: Float, radius: Float) {
        version++
        z = centerZ
        this.radius = radius
        // The light stands above the middle of the window's top edge. How high tells the window's shorter side (setLightingInfo),
        // and nothing in the window is farther from it than this.
        val dp = radius / 800
        val shorter = if (dp > 0) (3 * centerZ / (500 * dp) - 2) * 450 * dp else 0f
        far = 2 * max(2 * centerX, shorter) + kotlin.math.abs(centerY)
    }

    /** How far the shadow of something [elevation] high reaches beyond it: Skia's shadow of a round light, and its ambient one. */
    fun reach(elevation: Float): Float {
        val ratio = if (elevation >= z) 0.95f else min(0.95f, elevation / (z - elevation))
        return ratio * (far + radius) + 2 * elevation + 2
    }
}

/** How a layer shows what is drawn in it: all that its layer sets but the drawing itself. A new one for every change. */
internal class Look(
    /** From the layer's own coordinates to those it is drawn in; null under a turn in depth. */
    val place: Place?,
    /** What its content is clipped to. */
    val clip: Area,
    /** What its shadow covers. */
    val shadow: Area,
    /** What the layer is blended in with, where that carries what is drawn to other places (a blur); else null. */
    val filter: SkPaint?,
    /** Whether it changes what is under it also where nothing is drawn. */
    val everywhere: Boolean,
    val light: Int,
)

/** A layer as it was when a picture was drawn: [layers] are those its pieces drew, one a piece. */
internal class LayerState(val look: Look, val drawn: Drawn, val layers: Array<LayerState?>) {
    /** What it covers, in the coordinates it is drawn in. */
    val covers: Area by lazy(LazyThreadSafetyMode.NONE) {
        if (look.place == null || look.everywhere) return@lazy Area.EVERYWHERE
        var content = if (drawn.known) Area.EMPTY else Area.EVERYWHERE
        if (drawn.known) for (i in drawn.pieces.indices) content = content.or(drawn.pieces[i].covers(layers[i]))
        content = content.and(look.clip)
        if (look.filter != null && !content.isEmpty && !content.isEverywhere) content = DrawnNotes.measure {
            it.saveLayer(null, look.filter)
            it.drawRect(SkRect(content.left, content.top, content.right, content.bottom), PLAIN)
            it.restore()
        }
        look.place.map(content.or(look.shadow))
    }

    /** Adds to [changes] where this differs from [before], both drawn at [place] within [clip]. */
    fun compare(before: LayerState, changes: Changes, place: Place?, clip: Area) {
        if (before.look !== look || look.filter != null || look.place == null) {
            changes.add(before.covers, place, clip)
            changes.add(covers, place, clip)
            return
        }
        val inside = place?.times(look.place)
        val shown = if (inside == null) clip else clip.and(inside.map(look.clip))
        changes.compare(before.drawn, before.layers, drawn, layers, inside, shown) { look.clip }
    }

    companion object {
        private val PLAIN = SkPaint()

        /** The layers [drawn] drew, as they are now; those of [before] itself where all are as they were then. */
        fun of(drawn: Drawn, before: Array<LayerState?>? = null): Array<LayerState?> {
            var made: Array<LayerState?>? = if (before == null) arrayOfNulls(drawn.pieces.size) else null
            for (i in drawn.pieces.indices) {
                val layer = drawn.pieces[i].of as? SkikoGraphicsLayer ?: continue
                val now = layer.state()
                if (made == null) {
                    if (before!![i] === now) continue
                    made = before.copyOf()
                }
                made[i] = now
            }
            return made ?: before!!
        }

        fun place(at: IntOffset, outsetLeft: Int, outsetTop: Int, pivot: Offset, scaleX: Float, scaleY: Float, rotation: Float, translationX: Float, translationY: Float): Place {
            // As the layer's node makes its matrix (RenderNode::updateMatrix).
            val x = (if (pivot.isSpecified) pivot.x else 0f)
            val y = (if (pivot.isSpecified) pivot.y else 0f)
            val turn = rotation * PI / 180
            val cos = cos(turn).toFloat()
            val sin = sin(turn).toFloat()
            val moved = Place(1f, 0f, 0f, 1f, at.x - outsetLeft + translationX + x, at.y - outsetTop + translationY + y)
            return moved * Place(cos * scaleX, sin * scaleX, -sin * scaleY, cos * scaleY, 0f, 0f) * Place(1f, 0f, 0f, 1f, -x, -y)
        }

        fun area(outline: Outline?, dx: Float, dy: Float): Area = outline?.bounds?.let { Area.of(it.left + dx, it.top + dy, it.right + dx, it.bottom + dy) } ?: Area.EMPTY
    }
}

@file:OptIn(InternalComposeUiApi::class, InternalSkikoApi::class)

package androidx.compose.ui.graphics

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.LayerState
import androidx.compose.ui.graphics.layer.SkikoGraphicsLayer
import androidx.compose.ui.unit.IntRect
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import org.jetbrains.skia.BlendMode as SkBlendMode
import org.jetbrains.skia.Canvas as SkCanvas
import org.jetbrains.skia.Paint as SkPaint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.RTreeFactory
import org.jetbrains.skia.impl.Native
import org.jetbrains.skia.paragraph.Paragraph as SkParagraph
import org.jetbrains.skiko.InternalSkikoApi

// What a window's picture consists of, noted as Compose draws it, so that of two pictures it is known where they may
// differ and only that is drawn again.
//
// Each layer notes what is drawn in it, in order (Drawn): of each piece a key of all that makes its look (what it is, its
// numbers, its paint, where and in which clip it stands) and the area it covers. Pieces of equal keys look the same.
// Where one picture has a piece that the other has not in the same order, its area may differ, and nothing else does.
// What the notes cannot tell (someone drew on Skia's canvas itself) counts as covering all that its layer can.

/** Whether layers note what they draw. Set once a window needs it; a layer drawn before counts as all changed until it is drawn anew. */
@InternalComposeUiApi
var notesDrawn: Boolean = false

/** An affine transform: x' = a x + c y + e, y' = b x + d y + f. */
internal class Place(val a: Float, val b: Float, val c: Float, val d: Float, val e: Float, val f: Float) {
    /** This after [inner]. */
    operator fun times(inner: Place) = Place(
        a * inner.a + c * inner.b, b * inner.a + d * inner.b,
        a * inner.c + c * inner.d, b * inner.c + d * inner.d,
        a * inner.e + c * inner.f + e, b * inner.e + d * inner.f + f,
    )

    fun map(area: Area): Area {
        if (area.isEmpty || area.isEverywhere) return area
        val left = a * area.left; val right = a * area.right
        val top = c * area.top; val bottom = c * area.bottom
        val left2 = b * area.left; val right2 = b * area.right
        val top2 = d * area.top; val bottom2 = d * area.bottom
        val mapped = Area(
            min(left, right) + min(top, bottom) + e, min(left2, right2) + min(top2, bottom2) + f,
            max(left, right) + max(top, bottom) + e, max(left2, right2) + max(top2, bottom2) + f,
        )
        return if (mapped.left.isFinite() && mapped.top.isFinite() && mapped.right.isFinite() && mapped.bottom.isFinite()) mapped else Area.EVERYWHERE
    }

    companion object {
        val NONE = Place(1f, 0f, 0f, 1f, 0f, 0f)
    }
}

/** A rectangle, [EVERYWHERE] where there is no telling how far something reaches. */
internal class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    // Not a number is no edge to rely on.
    val isEmpty get() = right <= left || bottom <= top
    val isEverywhere get() = this === EVERYWHERE

    fun and(other: Area): Area = when {
        isEverywhere -> other
        other.isEverywhere -> this
        else -> Area(max(left, other.left), max(top, other.top), min(right, other.right), min(bottom, other.bottom)).let { if (it.isEmpty) EMPTY else it }
    }

    fun or(other: Area): Area = when {
        isEverywhere || other.isEverywhere -> EVERYWHERE
        isEmpty -> other
        other.isEmpty -> this
        else -> Area(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))
    }

    fun outset(by: Float) = if (isEverywhere || by == 0f) this else Area(left - by, top - by, right + by, bottom + by)

    companion object {
        val EVERYWHERE = Area(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
        val EMPTY = Area(0f, 0f, 0f, 0f)

        /** The area of these edges, in any order. */
        fun of(left: Float, top: Float, right: Float, bottom: Float) =
            if (left.isNaN() || top.isNaN() || right.isNaN() || bottom.isNaN()) EVERYWHERE
            else Area(min(left, right), min(top, bottom), max(left, right), max(top, bottom))
    }
}

/** One piece drawn. */
internal class Piece(
    /** Equal for two pieces of the same look at the same place. */
    val key: Long,
    /** What it covers, in its layer; of a layer, what is not clipped away. */
    val area: Area,
    /** The layer it draws, or the content that tells what of it changed ([ChangingContent]). */
    val of: Any? = null,
    /** Where that stands; null where the notes cannot tell. */
    val place: Place? = null,
    /** Which state of [ChangingContent] it shows. */
    val version: Long = 0,
)

/** What a layer, or a window outside its layers, drew. [known] is false where the notes do not tell all of it. */
internal class Drawn(
    val pieces: Array<Piece>,
    val known: Boolean,
    /** Whether it may change without being drawn anew, as what it draws is not all noted: it always counts as changed. */
    val blind: Boolean,
    /** Skia's objects and others that keys name by their place in memory: held, so that nothing else gets that place. */
    @Suppress("unused") private val held: List<Any>,
) {
    companion object {
        /** What was drawn with no notes taken. */
        val BLIND = Drawn(emptyArray(), known = false, blind = true, emptyList())
    }
}

/** Mixes [value] into the key [this]. */
internal fun Long.with(value: Long): Long {
    var mixed = (this xor value) * -0x61c8864680b583ebL
    mixed = mixed xor (mixed ushr 32)
    mixed *= -0x4b47d0c5a1a5b3c7L
    return mixed xor (mixed ushr 29)
}

internal fun Long.with(value: Int): Long = with(value.toLong())
internal fun Long.with(value: Float): Long = with(value.toRawBits().toLong())

/** Takes down what is drawn in one layer: told of each piece and each change of the canvas's state by [SkiaBackedCanvas]. */
@PublishedApi
internal class DrawnNotes {
    private val pieces = ArrayList<Piece>()
    private val held = ArrayList<Any>()
    private var known = true
    private var blind = false

    private class State(val place: Place, val flat: Boolean, val clip: Area, val key: Long)

    /** [flat] is false under a transform with perspective: what is drawn then may be anywhere in the clip. */
    private var state = State(Place.NONE, true, Area.EVERYWHERE, 1L)
    private val saved = ArrayList<State>()
    private var layersSaved = 0

    fun done() = Drawn(pieces.toTypedArray(), known && !blind, blind, held)

    /** Someone draws on Skia's canvas itself. */
    fun unknown() {
        known = false
    }

    /** A layer is drawn where the notes don't see it. */
    fun blind() {
        blind = true
    }

    fun save() {
        saved += state
    }

    fun restore() {
        state = saved.removeLastOrNull() ?: return unknown()
    }

    fun place(change: Place) {
        val place = state.place * change
        state = State(place, state.flat, state.clip, state.key)
    }

    /** A transform that is not flat. */
    fun bend(key: Long) {
        state = State(state.place, false, state.clip, state.key.with(key))
    }

    /** A clip to [area], or away from it. */
    fun clip(key: Long, area: Area?) {
        val clip = if (area == null) state.clip else state.clip.and(standing(area))
        state = State(state.place, state.flat, clip, key(2).with(key))
    }

    fun saveLayer(key: Long, paint: SkPaint) {
        save()
        val mode = paint.blendMode
        val filtered = paint.imageFilter != null
        val whole = key(3).with(key).with(paintKey(paint)).with(layersSaved++)
        // Some blend modes and filters change also what nothing is drawn on; a filter also carries what is drawn elsewhere.
        if (filtered || !leavesRest(mode)) pieces += Piece(whole, state.clip)
        state = State(state.place, state.flat, state.clip, whole)
        if (filtered) unknown()
    }

    /** A piece of the kind [kind] drawn with [paint] over [area], its numbers in [key]. */
    fun piece(kind: Int, key: Long, area: Area, paint: SkPaint?, miter: Boolean = false, stroked: Boolean = false, redraw: (SkCanvas) -> Unit) {
        val whole = key(kind).with(key).let { if (paint != null) it.with(paintKey(paint)) else it }
        val covered = when {
            area.isEverywhere || !state.flat -> Area.EVERYWHERE
            paint == null -> area
            // What it adds around the shape only Skia knows.
            paint.maskFilter != null || paint.imageFilter != null || paint.pathEffect != null -> measure(redraw)
            stroked || paint.mode != PaintMode.FILL -> area.outset(paint.strokeWidth / 2 * if (miter) max(1.5f, paint.strokeMiter) else 1.5f)
            else -> area
        }
        pieces += Piece(whole, standing(covered).and(state.clip))
    }

    /** A piece that covers [area], as measured, and looks as [key] says. */
    fun measured(kind: Int, key: Long, area: Area) {
        pieces += Piece(key(kind).with(key), standing(area).and(state.clip))
    }

    fun layer(layer: SkikoGraphicsLayer) {
        pieces += Piece(key(4).with(layer.id), state.clip, layer, state.place.takeIf { state.flat })
    }

    /** [content] shown at [area]. */
    fun changing(content: ChangingContent, area: Area, key: Long) {
        pieces += Piece(key(5).with(content.id).with(key), standing(area).and(state.clip), content, state.place.takeIf { state.flat }, content.version)
    }

    private fun standing(area: Area) = if (area.isEverywhere || !state.flat) Area.EVERYWHERE else state.place.map(area)

    /** A key of [kind] for what is drawn in the state as it is. */
    private fun key(kind: Int): Long {
        val place = state.place
        return state.key.with(kind).with(place.a).with(place.b).with(place.c).with(place.d).with(place.e).with(place.f)
    }

    /** A name for [thing], its alone for as long as these notes are kept. */
    fun name(thing: Any): Long {
        held += thing
        return thing.identity()
    }

    private fun name(thing: Native?): Long {
        if (thing == null) return 0
        held += thing
        return thing.address()
    }

    private fun paintKey(paint: SkPaint): Long = 7L.with(paint.color).with(paint.blendMode.ordinal).with(paint.mode.ordinal)
        .with(paint.strokeWidth).with(paint.strokeCap.ordinal).with(paint.strokeJoin.ordinal).with(paint.strokeMiter)
        .with(if (paint.isAntiAlias) 1 else 0).with(if (paint.isDither) 1 else 0)
        .with(name(paint.shader)).with(name(paint.colorFilter)).with(name(paint.pathEffect)).with(name(paint.maskFilter)).with(name(paint.imageFilter))

    companion object {
        /** The notes being taken now, if any. On the main thread, as all drawing is. */
        var current: DrawnNotes? = null

        /** What [draw] covers, as Skia reckons it. */
        fun measure(draw: (SkCanvas) -> Unit): Area {
            val recorder = PictureRecorder()
            val tree = RTreeFactory()
            try {
                draw(recorder.beginRecording(-FAR, -FAR, FAR, FAR, tree))
                val picture = recorder.finishRecordingAsPicture()
                val rect = picture.cullRect
                picture.close()
                return if (rect.left <= -FAR || rect.top <= -FAR || rect.right >= FAR || rect.bottom >= FAR) Area.EVERYWHERE else Area.of(rect.left, rect.top, rect.right, rect.bottom)
            } finally {
                recorder.close()
                tree.close()
            }
        }

        private const val FAR = 1e6f

        /** Whether what is drawn in [mode] changes nothing where it draws nothing. */
        fun leavesRest(mode: SkBlendMode) = when (mode) {
            SkBlendMode.CLEAR, SkBlendMode.SRC, SkBlendMode.SRC_IN, SkBlendMode.DST_IN, SkBlendMode.SRC_OUT, SkBlendMode.DST_ATOP, SkBlendMode.MODULATE -> false
            else -> true
        }
    }
}

/** A number for each thing that asks, never given twice. */
@OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
internal object Ids {
    private val last = kotlin.concurrent.atomics.AtomicLong(0L)
    fun next() = last.addAndFetch(1L)
}

/** A text's paragraph as it is laid out and coloured: what it covers is measured as it is first drawn. */
internal class Ink {
    val id = Ids.next()
    var area: Area? = null
}

internal fun Canvas.drawText(paragraph: SkParagraph, ink: Ink) {
    if (this !is SkiaBackedCanvas) return paragraph.paint(skiaCanvas, 0f, 0f).let {}
    paragraph.paint(internalSkiaCanvas, 0f, 0f)
    notes?.measured(6, ink.id, ink.area ?: DrawnNotes.measure { paragraph.paint(it, 0f, 0f) }.also { ink.area = it })
}

/** A number no other object alive has. */
internal expect fun Any.identity(): Long

/** Where Skia's object is in memory. */
internal expect fun Native.address(): Long

/**
 * Content drawn as one piece that changes a part of itself at a time, and says which: a canvas of its own that a window
 * then draws again there alone. Drawn with [drawChanging]; without a word from it, it counts as changed as a whole.
 */
class ChangingContent {
    internal val id = Ids.next()

    /** Counts what [changed] was told. */
    internal var version = 0L
        private set
    private val areas = ArrayDeque<Area>()
    private var key: Any? = null
    private var look = 0L

    /** A number for the look that [key] gives, another whenever that is another. */
    internal fun look(key: Any?): Long {
        if (key != this.key) {
            this.key = key
            look = Ids.next()
        }
        return look
    }

    /** [area] looks otherwise from now on, in the coordinates it is drawn in. The content is to be drawn again, as any that changes (invalidateDraw). */
    fun changed(area: Rect) {
        version++
        areas += Area.of(area.left, area.top, area.right, area.bottom)
        if (areas.size > KEPT) areas.removeFirst()
    }

    /** All of it looks otherwise. */
    fun changed() {
        version++
        areas += Area.EVERYWHERE
        if (areas.size > KEPT) areas.removeFirst()
    }

    /** What changed after [version], everything where that is too long ago to know. */
    internal fun since(version: Long): Area {
        val changes = this.version - version
        if (changes < 0 || changes > areas.size) return Area.EVERYWHERE
        var all = Area.EMPTY
        for (i in areas.size - changes.toInt() until areas.size) all = all.or(areas[i])
        return all
    }

    private companion object {
        const val KEPT = 64
    }
}

/**
 * Draws [content] with [draw], which draws inside [bounds] only, and the same at each version of [content]: whatever it
 * draws on [Canvas] or Skia's own canvas, the window draws again no more than [content] said has changed.
 * [key] is of all else its look depends on; where that is another, all of it counts as changed.
 */
fun Canvas.drawChanging(content: ChangingContent, bounds: Rect, key: Any? = null, draw: (Canvas) -> Unit) {
    val canvas = this as? SkiaBackedCanvas ?: return draw(this)
    val notes = canvas.notes
    notes?.changing(content, Area.of(bounds.left, bounds.top, bounds.right, bounds.bottom), content.look(key))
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

/** A window's picture as noted: what it drew outside its layers, and each layer as it was then. */
@InternalComposeUiApi
class DrawnPicture internal constructor(internal val drawn: Drawn, internal val layers: Array<LayerState?>) {
    /**
     * Where this may differ from [before], in a window [width] by [height]: nothing outside these areas does. They do not
     * overlap.
     */
    fun changedSince(before: DrawnPicture, width: Int, height: Int): List<IntRect> {
        val window = Changes(width, height)
        window.compare(before.drawn, before.layers, drawn, layers, Place.NONE, Area.EVERYWHERE) { Area.EVERYWHERE }
        return window.areas
    }

    companion object {
        /** Notes what [draw] draws on [canvas]. */
        fun of(canvas: SkCanvas, draw: (Canvas) -> Unit): DrawnPicture {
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
    }
}

/** Gathers where two pictures of a window differ. */
internal class Changes(private val width: Int, private val height: Int) {
    val areas = ArrayList<IntRect>()

    fun add(area: Area, place: Place?, clip: Area) {
        val shown = (if (place == null) Area.EVERYWHERE else place.map(area)).and(clip)
        if (shown.isEmpty) return
        // Two pixels around it: a shape's soft edge, a hairline's, and what rounding moves.
        fun edge(at: Float, most: Int) = at.coerceIn(0f, most.toFloat()).toInt()
        var found = IntRect(edge(floor(shown.left) - 2, width), edge(floor(shown.top) - 2, height), edge(ceil(shown.right) + 2, width), edge(ceil(shown.bottom) + 2, height))
        if (found.width <= 0 || found.height <= 0) return
        // One area with each that it touches, or that is so near that drawing both apart saves little.
        var at = 0
        while (at < areas.size) {
            val both = areas[at].let { IntRect(min(it.left, found.left), min(it.top, found.top), max(it.right, found.right), max(it.bottom, found.bottom)) }
            if (areas[at].overlaps(found) || areas.size >= MOST || size(both) <= (size(areas[at]) + size(found)) * 5 / 4 + NEAR) {
                areas.removeAt(at)
                found = both
                at = 0
            } else at++
        }
        areas += found
    }

    private fun size(area: IntRect) = area.width.toLong() * area.height

    /** Adds where [now], [layersNow] differs from [before]; [all] is what the two may cover, for where their notes do not tell. */
    fun compare(before: Drawn, layersBefore: Array<LayerState?>, now: Drawn, layersNow: Array<LayerState?>, place: Place?, clip: Area, all: () -> Area) {
        if (before !== now && !(before.known && now.known) || now.blind) return add(all(), place, clip)
        val old = before.pieces
        val new = now.pieces
        fun gone(i: Int) = add(old[i].covers(layersBefore[i]), place, clip)
        fun come(i: Int) = add(new[i].covers(layersNow[i]), place, clip)
        var i = 0
        var j = 0
        while (i < old.size && j < new.size) {
            if (old[i].key == new[j].key) {
                same(old[i], layersBefore[i], new[j], layersNow[j], place, clip)
                i++; j++
                continue
            }
            // The nearest place where the two go on alike.
            var step = 1
            var skipOld = -1
            var skipNew = -1
            while (step <= AHEAD) {
                for (k in 0..step) {
                    if (i + k < old.size && j + step - k < new.size && old[i + k].key == new[j + step - k].key) {
                        // As many gone as came, where that is so near: a piece changed in its place.
                        if (skipOld < 0 || abs(2 * k - step) < abs(skipOld - skipNew)) { skipOld = k; skipNew = step - k }
                    }
                }
                if (skipOld >= 0) break
                step++
            }
            if (skipOld < 0) {
                // Nowhere near: one of each is taken as changed.
                gone(i++)
                come(j++)
            } else {
                repeat(skipOld) { gone(i++) }
                repeat(skipNew) { come(j++) }
            }
        }
        while (i < old.size) gone(i++)
        while (j < new.size) come(j++)
    }

    private fun same(old: Piece, before: LayerState?, new: Piece, now: LayerState?, place: Place?, clip: Area) {
        val of = new.of ?: return
        val inside = if (place == null || new.place == null) null else place * new.place
        if (of is ChangingContent) {
            if (new.version == old.version) return
            val changed = of.since(old.version)
            // Seen as it is now, which is no older than what is drawn.
            if (changed.isEverywhere || inside == null) add(new.area, place, clip) else add(changed, inside, clip.and(place!!.map(new.area)))
            return
        }
        if (before === now || before == null || now == null) return
        val shown = if (place == null) clip else clip.and(place.map(new.area))
        now.compare(before, this, inside, shown)
    }

    private companion object {
        /** Areas at most: each has the window's whole picture gone through once more. */
        const val MOST = 6
        const val NEAR = 4096L

        /** How far apart two pictures' equal pieces are looked for. */
        const val AHEAD = 48
    }
}

/** What a piece covers in its layer: of a layer, what that draws. */
internal fun Piece.covers(layer: LayerState?): Area = if (layer == null) area else {
    val place = place
    if (place == null) area else place.map(layer.covers).and(area)
}

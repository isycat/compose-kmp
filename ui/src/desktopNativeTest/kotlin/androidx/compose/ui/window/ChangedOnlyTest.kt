@file:OptIn(InternalComposeUiApi::class)

package androidx.compose.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ChangingContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawChanging
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.notesDrawn
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.toKString
import kotlinx.coroutines.Dispatchers
import platform.posix.getenv
import platform.posix.memcmp

/** Windows of which only what changed is drawn: after each change they are to look as if drawn whole. */
class ChangedOnlyTest {
    init {
        registerSkikoComposeImplementation()
    }

    private val density = Density(1f)
    private val texts by lazy { TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr, 0) }
    private val picture = ImageBitmap(24, 24).also { bitmap ->
        val canvas = androidx.compose.ui.graphics.Canvas(bitmap)
        canvas.drawCircle(Offset(12f, 12f), 11f, Paint().apply { color = Color.Green })
    }

    /** A box with others in it, each thing about it to be changed on its own. */
    private inner class Box(val id: Int) {
        var x by mutableStateOf(0)
        var y by mutableStateOf(0)
        var width by mutableStateOf(60)
        var height by mutableStateOf(40)
        var color by mutableStateOf(Color.Gray)
        var kind by mutableStateOf(0)
        var number by mutableStateOf(0f)
        var layered by mutableStateOf(false)
        var alpha by mutableStateOf(1f)
        var turn by mutableStateOf(0f)
        var tilt by mutableStateOf(0f)
        var zoom by mutableStateOf(1f)
        var moved by mutableStateOf(0f)
        var clip by mutableStateOf(false)
        var shadow by mutableStateOf(0f)
        var blur by mutableStateOf(0f)
        var offscreen by mutableStateOf(false)
        var mode by mutableStateOf(BlendMode.SrcOver)
        var after by mutableStateOf(false)
        val inside = mutableStateListOf<Box>()

        override fun toString() = "$id: kind $kind, $number, at $x,$y $width x $height" +
            (if (layered) ", alpha $alpha turn $turn tilt $tilt zoom $zoom moved $moved clip $clip shadow $shadow blur $blur offscreen $offscreen $mode" else "") + (if (after) ", after" else "") + ", ${inside.all().size} inside"
        val changing = ChangingContent()
        var changingAt = Offset.Zero
        var redrawn by mutableStateOf(0)
    }

    private fun DrawScope.look(box: Box) {
        val n = box.number
        val brush = Brush.linearGradient(listOf(box.color, Color.White), Offset.Zero, Offset(size.width, size.height))
        when (box.kind) {
            0 -> drawRect(box.color)
            1 -> drawRoundRect(box.color, cornerRadius = CornerRadius(n % 20))
            2 -> drawCircle(box.color, 5 + n % 20, Offset(n % 50, 20f), style = Stroke(1 + n % 7))
            3 -> when (n.toInt() % 4) {
                0 -> drawLine(box.color, Offset(n % 60, 0f), Offset(n % 60, 40f))
                1 -> drawLine(box.color, Offset(0f, n % 40), Offset(60f, n % 40))
                else -> drawLine(box.color, Offset(n % 60, -5f), Offset(60 - n % 60, 45f), n % 9, StrokeCap.Square)
            }
            4 -> drawText(texts, "Text ${n.toInt() % 7} gy", Offset(n % 5, 2f), TextStyle(color = box.color, fontSize = (9 + n.toInt() % 6).sp))
            5 -> drawPath(Path().apply { moveTo(0f, 0f); cubicTo(n % 90, 5f, -10f, 60f, 50f, 30f); lineTo(n % 30, 0f); close() }, brush, style = if (n.toInt() % 2 == 0) Stroke(4f) else androidx.compose.ui.graphics.drawscope.Fill)
            6 -> drawImage(picture, dstOffset = IntOffset(n.toInt() % 40, 3), dstSize = IntSize(20 + n.toInt() % 10, 25), colorFilter = if (n.toInt() % 3 == 0) ColorFilter.tint(box.color) else null)
            7 -> rotate(n) { drawRect(brush, Offset(5f, 5f), Size(30f, 20f), alpha = 0.7f) }
            8 -> clipRect(5f, 5f, 10 + n % 40, 30f) { drawCircle(box.color, 30f); drawText(texts, "clipped", Offset(3f, 8f), TextStyle(color = Color.White, fontSize = 12.sp)) }
            9 -> clipPath(Path().apply { addOval(Rect(0f, 0f, 20 + n % 40, 40f)) }) { drawRect(brush) }
            10 -> drawRect(box.color, style = Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 3f), n)))
            11 -> drawIntoCanvas {
                it.saveLayer(Rect(0f, 0f, 60f, 40f), Paint().apply { alpha = 0.5f })
                drawRect(box.color); drawCircle(Color.White, n % 25, blendMode = BlendMode.DstOut)
                it.restore()
            }
            12 -> drawIntoCanvas { it.nativeCanvas.drawCircle(20 + n % 20, 20f, 12f, org.jetbrains.skia.Paint().apply { color = 0xffaa3322.toInt() }) }
            13 -> { drawRect(box.color, alpha = 0.3f); drawPoints(List(6) { Offset(it * 9f + n % 8, it * 6f) }, androidx.compose.ui.graphics.PointMode.Polygon, Color.Yellow, 2f) }
            14 -> scale(0.5f + n % 3 / 2, 1f, Offset.Zero) { drawArc(box.color, n, 120f, true, size = Size(40f, 40f)); drawText(texts, "scaled", style = TextStyle(brush = brush, fontSize = 13.sp)) }
            15 -> { box.redrawn; drawIntoCanvas { canvas -> canvas.drawChanging(box.changing, Rect(0f, 0f, 60f, 40f), box.color) {
                it.nativeCanvas.drawRect(org.jetbrains.skia.Rect(0f, 0f, 60f, 40f), org.jetbrains.skia.Paint().apply { color = 0x40ffffff })
                it.nativeCanvas.drawRect(org.jetbrains.skia.Rect.makeXYWH(box.changingAt.x, box.changingAt.y, 8f, 8f), org.jetbrains.skia.Paint().apply { color = 0xff00ffaa.toInt() })
            } } }
        }
    }

    @Composable
    private fun Show(box: Box) {
        var modifier: Modifier = Modifier
        if (box.layered) modifier = modifier.graphicsLayer {
            alpha = box.alpha
            rotationZ = box.turn
            rotationY = box.tilt
            scaleX = box.zoom; scaleY = box.zoom
            translationX = box.moved
            clip = box.clip
            shape = if (box.id % 2 == 0) RectangleShape else Rounded
            shadowElevation = box.shadow
            renderEffect = if (box.blur > 0) BlurEffect(box.blur, box.blur) else null
            compositingStrategy = if (box.offscreen) CompositingStrategy.Offscreen else CompositingStrategy.Auto
            blendMode = box.mode
            transformOrigin = TransformOrigin(0.3f, 0.6f)
        }
        modifier = if (box.after) modifier.drawWithContent { drawContent(); look(box) } else modifier.drawBehind { look(box) }
        Layout({ for (inner in box.inside) key(inner.id) { Show(inner) } }, modifier) { inside, constraints ->
            val placed = inside.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
            layout(box.width, box.height) { placed.forEachIndexed { i, it -> box.inside.getOrNull(i)?.let { at -> it.place(at.x, at.y) } } }
        }
    }

    private var ids = 0

    private fun Random.color() = Color(nextInt() or 0x40000000)

    private fun Random.box(deep: Int): Box = Box(ids++).also { box ->
        box.x = nextInt(-20, 260); box.y = nextInt(-20, 200)
        if (deep > 0) { box.x = nextInt(-10, 60); box.y = nextInt(-10, 40) }
        box.width = nextInt(20, 120); box.height = nextInt(20, 80)
        box.color = color(); box.kind = nextInt(16); box.number = nextInt(200).toFloat()
        box.layered = nextInt(3) == 0
        if (box.layered) repeat(2) { change(box, nextInt(7, 18)) }
        if (deep < 3) repeat(nextInt(if (deep == 0) 4 else 3)) { box.inside += box(deep + 1) }
    }

    private fun Random.change(box: Box, what: Int) {
        when (what) {
            0 -> box.x += nextInt(-15, 16)
            1 -> box.y += nextInt(-15, 16)
            2 -> box.width = nextInt(20, 120)
            3 -> box.color = color()
            4 -> box.kind = nextInt(16)
            5, 6 -> box.number = nextInt(200).toFloat()
            7 -> box.alpha = nextInt(11) / 10f
            8 -> box.turn = nextInt(360).toFloat()
            9 -> box.zoom = 0.5f + nextInt(10) / 7f
            10 -> box.moved = nextInt(-300, 300) / 10f
            11 -> box.clip = nextBoolean()
            12 -> box.shadow = if (nextBoolean()) 0f else nextInt(1, 24).toFloat()
            13 -> box.blur = if (nextInt(3) > 0) 0f else nextInt(1, 8).toFloat()
            14 -> box.offscreen = nextBoolean()
            15 -> box.mode = if (nextInt(3) > 0) BlendMode.SrcOver else listOf(BlendMode.Multiply, BlendMode.Plus, BlendMode.SrcIn, BlendMode.DstOut, BlendMode.Src)[nextInt(5)]
            16 -> box.tilt = if (nextInt(3) > 0) 0f else nextInt(60).toFloat()
            17 -> box.after = nextBoolean()
            18 -> box.layered = nextBoolean()
            19 -> if (box.inside.size > 1) box.inside.add(box.inside.removeAt(0)) else box.inside += box(3)
            20 -> if (box.inside.isNotEmpty()) box.inside.removeAt(nextInt(box.inside.size))
            21 -> box.inside += box(2)
            else -> {
                val from = box.changingAt
                box.changingAt = Offset(nextInt(50).toFloat(), nextInt(30).toFloat())
                box.changing.changed(Rect(from, Size(8f, 8f)))
                box.changing.changed(Rect(box.changingAt, Size(8f, 8f)))
                box.redrawn++
            }
        }
    }

    private fun List<Box>.all(): List<Box> = flatMap { listOf(it) + it.inside.all() }

    @Test
    fun changesOfAllKindsLookAsDrawnWhole() {
        var least = 0
        val failed = ArrayList<String>()
        for (seed in seeds) try {
            val random = Random(seed)
            val top = Box(-1).apply { width = WIDTH; height = HEIGHT; color = Color(0xff202028); repeat(7) { inside += random.box(0) } }
            val told = ArrayDeque<String>()
            window({ Show(top) }) {
                check("seed $seed at first")
                repeat(40) { turn ->
                    repeat(random.nextInt(1, 3)) {
                        val box = listOf(top).all().drop(1).random(random)
                        val what = random.nextInt(23)
                        told += "${box.id}:$what"
                        random.change(box, what)
                    }
                    if (check("seed $seed turn $turn: ${told.takeLast(2)} ${top.inside.all().filter { box -> told.takeLast(2).any { it.startsWith("${box.id}:") } }}")) least++
                }
            }
        } catch (e: AssertionError) {
            failed += e.message.toString()
        }
        if (failed.isNotEmpty()) fail("${failed.size} of ${seeds.count()}:\n" + failed.sortedBy { it.length }.take(12).joinToString("\n"))
        assertTrue(least > seeds.count() * 20, "most changes draw less than half of the window: $least")
    }

    @Test
    fun aSmallChangeDrawsLittle() {
        val top = Box(-1).apply { width = WIDTH; height = HEIGHT }
        val still = Box(0).apply { x = 10; y = 10; layered = true; shadow = 6f }
        val caret = Box(1).apply { x = 200; y = 100; width = 2; height = 16 }
        top.inside += still; top.inside += caret
        window({ Show(top) }) {
            assertEquals(listOf(IntRect(0, 0, WIDTH, HEIGHT)), draw())
            assertEquals(emptyList(), draw())
            caret.color = Color.White
            assertEquals(listOf(IntRect(198, 98, 204, 118)), draw())
            assertEquals(emptyList(), draw())
            caret.x = 100
            caret.y = 200
            assertEquals(setOf(IntRect(198, 98, 204, 118), IntRect(98, 198, 104, 218)), draw().toSet())
        }
    }

    @Test
    fun whatIsMadeAnewAlikeAtEachDrawIsNotDrawnAgain() {
        val still = listOf<Pair<String, DrawScope.() -> Unit>>(
            "tint" to { drawImage(picture, Offset(200f, 20f), colorFilter = ColorFilter.tint(Color.Red)) },
            "lighting" to { drawImage(picture, Offset(200f, 20f), colorFilter = ColorFilter.lighting(Color.Red, Color.Blue)) },
            "matrix" to { drawImage(picture, Offset(200f, 20f), colorFilter = ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0.3f) })) },
            "linear" to { drawRect(Brush.linearGradient(listOf(Color.Red, Color.Blue)), Offset(200f, 20f), Size(50f, 50f)) },
            "radial" to { drawRect(Brush.radialGradient(0.2f to Color.Red, 1f to Color.Blue, center = Offset(220f, 40f), radius = 30f), Offset(200f, 20f), Size(50f, 50f)) },
            "sweep" to { drawRect(Brush.sweepGradient(listOf(Color.Red, Color.Blue), Offset(220f, 40f)), Offset(200f, 20f), Size(50f, 50f)) },
            "dash" to { drawLine(Color.Red, Offset(200f, 20f), Offset(260f, 50f), 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 3f), 1f)) },
            "corner" to { drawRect(Color.Red, Offset(200f, 20f), Size(50f, 50f), style = Stroke(2f, pathEffect = PathEffect.cornerPathEffect(6f))) },
        )
        for ((what, draws) in still) {
            var at by mutableStateOf(20f)
            // Both in one layer: that is drawn anew whole as the square moves.
            window({ Layout({}, Modifier.drawBehind { draws(); drawRect(Color.White, Offset(at, 150f), Size(10f, 10f)) }) { _, _ -> layout(WIDTH, HEIGHT) {} } }) {
                check("$what at first")
                at = 60f
                val areas = draw()
                // So near that the square's two places are drawn as one.
                assertEquals(listOf(IntRect(18, 148, 72, 162)), areas, what)
                check("$what after", areas)
            }
        }
    }

    @Test
    fun contentThatTellsWhatChangedIsDrawnThereAlone() {
        val top = Box(-1).apply { width = WIDTH; height = HEIGHT }
        val box = Box(0).apply { x = 100; y = 50; width = 60; height = 40; kind = 15 }
        top.inside += box
        window({ Show(top) }) {
            draw()
            box.changing.changed(Rect(10f, 10f, 20f, 15f))
            box.redrawn++
            assertEquals(listOf(IntRect(108, 58, 122, 67)), draw())
            box.changing.changed()
            box.redrawn++
            assertEquals(listOf(IntRect(98, 48, 162, 92)), draw())
        }
    }

    @Test
    fun aHairlineReadOnlyAsItIsDrawnMoves() {
        for (way in 0..4) {
            var at by mutableStateOf(20f)
            val upright = Rect(0f, 10f, 0f, 90f)
            val top = Modifier.drawBehind {
                val x = at
                when (way) {
                    0 -> drawLine(Color.White, Offset(x, 10f), Offset(x, 90f))
                    1 -> drawLine(Color.White, Offset(10f, x), Offset(90f, x))
                    2 -> drawPath(Path().apply { moveTo(x, upright.top); lineTo(x, upright.bottom) }, Color.White, style = Stroke(0f))
                    3 -> drawPoints(listOf(Offset(x, 10f), Offset(x, 90f)), androidx.compose.ui.graphics.PointMode.Lines, Color.White)
                    else -> scale(0.01f, 1f, Offset.Zero) { drawLine(Color.White, Offset(x * 100, 10f), Offset(x * 100, 90f)) }
                }
            }
            window({ Layout({}, top) { _, _ -> layout(WIDTH, HEIGHT) {} } }) {
                check("way $way at first")
                drawIfAsked()
                for (to in listOf(50f, 51f, 200f)) {
                    at = to
                    val areas = drawIfAsked() ?: fail("way $way: no frame is asked for as the state read while drawing changes")
                    assertTrue(areas.isNotEmpty(), "way $way: nothing is drawn as the line moves to $to")
                    check("way $way at $to", areas)
                }
            }
        }
    }

    private class Shown(private val scene: androidx.compose.ui.scene.ComposeScene, private val recomposer: FrameRecomposer, private val frames: SceneFrames, private val asked: () -> Boolean) {
        private var time = 0L
        private val pixels = TestPixels(WIDTH, HEIGHT)
        private val drawing = ProcessorDrawing(pixels)

        fun draw(): List<IntRect> {
            time += 16_000_000
            var areas = emptyList<IntRect>()
            frames.lost()
            frames.run(scene, recomposer, time) { areas = drawing.draw(scene::draw) }
            return areas
        }

        /** The next frame, where the scene itself asks for one: what it drew, or null where nothing asked. */
        fun drawIfAsked(): List<IntRect>? {
            // State written since is seen as a window's loop sends its changes on.
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            if (!asked()) return null
            time += 16_000_000
            var areas = emptyList<IntRect>()
            frames.run(scene, recomposer, time) { areas = drawing.draw(scene::draw) }
            return areas
        }

        private var before: TestPixels? = null

        /** Draws what changed, and fails where that is not all of it. Whether it was less than half of the window. */
        fun check(what: String, areas: List<IntRect> = draw()): Boolean {
            val wholePixels = TestPixels(WIDTH, HEIGHT)
            val whole = ProcessorDrawing(wholePixels)
            whole.draw(scene::draw)
            val now = wholePixels
            // Drawn whole before and after the change, by the same strips: what differs is to be in the areas.
            before?.let { before ->
                tell(what, areas, "changed outside of what was drawn", now, before) { x, y -> areas.none { x >= it.left && x < it.right && y >= it.top && y < it.bottom } }
            }
            before?.close()
            before = now
            // Skia cuts a curve where the clip does, and reckons its soft edge a little otherwise there.
            tell(what, areas, "drawn otherwise than in the whole", pixels, now, edge = 64, few = 8) { _, _ -> true }
            return areas.sumOf { it.width * it.height } < WIDTH * HEIGHT / 2
        }

        private fun tell(what: String, areas: List<IntRect>, wrong: String, one: TestPixels, other: TestPixels, edge: Int = 0, few: Int = 0, counts: (Int, Int) -> Boolean) {
            var count = 0
            var most = 0
            var left = WIDTH; var top = HEIGHT; var right = 0; var bottom = 0
            for (y in 0 until HEIGHT) {
                val row = one.row(y)
                val otherRow = other.row(y)
                if (memcmp(row, otherRow, (WIDTH * 4).convert()) == 0) continue
                for (i in 0 until WIDTH * 4) {
                    val off = kotlin.math.abs(row[i].toInt() - otherRow[i].toInt())
                    val x = i / 4
                    if (off <= edge || !counts(x, y)) continue
                    count++
                    most = maxOf(most, off)
                    left = minOf(left, x); top = minOf(top, y); right = maxOf(right, x); bottom = maxOf(bottom, y)
                }
            }
            if (count > few) fail("$count values $wrong, by up to $most, in $left,$top to $right,$bottom; drawn $areas; $what")
        }

        fun close() {
            drawing.close()
            before?.close()
        }
    }

    private fun window(content: @Composable () -> Unit, test: Shown.() -> Unit) {
        notesDrawn = true
        val recomposer = FrameRecomposer(Dispatchers.Unconfined) { }
        var asks = 0
        val frames = SceneFrames { asks++ }
        val scene = CanvasLayersComposeScene(
            frameRecomposer = recomposer,
            platformContext = PlatformContext.Empty(),
            invalidateLayout = frames::invalidated,
            invalidateDraw = frames::invalidated,
        )
        try {
            scene.size = IntSize(WIDTH, HEIGHT)
            scene.setContent(content = content)
            Shown(scene, recomposer, frames) { (asks > 0).also { asks = 0 } }.apply { test(); close() }
        } finally {
            scene.close()
            recomposer.close()
            notesDrawn = false
        }
    }

    private object Rounded : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Rounded(RoundRect(0f, 0f, size.width, size.height, 9f, 9f))
    }

    private companion object {
        const val WIDTH = 320
        const val HEIGHT = 240

        /** Of the pictures made up; others to try by the environment, as "13-60". */
        val seeds = getenv("CHANGED_ONLY_SEEDS")?.toKString()?.split('-')?.let { (from, to) -> from.toInt()..to.toInt() } ?: 1..12
    }
}

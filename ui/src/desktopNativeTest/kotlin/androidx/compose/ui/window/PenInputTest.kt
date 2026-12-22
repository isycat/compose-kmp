package androidx.compose.ui.window

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.DesktopNativePen
import androidx.compose.ui.input.pointer.PointerButton
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** A pen's readings as a tablet gives them, and the pointer events they make. */
class PenInputTest {
    private var time = 0L

    private fun air(x: Float, barrel: Boolean = false, click: PointerButton? = null, eraser: Boolean = false, inRange: Boolean = true) =
        PenReading(sample(x, 0f, false, eraser), inRange, barrel, click)

    private fun touch(x: Float, pressure: Float, barrel: Boolean = false, eraser: Boolean = false) =
        PenReading(sample(x, pressure, true, eraser), inRange = true, barrel = barrel)

    private fun sample(x: Float, pressure: Float, contact: Boolean, eraser: Boolean) =
        DesktopNativePen.Sample(Offset(x, 0f), pressure, contact, eraser, 0f, 0f, 0f, time++)

    /** Each event in short: what, whose, where, how hard, and what it holds. */
    private fun List<PenEvent>.said() = map {
        val whose = if (!it.touch) "mouse" else if (it.eraser) "eraser" else "stylus"
        val holds = when (it.held) {
            null -> "-"
            PointerButton.Primary -> "primary"
            PointerButton.Secondary -> "secondary"
            else -> "tertiary"
        }
        "${it.type} $whose ${it.position.x.toInt()} ${it.pressure} $holds"
    }

    @Test
    fun aStrokeIsAStylussWithItsPressureInOrder() {
        val pen = PenInput()
        assertEquals(listOf("Enter mouse 1 0.0 -"), pen.read(listOf(air(1f))).said())
        assertEquals(listOf("Exit mouse 2 0.25 -", "Press stylus 2 0.25 primary"), pen.read(listOf(touch(2f, 0.25f))).said())
        assertEquals(listOf("Move stylus 3 0.5 primary"), pen.read(listOf(touch(3f, 0.5f))).said())
        assertEquals(listOf("Release stylus 4 0.0 -", "Enter mouse 4 0.0 -"), pen.read(listOf(air(4f))).said())
        assertEquals(listOf("Exit mouse 4 0.0 -"), pen.left().said())
        assertFalse(pen.present)
    }

    @Test
    fun readingsThatComeTogetherMakeOneMoveThatCarriesThemAll() {
        val pen = PenInput()
        pen.read(listOf(touch(0f, 0.1f)))
        val move = pen.read((1..20).map { touch(it.toFloat(), it / 20f) }).single()
        assertEquals((1..20).map { it / 20f }, move.samples.map { it.pressure })
        assertEquals(20f, move.position.x)
        assertEquals(1f, move.pressure)
    }

    @Test
    fun aTouchAmongReadingsThatComeTogetherIsNotLost() {
        val pen = PenInput()
        assertEquals(
            listOf(
                "Enter mouse 0 0.0 -", "Move mouse 1 0.0 -", "Exit mouse 2 0.5 -", "Press stylus 2 0.5 primary", "Move stylus 3 0.75 primary",
                "Release stylus 4 0.0 -", "Enter mouse 4 0.0 -", "Move mouse 5 0.0 -",
            ),
            pen.read(listOf(air(0f), air(1f), touch(2f, 0.5f), touch(3f, 0.75f), air(4f), air(5f))).said(),
        )
    }

    @Test
    fun theOtherEndErasesUntilItLifts() {
        val pen = PenInput()
        assertEquals(listOf("Enter mouse 0 0.0 -"), pen.read(listOf(air(0f, eraser = true))).said())
        assertEquals(listOf("Exit mouse 1 0.5 -", "Press eraser 1 0.5 primary"), pen.read(listOf(touch(1f, 0.5f, eraser = true))).said())
        assertEquals(listOf("Release eraser 2 0.0 -", "Enter mouse 2 0.0 -"), pen.read(listOf(air(2f, eraser = true))).said())
        assertEquals(listOf("Exit mouse 3 0.5 -", "Press stylus 3 0.5 primary"), pen.read(listOf(touch(3f, 0.5f))).said())
    }

    @Test
    fun theBarrelsButtonMakesTheTouchSecondaryAsItLandsAndNotLater() {
        val pen = PenInput()
        assertEquals(listOf("Enter mouse 0 0.0 -"), pen.read(listOf(air(0f, barrel = true))).said())
        assertEquals(listOf("Exit mouse 1 0.5 -", "Press stylus 1 0.5 secondary"), pen.read(listOf(touch(1f, 0.5f, barrel = true))).said())
        assertEquals(listOf("Move stylus 2 0.5 secondary"), pen.read(listOf(touch(2f, 0.5f))).said())
        pen.read(listOf(air(3f)))
        pen.read(listOf(touch(4f, 0.5f)))
        assertEquals(listOf("Move stylus 5 0.5 primary"), pen.read(listOf(touch(5f, 0.5f, barrel = true))).said())
    }

    @Test
    fun aDriversRightClickInTheAirIsASecondaryClick() {
        val pen = PenInput()
        pen.read(listOf(air(0f)))
        assertEquals(listOf("Press mouse 1 0.0 secondary"), pen.read(listOf(air(1f, click = PointerButton.Secondary))).said())
        assertEquals(listOf("Release mouse 1 0.0 -"), pen.read(listOf(air(1f))).said())
    }

    @Test
    fun aDriversMiddleClickDragsWithTheTouchToo() {
        val pen = PenInput()
        pen.read(listOf(air(0f)))
        assertEquals(listOf("Press mouse 1 0.0 tertiary"), pen.read(listOf(air(1f, click = PointerButton.Tertiary))).said())
        assertEquals(listOf("Move mouse 2 0.0 tertiary"), pen.read(listOf(air(2f, click = PointerButton.Tertiary))).said())
        assertEquals(listOf("Release mouse 3 0.0 -"), pen.read(listOf(air(3f))).said())
    }

    @Test
    fun aPenGoneMidStrokeLetsGoOnce() {
        val pen = PenInput()
        pen.read(listOf(touch(1f, 0.5f)))
        assertEquals(listOf("Release stylus 1 0.5 -"), pen.lost().said())
        assertEquals(emptyList(), pen.left().said())
        pen.read(listOf(touch(2f, 0.5f)))
        assertEquals(listOf("Release stylus 3 0.0 -"), pen.read(listOf(air(3f, inRange = false))).said())
        assertFalse(pen.present)
    }
}

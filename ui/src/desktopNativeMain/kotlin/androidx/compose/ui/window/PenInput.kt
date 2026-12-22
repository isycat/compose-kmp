package androidx.compose.ui.window

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.DesktopNativePen
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType

/** One reading of a pen as the system gives it: [sample], whether the pen is near enough to be read ([inRange]) and its buttons. */
internal class PenReading(
    val sample: DesktopNativePen.Sample,
    val inRange: Boolean,
    /** The button on its barrel is held, which makes a touch a secondary press. */
    val barrel: Boolean = false,
    /** What the tablet's driver presses without a touch, its right or middle click; null for nothing. */
    val click: PointerButton? = null,
)

/**
 * A pointer event a pen makes: at the last of [samples], with what it holds after it ([held]) and the button it is for
 * ([button]). One of a touching pen ([touch]) is a stylus's or an eraser's; a pen in the air points as a mouse does,
 * so that what it is over shows it.
 */
internal class PenEvent(
    val type: PointerEventType,
    val samples: List<DesktopNativePen.Sample>,
    val held: PointerButton?,
    val button: PointerButton?,
    val touch: Boolean,
    val eraser: Boolean,
) {
    val position: Offset get() = samples.last().position
    val pressure: Float get() = samples.last().pressure
}

/**
 * Turns a pen's readings into pointer events. The readings that come together with nothing pressed or let go between
 * them make one move, whatever the tablet's rate, that carries them all.
 */
internal class PenInput {
    private var last: DesktopNativePen.Sample? = null
    private var hovering = false
    private var touching = false
    private var eraser = false
    private var held: PointerButton? = null

    /** Whether the pen is over the window or touching it. */
    val present: Boolean get() = hovering || touching || held != null

    /** Whether the pen touches, or holds a button: what it is in the middle of is not ended by a mouse. */
    val busy: Boolean get() = touching || held != null

    /** The events of [readings], oldest first. */
    fun read(readings: List<PenReading>): List<PenEvent> = buildList {
        val moves = ArrayList<DesktopNativePen.Sample>()
        fun move() {
            if (moves.isNotEmpty()) add(event(PointerEventType.Move, moves.toList()))
            moves.clear()
        }
        for (reading in readings) {
            val sample = reading.sample
            last = sample
            if (!sample.contact && !reading.inRange) {
                move()
                addAll(left())
                continue
            }
            // What a touch presses is settled as it lands: the barrel's button in mid stroke does not end the stroke.
            val pressed = when {
                !sample.contact -> reading.click
                touching -> held
                else -> reading.click ?: if (reading.barrel) PointerButton.Secondary else PointerButton.Primary
            }
            if (sample.contact != touching || pressed != held) {
                move()
                change(sample, pressed)
            } else if (!touching && !hovering) {
                hovering = true
                add(event(PointerEventType.Enter, listOf(sample)))
            } else {
                moves += sample
            }
        }
        move()
    }

    private fun MutableList<PenEvent>.change(sample: DesktopNativePen.Sample, pressed: PointerButton?) {
        release(sample)
        if (sample.contact && hovering) {
            // As it lands it stops pointing as a mouse: what it was over is told so, or would stay lit.
            add(event(PointerEventType.Exit, listOf(sample)))
            hovering = false
        }
        touching = sample.contact
        eraser = sample.contact && sample.eraser
        if (!touching && !hovering) {
            hovering = true
            add(event(PointerEventType.Enter, listOf(sample)))
        }
        if (pressed != null) {
            held = pressed
            add(event(PointerEventType.Press, listOf(sample), pressed))
        }
    }

    private fun MutableList<PenEvent>.release(sample: DesktopNativePen.Sample) {
        val released = held ?: return
        held = null
        add(event(PointerEventType.Release, listOf(sample), released))
    }

    /** The pen's touch was taken from the window: what it held is let go. */
    fun lost(): List<PenEvent> = buildList {
        last?.let { release(it) }
        touching = false
        eraser = false
    }

    /** The pen left the window, or the tablet's reach. */
    fun left(): List<PenEvent> = buildList {
        addAll(lost())
        val sample = last
        if (hovering && sample != null) add(event(PointerEventType.Exit, listOf(sample)))
        hovering = false
    }

    private fun event(type: PointerEventType, samples: List<DesktopNativePen.Sample>, button: PointerButton? = null) =
        PenEvent(type, samples, held, button, touching, eraser)
}

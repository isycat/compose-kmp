package androidx.compose.ui.input.pointer

import androidx.compose.ui.geometry.Offset

/**
 * A pen as a native desktop window's host reads it from the system, given as its pointer event's nativeEvent: every
 * [samples] the pen took since the event before, oldest first, the last being where the event itself is. The event's
 * own changes carry the last one's pressure; what draws a stroke reads them all.
 */
class DesktopNativePen(val samples: List<Sample>) {
    /**
     * One reading of the pen at [position], in the window's pixels: how hard it presses ([pressure], 0 to 1; 1 for a pen
     * that can't tell), whether it touches ([contact]) and with its [eraser] end, how it leans in degrees ([tiltX]
     * right, [tiltY] towards the person, 0 for one that can't tell), its [rotation] in degrees, and when, in
     * ms of the system's own clock.
     */
    class Sample(
        val position: Offset,
        val pressure: Float,
        val contact: Boolean,
        val eraser: Boolean,
        val tiltX: Float,
        val tiltY: Float,
        val rotation: Float,
        val timeMillis: Long,
    )
}

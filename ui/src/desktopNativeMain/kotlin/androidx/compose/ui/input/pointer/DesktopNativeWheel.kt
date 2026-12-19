package androidx.compose.ui.input.pointer

/**
 * A wheel's turn as a native desktop window's host reads it from the system, given as its pointer event's nativeEvent:
 * how many lines a notch scrolls ([scrollAmount], the system's setting, as the JVM's MouseWheelEvent.getScrollAmount),
 * whether it scrolls by pages, and whether its deltas are fractions of a notch (a touchpad's, [precise]).
 */
class DesktopNativeWheel(val scrollAmount: Int, val byPage: Boolean, val precise: Boolean)

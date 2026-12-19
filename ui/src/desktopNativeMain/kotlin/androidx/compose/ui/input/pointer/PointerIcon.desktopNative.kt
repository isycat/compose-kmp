package androidx.compose.ui.input.pointer

/**
 * A pointer shape the system draws, by its name in the freedesktop cursor specification ("default", "text"), which the
 * window's host shows as the system's own (an X11 or Wayland cursor theme's, or the Windows cursor it maps to).
 */
data class SystemPointerIcon(val name: String) : PointerIcon

internal actual val pointerIconDefault: PointerIcon = SystemPointerIcon("default")
internal actual val pointerIconCrosshair: PointerIcon = SystemPointerIcon("crosshair")
internal actual val pointerIconText: PointerIcon = SystemPointerIcon("text")
internal actual val pointerIconHand: PointerIcon = SystemPointerIcon("pointer")

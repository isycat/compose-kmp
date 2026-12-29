package androidx.compose.ui.input.key

/**
 * The key an X11 key event names by its keysym (the unshifted one, or the numpad's digit it types), as one of Compose's [Key] values
 * (their numbers are Compose's own macOS ones, Key.macos.kt, which every native desktop shares).
 */
internal fun keyOfKeysym(keysym: Long): Key {
    val s = keysym.toInt()
    return when (s) {
        in 0x61..0x7a -> LETTERS[s - 0x61]
        in 0x41..0x5a -> LETTERS[s - 0x41]
        in 0x30..0x39 -> DIGITS[s - 0x30]
        in 0xffbe..0xffc9 -> FUNCTION_KEYS[s - 0xffbe] // F1..F12
        in 0xffb0..0xffb9 -> NUMPAD_DIGITS[s - 0xffb0]
        else -> KEYSYMS[s] ?: Key.Unknown
    }
}

/** Whether [keysym] is what a key of the numpad's digits is without Num Lock: KP_Home to KP_Delete. */
internal fun isNumpadNavigation(keysym: Long): Boolean = keysym in 0xff95L..0xff9fL

/** Whether [keysym] is what such a key types: KP_0 to KP_9, KP_Decimal or KP_Separator. */
internal fun isNumpadCharacter(keysym: Long): Boolean = keysym in 0xffb0L..0xffb9L || keysym == 0xffaeL || keysym == 0xffacL

private val KEYSYMS: Map<Int, Key> = mapOf(
    0xff08 to Key.Backspace,
    0xff09 to Key.Tab,
    0xfe20 to Key.Tab, // ISO_Left_Tab (Shift+Tab)
    0xff0d to Key.Enter,
    0xff1b to Key.Escape,
    0xffff to Key.Delete,
    0xff50 to Key.MoveHome,
    0xff51 to Key.DirectionLeft,
    0xff52 to Key.DirectionUp,
    0xff53 to Key.DirectionRight,
    0xff54 to Key.DirectionDown,
    0xff55 to Key.PageUp, // Prior
    0xff56 to Key.PageDown, // Next
    0xff57 to Key.MoveEnd,
    0xff63 to Key.Insert,
    0xff67 to Key.Menu,
    0x1008ff57 to Key.Copy, 0x1008ff58 to Key.Cut, 0x1008ff6d to Key.Paste, // XF86Copy, XF86Cut, XF86Paste
    0xff61 to Key.PrintScreen,
    0xff13 to Key.Break, // Pause
    0xff14 to Key.ScrollLock,
    0xff7f to Key.NumLock,
    0xffe5 to Key.CapsLock,
    0xffe1 to Key.ShiftLeft, 0xffe2 to Key.ShiftRight,
    0xffe3 to Key.CtrlLeft, 0xffe4 to Key.CtrlRight,
    0xffe9 to Key.AltLeft, 0xffea to Key.AltRight,
    0xfe03 to Key.AltRight, // ISO_Level3_Shift (AltGr), as Windows names the same key
    0xffe7 to Key.MetaLeft, 0xffe8 to Key.MetaRight,
    0x20 to Key.Spacebar,
    0x2d to Key.Minus,
    0x3d to Key.Equals,
    0x5b to Key.LeftBracket,
    0x5d to Key.RightBracket,
    0x5c to Key.Backslash,
    0x3b to Key.Semicolon,
    0x27 to Key.Apostrophe,
    0x60 to Key.Grave,
    0x2c to Key.Comma,
    0x2e to Key.Period,
    0x2f to Key.Slash,
    0xffaa to Key.NumPadMultiply, 0xffab to Key.NumPadAdd, 0xffad to Key.NumPadSubtract,
    0xffae to Key.NumPadDot, 0xffac to Key.NumPadComma, 0xffaf to Key.NumPadDivide, 0xff8d to Key.NumPadEnter,
    0xff95 to Key.NumPadMoveHome, 0xff96 to Key.NumPadDirectionLeft, 0xff97 to Key.NumPadDirectionUp,
    0xff98 to Key.NumPadDirectionRight, 0xff99 to Key.NumPadDirectionDown, 0xff9a to Key.NumPadPageUp,
    0xff9b to Key.NumPadPageDown, 0xff9c to Key.NumPadMoveEnd,
    0xff9d to Key.Clear, // KP_Begin: numpad 5 without Num Lock, as Windows names it
    0xff9e to Key.NumPadInsert, 0xff9f to Key.NumPadDelete,
)

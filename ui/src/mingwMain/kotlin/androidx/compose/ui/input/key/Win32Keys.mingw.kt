package androidx.compose.ui.input.key

/**
 * The key a Win32 key message names by its virtual-key code, its scan code and whether it is an extended key (the
 * message's lParam bits 16 to 23 and 24), as one of Compose's [Key] values (their numbers are Compose's own macOS ones,
 * Key.macos.kt, which every native desktop shares).
 */
internal fun keyOfVirtualKey(vk: Int, scanCode: Int, extended: Boolean): Key = when (vk) {
    in 0x41..0x5a -> LETTERS[vk - 0x41]
    in 0x30..0x39 -> DIGITS[vk - 0x30]
    in 0x70..0x7b -> FUNCTION_KEYS[vk - 0x70] // F1..F12
    in 0x60..0x69 -> NUMPAD_DIGITS[vk - 0x60]
    // Without Num Lock the numpad's keys send the navigation keys' codes; the keys beside them are extended.
    0x21 -> if (extended) Key.PageUp else Key.NumPadPageUp
    0x22 -> if (extended) Key.PageDown else Key.NumPadPageDown
    0x23 -> if (extended) Key.MoveEnd else Key.NumPadMoveEnd
    0x24 -> if (extended) Key.MoveHome else Key.NumPadMoveHome
    0x25 -> if (extended) Key.DirectionLeft else Key.NumPadDirectionLeft
    0x26 -> if (extended) Key.DirectionUp else Key.NumPadDirectionUp
    0x27 -> if (extended) Key.DirectionRight else Key.NumPadDirectionRight
    0x28 -> if (extended) Key.DirectionDown else Key.NumPadDirectionDown
    0x2d -> if (extended) Key.Insert else Key.NumPadInsert
    0x2e -> if (extended) Key.Delete else Key.NumPadDelete
    0x0d -> if (extended) Key.NumPadEnter else Key.Enter
    // Shift's two keys differ by scan code alone; Control's and Alt's right ones are extended.
    0x10 -> if (scanCode == RIGHT_SHIFT_SCAN_CODE) Key.ShiftRight else Key.ShiftLeft
    0x11 -> if (extended) Key.CtrlRight else Key.CtrlLeft
    0x12 -> if (extended) Key.AltRight else Key.AltLeft
    else -> VIRTUAL_KEYS[vk] ?: Key.Unknown
}

/** Right Shift's scan code, on every keyboard Windows knows. */
private const val RIGHT_SHIFT_SCAN_CODE = 0x36

private val VIRTUAL_KEYS: Map<Int, Key> = mapOf(
    0x08 to Key.Backspace,
    0x09 to Key.Tab,
    0x0c to Key.Clear, // numpad 5 without Num Lock
    0x13 to Key.Break, // Pause
    0x14 to Key.CapsLock,
    0x1b to Key.Escape,
    0x20 to Key.Spacebar,
    0x2c to Key.PrintScreen,
    0x5b to Key.MetaLeft,
    0x5c to Key.MetaRight,
    0x5d to Key.Menu, // Applications (context menu)
    0x6a to Key.NumPadMultiply,
    0x6b to Key.NumPadAdd,
    0x6c to Key.NumPadComma, // separator
    0x6d to Key.NumPadSubtract,
    0x6e to Key.NumPadDot,
    0x6f to Key.NumPadDivide,
    0x90 to Key.NumLock,
    0x91 to Key.ScrollLock,
    0xba to Key.Semicolon, // OEM 1 on a US keyboard
    0xbb to Key.Equals,
    0xbc to Key.Comma,
    0xbd to Key.Minus,
    0xbe to Key.Period,
    0xbf to Key.Slash, // OEM 2
    0xc0 to Key.Grave, // OEM 3
    0xdb to Key.LeftBracket, // OEM 4
    0xdc to Key.Backslash, // OEM 5
    0xdd to Key.RightBracket, // OEM 6
    0xde to Key.Apostrophe, // OEM 7
)

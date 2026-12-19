package androidx.compose.foundation.text

import androidx.compose.foundation.InternalFoundationApi
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint

/*
 * A key that types a character, as the JVM desktop's KEY_TYPED of a printable character: the native desktops' window
 * hosts send a key down with the character it types; one that is a control character, or pressed with Ctrl or Meta
 * (a shortcut), types none. Alt stays allowed: AltGr types characters with it.
 */
@InternalFoundationApi
actual val KeyEvent.isTypedEvent: Boolean
    get() = type == KeyEventType.KeyDown && utf16CodePoint.isPrintable() && !isMetaPressed && !isCtrlPressed

// java.lang.Character.isISOControl, CHAR_UNDEFINED (0xFFFF) and the Specials block (U+FFF0..U+FFFF), as the JVM's.
private fun Int.isPrintable(): Boolean = this > 0 && this !in 0x00..0x1F && this !in 0x7F..0x9F && this !in 0xFFF0..0xFFFF

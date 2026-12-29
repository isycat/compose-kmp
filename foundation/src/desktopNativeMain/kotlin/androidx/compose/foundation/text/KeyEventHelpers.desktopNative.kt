package androidx.compose.foundation.text

import androidx.compose.ui.input.key.KeyEvent

internal actual fun KeyEvent.cancelsTextSelection(): Boolean = false

/** Only macOS has a palette that programs open, so nothing here, as on the JVM desktop. Upstream's native one is not written, and throws. */
internal actual fun showCharacterPalette() {}

package androidx.compose.ui.input.key

import androidx.compose.ui.input.pointer.isAltGraphPressed

/**
 * Whether AltGr was held as the key went down or up, as the native window read the keyboard: X11's level-3 modifier,
 * Windows' right Alt with the Ctrl the system adds for it. AWT's `isAltGraphDown` on the JVM.
 */
val KeyEvent.isAltGraphPressed: Boolean
    get() = (nativeKeyEvent as? InternalKeyEvent)?.modifiers?.isAltGraphPressed == true

package androidx.compose.foundation.text.selection

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key

/** As the JVM desktop's on Linux and Windows: Ctrl+C or the key named Copy. Upstream's native one is not written, and throws at any key. */
internal actual fun isCopyKeyEvent(keyEvent: KeyEvent): Boolean =
    keyEvent.key == Key.C && keyEvent.isCtrlPressed || keyEvent.key == Key.Copy

/** A desktop has no magnifier. */
internal actual fun Modifier.selectionMagnifier(manager: SelectionManager): Modifier = this

// As upstream's native one: the menu of ContextMenuArea has these.
internal actual fun Modifier.addSelectionContainerTextContextMenuComponents(selectionManager: SelectionManager): Modifier = this

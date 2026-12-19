package androidx.compose.ui.draganddrop

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset

/**
 * Files dragged onto a native desktop window from the system's file manager, as its host reads them: their paths and
 * where the pointer is in the window.
 */
actual class DragAndDropEvent @ExperimentalComposeUiApi constructor(
    @property:ExperimentalComposeUiApi val files: List<String>,
    internal val position: Offset,
)

internal actual val DragAndDropEvent.positionInRoot: Offset
    get() = position

/** What a drag from the window carries: files, by their paths. */
actual class DragAndDropTransferData @ExperimentalComposeUiApi constructor(
    @property:ExperimentalComposeUiApi val files: List<String>,
)

package androidx.compose.ui.draganddrop

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset

/**
 * Files dragged over a native desktop window from the system's file manager, or text from another program, as its host
 * reads them, and what the drop target under the pointer answers. Each move is an event of its own, so a target answers
 * each it hears of, in `onEntered` and `onMoved`; what it leaves as it is means a copy.
 */
actual class DragAndDropEvent @ExperimentalComposeUiApi constructor(
    /** The files' paths, directories among them; empty where [text] is dragged. */
    @property:ExperimentalComposeUiApi val files: List<String>,
    /** Where the pointer is in the window, in device pixels. */
    @property:ExperimentalComposeUiApi val position: Offset,
    /** The text dragged, where no files are. */
    @property:ExperimentalComposeUiApi val text: String? = null,
) {
    /** What letting go here does, which the system shows at the pointer. */
    @ExperimentalComposeUiApi
    var answer: DropAnswer = DropAnswer.Copy

    /** Whether the system draws its own picture of what is dragged over the window, where the window decides that, as on Windows. */
    @ExperimentalComposeUiApi
    var systemPicture: Boolean = true
}

/** What letting go of what is dragged over a window does. */
@ExperimentalComposeUiApi
enum class DropAnswer {
    /** Nothing: the system says it can't be dropped, and no drop follows. */
    None,
    Copy,

    /** A link to it; shown as a copy where the program it comes from allows no link. */
    Link,
}

internal actual val DragAndDropEvent.positionInRoot: Offset
    get() = position

/** What a drag from the window carries: files, by their paths. */
actual class DragAndDropTransferData @ExperimentalComposeUiApi constructor(
    @property:ExperimentalComposeUiApi val files: List<String>,
)

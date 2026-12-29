@file:OptIn(ExperimentalComposeUiApi::class)

package androidx.compose.ui.window

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DropAnswer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.scene.ComposeSceneDragAndDropNode

/**
 * Files or text another program drags over a window, handed to its content's drop targets (Modifier.dragAndDropTarget) as the
 * JVM's window hands AWT's: the system's side calls this with places in the window, in device pixels.
 */
internal class FileDrag(private val content: ComposeSceneDragAndDropNode) {
    /** The files over the window; null while there are none, and where nothing in the window wants them. */
    private var files: List<String>? = null
    private var text: String? = null

    /** Whether the system's own picture of what is dragged shows over the window. */
    var pictured = true
        private set

    /** [paths], or [said] where there are none, came over the window at [at]; what dropping them there would do. */
    fun entered(paths: List<String>, at: Offset, said: String? = null): DropAnswer {
        left()
        text = said?.takeIf { paths.isEmpty() && it.isNotEmpty() }
        val event = DragAndDropEvent(paths, at, text)
        if (paths.isEmpty() && text == null || !content.acceptDragAndDropTransfer(event)) return DropAnswer.None
        files = paths
        content.onStarted(event)
        content.onEntered(event)
        return moved(at)
    }

    /** They are at [at] now; what dropping them there would do. */
    fun moved(at: Offset): DropAnswer {
        val event = DragAndDropEvent(files ?: return DropAnswer.None, at, text)
        content.onMoved(event)
        val taken = content.hasEligibleDropTarget
        pictured = !taken || event.systemPicture
        return if (taken) event.answer else DropAnswer.None
    }

    /** They left the window, or their drag was given up. */
    fun left() {
        val event = DragAndDropEvent(files ?: return, Offset.Zero, text)
        files = null
        pictured = true
        content.onExited(event)
        content.onEnded(event)
    }

    /** They were let go at [at]; what was done with them, nothing where what is there did not take them. */
    fun dropped(at: Offset): DropAnswer {
        val answer = moved(at)
        if (answer == DropAnswer.None) {
            left()
            return DropAnswer.None
        }
        val event = DragAndDropEvent(files ?: return DropAnswer.None, at, text)
        files = null
        pictured = true
        val taken = content.onDrop(event)
        content.onEnded(event)
        return if (taken) answer else DropAnswer.None
    }
}

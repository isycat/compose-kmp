@file:OptIn(ExperimentalComposeUiApi::class)

package androidx.compose.ui.window

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.scene.ComposeSceneDragAndDropNode

/**
 * Files another program drags over a window, handed to its content's drop targets (Modifier.dragAndDropTarget) as the
 * JVM's window hands AWT's: the system's side calls this with places in the window, in device pixels.
 */
internal class FileDrag(private val content: ComposeSceneDragAndDropNode) {
    /** The files over the window; null while there are none, and where nothing in the window wants them. */
    private var files: List<String>? = null

    /** [paths] came over the window at [at]; whether they could be dropped there. */
    fun entered(paths: List<String>, at: Offset): Boolean {
        left()
        val event = DragAndDropEvent(paths, at)
        if (paths.isEmpty() || !content.acceptDragAndDropTransfer(event)) return false
        files = paths
        content.onStarted(event)
        content.onEntered(event)
        return moved(at)
    }

    /** They are at [at] now; whether they could be dropped there. */
    fun moved(at: Offset): Boolean {
        content.onMoved(DragAndDropEvent(files ?: return false, at))
        return content.hasEligibleDropTarget
    }

    /** They left the window, or their drag was given up. */
    fun left() {
        val event = DragAndDropEvent(files ?: return, Offset.Zero)
        files = null
        content.onExited(event)
        content.onEnded(event)
    }

    /** They were let go at [at]; whether what is there took them. */
    fun dropped(at: Offset): Boolean {
        if (!moved(at)) {
            left()
            return false
        }
        val event = DragAndDropEvent(files ?: return false, at)
        files = null
        val taken = content.onDrop(event)
        content.onEnded(event)
        return taken
    }
}

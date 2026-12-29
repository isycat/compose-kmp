@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package androidx.compose.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTargetModifierNode
import androidx.compose.ui.draganddrop.DropAnswer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.SingleComposeSceneRenderingScope
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Files dragged over a window 300 wide: its left third takes them, its right third refuses what it is given, its middle wants none. */
class FileDragTest {
    private val said = ArrayList<String>()
    private val files = listOf("/a b.txt", "/é.txt")

    @Test
    fun filesAreDroppedWhereTheyAreLetGo() = window { drag ->
        assertEquals(DropAnswer.None, drag.entered(files, Offset(150f, 10f)), "nothing in the middle wants them")
        assertEquals(DropAnswer.Copy, drag.moved(Offset(50f, 10f)))
        assertEquals(DropAnswer.Copy, drag.dropped(Offset(60f, 20f)))
        assertEquals(listOf("left started", "right started", "left entered", "left dropped $files", "left ended", "right ended"), said)
    }

    @Test
    fun aPlaceThatWantsNoneGetsNone() = window { drag ->
        assertEquals(DropAnswer.Copy, drag.entered(files, Offset(50f, 10f)))
        assertEquals(DropAnswer.None, drag.moved(Offset(150f, 10f)))
        assertEquals(DropAnswer.None, drag.dropped(Offset(150f, 10f)))
        assertEquals(listOf("left started", "right started", "left entered", "left exited", "left ended", "right ended"), said)
    }

    @Test
    fun whatRefusesTheFilesIsSaidToHaveNotTakenThem() = window { drag ->
        assertEquals(DropAnswer.Copy, drag.entered(files, Offset(250f, 10f)))
        assertEquals(DropAnswer.None, drag.dropped(Offset(250f, 10f)))
    }

    @Test
    fun aDragThatLeavesCanComeBack() = window { drag ->
        drag.entered(files, Offset(50f, 10f))
        drag.left()
        drag.left()
        assertEquals(DropAnswer.None, drag.moved(Offset(50f, 10f)), "it is over")
        assertEquals(listOf("left started", "right started", "left entered", "left exited", "left ended", "right ended"), said)
        said.clear()
        assertEquals(DropAnswer.Copy, drag.entered(listOf("/other"), Offset(50f, 10f)))
        assertEquals(DropAnswer.Copy, drag.dropped(Offset(50f, 10f)))
        assertTrue("left dropped [/other]" in said)
    }

    @Test
    fun aDragOfNoFilesIsNone() = window { drag ->
        assertEquals(DropAnswer.None, drag.entered(emptyList(), Offset(50f, 10f)))
        assertEquals(DropAnswer.None, drag.dropped(Offset(50f, 10f)))
        assertEquals(emptyList(), said)
    }

    @Test
    fun whatIsUnderThePointerAnswersEachMove() = window { drag ->
        answers = { if (it.position.y < 50f) DropAnswer.Link else DropAnswer.None }
        assertEquals(DropAnswer.Link, drag.entered(files, Offset(50f, 10f)))
        assertFalse(drag.pictured)
        assertEquals(DropAnswer.None, drag.moved(Offset(50f, 60f)))
        assertEquals(DropAnswer.None, drag.dropped(Offset(50f, 60f)), "what it answers no to is not dropped")
        assertFalse(said.any { "dropped" in it })
        assertTrue(drag.pictured, "the next drag has its picture")
        drag.entered(files, Offset(50f, 10f))
        assertEquals(DropAnswer.Link, drag.dropped(Offset(50f, 10f)))
    }

    @Test
    fun textIsDraggedWhereThereAreNoFiles() = window { drag ->
        assertEquals(DropAnswer.Copy, drag.entered(emptyList(), Offset(50f, 10f), "words"))
        assertEquals(DropAnswer.Copy, drag.dropped(Offset(50f, 10f)))
        assertTrue("left dropped [] words" in said, "$said")
    }

    private var answers: ((DragAndDropEvent) -> DropAnswer)? = null

    private fun window(test: (FileDrag) -> Unit) {
        registerSkikoComposeImplementation()
        val recomposer = FrameRecomposer(Dispatchers.Unconfined) {}
        val rendering = SingleComposeSceneRenderingScope {}
        val scene = CanvasLayersComposeScene(
            frameRecomposer = recomposer,
            platformContext = PlatformContext.Empty(),
            invalidateLayout = rendering::onSceneInvalidation,
            invalidateDraw = rendering::onSceneInvalidation,
        )
        val bitmap = Bitmap()
        try {
            scene.size = IntSize(300, 100)
            scene.setContent { Thirds() }
            bitmap.allocN32Pixels(300, 100)
            with(rendering) { scene.render(recomposer, Canvas(bitmap).asComposeCanvas(), 0L) }
            test(FileDrag(scene.rootDragAndDropNode))
        } finally {
            scene.close()
            recomposer.close()
            bitmap.close()
        }
    }

    @Composable
    private fun Thirds() = Layout(
        content = {
            for (modifier in listOf(Target("left", takes = true), Modifier, Target("right", takes = false))) {
                Layout(modifier = modifier) { _, constraints -> layout(constraints.maxWidth, constraints.maxHeight) {} }
            }
        },
    ) { measurables, _ ->
        val thirds = measurables.map { it.measure(androidx.compose.ui.unit.Constraints.fixed(100, 100)) }
        layout(300, 100) { thirds.forEachIndexed { i, third -> third.place(i * 100, 0) } }
    }

    private inner class Target(private val name: String, private val takes: Boolean) : ModifierNodeElement<Node>() {
        override fun create() = Node(object : DragAndDropTarget {
            override fun onStarted(event: DragAndDropEvent) { said += "$name started" }
            override fun onEntered(event: DragAndDropEvent) { said += "$name entered"; answer(event) }
            override fun onMoved(event: DragAndDropEvent) = answer(event)
            override fun onExited(event: DragAndDropEvent) { said += "$name exited" }
            override fun onEnded(event: DragAndDropEvent) { said += "$name ended" }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                said += "$name dropped ${event.files}" + event.text?.let { " $it" }.orEmpty()
                return takes
            }
        })

        private fun answer(event: DragAndDropEvent) {
            answers?.let { event.answer = it(event); event.systemPicture = false }
        }

        override fun update(node: Node) = Unit
        override fun equals(other: Any?) = this === other
        override fun hashCode() = name.hashCode()
    }

    private class Node(target: DragAndDropTarget) : DelegatingNode() {
        init {
            delegate(DragAndDropTargetModifierNode({ true }, target))
        }
    }
}

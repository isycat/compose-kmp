@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package androidx.compose.foundation.text

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.DesktopNativeClipboard
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.platform.systemClipboard
import androidx.compose.ui.platform.systemUriOpener
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.SingleComposeSceneRenderingScope
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Keys and clicks on text that can be selected, and on its links. */
class SelectableTextTest {
    private object Copied : DesktopNativeClipboard {
        var text: String? = null
        override fun text() = text
        override fun setText(text: String?) { this.text = text }
    }

    @Test
    fun aKeyThatCopiesNothingIsLeftToOthers() = scene({ SelectionContainer { BasicText("words") } }) {
        click()
        for (key in listOf(Key.A, Key.C, Key.Spacebar, Key.Escape, Key.CtrlLeft, Key.Unknown)) assertFalse(press(key), "$key")
        assertFalse(press(Key.A, ctrl = true))
        assertEquals(null, Copied.text)
    }

    @Test
    fun ctrlCCopiesWhatIsSelected() = scene({ SelectionContainer { BasicText("words more") } }) {
        doubleClick()
        assertFalse(press(Key.C))
        assertEquals(null, Copied.text, "C alone copies nothing")
        assertFalse(press(Key.C, meta = true))
        assertEquals(null, Copied.text, "nor does the Windows key's")
        assertTrue(press(Key.C, ctrl = true))
        assertEquals("words", Copied.text)
    }

    @Test
    fun theCopyKeyCopiesWhatIsSelected() = scene({ SelectionContainer { BasicText("words more") } }) {
        doubleClick()
        assertTrue(press(Key.Copy))
        assertEquals("words", Copied.text)
    }

    @Test
    fun aLinkNothingOpensIsNoFault() {
        val link = buildAnnotatedString { withLink(LinkAnnotation.Url("https://example.com")) { append("words") } }
        scene({ BasicText(link) }) { click() }
        val opened = ArrayList<String>()
        systemUriOpener = { opened += it }
        try {
            scene({ BasicText(link) }) { click() }
        } finally {
            systemUriOpener = null
        }
        assertEquals(listOf("https://example.com"), opened)
    }

    private class Input(private val scene: ComposeScene, private val render: () -> Unit) {
        private var time = 1_000L

        fun click() {
            val at = Offset(10f, 8f)
            pointer(PointerEventType.Move, at, false)
            pointer(PointerEventType.Press, at, true)
            pointer(PointerEventType.Release, at, false)
            render()
        }

        fun doubleClick() { click(); click() }

        private fun pointer(type: PointerEventType, at: Offset, pressed: Boolean) {
            time += 20
            val button = if (type == PointerEventType.Move) null else PointerButton.Primary
            scene.sendPointerEvent(type, at, timeMillis = time, buttons = PointerButtons(isPrimaryPressed = pressed), button = button)
        }

        /** Whether the press was used. */
        fun press(key: Key, ctrl: Boolean = false, meta: Boolean = false): Boolean {
            fun send(type: KeyEventType) = scene.sendKeyEvent(KeyEvent(key, type, isCtrlPressed = ctrl, isMetaPressed = meta, nativeEvent = this))
            return send(KeyEventType.KeyDown).also { send(KeyEventType.KeyUp); render() }
        }
    }

    private fun scene(content: @Composable () -> Unit, test: Input.() -> Unit) {
        registerSkikoComposeImplementation()
        val before = systemClipboard
        Copied.text = null
        systemClipboard = Copied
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
            bitmap.allocN32Pixels(300, 100)
            var frame = 0L
            val render = { with(rendering) { scene.render(recomposer, Canvas(bitmap).asComposeCanvas(), 16_000_000L * frame++) } }
            scene.setContent(content = content)
            render()
            Input(scene, render).test()
        } finally {
            scene.close()
            recomposer.close()
            bitmap.close()
            systemClipboard = before
        }
    }
}

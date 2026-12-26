package androidx.compose.ui.platform

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.text.AnnotatedString

/**
 * The system's clipboard as a native desktop window's host reaches it (an X11 or Wayland selection, the Windows
 * clipboard): plain text, as the JVM desktop's clipboard holds for Compose's text, files and a picture. The host gives it ([systemClipboard])
 * before its window first composes; without one, nothing is copied or pasted.
 */
interface DesktopNativeClipboard {
    fun text(): String?

    fun setText(text: String?)

    /**
     * The files a file manager copied (Windows' CF_HDROP, X11's `text/uri-list`), by their paths, in the order copied; empty
     * where the clipboard holds none. A program with no file list leaves it so.
     */
    fun files(): List<String> = emptyList()

    /** Puts [paths] on the clipboard as a file list, as a file manager copies files, which replaces what it held. */
    fun setFiles(paths: List<String>) {}

    /**
     * Puts [paths] on the clipboard as a file list and [text] beside them, what a program that takes no files pastes (a text
     * field); null puts the files alone. A clipboard that holds one of the two at a time keeps the files.
     */
    fun setFiles(paths: List<String>, text: String?) = setFiles(paths)

    /**
     * The picture a program copied, as a PNG file's bytes: X11's `image/png`, Windows' "PNG" or else its bitmap (CF_DIBV5,
     * which Windows makes of every bitmap copied) made into one. Null where the clipboard holds none; a copied file that is a
     * picture is one of the [files].
     */
    fun picture(): ByteArray? = null
}

/** The clipboard the window's host gives ([DesktopNativeClipboard]). */
var systemClipboard: DesktopNativeClipboard? = null

// What nativeClipboard gives: the host's DesktopNativeClipboard.
actual typealias NativeClipboard = Any

private object NoClipboard : DesktopNativeClipboard {
    override fun text(): String? = null

    override fun setText(text: String?) {}
}

@Suppress("DEPRECATION")
private class DesktopNativeClipboardManager : ClipboardManager {
    override fun getText(): AnnotatedString? = systemClipboard?.text()?.let { AnnotatedString(it) }

    override fun setText(annotatedString: AnnotatedString) {
        systemClipboard?.setText(annotatedString.text)
    }

    override fun hasText(): Boolean = !systemClipboard?.text().isNullOrEmpty()

    override fun getClip(): ClipEntry? = null

    @Suppress("GetterSetterNames")
    override fun setClip(clipEntry: ClipEntry?) = Unit
}

/**
 * The clipboard as Compose's text reads it: the system's plain text, and while that is still what this program copied,
 * the styled text it copied, as the JVM desktop keeps its own transferable while it owns the clipboard.
 */
private class DesktopNativePlatformClipboard : Clipboard {
    private var copied: ClipEntry? = null

    override suspend fun getClipEntry(): ClipEntry? {
        val text = systemClipboard?.text()?.takeIf { it.isNotEmpty() } ?: return null
        return copied?.takeIf { it.getPlainText() == text } ?: ClipEntry.withPlainText(text)
    }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        copied = clipEntry
        systemClipboard?.setText(clipEntry?.getPlainText())
    }

    override val nativeClipboard: NativeClipboard
        get() = systemClipboard ?: NoClipboard
}

@Suppress("DEPRECATION")
internal actual fun createPlatformClipboardManager(): ClipboardManager = DesktopNativeClipboardManager()

internal actual fun createPlatformClipboard(): Clipboard = DesktopNativePlatformClipboard()

actual class ClipEntry internal constructor(private val plainText: String?, private val styled: AnnotatedString? = null) {
    actual val clipMetadata: ClipMetadata
        get() = throw UnsupportedOperationException("a native desktop's clip entry holds plain text alone: getPlainText()")

    @ExperimentalComposeUiApi
    fun getPlainText(): String? = plainText

    /** The styled text copied, where this program copied it ([withAnnotatedString]). */
    @InternalComposeUiApi
    fun getAnnotatedString(): AnnotatedString? = styled

    companion object {
        @ExperimentalComposeUiApi
        fun withPlainText(text: String): ClipEntry = ClipEntry(text)

        @InternalComposeUiApi
        fun withAnnotatedString(text: AnnotatedString): ClipEntry = ClipEntry(text.text, text)
    }
}

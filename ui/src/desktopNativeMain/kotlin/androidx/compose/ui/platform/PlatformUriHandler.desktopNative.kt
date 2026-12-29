package androidx.compose.ui.platform

/**
 * Opens a link in the person's browser as the native desktop window's host does it (toolkit.shell.Outside, xdg-open,
 * ShellExecute). Without one, `openUri` throws what [UriHandler] says of a link that can't be opened, and a click on a link in a text does nothing.
 */
var systemUriOpener: ((String) -> Unit)? = null

private class DesktopNativeUriHandler : UriHandler {
    override fun openUri(uri: String) {
        val open = systemUriOpener ?: throw IllegalArgumentException("this window's host opens no links")
        open(uri)
    }
}

internal actual fun createPlatformUriHandler(): UriHandler = DesktopNativeUriHandler()

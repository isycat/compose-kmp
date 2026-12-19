package androidx.compose.ui.platform

/**
 * Opens a link in the person's browser as the native desktop window's host does it (toolkit.shell.Outside, xdg-open,
 * ShellExecute); without one, as the JVM desktop where its system cannot browse, a link cannot be opened.
 */
var systemUriOpener: ((String) -> Unit)? = null

private class DesktopNativeUriHandler : UriHandler {
    override fun openUri(uri: String) {
        val open = systemUriOpener ?: throw UnsupportedOperationException("this window's host opens no links")
        open(uri)
    }
}

internal actual fun createPlatformUriHandler(): UriHandler = DesktopNativeUriHandler()

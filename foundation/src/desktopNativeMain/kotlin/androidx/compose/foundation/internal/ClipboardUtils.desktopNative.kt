@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package androidx.compose.foundation.internal

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.systemClipboard
import androidx.compose.ui.text.AnnotatedString

// As the JVM desktop's: plain text through the system's clipboard, the styled text kept while it is what was copied.

internal actual suspend fun ClipEntry.readText(): String? = getPlainText()

internal actual suspend fun ClipEntry.readAnnotatedString(): AnnotatedString? = getAnnotatedString() ?: getPlainText()?.let { AnnotatedString(it) }

internal actual fun AnnotatedString?.toClipEntry(): ClipEntry? = this?.let(ClipEntry::withAnnotatedString)

internal actual fun ClipEntry?.hasText(): Boolean = this?.getPlainText() != null

internal actual fun Clipboard.isReadSupported(): Boolean = true

internal actual fun Clipboard.isWriteSupported(): Boolean = true

/** Whether the system's clipboard holds text now, asked at once, as the context menu asks. */
internal fun Clipboard.nativeClipboardHasText(): Boolean = !systemClipboard?.text().isNullOrEmpty()

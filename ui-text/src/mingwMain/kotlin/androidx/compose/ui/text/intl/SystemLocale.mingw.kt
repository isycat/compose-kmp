package androidx.compose.ui.text.intl

import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.windows.GetUserDefaultLocaleName
import platform.windows.WCHARVar

// The person's locale as Windows names it ("en-US", already a language tag); "en" where it names none.
internal actual fun systemLanguageTag(): String = memScoped {
    val buffer = allocArray<WCHARVar>(LOCALE_NAME_MAX_LENGTH)
    if (GetUserDefaultLocaleName(buffer, LOCALE_NAME_MAX_LENGTH) > 0) buffer.toKString().takeIf { it.isNotEmpty() } ?: "en" else "en"
}

private const val LOCALE_NAME_MAX_LENGTH = 85

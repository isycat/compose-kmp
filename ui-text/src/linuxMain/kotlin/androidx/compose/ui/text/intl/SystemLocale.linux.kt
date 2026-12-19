package androidx.compose.ui.text.intl

import kotlinx.cinterop.toKString
import platform.posix.getenv

// As the JVM reads it on Linux: LC_ALL, else LC_CTYPE's companion LANG ("en_US.UTF-8"), its codeset and modifier left off.
internal actual fun systemLanguageTag(): String {
    val name = sequenceOf("LC_ALL", "LC_MESSAGES", "LANG").mapNotNull { getenv(it)?.toKString()?.takeIf(String::isNotEmpty) }.firstOrNull()
        ?.substringBefore('.')?.substringBefore('@')
    return if (name == null || name == "C" || name == "POSIX") "en" else name.replace('_', '-')
}

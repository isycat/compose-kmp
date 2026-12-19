package androidx.compose.ui.text.intl

import androidx.compose.runtime.Immutable

/*
 * A locale on the native desktops, as the JVM desktop's java.util.Locale reads: language, script and region from a BCP 47
 * tag, the person's own from the system (systemLanguageTag, each system's).
 */

internal actual fun createPlatformLocaleDelegate(): PlatformLocaleDelegate = object : PlatformLocaleDelegate {
    override val current: LocaleList
        get() = LocaleList(listOf(Locale(systemLanguageTag())))
}

/** The person's language as the system names it, as a BCP 47 tag ("en-US"); "en" where it names none. */
internal expect fun systemLanguageTag(): String

@Immutable
actual class Locale actual constructor(languageTag: String) {
    private val parts = languageTag.replace('_', '-').split('-').filter { it.isNotEmpty() }

    actual val language: String = parts.firstOrNull()?.lowercase().orEmpty()

    actual val script: String = parts.drop(1).firstOrNull { it.length == 4 && it.all(Char::isLetter) }?.let { it.lowercase().replaceFirstChar(Char::uppercaseChar) }.orEmpty()

    actual val region: String = parts.drop(1).firstOrNull { (it.length == 2 && it.all(Char::isLetter)) || (it.length == 3 && it.all(Char::isDigit)) }?.uppercase().orEmpty()

    private val tag: String = listOf(language.ifEmpty { "und" }, script, region).filter { it.isNotEmpty() }.joinToString("-")

    actual fun toLanguageTag(): String = tag

    actual override operator fun equals(other: Any?): Boolean = other is Locale && other.tag == tag

    actual override fun hashCode(): Int = tag.hashCode()

    actual override fun toString(): String = tag

    actual companion object {
        actual val current: Locale
            get() = platformLocaleDelegate.current[0]
    }
}

// The languages the JVM desktop writes right to left (java.awt.ComponentOrientation.getOrientation).
private val RIGHT_TO_LEFT = setOf("ar", "fa", "he", "iw", "ji", "ur", "yi")

actual fun Locale.isRtl(): Boolean = language in RIGHT_TO_LEFT

package androidx.compose.ui.text.platform

import androidx.compose.ui.text.PlatformStringDelegate
import androidx.compose.ui.text.intl.Locale

/**
 * Case as the JVM desktop's String.uppercase(Locale) changes it: Unicode's, with Turkish and Azeri dotted and dotless i
 * (the JDK's locale-sensitive special casing).
 */
internal class DesktopNativeStringDelegate : PlatformStringDelegate {
    override fun toUpperCase(string: String, locale: Locale): String =
        if (locale.dotsI) string.replace('i', 'İ').uppercase() else string.uppercase()

    override fun toLowerCase(string: String, locale: Locale): String =
        if (locale.dotsI) string.replace("İ", "i").replace('I', 'ı').replace('İ', 'i').lowercase() else string.lowercase()

    override fun capitalize(string: String, locale: Locale): String =
        string.replaceFirstChar { if (it.isLowerCase()) (if (locale.dotsI && it == 'i') "İ" else it.titlecase()) else it.toString() }

    override fun decapitalize(string: String, locale: Locale): String =
        string.replaceFirstChar { toLowerCase(it.toString(), locale) }

    private val Locale.dotsI: Boolean get() = language == "tr" || language == "az"
}

internal actual fun ActualStringDelegate(): PlatformStringDelegate = DesktopNativeStringDelegate()

@file:OptIn(ExperimentalNativeApi::class, ExperimentalTextApi::class)

package androidx.compose.ui.text.platform

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.util.fastFirstOrNull
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontSlant
import org.jetbrains.skia.FontStyle as SkFontStyle
import org.jetbrains.skia.FontWeight
import org.jetbrains.skia.FontWidth
import org.jetbrains.skia.Typeface as SkTypeface

/** Compose's own but for [ReadFonts]: a font file that several weights and widths are made of is read once. */
internal actual fun loadTypeface(font: Font): SkTypeface = when (font) {
    is LoadedFont -> ReadFonts.of(font.data)
    is SystemFont -> FontMgr.default.legacyMakeTypeface(font.identity, font.skFontStyle) ?: error("loadTypeface legacyMakeTypeface failed")
    else -> throw IllegalArgumentException("Unsupported font type: $font")
}.cloneWithVariationSettings((font as PlatformFont).variationSettings)

/**
 * The fonts read from bytes, each for as long as its bytes are held. Windows takes about 2 ms to read one, and a window's
 * first frame has a variable font in some ten weights and widths, each of which is a tenth of a millisecond more.
 */
internal object ReadFonts {
    private class Read(bytes: ByteArray, val typeface: SkTypeface) {
        val bytes = WeakReference(bytes)
    }

    private val lock = SynchronizedObject()
    private val read = ArrayList<Read>()

    fun of(bytes: ByteArray): SkTypeface = synchronized(lock) {
        read.fastFirstOrNull { it.bytes.get() === bytes }?.let { return it.typeface }
        read.removeAll { it.bytes.get() == null }
        val typeface = FontMgr.default.makeFromData(Data.makeFromBytes(bytes)) ?: error("loadTypeface makeFromData failed")
        typeface.also { read += Read(bytes, it) }
    }
}

private val Font.skFontStyle: SkFontStyle
    get() = SkFontStyle(
        weight = FontWeight(weight.weight),
        width = FontWidth.NORMAL,
        slant = if (style == FontStyle.Italic) FontSlant.ITALIC else FontSlant.UPRIGHT,
    )

internal actual fun currentPlatform(): Platform = when (kotlin.native.Platform.osFamily) {
    OsFamily.LINUX -> Platform.Linux
    OsFamily.WINDOWS -> Platform.Windows
    else -> Platform.Unknown
}

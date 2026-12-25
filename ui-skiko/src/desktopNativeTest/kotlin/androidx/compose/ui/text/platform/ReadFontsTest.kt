@file:OptIn(ExperimentalForeignApi::class)

package androidx.compose.ui.text.platform

import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread

class ReadFontsTest {
    /** Any font the system has, as a program holds one: its bytes. */
    private val bytes: ByteArray = systemFont()

    @Test
    fun oneFileIsReadOnceForAllItsWeights() {
        assertSame(ReadFonts.of(bytes), ReadFonts.of(bytes))
        // Without axes of its own set, a weight is the file as it was read.
        fun font(weight: FontWeight) = Font("one", bytes, weight, variationSettings = FontVariation.Settings())
        assertSame(loadTypeface(font(FontWeight.Normal)), loadTypeface(font(FontWeight.Bold)))
    }

    @Test
    fun bytesOfTheirOwnAreAFontOfTheirOwn() {
        val copy = bytes.copyOf()
        assertNotSame(ReadFonts.of(bytes), ReadFonts.of(copy))
        assertEquals(ReadFonts.of(bytes).familyName, ReadFonts.of(copy).familyName)
    }
}

private fun systemFont(): ByteArray {
    val file = FILES.firstNotNullOfOrNull { fopen(it, "rb") } ?: error("none of the fonts $FILES is here")
    var bytes = ByteArray(0)
    val part = ByteArray(1 shl 16)
    while (true) {
        val got = part.usePinned { fread(it.addressOf(0), 1u, part.size.toULong(), file) }.toInt()
        if (got == 0) break
        bytes += part.copyOf(got)
    }
    fclose(file)
    return bytes
}

private val FILES = listOf(
    "C:\\Windows\\Fonts\\arial.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
    "/usr/share/fonts/truetype/lato/Lato-Regular.ttf",
)

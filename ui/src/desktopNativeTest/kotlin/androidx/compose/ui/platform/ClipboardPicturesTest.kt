package androidx.compose.ui.platform

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What a system's clipboard holds of a copied picture, made into a PNG file. */
class ClipboardPicturesTest {
    // Two wide, two high: red and green over blue and white.
    private val opaque = listOf(0xffff0000, 0xff00ff00, 0xff0000ff, 0xffffffff).map { it.toInt() }

    @Test
    fun aPngIsKeptWithoutWhatFollowsIt() {
        val png = assertNotNull(ClipboardPictures.pngOfDib(dib(opaque)))
        assertContentEquals(png, ClipboardPictures.png(png))
        assertContentEquals(png, ClipboardPictures.png(png + ByteArray(13)))
    }

    @Test
    fun noPngAndOneCutShortAreNone() {
        val png = assertNotNull(ClipboardPictures.pngOfDib(dib(opaque)))
        for (size in listOf(0, 7, 8, 30, png.size - 1)) assertNull(ClipboardPictures.png(png.copyOf(size)), "$size bytes of it")
        assertNull(ClipboardPictures.png("<html>".encodeToByteArray()))
    }

    @Test
    fun everyBitmapGivesItsPixels() {
        assertEquals(opaque, pixels(dib(opaque)), "a header of its own masks")
        assertEquals(opaque, pixels(dib(opaque, masksAgain = true)), "the masks once more behind the header")
        assertEquals(opaque, pixels(dib(opaque, header = 40)), "the first header, its masks behind it")
        assertEquals(opaque, pixels(dib(opaque, header = 40, compression = 0)), "the first header, no masks")
        assertEquals(opaque, pixels(dib(opaque, compression = 0)), "a later header, no masks")
        assertEquals(opaque, pixels(dib(opaque, topDown = true)), "the rows from the top")
        assertEquals(opaque, pixels(dib(opaque) + ByteArray(40) { 1 }), "a colour profile behind the pixels")
    }

    @Test
    fun aBitmapsTransparencyIsKeptAndOneOfNoneIsOpaque() {
        val halfClear = listOf(0xffff0000, 0x00000000, 0xff0000ff, 0xffffffff).map { it.toInt() }
        assertEquals(halfClear, pixels(dib(halfClear)))
        assertEquals(opaque, pixels(dib(opaque.map { it and 0xffffff })), "alpha 0 everywhere")
        assertEquals(opaque, pixels(dib(opaque.map { it and 0xffffff }) + ByteArray(40) { -1 }), "alpha 0 everywhere, and a profile")
    }

    @Test
    fun whatIsNoBitmapIsNone() {
        assertNull(ClipboardPictures.pngOfDib(ByteArray(0)))
        assertNull(ClipboardPictures.pngOfDib(ByteArray(200)))
        assertNull(ClipboardPictures.pngOfDib(ByteArray(200) { -1 }))
        assertNull(ClipboardPictures.pngOfDib(dib(opaque).copyOf(124)), "a header alone")
    }

    private fun pixels(dib: ByteArray): List<Int> {
        val bitmap = Bitmap.makeFromImage(Image.makeFromEncoded(assertNotNull(ClipboardPictures.pngOfDib(dib))))
        return (0 until bitmap.height).flatMap { y -> (0 until bitmap.width).map { x -> bitmap.getColor(x, y) } }
    }

    /** A bitmap two wide of [argb], 32 bits a pixel. */
    private fun dib(argb: List<Int>, header: Int = 124, compression: Int = 3, masksAgain: Boolean = false, topDown: Boolean = false): ByteArray {
        val masks = listOf(0xff0000, 0xff00, 0xff)
        val words = IntArray(header / 4)
        words[0] = header
        words[1] = 2
        words[2] = if (topDown) -argb.size / 2 else argb.size / 2
        words[3] = 1 or (32 shl 16)
        words[4] = compression
        if (header > 40) {
            masks.forEachIndexed { i, mask -> words[10 + i] = mask }
            words[13] = 0xff shl 24
        }
        val behind = if (masksAgain || header == 40 && compression == 3) masks else emptyList()
        val rows = argb.chunked(2).let { if (topDown) it else it.reversed() }.flatten()
        return (words.toList() + behind + rows).flatMap { word -> (0 until 4).map { (word ushr (8 * it)).toByte() } }.toByteArray()
    }
}

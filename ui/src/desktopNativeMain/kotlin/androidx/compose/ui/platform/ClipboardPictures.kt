package androidx.compose.ui.platform

import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.impl.use

/** Pictures as the systems' clipboards hold them, made into PNG files. */
internal object ClipboardPictures {
    private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

    /**
     * The PNG file [bytes] begin with, without what follows its last chunk (Windows gives a clipboard's memory rounded up);
     * null where they are no PNG or one cut short.
     */
    fun png(bytes: ByteArray): ByteArray? {
        if (bytes.size < pngSignature.size || pngSignature.indices.any { bytes[it] != pngSignature[it] }) return null
        var at = pngSignature.size
        // Each chunk: its data's length, its name, the data, a checksum.
        while (at + 12L <= bytes.size) {
            val length = bytes.bigEndian(at)
            if (length < 0 || at + 12L + length > bytes.size) return null
            val last = bytes.bigEndian(at + 4) == IEND
            at += 12 + length
            if (last) return if (at == bytes.size) bytes else bytes.copyOf(at)
        }
        return null
    }

    /**
     * The picture of a device-independent bitmap ([dib]: a BITMAPINFOHEADER or a later header, its masks or colours, its
     * pixels; CF_DIB, CF_DIBV5) as a PNG file; null where it is none that can be read.
     */
    fun pngOfDib(dib: ByteArray): ByteArray? {
        if (dib.size < INFO_HEADER) return null
        val header = dib.littleEndian(0)
        if (header < INFO_HEADER || header > dib.size) return null
        val bits = dib.littleEndian(12) ushr 16
        val compression = dib.littleEndian(16)
        val colors = dib.littleEndian(32)
        if (colors < 0 || bits <= 8 && colors > 256) return null

        val masks = when {
            // The masks are the later headers' own, yet some programs write them once more behind the header.
            header > INFO_HEADER -> if (compression == BITFIELDS && dib.repeatsMasks(header)) 12 else 0
            compression == BITFIELDS -> 12
            compression == ALPHA_BITFIELDS -> 16
            else -> 0
        }
        val palette = (if (colors == 0 && bits <= 8) 1 shl bits else colors).toLong() * 4
        val pixels = header.toLong() + masks + palette
        if (pixels >= dib.size) return null

        val file = ByteArray(FILE_HEADER + dib.size)
        file[0] = 'B'.code.toByte()
        file[1] = 'M'.code.toByte()
        file.putLittleEndian(2, file.size)
        file.putLittleEndian(10, FILE_HEADER + pixels.toInt())
        dib.copyInto(file, FILE_HEADER)
        // Programs that know nothing of transparency leave every pixel's alpha 0, which is meant as a picture without any.
        if (bits == 32 && header >= ALPHA_MASK + 4 && dib.isClear(pixels.toInt())) file.putLittleEndian(FILE_HEADER + ALPHA_MASK, 0)
        return runCatching {
            Image.makeFromEncoded(file).use { image -> image.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes } }
        }.getOrNull()
    }

    private fun ByteArray.repeatsMasks(header: Int): Boolean =
        size >= header + 12 && (0 until 12 step 4).all { littleEndian(header + it) == littleEndian(INFO_HEADER + it) }

    /** Whether every pixel of 32 bits from [pixels] on has an alpha of 0 by the header's mask. */
    private fun ByteArray.isClear(pixels: Int): Boolean {
        val mask = littleEndian(ALPHA_MASK)
        if (mask == 0) return false
        // As many as the picture has: what follows them (a colour profile) is no pixel.
        val count = littleEndian(4).toLong() * littleEndian(8).toLong().let { if (it < 0) -it else it }
        val end = minOf(size.toLong(), pixels + count * 4)
        var at = pixels
        while (at + 4 <= end) {
            if (littleEndian(at) and mask != 0) return false
            at += 4
        }
        return true
    }

    private fun ByteArray.littleEndian(at: Int): Int =
        (this[at].toInt() and 0xff) or ((this[at + 1].toInt() and 0xff) shl 8) or
            ((this[at + 2].toInt() and 0xff) shl 16) or ((this[at + 3].toInt() and 0xff) shl 24)

    private fun ByteArray.bigEndian(at: Int): Int = littleEndian(at).let {
        (it shl 24) or ((it and 0xff00) shl 8) or ((it ushr 8) and 0xff00) or (it ushr 24)
    }

    private fun ByteArray.putLittleEndian(at: Int, value: Int) {
        for (i in 0 until 4) this[at + i] = (value ushr (8 * i)).toByte()
    }

    private const val IEND = 0x49454e44

    // Sizes and places in a BMP file: its own header, a BITMAPINFOHEADER, the later headers' alpha mask.
    private const val FILE_HEADER = 14
    private const val INFO_HEADER = 40
    private const val ALPHA_MASK = 52

    private const val BITFIELDS = 3
    private const val ALPHA_BITFIELDS = 6
}

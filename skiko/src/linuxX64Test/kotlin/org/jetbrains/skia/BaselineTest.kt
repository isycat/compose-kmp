package org.jetbrains.skia

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlinx.cinterop.toKString
import platform.posix.getenv

/** What Skia draws with SKIKO_CPU=baseline, which the tests run with (build.gradle.kts): the same on every processor. */
class BaselineTest {
    /** 32 lines of a colour each, drawn [scale] as large from [top] on by the nearest of them: which one each row shows. */
    private fun rows(scale: Float, top: Float = 0f): List<Int> {
        val lines = Bitmap().apply { allocN32Pixels(4, 32) }
        lines.installPixels(ByteArray(4 * 32 * 4) { i -> if (i % 4 == 3) -1 else (i / 16).toByte() })
        val drawn = Bitmap().apply { allocN32Pixels(4, 96); erase(0) }
        Canvas(drawn).drawImageRect(Image.makeFromBitmap(lines), Rect.makeWH(4f, 32f), Rect.makeXYWH(0f, top, 4f, 32 * scale), SamplingMode.DEFAULT, null, true)
        return drawn.readPixels()!!.toList().chunked(16).map { it[0].toInt() }.take((32 * scale + top).toInt())
    }

    @Test
    fun aRowBetweenTwoLinesShowsTheSameOneEverywhere() {
        assertEquals("baseline", getenv("SKIKO_CPU")?.toKString())
        // With AVX2 the rows of 10 and 14 show 9 and 13.
        assertContentEquals(listOf(0, 1, 3, 4, 5, 7, 8, 10, 11, 12, 14, 15, 16, 17, 19, 20, 21, 23, 24, 25, 27, 28, 29, 31), rows(0.75f, top = 5f).drop(5))
    }
}

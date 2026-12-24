package org.jetbrains.skia.shaper

import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.ManagedString
import org.jetbrains.skia.Point
import org.jetbrains.skia.impl.use
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A shaping keeps nothing once it is over (EDITOR-67): neither the callbacks Skia calls nor the text they answer with. */
@OptIn(NativeRuntimeApi::class, ExperimentalStdlibApi::class)
class ShaperMemoryTest {
    private val text = "val answer = 42 // the line of an editor"
    private val font = Font(FontMgr.default.matchFamilyStyle(null, FontStyle.NORMAL), 13f)
    private val shaper = Shaper.makeShapeDontWrapOrReorder()

    /** Collects the glyphs Skia reports. */
    private class Glyphs : RunHandler {
        val all = mutableListOf<Short>()
        override fun beginLine() = Unit
        override fun runInfo(info: RunInfo?) = Unit
        override fun commitRunInfo() = Unit
        override fun runOffset(info: RunInfo?) = Point(0f, 0f)
        override fun commitRun(info: RunInfo?, glyphs: ShortArray?, positions: Array<Point?>?, clusters: IntArray?) {
            all += glyphs!!.toList()
        }
        override fun commitLine() = Unit
    }

    private fun shape(): List<Short> = Glyphs().also {
        shaper.shape(
            text, listOf(FontRun(text.length, font)).iterator(), listOf(BidiRun(text.length, 0)).iterator(),
            listOf(ScriptRun(text.length, "Latn")).iterator(), listOf(LanguageRun(text.length, "en")).iterator(),
            ShapingOptions.DEFAULT, Float.POSITIVE_INFINITY, it,
        )
    }.all

    /** Kotlin objects held for native code: callbacks and pinned arrays. */
    private fun heldForNativeCode(): Long {
        repeat(2) { GC.collect() }
        return GC.lastGCInfo!!.rootSet.stableReferences
    }

    private fun assertNothingKept(times: Int = 200, shape: () -> Unit) {
        shape()
        val before = heldForNativeCode()
        repeat(times) { shape() }
        val kept = heldForNativeCode() - before
        assertTrue(kept < times / 10, "$times shapings keep $kept objects for native code")
    }

    @Test
    fun iteratorsOfTheCallersOwnAreFreed() = assertNothingKept { shape() }

    @Test
    fun shapingByFontAloneKeepsNothing() = assertNothingKept {
        shaper.shape(text, font, ShapingOptions.DEFAULT, Float.POSITIVE_INFINITY, Glyphs())
    }

    @Test
    fun glyphsAreTheFontsOwn() {
        assertEquals(font.getStringGlyphs(text).toList(), shape())
    }

    @Test
    fun anIteratorOfSkiasThatTheCallerMadeStaysOpen() {
        ManagedString(text).use { managed ->
            val script = HbIcuScriptRunIterator(managed, false)
            shaper.shape(
                managed, listOf(FontRun(text.length, font)).iterator(), listOf(BidiRun(text.length, 0)).iterator(),
                script, listOf(LanguageRun(text.length, "en")).iterator(),
                ShapingOptions.DEFAULT, Float.POSITIVE_INFINITY, Glyphs(),
            )
            assertFalse(script.isClosed)
            script.close()
        }
    }
}

@file:OptIn(ExperimentalForeignApi::class)

package androidx.compose.ui.platform

import kotlinx.cinterop.*
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import platform.windows.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A picture on the Windows clipboard, on a window station of the test's own: each has a clipboard, so whoever uses the
 * machine keeps theirs.
 */
class Win32ClipboardTest {
    @Test
    fun aBitmapIsReadAsAPng() = onOwnClipboard { owner ->
        // The first header, 24 bits, its rows from below and four bytes wide: red over blue.
        put(owner, CF_DIB.toUInt(), ints(40, 1, 2, 1 or (24 shl 16), 0, 0, 0, 0, 0, 0) + ints(0x0000ff, 0xff0000))
        assertEquals(listOf(0xffff0000.toInt(), 0xff0000ff.toInt()), pixels(assertNotNull(Win32Clipboard(owner).picture())))
    }

    @Test
    fun aPngIsReadAsItIs() = onOwnClipboard { owner ->
        val png = assertNotNull(ClipboardPictures.pngOfDib(ints(40, 1, 1, 1 or (32 shl 16), 0, 0, 0, 0, 0, 0) + ints(0x00ff00)))
        put(owner, RegisterClipboardFormatW("PNG"), png)
        assertEquals(png.toList(), Win32Clipboard(owner).picture()?.toList())
    }

    @Test
    fun textIsNoPicture() = onOwnClipboard { owner ->
        val clipboard = Win32Clipboard(owner)
        clipboard.setText("text")
        assertNull(clipboard.picture())
        assertEquals("text", clipboard.text())
    }

    private fun ints(vararg words: Int): ByteArray = words.flatMap { word -> (0 until 4).map { (word ushr (8 * it)).toByte() } }.toByteArray()

    private fun pixels(png: ByteArray): List<Int> {
        val bitmap = Bitmap.makeFromImage(Image.makeFromEncoded(png))
        return (0 until bitmap.height).flatMap { y -> (0 until bitmap.width).map { x -> bitmap.getColor(x, y) } }
    }

    private fun put(owner: HWND, format: UInt, bytes: ByteArray) {
        check(OpenClipboard(owner) != 0) { "OpenClipboard: ${GetLastError()}" }
        EmptyClipboard()
        val memory = GlobalAlloc(GMEM_MOVEABLE.toUInt(), bytes.size.convert())!!
        val target = GlobalLock(memory)!!.reinterpret<ByteVar>()
        for (i in bytes.indices) target[i] = bytes[i]
        GlobalUnlock(memory)
        SetClipboardData(format, memory)
        CloseClipboard()
    }

    private fun onOwnClipboard(test: (HWND) -> Unit) {
        val before = GetProcessWindowStation()
        val desktopBefore = GetThreadDesktop(GetCurrentThreadId())
        val station = assertNotNull(CreateWindowStationW(null, 0u, WINSTA_ALL_ACCESS.toUInt(), null), "CreateWindowStation: ${GetLastError()}")
        check(SetProcessWindowStation(station) != 0) { "SetProcessWindowStation: ${GetLastError()}" }
        val desktop = assertNotNull(CreateDesktopW("clipboard", null, null, 0u, GENERIC_ALL.toUInt(), null), "CreateDesktop: ${GetLastError()}")
        check(SetThreadDesktop(desktop) != 0) { "SetThreadDesktop: ${GetLastError()}" }
        try {
            val owner = CreateWindowExW(0u, "STATIC", null, 0u, 0, 0, 0, 0, HWND_MESSAGE, null, null, null)
            test(assertNotNull(owner, "CreateWindowEx: ${GetLastError()}"))
            DestroyWindow(owner)
        } finally {
            SetProcessWindowStation(before)
            SetThreadDesktop(desktopBefore)
            CloseDesktop(desktop)
            CloseWindowStation(station)
        }
    }
}

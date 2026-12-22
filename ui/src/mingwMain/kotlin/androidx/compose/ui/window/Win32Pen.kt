@file:OptIn(ExperimentalForeignApi::class)

package androidx.compose.ui.window

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.DesktopNativePen
import androidx.compose.ui.input.pointer.PointerButton
import kotlinx.cinterop.*
import platform.windows.*

/**
 * Windows Ink's pens, read from the pointer messages (WM_POINTER*) with every reading Windows put together into one
 * (GetPointerPenInfoHistory). Its calls are Windows 8's and later, which the headers Kotlin/Native reads stop before:
 * they are looked up, and POINTER_PEN_INFO is read by its fields' places in it on 64-bit Windows.
 *
 * What the pen's flags and masks mean follows craft-libs' tablet crate (MIT or Apache-2.0, see THIRD-PARTY-NOTICES.txt).
 */
internal object Win32Pen {
    const val WM_POINTERUPDATE = 0x0245
    const val WM_POINTERDOWN = 0x0246
    const val WM_POINTERUP = 0x0247
    const val WM_POINTERENTER = 0x0249
    const val WM_POINTERLEAVE = 0x024A
    const val WM_POINTERCAPTURECHANGED = 0x024C
    const val WM_TABLET_QUERYSYSTEMGESTURESTATUS = 0x02CC

    /**
     * TABLET_DISABLE_PRESSANDHOLD, _PENTAPFEEDBACK, _PENBARRELFEEDBACK and _FLICKS: the system, which makes the mouse
     * follow the pen, does not wait to see whether a touch is held for a right click, nor draw a ring meanwhile.
     */
    const val NO_GESTURES = 0x1L or 0x8L or 0x10L or 0x10000L

    /** What GetMessageExtraInfo says of a mouse message Windows made of a pen's, less the bit that says it was a finger's. */
    private const val PEN_SIGNATURE = 0xFF515700u
    private const val SIGNATURE_MASK = 0xFFFFFF80u

    private const val PT_PEN = 3
    private const val INFO_SIZE = 120

    /** The most readings taken of one message, far past what a tablet takes in a frame. */
    private const val MOST = 256

    // POINTER_FLAG_*
    private const val IN_RANGE = 0x0002
    private const val IN_CONTACT = 0x0004
    private const val SECOND_BUTTON = 0x0020
    private const val CANCELED = 0x8000

    /** POINTER_CHANGE_SECONDBUTTON_DOWN. */
    private const val SECOND_BUTTON_DOWN = 3

    // PEN_FLAG_*
    private const val BARREL = 0x1
    private const val INVERTED = 0x2
    private const val ERASER = 0x4

    // PEN_MASK_*
    private const val HAS_PRESSURE = 0x1
    private const val HAS_ROTATION = 0x2
    private const val HAS_TILT_X = 0x4
    private const val HAS_TILT_Y = 0x8

    private fun user32(name: String) = GetProcAddress(GetModuleHandleW("user32.dll"), name)

    private val pointerType = user32("GetPointerType")?.reinterpret<CFunction<(UInt, CPointer<IntVar>) -> Int>>()
    private val history = user32("GetPointerPenInfoHistory")?.reinterpret<CFunction<(UInt, CPointer<UIntVar>, COpaquePointer) -> Int>>()
    private val deviceRects = user32("GetPointerDeviceRects")?.reinterpret<CFunction<(HANDLE?, CPointer<RECT>, CPointer<RECT>) -> Int>>()

    /** The pointer a message is about, from its [wParam]. */
    fun pointer(wParam: WPARAM): UInt = (wParam and 0xffffu).toUInt()

    /** Whether [pointer] is a pen: a finger or a mouse is left to Windows. */
    fun isPen(pointer: UInt): Boolean = memScoped {
        val type = alloc<IntVar>()
        history != null && pointerType != null && pointerType.invoke(pointer, type.ptr) != 0 && type.value == PT_PEN
    }

    /** Whether the message being handled is a mouse message Windows made of a pen's. */
    fun isCopy(): Boolean = GetMessageExtraInfo().toUInt() and SIGNATURE_MASK == PEN_SIGNATURE && GetMessageExtraInfo() and 0x80L == 0L

    /** The readings of [pointer]'s message being handled, oldest first, placed in [window]. */
    fun readings(pointer: UInt, window: HWND): List<PenReading> = memScoped {
        val count = alloc<UIntVar>()
        count.value = MOST.toUInt()
        val infos = allocArray<ByteVar>(INFO_SIZE * MOST)
        if (history == null || history.invoke(pointer, count.ptr, infos) == 0) return emptyList()
        val origin = alloc<POINT>()
        ClientToScreen(window, origin.ptr)
        val got = minOf(count.value.toInt(), MOST)
        val places = places((infos + 0L)!!.at<COpaquePointerVar>(16).value)
        // Windows gives the newest first.
        (got - 1 downTo 0).map { reading((infos + (it * INFO_SIZE).toLong())!!, origin, places) }
    }

    /** Where a tablet's own units (hundredths of a millimetre) are on the screen: finer than its pixels. */
    private class Places(val left: Int, val top: Int, val screenLeft: Int, val screenTop: Int, val perX: Float, val perY: Float)

    private fun places(device: COpaquePointer?): Places? = memScoped {
        val own = alloc<RECT>()
        val screen = alloc<RECT>()
        if (deviceRects == null || deviceRects.invoke(device, own.ptr, screen.ptr) == 0) return null
        val width = own.right - own.left
        val height = own.bottom - own.top
        if (width <= 0 || height <= 0) return null
        Places(
            own.left, own.top, screen.left, screen.top,
            (screen.right - screen.left).toFloat() / width, (screen.bottom - screen.top).toFloat() / height,
        )
    }

    private inline fun <reified T : CVariable> CPointer<ByteVar>.at(offset: Int): T = (this + offset.toLong())!!.reinterpret<T>().pointed

    private fun reading(info: CPointer<ByteVar>, origin: POINT, places: Places?): PenReading {
        fun int(offset: Int) = info.at<IntVar>(offset).value
        val flags = int(12)
        val pen = int(96)
        val has = int(100)
        val contact = flags and IN_CONTACT != 0 && flags and CANCELED == 0
        // Where the pen is (ptPixelLocationRaw), not where Windows guesses it is going.
        var x = int(48).toFloat()
        var y = int(52).toFloat()
        if (places != null) {
            val fineX = places.screenLeft + (int(56) - places.left) * places.perX
            val fineY = places.screenTop + (int(60) - places.top) * places.perY
            // Only as far as it is the same place: a tablet mapped to a part of the screen may say its units otherwise.
            if (fineX - x in -SAME_PLACE..SAME_PLACE && fineY - y in -SAME_PLACE..SAME_PLACE) {
                x = fineX
                y = fineY
            }
        }
        return PenReading(
            DesktopNativePen.Sample(
                position = Offset(x - origin.x, y - origin.y),
                // A pen with a sensor may say 0 as it lands and lifts, which is no full press; one without presses fully.
                pressure = if (!contact) 0f else if (has and HAS_PRESSURE != 0) (int(104) / 1024f).coerceIn(0f, 1f) else 1f,
                contact = contact,
                // Turned over, or its eraser button held: either erases.
                eraser = pen and (INVERTED or ERASER) != 0,
                tiltX = if (has and HAS_TILT_X != 0) int(112).toFloat() else 0f,
                tiltY = if (has and HAS_TILT_Y != 0) int(116).toFloat() else 0f,
                rotation = if (has and HAS_ROTATION != 0) int(108).toFloat() else 0f,
                timeMillis = int(64).toUInt().toLong(),
            ),
            inRange = flags and IN_RANGE != 0 && flags and CANCELED == 0,
            barrel = pen and BARREL != 0 || flags and SECOND_BUTTON != 0,
            click = if (!contact && (flags and SECOND_BUTTON != 0 || int(88) == SECOND_BUTTON_DOWN)) PointerButton.Secondary else null,
        )
    }

    private const val SAME_PLACE = 1.5f
}

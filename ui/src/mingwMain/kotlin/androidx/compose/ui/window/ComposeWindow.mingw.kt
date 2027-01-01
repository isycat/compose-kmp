@file:OptIn(ExperimentalForeignApi::class)

package androidx.compose.ui.window

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.keyOfVirtualKey
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.SystemPointerIcon
import androidx.compose.ui.platform.Win32Clipboard
import androidx.compose.ui.platform.systemClipboard
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.util.DesktopNativeMainThread
import kotlin.concurrent.Volatile
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.native.concurrent.FutureState
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.cinterop.*
import kotlinx.coroutines.Runnable
import platform.opengl32.GL_RENDERER
import platform.opengl32.GL_UNSIGNED_BYTE
import platform.opengl32.glGetString
import platform.opengl32.glReadPixels
import platform.opengl32.glViewport
import platform.windows.*

// The windows of the Windows desktop (Win32), drawn through OpenGL (WGL) or by the processor: Compose's native window
// (ComposeWindow.desktopNative.kt) as Win32 does it.

internal actual object WindowSystem {
    actual val scale: Float get() = Win32.scale

    actual fun open(owner: ComposeNativeWindow, title: String, width: Int, height: Int): SystemWindow =
        Win32SystemWindow(owner, title, width, height)

    actual fun dispatchEvents() = memScoped {
        val message = alloc<MSG>()
        val next = alloc<MSG>()
        while (PeekMessageW(message.ptr, null, 0u, 0u, PM_REMOVE.toUInt()) != 0) {
            val type = message.message.toInt()
            if (type == WM_KEYDOWN || type == WM_SYSKEYDOWN) {
                // The characters the key types: TranslateMessage queues them right behind it, so its press carries
                // them, as Compose reads a key press (its code point).
                TranslateMessage(message.ptr)
                var high = 0
                var codePoint = 0
                while (PeekMessageW(next.ptr, message.hwnd, WM_CHAR.toUInt(), WM_CHAR.toUInt(), PM_REMOVE.toUInt()) != 0) {
                    val unit = next.wParam.toInt()
                    when {
                        unit in 0xd800..0xdbff -> high = unit
                        unit in 0xdc00..0xdfff && high != 0 -> codePoint = 0x10000 + ((high - 0xd800) shl 10) + (unit - 0xdc00)
                        else -> codePoint = unit
                    }
                }
                Win32.typed = codePoint
            }
            DispatchMessageW(message.ptr)
            Win32.typed = 0
        }
    }

    actual val hasEvents: Boolean get() = memScoped {
        PeekMessageW(alloc<MSG>().ptr, null, 0u, 0u, PM_NOREMOVE.toUInt()) != 0
    }

    actual fun waitForWork() {
        memScoped {
            val handles = allocArray<HANDLEVar>(1)
            handles[0] = Win32.wakeEvent
            MsgWaitForMultipleObjectsEx(1u, handles, INFINITE, QS_ALLINPUT.toUInt(), MWMO_INPUTAVAILABLE.toUInt())
        }
    }

    actual fun atNextRefresh(onRefresh: () -> Unit): Boolean {
        Win32.refreshes.ask(onRefresh)
        return true
    }
}

/** How long after a pen's message the mouse's moves are its copies: a pen in reach is heard of far more often. */
private val PEN_FOLLOWED = 50.milliseconds

internal object Win32 {
    /**
     * The module this code is in: the program's own, or a library's where the library brings a Compose of its own. Window
     * classes are named per module, so the two register the same name side by side.
     */
    val instance: HINSTANCE = memScoped {
        val module = alloc<HMODULEVar>()
        val flags = GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS or GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT
        if (GetModuleHandleExW(flags.toUInt(), staticCFunction(::windowProcedure).reinterpret(), module.ptr) == 0) {
            error("GetModuleHandleExW failed: ${GetLastError()}")
        }
        module.value!!
    }

    /** Set as a key press is handed to its window: the character it typed, 0 where none. */
    var typed = 0

    val windows = HashMap<Long, Win32SystemWindow>()

    /** Signalled when work is queued for the main thread from any thread ([DesktopNativeMainThread.wake]). */
    val wakeEvent: HANDLE = CreateEventW(null, 0, 0, null) ?: error("CreateEventW failed")

    /** Device pixels per dp: the desktop's scale for the program, which says it draws at the monitors' own. */
    val scale: Float

    private const val CLASS_NAME = "ComposeNativeWindow"

    init {
        DesktopNativeMainThread.wake = { SetEvent(wakeEvent) }
        // Per-monitor scaling (DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2): the program draws at each monitor's own,
        // the system does not stretch its pictures.
        user32("SetProcessDpiAwarenessContext")?.reinterpret<CFunction<(COpaquePointer?) -> Int>>()?.invoke((-4L).toCPointer())
        scale = systemDpi().toFloat() / 96f
        memScoped {
            val windowClass = alloc<WNDCLASSEXW>()
            windowClass.cbSize = sizeOf<WNDCLASSEXW>().convert()
            windowClass.style = (CS_OWNDC or CS_HREDRAW or CS_VREDRAW).convert()
            windowClass.lpfnWndProc = staticCFunction(::windowProcedure)
            windowClass.hInstance = instance
            windowClass.hCursor = LoadCursorW(null, IDC_ARROW)
            windowClass.lpszClassName = CLASS_NAME.wcstr.ptr
            if (RegisterClassExW(windowClass.ptr) == 0.toUShort()) error("RegisterClassExW failed: ${GetLastError()}")
        }
    }

    /** The clipboard's window: a message-only one, which Windows needs to own what the program copies. */
    private val clipboardWindow: HWND = CreateWindowExW(
        0u, CLASS_NAME, "", 0u, 0, 0, 0, 0, (-3L).toCPointer(), null, instance, null,
    ) ?: error("CreateWindowExW failed for the clipboard's window: ${GetLastError()}")

    val clipboard = Win32Clipboard(clipboardWindow).also { if (systemClipboard == null) systemClipboard = it }

    val refreshes = Refreshes()

    private val compositor by lazy { CompositorFrames() }

    /** Waits for the compositor's next frame on the main thread: half a second at most, as the windows stand still with it. */
    fun awaitCompositor() {
        compositor.next(500u)
    }

    fun createWindow(title: String, width: Int, height: Int): HWND = memScoped {
        val style = WS_OVERLAPPEDWINDOW.toUInt()
        // The window's outer size for a client area of [width] by [height] device pixels.
        val rect = alloc<RECT>()
        rect.left = 0
        rect.top = 0
        rect.right = width
        rect.bottom = height
        val forDpi = user32("AdjustWindowRectExForDpi")?.reinterpret<CFunction<(CPointer<RECT>, UInt, Int, UInt, UInt) -> Int>>()
        if (forDpi != null) forDpi(rect.ptr, style, 0, 0u, systemDpi()) else AdjustWindowRectEx(rect.ptr, style, 0, 0u)
        CreateWindowExW(
            0u, CLASS_NAME, title, style, CW_USEDEFAULT, CW_USEDEFAULT, rect.right - rect.left, rect.bottom - rect.top,
            null, null, instance, null,
        ) ?: error("CreateWindowExW failed: ${GetLastError()}")
    }

    /**
     * user32's function [name], where this Windows has it: those of Windows 10 (per-monitor scaling) are looked up, as
     * the C library headers Kotlin/Native reads them from stop at Windows 7.
     */
    private fun user32(name: String): CPointer<CFunction<*>>? =
        GetProcAddress(GetModuleHandleW("user32.dll"), name)?.reinterpret()

    /** The desktop's dots per inch for the program (GetDpiForSystem); before Windows 10, the screen's. */
    private fun systemDpi(): UInt {
        user32("GetDpiForSystem")?.reinterpret<CFunction<() -> UInt>>()?.let { return it() }
        val screen = GetDC(null)
        val dpi = GetDeviceCaps(screen, LOGPIXELSX)
        ReleaseDC(null, screen)
        return dpi.toUInt()
    }

    /** The monitor DPI for [hwnd] (GetDpiForWindow), falling back to [systemDpi]. */
    fun windowDpi(hwnd: HWND): UInt {
        val fn = user32("GetDpiForWindow")?.reinterpret<CFunction<(HWND?) -> UInt>>()
        val dpi = fn?.invoke(hwnd) ?: 0u
        return if (dpi > 0u) dpi else systemDpi()
    }

    /** Whether the person chose light for programs (Settings, Colours); light too where Windows says nothing. */
    fun light(): Boolean = memScoped {
        val value = alloc<DWORDVar>()
        val size = alloc<DWORDVar>()
        size.value = sizeOf<DWORDVar>().convert()
        val read = RegGetValueW(
            HKEY_CURRENT_USER, "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "AppsUseLightTheme",
            RRF_RT_REG_DWORD.toUInt(), null, value.ptr, size.ptr,
        )
        read != ERROR_SUCCESS || value.value != 0u
    }

    private val setWindowAttribute: CPointer<CFunction<(HWND?, UInt, COpaquePointer?, UInt) -> Int>>? by lazy {
        LoadLibraryW("dwmapi.dll")?.let { GetProcAddress(it, "DwmSetWindowAttribute") }?.reinterpret()
    }

    /** DwmSetWindowAttribute with a BOOL; whether Windows took it. */
    fun attribute(hwnd: HWND, name: Int, on: Boolean): Boolean = memScoped {
        val set = setWindowAttribute ?: return false
        val value = alloc<IntVar>()
        value.value = if (on) 1 else 0
        set(hwnd, name.toUInt(), value.ptr, sizeOf<IntVar>().convert()) == 0
    }

    const val DWMWA_CLOAK = 13
    const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20

    fun cursor(icon: PointerIcon): HCURSOR? = LoadCursorW(
        null,
        when ((icon as? SystemPointerIcon)?.name) {
            "text" -> IDC_IBEAM
            "pointer" -> IDC_HAND
            "crosshair" -> IDC_CROSS
            "ew-resize" -> IDC_SIZEWE
            "ns-resize" -> IDC_SIZENS
            "nwse-resize" -> IDC_SIZENWSE
            "nesw-resize" -> IDC_SIZENESW
            else -> IDC_ARROW
        },
    )

    /** Lines a wheel step scrolls, as the person set it (SPI_GETWHEELSCROLLLINES); a page where they chose pages. */
    fun wheelLines(): UInt = memScoped {
        val lines = alloc<UIntVar>()
        lines.value = 3u
        SystemParametersInfoW(SPI_GETWHEELSCROLLLINES.toUInt(), 0u, lines.ptr, 0u)
        lines.value
    }
}

/**
 * The screen's refreshes, as the desktop's compositor (DWM) tells them: a thread of its own waits for the compositor's
 * next frame each time one is asked for, and hands the call to the main thread. Where that frame does not come, the call
 * comes by time: a frame waited for without end would be the windows' last.
 */
internal class Refreshes(private val frames: CompositorFrames = CompositorFrames()) {
    private val worker = Worker.start(name = "Refreshes")
    private var waiting = false
    private var onRefresh: (() -> Unit)? = null

    fun ask(onRefresh: () -> Unit) {
        this.onRefresh = onRefresh
        if (waiting) return
        waiting = true
        worker.execute(TransferMode.SAFE, { this }) { refreshes ->
            when (refreshes.frames.next(LONGEST_REFRESH)) {
                true -> {}
                // Where the compositor tells none (a screen asleep), a tenth of a second stands in for it.
                false -> Sleep(LONGEST_REFRESH)
                // Where it does not answer at all, a 60 Hz screen's refresh, until it does.
                null -> Sleep(16u)
            }
            DesktopNativeMainThread.dispatcher.dispatch(EmptyCoroutineContext, Runnable { refreshes.refreshed() })
        }
    }

    private fun refreshed() {
        waiting = false
        val call = onRefresh ?: return
        onRefresh = null
        call()
    }

    private companion object {
        /** In milliseconds: a 10 Hz screen's refresh. */
        const val LONGEST_REFRESH = 100u
    }
}

/**
 * The compositor's frames, waited for no longer than the caller says: DwmFlush has no limit of its own, so it is called
 * ([flush]: whether it told of a frame) on a thread beside the caller's. Used from one thread at a time.
 */
internal class CompositorFrames(private val flush: () -> Boolean = { DwmFlush() == 0 }) {
    private val worker = Worker.start(name = "Compositor frames")

    /** Set while no [flush] is out. */
    private val ended: HANDLE = CreateEventW(null, 1, 1, null) ?: error("CreateEventW failed: ${GetLastError()}")

    @Volatile
    private var told = false

    /**
     * Waits for the next frame, [longest] milliseconds at most: whether the compositor told of one; null where it has not
     * answered, and at once while an earlier call is still unanswered.
     */
    fun next(longest: UInt): Boolean? {
        if (WaitForSingleObject(ended, 0u) != WAIT_OBJECT_0) return null
        ResetEvent(ended)
        worker.execute(TransferMode.SAFE, { this }) { frames ->
            frames.told = frames.flush()
            SetEvent(frames.ended)
        }
        return if (WaitForSingleObject(ended, longest) == WAIT_OBJECT_0) told else null
    }
}

/** [icon] [side] pixels square as a Windows icon: a 32-bit top-down colour bitmap with its alpha, and an empty mask. */
private fun iconOf(icon: Painter, side: Int): HICON? = memScoped {
    val pixels = icon.iconPixels(side)
    val header = alloc<BITMAPV5HEADER>().apply {
        bV5Size = sizeOf<BITMAPV5HEADER>().toUInt()
        bV5Width = side
        bV5Height = -side
        bV5Planes = 1u
        bV5BitCount = 32u
        bV5Compression = BI_BITFIELDS.toUInt()
        bV5RedMask = 0x00ff0000u
        bV5GreenMask = 0x0000ff00u
        bV5BlueMask = 0x000000ffu
        bV5AlphaMask = 0xff000000u.toUInt()
    }
    val bits = alloc<COpaquePointerVar>()
    val screen = GetDC(null)
    val color = CreateDIBSection(screen, header.ptr.reinterpret(), DIB_RGB_COLORS.toUInt(), bits.ptr, null, 0u)
    ReleaseDC(null, screen)
    if (color == null) return@memScoped null
    // Each pixel as ARGB in a little-endian int: B, G, R, A in memory, as the masks above say.
    pixels.usePinned { platform.posix.memcpy(bits.value, it.addressOf(0), (pixels.size * 4).convert()) }
    val mask = CreateBitmap(side, side, 1u, 1u, null)
    val info = alloc<ICONINFO>().apply {
        fIcon = TRUE
        hbmColor = color
        hbmMask = mask
    }
    val made = CreateIconIndirect(info.ptr)
    DeleteObject(color)
    DeleteObject(mask)
    made
}

/**
 * [hwnd]'s OpenGL, set up on a thread of its own: its pixel format chosen, its context made, and the driver's work as the
 * context is first made current. That is most of the time a window takes to open, the driver loading and checking its
 * libraries, and the window meanwhile shows frames the CPU draws. Once it is set up, the main thread hears of it
 * ([Win32SystemWindow.openGlSetUp]); [context] waits for it.
 *
 * The thread does it all on a window of its own that is never shown, and [hwnd] is given its format by the main thread.
 * Windows, whatever the graphics driver, refuses OpenGL's calls for a window now and then (ChoosePixelFormat with
 * ERROR_NOT_SUPPORTED), or never comes back from them, where another thread shows, moves or cloaks that window meanwhile,
 * and the main thread does just that as a window opens.
 */
private class OpenGlSetup(hwnd: HWND, private val dc: HDC) {
    private class Made(val context: Long, val format: Int, val openGl: OpenGl)

    private val worker = Worker.start(name = "OpenGL setup")
    private val future = worker.execute(TransferMode.SAFE, { hwnd.rawValue.toLong() }) { window ->
        val made = setUp()
        DesktopNativeMainThread.dispatcher.dispatch(EmptyCoroutineContext, Runnable { Win32.windows[window]?.openGlSetUp() })
        made
    }.also { worker.requestTermination() }

    /** What the setup made, waited for; kept, as a future gives its result once only. On the main thread. */
    private val made: Made by lazy(LazyThreadSafetyMode.NONE) { future.result.also { ended = true } }
    private var ended = false

    /** What came of it; not yet, until then. */
    val openGl: OpenGl get() = if (ended || future.state == FutureState.COMPUTED) made.openGl else OpenGl.NOT_YET

    /** Waits for the setup to end. */
    fun finish() {
        made
    }

    /** Deletes the context, current nowhere, where one was made. */
    fun discard() {
        made.context.toCPointer<HGLRC__>()?.let(::wglDeleteContext)
    }

    /** The context, once: the window has its pixel format from here on. On the main thread, which alone changes the window. */
    fun context(): HGLRC = memScoped {
        val context = made.context.toCPointer<HGLRC__>() ?: error("The system has no OpenGL")
        if (SetPixelFormat(dc, made.format, descriptor().ptr) == 0) error("The window took no OpenGL pixel format: ${GetLastError()}")
        context
    }

    private companion object {
        fun setUp(): Made {
            // The system's own class, whose windows need no messages handled: this thread handles none.
            val hidden = CreateWindowExW(0u, "STATIC", "", WS_POPUP, 0, 0, 1, 1, null, null, Win32.instance, null)
                ?: return failed("No window to set up OpenGL on")
            try {
                val dc = GetDC(hidden) ?: return failed("No device context to set up OpenGL on")
                try {
                    return setUp(dc)
                } finally {
                    ReleaseDC(hidden, dc)
                }
            } finally {
                DestroyWindow(hidden)
            }
        }

        private fun setUp(dc: HDC): Made = memScoped {
            val descriptor = descriptor()
            val format = ChoosePixelFormat(dc, descriptor.ptr)
            if (format == 0) return failed("The system offers no OpenGL pixel format with 8-bit colour and stencil")
            if (SetPixelFormat(dc, format, descriptor.ptr) == 0) return failed("No OpenGL pixel format set")
            val gl = wglCreateContext(dc) ?: return failed("No OpenGL context for the window")
            // The driver readies the context as it is first made current; the main thread then takes it over.
            wglMakeCurrent(dc, gl)
            val openGl = OpenGl.of(glGetString(GL_RENDERER.toUInt())?.reinterpret<ByteVar>()?.toKString())
            wglMakeCurrent(null, null)
            Made(gl.rawValue.toLong(), format, openGl)
        }

        /** The windows are drawn by the processor then, and the program says why on its error output. */
        private fun failed(what: String): Made {
            platform.posix.fputs("$what: ${GetLastError()}\n", platform.posix.stderr)
            return Made(0, 0, OpenGl.NONE)
        }

        private fun MemScope.descriptor() = alloc<PIXELFORMATDESCRIPTOR>().apply {
            nSize = sizeOf<PIXELFORMATDESCRIPTOR>().convert()
            nVersion = 1u
            dwFlags = (PFD_DRAW_TO_WINDOW or PFD_SUPPORT_OPENGL or PFD_DOUBLEBUFFER).convert()
            iPixelType = PFD_TYPE_RGBA.convert()
            cColorBits = 32u
            cAlphaBits = 8u
            cDepthBits = 24u
            cStencilBits = 8u
            iLayerType = PFD_MAIN_PLANE.convert()
        }
    }
}

private fun windowProcedure(hwnd: HWND?, message: UINT, wParam: WPARAM, lParam: LPARAM): LRESULT {
    val window = Win32.windows[hwnd.rawValue.toLong()] ?: return DefWindowProcW(hwnd, message, wParam, lParam)
    return window.handle(message.toInt(), wParam, lParam) ?: DefWindowProcW(hwnd, message, wParam, lParam)
}

internal class Win32SystemWindow(
    private val owner: ComposeNativeWindow,
    title: String,
    width: Int,
    height: Int,
) : SystemWindow {
    private val hwnd: HWND = Win32.createWindow(title, width, height)
    private val dc: HDC = GetDC(hwnd) ?: error("GetDC failed: ${GetLastError()}")
    private val setup = OpenGlSetup(hwnd, dc)
    private var gl: HGLRC? = null
    private var cursor: HCURSOR? = LoadCursorW(null, IDC_ARROW)
    private var tracking = false
    private var drawn = false
    private var takesDrops = false
    private var cloaked = false
    private var inSizeMove = false
    private var lastMonitor: HMONITOR? = null
    private var lastX = 0f
    private var lastY = 0f
    override val id: ULong = hwnd.rawValue.toLong().toULong()

    init {
        // Its frame dark or light as the person's programs are, until the program colours it.
        Win32.attribute(hwnd, Win32.DWMWA_USE_IMMERSIVE_DARK_MODE, !Win32.light())
        Win32.windows[hwnd.rawValue.toLong()] = this
        lastMonitor = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST.toUInt())
    }

    /**
     * Cloaked (DWMWA_CLOAK) until its first frame is on it, so what was on the screen before (a launcher's splash) stays
     * until the window appears whole. A window shown before it has a frame shows blank.
     */
    override fun show(drawFirst: () -> Unit) {
        cloaked = Win32.attribute(hwnd, Win32.DWMWA_CLOAK, true)
        ShowWindow(hwnd, SW_SHOWNORMAL)
        UpdateWindow(hwnd)
        drawFirst()
        // Where nothing drew (no size to draw at).
        uncloak()
        // Once the window is seen: setting up OLE would hold up a program's first window.
        DesktopNativeMainThread.dispatcher.dispatch(EmptyCoroutineContext, Runnable { if (!owner.disposed) takesDrops = Win32Drop.accept(hwnd) })
    }

    private fun uncloak() {
        if (!cloaked) return
        cloaked = false
        Win32.attribute(hwnd, Win32.DWMWA_CLOAK, false)
        lastMonitor = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST.toUInt())
        owner.rescaled(Win32.windowDpi(hwnd).toFloat() / 96f)
    }

    /**
     * The frame drawn and not yet swapped, painted into the window with GDI. The graphics card's swap of a window shown
     * nowhere may not reach it, or reaches it late; what GDI paints is on the window when the window appears.
     */
    private fun paintFrame(): Unit = memScoped {
        val area = alloc<RECT>()
        GetClientRect(hwnd, area.ptr)
        val width = area.right
        val height = area.bottom
        if (width <= 0 || height <= 0) return
        val pixels = allocArray<ByteVar>(width * height * 4)
        glReadPixels(0, 0, width, height, GL_BGRA.toUInt(), GL_UNSIGNED_BYTE.toUInt(), pixels)
        // Rows from the bottom up, as OpenGL reads them.
        SetDIBitsToDevice(dc, 0, 0, width.toUInt(), height.toUInt(), 0, 0, 0u, height.toUInt(), pixels, bitmapInfo(width, height, topDown = false).ptr, DIB_RGB_COLORS.toUInt())
        GdiFlush()
    }

    /** Pixels [width] by [height] in a bitmap's order of the colours (BGRA). */
    private fun MemScope.bitmapInfo(width: Int, height: Int, topDown: Boolean): BITMAPINFO {
        val info = alloc<BITMAPINFO>()
        info.bmiHeader.biSize = sizeOf<BITMAPINFOHEADER>().convert()
        info.bmiHeader.biWidth = width
        // A bitmap of negative height has its first row at the top.
        info.bmiHeader.biHeight = if (topDown) -height else height
        info.bmiHeader.biPlanes = 1u
        info.bmiHeader.biBitCount = 32u
        info.bmiHeader.biCompression = BI_RGB.toUInt()
        return info
    }

    /**
     * Fills the window in the system's dark or light colour: what shows where a window must be seen before its first
     * frame (where Windows would not cloak it).
     */
    private fun fill(dc: HDC) = memScoped {
        val area = alloc<RECT>()
        GetClientRect(hwnd, area.ptr)
        // COLORREFs: the windows' background of Windows' light and dark modes.
        val brush = CreateSolidBrush(if (Win32.light()) 0x00f3f3f3u else 0x00202020u)
        FillRect(dc, area.ptr, brush)
        DeleteObject(brush)
    }

    override fun setTitle(title: String) {
        SetWindowTextW(hwnd, title)
    }

    /** The title bar's and the taskbar's icons (WM_SETICON): [icon] drawn at the sizes the system shows them at. */
    override fun setIcon(icon: Painter) {
        for ((kind, metric) in listOf(ICON_BIG to SM_CXICON, ICON_SMALL to SM_CXSMICON)) {
            val made = iconOf(icon, GetSystemMetrics(metric).coerceAtLeast(16)) ?: continue
            val old = SendMessageW(hwnd, WM_SETICON.toUInt(), kind.toULong(), made.rawValue.toLong())
            old.toCPointer<HICON__>()?.let(::DestroyIcon)
        }
    }

    override fun setPointerIcon(icon: PointerIcon) {
        cursor = Win32.cursor(icon)
        SetCursor(cursor)
    }

    override val openGl: OpenGl get() = if (openGlWaits) OpenGl.NOT_YET else setup.openGl

    /**
     * The window's OpenGL is set up: where the CPU drew its frames until now, it draws again, through OpenGL, unless that
     * still waits for the program's work ([ComposeNativeWindow.openGlAllowed]).
     */
    fun openGlSetUp() {
        // Told from inside the setup's work, just before it ends: waited for, as [openGl] is what the next frame reads.
        setup.finish()
        // Only a window drawn through it is given OpenGL's pixel format, as what the processor drew shows on others alone.
        if (!setup.openGl.draws) return
        context()
        owner.openGlAllowed()
    }

    override fun pixels(width: Int, height: Int): WindowPixels = Win32Pixels(width, height)

    /**
     * A picture in a bitmap of GDI's that the processor draws in too (a DIB section), painted on the window through a DC of
     * its own: the window's is OpenGL's. Where the window is still cloaked, it is then shown.
     */
    private inner class Win32Pixels(override val width: Int, override val height: Int) : WindowPixels {
        private val memory: HDC = CreateCompatibleDC(null) ?: error("CreateCompatibleDC failed: ${GetLastError()}")
        private val bitmap: HBITMAP
        override val address: NativePtr
        override val rowBytes = width * 4

        init {
            memScoped {
                val bits = alloc<COpaquePointerVar>()
                bitmap = CreateDIBSection(null, bitmapInfo(width, height, topDown = true).ptr, DIB_RGB_COLORS.toUInt(), bits.ptr, null, 0u)
                    ?: error("No memory for the window's picture, $width by $height: ${GetLastError()}")
                address = bits.value.rawValue
            }
            SelectObject(memory, bitmap)
        }

        override fun show(areas: List<IntRect>) {
            val screen = GetDCEx(hwnd, null, DCX_CACHE.toUInt()) ?: error("GetDCEx failed: ${GetLastError()}")
            for (area in areas) BitBlt(screen, area.left, area.top, area.width, area.height, memory, area.left, area.top, SRCCOPY)
            // Copied before the processor writes the bitmap again.
            GdiFlush()
            ReleaseDC(hwnd, screen)
            if (cloaked) {
                Win32.awaitCompositor()
                uncloak()
            }
            drawn = true
        }

        override fun close() {
            DeleteDC(memory)
            DeleteObject(bitmap)
        }
    }

    override fun makeCurrent() {
        wglMakeCurrent(dc, context())
    }

    override fun resizeViewport(width: Int, height: Int) {
        glViewport(0, 0, width, height)
    }

    private fun context(): HGLRC = gl ?: setup.context().also { gl = it }

    /**
     * The window's swaps return at once (swap interval 0): the compositor's frames pace its frames ([atNextRefresh]), and
     * a swap that also waited for one would make each frame wait two. WGL_EXT_swap_control; without it the driver's
     * own interval stands.
     */
    override fun swapsAtOnce() {
        val set = wglGetProcAddress("wglSwapIntervalEXT") ?: return
        set.reinterpret<CFunction<(Int) -> Int>>()(0)
    }

    override fun swap() {
        if (cloaked) {
            // The first frame: painted on the window, taken by the compositor, the window shown, and then swapped.
            paintFrame()
            Win32.awaitCompositor()
            uncloak()
        }
        SwapBuffers(dc)
        drawn = true
    }

    override fun destroy() {
        if (takesDrops) Win32Drop.refuse(hwnd)
        Win32.windows.remove(hwnd.rawValue.toLong())
        wglMakeCurrent(null, null)
        setup.discard()
        ReleaseDC(hwnd, dc)
        DestroyWindow(hwnd)
    }

    /** Files dragged onto the window from another program ([Win32Drop]). */
    val fileDrag: FileDrag get() = owner.fileDrag

    /** A place on the screen, in the window. */
    fun inWindow(x: Int, y: Int): Offset = memScoped {
        val point = alloc<POINT>()
        point.x = x
        point.y = y
        ScreenToClient(hwnd, point.ptr)
        Offset(point.x.toFloat(), point.y.toFloat())
    }

    /** Handles [message]; null where the system's default handling stands. */
    fun handle(message: Int, wParam: WPARAM, lParam: LPARAM): LRESULT? {
        when (message) {
            Win32Pen.WM_POINTERENTER, Win32Pen.WM_POINTERDOWN, Win32Pen.WM_POINTERUPDATE, Win32Pen.WM_POINTERUP -> {
                val pointer = Win32Pen.pointer(wParam)
                // A finger's or a mouse's: Windows makes mouse messages of it.
                if (!Win32Pen.isPen(pointer)) return null
                penPointer = pointer
                penHeard = TimeSource.Monotonic.markNow()
                if (tracking) {
                    // The pen is the pointer now, not the mouse.
                    tracking = false
                    owner.pointer(PointerEventType.Exit, lastX, lastY, liveModifiers())
                }
                pen(penInput.read(Win32Pen.readings(pointer, hwnd)))
                // The system makes the mouse follow the pen, so what it does with the mouse itself (moving the window by
                // its own move) works with the pen; its messages for the window are dropped below.
                return null
            }
            Win32Pen.WM_POINTERLEAVE, Win32Pen.WM_POINTERCAPTURECHANGED -> {
                if (penPointer != Win32Pen.pointer(wParam)) return null
                pen(if (message == Win32Pen.WM_POINTERLEAVE) penInput.left() else penInput.lost())
                return null
            }
            Win32Pen.WM_TABLET_QUERYSYSTEMGESTURESTATUS -> return Win32Pen.NO_GESTURES
            // Windows' mouse copies of what the pen's own messages said already.
            in WM_MOUSEFIRST..WM_MOUSEHWHEEL if penPointer != null && followsPen(message, Win32Pen.isCopy()) -> return 0
            WM_PAINT -> memScoped {
                val paint = alloc<PAINTSTRUCT>()
                BeginPaint(hwnd, paint.ptr)
                EndPaint(hwnd, paint.ptr)
                owner.exposed()
                if (drawn && inSizeMove) owner.renderNow()
            }
            // Once it has drawn a frame, its frames cover it, and erasing would only flicker.
            WM_ERASEBKGND -> {
                if (!drawn) wParam.toLong().toCPointer<HDC__>()?.let(::fill)
                return 1
            }
            WM_ENTERSIZEMOVE -> {
                inSizeMove = true
                return null
            }
            WM_EXITSIZEMOVE -> {
                inSizeMove = false
                val monitor = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST.toUInt())
                if (monitor != lastMonitor) {
                    lastMonitor = monitor
                    owner.rescaled(Win32.windowDpi(hwnd).toFloat() / 96f)
                    SetWindowPos(
                        hwnd, null, 0, 0, 0, 0,
                        (SWP_NOMOVE or SWP_NOSIZE or SWP_NOZORDER or SWP_NOACTIVATE or SWP_FRAMECHANGED).toUInt(),
                    )
                }
                return null
            }
            WM_DPICHANGED -> {
                val newDpi = low(wParam.toLong())
                if (newDpi > 0) owner.rescaled(newDpi.toFloat() / 96f)
                lastMonitor = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST.toUInt())
                val suggested = lParam.toCPointer<RECT>()?.pointed
                if (suggested != null) {
                    SetWindowPos(
                        hwnd, null,
                        suggested.left, suggested.top,
                        suggested.right - suggested.left, suggested.bottom - suggested.top,
                        (SWP_NOZORDER or SWP_NOACTIVATE or SWP_FRAMECHANGED).toUInt(),
                    )
                }
            }
            WM_SIZE -> if (wParam.toInt() != SIZE_MINIMIZED) {
                val w = low(lParam)
                val h = high(lParam)
                owner.resized(w, h)
                // Also at the size it had, as restored after it was minimized: Windows may have let go of what it showed.
                owner.exposed()
                if (drawn && w > 0 && h > 0) {
                    owner.renderNow()
                    ValidateRect(hwnd, null)
                }
            }
            WM_CLOSE -> owner.closeRequested()
            WM_SETFOCUS -> owner.focused(true)
            WM_KILLFOCUS -> owner.focused(false)
            WM_SETCURSOR -> if (low(lParam) == HTCLIENT) SetCursor(cursor) else return null
            // Alt alone opens no menu: the window has none, and its keys are the program's.
            WM_SYSCOMMAND -> if (wParam.toInt() and 0xfff0 == SC_KEYMENU) return 0 else return null
            WM_MOUSEMOVE -> {
                val x = signedLow(lParam).toFloat()
                val y = signedHigh(lParam).toFloat()
                val mods = pointerModifiers(wParam)
                val btns = pointerButtons(wParam)
                if (!tracking) {
                    memScoped {
                        val track = alloc<TRACKMOUSEEVENT>()
                        track.cbSize = sizeOf<TRACKMOUSEEVENT>().convert()
                        track.dwFlags = TME_LEAVE.toUInt()
                        track.hwndTrack = hwnd
                        TrackMouseEvent(track.ptr)
                    }
                    tracking = true
                    owner.pointer(PointerEventType.Enter, x, y, mods, buttons = btns)
                }
                lastX = x
                lastY = y
                owner.pointer(PointerEventType.Move, x, y, mods, buttons = btns)
            }
            WM_MOUSELEAVE -> if (tracking) {
                tracking = false
                owner.pointer(PointerEventType.Exit, lastX, lastY, liveModifiers())
            }
            WM_LBUTTONDOWN, WM_LBUTTONUP -> button(message == WM_LBUTTONDOWN, PointerButton.Primary, wParam, lParam)
            WM_RBUTTONDOWN, WM_RBUTTONUP -> button(message == WM_RBUTTONDOWN, PointerButton.Secondary, wParam, lParam)
            WM_MBUTTONDOWN, WM_MBUTTONUP -> button(message == WM_MBUTTONDOWN, PointerButton.Tertiary, wParam, lParam)
            WM_XBUTTONDOWN, WM_XBUTTONUP -> {
                button(message == WM_XBUTTONDOWN, if (high(wParam.toLong()) == XBUTTON1) PointerButton.Back else PointerButton.Forward, wParam, lParam)
                return 1
            }
            WM_MOUSEWHEEL, WM_MOUSEHWHEEL -> wheel(message == WM_MOUSEHWHEEL, wParam, lParam)
            WM_KEYDOWN, WM_SYSKEYDOWN, WM_KEYUP, WM_SYSKEYUP -> {
                val pressed = message == WM_KEYDOWN || message == WM_SYSKEYDOWN
                val scanCode = ((lParam shr 16) and 0xff).toInt()
                val extended = (lParam shr 24) and 1L != 0L
                owner.key(keyOfVirtualKey(wParam.toInt(), scanCode, extended), pressed, if (pressed) Win32.typed else 0, modifiers())
                // The system's own keys (Alt+F4, Alt+Space) still act.
                return if (message == WM_SYSKEYDOWN || message == WM_SYSKEYUP) null else 0
            }
            // A character no key press carried (an input method's, another program's): typed as it comes.
            WM_CHAR -> {
                val unit = wParam.toInt()
                if (unit !in 0xd800..0xdfff) {
                    owner.key(Key.Unknown, true, unit, modifiers())
                    owner.key(Key.Unknown, false, 0, modifiers())
                }
            }
            else -> return null
        }
        return 0
    }

    /** The pen that last came to the window, by Windows' id of it; null before one has. */
    private var penPointer: UInt? = null

    /** When it was last heard of. */
    private var penHeard: TimeSource.Monotonic.ValueTimeMark? = null

    /** Whether the last press of the mouse's left button was a copy of the pen's. */
    private var penPressed = false

    /**
     * Whether a mouse message is of the pen: [marked] as one the system made of a pen's, or by its moment, as the system
     * marks a drag's moves and release as a finger's. While the pen touches, and as it was just heard of, the mouse is where the pen has it. A wheel or
     * another button is no copy unless marked: a tablet's own dial and keys turn and press them with the pen in the air.
     */
    private fun followsPen(message: Int, marked: Boolean): Boolean = when (message) {
        WM_MOUSEMOVE -> marked || penInput.busy || penHeard?.let { it.elapsedNow() < PEN_FOLLOWED } == true
        WM_LBUTTONDOWN -> (marked || penInput.busy).also { penPressed = it }
        // A press left out has its release left out too.
        WM_LBUTTONUP -> (marked || penInput.busy || penPressed).also { penPressed = false }
        else -> marked
    }
    private val penInput = PenInput()

    private fun pen(events: List<PenEvent>) {
        if (events.isEmpty()) return
        val modifiers = liveModifiers()
        for (event in events) owner.pen(event, modifiers)
    }

    private fun button(pressed: Boolean, button: PointerButton, wParam: WPARAM, lParam: LPARAM) {
        // The window keeps the pointer while a button is held, so the release comes to it wherever it is.
        if (pressed) SetCapture(hwnd) else if (wParam.toInt() and HELD_BUTTONS == 0) ReleaseCapture()
        owner.pointer(
            if (pressed) PointerEventType.Press else PointerEventType.Release,
            signedLow(lParam).toFloat(), signedHigh(lParam).toFloat(), pointerModifiers(wParam), button, pointerButtons(wParam),
        )
    }

    private fun wheel(horizontal: Boolean, wParam: WPARAM, lParam: LPARAM) = memScoped {
        // A wheel's position is the screen's; its delta is in 120ths of a step, up (vertical) and right (horizontal) positive.
        val point = alloc<POINT>()
        point.x = signedLow(lParam)
        point.y = signedHigh(lParam)
        ScreenToClient(hwnd, point.ptr)
        val steps = (wParam.toLong() shr 16).toShort() / 120f
        val lines = Win32.wheelLines()
        val byPage = lines == WHEEL_PAGESCROLL
        owner.wheel(
            point.x.toFloat(), point.y.toFloat(), if (horizontal) Offset(steps, 0f) else Offset(0f, -steps), pointerModifiers(wParam),
            lines = if (byPage) 1 else lines.toInt(), byPage = byPage, precise = true, buttons = pointerButtons(wParam),
        )
    }

    private fun pointerButtons(wParam: WPARAM): PointerButtons {
        val state = low(wParam.toLong())
        return PointerButtons(
            isPrimaryPressed = state and MK_LBUTTON != 0,
            isSecondaryPressed = state and MK_RBUTTON != 0,
            isTertiaryPressed = state and MK_MBUTTON != 0,
            isBackPressed = state and MK_XBUTTON1 != 0,
            isForwardPressed = state and MK_XBUTTON2 != 0,
        )
    }

    // Mouse messages read MK_CONTROL/MK_SHIFT from wParam and live hardware state for Alt/Meta/AltGr, avoiding
    // stale per-thread GetKeyState after a modifier key is released while another window has focus.
    private fun pointerModifiers(wParam: WPARAM): PointerKeyboardModifiers {
        val state = low(wParam.toLong())
        return PointerKeyboardModifiers(
            isCtrlPressed = state and MK_CONTROL != 0,
            isMetaPressed = asyncHeld(VK_LWIN) || asyncHeld(VK_RWIN),
            isAltPressed = asyncHeld(VK_MENU),
            isShiftPressed = state and MK_SHIFT != 0,
            isAltGraphPressed = asyncHeld(VK_RMENU) && asyncHeld(VK_LCONTROL),
            isCapsLockOn = GetKeyState(VK_CAPITAL).toInt() and 1 != 0,
            isNumLockOn = GetKeyState(VK_NUMLOCK).toInt() and 1 != 0,
        )
    }

    private fun liveModifiers() = PointerKeyboardModifiers(
        isCtrlPressed = asyncHeld(VK_CONTROL),
        isMetaPressed = asyncHeld(VK_LWIN) || asyncHeld(VK_RWIN),
        isAltPressed = asyncHeld(VK_MENU),
        isShiftPressed = asyncHeld(VK_SHIFT),
        isAltGraphPressed = asyncHeld(VK_RMENU) && asyncHeld(VK_LCONTROL),
        isCapsLockOn = GetKeyState(VK_CAPITAL).toInt() and 1 != 0,
        isNumLockOn = GetKeyState(VK_NUMLOCK).toInt() and 1 != 0,
    )

    private fun modifiers() = PointerKeyboardModifiers(
        isCtrlPressed = held(VK_CONTROL),
        isMetaPressed = held(VK_LWIN) || held(VK_RWIN),
        isAltPressed = held(VK_MENU),
        isShiftPressed = held(VK_SHIFT),
        // AltGr: the right Alt with the left Ctrl Windows sends with it, as its own text input reads the pair.
        isAltGraphPressed = held(VK_RMENU) && held(VK_LCONTROL),
        isCapsLockOn = GetKeyState(VK_CAPITAL).toInt() and 1 != 0,
        isNumLockOn = GetKeyState(VK_NUMLOCK).toInt() and 1 != 0,
    )

    private fun held(key: Int) = GetKeyState(key).toInt() and 0x8000 != 0
    private fun asyncHeld(key: Int) = GetAsyncKeyState(key).toInt() and 0x8000 != 0

    private companion object {
        const val HELD_BUTTONS = MK_LBUTTON or MK_RBUTTON or MK_MBUTTON or MK_XBUTTON1 or MK_XBUTTON2
        /** GL_BGRA (OpenGL 1.2), a bitmap's order of the colours. */
        const val GL_BGRA = 0x80E1
        const val WM_DPICHANGED = 0x02E0
        const val WHEEL_PAGESCROLL = UInt.MAX_VALUE

        fun low(value: Long) = (value and 0xffff).toInt()
        fun high(value: Long) = ((value shr 16) and 0xffff).toInt()
        fun signedLow(value: Long) = (value and 0xffff).toShort().toInt()
        fun signedHigh(value: Long) = ((value shr 16) and 0xffff).toShort().toInt()
    }
}

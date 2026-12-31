@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package androidx.compose.ui.window

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.isNumpadCharacter
import androidx.compose.ui.input.key.isNumpadNavigation
import androidx.compose.ui.input.key.keyOfKeysym
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.SystemPointerIcon
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.X11Clipboard
import androidx.compose.ui.platform.systemClipboard
import androidx.compose.ui.platform.x11.*
import androidx.compose.ui.util.DesktopNativeMainThread
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.cinterop.*
import platform.posix.POLLIN
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.read
import platform.posix.write

// The windows on the X11 display (DISPLAY), drawn through OpenGL (GLX) or by the processor: Compose's native window (ComposeWindow.desktopNative.kt)
// as X11 does it.

internal actual object WindowSystem {
    actual val scale: Float get() = X11.scale

    actual fun open(owner: ComposeNativeWindow, title: String, width: Int, height: Int): SystemWindow =
        X11SystemWindow(owner, title, width, height)

    actual fun dispatchEvents() {
        memScoped {
            val display = X11.display
            val event = alloc<XEvent>()
            while (XPending(display) > 0) {
                XNextEvent(display, event.ptr)
                if (event.type == GenericEvent) {
                    X11.pens?.handle(event) { window, message -> X11.windows[window]?.penned(message) }
                    continue
                }
                if (XFilterEvent(event.ptr, 0UL) != 0) continue
                val target = event.xany.window
                val window = X11.windows[target]
                if (window != null) window.handle(event) else if (target == X11.clipboard.owner) X11.clipboard.handle(event)
            }
            // What the pens did since the last turn, however often the tablet is read.
            for (window in X11.windows.values.toList()) window.drawPen()
        }
        X11.present?.check()
    }

    actual val hasEvents: Boolean get() = XPending(X11.display) > 0

    actual fun waitForWork() = X11.waitForWork(X11.present?.waitMillis ?: -1)

    actual fun atNextRefresh(onRefresh: () -> Unit): Boolean {
        val present = X11.present ?: return false
        present.ask(onRefresh)
        return true
    }
}

internal object X11 {
    val display: CPointer<Display> = run {
        XInitThreads()
        XOpenDisplay(null) ?: error("No X11 display: DISPLAY names none that answers")
    }
    val screen = XDefaultScreen(display)
    val wmProtocols = XInternAtom(display, "WM_PROTOCOLS", 0)
    val wmDeleteWindow = XInternAtom(display, "WM_DELETE_WINDOW", 0)
    val inputMethod: XIM? = XOpenIM(display, null, null, null)
    val windows = LinkedHashMap<ULong, X11SystemWindow>()
    /** The display's clipboard, the windows' clipboard unless the program gives its own (systemClipboard). */
    val clipboard = X11Clipboard(display).also { if (systemClipboard == null) systemClipboard = it }
    val dropAtoms = X11Drop.Atoms(display)
    private val cursors = HashMap<Int, Cursor>()

    /** The screen's refreshes, where the server has Present. */
    val present: X11Present? by lazy { X11Present.of(display) }

    /** The pen tablets, where the server has XInput 2. */
    val pens: X11Pens? by lazy { X11Pens.of(display) }

    /** Whether a byte lies in [wakePipe] unread. One is enough: with one for each piece of work a full pipe held up the main thread, which alone empties it, for good. */
    private val woken = AtomicBoolean(false)

    /** A pipe the main thread waits on beside the display's connection: work queued from another thread wakes it. */
    private val wakePipe = IntArray(2).also { fds ->
        fds.usePinned { check(platform.posix.pipe(it.addressOf(0)) == 0) { "pipe() failed" } }
        DesktopNativeMainThread.wake = {
            if (woken.compareAndSet(expectedValue = false, newValue = true)) memScoped { val byte = alloc<ByteVar>(); write(fds[1], byte.ptr, 1u) }
        }
    }

    /** Device pixels per dp: Xft.dpi from the display's resources (as desktops set it), over 96. */
    val scale: Float = run {
        val resources = XResourceManagerString(display)?.toKString().orEmpty()
        val dpi = resources.lineSequence().firstOrNull { it.startsWith("Xft.dpi:") }?.substringAfter(':')?.trim()?.toFloatOrNull()
        if (dpi != null && dpi > 0f) dpi / 96f else 1f
    }

    init {
        XkbSetDetectableAutoRepeat(display, 1, null)
    }

    /**
     * The modifier bit AltGr sets: the one the display maps ISO_Level3_Shift to (Mod5 as XKB maps it), as AWT finds it;
     * 0 where no key is mapped to it.
     */
    val altGraphMask: UInt by lazy { maskOf(XK_ISO_Level3_Shift) }

    /** The modifier bit Num Lock sets, usually Mod2; 0 where no key is mapped to it. */
    val numLockMask: UInt by lazy { maskOf(XK_Num_Lock) }

    /** The modifier bit the display maps the key of [keysym] to; 0 where it has none. */
    private fun maskOf(keysym: Int): UInt {
        val code = XKeysymToKeycode(display, keysym.convert())
        val map = XGetModifierMapping(display)
        if (code.toInt() == 0 || map == null) return 0u
        try {
            val perModifier = map.pointed.max_keypermod
            val keys = map.pointed.modifiermap!!
            return (0 until 8).firstOrNull { m -> (0 until perModifier).any { keys[m * perModifier + it] == code } }?.let { 1u shl it } ?: 0u
        } finally {
            XFreeModifiermap(map)
        }
    }

    /**
     * The look of the display's windows that OpenGL can draw on; null where there is no OpenGL: the system has no libGL, or
     * the display no GLX. Calling a function of a library that isn't there ends the program, so it is looked for first.
     */
    val glxVisual: CPointer<XVisualInfo>? = if (!has("libGL.so.1") || glXQueryExtension(display, null, null) == 0) null else {
        val attributes = intArrayOf(
            GLX_RGBA, GLX_DOUBLEBUFFER, GLX_RED_SIZE, 8, GLX_GREEN_SIZE, 8, GLX_BLUE_SIZE, 8, GLX_ALPHA_SIZE, 8,
            GLX_STENCIL_SIZE, 8, 0,
        )
        attributes.usePinned { glXChooseVisual(display, screen, it.addressOf(0)) }
    }

    /** What plays the display's graphics card; null until a window has asked ([X11SystemWindow.openGl]). */
    var openGl: OpenGl? = null

    /** Whether the system has [library]. */
    fun has(library: String): Boolean = platform.posix.dlopen(library, platform.posix.RTLD_LAZY or platform.posix.RTLD_GLOBAL) != null

    fun cursor(shape: Int): Cursor = cursors.getOrPut(shape) { XCreateFontCursor(display, shape.toUInt()) }

    /** Waits until the display or the main thread's queue has work, or [timeoutMillis] passed (-1: without end). */
    fun waitForWork(timeoutMillis: Int) = memScoped {
        val fds = allocArray<pollfd>(2)
        fds[0].fd = XConnectionNumber(display)
        fds[0].events = POLLIN.toShort()
        fds[1].fd = wakePipe[0]
        fds[1].events = POLLIN.toShort()
        poll(fds, 2u, timeoutMillis)
        if (fds[1].revents.toInt() and POLLIN != 0) {
            val buffer = allocArray<ByteVar>(64)
            read(wakePipe[0], buffer, 64u)
            // Only after the read, or the next byte could be read with this one and the loop never woken. Work queued in between is found by the loop, which looks at the queue next.
            woken.store(false)
        }
    }
}

/**
 * Lets go of the pointer, which the window holds while a button is down in it, for the window manager to take: it moves or
 * sizes the window from then on (_NET_WM_MOVERESIZE), and the button's release goes to it. The interface is told of the
 * release now, after the event it is in.
 */
@InternalComposeUiApi
fun NativeWindow.letGoOfPointer() {
    if (isOpen) X11.windows[id]?.letGoOfPointer()
}

internal class X11SystemWindow(
    private val owner: ComposeNativeWindow,
    title: String,
    width: Int,
    height: Int,
) : SystemWindow {
    private val display = X11.display
    override val id: ULong
    private val visual: CPointer<Visual>?
    private val depth: Int

    /** The window's context, where the system has OpenGL; made as the window first draws through it. */
    private val gl: Lazy<GLXContext>?
    private val input: XIC?

    init {
        // One that OpenGL can draw on wherever there is any: the processor's pictures show on it too, should it be needed later.
        val glx = X11.glxVisual
        visual = if (glx != null) glx.pointed.visual else XDefaultVisual(display, X11.screen)
        depth = if (glx != null) glx.pointed.depth else XDefaultDepth(display, X11.screen)
        val root = XRootWindow(display, X11.screen)
        id = memScoped {
            val set = alloc<XSetWindowAttributes>()
            set.colormap = XCreateColormap(display, root, visual, AllocNone)
            set.event_mask = ExposureMask or KeyPressMask or KeyReleaseMask or ButtonPressMask or ButtonReleaseMask or
                PointerMotionMask or StructureNotifyMask or FocusChangeMask or EnterWindowMask or LeaveWindowMask or PropertyChangeMask
            XCreateWindow(
                display, root, 0, 0, width.toUInt(), height.toUInt(), 0u, depth, InputOutput.toUInt(),
                visual, (CWColormap or CWEventMask).toULong(), set.ptr,
            )
        }
        gl = glx?.let { lazy { glXCreateContext(display, it, null, 1) ?: error("No OpenGL context for the window") } }
        memScoped {
            val protocols = alloc<AtomVar>()
            protocols.value = X11.wmDeleteWindow
            XSetWMProtocols(display, id, protocols.ptr, 1)
        }
        setTitle(title)
        windowsAppId?.let { app ->
            memScoped {
                val hint = alloc<XClassHint>()
                hint.res_name = app.cstr.ptr
                hint.res_class = app.cstr.ptr
                XSetClassHint(display, id, hint.ptr)
            }
        }
        input = X11.inputMethod?.let { method ->
            XCreateIC(method, XNInputStyle, (XIMPreeditNothing or XIMStatusNothing).toLong(), XNClientWindow, id, XNFocusWindow, id, null)
        }
        X11.windows[id] = this
        X11.pens?.add(id)
    }

    /** X has no way to hold a mapped window back: its first frame is drawn as soon as it is mapped. */
    override fun show(drawFirst: () -> Unit) {
        XMapWindow(display, id)
        XSync(display, 0)
        drawFirst()
    }

    fun letGoOfPointer() = memScoped {
        XUngrabPointer(display, CurrentTime.toULong())
        val top = alloc<ULongVar>()
        val child = alloc<ULongVar>()
        val at = allocArray<IntVar>(4)
        val held = alloc<UIntVar>()
        if (XQueryPointer(display, id, top.ptr, child.ptr, at, at + 1, at + 2, at + 3, held.ptr) != 0 && held.value and Button1Mask.toUInt() != 0u) {
            val event = alloc<XEvent>()
            val up = event.xbutton
            up.type = ButtonRelease
            up.window = id
            up.root = top.value
            up.subwindow = 0u
            up.time = CurrentTime.toULong()
            up.x_root = at[0]
            up.y_root = at[1]
            up.x = at[2]
            up.y = at[3]
            up.state = held.value
            up.button = Button1.toUInt()
            up.same_screen = 1
            XSendEvent(display, id, 0, ButtonReleaseMask, event.ptr)
        }
        // The server has let go of it by when this returns, whatever connection the window manager is asked on.
        XSync(display, 0)
        Unit
    }

    override fun setTitle(title: String) {
        Xutf8SetWMProperties(display, id, title, title, null, 0, null, null, null)
    }

    /**
     * _NET_WM_ICON, the icon window managers and taskbars show: [icon] at each size they pick from, as a C long per
     * value (width, height, then ARGB pixels).
     */
    override fun setIcon(icon: Painter) {
        val values = ArrayList<Long>()
        for (side in ICON_SIDES) {
            values += side.toLong()
            values += side.toLong()
            for (pixel in icon.iconPixels(side)) values += pixel.toLong() and 0xffffffffL
        }
        memScoped {
            val data = allocArray<LongVar>(values.size)
            values.forEachIndexed { i, value -> data[i] = value }
            XChangeProperty(
                display, id, XInternAtom(display, "_NET_WM_ICON", 0), XA_CARDINAL, 32, PropModeReplace,
                data.reinterpret(), values.size,
            )
        }
        XFlush(display)
    }

    override fun setPointerIcon(icon: PointerIcon) {
        XDefineCursor(display, id, X11.cursor(cursorShape(icon)))
    }

    /** Known from the first frame on, as the display's first window asks its OpenGL what draws. */
    override val openGl: OpenGl
        get() {
            if (gl == null) return OpenGl.NONE
            return X11.openGl ?: run {
                makeCurrent()
                OpenGl.of(glGetString(GL_RENDERER.toUInt())?.reinterpret<ByteVar>()?.toKString()).also { X11.openGl = it }
            }
        }

    override fun pixels(width: Int, height: Int): WindowPixels = X11Pixels(display, id, visual, depth, width, height)

    override fun makeCurrent() {
        glXMakeCurrent(display, id, checkNotNull(gl) { "The X11 display has no OpenGL" }.value)
    }

    /**
     * The window's swaps return at once (swap interval 0): the screen's refreshes pace its frames ([atNextRefresh]), and a
     * swap that also waited for one would make each frame wait two. GLX_EXT_swap_control, else GLX_MESA_swap_control;
     * neither there, the driver's own interval stands.
     */
    override fun swapsAtOnce() {
        val ext = memScoped { glXGetProcAddressARB("glXSwapIntervalEXT".cstr.ptr.reinterpret()) }
        if (ext != null) {
            ext.reinterpret<CFunction<(CPointer<Display>?, ULong, Int) -> Unit>>()(display, id, 0)
            return
        }
        val mesa = memScoped { glXGetProcAddressARB("glXSwapIntervalMESA".cstr.ptr.reinterpret()) } ?: return
        mesa.reinterpret<CFunction<(UInt) -> Int>>()(0u)
    }

    override fun swap() {
        glXSwapBuffers(display, id)
    }

    override fun destroy() {
        X11.windows.remove(id)
        X11.pens?.remove(id)
        if (gl != null && gl.isInitialized()) {
            glXMakeCurrent(display, 0UL, null)
            glXDestroyContext(display, gl.value)
        }
        input?.let { XDestroyIC(it) }
        XDestroyWindow(display, id)
        XFlush(display)
    }

    fun handle(event: XEvent) {
        when (event.type) {
            MotionNotify -> if (isPens(event.xmotion.time, event.xmotion.state)) return
            EnterNotify, LeaveNotify -> if (isPens(event.xcrossing.time, event.xcrossing.state)) return
            // The wheel's steps (4 to 7) are never a pen's.
            ButtonPress, ButtonRelease -> if (event.xbutton.button !in 4u..7u && isPens(event.xbutton.time, event.xbutton.state)) return
        }
        when (event.type) {
            Expose -> owner.exposed()
            ConfigureNotify -> owner.resized(event.xconfigure.width, event.xconfigure.height)
            ClientMessage -> if (!drop.message(event.xclient) && event.xclient.message_type == X11.wmProtocols &&
                event.xclient.data.l[0].toULong() == X11.wmDeleteWindow) owner.closeRequested()
            SelectionNotify -> drop.answered(event.xselection)
            PropertyNotify -> drop.propertyChanged(event.xproperty)
            FocusIn -> { owner.focused(true); input?.let { XSetICFocus(it) } }
            FocusOut -> { owner.focused(false); input?.let { XUnsetICFocus(it) } }
            MotionNotify -> pointer(PointerEventType.Move, event.xmotion.x, event.xmotion.y, event.xmotion.state)
            EnterNotify -> pointer(PointerEventType.Enter, event.xcrossing.x, event.xcrossing.y, event.xcrossing.state)
            LeaveNotify -> pointer(PointerEventType.Exit, event.xcrossing.x, event.xcrossing.y, event.xcrossing.state)
            ButtonPress, ButtonRelease -> button(event.xbutton, pressed = event.type == ButtonPress)
            KeyPress, KeyRelease -> key(event, pressed = event.type == KeyPress)
        }
    }

    private fun pointer(type: PointerEventType, x: Int, y: Int, state: UInt, button: PointerButton? = null) {
        // The mouse is the pointer now, not a pen left in the air.
        if (pen.present && !pen.busy) for (event in pen.left()) owner.pen(event, modifiers(state))
        mouseOver = type != PointerEventType.Exit
        owner.pointer(type, x.toFloat(), y.toFloat(), modifiers(state), button)
    }

    /** Files dragged onto the window from another program. */
    private val drop = X11Drop(display, id, owner.fileDrag)

    private val pen = PenInput()

    /** The pen's readings since it last drew ([drawPen]): the ones that come together make one move. */
    private val penReadings = ArrayList<PenReading>()

    /** Whether a mouse is over the window; and the keys and buttons held, as the last copy of the pen's events told them. */
    private var mouseOver = false
    private var penState = 0u

    /** What a pen did over the window. */
    fun penned(message: PenMessage) {
        if (message.readings.isNotEmpty()) {
            penReadings += message.readings
            return
        }
        drawPen()
        for (event in pen.left()) owner.pen(event, modifiers(penState))
    }

    /** Hands the pen's readings that came to the interface. */
    fun drawPen() {
        if (penReadings.isEmpty()) return
        val events = pen.read(penReadings)
        penReadings.clear()
        if (events.isNotEmpty() && mouseOver) {
            // The pen is the pointer now, not the mouse.
            mouseOver = false
            val at = events.first().position
            owner.pointer(PointerEventType.Exit, at.x, at.y, modifiers(penState))
        }
        for (event in events) owner.pen(event, modifiers(penState))
    }

    /** Whether a pointer event at [time] with [state] is the server's copy of a pen's. */
    private fun isPens(time: ULong, state: UInt): Boolean {
        if (X11.pens?.isCopy(time) != true) return false
        penState = state
        return true
    }

    private fun button(event: XButtonEvent, pressed: Boolean) {
        // Buttons 4 to 7 are the wheel's steps: up, down, left, right; each is pressed and released at once.
        val step = when (event.button) {
            4u -> Offset(0f, -1f)
            5u -> Offset(0f, 1f)
            6u -> Offset(-1f, 0f)
            7u -> Offset(1f, 0f)
            else -> null
        }
        if (step != null) {
            if (pressed) owner.wheel(event.x.toFloat(), event.y.toFloat(), step, modifiers(event.state), WHEEL_LINES)
            return
        }
        val button = when (event.button) {
            1u -> PointerButton.Primary
            2u -> PointerButton.Tertiary
            3u -> PointerButton.Secondary
            8u -> PointerButton.Back
            9u -> PointerButton.Forward
            else -> PointerButton(event.button.toInt() - 1)
        }
        pointer(if (pressed) PointerEventType.Press else PointerEventType.Release, event.x, event.y, event.state, button)
    }

    /** The numpad's keys held down, by their keycodes, as their presses were told: Num Lock or Shift may change before one is released. */
    private val numpadHeld = HashMap<UInt, Key>()

    /**
     * The key of [event]: named by its unshifted keysym, except that a key of the numpad's digits is the digit where it types one,
     * which the display decides (by Num Lock and Shift, and by the keyboard's settings).
     */
    private fun keyOf(event: XEvent, pressed: Boolean): Key = memScoped {
        val code = event.xkey.keycode
        val plain = XLookupKeysym(event.xkey.ptr, 0).toLong()
        if (!isNumpadNavigation(plain)) return keyOfKeysym(plain)
        if (!pressed) numpadHeld.remove(code)?.let { return it }
        val typed = alloc<KeySymVar>()
        XLookupString(event.xkey.ptr, null, 0, typed.ptr, null)
        val key = keyOfKeysym(if (isNumpadCharacter(typed.value.toLong())) typed.value.toLong() else plain)
        if (pressed) numpadHeld[code] = key
        key
    }

    private fun key(event: XEvent, pressed: Boolean) = memScoped {
        val key = keyOf(event, pressed)
        var codePoint = 0
        if (pressed) {
            val buffer = allocArray<ByteVar>(32)
            val keysym = alloc<KeySymVar>()
            val status = alloc<IntVar>()
            val length = if (input != null) Xutf8LookupString(input, event.xkey.ptr, buffer, 31, keysym.ptr, status.ptr)
            else XLookupString(event.xkey.ptr, buffer, 31, keysym.ptr, null)
            if (length > 0) codePoint = buffer.readBytes(length).decodeToString().let { text ->
                if (text.isEmpty()) 0 else if (text[0].isHighSurrogate() && text.length > 1)
                    0x10000 + ((text[0].code - 0xd800) shl 10) + (text[1].code - 0xdc00) else text[0].code
            }
        }
        owner.key(key, pressed, codePoint, modifiers(event.xkey.state))
    }

    private fun modifiers(state: UInt) = PointerKeyboardModifiers(
        isCtrlPressed = state and ControlMask.toUInt() != 0u,
        isMetaPressed = state and Mod4Mask.toUInt() != 0u,
        isAltPressed = state and Mod1Mask.toUInt() != 0u,
        isShiftPressed = state and ShiftMask.toUInt() != 0u,
        isAltGraphPressed = state and X11.altGraphMask != 0u,
        isCapsLockOn = state and LockMask.toUInt() != 0u,
        isNumLockOn = state and X11.numLockMask != 0u,
    )

    private fun cursorShape(icon: PointerIcon): Int = when ((icon as? SystemPointerIcon)?.name) {
        "text" -> XC_xterm
        "pointer" -> XC_hand2
        "crosshair" -> XC_crosshair
        "ew-resize" -> XC_sb_h_double_arrow
        "ns-resize" -> XC_sb_v_double_arrow
        "nwse-resize" -> XC_bottom_right_corner
        "nesw-resize" -> XC_bottom_left_corner
        else -> XC_left_ptr
    }

    private companion object {
        /** The sizes a window's icon is given in, as desktops draw them: title bars, taskbars, switchers. */
        val ICON_SIDES = intArrayOf(16, 24, 32, 48, 64, 128, 256)

        /** Lines a wheel step scrolls, as the JVM's desktop reads a Linux wheel (MouseWheelEvent.scrollAmount). */
        const val WHEEL_LINES = 3
    }
}

@file:OptIn(InternalComposeUiApi::class, ExperimentalAtomicApi::class)

package androidx.compose.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.currentTimeMillis
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.notesDrawn
import androidx.compose.ui.input.key.InternalKeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.DesktopNativePen
import androidx.compose.ui.input.pointer.DesktopNativeWheel
import androidx.compose.ui.input.pointer.HistoricalChange
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isAltGraphPressed
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCapsLockOn
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isNumLockOn
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.navigationevent.BackNavigationEventInput
import androidx.compose.ui.platform.DefaultArchitectureComponentsOwner
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformPrefetchScheduler
import androidx.compose.ui.platform.WindowInfoImpl
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScenePointer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toDpSize
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.DesktopNativeMainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.enableSavedStateHandles
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.BackendRenderTarget
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.FramebufferFormat
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface
import org.jetbrains.skia.SurfaceColorFormat
import org.jetbrains.skia.SurfaceOrigin

// Compose's window for the native desktops, written once: the scene, its frames, its input and the main thread's loop.
// What each system does its own way (its windows, their OpenGL, its events, its refreshes) is behind WindowSystem
// and SystemWindow, one implementation each: X11 (linuxMain), Win32 (mingwMain).

interface WindowScope {
    /** The window that [Window] made. */
    val window: NativeWindow
}

/** A window of the system's, as [Window] made it. */
class NativeWindow internal constructor(internal val compose: ComposeNativeWindow) {
    /** The window's id on the system: an X11 `Window`, a Win32 `HWND`. */
    val id: ULong get() = compose.system.id

    var title: String
        get() = compose.title
        set(value) { compose.setTitle(value) }

    /** Closes the window; [runWindows] returns once no window is left. */
    fun close() = compose.dispose()

    /** Whether the window is still open: not yet closed. */
    val isOpen: Boolean get() = !compose.disposed

    /**
     * The window's picture as it is now, in device pixels: its frame is drawn at once, and read back from what Skia drew
     * rather than from the system, so nothing over the window, no desktop nobody sees and no graphics driver changes it.
     * What other programs or runtimes draw in windows of their own inside this one is not in it. It is the caller's to
     * close. On the main thread; null where there is none: while a window draws its frame, of a window closed or without a size.
     */
    fun capture(): Bitmap? = compose.capture()
}

/**
 * Opens a window drawing [content]: Compose's macOS Window, for Linux (X11) and Windows (Win32). It is drawn through
 * OpenGL, or by the processor alone where the system has no OpenGL or a processor would only play the graphics card
 * ([WindowGraphics.need]).
 * [onCloseRequest] runs when the person asks the system to close it; by default the window closes. The program then
 * runs [runWindows] on its main thread.
 */
fun Window(
    title: String = "ComposeWindow",
    size: DpSize = DpSize(800.dp, 600.dp),
    onCloseRequest: WindowScope.() -> Unit = { window.close() },
    icon: Painter? = null,
    content: @Composable WindowScope.() -> Unit,
) {
    ComposeNativeWindow(title, size, onCloseRequest, content).also { window -> icon?.let(window::setIcon) }
}

/**
 * [this] drawn [side] device pixels square, as Compose's desktop Window draws its icon: unpremultiplied ARGB, row by row.
 */
internal fun Painter.iconPixels(side: Int): IntArray {
    val bitmap = ImageBitmap(side, side)
    val size = Size(side.toFloat(), side.toFloat())
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), size) { with(this@iconPixels) { draw(size) } }
    return IntArray(side * side).also { bitmap.readPixels(it) }
}

/**
 * The main thread's event loop: the system's events, the work Compose and the program queue (DesktopNativeMainThread)
 * and each window's frames, until no window is left. Where the program paces frames itself ([windowFrames]) it draws
 * them, through [renderWindows]; else each turn draws the windows that want it.
 */
fun runWindows() {
    while (nativeWindows.isNotEmpty()) {
        DesktopNativeMainThread.runs()
        WindowSystem.dispatchEvents()
        val paced = windowFrames != null
        if (!paced) for (window in nativeWindows.toList()) window.renderIfNeeded()
        if ((paced || !windowsWantFrames) && !DesktopNativeMainThread.hasWork && !WindowSystem.hasEvents) {
            WindowSystem.waitForWork()
        }
    }
}

/**
 * Told each time a window comes to want a frame, where the program paces the windows' frames itself, as a frame
 * scheduler does at the screen's refreshes ([atNextRefresh]); it then draws them with [renderWindows]. Called on the thread
 * that asked, which may be any. Unset, each turn of [runWindows] draws the windows that want a frame.
 */
var windowFrames: (() -> Unit)? = null

/**
 * Where the program runs Compose's prefetch itself (a lazy list composing and measuring the rows it shows next), as a
 * frame scheduler does in the time between frames: asked once for each window [Window] opens, for that window's.
 * Unset, no window prefetches.
 */
@InternalComposeUiApi
var windowPrefetch: ((NativeWindow) -> PlatformPrefetchScheduler)? = null

/**
 * The app's id the system groups its windows by and matches to the app's desktop entry: on X11 each window's class
 * (WM_CLASS, the entry's StartupWMClass), given as the window opens. Set before the first window opens; null gives none.
 * Windows groups a process's windows by its program, and macOS by its bundle, so neither reads it.
 */
var windowsAppId: String? = null

/**
 * Work of the program's own that the windows' first OpenGL frame waits for, where the CPU can draw a window's frames until
 * then (Windows): what has to reach the graphics driver before the windows' first OpenGL programs do. The windows open as
 * early as without it, and draw through OpenGL once it has ended, however it ended: done, failed or cancelled. Work that
 * goes on for longer than 10 seconds is waited for no more. A window that has drawn through OpenGL goes on doing so.
 *
 * Set on the main thread, before the first window opens; null waits for nothing. Nothing on X11 reads it.
 */
var windowsOpenGlAfter: Job?
    get() = openGlWait?.work
    set(value) { openGlWait = value?.let(::OpenGlWait) }

private var openGlWait: OpenGlWait? = null

/** Whether the windows' OpenGL still waits for the program's work ([windowsOpenGlAfter]). On the main thread. */
internal val openGlWaits: Boolean get() = openGlWait?.over == false

/** Waits for [work] beside the main thread, which then has the windows draw through OpenGL. */
private class OpenGlWait(val work: Job) {
    private var waited = false

    val over: Boolean get() = waited || work.isCompleted

    init {
        if (!work.isCompleted) CoroutineScope(Dispatchers.Default).launch {
            withTimeoutOrNull(LONGEST_OPEN_GL_WAIT) { work.join() }
            DesktopNativeMainThread.dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                waited = true
                for (window in nativeWindows.toList()) window.openGlAllowed()
            })
        }
    }
}

/** Work that hangs must not leave the windows to the CPU for good. */
private val LONGEST_OPEN_GL_WAIT = 10.seconds

/** Runs the frame of each window that wants one; whether one drew. A frame in which nothing changed draws nothing. */
fun renderWindows(): Boolean {
    var drew = false
    for (window in nativeWindows.toList()) if (window.renderIfNeeded()) drew = true
    return drew
}

/** Whether a window wants a frame: its content changed, or what it shows waits for the next frame. */
val windowsWantFrames: Boolean get() = nativeWindows.any { it.needsRender }

/**
 * Calls [onRefresh] once, on the main thread, as the screen starts its next refresh, as the system tells it; false,
 * calling nothing, where it tells none. A screen asleep tells none: a tenth of a second on, the call comes anyway.
 */
fun atNextRefresh(onRefresh: () -> Unit): Boolean = WindowSystem.atNextRefresh(onRefresh)

/**
 * The OpenGL drawing of the window drawing its frame now, for content that shows what another graphics API made (a
 * picture imported through EXT_memory_object and EXT_semaphore), as the JVM's windows give theirs. On the main thread.
 */
object WindowGraphics {
    /**
     * The Skia context of the window drawing its frame now, its OpenGL context current: from before its content draws
     * until its [afterFrame] actions have run. Null outside a frame, and in a frame the processor draws: a first frame
     * shown before the window's OpenGL is ready, or every one, where none comes ([comes]).
     */
    val context: DirectContext? get() = drawingWindow?.context

    /**
     * Whether the window drawing now, or outside a frame the one opened first, draws through OpenGL, now or once that is
     * ready. False where the processor draws it: the system has no OpenGL, or plays the graphics card itself and nothing
     * [need]s it.
     */
    val comes: Boolean get() = (drawingWindow ?: nativeWindows.firstOrNull())?.let { it.context != null || it.system.openGl.let { gl -> gl == OpenGl.NOT_YET || gl.draws } } ?: true

    /**
     * Has the windows draw through OpenGL wherever the system has any, also where the processor plays the graphics card
     * and would draw them faster by itself: for content that cannot do without [context]. Those open draw again. For the
     * rest of the program; on the main thread.
     */
    fun need() {
        if (openGlNeeded) return
        openGlNeeded = true
        for (window in nativeWindows.toList()) window.openGlAllowed()
    }

    /**
     * Runs [action] once, after the frame of the window drawing now is flushed and swapped, its OpenGL context still
     * current: where what the frame read is handed back (a semaphore signalled, then flushed). A frame in which nothing
     * changed draws nothing, and its actions run as it ends. Called outside a frame, it runs after the next frame of any window.
     */
    fun afterFrame(action: () -> Unit) {
        drawingWindow?.afterFrame?.add(action) ?: afterNextFrame.add(action)
    }
}

/** Whether content needs OpenGL ([WindowGraphics.need]). */
private var openGlNeeded = false

/** What the person or a test has the windows drawn by, whatever the system has: Skiko's own setting on the JVM. */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
private val chosen: String? = platform.posix.getenv("SKIKO_RENDER_API")?.toKString()?.uppercase()

/** A window's OpenGL. */
internal enum class OpenGl {
    /** Still being set up. */
    NOT_YET,

    /** The system has none. */
    NONE,

    /** The processor plays the graphics card. */
    EMULATED,
    CARD;

    /** Whether a window with it draws through it. */
    val draws: Boolean
        get() = when (this) {
            NOT_YET, NONE -> false
            EMULATED -> if (chosen == "OPENGL") true else chosen?.startsWith("SOFTWARE") != true && openGlNeeded
            CARD -> chosen?.startsWith("SOFTWARE") != true
        }

    companion object {
        /** Which it is by OpenGL's own name for what draws ([GL_RENDERER]): Mesa's two, and Windows' own OpenGL. */
        fun of(renderer: String?): OpenGl =
            if (renderer != null && EMULATORS.any { renderer.contains(it, ignoreCase = true) }) EMULATED else CARD

        private val EMULATORS = listOf("llvmpipe", "softpipe", "swrast", "Software Rasterizer", "SwiftShader", "GDI Generic", "Microsoft Basic Render")
    }
}

/** The window drawing its frame now, from before its content draws until its [WindowGraphics.afterFrame] actions have run. */
private var drawingWindow: ComposeNativeWindow? = null

/** What runs after the next frame of any window ([WindowGraphics.afterFrame] outside a frame). */
private val afterNextFrame = ArrayList<() -> Unit>()

/** The windows open, in the order they opened. */
internal val nativeWindows = ArrayList<ComposeNativeWindow>()

/**
 * What a system does for the windows: its own events, waiting for work, its screen's refreshes, the device pixels per dp
 * its desktop sets. One object a system (X11, Win32); the main thread alone calls it.
 */
internal expect object WindowSystem {
    /** Device pixels per dp. */
    val scale: Float

    /** Opens a window of the system's for [owner], [width] by [height] device pixels, not yet shown. */
    fun open(owner: ComposeNativeWindow, title: String, width: Int, height: Int): SystemWindow

    /** Hands each event the system has waiting to its window. */
    fun dispatchEvents()

    /** Whether the system has events waiting. */
    val hasEvents: Boolean

    /** Waits until the system or the main thread's queue has work, or the next refresh asked for is due. */
    fun waitForWork()

    /** As [androidx.compose.ui.window.atNextRefresh]. */
    fun atNextRefresh(onRefresh: () -> Unit): Boolean
}

/** One window of the system's, and its OpenGL context. */
internal interface SystemWindow {
    val id: ULong
    fun setTitle(title: String)

    /** Gives the window [icon], drawn at each size the system shows window icons at ([iconPixels]). */
    fun setIcon(icon: Painter)
    fun setPointerIcon(icon: PointerIcon)
    /** Puts the window on the screen. [drawFirst] draws its first frame, so that it is never seen without one. */
    fun show(drawFirst: () -> Unit)

    /**
     * The window's OpenGL. A system may set it up on a thread of its own as the window opens (Win32, where the driver takes
     * most of the time a window takes to open), and there the program's own work may hold it back too ([openGlWaits]); until
     * then the processor draws the window's frames ([pixels]), and then the window is told to draw again
     * ([ComposeNativeWindow.openGlAllowed]).
     */
    val openGl: OpenGl

    /** Memory for a picture of the window, [width] by [height], drawn by the processor. */
    fun pixels(width: Int, height: Int): WindowPixels

    /** Makes the window's OpenGL context the thread's. */
    fun makeCurrent()

    /** Where the context is new: its swaps return at once, the screen's refreshes pacing the frames ([atNextRefresh]). */
    fun swapsAtOnce()

    /** Updates the OpenGL viewport after a window resize before recreating the Skia render target. */
    fun resizeViewport(width: Int, height: Int) = Unit

    /** Shows the frame drawn. */
    fun swap()

    /** Closes the window and its context. */
    fun destroy()
}

/**
 * A window's Compose: its scene, drawn through Skia on the window's OpenGL framebuffer; the system's adapter hands it
 * the window's events, in device pixels.
 */
internal class ComposeNativeWindow(
    title: String,
    size: DpSize,
    private val onCloseRequest: WindowScope.() -> Unit,
    content: @Composable WindowScope.() -> Unit,
) : WindowScope {
    override val window = NativeWindow(this)
    var title = title
        private set
    private val wantsFrame = AtomicBoolean(true)

    /**
     * Whether the window wants a frame: set from any thread (what waits for a frame may wait on another), so it is set before
     * the frame is asked for. Asked first, the frame could run before it was set and draw nothing, and the next asks, finding
     * it set, would ask for none.
     */
    var needsRender: Boolean
        get() = wantsFrame.load()
        private set(value) {
            if (wantsFrame.exchange(value) || !value) return
            val paced = windowFrames
            // Where no program paces the frames, [runWindows] draws them, and may be waiting for events.
            if (paced != null) paced() else DesktopNativeMainThread.wake()
        }
    var disposed = false
        private set
    private var width = (size.width.value * WindowSystem.scale).toInt()
    private var height = (size.height.value * WindowSystem.scale).toInt()

    private val windowInfo = WindowInfoImpl().apply { isWindowFocused = true }
    private val archComponentsOwner = DefaultArchitectureComponentsOwner()
    /** Hears an Escape that nothing in the window used, which closes the popup that opened last. */
    private val unusedKeys = BackNavigationEventInput()
    private val frameRecomposer = FrameRecomposer(DesktopNativeMainThread.dispatcher) { needsRender = true }
    private val frames = SceneFrames { needsRender = true }
    private val emptyContext = PlatformContext.Empty()
    private val platformContext: PlatformContext = object : PlatformContext by emptyContext {
        override val windowInfo get() = this@ComposeNativeWindow.windowInfo
        override val architectureComponentsOwner get() = archComponentsOwner
        override fun setPointerIcon(pointerIcon: PointerIcon) = system.setPointerIcon(pointerIcon)
        override val prefetchScheduler = windowPrefetch?.invoke(window) ?: emptyContext.prefetchScheduler
    }
    init {
        // Compose's Skia implementations of its graphics and text, as Compose's own windows register them (macOS's).
        registerSkikoComposeImplementation()
    }

    private val scene = CanvasLayersComposeScene(
        frameRecomposer = frameRecomposer,
        platformContext = platformContext,
        invalidateLayout = frames::invalidated,
        invalidateDraw = frames::invalidated,
    )
    /** Files another program drags over the window. */
    val fileDrag = FileDrag(scene.rootDragAndDropNode)

    internal val system: SystemWindow = WindowSystem.open(this, title, width, height)
    internal var context: DirectContext? = null
        private set

    /** What runs after this window's frame drawing now is swapped ([WindowGraphics.afterFrame]). */
    internal val afterFrame = ArrayList<() -> Unit>()
    private var surface: Surface? = null
    private var target: BackendRenderTarget? = null

    /** The window's picture where the processor draws it; [unseen] where the window has lost what it showed of it. */
    private var picture: ProcessorDrawing? = null
    private var unseen = false
    private val start = TimeSource.Monotonic.markNow()

    /** Whether the frame drawing now is to be read back, and what was read of it ([capture]). */
    private var capturing = false
    private var captured: Bitmap? = null

    init {
        nativeWindows += this
        scene.density = Density(WindowSystem.scale)
        scene.size = IntSize(width, height)
        archComponentsOwner.navigationEventDispatcherOwner.navigationEventDispatcher.addInput(unusedKeys)
        scene.setContent { content() }
        archComponentsOwner.enableSavedStateHandles()
        archComponentsOwner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        // Shown with its first frame drawn: a window shown before it has one is blank until it does.
        system.show { renderIfNeeded() }
    }

    fun setTitle(value: String) {
        title = value
        system.setTitle(value)
    }

    fun setIcon(icon: Painter) = system.setIcon(icon)

    fun dispose() {
        if (disposed) return
        disposed = true
        nativeWindows -= this
        archComponentsOwner.navigationEventDispatcherOwner.navigationEventDispatcher.removeInput(unusedKeys)
        archComponentsOwner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        archComponentsOwner.viewModelStore.clear()
        scene.close()
        frameRecomposer.close()
        if (context != null) system.makeCurrent()
        surface?.close()
        target?.close()
        context?.close()
        closePicture()
        system.destroy()
    }

    /** Draws the window synchronously when safe (not already inside a draw pass), used during Win32 modal resize loops. */
    fun renderNow() {
        if (drawingWindow == null) renderIfNeeded()
    }

    /** As [NativeWindow.capture]. */
    fun capture(): Bitmap? {
        if (drawingWindow != null || disposed) return null
        frames.lost()
        capturing = true
        try {
            renderIfNeeded()
            return captured
        } finally {
            capturing = false
            captured = null
        }
    }

    /** The window moved to a display with scale [scale] device pixels per dp. */
    fun rescaled(scale: Float) {
        if (scale <= 0f || scene.density.density == scale) return
        scene.density = Density(scale)
        frames.lost()
    }

    /**
     * Runs the window's frame where it wants one; whether it drew. One wanted only by what waits for a frame
     * (withFrameNanos) draws nothing where that changes nothing.
     */
    fun renderIfNeeded(): Boolean {
        if (!needsRender || disposed || width <= 0 || height <= 0) return false
        needsRender = false
        check(drawingWindow == null) { "a window draws its frame while another draws" }
        drawingWindow = this
        val drew: Boolean
        try {
            drew = runFrame()
            // After the swap, the window's OpenGL context still current: what its frame read is handed back. What these
            // ask to run after the frame runs after the window's next.
            val after = afterFrame.toList() + afterNextFrame
            afterFrame.clear()
            afterNextFrame.clear()
            for (action in after) action()
        } finally {
            drawingWindow = null
        }
        return drew
    }

    /** Runs the frame and shows what it draws: on the window's OpenGL framebuffer, or by the processor. */
    private fun runFrame(): Boolean {
        val byOpenGl = context != null || system.openGl.draws
        // Current before anything of the frame runs, as what leaves the composition may free what it held there.
        if (byOpenGl) system.makeCurrent()
        val size = IntSize(width, height)
        windowInfo.containerSize = size
        windowInfo.containerDpSize = size.toSize().toDpSize(scene.density)
        return frames.run(scene, frameRecomposer, start.elapsedNow().inWholeNanoseconds) {
            // What ran in the frame may have closed the window.
            if (!disposed) if (byOpenGl) drawByOpenGl() else drawByProcessor()
        }
    }

    private fun drawByProcessor() {
        val picture = picture ?: ProcessorDrawing(system.pixels(width, height)).also {
            picture = it
            unseen = true
            notesDrawn = true
        }
        val changed = picture.draw(scene::draw)
        if (capturing) captured = picture.read()
        if (unseen) picture.pixels.show(listOf(IntRect(0, 0, picture.pixels.width, picture.pixels.height)))
        else if (changed.isNotEmpty()) picture.pixels.show(changed)
        unseen = false
    }

    private fun closePicture() {
        picture?.close()
        picture = null
        notesDrawn = nativeWindows.any { it.picture != null }
    }

    private fun drawByOpenGl() {
        val context = context ?: DirectContext.makeGL().also {
            context = it
            closePicture()
            system.swapsAtOnce()
        }
        val surface = surface ?: run {
            system.resizeViewport(width, height)
            context.resetAll()
            val target = BackendRenderTarget.makeGL(width, height, 0, 8, 0, FramebufferFormat.GR_GL_RGBA8)
            this.target = target
            Surface.makeFromBackendRenderTarget(context, target, SurfaceOrigin.BOTTOM_LEFT, SurfaceColorFormat.RGBA_8888, ColorSpace.sRGB)
                ?.also { surface = it } ?: error("Skia made no surface for the window's OpenGL framebuffer")
        }
        if (capturing) drawAndRead(context, surface) else draw(surface.canvas)
        context.flush()
        system.swap()
    }

    /**
     * Draws the frame on a picture of its own, read back, and that on the window's framebuffer. The framebuffer's own pixels
     * are the system's: OpenGL leaves undefined what it holds of a window that is hidden or covered.
     */
    private fun drawAndRead(context: DirectContext, window: Surface) {
        val own = Surface.makeRenderTarget(context, false, ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL, ColorSpace.sRGB))
        // None as large as the window: the frame is drawn, and there is no picture of it.
            ?: return draw(window.canvas)
        try {
            draw(own.canvas)
            captured = own.read(width, height)
            window.canvas.clear(0)
            val image = own.makeImageSnapshot()
            window.canvas.drawImage(image, 0f, 0f)
            image.close()
        } finally {
            own.close()
        }
    }

    /** The scene's picture drawn on [canvas]. */
    private fun draw(canvas: org.jetbrains.skia.Canvas) {
        canvas.clear(0)
        scene.draw(canvas.asComposeCanvas())
    }

    /** The window's content was lost: it draws again. */
    fun exposed() {
        unseen = true
        frames.lost()
    }

    /** What its OpenGL waited for has ended ([windowsOpenGlAfter]): it draws again through OpenGL, or as that is set up. */
    fun openGlAllowed() {
        if (context == null && system.openGl.draws) frames.lost()
    }

    /** The window is now [w] by [h] device pixels. */
    fun resized(w: Int, h: Int) {
        if (w == width && h == height) return
        width = w
        height = h
        surface?.close(); surface = null
        target?.close(); target = null
        closePicture()
        scene.size = IntSize(w, h)
        frames.lost()
    }

    /** The person asked the system to close the window. */
    fun closeRequested() = onCloseRequest()

    fun focused(focused: Boolean) {
        windowInfo.isWindowFocused = focused
        // Keys released in another program's window aren't told to this one.
        if (!focused) windowInfo.keyboardModifiers = PointerKeyboardModifiers()
    }

    fun pointer(type: PointerEventType, x: Float, y: Float, modifiers: PointerKeyboardModifiers, button: PointerButton? = null, buttons: PointerButtons? = null) {
        windowInfo.keyboardModifiers = modifiers
        scene.sendPointerEvent(eventType = type, position = Offset(x, y), buttons = buttons, keyboardModifiers = modifiers, button = button)
    }

    /**
     * A pen's [event]: a touch as a stylus's or an eraser's with its pressure, one in the air as a mouse's. The readings
     * it took on the way go with it, their places as the change's history and all of each as its nativeEvent.
     */
    fun pen(event: PenEvent, modifiers: PointerKeyboardModifiers) {
        windowInfo.keyboardModifiers = modifiers
        val now = currentTimeMillis()
        val ended = event.samples.last().timeMillis
        scene.sendPointerEvent(
            eventType = event.type,
            pointers = listOf(
                ComposeScenePointer(
                    id = PointerId(0),
                    position = event.position,
                    pressed = event.held != null,
                    type = if (!event.touch) PointerType.Mouse else if (event.eraser) PointerType.Eraser else PointerType.Stylus,
                    pressure = event.pressure,
                    historical = event.samples.dropLast(1).map { HistoricalChange(now - (ended - it.timeMillis), it.position) },
                ),
            ),
            buttons = PointerButtons(
                isPrimaryPressed = event.held == PointerButton.Primary,
                isSecondaryPressed = event.held == PointerButton.Secondary,
                isTertiaryPressed = event.held == PointerButton.Tertiary,
            ),
            keyboardModifiers = modifiers,
            timeMillis = now,
            nativeEvent = DesktopNativePen(event.samples),
            button = event.button,
        )
    }

    /** A wheel turned by [delta] steps (positive: down, right), each [lines] lines, unless [byPage]. */
    fun wheel(x: Float, y: Float, delta: Offset, modifiers: PointerKeyboardModifiers, lines: Int, byPage: Boolean = false, precise: Boolean = false, buttons: PointerButtons? = null) {
        windowInfo.keyboardModifiers = modifiers
        scene.sendPointerEvent(
            eventType = PointerEventType.Scroll,
            position = Offset(x, y),
            scrollDelta = delta,
            buttons = buttons,
            keyboardModifiers = modifiers,
            nativeEvent = DesktopNativeWheel(scrollAmount = lines, byPage = byPage, precise = precise),
        )
    }

    /** A key pressed or released; [codePoint] the character it types, 0 where none. As in Compose's own windows, an Escape that nothing used goes back: it closes a popup. */
    fun key(key: Key, pressed: Boolean, codePoint: Int, modifiers: PointerKeyboardModifiers) {
        windowInfo.keyboardModifiers = modifiers.after(key, pressed)
        val event = KeyEvent(
            InternalKeyEvent(
                key = key,
                type = if (pressed) KeyEventType.KeyDown else KeyEventType.KeyUp,
                codePoint = codePoint,
                modifiers = modifiers,
                // Non-null so ComposeSceneInputHandler.withTrackedModifiers never replaces OS modifiers with
                // DefaultPointerStateTracker (which sticks if a modifier is released while unfocused).
                nativeEvent = NATIVE_KEY_EVENT,
            )
        )
        if (!scene.sendKeyEvent(event)) unusedKeys.onKeyEvent(event)
    }
}

/** These once [key] is [pressed] or released: X11 tells a key's event with what was held before it. */
private fun PointerKeyboardModifiers.after(key: Key, pressed: Boolean) = PointerKeyboardModifiers(
    isCtrlPressed = if (key == Key.CtrlLeft || key == Key.CtrlRight) pressed else isCtrlPressed,
    isMetaPressed = if (key == Key.MetaLeft || key == Key.MetaRight) pressed else isMetaPressed,
    isAltPressed = if (key == Key.AltLeft || key == Key.AltRight) pressed else isAltPressed,
    isShiftPressed = if (key == Key.ShiftLeft || key == Key.ShiftRight) pressed else isShiftPressed,
    isAltGraphPressed = isAltGraphPressed,
    isCapsLockOn = isCapsLockOn,
    isNumLockOn = isNumLockOn,
)

private object NATIVE_KEY_EVENT

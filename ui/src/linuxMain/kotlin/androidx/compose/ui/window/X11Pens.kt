@file:OptIn(ExperimentalForeignApi::class)

package androidx.compose.ui.window

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.DesktopNativePen
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.platform.x11.*
import kotlinx.cinterop.*
import platform.posix.RTLD_NOW
import platform.posix.dlopen
import platform.posix.dlsym

/**
 * The X server's pens over the windows, through XInput 2: the tablet's own device tells its pressure, lean and place
 * finer than a pixel, while the pointer the server moves with it goes on giving its events as ever, which are then told
 * apart by their time ([isCopy]). Only the pens' own devices are listened to, so the mouse's events stay as they are.
 * libXi is the system's own, opened as it is there and done without where it is not; its structures are read by their
 * fields' places in them on 64-bit systems.
 */
internal class X11Pens private constructor(
    private val display: CPointer<Display>,
    private val opcode: Int,
    private val selectEvents: CPointer<CFunction<(CPointer<Display>, ULong, COpaquePointer, Int) -> Int>>,
    private val queryDevice: CPointer<CFunction<(CPointer<Display>, Int, CPointer<IntVar>) -> CPointer<ByteVar>?>>,
    private val freeDeviceInfo: CPointer<CFunction<(CPointer<ByteVar>) -> Unit>>,
) {
    private val pens = HashMap<Int, X11Pen>()
    private val windows = HashSet<ULong>()

    /** When a pen last did something, by the server's clock; and whether one touches or holds a button. */
    private var lastTime = 0uL
    private var ever = false
    private val holds: Boolean get() = pens.values.any { it.holds }

    init {
        listen(XRootWindow(display, XDefaultScreen(display)), ALL_DEVICES, HIERARCHY_CHANGED)
        findPens()
    }

    fun add(window: ULong) {
        windows += window
        for (device in pens.keys) listen(window, device, *PEN_EVENTS)
    }

    fun remove(window: ULong) {
        windows -= window
    }

    /** Whether a pointer event at [time] is the server's of what a pen did, which the pen's own said first. */
    fun isCopy(time: ULong): Boolean = ever && (holds || (time - lastTime).toLong() in -SAME_MOMENT_MS..SAME_MOMENT_MS)

    /** Reads [event], a GenericEvent: which window it is for and what the pen did there, to [said]. */
    fun handle(event: XEvent, said: (window: ULong, message: PenMessage) -> Unit) {
        val cookie = event.xcookie
        if (cookie.extension != opcode || XGetEventData(display, cookie.ptr) == 0) return
        try {
            if (cookie.evtype == HIERARCHY_CHANGED) return findPens()
            val data = cookie.data?.reinterpret<ByteVar>() ?: return
            val pen = pens[data.at<IntVar>(48).value] ?: return
            val message = pen.message(cookie.evtype, data) ?: return
            lastTime = data.at<ULongVar>(40).value
            ever = true
            said(data.at<ULongVar>(72).value, message)
        } finally {
            XFreeEventData(display, cookie.ptr)
        }
    }

    /** Has the server tell of [events] of [device] over [window]; a device gone meanwhile is no error of the program's. */
    private fun listen(window: ULong, device: Int, vararg events: Int) = memScoped {
        // XIEventMask: deviceid, mask_len, mask.
        val bits = allocArray<ByteVar>(4)
        for (i in 0 until 4) bits[i] = 0
        for (event in events) bits[event / 8] = (bits[event / 8].toInt() or (1 shl (event % 8))).toByte()
        val mask = allocArray<LongVar>(2)
        mask.reinterpret<IntVar>()[0] = device
        mask.reinterpret<IntVar>()[1] = 4
        mask[1] = bits.rawValue.toLong()
        XSync(display, 0)
        val handler = XSetErrorHandler(staticCFunction { _, _ -> 0 })
        selectEvents(display, window, mask, 1)
        XSync(display, 0)
        XSetErrorHandler(handler)
    }

    /** The pens there are now: some come only as the pen first nears its tablet. */
    private fun findPens() = memScoped {
        val labels = X11Pen.Labels(
            XInternAtom(display, "Abs Pressure", 1), XInternAtom(display, "Abs Tilt X", 1), XInternAtom(display, "Abs Tilt Y", 1),
        )
        val count = alloc<IntVar>()
        val infos = queryDevice(display, ALL_DEVICES, count.ptr) ?: return@memScoped
        val found = HashMap<Int, X11Pen>()
        for (i in 0 until count.value) {
            val info = (infos + i * X11Pen.DEVICE_INFO_SIZE)!!
            X11Pen.of(info, labels)?.let { found[info.at<IntVar>(0).value] = it }
        }
        freeDeviceInfo(infos)
        pens.keys.retainAll(found.keys)
        for ((device, pen) in found) {
            if (device in pens) continue
            pens[device] = pen
            for (window in windows) listen(window, device, *PEN_EVENTS)
        }
    }

    companion object {
        private const val SAME_MOMENT_MS = 20L
        private const val ALL_DEVICES = 0
        private const val HIERARCHY_CHANGED = 11
        private val PEN_EVENTS = intArrayOf(X11Pen.BUTTON_PRESS, X11Pen.BUTTON_RELEASE, X11Pen.MOTION, X11Pen.LEAVE)

        /** The pens of [display]; null where its server has no XInput 2, or the system no libXi. */
        fun of(display: CPointer<Display>): X11Pens? = memScoped {
            val library = dlopen("libXi.so.6", RTLD_NOW) ?: return null
            val version = dlsym(library, "XIQueryVersion")?.reinterpret<CFunction<(CPointer<Display>, CPointer<IntVar>, CPointer<IntVar>) -> Int>>() ?: return null
            val opcode = alloc<IntVar>()
            val ignored = allocArray<IntVar>(2)
            if (XQueryExtension(display, "XInputExtension", opcode.ptr, ignored, ignored + 1) == 0) return null
            val major = alloc<IntVar>().apply { value = 2 }
            val minor = alloc<IntVar>().apply { value = 2 }
            if (version(display, major.ptr, minor.ptr) != 0) return null
            X11Pens(
                display, opcode.value,
                dlsym(library, "XISelectEvents")?.reinterpret() ?: return null,
                dlsym(library, "XIQueryDevice")?.reinterpret() ?: return null,
                dlsym(library, "XIFreeDeviceInfo")?.reinterpret() ?: return null,
            )
        }
    }
}

/** What an event says a pen did: [readings] of it, or, with none, that it left the window. */
internal class PenMessage(val readings: List<PenReading>)

/** A pen's device: its axes, null for those it lacks, and which of its first three buttons are down. */
internal class X11Pen(private val eraser: Boolean, private val pressure: Axis?, private val tiltX: Axis?, private val tiltY: Axis?) {
    /** One of the axes: its number, and what it gives from least to most. */
    class Axis(val number: Int, val least: Double, val most: Double) {
        var value = Double.NaN
    }

    /** The atoms of the axes a pen has, as drivers label them; 0 where no device has one. */
    class Labels(val pressure: ULong, val tiltX: ULong, val tiltY: ULong)

    private val axes = listOfNotNull(pressure, tiltX, tiltY)
    private val down = BooleanArray(4)

    /** Whether it touches or holds a button. */
    val holds: Boolean get() = down.any { it }

    /** What the XIDeviceEvent (or, for a leave, XILeaveEvent) at [data] of [kind] says it did; null for nothing. */
    fun message(kind: Int, data: CPointer<ByteVar>): PenMessage? {
        // XIDeviceEvent: type, serial, send_event, display, extension, evtype, time, deviceid, sourceid, detail, root,
        // event, child, root_x, root_y, event_x, event_y, flags, buttons (mask_len, mask), valuators (mask_len, mask, values).
        val button = data.at<IntVar>(56).value
        when (kind) {
            BUTTON_PRESS, BUTTON_RELEASE -> if (button in 1..3) down[button] = kind == BUTTON_PRESS
            MOTION -> {}
            // Left mid stroke, the pen still draws here until it lifts, as it holds the pointer.
            LEAVE -> return if (holds) null else PenMessage(emptyList())
            else -> return null
        }
        // The axes an event tells are those whose bits are set, each one's value in turn.
        val mask = data.at<CPointerVar<ByteVar>>(152).value
        val values = data.at<CPointerVar<DoubleVar>>(160).value
        var index = 0
        if (mask != null && values != null) for (number in 0 until data.at<IntVar>(144).value * 8) {
            if (mask[number / 8].toInt() and (1 shl (number % 8)) == 0) continue
            val value = values[index++]
            for (axis in axes) if (axis.number == number) axis.value = value
        }
        return PenMessage(listOf(reading(Offset(data.at<DoubleVar>(104).value.toFloat(), data.at<DoubleVar>(112).value.toFloat()), data.at<LongVar>(40).value)))
    }

    private fun reading(at: Offset, timeMillis: Long): PenReading {
        val touches = down[1]
        fun lean(axis: Axis?) = axis?.value?.takeIf { !it.isNaN() }?.coerceIn(-90.0, 90.0)?.toFloat() ?: 0f
        return PenReading(
            DesktopNativePen.Sample(
                position = at,
                pressure = when {
                    !touches -> 0f
                    pressure == null || pressure.value.isNaN() -> 1f
                    else -> ((pressure.value - pressure.least) / (pressure.most - pressure.least)).toFloat().coerceIn(0f, 1f)
                },
                contact = touches,
                eraser = eraser,
                tiltX = lean(tiltX),
                tiltY = lean(tiltY),
                rotation = 0f,
                timeMillis = timeMillis,
            ),
            inRange = true,
            barrel = down[3],
            click = if (down[2]) PointerButton.Tertiary else if (down[3] && !touches) PointerButton.Secondary else null,
        )
    }

    companion object {
        // XInput 2's events.
        const val BUTTON_PRESS = 4
        const val BUTTON_RELEASE = 5
        const val MOTION = 6
        const val LEAVE = 8

        const val DEVICE_INFO_SIZE = 40
        private const val SLAVE_POINTER = 3
        private const val VALUATOR_CLASS = 2

        /**
         * The pen the XIDeviceInfo at [info] tells of; null for what is no pen: a device that says no pressure, or one of
         * the server's own pointers. A tablet's eraser is a device of its own, named so by every driver.
         */
        fun of(info: CPointer<ByteVar>, labels: Labels): X11Pen? {
            // XIDeviceInfo: deviceid, name, use, attachment, enabled, num_classes, classes.
            if (info.at<IntVar>(16).value != SLAVE_POINTER) return null
            val classes = info.at<CPointerVar<CPointerVar<ByteVar>>>(32).value ?: return null
            fun axis(label: ULong): Axis? {
                if (label == 0uL) return null
                for (i in 0 until info.at<IntVar>(28).value) {
                    // XIValuatorClassInfo: type, sourceid, number, label, min, max, value, resolution, mode.
                    val type = classes[i] ?: continue
                    if (type.at<IntVar>(0).value != VALUATOR_CLASS || type.at<ULongVar>(16).value != label) continue
                    val least = type.at<DoubleVar>(24).value
                    val most = type.at<DoubleVar>(32).value
                    return if (most > least) Axis(type.at<IntVar>(8).value, least, most) else null
                }
                return null
            }
            val pressure = axis(labels.pressure) ?: return null
            val name = info.at<CPointerVar<ByteVar>>(8).value?.toKString().orEmpty()
            return X11Pen(name.contains("eraser", ignoreCase = true), pressure, axis(labels.tiltX), axis(labels.tiltY))
        }
    }
}

private inline fun <reified T : CVariable> CPointer<ByteVar>.at(offset: Int): T = (this + offset.toLong())!!.reinterpret<T>().pointed

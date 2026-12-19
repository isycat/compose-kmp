@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.window

import androidx.compose.ui.platform.present.XGetXCBConnection
import cnames.structs.xcb_connection_t
import androidx.compose.ui.platform.present.xcb_flush
import androidx.compose.ui.platform.present.xcb_generate_id
import androidx.compose.ui.platform.present.xcb_get_extension_data
import androidx.compose.ui.platform.present.xcb_poll_for_special_event
import androidx.compose.ui.platform.present.xcb_present_id
import androidx.compose.ui.platform.present.xcb_present_notify_msc
import androidx.compose.ui.platform.present.xcb_present_select_input
import androidx.compose.ui.platform.present.xcb_register_for_special_xge
import cnames.structs.xcb_special_event
import androidx.compose.ui.platform.x11.Display
import androidx.compose.ui.platform.x11.XDefaultScreen
import androidx.compose.ui.platform.x11.XRootWindow
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.get
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret

/**
 * The screen's refreshes on X11, through the Present extension, on the display's own connection: [ask] arms a
 * notification at the root window's next refresh (PresentNotifyMSC), and the event loop, which wakes as its
 * CompleteNotify arrives on the connection, calls [check], which runs the call asked for. A screen asleep tells no
 * refresh: after [MAX_WAIT_MILLIS] the call comes anyway, so a frame is never lost. One call waits at a time, on the
 * main thread.
 */
internal class X11Present private constructor(
    private val connection: CPointer<xcb_connection_t>,
    private val root: UInt,
    private val special: CPointer<xcb_special_event>,
) {
    private var serial = 0u
    private var waiting: (() -> Unit)? = null
    private var deadline = TimeSource.Monotonic.markNow()

    /** Calls [onRefresh] at the screen's next refresh, in place of a call already waiting. */
    fun ask(onRefresh: () -> Unit) {
        if (waiting == null) {
            // At the next count after the current one: a target already passed, with divisor 1 and remainder 0, waits
            // for the next the screen reaches.
            xcb_present_notify_msc(connection, root, ++serial, 0u, 1u, 0u)
            xcb_flush(connection)
            deadline = TimeSource.Monotonic.markNow() + MAX_WAIT_MILLIS.milliseconds
        }
        waiting = onRefresh
    }

    /** Runs the waiting call where its refresh came, or its wait ran out. */
    fun check() {
        var came = false
        while (true) {
            val event = xcb_poll_for_special_event(connection, special) ?: break
            // xcb_present_complete_notify_event_t's serial, after 20 bytes of header, event and window: an earlier
            // notification, whose wait ran out, is not this one's refresh.
            if (event.reinterpret<UIntVar>()[5] == serial) came = true
            platform.posix.free(event)
        }
        val call = waiting ?: return
        if (came || deadline.hasPassedNow()) {
            waiting = null
            call()
        }
    }

    /** How long the loop may wait for work: until the waiting call's deadline, where one waits; else without end (-1). */
    val waitMillis: Int
        get() = if (waiting == null) -1 else (-deadline.elapsedNow().inWholeMilliseconds).coerceIn(0, MAX_WAIT_MILLIS).toInt()

    companion object {
        /** XCB_PRESENT_EVENT_MASK_COMPLETE_NOTIFY. */
        private const val COMPLETE_NOTIFY = 2u

        /** The longest a wait for a refresh lasts: a 10 Hz screen's refresh. */
        const val MAX_WAIT_MILLIS = 100L

        /** The refreshes of [display]'s default screen, where its server has Present; null elsewhere. */
        fun of(display: CPointer<Display>): X11Present? {
            val connection = XGetXCBConnection(display) ?: return null
            // xcb_query_extension_reply_t: its `present` byte after the response type, padding, sequence and length.
            val extension = xcb_get_extension_data(connection, xcb_present_id.ptr) ?: return null
            if (extension.reinterpret<kotlinx.cinterop.ByteVar>()[8].toInt() == 0) return null
            val root = XRootWindow(display, XDefaultScreen(display)).toUInt()
            val events = xcb_generate_id(connection)
            xcb_present_select_input(connection, events, root, COMPLETE_NOTIFY)
            val special = xcb_register_for_special_xge(connection, xcb_present_id.ptr, events, null) ?: return null
            return X11Present(connection, root, special)
        }
    }
}

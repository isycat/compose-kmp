package androidx.compose.ui.graphics

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import org.jetbrains.skia.impl.Managed

/**
 * Skia's colour filters, gradients and the like, one for all that are asked for alike. The notes of what is drawn ([DrawnNotes])
 * know such an object by its place in memory, and much makes them anew each time it draws: `ColorFilter.tint(color)`,
 * `Brush.linearGradient(...)`. Were each an object of its own, what they draw would count as changed whenever its layer is
 * drawn again. They never change, so to share one makes no difference.
 */
internal object Alike {
    private const val MOST = 256
    private val lock = SynchronizedObject()

    /** The one used last at the end. */
    private val made = LinkedHashMap<Any, Managed>()

    /** What [make] made for an equal [asked], or makes now. [asked] tells all that its look depends on, and which kind it is. */
    fun <T : Managed> of(vararg asked: Any?, make: () -> T): T {
        // Where no window is to know what changed, everything is as Compose makes it.
        if (!layersNote) return make()
        val key = asked.asList()
        return synchronized(lock) {
            // One that somebody closed is of no more use.
            @Suppress("UNCHECKED_CAST")
            val one = made.remove(key)?.takeIf { !it.isClosed } as T? ?: make()
            made[key] = one
            if (made.size > MOST) made.remove(made.keys.first())
            one
        }
    }
}

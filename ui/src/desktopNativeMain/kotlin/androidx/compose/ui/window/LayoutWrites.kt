@file:OptIn(ExperimentalComposeRuntimeApi::class, ExperimentalAtomicApi::class)

package androidx.compose.ui.window

import androidx.compose.runtime.ControlledComposition
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.tooling.CompositionRegistrationObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.observe
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update

/**
 * Tells whether laying out wrote state that a composition of [recomposer] reads, so that it is to be composed again. The
 * recomposer itself says only that work is pending, which an animation waiting for the next frame is too. On the main
 * thread; state may be applied on any.
 */
internal class LayoutWrites(recomposer: Recomposer) {
    private val compositions = LinkedHashSet<ControlledComposition>()

    init {
        recomposer.observe(object : CompositionRegistrationObserver {
            override fun onCompositionRegistered(composition: ObservableComposition) {
                compositions += composition as ControlledComposition
            }

            override fun onCompositionUnregistered(composition: ObservableComposition) {
                compositions -= composition as ControlledComposition
            }
        })
    }

    /**
     * Runs [layOut]; whether a composition is out of date after it: what it read was written, or the recomposer has marked it
     * already, which forgets what it read.
     */
    fun readAfter(layOut: () -> Unit): Boolean {
        // What the frame's effects wrote before is not layout's.
        Snapshot.sendApplyNotifications()
        val written = AtomicReference(emptyList<Set<Any>>())
        val watch = Snapshot.registerApplyObserver { changed, _ -> written.update { it + listOf(changed) } }
        try {
            layOut()
            Snapshot.sendApplyNotifications()
        } finally {
            watch.dispose()
        }
        val changed = written.load()
        return compositions.any { composition -> composition.hasInvalidations || changed.any(composition::observesAnyOf) }
    }
}

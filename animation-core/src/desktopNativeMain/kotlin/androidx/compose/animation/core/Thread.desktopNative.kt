package androidx.compose.animation.core

import kotlin.native.concurrent.ThreadLocal

// One object for each thread, the same each time a thread asks, as the JVM's Thread.currentThread() is: compared by
// identity (Transition's rememberTransition).
@ThreadLocal
private val thisThread = Any()

internal actual fun getCurrentThread(): Any = thisThread

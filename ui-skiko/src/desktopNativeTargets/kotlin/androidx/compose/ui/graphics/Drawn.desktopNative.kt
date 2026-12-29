package androidx.compose.ui.graphics

import kotlin.native.identityHashCode
import org.jetbrains.skia.impl.Native

// Kotlin/Native moves no object, and names it by its place.
internal actual fun Any.identity(): Long = identityHashCode().toLong()

@OptIn(org.jetbrains.skiko.InternalSkikoApi::class)
internal actual fun Native.address(): Long = nativePtr.toLong()

package org.jetbrains.skia.impl

/** Skia's DLL gets itself ready as it is loaded (skia-windows/start.cpp). */
actual class Library {
    actual companion object {
        actual fun staticLoad() = Unit
    }
}

package org.jetbrains.skia.impl

/** Skia is part of the program, and an Apple processor has nothing for it to look for. */
actual class Library {
    actual companion object {
        actual fun staticLoad() = Unit
    }
}

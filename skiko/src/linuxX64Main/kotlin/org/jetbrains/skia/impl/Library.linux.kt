package org.jetbrains.skia.impl

import kotlinx.cinterop.toKString
import platform.posix.getenv

/** Every class of Skia's asks for this as it is first used. */
actual class Library {
    actual companion object {
        /**
         * Has Skia look what this processor can do. Until then it draws with what every one can (SSE2), which takes twice as
         * long as AVX2 where the processor draws a scaled picture. The two round otherwise in places, and so may two processors: with SKIKO_CPU=baseline in the
         * environment Skia doesn't look, for tests that hold pictures against kept ones.
         */
        actual fun staticLoad() = started
    }
}

private val started = if (getenv("SKIKO_CPU")?.toKString() == "baseline") Unit else startSkia()

@SymbolName("_ZN10SkGraphics4InitEv")
private external fun startSkia()

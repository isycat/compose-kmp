package org.jetbrains.skia.impl

/** Every class of Skia's asks for this as it is first used. */
actual class Library {
    actual companion object {
        /**
         * Has Skia look what this processor can do. Until then it draws with what every one can (SSE2), which takes twice as
         * long as AVX2 where the processor draws a scaled picture.
         */
        actual fun staticLoad() = started
    }
}

private val started = startSkia()

@SymbolName("_ZN10SkGraphics4InitEv")
private external fun startSkia()

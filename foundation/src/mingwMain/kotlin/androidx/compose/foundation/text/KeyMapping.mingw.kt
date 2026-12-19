package androidx.compose.foundation.text

// As the JVM desktop's on Windows (Alt+Backspace undoes).
internal actual val nativeKeyMapping: KeyMapping = createWindowsDefaultKeyMapping()

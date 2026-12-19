package androidx.compose.foundation.text

// The text keys as the JVM desktop's for the system (KeyMapping.desktop.kt), each system's.
internal actual val platformDefaultKeyMapping: KeyMapping get() = nativeKeyMapping

internal expect val nativeKeyMapping: KeyMapping

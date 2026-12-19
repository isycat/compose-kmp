package androidx.compose.ui.util

// As the JVM desktop's: no system trace to write sections to.

actual inline fun <T> trace(sectionName: String, block: () -> T): T = block()

actual fun traceValue(tag: String, value: Long) {}

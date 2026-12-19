// Skiko's native file (nativeMain Resources.native.kt) says the same but for Windows: its C library's `long` is 32
// bits, and a file opened without "b" has its line ends changed as it is read.
package org.jetbrains.skiko

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.*

actual suspend fun loadBytesFromPath(path: String): ByteArray {
    val file = fopen(path, "rb") ?: throw Error("Can not open file '$path': ${strerror(errno)?.toKString() ?: "Unknown error"}")
    try {
        fseek(file, 0, SEEK_END)
        val size = ftell(file).toLong()
        fseek(file, 0, SEEK_SET)
        if (size < 0) throw Error("Can not read file '$path'")
        if (size == 0L) return byteArrayOf()
        val bytes = ByteArray(size.toInt())
        val read = bytes.usePinned { fread(it.addressOf(0), 1UL, size.toULong(), file) }
        if (read != size.toULong()) throw Error("Can not read file '$path'")
        return bytes
    } finally {
        fclose(file)
    }
}

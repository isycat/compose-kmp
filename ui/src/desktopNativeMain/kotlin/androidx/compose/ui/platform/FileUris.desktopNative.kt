package androidx.compose.ui.platform

/**
 * `file:` URIs, as `text/uri-list` carries a copied file list on X11 and Wayland: [encode] writes a path (UTF-8, every byte
 * outside the unreserved ones as %XX, as Java's Path.toUri does), [decode] reads one back.
 */
object FileUris {
    fun encode(path: String): String = buildString {
        append("file://")
        for (byte in path.encodeToByteArray()) {
            val code = byte.toInt() and 0xff
            val ch = code.toChar()
            if (code < 0x80 && (ch.isLetterOrDigit() || ch in "/-._~!$&'()*+,;=:@")) append(ch)
            else append('%').append(code.toString(16).uppercase().padStart(2, '0'))
        }
    }

    /** The path of a `file:` URI, null for any other kind of link (a remote one, a web address). */
    fun decode(uri: String): String? {
        val rest = uri.trim()
        val path = when {
            rest.startsWith("file:///") -> rest.removePrefix("file://")
            rest.startsWith("file://localhost/") -> rest.removePrefix("file://localhost")
            else -> return null
        }
        val bytes = ArrayList<Byte>(path.length)
        var i = 0
        while (i < path.length) {
            val c = path[i]
            val hex = if (c == '%' && i + 2 < path.length) path.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (hex != null) {
                bytes += hex.toByte()
                i += 3
            } else {
                val length = if (c.isHighSurrogate() && i + 1 < path.length) 2 else 1
                bytes += path.substring(i, i + length).encodeToByteArray().toList()
                i += length
            }
        }
        return bytes.toByteArray().decodeToString()
    }

    /** The paths of a `text/uri-list` (one URI to a line, `#` lines comments), the links that are not files left out. */
    fun paths(list: String): List<String> = list.lineSequence().filter { !it.startsWith("#") }.mapNotNull { decode(it) }.toList()
}

@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import kotlinx.coroutines.delay

/** Opens as many windows as it is told, one after the other, and says of how many the last frame was OpenGL's. */
fun main(arguments: Array<String>) {
    val count = arguments[0].toInt()
    var byOpenGl = 0
    repeat(count) {
        var last = false; val opened = kotlin.time.TimeSource.Monotonic.markNow(); var shown = -1L; var gl = -1L; var before = 0L; var gap = 0L
        Window("Starts", DpSize(900.dp, 650.dp)) {
            var time by remember { mutableStateOf(0) }
            LaunchedEffect(Unit) {
                while (opened.elapsedNow().inWholeMilliseconds < 700) withFrameNanos { time++ }
                println("TIME shown $shown opengl $gl gap ${gap / 1000}")
                time++
                delay(60)
                if (last) byOpenGl++
                window.close()
            }
            Layout({}, Modifier.drawBehind { last = time >= 0 && WindowGraphics.context != null
                val now = opened.elapsedNow().inWholeMicroseconds
                if (shown < 0) shown = now / 1000 else gap = maxOf(gap, now - before)
                before = now
                if (last && gl < 0) gl = now / 1000
                 drawRect(Color(0xff3467eb)) }) { _, c -> layout(c.maxWidth, c.maxHeight) {} }
        }
        runWindows()
    }
    println("opened $count by OpenGL $byOpenGl")
}

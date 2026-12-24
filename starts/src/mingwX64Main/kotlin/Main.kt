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
        var last = false
        Window("Starts", DpSize(900.dp, 650.dp)) {
            var time by remember { mutableStateOf(0) }
            LaunchedEffect(Unit) {
                delay(if (count == 1) 900 else 300)
                time = 1
                delay(60)
                if (last) byOpenGl++
                window.close()
            }
            Layout({}, Modifier.drawBehind { last = time >= 0 && WindowGraphics.context != null; drawRect(Color(0xff3467eb)) }) { _, c -> layout(c.maxWidth, c.maxHeight) {} }
        }
        runWindows()
    }
    println("opened $count by OpenGL $byOpenGl")
}

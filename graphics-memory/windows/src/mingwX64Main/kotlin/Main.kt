@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import kotlinx.cinterop.*
import kotlinx.coroutines.delay
import platform.windows.*

private val library = LoadLibraryW("gpumem.dll") ?: error("no gpumem.dll")
private val gpu = GetProcAddress(library, "gpu_mb")!!.reinterpret<CFunction<() -> Double>>()
private var last = 0.0
private fun say(what: String) {
    val now = gpu()
    fun Double.one() = ((this * 10).toLong() / 10.0).toString()
    println("  ${what.padEnd(20)} ${now.one().padStart(8)} MB  ${(now - last).one().padStart(7)}")
    last = now
}

/** close | sizes | sizes-back, and how many rounds: Compose's own windows as programs open them. */
fun main(arguments: Array<String>) {
    val what = arguments[0]; val rounds = arguments.getOrNull(1)?.toInt() ?: 6
    GetProcAddress(library, "never_active")!!.reinterpret<CFunction<() -> Unit>>()()
    println("== Compose's windows: $what")
    last = gpu(); say("start")
    for (round in 1..rounds) {
        var byOpenGl = false
        val name = "memory probe $round"
        Window(name, DpSize(1200.dp, 900.dp)) {
            var time by remember { mutableStateOf(0) }
            LaunchedEffect(Unit) { while (true) withFrameNanos { time++ } }
            LaunchedEffect(Unit) {
                delay(1000)
                if (what != "close") {
                    say("first size")
                    val hwnd = FindWindowW("ComposeNativeWindow", name) ?: error("no window")
                    val area = memScoped { alloc<RECT>().also { GetWindowRect(hwnd, it.ptr) }.let { (it.right - it.left) to (it.bottom - it.top) } }
                    for (i in 1..40) {
                        SetWindowPos(hwnd, null, 0, 0, area.first + (if (what == "sizes-back") (i % 2) * 8 else i * 8), area.second, (SWP_NOMOVE or SWP_NOZORDER or SWP_NOACTIVATE).convert())
                        delay(60)
                        if (i % 10 == 0) say("$i sizes")
                    }
                    delay(3000); say("3 s later")
                }
                window.close()
            }
            Column(Modifier.fillMaxSize().background(Color(0xff20262e)).drawBehind { byOpenGl = WindowGraphics.context != null; drawRect(Color(0xff3467eb), size = size.copy(height = 40f + time % 40)) }) {
                BasicText("Round $round, frame $time")
            }
        }
        runWindows()
        Sleep(200u); say("closed $round${if (byOpenGl) "" else " (never OpenGL)"}")
    }
    Sleep(5000u); say("5 s later")
}

/*
 * Copyright 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// The desktop (AWT) scroll configs with the wheel read from the native window's DesktopNativeWheel:
// the maths is desktop's, each OS picks its config in its own source set.
package androidx.compose.foundation.gestures

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.DesktopNativeWheel
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastFold
import kotlin.math.sqrt

internal expect val nativeScrollConfig: ScrollConfig

internal actual fun CompositionLocalConsumerModifierNode.platformScrollConfig(): ScrollConfig = nativeScrollConfig

internal abstract class DesktopNativeScrollConfig : ScrollConfig {
    override var isSmoothScrollingEnabled = true
        internal set

    override fun isPreciseWheelScroll(event: PointerEvent): Boolean = event.wheel?.precise ?: false
}

internal object LinuxGnomeConfig : DesktopNativeScrollConfig() {
    // desktop's formula, from Ubuntu Nautilus behaviour
    override fun Density.calculateMouseWheelScroll(event: PointerEvent, bounds: IntSize): Offset {
        if (event.type == PointerEventType.PanMove) {
            return event.totalPanGestureOffset
        }
        return if (event.shouldScrollByPage) {
            calculateOffsetByPage(event, bounds)
        } else {
            Offset(
                x = event.totalScrollDelta.x * sqrt(bounds.width.toFloat()),
                y = event.totalScrollDelta.y * sqrt(bounds.height.toFloat())
            )
        } * -event.scrollAmount
    }
}

internal object WindowsWinUIConfig : DesktopNativeScrollConfig() {
    // desktop's formula, from Windows Start behaviour
    override fun Density.calculateMouseWheelScroll(event: PointerEvent, bounds: IntSize): Offset {
        if (event.type == PointerEventType.PanMove) {
            return event.totalPanGestureOffset
        }
        return if (event.shouldScrollByPage) {
            calculateOffsetByPage(event, bounds)
        } else {
            Offset(
                x = event.totalScrollDelta.x * (bounds.width / 20f),
                y = event.totalScrollDelta.y * (bounds.height / 20f)
            )
        } * -event.scrollAmount
    }
}

private fun calculateOffsetByPage(event: PointerEvent, bounds: IntSize): Offset =
    Offset(x = event.totalScrollDelta.x * bounds.width, y = event.totalScrollDelta.y * bounds.height)

private val PointerEvent.wheel get() = nativeEvent as? DesktopNativeWheel

private val PointerEvent.scrollAmount get() = wheel?.scrollAmount?.toFloat() ?: 1f

private val PointerEvent.shouldScrollByPage get() = wheel?.byPage ?: false

private val PointerEvent.totalScrollDelta
    get() = this.changes.fastFold(Offset.Zero) { acc, c -> acc + c.scrollDelta }

private val PointerEvent.totalPanGestureOffset
    get() = -this.changes.fastFold(Offset.Zero) { acc, c -> acc + c.panOffset }

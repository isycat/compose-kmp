package androidx.compose.ui.focus

import androidx.compose.ui.node.CompositionLocalConsumerModifierNode

// As the JVM desktop's: every node the system lets have focus may have it.
internal actual fun systemDefinedCanFocus(node: CompositionLocalConsumerModifierNode) = true

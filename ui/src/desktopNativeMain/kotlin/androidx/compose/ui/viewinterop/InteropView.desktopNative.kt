package androidx.compose.ui.viewinterop

// A native desktop window has no toolkit of views to embed: what the window's host gives.
actual typealias InteropView = Any
internal actual typealias InteropViewGroup = Any

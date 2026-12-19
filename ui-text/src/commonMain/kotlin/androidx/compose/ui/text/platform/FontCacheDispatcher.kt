package androidx.compose.ui.text.platform

import kotlinx.coroutines.CoroutineDispatcher

/**
 * Dispatcher to do font load cache coroutines on during font load fallback: Compose's is Dispatchers.Main, which the
 * native desktops have only as their programs' main thread (DesktopNativeMainThread).
 */
internal expect val FontCacheManagementDispatcher: CoroutineDispatcher

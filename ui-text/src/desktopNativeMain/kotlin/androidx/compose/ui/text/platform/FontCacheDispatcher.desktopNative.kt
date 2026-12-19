package androidx.compose.ui.text.platform

import androidx.compose.ui.util.DesktopNativeMainThread
import kotlinx.coroutines.CoroutineDispatcher

internal actual val FontCacheManagementDispatcher: CoroutineDispatcher get() = DesktopNativeMainThread.dispatcher

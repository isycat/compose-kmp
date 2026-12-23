@file:OptIn(ExperimentalForeignApi::class)

package androidx.compose.ui.window

import androidx.compose.ui.geometry.Offset
import kotlinx.cinterop.*
import platform.posix._GUID
import platform.windows.*

/**
 * Files dragged onto a window from another program, by OLE's drag and drop: the window's IDropTarget, which Windows
 * calls on the main thread. What it says goes to the window's [FileDrag].
 */
internal object Win32Drop {
    /** An IDropTarget as COM lays one out: its functions first, then what is ours. */
    private class Target(val memory: CPointer<LongVar>) {
        var references: Long
            get() = memory[1]
            set(value) { memory[1] = value }
        val hwnd: Long get() = memory[2]
    }

    private val functions: CPointer<IDropTargetVtbl> by lazy {
        nativeHeap.alloc<IDropTargetVtbl>().apply {
            QueryInterface = staticCFunction { self, id, result -> query(self, id, result) }
            AddRef = staticCFunction { self -> (++target(self).references).toUInt() }
            Release = staticCFunction { self ->
                val target = target(self)
                val left = --target.references
                if (left == 0L) nativeHeap.free(target.memory)
                left.toUInt()
            }
            DragEnter = staticCFunction { self, data, _, place, effect ->
                val at = place.useContents { x to y }
                val takes = window(self)?.let { it.fileDrag.entered(files(data), it.inWindow(at.first, at.second)) } == true
                answer(effect, takes)
                picture(place) { helper, point -> DragEnter!!(helper, target(self).hwnd.toCPointer(), data, point, effect!!.pointed.value) }
                S_OK
            }
            DragOver = staticCFunction { self, _, place, effect ->
                val at = place.useContents { x to y }
                answer(effect, window(self)?.let { it.fileDrag.moved(it.inWindow(at.first, at.second)) } == true)
                picture(place) { helper, point -> DragOver!!(helper, point, effect!!.pointed.value) }
                S_OK
            }
            DragLeave = staticCFunction { self ->
                window(self)?.fileDrag?.left()
                pictures?.let { it.pointed.lpVtbl!!.pointed.DragLeave!!(it) }
                S_OK
            }
            Drop = staticCFunction { self, data, _, place, effect ->
                val at = place.useContents { x to y }
                // Taken off the screen before the files are opened, which may take long.
                picture(place) { helper, point -> Drop!!(helper, data, point, effect!!.pointed.value) }
                answer(effect, window(self)?.let { it.fileDrag.dropped(it.inWindow(at.first, at.second)) } == true)
            }
        }.ptr
    }

    /** Windows' own drawing of what is dragged, which it shows over a window only where the window passes its calls on. */
    private val pictures: CPointer<IDropTargetHelper>? by lazy {
        memScoped {
            val made = alloc<COpaquePointerVar>()
            val got = CoCreateInstance(CLSID_DragDropHelper.ptr, null, CLSCTX_INPROC_SERVER.convert(), IID_IDropTargetHelper.ptr, made.ptr)
            if (got == S_OK) made.value?.reinterpret() else null
        }
    }

    private fun picture(place: CValue<POINTL>, call: IDropTargetHelperVtbl.(CPointer<IDropTargetHelper>, CPointer<POINT>) -> Unit) {
        val helper = pictures ?: return
        memScoped { helper.pointed.lpVtbl!!.pointed.call(helper, place.ptr.reinterpret()) }
    }

    /** OLE on the main thread; false where the program set the thread up in a way that rules it out. */
    private val ready: Boolean by lazy { OleInitialize(null) >= 0 }

    /** Lets files be dropped on [hwnd]; whether Windows does. */
    fun accept(hwnd: HWND): Boolean {
        if (!ready) return false
        val target = Target(nativeHeap.allocArray(3))
        target.memory[0] = functions.rawValue.toLong()
        target.references = 1
        target.memory[2] = hwnd.rawValue.toLong()
        val made = target.memory.reinterpret<IDropTarget>()
        val taken = RegisterDragDrop(hwnd, made) == S_OK
        // Windows holds the window's now.
        made.pointed.lpVtbl!!.pointed.Release!!(made)
        return taken
    }

    fun refuse(hwnd: HWND) {
        RevokeDragDrop(hwnd)
    }

    private fun target(self: CPointer<IDropTarget>?) = Target(self!!.reinterpret())

    private fun window(self: CPointer<IDropTarget>?): Win32SystemWindow? = Win32.windows[target(self).hwnd]

    private fun query(self: CPointer<IDropTarget>?, id: CPointer<_GUID>?, result: CPointer<COpaquePointerVar>?): HRESULT {
        if (result == null) return E_POINTER
        val known = id != null && (same(id, IID_IUnknown.ptr) || same(id, IID_IDropTarget.ptr))
        result.pointed.value = if (known) self else null
        if (!known) return E_NOINTERFACE
        target(self).references++
        return S_OK
    }

    private fun same(one: CPointer<_GUID>, other: CPointer<_GUID>) = platform.posix.memcmp(one, other, sizeOf<_GUID>().convert()) == 0

    /**
     * Tells the source what became of its files: copied or linked, as it allows, or nothing. Never moved: a source deletes
     * what was moved.
     */
    private fun answer(effect: CPointer<DWORDVar>?, takes: Boolean): HRESULT {
        val allowed = effect?.pointed ?: return E_POINTER
        allowed.value = when {
            !takes -> DROPEFFECT_NONE
            allowed.value and DROPEFFECT_COPY.toUInt() != 0u -> DROPEFFECT_COPY
            allowed.value and DROPEFFECT_LINK.toUInt() != 0u -> DROPEFFECT_LINK
            else -> DROPEFFECT_NONE
        }.toUInt()
        return S_OK
    }

    /** The files [data] holds as Explorer gives them (CF_HDROP), by their paths; empty where it holds none. */
    private fun files(data: CPointer<IDataObject>?): List<String> = memScoped {
        val format = alloc<FORMATETC>()
        format.cfFormat = CF_HDROP.convert()
        format.ptd = null
        format.dwAspect = DVASPECT_CONTENT.convert()
        format.lindex = -1
        format.tymed = TYMED_HGLOBAL.convert()
        val held = alloc<STGMEDIUM>()
        if (data == null || data.pointed.lpVtbl!!.pointed.GetData!!(data, format.ptr, held.ptr) != S_OK) return emptyList()
        try {
            val drop: HDROP? = held.hGlobal?.reinterpret()
            List(DragQueryFileW(drop, UInt.MAX_VALUE, null, 0u).toInt()) { i ->
                val units = DragQueryFileW(drop, i.toUInt(), null, 0u).toInt() + 1
                val name = allocArray<WCHARVar>(units)
                DragQueryFileW(drop, i.toUInt(), name, units.toUInt())
                name.toKString().replace('\\', '/')
            }
        } finally {
            ReleaseStgMedium(held.ptr)
        }
    }
}

#define COBJMACROS
#include <initguid.h>
#include <windows.h>
#include <dxgi1_4.h>
// The process's memory on its largest graphics card, in MB.
__declspec(dllexport) double gpu_mb(void) {
    static IDXGIAdapter3 *card; static int looked;
    if (!looked) { looked = 1; IDXGIFactory1 *f; IDXGIAdapter1 *a; SIZE_T most = 0;
        if (SUCCEEDED(CreateDXGIFactory1(&IID_IDXGIFactory1, (void **)&f))) for (UINT i = 0; IDXGIFactory1_EnumAdapters1(f, i, &a) == S_OK; i++) {
            DXGI_ADAPTER_DESC1 d; IDXGIAdapter3 *b; IDXGIAdapter1_GetDesc1(a, &d);
            if (d.DedicatedVideoMemory > most && SUCCEEDED(IDXGIAdapter1_QueryInterface(a, &IID_IDXGIAdapter3, (void **)&b))) { card = b; most = d.DedicatedVideoMemory; } } }
    DXGI_QUERY_VIDEO_MEMORY_INFO i = {0}; if (card) IDXGIAdapter3_QueryVideoMemoryInfo(card, 0, DXGI_MEMORY_SEGMENT_GROUP_LOCAL, &i);
    return card ? i.CurrentUsage / 1048576.0 : -1;
}
// The calling thread's windows are never activated: they take neither the keyboard nor the front.
static LRESULT CALLBACK hook(int c, WPARAM a, LPARAM b) { return c == HCBT_ACTIVATE || c == HCBT_SETFOCUS ? 1 : CallNextHookEx(0, c, a, b); }
__declspec(dllexport) void never_active(void) { SetWindowsHookExW(WH_CBT, hook, 0, GetCurrentThreadId()); }

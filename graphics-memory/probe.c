// What Windows' OpenGL leaves on the graphics card: windows opened and closed, drawn at many sizes; pictures shared from Vulkan.
// probe <scenario> [rounds] [visible|hidden]
#define COBJMACROS
#define VK_USE_PLATFORM_WIN32_KHR
#define VK_NO_PROTOTYPES
#include <initguid.h>
#include <windows.h>
#include <dxgi1_4.h>
#include <GL/gl.h>
#include <GL/glext.h>
#include <vulkan/vulkan.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>

static IDXGIAdapter3 *card;
static void die(const char *what) { printf("FAILED %s %lu\n", what, GetLastError()); fflush(stdout); ExitProcess(2); }
static void findCard(void) {
    IDXGIFactory1 *f; if (FAILED(CreateDXGIFactory1(&IID_IDXGIFactory1, (void **)&f))) return;
    IDXGIAdapter1 *a; SIZE_T most = 0;
    for (UINT i = 0; IDXGIFactory1_EnumAdapters1(f, i, &a) == S_OK; i++) {
        DXGI_ADAPTER_DESC1 d; IDXGIAdapter1_GetDesc1(a, &d);
        IDXGIAdapter3 *b;
        if (d.DedicatedVideoMemory > most && SUCCEEDED(IDXGIAdapter1_QueryInterface(a, &IID_IDXGIAdapter3, (void **)&b))) { card = b; most = d.DedicatedVideoMemory; }
    }
}
static double mb(void) {
    if (!card) return -1;
    DXGI_QUERY_VIDEO_MEMORY_INFO i = {0};
    IDXGIAdapter3_QueryVideoMemoryInfo(card, 0, DXGI_MEMORY_SEGMENT_GROUP_LOCAL, &i);
    return i.CurrentUsage / 1048576.0;
}
static double last;
static void say(const char *what, int n) { double now = mb(); printf("  %-22s %3d  %8.1f MB  %+7.1f\n", what, n, now, now - last); last = now; fflush(stdout); }

static int hiddenDesktop, format;
static HGLRC shared;
static BOOL (WINAPI *swapInterval)(int);

static void pump(void) { MSG m; while (PeekMessageW(&m, 0, 0, 0, PM_REMOVE)) { TranslateMessage(&m); DispatchMessageW(&m); } }
static PIXELFORMATDESCRIPTOR pfd(void) {
    PIXELFORMATDESCRIPTOR p = { sizeof p, 1, PFD_DRAW_TO_WINDOW | PFD_SUPPORT_OPENGL | PFD_DOUBLEBUFFER, PFD_TYPE_RGBA, 32 };
    p.cAlphaBits = 8; p.cStencilBits = 8; return p;
}
static void setFormat(HDC dc) { PIXELFORMATDESCRIPTOR p = pfd(); if (!format) format = ChoosePixelFormat(dc, &p); if (!SetPixelFormat(dc, format, &p)) die("SetPixelFormat"); }

// Never active: it takes neither the keyboard nor the front.
static HWND make(int w, int h, HWND parent) {
    HWND x = CreateWindowExW(parent ? 0 : WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW, L"probe", L"memory probe", parent ? WS_CHILD | WS_VISIBLE : WS_POPUP | WS_CLIPCHILDREN, parent ? 0 : 60, parent ? 0 : 60, w, h, parent, 0, GetModuleHandleW(0), 0);
    if (!x) die("CreateWindowEx");
    return x;
}
static void show(HWND w) { ShowWindow(w, SW_SHOWNOACTIVATE); pump(); }
static void size(HWND w, int x, int y) { SetWindowPos(w, 0, 0, 0, x, y, SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE); pump(); }
static void draw(HDC dc, HGLRC gl, int w, int h, int frames) {
    if (!wglMakeCurrent(dc, gl)) die("wglMakeCurrent");
    if (swapInterval) swapInterval(0);
    for (int i = 0; i < frames; i++) {
        glViewport(0, 0, w, h); glClearColor(.2f, .3f + (i % 5) * .05f, .5f, 1); glClear(GL_COLOR_BUFFER_BIT | GL_STENCIL_BUFFER_BIT);
        SwapBuffers(dc); pump(); Sleep(8);
    }
}
static void settle(void) { if (wglGetCurrentContext()) glFinish(); pump(); Sleep(150); }

static LRESULT CALLBACK proc(HWND w, UINT m, WPARAM a, LPARAM b) {
    if (m == WM_ERASEBKGND) return 1;
    if (m == WM_MOUSEACTIVATE) return MA_NOACTIVATE;
    return DefWindowProcW(w, m, a, b);
}

// ---- Vulkan -> OpenGL
static PFN_vkGetInstanceProcAddr gipa;
static VkInstance inst; static VkPhysicalDevice phys;
#define VI(n) PFN_##n n = (PFN_##n)gipa(inst, #n)
#define VD(n) PFN_##n n = (PFN_##n)gdpa(dev, #n)
#define GLF(t, n) t n = (t)wglGetProcAddress(#n); if (!n) die(#n)
static void vulkan(void) {
    HMODULE l = LoadLibraryA("vulkan-1.dll"); if (!l) die("vulkan-1.dll");
    gipa = (PFN_vkGetInstanceProcAddr)GetProcAddress(l, "vkGetInstanceProcAddr");
    PFN_vkCreateInstance vkCreateInstance = (PFN_vkCreateInstance)gipa(0, "vkCreateInstance");
    VkApplicationInfo app = { VK_STRUCTURE_TYPE_APPLICATION_INFO, 0, "probe", 1, "probe", 1, VK_API_VERSION_1_1 };
    VkInstanceCreateInfo ci = { VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, 0, 0, &app };
    if (vkCreateInstance(&ci, 0, &inst)) die("vkCreateInstance");
    VI(vkEnumeratePhysicalDevices); VI(vkGetPhysicalDeviceProperties);
    VkPhysicalDevice all[8]; uint32_t n = 8; vkEnumeratePhysicalDevices(inst, &n, all);
    for (uint32_t i = 0; i < n; i++) { VkPhysicalDeviceProperties p; vkGetPhysicalDeviceProperties(all[i], &p); if (!phys || p.deviceType == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU) { phys = all[i]; if (p.deviceType == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU) { printf("  vulkan on %s\n", p.deviceName); break; } } }
    if (!phys) die("no Vulkan device");
}
static VkDevice device(void) {
    VI(vkCreateDevice);
    float one = 1; VkDeviceQueueCreateInfo q = { VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, 0, 0, 0, 1, &one };
    const char *ext[] = { "VK_KHR_external_memory_win32", "VK_KHR_external_semaphore_win32" };
    VkDeviceCreateInfo ci = { VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, 0, 0, 1, &q, 0, 0, 2, ext };
    VkDevice d; if (vkCreateDevice(phys, &ci, 0, &d)) die("vkCreateDevice"); return d;
}
static int isOpen(HANDLE h) { DWORD f; return GetHandleInformation(h, &f) != 0; }
static DWORD handles(void) { DWORD n = 0; GetProcessHandleCount(GetCurrentProcess(), &n); return n; }
typedef BOOL (WINAPI *Same)(HANDLE, HANDLE);
static Same same;

enum { NEVER, AFTER, AT_ONCE };
// One picture made, imported, deleted. [closing]: when we close the handles.
static void picture(VkDevice dev, int closing, int talk, const int w, const int h) {
    VI(vkGetDeviceProcAddr); PFN_vkGetDeviceProcAddr gdpa = vkGetDeviceProcAddr; VI(vkGetPhysicalDeviceMemoryProperties);
    VD(vkCreateImage); VD(vkGetImageMemoryRequirements); VD(vkAllocateMemory); VD(vkBindImageMemory); VD(vkGetMemoryWin32HandleKHR);
    VD(vkCreateSemaphore); VD(vkGetSemaphoreWin32HandleKHR); VD(vkDestroyImage); VD(vkFreeMemory); VD(vkDestroySemaphore);
    VkExternalMemoryImageCreateInfo ei = { VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO, 0, VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT };
    VkImageCreateInfo ic = { VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, &ei, 0, VK_IMAGE_TYPE_2D, VK_FORMAT_R8G8B8A8_UNORM, { w, h, 1 }, 1, 1, 1, VK_IMAGE_TILING_OPTIMAL, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT };
    VkImage im; if (vkCreateImage(dev, &ic, 0, &im)) die("vkCreateImage");
    VkMemoryRequirements r; vkGetImageMemoryRequirements(dev, im, &r);
    VkPhysicalDeviceMemoryProperties mp; vkGetPhysicalDeviceMemoryProperties(phys, &mp);
    uint32_t type = 0; while (!((r.memoryTypeBits >> type & 1) && (mp.memoryTypes[type].propertyFlags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT))) type++;
    VkMemoryDedicatedAllocateInfo di = { VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO, 0, im };
    VkExportMemoryAllocateInfo xi = { VK_STRUCTURE_TYPE_EXPORT_MEMORY_ALLOCATE_INFO, &di, VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT };
    VkMemoryAllocateInfo ai = { VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, &xi, r.size, type };
    VkDeviceMemory mem; if (vkAllocateMemory(dev, &ai, 0, &mem)) die("vkAllocateMemory"); vkBindImageMemory(dev, im, mem, 0);
    VkMemoryGetWin32HandleInfoKHR gh = { VK_STRUCTURE_TYPE_MEMORY_GET_WIN32_HANDLE_INFO_KHR, 0, mem, VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT };
    HANDLE hs[2]; if (vkGetMemoryWin32HandleKHR(dev, &gh, &hs[0])) die("memory handle");
    VkExportSemaphoreCreateInfo xs = { VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO, 0, VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT };
    VkSemaphoreCreateInfo sc = { VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO, &xs };
    VkSemaphore sem; if (vkCreateSemaphore(dev, &sc, 0, &sem)) die("vkCreateSemaphore");
    VkSemaphoreGetWin32HandleInfoKHR gs = { VK_STRUCTURE_TYPE_SEMAPHORE_GET_WIN32_HANDLE_INFO_KHR, 0, sem, VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT };
    if (vkGetSemaphoreWin32HandleKHR(dev, &gs, &hs[1])) die("semaphore handle");

    GLF(PFNGLCREATEMEMORYOBJECTSEXTPROC, glCreateMemoryObjectsEXT); GLF(PFNGLDELETEMEMORYOBJECTSEXTPROC, glDeleteMemoryObjectsEXT);
    GLF(PFNGLMEMORYOBJECTPARAMETERIVEXTPROC, glMemoryObjectParameterivEXT); GLF(PFNGLIMPORTMEMORYWIN32HANDLEEXTPROC, glImportMemoryWin32HandleEXT);
    GLF(PFNGLTEXSTORAGEMEM2DEXTPROC, glTexStorageMem2DEXT); GLF(PFNGLGENSEMAPHORESEXTPROC, glGenSemaphoresEXT);
    GLF(PFNGLIMPORTSEMAPHOREWIN32HANDLEEXTPROC, glImportSemaphoreWin32HandleEXT); GLF(PFNGLDELETESEMAPHORESEXTPROC, glDeleteSemaphoresEXT);
    // Another handle of each object, to know whether hs[] still names the same one.
    HANDLE twin[2]; for (int i = 0; i < 2; i++) DuplicateHandle(GetCurrentProcess(), hs[i], GetCurrentProcess(), &twin[i], 0, FALSE, DUPLICATE_SAME_ACCESS);
    GLuint m, t, s; GLint yes = 1; DWORD h0 = handles();
    glCreateMemoryObjectsEXT(1, &m); glMemoryObjectParameterivEXT(m, GL_DEDICATED_MEMORY_OBJECT_EXT, &yes);
    glImportMemoryWin32HandleEXT(m, r.size, GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, hs[0]);
    glGenTextures(1, &t); glBindTexture(GL_TEXTURE_2D, t); glTexStorageMem2DEXT(GL_TEXTURE_2D, 1, GL_RGBA8, w, h, m, 0); glBindTexture(GL_TEXTURE_2D, 0);
    glGenSemaphoresEXT(1, &s); glImportSemaphoreWin32HandleEXT(s, GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, hs[1]);
    glFinish(); GLenum e = glGetError(); if (e) printf("  GL error %x\n", e);
    DWORD h1 = handles();
    // Closed by us at once: does the driver close the number again, under what takes it next?
    HANDLE taker[2] = {0}; HANDLE spare[4096]; int spares = 0;
    if (closing == AT_ONCE) {
        for (int i = 0; i < 2; i++) CloseHandle(hs[i]);
        while (talk && spares < 4096 && !(taker[0] && taker[1])) { HANDLE x = CreateEventW(0, 0, 0, 0); if (x == hs[0]) taker[0] = x; else if (x == hs[1]) taker[1] = x; else spare[spares++] = x; }
    }
    DWORD h2 = handles();
    glDeleteTextures(1, &t); glDeleteSemaphoresEXT(1, &s); glDeleteMemoryObjectsEXT(1, &m); glFinish();
    vkDestroyImage(dev, im, 0); vkFreeMemory(dev, mem, 0); vkDestroySemaphore(dev, sem, 0);
    if (talk) {
        Sleep(300);
        for (int i = 0; i < 2; i++) {
            const char *k = i ? "semaphore" : "memory";
            if (closing == AT_ONCE) printf("  %s handle: number taken by an event %s, that event open after delete: %s\n", k, taker[i] ? "yes" : "no", taker[i] ? (isOpen(taker[i]) ? "YES (driver did not close it)" : "NO (driver closed it again)") : "-");
            else printf("  %s handle after delete: %s\n", k, !isOpen(hs[i]) ? "CLOSED by driver" : same && !same(hs[i], twin[i]) ? "closed, number reused" : "STILL OPEN");
        }
        printf("  handles: before import %lu, after import %lu, before delete %lu, after delete %lu\n", h0, h1, h2, handles());
    }
    for (int i = 0; i < spares; i++) CloseHandle(spare[i]);
    for (int i = 0; i < 2; i++) { if (taker[i] && isOpen(taker[i])) CloseHandle(taker[i]); CloseHandle(twin[i]); if (closing == AFTER && isOpen(hs[i])) CloseHandle(hs[i]); }
    fflush(stdout);
}

int main(int n, char **v) {
    setvbuf(stdout, 0, _IOFBF, 4096);
    const char *what = n > 1 ? v[1] : ""; int rounds = n > 2 ? atoi(v[2]) : 6; hiddenDesktop = n > 3 && !strcmp(v[3], "hidden");
    SetProcessDPIAware();
    if (hiddenDesktop) { HDESK d = CreateDesktopW(L"memoryProbe", 0, 0, 0, GENERIC_ALL, 0); if (!d || !SetThreadDesktop(d)) die("desktop"); }
    same = (Same)GetProcAddress(LoadLibraryA("kernelbase.dll"), "CompareObjectHandles");
    findCard();
    WNDCLASSW c = { CS_OWNDC, proc, 0, 0, GetModuleHandleW(0), 0, LoadCursorW(0, (LPCWSTR)IDC_ARROW), 0, 0, L"probe" }; RegisterClassW(&c);
    HWND base = make(1, 1, 0); HDC bdc = GetDC(base); setFormat(bdc); shared = wglCreateContext(bdc); if (!shared) die("wglCreateContext");
    wglMakeCurrent(bdc, shared); swapInterval = (void *)wglGetProcAddress("wglSwapIntervalEXT");
    printf("== %s, %d rounds, %s desktop, %s, %s\n", what, rounds, hiddenDesktop ? "hidden" : "person's", glGetString(GL_RENDERER), glGetString(GL_VERSION));
    int W = 1200, H = 900; settle(); last = mb(); say("start", 0);
    #define IS(x) (!strcmp(what, x))
    if (IS("close") || IS("close-own") || IS("close-small") || IS("close-current") || IS("close-hide") || IS("close-late")) {
        for (int i = 1; i <= rounds; i++) {
            HWND w = make(W, H, 0); HDC dc = GetDC(w); setFormat(dc); HGLRC gl = IS("close-own") ? wglCreateContext(dc) : shared; show(w); draw(dc, gl, W, H, 12);
            if (IS("close-small")) { size(w, 1, 1); draw(dc, gl, 1, 1, 3); }
            if (IS("close-hide")) { ShowWindow(w, SW_HIDE); draw(dc, gl, W, H, 1); }
            glFinish();
            // Destroyed while current, or let go of first as the host does.
            if (!IS("close-current")) wglMakeCurrent(0, 0);
            if (gl != shared) wglDeleteContext(gl);
            if (IS("close-late")) Sleep(300);
            ReleaseDC(w, dc); DestroyWindow(w); wglMakeCurrent(bdc, shared); SwapBuffers(bdc); settle(); say("closed", i);
        }
        Sleep(5000); settle(); say("5 s later", rounds);
    } else if (IS("hide")) { // One window hidden and shown again; every other round at another size.
        HWND w = make(W, H, 0); HDC dc = GetDC(w); setFormat(dc);
        for (int i = 1; i <= rounds; i++) { int x = i & 1 ? W : W - 200; size(w, x, H); show(w); draw(dc, shared, x, H, 12); settle(); say("shown", i); ShowWindow(w, SW_HIDE); settle(); say("hidden", i); }
    } else if (IS("sizes") || IS("sizes-finish") || IS("sizes-back") || IS("sizes-child") || IS("sizes-grow")) {
        // sizes-child: OpenGL draws on a child at the largest size, never resized, which the resized window clips.
        // sizes-grow: that child grows, by steps of 256, and never shrinks.
        int child = IS("sizes-child"), grow = IS("sizes-grow"); HWND p = 0, w; int cw = W + 40 * 8, ch = H, gw = 0;
        if (child || grow) { p = make(W, H, 0); w = make(child ? cw : (gw = (W + 255) / 256 * 256), ch, p); show(p); } else w = make(W, H, 0);
        HDC dc = GetDC(w); setFormat(dc); show(w); draw(dc, shared, W, H, 12); settle(); say("first size", 0);
        for (int i = 1; i <= 40; i++) {
            int x = W + (IS("sizes-back") ? (i & 1) * 8 : i * 8);
            size(p ? p : w, x, H); if (grow && x > gw) { gw += 256; size(w, gw, ch); }
            draw(dc, shared, x, H, 4); if (IS("sizes-finish")) { glFinish(); Sleep(30); }
            if (i % 10 == 0) { settle(); say("sizes", i); }
        }
        Sleep(3000); settle(); say("3 s later", 40);
        wglMakeCurrent(0, 0); ReleaseDC(w, dc); DestroyWindow(p ? p : w); wglMakeCurrent(bdc, shared); settle(); say("closed", 1);
    } else if (IS("reparent")) { // The child OpenGL draws on kept as its window closes, given to the next.
        HWND keep = make(1, 1, 0), w = 0; HDC dc = 0;
        for (int i = 1; i <= rounds; i++) {
            HWND p = make(W, H, 0); if (!w) { w = make(W, H, p); dc = GetDC(w); setFormat(dc); } else SetParent(w, p);
            show(p); draw(dc, shared, W, H, 12); settle(); SetParent(w, keep); DestroyWindow(p); pump(); settle(); say("closed", i);
        }
    } else if (!strncmp(what, "handles", 7)) {
        vulkan(); VkDevice d = device(); picture(d, IS("handles-closed") ? AT_ONCE : NEVER, 1, 1180, 870);
    } else if (!strncmp(what, "share", 5)) { // share-<never|after|atonce>-<new|one>
        vulkan(); int closing = strstr(what, "never") ? NEVER : strstr(what, "after") ? AFTER : AT_ONCE; VkDevice d = 0;
        for (int i = 1; i <= rounds; i++) {
            if (!d) d = device(); for (int k = 0; k < 3; k++) picture(d, closing, 0, 1180, 870);
            if (strstr(what, "-new")) { VI(vkDestroyDevice); vkDestroyDevice(d, 0); d = 0; } settle(); say("shared", i); printf("    handles %lu\n", handles());
        }
    } else die("unknown scenario");
    fflush(stdout); return 0;
}

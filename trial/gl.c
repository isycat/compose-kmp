// One start of a window as compose-kmp opens it: OpenGL set up on a worker while the main thread shows and paints it.
#define _WIN32_WINNT 0x0A00
#include <windows.h>
#include <dwmapi.h>
#include <GL/gl.h>
#include <stdio.h>
#include <string.h>
static LARGE_INTEGER t0,f; static double now(void){LARGE_INTEGER t;QueryPerformanceCounter(&t);return (t.QuadPart-t0.QuadPart)*1000.0/f.QuadPart;}
static struct{double t;const char*w;}ev[400]; static volatile LONG en;
static void at(const char*w){LONG i=InterlockedIncrement(&en)-1; if(i<400){ev[i].t=now();ev[i].w=w;}}
static int ppd=0;
static volatile LONG failed;
static void pfd(PIXELFORMATDESCRIPTOR*p){memset(p,0,sizeof*p);p->nSize=sizeof*p;p->nVersion=1;p->dwFlags=PFD_DRAW_TO_WINDOW|PFD_SUPPORT_OPENGL|PFD_DOUBLEBUFFER;p->iPixelType=PFD_TYPE_RGBA;p->cColorBits=32;p->cAlphaBits=8;p->cDepthBits=24;p->cStencilBits=8;}
static HWND make(void);
static DWORD WINAPI worker(void*a){HDC dc=a;PIXELFORMATDESCRIPTOR p;char out[4000];int o=0;pfd(&p);
  double begun=now(); int ok=0,tries=0;
  while(!ok&&now()-begun<5000){tries++;SetLastError(0);at("w:choose");int c=ChoosePixelFormat(dc,&p);DWORD e1=GetLastError();at("w:chosen");double t1=now();
    int s=0;DWORD e2=0;if(c){SetLastError(0);s=SetPixelFormat(dc,c,&p);e2=GetLastError();at("w:set");}
    ok=c&&s; if(!ok||tries>1){if(o<3300)o+=sprintf(out+o,"   try %d at %.1f: chosen %d (error %lu, until %.1f) set %d (error %lu, until %.1f)\n",tries,begun,c,e1,t1,s,e2,now());}
    if(!ok){SetLastError(0);int n=DescribePixelFormat(dc,1,0,NULL);DWORD e=GetLastError();if(o<3300)o+=sprintf(out+o,"   formats %d (error %lu) window %d visible %d ownformat %d\n",n,e,IsWindow(WindowFromDC(dc)),IsWindowVisible(WindowFromDC(dc)),GetPixelFormat(dc));Sleep(tries<5?1:20);} }
  HGLRC g=0;DWORD e=0;const char*r="none"; if(ok){SetLastError(0);g=wglCreateContext(dc);e=GetLastError();at("w:context"); if(g){wglMakeCurrent(dc,g);r=(const char*)glGetString(GL_RENDERER);if(!r)r="null";at("w:current");wglMakeCurrent(0,0);}}
  if(tries>1||!ok||!g){failed=1;printf("  WORKER tries %d ok %d context %d (error %lu) renderer %s\n%s",tries,ok,g!=0,e,r,out);}
  else printf("  fine %.0f..%.0f ms %s\n",begun,now(),r);
  return 0;}
static LRESULT CALLBACK proc(HWND h,UINT m,WPARAM w,LPARAM l){if(m==WM_ERASEBKGND)return 1;return DefWindowProcW(h,m,w,l);}
static void paint(HWND h){RECT r;GetClientRect(h,&r);int w=r.right,q=r.bottom;static char*px;if(!px)px=calloc(w*q,4);HDC d=GetDCEx(h,0,DCX_CACHE);BITMAPINFO b={0};b.bmiHeader.biSize=sizeof b.bmiHeader;b.bmiHeader.biWidth=w;b.bmiHeader.biHeight=-q;b.bmiHeader.biPlanes=1;b.bmiHeader.biBitCount=32;SetDIBitsToDevice(d,0,0,w,q,0,0,0,q,px,&b,DIB_RGB_COLORS);GdiFlush();ReleaseDC(h,d);}
static HWND make(void){return CreateWindowExW(0,L"Trial",L"t",WS_OVERLAPPEDWINDOW,CW_USEDEFAULT,CW_USEDEFAULT,900,650,0,0,GetModuleHandleW(0),0);}
static WNDPROC old;static LRESULT CALLBACK sub(HWND h,UINT m,WPARAM w,LPARAM l){return CallWindowProcW(old,h,m,w,l);}
static void busily(HWND h,const char*m,int i){UINT k=SWP_NOZORDER|SWP_NOACTIVATE;
  if(!strcmp(m,"busymove"))SetWindowPos(h,0,50+i%200,50,0,0,k|SWP_NOSIZE);
  if(!strcmp(m,"busysize"))SetWindowPos(h,0,50,50,600+i%300,500+i%99,k);
  if(!strcmp(m,"busyframe"))SetWindowPos(h,0,0,0,0,0,k|SWP_NOSIZE|SWP_NOMOVE|SWP_FRAMECHANGED);
  if(!strcmp(m,"busystyle"))SetWindowLongPtrW(h,GWL_STYLE,GetWindowLongPtrW(h,GWL_STYLE)^WS_CLIPCHILDREN);
  if(!strcmp(m,"busyproc")){WNDPROC o=(WNDPROC)SetWindowLongPtrW(h,GWLP_WNDPROC,(LONG_PTR)sub);if(o!=sub)old=o;}
  if(!strcmp(m,"busycloak")){BOOL b=i&1;DwmSetWindowAttribute(h,DWMWA_CLOAK,&b,4);}
  if(!strcmp(m,"busyflush"))DwmFlush();
  if(!strcmp(m,"busypaint"))paint(h);
  if(!strcmp(m,"busymax"))ShowWindow(h,i&1?SW_SHOWMAXIMIZED:SW_SHOWNORMAL);
  if(!strcmp(m,"busydc")){HDC d=GetDC(0);GetDeviceCaps(d,LOGPIXELSX);ReleaseDC(0,d);}
}
// A worker asks for a format over and over for 1.5 s, never setting it, while the main thread does one thing over and over.
static volatile int stop;static HDC asked;
struct asks{long n,bad,setbad;DWORD err;double longest;long run,maxrun;int describe;};
static int format;static HGLRC kept;
static int own(void){HGLRC g=wglCreateContext(asked);if(g)wglDeleteContext(g);return g!=0;}
static int current(void){int r=wglMakeCurrent(asked,kept);DWORD e=GetLastError();wglMakeCurrent(0,0);SetLastError(e);return r;}
static DWORD WINAPI asker(void*a){struct asks*s=a;PIXELFORMATDESCRIPTOR p;double since=0;while(!stop){pfd(&p);SetLastError(0);int c;if(s->describe>1)c=s->describe==2?SetPixelFormat(asked,format,&p):s->describe==3?own():s->describe==4?current():0;else if(s->describe){PIXELFORMATDESCRIPTOR q;c=DescribePixelFormat(asked,1,sizeof q,&q);}else c=ChoosePixelFormat(asked,&p);DWORD e=GetLastError();s->n++;
  if(s->n%64==0)Sleep(1);
  if(!c){s->bad++;s->err=e;if(!since)since=now();s->run++;if(s->run>s->maxrun)s->maxrun=s->run;}else{if(since){double d=now()-since;if(d>s->longest)s->longest=d;since=0;}s->run=0;}}return 0;}
static void many(const char*what,int describe,int other){stop=0;HWND h=make();HWND h2=other?make():0;asked=GetDC(other?h2:h);struct asks s={0};s.describe=describe;if(describe>1){PIXELFORMATDESCRIPTOR p;pfd(&p);format=ChoosePixelFormat(asked,&p);SetPixelFormat(asked,format,&p);kept=wglCreateContext(asked);}HANDLE t=CreateThread(0,0,asker,&s,0,0);
  if(strcmp(what,"showhide")&&strcmp(what,"nothing"))ShowWindow(h,SW_SHOWNORMAL);
  double b=now();int i=0;for(;now()-b<1500;i++){if(!strcmp(what,"showhide"))ShowWindow(h,i&1?SW_HIDE:SW_SHOWNORMAL);else if(!strcmp(what,"nothing"))Sleep(5);else busily(h,what,i);MSG m;for(int k=0;k<20&&PeekMessageW(&m,0,0,0,PM_REMOVE);k++)DispatchMessageW(&m);if(i%8==0)Sleep(1);}
  stop=1;while(WaitForSingleObject(t,5)){MSG m;for(int k=0;k<20&&PeekMessageW(&m,0,0,0,PM_REMOVE);k++)DispatchMessageW(&m);}
  printf("MANY %-10s %s%s acts %d asks %ld refused %ld error %lu longest %.2f ms, %ld in a row\n",what,(const char*[]){"choose","describe","set","create","current"}[describe],other?" other window":"",i,s.n,s.bad,s.err,s.longest,s.maxrun);fflush(stdout);DestroyWindow(h);if(h2)DestroyWindow(h2);}
static void once(const char*w){ // the driver behind it
  HWND h=make();HDC d=GetDC(h);PIXELFORMATDESCRIPTOR p;pfd(&p);int c=ChoosePixelFormat(d,&p);SetPixelFormat(d,c,&p);HGLRC g=wglCreateContext(d);wglMakeCurrent(d,g);printf("MANY driver %s %s\n",glGetString(GL_VENDOR),glGetString(GL_RENDERER));wglMakeCurrent(0,0);wglDeleteContext(g);DestroyWindow(h);}
int main(int c,char**v){QueryPerformanceFrequency(&f);QueryPerformanceCounter(&t0);const char*mode=v[1];
  SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
  WNDCLASSEXW k={sizeof k};k.style=CS_OWNDC|CS_HREDRAW|CS_VREDRAW;k.lpfnWndProc=proc;k.hInstance=GetModuleHandleW(0);k.lpszClassName=L"Trial";RegisterClassExW(&k);
  if(!strcmp(mode,"many")){if(c<3){once("");return 0;}many(v[2],c>3?v[3][0]=='d'?1:v[3][0]=='s'?2:v[3][0]=='c'?3:v[3][0]=='m'?4:0:0,c>3&&v[3][0]=='o');return 0;}
  int two=!strcmp(mode,"two"),quiet=!strcmp(mode,"quiet"),single=!strcmp(mode,"single"),hidden=!strcmp(mode,"hidden");
  int busy=!strncmp(mode,"busy",4);
  HWND h=make();HDC dc=GetDC(h);HANDLE t[2];int n=0;
  if(single){worker(dc);}
  else{ t[n++]=CreateThread(0,0,worker,dc,0,0);
   if(two){HWND h2=make();t[n++]=CreateThread(0,0,worker,GetDC(h2),0,0);}
   if(!quiet&&!hidden){BOOL y=TRUE,no=FALSE;DwmSetWindowAttribute(h,DWMWA_CLOAK,&y,4);at("m:cloaked");ShowWindow(h,SW_SHOWNORMAL);at("m:shown");UpdateWindow(h);paint(h);at("m:painted");DwmFlush();at("m:flushed");DwmSetWindowAttribute(h,DWMWA_CLOAK,&no,4);at("m:uncloaked");}
   if(quiet)ShowWindow(h,SW_SHOWNORMAL);
   for(int round=0;;round++){if(WaitForMultipleObjects(n,t,TRUE,busy?0:16)==WAIT_OBJECT_0)break;busily(h,mode,round);MSG m;while(PeekMessageW(&m,0,0,0,PM_REMOVE)){at("m:message");DispatchMessageW(&m);}if(!quiet&&!hidden&&!busy){paint(h);at("m:painted");}}
  }
  if(failed){for(int i=0;i<en&&i<400&&i<60;i++)printf("    %.2f %s\n",ev[i].t,ev[i].w);}
  fflush(stdout);return failed?7:0;}

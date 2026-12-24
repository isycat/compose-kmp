#!/usr/bin/env bash
# OpenGL on a Windows runner, which has no graphics card and so only Windows' own OpenGL 1.1, too old for the interface:
# Mesa's software renderer (llvmpipe), from MSYS2's signed package, registered as the system's OpenGL driver.
set -euo pipefail
/c/msys64/usr/bin/pacman.exe -Sy --noconfirm --needed mingw-w64-ucrt-x86_64-mesa
mesa=/c/msys64/ucrt64/bin
system=/c/Windows/System32
driver=libgallium_wgl.dll
PATH="$mesa:$PATH" ldd "$mesa/$driver" | sed -n 's|.*=> \(/c/msys64/ucrt64/[^ ]*\).*|\1|p' | sort -u | while read -r library; do cp -n "$library" "$system/"; done
cp "$mesa/$driver" "$system/"
key='HKLM\SOFTWARE\Microsoft\Windows NT\CurrentVersion\OpenGLDrivers\MSOGL'
reg() { MSYS_NO_PATHCONV=1 reg.exe add "$key" /v "$1" /t "$2" /d "$3" /f; }
reg DLL REG_SZ "$driver"
reg DriverVersion REG_DWORD 1
reg Flags REG_DWORD 1
reg Version REG_DWORD 2
echo "GALLIUM_DRIVER=llvmpipe" >> "$GITHUB_ENV"

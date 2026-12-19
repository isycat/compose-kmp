@echo off
rem Builds Skia's Windows DLL (build-bridges.sh) into %1, in MSVC's environment with Visual Studio's or Konan's LLVM.
for /f "usebackq tokens=*" %%i in (`"%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe" -latest -property installationPath`) do set VS=%%i
call "%VS%\VC\Auxiliary\Build\vcvars64.bat" || exit /b 1
if exist "%VS%\VC\Tools\Llvm\x64\bin" set "PATH=%VS%\VC\Tools\Llvm\x64\bin;%PATH%"
set "GIT_BASH=%ProgramFiles%\Git\bin\bash.exe"
if not exist "%GIT_BASH%" for /f "usebackq tokens=*" %%g in (`where git 2^>nul`) do (
    if exist "%%~dpg..\bin\bash.exe" set "GIT_BASH=%%~dpg..\bin\bash.exe"
)
"%GIT_BASH%" "%~dp0build-bridges.sh" %1

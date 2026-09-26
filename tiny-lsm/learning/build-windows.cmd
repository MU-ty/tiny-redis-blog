@echo off
setlocal
pushd "%~dp0"
where cl >nul 2>nul
if not errorlevel 1 goto compile
set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
if not exist "%VSWHERE%" goto missing
for /f "usebackq tokens=*" %%i in (`"%VSWHERE%" -latest -prerelease -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set "TINY_VS=%%i"
if not defined TINY_VS goto missing
call "%TINY_VS%\VC\Auxiliary\Build\vcvars64.bat"
if errorlevel 1 goto failure
:compile
if not exist build mkdir build
cl /nologo /std:c++20 /EHsc /utf-8 /W4 /Fe:tiny-redis.exe /Fo:build\server.obj server.cpp /link ws2_32.lib
if errorlevel 1 goto failure
cl /nologo /std:c++20 /EHsc /utf-8 /W4 /Fe:build\storage-test.exe /Fo:build\test_storage.obj test_storage.cpp
if errorlevel 1 goto failure
build\storage-test.exe
if errorlevel 1 goto failure
popd
exit /b 0
:missing
echo Install Visual Studio C++ Build Tools, or run this in an x64 Native Tools Command Prompt.
:failure
popd
exit /b 1

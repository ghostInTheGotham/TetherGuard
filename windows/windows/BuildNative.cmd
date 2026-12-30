@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 1
echo TetherGuard 15.5 - Build portable Windows companion helper
echo Use only on your own phone's Wi-Fi hotspot.
if not exist "PresenceSenderCompanion.cpp" goto missing
where.exe cl.exe >nul 2>&1
if not errorlevel 1 goto compile
set "InstallDir="
if not exist "%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe" goto fallback
pushd "%ProgramFiles(x86)%\Microsoft Visual Studio\Installer"
for /f "usebackq tokens=*" %%i in (`vswhere.exe -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set "InstallDir=%%i"
popd
if not defined InstallDir goto fallback
if not exist "%InstallDir%\Common7\Tools\VsDevCmd.bat" goto fallback
call "%InstallDir%\Common7\Tools\VsDevCmd.bat" -arch=x64 -host_arch=x64 -no_logo
if errorlevel 1 goto fallback
cd /d "%~dp0"
:compile
echo Building with Microsoft C++...
cl.exe /nologo /EHsc /W4 /MT /O2 /std:c++17 PresenceSenderCompanion.cpp /Fe:PresenceSenderCompanion.exe /link Ws2_32.lib Crypt32.lib Bcrypt.lib
if errorlevel 1 goto failed
goto test
:fallback
cd /d "%~dp0"
where.exe g++.exe >nul 2>&1
if errorlevel 1 goto nocompiler
echo Building with g++...
g++.exe -std=c++17 -O2 -Wall -Wextra -static -static-libgcc -static-libstdc++ PresenceSenderCompanion.cpp -o PresenceSenderCompanion.exe -lws2_32 -lcrypt32 -lbcrypt
if errorlevel 1 goto failed
:test
echo Native helper build successful.
popd
exit /b 0
:missing
echo Extract the whole ZIP first. Keep BuildNative.cmd next to PresenceSenderCompanion.cpp.
goto failed
:nocompiler
echo No compiler detected. Run this file in the x64 Native Tools Command Prompt for VS 2022.
echo If needed, install Desktop development with C++ using Visual Studio Installer.
:failed
echo Test stopped. Copy the error above for troubleshooting.
popd
exit /b 1

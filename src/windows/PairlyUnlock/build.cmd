@echo off
rem Builds the sign-in add-on: build.cmd <output dll>
setlocal
set "OUT=%~f1"
set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
if not exist "%VSWHERE%" echo error : Visual Studio with the C++ tools is needed to build PairlyUnlock. & exit /b 1
for /f "usebackq delims=" %%i in (`"%VSWHERE%" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set "VS=%%i"
if not defined VS echo error : Visual Studio with the C++ tools is needed to build PairlyUnlock. & exit /b 1
set "PATH=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer;%PATH%"
call "%VS%\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1
if not exist "%~dp1" mkdir "%~dp1"
cd /d "%~dp1" || exit /b 1
cl /nologo /std:c++17 /EHsc /W4 /O2 /MT /GS /guard:cf /DUNICODE /D_UNICODE /LD "%~dp0PairlyUnlock.cpp" /link /DEF:"%~dp0PairlyUnlock.def" /guard:cf /DYNAMICBASE /OUT:"%OUT%"

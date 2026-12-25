@echo off
setlocal EnableExtensions DisableDelayedExpansion
cd /d "%~dp0" || exit /b 1

if not defined ANDROID_HOME set "ANDROID_HOME=%ANDROID_SDK_ROOT%"
if not defined ANDROID_HOME set "ANDROID_HOME=M:\Android\Sdk"
set "PATH=%ANDROID_HOME%\platform-tools;%PATH%"

echo ========================================================
echo        FLUX Android - Build ^& Install on USB Device
echo ========================================================

call build.bat
if errorlevel 1 exit /b 1

set "APK=%CD%\build\FLUX-Android.apk"
if not exist "%APK%" (
    echo Error: Built APK not found at "%APK%".
    pause
    exit /b 1
)

adb start-server >nul 2>&1
if errorlevel 1 (
    echo Error: adb not found. Check ANDROID_HOME: %ANDROID_HOME%
    pause
    exit /b 1
)

set "SERIAL="
set "UNAUTH="
for /f "skip=1 tokens=1,2" %%D in ('adb devices') do (
    if "%%E"=="device" (
        for /f "tokens=1 delims=-" %%P in ("%%D") do (
            if /i not "%%P"=="emulator" if not defined SERIAL set "SERIAL=%%D"
        )
    ) else if "%%E"=="unauthorized" (
        set "UNAUTH=%%D"
    )
)

if not defined SERIAL (
    echo.
    if defined UNAUTH (
        echo Device [%UNAUTH%] is unauthorized. Accept the USB debugging prompt on your phone and try again.
    ) else (
        echo No USB Android device detected. Enable USB debugging and connect your phone via USB.
    )
    adb devices
    pause
    exit /b 1
)

echo.
echo Installing "%APK%" on device [%SERIAL%]...
adb -s "%SERIAL%" install -r -t "%APK%"
if errorlevel 1 (
    echo.
    echo Install failed. Check the error above.
    pause
    exit /b 1
)

echo Launching FLUX on [%SERIAL%]...
adb -s "%SERIAL%" shell am start -S -W -n "app.flux/app.flux.FLUXApp"
if errorlevel 1 (
    echo Warning: Installed successfully, but could not auto-launch activity.
)

echo.
echo ========================================================
echo   Done! FLUX is installed on [%SERIAL%].
echo ========================================================
exit /b 0

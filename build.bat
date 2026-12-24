@echo off
setlocal EnableExtensions DisableDelayedExpansion
cd /d "%~dp0" || exit /b 1

echo ========================================================
echo               FLUX Android - Building APK
echo ========================================================

call gradlew.bat assembleDebug
if errorlevel 1 (
    echo.
    echo Build failed. Check the errors above.
    pause
    exit /b 1
)

set "BUILT_APK="
for %%F in ("build\outputs\apk\debug\*.apk") do (
    set "BUILT_APK=%%~fF"
)

if not defined BUILT_APK (
    echo.
    echo Error: No APK found in build\outputs\apk\debug\
    pause
    exit /b 1
)

copy /y "%BUILT_APK%" "build\FLUX-Android.apk" >nul
if errorlevel 1 (
    echo.
    echo Error: Failed to copy APK to build\FLUX-Android.apk
    pause
    exit /b 1
)

echo.
echo ========================================================
echo   Build succeeded!
echo   Output: %CD%\build\FLUX-Android.apk
echo ========================================================
exit /b 0

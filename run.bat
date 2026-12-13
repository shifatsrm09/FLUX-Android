@echo off
setlocal EnableExtensions DisableDelayedExpansion
cd /d "%~dp0" || exit /b 1
set "AVD=Pixel_4"
if not defined ANDROID_HOME set "ANDROID_HOME=%ANDROID_SDK_ROOT%"
if not defined ANDROID_HOME set "ANDROID_HOME=M:\Android\Sdk"
if not defined ANDROID_AVD_HOME if exist "M:\Android\avd\Pixel_4.ini" set "ANDROID_AVD_HOME=M:\Android\avd"
set "PATH=%ANDROID_HOME%\platform-tools;%ANDROID_HOME%\emulator;%PATH%"
set "RESET="
if /i "%~1"=="--reset" (
    set "RESET=1"
    shift
)
set "APK=%~f1"
if defined RESET if not defined APK if exist "build\outputs\apk\debug\FLUX-android-debug.apk" set "APK=%CD%\build\outputs\apk\debug\FLUX-android-debug.apk"
if not defined APK if exist "FLUX.apk" set "APK=%CD%\FLUX.apk"
if defined APK goto inspect

echo Building the current FLUX source...
call gradlew.bat clean assembleDebug --no-build-cache
if errorlevel 1 goto failed
for %%F in ("build\outputs\apk\debug\*.apk") do (
    if defined APK goto failed
    set "APK=%%~fF"
)

:inspect
if not exist "%APK%" (
    echo Missing APK. Place FLUX.apk next to run.bat or drop an APK onto it.
    goto failed
)
echo Selected APK: "%APK%"
set "AAPT="
for /d %%D in ("%ANDROID_HOME%\build-tools\*") do if exist "%%D\aapt.exe" set "AAPT=%%D\aapt.exe"
if not defined AAPT (
    echo Android build tools missing from "%ANDROID_HOME%".
    goto failed
)
set "INFO=%TEMP%\flux-%RANDOM%-%RANDOM%.txt"
"%AAPT%" dump badging "%APK%" > "%INFO%"
if errorlevel 1 goto failed
set "PKG="
set "ACT="
for /f "tokens=1,2 delims='" %%A in ('findstr /b /c:"package: name=" /c:"launchable-activity: name=" "%INFO%"') do (
    if "%%A"=="package: name=" set "PKG=%%B"
    if "%%A"=="launchable-activity: name=" set "ACT=%%B"
)
del "%INFO%"
if not defined ACT goto failed
if not "%PKG%"=="app.flux" if not "%PKG%"=="com.shifat.flux" (
    echo Expected a FLUX APK.
    goto failed
)
echo Target: %PKG%/%ACT% on %AVD%
adb start-server || goto failed
call :findDevice
if not defined RESET if defined SERIAL goto waitBoot
if not defined RESET goto coldBoot
echo Restarting only %AVD% without restoring snapshots...
if defined SERIAL adb -s "%SERIAL%" emu kill
rem Offline devices may be invisible to ADB. Match the SDK path and exact AVD.
powershell.exe -NoProfile -Command "$ErrorActionPreference='Stop'; $root=$env:ANDROID_HOME.TrimEnd('\')+'\emulator\'; $pattern='(?:^|\s)(?:-avd\s+|@)'+[regex]::Escape($env:AVD)+'(?=\s|$)'; $targets=Get-CimInstance Win32_Process | Where-Object { $_.Name -like 'qemu-system-*.exe' -and $_.ExecutablePath -and $_.ExecutablePath.StartsWith($root,[StringComparison]::OrdinalIgnoreCase) -and ($_.CommandLine.Replace([char]34,[char]32) -match $pattern) }; foreach($t in $targets){ $p=Get-Process -Id $t.ProcessId -ErrorAction SilentlyContinue; if($p -and $p.StartTime -le $t.CreationDate.AddSeconds(1)){ [void]$p.CloseMainWindow(); if(!$p.WaitForExit(15000)){ $p.Kill(); $p.WaitForExit() } } }"
if errorlevel 1 goto failed
timeout /t 3 /nobreak >nul

:coldBoot
echo Cold booting %AVD%...
start "FLUX Emulator" "%ANDROID_HOME%\emulator\emulator.exe" -avd "%AVD%" -no-snapshot || goto failed

:waitBoot
echo Waiting for Android...
set /a remaining=150
:poll
call :findDevice
if defined SERIAL (
    adb -s "%SERIAL%" shell getprop sys.boot_completed 2>nul | findstr /b "1" >nul
    if not errorlevel 1 (
        adb -s "%SERIAL%" shell pm path android 2>nul | findstr /b "package:" >nul
        if not errorlevel 1 goto install
    )
)
set /a remaining-=1
if %remaining% leq 0 (
    adb devices
    echo Timed out waiting for %AVD%.
    goto failed
)
timeout /t 2 /nobreak >nul
goto poll

:install
echo Installing "%APK%" on %AVD% [%SERIAL%]...
adb -s "%SERIAL%" install --no-streaming -r -t "%APK%"
if errorlevel 1 goto failed
echo Installed %PKG%. Starting the installed activity...
adb -s "%SERIAL%" shell am start -S -W -n "%PKG%/%ACT%"
if errorlevel 1 goto failed
exit /b 0

:findDevice
set "SERIAL="
for /f "tokens=1,2" %%D in ('adb devices') do (
    if "%%E"=="device" for /f "tokens=1 delims=-" %%P in ("%%D") do (
        if "%%P"=="emulator" for /f "delims=" %%N in ('adb -s %%D emu avd name 2^>nul') do (
            if "%%N"=="%AVD%" set "SERIAL=%%D"
        )
    )
)
exit /b 0

:failed
echo FLUX setup failed. Check the error above.
pause
exit /b 1

@echo off
chcp 65001 >nul

set "ANDROID_HOME=C:\Users\Alexander\AppData\Local\Android\Sdk"
set "JAVA_HOME=C:\Program Files\Eclipse Adoptium\jdk-17.0.18.8-hotspot"
set "PATH=%JAVA_HOME%\bin;%ANDROID_HOME%\platform-tools;%PATH%"

cd /d "%~dp0"

echo [*] Building XteinkFlasher Android APK...
echo [*] ANDROID_HOME=%ANDROID_HOME%
echo [*] JAVA_HOME=%JAVA_HOME%
echo.

call gradlew.bat assembleDebug

if %ERRORLEVEL% equ 0 (
    echo.
    echo [OK] Build successful!
    echo [OK] APK: app\build\outputs\apk\debug\app-debug.apk
) else (
    echo.
    echo [XX] Build failed with error %ERRORLEVEL%
)

pause

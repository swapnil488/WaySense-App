@echo off
cd /d "%~dp0"
set "JAVA_HOME="
for %%P in ("C:\Program Files\Android\Android Studio1\jbr" "C:\Program Files\Android\Android Studio\jbr" "%LOCALAPPDATA%\Programs\Android Studio\jbr" "%LOCALAPPDATA%\Programs\Android Studio Preview\jbr" "C:\Program Files\Android\Android Studio Preview\jbr") do (
  if not defined JAVA_HOME if exist "%%~P\bin\java.exe" set "JAVA_HOME=%%~P"
)
echo JAVA_HOME=%JAVA_HOME%> build_log.txt
echo Building WaySense debug APK... see build_log.txt
call gradlew.bat assembleDebug --console=plain >> build_log.txt 2>&1
set RC=%ERRORLEVEL%
>> build_log.txt echo EXIT=%RC%
echo Done. Exit code %RC%

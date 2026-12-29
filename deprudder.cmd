@echo off
setlocal
set "DS_JAVA=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "DS_JAVA=%JAVA_HOME%\bin\java.exe"
if exist "%USERPROFILE%\.jdks" (
  for /d %%J in ("%USERPROFILE%\.jdks\*21*") do if exist "%%~fJ\bin\java.exe" set "DS_JAVA=%%~fJ\bin\java.exe"
)
if defined DEVSKIPPER_JAVA_HOME set "DS_JAVA=%DEVSKIPPER_JAVA_HOME%\bin\java.exe"
if defined DEPRUDDER_JAVA_HOME set "DS_JAVA=%DEPRUDDER_JAVA_HOME%\bin\java.exe"
set "DS_JAR=%~dp0target\deprudder.jar"
if exist "%~dp0deprudder.jar" set "DS_JAR=%~dp0deprudder.jar"
if not exist "%DS_JAR%" (
  echo Build DepRudder first with mvnw.cmd package using JDK 21. 1>&2
  exit /b 1
)
"%DS_JAVA%" -jar "%DS_JAR%" %*
exit /b %ERRORLEVEL%

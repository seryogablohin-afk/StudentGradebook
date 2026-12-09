@echo off
setlocal
pushd "%~dp0" || exit /b 1

call :findJdk
if errorlevel 1 goto finish
call "%~dp0gradlew.bat" build
if errorlevel 1 goto finish
"%JAVA_HOME%\bin\java.exe" -jar "build\app\StudentGradebook.jar" %*

:finish
set "RESULT=%ERRORLEVEL%"
popd
exit /b %RESULT%

:findJdk
set "GRADEBOOK_JDK="
if defined JAVA_HOME call :useJdk "%JAVA_HOME%"
for /f "delims=" %%J in ('where javac.exe 2^>nul') do if not defined GRADEBOOK_JDK call :useJdk "%%~dpJ.."
for /d %%J in ("%USERPROFILE%\.jdks\*") do if not defined GRADEBOOK_JDK call :useJdk "%%~fJ"
if not defined GRADEBOOK_JDK (
    >&2 echo JDK 17 was not found. Set JAVA_HOME to the JDK 17 directory.
    exit /b 1
)
set "JAVA_HOME=%GRADEBOOK_JDK%"
exit /b 0

:useJdk
if not exist "%~f1\bin\javac.exe" exit /b 1
if not exist "%~f1\release" exit /b 1
for /f "usebackq tokens=1,* delims==" %%A in ("%~f1\release") do if "%%A"=="JAVA_VERSION" (
    for /f "tokens=1 delims=.-+" %%V in ("%%~B") do if "%%V"=="17" set "GRADEBOOK_JDK=%~f1"
)
exit /b 0

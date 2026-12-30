@echo off
setlocal enabledelayedexpansion

set "SCRIPT_DIR=%~dp0"
set "MAVEN_VERSION=3.9.9"
set "MAVEN_URL=https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/%MAVEN_VERSION%/apache-maven-%MAVEN_VERSION%-bin.zip"
set "WRAPPER_DIR=%USERPROFILE%\.m2\wrapper\dists\apache-maven-%MAVEN_VERSION%"
set "MAVEN_HOME=%WRAPPER_DIR%\apache-maven-%MAVEN_VERSION%"
set "MAVEN_CMD=%MAVEN_HOME%\bin\mvn.cmd"

if not exist "%MAVEN_CMD%" (
    echo Downloading Apache Maven %MAVEN_VERSION% to %WRAPPER_DIR% ...
    if not exist "%WRAPPER_DIR%" mkdir "%WRAPPER_DIR%"
    set "ZIP_FILE=%WRAPPER_DIR%\apache-maven-%MAVEN_VERSION%-bin.zip"
    powershell -NoProfile -ExecutionPolicy Bypass -Command "[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12; Invoke-WebRequest -Uri '%MAVEN_URL%' -OutFile '!ZIP_FILE!' -UseBasicParsing; Expand-Archive -Path '!ZIP_FILE!' -DestinationPath '%WRAPPER_DIR%' -Force; Remove-Item '!ZIP_FILE!' -Force"
    if errorlevel 1 (
        echo Failed to download Maven %MAVEN_VERSION%. Check your network connection.
        exit /b 1
    )
)

call "%MAVEN_CMD%" -f "%SCRIPT_DIR%pom.xml" %*
exit /b %ERRORLEVEL%

@echo off
setlocal DisableDelayedExpansion

rem Generate the historical PKCS12 test store for local clients.
rem Set APPROOK_EXAMPLE_TLS_PASSWORD in your environment before running.
rem Optional first argument: additional SANs, for example "dns:fixture.example".
rem The filename and alias remain compatible with existing local test configurations.
if not defined APPROOK_EXAMPLE_TLS_PASSWORD (
  echo Set APPROOK_EXAMPLE_TLS_PASSWORD to a disposable test password. 1>&2
  exit /b 1
)

set "OUT=%~dp0wilabs_test.jks"
set "SAN=dns:localhost,ip:127.0.0.1"
if not "%~1"=="" set "SAN=%SAN%,%~1"

rem Generate before replacing an existing store. Keep its previous contents in .bak.
set "NEW=%OUT%.%RANDOM%-%RANDOM%.tmp"
if exist "%NEW%" exit /b 1
keytool -genkeypair -alias wilabs -keyalg RSA -keysize 2048 -sigalg SHA256withRSA ^
  -validity 3650 -dname "CN=localhost" -ext "SAN=%SAN%" -storetype PKCS12 ^
  -keystore "%NEW%" -storepass:env APPROOK_EXAMPLE_TLS_PASSWORD ^
  -keypass:env APPROOK_EXAMPLE_TLS_PASSWORD -noprompt
if errorlevel 1 exit /b 1

if exist "%OUT%" (
  copy /y "%OUT%" "%OUT%.bak" >nul
  if errorlevel 1 exit /b 1
)
move /y "%NEW%" "%OUT%" >nul
if errorlevel 1 exit /b 1
echo Created local test store "%OUT%" with alias wilabs.

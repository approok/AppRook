@echo off
setlocal

if not defined APPROOK_EXAMPLE_TLS_PASSWORD (
    echo Set APPROOK_EXAMPLE_TLS_PASSWORD before generating the example certificate. 1>&2
    exit /b 2
)
set "CERT_DIR=%~dp0..\target\certs"
if not exist "%CERT_DIR%\." mkdir "%CERT_DIR%" || exit /b 1

keytool -genkeypair -alias approok-example -keyalg RSA -keysize 2048 -validity 30 ^
    -dname "CN=localhost, O=AppRook Example" -ext "SAN=dns:localhost,ip:127.0.0.1" ^
    -storetype JKS -keystore "%CERT_DIR%\example-tls.jks" ^
    -storepass:env APPROOK_EXAMPLE_TLS_PASSWORD -keypass:env APPROOK_EXAMPLE_TLS_PASSWORD
exit /b %ERRORLEVEL%

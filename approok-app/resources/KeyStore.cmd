@echo off
setlocal DisableDelayedExpansion
set "PASSWORD_ENV=APPROOK_EXAMPLE_TLS_PASSWORD"
if not defined APPROOK_EXAMPLE_TLS_PASSWORD if defined WILABS_SECRET set "PASSWORD_ENV=WILABS_SECRET"
if not defined %PASSWORD_ENV% (
    >&2 echo Set APPROOK_EXAMPLE_TLS_PASSWORD before generating the example keystore.
    exit /b 1
)
if not exist "%~dp0certs" mkdir "%~dp0certs" || exit /b 1
keytool -genkeypair -keystore "%~dp0certs\example-tls.jks" -storetype JKS ^
    -storepass:env %PASSWORD_ENV% -keypass:env %PASSWORD_ENV% ^
    -keyalg RSA -keysize 2048 -alias approok-example -dname "CN=localhost" ^
    -ext "SAN=dns:localhost,ip:127.0.0.1" -validity 365
exit /b %errorlevel%

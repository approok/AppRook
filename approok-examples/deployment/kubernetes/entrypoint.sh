#!/bin/sh
set -eu

: "${APPROOK_MAIN_CLASS:?Final approved launcher class is required}"
: "${APPROOK_SECURITY_PROFILE:?Production security profile is required}"
[ "$APPROOK_SECURITY_PROFILE" = Production ] || exit 2
[ -s /etc/approok/config/application.json ] || exit 2

exec java -cp '/opt/approok/lib/*' "$APPROOK_MAIN_CLASS" -c --f /etc/approok/config/application.json

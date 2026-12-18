#!/bin/sh
case "${1-}" in livez|readyz) ;; *) exit 2 ;; esac
status=$(curl -q --noproxy '*' --silent --connect-timeout 1 --max-time 2 \
  --output /dev/null --write-out '%{http_code}' "http://127.0.0.1:9465/$1") || exit 1
[ "$status" = 200 ]

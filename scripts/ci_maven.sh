#!/usr/bin/env bash
set -euo pipefail

version=3.10.0
central_url="https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$version/apache-maven-$version-bin.tar.gz"
archive_url="https://archive.apache.org/dist/maven/maven-3/$version/binaries/apache-maven-$version-bin.tar.gz"
archive="$RUNNER_TEMP/apache-maven-$version-bin.tar.gz"
digest=908b1501bfb420bf7c8affb855534a9c407fd6099367bfb9f2f2dcb8e9799102bffb84518cde74c679bd76870247c6528683abdd620581bffa90f95d92d175aa

download_maven() {
  curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
    --retry 2 --retry-max-time 30 --connect-timeout 10 --max-time 60 \
    --remove-on-error --output "$archive" "$1"
}

if ! download_maven "$central_url"; then
  printf '%s\n' 'Maven Central download failed. Trying the Apache archive.' >&2
  download_maven "$archive_url"
fi
printf '%s  %s\n' "$digest" "$archive" | sha512sum --check
tar --extract --gzip --file "$archive" --directory "$RUNNER_TEMP"
printf '%s\n' "$RUNNER_TEMP/apache-maven-$version/bin" >> "$GITHUB_PATH"

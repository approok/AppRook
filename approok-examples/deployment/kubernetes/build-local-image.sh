#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 4 ]]; then
  echo "Usage: bash build-local-image.sh LOCAL_BASE CANDIDATE_TAG RUNTIME_JARS OUTPUT_ARCHIVE" >&2
  exit 2
fi
base=$1
tag=$2
libs=$3
archive=$4
if [[ ! "$tag" =~ ^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$ || "$tag" == latest || "$tag" == REPLACE_* ]]; then
  echo "A fixed candidate tag is required." >&2
  exit 2
fi
if [[ "$base" != *@sha256:* && ( "${base##*/}" != *:* || "$base" == *:latest ) ]]; then
  echo "Specify a fixed, already-present Java 21 base image." >&2
  exit 2
fi
if [[ ! -d "$libs" || -e "$archive" || -L "$archive" ]]; then
  echo "Runtime JAR directory must exist and output archive must be new." >&2
  exit 2
fi
shopt -s nullglob
jars=("$libs"/*.jar)
if [[ ${#jars[@]} -eq 0 ]]; then
  echo "No runtime JARs provided." >&2
  exit 2
fi

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
archive_dir=$(cd -- "$(dirname -- "$archive")" && pwd -P)
archive="$archive_dir/$(basename -- "$archive")"
image="localhost/approok/reference:$tag"

command -v buildah >/dev/null
buildah inspect --type image "$base" >/dev/null
staging=$(mktemp -d "$archive_dir/approok-reference-image.XXXXXX")
if [[ "$staging" != "$archive_dir"/approok-reference-image.* || ! -d "$staging" || -L "$staging" ]]; then
  echo "Unexpected staging directory." >&2
  exit 2
fi
trap 'rm -rf -- "$staging"' EXIT
mkdir -p "$staging/context/lib"
cp -- "$script_dir/Dockerfile" "$script_dir/entrypoint.sh" "$script_dir/probe.sh" "$staging/context/"
cp -L -- "${jars[@]}" "$staging/context/lib/"
# Keep the staging root private and the copied libraries readable by UID 10001.
chmod 0755 "$staging/context/lib"
chmod 0644 "$staging/context/lib/"*.jar
buildah bud --pull=never --network=none --format docker \
  --build-arg "BASE_IMAGE=$base" -t "$image" "$staging/context"
buildah push "$image" "docker-archive:$staging/image.tar:$image"
if ! ln -T -- "$staging/image.tar" "$archive"; then
  echo "Could not publish a new archive at $archive; an existing destination was preserved." >&2
  exit 1
fi
printf 'Local image: %s\nArchive: %s\n' "$image" "$archive"
sha256sum -- "$archive"

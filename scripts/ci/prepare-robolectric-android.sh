#!/usr/bin/env bash
set -euo pipefail

maven_repo="${1:?Usage: prepare-robolectric-android.sh MAVEN_REPOSITORY [native]}"
if [[ $# -gt 2 || ( $# -eq 2 && $2 != native ) ]]; then
  printf 'Usage: %s MAVEN_REPOSITORY [native]\n' "$0" >&2
  exit 2
fi
prepare_framework() (
  version=$1
  sha256=$2
  artifact="android-all-instrumented-$version.jar"
  relative="org/robolectric/android-all-instrumented/$version/$artifact"
  jar="$maven_repo/$relative"

  verified() { printf '%s  %s\n' "$sha256" "$1" | shasum -a 256 --check --status; }
  if [[ -f "$jar" ]] && verified "$jar"; then exit 0; fi
  mkdir -p "$(dirname "$jar")"
  partial=$(mktemp "$jar.XXXXXXXX")
  trap 'rm -f "$partial"' EXIT
  for repository in https://maven-central.storage-download.googleapis.com/maven2 https://repo.maven.apache.org/maven2; do
    if ! curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
      --retry 2 --retry-all-errors --connect-timeout 20 --max-time 300 \
      --output "$partial" "$repository/$relative"; then
      continue
    fi
    if ! verified "$partial"; then
      printf 'Robolectric framework checksum mismatch for %s\n' "$artifact" >&2
      exit 1
    fi
    mv -f "$partial" "$jar"
    printf 'Prepared verified Robolectric framework %s\n' "$artifact"
    exit 0
  done
  printf 'Could not download Robolectric framework %s from the configured repositories\n' "$artifact" >&2
  exit 1
)

prepare_framework 10-robolectric-5803371-i7 700fb3bb88ff346969b955241b86d2f55d395488bf5df1e8eddfbd003980c78a
prepare_framework 14-robolectric-10818077-i7 3fdac2d463f431c6b8d83b9d0ca739e795de75fffedee648c6761bd4bd864701
if [[ ${2:-} == native ]]; then
  # The standalone suite uses Robolectric 4.18.1 and exercises SDKs 29, 34 and 35.
  prepare_framework 15-robolectric-14663667-2-i7 725bfeef52877008fda3ee2ab764577f50d4195ac8954ee54b937f1266bf48bb
  exit 0
fi
prepare_framework 15-robolectric-13954326-i7 06c4c8602d6db7486266a982bc55834ed6dfebd62a0b88daca204139ecf142cb
prepare_framework 16-robolectric-13921718-i7 16f1f751643d1d3d5592008846bbdfc1e57cff15e6ec303d26584de3b6ac25ec

#!/bin/bash
set -euo pipefail
[[ "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ && "$PIXEL_SOURCE" =~ ^[0-9a-f]{40}$ ]]
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
if ! git cat-file -e "$PIXEL_SOURCE^{commit}" 2>/dev/null; then
  git -c credential.helper= -c 'credential.helper=!gh auth git-credential' fetch --no-tags --depth=1 origin "$PIXEL_SOURCE"
fi
test "$(git rev-parse --verify "$PIXEL_SOURCE^{commit}")" = "$PIXEL_SOURCE"
if [[ "$PIXEL_SOURCE" == "$GITHUB_SHA" ]]; then exit 0; fi
check_field() {
  local source controller
  source=$(git show "$PIXEL_SOURCE:$1" | jq -er "$2")
  controller=$(git show "$GITHUB_SHA:$1" | jq -er "$2")
  test "$source" = "$controller"
}
check_field apps/app/aosp/pixel10a.json .releaseConfig
check_field package.json .packageManager
python3 "$(dirname "$0")/../../../scripts/ci/app_update_producer.py" launcher-pixel-check-source "$GITHUB_SHA" "$PIXEL_SOURCE"

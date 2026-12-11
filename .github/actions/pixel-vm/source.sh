#!/bin/bash
set -euo pipefail
[[ "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ && "$PIXEL_SOURCE" =~ ^[0-9a-f]{40}$ ]]
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
if ! git cat-file -e "$PIXEL_SOURCE^{commit}" 2>/dev/null; then
  git -c credential.helper= -c 'credential.helper=!gh auth git-credential' fetch --no-tags --depth=1 origin "$PIXEL_SOURCE"
fi
test "$(git rev-parse --verify "$PIXEL_SOURCE^{commit}")" = "$PIXEL_SOURCE"
if [[ "$PIXEL_SOURCE" == "$GITHUB_SHA" ]]; then exit 0; fi
board=$(git show "$PIXEL_SOURCE:apps/app/aosp/pixel10a.json" | jq -er .releaseConfig)
test "$board" = "$(jq -er .releaseConfig apps/app/aosp/pixel10a.json)"
git diff --exit-code --name-only "$GITHUB_SHA" "$PIXEL_SOURCE" -- \
  eliza.lock.json apps/app/aosp/pixel10a-release.json apps/app/aosp/pixel10a-ota-channel.json \
  apps/app/aosp/pixel10a-enrollment.json apps/app/aosp/pixel10a-qualification.json apps/app/aosp/pilot-system-update-enrollment.json apps/app/aosp/signing

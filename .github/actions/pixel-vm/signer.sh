#!/bin/bash
set -euo pipefail
umask 077
[[ "$TOOL_COMMIT" =~ ^[0-9a-f]{40}$ && "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ && "$PIXEL_SOURCE" =~ ^[0-9a-f]{40}$ ]]
test "$(git rev-parse HEAD)" = "$TOOL_COMMIT"
test "$PIXEL_RELEASE_IMAGE" = "https://www.googleapis.com/compute/v1/projects/alpha-aosp-lab-20261024/global/images/alpha-pixel-signer-$TOOL_COMMIT"
[[ "$PIXEL_RELEASE_IMAGE_ID" =~ ^[1-9][0-9]*$ && "$BUILDER_IMAGE_ID" =~ ^[1-9][0-9]*$ ]]
[[ "$BUILDER_IMAGE_ID" == "$RESOLVED_IMAGE_ID" && "$BUILDER_IMAGE_ID" != "$PIXEL_RELEASE_IMAGE_ID" ]]
for commit in "$PIXEL_SOURCE" "$GITHUB_SHA"; do
  if ! git cat-file -e "$commit^{commit}" 2>/dev/null; then
    git -c credential.helper= -c 'credential.helper=!gh auth git-credential' fetch --no-tags --depth=1 origin "$commit"
  fi
  test "$(git rev-parse --verify "$commit^{commit}")" = "$commit"
done
policy=(apps/app/aosp/pixel10a.json apps/app/aosp/pixel10a-release.json apps/app/aosp/pixel10a-ota-channel.json
  apps/app/aosp/pixel10a-enrollment.json apps/app/aosp/pilot-system-update-enrollment.json apps/app/aosp/signing)
if [[ "$PIXEL_PURPOSE" == qualification ]]; then
  policy+=(apps/app/aosp/pixel10a-qualification.json)
  test "$PIXEL_SOURCE" = "$GITHUB_SHA"
  git cat-file -e "$PIXEL_SOURCE:apps/app/aosp/pixel10a-qualification.json"
else
  test "$PIXEL_PURPOSE" = release
fi
git diff --exit-code --name-only "$PIXEL_SOURCE" "$GITHUB_SHA" -- eliza.lock.json "${policy[@]}"
git diff --exit-code --name-only "$PIXEL_SOURCE" "$TOOL_COMMIT" -- "${policy[@]}" ':(exclude)apps/app/aosp/signing/release-signer.json'
cert() { git show "$1:apps/app/aosp/signing/release-signer.json" | jq -er '.signerSha256 | select(test("^[0-9a-f]{64}$"))'; }
test "$(cert "$PIXEL_SOURCE")" = "$(cert "$TOOL_COMMIT")"
sdk=$(git show "$PIXEL_SOURCE:eliza.lock.json" | jq -er '.commit | select(test("^[0-9a-f]{40}$"))')
jq -n --arg toolCommit "$TOOL_COMMIT" --arg productSdk "$sdk" --arg builderImageId "$BUILDER_IMAGE_ID" \
  --arg signerImageId "$PIXEL_RELEASE_IMAGE_ID" '{$toolCommit,$productSdk,$builderImageId,$signerImageId}' > "$RUNNER_TEMP/pixel-signer.json"
printf 'PIXEL_RELEASE_IMAGE=%s\nPIXEL_RELEASE_IMAGE_ID=%s\n' "$PIXEL_RELEASE_IMAGE" "$PIXEL_RELEASE_IMAGE_ID" >> "$GITHUB_ENV"

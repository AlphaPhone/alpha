#!/bin/bash
set -euo pipefail
umask 077
[[ "$TOOL_COMMIT" =~ ^[0-9a-f]{40}$ && "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ && "$PIXEL_SOURCE" =~ ^[0-9a-f]{40}$ ]]
test "$(git rev-parse HEAD)" = "$TOOL_COMMIT"
test "$PIXEL_RELEASE_IMAGE" = "https://www.googleapis.com/compute/v1/projects/alpha-aosp-lab-20261024/global/images/alpha-pixel-signer-$TOOL_COMMIT"
[[ "$PIXEL_RELEASE_IMAGE_ID" =~ ^[1-9][0-9]*$ ]]
if [[ "${PIXEL_LEGACY_OTA:-none}" != none ]]; then
  [[ "$PIXEL_SOURCE" == "$GITHUB_SHA" && -z "$BUILDER_IMAGE_ID" && -z "$RESOLVED_IMAGE_ID" ]]
  gh api --method GET "repos/$GITHUB_REPOSITORY/actions/workflows/ci.yml/runs" -f branch=main -f event=push -f status=success -f head_sha="$GITHUB_SHA" |
    jq -e --arg sha "$GITHUB_SHA" 'any(.workflow_runs[]; .head_sha == $sha and .head_repository.id == 1396333361 and .head_branch == "main" and .event == "push" and .conclusion == "success")' >/dev/null
else
  [[ "$BUILDER_IMAGE_ID" =~ ^[1-9][0-9]*$ && "$BUILDER_IMAGE_ID" == "$RESOLVED_IMAGE_ID" && "$BUILDER_IMAGE_ID" != "$PIXEL_RELEASE_IMAGE_ID" ]]
fi
for commit in "$PIXEL_SOURCE" "$GITHUB_SHA"; do
  if ! git cat-file -e "$commit^{commit}" 2>/dev/null; then
    git -c credential.helper= -c 'credential.helper=!gh auth git-credential' fetch --no-tags --depth=1 origin "$commit"
  fi
  test "$(git rev-parse --verify "$commit^{commit}")" = "$commit"
done
controller_policy=(apps/app/aosp/pixel10a.json apps/app/aosp/pixel10a-release.json apps/app/aosp/pixel10a-ota-channel.json
  apps/app/aosp/pixel10a-enrollment.json apps/app/aosp/signing)
pinned_policy=(apps/app/aosp/signing)
selection=${PIXEL_LEGACY_OTA:-none}
case "$selection" in
  none) ;;
  field|original-v1508-v1532)
    [[ "$PIXEL_PURPOSE" == release && "${PIXEL_NATIVE_UI:-false}" == false ]]
    controller_policy+=(apps/app/aosp/pixel10a-bridge-sources.json)
    pinned_policy+=(apps/app/aosp/pixel10a-bridge-sources.json) ;;
  *) exit 1 ;;
esac
if [[ "$PIXEL_PURPOSE" == qualification ]]; then
  controller_policy+=(apps/app/aosp/pixel10a-qualification.json)
  pinned_policy+=(apps/app/aosp/pixel10a-qualification.json)
  test "$PIXEL_SOURCE" = "$GITHUB_SHA"
  git cat-file -e "$PIXEL_SOURCE:apps/app/aosp/pixel10a-qualification.json"
else
  test "$PIXEL_PURPOSE" = release
fi
git diff --exit-code --name-only "$PIXEL_SOURCE" "$GITHUB_SHA" -- eliza.lock.json "${controller_policy[@]}"
git diff --exit-code --name-only "$PIXEL_SOURCE" "$TOOL_COMMIT" -- "${pinned_policy[@]}" ':(exclude)apps/app/aosp/signing/release-signer.json'
trust_match() {
  local file=$1 filter=$2 source_val tool_val
  source_val=$(git show "$PIXEL_SOURCE:$file" | jq -eSc "$filter")
  tool_val=$(git show "$TOOL_COMMIT:$file" | jq -eSc "$filter")
  test "$source_val" = "$tool_val"
}
trust_match apps/app/aosp/pixel10a.json '{
  target: (.target | strings),
  sourceProfile: (.sourceProfile | strings),
  vendorDirectory: (.vendorDirectory | strings),
  productName: (.productName | strings),
  releaseConfig: (.releaseConfig | strings),
  launcher: {
    moduleName: (.launcher.moduleName | strings),
    packageName: (.launcher.packageName | strings)
  },
  listener: {
    moduleName: (.listener.moduleName | strings),
    packageName: (.listener.packageName | strings)
  },
  systemUpdater: (.systemUpdater | booleans)
}'
trust_match apps/app/aosp/pixel10a-release.json '{
  product: (.product | strings),
  target: (.target | strings),
  device: {
    codename: (.device.codename | strings),
    androidRelease: (.device.androidRelease | strings)
  },
  lunch: {
    development: (.lunch.development | strings),
    production: (.lunch.production | strings)
  },
  sourceLock: {
    catalogSha256: (.sourceLock.catalogSha256 | strings | select(test("^[0-9a-f]{64}$"))),
    file: (.sourceLock.file | strings),
    sha256: (.sourceLock.sha256 | strings | select(test("^[0-9a-f]{64}$")))
  },
  signer: {
    apkDescriptor: (.signer.apkDescriptor | strings),
    applicationCertificateSha256: (.signer.applicationCertificateSha256 | strings | select(test("^[0-9a-f]{64}$"))),
    platformCertificateSha256: (.signer.platformCertificateSha256 | strings | select(test("^[0-9a-f]{64}$"))),
    releaseCertificates: (.signer.releaseCertificates | objects | select(length > 0)),
    apexPayloadAvbPublicKeySha256: (.signer.apexPayloadAvbPublicKeySha256 | strings | select(test("^[0-9a-f]{64}$")))
  },
  avb: {
    algorithm: (.avb.algorithm | strings),
    vbmetaKey: (.avb.vbmetaKey | strings),
    chainedPartitions: (.avb.chainedPartitions | arrays | select(length > 0)),
    publicKeyMetadata: (.avb.publicKeyMetadata | strings),
    publicKeySha256: (.avb.publicKeySha256 | strings | select(test("^[0-9a-f]{64}$")))
  },
  ota: {
    channel: (.ota.channel | strings)
  }
}'
trust_match apps/app/aosp/pixel10a-ota-channel.json '{
  channel: (.channel | strings),
  product: (.product | strings),
  device: (.device | strings),
  otaCertificateSha256: (.otaCertificateSha256 | strings | select(test("^[0-9a-f]{64}$"))),
  avbPublicKeySha256: (.avbPublicKeySha256 | strings | select(test("^[0-9a-f]{64}$"))),
  downgradeAllowed: (.downgradeAllowed | booleans),
  stockFactoryImage: {
    filename: (.recovery.stockFactoryImage.filename | strings),
    sha256: (.recovery.stockFactoryImage.sha256 | strings | select(test("^[0-9a-f]{64}$")))
  }
}'
has_source_enrollment=false
has_tool_enrollment=false
if git cat-file -e "$PIXEL_SOURCE:apps/app/aosp/pixel10a-enrollment.json" 2>/dev/null; then has_source_enrollment=true; fi
if git cat-file -e "$TOOL_COMMIT:apps/app/aosp/pixel10a-enrollment.json" 2>/dev/null; then has_tool_enrollment=true; fi
test "$has_source_enrollment" = "$has_tool_enrollment"
if [[ "$has_source_enrollment" == true ]]; then
  trust_match apps/app/aosp/pixel10a-enrollment.json '
    select(has("manifestUrl") | not) |
    {
      schema: (.schema | select(. == 1)),
      sourceLockSha256: (.sourceLockSha256 | strings | select(test("^[0-9a-f]{64}$"))),
      productMakefileSha256: (.productMakefileSha256 | strings | select(test("^[0-9a-f]{64}$")))
    }'
fi
if [[ "$selection" != none ]]; then
  bridge_policy=apps/app/aosp/pixel10a-bridge-sources.json
  jq -e '.schema == "alpha-pixel-bridge-sources/v1" and ([.sources[].version] | sort == [1508,1532])' "$bridge_policy" >/dev/null
  verify_bundle() {
    local published=$1 tag=$2 version bundle expected
    version=$(jq -er '.version' <<< "$published")
    bundle="$RUNNER_TEMP/bridge-publication-$tag.json"
    gh release download "$tag" --repo "$GITHUB_REPOSITORY" --pattern alpha-release-bundle.json --output "$bundle"
    expected=$(jq -er '.publishedBundleSha256 | select(test("^[0-9a-f]{64}$"))' <<< "$published")
    test "$(sha256sum "$bundle" | cut -d' ' -f1)" = "$expected"
    jq -e --argjson pinned "$published" '
      .version == $pinned.version and .pixel.source == $pinned.commit and .pixel.fingerprint == $pinned.fingerprint and
      .signedRecord.sha256 == $pinned.record.sha256 and .signedRecord.bytes == $pinned.record.bytes and
      .ota.sha256 == $pinned.ota.sha256 and .ota.bytes == $pinned.ota.bytes
    ' "$bundle" >/dev/null
  }
  while IFS= read -r published; do
    verify_bundle "$published" "alpha-v$(jq -er '.version' <<< "$published")"
  done < <(jq -ec '.sources[]' "$bridge_policy")
  compare_ancestor() {
    [[ "$1" =~ ^[0-9a-f]{40}$ && "$2" =~ ^[0-9a-f]{40}$ ]]
    gh api "repos/$GITHUB_REPOSITORY/compare/$1...$2" --jq '.status' | grep -Exq 'ahead|identical'
  }
  old_commit=$(jq -er '.retainedPair.source as $hash | .sources[] | select(.version == 1508 and .targetFiles.sha256 == $hash) | .commit' "$bridge_policy")
  new_commit=$(jq -er '.retainedPair.target as $hash | .sources[] | select(.version == 1532 and .targetFiles.sha256 == $hash) | .commit' "$bridge_policy")
  test "$old_commit" != "$new_commit"
  compare_ancestor "$old_commit" "$new_commit"
  compare_ancestor "$new_commit" "$PIXEL_SOURCE"
  if [[ "$selection" == field ]]; then
    field=$(jq -ce '.fieldTargets | select(length == 1) | first' "$bridge_policy")
    run=$(jq -er '.fingerprint | capture("/alpha\\.(?<run>[1-9][0-9]*)\\.[1-9][0-9]*:user/release-keys$").run' <<< "$field")
    attempt=$(jq -er '.signAttempt | select(test("^[1-9][0-9]*$"))' <<< "$field")
    controller=$(jq -er '.controllerCommit | select(test("^[a-f0-9]{40}$"))' <<< "$field")
    tag=$(jq -er '.publicationTag' <<< "$field")
    number=$(jq -er '.fingerprint | split("/")[4] | split(":")[0]' <<< "$field")
    [[ "$tag" == "alpha-os-$number" || "$tag" == "alpha-v$(jq -er '.version' <<< "$field")" ]]
    verify_bundle "$field" "$tag"
    base="repos/$GITHUB_REPOSITORY/actions/runs/$run/attempts/$attempt"
    compare_ancestor "$controller" "$PIXEL_SOURCE"
    gh api "$base" | jq -e --arg sha "$controller" --arg run "$run" --arg attempt "$attempt" '
      .id == ($run|tonumber) and .run_attempt == ($attempt|tonumber) and .repository.id == 1396333361 and
      .head_repository.id == 1396333361 and .head_branch == "main" and .event == "workflow_dispatch" and
      .path == ".github/workflows/release-pixel.yml" and .head_sha == $sha' >/dev/null
    gh api --paginate --slurp "$base/jobs?per_page=100" | jq -e --arg sha "$controller" --arg run "$run" --arg attempt "$attempt" '
      [.[] | .jobs[] | select(.name == "compute / sign / sign" and .status == "completed" and .conclusion == "success" and
        .head_sha == $sha and .run_id == ($run|tonumber) and .run_attempt == ($attempt|tonumber))] | length == 1' >/dev/null
  fi
fi
cert() { git show "$1:apps/app/aosp/signing/release-signer.json" | jq -er '.signerSha256 | select(test("^[0-9a-f]{64}$"))'; }
test "$(cert "$PIXEL_SOURCE")" = "$(cert "$TOOL_COMMIT")"
sdk=$(git show "$PIXEL_SOURCE:eliza.lock.json" | jq -er '.commit | select(test("^[0-9a-f]{40}$"))')
jq -n --arg toolCommit "$TOOL_COMMIT" --arg productSdk "$sdk" --arg builderImageId "$BUILDER_IMAGE_ID" \
  --arg signerImageId "$PIXEL_RELEASE_IMAGE_ID" --arg selection "$selection" \
  '{$toolCommit,$productSdk,$signerImageId} + (if $builderImageId == "" then {} else {$builderImageId} end) + (if $selection == "none" then {} else {privateBridgeSelection:$selection} end)' > "$RUNNER_TEMP/pixel-signer.json"
printf 'PIXEL_RELEASE_IMAGE=%s\nPIXEL_RELEASE_IMAGE_ID=%s\n' "$PIXEL_RELEASE_IMAGE" "$PIXEL_RELEASE_IMAGE_ID" >> "$GITHUB_ENV"

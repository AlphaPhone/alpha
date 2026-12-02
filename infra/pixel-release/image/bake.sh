#!/bin/bash
set -euo pipefail
project=alpha-aosp-lab-20261024
zone=us-east1-b
family=alpha-pixel-release
where=(--project="$project" --zone="$zone")
here=$(cd "$(dirname "$0")" && pwd)
[[ "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ && "$GITHUB_RUN_ID" =~ ^[1-9][0-9]*$ && "$GITHUB_RUN_ATTEMPT" =~ ^[1-9][0-9]*$ ]]

have() {
  git cat-file -e "$1^{commit}" 2>/dev/null ||
    git -c credential.helper= -c 'credential.helper=!gh auth git-credential' fetch --no-tags --depth=1 origin "$1"
  test "$(git rev-parse --verify "$1^{commit}")" = "$1"
}
same() {
  local field=$1 first value
  shift
  first=$("$field" "$1")
  for commit in "$@"; do
    value=$("$field" "$commit")
    [[ "$value" == "$first" ]] || { echo "Pixel product $commit differs from controller $1 in $field ($value, $first)" >&2; exit 1; }
  done
  printf '%s\n' "$first"
}
eliza() { git show "$1:eliza.lock.json" | jq -er '.commit | select(test("^[0-9a-f]{40}$"))'; }
node_version() { git show "$1:.nvmrc"; }
package_manager() { git show "$1:package.json" | jq -er .packageManager; }
source_lock() { git show "$1:apps/app/aosp/pixel10a-release.json" | jq -er '.sourceLock.sha256 | select(test("^[0-9a-f]{64}$"))'; }
emit() { printf '%s=%s\n' "$1" "$2" >> "$GITHUB_OUTPUT"; }
plan() { jq -er "$1" <<< "$PIXEL_HOST_PLAN"; }
owned() {
  gcloud compute "$1" describe "$2" "${where[@]}" --format=json 2>/dev/null |
    jq -e --arg token "$3" '.labels["alpha-pixel-bake"] == $token' >/dev/null
}
existing() {
  gcloud compute images describe "$1" --project="$project" --format=json 2>/dev/null |
    jq -e --arg key "$2" 'select(.status == "READY" and (.description | endswith(", key " + $key)))'
}
publish() {
  emit image "$(jq -er .selfLink <<< "$1")"
  emit image_id "$(jq -er .id <<< "$1")"
}

inherit() {
  local previous alpha ubuntu
  previous=$(gcloud compute images describe-from-family "$family" --project="$project" --format=json)
  [[ $(jq -er .description <<< "$previous") =~ ^Pixel\ release\ host:\ Alpha\ ([0-9a-f]{40}),\ source\ snapshot\ ([1-9][0-9]*),\ OTA\ tools\ ([0-9a-f]{64}) ]]
  alpha=${BASH_REMATCH[1]} SNAPSHOT_ID=${BASH_REMATCH[2]} OTATOOLS_SHA256=${BASH_REMATCH[3]}
  have "$alpha"
  [[ "$(source_lock "$alpha")" == "$1" ]] || {
    echo "The Pixel source lock moved since $(jq -er .name <<< "$previous"): prepare a new input snapshot and OTA tools, then dispatch pixel-host with them" >&2
    exit 1
  }
  if [[ $(jq -er .description <<< "$previous") =~ ,\ Ubuntu\ (ubuntu-2404-[a-z0-9-]+)\ ([1-9][0-9]*), ]]; then
    UBUNTU_IMAGE=${BASH_REMATCH[1]} UBUNTU_IMAGE_ID=${BASH_REMATCH[2]}
  else
    ubuntu=$(gcloud compute images describe-from-family ubuntu-2404-lts-amd64 --project=ubuntu-os-cloud --format=json)
    UBUNTU_IMAGE=$(jq -er .name <<< "$ubuntu") UBUNTU_IMAGE_ID=$(jq -er .id <<< "$ubuntu")
  fi
  SNAPSHOT=$(gcloud compute snapshots list --project="$project" --filter="id=$SNAPSHOT_ID" --format='value(name)')
}

resolve() {
  local commits lock sdk node pm recipe guest locks key image found
  test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
  commits=("$GITHUB_SHA")
  if [[ -n "${PIXEL_SOURCE:-}" && "$PIXEL_SOURCE" != "$GITHUB_SHA" ]]; then
    [[ "$PIXEL_SOURCE" =~ ^[0-9a-f]{40}$ ]]
    have "$PIXEL_SOURCE"
    commits+=("$PIXEL_SOURCE")
  fi
  lock=$(same source_lock "${commits[@]}")
  sdk=$(same eliza "${commits[@]}")
  node=$(same node_version "${commits[@]}")
  pm=$(same package_manager "${commits[@]}")
  recipe=$(git rev-parse "$GITHUB_SHA:infra/pixel-release/image")
  guest=$(git rev-parse "$GITHUB_SHA:.github/actions/pixel-vm/guest.sh")
  locks=$(for commit in "${commits[@]}"; do git rev-parse "$commit:pnpm-lock.yaml"; done | LC_ALL=C sort -u)
  if [[ -z "${SNAPSHOT_ID:-}${SNAPSHOT:-}${OTATOOLS_SHA256:-}${UBUNTU_IMAGE:-}${UBUNTU_IMAGE_ID:-}" ]]; then inherit "$lock"; fi
  [[ "$UBUNTU_IMAGE" =~ ^ubuntu-2404-[a-z0-9-]+$ && "$UBUNTU_IMAGE_ID" =~ ^[1-9][0-9]*$ ]]
  [[ "$SNAPSHOT" =~ ^[a-z][a-z0-9-]+$ && "$SNAPSHOT_ID" =~ ^[1-9][0-9]*$ && "$OTATOOLS_SHA256" =~ ^[0-9a-f]{64}$ ]]
  key=$(printf '%s\n' alpha-pixel-host/v1 "ubuntu $UBUNTU_IMAGE_ID" "snapshot $SNAPSHOT_ID" "otatools $OTATOOLS_SHA256" \
    "sourcelock $lock" "eliza $sdk" "node $node" "pnpm $pm" "recipe $recipe" "guest $guest" $locks | sha256sum | cut -d' ' -f1)
  image="alpha-pixel-${key:0:40}"
  emit plan "$(jq -cn --arg key "$key" --arg image "$image" --arg ubuntu "$UBUNTU_IMAGE" --arg ubuntuId "$UBUNTU_IMAGE_ID" \
    --arg snapshot "$SNAPSHOT" --arg snapshotId "$SNAPSHOT_ID" --arg tools "$OTATOOLS_SHA256" --arg commits "${commits[*]}" \
    '{$key, $image, $ubuntu, $ubuntuId, $snapshot, $snapshotId, $tools, $commits,
      description: "Pixel release host: Alpha \(env.GITHUB_SHA), source snapshot \($snapshotId), OTA tools \($tools), Ubuntu \($ubuntu) \($ubuntuId), key \($key)"}')"
  if found=$(existing "$image" "$key"); then publish "$found"; fi
}

start() {
  local name input
  name="alpha-pixel-bake-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
  input="$name-input"
  test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
  gcloud compute images describe "$(plan .ubuntu)" --project=ubuntu-os-cloud --format=json |
    jq -e --arg id "$(plan .ubuntuId)" '.id == $id and .family == "ubuntu-2404-lts-amd64" and .architecture == "X86_64" and .status == "READY"' >/dev/null
  test "$(gcloud compute snapshots describe "$(plan .snapshot)" --project="$project" --format='value(id)')" = "$(plan .snapshotId)"
  emit machine "$name"
  gcloud compute disks create "$input" "${where[@]}" --source-snapshot="$(plan .snapshot)" --type=pd-balanced \
    --labels="alpha-pixel-bake=$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
  test "$(gcloud compute disks describe "$input" "${where[@]}" --format='value(sourceSnapshotId)')" = "$(plan .snapshotId)"
  gcloud compute instances create "$name" "${where[@]}" --machine-type=n2-highmem-32 \
    --image-project=ubuntu-os-cloud --image="$(plan .ubuntu)" --boot-disk-size=1500GB --boot-disk-type=pd-balanced \
    --disk="name=$input,device-name=pixel-input,mode=ro,auto-delete=no" \
    --subnet=alpha-pixel-bake --no-address --no-service-account --no-scopes --shielded-secure-boot \
    --no-restart-on-failure --max-run-duration=12h --instance-termination-action=DELETE \
    --labels="alpha-pixel-bake=$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT" \
    --metadata="block-project-ssh-keys=TRUE,enable-oslogin=TRUE,enable-guest-attributes=TRUE,alpha-commits=$(plan .commits),alpha-tools-sha=$(plan .tools)" \
    --metadata-from-file="startup-script=$here/provision.sh"
  test "$(gcloud compute disks describe "$name" "${where[@]}" --format='value(sourceImageId)')" = "$(plan .ubuntuId)"
}

prune() {
  gcloud compute images list --project="$project" --filter="family=$family" --sort-by=~creationTimestamp --format=json |
    jq -r --arg keep "$(date -u -d '-2 days' +%FT%T)" '.[3:][] | select(.creationTimestamp < $keep and (.name | startswith("alpha-pixel-"))) | .name' |
    while read -r old; do gcloud compute images delete "$old" --project="$project" --quiet; done
}

finish() {
  local name=$1 state="" deadline=$((SECONDS + $2)) found
  [[ "$name" =~ ^alpha-pixel-bake-[1-9][0-9]*-[1-9][0-9]*$ ]]
  while (( SECONDS < deadline )); do
    state=$(gcloud compute instances get-guest-attributes "$name" "${where[@]}" --query-path=alpha-release/bake --format='value(value)' 2>/dev/null || true)
    case "$state" in ready) break ;; failed) echo "Image preparation failed on $name" >&2; exit 1 ;; esac
    sleep 45
  done
  if [[ "$state" != ready ]]; then emit ready false; exit 0; fi
  gcloud compute instances stop "$name" "${where[@]}" --quiet
  if ! gcloud compute images describe "$(plan .image)" --project="$project" --format='value(id)' >/dev/null 2>&1; then
    gcloud compute images create "$(plan .image)" --project="$project" --source-disk="$name" --source-disk-zone="$zone" \
      --family="$family" --description="$(plan .description)"
  fi
  found=""
  for _ in {1..80}; do
    if found=$(existing "$(plan .image)" "$(plan .key)"); then break; fi
    sleep 30
  done
  [[ -n "$found" ]] || { echo "Image $(plan .image) never became READY with key $(plan .key)" >&2; exit 1; }
  publish "$found"
  emit ready true
  prune
}

clean() {
  local result=0
  [[ "$1" =~ ^alpha-pixel-bake-[1-9][0-9]*-[1-9][0-9]*$ ]]
  if owned instances "$1" "${1#alpha-pixel-bake-}"; then gcloud compute instances delete "$1" "${where[@]}" --quiet || result=1; fi
  if owned disks "$1-input" "${1#alpha-pixel-bake-}"; then gcloud compute disks delete "$1-input" "${where[@]}" --quiet || result=1; fi
  return "$result"
}

case "${1:-}" in
  resolve) resolve ;;
  start) start ;;
  wait) finish "$2" "$3" ;;
  clean) clean "$2" ;;
  *) echo 'Usage: bake.sh resolve | start | wait MACHINE SECONDS | clean MACHINE' >&2; exit 2 ;;
esac

#!/bin/bash
set -euo pipefail
if [[ $# != 8 ]]; then
  echo 'Usage: bake.sh ALPHA_MAIN_SHA UBUNTU_IMAGE_NAME UBUNTU_IMAGE_ID SOURCE_SNAPSHOT SOURCE_SNAPSHOT_ID OTATOOLS_SHA256 BAKE_SUBNET NEW_IMAGE_NAME' >&2
  exit 2
fi
commit=$1 ubuntu=$2 ubuntu_id=$3 snapshot=$4 snapshot_id=$5 tools=$6 subnet=$7 image=$8
[[ "$commit" =~ ^[0-9a-f]{40}$ && "$tools" =~ ^[0-9a-f]{64}$ ]]
[[ "$ubuntu_id" =~ ^[1-9][0-9]*$ && "$snapshot_id" =~ ^[1-9][0-9]*$ && "$image" =~ ^alpha-pixel-[a-z0-9-]{1,40}[a-z0-9]$ ]]
[[ "$ubuntu" =~ ^ubuntu-2404-[a-z0-9-]+$ && "$snapshot" =~ ^[a-z][a-z0-9-]+$ && "$subnet" =~ ^[a-z][a-z0-9-]+$ ]]
project=alpha-aosp-lab-20261024
zone=us-east1-b
where=(--project="$project" --zone="$zone")
bake_token=$(openssl rand -hex 8)
name="alpha-pixel-bake-$(date +%s)-$bake_token"
input="$name-input"
guest="$(cd "$(dirname "$0")" && pwd)/provision.sh"
test "$(git rev-parse HEAD)" = "$commit"
git diff --quiet "$commit" -- infra/pixel-release/image
test "$(gcloud projects describe "$project" --format='value(projectNumber)')" = 484320254111
gcloud compute images describe "$ubuntu" --project=ubuntu-os-cloud --format=json |
  jq -e --arg id "$ubuntu_id" '.id == $id and .family == "ubuntu-2404-lts-amd64" and .architecture == "X86_64" and .status == "READY"' >/dev/null
test "$(gcloud compute snapshots describe "$snapshot" --project="$project" --format='value(id)')" = "$snapshot_id"
owned() {
  gcloud compute "$1" describe "$2" "${where[@]}" --format=json 2>/dev/null |
    jq -e --arg token "$bake_token" '.labels["alpha-pixel-bake"] == $token' >/dev/null
}
cleanup() {
  local result=$?
  trap - EXIT
  if owned instances "$name"; then gcloud compute instances delete "$name" "${where[@]}" --quiet || result=1; fi
  if owned disks "$input"; then gcloud compute disks delete "$input" "${where[@]}" --quiet || result=1; fi
  exit "$result"
}
trap cleanup EXIT
printf 'Bake instance %s, input disk %s, source snapshot ID %s\n' "$name" "$input" "$snapshot_id"
gcloud compute disks create "$input" "${where[@]}" --source-snapshot="$snapshot" --type=pd-balanced \
  --labels="alpha-pixel-bake=$bake_token"
test "$(gcloud compute disks describe "$input" "${where[@]}" --format='value(sourceSnapshotId)')" = "$snapshot_id"
gcloud compute instances create "$name" "${where[@]}" --machine-type=n2-highmem-32 \
  --image-project=ubuntu-os-cloud --image="$ubuntu" --boot-disk-size=1500GB --boot-disk-type=pd-balanced \
  --disk="name=$input,device-name=pixel-input,mode=ro,auto-delete=no" \
  --subnet="$subnet" --no-service-account --no-scopes --shielded-secure-boot \
  --no-restart-on-failure --max-run-duration=12h --instance-termination-action=DELETE \
  --labels="alpha-pixel-bake=$bake_token" \
  --metadata="block-project-ssh-keys=TRUE,enable-oslogin=TRUE,enable-guest-attributes=TRUE,alpha-commit=$commit,alpha-tools-sha=$tools" \
  --metadata-from-file="startup-script=$guest"
test "$(gcloud compute disks describe "$name" "${where[@]}" --format='value(sourceImageId)')" = "$ubuntu_id"
deadline=$((SECONDS + 42000))
while (( SECONDS < deadline )); do
  state=$(gcloud compute instances get-guest-attributes "$name" "${where[@]}" --query-path=alpha-release/bake --format='value(value)' 2>/dev/null || true)
  case "$state" in ready) break ;; failed) echo "Image preparation failed on $name" >&2; exit 1 ;; esac
  sleep 45
done
test "$state" = ready
gcloud compute instances stop "$name" "${where[@]}" --quiet
gcloud compute images create "$image" --project="$project" --source-disk="$name" --source-disk-zone="$zone" --family=alpha-pixel-release \
  --description="Pixel release host: Alpha $commit, source snapshot $snapshot_id, OTA tools $tools"
gcloud compute images describe "$image" --project="$project" --format='json(selfLink,id)'

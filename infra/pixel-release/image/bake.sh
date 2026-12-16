#!/bin/bash
set -euo pipefail
project=alpha-aosp-lab-20261024
zone=us-east1-b
family=alpha-pixel-builder
machine_prefix=alpha-pixel-bake
where=(--project="$project" --zone="$zone")
here=$(cd "$(dirname "$0")" && pwd)
if [[ "${1:-}" == bake-signer ]]; then
  [[ -z "${GITHUB_ACTIONS:-}" && "${2:-}" =~ ^[0-9a-f]{40}$ ]]
  machine_prefix=alpha-owner-signer-bake
  unset PIXEL_SOURCE SNAPSHOT SNAPSHOT_ID OTATOOLS_SHA256 UBUNTU_IMAGE UBUNTU_IMAGE_ID
  export GITHUB_SHA=$2 GITHUB_RUN_ID="$(date -u +%s)$RANDOM" GITHUB_RUN_ATTEMPT=1
  git diff --quiet "$GITHUB_SHA" -- infra/pixel-release/image .github/actions/pixel-vm
fi
[[ "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ && "$GITHUB_RUN_ID" =~ ^[1-9][0-9]*$ && "$GITHUB_RUN_ATTEMPT" =~ ^[1-9][0-9]*$ ]]

have() {
  git cat-file -e "$1^{commit}" 2>/dev/null ||
    git -c credential.helper= -c 'credential.helper=!gh auth git-credential' fetch --no-tags --depth=1 origin "$1"
  test "$(git rev-parse --verify "$1^{commit}")" = "$1"
}
same() {
  local field=$1 first value
  shift
  first=$("$field" "$1") || return 1
  for commit in "$@"; do
    value=$("$field" "$commit") || return 1
    [[ "$value" == "$first" ]] || { echo "Pixel product $commit differs from controller $1 in $field ($value, $first)" >&2; exit 1; }
  done
  printf '%s\n' "$first"
}
eliza() { git show "$1:eliza.lock.json" | jq -er '.commit | select(test("^[0-9a-f]{40}$"))'; }
node_version() { git show "$1:.nvmrc"; }
package_manager() { git show "$1:package.json" | jq -er .packageManager; }
source_lock() { git show "$1:apps/app/aosp/pixel10a-release.json" | jq -er '.sourceLock.sha256 | select(test("^[0-9a-f]{64}$"))'; }
source_patches() {
  local commit=$1 root=apps/app/aosp/branding selected file
  selected=$(git show "$commit:$root/pixel-image-patches.json" | jq -er '.[]') || return 1
  {
    git rev-parse "$commit:apps/app/scripts/pixel-source.ts" "$commit:$root/pixel-image-patches.json" || return 1
    while IFS= read -r file; do
      git rev-parse "$commit:$root/$file" "$commit:$root/${file%/*}/manifest.json" || return 1
    done <<< "$selected"
  } | sha256sum | cut -d' ' -f1
}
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

builder_inputs() {
  local lock=$1 previous desc alpha ubuntu
  previous=$(gcloud compute images list --project="$project" --filter="family=$family AND status=READY" --sort-by=~creationTimestamp --limit=1 --format=json)
  if [[ "$(jq -er length <<< "$previous")" == 0 ]]; then return; fi
  desc=$(jq -er '.[0] | select(.name|test("^alpha-pixel-builder-[0-9a-f]{40}$")) | .description' <<< "$previous")
  [[ "$desc" =~ ^Pixel\ release\ host:\ Alpha\ ([0-9a-f]{40}),\ source\ snapshot\ ([1-9][0-9]*),\ OTA\ tools\ ([0-9a-f]{64}), ]]
  alpha=${BASH_REMATCH[1]} SNAPSHOT_ID=${BASH_REMATCH[2]} OTATOOLS_SHA256=${BASH_REMATCH[3]}
  have "$alpha"
  if [[ "$(source_lock "$alpha")" != "$lock" ]]; then SNAPSHOT_ID= OTATOOLS_SHA256=; return; fi
  if [[ "$desc" =~ ,\ Ubuntu\ (ubuntu-2404-[a-z0-9-]+)\ ([1-9][0-9]*), ]]; then
    UBUNTU_IMAGE=${BASH_REMATCH[1]} UBUNTU_IMAGE_ID=${BASH_REMATCH[2]}
  else
    ubuntu=$(gcloud compute images describe-from-family ubuntu-2404-lts-amd64 --project=ubuntu-os-cloud --format=json)
    UBUNTU_IMAGE=$(jq -er .name <<< "$ubuntu") UBUNTU_IMAGE_ID=$(jq -er .id <<< "$ubuntu")
  fi
  SNAPSHOT=$(gcloud compute snapshots list --project="$project" --filter="id=$SNAPSHOT_ID" --format='value(name)')
}

seed_builder() {
  local base_label=$1 snapshot_id=$2 tools_sha=$3 ubuntu=$4 ubuntu_id=$5
  local candidates candidate_name candidate_id candidate_desc
  candidates=$(gcloud compute images list --project="$project" \
    --filter="family=$family AND status=READY AND labels.alpha-base-key=$base_label" \
    --sort-by=~creationTimestamp --limit=1 --format=json)
  if [[ "$(jq -er length <<< "$candidates")" == 0 ]]; then return 0; fi
  candidate_name=$(jq -er '.[0].name' <<< "$candidates")
  candidate_id=$(jq -er '.[0].id' <<< "$candidates")
  candidate_desc=$(jq -er '.[0].description // ""' <<< "$candidates")
  if [[ "$candidate_name" =~ ^alpha-pixel-builder-[0-9a-f]{40}$ && "$candidate_id" =~ ^[1-9][0-9]*$ \
     && "$candidate_desc" == *"source snapshot ${snapshot_id}, OTA tools ${tools_sha}, Ubuntu ${ubuntu} ${ubuntu_id}, key "* ]]; then
    printf '%s\t%s\n' "$candidate_name" "$candidate_id"
  fi
}

resolve() {
  local commits lock patches sdk node pm recipe guest locks key base_key base_label image found seed_row seed_image="" seed_image_id=""
  test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
  commits=("$GITHUB_SHA")
  if [[ -n "${PIXEL_SOURCE:-}" && "$PIXEL_SOURCE" != "$GITHUB_SHA" ]]; then
    [[ "$PIXEL_SOURCE" =~ ^[0-9a-f]{40}$ ]]
    have "$PIXEL_SOURCE"
    commits+=("$PIXEL_SOURCE")
  fi
  lock=$(same source_lock "${commits[@]}")
  patches=$(same source_patches "${commits[@]}")
  sdk=$(same eliza "${commits[@]}")
  node=$(same node_version "${commits[@]}")
  pm=$(same package_manager "${commits[@]}")
  recipe=$(git rev-parse "$GITHUB_SHA:infra/pixel-release/image")
  guest=$(git rev-parse "$GITHUB_SHA:.github/actions/pixel-vm/guest.sh")
  locks=$(for commit in "${commits[@]}"; do git rev-parse "$commit:pnpm-lock.yaml"; done | LC_ALL=C sort -u)
  if [[ -z "${SNAPSHOT_ID:-}${SNAPSHOT:-}${OTATOOLS_SHA256:-}${UBUNTU_IMAGE:-}${UBUNTU_IMAGE_ID:-}" ]]; then
    if [[ "${1:-}" != signer ]]; then builder_inputs "$lock"; fi
  fi
  if [[ -z "${SNAPSHOT_ID:-}${SNAPSHOT:-}${OTATOOLS_SHA256:-}${UBUNTU_IMAGE:-}${UBUNTU_IMAGE_ID:-}" ]]; then
    local inputs
    inputs=$(git show "$GITHUB_SHA:infra/pixel-release/image/inputs.json")
    [[ "$(jq -er .sourceLockSha256 <<< "$inputs")" == "$lock" ]] || {
      echo "Review the new Pixel physical source snapshot in infra/pixel-release/image/inputs.json" >&2
      exit 1
    }
    UBUNTU_IMAGE=$(jq -er .ubuntu <<< "$inputs")
    UBUNTU_IMAGE_ID=$(jq -er .ubuntuId <<< "$inputs")
    SNAPSHOT=$(jq -er .snapshot <<< "$inputs")
    SNAPSHOT_ID=$(jq -er .snapshotId <<< "$inputs")
    OTATOOLS_SHA256=$(jq -er .tools <<< "$inputs")
  fi
  [[ "$UBUNTU_IMAGE" =~ ^ubuntu-2404-[a-z0-9-]+$ && "$UBUNTU_IMAGE_ID" =~ ^[1-9][0-9]*$ ]]
  [[ "$SNAPSHOT" =~ ^[a-z][a-z0-9-]+$ && "$SNAPSHOT_ID" =~ ^[1-9][0-9]*$ && "$OTATOOLS_SHA256" =~ ^[0-9a-f]{64}$ ]]
  base_key=$(printf '%s\n' alpha-pixel-host-base/v1 "ubuntu $UBUNTU_IMAGE_ID" "snapshot $SNAPSHOT_ID" "otatools $OTATOOLS_SHA256" \
    "sourcelock $lock" "patches $patches" "node $node" "pnpm $pm" "recipe $recipe" | sha256sum | cut -d' ' -f1)
  base_label=${base_key:0:63}
  key=$(printf '%s\n' alpha-pixel-host/v1 "ubuntu $UBUNTU_IMAGE_ID" "snapshot $SNAPSHOT_ID" "otatools $OTATOOLS_SHA256" \
    "sourcelock $lock" "patches $patches" "eliza $sdk" "node $node" "pnpm $pm" "recipe $recipe" "guest $guest" $locks | sha256sum | cut -d' ' -f1)
  image="alpha-pixel-builder-${key:0:40}"
  if [[ "${1:-}" == signer ]]; then
    [[ -z "${GITHUB_ACTIONS:-}" && ${#commits[@]} == 1 ]]
    image="alpha-pixel-signer-${GITHUB_SHA:0:40}"
  fi
  found=""
  if [[ "${1:-}" != signer ]]; then
    if ! found=$(existing "$image" "$key"); then
      found=""
      seed_row=$(seed_builder "$base_label" "$SNAPSHOT_ID" "$OTATOOLS_SHA256" "$UBUNTU_IMAGE" "$UBUNTU_IMAGE_ID")
      if [[ -n "$seed_row" ]]; then
        IFS=$'\t' read -r seed_image seed_image_id <<< "$seed_row"
      fi
    fi
  fi
  emit plan "$(jq -cn --arg key "$key" --arg baseKey "$base_key" --arg image "$image" --arg role "${1:-build}" --arg ubuntu "$UBUNTU_IMAGE" --arg ubuntuId "$UBUNTU_IMAGE_ID" \
    --arg snapshot "$SNAPSHOT" --arg snapshotId "$SNAPSHOT_ID" --arg tools "$OTATOOLS_SHA256" --arg commits "${commits[*]}" \
    --arg seedImage "$seed_image" --arg seedImageId "$seed_image_id" \
    '{$key, $baseKey, $image, $role, $ubuntu, $ubuntuId, $snapshot, $snapshotId, $tools, $commits, $seedImage, $seedImageId,
      description: "Pixel release host: Alpha \(env.GITHUB_SHA), source snapshot \($snapshotId), OTA tools \($tools), Ubuntu \($ubuntu) \($ubuntuId), key \($key)"}')"
  if [[ -n "$found" ]]; then publish "$found"; fi
}

start() {
  local name input role seed_image seed_image_id base_label
  name="$machine_prefix-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
  input="$name-input"
  test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
  role=$(plan .role)
  seed_image=$(plan '.seedImage // ""')
  seed_image_id=$(plan '.seedImageId // ""')
  if [[ "$role" == build && -n "$seed_image" ]]; then
    base_label=$(plan '.baseKey[0:63]')
    [[ "$seed_image" =~ ^alpha-pixel-builder-[0-9a-f]{40}$ && "$seed_image_id" =~ ^[1-9][0-9]*$ && "$base_label" =~ ^[0-9a-f]{63}$ ]]
    gcloud compute images describe "$seed_image" --project="$project" --format=json |
      jq -e --arg id "$seed_image_id" --arg family "$family" --arg base "$base_label" \
        '.id == $id and .family == $family and .architecture == "X86_64" and .status == "READY" and .labels["alpha-base-key"] == $base' >/dev/null
    emit machine "$name"
    gcloud compute instances create "$name" "${where[@]}" --machine-type=n2-standard-16 --min-cpu-platform="Intel Ice Lake" \
      --image-project="$project" --image="$seed_image" --boot-disk-size=1500GB --boot-disk-type=pd-ssd \
      --subnet=alpha-pixel-bake --no-address --no-service-account --no-scopes --shielded-secure-boot \
      --no-restart-on-failure --max-run-duration=12h --instance-termination-action=DELETE \
      --labels="alpha-pixel-bake=$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT" \
      --metadata="block-project-ssh-keys=TRUE,enable-oslogin=TRUE,enable-guest-attributes=TRUE,alpha-commits=$(plan .commits),alpha-tools-sha=$(plan .tools),alpha-image-role=$role,alpha-bake-mode=refresh" \
      --metadata-from-file="startup-script=$here/provision.sh"
    test "$(gcloud compute disks describe "$name" "${where[@]}" --format='value(sourceImageId)')" = "$seed_image_id"
    return 0
  fi
  gcloud compute images describe "$(plan .ubuntu)" --project=ubuntu-os-cloud --format=json |
    jq -e --arg id "$(plan .ubuntuId)" '.id == $id and .family == "ubuntu-2404-lts-amd64" and .architecture == "X86_64" and .status == "READY"' >/dev/null
  test "$(gcloud compute snapshots describe "$(plan .snapshot)" --project="$project" --format='value(id)')" = "$(plan .snapshotId)"
  emit machine "$name"
  gcloud compute disks create "$input" "${where[@]}" --source-snapshot="$(plan .snapshot)" --type=pd-ssd \
    --labels="alpha-pixel-bake=$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
  test "$(gcloud compute disks describe "$input" "${where[@]}" --format='value(sourceSnapshotId)')" = "$(plan .snapshotId)"
  gcloud compute instances create "$name" "${where[@]}" --machine-type=n2-standard-16 --min-cpu-platform="Intel Ice Lake" \
    --image-project=ubuntu-os-cloud --image="$(plan .ubuntu)" --boot-disk-size=1500GB --boot-disk-type=pd-ssd \
    --disk="name=$input,device-name=pixel-input,mode=ro,auto-delete=no" \
    --subnet=alpha-pixel-bake --no-address --no-service-account --no-scopes --shielded-secure-boot \
    --no-restart-on-failure --max-run-duration=12h --instance-termination-action=DELETE \
    --labels="alpha-pixel-bake=$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT" \
    --metadata="block-project-ssh-keys=TRUE,enable-oslogin=TRUE,enable-guest-attributes=TRUE,alpha-commits=$(plan .commits),alpha-tools-sha=$(plan .tools),alpha-image-role=$role,alpha-bake-mode=full" \
    --metadata-from-file="startup-script=$here/provision.sh"
  test "$(gcloud compute disks describe "$name" "${where[@]}" --format='value(sourceImageId)')" = "$(plan .ubuntuId)"
}

prune() {
  gcloud compute images list --project="$project" --filter="family=$family" --sort-by=~creationTimestamp --format=json |
    jq -r --arg keep "$(date -u -d '-2 days' +%FT%T)" '.[3:][] | select(.creationTimestamp < $keep and (.name | test("^alpha-pixel-builder-[0-9a-f]{40}$"))) | .name' |
    while read -r old; do gcloud compute images delete "$old" --project="$project" --quiet; done
}

finish() {
  local name=$1 state="" deadline=$((SECONDS + $2)) found
  [[ "$name" =~ ^"$machine_prefix"-[1-9][0-9]*-[1-9][0-9]*$ ]]
  while (( SECONDS < deadline )); do
    state=$(gcloud compute instances get-guest-attributes "$name" "${where[@]}" --query-path=alpha-release/bake --format='value(value)' 2>/dev/null || true)
    case "$state" in
      ready) break ;;
      failed)
        echo "Image preparation failed on $name" >&2
        local bake_error serial_tail
        bake_error=$(gcloud compute instances get-guest-attributes "$name" "${where[@]}" --query-path=alpha-release/bake-error --format='value(value)' 2>/dev/null || true)
        if [[ -n "$bake_error" ]]; then
          printf '=== Guest bake error (%s) ===\n%s\n' "$name" "$bake_error" >&2
        fi
        serial_tail=$(gcloud compute instances get-serial-port-output "$name" "${where[@]}" --port=1 2>/dev/null | tail -n 120 || true)
        if [[ -n "$serial_tail" ]]; then
          printf '=== Serial console tail (%s) ===\n%s\n' "$name" "$serial_tail" >&2
        fi
        exit 1
        ;;
    esac
    sleep 45
  done
  if [[ "$state" != ready ]]; then emit ready false; return 0; fi
  local -a extra_image_args=()
  local uefi_dir=""
  if [[ "$(plan .role)" == build ]]; then
    local certs_json seed_image seed_shielded dbxs_json db_files="" dbx_files="" cert_file casfs_cert_file="" subj ms_count=0 casfs_count=0 idx=0
    certs_json=$(gcloud compute instances get-guest-attributes "$name" "${where[@]}" --query-path=alpha-release/casfs-db-certs --format='value(value)')
    [[ -n "$certs_json" ]] || { echo "Missing CASFS Secure Boot DB certificates from bake VM $name" >&2; exit 1; }
    uefi_dir=$(mktemp -d)
    trap "rm -rf -- $(printf %q "$uefi_dir")" RETURN EXIT
    while IFS= read -r cert_b64; do
      cert_file="$uefi_dir/db-$idx.cer"
      printf '%s' "$cert_b64" | base64 --decode > "$cert_file"
      subj=$(openssl x509 -inform DER -in "$cert_file" -noout -subject)
      if [[ "$subj" == *Microsoft* ]]; then (( ms_count += 1 )); fi
      if [[ "$subj" == *"CN = Alpha Pixel Builder CASFS Module"* || "$subj" == *"CN=Alpha Pixel Builder CASFS Module"* ]]; then
        (( casfs_count += 1 ))
        casfs_cert_file="$cert_file"
      fi
      db_files+="${db_files:+,}$cert_file"
      (( idx += 1 ))
    done < <(jq -er '.[] | strings' <<< "$certs_json")
    (( ms_count >= 2 && casfs_count == 1 )) || {
      echo "Refusing image UEFI db without default Microsoft CAs (found $ms_count) and one CASFS cert (found $casfs_count)" >&2
      exit 1
    }
    seed_image=$(plan '.seedImage // ""')
    if [[ -n "$seed_image" ]]; then
      seed_shielded=$(gcloud compute images describe "$seed_image" --project="$project" --format='json(shieldedInstanceInitialState)')
      python3 - "$db_files" "$casfs_cert_file" "$seed_shielded" <<'PY'
import base64, hashlib, json, sys
from pathlib import Path

db_paths = [Path(p) for p in sys.argv[1].split(",") if p]
casfs_sha = hashlib.sha256(Path(sys.argv[2]).read_bytes()).hexdigest()
dbs = json.loads(sys.argv[3]).get("shieldedInstanceInitialState", {}).get("dbs", [])
seed_hashes = set()
for entry in dbs:
    content = entry.get("content", "")
    if not content:
        continue
    pad = "=" * (-len(content) % 4)
    seed_hashes.add(hashlib.sha256(base64.urlsafe_b64decode(content + pad)).hexdigest())
observed_hashes = {hashlib.sha256(p.read_bytes()).hexdigest() for p in db_paths}
if casfs_sha not in seed_hashes or not observed_hashes.issubset(seed_hashes):
    raise SystemExit("Refresh bake UEFI db certificates differ from seed image UEFI db")
PY
      dbxs_json=$seed_shielded
    else
      dbxs_json=$(gcloud compute images describe "$(plan .ubuntu)" --project=ubuntu-os-cloud --format='json(shieldedInstanceInitialState.dbxs)')
    fi
    extra_image_args+=(--signature-database-file="$db_files")
    idx=0
    while IFS=$'\t' read -r file_type content_b64url; do
      local ext=bin
      if [[ "$file_type" == X509 ]]; then ext=cer; fi
      local dbx_file="$uefi_dir/dbx-$idx.$ext"
      python3 -c 'import base64, sys; pad = "=" * (-len(sys.argv[1]) % 4); open(sys.argv[2], "wb").write(base64.urlsafe_b64decode(sys.argv[1] + pad))' \
        "$content_b64url" "$dbx_file"
      dbx_files+="${dbx_files:+,}$dbx_file"
      (( idx += 1 ))
    done < <(jq -r '.shieldedInstanceInitialState.dbxs[]? | "\(.fileType // "BIN")\t\(.content)"' <<< "$dbxs_json")
    if [[ -n "$dbx_files" ]]; then
      extra_image_args+=(--forbidden-database-file="$dbx_files")
    fi
    extra_image_args+=(--labels="alpha-base-key=$(plan '.baseKey[0:63]')")
  fi
  gcloud compute instances stop "$name" "${where[@]}" --quiet
  local family=$family
  if [[ "$(plan .role)" == signer ]]; then
    [[ -z "${GITHUB_ACTIONS:-}" && "$(plan .image)" == "alpha-pixel-signer-$GITHUB_SHA" ]]
    family=alpha-pixel-signer
  fi
  if [[ "$(plan .role)" == signer ]] || ! gcloud compute images describe "$(plan .image)" --project="$project" --format='value(id)' >/dev/null 2>&1; then
    gcloud compute images create "$(plan .image)" --project="$project" --source-disk="$name" --source-disk-zone="$zone" \
      --family="$family" --description="$(plan .description)" "${extra_image_args[@]}"
  fi
  found=""
  for _ in {1..80}; do
    if found=$(existing "$(plan .image)" "$(plan .key)"); then break; fi
    sleep 30
  done
  [[ -n "$found" ]] || { echo "Image $(plan .image) never became READY with key $(plan .key)" >&2; exit 1; }
  if [[ "$(plan .role)" == signer ]]; then
    disk_id=$(gcloud compute disks describe "$name" "${where[@]}" --format='value(id)')
    [[ "$disk_id" =~ ^[1-9][0-9]*$ && "$(jq -er .sourceDiskId <<< "$found")" == "$disk_id" ]]
  fi
  publish "$found"
  emit ready true
  if [[ "$(plan .role)" == build ]]; then prune; fi
}

clean() {
  local result=0
  [[ "$1" =~ ^"$machine_prefix"-[1-9][0-9]*-[1-9][0-9]*$ ]]
  if owned instances "$1" "${1#"$machine_prefix-"}"; then gcloud compute instances delete "$1" "${where[@]}" --quiet || result=1; fi
  if owned disks "$1-input" "${1#"$machine_prefix-"}"; then gcloud compute disks delete "$1-input" "${where[@]}" --quiet || result=1; fi
  return "$result"
}

bake_signer() (
  local record name
  record=$(mktemp)
  export GITHUB_OUTPUT=$record
  resolve signer
  export PIXEL_HOST_PLAN
  PIXEL_HOST_PLAN=$(sed -n 's/^plan=//p' "$record")
  name="$machine_prefix-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
  trap 'clean "$name"; rm -f "$record"' EXIT
  count=$(gcloud compute images list --project="$project" --filter="name=$(plan .image)" --format=json | jq -er length)
  [[ "$count" == 0 ]] || { echo "An image already exists at $(plan .image); verify the original owner bake receipt" >&2; exit 1; }
  printf 'Owner bake VM %s, signer %s, snapshot %s\n' "$name" "$(plan .image)" "$(plan .snapshotId)" >&2
  start
  finish "$name" 42000
  grep -qx 'ready=true' "$record" || { echo "Signer bake timed out on $name" >&2; exit 1; }
  gcloud compute images describe "$(plan .image)" --project="$project" --format='json(id,selfLink,sourceDiskId,creationTimestamp,status,description)'
)

case "${1:-}" in
  resolve) resolve ;;
  bake-signer) bake_signer ;;
  start) start ;;
  wait) finish "$2" "$3" ;;
  clean) clean "$2" ;;
  *) echo 'Usage: bake.sh resolve | bake-signer ENROLLED_COMMIT | start | wait MACHINE SECONDS | clean MACHINE' >&2; exit 2 ;;
esac

#!/bin/bash
set -euo pipefail
umask 077
project=alpha-aosp-lab-20261024
zone=us-east1-b
purpose=${PIXEL_PURPOSE:-release}
[[ "$purpose" = release || "$purpose" = qualification ]]
account="alpha-pixel-${PIXEL_ROLE}"
if [[ "$purpose" = qualification ]]; then account="alpha-pixel-qa-${PIXEL_ROLE}"; fi
[[ "$PIXEL_ROLE" = build || "$PIXEL_ROLE" = sign ]]
[[ "$PIXEL_ATTEMPT" =~ ^[1-9][0-9]*$ && "${GITHUB_RUN_ATTEMPT:-}" =~ ^[1-9][0-9]*$ && "$GITHUB_RUN_ID" =~ ^[1-9][0-9]*$ && "$GITHUB_SHA" =~ ^[a-f0-9]{40}$ ]]
(( GITHUB_RUN_ATTEMPT >= PIXEL_ATTEMPT ))
machine="alpha-pixel-release-${PIXEL_ROLE}-${GITHUB_RUN_ID}-${PIXEL_ATTEMPT}"
place=(--project="$project" --zone="$zone")
directory="$RUNNER_TEMP/pixel-$PIXEL_ROLE"
mkdir -p "$directory"
guest=.github/actions/pixel-vm
metadata=enable-oslogin=TRUE,enable-guest-attributes=TRUE,block-project-ssh-keys=TRUE
if [[ "$PIXEL_ROLE" == build ]]; then
  if [[ "$1" == create ]]; then
    owner="$GITHUB_RUN_ATTEMPT-$(openssl rand -hex 16)"
  elif [[ -n "${PIXEL_BUILD_OWNER:-}" ]]; then
    owner=$PIXEL_BUILD_OWNER
  else
    read -r owner < "$directory/claim"
  fi
  [[ "$owner" =~ ^([1-9][0-9]*)-([0-9a-f]{32})$ ]]
  build_attempt=${BASH_REMATCH[1]}
  nonce=${BASH_REMATCH[2]}
  (( build_attempt >= PIXEL_ATTEMPT && build_attempt <= GITHUB_RUN_ATTEMPT ))
  machine="alpha-pixel-release-build-$GITHUB_RUN_ID-$build_attempt-${nonce:0:12}"
  metadata+=",alpha-build-owner=$owner"
fi

delete_build() {
  local row error="$directory/cleanup-error" id
  for _ in {1..36}; do
    if row=$(gcloud compute instances describe "$machine" "${place[@]}" --format='json(id,metadata.items)' 2>"$error"); then
      if ! id=$(jq -er --arg owner "$owner" 'select([.metadata.items[]? | select(.key == "alpha-build-owner") | .value] == [$owner]) | .id | strings | select(test("^[1-9][0-9]*$"))' <<< "$row"); then
        echo "Refusing to delete $machine: its Compute Engine ownership metadata does not match" >&2
        return 1
      fi
      touch "$directory/created"
      echo "Deleting owned Pixel compiler $machine ($id)" >&2
      if gcloud compute instances delete "$machine" "${place[@]}" --quiet 2>"$error"; then return 0; fi
    elif grep -Fq "The resource 'projects/$project/zones/$zone/instances/$machine' was not found" "$error"; then
      if [[ -f "$directory/created" || -n "${PIXEL_BUILD_OWNER:-}" ]]; then return 0; fi
    fi
    cat "$error" >&2
    sleep 5
  done
  echo "Unable to confirm cleanup of $machine for compiler claim $owner; check the zone operation and instance" >&2
  return 1
}

case "$1" in
  create)
    prefix="https://www.googleapis.com/compute/v1/projects/$project/global/images/"
    name=${PIXEL_RELEASE_IMAGE#"$prefix"}
    [[ "$PIXEL_RELEASE_IMAGE" = "$prefix$name" && "$name" =~ ^[a-z][a-z0-9-]{0,61}[a-z0-9]$ && "$PIXEL_RELEASE_IMAGE_ID" =~ ^[1-9][0-9]*$ ]]
    test "$(gcloud compute images describe "$name" --project="$project" --format='value(id)')" = "$PIXEL_RELEASE_IMAGE_ID"
    extra_disks=()
    if [[ "$PIXEL_ROLE" = build ]]; then
      ip=10.209.0.2; flavor=n2-highmem-80; ttl=11h
      (set -o noclobber; printf '%s\n' "$owner" > "$directory/claim")
      echo "Allocating Pixel compiler $machine for claim $owner"
      abfs_disk_err="$directory/abfs-disk-error"
      if gcloud compute disks describe alpha-pixel-release-abfs-cache "${place[@]}" --format='value(id)' >/dev/null 2>"$abfs_disk_err"; then
        echo "Attaching persistent ABFS cache disk alpha-pixel-release-abfs-cache"
        extra_disks=(--disk="name=alpha-pixel-release-abfs-cache,device-name=abfs-cache,mode=rw,auto-delete=no")
      elif grep -Fq "The resource 'projects/$project/zones/$zone/disks/alpha-pixel-release-abfs-cache' was not found" "$abfs_disk_err"; then
        echo "Persistent ABFS cache disk alpha-pixel-release-abfs-cache not found; continuing without ABFS cache disk" >&2
      else
        echo "Failed to inspect persistent ABFS cache disk alpha-pixel-release-abfs-cache:" >&2
        cat "$abfs_disk_err" >&2
        exit 1
      fi
    else
      ip=10.209.0.3; flavor=n2-highmem-32; ttl=6h
    fi
    gcloud compute instances create "$machine" "${place[@]}" --quiet --machine-type="$flavor" --min-cpu-platform="Intel Ice Lake" \
      --image="$name" --image-project="$project" --boot-disk-size=1500GB --boot-disk-type=pd-ssd "${extra_disks[@]}" \
      --subnet=alpha-pixel-release --private-network-ip="$ip" --no-address --scopes=cloud-platform \
      --service-account="${account}@${project}.iam.gserviceaccount.com" \
      --metadata="$metadata" \
      --metadata-from-file="startup-script=$guest/host-key.sh" --shielded-secure-boot --shielded-vtpm --shielded-integrity-monitoring \
      --no-restart-on-failure --max-run-duration="$ttl" --instance-termination-action=DELETE
    touch "$directory/created"
    if [[ "$PIXEL_ROLE" == build ]]; then printf 'owner=%s\n' "$owner" >> "$GITHUB_OUTPUT"; fi
    test "$(gcloud compute disks describe "$machine" "${place[@]}" --format='value(sourceImageId)')" = "$PIXEL_RELEASE_IMAGE_ID"
    ;;
  connect)
    ssh-keygen -q -t ed25519 -N '' -f "$directory/client"
    gcloud compute os-login ssh-keys add --project="$project" --key-file="$directory/client.pub" --ttl=6h >/dev/null
    user=$(gcloud compute os-login describe-profile --project="$project" --format=json | jq -er '[.posixAccounts[] | select(.primary == true)] | if length==1 then .[0].username else error("OS Login primary account") end')
    [[ "$user" =~ ^[a-zA-Z0-9_-]+$ ]]
    printf '%s\n' "$user" > "$directory/user"
    for _ in {1..60}; do
      if host=$(gcloud compute instances get-guest-attributes "$machine" "${place[@]}" --query-path=alpha-release/ed25519 --format='value(value)') && [[ "$host" =~ ^ssh-ed25519\ ([A-Za-z0-9+/=]+)([[:space:]]|$) ]]; then
        printf '%s ssh-ed25519 %s\n' "$machine" "${BASH_REMATCH[1]}" > "$directory/hosts"
        break
      fi
      sleep 5
    done
    test -s "$directory/hosts"
    ;;
  delete)
    if [[ "$PIXEL_ROLE" == build ]]; then delete_build; else gcloud compute instances delete "$machine" "${place[@]}" --quiet; fi
    ;;
  *)
    user=$(cat "$directory/user")
    remote=(ssh -T -o BatchMode=yes -o IdentitiesOnly=yes -o ConnectTimeout=30 -o ServerAliveInterval=30 -o ServerAliveCountMax=5
      -o StrictHostKeyChecking=yes -o "UserKnownHostsFile=$directory/hosts" -o GlobalKnownHostsFile=/dev/null
      -o "ProxyCommand=gcloud compute start-iap-tunnel $machine 22 --listen-on-stdin --project=$project --zone=$zone --verbosity=warning"
      -i "$directory/client" "$user@$machine")
    case "$1" in
      prepare)
        [[ "$PIXEL_SOURCE" =~ ^[0-9a-f]{40}$ ]]
        "${remote[@]}" 'sudo -n mkdir -m 700 /srv/alpha-release'
        if [[ "$PIXEL_ROLE" == sign ]]; then
          tool=$(jq -er '.toolCommit | select(test("^[0-9a-f]{40}$"))' "$RUNNER_TEMP/pixel-signer.json")
          test "$("${remote[@]}" 'sudo -n git -C /srv/alpha rev-parse HEAD')" = "$tool"
          "${remote[@]}" 'sudo -n tee /srv/alpha-release/signer.json >/dev/null' < "$RUNNER_TEMP/pixel-signer.json"
        else
          test "$(git rev-parse --verify "$PIXEL_SOURCE^{commit}")" = "$PIXEL_SOURCE"
          "${remote[@]}" 'sudo -n mkdir -m 700 /srv/alpha'
          tar -czf - .git | "${remote[@]}" 'sudo -n tar --no-same-owner -xzf - -C /srv/alpha'
          "${remote[@]}" 'sudo -n tee /srv/alpha-release/guest.sh >/dev/null' < "$guest/guest.sh"
          "${remote[@]}" "sudo -n bash /srv/alpha-release/guest.sh prepare $PIXEL_SOURCE"
          if [[ -n "${3:-}" ]]; then
            test -d "$3"
            "${remote[@]}" 'sudo -n rm -rf /srv/alpha-release/suite-apks && sudo -n mkdir -m 700 /srv/alpha-release/suite-apks'
            tar -czf - -C "$3" . | "${remote[@]}" 'sudo -n tar --no-same-owner -xzf - -C /srv/alpha-release/suite-apks'
          fi
        fi
        if [[ "$PIXEL_ROLE" == sign && "${PIXEL_LEGACY_OTA:-none}" != none ]]; then
          test "$#" = 1
        else
          "${remote[@]}" 'sudo -n tee /srv/alpha-release/input.json >/dev/null' < "$2"
        fi
        ;;
      build)
        [[ "$PIXEL_SOURCE" =~ ^[0-9a-f]{40}$ && "$PIXEL_ROLE" == build ]]
        extra=
        if [[ "$GITHUB_RUN_ATTEMPT" != "$PIXEL_ATTEMPT" ]]; then extra+=" --job-attempt $GITHUB_RUN_ATTEMPT"; fi
        if [[ "${PIXEL_NATIVE_UI:-false}" == true ]]; then extra+=" --native-ui --suite-apks /srv/alpha-release/suite-apks"; fi
        "${remote[@]}" "sudo -n systemd-run --unit=alpha-pixel-build --working-directory=/srv/alpha /bin/bash /srv/alpha-release/guest.sh build $PIXEL_SOURCE $GITHUB_RUN_ID $PIXEL_ATTEMPT $purpose$extra"
        ;;
      wait)
        deadline=$((SECONDS + $2))
        while (( SECONDS < deadline )); do
          state=$("${remote[@]}" 'sudo -n systemctl show alpha-pixel-build -p ActiveState --value')
          case "$state" in
            inactive)
              "${remote[@]}" 'sudo -n cat /srv/alpha-release/build-receipt.json' > "$RUNNER_TEMP/build-receipt.json"
              printf 'ready=true\n' >> "$GITHUB_OUTPUT"
              exit 0 ;;
            failed)
              "${remote[@]}" 'sudo -n journalctl -u alpha-pixel-build --no-pager -n 45' >&2
              exit 1 ;;
            active|activating|deactivating) sleep 45 ;;
            *) exit 1 ;;
          esac
        done
        printf 'ready=false\n' >> "$GITHUB_OUTPUT"
        ;;
      sign)
        [[ "$PIXEL_SOURCE" =~ ^[0-9a-f]{40}$ && "$PIXEL_ROLE" == sign ]]
        if [[ "${PIXEL_LEGACY_OTA:-none}" != none ]]; then
          [[ "$purpose" == release && "$PIXEL_SOURCE" == "$GITHUB_SHA" ]]
          action=historical
          if [[ "$PIXEL_LEGACY_OTA" == field ]]; then action=field; fi
          command="$action $PIXEL_SOURCE $GITHUB_RUN_ID $PIXEL_ATTEMPT $GITHUB_RUN_ATTEMPT"
        else
          [[ "$BUILD_SHA" =~ ^[a-f0-9]{64}$ && "$LAUNCHER_SHA" =~ ^[a-f0-9]{64}$ ]]
          command="sign $PIXEL_SOURCE $GITHUB_RUN_ID $PIXEL_ATTEMPT $BUILD_SHA $LAUNCHER_SHA $purpose $GITHUB_SHA $GITHUB_RUN_ATTEMPT"
        fi
        mkfifo -m 600 "$directory/key-pipe"
        "${remote[@]}" "sudo -n /bin/bash /srv/alpha/.github/actions/pixel-vm/guest.sh $command" < "$directory/key-pipe" &
        receiver=$!
        trap 'kill "$receiver" 2>/dev/null || true; rm -f "$directory/key-pipe"' EXIT
        exec 3>"$directory/key-pipe"
        until "${remote[@]}" 'sudo -n test -f /srv/alpha-release/keys-ready' </dev/null; do
          kill -0 "$receiver" 2>/dev/null || { wait "$receiver"; exit 1; }
          sleep 5
        done
        cat >&3
        exec 3>&-
        wait "$receiver"
        trap - EXIT
        rm "$directory/key-pipe"
        ;;
      receipt)
        "${remote[@]}" 'sudo -n cat /srv/alpha-release/sign-receipt.json' > "$RUNNER_TEMP/sign-receipt.json"
        ;;
      *) exit 2 ;;
    esac ;;
esac

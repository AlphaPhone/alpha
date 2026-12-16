#!/bin/bash
set -euo pipefail
umask 022
log_file=/var/log/alpha-bake.log
exec 3>&1 4>&2
exec > >(tee -a "$log_file") 2>&1
metadata=http://metadata.google.internal/computeMetadata/v1/instance
read_input() { curl -fsS --noproxy '*' -H 'Metadata-Flavor: Google' "$metadata/attributes/$1"; }
report() { curl -fsS --noproxy '*' -X PUT -H 'Metadata-Flavor: Google' --data-binary "$1" "$metadata/guest-attributes/alpha-release/bake"; }
on_err() {
  local rc=$? line=$1 cmd=$2 diag
  trap - ERR
  set +e
  exec 1>&3 2>&4
  exec 3>&- 4>&-
  sleep 1
  diag=$(mktemp /tmp/alpha-bake-error-XXXXXXXX)
  {
    printf 'provision.sh failed (exit %s) at line %s: %.1000s\n' "$rc" "$line" "$cmd"
    if [[ -s "$log_file" ]]; then
      printf -- '--- last 100 lines of %s ---\n' "$log_file"
      tail -n 100 "$log_file" | tail -c 22000
    fi
  } > "$diag"
  curl -fsS --noproxy '*' -X PUT -H 'Metadata-Flavor: Google' --data-binary @"$diag" \
    "$metadata/guest-attributes/alpha-release/bake-error" || true
  rm -f "$diag"
  report failed || true
  exit "$rc"
}
trap 'on_err "$LINENO" "$BASH_COMMAND"' ERR
export DEBIAN_FRONTEND=noninteractive
export ALPHA_ELIZA_DIR=/srv/eliza
export npm_config_store_dir=/srv/pnpm-store
list=$(read_input alpha-commits)
read -ra commits <<< "$list"
sha=${commits[0]}
role=$(read_input alpha-image-role)
[[ "$role" == build || ( "$role" == signer && ${#commits[@]} == 1 ) ]]
mode=$(read_input alpha-bake-mode 2>/dev/null || echo full)
[[ "$mode" == full || ( "$mode" == refresh && "$role" == build ) ]]
tools_sha=$(read_input alpha-tools-sha)
for commit in "${commits[@]}"; do [[ "$commit" =~ ^[0-9a-f]{40}$ ]]; done
[[ "$tools_sha" =~ ^[0-9a-f]{64}$ ]]
if [[ "$mode" == full ]]; then
  # Prefer the regional GCE Ubuntu mirror for noble-security as well as noble/noble-updates.
  # security.ubuntu.com round-robins across Canonical IPs that can lag each other (404 on freshly
  # published security updates) and throttle to ~130 KB/s, while the regional GCE mirror serves
  # GPG-signed noble-security packages consistently at full internal GCE speed.
  gce_ubuntu_mirror=""
  if [[ -f /etc/apt/sources.list.d/ubuntu.sources ]]; then
    gce_ubuntu_mirror=$(grep -oE 'https?://[a-z0-9-]+\.gce\.archive\.ubuntu\.com/ubuntu/?' /etc/apt/sources.list.d/ubuntu.sources | head -n 1 || true)
    gce_ubuntu_mirror=${gce_ubuntu_mirror%/}
    if [[ -n "$gce_ubuntu_mirror" ]]; then
      sed -i -E "s|https?://security\.ubuntu\.com/ubuntu/?|${gce_ubuntu_mirror}|g" /etc/apt/sources.list.d/ubuntu.sources
    fi
  fi
  if [[ -n "$gce_ubuntu_mirror" && -f /etc/apt/sources.list ]]; then
    sed -i -E "s|https?://security\.ubuntu\.com/ubuntu/?|${gce_ubuntu_mirror}|g" /etc/apt/sources.list
  fi
  apt_install() {
    local attempt
    for attempt in 1 2 3; do
      if apt-get update -q -o Acquire::Retries=5 && apt-get install -y -o Acquire::Retries=5 "$@"; then
        return 0
      fi
      if (( attempt == 3 )); then
        return 1
      fi
      sleep 10
    done
  }
  apt_packages=(
    python3-protobuf bc bison build-essential ca-certificates curl file flex fontconfig git git-lfs jq
    lib32z1-dev libc6-dev-i386 libgl1-mesa-dev liblz4-tool libncurses-dev libssl-dev libx11-dev
    libxml2-utils lzop openjdk-21-jdk-headless python3 rsync unzip x11proto-dev xsltproc zip zlib1g-dev zstd
  )
  if [[ "$role" == build ]]; then
    apt_packages+=(gettext-base libcap2-bin "linux-headers-$(uname -r)")
  fi
  apt_install "${apt_packages[@]}"
  dpkg-query -W google-compute-engine-oslogin
  install -d -m 755 /srv/aosp /srv/factory /srv/releasetools /srv/pnpm-store /mnt/pixel-source
  mount -t ext4 -o ro,noload,nosuid,nodev,noexec /dev/disk/by-id/google-pixel-input /mnt/pixel-source
  test -d /mnt/pixel-source/aosp/.repo
  test ! -e /mnt/pixel-source/aosp/vendor/alphaphone
  test ! -e /mnt/pixel-source/aosp/out
  copy_aosp_tree() {
  local src=${1%/} dst=${2%/} workers=$3
  [[ "$src" == /* && "$dst" == /* && -d "$src" && ! -L "$src" && -d "$dst" && ! -L "$dst" && "$workers" =~ ^[1-9][0-9]*$ ]] || return 1
  local -a candidates=(
    .
    prebuilts
    prebuilts/module_sdk
    frameworks
    .repo
    .repo/project-objects
    .repo/project-objects/platform
    .repo/project-objects/platform/prebuilts
    .repo/project-objects/platform/frameworks
    .repo/project-objects/platform/packages
    .repo/project-objects/platform/system
    .repo/project-objects/platform/external
    packages
    packages/apps
    packages/modules
    system
    external
    .repo/projects
    .repo/projects/prebuilts
    .repo/projects/frameworks
    .repo/projects/packages
    .repo/projects/system
    .repo/projects/external
  )
  local -a expanded=()
  local dir parent target item found
  for dir in "${candidates[@]}"; do
    if [[ "$dir" == . ]]; then
      target=$src
    else
      parent=${dir%/*}
      if [[ "$parent" == "$dir" ]]; then parent=.; fi
      found=0
      for item in "${expanded[@]}"; do
        if [[ "$item" == "$parent" ]]; then found=1; break; fi
      done
      [[ "$found" == 1 ]] || continue
      target=$src/$dir
    fi
    if [[ -d "$target" && ! -L "$target" ]]; then
      expanded+=("$dir")
      if [[ "$dir" != . ]]; then
        mkdir -p "$dst/$dir" || return 1
      fi
    fi
  done
  local shard_list dir_entries entry rel rc=0
  shard_list=$(mktemp) || return 1
  dir_entries=$(mktemp) || { rm -f "$shard_list"; return 1; }
  for dir in "${expanded[@]}"; do
    if [[ "$dir" == . ]]; then target=$src; else target=$src/$dir; fi
    find "$target" -mindepth 1 -maxdepth 1 -print0 > "$dir_entries" || { rm -f "$dir_entries" "$shard_list"; return 1; }
    while IFS= read -r -d '' entry; do
      rel=${entry#"$src/"}
      [[ "$rel" != "$entry" && -n "$rel" ]] || { rm -f "$dir_entries" "$shard_list"; return 1; }
      found=0
      for item in "${expanded[@]}"; do
        if [[ "$item" == "$rel" ]]; then found=1; break; fi
      done
      if [[ "$found" == 0 ]]; then
        printf '%s\0' "$rel"
      fi
    done < "$dir_entries"
  done > "$shard_list" || { rm -f "$dir_entries" "$shard_list"; return 1; }
  rm -f "$dir_entries"
  if [[ -s "$shard_list" ]]; then
    xargs -0 -n 1 -P "$workers" bash -ceu '
      set -o pipefail
      src=$1; dst=$2; rel=$3
      parent=${rel%/*}
      if [[ "$parent" == "$rel" ]]; then parent=.; fi
      rsync -aH --numeric-ids --chown=root:root -- "$src/$rel" "$dst/$parent/" || exit 255
    ' _ "$src" "$dst" < "$shard_list" || rc=$?
  fi
  rm -f "$shard_list"
  (( rc == 0 )) || return "$rc"
  local i
  for (( i=${#expanded[@]}-1; i>=0; i-- )); do
    dir=${expanded[$i]}
    if [[ "$dir" == . ]]; then
      chmod --reference="$src" "$dst" && chown 0:0 "$dst" && touch -r "$src" "$dst" || return 1
    else
      chmod --reference="$src/$dir" "$dst/$dir" && chown 0:0 "$dst/$dir" && touch -r "$src/$dir" "$dst/$dir" || return 1
    fi
  done
}
  copy_aosp_tree /mnt/pixel-source/aosp /srv/aosp 16
  install -m 644 /mnt/pixel-source/otatools.zip /srv/releasetools/otatools.zip
  printf '%s  %s\n' "$tools_sha" /srv/releasetools/otatools.zip | sha256sum -c -
  printf '%s\n' "$tools_sha" > /srv/releasetools/otatools.sha256
  umount /mnt/pixel-source
else
  dpkg-query -W google-compute-engine-oslogin
  test -d /srv/aosp/.repo
  test ! -e /srv/aosp/vendor/alphaphone
  test ! -e /srv/aosp/out
  test -f /srv/releasetools/otatools.zip
  test -f /srv/releasetools/otatools.sha256
  test "$(cat /srv/releasetools/otatools.sha256)" = "$tools_sha"
  printf '%s  %s\n' "$tools_sha" /srv/releasetools/otatools.zip | sha256sum -c -
fi

stage=$(mktemp -d /opt/alpha-image-XXXXXXXX)
cd "$stage"
git init -q repo
for commit in "${commits[@]}"; do git -C repo fetch --depth=1 https://github.com/AlphaPhone/alpha.git "$commit"; done
git -C repo checkout --quiet --detach "$sha"
test "$(git -C repo rev-parse HEAD)" = "$sha"
declare -A node_sha256=([26.13.0]=d28a96af6c38596f6d9d97c0ee531c13d238d757742387d1928de822d959e997)
declare -A pnpm_sha512=([10.24.0]='Af+K5xtEGZA7ZcYPstydNM+LtuBtA73hEu8496NNaQTEJLpmvqXNzxKJAjC/OflYBHMUDtnJRv7zKLblI4o0Wg==')
node_version=$(cat repo/.nvmrc)
package_manager=$(jq -r .packageManager repo/package.json)
[[ "$node_version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && "$package_manager" =~ ^pnpm@([0-9]+\.[0-9]+\.[0-9]+)$ ]]
pnpm_version=${BASH_REMATCH[1]}
[[ -n "${node_sha256[$node_version]-}" && -n "${pnpm_sha512[$pnpm_version]-}" ]]
if [[ "$mode" == full ]]; then
  curl -fSL --retry 4 -o node.tar.xz "https://nodejs.org/dist/v$node_version/node-v$node_version-linux-x64.tar.xz"
  echo "${node_sha256[$node_version]}  node.tar.xz" | sha256sum -c -
  tar -xJf node.tar.xz -C /usr/local --strip-components=1
  curl -fSL --retry 4 -o pnpm.tgz "https://registry.npmjs.org/pnpm/-/pnpm-$pnpm_version.tgz"
  test "$(openssl dgst -sha512 -binary pnpm.tgz | openssl base64 -A)" = "${pnpm_sha512[$pnpm_version]}"
  mkdir -p /opt/pnpm
  tar -xzf pnpm.tgz -C /opt/pnpm --strip-components=1
  ln -s /opt/pnpm/bin/pnpm.cjs /usr/local/bin/pnpm
  curl -fSL --retry 4 -o android-tools.zip https://dl.google.com/android/repository/build-tools_r36_linux.zip
  echo '5d9ac77fb6ff43d9da518a337b4fcf8f9097113df531d99ccefe80ef7ce8250b  android-tools.zip' | sha256sum -c -
  unzip -q android-tools.zip -d /opt/alpha-android
  for name in aapt aapt2 apksigner; do
    tool=$(find /opt/alpha-android -type f -name "$name")
    test -x "$tool"
    ln -s "$tool" "/usr/local/bin/$name"
  done
else
  test "$(node -v)" = "v$node_version"
  test "$(pnpm -v)" = "$pnpm_version"
fi
aapt version
aapt2 version
apksigner version
cd repo
pnpm install --frozen-lockfile --ignore-scripts
if [[ "$mode" == refresh && -d /srv/eliza/.git ]]; then
  expected_eliza=$(jq -er '.commit | select(test("^[0-9a-f]{40}$"))' eliza.lock.json)
  if [[ "$(git -C /srv/eliza rev-parse HEAD 2>/dev/null || true)" != "$expected_eliza" ]]; then
    git -C /srv/eliza clean -fd
  fi
fi
pnpm eliza
node packages/eliza-harness/src/cli.ts --ready
cd apps/app
ALPHA_BAKE_MODE="$mode" node --input-type=module <<'JS'
import { existsSync, readFileSync } from "node:fs";
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { join } from "node:path";
import { Effect } from "effect";
import * as NodeServices from "@effect/platform-node/NodeServices";
import { verifyDeviceSource } from "@elizaos/os";
import { pixelImagePatches, pixelSourceRequest } from "./scripts/pixel-source.ts";
const files = "/srv/eliza/packages/os/aosp";
const profile = JSON.parse(readFileSync("aosp/pixel10a-release.json")).sourceLock;
const lock = files + "/sources/pixel10a-stallion.json";
const digest = file => createHash("sha256").update(readFileSync(file)).digest("hex");
if (digest(lock) !== profile.sha256) throw new Error("SDK source inventory pin mismatch");
const { factory } = JSON.parse(readFileSync(lock));
const target = "/srv/factory/" + factory.filename;
if (process.env.ALPHA_BAKE_MODE !== "refresh" || !existsSync(target)) {
  execFileSync("curl", ["-fSL", "--retry", "4", "--proto", "=https", "-o", target, factory.url], {stdio:"inherit"});
}
const sourceRoot = "/srv/aosp";
const patches = pixelImagePatches();
for (const { name, manifestFile, manifestSha256, patchFile } of patches) {
  const manifestBytes = readFileSync(manifestFile);
  if (createHash("sha256").update(manifestBytes).digest("hex") !== manifestSha256) throw new Error(`${name} manifest digest mismatch`);
  const manifest = JSON.parse(manifestBytes);
  if (digest(patchFile) !== manifest.patchSha256) throw new Error(`${name} patch digest mismatch`);
  const project = join(sourceRoot, manifest.project);
  const matches = (row, key) => {
    const file = join(project, row.path);
    return row[key] === null ? !existsSync(file) : existsSync(file) && digest(file) === row[key];
  };
  const snapshot = (key) => manifest.files.every(row => matches(row, key));
  if (snapshot("beforeSha256")) execFileSync("git", ["-C", project, "apply", patchFile]);
  if (!snapshot("afterSha256")) throw new Error(`${name} is missing its reviewed postimage`);
}
const checked = await Effect.runPromise(verifyDeviceSource(pixelSourceRequest({
  sourceRoot, factory: target, patches,
})).pipe(Effect.provide(NodeServices.layer)));
if (checked.state.verdict !== "Match" || checked.problems.length !== 0) {
  throw new Error(`Pixel source lock refused the input snapshot: ${JSON.stringify(checked.problems)}`);
}
JS
for commit in "${commits[@]:1}"; do
  git -C "$stage/repo" worktree add --quiet --detach "$stage/fetch-$commit" "$commit"
  (cd "$stage/fetch-$commit" && pnpm fetch --frozen-lockfile)
done
if [[ "$role" == signer ]]; then
  git init -q /srv/alpha
  git -C /srv/alpha fetch -q --depth=1 "$stage/repo" "$sha"
  unshare --net -- bash "$stage/repo/.github/actions/pixel-vm/guest.sh" prepare "$sha"
else
  for commit in "${commits[@]}"; do
    git -C "$stage/repo" worktree add --quiet --detach "$stage/offline-$commit" "$commit"
    test ! -e /srv/alpha
    test ! -L /srv/alpha
    ln -s "$stage/offline-$commit" /srv/alpha
    unshare --net -- bash "$stage/repo/.github/actions/pixel-vm/guest.sh" prepare "$commit"
    rm /srv/alpha
  done

  # Install or verify pinned ABFS toolchain and Secure-Boot-signed casfs.ko on compiler images only.
  go_version=1.26.6
  go_sha256=708effb774be8237570d0add163225abbdfaf4fca28b2611df167beba4feef89
  abfs_commit=cf026bcbdb5bf8bb49685c765ce5038da7577398
  casfs_commit=08dc9af53a2fd3b1ed60d00abc0dbcde388069cd
  kernel_release=$(uname -r)
  if [[ "$mode" == refresh ]]; then
    test -f /opt/alpha-abfs/manifest.json
    test "$(jq -er .schema /opt/alpha-abfs/manifest.json)" = "alpha-pixel-abfs/v1"
    test "$(jq -er .abfsCommit /opt/alpha-abfs/manifest.json)" = "$abfs_commit"
    test "$(jq -er .casfsCommit /opt/alpha-abfs/manifest.json)" = "$casfs_commit"
    test "$(jq -er .kernelRelease /opt/alpha-abfs/manifest.json)" = "$kernel_release"
    cert_sha256=$(jq -er '.certSha256 | select(test("^[0-9a-f]{64}$"))' /opt/alpha-abfs/manifest.json)
    for tool in abfs cacheman casfs-mounter ninjago abfs-resources; do
      test -x "/opt/alpha-abfs/bin/$tool"
    done
    /opt/alpha-abfs/bin/abfs --version
    /opt/alpha-abfs/bin/ninjago --version
    test -f "/lib/modules/$kernel_release/extra/casfs.ko"
    test "$(modinfo -k "$kernel_release" -F signer casfs)" = "Alpha Pixel Builder CASFS Module"
    mod_key_dir=$(mktemp -d /dev/shm/alpha-casfs-key-XXXXXXXX)
    chmod 700 "$mod_key_dir"
    python3 - "$cert_sha256" "$mod_key_dir/db-certs.json" <<'PY'
import base64, hashlib, json, struct, subprocess, sys, uuid
from pathlib import Path

expected_casfs_sha = sys.argv[1]
out_path = Path(sys.argv[2])
efivar = Path("/sys/firmware/efi/efivars/db-d719b2cb-3d3a-4596-a3bc-dad00e67656f").read_bytes()
if len(efivar) <= 4:
    raise SystemExit("Live UEFI db variable is empty")
data = efivar[4:]
x509_guid = uuid.UUID("a5c059a1-94e4-4aa7-87b5-ab155c2bf072").bytes_le
certs = []
casfs_matches = 0
pos = 0
while pos + 28 <= len(data):
    sig_type = data[pos:pos + 16]
    list_size, header_size, sig_size = struct.unpack_from("<III", data, pos + 16)
    if list_size < 28 or pos + list_size > len(data) or sig_size <= 16:
        raise SystemExit(f"Malformed EFI_SIGNATURE_LIST at offset {pos}")
    entry_pos = pos + 28 + header_size
    entry_end = pos + list_size
    if sig_type == x509_guid:
        while entry_pos + sig_size <= entry_end:
            cert_der = data[entry_pos + 16:entry_pos + sig_size]
            subprocess.run(["openssl", "x509", "-inform", "DER", "-noout"], input=cert_der, check=True)
            if hashlib.sha256(cert_der).hexdigest() == expected_casfs_sha:
                casfs_matches += 1
            certs.append(cert_der)
            entry_pos += sig_size
    pos += list_size
if len(certs) < 3 or casfs_matches != 1:
    raise SystemExit(f"Expected Microsoft UEFI db certs plus exact CASFS cert ({expected_casfs_sha}), found {len(certs)} certs and {casfs_matches} CASFS matches")
out_path.write_text(json.dumps([base64.b64encode(c).decode("ascii") for c in certs]) + "\n", encoding="utf-8")
PY
    curl -fsS --noproxy '*' -X PUT -H 'Metadata-Flavor: Google' \
      --data-binary @"$mod_key_dir/db-certs.json" \
      "$metadata/guest-attributes/alpha-release/casfs-db-certs"
    rm -rf "$mod_key_dir"
  else
    cd "$stage"
    curl -fSL --retry 4 -o go.tar.gz "https://go.dev/dl/go${go_version}.linux-amd64.tar.gz"
    echo "${go_sha256}  go.tar.gz" | sha256sum -c -
    mkdir -p "$stage/go"
    tar -xzf go.tar.gz -C "$stage/go" --strip-components=1
    export PATH="$stage/go/bin:$PATH"
    export GOPATH="$stage/gopath"
    export GOCACHE="$stage/gocache"
    export GOTOOLCHAIN=local

    git init -q "$stage/abfs"
    git -C "$stage/abfs" fetch --depth=1 https://github.com/google/abfs.git "$abfs_commit"
    git -C "$stage/abfs" checkout --quiet --detach "$abfs_commit"
    test "$(git -C "$stage/abfs" rev-parse HEAD)" = "$abfs_commit"
    install -d -m 755 /opt/alpha-abfs/bin
    make -C "$stage/abfs" \
      DESTDIR=/opt/alpha-abfs/bin GOBIN=/opt/alpha-abfs/bin SKIP_SETCAP=1 \
      abfs cacheman ninjago ninjago-no-cgo abfsbox abfsbox-no-cgo \
      abfs-wrap-no-cgo tap-no-cgo abfs-cmd-map-no-cgo \
      abfs-bazel-daemon-no-cgo rbetap-no-cgo casfs-mounter abfs-resources
    setcap CAP_SYS_ADMIN,CAP_SYS_MODULE+ep /opt/alpha-abfs/bin/casfs-mounter
    setcap cap_dac_override,cap_syslog+ep /opt/alpha-abfs/bin/abfs-resources
    for tool in abfs cacheman casfs-mounter ninjago abfs-resources; do
      test -x "/opt/alpha-abfs/bin/$tool"
      ln -sf "/opt/alpha-abfs/bin/$tool" "/usr/local/bin/$tool"
    done
    /opt/alpha-abfs/bin/abfs --version
    /opt/alpha-abfs/bin/ninjago --version

    git init -q "$stage/abfs-casfs"
    git -C "$stage/abfs-casfs" fetch --depth=1 https://github.com/google/abfs-casfs.git "$casfs_commit"
    git -C "$stage/abfs-casfs" checkout --quiet --detach "$casfs_commit"
    test "$(git -C "$stage/abfs-casfs" rev-parse HEAD)" = "$casfs_commit"
    make -C "$stage/abfs-casfs" KERNEL_RELEASE="$kernel_release" ko
    test -f "$stage/abfs-casfs/casfs.ko"

    # Sign casfs.ko with an ephemeral RAM-only key so --shielded-secure-boot stays enforced
    # and no private module-signing key ever persists in the image or outside this bake VM.
    # Ubuntu's linux-gcp-7.0 kernel verifies modules against VERIFY_USE_PLATFORM_KEYRING (UEFI:db)
    # with CONFIG_MODULE_SIG_HASH="sha512". Preserve all existing UEFI:db X.509 CAs (Microsoft
    # 2011/2023 UEFI CAs) alongside our ephemeral CASFS cert because GCE --signature-database-file
    # replaces default UEFI db entries rather than merging them.
    mod_key_dir=$(mktemp -d /dev/shm/alpha-casfs-key-XXXXXXXX)
    chmod 700 "$mod_key_dir"
    (
      umask 077
      openssl req -new -x509 -newkey rsa:4096 -nodes -sha512 -days 3650 \
        -subj "/CN=Alpha Pixel Builder CASFS Module/" \
        -keyout "$mod_key_dir/casfs.key" -outform DER -out "$mod_key_dir/casfs.der"
    )
    "/lib/modules/$kernel_release/build/scripts/sign-file" sha512 \
      "$mod_key_dir/casfs.key" "$mod_key_dir/casfs.der" "$stage/abfs-casfs/casfs.ko"
    shred -u "$mod_key_dir/casfs.key"
    install -D -m 644 "$stage/abfs-casfs/casfs.ko" "/lib/modules/$kernel_release/extra/casfs.ko"
    depmod -a "$kernel_release"
    test "$(modinfo -k "$kernel_release" -F signer casfs)" = "Alpha Pixel Builder CASFS Module"
    cert_sha256=$(sha256sum "$mod_key_dir/casfs.der" | cut -d' ' -f1)
    python3 - "$mod_key_dir/casfs.der" "$mod_key_dir/db-certs.json" <<'PY'
import base64, json, struct, subprocess, sys, uuid
from pathlib import Path

casfs_der = Path(sys.argv[1]).read_bytes()
out_path = Path(sys.argv[2])
efivar = Path("/sys/firmware/efi/efivars/db-d719b2cb-3d3a-4596-a3bc-dad00e67656f").read_bytes()
if len(efivar) <= 4:
    raise SystemExit("Live UEFI db variable is empty")
data = efivar[4:]
x509_guid = uuid.UUID("a5c059a1-94e4-4aa7-87b5-ab155c2bf072").bytes_le
certs = []
pos = 0
while pos + 28 <= len(data):
    sig_type = data[pos:pos + 16]
    list_size, header_size, sig_size = struct.unpack_from("<III", data, pos + 16)
    if list_size < 28 or pos + list_size > len(data) or sig_size <= 16:
        raise SystemExit(f"Malformed EFI_SIGNATURE_LIST at offset {pos}")
    entry_pos = pos + 28 + header_size
    entry_end = pos + list_size
    if sig_type == x509_guid:
        while entry_pos + sig_size <= entry_end:
            cert_der = data[entry_pos + 16:entry_pos + sig_size]
            subprocess.run(["openssl", "x509", "-inform", "DER", "-noout"], input=cert_der, check=True)
            certs.append(cert_der)
            entry_pos += sig_size
    pos += list_size
if len(certs) < 2:
    raise SystemExit(f"Expected default Microsoft UEFI db certificates, found only {len(certs)}")
subprocess.run(["openssl", "x509", "-inform", "DER", "-noout"], input=casfs_der, check=True)
certs.append(casfs_der)
out_path.write_text(json.dumps([base64.b64encode(c).decode("ascii") for c in certs]) + "\n", encoding="utf-8")
PY
    curl -fsS --noproxy '*' -X PUT -H 'Metadata-Flavor: Google' \
      --data-binary @"$mod_key_dir/db-certs.json" \
      "$metadata/guest-attributes/alpha-release/casfs-db-certs"
    rm -rf "$mod_key_dir"
    jq -n --arg abfsCommit "$abfs_commit" --arg casfsCommit "$casfs_commit" \
      --arg kernelRelease "$kernel_release" --arg certSha256 "$cert_sha256" \
      '{schema: "alpha-pixel-abfs/v1", $abfsCommit, $casfsCommit, $kernelRelease, $certSha256}' \
      > /opt/alpha-abfs/manifest.json
  fi
fi
cd /
rm -rf "$stage"
apt-get clean
cloud-init clean --logs --machine-id
rm -f /etc/ssh/ssh_host_*_key /etc/ssh/ssh_host_*_key.pub
exec 1>&3 2>&4
exec 3>&- 4>&-
rm -f "$log_file"
sync
report ready

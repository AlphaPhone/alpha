#!/bin/bash
set -euo pipefail
umask 022
metadata=http://metadata.google.internal/computeMetadata/v1/instance
read_input() { curl -fsS --noproxy '*' -H 'Metadata-Flavor: Google' "$metadata/attributes/$1"; }
report() { curl -fsS --noproxy '*' -X PUT -H 'Metadata-Flavor: Google' --data-binary "$1" "$metadata/guest-attributes/alpha-release/bake"; }
trap 'report failed' ERR
export DEBIAN_FRONTEND=noninteractive
export ALPHA_ELIZA_DIR=/srv/eliza
export npm_config_store_dir=/srv/pnpm-store
list=$(read_input alpha-commits)
read -ra commits <<< "$list"
sha=${commits[0]}
role=$(read_input alpha-image-role)
[[ "$role" == build || ( "$role" == signer && ${#commits[@]} == 1 ) ]]
tools_sha=$(read_input alpha-tools-sha)
for commit in "${commits[@]}"; do [[ "$commit" =~ ^[0-9a-f]{40}$ ]]; done
[[ "$tools_sha" =~ ^[0-9a-f]{64}$ ]]
apt-get update -q
apt-get install -y python3-protobuf bc bison build-essential ca-certificates curl file flex fontconfig git git-lfs jq \
  lib32z1-dev libc6-dev-i386 libgl1-mesa-dev liblz4-tool libncurses-dev libssl-dev libx11-dev \
  libxml2-utils lzop openjdk-21-jdk-headless python3 rsync unzip x11proto-dev xsltproc zip zlib1g-dev zstd
dpkg-query -W google-compute-engine-oslogin
install -d -m 755 /srv/aosp /srv/factory /srv/releasetools /srv/pnpm-store /mnt/pixel-source
mount -t ext4 -o ro,noload,nosuid,nodev,noexec /dev/disk/by-id/google-pixel-input /mnt/pixel-source
test -d /mnt/pixel-source/aosp/.repo
test ! -e /mnt/pixel-source/aosp/vendor/alphaphone
test ! -e /mnt/pixel-source/aosp/out
rsync -aH --numeric-ids --chown=root:root /mnt/pixel-source/aosp/ /srv/aosp/
install -m 644 /mnt/pixel-source/otatools.zip /srv/releasetools/otatools.zip
printf '%s  %s\n' "$tools_sha" /srv/releasetools/otatools.zip | sha256sum -c -
printf '%s\n' "$tools_sha" > /srv/releasetools/otatools.sha256
umount /mnt/pixel-source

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
aapt version
aapt2 version
apksigner version
cd repo
pnpm install --frozen-lockfile --ignore-scripts
pnpm eliza
node packages/eliza-harness/src/cli.ts --ready
cd apps/app
node --input-type=module <<'JS'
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
execFileSync("curl", ["-fSL", "--retry", "4", "--proto", "=https", "-o", target, factory.url], {stdio:"inherit"});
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
fi
cd /
rm -rf "$stage"
apt-get clean
cloud-init clean --logs --machine-id
rm -f /etc/ssh/ssh_host_*_key /etc/ssh/ssh_host_*_key.pub
sync
report ready

[[ "$BUILD_OWNER" =~ ^[0-9a-f]{32}$ && "$INPUTS_SHA256" =~ ^[a-f0-9]{64}$ && "$SOURCE_COMMIT" =~ ^[a-f0-9]{40}$ ]] || {
  echo 'Run alpha-next gcp-aosp provision with the signed native suite first.' >&2
  exit 2
}
umask 077
exec > >(tee -a /var/log/alpha-next-aosp.log) 2>&1
metadata=http://metadata.google.internal/computeMetadata/v1/instance
test "$(curl -fsS -H 'Metadata-Flavor: Google' "$metadata/attributes/alpha-build-owner")" = "$BUILD_OWNER"
trap 'shutdown -h now' EXIT
storage() {
  local token
  token=$(curl -fsS -H 'Metadata-Flavor: Google' "$metadata/service-accounts/default/token" | jq -er .access_token)
  printf 'Authorization: Bearer %s\n' "$token" | curl -fsS --retry 4 -H @- "$@"
}
prefix="https://storage.googleapis.com/$PREFIX"
AOSP_ROOT=/srv/aosp
stage="$AOSP_ROOT/vendor/alphaphone"
test -d "$AOSP_ROOT/.repo"
test ! -e "$stage"
mkdir /srv/alpha-inputs /srv/alpha
cd /srv/alpha-inputs
storage -o inputs.tar.gz "$prefix/inputs.tar.gz"
printf '%s  inputs.tar.gz\n' "$INPUTS_SHA256" | sha256sum -c -
tar --no-same-owner -xzf inputs.tar.gz
(cd suite && sha256sum -c SHA256SUMS.txt)
mv source /srv/alpha/.git
git init -q /srv/alpha
git -C /srv/alpha -c core.hooksPath=/dev/null checkout -q --detach "$SOURCE_COMMIT"
test "$(git -C /srv/alpha rev-parse HEAD)" = "$SOURCE_COMMIT"
cd /srv/alpha
bash .github/actions/pixel-vm/guest.sh prepare "$SOURCE_COMMIT"
export ALPHA_ELIZA_DIR=/srv/eliza
suite=/srv/alpha-inputs/suite
core="$suite/alpha-core-headless-release.apk"
if [[ "$TARGET" == pixel10a ]]; then
  factory="/srv/factory/$FACTORY_ZIP"
  test -d "$AOSP_ROOT/vendor/adevtool"
  test -d "$AOSP_ROOT/vendor/google_devices/stallion/proprietary"
  printf '%s  %s\n' "$FACTORY_SHA256" "$factory" | sha256sum -c -
  pnpm --filter @repo/app aosp stage --development --target pixel10a \
    --apk /srv/alpha-inputs/launcher.apk --factory-image "$factory" --output "$stage" --aosp-source "$AOSP_ROOT"
  node --input-type=module <<'JS'
import { stagePixelNativeSuite } from "./packages/cli/src/commands/pixel-native-suite.ts";
const native = stagePixelNativeSuite({
  repoRoot: process.cwd(), stagedDir: "/srv/aosp/vendor/alphaphone", suiteApksDir: "/srv/alpha-inputs/suite",
  aospRoot: "/srv/aosp", aapt: "aapt", apksigner: "apksigner",
});
if (native.thinApkCount !== 0 || native.nativeApkCount !== 21) throw new Error("Expected the native suite only");
JS
  jq -e --arg lunch "$LUNCH_TARGET" '.lunch == $lunch and .systemUpdater.enabled == false' "$stage/physical-product.json"
  stem=alpha-next-stallion
else
  test "$TARGET" = cuttlefish
  test -f "$AOSP_ROOT/device/google/cuttlefish/vsoc_x86_64_only/phone/aosp_cf.mk"
  ln "$core" "$suite/core.apk"
  signer=(--require-release-signer)
  if [[ "$DEVELOPMENT" = true ]]; then
    test "$LUNCH_TARGET" = alpha_cf_x86_64_phone-trunk_staging-userdebug
    signer=()
  fi
  pnpm --filter @repo/app aosp suite stage --target cuttlefish \
    --apks-dir "$suite" --native-apks-dir "$suite" --aosp-source "$AOSP_ROOT" --output "$stage" \
    --with-native-ui --with-launcher3 --with-control-bridge --with-sandboxed-play \
    --with-themes --with-heliboard --with-seedvault "${signer[@]}"
  jq -e '.launcher.headlessCore and (.nativeApps | length) == 21 and (.apps | length) == 1' "$stage/suite-stage-manifest.json"
  DEVELOPMENT="$DEVELOPMENT" node --input-type=module <<'JS'
import { pinDevelopmentServiceSigner } from "./packages/cli/src/commands/alpha-next-gcp-inputs.ts";
if (process.env.DEVELOPMENT === "true") pinDevelopmentServiceSigner("/srv/aosp/vendor/alphaphone");
import { applyNativeSuitePatches } from "./packages/cli/src/commands/pixel-native-suite.ts";
applyNativeSuitePatches(process.cwd(), "/srv/aosp");
JS
  aapt2=$(find /opt/alpha-android -name aapt2 -type f)
  test -x "$aapt2"
  python3 apps/app/aosp/heliboard/fetch-heliboard.py --aosp-root "$AOSP_ROOT" --require-apk-tools --aapt2 "$aapt2"
  stem=alpha-next-cuttlefish
fi
node --input-type=module <<'JS'
import { applyVerifiedSourcePatch } from "./packages/cli/src/commands/pixel-native-suite.ts";
applyVerifiedSourcePatch(process.cwd(), "/srv/aosp", "apps/app/aosp/build-host/manifest.json");
applyVerifiedSourcePatch(process.cwd(), "/srv/aosp", "apps/app/aosp/sandboxed-play/appsearch.json");
applyVerifiedSourcePatch(process.cwd(), "/srv/aosp", "apps/app/aosp/sandboxed-play/generic-image.json");
JS
gms_key="$AOSP_ROOT"/build/make/target/product/security/gmscompat_lib
if [[ "$DEVELOPMENT" = true && "$TARGET" = cuttlefish && ! -e "$gms_key.pk8" && ! -e "$gms_key.x509.pem" ]]; then
  test "$LUNCH_TARGET" = alpha_cf_x86_64_phone-trunk_staging-userdebug
  openssl req -new -newkey rsa:2048 -nodes -x509 -sha256 -days 3650 \
    -subj "/CN=Alpha Cuttlefish development GmsCompatLib" -out "$gms_key.x509.pem" -keyout /dev/stdout | \
    openssl pkcs8 -topk8 -outform DER -nocrypt -out "$gms_key.pk8"
fi
if [[ ! -s "$gms_key.pk8" || ! -s "$gms_key.x509.pem" ]]; then
  echo 'Missing GmsCompatLib key pair in the prepared AOSP source.' >&2
  exit 1
fi
gms_cert_pub=$(openssl x509 -in "$gms_key.x509.pem" -pubkey -noout)
gms_key_pub=$(openssl pkey -inform DER -in "$gms_key.pk8" -pubout -passin pass:)
if [[ -z "$gms_cert_pub" || "$gms_cert_pub" != "$gms_key_pub" ]]; then
  echo 'GmsCompatLib certificate and private key do not match.' >&2
  exit 1
fi
python3 apps/app/aosp/sandboxed-play/fetch-gmscompat.py --aosp-root "$AOSP_ROOT"
python3 apps/app/aosp/seedvault/fetch-seedvault.py --aosp-root "$AOSP_ROOT"
cd "$AOSP_ROOT"
if [[ "$TARGET" = cuttlefish && -r /proc/sys/kernel/apparmor_restrict_unprivileged_userns ]] &&
    [[ "$(< /proc/sys/kernel/apparmor_restrict_unprivileged_userns)" = 1 ]]; then
  nsjail="$AOSP_ROOT/prebuilts/build-tools/linux-x86/bin/nsjail"
  test "$(realpath "$nsjail")" = "$nsjail"
  test "$(stat -c '%U:%G:%a' "$nsjail")" = root:root:755
  printf '%s  %s\n' 8882d74d4d7f02a26ec6c429fc7428bc6f00ee9bff61111dd84cb366c810bf12 "$nsjail" | sha256sum -c -
  apparmor_parser -r <<'PROFILE'
abi <abi/4.0>,
include <tunables/global>
profile alpha-aosp-nsjail /srv/aosp/prebuilts/build-tools/linux-x86/bin/nsjail flags=(unconfined) {
  userns,
}
PROFILE
  "$nsjail" -Mo -q -R / -- /usr/bin/true
fi
export GOGC=100 GOMEMLIMIT
export DIST_DIR="$AOSP_ROOT/out/dist"
set +u
source build/envsetup.sh
lunch "$LUNCH_TARGET"
targets=(target-files-package updatepackage)
if [[ "$TARGET" == cuttlefish ]]; then targets+=(hosttar); fi
m -j"$JOBS" "${targets[@]}" dist
if [[ "$TARGET" == cuttlefish ]]; then
  cp "$(get_build_var HOST_OUT)/cvd-host_package.tar.gz" "$DIST_DIR/"
fi
set -u
python3 /srv/alpha/apps/app/aosp/native-suite/verify_archived_apks.py --launcher-only \
  "$ANDROID_PRODUCT_OUT/system_ext/priv-app/Launcher3QuickStep/Launcher3QuickStep.apk"
apksigner=$(find /opt/alpha-android -name apksigner -type f)
test -x "$apksigner"
gms_expected=$(openssl x509 -in "$gms_key.x509.pem" -outform DER | sha256sum | cut -d' ' -f1)
gms_actual=$("$apksigner" verify --print-certs "$ANDROID_PRODUCT_OUT/system/app/GmsCompatLib/GmsCompatLib.apk" |
  awk '/^Signer #[0-9]+ certificate SHA-256 digest:/ { print $NF }')
if [[ -z "$gms_expected" || "$gms_expected" != "$gms_actual" ]]; then
  echo 'Installed GmsCompatLib signer differs from the certificate pinned in the framework.' >&2
  exit 1
fi
cd "$DIST_DIR"
shopt -s nullglob
images=("${LUNCH_TARGET%%-*}"-img-*.zip)
[[ "${#images[@]}" -eq 1 ]]
sha() { sha256sum "$1" | cut -d' ' -f1; }
storage -T "${images[0]}" "$prefix/$stem-img.zip"
host_sha=""
if [[ "$TARGET" == cuttlefish ]]; then
  host_sha=$(sha cvd-host_package.tar.gz)
  storage -T cvd-host_package.tar.gz "$prefix/cvd-host_package.tar.gz"
fi
jq -n --arg tag "$AOSP_TAG" --arg lunch "$LUNCH_TARGET" --arg sha "$(sha "${images[0]}")" \
  --argjson development "$DEVELOPMENT" --arg host "$host_sha" --arg source "$SOURCE_COMMIT" --arg inputs "$INPUTS_SHA256" --arg owner "$BUILD_OWNER" \
  '{aospTag:$tag,lunch:$lunch,development:$development,imageSha256:$sha,hostSha256:$host,sourceCommit:$source,inputsSha256:$inputs,owner:$owner}' \
  > "$stem-build-manifest.json"
storage -T "$stem-build-manifest.json" "$prefix/$stem-build-manifest.json"

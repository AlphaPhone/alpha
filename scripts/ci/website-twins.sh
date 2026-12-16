#!/usr/bin/env bash
set -euo pipefail

revision=6e5e70c78eed6001be49cedb25e77c8ff592a7af
if [[ ! -c /dev/kvm ]]; then
  echo "::error::The requested Android tour requires hardware virtualization."
  exit 1
fi
work=$(mktemp -d "$RUNNER_TEMP/alpha-twins.XXXXXXXX")
server=
granted=0
cleanup() {
  if [[ -n "$server" ]]; then
    kill "$server" 2>/dev/null || true
    wait "$server" || true
  fi
  if [[ $granted = 1 ]]; then sudo -n /usr/bin/setfacl -x "u:$UID" /dev/kvm; fi
  chmod -R u+w "$work"
  rm -rf "$work"
}
trap cleanup EXIT
twins="$work/twins"
mkdir "$work/home" "$twins"
isolated=(env -i "PATH=$PATH" "HOME=$work/home" GIT_CONFIG_NOSYSTEM=1 GIT_TERMINAL_PROMPT=0)
"${isolated[@]}" git init -q "$work/source"
"${isolated[@]}" git -C "$work/source" fetch --no-tags --depth=1 https://github.com/SlopDotCash/vibestack-emulators.git "$revision"
test "$("${isolated[@]}" git -C "$work/source" rev-parse FETCH_HEAD)" = "$revision"
"${isolated[@]}" git -C "$work/source" archive "$revision" | tar -xC "$twins"
"${isolated[@]}" pnpm --dir "$twins" install --frozen-lockfile --ignore-scripts --package-import-method=copy
"${isolated[@]}" pnpm --dir "$twins" gen
"${isolated[@]}" pnpm --dir "$twins" exec vibelang --noEmit -p tsconfig.json
chmod -R a-w "$twins"

"${isolated[@]}" PORT=0 node "$twins/qa/device.mjs" > "$work/session.json" &
server=$!
for _ in {1..60}; do
  [[ ! -s "$work/session.json" ]] || break
  kill -0 "$server"
  sleep 1
done
certificate=$("${isolated[@]}" node "$twins/qa/android.mjs" --certificate "$work/session.json")
pnpm android:twins "$certificate"
apk=apps/app/artifacts/website-twins/browser-debug.apk
test "$apk" -nt "$work/session.json"
if [[ ! -w /dev/kvm ]]; then
  test "$RUNNER_ENVIRONMENT" = github-hosted
  if [[ ! -x /usr/bin/setfacl ]]; then
    sudo -n apt-get update -qq
    sudo -n apt-get install -y acl
  fi
  acl=$(/usr/bin/getfacl -ncp /dev/kvm)
  if grep -q "^user:$UID:" <<< "$acl"; then exit 1; fi
  sudo -n /usr/bin/setfacl -m "u:$UID:rw" /dev/kvm
  granted=1
fi
[[ -r /dev/kvm && -w /dev/kvm ]]
"${isolated[@]}" "ANDROID_HOME=$ANDROID_HOME" "JAVA_HOME=$JAVA_HOME" \
  node "$twins/qa/android.mjs" link "$work/session.json" "$apk" ai.alphacompute.native.browser.twins/ai.alphacompute.nativeapp.browser.BrowserActivity
echo "Alpha searched and opened a result on all 17 website simulators on Android 35 at $revision." >> "$GITHUB_STEP_SUMMARY"

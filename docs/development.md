# Alpha developer guide

Alpha Phone is a pnpm monorepo on Node 26 (`.nvmrc`) built on VibeStack specifications (`spec/`),
VibeLang, React, Effect, and pinned `@elizaos/*` packages (`eliza.lock.json`, prepared at `.eliza`).
There is no Bun anywhere in the workspace (`pnpm no-bun`).

## Setup

1. Install Node 26 (matching `.nvmrc`) and pnpm (`packageManager` in `package.json`).
2. Install workspace dependencies and prepare the pinned upstream Eliza checkout:

```sh
pnpm install
pnpm eliza
```

`pnpm install` also registers the local `spec/lock.json` 3-way git merge driver (`merge.spec-lock` in `.gitattributes`) via `prepare` so parallel PRs editing disjoint specs merge cleanly. In a clone or worktree where `pnpm install` has not run yet, register it once with:

```sh
node scripts/merge-spec-lock.mjs --install
```

`eliza.lock.json` pins the reviewed upstream `elizaOS/eliza` `develop` commit. Never edit `.eliza`
directly; land shared changes upstream and advance the pin with `pnpm cli eliza-pin` (the newest
`develop` commit, or `--commit SHA`). It writes `eliza.lock.json`, runs `pnpm eliza` and regenerates
the third-party notices, which name the pinned commit; commit the lock and `apps/app/public/licenses/`
together. Nothing fails on stale notices: every APK build regenerates the ones it ships.

Alpha pins `5d83ada8add` with the upstream signing SDK, Inbox route
support, and planner runtime integration. The app typecheck and production agent build pass with
the native Find interface, `OWNER_TODOS`, and the existing Inbox action
restrictions.
[Signing SDK merge](https://github.com/elizaOS/eliza/pull/41636) ·
[Inbox route repair](https://github.com/elizaOS/eliza/pull/41775)

### Core verification commands

```sh
pnpm check                           # Quint models and Dafny proofs for spec/**
pnpm test                            # Unit and conformance tests
pnpm test:browser                    # Playwright/Vitest browser tests
pnpm lint                            # ESLint (--max-warnings 0) and Stylelint
pnpm no-bun                          # Enforce zero Bun usage across tracked files
pnpm verify                          # Full CI gate (no-bun, build, typecheck, test, browser, check, lint, analyze, selftest)
```

The Android foundation workflow can build a signed debug Core APK for a
device lab from the selected branch.

```sh
gh workflow run android.yml --ref codex/alpha-screen-integration -f flavor=core
```

The run records the checked-out commit and uploads `core-debug.apk` and its
build and audit evidence. It runs the Core, Android control and IPC JVM
tests. Installing the APK with the lab signer and replaying the live
Android controls are separate checks.

For stock-app Phone Use, use a disposable device with Core elected as
Assistant and its accessibility service enabled. Observe the foreground
app, open Ask Alpha, then submit the named command. Confirm that **Allow**
shows zero used steps before repeating the command. Check the new screen
or exact field on the device and stop the lease when finished. Use passive
screenshots or an in-process `UiAutomation` session with
`FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES`. Android 15's shell
`uiautomator dump` can stop the accessibility service during the check.
[Android UiAutomation flag](https://developer.android.com/reference/android/app/UiAutomation#FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) ·
[Android 15 shell implementation](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/cmds/uiautomator/library/testrunner-src/com/android/uiautomator/core/UiAutomationShellWrapper.java)

### Browser test runs

Run `pnpm test:browser` locally before finalising a PR. Production flag-off bundle checks run via:

```sh
pnpm --filter @repo/app android web
pnpm --filter @repo/app android audit
```

Mocks, fixtures, and developer surfaces require `ELIZA_DEV_ALLOW_TEST_MOCKS=1` (`__ALPHA_TEST_MOCKS__`).
Production web and APK builds always clear that flag and must pass `apps/app/scripts/android.ts audit`.

## Development

```sh
pnpm dev                             # Start workspace dev servers and VibeStack Studio
pnpm studio                          # Open VibeStack Studio alone
pnpm gen                             # Regenerate spec-derived modules under gen/
pnpm typecheck                       # VibeLang / TypeScript typecheck across the workspace
```

### Standalone Cloud (development)

`apps/cloud` packages Alpha Cloud from pinned `@elizaos/cloud` and `@elizaos/cloud-worker` with
Alpha's deployment profile in `packages/deployment`.

```sh
pnpm cloud check                     # Build @repo/cloud, then check its profiles, registration and route table (no network)
pnpm --filter @repo/app dev          # The app over a local eliza cloud (apps/app/README.md)
```

`pnpm cloud <command>` is the operator's command line; with no command it prints its usage. The
staging and production procedure is the "Alpha Cloud" section of the [README](../README.md#alpha-cloud),
and the rules it follows are [spec/cloud/](../spec/cloud/index.md).

## Android builds

There is one Android product and flavor: `launcher` (`ai.alphacompute.alphaphone`), with the
Node.js resident runtime (`libeliza_node.so`) and on-device speech (`libelizainference.so`,
`libparadeevoicejni.so`, and verified ASR/TTS models from `.eliza/packages/os/android/local-inference`)
always packaged.

### Required local toolchain

- **JDK 21** (`JAVA_HOME`)
- **Android SDK** (`ANDROID_HOME` / `ANDROID_SDK_ROOT`): `platforms;android-36`, `build-tools;36.0.0`, `platform-tools`
- **Pinned NDK & CMake**: `ndk;28.2.13676358`, `cmake;3.22.1`
- **Pinned Eliza checkout**: `pnpm eliza`

Check every local prerequisite before building:

```sh
pnpm --filter @repo/app android inputs
```

### Building and verifying APKs

```sh
pnpm --filter @repo/app android build              # Debug + instrumentation APKs
pnpm --filter @repo/app android build --release    # Debug, instrumentation, and release APKs + mapping + SBOM
pnpm --filter @repo/app android build --view-tasks # The launcher that opens each app in its own Android task
pnpm --filter @repo/app android verify             # Verify APKs and write apps/app/artifacts/apk-manifest.json
```

Omitting `--release` builds debug and instrumentation APKs only; release validation and CI always
include `--release`. Instrumentation APKs are test artifacts, not a second distribution.

### Iterate on a phone without an APK

```sh
pnpm cli device logs [--lines N]         # logcat of Alpha's process and the tail of the agent's log
pnpm cli device console [--seconds N]    # the page's console, exceptions and WebView log as they come
pnpm cli device eval 'document.title'    # evaluate in the page; top-level await works
pnpm cli device shot [--out FILE]        # a screenshot of the phone
pnpm cli device reload                   # reload the page
pnpm cli device web [--watch] [--clear]  # build the page, push it to a debug Alpha, reload it
pnpm cli device serve [--clear]          # serve the page to a debug Alpha from Vite, with hot replacement
pnpm cli device agent [--clear]          # build the agent pack, push it to a debug Alpha, restart Alpha
```

Each takes `--serial SERIAL` (default: the one ready device) and `--json`. `console`, `eval` and
`reload` go through the WebView's DevTools socket, which a debug Alpha or a userdebug phone offers.
`logs`, `web`, `serve` and `agent` read and write Alpha's files as root (`su 0`), so they need a
phone that grants it, such as a userdebug image or a rooted Pixel.
`web`, `serve` and `agent` refuse unless the installed Alpha is a debug build: build one with
`ELIZAOS_VERSION_CODE=<above the installed> pnpm --filter @repo/app android build`, sign
`apps/app/artifacts/launcher-debug.apk` with the key the phone's Alpha is signed with, and
`adb install -r` it. The debug build serves Home's page from `files/alpha-dev-web` at its usual
`https://localhost` origin, and starts the agent from `files/alpha-dev-agent` with the APK's checked
Node and workflow worker, each only while it is newer than the install, so an install always wins
over an earlier push; `--clear` goes back to the APK's own. `serve` starts Vite in `android` mode on
port 5180 and, once it answers, pushes the APK's own Capacitor configuration with `server.url` set to
`http://localhost:5180` to `files/alpha-dev-server`, forwards the port with `adb reverse` and restarts
Alpha. Until Ctrl-C each saved change reaches the phone's page by hot replacement, with the phone's
own agent and plugins; the page keeps loading from that address until `serve --clear`. Its
origin is the server's, so the page starts with empty local storage. The Ask Alpha voice overlay keeps
the APK's page. Only the zero-cloud local runner (local AI, signed out of Alpha Cloud) takes a pushed
agent: signed in, eliza's `AgentService` starts the APK's, and `device agent` says which one runs.
The runner reads the agent's host, character and policy and its workflow worker from the APK, so
`device agent` refuses a pack that changes any of them: that needs an APK. The release build has no
such loader. The launcher sets Capacitor's `DisableDeploy` (`capacitor.config.ts`), and the suite
apps set it in `suite/suite-app/src/main/res/xml/config.xml`, so a page cannot persist another page
to be served; `android verify` fails a launcher APK without the setting and a release APK with the
loader.

### QA the agent and the phone

```sh
pnpm cli qa run [--area A | --only ID]   # the QA matrix over the real agent and model, with a fake phone on this machine
pnpm cli qa device [--area A | --only ID] # type cases into Ask Alpha on a dedicated test phone
pnpm cli qa tasks                        # walk the launcher that opens each app in its own task on the phone
pnpm cli qa lint                         # check the matrix against the operations, actions and keys a run can see
pnpm cli qa coverage                     # each line of the owner's QA list, its cases and their latest local and device results
pnpm cli qa surface                      # hold the matrix against surface.json, the accounting of what a walk must show
```

The matrix is `packages/cli/src/commands/qa/matrix/*.json`, one file per area. A case names a prompt,
the view it starts on, the case it follows (`after`) and what must hold: views, operations, actions,
the card, the reply and the state. Use `qa run` for a simulated phone. Each conversation starts
with fresh fixtures. Some cases require a live provider and are skipped locally.
In `qa coverage`, a passing case with unmet setup remains open until the
fixture is verified. A whole line requires judged passes for every case in
the same environment.

`qa device` can change real data, including in prerequisite turns. Choose a dedicated test phone
and test accounts. Check the selected cases and their prerequisites before running them. The runner
does not approve review cards. It stops for a pending review or a nonempty composer, and only
clears its own unchanged withheld prompt. It attempts to restore selected phone settings. A
creation may have no matching delete, and a later delete may require an owner's approval.
Review `attempts`, `sideEffects` and `settings` in `report.json` after each run. A missing turn record
leaves its effects unknown. When reusing `--out` for the same device, `results` retains the latest
score for each selected case. The attempt and effect lists cover the latest run.

`packages/cli/src/commands/qa/surface.json` lists every button,
field, flow, state, question and CRUD operation of each area, with the cases and journeys that walk
it. `qa surface` prints what has no case, the CRUD operations no case covers and the creates no
delete follows, and fails on a name that points at nothing or a case that no capability claims.

### Native JVM unit tests (Robolectric)

The native suite, Core and launcher use Android APIs 29, 34, 35 and 36. CI preloads these Robolectric frameworks from either Maven Central mirror and verifies each SHA-256 before running tests. The same step works locally.

```sh
bash scripts/ci/prepare-robolectric-android.sh "${HOME}/.m2/repository"
(cd apps/app/android && ./gradlew --no-daemon :app:testLauncherDebugUnitTest)
```

### Carrier activation details

Carrier setup reads actual device IMEIs independently of SIM activation when Android permits access,
shows per-field denial or unavailable states, and clears values on leaving or backgrounding.
Identifier reads require an explicit foreground, unlocked action and never enter routine snapshots
or agent context.

## Device and image tooling

Alpha's AOSP image staging, OTA compatibility checks, key management, and release ledger commands
are exposed through `@repo/app`:

```sh
pnpm --filter @repo/app aosp stage --target pixel10a [--purpose release|qualification] ...
pnpm --filter @repo/app aosp ota check|apply|status|fallback|stock-archive|verify-stock|retain-known-good ...
pnpm --filter @repo/app aosp verify --target pixel10a|cuttlefish --serial SERIAL --user 0 --expected FILE
pnpm --filter @repo/app aosp os --ledger FILE stage|pass|enable|check|start|interrupt|resume|finish|retain-known-good|fallback|drill
pnpm --filter @repo/app release channel|candidate|mirror|plan|sign|publish|custody ...
```

Host JVM checks for AOSP Fresh Presets (including the `OverlayManager` `RuntimeException` fallback):

```sh
python3 apps/app/aosp/branding/provision/test_fresh_presets.py
```

### Check the update channels and a phone

```sh
pnpm cli ota doctor                      # the repository's channel addresses, signer records and release workflows agree
pnpm cli ota verify-channel [--download] # what the public launcher and OS channels serve now, read as a phone reads them
pnpm cli ota device [--serial SERIAL]    # whether a connected phone can take what the channels serve; reads only
pnpm cli ota emulator-e2e --avd NAME --v1-apk OLD --v2-apk NEW [--mode silent|background|prompt|negative]
```

`ota device` reads the installed APK manifest to distinguish Launcher from Headless Core.
The two can share an application ID and signing certificate. The command requires
a release for the installed variant and reports `unknown-variant` or
`no-compatible-variant` when it cannot identify one. A Core offer covers Core
alone. Verify each companion app separately. If Android has not granted Core
self-update permission, the report warns that silent installation is unverified.

`ota device` reports `other-signer` when the keys differ. Current launchers also show
the mismatch in Alpha Settings → General. Check how Android classifies `ai.alphacompute.alphaphone` before replacing it.
Set `ANDROID_SERIAL` to the connected Pixel's serial from `adb devices -l`. These commands
list matching system and user-installed packages for Android user 0. Look for the exact name.

```sh
adb -s "$ANDROID_SERIAL" shell pm list packages -s --user 0 ai.alphacompute.alphaphone
adb -s "$ANDROID_SERIAL" shell pm list packages -3 --user 0 ai.alphacompute.alphaphone
```

- **User-installed Alpha (`-3`).** Back up the Alpha data you need. Uninstalling Alpha
  clears its app data. Android shares the package signer across users. On a phone with
  multiple users or work profiles, back up each affected profile and obtain its owner's
  approval before removing the development package from all of them. Download the production APK
  from a [numbered GitHub release](https://github.com/AlphaPhone/alpha/releases). Match its
  SHA-256 to `apk.sha256` in that release's `alpha-release-bundle.json` and the signer
  reported by `apksigner verify --print-certs "$APK"` to `signerSha256` in
  [Alpha's release signer record](../apps/app/aosp/signing/release-signer.json). Then remove
  the development package. On a single-user QA Pixel, an ordinary `adb -s "$ANDROID_SERIAL" install --no-incremental --user 0 "$APK"`
  provisions the APK. Leave the installer identity to Android.
- **System Alpha (`-s`).** An update to a preinstalled Alpha can also live under
  `/data/app`. Removing that update restores the image's copy. If the image supplies
  the development signer, use the [signed Pixel factory image](#cut-a-pixel-release-from-github)
  and follow the backup and flashing steps.

For a newly provisioned user-installed Alpha, choose **Alpha Phone** in Android's
**Default home app** settings and enable **Allow from this source** under
**Install unknown apps → Alpha Phone**. When a newer production release is available,
let Alpha install it and confirm Android's **Update** prompt. You can start this update
from **Alpha Settings → General**. Use Android's package list to check which app installed the update.

```sh
adb -s "$ANDROID_SERIAL" shell pm list packages -i --user 0 ai.alphacompute.alphaphone
```

The launcher row should show `installer=ai.alphacompute.alphaphone`. On the QA Pixel,
this confirmed update took the public v1427 APK to v1444. Use the *next* strictly
newer release to test unattended installation. A Pixel already on production v1174
can take its first ordinary update directly from Alpha Settings.

On older Alpha images with `os_update_enabled = false`, the system updater
reads no OS channel. The device check fails with `updater-disabled` or, if
the package is absent, `no-updater`. See the
[OS enrollment procedure](#os-updater-enrollment-on-gcp).

To verify an unattended launcher update on a physical Pixel, use the workstation
that has the phone on ADB. Capture a baseline before the next launcher release installs.
Keep the receipts private.

If this checkout sends the release command to a remote builder or lacks local project dependencies, use the
[portable USB verifier and download checksum](https://github.com/AlphaPhone/alpha/issues/889#issuecomment-7442001631)
on the workstation with the phone. It needs Node 26 and Android Platform Tools.
The archive includes the commands for both captures and the reboot check.
On a workstation that runs the project's release command locally, use the commands below.

```sh
evidence=$(mktemp -d)
pnpm -C apps/app release readback --serial "$ANDROID_SERIAL" --unattended --record "$evidence/before.json"
```

Leave the phone on unmetered Wi-Fi and use Home normally. Leave the Update
control untouched. Once the installed version advances, collect Android's
completed installer session on the same phone and Android user before rebooting.
For a reboot check, use the [physical operator procedure](https://github.com/AlphaPhone/alpha/issues/889#issuecomment-7442001631)
from this point. It captures a boot ID immediately before and after each observation.

```sh
pnpm -C apps/app release readback --serial "$ANDROID_SERIAL" --unattended \
  --before "$evidence/before.json" --record "$evidence/after.json"
jq -e '.observed.installerWindow.deviceClass == "Device" and .passed == true
  and .unattended.method == "Automatic" and .unattended.confirmation == "WithoutConfirmation"
  and .unattended.requireUserAction == "NOT_REQUIRED"' "$evidence/after.json"
```

The second receipt checks the signed public APK and the install session's
record of an automatic Alpha request with zero user confirmation. After a normal
reboot, the physical verifier checks that the boot ID changed on the same device
and Android user. It compares the original installation UID and time, installed
version, APK digest, signer and Home role. Keep all receipts and boot IDs private.
The [physical recovery procedure](#os-updater-enrollment-on-gcp) covers system updates.

`emulator-e2e` needs two debuggable builds signed with one key, the newer with the higher version
code; it serves them from a local HTTPS channel and checks four paths on an emulator: a silent
update in front, a screen-off worker that resumes a broken download and updates, a worker that
only caches where Alpha does not own its install record and what Android then does in front, and
the refusal of a wrong digest and of a withdrawn manifest. A scenario that fails keeps the
emulator's log and prints where. It shows the updater's behaviour on that emulator and those
builds, not a release-signed update on a phone.

### Cut a Pixel release from GitHub

To cut a routine release, merge the reviewed change into `main`. When CI and the
Android checks pass for that commit, GitHub builds, signs, and publishes the launcher
automatically. Follow the [launcher release runs](https://github.com/AlphaPhone/alpha/actions/workflows/release.yml)
for its version. Before recording the release, the workflow checks the anonymous APK,
the exact public manifest, GitHub’s retained digests and the release floor. It retries
the APK download on HTTP 404, 429 and 5xx responses. Recording the publication
starts [the Pixel workflow](../.github/workflows/release-pixel.yml) after fleet enrollment.
The automatic Pixel release sets `native_ui=false` and embeds the integrated
Alpha launcher as Home. Its Home screen shows only built-in Alpha tiles over the
Alpha wallpaper. Pixel uses the compact dark Alpha Keyboard. The suite workflow
only produces internal artifacts, and native UI is restricted to private qualification.
A manual production dispatch must use the same launcher as the public update.
Pixel admission checks that the public launcher channel still names that APK and records the build input. The next launcher can
then publish while GCP builds and signs each admitted Pixel 10a image in turn. Each signed
production image queues [the OS publication](../.github/workflows/release-os-ota-publish.yml),
which publishes the signed OTA to the production OS channel and opens the versioned downloads. The
image must carry the enabled updater for the reviewed production channel. The compile and signing machines are created
for the run and deleted afterwards. Compute Engine also enforces a shutdown deadline with
automatic deletion if the runner disappears. Before requesting a compiler, the build job
logs its unique instance name and records an owner ID for that job attempt. On cancellation,
cleanup waits for the request to become visible and checks the instance's `alpha-build-owner`
metadata before deleting it. If cleanup cannot confirm the outcome, use the logged instance
name and owner ID to check the zone operation and the instance in `us-east1-b`.

If `queue-pixel` fails, open the successful `publish` or `reconcile` job and find
the upload step that finalized `pixel-launcher-<N>.zip`. Its artifact ID and SHA-256
identify the archive. Use that **N** as `PUBLISH_ATTEMPT` and its workflow run ID as
`PUBLISH_RUN`. GitHub can copy a successful job into a later attempt when only the
waiter reruns. The copy retains the original upload log and archive name.

Look in [Pixel workflow runs](https://github.com/AlphaPhone/alpha/actions/workflows/release-pixel.yml)
for `Pixel 10a release for launcher publication <PUBLISH_RUN>.<PUBLISH_ATTEMPT>`.
Follow that child's `admit` and build jobs. On a launcher controller containing the
archive-based waiter, retrying just `queue-pixel` resumes the matching child or
dispatches it if absent. An older controller still runs its original waiter on retry.
For an older controller with an existing admitted child, follow that child through
publication. If no child exists, use the manual dispatch below with the archive's
attempt. [Queue recovery history](https://github.com/AlphaPhone/alpha/issues/2148)

If Pixel admission reports `No successful main push CI after the launcher has the
controller's Pixel inputs`, the launcher can already be public. Read its recorded
publication or reconciled ledger, then find a successful main push with the same
protected Pixel inputs as the current controller. Check for an existing Pixel
run for this publication. If one still needs to start, dispatch from current
`main` using the run and attempt that produced the published launcher receipt.
A rerun of an old job keeps its original controller commit.

```sh
gh workflow run release-pixel.yml --repo AlphaPhone/alpha --ref main \
  -f publish_run="$PUBLISH_RUN" -f publish_attempt="$PUBLISH_ATTEMPT"
```

To check what a phone can download, run
`pnpm cli ota verify-channel --kind all --download --json`. Compare the
reported OS build and signing identity with the production release ledger.
The versioned release stays a draft while the Pixel assets are outstanding.
GitHub’s [Latest release](https://github.com/AlphaPhone/alpha/releases/latest) is the entry point for new Pixel installations.
During the [Pixel installation hold](https://github.com/AlphaPhone/alpha/releases/tag/pixel-installation-notice-20261211), it serves a notice with no phone image.
The publisher checks the signed updater, its enrollment, and the keyboard and gesture defaults before selecting a bundle, including when GitHub already marks it Latest. Replaying an archived release preserves the notice. If GitHub has reselected that archived image, the publisher restores the existing notice.
Installed phones continue to use their stable channel URLs.

**Set up the GCP project once.** The administrator needs Compute Engine, service enablement,
service-account and workload identity administration, project and artifact-bucket IAM, and
network provisioning access in `alpha-aosp-lab-20261024` (project number `484320254111`).
Use a project-authorized Google session and Terraform Application Default Credentials.
For a new release administrator session, use `gcloud auth application-default login --disable-quota-project`.
Terraform reads the administrator's email for Compute quota
requests. A quota-project override on Google's identity endpoint can leave that
contact empty and cause Google to reject the increase. Runtime authentication uses
GitHub OIDC. The protected GitHub `release` environment holds the existing five
launcher and OS secrets and three secrets for the APKs inside Android system modules.
The Pixel dispatch forwards all eight names to the compute workflow and the pinned
signer reads them in the release environment. A normal release needs no key setup.

For module-key recovery only, the release administrator uses the generation-pinned,
GCP KMS-wrapped backup and read-only verification procedure in the
[module key handoff](https://github.com/AlphaPhone/alpha/issues/661#issuecomment-7458547170).
`ALPHA_OS_MODULE_KEYS_PART1_B64` and `ALPHA_OS_MODULE_KEYS_PART2_B64` hold
separately base64-encoded byte chunks of one gzip-compressed tar archive. It contains
exactly one encrypted PKCS#8 DER file named `<role>.pk8.enc` for each of the 14
additional module APK certificates. The independent `ALPHA_OS_MODULE_KEYS_PASSPHRASE`
opens them in memory on the signer. Keep all private material out of logs, Terraform,
service-account files, VM metadata and host images. Run the [custody proof](../.github/workflows/release-custody-proof.yml)
on the reviewed main commit after recovery. Its receipt must show 26 matching key pairs
with distinct public keys. It exposes only public fingerprints.

1. Apply the release [Terraform module](../infra/pixel-release/main.tf) from either
   computer using the existing private, versioned bucket `alpha-aosp-lab-20261024-pixel-tfstate`.
   The default Terraform workspace stores shared state under `alpha/pixel-release`. After initialization, check
   that the state lists the release network and service accounts. Review the plan before
   applying it. The module configures the APIs, the private release network, a separate
   bake network whose only way out is Cloud NAT, OS Login over IAP, main-workflow identity
   federation and dedicated Google identities. The builder can read delivered APKs and
   create build artifacts. The signer can read those artifacts and create private signed
   releases. The release machines have no public address and no route out. The compiler
   receives no signing secrets. The bake identity answers only to the main
   [host workflow](../.github/workflows/pixel-host.yml) in the main-only, secret-free `pixel-build`
   environment. It creates VMs without a service account and rotates `alpha-pixel-builder-*`
   images. The signer dispatcher authenticates only the full revision of the
   [private signer workflow](../.github/workflows/pixel-sign.yml) enrolled in Terraform.
   It can boot the corresponding owner-created `alpha-pixel-signer-*` image. Set the optional Terraform variable
   `qa_readers` to named Google users or groups responsible for voice and physical QA.
   It grants read-by-name access to the delivered APK and signed physical artifacts.
   A reviewer with the receipt can use `gcloud storage cp 'gs://BUCKET/OBJECT#GENERATION' FILE`
   and compare the downloaded file against the receipt SHA-256.
2. Prepare a private, reviewed **input snapshot** in the Alpha project whenever the Pixel
   source lock (`sourceLock` in `apps/app/aosp/pixel10a-release.json`) moves. Record the
   new lock, snapshot name and ID, OTA tools' SHA-256 and Ubuntu coordinates in the reviewed
   [host inputs](../infra/pixel-release/image/inputs.json). Use an Ubuntu
   24.04 amd64 image name and ID from `ubuntu-os-cloud`. This is the one step a person
   takes. The bake mounts the whole disk device directly. Use an ext4 filesystem starting
   at byte zero on a dedicated data disk, with `aosp/` and `otatools.zip` at its root. The
   source tree includes the pinned manifest Git repositories, exact project list and local
   manifests, stock vendor inventory and declared overrides. Start from a clean source-only
   checkout with self-contained Git objects and links, with neither build output nor a
   previous `vendor/alphaphone` stage. Keep personal home directories, SSH keys, Git
   credentials and other project data out of this disk. The source lock checks the required
   Soong patch. Build and review the host OTA tools from the admitted source, then record
   the archive's SHA-256 independently. Build the host tools in a disposable second copy of the
   admitted AOSP checkout. Apply [the verified-boot image staging patch](../infra/pixel-release/image/vbmeta-regular-images.patch)
   in `build/make`. For the current tools, rebuild `add_img_to_target_files`, `build_image`,
   `merge_target_files`, `ota_from_target_files` and `sign_target_files_apks` with Soong.
   Each embeds the patched Python module. Replace those five binaries and the loose
   `releasetools/verity_utils.py` in a copy of the previous archive. Verify the complete
   member list, permissions and uncompressed hashes against the operator receipt. The other
   484 entries retain their previous contents. Authorized operators can fetch the rebuild
   commands, archive coordinates and per-file hashes on either computer by running

   ```bash
   gcloud storage cp 'gs://alpha-aosp-lab-20261024-pixel-tfstate/handoff/otatools/618c6cf0cc31d7bbf6b0fa530583474b39e8439a1a14fe756152243b3aea24dc/operator-11d4e6c45f6803251d1fdf77b1cc8ecfe57fd549dd7f8f6c5ed66b377655c92f.zip#1796567549170915' pixel-host-tools-operator.zip
   printf '%s  pixel-host-tools-operator.zip\n' '11d4e6c45f6803251d1fdf77b1cc8ecfe57fd549dd7f8f6c5ed66b377655c92f' | sha256sum -c -
   unzip -p pixel-host-tools-operator.zip operator.json
   ```

   Keep the device checkout on the input snapshot at its admitted revision.
   The patch stages regular partition images for Android's
   verified-boot digest calculation. It preserves the precedence of `IMAGES` over `RADIO` and
   `PREBUILT_IMAGES`, and allows the signing job to keep its temporary filesystems mounted with
   `nosymfollow`. Check the digest against `META/vbmeta_digest.txt` in the original target files
   and run the complete signing and packaging rehearsal with disposable keys before enrolling
   the rebuilt archive. It must unpack `bin/sign_target_files_apks`,
   `bin/ota_from_target_files` and `bin/img_from_target_files` with their supporting tools.
   Recover `.repo/manifest.xml` and `.repo/local_manifests/alpha-pins.xml` from the
   admitted source archive or a read-only clone of the retained builder's source tree.
   The lock records the external projects as well as the AOSP projects. Its sorted
   paths, one per line with a trailing newline, can reproduce `.repo/project.list`.
   Check the three configuration files against `manifest.configuration` in
   `.eliza/packages/os/aosp/sources/pixel10a-stallion.json` before copying the source
   into the input disk. The bake verifies the complete locked inventory.

**Host images bake themselves.** [The host workflow](../.github/workflows/pixel-host.yml)
runs on every `main` push that touches an input of the image (`eliza.lock.json`,
`pnpm-lock.yaml`, `package.json`, `.nvmrc`, the release descriptor, the selected physical source patches, the
[bake recipe](../infra/pixel-release/image/bake.sh) or
[guest preparation](../.github/actions/pixel-vm/guest.sh)), and the Pixel release workflow
calls it again for each run's admitted product and `main` controller before allocating a
builder. It hashes everything the image holds into a key: the Ubuntu image, input snapshot
and OTA tools, the source lock, the eliza commit, Node and pnpm, the recipe, guest
preparation and the pnpm lockfiles of both commits. The compiler image is `alpha-pixel-builder-` followed by
the key's first 40 hex digits, and its description ends with the whole key. A `READY`
image with that key is reused; otherwise a bake VM on the bake network clones the input
snapshot read-only, installs the toolchain, builds `/srv/eliza` at the pin, fills the pnpm
store for both lockfiles, verifies the snapshot against the SDK's physical-source lock, and
proves an offline `guest.sh prepare` for each commit. The first compiler takes its
[host inputs](../infra/pixel-release/image/inputs.json) from the main controller commit.
Each independent signer takes those inputs from its exact enrolled signer commit.
Later compilers retain the matching compiler family’s snapshot,
OTA tools and recorded Ubuntu image. A new physical lock uses its reviewed inputs. A dispatch with
all five explicit coordinates can exercise a new input set before its reviewed promotion. The builder checks the image's numeric ID before and after allocation. The signer
compares that ID with the resolved compiler image and verifies its own distinct boot image ID.
It accepts the authenticated target files and runs preinstalled signer software. It checks
the packaged launcher, target files and signing policy before receiving any key bytes. Only one bake runs at a time; a bake keeps the three newest family
images and any made in the last two days, and deletes older ones. Regular builds use a
64-vCPU N2 high-memory VM with a 1,500 GB disk. Signing uses a separate 32-vCPU VM with a
fresh disk from the independently enrolled signer image. Each image bake uses an 8-vCPU N2 high-memory
VM with a 1,500 GB disk and a temporary copy of the input disk. Release and bake VMs can run
concurrently. The module retains a global quota preference of 128 vCPUs, budgeting 64 for a
release and 32 each for the compiler and owner signer bakes to leave capacity for shared work.
The `us-east1` SSD quota accounts for the three boot disks and both input copies.

On the Linux computer holding the source, set `INPUT_ROOT` to the mount point of
the prepared ext4 disk and run this from the reviewed Alpha checkout. The first
comparison checks that every locked path appears in the project list. The second
checks the exact bytes of the project list and both manifest files. Use the SHA-256
of the independently reviewed OTA tools as `OTATOOLS_SHA256`.

```bash
(
  set -euo pipefail
  lock=$(realpath .eliza/packages/os/aosp/sources/pixel10a-stallion.json)
  cd "${INPUT_ROOT:?}/aosp"
  jq -r '.projects[].path' "$lock" | LC_ALL=C sort | cmp - .repo/project.list
  jq -r '.manifest.configuration[] | "\(.sha256)  \(.path)"' "$lock" |
    sha256sum --check --strict
  cd ..
  printf '%s  otatools.zip\n' "${OTATOOLS_SHA256:?}" | sha256sum --check --strict
)
```

Once the source-only disk is in the Alpha project and unmounted, snapshot it and
retain its exact ID for the bake. `SOURCE_DISK` and `SOURCE_ZONE` identify that
disk. Choose an unused `SOURCE_SNAPSHOT` name. [Google Cloud snapshot command](https://docs.cloud.google.com/sdk/gcloud/reference/compute/snapshots/create)

```bash
gcloud compute snapshots create "$SOURCE_SNAPSHOT" --project=alpha-aosp-lab-20261024 \
  --source-disk="$SOURCE_DISK" --source-disk-zone="$SOURCE_ZONE" --storage-location=us-east1
SOURCE_SNAPSHOT_ID=$(gcloud compute snapshots describe "$SOURCE_SNAPSHOT" \
  --project=alpha-aosp-lab-20261024 --format='value(id)')
ubuntu=$(gcloud compute images describe-from-family ubuntu-2404-lts-amd64 \
  --project=ubuntu-os-cloud --format=json)
gh workflow run pixel-host.yml --repo AlphaPhone/alpha --ref main \
  -f snapshot="$SOURCE_SNAPSHOT" -f snapshot_id="$SOURCE_SNAPSHOT_ID" \
  -f otatools_sha256="$OTATOOLS_SHA256" \
  -f ubuntu_image="$(jq -er .name <<< "$ubuntu")" -f ubuntu_image_id="$(jq -er .id <<< "$ubuntu")"
```

Apply the module with:

```bash
export TF_WORKSPACE=default
unset GOOGLE_CLOUD_QUOTA_PROJECT
terraform -chdir=infra/pixel-release init -reconfigure -backend-config=bucket=alpha-aosp-lab-20261024-pixel-tfstate
terraform -chdir=infra/pixel-release state list
terraform -chdir=infra/pixel-release plan -out=pixel.tfplan
terraform -chdir=infra/pixel-release apply pixel.tfplan
```

**Enroll the signer once, and again when its trusted signing software or hardware policy changes.**
Read the full `AlphaPhone/alpha/.github/workflows/pixel-sign.yml@` revision from the
[production compute workflow](../.github/workflows/pixel-compute.yml). Set `SIGNER_COMMIT` to that
40-character revision. From a separate clean checkout at that revision, using the
operator's Google account and the reviewed bake subnet, run:

```bash
bash infra/pixel-release/image/bake.sh bake-signer "$SIGNER_COMMIT"
```

The command creates a fresh `alpha-owner-signer-bake-*` worker and disks outside the compiler identity’s permissions. It uses the Ubuntu image and source snapshot pinned in the signer revision,
installs the signer checkout offline, and checks the resulting GCE image's
`sourceDiskId` against the owner worker. Keep the reported image ID and link with
the operator's bake log and reviewed Terraform plan. In the main-only GitHub
`release` environment, set `PIXEL_SIGNER_IMAGE` to the reported `selfLink` and
`PIXEL_SIGNER_IMAGE_ID` to the reported decimal `id`. Routine product SDK and
compiler image changes keep using this signer. A change to the signer's trusted workflow,
software or hardware policy requires a new owner bake and a reviewed identity binding.

**Retire runs from before the mandatory OS updater.** GitHub assigns a run number
within each workflow and keeps it when a run or individual job is retried. Both
direct and reusable jobs receive the original caller’s number in their signed
identity. The [Pixel module](../infra/pixel-release/main.tf) records the last
ineligible number for each controller. Subsequent OS versions reuse those
workflows and floors. [GitHub Actions contexts](https://docs.github.com/en/actions/reference/workflows-and-actions/contexts)

For the one-time switch, pause the Pixel producer, direct host bake, standalone
OS signer and OS publisher by workflow ID. Confirm each reports
`disabled_manually`. Check waiting, queued and running attempts as well as
workers holding a Pixel guest service account. Cancel outstanding OS jobs,
finish worker cleanup and allow existing credentials to expire. Record the
latest run number across **all** refs for each ID and match it to
`last_ota_run` in the reviewed plan. A new run since review requires an
updated floor. The launcher release can continue throughout. [GitHub rerun rules](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/re-run-workflows-and-jobs)

The plan's `pilot_cutoff` output contains the current and proposed
conditions for the separately administered app release provider. Compare its
live condition to `current`, apply `required` to that provider alone, then
read back exact equality. The additional predicate covers the standalone OS
signer. The three app and launcher workflow paths keep their existing access.
Apply the reviewed Pixel provider conditions and new signer binding, and verify
the owner-baked signer image and ID. Keep the OS workflows paused until each
readback matches. A fresh historical-pair request uses the same enrolled signer
with its two original archives. A fresh regular request must pass compiled
updater verification. After confirming the reviewed controllers are on main,
resume those four workflows and use fresh runs. Previous successful attempts
remain available for verifying receipts.

**Recover an interrupted image bake.** Compiler workers use `alpha-pixel-bake-RUN-ATTEMPT`. Owner signer workers use
`alpha-owner-signer-bake-RUN-ATTEMPT`. Both remove the VM and input disk when the bake ends.
If its runner is lost, the VM expires after 12 hours. Compute Engine retains a
disk attached read-only when its VM disappears. After confirming the originating
run has ended, set `BAKE_INSTANCE` from its log and `SOURCE_SNAPSHOT_ID` from its plan,
and run the following. It removes only the matching, unattached clone after the VM is
gone. Repeating it on an already-cleaned bake succeeds.

```bash
(
  set -euo pipefail
  [[ "$BAKE_INSTANCE" =~ ^alpha-(pixel-bake|owner-signer-bake)-([1-9][0-9]*-[1-9][0-9]*)$ ]]
  token=${BASH_REMATCH[2]}
  [[ "$SOURCE_SNAPSHOT_ID" =~ ^[1-9][0-9]*$ ]]
  clone="$BAKE_INSTANCE-input"
  scope=(--project=alpha-aosp-lab-20261024 --zones=us-east1-b)
  gcloud compute instances list "${scope[@]}" --filter="name=$BAKE_INSTANCE" --format=json |
    jq -e 'length == 0' >/dev/null
  disks=$(gcloud compute disks list "${scope[@]}" --filter="name=$clone" --format=json)
  if ! jq -e 'length == 0' <<< "$disks" >/dev/null; then
    jq -e --arg name "$clone" --arg token "$token" --arg id "$SOURCE_SNAPSHOT_ID" \
      'length == 1 and (.[0] | .name == $name and .labels["alpha-pixel-bake"] == $token
        and .sourceSnapshotId == $id and ((.users // []) | length == 0))' <<< "$disks" >/dev/null
    gcloud compute disks delete "$clone" --project=alpha-aosp-lab-20261024 --zone=us-east1-b --quiet
  fi
)
```

The Pixel project has separate build, signing and publication identities from
[the GCP bootstrap](https://github.com/AlphaPhone/alpha/issues/672). On a handoff
workstation, run `terraform plan` against the existing backend to see outstanding
changes. The publisher's GitHub identity is restricted to the main OS publication
workflow in the protected `release` environment. It reads the delivered APK,
signed OTA, fastboot image, public AVB key and signed release record. Its separate
history grant permits creating and reading JSON receipts under
`pixel-stable-publications/v1/` in the private artifact bucket. Each receipt binds
a stable publication to its predecessor and lets an interrupted run resume.

**For each release**, promote the reviewed source to `main` and use the
[launcher release procedure](../CONTRIBUTING.md#releasing).
Land changes to release workflows on the repository's default branch, `develop`,
before promoting them to `main`. GitHub can reject creation or publication
of a release targeting a commit that changes workflows relative to the default
branch. The built-in Actions token cannot receive the extra permission that
GitHub requires in that case. [GitHub release API](https://docs.github.com/en/rest/releases/releases#create-a-release)

1. The release push reserves the version. On a successful main-push CI run,
   the release workflow opens or resumes the private `alpha-v<version>` draft
   at that push's commit and queues protected `prepare`, which builds the
   unsigned APK and its signing plan. It queues `deliver` for that plan, which
   signs the APK and stores it privately. A newer main commit has its own
   reservation.
2. The same run's `publish` job uploads that exact APK to the stable channel,
   checks its anonymous download and only then moves the manifest phones read.
   It reads the manifest back and records the floor. Phones on v1174 take this
   launcher once through **Settings → General → Install update**. Subsequent
   releases can install in the background when the phone has silent-update
   authority and meets the [device conditions](../spec/app/update/index.md).
   [Wireless update handoff](https://github.com/AlphaPhone/alpha/issues/889)
3. Before the first fleet enrollment on `main`, `queue-pixel` reports the OS hold
   and leaves the signed launcher available. It still checks any Pixel run already
   requested for that publication. After the first enrollment, each new launcher
   publication starts **release-pixel**, even if the enrollment file was later
   removed. Missing or invalid enrollment then fails admission. The job verifies the publication,
   current stable manifest, private receipt, and candidate ancestry, then runs
   **build** on the enrolled image. A longer build continues in **finish-build**
   while the original VM is still running. **sign** re-derives the APK and APEX
   signing map, verifies the embedded APK, proves custody, and uses the
   full-image signer. It reads the SELinux policy from the finished factory and
   compares the partition bytes reconstructed from the whole OTA. Its
   `finalImagePolicy` receipt binds those checks to the hashes of the factory,
   OTA, signed target-files and signed release record.
   Its `pixel-build-<attempt>` and `pixel-sign-<attempt>`
   receipts carry the production fingerprint, OTA, fastboot image, verified
   boot metadata, signed target-files and release record with their private
   locations.
4. **release-downloads** queues the OS publication with the Pixel run, admission
   attempt and signing attempt. It verifies the signed OTA's digest and release
   key, publishes the durable whole OTA archive on its versioned release
   (`alpha-v<version>`, or `alpha-os-<buildNumber>` for a subsequent OS build of
   an already-published launcher) alongside the signed APK, fastboot image, AVB
   public key, signed release record and `alpha-release-bundle.json`, advances
   the small `alpha-os-update.json` pointer on `os-stable`, and reads both the
   public manifest and whole OTA ZIP back. The production
   publisher verifies the final policy receipt before reserving the release.
   Its pointer writer also checks the exact manifest bytes against the pending
   protected reservation. The publisher compares each candidate's security patch level and rollback
   locations to the preceding protected signed record. On first publication it
   checks the enrolled trust profile and verifies that no predecessor exists. Before
   publishing a new Pixel download or advancing the stable OS feed, the publisher
   checks the compiled keyboard and gesture defaults and matches the build and
   signing receipts to the protected fleet enrollment for that build.

For the preserving hardware drill from the original v1508 to the original v1532, use the
protected `release-pixel.yml` dispatch with `purpose=release`. The default
`ota=none` signs the full release without opening the retained archives.
`original-v1508-v1532` signs only the incremental between the two versioned
original archives. Dispatch it on green main and leave the launcher publication
and alternate OS source empty. Its `alpha-pixel-historical-signing/v1` receipt
identifies the incremental ZIP, compatibility record and partition verification
by generation and digest. This private selection skips public promotion. Match the handset's full source fingerprint and the sideloaded
ZIP digest to that receipt before recording the result of the physical drill.

Use one new `aosp ota apply` journal for both attempts with this incremental.
Keep the failed full ZIP journal separate. Record the original boot, slot,
verified boot state, flash lock, SELinux mode and the SHA-256 of a data marker
on the spare. Interrupt the first transfer during sideload. Once the journal
records the interruption, boot Android and verify the original fingerprint,
slot and marker. Timestamp that reading before resuming the same journal.
After the retry reaches `Verified`, record the new boot on the opposite slot
and check the marker again. Both drill reports must reference the same final
redacted journal. Keep the raw journal private.

Field incrementals are disabled until the reviewed signer supports them.
To enable them, publish the updater-enabled target through the
normal release lane first. In `pixel10a-bridge-sources.json`, review one
`fieldTargets` entry with the source target-file digests, the target's
versioned publication tag and bundle digest, the archived target release
identities, unsigned targets, signer controller and attempt, build and signer
receipts, and the completed stable ledger's parent, next and published object
generations. Grant access to that exact pair, bake the reviewed signer image,
and pin the matching signer workflow and IAM binding. Then enable `field`
in both the dispatch choices and the private admission step of
`release-pixel.yml`. Dispatch `ota=field`
with the launcher and alternate OS inputs empty. The `alpha-pixel-field-signing/v1`
receipt binds each private incremental to the completed public target and
the protected signer that produced it.

Use a backed-up spare for the four recovery drills and the unattended updater test.
Their results support [OS updater enrollment on GCP](#os-updater-enrollment-on-gcp).
Phones can receive a launcher update while OS qualification is in progress.
[Upgrade paths](https://github.com/AlphaPhone/alpha/issues/2077)
· [Physical QA handoff](https://github.com/AlphaPhone/alpha/issues/2146)

If the launcher publication moved the public manifest and then failed while reading it
back, identify the failed publish run and its exact attempt. Dispatch the protected
read-only recovery from `main`.

```sh
gh workflow run release.yml --repo AlphaPhone/alpha --ref main -f operation=reconcile \
  -f publish-run="$FAILED_PUBLISH_RUN" -f attempt="$FAILED_PUBLISH_ATTEMPT"
```

The recovery reads the archived ledger and the private delivery receipt
used by that attempt. It verifies the live signed APK and original manifest, records
the launcher floor and follows the same Pixel enrollment check. Its `release-ledger-<attempt>` artifact contains
the recorded signer file and the IDs and digests of both original GitHub artifacts.
Use the successful **reconcile** run ID and attempt for subsequent Pixel builds.

**Download a completed version.** Phones can receive the signed launcher while
its Pixel download page is still a draft. The OS publisher attaches the signed
APK, factory image (in parts when needed), whole OTA, AVB public key, release
record, and index to that draft. It publishes the versioned release, downloads
its files anonymously to check their sizes and SHA-256 digests, then advances
the stable OS manifest that enrolled phones read. All public OTA downloads stay on GitHub. A signed whole
OTA at or above 2 GiB holds OS publication before any public OS upload or
manifest change. The handset's general limit for the archive described by an OS
update manifest is 12 GiB.

For a new Pixel installation, use a release that passed fleet updater enrollment.
The v1427, v1431, v1435, v1440, v1487, v1497, v1508, v1518 and v1532 factory
images all ship with the OS updater disabled. Keep those versions for historical
recovery. A launcher update on one of those phones can leave its OS version unchanged.

Open [GitHub Latest](https://github.com/AlphaPhone/alpha/releases/latest). A qualified
`alpha-v<version>` release includes the Pixel downloads. If Latest shows the
installation notice, new installations are on hold. To download a qualified
release to an empty directory, set `VERSION` to the launcher version it lists.

```sh
release_dir=$(mktemp -d)
gh release download "alpha-v${VERSION}" --repo AlphaPhone/alpha --dir "$release_dir"
```

The release index names the original launcher source and CI run, the actual
Pixel source, SDK and CI run, and the signed APK, fastboot image, AVB public
key, signed release record and whole OTA. Its `pixel.attempt` identifies admission and
`pixel.signAttempt` identifies the successful signature. A later OS build
that reuses the same launcher has its own
`alpha-os-<buildNumber>` release if that launcher version already has a
completed bundle. Use that tag in the same download command.

Verify the files from the download directory. If the whole OTA is missing, the
command fetches it from the release index's URL, even after a newer OTA reaches
the channel. When GitHub holds the factory image in parts, the command assembles
them in index order and checks the complete image. Each file is checked against its indexed size and SHA-256.

```sh
(
  set -eu
  cd "$release_dir"
  index=alpha-release-bundle.json
  test "$(jq -er .schema "$index")" = alpha-release-bundle/v1
  check_file() {
    [ "$(wc -c < "$1" | tr -d '[:space:]')" = "$2" ] &&
      [ "$(shasum -a 256 "$1" | cut -d ' ' -f 1)" = "$3" ]
  }
  rows=$(mktemp .release-files.XXXXXX)
  joined=$(mktemp .fastboot-image.XXXXXX)
  partial=$(mktemp .os-ota.XXXXXX)
  trap 'rm -f "$rows" "$joined" "$partial"' EXIT
  jq -er '([.apk, .avb, .signedRecord] + .fastboot.parts)[] | [.name, .bytes, .sha256] | @tsv' "$index" > "$rows"
  while IFS="$(printf '\t')" read -r name bytes sha; do
    case "$name" in ''|.*|*/*) exit 1 ;; esac
    check_file "./$name" "$bytes" "$sha"
  done < "$rows"
  if ! jq -e --slurpfile signed release-record.json '
    .systemUpdater.packageName == "ai.eliza.systemupdater"
    and (.systemUpdater.versionCode | type == "number" and . > 37)
    and (.systemUpdater.certificateSha256 | strings | test("^[0-9a-f]{64}$"))
    and .systemUpdater.certificateSha256 == $signed[0].certificates.platform
    and (.pixel.inputDefaultsTargetFilesSha256 | strings | test("^[0-9a-f]{64}$"))
    and .pixel.inputDefaultsTargetFilesSha256 == $signed[0].inputs.unsignedTargetFilesSha256
  ' "$index" >/dev/null; then
    echo "This archive lacks the system updater and input verification required for a new installation." >&2
    exit 1
  fi
  image=$(jq -er '.fastboot.name | select(test("^alpha-pixel10a-[A-Za-z0-9._-]+-fastboot[.]zip$"))' "$index")
  bytes=$(jq -er .fastboot.bytes "$index")
  digest=$(jq -er .fastboot.sha256 "$index")
  if [ -f "./$image" ]; then
    check_file "./$image" "$bytes" "$digest"
  else
    jq -er '.fastboot.parts[].name' "$index" > "$rows"
    while IFS= read -r name; do cat "./$name" >> "$joined"; done < "$rows"
    check_file "$joined" "$bytes" "$digest"
    mv "$joined" "./$image"
  fi
  ota_url=$(jq -er '.ota.url | select(test("^https://github[.]com/AlphaPhone/alpha/releases/download/(os-stable|alpha-v[1-9][0-9]*|alpha-os-alpha[.][1-9][0-9]*[.][1-9][0-9]*)/[A-Za-z0-9][A-Za-z0-9._-]{0,127}[.]zip$"))' "$index")
  ota=${ota_url##*/}
  bytes=$(jq -er .ota.bytes "$index")
  digest=$(jq -er .ota.sha256 "$index")
  if [ -f "./$ota" ]; then
    check_file "./$ota" "$bytes" "$digest"
  else
    curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --retry 3 --output "$partial" "$ota_url"
    check_file "$partial" "$bytes" "$digest"
    mv "$partial" "./$ota"
  fi
  printf 'Verified %s, %s, the APK, the AVB key and the signed release record.\n' "$image" "$ota"
)
```

A production Pixel with the updater enabled discovers this durable whole archive from `os-stable/alpha-os-update.json`.
[GitHub Releases](https://github.com/AlphaPhone/alpha/releases)

A Pixel build for an existing launcher publication can be dispatched with
`gh workflow run release-pixel.yml --repo AlphaPhone/alpha --ref main -f publish_run="$PUBLISH_RUN" -f publish_attempt="$PUBLISH_ATTEMPT"`.
A job retry uses the failed run's controller and signer revision. After a signer
change, first check for a Pixel run already queued by the current controller for
the public launcher. Follow that run if present. Otherwise dispatch a fresh
`release-pixel.yml` run from `main` for the launcher the stable channel currently
serves. To rebuild the same publication, repeat its purpose and any explicit
`delivery_run`, `os_ci_run` and `os_ci_attempt` inputs. For a
versioned release whose OS source was selected automatically, pass the successful
main-push CI run and attempt for that recorded source to rebuild the same commit.
The new run ID gives it a fresh create-only storage prefix and works with earlier admitted
product CLIs. An in-place retry after a partial upload requires both an OS source
that understands `--job-attempt` and an enrolled signer that reads and writes those
attempts. If both attempts uploaded a receipt, the publisher uses the immutable
artifact ID and digest recorded by the successful signing job. A fresh run is
needed if those records are missing or the failed continuation deleted its builder.
For a versioned release, the automatic Pixel build uses the launcher's verified
commit when its board release configuration, package manager and
[Pixel release inputs](../scripts/ci/app_update_producer.py) match the `main` controller.
These inputs include the image verification tools, keyboard and navigation overlays,
the updater requirement, and every listed image patch and its manifest.
[Source admission](../.github/actions/pixel-vm/source.sh) checks those files again
before allocating a builder, including for explicit OS CI selections and retries.
If the launcher source differs on these inputs, automatic selection takes the newest commit with a successful main-push CI run
that descends from the launcher, is in the controller's history and has the
controller's inputs, and stops before allocating a VM if there is none. To choose
another OS source, add `-f os_ci_run="$OS_CI_RUN" -f os_ci_attempt="$OS_CI_ATTEMPT"`
to the Pixel dispatch above; these inputs also select a later OS-only release for the
currently published launcher. To see whether a commit passes, run the same check
from a clean checkout of the `main` commit:

```sh
GITHUB_SHA="$(git rev-parse HEAD)" PIXEL_SOURCE="$OS_SOURCE_SHA" bash .github/actions/pixel-vm/source.sh
```

Each build embeds the APK from the same public launcher publication.
For an earlier publication that
only wrote the original `release-ledger`, add `-f delivery_run="$DELIVERY_RUN"`. Use the
first, successful publication attempt and the matching private signed delivery. The
workflow checks the live public APK digest, the published ledger and the exact delivery.

To publish a signed Pixel run again, set `PIXEL_RUN` to its run ID,
`PIXEL_ATTEMPT` to the run attempt that admitted the launcher and
`SIGN_ATTEMPT` to its successful signing attempt. They may differ after
rerunning a failed job.

```sh
gh workflow run release-os-ota-publish.yml --repo AlphaPhone/alpha --ref main \
  -f pixel_run="$PIXEL_RUN" -f pixel_attempt="$PIXEL_ATTEMPT" -f sign_attempt="$SIGN_ATTEMPT"
```

The workflow derives the OTA object and generation from the signed receipt.
It checks the whole public OTA and its pointer before completing the versioned
downloads. If only the download page job fails, rerun the failed job on that
publication run. It resumes the original draft and verifies assets already
uploaded. Every production signing queues this publication from its
protected receipt.

If the job stops while uploading, rerun the failed job. A later green release can
also finish the earlier reserved publication from its original, protected object
generations. A missing or changed public pointer without a matching pending
publication holds the channel. Inspect the signed record and release index
before restoring the exact withdrawn pointer or making an owner recovery decision.

**Provisioning hold.** The v1427, v1431, v1435 and v1440 factory images and OTAs
contain the development platform certificate in SELinux policy. Provision the
spare only from a corrected release after its policy verification passes.
[Factory investigation and affected releases](https://github.com/AlphaPhone/alpha/issues/673)

**Existing pilot phones.** Test-key pilot phones continue to read `os-pilot`.
A change to the pilot offer must come from a protected standalone signing attempt that checked the enabled pilot updater, keyboard and gesture resources in the exact target files. An unchanged offer can still be read back.
A production enrollment embeds the stable manifest plus GitHub and its two release-asset hosts. The compiler and signer check those values in the compiled updater APK.
Production uses `os-stable` and requires a versioned main release with its green
CI marker. A pre-versioned launcher publication such as v1294 needs a newer
main release to start a production Pixel build.

### Launcher3 foreground action qualification

Use the admitted Pixel 10a AOSP tree and a native suite build staged with
`--with-launcher3`. Verify the exact patch and compile the patched module in
that tree. The patch check can also run on a standalone checkout of the
Launcher3 project at the manifest's Git revision.

```sh
python3 "$ALPHA_ROOT/apps/app/aosp/launcher3/patches/apply.py" "$AOSP_ROOT/packages/apps/Launcher3"
python3 "$ALPHA_ROOT/apps/app/aosp/launcher3/patches/apply.py" "$AOSP_ROOT/packages/apps/Launcher3" --apply
cd "$AOSP_ROOT"
source build/envsetup.sh
lunch alpha_stallion_phone-cp2a-user
m Launcher3QuickStep
```

Use the production app certificate for Core and the OS release certificate
for the preinstalled Launcher3 module. Verify the final package names, APK
signatures and Launcher3's `/system_ext/priv-app/Launcher3QuickStep/Launcher3QuickStep.apk`
location from the signed image before device qualification.

On an unlocked English-language test device with a single owner profile,
confirm that Launcher3 holds Home and Core holds Assistant. Open the workspace
menu, invoke the Android Assistant gesture, and ask what controls are
available. Ask it to press **Apps list** and confirm the drawer opened. Invoke
Assistant again and ask to fill **Search apps** with a synthetic search term.
Confirm the field contains the text without launching a result. Repeat with
the launcher and Compose workspace menus where the product supports both.

Read an offer and then switch Home, dismiss and reopen the menu, leave the
drawer, edit the search field, or lock the owner before dispatch. Each action
from that offer must refuse. Repeat with an unqualified signer, work profile,
or multiple visible activities and confirm the source offers no controls.
Source patch validation verifies the exact Git revision and transformed file
digests. The Soong build and the signed-device journey are separate checks.

The pinned Launcher3 revision `c612e6ece389f21c40f8cb9cd9a4b44239f00009`
compiled with the foreground action patch under
`alpha_stallion_phone-cp2a-userdebug` on Android 17 `CP2A.260605.016`.
The resulting `com.android.launcher3` APK has SHA-256
`bd7b3404737d8f278f313570adbe2d6194a683b7395eedd140ff8997e05b6151`.
Its DEX defines `AlphaForegroundActions`, including the workspace and drawer
targets. The lab build used a development certificate. Release qualification
still requires the production-user build and the signed-image gesture journey.

### Pixel 10a production build and OTA

Use the reviewed Alpha commit and its `eliza.lock.json` on the Linux AOSP
host. Run `pnpm install --frozen-lockfile` and `pnpm eliza` with Node 26.
The pinned SDK source lock admits the AOSP project revisions, local manifests,
vendor extraction and patch inputs. The bake, stage and signer select `pixel10a` from the
SDK's `aosp.lock.json`. Alpha pins that catalog and the selected Pixel inventory
separately in `aosp/pixel10a-release.json`. The product and signing receipts record
the inventory digest. To inspect the request, run `pnpm --filter @repo/app aosp
source-request --aosp-source "$AOSP_ROOT" --factory-image "$STOCK_ZIP"`. The SDK
reads the release board configuration and the stock vendor VINTF manifest from that
checkout to verify their API levels. Verify the stock factory archive against the
[Pixel channel record](../apps/app/aosp/pixel10a-ota-channel.json). Obtain the
exact release-signed launcher through [private delivery](../CONTRIBUTING.md#releasing).
Have the release owner review a separate schema 1 launcher descriptor with
`brand` of `alpha`, `moduleName` of `AlphaPhone`, and `packageName` of
`ai.alphacompute.alphaphone`. Set `apkSha256` from the delivery receipt and
`certificateSha256` from the [release signer](../apps/app/aosp/signing/release-signer.json).
Use the ordered `firstBootGrants` for `defaultPermissions` and `alphaPrivileged`
for the image-preinstalled silent update lane's `privilegedPermissions`.
Both lists are in the [image spec](../spec/app/image/index.md). Make Android
SDK build-tools 36's `aapt` and `apksigner` available on PATH or supply their
paths to the stager.

From the Alpha checkout, set the paths to the admitted inputs and stage into
a fresh product directory:

```sh
pnpm --filter @repo/app aosp stage --target pixel10a \
  --apk "$SIGNED_APK" --descriptor "$LAUNCHER_DESCRIPTOR" \
  --aosp-source "$AOSP_ROOT" --factory-image "$STOCK_ZIP" \
  --output "$AOSP_ROOT/vendor/alphaphone"
```

The default `--purpose release` uses the reviewed fleet enrollment and the public
stable OS channel. For a private Pixel qualification image, add `--purpose qualification`
to the stage command. This uses the reviewed `apps/app/aosp/pixel10a-qualification.json`
and its private HTTPS feed. Both paths write `enrollment.json` in the staged
product directory with the outcome `EnrollmentWritten` and an enabled updater.

For listener qualification, use the same private enrollment with the reviewed listener
inputs and `--patch` flags in [Building the image](../README.md#building-the-image).
After staging succeeds, build in the admitted AOSP checkout under Bash:

```sh
source build/envsetup.sh
lunch alpha_stallion_phone-cp2a-user
export BUILD_NUMBER="$REVIEWED_BUILD_NUMBER"
m target-files-package otatools-package dist
```

Use the retained signed releases for historical disabled-device drills. Build
new images only with the enrolled updater and a higher build timestamp. Give each its own build number and release record.
Retain the staging output and the
`launcher.json` and `physical-product.json` records. Keep the Alpha, Eliza,
and AOSP revisions, build number, launcher digest, and unsigned target-files
and release-tools digests. The signing custodian needs the same
admitted AOSP tree or a reproducible copy with the stock and patch inputs.
Cuttlefish image builds are blocked until the target has a qualified updater feed
and matching OTA certificate. Direct image staging refuses the target. Native
suite staging can still assemble its x86_64 inputs and records `buildRefused` in
`suite-stage-manifest.json`. Earlier development boots are smoke evidence.

On a fresh Pixel 10a installation, Developer options and USB debugging start
enabled. The phone still requires its Android authorization prompt for a new
USB host. Wireless debugging starts off, and OTA updates preserve saved
debugging settings.

The Pixel build and signing guests use the same reviewed platform patches.
When releasing the OS with an earlier launcher publication, pass
`os_ci_run` and `os_ci_attempt` for the green main commit with the new patch.

For device acceptance, boot the signed image on a designated clean Pixel and
connect a USB host that the phone has never authorized. Confirm the host is
listed as `unauthorized` by `adb devices`. Unlock the phone and approve it.
Read `adb shell settings get global development_settings_enabled` and
`adb shell settings get global adb_enabled` for `1`, and read
`adb shell settings get global adb_wifi_enabled` for `0`. Check that
`adb logcat -b all -d` captures logs. Disable USB debugging in Settings,
reboot, and confirm it stays off in Settings and the USB connection no longer
offers ADB. Check the same off state after updating an existing release over OTA.

For a manual full-image run on the controlled signing host, check out the exact
Alpha commit in the [Pixel compute workflow](../.github/workflows/pixel-compute.yml)
under `jobs.sign.uses`. The host bake installs that signer revision’s SDK before
the release job starts. On the signing host, `git -C /srv/eliza rev-parse HEAD` must
match `jq -r .commit eliza.lock.json` in the signer checkout. Alpha supplies the
enrolled descriptor, product, channel and key manifest.
For Pixel 10a, set `source.factory` to the Google factory ZIP used for staging.
The signer checks its SHA-256 against the Pixel channel and uses its verified-boot
metadata to authenticate the compiler's partition layout and firmware. Bind the
admitted source, exact target-files hash, executable releasetools, APK signer
map and APEX container/payload maps. [SDK signing request](https://github.com/elizaOS/eliza/blob/1db50f5b7e908cbab56dae6740683da3c346eab2/packages/os/src/image/signing.vibe#L125-L140)
The signer reads the trusted source-certificate fingerprints for APKs from Alpha’s
key manifest. Its checks cover APKs in the target files and APKs inside re-signed
Android system modules. Keep those fingerprints with the reviewed signer revision.

Verify the retained release-tools archive
digest before using the tools. Run `pnpm --filter @repo/app aosp sign --request FILE --dry-run`, then
run the same command without `--dry-run` after the reviewed inputs pass.
Keep the signed target-files, OTA archive, AVB public metadata and
`release-record.json`. Generate the flashable image from the signed
target-files. Before upload, the production and qualification signers require the SDK
release record’s `macPermissions` digests. They read the SELinux policy files from
the flashable partitions, compare them with the signed target-files, and rebuild
those partitions from the signed full OTA with the pinned Android tools. The protected
signing receipt’s `finalImagePolicy` records the policy inventory hash and the exact
target-files, factory, OTA and SDK release-record hashes. A missing
policy record, different file inventory, unsupported filesystem or partition hash
mismatch stops signing before publication. The hosted preserving signer retains the APK, APEX and AVB
keys of its input image. Use full-image signing to establish the production
`user/release-keys` base.

Production publication uses the protected Pixel build and signing receipts. A
successful signing run queues publication automatically. To resume it, follow
the Pixel run and attempt instructions above. A standalone archive can reach
an existing compatible pilot through the OS publish workflow. Pin the corrected
target-files and digest in `apps/app/aosp/signing/ota-tools.json` for signer review. Use the successful
`release-os-ota-signing.yml` attempt’s `private-storage-receipt.json`. Dispatch on
`main` with `pilot_signing=RUN/ATTEMPT`, `workflow_commit`, the exact
`signed_ota_object`, `signed_ota_generation`, `signed_ota_sha256`, `asset_name`
and `channel_tag=os-pilot`. Verify the anonymous archive and manifest. [OS publish workflow](../.github/workflows/release-os-ota-publish.yml)

The four physical recovery drills qualify the updater for enrollment. Record
the signed update, interrupted update, compatible recovery and stock restore
on the backed-up spare. [Build issue](https://github.com/AlphaPhone/alpha/issues/672) · [Recovery issue](https://github.com/AlphaPhone/alpha/issues/673)

### Qualify the native updater on one spare

Use the retained public images to complete all four recovery drills on the
historical disabled baseline. The four drills exercise physical recovery. Measuring
the native updater's cache and its handling of an already-applied update requires a
spare that actually runs the updater.

1. Reserve a **private lab HTTPS origin** reachable by the spare over a validated
   unmetered Wi-Fi network. Use a hostname and TLS certificate trusted by the device,
   restrict access to the lab network, and serve static files with HTTP Range support.
   The phone reads the manifest and ZIP without a Google login. Only the lab operator
   needs access to the private GCS bucket. Configure Terraform
   `qualification_readers` for those Google identities and `resolution_operators`
   for the people permitted to submit challenges and retrieve decisions.
2. After all four drills pass, record their results in the [Pixel channel record](../apps/app/aosp/pixel10a-ota-channel.json).
   Set the four `drills` entries to `passed` and fill in `recovery.knownGoodRelease`
   with the retained source fingerprint, OTA digest and record path. Include the
   replayable drill ledger without an `enable` event. In the same change, commit
   a reviewed `apps/app/aosp/pixel10a-qualification.json`. Use the
   `ledger`, `knownGood`, `manifest`, `sourceLockSha256`, `productMakefileSha256`
   and `publication` fields documented below. Set `schema` to `1`. Set `manifestUrl`
   to the spare's HTTPS manifest URL. Supply four `evidence` file/digest references
   for `signed-update`, `interrupted-update`, `compatible-rollback` and `stock-recovery`.
   Each report records `schema: 1`, the matching `drill`, `result: "passed"` and
   observed device results. For a published OTA newer than the retained baseline,
   also link its release record as `publishedRelease`. For the original v1508 to
   v1532 incremental, supply `historicalApply` with the protected signer receipt,
   exact incremental and partition evidence, and reference the public v1532
   record in that packet. Keep the public full manifest unchanged. Run
   `pnpm --filter @repo/app -s aosp qualification-check`.
3. From the reviewed main commit, manually dispatch the private lane. Use the
   qualified launcher's successful public release run and attempt, as for an OS-only
   release. A publication that used the original release ledger also needs its
   `delivery_run`. Once the workflow admits those inputs, it builds and signs
   automatically. Dispatch a second run for the newer qualification image.
   The private signer writes a signed fastboot image, OTA, lab manifest and receipts
   into the separate bucket under `pixel-qualification/RUN/ATTEMPT/sign/`.

```sh
gh workflow run release-pixel.yml --repo AlphaPhone/alpha --ref main \
  -f purpose=qualification -f publish_run="$PUBLISH_RUN" -f publish_attempt="$PUBLISH_ATTEMPT"
gh run download "$PIXEL_RUN" --repo AlphaPhone/alpha \
  -n "pixel-qualification-sign-$PIXEL_ATTEMPT" -D "$RECEIPT_DIR"
```

4. Back up the spare and use the signed fastboot baseline from the **first** receipt.
   For the target from the **second** receipt, fetch its `.manifest` and `.ota`
   objects by exact generation and compare size and SHA-256 with the receipt.
   Serve the ZIP at `/ota/<sha256>.zip` and move the manifest to the reviewed
   private URL after verifying that the spare can retrieve the ZIP. Both images must
   use the qualification fingerprint and private feed. Preserve the original manifest
   and all tested binaries. Exercise cache pressure and observe the post-boot journal
   on this spare. To exercise supersession, offer a reviewed, strictly newer signed
   C on the isolated feed while B is held. Use the next approved release if a
   suitable C has not been cut yet.
5. Exercise withdrawal of applied B and supersession by C separately on the spare.
   For each, record B's digest, the update engine state, the active and next-boot
   slots and whether automatic reboot stayed on hold. While an applied B is held,
   an ordinary power cycle can still boot B. Keep the spare powered until the
   owner decision takes effect, then record the next boot's fingerprint and slot.
   Keep device-bound challenges private. Use the [protected owner
   decision workflow](#authorize-a-held-os-update) for each case. After withdrawal,
   verify recovery retains the source and refuses the same applied artifact. After
   supersession, verify the owner can finish the exact applied build B.
   [SDK dependency](https://github.com/elizaOS/eliza/pull/40964) ·
   [Cache evidence](https://github.com/AlphaPhone/alpha/issues/890) ·
   [Recovery evidence](https://github.com/AlphaPhone/alpha/issues/891)

To stage a target on the lab's static HTTPS server, set `LAB_ROOT` to its document
root and `RECEIPT_DIR` to the directory holding the downloaded target receipt.
Run from the reviewed release checkout on the lab operator's Linux workstation.
The web server should accept requests only from the lab network and support byte ranges.

```bash
set -euo pipefail
receipt="$RECEIPT_DIR/sign-receipt.json"
bucket=alpha-aosp-lab-20261024-pixel-qualification
jq -e --arg bucket "$bucket" '.purpose == "qualification" and
  .ota.bucket == $bucket and .manifest.bucket == $bucket' "$receipt" >/dev/null
lab_url=$(pnpm --filter @repo/app -s aosp qualification-check | jq -er .manifestUrl)
manifest_path=$(node -e 'process.stdout.write(new URL(process.argv[1]).pathname)' "$lab_url")
manifest_parent=$(dirname "$LAB_ROOT$manifest_path")
install -d -m 0755 "$LAB_ROOT/ota" "$manifest_parent"
incoming=$(mktemp -d "$manifest_parent/.qual-XXXXXXXX")
ota_stage=$(mktemp -d "$LAB_ROOT/ota/.qual-XXXXXXXX")
trap 'rm -rf -- "$incoming" "$ota_stage"' EXIT
for item in ota manifest; do
  source=$(jq -er --arg key "$item" '.[$key] | "gs://\(.bucket)/\(.object)#\(.generation)"' "$receipt")
  file="$incoming/$item"
  if [[ "$item" == ota ]]; then file="$ota_stage/ota"; fi
  gcloud storage cp "$source" "$file"
  test "$(wc -c < "$file" | tr -d '[:space:]')" = "$(jq -er --arg key "$item" '.[$key].bytes' "$receipt")"
  expected=$(jq -er --arg key "$item" '.[$key].sha256' "$receipt")
  printf '%s  %s\n' "$expected" "$file" | sha256sum -c -
  chmod 0644 "$file"
done
ota_sha=$(jq -er .ota.sha256 "$receipt")
ota_url=$(node -e 'process.stdout.write(new URL("/ota/"+process.argv[2]+".zip",process.argv[1]).href)' "$lab_url" "$ota_sha")
jq -e --arg url "$ota_url" --arg sha "$ota_sha" '.url == $url and .sha256 == $sha' "$incoming/manifest" >/dev/null
if [[ ! -e "$LAB_ROOT/ota/$ota_sha.zip" ]]; then
  ln -T -- "$ota_stage/ota" "$LAB_ROOT/ota/$ota_sha.zip"
fi
printf '%s  %s\n' "$ota_sha" "$LAB_ROOT/ota/$ota_sha.zip" | sha256sum -c -
test "$(curl -fsS -H 'Accept-Encoding: identity' -r 0-0 --max-filesize 1 \
  -D "$incoming/headers" -o "$incoming/first" -w '%{http_code}' "$ota_url")" = 206
size=$(jq -er .ota.bytes "$receipt")
tr -d '\r' < "$incoming/headers" | grep -Fxi "Content-Range: bytes 0-0/$size"
test "$(wc -c < "$incoming/first" | tr -d '[:space:]')" = 1
cmp -n 1 -- "$incoming/first" "$LAB_ROOT/ota/$ota_sha.zip"
mv -fT -- "$incoming/manifest" "$LAB_ROOT$manifest_path"
curl -fsS --max-filesize 65536 "$lab_url" | cmp - "$LAB_ROOT$manifest_path"
```

The private lane uses independent Google service accounts and storage. The public
publisher refuses its signed build-number prefix `alpha.qual.` even if an archive
is copied into production storage. Qualifying a spare produces evidence for the
separate fleet enrollment review below.

### Authorize a held OS update

On the spare, export a fresh owner challenge from the system updater. Compare its
action, source, applied build B and digest with the device and the release receipt.
For `finish-superseded`, also check that the successor is the intended, strictly newer
offer. For `recover-withdrawn`, independently confirm the withdrawal with the release
owner. Loss of network connectivity does not establish withdrawal.

From an authorized operator account, submit that exact file to private storage. The
command below uses bash and the Google and GitHub CLIs. Set `CHALLENGE` to the
exported file, `ACTION` to the reviewed decision and `APPLIED_SHA256` to B's OTA
digest. Use a clean checkout of the reviewed main commit.

```bash
set -euo pipefail
private=gs://alpha-aosp-lab-20261024-pixel-qualification/owner-resolutions
digest=$(shasum -a 256 "$CHALLENGE" | cut -d' ' -f1)
request="$private/requests/$digest.txt"
gcloud storage cp --if-generation-match=0 "$CHALLENGE" "$request"
generation=$(gcloud storage objects describe "$request" --format='value(generation)')
gh workflow run release-pixel-resolution.yml --repo AlphaPhone/alpha --ref main \
  -f workflow_commit="$(git rev-parse HEAD)" -f action="$ACTION" \
  -f applied_sha256="$APPLIED_SHA256" -f challenge_sha256="$digest" \
  -f challenge_generation="$generation"
```

The protected job checks the action and applied OTA digest against the exact challenge
the authorized operator submitted. After it succeeds, download the signature and
import it on the same phone before the one-hour challenge expires. Generate a fresh challenge if the device boot, engine status, offer or expiry
has changed.

```bash
signature="$private/signatures/$digest.sig"
generation=$(gcloud storage objects describe "$signature" --format='value(generation)')
gcloud storage cp "$signature#$generation" owner-resolution.sig
```

### OS updater enrollment on GCP

The four cable drills exercise the phone's recovery and slot transitions. The disabled
Android updater exits before it reads its private journal or collects cached payloads.
For [cache retention](https://github.com/AlphaPhone/alpha/issues/890), retain the pinned
SDK test results and the spare's observed storage use under repeated offers. For
[applied-candidate recovery](https://github.com/AlphaPhone/alpha/issues/891), record
the release owner's withdrawal policy, the journal and slot observations for applied B
when its offer changes, and the result of an ordinary reboot.

Collect native updater evidence on an owner-approved isolated spare after all four
drills and verification of the retained public baseline. This requires a qualified lab setup
with an enabled signed baseline, a newer enabled signed target and a controlled HTTPS
feed. Record the build identities, feed, actual engine decisions and boot outcome.
The production workflow uses Alpha's public OS feed. Keep fleet enrollment pending
while the private qualification setup or device evidence is outstanding.

For the historical incremental, run the full recovery sideload and the scheduled
full update in separate, non-overlapping windows on the same spare. Before each
run, record a fresh source reading and data marker digest. Keep the signed records
and protected signer receipts for both ends of each run. For the cable run, also
retain the source compiler receipt, corrected recovery attestation, channel and
completed journal.

For each full run, capture the [Pixel input check](#pixel-input-check) on
the freshly provisioned source before starting the observation window and
again on the target after recording the new boot. Keep those reports in
`sourceInput` and `input` in the corresponding cable or unattended report.
Record `bootIdSha256` with each independent `device.before` and `device.after`
reading. Each input report must match the recorded boot and fingerprint.
Check that both launcher hashes in each report match `launcherSha256` in
the protected signing receipt for that end of that run. A launcher update
can survive an OS installation and hide a regression in the image.
Use four distinct boots and keep the phone idle during the scheduled update.

Before offering the scheduled update, start the [boot and log capture](#observe-a-production-os-update-on-the-pixel)
with the private manifest from the source's protected enrollment receipt.
Check that the origin records a test byte range with its response status and byte
count. Finish operator probes before the phone starts. Preserve the scheduler
history and update engine log across the source boot, including job
`ai.eliza.systemupdater/.SystemUpdateJob` **20851** starting and
`UPDATED_NEED_REBOOT` before restart. A manual check uses job 20852 and cannot
qualify. Save the phone's transfer log for the exact archive digest and URL.
Record the job start and engine completion in epoch milliseconds between the
two device readings. After Android boots, confirm the target fingerprint,
opposite slot and preserved marker. Keep the three raw logs private and include
their SHA-256 digests in `systemJob` alongside the observed times, feed and
archive digest. Missing observations leave enrollment pending.

Once the owner has performed the four physical drills and verified the public production OTA,
record the results and each of the [OS gates](../spec/release/os.md) with
`pnpm --filter @repo/app aosp os --ledger FILE`. Record each observed result and end the ledger
with `enable`. Preserve the known-good signed release record and the exact public OS manifest
downloaded during qualification. For the historical incremental, include the corrected
recovery full sideload and unattended full update evidence in `historicalApply.fullDrills`.
Keep the reviewed channel record from private qualification. Keep raw device logs
and identifiers private. Commit redacted evidence receipts that identify the observed outcome
and image digests, and that the release owner can match to the raw evidence.

Submit one reviewed main change with `apps/app/aosp/pixel10a-enrollment.json` and the evidence.
Production builds require this record before allocating a build machine. Private
qualification builds require their own reviewed lab record. Both require an
enabled updater in the compiled target files before signing. The enrollment
record uses `schema` `1` and these fields.

| Field | Value |
| --- | --- |
| `ledger`, `knownGood`, `manifest` | Each is a `{ "file": "aosp/release-evidence/NAME.json", "sha256": "…" }` reference. Put the saved ledger, known-good release record and downloaded manifest under `apps/app/aosp/release-evidence/`. Use the exact `knownGood.file` in `recovery.knownGoodRelease.recordFile`. |
| `sourceLockSha256` | The `sourceLock.sha256` in `apps/app/aosp/pixel10a-release.json`. |
| `productMakefileSha256` | The SHA-256 of the generated `alpha_stallion_phone.mk` in the qualified disabled build's `physical-product.json`. Retrieve the product receipt using its private location and generation, then read the matching `artifacts[]` entry. |
| `publication` | The successful OS publish run's `run` ID, `attempt` number and `commit` SHA on `main`, all as strings. |
| `evidence` | One `file` and `sha256` reference in the same form for each gate and drill listed below. A redacted report may cover several outcomes. |

Use evidence keys `signed-image`, `channel`, `trust`, `selinux`, `engine`, `physical-recovery`,
`cache-retention`, `candidate-recovery`, `signed-update`, `interrupted-update`,
`compatible-rollback` and `stock-recovery`. Review the evidence and the replayed ledger in the
same change. `pnpm --filter @repo/app -s aosp enrollment-check` verifies evidence hashes,
ledger transitions, the retained release identity and the production manifest. GitHub also
checks the protected OS publication, original archive and the current channel before GCP runs.

For fleet enrollment without the historical incremental, the `signed-update`
evidence must include the [Pixel input check](#pixel-input-check) under `input`
and the target boot’s independently recorded `bootIdSha256`. The report must
match the production fingerprint in the reviewed update manifest.

After the change reaches `main`, the next launcher publication starts the usual
GCP workflow. The builder applies the enrollment against the reviewed makefile and stores its
receipt. Both the build and signing steps check the compiled updater state in their archives.
They verify the channel URL and certificate digest against the enrollment for that build.
The updater must declare Android 17 support and target API 37. Its application
must allow code to run. The Settings activity, scheduled job and boot receiver must use the
enabled resource and retain their required Android permissions and intent filters.
A stock or test-key Pixel enters Alpha OS through a backed-up, wiped factory provision.
Before flashing, verify the signed factory asset and its enrolled AVB key, and check the
device's installed bootloader, firmware and rollback floors against the release record.
The first Alpha platform uses Android 17 with the June 5, 2026 security patch. Its matched
Google factory firmware is `CP3A.261005.005`. The verified-boot counters at locations 0–4
cover `vbmeta`, `vbmeta_system`, `boot`, `vbmeta_vendor` and `init_boot` respectively.
Each must meet its Google factory and previous Alpha floor. A higher installed floor
holds provisioning until there is a compatible image. Android continues to report its June platform patch date. A preserving OS OTA needs an already-provisioned
Alpha release-key base. A launcher update changes only the app.
Install this first signed, enabled image once on the backed-up, release-key pilot under the
physical operator's control. Build, sign and publish a newer compatible OS release through
the same workflow, then verify its unattended installation on the enrolled pilot before expanding deployment.

Older signed Pixel 10a images shipped with the system updater disabled. For the
field installation test, use the protected signing receipt’s `systemUpdater` entry.
It identifies the APK extracted from the signed target files, its Android version,
platform certificate, archive entry, private object generation and digest. The
qualification lane’s APK points to the lab feed. The production lane’s APK points
to the stable public feed.

Before offering the APK to owners of an older release, start a spare on that exact
release with a data marker and the baseline input settings. Open the matching production
APK through Android Files, confirm the update, and collect the unattended OS
observation below. Verify that the marker survives, gestures are active and a typed
message can be sent above the dark keyboard. Record the APK digest and the OS
identities in the field result. This verifies the updater installed through Files.

For automatic discovery on eligible phones, use a subsequent signed launcher.
The production publisher records the retained updater's public package identity,
version, platform certificate, size and SHA-256 under `systemUpdater` in the
immutable `alpha-release-bundle.json`. After running the field test on each
source, save that public bundle and the redacted physical reports under
`apps/app/aosp/release-evidence/`. Keep the raw device receipts private.

Each report records `schema: 1`, the source OS fingerprint and original updater
`versionCode` and `sha256` under `source`, the `installedUpdaterSha256`,
`confirmation: "OwnerConfirmed"`, `osInstall: "NativeUnattended"`, the running
`targetFingerprint`, the `appliedOtaSha256`, and `markerBefore` and `markerAfter`
as SHA-256 digests. Under `previousInput`, record the selected light
`keyboard.theme` (`3`) and active three-button `navigation` (`"0"`). On an older
keyboard that omits the rendered theme from Android diagnostics, match its
checked Settings choice to the theme IDs in that release’s signed keyboard.
Save the target’s passing `ask-input-report.json` under `input` and its independently
observed boot digest under `bootIdSha256`. Each source needs its own target boot.
Compare the factory APK with `apk.sha256` in the public bundle. If an
existing owner is running a newer launcher, save its stable launcher manifest
as a reviewed file and include its file reference under `laterLauncher` in
the field report. Check the downloaded APK against that manifest. Its version
and digest must match the active launcher. This exception applies only to
the field installation test.

Check coverage against the original factory releases before announcing it.
In particular, verify v1508 and v1532 separately. Their original updater
APKs match, but a field result admits only the tested OS fingerprint.

#### Upgrade from a light keyboard and three buttons

On a disposable unmanaged Pixel 10a, use the primary owner. Open Alpha Keyboard
settings and choose the light theme (ID `3`) in **Appearance & Layouts → Theme**.
Select **3-button navigation** under **System → Gestures → Navigation mode**.
Exercise both settings and reboot to confirm they persist on the source build.
Leave the existing migration settings intact. Capture these readings before and after
the preserving OS update using the same test device and the same data marker as the
update drill.

```sh
adb -s "${ANDROID_SERIAL:?}" shell '
  am get-current-user
  getprop ro.build.fingerprint
  getprop ro.boot.slot_suffix
  cat /proc/sys/kernel/random/boot_id
  cmd overlay list --user 0 android | grep systemui.navbar
  cmd overlay lookup --user 0 android android:integer/config_navBarInteractionMode
  settings --user 0 get secure navigation_mode
  settings --user 0 get secure alpha_gesture_navigation_v1
  settings --user 0 get secure alpha_gesture_navigation_build
'
```

Require user `0`, an enabled `.threebutton` overlay and effective mode `0` on the
source. Include a device with `alpha_gesture_navigation_v1=1` or a previous successful
build marker. After the update, verify the expected new fingerprint, opposite slot,
new boot and retained data marker before checking navigation. Without touching
navigation settings, require `.gestural` enabled, button overlays disabled, both the
resource and secure navigation mode at `2` and a build marker equal to the target
fingerprint. Swipe inward from each edge on a Settings subpage to go Back, then
swipe up from the bottom to return Home.

Before opening keyboard settings on the target, run the [Pixel input check](#pixel-input-check).
Require the rendered dark theme (`4`), no Contacts notice and a real Send tap
with the keyboard open. Select light and three buttons again. Reboot the same
build and verify theme `3` and mode `0` survive. Repeat the preserving update to
a newer fingerprint and require `4` and `2` again. Keep these observations separate
from the historical trials that started with the desired settings. The host JVM
checks in `apps/app/aosp/branding/provision/test_fresh_presets.py` exercise the
patched policies. Only the signed device trial can establish a real slot
transition and that Send is reachable on the resulting phone.

#### Pixel input check

On the spare, use the stock portrait Pixel 10a display (1080 × 2424 at 420 dpi)
and a test conversation with an empty draft. Run the following from the repository
root on the USB host. It sends a test message.

For the independent boot reading, hash the trimmed UUID from the corresponding
boot snapshot. Record only the lowercase SHA-256 digest of the UUID without a
trailing newline. For example, on the USB host run
`printf %s "$(cat "$evidence/after/boot")" | shasum -a 256` for the target.
Keep the raw UUID private. The public launcher check requires the standard Alpha
Home screen. A native Launcher3 lab run cannot substitute for that check.
Use the primary owner. The check records the launcher's Android version
code and the SHA-256 digests of the active APK and the copy in the product
partition under `launcher.versionCode`, `launcher.activeSha256` and
`launcher.productSha256`. It checks that the same launcher holds Home
before and after sending.

```sh
node apps/app/scripts/cuttlefish-e2e.ts --ask-input --serial "${ANDROID_SERIAL:?}" --out "${evidence:?}/input"
```

The compact dark keyboard occupied 898 px including suggestions and navigation
in four observations on this configuration. The live check and the field verifier
use that height as the upper limit, check the entire Send button fits above the
keyboard and require the submitted message to appear. This measurement applies
only to the qualification device. Use a separate evidence directory for
each observation.

#### Offer the updater through the launcher

The reviewed `apps/app/aosp/pixel10a-field-update.json` names `schema: 1`, the
immutable public OS release `tag`, its `publication` bundle and one `evidence`
entry for each physical source report. References use the same `file` and
`sha256` format as fleet enrollment. From `apps/app`, write
`pnpm -s aosp field-offer` to
`android/app/src/launcherRelease/assets/alpha-system-update/offer.json`.
Place the matching retained production APK beside it as `system-updater.apk`.
Review and ship those files together after the field observations pass. Release
verification reads the public bundle by tag and compares the actual nested APK
and offer with the qualified bytes.

Check the launcher handoff separately on each eligible source before announcing it.

1. Start the spare with the original system updater, the baseline input settings and
   a fresh data marker. Update the existing launcher (including v1563 for the
   first rollout) through the [launcher channel](#check-the-update-channels-and-a-phone).
   Match its version and SHA-256 to the signed delivery. Keep the OS fingerprint
   and original updater digest unchanged through this step.
2. With Alpha unlocked, tap **Enable system updates** on Home. Cancel in Android.
   Confirm the original updater is still installed and the offer remains available.
3. Start the [source boot capture](#observe-a-production-os-update-on-the-pixel).
   Retry from **Settings → General → Enable system updates** and approve the install
   in Android. Match the installed APK digest to `systemUpdater.sha256` in the
   bundle. Check that Home drops the offer and General shows **System update**.
4. Observe the scheduled OS update without tapping **Check for updates**. Repeat
   the marker, gesture and Ask Alpha checks on the running system. Keep the launcher
   receipt, installer result and OS observation together. Record the actual stable
   manifest and applied OTA digest. If stable has advanced, the earlier field report
   covers only its recorded target. Verify the direct upgrade to the new target
   before reporting it as tested.

### Observe a production OS update on the Pixel

Use the USB workstation with Android Platform Tools and `jq`. Set `ANDROID_SERIAL` to the
approved physical Pixel 10a and `A_RECORD` to the verified baseline `release-record.json`.
Start before the successor is offered. Unlock the system user once, connect validated
unmetered Wi-Fi, and let the display sleep with the phone idle and charging. Leave Update,
the job scheduler, sideload and reboot controls untouched throughout this observation.
The cable recovery drill has its own `aosp ota apply` journal. The launcher has a separate
[PackageInstaller receipt](#check-the-update-channels-and-a-phone).

In one Bash session, capture the source boot and start collecting the two Android log tags.
The files contain private device identifiers. The updater is `ai.eliza.systemupdater`.

```bash
set -euo pipefail
umask 077
evidence=$(mktemp -d)
phone() { adb -s "${ANDROID_SERIAL:?select the enrolled Pixel}" "$@"; }
snapshot() {
  local dir="$1"
  mkdir "$dir"
  phone shell cat /proc/sys/kernel/random/boot_id > "$dir/boot"
  phone get-serialno > "$dir/serial"
  phone shell getprop ro.product.device > "$dir/device"
  phone shell getprop ro.build.fingerprint > "$dir/fingerprint"
  phone shell getprop ro.boot.slot_suffix > "$dir/slot"
  phone shell settings get global boot_count > "$dir/count"
  phone shell getprop sys.boot.reason > "$dir/reason"
  test "$(cat "$dir/device")" = stallion && test "$(phone shell getprop sys.boot_completed)" = 1 || return 1
  test -n "$(cat "$dir/boot")" && test "$(cat "$dir/boot")" = "$(phone shell cat /proc/sys/kernel/random/boot_id)" || return 1
}
snapshot "$evidence/before"
test "$(cat "$evidence/before/fingerprint")" = "$(jq -er '.build.fingerprint' "$A_RECORD")"
case "$(cat "$evidence/before/slot")" in _a) expected=_b ;; _b) expected=_a ;; *) exit 1 ;; esac
uid=$(phone shell cmd package list packages -U --user 0 ai.eliza.systemupdater |
  sed -n 's/^package:ai\.eliza\.systemupdater uid:\([0-9][0-9]*\)$/\1/p')
test -n "$uid"
uid_name=$(phone shell id -nu "$uid")
printf '%s %s\n' "$uid" "$uid_name" > "$evidence/updater.uid"
since=$(phone shell date +%s.%N)
phone logcat -b main -b system --uid="$uid,1000" -v threadtime -v epoch -v uid -T "$since" \
  -s ElizaSystemUpdater:I ShutdownThread:I > "$evidence/source-boot.log" 2> "$evidence/logcat.stderr" &
capture=$!
test "$(cat "$evidence/before/boot")" = "$(phone shell cat /proc/sys/kernel/random/boot_id)"
```

Retain the public `os-stable/alpha-os-update.json` offer, the verified whole OTA digest
and its matching `release-record.json` as `B_RECORD`. After the phone restarts itself,
wait for the original log stream to end and Android to finish booting. Keep the same
serial and Bash session.

```bash
wait "$capture" || true
phone wait-for-device
until test "$(phone shell getprop sys.boot_completed)" = 1; do sleep 3; done
snapshot "$evidence/after"
cmp "$evidence/before/serial" "$evidence/after/serial"
test "$(cat "$evidence/after/slot")" = "$expected"
test "$(cat "$evidence/after/fingerprint")" = "$(jq -er '.build.fingerprint' "$B_RECORD")"
test "$(cat "$evidence/before/fingerprint")" != "$(cat "$evidence/after/fingerprint")"
test "$(cat "$evidence/before/boot")" != "$(cat "$evidence/after/boot")"
jq -es 'length == 2 and all(.[]; type == "number") and .[1] == (.[0] + 1)' \
  "$evidence/before/count" "$evidence/after/count" >/dev/null
awk -v uid="$uid" -v name="$uid_name" '
  ($2 == uid || $2 == name) && $6 == "ElizaSystemUpdater:" && /: Installing system update$/ { stage = 1 }
  stage == 1 && ($2 == uid || $2 == name) && $6 == "ElizaSystemUpdater:" && /: Restarting to finish the system update$/ { stage = 2 }
  stage == 2 && $2 == 1000 && $6 == "ShutdownThread:" && /: Rebooting, reason: system-update$/ { stage = 3 }
  END { print (stage == 3 ? "Native apply and restart observed" : "Unattended attribution unverified") }
' "$evidence/source-boot.log" | tee "$evidence/native-path.txt"
```

For an unattended result, keep both snapshots, the uninterrupted source-boot log, its
`Native apply and restart observed` result and the operator's record that nobody requested
an update, owner resolution or restart. If a marker is unavailable, the cable dropped
early or an operator intervened, record the observed slot and build with unattended
attribution **unverified**. The recorded boot reason adds context when a device supplies
it. A manual check and an authorized owner decision can also reach the updater's restart
path. [Native apply and reboot](https://github.com/elizaOS/eliza/blob/d697f55270056ac7660c938306e8b1022f317caf/packages/os/aosp/system-updater/host/ai/eliza/systemupdater/UpdateRunner.java#L326-L426) · [Pixel platform shutdown log](https://android.googlesource.com/platform/frameworks/base/+/94b4c163b7dfe5ce3607f7bb8456f9573f7de57d/services/core/java/com/android/server/power/ShutdownThread.java#761)

### Evidence boundaries

Keep verification layers strictly distinct; never claim one proves another:

1. **Workspace verification (`pnpm verify`):** spec proofs, unit tests, browser tests, lint, static analysis.
2. **APK build and verification (`android build --release` + `android verify`):** packaging, bundle audit, runtime inventory, dex classes, signer.
3. **Emulator HOME-role and instrumentation run:** x86_64 Android 35 SDK emulator checks.
4. **Full AOSP image boot:** Cuttlefish or Pixel 10a (`stallion`) Android 17 image staging and boot.
5. **Real integrations and physical device/owner acceptance:** live services, carrier, hardware audio, and owner sign-off.

See [pixel-release-baseline.md](pixel-release-baseline.md) for Pixel hardware baseline capture.

## Third-party licences and SBOM

```sh
pnpm --filter @repo/app licences                   # Regenerate apps/app/public/licenses/{THIRD_PARTY_NOTICES.txt,third-party-notices.json}
pnpm cli eliza-pin [--commit SHA] [--json]         # Advance eliza.lock.json, build it and regenerate the notices
pnpm cli eliza-pin --prune [--keep N] [--apply]    # List (or remove) the built checkouts of pins no worktree needs
pnpm --filter @repo/app licences --sbom apps/app/artifacts/sbom/alpha.cdx.json
```

See `apps/app/licenses/README.md` for licence inventory inputs and policy.

## Generated files

- `gen/` and `apps/app/gen/` are generated from `spec/` by `pnpm gen`.
- `apps/app/.cache/android-web/` is the Android web bundle audited by `apps/app/scripts/android.ts audit`.
- `apps/app/artifacts/` holds built APKs, R8 mappings, `apk-manifest.json`, and CycloneDX SBOMs.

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

`eliza.lock.json` pins the reviewed upstream `elizaOS/eliza` `develop` commit. Never edit `.eliza`
directly; land shared changes upstream and update `eliza.lock.json` to the reviewed commit.

### Core verification commands

```sh
pnpm check                           # Quint models and Dafny proofs for spec/**
pnpm test                            # Unit and conformance tests
pnpm test:browser                    # Playwright/Vitest browser tests
pnpm lint                            # ESLint (--max-warnings 0) and Stylelint
pnpm no-bun                          # Enforce zero Bun usage across tracked files
pnpm --filter @repo/app licences --check   # Verify third-party notices freshness
pnpm verify                          # Full CI gate (no-bun, build, typecheck, test, browser, check, lint, analyze, selftest)
```

### Browser test runs

Run `pnpm test:browser` locally before finalising a PR. Production flag-off bundle checks run via:

```sh
pnpm --filter @repo/app android web
pnpm --filter @repo/app android audit dist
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
pnpm --filter @repo/app android verify             # Verify APKs and write apps/app/artifacts/apk-manifest.json
```

Omitting `--release` builds debug and instrumentation APKs only; release validation and CI always
include `--release`. Instrumentation APKs are test artifacts, not a second distribution.

### Native JVM unit tests (Robolectric Android 35)

To preload the verified Robolectric Android 35 framework jar (avoiding Maven Central rate limits on CI):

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
pnpm --filter @repo/app aosp stage --target cuttlefish|pixel10a ...
pnpm --filter @repo/app aosp ota check|apply|status|fallback|stock-archive|verify-stock|retain-known-good ...
pnpm --filter @repo/app aosp verify --target pixel10a|cuttlefish --serial SERIAL --user 0 --expected FILE
pnpm --filter @repo/app aosp os --ledger FILE stage|pass|enable|check|start|interrupt|resume|finish|retain-known-good|fallback|drill
pnpm --filter @repo/app release channel|candidate|mirror|plan|sign|publish|custody ...
```

Host JVM checks for AOSP Fresh Presets (including the `OverlayManager` `RuntimeException` fallback):

```sh
python3 apps/app/aosp/branding/provision/test_fresh_presets.py
```

### Pixel 10a production build and OTA

Use the reviewed Alpha commit and its `eliza.lock.json` on the Linux AOSP
host. Run `pnpm install --frozen-lockfile` and `pnpm eliza` with Node 26.
The pinned SDK source lock admits the AOSP project revisions, local manifests,
vendor extraction and patch inputs. Verify the stock factory archive against the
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

Name applicable reviewed source patches with `--patch`. For listener-inclusive
qualification, use the reviewed listener inputs and patches in
[Building the image](../README.md#building-the-image). Keep OS enrollment
disabled in the qualification build. In the admitted AOSP checkout under Bash:

```sh
source build/envsetup.sh
lunch alpha_stallion_phone-cp2a-user
export BUILD_NUMBER="$REVIEWED_BUILD_NUMBER"
m target-files-package otatools-package dist
```

Build a disabled production baseline and a newer compatible update with a
higher build timestamp. Give each its own build number and release record.
Retain the staging output and the
`launcher.json` and `physical-product.json` records. Keep the Alpha, Eliza,
and AOSP revisions, build number, launcher digest, and unsigned target-files
and release-tools digests. The signing custodian needs the same
admitted AOSP tree or a reproducible copy with the stock and patch inputs.
Production Cuttlefish staging needs the x86_64 launcher and enrolled host
package versions, package digests and platform certificate digest. Record
them in the [Cuttlefish descriptor](../apps/app/aosp/cuttlefish.json) when
they are reviewed. Record development Cuttlefish boots as smoke evidence.

On the controlled signing host, review the [signing request schema](https://github.com/elizaOS/eliza/blob/af3d34f32c38ebdfe8caec62b6f9e2b1ff39f644/packages/os/src/image/signing.vibe#L125-L139).
Alpha supplies its descriptor, product, channel and key manifest. Bind the
admitted source, exact target-files hash, executable releasetools, APK signer
map and APEX container/payload maps. Verify the retained release-tools archive
digest before using the tools. Run `pnpm --filter @repo/app aosp sign --request FILE --dry-run`, then
run the same command without `--dry-run` after the reviewed inputs pass.
Keep the signed target-files, OTA archive, AVB public metadata and
`release-record.json`. Generate the flashable image from the signed
target-files. The hosted preserving signer retains the APK, APEX and AVB
keys of its input image. Use full-image signing to establish the production
`user/release-keys` base.

Hand the signed release to the physical operator under
[the build issue](https://github.com/AlphaPhone/alpha/issues/672) and
[the recovery issue](https://github.com/AlphaPhone/alpha/issues/673).
On a backed-up, owner-approved spare, record the signed update, interrupted
update, compatible recovery and stock restore drills. Retain a verified
known-good image and record signed-device and update-engine qualification.
The release custodian stores the qualified OTA with a create-only write under
`signed/os-ota/<sha256>/<32-hex-id>/ota.zip` in the workflow's private release
bucket. Dispatch the [OS publish workflow](../.github/workflows/release-os-ota-publish.yml)
on `main` with `workflow_commit`, `signed_ota_object`, `signed_ota_generation`,
`signed_ota_sha256` and `asset_name`. Approve the protected `release` job
and read back the anonymous archive and manifest.

After all [OS gates](../spec/release/os.md) pass, review the enrollment with:

```sh
pnpm --filter @repo/app aosp enroll --checkout "$AOSP_ROOT" \
  --certificate "$ALPHA_ROOT/apps/app/aosp/signing/public/releasekey.x509.pem" \
  --product-makefile-sha256 "$REVIEWED_MK_SHA" --receipt "$ENROLLMENT_PLAN"
```

Use a fresh receipt path and add `--execute` to apply the approved overlay.
Build and sign the enabled image. Prove an unattended OS update on the
enrolled pilot before expanding deployment.

### Evidence boundaries

Keep verification layers strictly distinct; never claim one proves another:

1. **Workspace verification (`pnpm verify`):** spec proofs, unit tests, browser tests, lint, static analysis.
2. **APK build and verification (`android build --release` + `android verify`):** packaging, bundle audit, runtime inventory, dex classes, signer.
3. **Emulator HOME-role and instrumentation run:** x86_64 Android 35 SDK emulator checks.
4. **Full AOSP image boot:** Cuttlefish or Pixel 10a (`stallion`) Android 17 image staging and boot.
5. **Real integrations and physical device/owner acceptance:** live services, carrier, hardware audio, and owner sign-off.

See [pixel-cutover-baseline.md](pixel-cutover-baseline.md) for Pixel hardware baseline capture.

## Third-party licences and SBOM

```sh
pnpm --filter @repo/app licences                   # Regenerate apps/app/public/licenses/{THIRD_PARTY_NOTICES.txt,third-party-notices.json}
pnpm --filter @repo/app licences --check           # Fail if committed notices are stale
pnpm --filter @repo/app licences --sbom apps/app/artifacts/sbom/alpha.cdx.json
```

See `apps/app/licenses/README.md` for licence inventory inputs and policy.

## Generated files

- `gen/` and `apps/app/gen/` are generated from `spec/` by `pnpm gen`.
- `apps/app/dist/` is the production web bundle audited by `apps/app/scripts/android.ts audit`.
- `apps/app/artifacts/` holds built APKs, R8 mappings, `apk-manifest.json`, and CycloneDX SBOMs.

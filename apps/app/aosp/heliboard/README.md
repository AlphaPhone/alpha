# Alpha OS Pinned HeliBoard OLED Keyboard Module

Standalone, cryptographically pinned AOSP integration for upstream **HeliBoard** (`helium314.keyboard`, GPL-3.0) as the default OLED dark keyboard on Alpha OS Android 17 images, while keeping AOSP `LatinIME` installed as a safe fallback.

## Zero Binaries in Git

No `.apk`, `.jar`, `.so`, or other binary artifact is committed under `apps/app/aosp/heliboard/`. At AOSP image build time, `fetch-heliboard.py` fetches and verifies the exact pinned official release into `${AOSP_ROOT}/external/heliboard/`:

```sh
python3 apps/app/aosp/heliboard/fetch-heliboard.py --aosp-root "${AOSP_ROOT}"
```

To inspect the pinned plan offline without network access:

```sh
python3 apps/app/aosp/heliboard/fetch-heliboard.py --dry-run
```

## Pinned Upstream Release

- Upstream repository: `https://github.com/HeliBorg/HeliBoard`
- Release tag: `v4.2` (`0c60dffb03a4e2e7a37cb82210f5299f93c03979`)
- License: `GPL-3.0` (bundled to `/product/etc/legal/heliboard/NOTICE`)
- Package: `helium314.keyboard` (`versionCode=4201`, `targetSdkVersion=37`)
- IME service: `helium314.keyboard/helium314.keyboard.latin.LatinIME`
- Release APK SHA-256: `69b2b2fb349934371b1ed2d3569541cc0bda987f8aaf5eb5f5b157961f76de86`
- Signer SHA-256: `5ec0a5313aa43558ee75b20b58ccd8194cdbf066df94a43ba288d933d60b86ce`

## Safety & Fallback Guarantees

- `CATEGORY_HOME` is strictly forbidden and checked fail-closed via `aapt2`.
- `android.permission.INTERNET` is strictly forbidden and checked fail-closed via `aapt2`.
- `LatinIME` (`com.android.inputmethod.latin`) is never overridden in `Android.bp`; `AlphaHeliBoardImeOverlay` keeps `com.android.inputmethod.latin` disabled-until-used so first-boot IMMS selects HeliBoard while retaining `LatinIME` for recovery.
- `AlphaHeliBoardOledOverlay` tunes HeliBoard dark mode resources to Alpha OLED `#000000` with `#0000FF` accent.
- `heliboard.mk` conditionally enables `HeliBoard` and its overlays only when `external/heliboard/Android.bp` has been fetched and verified.

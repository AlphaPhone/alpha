# Alpha OS Native Android Suite (Pure Kotlin + Jetpack Compose Material 3)

AOSP product and `system_ext` prebuilt packaging for the 6 pure native Kotlin + Jetpack Compose
Material 3 APKs in `apps/app/android/alpha-native/`. Zero WebViews and zero Capacitor runtime
dependencies are used in the native UI layer.

## Native package definitions

| Soong Module | Application ID | Partition | Overrides | Role |
| --- | --- | --- | --- | --- |
| `AlphaOsSettings` | `ai.alphacompute.os.settings` | `system_ext/priv-app` | none | Seeker/GrapheneOS-style `IA_SETTINGS` homepage entry ("Alpha OS") for Agent, Phone Use, Notification Summaries, Sandboxed Play, and Themes & Navigation |
| `AlphaOverlay` | `ai.alphacompute.os.overlay` | `system_ext/priv-app` | none | Translucent edge-to-edge Ask Alpha system bottom sheet (`ACTION_ASSIST`) and Phone Use live HUD / mandatory human-takeover overlay |
| `AlphaAssistant` | `ai.alphacompute.native.assistant` | `product/app` | `QuickSearchBox` | Native Material 3 Alpha Assistant & Voice app |
| `AlphaNativePhone` | `ai.alphacompute.native.phone` | `product/app` | `Dialer`, `Contacts` | Consolidated native Material 3 Phone & Contacts app |
| `AlphaMessages` | `ai.alphacompute.native.messages` | `product/app` | `messaging` | Native Material 3 SMS/RCS Messages app |
| `AlphaNotes` | `ai.alphacompute.native.notes` | `product/app` | none | Native Material 3 Notes & checklists app |

## Why `system_ext/priv-app` for `AlphaOsSettings` and `AlphaOverlay`

- Stock AOSP Settings (`com.android.settings`) discovers third-party homepage tiles via
  `com.android.settings.action.IA_SETTINGS` (`com.android.settings.category.ia.homepage`) only for
  apps installed on system partitions (`system_ext` / `product` / `system`). Placing
  `AlphaOsSettings` in `system_ext/priv-app` ensures **"Alpha OS"** appears natively inside
  Android System Settings without patching Settings Java UI code.
- `privapp-permissions-alpha-native-suite.xml` grants strictly least-privilege permissions:
  - `ai.alphacompute.os.settings`: `android.permission.CHANGE_OVERLAY_PACKAGES` (to toggle curated
    OKLCH RRO theme packs and navigation-mode overlays live).
  - `ai.alphacompute.os.overlay`: `android.permission.START_ACTIVITIES_FROM_BACKGROUND` (to launch
    target activities cleanly from the system assist overlay).
  - The allowlist is scoped to the Settings and Overlay packages above.

## Image staging

The entries in `Android.bp` describe six prebuilt APKs under `apks/`. The
`--with-native-ui` switch belonged to the experimental cutover. The current
`pnpm aosp suite stage` command packages the apps listed in
[`android/suite/apps.json`](../../android/suite/apps.json). Alpha's launcher
holds the Home, Assistant, Dialer and SMS roles. The suite's Browser and Notes
apps hold their respective roles.

## Verification

```bash
python3 apps/app/aosp/native-suite/test_native_suite_plan.py
```

# Alpha OS Native Android Suite (Pure Kotlin + Jetpack Compose Material 3)

AOSP product and `system_ext` prebuilt packaging for the 6 pure native Kotlin + Jetpack Compose
Material 3 APKs in `apps/app/android/alpha-native/`. Zero WebViews and zero Capacitor runtime
dependencies are used in the native UI layer; every native app speaks to Alpha's resident
background agent and Phase 1 OS bridges over Binder IPC.

## Staged Native Modules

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
  - Zero privileged grants are ever given to `com.google.android.*` or `com.android.vending`, and
    zero prebuilt binary artifacts (`.apk`, `.so`, `.jar`, `.dex`) are committed in git; built APKs
    are staged into `native-suite/apks/` during `aosp suite stage --with-native-ui`.

## Coexistence With Phase 1 Modules

Enable `--with-native-ui` alongside `--full-alpha-next` (or any explicit subset of Phase 1 modules:
`control-bridge`, `notification-assistant`, `sandboxed-play`, `launcher3`, `themes`):

```bash
pnpm --filter @repo/app aosp suite validate --full-alpha-next --with-native-ui
pnpm --filter @repo/app aosp suite stage --target pixel10a --output /tmp/alpha-native-stage --full-alpha-next --with-native-ui
```

When `--with-native-ui` is enabled during staging:
- The native dialer Soong module is named `AlphaNativePhone` (`ai.alphacompute.native.phone`) so
  it never collides with the existing `/product/priv-app/AlphaPhone` launcher (`ai.alphacompute.alphaphone`)
  even when coexisting, while keeping all Phase 1 platform bridges (`control-bridge`,
  `notification-assistant`, `sandboxed-play`, `launcher3`, `themes`) intact.
- Default OS roles (`ASSISTANT`, `DIALER`, `SMS`, `NOTES`) resolve to the native Kotlin/Compose
  application IDs (`ai.alphacompute.native.*`), and legacy thin WebView wrappers (`phone`,
  `messages`, `notes`) are omitted to prevent duplicate `Dialer` / `messaging` Soong overrides.

## Verification

```bash
python3 apps/app/aosp/native-suite/test_native_suite_plan.py
```

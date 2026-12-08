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

The entries in `Android.bp` describe six prebuilt APKs under `apks/`. Enable
pure-native staging with `--with-native-ui` on `pnpm aosp suite validate` and
`pnpm aosp suite stage` (optionally passing `--native-apks-dir DIR` when the
six native APKs live in a separate directory from the thin suite APKs). When
`--with-native-ui` is enabled, `pnpm aosp suite stage` verifies that every
native APK matches Alpha Core's APK signing certificate for `AGENT_IPC` parity,
skips the four overlapping legacy thin apps (`phone`, `messages`, `notes`,
`settings`), removes conflicting stock `overrides` on remaining thin apps,
updates `config_defaultNotes` to `ai.alphacompute.native.notes`, and rewrites
Launcher3's `partner_default_layout.xml` to pin the native flagship activities.
Without `--with-native-ui`, `pnpm aosp suite stage` continues to package all
apps listed in [`android/suite/apps.json`](../../android/suite/apps.json).

## Phone Use HUD and Android Assist

The split Ask Alpha sheet opens the translucent Phone Use HUD inside its
own task. Android can keep the root task behind that sheet visible and
report one activity for each visible root. When two are returned, Core
uses only the exact focused, signed HUD activity. Its offer requires both
activity identifiers from that same Assist invocation to remain visible.
The app also verifies the elected Assistant's signature and requires the
HUD to stay top-resumed on the default display.
[AOSP visible root tasks](https://android.googlesource.com/platform/frameworks/base/+/a38d32bb09756370c5c28d210a051415e85e0be2/services/core/java/com/android/server/wm/RootWindowContainer.java#1560)

With signed Core and Overlay built from `64400dccef`, Android 35 kept the
HUD in front and Photos in a separate visible task. Asked which controls
were visible, Ask Alpha named **Digest**. **Press Digest** and **Press
Phone Use** both returned **Done.** after the same HUD drew the
selected tab. The owner closed the HUD, returned to the split sheet, and
closed it to the same Photos activity. Digest content and session details
stay in the HUD. Close HUD, Stop, Resume and Take Over are owner controls.

With signed Core from `7d3c1056dc` and Overlay from `9d64c2648d`,
Ask Alpha named only **Expand HUD sheet** while the HUD was collapsed.
**Expand HUD sheet**, **Digest**, **Collapse HUD sheet**, and
**Expand HUD sheet** again each returned **Done.** The same HUD redrew
after each press and kept Digest selected on reopening. Closing the HUD
and the split sheet returned to the same Photos activity.

## Verification

```bash
python3 apps/app/aosp/native-suite/test_native_suite_plan.py
```

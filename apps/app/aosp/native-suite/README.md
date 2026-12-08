# Alpha OS Native Android Suite (Pure Kotlin + Jetpack Compose Material 3)

AOSP product and `system_ext` prebuilt packaging for all 21 pure native Kotlin + Jetpack Compose
Material 3 APKs in `apps/app/android/alpha-native/`. Zero WebViews and zero Capacitor runtime
dependencies are used for application UI shells (only `AlphaBrowser` embeds a web rendering
engine for browsing web pages).

## Native package definitions

| Soong Module | Application ID | Partition | Overrides | Role |
| --- | --- | --- | --- | --- |
| `AlphaOsSettings` | `ai.alphacompute.os.settings` | `system_ext/priv-app` | none | Seeker/GrapheneOS-style `IA_SETTINGS` homepage entry ("Alpha OS") for Account & Billing, Provider Keys (BYOK), OOBE, Agent, Phone Use, Notification Summaries, Sandboxed Play, Password Vault, System Updates, and Themes & Navigation |
| `AlphaOverlay` | `ai.alphacompute.os.overlay` | `system_ext/priv-app` | none | Translucent edge-to-edge Ask Alpha system bottom sheet (`ACTION_ASSIST`) and Phone Use live HUD / mandatory human-takeover overlay |
| `AlphaAssistant` | `ai.alphacompute.native.assistant` | `product/app` | `QuickSearchBox` | Native Material 3 Alpha Assistant & Voice app |
| `AlphaNativePhone` | `ai.alphacompute.native.phone` | `product/app` | `Dialer` | Native Material 3 Phone dialer, in-call UI, call history, and voicemail app |
| `AlphaMessages` | `ai.alphacompute.native.messages` | `product/app` | `messaging` | Native Material 3 SMS/MMS Messages app |
| `AlphaNotes` | `ai.alphacompute.native.notes` | `product/app` | none | Native Material 3 Notes, checklists, and voice transcription app (`ROLE_NOTES`) |
| `AlphaContacts` | `ai.alphacompute.native.contacts` | `product/app` | `Contacts` | Native Material 3 Contacts directory app |
| `AlphaBrowser` | `ai.alphacompute.native.browser` | `product/app` | `Browser2` | Native Material 3 Browser (`ROLE_BROWSER`) |
| `AlphaInbox` | `ai.alphacompute.native.inbox` | `product/app` | none | Native Material 3 Gmail / Mail Inbox app |
| `AlphaTelegram` | `ai.alphacompute.native.telegram` | `product/app` | none | Native Material 3 Telegram client |
| `AlphaSlack` | `ai.alphacompute.native.slack` | `product/app` | none | Native Material 3 Slack client |
| `AlphaSignal` | `ai.alphacompute.native.signal` | `product/app` | none | Native Material 3 Signal client |
| `AlphaCalendar` | `ai.alphacompute.native.calendar` | `product/app` | `Calendar` | Native Material 3 Calendar app |
| `AlphaClock` | `ai.alphacompute.native.clock` | `product/app` | `DeskClock` | Native Material 3 Clock, Alarms, Timer, and Stopwatch app |
| `AlphaReminders` | `ai.alphacompute.native.reminders` | `product/app` | none | Native Material 3 Reminders & scheduled tasks app |
| `AlphaCamera` | `ai.alphacompute.native.camera` | `product/app` | `Camera2` | Native Material 3 CameraX photo/video/QR capture app |
| `AlphaPhotos` | `ai.alphacompute.native.photos` | `product/app` | `Gallery2` | Native Material 3 Photos & media gallery app |
| `AlphaMaps` | `ai.alphacompute.native.maps` | `product/app` | none | Native Material 3 Maps & navigation app |
| `AlphaFiles` | `ai.alphacompute.native.files` | `product/app` | none | Native Material 3 Files & document scanner app |
| `AlphaWorkflows` | `ai.alphacompute.native.workflows` | `product/app` | none | Native Material 3 Workflows, triggers, and approvals app |
| `AlphaWallet` | `ai.alphacompute.native.wallet` | `product/app` | none | Native Material 3 Wallet & passes app |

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
  - The allowlist is scoped strictly to the Settings and Overlay packages above.

## Image staging

The entries in `Android.bp` describe all 21 prebuilt APKs under `apks/`. Enable
pure-native staging with `--with-native-ui` on `pnpm aosp suite validate` and
`pnpm aosp suite stage` (optionally passing `--native-apks-dir DIR` when the
21 native APKs live in a separate directory from the Headless Core APK). When
`--with-native-ui` is enabled, `pnpm aosp suite stage` verifies that every
native APK matches Alpha Core's APK signing certificate for `AGENT_IPC` parity,
skips all 18 legacy thin Capacitor apps (zero thin APKs staged), sets
`config_defaultBrowser` to `ai.alphacompute.native.browser` and
`config_defaultNotes` to `ai.alphacompute.native.notes`, and ships the pure-native
Launcher3 `partner_default_layout.xml`.
Without `--with-native-ui`, `pnpm aosp suite stage` continues to package all
legacy apps listed in [`android/suite/apps.json`](../../android/suite/apps.json).

## Verification

```bash
python3 apps/app/aosp/native-suite/test_native_suite_plan.py
```

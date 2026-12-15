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

## Home and the app drawer

The native image ships 21 APKs and pins 19 apps. AlphaAssistant and AlphaOverlay
keep their direct actions, share targets and `MAIN/INFO` entry points without
advertising `MAIN/LAUNCHER`. The Quick Settings tile still opens Ask Alpha.
Android disables only the DocumentsUI launcher alias, leaving the system
document picker installed. The stock module overrides above exclude Browser2
(the WebView shell) while keeping the WebView engine and data providers.
The signed Pixel archive check rejects any of those replaced app modules.

## Why `system_ext/priv-app` for `AlphaOsSettings` and `AlphaOverlay`

- Stock AOSP Settings (`com.android.settings`) discovers third-party homepage tiles via
  `com.android.settings.action.IA_SETTINGS` (`com.android.settings.category.ia.homepage`) only for
  apps installed on system partitions (`system_ext` / `product` / `system`). Placing
  `AlphaOsSettings` in `system_ext/priv-app` ensures **"Alpha OS"** appears natively inside
  Android System Settings without patching Settings Java UI code.
- `privapp-permissions-alpha-native-suite.xml` grants strictly least-privilege permissions:
  - `ai.alphacompute.os.settings`: `android.permission.CHANGE_OVERLAY_PACKAGES` (to toggle curated
    OKLCH RRO theme packs and navigation-mode overlays live) and
    `android.permission.START_ACTIVITIES_FROM_BACKGROUND`.
  - `ai.alphacompute.os.overlay`: `android.permission.START_ACTIVITIES_FROM_BACKGROUND` (to launch
    target activities cleanly from the system assist overlay).
  - The allowlist is scoped strictly to the Settings and Overlay packages above.

## Default runtime permissions and special AppOps

- `default-permissions-alpha-native-suite.xml` (`AlphaNativeSuiteDefaultPermissions`, installed to
  `/product/etc/default-permissions/default-permissions-alpha-native-suite.xml`) pre-grants
  the native packages’ runtime permissions except for `READ_PHONE_STATE` in Messages
  and `RECORD_AUDIO` in Signal. Notes uses the revocable notification grant for
  recording controls. Revoking it makes Notes save and stop capture on leaving.
  Messages requests phone state when the owner chooses a SIM. With no grant, Messages
  uses the Android default subscription when available. All first-boot grants (including Android 14+
  `READ_MEDIA_VISUAL_USER_SELECTED` alongside `READ_MEDIA_IMAGES`/`READ_MEDIA_VIDEO`) use
  `fixed="false"` so every grant remains user-revocable in System Settings. Alpha Core
  (`ai.alphacompute.alphaphone`) receives its revocable `firstBootGrants` separately via
  `/product/etc/default-permissions/default-permissions-ai.alphacompute.alphaphone.xml`.
- `patches/native-appops/` (`alpha-native-appops.patch`, applied idempotently by
  `stagePixelNativeSuite` on top of `alpha-shared-storage.patch`) extends
  `DefaultPermissionGrantPolicy` with `AlphaNativeAppOpsPolicy` to apply one-time, user-revocable
  special AppOps defaults on primary user 0 for unmanaged devices:
  - `ai.alphacompute.native.files`: `OPSTR_MANAGE_EXTERNAL_STORAGE`
  - `ai.alphacompute.native.clock`: `OPSTR_SCHEDULE_EXACT_ALARM`, `OPSTR_USE_FULL_SCREEN_INTENT`
  - `ai.alphacompute.native.reminders`: `OPSTR_SCHEDULE_EXACT_ALARM`, `OPSTR_USE_FULL_SCREEN_INTENT`
  - `ai.alphacompute.os.settings`: `OPSTR_WRITE_SETTINGS`
  Each grant checks `mode == MODE_DEFAULT` and records its own `Settings.Secure` one-time marker so
  explicit owner allow/deny decisions and later revocations are always preserved. `REQUEST_INSTALL_PACKAGES`
  is never pre-granted (`ownersChoices`).
- `patches/provision-oobe/` (`alpha-provision-oobe.patch`, applied idempotently by
  `stagePixelNativeSuite` onto `packages/apps/Provision`) and its companion
  `patches/provision-privapp/` (`alpha-provision-privapp.patch` onto
  `frameworks/base/data/etc/com.android.provision.xml`) turn stock `com.android.provision/.DefaultActivity`
  into a privileged first-boot OOBE trampoline for `ai.alphacompute.os.settings/.AlphaWelcomeActivity`
  (`EXTRA_PROVISION_MODE=true`), locking SystemUI chrome during setup, preserving enterprise/managed/secondary-user
  bypasses, failing safe after at most 2 attempts, and atomically writing first-boot theme, navigation,
  assistant context (`assist_structure_enabled=1`, `assist_screenshot_enabled=1`), keyboard defaults,
  `DEVICE_PROVISIONED=1`, and `USER_SETUP_COMPLETE=1` before disabling itself into Launcher3 Home
  without altering `PROVISION_HOME` / `builtHomeProblems`.

## Image staging

The entries in `Android.bp` describe all 21 prebuilt APKs under `apks/`.
`pnpm aosp suite stage --target pixel10a` defaults to native Alpha Home,
Headless Core and the 21 native APKs. Pass `--native-apks-dir DIR` if the
native APKs live separately from Core. For validation, Cuttlefish or an
explicit module list, select `--with-launcher3 --with-native-ui`.
Native staging verifies that every
native APK matches Alpha Core's APK signing certificate for `AGENT_IPC` parity,
skips all 18 legacy thin Capacitor apps (zero thin APKs staged), sets
`config_defaultBrowser` to `ai.alphacompute.native.browser` and
`config_defaultNotes` to `ai.alphacompute.native.notes`, and ships the pure-native
Launcher3 `partner_default_layout.xml`.
Explicit module lists that omit `--with-native-ui` continue to package all
legacy apps listed in [`android/suite/apps.json`](../../android/suite/apps.json).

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

Messages uses the pure Java codec and send journal from the Eliza revision
in `eliza.lock.json`. Run `pnpm eliza` from the repository root before
building locally. Standalone CI checks out those Java sources at the same
commit. Gradle stages the files in its build directory.

```bash
(cd apps/app/android/alpha-native && ./gradlew assembleDebug testDebugUnitTest lintDebug)
python3 apps/app/aosp/native-suite/test_native_suite_plan.py
```

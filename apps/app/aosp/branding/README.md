# Alpha OS branding layer

This extends the existing Alpha identity and native Android screens. It does not replace
Settings, SystemUI, the keyguard, navigation controllers, permissions or account flows.

## Reused implementation

| Surface | Reused authority | Alpha customization |
| --- | --- | --- |
| Boot animation | Alpha emblem and Denton display font | White mark on Alpha blue, then Alpha Phone |
| Lock/Home wallpaper | Existing Alpha launcher mark and palette; Android WallpaperManager | Alpha starburst artwork on black, shared with the launcher Home screen. Android retains the clock and notifications. |
| Native Settings, Wi-Fi, screen security | Complete AOSP Settings activities and preference hierarchy | DeviceDefault/Material color roles and app label |
| Shade and Quick Settings | Complete AOSP SystemUI controllers, tiles and notification layouts | Shared system palette and Alpha labels |
| Navigation | Existing Android navigation overlays and security gates | Gesture navigation at setup and once per new Pixel OS build, including upgrades from three buttons |
| Keyboard | Complete AOSP LatinIME input engine, languages, suggestions and accessibility | Alpha dark by default and correction of the stock light theme on each Pixel OS upgrade |
| Audio | Standard AOSP `/product/media/audio` ringtone, notification and alarm discovery | Minimalist Alpha OGG Vorbis sound pack (`Alpha_Ringtone.ogg`, `Alpha_Notification.ogg`, `Alpha_Alarm.ogg`) wired via `alpha-audio.mk` and `ro.config.*` defaults |
| First-run setup | Existing Provision enterprise branch, completion and disable logic; existing Alpha account/permission onboarding | An additive welcome step links to the full native Wi-Fi/security screens and then Alpha |

The initial firmware splash and unlocked-bootloader warning belong to Google's signed
firmware. Hardware manufacturer, provider identities, legal notices, security/error colors
and truthful permission text are not relabeled as Alpha-owned services.

## Build and admission

The native Pixel suite stage runs `apps/app/scripts/AlphaBootAnimation.java` with the Android build JDK.
It draws `packages/design-system/brand/mark.svg` and the bundled Denton display font into a stored ZIP,
checks the archive, and records its SHA-256 in the suite manifest. The product makefile installs the same
archive for light and dark boots. The native Pixel release checks both copies in the target files against
this digest before upload. It rejects missing or mismatched files and conflicting animation overrides.

Five explicit overlay packages use unique Alpha identities and a declared priority above
the retained factory overlays. This avoids the duplicate package names used by factory
and automatically generated framework overlays. LatinIME alone uses the static product
overlay path because its theme uses private app attributes.

Provisioning changes under `provision/` retain Android's existing device-owner branch and completion
methods. The main Alpha app remains nonprivileged. The separate existing platform provisioner owns
provisioning and default Home selection; its wallpaper action uses the normal platform API.
Existing user theme preferences are preserved during first-run completion. Applying Alpha
wallpaper/colors is an explicit user action.

Release Pixel images do not stage that provisioner yet: stock Provision runs setup, and Android's
Home role then falls to the one highest-priority Home activity left. `launcher-home-priority/`
lowers stock Quickstep's Home filter to -1, below Alpha's 0, so that activity is Alpha's and no
chooser appears; Quickstep stays installed for recents and as a Home the owner can pick. It is
one of `pixel-image-patches.json`, applied fail-closed by the Pixel builder bake and verified by
every Pixel stage, and `pnpm aosp launcher-check --out` refuses a built product whose Home would
fall to another app.

Component compile, packaged image verification and physical screen checks are separate gates.
Current source/assets are preparation, not evidence that every branded screen is installed
or accepted. Verify light/dark contrast, 200% text, RTL, lock/AOD, shade/Quick Settings,
Wi-Fi, VPN, hotspot, screen security, permissions, accessibility, gestures and the Back/Home button fallback.
Never reset device provisioning or wipe the owner merely to preview the welcome screen.

## Home/Back and keyboard policy

`branding.mk` sets `ro.boot.vendor.overlay.theme=com.android.internal.systemui.navbar.gestural`
so OverlayManagerService activates Android's standard mutable gestural navigation overlay by
default at boot whenever no navigation-mode overlay is enabled (covering both fresh installs
and dirty flashes). The Alpha OS welcome also ensures the gestural overlay during fresh
primary-user setup while `USER_SETUP_COMPLETE == 0` and retries at setup completion if the
overlay service was unavailable at first.

On Pixel, SystemUI selects Android's gesture overlay for the unmanaged primary owner
on each new OS fingerprint, including upgrades that kept two or three buttons. It
keeps writing the old flag for compatibility with earlier builds and the pinned
Pixel signer. The flag no longer suppresses migration. SystemUI saves the fingerprint
under the secure setting `alpha_gesture_navigation_build` only after the gesture
overlay is active and the framework reports mode `2`. The overlay callback confirms
the change when Android refreshes the resources. Failed changes stay pending for
the next navigation update or boot. Managed devices, secondary users and custom
navigation overlays keep their settings.

To switch on an existing phone, open **Alpha Settings → Android settings** under
**About & System**. Search for **Navigation mode** and select **Gesture navigation**
(called **Alpha gestures** on some builds). A later choice survives restarts and
launcher updates until the next OS build.

Android owns the gesture regions and dimensions. `AlphaFrameworkOverlay`
keeps `config_navBarInteractionMode=0` as the recovery fallback when gesture activation is
unavailable.
`home-back-keyboard.patch` keeps its default-off Launcher3 product resource
(`config_alpha_home_back_only`); the `native_ui=true` suite overlay (`branding/overlay/`)
leaves it `false` so Recents and quick-switch work across standalone suite APKs. For
Monolithic Pixel OS images, `launcher-home-back-only/` (split out from the Launcher3
portion of `home-back-keyboard.patch` into `pixel-image-patches.json`) and
`navigation-overlay` (staged by `apps/app/scripts/aosp.ts`) enable
`config_alpha_home_back_only=true` and set `navigation_bar_home_handle_dark_color` and
`navigation_bar_home_handle_light_color` to `#00000000` so upward swipes always return
straight to Alpha Home with no Recents switcher or visible bottom pill bar. A separate
product resource (`config_alpha_hide_taskbar_handle`, default `false` in
`hidden-navigation-handle.patch` and `true` in `AlphaNavigationOverlay`) hides only the
Launcher3 taskbar gesture handle. Standard Alpha image staging includes that render-only
change.

On Pixel, Alpha Keyboard (LatinIME) defaults to **Alpha dark**. On first use of
each new OS build it replaces the stock light theme for the unmanaged primary
user, even if a previous build set `alpha_keyboard_theme_v1`. It saves the
build fingerprint under `alpha_keyboard_theme_build` in the same preference
write as the theme. A selection in **Appearance & Layouts → Theme** records
the current build, including before the first use of the keyboard. Rebooting
or updating the launcher preserves that selection. Other keyboard apps and
non-stock themes stay selected.
The existing Alpha key layout and suggestion strip keep their phone, landscape and tablet
dimensions. The product turns off the stock Contacts notice in every locale. The Contacts dictionary and its permission still follow the owner's settings.
LatinIME's overlay is compiled into its APK through the scoped
`PRODUCT_ENFORCE_RRO_EXCLUDED_OVERLAYS` entry: its private style attributes cannot be
resolved from a separately generated runtime-overlay package. Other packages retain
their normal overlay behavior.

`home-back-keyboard-inputs.json` records each edited file's base and patched SHA-256.
The LatinIME default-theme portion is split out as `keyboard-default-theme/` in
`pixel-image-patches.json` (applied fail-closed by the Pixel builder bake and verified by every
Pixel stage), and `apps/app/scripts/aosp.ts` alone stages `keyboard-overlay` together with the
optional default `ro.boot.vendor.overlay.theme?=com.android.internal.systemui.navbar.gestural` into
every image (deduplicating cleanly when `branding.mk` also sets `=`) and checks both in
`pnpm aosp launcher-check --out`, the Alpha dark default only where the source's LatinIME carries
that patch: Cuttlefish's does not, so it keeps the upstream default theme. Likewise, the Launcher3
Home/Back-only portion (`launcher-home-back-only/`) and automatic SystemUI screenshot
drafts in Ask Alpha (`screenshot-action/`) are listed in `pixel-image-patches.json`, and
`apps/app/scripts/aosp.ts` stages `navigation-overlay` (`config_alpha_home_back_only=true`,
transparent SystemUI home handle colors, and `config_alpha_screenshot_action_enabled=true`) and
verifies them in `launcher-check` and `pilot-input-check`.

## Power and assistant defaults

`AlphaFrameworkOverlay` (`overlay/frameworks/base/core/res/res/values/config.xml`) sets the
default assistant package and long-press Power behavior independently of the optional offline
listener. Power + Volume Up keeps the power menu; `alpha-secure-camera.xml` overlays explicitly
enable `config_cameraDoubleTapPowerGestureEnabled=true` and set `config_cameraGesturePackage=com.android.camera2`;
emergency gestures and short-press keep factory values. Saved assistant and power preferences remain authoritative.
Framework source: `frameworks/base@94b4c163b7dfe5ce3607f7bb8456f9573f7de57d`,
`core/res/res/values/config.xml` and `PhoneWindowManager.java`.

## Keyboard dictation

The stock LatinIME microphone dispatches `CODE_SHORTCUT` to
`RichInputMethodManager.switchToShortcutIme()`, which returns silently when no auxiliary IME is
installed (`packages/inputmethods/LatinIME@afe0d5c261c3a0c88b38894981a7b332da93e7dd`). The
launcher APK supplies `AlphaKeyboardDictationService` and `AlphaQuickSettingsTile` under
`apps/app/android/app/src/launcher/` (alongside `AlphaAssistActivity` and
`AlphaPowerVoiceActivity` in `apps/app/android/app/src/main/`); standalone APKs do not
register the launcher-only tile or dictation service.

The framework overlay `alpha-keyboard-dictation.xml` sets the system voice package. The pinned
framework's `updateDefaultVoiceImeIfNeededLocked()` (`InputMethodManagerService.java`) enables
the preinstalled service and writes `DEFAULT_VOICE_INPUT_METHOD` when its identity changes; the
selected keyboard and a later owner opt-out are preserved. There is no per-phone settings script.
Device acceptance covers Start/Stop insertion, Cancel, Back, field/account switch, lock/call
interruption, password denial, owner opt-out and IME focus while switching.

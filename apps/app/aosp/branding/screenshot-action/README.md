# Automatic screenshot drafts in Ask Alpha

This is an additive source packet for `platform/frameworks/base` revision
`94b4c163b7dfe5ce3607f7bb8456f9573f7de57d` (Android 17). Its reviewed patch hash is
recorded in `manifest.json`. This package does not claim a completed SystemUI/services
build, image boot, or physical acceptance; those belong to separate build and device
receipts.

## Behavior

1. **Capture the app beneath the Ask Alpha overlay.**
   - `WindowManagerService.captureDisplay` / `getCaptureArgs` uses
     `AlphaScreenshotExclusionPolicy` to exclude visible SurfaceFlinger layers owned by
     `ai.alphacompute.os.overlay` (translucent Ask Alpha sheet and HUD) and overlay /
     voice-interaction windows owned by `ai.alphacompute.alphaphone` whenever an
     underlying visible app or wallpaper window exists.
   - Surface exclusion appends safe `SurfaceControl` copies via
     `ScreenCaptureInternal.CaptureArgs.Builder.addExcludeLayers` (preserving any
     caller-supplied `mExcludeLayers`), runs inside `try`/`finally` for both
     non-`SYSTEM_UID` and `SYSTEM_UID` callers, and releases only newly allocated
     copies on `SYSTEM_UID` or error paths, leaving live window surfaces and caller
     handles intact.
   - `ScreenshotPolicy` skips `ai.alphacompute.os.overlay` translucent tasks when
     selecting `topRootTask` and `contentTask`, attributing the screenshot and
     `AssistContent` to the underlying app.
2. **Save normally and offer the saved image as an unsent draft.**
   - The Alpha product overlay enables `config_alpha_screenshot_action_enabled`.
     On the default display, a full-screen capture from the screenshot keys,
     a vendor gesture, Global Actions or the screen capture UI can open Ask Alpha.
     Android still owns capture and MediaStore saving. SystemUI performs no
     second image read, upload or model request. The user decides whether to send.
   - The capture must have an identified app task, a closed notification shade
     and only eligible tasks from one user, including split screen and
     picture-in-picture. SystemUI checks each visible root's top activity and
     owner as well as its child tasks. The activity, focus, window bounds and
     visible task order must still match after capture and before each handoff.
     The draft names the visible activity in the selected task. With App Lock
     enabled, a child task whose real activity belongs to another package or
     cannot be identified has no verified lock state for that activity, so
     SystemUI withholds the draft.
     Provided images, custom save locations, standalone chat, App Lock, known
     wallet, password, authenticator and credential screens, and locked or
     other profiles retain Android's normal controls.
   - The provider accepts one save result for the active screenshot. It checks the
     owner and lock state again before launching. The handoff expires eight
     seconds after the initial request. An intervening Share, Edit,
     Copy, Open, scroll capture, dismissal or newer capture cancels the handoff.
     On success the screenshot shelf yields keyboard focus and retains Share and
     Edit. Failure leaves the normal shelf in place without a retry or chooser.
   - On Core, the explicit `.overlay.AlphaSavedScreenshotService` has first
     access for the open editor. It receives the monotonic request time and a
     one-shot `ResultReceiver`. The intent carries the framework receiver so
     Core can answer without loading a private SystemUI class. Only an explicit
     `RESULT_CANCELED` indicating
     no active editor permits a fallback. No response, an unknown result or a
     duplicate response never starts a second handoff.
   - Without that service or after its explicit decline, SystemUI resolves
     the `.AlphaSavedScreenshot` alias off the UI thread
     in order of `ai.alphacompute.os.overlay`, `ai.alphacompute.native.assistant`
     and `ai.alphacompute.alphaphone`. The app must be an enabled, unsuspended
     system install for the owner. Both service and alias must require
     `android.permission.STATUS_BAR_SERVICE`.
   - The `ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT` intent carries one
     `image/png` MediaStore content URI as data, `Intent.EXTRA_STREAM` and
     `ClipData`, with `Intent.EXTRA_SUBJECT` and
     `ai.alphacompute.extra.SCREENSHOT_SOURCE_PACKAGE`. Both use
     `FLAG_GRANT_READ_URI_PERMISSION`. Only the activity gets
     `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_SINGLE_TOP`.

## Reproduce and verify

Run from this directory with Python 3, Git, JDK 17+, and Android API 36 SDK:

```sh
python3 fetch.py
python3 prepare.py
python3 test_screenshot_action.py
```

On an Android build with this patch applied, run `atest AlphaScreenshotClaimTest`
to check both editor replies through a framework-only extras class loader.
The test exercises the Android parcel boundary. Verifying that the system
keys create one removable draft still requires the running Alpha image.

For read-only source admission on a reviewed `frameworks/base` checkout:

```sh
python3 ../system-entry/apply.py /path/to/frameworks/base --manifest manifest.json
```

Pass `--apply` only on the prepared component build checkout.

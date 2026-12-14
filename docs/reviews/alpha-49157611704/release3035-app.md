# [Alpha #3035](https://github.com/AlphaPhone/alpha/pull/3035) · App and launcher review

**One recovery defect needs disposition before sign-off.** Reviewed the fixed snapshot `bba764c9be` against `main` at `3ee18dad6e` and compared it with `develop` through `c85071af18`.

## Finding

**Android misses the pre-boot failure journal entry.** `apps/app/src/platform/homeRecovery.vibe:44` invokes `ElizaSystem.recordRendererFailure` and swallows a rejected or missing method. Eliza `6286eaff0007` declares the method in `packages/os-bridges/src/bridges/definitions/system.ts`, but neither that revision’s Android `SystemPlugin.kt` nor Alpha’s registered `AlphaSystemPlugin.java` provides the Capacitor method. The fake in `apps/app/test/fakes/settings.ts:292` returns success. This violates the recording requirement in `spec/app/startup/recovery.md` when the app chunk cannot load. Reload and Switch Home can still work. The Android no-WebView path separately calls `CrashLog.recordRenderer` directly.

Recommend exposing the narrow startup journal bridge in Alpha, accepting only the expected startup and FailedToStart pair, and verifying registration and one journal write in an Android test. The pinned SDK already implements `CrashLog.recordRenderer`. Avoid passing arbitrary renderer text or changing the historical SDK pin. If the snapshot must stay fixed, record the limitation explicitly before authorizing private testing.

## Other checks and rollout scope

- `main.tsx` imports the failure UI before loading the app chunks. The early coordinator checks Home ownership on appearance and each attempt, retires stale callbacks, and tries Home chooser, default apps, then Android Settings. The native handoff checks the foreground, unlock, assistant surface and Home role. The SDK supplies both launch and role reads. The no-WebView screen offers diagnostics and a guarded handoff after the existing bounded stale-provider recovery.
- Startup panels attach only on launcher and monolith surfaces. Standalone navigation restores the current task after launching a sibling. Existing startup tests and captures cover Reload, refused destinations, losing the Home role and draft recovery. Synthetic tests do not establish device behavior or the missing native journal hook.
- Both release endpoints pin Eliza `6286eaff0007`. Later `develop` uses `df0268bb55` with the Drive changes and Slack guidance split. Do not pull in that SDK solely to obtain newer app fixes. The later `dfe6663bf5` tests show that a delayed verification can overwrite a changed or removed provider key in this snapshot. Avoid concurrent provider-key edits during a private drill and include the fix before wider rollout. Later standalone Maps credits, Browser confirmation and empty Classic Home fixes are also outside the snapshot.

Static app review only. App, agent and UI diff whitespace checks were clean. No builds, tests, API calls or deployment actions. Hosted CI, signing identity, workflow pause, device upgrade and release availability remain separate verification steps.

## Follow-up verification

Both SDK pins, `6286eaff0007` and `df0268bb5566`, use SystemPlugin extending Capacitor Plugin. Neither Android class exposes the declared renderer journal method. Capacitor 8.5.2 indexes public annotated methods including inherited ones. The JavaScript delegation calls the same missing native method. MainActivity registers AlphaSystemPlugin. The separate standalone ThinSystemPlugin does not supply an implementation either.

`fix3035.patch` targets the Alpha launcher and its Robolectric test only. AlphaSystemPlugin is identical in `bba764c9be` and `c85071af18`. Both pins supply CrashLog.recordRenderer. The proposal leaves the signer SDK and standalone builds unchanged. The test invokes the Capacitor method through PluginHandle and reads the local journal. No patch application, builds or tests were run.

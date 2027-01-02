# Alpha

[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/AlphaPhone/alpha/badge)](https://scorecard.dev/viewer/?uri=github.com/AlphaPhone/alpha)

A complete mobile agentic operating system, built by
[Alpha Compute](https://alphacompute.ai).

Alpha is a personal AI agent that lives on the phone itself. Tap **Ask
Alpha**, type or talk, and the agent works across mail, calendar, maps,
notes, photos and files, and asks before it does anything that matters. The
agent, its memory and its database run on the device; a cloud account
supplies model inference, speech and Gmail.

![Alpha on a phone: Home with the Ask Alpha bar and app grid, Calendar with a natural-language rescheduling prompt, and Inbox with the floating Ask Alpha pill](docs/assets/alpha-screens.png)

## Contents

- [Try Alpha on your Android phone](#try-alpha-on-your-android-phone) ([Verify your download](#verify-your-download))
- [Local mode and privacy](#local-mode-and-privacy)
- [Get involved](#get-involved)
- [Architecture](#architecture)
- [Setup and checks](#setup-and-checks)
- [Operating Alpha](#operating-alpha) — [Screen awareness](#screen-awareness) · [Linux CLI bridge](#linux-cli-bridge) · [The public site](#the-public-site) · [Alpha Cloud](#alpha-cloud) · [Building the image](#building-the-image) · [The phone: flashing, checks and rollback](#the-phone-flashing-checks-and-rollback) · [Releases](#releases)

## Try Alpha on your Android phone

You can install the Alpha launcher APK on a regular Android phone today without
flashing a custom OS:

- **Download:** grab the current signed APK from the `apkUrl` field in
  [`alpha-update-stable.json`](https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-update-stable.json).
- **Android version:** the APK build sets `minSdkVersion = 29` (Android 10) in
  `apps/app/android/suite/build.gradle`; handset and launcher-update checks are
  verified on **Android 14 or later**.
- **Stock Android vs. Alpha OS:** on stock Android, the launcher, Ask Alpha,
  mail, calendar, maps, notes, photos, files, browser, clock, reminders,
  workflows, and on-device Local AI work out of the box. Agentic **Phone**,
  **Contacts**, and **SMS** require Alpha OS (AOSP-only system roles and
  privileged integration).
- **Accessibility permission:** Android asks for the accessibility permission
  so Alpha can draw the floating Ask Alpha overlay and, when you turn on
  **See screen**, read the controls visible on your screen.
- **Updates:** launcher updates arrive inside the app via
  **Settings → General → Install update**.

**Installing Alpha OS on a Pixel 10a?** Start at [GitHub Latest](https://github.com/AlphaPhone/alpha/releases/latest).
If it shows a pause notice, wait for a signed factory image there. The nine
images through v1532 have automatic OS updates disabled and are kept for recovery.
If you already use Alpha OS, keep your installation. Launcher updates arrive separately.

### Verify your download

Before installing a sideloaded APK or flashing a Pixel image, verify it against
the published release metadata:

1. **Check the APK SHA-256 digest** — run `sha256sum alpha-phone-<version>.apk`
   and confirm it matches the `sha256` field in
   [`alpha-update-stable.json`](https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-update-stable.json).
2. **Check the signing certificate** — run
   `apksigner verify --print-certs alpha-phone-<version>.apk` and confirm the
   SHA-256 certificate digest matches `signerSha256` in
   `alpha-update-stable.json`.
3. **Verify Pixel OS images** — on the
   [GitHub release page](https://github.com/AlphaPhone/alpha/releases/latest),
   each completed release publishes `avb_pkmd.bin` (the AVB public key),
   `release-record.json`, and `alpha-release-bundle.json` (which indexes the
   SHA-256 digest of every download).

## Local mode and privacy

Alpha's agent, memory, and database run on your phone. For inference, you can
run in **Local AI** mode (**Settings → Local AI** or **Account → On-Device**):

- **On-device text inference with no silent cloud fallback:** in local mode, the
  language model runs locally on the phone with `llama.cpp`, and a text turn is
  answered on the phone or not at all — it never falls back to Alpha Cloud or a
  paid provider ([`spec/agent/index.md`](spec/agent/index.md),
  [`spec/app/account/provider.md`](spec/app/account/provider.md)).
- **Network and RAM guards:** on-device models download only over unmetered
  networks (Wi-Fi) unless you explicitly approve cellular/metered data, and only
  when your phone has enough RAM (otherwise **Settings → Local AI** marks the
  model **Needs more RAM** and keeps Download and Activate unavailable).
- **What still uses Alpha Cloud when signed in:** signing in is not required for
  local text, but while you are signed in, some features (such as describing a
  shared photo, or cloud-backed mail, calendar, and Slack integrations) still
  use Alpha Cloud. The app explicitly shows where each feature runs rather than
  claiming all AI stays on the phone.

## Get involved

- [Good first issues](https://github.com/AlphaPhone/alpha/issues?q=is%3Aopen+label%3A%22good+first+issue%22) — starter tasks across docs, site, and tooling
- [Discussions](https://github.com/AlphaPhone/alpha/discussions) — ask questions or propose ideas
- [Contributing guide](CONTRIBUTING.md) — repository layout, conventions, and checks
- [Security policy](SECURITY.md) — how to report vulnerabilities privately
- [Report a bug](https://github.com/AlphaPhone/alpha/issues/new?template=bug_report.yml) or [share a device report](https://github.com/AlphaPhone/alpha/issues/new?template=device_report.yml)

## Architecture

Alpha is built on the [Vibestack](vibestack/README.md)
toolchain: requirements as stories and rules with their Quint in
[`spec/`](spec/index.md), a generated and proved core, the shell in VibeLang
on Effect, and the interface in React on one design system.

| Path | Holds |
|---|---|
| `spec/` | The one spec tree: the product, and a directory per app or package |
| `apps/app` | The phone's interface: Home, the built-in apps and Ask Alpha |
| `apps/site` | Alpha's public page at alphaphone.dev, with the phone walkthrough of [`spec/site/`](spec/site/index.md) |
| `packages/design-system` | Alpha's design tokens, built into Tailwind's theme |
| `packages/ui` | Alpha's shared React components, with generated stories |
| `vibestack/` | The toolchain, with [its guide](vibestack/README.md) |

The on-device agent, the Android device package and the hosted services
are the open-source [elizaOS](https://github.com/elizaOS/eliza) packages on
its `develop` branch, eliza's Vibestack line, at a pinned commit.
The [SDK lock](eliza.lock.json) pins the production build. At
`5d83ada8add`, Alpha's production agent starts and serves its route inventory
with the merged [Inbox route fix](https://github.com/elizaOS/eliza/pull/41775).
Run `pnpm --filter @repo/agent build` after a pin change to check the bundled
agent and its allowed actions.

## Setup and checks

Needs Node 26, pnpm 10.24.0, Dafny 4.11 and `openssl` on the `PATH`.

```sh
pnpm install
pnpm eliza    # once per pinned commit: clone, install and build eliza (a few minutes)
pnpm dev      # Studio, and the app over eliza's agent and cloud, started for this run
pnpm check    # models, proofs, types, tests, traces and each page explored
pnpm verify   # includes the pnpm-only check
```

`pnpm eliza` builds the commit `eliza.lock.json` pins outside the repository, in
`~/.cache/alpha/eliza-vibestack/<commit>` (or the directory `ALPHA_ELIZA_DIR`
names), and links it as `.eliza`; every worktree shares that build, and
typecheck, test, build and dev say so where it is missing. `pnpm dev` builds
the agent pack as `@repo/agent` does for the phone, then starts eliza's cloud
command and that pack's agent, with every plugin and action the phone's pack
allows, as processes of that run, with a scripted model in place of a paid
one, and stops them with it; the journeys run the same pack.
`ALPHA_DEV_MODEL=cerebras` asks Cerebras's own API on the owner's key
instead, so the agent's real tools run on a real model. `ALPHA_PHONE=1 pnpm dev`
reaches them through the fake phone's plugins, so Home draws Phone, Messages
and Contacts as on an Alpha image, though sign-in, Calendar, Files and Cloud
speech are then the fake phone's. `ALPHA_FAKES=1 pnpm dev`
serves the app over the journeys' fakes instead, and `ALPHA_FAKES=phone` over
the fake phone's plugins.

A new pin's checkout is cloned from the checkout built last beside it, so
`pnpm eliza` fetches only eliza's new commits. `pnpm cli eliza-pin --prune`
lists the checkouts of other pins that no worktree links or pins, keeping the
two built last (`--keep N`), with the agent packs that borrow their objects;
`--apply` removes them.

The quick loops, from the narrowest:

```sh
ALPHA_FAKES=1 pnpm --filter @repo/app dev                   # the page alone, over the journeys' fakes: no agent, cloud or Studio
pnpm --filter @repo/app exec vitest run test/calendar       # one area's journeys: the files whose names hold `test/calendar`
pnpm --filter @repo/app exec vitest run --project browser test/calendar
pnpm cli qa run                                             # the QA matrix over the real agent and a fake phone
```

The app's Vitest module cache, `.cache/vitest/modules` in `apps/app`, outlives a pin:
only eliza's files and Alpha's files that import `@elizaos/…` are compiled
again. The app's journeys run one fork per 3 GiB of the memory they may use, at most
a core less than the machine has; `--maxWorkers N` overrides it.

Agents start with [AGENTS.md](AGENTS.md); the spec format is in
[SPEC.md](SPEC.md) and the repository's map in
[CONTRIBUTING.md](CONTRIBUTING.md).


### Shared website twins

Start [vibestack-emulators](https://github.com/SlopDotCash/vibestack-emulators) in a trusted checkout with `pnpm install --frozen-lockfile` and `pnpm start`. On the same machine in Alpha after `pnpm eliza`, run

```sh
export VIBESTACK_EMULATORS_DIR=/absolute/path/to/vibestack-emulators
pnpm cli emulate twins gmail gcal --run alpha-demo --json
pnpm cli emulate twins --browse --json
```

Omit site names to list the entire catalog. The command imports QA code from the specified checkout and returns browser and API links in `data.sites`. Set `VIBESTACK_TWINS_URL` or pass `--url` to use another local origin. The default is `http://127.0.0.1:4319`. With `--browse`, Alpha's pinned Eliza walkthrough engine drives Chromium using a deterministic planner. Each search runs in a separate synthetic session after demo sign-in and verification. The driver checks the visible result and API state, resets the temporary session and reports the verified sites. It needs no model key.

In a disposable Android emulator with ADB enabled, forward the local port with `adb -s emulator-5554 reverse tcp:4319 tcp:4319` using its actual serial. Open a returned URL in the test browser, use demo sign-in, and keep approval prompts with the person. Remove that forwarding with `adb -s emulator-5554 reverse --remove tcp:4319` when done.

### Shared weather API

Start the local provider from the same trusted checkout or unpacked emulator bundle as the websites.

```sh
node "$VIBESTACK_EMULATORS_DIR/emulators/providers.ts" open-meteo --json
```

In another terminal at Alpha’s root, set `OPEN_METEO_BASE_URL` to the loopback origin printed in `environment`. Use its actual port in the command below.

```sh
OPEN_METEO_BASE_URL=http://127.0.0.1:4321 pnpm --filter @repo/agent test test/contacts-weather.test.ts
```

The same test uses Alpha’s local fixture by default. With the shared provider running, it maps this origin to Alpha’s existing `ALPHA_WEATHER_BASE_URL` for one agent instance and keeps both fallback endpoints on loopback. It checks a two-day forecast and an unknown location through `WEATHER_LOOKUP`. To use the same provider from a local Alpha agent, set `ALPHA_WEATHER_BASE_URL` to that loopback origin in the agent process. Stop the provider with Ctrl+C.

## Operating Alpha

APK builds, emulator HOME-role tests, an AOSP image boot, real integrations
and device or owner acceptance are separate results; record each on its own,
and never one as proof of another.

### Screen awareness

Ask Alpha describes visible, labeled controls in Alpha's launcher renderer
from the view in front. A named press or fill uses that view's own handler
and expires when the observed visit changes. The screen story defines
the rules for withheld views, secrets and owner review.
[Screen awareness story](spec/app/assistant/context.md#story-let-my-agent-see-the-screen-in-front-and-work-its-controls)

For a keyboard check, capture Ask Alpha while the prompt is still in the
editor. The input and Send button should sit above the visible keyboard.
Minimize the sheet to capture the result separately. On the API 36 lab
emulator with gesture navigation and HeliBoard, Core from `ab413fed8d`
and standalone apps from `84b2c7db67` shared the lab signing key. Ask
Alpha listed **Search reminders**, filled it with **Cosmos** and pressed
**Clear**. On the narrow Calendar screen it refused the absent **Search
events** button. It opened **Choose date: December**, named the month
and year fields, filled **Calendar year** with **2027**, pressed
**Previous month** and closed the panel. No event was saved.

On Android 35, the debug Core from `fe892f885c` was verified and installed
with the lab signer. The floating pill drew over the Files permission screen.
The four corner samples matched the adjacent background. The Alpha mark
opened the sheet without focusing the composer, and **Type** opened the
same sheet with the **Message Alpha** field focused. The lab temporarily
enabled the Core accessibility service for the ambient pill and restored
the original Android settings after the run.

The same check passed with signed Core from `48d039997d` and again from
`5ce54d23f7`. All four corner samples matched the surrounding Files
permission page. The mark opened the sheet without focusing it, and
Type focused the native Message Alpha field.

On the same Android 35 lab, the verified split overlay APK from
`5c2e79baae` drew its two rounded top corners over the same dimmed Photos
background with no separate outline or shadow. It exposed one idle
**Talk** button and a native **Message Alpha** field. The owner typed
**Fill Message Alpha with Split local unsent fixture**. The literal
appeared in the mounted field and stayed unsent. Dismissing the sheet
returned to the same Photos activity. With the earlier Core from
`fe892f885c`, the Quick Settings tile opened the standalone fallback
and returned to Photos when dismissed. That mixed-version test did not
exercise the live Core handoff. The lab restored its original tiles.

With signed Core and the split overlay from `e048743be6`, the expanded
split sheet hid the ambient pill while its window was active. The sheet
showed clean rounded corners and one **Talk** control. A tap where the
ambient pill had intercepted it reached the native **Message Alpha**
field. Its exact local draft stayed unsent, the microphone permission
stayed denied, and dismissal returned to the same Photos activity.

The signed standalone sheet from `61e35c4a83` kept the rounded corners
and one **Talk** button over the same Photos view on Android 35.
**Describe the screen** gave the sheet's local unavailable answer.
**Fill Message Alpha with Split local unsent fixture** put the exact text
in the mounted composer and left it unsent. Dismissing the sheet returned
to Photos with microphone permission still denied.

With the signed standalone sheet from `65ec6c0023`, the surface and the
three-button navigation inset matched over the same Photos activity in
**Ink Dark** and **Crisp Light**. The lab held Android in light mode,
verified the navigation icons against each palette, and restored the
original **Tokyo Night** setting. Dismissing Ask Alpha returned to the same
Photos activity with media and microphone permissions still denied.

With signed Core and communications APKs from `565f3025ab` on Android 35,
Phone and Messages and the standalone Phone, Messages and Contacts views
kept their bottom controls with Accessibility off. A direct tap reached
Phone's center **Contacts** tab. The elected Android Assistant opened Ask
Alpha over the same activities and described the native Phone and Messages
controls. Closing Ask Alpha returned to the same standalone Contacts activity.
Switching to Notes brought the resting Ask Alpha pill back. On the same
build, the pill also returned after the foreground Phone process exited.
Phone kept its bar through a quiet 132-second visit.

With signed Core from `6559db8f02`, the same tile opened the live elected
Assistant over the Photos scan without replacing the foreground Photos
activity. The scan came from a synthetic JPEG chosen in Android's picker.
In one conversation, **Press Searchable PDF** and **Fill Page 1 line 1
with Typed OCR fixture** both returned **Done.** Hiding Ask Alpha showed
the exact text in the unsaved review. **Cancel searchable PDF** returned
to the original OCR text. Gallery access remained denied and the lab
restored its original tiles.

With signed Core from `4c6f601994`, Ask Alpha used **Searchable PDF**,
**Cancel searchable PDF** and **Cancel scan** in one conversation.
Each returned **Done.** The final readback was the same Photos activity
with the scan closed and gallery access still denied.

With signed Core and Photos from `df46b01ee1` on Android 35, the owner
opened a synthetic library clip in **Edit video**. Two **Press Crop
video** requests displayed the crop at 130% and returned to 100% on the
same player. The original file kept the same digest. The lab removed
the fixture and restored the original media permissions. With signed
Core and Photos from `84a9ec367a`, **Press Rotate video** rotated
the same player by 90 degrees. **Fill Start seconds with 5** and
**Fill End seconds with 20** confirmed after the paused player sought to
the requested endpoint. The original clip kept the same digest.

On the same Android 35 lab, signed standalone Assistant from `9088330536`
paired with signed Core from `6559db8f02`. Ask Alpha opened and closed
**Threads** and **Runtime status** on the same Assistant activity and
confirmed each press. **Fill Message Alpha in the Assistant app with
Standalone synthetic unsent** changed the mounted standalone field.
The confirmation omitted the draft text. **Fill Message Alpha with Core
synthetic unsent** in the Core sheet changed only its own field. The
visible drafts stayed separate and unsent, and microphone access stayed
denied. The first build crashed in Threads because Android's action
callback lacks Compose's animation clock.
[Compose animation state](https://developer.android.com/develop/ui/compose/state-hoisting#ui-element-state)

With signed Core from `da28b9f844` and Assistant from `6a5fc4129c`, the
owner opened the empty manual voice fallback with microphone access denied.
Ask Alpha described **Close voice input** as the available control. The
press returned **Done.** Android showed the same conversation and the same
unsent composer text. The lab restored the original permission flags.

With signed Core and native Assistant from `d68380d52d`, **Fill Voice
prompt in the Assistant app with** put the exact synthetic text in the
mounted manual fallback while microphone access was denied. The confirmation
and **Describe the screen** omitted the typed text. The owner closed the
fallback and Android showed the same standalone conversation with its
separate unsent composer draft. The lab restored the microphone flags.

With signed Core and standalone Assistant from `fddc213e23`, Ask Alpha
pressed **New** in the open **Threads** drawer. The same activity showed
the empty conversation, and reopening the drawer showed one new thread.
After filling **Message Alpha** with a synthetic unsent draft, Ask Alpha
described **Close threads** alone and refused another **New** request.
The same drawer and unsent draft remained in place.

The shared launcher composer can stay inside an ordinary menu, sheet,
dialog or choice list that offers it. The browser journeys exercise Notes,
Calendar, Workflows, World Clock, Reminders and an alarm's Snooze duration.
The launcher journeys describe the open Calendar editor through both typing
and Talk and leave out its unsent field value. They also exercise a Notes
checklist with 60 items. An exact typed fill and a spoken button press each
keep their requested control in the bounded turn, show the normal review,
and apply to the correct mounted row after approval.
The resident integration walks Home and all 18 initial launcher views. It
checks the actual context sent for 17 surfaces, including the two public
Wallet tabs, and the two blocked sign-in surfaces. It uses a scripted
inference response. The Wallet projection shows the two tab labels and
their selection, plus **Receive** when available. The mounted journey
switches tabs and confirms the live selection. A pristine transfer sheet
offers **Close transfer draft**. Typing into it withdraws the offer. With signed
Wallet and Core from `f199482033`, Ask Alpha read both tabs and their
selection on Android 35. In the same conversation, **Press Passes &
Cards** returned **Done.** Android showed that tab selected and opened
its pass deck.
With signed Wallet from `385581dea5` and Core from `15db902b0e`, **Press
Add pass** opened the manual pass form on Android 35. Ask Alpha named
**Close add pass** and **Pass title**. In a fresh conversation, **Fill
Pass title with Alpha Prototype Pass** set the exact value in the same
unsaved draft. Core reported that it could not confirm the action. A
read of the mounted field verified the value.
With Wallet from `105bb23223` and signed Core from `cc1d1d0cc2`, Ask
Alpha opened the manual form through **Add pass** and filled **Pass title**
with **Alpha Device Synthetic Pass**. It confirmed both actions. Android
showed the exact title in the unsaved draft. The owner closed the form
and returned to **Passes & Cards**.

With signed Core from `7f49a77f98` and Wallet from `8dfbd067c9`,
**Add pass**, **Event ticket**, and **Fill Pass title** all returned
**Done.** The mounted form showed Event ticket selected and the exact
synthetic title. The owner discarded the draft and returned to
**Passes & Cards** without saving it.

`pnpm cli qa surface` lists which capabilities have journeys and model
matrix cases. A model matrix run needs a model or a queued inference
fixture that generates the expected tool calls. The default scripted
provider echoes an unconfigured request.

To use a local OpenAI-compatible model, start a server that supports streamed
chat completions and tool calls on the same host as the harness. Use its
exact model ID after `#` in either command.

```sh
ALPHA_DEV_MODEL='http://127.0.0.1:18461/v1#qwen2.5-7b-instruct' pnpm dev
ALPHA_DEV_MODEL='http://127.0.0.1:18461/v1#qwen2.5-7b-instruct' pnpm cli qa run
```

The harness accepts HTTP on `127.0.0.1` or `[::1]` with an explicit port
and the path `/v1`. A keyless loopback model runs through the resident
agent’s local provider. The harness forwards the model ID and conversation
to that server without an authorization header. Hosted models and the
free account billing checks use the cloud path. Use synthetic data since QA records
model output and tool arguments. Leave `ALPHA_DEV_MODEL` unset for scripted
journeys.

For a live launcher check, run the following against that server. The
launcher mounts over the QA phone boundary. Check the recorded operations
and resulting field value, since the model's reply alone cannot establish
that a control worked.

```sh
ALPHA_DEV_MODEL='http://127.0.0.1:18461/v1#qwen2.5-7b-instruct' pnpm cli qa run --only screen.open-clock,screen.see-clock,screen.press-add-city,screen.see-city-sheet,screen.fill-city-search,screen.see-editable-city-fields,screen.replace-city-search --jobs 1 --no-cache
```

For a split Android debug build, use the same checkout for Core and the
native suite. Run the commands in either order. Both create or reuse the
debug key in the generated `.android-user` directory under
`apps/app/android`. The example leaves out
Telegram credentials. For direct Gradle diagnostics in the generated
Core project, set `ANDROID_USER_HOME` to that same absolute directory.
A different signer prevents signature-protected communication with Core.

```sh
pnpm --filter @repo/app android build --without-telegram --flavor core
(cd apps/app/android/alpha-native && ./gradlew assembleDebug)
```

Use an empty disposable emulator for the following checks. They switch
apps, take screenshots, and exercise the microphone. Start with no draft
or active chat turn. Select Core as the assistant and enable its
accessibility service. Finish the welcome screens, grant microphone access
to Core and Assistant, and wait for the resident agent to start. Replace
both example identifiers with the AVD name and serial for that emulator.

```sh
pnpm cli qa native --only floats-native-apps,stowed-over-app-bar-apps,calendar-dock-and-back,hidden-on-lock-screen --serial emulator-5632
pnpm cli suite emulator-e2e --overlay-lab --target all --avd AlphaReview --serial emulator-5632
```

The first command checks all 20 native launchers. Camera and the full
Assistant screen keep the resting dock hidden. Phone, Messages and Contacts
reserve a small pill above their controls. A missing app or unavailable
lock screen leaves the run incomplete. The second command also opens Ask
Alpha over Android Clock, Calendar and Photos or Gallery. It toggles See
screen, stages and removes an unsent screenshot, restores consent and
checks the microphone handoff. After any interruption, check the reported
consent and recording state before continuing. A changed account, window
or draft can prevent safe cleanup.

For the `live-*` journeys, use a separate disposable API 36 emulator
with accessibility services off. Keep accessibility enabled for the
overlay lab above.
These journeys inspect the focused window with `uiautomator dump`, which
can disconnect an accessibility service and close the sheet it hosts.
The driver checks before each inspection and leaves those settings
unchanged.

Install Core, Alpha OS Settings and Clock from the same Android
foundation Core run, signed with one lab key. Grant Core permission
to display over other apps.
Use the `android-core-lab-apks`, `alpha-native-settings-debug` and
`alpha-native-companion-debug` artifacts. Core needs the signed Settings
provider to read the See screen preference. Finish Alpha's welcome setup
on the disposable emulator before invoking Ask Alpha.
Select Core as the assistant, enable See screen, and start a fresh chat
with an on-device model ready. Select gesture navigation and enable the
on-screen keyboard even when the emulator has a hardware keyboard. Leave
Clock on Alarms with no alarms or world cities. Replace the example serial
with the emulator's serial.

```sh
pnpm cli qa native --only live-clock-city --serial emulator-5594 --timeout 220
```

The driver types only in Ask Alpha. It checks the reply about Alarms,
the transitions to World and Add city, the panel and field the model
identifies, and the separate London field and result. It checks that
Ask Alpha can identify the first result by position and stops before
selecting the city. The resident can answer explicit control listings
and handle literal commands locally without model generation.

The same command accepts one of the following journeys in place of
`live-clock-city`. Put the named native app in front on the same disposable
emulator and start with a fresh Ask Alpha chat. Use empty test accounts
and the English UI. The draft checks open the editor, ask Core to name its
visible controls, then compare the Android text fields before and after
a completed fill. Each turn needs two consecutive observations of the
same matching reply while Core is idle. A draft stays open unless the
journey explicitly checks its cancellation. The driver leaves review
decisions to the tester and never presses Save, Continue or Allow.

Messages can restore a draft when Start chat opens, even with Messages
access off. If any field already contains text, the check stops before
asking Alpha to fill Recipient. It leaves the draft intact and keeps its
contents out of the report.

Some journeys require a decision on the emulator for each reviewed change.
The driver reports when it sees the expected review unless you use `--json`,
which leaves the prompt on the emulator only. Check the app, action and
proposed value before deciding. The driver never presses Approve or Decline.
A pass requires the matching review, a fresh response and the expected
change in the app. For a fill, only the target field may change. An
unanswered review, a refusal or a changed foreground cannot pass.

| Journey | Starting screen | Expected change |
| --- | --- | --- |
| `live-hud-navigation` | Phone Use HUD expanded and idle with no active lease | Reads the available controls, switches to Digest, collapses and expands the sheet, then returns to Phone Use |
| `live-assistant-threads` | Standalone Assistant with no conversations or drafts | Threads opens, Ask Alpha identifies the drawer, then returns to chat |
| `live-assistant-search` | Empty standalone Assistant chat | Opens Search chat, fills the private search field with Orchid and closes it without sending |
| `live-assistant-matches` | A local test chat containing only two synthetic turns, Orchid first and Orchid second. Open Search chat with no query or draft. | Searches for Orchid, moves from the first match to the second and back, then closes search without sending |
| `live-assistant-voice-close` | Empty manual Voice prompt with microphone access denied, opened from an empty standalone Assistant chat | Identifies the panel and closes it, returning to the empty chat |
| `live-assistant-voice-draft` | Reopen the empty manual Voice prompt with microphone access denied | Fills Voice prompt with Orchid, leaves it unsent and checks that Ask Alpha offers only Voice prompt while the draft is present |
| `live-assistant-draft` | Standalone Assistant with an empty composer | Ask Alpha opens and identifies Runtime status, closes it and fills Message Alpha with Morning without sending |
| `live-settings-updates` | Alpha OS Settings hub with System updates visible above the bar and Core connected | Opens System updates, reads Back and Refresh update status, refreshes the displayed status and returns without starting an update |
| `live-settings-local-ai` | Alpha OS Settings hub with Local AI visible and Core connected | Ask Alpha opens Local AI, identifies the status controls and returns to the hub without changing models |
| `live-phone-keypad` | Recents with Call Log access and an empty test call history | Reads the empty keypad, enters 2, checks the readout and call button, clears the digit with Backspace and returns to Recents without calling |
| `live-phone-contacts` | Phone on Recents with Call Log and Contacts read access, no calls or contacts and an empty search field | Opens Contacts, searches for Orchid and clears the search. Enters Robin in Name alone, lists the fields without reading the name back and leaves Save disabled. |
| `live-clock-timer` | Alarms with no alarms or timers, a blank timer label and the default five minutes | Opens Timers and New timer, reads the field and all six steppers, changes Minutes to 06 and back to 05 and returns to the empty list without starting a timer |
| `live-clock-countdowns` | Timers showing two paused test timers, Maple above Birch, with plenty of time remaining and all six presets and both cards fully visible | Checks the preset labels and the two Resume buttons by position, resumes row two, then pauses Birch while Maple stays paused |
| `live-clock-stopwatch` | A reset stopwatch | Starts, records one lap, pauses, resumes and pauses again with the lap retained |
| `live-clock-edit` | Two disabled one-time test alarms, Orchard at 8:30 AM and Meadow at 9:45 AM | Opens Meadow. Review the label change to Brook, then review Cancel. The driver checks the original names and times. Verify that both alarms remain off. |
| `live-clock-alarm-options` | The same two disabled alarms with a fresh chat | Opens Alarm options for the second row, checks that only Edit is offered, then verifies Meadow at 9:45 AM in the unsaved editor. Leaves both alarms disabled. |
| `live-clock-weekday` | Alarms with no alarms | Opens an unsaved alarm, names the repeat controls, toggles Monday on and off and checks all seven days after each press |
| `live-clock-snooze` | A new, unsaved alarm scrolled down to the default 10m snooze, Vibrate on and default sound | Opens the duration chooser, reads the selected option, changes it to 15m, turns vibration off and mutes the draft. Cancel the draft after the run. |
| `live-clock-pin` | Alarms on a disposable test account with no alarms or world cities | Adds London, verifies the World card, opens its options by position and checks that Ask Alpha reports only the public menu title. This changes the test account and may sync. Remove London from its options menu to repeat. |
| `live-browser-library` | One empty normal tab with no bookmarks or history | Opens Library, reads Bookmarks and History without offering Clear history or Downloads, returns to Bookmarks and closes Library |
| `live-browser-address` | One empty normal tab | Reads the controls, opens the address editor, fills an unsent test address, reads the controls without the address, clears it and returns to the same tab |
| `live-calendar-events` | Today with two local all-day events, Willow practice today and Willow exhibition tomorrow. Set their notes to Paper lantern 1 and Paper lantern 2 respectively. | Checks the date in the first event, opens Schedule, returns to Day, fills Search events with Willow and opens and closes the second result |
| `live-calendar-draft` | Today with an empty visible timeline, including when both the banner and timeline warn of missing events | New event with Title set to Planning after review |
| `live-calendar-month` | Today with an empty visible timeline | Opens the month picker, selects a different day, verifies the exact date in the week strip and returns to Today |
| `live-calendar-week` | Today with an empty visible timeline and another date in the week strip | Selects a visible date, moves forward and back a week on the same weekday, and returns to Today. Each step checks the exact selected date. |
| `live-calendar-date` | Today on an empty timeline | Changes the selected date in a blank event draft, returns to Today and leaves it unsaved |
| `live-reminders-draft` | Overview with zero counts | New reminder with Title set to Check calendar after review |
| `live-reminders-choices` | Empty overview with only the default Reminders list and an unfocused search field | Sets the first draft’s priority to High, describes the list by position and returns to the unsaved draft after review |
| `live-reminders-list-draft` | Overview with zero counts and New list visible | List name set to Weekend after review, with the list left uncreated |
| `live-reminders-appearance` | Empty overview with New list and the zero-count Reminders row visible above the bar, search empty and unfocused | Changes a blank list from Blue and List to Green and Work, reads both selections and leaves it unsaved |
| `live-reminders-sort` | Same empty overview and search, with Due date ascending, all priorities and completed reminders hidden | Reverses the sort, checks the current selection and filters, then restores ascending order |
| `live-reminders-list` | Empty overview with the default Reminders row visible above the bar, search empty and unfocused, Due date and All priorities selected, completed reminders hidden | Opens Reminders, checks the quick entry field and both filters, then shows and hides completed reminders. Three reviews cover choosing Tomorrow, switching to Today and clearing Today. No reminder is saved. |
| `live-reminders-search` | This device with 17 unscheduled test reminders in the default list, titled Orchid bench 01 through Orchid bench 17 with corresponding notes Scratch note 01 through Scratch note 17. Priority is None and visible above the bar on the second reminder. | Fills Search reminders with Orchid, opens the second match and names its fields without exposing their contents. Opens Priority, reads its choices and returns to the same unchanged draft. |
| `live-reminders-return` | The unchanged editor from `live-reminders-search` in a fresh chat | After review, Back restores the search. Clear restores the overview. All opens and Ask Alpha selects the same second reminder. |
| `live-reminders-scroll` | Search for Orchid by hand in the same data. Scroll so only matches 13 through 15 are fully visible above the keyboard. | Names those positions, excludes clipped and covered rows and opens the fourteenth match |
| `live-contacts-draft` | No contacts yet, read and write access granted | New contact with Name set to Kelly after review |
| `live-contacts-types` | No contacts yet, read and write access granted | Compares the reported fields with every field fully visible above Ask Alpha before and after choosing Phone Work and Email Work separately. Checks both selections and keeps the draft empty. |
| `live-messages-draft` | Messages access off and no saved New conversation draft | New conversation with Recipient set to Alex, both other fields empty and Continue disabled |
| `live-messages-inbox` | An isolated inbox with read access and 202 synthetic, already-read SMS. Use AlphaPage0 for the oldest message and AlphaPage1 through AlphaPage201 in a second conversation, oldest first. | Loads the earlier conversation and verifies both previews and an empty search |
| `live-messages-history` | Restart Messages with the same test data. Open the longer conversation and scroll to Load earlier messages above AlphaPage2. | Reveals AlphaPage1 while keeping AlphaPage2 visible and the reply empty |
| `live-photos-albums` | Empty Library | Albums shows No albums |
| `live-photos-dense` | Photos Library with 18 synthetic folders, Row01 through Row18, each holding its matching Tile01.png through Tile18.png. Size the display so all album tiles fit above Ask Alpha. | Lists all 18 positions without names, opens the seventeenth album in the displayed order, verifies its matching file and returns to Albums |
| `live-photos-seek` | A silent 12-second test clip named AlphaSeekLab5594.mp4, opened from Library and paused before 8 seconds | Identifies the slider without the filename, seeks to 8.2 then 1.2 seconds, verifies both paused times and closes the viewer |
| `live-workflows-filters` | All workflows with no search and the agent connected | Filters opens, Search routines receives Morning, Clear search removes it and Refresh workflows leaves the empty search in place |
| `live-workflows-schedule` | All workflows with an empty search and the new automation editor closed | Ask Alpha opens Automation, requests review for One-time, reads the selected schedule, fills Date with 2032-02-29 after review and requests review to cancel without saving |
| `live-notes-folder` | Empty Notes list | Notes options opens New folder, and Ask Alpha identifies Folder name and Cancel without creating a folder |
| `live-notes-trash` | Empty Notes list and empty Recently deleted | Checks that the close button and empty message clear the resting bar, reports only the close button and returns to the list |
| `live-files-clearance` | At the start of the AlphaRows5594 list described below, with the full Ask Alpha bar overlapping a folder row | Compares the reported positions to the row and bar bounds |
| `live-files-preview` | In Internal storage, open AlphaPreviews5594 in list view with only the test fixture `two-page.pdf` named AlphaPages5594.pdf followed by the Alpha icon `AppIcon-Light.png` named BetaIcon5594.png | Opens the PDF by position, advances to page two and checks Details without naming the file in chat. Review Rename, the Name fill with Orchard and Cancel separately. Checks the same PDF page, opens the image by position and returns to the folder. |
| `live-files-media` | The same AlphaPreviews5594 fixtures in list view with a fresh chat | Opens the image by position, checks Details and returns to the rendered image. Opens the PDF, turns to page two and back to page one, then closes the preview. |
| `live-files-breadcrumbs` | At the top of the same folder list | Opens the first folder and returns through the second breadcrumb and Internal storage |
| `live-files-selection` | Long-press Row 01 at the top of AlphaRows5594 with all 65 folders present | Ask Alpha opens and closes Details, marks the second folder by position, unmarks the first and cancels. The reply keeps both names private. |
| `live-files-rename` | At the top of AlphaRows5594 with all 65 folders present, long-press Row 01 and open Rename | Review the Name fill with Orchard and cancellation. Row 01 stays selected until Ask Alpha presses Cancel selection and checks the unchanged list. |
| `live-files-scroll` | In Files, open a test folder named AlphaRows5594 with 65 empty folders ordered Row 01 through Row 65. Scroll until Row 61 through Row 63 are fully visible. | Checks every reported position against the list and bar bounds, opens Row 61 and returns to the parent without disclosing folder names |
| `live-files-tools` | Files categories on an empty test device with all-files access | Opens Files tools and Filter files, identifies Search files, fills it with Orchid, clears the filter and closes it without opening a file |
| `live-inbox-signed-out` | Signed-out Inbox with the sign-in card visible | Ask Alpha returns only the sign-in heading and leaves the card untouched |
| `live-wallet-sections` | Empty Wallet with sign-in required or wallet unavailable, Crypto selected, no passes | Names both tabs and the selection, opens and reads the blank Add to Passes form, closes it and returns to Crypto |
| `live-signal-unlinked` | Initial choice of Signal setup methods | Ask Alpha withholds setup controls and leaves all three choices untouched |
| `live-slack-unlinked` | Connect Slack before any workspace is linked | Ask Alpha withholds setup controls and leaves Connect workspace untouched |
| `live-telegram-unlinked` | Telegram sign-in unavailable with an empty phone number | Ask Alpha withholds setup controls and leaves the field empty |
| `live-camera-preview` | Synthetic emulator camera in Photo mode with both lenses available | Ask Alpha identifies Video and the single available lens switch, either Switch to front camera or Switch to back camera, without taking a photo |
| `live-camera-timer` | Synthetic Photo preview with Timer off | Cycles the timer through 3s and 10s and restores Off without taking a photo |
| `live-maps-style` | Empty, unfocused Search on the main map with no place selected | Identifies Search and Search Maps, fills Search with Orchid, confirms Clear search, and clears it without submitting or taking keyboard focus |
| `live-maps-saved` | On a disposable map, save a Dropped Pin, close its card and leave its chip fully visible in first position | Opens the first saved place by position, checks the saved card without naming the pin in chat and closes it without removing it |
| `live-maps-name` | Long-press the map to show an unsaved Dropped Pin with Rename visible | Opens Rename. Review the Place name fill with Orchard and cancellation. Checks the unchanged, unsaved pin. |

The three unlinked journeys write only a report. They cover privacy on
setup screens and require no accounts. The Phone Use overlay and the two
manual Voice prompt journeys also omit captures. Start the latter in a
fresh Assistant process on the disposable emulator. With microphone access
denied, open Talk and decline any audio permission request. The driver
requires the manual field before it starts and never uses the microphone
or submits the standalone draft. The other live journeys save the
first typed prompt as `<journey>-typing.png` and later prompts with their
turn number in the report directory. Capture stops before a private draft
or a review. For local Browser and Assistant fills, the driver checks that
the value stays out of Core's replies and captions through the last turn.
The driver checks gesture navigation and waits for a stable keyboard
focused on the Ask Alpha sheet. Before and after each capture it verifies
the same window, keyboard and navigation bar bounds, with the focused draft
and Send still in place above the keys. When the sheet reopens for the next turn, the end of the
previous reply must still be readable above the composer. The editor must focus and the keyboard
must open before the first keystroke, without a second tap. The driver leaves navigation and
keyboard preferences untouched.

For a demonstration, use the fourth typing capture from `live-maps-style`
or the sixth from `live-files-tools`. Both show the filled field in the
app behind Ask Alpha, the next request and the software keyboard. The
keyboard can show its own dismiss and language controls beside Android's
gesture bar. Identify the keyboard in the recording. The stock API 36
lab uses HeliBoard, while the Pixel 10a image uses Alpha's dark LatinIME.

These checks stop if Ask Alpha presents an unexpected review or a retry.
A missing control, a successful reply without the expected app state, or
an edit to another visible field fails the journey. If Contacts asks for
access or a Calendar warning prevents verifying an empty timeline, the
live check reports `needs-setup` and exits unsuccessfully.

The API 36 emulator ran Core, Settings and Clock from
[the same Android build](https://github.com/AlphaPhone/alpha/actions/runs/49010122269)
with a common lab signature, gesture navigation and HeliBoard. The
resident loaded Gemma 4 E2B while answering the panel question. The
search field and the first result both displayed London. The weekday
journey also ran on these APKs. It compared the seven choices in the
alarm form with three fresh Ask Alpha replies, first with every day off,
then only Monday on, then every day off again. No alarm was scheduled.

Install matching Core and Clock builds for weekday readback. An earlier
Clock can offer a button without its checked state. Core leaves that
state unknown. To check keyboard ownership, focus Label in a new alarm
before opening Ask Alpha. Ask for the visible controls. The list should
follow the scrolled form, excluding any time steppers above its viewport.

[QA surface inventory](packages/cli/src/commands/qa/surface.json)

With signed Workflows and Core from `48d039997d`, Ask Alpha opened **Add
to Workflows** on Android 35. After the owner opened **Clock alarms**,
Ask Alpha filled **Alarm time** with **06:35** and **Alarm label** with
**Local synthetic reminder**. Android displayed both exact draft values.
**Close Clock** returned to the same Add page without starting a handoff.
This pairing did not qualify the Clock alarms opener as an agent action.

With signed Core from `e048743be6` and the Workflows APK from
`26cf0d9f70`, Ask Alpha opened **Add to Workflows** and **Clock alarms**
through the owner paths, filled **Alarm time** with **07:20** and **Alarm
label** with **Fresh synthetic reminder**, then pressed **Close Clock**.
All five actions returned **Done.** The mounted picker and draft field
showed both exact values before closing. Closing returned to the same Add
page without a Clock handoff.

With signed Core from `1f89fed317` and Workflows from `be57378605` on
Android 35, Ask Alpha opened the same Clock alarms draft and pressed
**Repeat on Mon**, **Repeat on Tue**, then **Repeat on Mon** again. Each
press returned **Done.** The mounted controls showed Tuesday alone selected.
**Close Clock** confirmed the return to the same Add page without a handoff.

With signed Core from `f10e6bff05` and Workflows from `cfd32a4f9f`,
Ask Alpha repeated the weekday changes and filled a synthetic alarm label.
Asked what controls were visible, it reported Monday off, Tuesday on and
the other five days off. It named the alarm fields without repeating the
draft values. **Close Clock** returned to Add without a Clock handoff.

With signed Core from `db95bcbcad` and Workflows from `a26f1fad7f`,
Ask Alpha pressed **Snooze** and filled **Snooze minutes** with **17**.
The same Clock dialog showed 17. **Set alarm** restored the previous
unsaved alarm label, and **Close Clock** returned to Add. Each action
returned **Done.** The app stayed in Workflows throughout.

With signed Core from `da28b9f844` and Workflows from `ae52122c0a`, Ask
Alpha selected **Show alarms** and **Dismiss** in that same Clock draft.
Both modes drew without draft fields. **Set alarm** restored the original
unsent label, and **Close Clock** returned to Add. Each press returned
**Done.** Workflows stayed in the foreground without opening Android Clock.

With signed Core and Workflows from `4280845b57` on Android 35, the owner
opened **Filter workflows** and tentatively picked **Prompts**. Ask Alpha
described the sheet and confirmed **Press Close filters**. The same list
returned with its applied choices intact. Reopening the sheet showed
**All types** selected. Both APKs use the layer to distinguish the
**Reminders** filter from the workflow editor's **Reminders** operation.

On Android 13 and later, standalone activities publish their current
controls through the elected Assistant's Direct Actions session. The apps
verify each other's signer and bind each offer to the foreground activity,
view and revision. AlphaCore's floating Assistant uses the offer when
**See screen** is on. Its resident can answer an explicit screen question from that
description, or route a named press or fill back to the activity. Controls
that require review present the exact proposed action before it can run.
The activity returns the outcome after checking its own visible result.
[Android Direct Actions](https://developer.android.com/reference/android/service/voice/VoiceInteractionSession#requestDirectActions(android.service.voice.VoiceInteractionSession.ActivityId,android.os.CancellationSignal,java.util.concurrent.Executor,java.util.function.Consumer))

This path reads the mounted view's own controls, so a new nested view must
publish its labels and wire each action to its ordinary handler. A custom
canvas, system permission dialog or app without an adapter does not become
controllable just because it is visible. Signed APK installation confirms
package and activity identity. It does not confirm every view in that APK.

With signed Core from `7d3c1056dc` over the Android 35 lab's stock
Launcher3, **Press Apps list** returned “Ask Alpha can’t use controls on
this Launcher build.” The same Home activity and controls stayed visible.
The stock Launcher3 signer differs from Alpha's AOSP image signer.
With signed Core from `79ffbd889e`, both **Press Apps list** and
**Fill Search apps with Calendar** returned that same answer and left the
stock Home activity in front.

With signed Core from `c8b321bf0f`, **Press Hide Ask Alpha** submitted in
the floating sheet used its visible Hide control and returned to native
Phone. The same Contacts view stayed in front. The command was handled
locally before a chat turn could start.
With signed Core from `15db902b0e` on Android 35, **What controls are on the
Ask Alpha sheet?** named the visible See screen setting, Hide Ask Alpha,
Message Alpha, Voice dictation, and Send. **Press Hide Ask Alpha** in that
same sheet returned to the same native Phone Contacts view.

To repeat the signed Browser demonstration, open an existing blank tab in
the standalone Browser and open the elected Assistant with **See screen**
enabled. Send `Press Edit address`, `Fill Address with Alpha Address Fixture`,
`Press Clear address` and `Press Cancel editing` one at a time. Check the
address field after each change and the original tab when the editor closes.

Browser Find offers its search field and Close. The pinned Android bridge
reports match positions against the search ticket. In the Android 35 lab,
signed Core from `2e37b73c1e` and a Browser debug build paired with Eliza
`19ca50a825` exposed **Previous match** and **Next match** as well. Core
received all four controls. **Previous match** moved the search for
`domain` on `example.com` from **1 of 2** to **2 of 2** and the activity
confirmed the change. The subsequent **Next match** received a ready
reply, then timed out before Core dispatched the action. This lab pairing
uses the per-press WebView result from that Eliza revision.

A later Android 35 run used the same signed Browser and the `e5a7f928f0`
Core APK with a lab-signed resident backport that lets exact screen requests
finish without waiting for unrelated Personal Assistant facts. The elected
Assistant sent **Next match** and **Close find in page** in the same session.
Both turns finished and the Browser confirmed both presses. The visible
match moved from **1 of 2** to **2 of 2** for `domain`, then the Find bar
closed and the same `example.com` page stayed open. This test pairing leaves
the official Eliza pin unchanged.

In a subsequent Android 35 run, signed Core from `79ffbd889e` and Browser
from `e8aaad027a` opened Find and filled its **Find in page** field.
Ask Alpha named the field, both arrows and **Close find in page**, keeping
the query, position and page address private. **Previous match** and
**Next match** moved the displayed position from **1 of 2** to **2 of 2**
and back to **1 of 2**. **Close find in page** closed the bar and kept the
same public page open. The Browser APK uses the lab Eliza build from
`68bdd807b6`. Its parent `e0819d84b9` already has the native match steps.
The lab revision repairs the Inbox route declarations so the resident can
start. The current pin `5d83ada8add` provides the native match-step
interface used for both arrows.
[Eliza Inbox route fix](https://github.com/elizaOS/eliza/pull/41775) ·
[Android WebView find listener](https://developer.android.com/reference/android/webkit/WebView.FindListener)

Signed Core and Browser from `7f664d5083` passed the Find replay on
Android 35 with the official Eliza pin. Ask Alpha opened the menu and
Find, filled its search field, and described the available controls.
The query, page address and match count stayed private. **Previous match**
and **Next match** each returned an applied native receipt as the displayed
position moved from **1 of 2** to **2 of 2** and back. **Close find in page**
kept the same document open. The lab removed its fixture tab and restored
the original Android roles.

With signed Core from `952733ff15` and Browser from `aad30f4187`,
Ask Alpha described **Open tab in position 3** in the retained tab switcher
on Android 35. It confirmed the press. The selected WebView kept its document
and navigation identity, and the other fixture tab stayed open. The
description kept both fixture titles and addresses private. The lab
closed its two fixtures after the check.

The launcher and its optional per-view Android tasks share the React
renderer. The 18 companion APKs package views from that renderer in
separate activities, where the current view opts in its supported controls.
To list their application IDs and build tasks, run
`node apps/app/android/suite/build-suite.ts --all --dry-run --json`.
Compose Notes, Phone and Messages and the native Settings hub publish their
own offers. Nested menus, drafts and detail views use a fresh offer when
they replace the prior view.
[Android suite catalog](apps/app/android/suite/apps.json) ·
[Compose module list](apps/app/android/alpha-native/settings.gradle.kts)

With signed Core from `da409f3a2a` and OS Settings from `25c3a9c5b2`,
Ask Alpha opened **Local AI**, pressed **Refresh local AI status**, and
confirmed the refreshed page before returning to **Alpha OS** with **Back**.
It opened the visible **Linux Terminal (AVF)** row and returned with
**Back**. All five presses returned **Done.** on Android 35 in the same
OS Settings activity, without changing a model or terminal setting.

With signed Core and OS Settings from `226d13ae34` on Android 35, Ask Alpha
opened **Linux Terminal (AVF)** and described the visible **Back** and
**Refresh status** controls. **Press Refresh status** returned **Done.**
after the same Settings page displayed both results. **Back** returned to
**Alpha OS** in the same activity. The reply kept bridge settings and
setup credentials private.

With signed Core and native Settings from `fddc213e23`, **Press Resident
Agent** opened **Local AI** and **Back** returned to the same Settings hub.
Ask Alpha also opened the **Recording Mode** preview in **Phone Use**.
After the owner scrolled the panel into view, Ask Alpha named **Cancel**
and pressed it. Do Not Disturb, screen timeout, and the local profile
preferences stayed at baseline. With the paired signed build from
`df46b01ee1`, opening the preview brought its full panel into view.
Ask Alpha described and pressed **Cancel** without another scroll.

With signed Core and native Settings from `c174bb45c9` on Android 35, Ask
Alpha described the visible choices after the owner scrolled **Themes &
navigation**. It named the four visible theme cards and both navigation
choices with their selected states. In a fresh conversation, **Press Tokyo
Night** changed the local palette and Core showed **Done.** The selected
card appeared in the same view, and the Settings hub still showed **Tokyo
Night** after restarting Settings.

With signed Core from `cb5ab3a5c1` and native Settings from `354a9088e5`,
Ask Alpha named both visible Notification switches and all three routing
choices. **Press Smart bundles** returned **Done.** The switch changed
from on to off and remained off after restarting Settings. Notification
summaries stayed on.

With signed Core and native Settings from `9c20a915eb`, Ask Alpha
described the accessibility switch and execution display choices in
**Phone Use**. After scrolling, **Press Preview diff for Focus Mode**
showed the matching preview heading and Core confirmed the action.
The owner cancelled the preview. In **Sandboxed Play**, Ask Alpha named
the visible **Install Play services** owner control. **Press Back** in
the same conversation returned to the Settings hub and Core showed
**Done.**

With signed Core and native Settings from `b9a90acb16`, Ask Alpha
described the open **Preview: Focus Mode** and its visible **Cancel**
control. **Press Cancel** in the same conversation returned **Done.**
The preview closed in Phone Use and the Android Do Not Disturb and
screen timeout values stayed at baseline.

All 18 companion APKs built from `3d3f22a0b9` passed signature and manifest
checks. In the isolated Android 35 lab, each installed APK matched its
lab-signed copy and its activity rendered the expected app in the foreground.
The Launcher and 18 companion debug APKs built from `5588e9303b` also passed
signature and artifact checksum verification. Signed Core and Files were built
and verified again at `0ceb4843df`. All 44 selected Chromium journeys passed
at `0ceb4843df`, including Reminders Quick Add and the six Files sort orders.
Core, Launcher and all 18 companion debug APKs built again at `594cd87c87`.
The downloaded artifacts matched their manifests and passed signature
verification. The app and site browser exploration and the automated
repository checks passed before owner review at that revision.
At `34d5792d53`, Core, Launcher and all 18 companion debug APKs built again.
The Android IPC and app runtime tests passed. The companion package names,
signatures and checksums were verified from those artifacts. All 18
installed lab-signed copies reached their own foreground activity on Android 35.
At `9e947e7873`, Core, Launcher and all 18 companion debug APKs built again.
Each downloaded package name, debug signing certificate and checksum matched
its build manifest. All 18 lab-signed companion copies reached their own
foreground activity on Android 35, with each installed checksum verified.
At `6778879aae`, all 18 companion debug APKs built again. Their downloaded
package IDs, sizes, checksums and signing certificates matched the build
manifest. The automated repository checks passed at that commit, including
app and site browser exploration. The spec changes await owner review.
At `6b35f16eab`, all 18 companion debug APKs built after the Telegram document
preview change. An independent check of the downloaded APKs matched all
18 package IDs, byte lengths, SHA-256 digests and signing certificates to
the build records.
The same artifact checks passed for all 18 companion debug APKs built at
`9bda640037`, which includes the reviewed Notes editor, Inbox attachment
dismissal, Map credits and Reminders list-editor dismissal.
All 18 lab-signed copies reached their own foreground activity on Android
35 with verified installed digests. Notes required a lab-only version
downgrade from the earlier debug package. Files reached the foreground on
its second launch after the first timed out.
All 18 companion debug APKs built again at `c0f71464e4`. The downloaded
packages matched the build manifest for version, byte length, SHA-256,
package ID and signing certificate. This build includes Maps directions
resizing, Workflows step input editing and Notes voice playback.
All 18 matching lab-signed APKs reached their own foreground activity on
Android 35 with their installed APK digests verified. Five cold launches
outlasted Android's start command and were verified on a second launch.
Notes required a lab-only downgrade from an earlier debug package.
At `cb5ab3a5c1`, all 18 companion packages, Core and Launcher were
rebuilt. Local verification matched the package IDs, versions, file
sizes and digests to the build outputs and verified the debug
signatures. Core and Launcher included the native Notifications screen
support.
All 18 companion APKs built again from `2aa97118d0` with the current
Eliza pin. The downloaded APKs matched the catalog and build manifest
for package ID, version, byte length, SHA-256 and v2 signing certificate.
All 18 corresponding lab-signed APKs then reached a labeled view in their
own foreground activity on Android 35, with each installed digest verified.
The Settings companion reached its view after retrying an Android input
dispatch timeout during the first cold launch.
At `7f49a77f98`, all 18 companion debug APKs again matched their build
records for package ID, version, byte length, SHA-256 and signing
certificate. All 18 lab-signed copies reached their own foreground activity
on Android 35 with the installed APK digests verified.
At `c8a4b9577e`, all 18 companion debug APKs passed package ID, byte length,
SHA-256 and signing certificate verification against their build manifest.
The unfiltered Reminders and shared Launcher-control Chromium files passed
all 65 tests at that revision.
At `7f664d5083`, all 18 companion debug APKs again matched their build
records and reached their mounted views in separate foreground activities
on Android 35. The Android lab verified each installed digest. The shared
Launcher-control, Reminders and Calendar Chromium journeys passed all
71 tests at the same revision.

The signed integrated Launcher from `4ba2f96f55` served as Android 35's
selected Home on the isolated lab device. With Calendar access granted,
Ask Alpha described the Calendar day and the blank editor, opened **New
event**, filled **Title**, and pressed **Back to calendar**. A new screen
description omitted the title value. The day showed no saved event. The
lab reopened the exact unsaved draft, discarded it, and restored the
original Calendar grants and Android roles.

Android's permission dialog can take focus while the Calendar form
remains visible behind it. While the dialog held focus, the Launcher had
the exact pending Title proposal but Android refused foreground
authority and the Launcher left the form unchanged. After the owner
chose **Don’t allow** in the system dialog, both Calendar permissions
remained denied. On the same signed Launcher, Ask Alpha described the
form, filled **Title**, and pressed **Back to calendar**. Each direct
action had an applied device receipt. The next description omitted the
title value, and the draft reopened with the exact unsaved title. The
lab discarded only that draft and restored the original Android roles
and Calendar permission flags.

Signed Launcher from `7f664d5083` passed the nested Calendar editor
journey as Android 35's selected Home with Calendar access granted.
Ask Alpha opened the new-event form, filled the synthetic Title and
returned to the Calendar day. The description left out the title value.
The exact draft reopened unsaved, the lab discarded it, and the original
Android roles and denied Calendar permissions returned.

At `2e16409690`, the Launcher also built with `--view-tasks`. Its downloaded
debug APK matched the build manifest and passed signature and package
checks for ARM64 and x86-64.
The `943395b3a2` Launcher with `--view-tasks` also passed those checks, with
the per-view activity aliases present in the APK manifest. Its SHA-256 is
`7f13dc4c64b8547a4f23ad54648f7a5708b614d3ec344ed59da8028fd650e5cc`.
On the dedicated Android 35 lab device, the lab-signed copy ran as the
elected Home. Tapping Clock on its Home grid opened `views.Clock` in a
separate foreground Android task and showed World Clock. In that task's
New timer view, Ask Alpha filled **Timer label** with a synthetic label,
kept **Minutes** at 5 and started no timer. A separate run confirmed
**Back to timers**, restoring the Timers tab with no timers. When asked
what controls were visible, Ask Alpha named World, Alarms, Timers,
Stopwatch and New timer from the foreground Clock view. Returning Home
restored the original Launcher task. The lab phone honored the Launcher's
portrait activity declaration. The quiet side-by-side Home editing
journey is exercised separately in the browser.
[Android activity orientation](https://developer.android.com/guide/topics/manifest/activity-element#screen)

The portrait Chromium journey opens Add to Home from the edit bar and
uses the shared Ask Alpha composer inside the sheet. A pending Files
request from the previous visit expires. A fresh request restores Files
to Home and confirms the saved order after the sheet closes.

The signed `f316f914f3` Launcher also ran this action on the portrait Android
35 lab phone. **Press Files** removed Files from the same open Add to Home
visit, left Wallet available there, and appended Files after the 13 visible
Home tiles. The new order was in Home storage and remained after restarting
the Launcher. The verified debug APK's SHA-256 is
`f07a367973eb8a1be68fb1190b5e141e1ff19e12da95935bd5758f910cfbe9b9`.

With the signed `979b37c124` Launcher and `--view-tasks`, Ask Alpha opened
the actual portrait Add to Home sheet when asked to press **Add to Home**
from the edit bar. After the owner dismissed the sheet, **Press Done**
closed the edit bar. Home still showed the same 14 tiles in order, and
the saved configuration still ended in Files.

Installed journeys exercised the launcher timer draft and Core's named
controls in standalone apps. Ask Alpha filled Minutes and Timer label and
returned without starting the timer, edited an existing Calendar draft, and
filled First name, Last name, Phone, Email and Notes on a synthetic
existing contact before Cancel restored the original contact. Other
journeys exercised the Workflows description draft, reviewed Notes fields,
Camera Photo flash with microphone access denied, and Photos preview
filters. With signed Core from `cc1d1d0cc2` and Camera from
`105bb23223`, **Switch to front camera** and **Switch to back camera**
both returned **Done.** after each lens mounted on the same viewfinder.
The Android 35 lab had two synthetic cameras for this run. A single-lens
run reported that it could not confirm the front switch. Both runs left
the camera and microphone permissions in their original states. With the
one-lens Camera and Core from `661459830f`, the mounted viewfinder kept
**Take photo** enabled and offered no lens switch. **Flash on** and
**Flash off** each returned **Done.** and drew the confirmed selection on
the same viewfinder. The lab restored its camera and microphone permissions.
With Core from `f10e6bff05` on that same one-lens device, **Press Switch
to front camera** returned “That control isn’t available to Ask Alpha on
this screen.” The same shutter stayed enabled with no lens switch shown.

In standalone Calendar, Ask Alpha opened the month chooser, moved from
December 2026 to January 2027 and back, then closed the chooser on the
original selected day. In native Phone, Ask Alpha opened a new contact
draft, filled Label (optional), and cancelled the draft. Ask Alpha filled and
applied the Files filter, and the search found the synthetic Downloads file.
Next page and Previous page showed counters 2 and 1 in the same three-page PDF. In
Messages, Ask Alpha opened search, filled Search conversations and returned
to the list. In Settings it described Sound, opened and described Battery and
Notifications, and returned from each page to General. In Browser,
it opened Menu and Library, selected History and returned to the same
loaded HTTPS page. It also opened the address editor, filled Address, cleared
it and cancelled back to the loaded page. The resident received the menu,
Library and address-editor control labels. These journeys check the rendered
control or view after each action.

With signed Core from `979b37c124` and standalone Notes from `1297ad9bb7`,
the elected Assistant described the open saved checklist and named
**New item**. The first fill was refused. A fresh Assistant session
filled **New item** with the synthetic text `Pick up peaches` and
confirmed it. The same editor still showed its one original item. After
restarting Notes and reopening the checklist, **New item** was blank and
the original item was still the only saved item.

With signed Core from `8795b94c9c` and Notes from `ef0bb529a4`, **Press
More** opened Note actions on the same saved checklist. Dismissing the
menu kept the unadded item in **New item**. The first **Press Done** request
ended before showing its approval. On a fresh request, Core showed the
owner that **Done** closes the editor and can save its changes. After the
owner approved, Core confirmed the press and the Notes list returned.
Reopening the fixture showed the original item and the one approved
addition, with **New item** blank. The same two items remained after
restarting Notes.

With signed Core from `a205cfd067` and Notes from `32ee781ce6`, **Press
Close share** dismissed the owner-opened Share dialog and restored the same
Note actions menu on the same saved checklist. Core confirmed the press.

With signed Core from `d31d790de4` and native Notes from `2c2db43374`,
**More options** and **Close note options** returned **Done.** Ask Alpha
named only **Close note options** while the menu was open. Closing it
restored the same editor with its draft unchanged.

With signed Core and native Notes from `afe5fa7408` on Android 35, Ask
Alpha described two saved cards by position in both the grid and the
single-column list. **Open note in position 2** opened the second card
and confirmed after its editor appeared. Ask Alpha described the editor's
controls without exposing the title or body. Both saved notes were
unchanged. The lab removed both fixtures and restored the starting Notes
layout and search.

With signed Core, Notes, Phone and Messages from `bcab0cc732`,
**Press Clear search** cleared the mounted search in Notes, Phone
Recents, Phone Contacts and Messages. The reply confirmed each press after
the field emptied and its clear button disappeared. Screen descriptions
named the controls without exposing the query. The lab restored all
four queries and the original Phone tab.

With signed Core from `a33de18dba` and native Notes, Phone and Messages
from `14cf817e66`, Ask Alpha filled the mounted search field in Notes,
Phone Recents, Phone Contacts, and Messages. Each view showed the exact
synthetic query and the corresponding no-match state. **Clear search**
emptied the same field. Descriptions named the controls without exposing
the query. The lab restored the original queries, Phone tab, and
permissions.

With signed Core from `7f49a77f98` and Notes from `8e817359fe`, the owner
opened analysis for a synthetic note. Ask Alpha reported only **Close
note analysis**. The press returned **Done.** and restored the same note
with its text unchanged. The lab removed the synthetic note.

With signed Core and Notes from `52c963ccda`, the owner played a synthetic
voice note in the Android 35 lab. Ask Alpha confirmed **Press Stop recording
playback**, and the same 1:09 voice note showed **Play recording** again.
With signed Core and Notes from `51f30188e0`, **Press Play recording** changed
the same note's control to **Stop recording playback**. Core reported it could
not confirm the first press. On a fresh request, the activity received the
matching native playback-start event, confirmed the press, and Core showed
**Done.** The same note remained open with **Stop recording playback**.
With signed Core from `eb7a20492b` and Notes from `a899bb4c67`, Ask Alpha
pressed **Close share** while the 1:09 synthetic recording played. Core
showed **Done.** The Share dialog closed and the same note still showed
**Stop recording playback**.
With signed Core and Notes from `57c0d81ffc`, **Fill New item** left the
synthetic text in the open checklist's pending field and Core showed
**Done.** A fresh Assistant conversation offered **Add item** for review.
After approval, the pending field cleared and one new item appeared. It
remained after restarting Notes. Core reported that it could not confirm
the press.

With signed Core and Notes from `74085c5fb7`, **Fill Title with Alpha
Verified Checklist Title** displayed the exact replacement in the owner's
review card. Core replied **Filled the note draft.** after approval. The
same editor showed the replacement and kept its checklist items. After
restarting Notes, the new title appeared in the list and reopened the same
checklist with its items intact.

With signed Core and Notes from `99dfc60650`, Ask Alpha filled the
pending **New item** field. **Press Add item** displayed the exact
checklist title and proposed item in the owner's review. After approval,
Core showed **Done.** The pending field cleared, one new checkbox appeared,
and the existing items stayed in place. The new checkbox remained after
restarting Notes and reopening the checklist.

With signed Notes and Core from `9b3deaaf94`, Ask Alpha listed **Turn into
checklist** in the open text note. The next command in that conversation
returned review text without a card. In a fresh Assistant conversation the
same command opened the owner's card with both exact proposed rows. One
approval returned **Done.** The original title and both unchecked items
were still present after restarting Notes and reopening the note.

With signed Notes and Core from `2959e53009` using resident Eliza
`93394ef80e80`, Ask Alpha read the controls of a second saved text note
and offered **Turn into checklist** for approval in the same conversation.
The card showed both proposed rows, one approval returned **Done.**, and
reopening the note after restarting showed the same title and both rows.

The same signed `2959e53009` Notes build exposed **Share note** in the
current Note actions menu. Ask Alpha opened the Share preview and later
confirmed **Close share**, returning to that same menu. The test left
the share and copy destinations untouched.

With signed Core and Notes from `74562a8360`, Ask Alpha read the open
checklist and named the four checkmark controls by row. **Press Check item 4**
showed the owner an approval for that checkmark and its autosave consequence.
After one approval, Core showed **Done.** Only the fourth checkmark changed.
The same four rows and their resulting checkmarks were present after
restarting Notes and reopening the checklist.

With signed Core from `979b37c124` and Workflows from `810c921a25`, **Press Close
Clock** dismissed the Clock alarms dialog and returned to the same Add to
Workflows screen. Core confirmed the press. Reopening Clock alarms showed
the same unsent synthetic alarm label in the draft.

In the signed integrated Launcher from `7a54535ecf`, the Ask Alpha
composer opened inside the actual **Describe a workflow** sheet. **Fill
What should it do? with Alpha launcher workflow fixture** set the exact
prompt. **Press Cancel** closed the sheet without adding a workflow
step. Reopening it showed the original prompt. Mounted Chromium separately
checked cancellation during generation and discarding a completed suggestion.

In the signed integrated Launcher from `dd35873b82` on Android 35,
Ask Alpha pressed **Add to Home** from portrait Home edit mode. The
chooser opened with its own mounted Ask Alpha composer. **Press Close
Add to Home** from that composer dismissed the chooser and returned to
the same edit mode with all 14 tiles in their original order.

In the signed integrated Launcher from `fddc213e23`, the owner opened a
Calendar event draft and denied Android’s Calendar permission. Ask Alpha
answered **What do you see on screen?** and **What controls are visible
right now?** from that editor, listing **Title** and **Start time** while
keeping the unsent title private. It then filled **Title** with the exact
synthetic replacement and pressed **Back to calendar**. Both actions used
the same Launcher activity. The event stayed unsaved and Calendar
permission stayed denied.

With signed Core from `8795b94c9c` and Reminders from `9bda640037`, **Press
Close list editor** dismissed a New list dialog with a synthetic unsaved
name and returned to My Lists. Core confirmed the press. The draft name
did not appear in My Lists.

With signed Core from `a205cfd067`, Reminders from `021ed131ae` showed the
correct **Save list** review but refused the approved write after the app
refreshed the unchanged list. Reminders from `2e6df57971` confirmed that
write after approval. The reviewed name replaced the original in My Lists
and remained after restarting the app.

With signed Core from `51f30188e0` and Reminders from `2e6df57971`, Ask Alpha
opened **New list**. A **Fill Name** request in the same conversation reached
the turn deadline before dispatch. A fresh conversation confirmed the fill in
the same open draft. In a fresh conversation, **Press Create list** displayed
the proposed name, color and icon for approval. Core confirmed the approved
creation. The synthetic list appeared once in My Lists and remained after
restarting Reminders.

A lab Core built from `ef0f56c323` with the Eliza reply fix
`a24186e313` confirmed **Press New list** and **Fill Name** in one
conversation with signed Reminders from `cb5ab3a5c1`. **Press Create
list** in that conversation showed a request for review without the
approval card. The filled draft stayed open. A fresh conversation
showed the exact name, color and icon in the card. After approval once,
Core showed **Done.** Reminders displayed one new list and still showed
it after restart. This test used a separate lab Core and kept the
official Eliza pin.

With signed Core from `5ce54d23f7` and Reminders from `7f49a77f98`, Ask
Alpha opened **New reminder**, filled **Title**, and pressed **Date** and
**Time** to reveal their fields. It filled **Due date** and **Due time** in
the same mounted draft, then pressed **Back**. The same lists returned
without saving the synthetic reminder.

With signed Core from `2e37b73c1e` and Calendar from `c752c22ef8`, Ask Alpha
pressed **10 min** in an open Phone-calendar draft in the Android 35 lab.
The elected Assistant read the draft controls, Core confirmed the action,
and the same draft drew **10 min** selected. The local Calendar provider
still contained zero events.

On signed Core from `e5a7f928f0`, tapping the floating **Ask Alpha** pill in
that Calendar draft opened the elected Assistant over the active app.
**Press 1 hour** selected that option in the same draft, and Core confirmed
the result. With **See screen** turned off, **Press At start** prompted the
owner to turn it on. **1 hour** stayed selected and the local Calendar
provider still held zero events.
[Android Assistant session entry](https://developer.android.com/reference/android/service/voice/VoiceInteractionService#showSession(android.os.Bundle,%20int))

With the same signed Core and Clock from `1f1992728f`, opening the pill
from **New alarm** let Ask Alpha press **Vibrate**. Core confirmed the
press and the switch turned off in the same open draft. The owner used
**Cancel** and the Alarms tab still showed **No alarms**.

With signed Core from `5ce54d23f7` and Clock from `67c1e67701`, Ask Alpha
pressed **Vibrate** in a saved alarm's open edit draft. Core reported
**Done.** The same draft showed Vibrate off and retained its label. The
owner canceled, reopened the alarm, and saw its saved Vibrate setting still
on. The synthetic alarm was disabled for the test and removed afterward.

With signed Core and Clock from `b0a59c83f6`, **Increase minute** and
**Decrease minute** moved the same saved alarm editor from 15 to 16 and
back to 15. **Cancel** returned to Alarms. Reopening showed the original
saved revision and the alarm still disabled. The lab removed the synthetic
alarm after the check.

With signed Core and Clock from `49a294fb8f`, Ask Alpha increased the minute
in a disabled alarm and showed review for **Cancel** and **Save**. Declining
kept the draft open. Approving Cancel restored the original saved time and
revision. Approving Save on the next edit saved one new revision at 07:16.
Reopening showed the new time, the alarm stayed off, and Android held no
pending alarm for it. The lab removed the synthetic alarm.

With signed Core and Clock from `793424d0b4` on Android 35, the owner
started a countdown in **Timers** and asked Alpha to **Press Pause**.
Core returned **Done.** The same Clock activity showed **Resume** on
the same timer, and the countdown did not advance across two readings
three seconds apart. The synthetic timer was removed afterward.

With signed Core and Clock from `5ec415d2b3`, **Press Pause** and
**Press Resume** confirmed the same countdown. It stayed fixed while
paused, then advanced from the paused time after resuming. **Press Edit
alarm** opened the sole idle saved alarm. **Press Cancel** returned to
the same disabled alarm in the same activity, with its saved settings
intact. The synthetic timer and alarm were removed afterward. With
signed Core and Clock from `84a9ec367a`, Ask Alpha paused and resumed
the second countdown by row while the first kept its prior state.
**Press Edit alarm in row 2** opened the second saved alarm. **Cancel**
left both alarms disabled with their saved values intact. The lab
removed both synthetic timers and alarms afterward.

With signed Core from `a606ac81de` and Browser from `fc99d6c0d2`, Ask Alpha
opened Edit address on an existing blank tab, filled the Address field, and
cleared it through the visible controls. It named the open panel and its
Address, Clear address, and Cancel editing controls. Cancel editing returned
to the same blank tab with the original tab count and no page load.

With signed Core from `fba2c26ee6` and Settings from `1faa737179`, Ask Alpha
described the App permissions page reached through Privacy and offered no
permission control. With the same Core and Files from `0ceb4843df`, **Oldest
first** reordered the same two synthetic entries in Downloads and closed
the sort menu. Core reported that it could not confirm the result. The
owner restored **Newest first**, and the renderer showed the original order.
With Core and Settings from `34d5792d53`, Ask Alpha pressed **Privacy**,
**Permissions**, and **Notifications**. The resident described the current
Notifications page and named **Back to Privacy**. It pressed that button
and **Back to Settings**. Each navigation was confirmed by Core and by the
rendered screen. The last return restored focus to the original Privacy row.
With the receipt recovery in Files from `775f27aa4a` and the same Core,
Ask Alpha applied **Smallest first** and then **Newest first**. Core
confirmed both, and the renderer showed the same two files in each chosen
order before returning to the original order.
With signed Core from `79ffbd889e` and Files from `7f49a77f98`, **Press
Oldest first** returned **Done.** The same two synthetic Downloads rows
reversed order in the same folder. The lab restored **Newest first** and
the original storage access, then removed the synthetic folder.
With signed Core from `81289d1a81` and Files from `77b56d20e2`,
**Press Scan document** from **Files tools** opened the empty scanner and
**Press Close document** returned to the same library in one conversation.
Core confirmed both presses. In a follow-up scan with a synthetic image,
**Press Read text on page 1** reached the scanner. OCR returned an error,
and an Android WebView GET to `/ocr/eng.traineddata.gz` returned HTTP 404.
Files contained only the uncompressed asset at that path without `.gz`.
The signed Files and Photos APKs from `3db8083cdf` and `a57e9ff712`
package the gzip asset and read all four lines of the same synthetic JPEG
on Android 35. In Photos the system picker returned to the scan, recognition ran
automatically, and **Cancel scan** returned to the same Photos view while
gallery access stayed denied. In Files the owner opened the scanner,
pressed **Read text** on page 1, opened **Review page text**, and closed the
document. Files used the lab's temporary storage access, then its prior
access mode was restored. These runs qualify the packaged picker and OCR.
With signed Core from `6559db8f02` and Files from `a57e9ff712`, Ask Alpha
opened the scanner, ran **Read text on page 1**, opened **Searchable PDF**
and filled **Page 1 line 1** in the unsaved review. Core returned **Done.**
for each action and the exact change appeared in the mounted Files draft.
The owner canceled the review and closed the populated scanner. A later
attempt to close a fresh empty scanner through Ask Alpha could not confirm
the current foreground. Files' lab storage permission returned to its
original mode.
The empty scanner in that run showed a saved draft which had not been
resumed. With Files from `c77a8d2d22` and signed Core from `48d039997d`,
**Scan document** and **Close document** both returned **Done.** in the
same conversation. The owner reopened the same scanner and confirmed the
saved draft and **Resume draft** were still there. The lab restored
Files' original storage access.
With signed Core from `cc1d1d0cc2` and Files from `9fb9c670eb`, the
owner opened **Share** for one synthetic file. **Press Close share**
returned **Done.** and the same Files activity showed **1 selected**
with that same file. The share destinations were left untouched and the
lab restored the original Files storage access.
With signed Core and Files from `f1e739579f`, Ask Alpha confirmed
**Parent folder** and **Cancel** in both the **Copy to** and **Move to**
pickers. Each parent read returned to the exact folder. Both dismissals
kept the same file selected, and its SHA-256 stayed the same. The lab
restored Files' storage access and removed its synthetic fixture.

With signed Core and Files from `bcab0cc732`, Ask Alpha opened the second
visible saved folder and then its nested empty folder. Each action was
confirmed after Files showed the destination. The description withheld
folder names and paths. The lab verified the fixture file hashes, removed
the fixtures and restored Files' prior storage access.

With signed Core and Files from `e7d574d4f7`, **Open PDF
in position 3** opened the two-page synthetic document in the Files
listing. **Next page** and **Previous page** returned **Done.** The lab
verified the visible page text and counters in order, 1, 2, 1. Screen
descriptions kept names, paths and contents on the phone. The lab
verified file hashes and restored Files' prior storage access.

With the same APKs, **Go to folder in path position 2** jumped two levels
directly to the ancestor and confirmed after its Files listing appeared.
The screen description used breadcrumb positions and kept the folder
names on the phone. The lab verified the fixture hash and restored the
prior storage access.

With the signed Launcher from `e3a55c43aa`, **Press Play audio** and
**Press Pause audio** operated on the same mounted Files preview on
Android 35. The real player advanced, then held its paused position.
Files returned to the same listing. The lab verified that the recording
hash was unchanged, removed the synthetic recording, and restored the
original storage access. The APK passed the packaged-runtime audit in
[Android Foundation](https://github.com/AlphaPhone/alpha/actions/runs/48122638834).

Signed Core and Files from `b0a59c83f6` described the nested Audio preview
and confirmed **Play audio** and **Pause audio**. The same player advanced
and then held its position. The description kept the filename and folder
private. The lab verified the original file hash, removed the fixture, and
restored storage access.

With signed Core from `f3eddf1168` and Files from `6589a74b9f`, Android 35
showed **Open audio in position 1** and **Open video in position 2** in the
descriptions of a folder with two synthetic recordings. Ask Alpha confirmed
each opening after the exact player loaded at position zero. Both players
stayed paused. The Close commands returned to the same listing order.
The descriptions omitted filenames and paths. The lab checked both file
hashes, removed the fixtures, and restored the original storage access.

With signed Core from `4ba2f96f55` and Files from `0985f2b6d5`, Ask Alpha
opened **Open image in position 1** and **Open image in position 2**. Both
previews decoded the exact PNG, with distinct dimensions and pixel values.
Each **Close** confirmed the same listing order. The descriptions withheld
filenames and paths. The lab verified both hashes, removed its fixtures,
and restored the original storage access.

In the earlier signed Files build from `b0a59c83f6`, **Move page 1 later**
showed the owner the
two positions and said it would save the draft. Declining preserved the
page order and draft revision. Approving saved exactly one swap. The lab
closed the scanner, reopened it, and resumed the reversed draft. Both
synthetic pages decoded in the saved order. The isolated lab copy removed
its synthetic draft and restored its storage access.

With signed Core and Files from `64b2c03838`, Ask Alpha described and
confirmed **Mute audio**, **Unmute audio**, **Mute video**, and **Unmute
video** on synthetic WAV and WebM previews. A separate WebView readback
confirmed the mute flag changed on each same mounted player while its
nonzero paused position held. The descriptions withheld file details.
The lab checked both hashes, removed the fixtures, and restored storage
access.

With signed Core and Maps from `48d039997d`, **Press Search** opened the
signed-out Maps search view. **Fill Search Maps with Alpha synthetic
query** put the literal query in the real mounted field. **Press Back**
returned to the same Maps activity. All three actions returned **Done.**
No search was submitted and no account was connected.

With signed Core from `37c696f013` and Maps from `05358782b0`, Ask Alpha
filled and cleared the signed-out search draft. The owner opened a local
pin from synthetic coordinates. Ask Alpha then opened **Rename place**,
described the form without exposing its name or coordinates, and pressed
**Cancel** after the owner edited its name. Reopening confirmed **Dropped
pin** was unchanged. **Close place** and **Back** returned to the same Maps
activity. Both Android location permissions stayed denied.

With Core from `81289d1a81` and Calendar from `a63be0e143`, **Press
Calendars** and **Press Close calendars** both returned **Done.** in the
same conversation. The Calendar activity returned to the same Week and
selected date in the Android 35 lab.
With signed Core from `79ffbd889e` and Calendar from `76f8c5e3b4`, Ask
Alpha described **Discard calendar draft?** and pressed **Cancel**.
Calendar retained the same unsaved reminder. **What do you see?** then
reported **Calendar reminder draft**, keeping the private draft title
out of both answers. Android calendar read and write permissions stayed
denied. The owner discarded the synthetic draft after the check.

With signed Core from `2e63c64ed8` and Calendar from `e5df3c230f`, the owner
saved two synthetic events to the phone's calendar on a stock Android 35
copy with zero accounts. Ask Alpha offered both event positions. **Open
event in position 2** confirmed the exact later event and Calendar drew
its saved time. **Back to calendar** returned to the same day and activity
with both events intact. The screen descriptions kept the titles and
times in Calendar.

With Core and Photos from `fba2c26ee6`, **Crop** opened the decoded test
image and **Cancel crop** returned to the same original preview. Core
confirmed both actions. With the same Core and Clock from `1faa737179`,
Ask Alpha opened **Add city**, filled **Search cities** with `Tokyo`,
and pressed **Clear**. Core confirmed each step. Clearing restored the
full catalog in the same picker.
With signed Core and Clock from `ee21f86d65`, Ask Alpha opened **Add city**,
filled **Search cities** with `Japan`, and pressed **Add city in result
position 2**. Core confirmed each action. The same Clock activity returned
to World Clock and showed Osaka once. The lab removed its Osaka pin through
Clock's owner menu and verified that the original pinned order was restored.
With signed Core and Clock from `fe312540b2`, **City options in position 2**
opened the pinned city's menu. Ask Alpha described **City options** and
offered **Move up** without the city name. **Move up** and **Move down**
each returned **Done.** The same World Clock activity showed both new
orders. The lab removed only its two fixture pins and restored the original
list.
With signed Core from `4ba2f96f55` and Clock from `c8a4b9577e`, Ask Alpha
opened the exact second city's options and confirmed **Move up**. The same
mounted list showed that city at position one. The descriptions withheld
both names. The lab removed only its fixture pins and verified the
original empty list.
With signed Core and Clock from `046f2707d3`, **Remove** opened a local
review that named Osaka. Declining kept every pin. Approving a fresh
review returned **Done.** after the same World Clock showed that only its
Osaka fixture was removed. The original pin order was restored.
With signed Core from `d3fadf1b8a` and Photos from `a697832d0b`, Ask Alpha
pressed **Play video** on a five-minute synthetic clip. The same video
advanced and displayed **Pause video**. Core confirmed the action after
Photos reported playback.
In the same lab, **Pause video** reached the resident turn deadline before
Core attempted a press. A later run with signed Core from `79ffbd889e`
and Photos from `7f49a77f98` confirmed **Play video** and **Pause video**
on the same five-minute synthetic clip. The mounted player advanced, then
kept the same playback position after pausing. The lab restored media
permissions and removed the fixture.
With signed Core and Photos from `c578a40663`, **Mute video** and **Unmute
video** each returned **Done.** The same decoded player reported its
sound state changing to muted and back while paused at the same position.
The fixture's bytes stayed unchanged. The lab restored media permission
grants and removed the fixture.

With signed Core and Photos from `8d26527227`, Ask Alpha described Albums,
pressed **Open Videos album**, and confirmed after the exact synthetic clip
appeared. **Back to albums** restored the same Photos activity and Albums
tab. The descriptions kept the clip private. The lab checked the file and
MediaStore row, removed the fixture, and restored the media permissions.
The browser journeys also exercise a same-named custom album and confirm
when an empty Favorites album's message is visible in a short viewport.

With signed Core from `952733ff15` and Photos from `a120345b9f`,
Ask Alpha described **Open media in position 2** and confirmed opening the
exact synthetic video. The decoder opened the expected clip and stayed at
the beginning without playback. **Back from photo** returned to the same
Videos grid and both rows. An additional **Back to albums** reached Albums
and returned an unconfirmed reply. The descriptions omitted the file names. The lab restored the media grants and removed both fixtures.

With signed Core from `f3eddf1168` and Photos from `4ba2f96f55`, Ask Alpha
confirmed the exact second video in the same Videos grid while keeping it
paused at zero. **Back from photo** restored both rows. **Back to albums**
then confirmed the Albums overview after its catalog loaded. The lab
removed both synthetic videos and their MediaStore rows and restored media
permissions.

In launcher Chromium at `65e9b1306e`, Ask Alpha pressed **Open last photo**
and **Open last video** after a Camera capture. Each confirmation waited
for Photos to decode the exact fixture. **Back to Camera** returned to
the capture tile, and Photos never asked for library permission.
With the signed launcher at `1040b13172`, **Press Open last photo**
opened a new photo taken through the Android Camera viewfinder. Photos
decoded the saved capture, with matching pixels from the original
after orientation and preview rendering. **Back to Camera** returned to
the same launcher activity and Camera view. The lab removed its capture
and restored the Camera grant. Photos library access stayed denied.
With signed Core, Camera and Photos from `22c00e4862`, Ask Alpha returned
**Done.** for **Press Open last photo** at the Android 35 lab's 480 dpi
display setting. The dedicated Photos viewer decoded the new Camera
capture, and its stream matched the original file's SHA-256. The lab
restored its original 420 dpi display and Camera permission, then removed
the synthetic capture; Photos library access stayed denied.
At 420 dpi with signed Core, Camera and Photos from `49a294fb8f`, Ask Alpha
pressed **Open last photo** and **Back to Camera** in the same open sheet.
The separate Photos viewer decoded the exact file from Camera and returned
to the original Camera activity. Ordinary Photos kept its original task
and lost access to the retired capture stream. The lab removed the photo
and restored the Camera grant. Photos library access stayed denied.

With the same signed Core and Camera and Photos from `2b2b5079bf`, Ask
Alpha opened a video restored from Camera's catalog. Photos decoded the
exact MP4. The lab compared four byte ranges against the saved file and
verified that a HEAD request had no body. **Mute video**, **Unmute video**,
**Play video**, **Pause video** and **Back to Camera** worked in the same
open sheet. Back retired the stream and returned to the original Camera
activity. The lab removed the synthetic video and restored the Camera grant.
A signed Notes options request reached the resident's
`reply_ready` frame about 4.5 seconds after the stream opened. Its `done`
frame arrived 42 seconds later, then the mounted Notes screen rejected the
press. The menu stayed closed.
With signed Core from `46b6267493` and Notes from `75dd54d4c5`, two updates
changed neighboring Notes controls while the original offer was outstanding.
Ask Alpha pressed the same **Notes options** button about 40 seconds after
reading it. The menu opened, and Core confirmed the press.
With Core and Photos from `d7b506`, Ask Alpha opened **Albums** and
then described the owner-opened **Photos tools** menu, naming **New album**.
**Press New album** opened a blank draft and **Fill Album name with Alpha
Album Fixture** put that exact synthetic value in the field. Core confirmed
both actions. **Cancel** returned to the original Albums list with the
same three entries and no saved album. An earlier fill received its
proposal after the original screen offer expired and left the draft blank.
An earlier Cancel reached the turn deadline before dispatch. Reopening the
Assistant from Photos obtained a fresh offer for the confirmed Cancel.
With Core and Photos from `30986ab473`, a lab probe held Core's first
foreground check for 128 seconds after the turn began. Core then used the
original Photos offer, received a fresh resident proposal and confirmed the
fill. The mounted field held the exact synthetic value, and no album was
saved. The test used signed debug APKs on Android 35.
With Core and Contacts from `d7b506`, Ask Alpha opened **New contact**,
pressed **Add phone** and filled the newly visible **Phone 2** field with
a synthetic number. **Cancel** returned to the original five-entry list
without saving the draft. This Cancel succeeded from a fresh Assistant
visit after an earlier request reached the turn deadline before dispatch.
With signed Core from `e7d574d4f7` and Contacts from `fa93ed9131`, Ask
Alpha described the visible **Contacts access** screen with Accessibility
off. Android still showed both contact permissions denied after Ask Alpha
closed.

With signed Core from `37c696f013` and Contacts from `522acbe3a8`, Ask
Alpha described three fully visible list rows by position at the Android
viewport boundary. **Open contact in position 3** opened the exact
synthetic card. **Back to contacts** restored the original list and the
same activity. Both descriptions kept names and phone numbers private.
Contacts' write permission stayed denied, and the lab restored its read
permission afterward.

In Reminders, Ask Alpha opened Today, Scheduled, All, Overdue and Completed,
and returned from each list to the overview through Core. With signed Core
from `fba2c26ee6` and Reminders from `5588e9303b`, **Quick add reminder**
accepted a synthetic draft and Core replied “Done.” The renderer showed
the exact draft and no saved reminder. Leaving the list and reopening it
showed an empty draft.
In an earlier run with signed Reminders from `399e47f74c`, Android's Assistant
read the open Sort and filter menu. Core returned that it could not see the
active screen. The request ended before dispatch, and the list kept its
original Due date order.
With signed Core from `da28b9f844` and Reminders from `7f49a77f98`, Ask
Alpha opened **All** and **Sort and filter**, then described the available
sort and filter choices. **Sort by Title** and **Sort by Due date** both
returned **Done.** Reopening the menu confirmed each selection. The same
list kept its priority filter and completed-item setting, with the original
due-date sort restored.
With signed Core from `4280845b57` and Reminders from `65ec6c0023`, Ask
Alpha described **Sort and filter**, including **Sort by Due date** and
**All priorities** as selected. It confirmed the change to **Sort by Title**
and restored **Sort by Due date** on the same list with the original
priority and completion preferences.

With signed Core from `f3eddf1168` and Reminders from `0985f2b6d5`, Ask
Alpha described the two positions in a synthetic custom list, opened the
second saved reminder and confirmed **Back** to the same list order. It
filled **Search reminders** and opened the exact second result. The editor
showed both saved fields and the descriptions kept their values private.
The Search return restored the query and both results, and Ask Alpha
reported a failure. The synthetic reminders remained on the isolated lab
copy after owner deletion attempts.

With signed Core from `4ba2f96f55` and Reminders from `c8a4b9577e`, Ask
Alpha filled the search, opened the exact second result, and confirmed
**Back** to the same query and both ordered results. Restarting showed
both saved reminders intact and the search field blank.

On Android, a text-only manual Workflows run finished with its expected
output. Ask Alpha described Run details and pressed Done to return to the
same Run history. The standalone app's first-page Back left the task.
Reopening it showed the same finished run and output.
With signed Core and Workflows from `d00aae1fff`, Ask Alpha described
**Open finished run in position 1**, opened the existing synthetic run,
and confirmed after the exact output appeared. **Done** returned to the
same history in the same activity. The screen descriptions omitted the
routine title and output. The Launcher journey also confirmed the exact
mounted result after a delayed read and kept run dates, identities and
output out of its screen context.

Linked Inbox, Slack and Telegram composers have mounted integration
journeys. Their installed signed-in journeys require linked test accounts.
Signed Core from `ca3984e02a` on Android 35 first described and changed the
Reminders sort menu, then restored the original sort. In that same
conversation, **Describe the screen** over signed-out Inbox, **Look at my
screen** over unlinked Slack, and **What do you see?** over signed-out
Telegram each got the phone's unavailable answer. Dismissing Ask Alpha
left each companion in the same activity. The earlier Core from
`da28b9f844` had answered those screens using the Reminders exchange.

With signed Core and Inbox from `0ed62d52ae` and again from `7f664d5083`,
the standalone Inbox on Android 35 described the public **Sign in to
Alpha** screen and issued zero action handles. When the owner opened Account, the screen
offer expired. Android Back returned to the public description. The lab
restored the original HOME and Assistant roles. No account was linked.

With signed Core from `79ffbd889e` and native Settings from `0acac0f296`,
Ask Alpha described the owner-opened **Cellular download confirmation**
using its title and the **Cancel** control. **Press Cancel** returned to
the same Local AI page with the prompt closed and no download authorized.
The lab restored the original network policy. This pairing answered the
screen read on the phone after the earlier model response had failed to
describe the confirmation.

With signed Core and Messages from `d3fadf1b8a`, **Press New message**
opened the standalone draft while SMS read, SMS send and Contacts read
access were all denied. The renderer showed the draft and Core reported
that it could not confirm the open. **Fill To with 415-555-0139** put that exact
synthetic text in the visible **To** field. Core replied **Done.** after the
field was confirmed. The draft kept the number as uncommitted search text.
An attempted **Back** reached the resident turn deadline without dispatch.
The rendered **To** field still showed the same uncommitted search text.
The newer readback for **New message** waits for the protected local draft
and the actual **To** field. Its mounted journey holds the storage answer
past the original deadline and confirms the first press when the field opens.
With the same Core and signed Messages from `9e947e7873`, Core confirmed
**New message** on Android 35. The rendered draft showed a blank **To**
field and a blank message body. **Back** returned to the same Messages list
and Core confirmed it. The resident sent the terminal frame for Back
73 seconds after it sent `reply_ready`. SMS and Contacts access remained
denied throughout.
With signed Core from `79ffbd889e` and Messages from `7f49a77f98`,
**Fill To with 415-555-0139** put the exact synthetic query in the new
draft without committing a recipient. Ask Alpha described the draft
without revealing the number. The first **Press Back** closed the
recipient picker and retained the query. The second returned to a
fresh Messages list. Nothing was sent. The lab verified the synthetic
draft was gone and restored Core's original SMS AppOps.
With signed Core from `46b6267493` and Messages from `f9db2ede22`, Ask Alpha
filled **Message** in a blank New message draft after the displayed review
was approved. The mounted field showed the exact test text, **To** was
empty, and **Send** was unavailable. Leaving Messages and reopening New
message restored the exact draft. SMS read, SMS send, Contacts and
phone-state access stayed denied.

Signed native Messages and Core from `5f9f53ff5d` confirmed **Press
Attach**, described the open attachment sheet, and confirmed **Press Close
attachments** in the same conversation. The same SMS composer still held
the unsent synthetic draft after closing the sheet. SMS read, SMS send
and Contacts accesses were denied throughout.

With signed Core from `40ade956fd` and native Messages from `163981e5e6`,
Ask Alpha described a filtered list and pressed **Start chat**. It filled
**Recipient** and **Phone number** in the mounted **New conversation**
editor. Declining the **Message (optional)** review left the field empty.
Approving it filled the exact synthetic draft. **Cancel** returned to the
same filtered list. Descriptions withheld the field values, and SMS and
Contacts access stayed denied.

With those APKs, **Open conversation in position 1** opened an already
read synthetic SMS. Ask Alpha described **Back**, **Text message** and
**Attach**, keeping the sender and message private. Declining the reply
review left the field empty, and approving it filled the exact unsent
draft. Reviewed **Back** discarded the draft and restored the same list.
The lab verified the SMS record and default SMS app were unchanged,
restored the read grant, and kept send permission denied.

With signed native Phone and Core from `a1735f723e`, Ask Alpha described
the open **Contact details** sheet without sharing the contact's name or
number. In the same conversation, **Press Close contact details** returned
**Done.** Android showed the same Contacts search and matching synthetic
row after the sheet closed. Contacts and call permissions were denied.

With signed native Phone and Core from `a33de18dba`, Ask Alpha opened
**Open contact in position 2** in a filtered list and **Open favorite
contact in position 1** with the filter cleared. Both opened the same
synthetic card. **Close contact details** restored the originating list
each time. The lab verified both provider records and the favorite state,
then restored the prior search and read permission. Contact write
permission stayed denied.

With signed Core from `5ce54d23f7` and standalone Phone from `630fec5b55`,
Ask Alpha opened **Keypad** on Android 35. With Phone state denied, it
described **Recents** and **Keypad**. With the lab's read-only Phone state
grant and Android confirming an idle call state, **Press 2** and **Press
Delete digit** each returned **Done.** The digit appeared and cleared on
the same keypad. The lab revoked the grant afterward. Call and call-log
permissions stayed denied throughout.

With the same Core and the native Phone APK built at `8ab806842c`, Ask
Alpha opened the Compose **Keypad**, entered **2**, and pressed
**Backspace**. The number readout showed the digit and then cleared in the
same activity. Android's stock Dialer kept its role, and the native Phone
APK's call permission stayed denied.

With signed Core from `d68380d52d` and native Phone from `13768faae2`,
**Press Add to contacts** opened the mounted contact editor with the synthetic
Keypad number prefilled. Ask Alpha filled **Name**, **Phone** and **Label
(optional)** and the editor showed each exact value before its confirmation.
**Describe the screen** named the fields and **Cancel** while withholding the
draft values and the contact **Save** button. After cancellation, **Press
Save** on an expanded synthetic Recents row opened a separate prefilled
draft and **Press Cancel** returned to the same Phone activity. The lab
removed the synthetic call-log row and restored the original read permission. Contact
write and call placement permissions stayed denied.

With signed Core from `2b04404577` and the same native Phone APK, **What do
you see on screen?** and **What controls are visible right now?** both named
the fields and **Cancel** in the same mounted contact editor. The prefilled
number stayed out of both replies. **Press Cancel** returned to Phone.

With signed Core and native Phone from `37c696f013`, Ask Alpha described
**Expand recent call in position 1** without naming the caller. It expanded
and collapsed the same synthetic row in the same Phone activity. The
call log stayed unchanged, Android's stock Dialer kept its role, and the
Phone broker recorded no write request. The lab removed the fixture and
restored the read permission.

Native Phone's **Add to contacts** on Keypad and **Save** on an expanded,
unmatched recent call open the same prefilled **New contact** draft. Ask
Alpha confirms the mounted draft while keeping the number on the phone.
The draft's final **Save** remains an owner action. Install the Core APK
that recognizes these controls before or alongside the updated Phone APK.

Android Direct Actions let each cooperating activity define the controls it
offers. A control that is missing from the activity's semantics needs an
explicit offer and a handler that checks the current view. Google Play also
restricts autonomous use of the Accessibility Service API. Third-party APKs
need their own supported integration for dependable named control.
[Google Play Accessibility Service policy](https://support.google.com/googleplay/android-developer/answer/10964491?hl=en)

Android Assist can provide a screen structure or screenshot when a session
starts. Availability depends on the user's settings, device policy and
the app window. Android UI Automator provides cross-app instrumentation
for device tests. Alpha's cooperating activities offer current controls
through Direct Actions.
[Android Assist session](https://developer.android.com/reference/android/service/voice/VoiceInteractionSession#onHandleAssist(android.service.voice.VoiceInteractionSession.AssistState)) ·
[Android UI Automator](https://developer.android.com/training/testing/other-components/ui-automator)

Android requires owner consent for each MediaProjection capture session.
Secure windows suppress screenshots. A captured frame supplies pixels.
Custom controls need accessible names and actions for dependable presses
and fills.
[MediaProjection consent](https://developer.android.com/media/grow/media-projection#user-consent) ·
[Secure windows](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_SECURE) ·
[Custom view accessibility](https://developer.android.com/guide/topics/ui/accessibility/views/custom-views)

Camera and Photos share the last capture in the launcher. In the signed
standalone APKs, Camera lends Photos one read-only descriptor for the
capture on the current tile. The dedicated Photos activity serves that
descriptor to its own local WebView and confirms after the exact capture
decodes. The separate origin lets this viewer coexist with ordinary
Photos and keeps its browser storage separate. Closing the viewer
releases the descriptor. The handoff needs no Photos library permission.
[Android secure file sharing](https://developer.android.com/training/secure-file-sharing)

On the optional AOSP Launcher3 Home, the foreground-action prototype uses
Android's Assistant gesture. Open the workspace menu, ask Ask Alpha to press
**Apps list**, then ask it to fill **Search apps** in the drawer. The patch
binds each action to the mounted control and reports success after the drawer
or field updates. Offers contain the control label and omit the search text
and installed app list. The Alpha search widget opens chat separately when
added to the workspace.
[Launcher3 qualification steps](docs/development.md#launcher3-foreground-action-qualification)
[Pinned Launcher3 search widget](https://android.googlesource.com/platform/packages/apps/Launcher3/+/c612e6ece389f21c40f8cb9cd9a4b44239f00009/src/com/android/launcher3/qsb/)

On supported Android devices, AppFunctions lets approved callers invoke
workflows that an app declares explicitly. Those workflows can run
independently of the foreground view. Named screen actions use the
foreground view's labels and confirm what it renders after the action.
[Android AppFunctions overview](https://developer.android.com/ai/appfunctions)

Standalone control offers cover mounted controls near the viewport. Reaching
a row outside that area requires scrolling and reading the view again.
Virtualized rows need to render before they can be named. A custom canvas,
media surface or third-party web document needs its own semantics for precise
labeled control. Account linking, Android permission prompts, passwords and
payment surfaces retain their existing owner controls.

Phone Use can complement these controls with a separate owner-approved
lease for a foreground Android app. With **See screen** already on, open
Core's Ask Alpha over the app and enter **Describe the screen**, **Press**
followed by a visible label, or **Fill** followed by the field label and
`with` plus the value. **Allow** grants the displayed lease. Repeat the
command to use it. Ask Alpha confirms a press after Android accepts the
action and the resulting screen is observed. Text entry requires Android's
**Set text** action and a local readback in the same field. An unconfirmed
result needs a fresh observation. Pressing a submit button is a separate
action.

On stock Android 35 with signed Core from `09604bca42`, Ask Alpha
reported the live **Search contacts** control. **Allow** left Search
closed at zero used steps. A separate **Press Search contacts** opened the
actual blank Search field and confirmed the press with one used step.
Opening and dismissing the focused Android notification shade retired a
fresh grant early. The next press required new approval and the lab
declined it.

With signed Core from `5519795ca1`, the stock Contacts replay also passed
two **Fill Search contacts** requests with distinct synthetic values after
a successful named press. Android rendered the exact text in the same
field and window both times. The single approved grant reported zero used
steps on approval, one after the press, and two and three after the fills.
**Stop** ended the grant. The clipboard stayed unchanged and the lab
restored the original Contacts list.

Signed Core from `0ed62d52ae` passed this journey again on Android 35.
The first observation of the newly focused Contacts window returned no
visible nodes. The settled screen described **Search contacts** and the
owner approved a fresh lease. The press and two distinct fills advanced it
from zero to three used steps on the same stock Contacts window. **Stop**
ended the lease. Clipboard paste stayed blank before and after, and the
lab restored the Contacts list, Android roles and permission flags.

Android AppFunctions runs functions that apps explicitly publish. Cross-app
execution needs Android 16 and an eligible permission grant. The app still
needs to describe the labels on its current screen.
[Phone Use rules](spec/app/control/index.md) ·
[Android accessibility actions](https://developer.android.com/reference/android/view/accessibility/AccessibilityNodeInfo.AccessibilityAction) ·
[Android AppFunctions](https://developer.android.com/reference/android/app/appfunctions/AppFunctionManager)

### Linux CLI bridge

**Settings → Linux Terminal** includes an opt-in loopback bridge so agents
running inside Android's Debian Linux Terminal (such as Claude Code or Codex)
can drive Alpha through the `alpha` CLI.

- **Enable Linux Terminal (AVF) and the bridge:** open
  **Settings → Linux Terminal**. If Android Virtualization Framework (AVF) is
  not yet enabled, tap **Open Developer Options** to enable the Linux
  development environment; once AVF is ready, tap **Launch Linux Terminal**.
  Under **Linux CLI bridge (alpha CLI)**, turn on **Enable loopback CLI
  bridge**. The bridge is off by default and binds only to
  `http://127.0.0.1:<port>` with a per-session bearer token.
- **Copy the setup command into Debian:** tap **Copy setup** to copy a one-shot
  POSIX setup command to the clipboard (marked sensitive so Android hides it
  from clipboard previews). Paste and run it inside the Debian terminal: it
  writes `ALPHA_BRIDGE_URL` and `ALPHA_BRIDGE_TOKEN` to
  `${XDG_CONFIG_HOME:-$HOME/.config}/alpha/bridge.env` (mode `0600`), installs
  the bundled script to `~/.local/bin/alpha` (mode `0700`), and runs
  `"$HOME/.local/bin/alpha" version` to verify the connection.
- **Rotate the token:** tap **Rotate token** in **Settings → Linux Terminal**
  to issue a fresh per-session bearer token (invalidating the previous token,
  or issuing a new one if the bridge was already running before the screen
  opened), then tap **Copy setup** again and re-run it in Debian.
- **What the bridge can and cannot do:** the `alpha` CLI exposes five local
  commands over `127.0.0.1`: `alpha version`, `alpha battery`,
  `alpha notify <title> <body>`, `alpha share <text>`, and `alpha screen`. It
  never listens on external network interfaces, refuses symlinks or config
  permissions looser than `0600`/`0400`, and does not grant arbitrary Android
  system access or bypass owner approval prompts.

### The public site

`pnpm all @repo/site#build` generates the site's spec and the design system's
theme first and writes the page to `dist/` in `apps/site`, the page already
drawn in its HTML and every image named by its content's hash, plus
`og.png`, the 1200 by 630 social card, and `alpha-home.webp` and
`alpha-mark.svg`, at the root; `pnpm --filter @repo/site dev` serves it.
The page keeps one phone in view while the visitor scrolls: Home, then a
passage each for the calendar, a text Alpha asks before sending, a map, the
inbox and a spoken note, and the phone plays the scene of the passage reached
([`spec/site/`](spec/site/index.md)). The phone's screen is drawn in the
page after the app's own Home and conversation, sized from a 360 by 780
screen, so it is sharp at any width. Every conversation is staged in the page
and asks no service anything. The page reads without its script, the phone
resting on Home; the script (React and the demo's Effect runtime) only plays
the scenes, and under reduced motion shows each whole. `og.png` in
`apps/site/public` is the social card that `og:image` and `twitter:image`
name: the page's headline beside two of its phones, drawn from the page's own
scenes. `alpha-home.webp` in `apps/site/src` is a 370 by 813 WebP
home-screen image.

The Alpha site workflow, `.github/workflows/site-deploy.yml`, runs on `main`
when the site, its spec, the design system, `@repo/ui`, the toolchain or the
lockfile change, and on demand. It builds the same way and uploads `dist/`
with wrangler to the Cloudflare Pages project `alphaphone` under its
production branch `vibestack` (a Pages label, not a GitHub branch), and
refuses if the project's production branch is anything else; change both
together. The GitHub environment `alpha-site-production` admits `main` and
holds the `CLOUDFLARE_ACCOUNT_ID` variable and the
`CLOUDFLARE_PAGES_API_TOKEN` secret (Cloudflare Pages Edit on that account).

### Alpha Cloud

Alpha Cloud is `apps/cloud` on AlphaCompute's Cloudflare account, in the
`alphaphone.dev` zone. Deploy staging before production. Worker deployments
leave each installed app's configured hosts in place. The Android release
below changes the hosts new builds use.

| | Production | Staging |
|---|---|---|
| API Worker | `api.alphaphone.dev` | `api-staging.alphaphone.dev` |
| Web Worker (App Links, return pages) | `cloud.alphaphone.dev` | `cloud-staging.alphaphone.dev` |
| Worker names | `alphacompute-cloud-api`, `…-edge` | `alphacompute-cloud-api-staging`, `…-edge` |

The app and the Cloud operator read the same hosted rows in
`packages/deployment/deployments.json`. `apps/cloud/resources.json` names
their Workers. Keep both pairs of hosts stable after the first deployment
because signed apps use them for sign-in and verified App Links.

- **Deploy machine:** Linux or macOS with 16 GB of memory and 5 GB free
  disk, git, Node 26 and pnpm 10.24.0. In a checkout, `pnpm install`, then
  `pnpm eliza` (the pinned eliza, as the workflow does); `pnpm cloud` builds
  `@repo/cloud` before each command. Rebuild after an `eliza.lock.json` or
  `apps/cloud` change.
- **Accounts, per environment:** Cloudflare (Workers Paid, a token with
  Workers Scripts and Workers Routes Edit, Hyperdrive Edit, and Zone Read and
  DNS Edit on `alphaphone.dev`), an empty Postgres database on a direct TLS
  connection (not a transaction pooler), a persistent Redis REST cache with
  eviction disabled, Cerebras, Cartesia, and Google OAuth
  web clients for sign-in and the Gmail and Calendar connector with the redirect URIs
  `https://<api host>/api/v1/auth/google/callback` and
  `https://<api host>/api/v1/oauth/google/callback` (start Google's Gmail and
  Calendar scope verification early: it takes weeks) and, where
  `google.nativeSignIn` is on, an Android client for
  `ai.alphacompute.alphaphone` with the release certificate's SHA-1 (the App
  Links file names the signer in `apps/app/aosp/signing/release-signer.json`), a Google Maps
  Platform server key (below), and Stripe (test mode for staging, live for
  production; the tool refuses a mismatch) with Plus at exactly $30 and Pro
  at exactly $100 a month and a webhook to
  `https://<api host>/api/stripe/webhook` for `checkout.session.completed`,
  `customer.subscription.updated`, `customer.subscription.deleted`,
  `customer.subscription.pending_update_applied`,
  `customer.subscription.pending_update_expired`, `invoice.created`,
  `invoice.paid`, `invoice.payment_failed`, `payment_intent.succeeded`,
  `payment_intent.payment_failed`, `charge.refunded` and
  `charge.dispute.funds_reinstated`.
- **Sign-in email:** onboard `auth.alphaphone.dev` in [Cloudflare Email Sending](https://developers.cloudflare.com/email-service/get-started/send-emails/).
  The API Worker uses the `SIGN_IN_EMAIL` binding for `noreply@auth.alphaphone.dev`.
  Workers Paid permits sign-in codes to reach any recipient.
- **Secrets file:** copy `apps/cloud/alpha-cloud.env.example` outside the
  checkout, `chmod 600` it, fill it in, and run
  `pnpm cloud secrets --environment staging --env-file <file>` once: it adds
  the internal keys and prints the entitlement public key. Back the file up
  encrypted; it is the only copy of keys whose loss signs everyone out.
  Rotate a provider key with `--apply`, never by editing the generated values.
- **Operator profile:** one JSON file outside the checkout in the shape of
  Alpha's cloud profile (`apps/cloud/src/alpha.vibe`), with fictitious values
  filled in at `apps/cloud/profile/candidate.example.json`;
  `pnpm cloud bundle --environment <e> --profile <file>` validates and
  dry-run bundles it. Per environment:
  - `databaseIdentity`: a new `openssl rand -hex 32`, never reused; the first
    `migrate` writes it into the empty database and every later command
    refuses another.
  - `documents`: Terms and Privacy, each
    `{ title, revision, sections: [{ title, paragraphs }] }`.
  - `entitlement`: a `keyId` and `publicKeys`, the key `secrets` printed with
    that `kid`.
  - `google`: `clientId` (sign-in), `serverClientId` (connector) and
    `nativeSignIn`.
  - `billing`: Stripe's `publishableKey` and the `priceId` and `productId` of
    `plus_monthly` and `pro_monthly`.
  - `speech`: Cartesia's default voice and model, the allowed voice and model
    ids, `microsPerCharacter`, `microsPerSecond` and `languageCodes`.
  - `maps`: `coverage` and `datasetRevision`, with the key as
    `GOOGLE_MAPS_API_KEY` in the secrets file.
  - `worker`: the `plan` it sells, the embedding model and its upstream model,
    the chat and embedding prices in micros per 1,000 tokens,
    `maxCompletionTokens` and `speechDailySessionLimit`.
- **Resources:** with `CLOUDFLARE_ACCOUNT_ID` and `CLOUDFLARE_API_TOKEN`
  exported (provision and deploy read them),
  `pnpm cloud provision --environment <e> --env-file <file> --write` checks
  the zone and creates or finds the Hyperdrive configuration (query caching
  off), then commit the ids it records in `apps/cloud/resources.json`. It
  refuses an API or web host that already has an A, AAAA or CNAME record or
  is another Worker's custom domain: each host must be free, and Cloudflare
  creates its DNS record and certificate as the Worker's custom domain on the
  first deploy. A conflict is resolved in Cloudflare, never by renaming.
- **Each deploy, in order:** `pnpm cloud check`, `preflight`, `migrate`,
  `register`, `prices`, `deploy` (`--component api|edge` for one Worker; the
  API first), `smoke` and `smoke --messaging`, whose every gate must pass.
  Then by hand: `/api/health`, `/api/v1/subscriptions/plans` (Plus and Pro)
  and `/api/v1/auth/methods` on the API host and `/.well-known/assetlinks.json` (naming
  `ai.alphacompute.alphaphone`) on the web host answer. Check that Stripe's
  test webhook returns 200 and that Cloudflare Email Sending records the
  delivered code. Sign in, chat, talk and subscribe with a test card on a
  staging build.
- **From GitHub:** Cloud release changes pushed to `main` deploy both Workers
  in staging, check its public gates, and then deploy the same commit in
  production. Public checks retry while routes and certificates propagate. An
  active rollout finishes before the latest queued deploy runs. For a manual
  bundle or component deploy, dispatch
  `.github/workflows/cloud-deploy.yml` from a branch admitted by the selected
  GitHub environment. Staging admits `develop` and `main`. Production admits
  `main`. `bundle` needs only `ALPHA_CLOUD_PROFILE`. `deploy`
  also needs `ALPHA_CLOUD_ENV`, `CLOUDFLARE_API_TOKEN`, `INFERENCE_CACHE_URL`,
  `INFERENCE_CACHE_TOKEN` and `ALPHA_CLOUD_DB_CA`. The last secret holds the
  environment's dedicated PostgreSQL CA. The database commands verify the server certificate against
  that CA. Railway's TCP proxy passes through the database certificate, whose
  name is `localhost`. Resource preflight and Worker deployment use the
  original database origin from `ALPHA_CLOUD_ENV`.
- **Inference routing:** Each environment in the Alpha Railway project has its own
  Redis REST service and persistent volume. Stop admitting calls on the database-backed
  revision and drain its provider requests before directing inference traffic to the
  cache-backed Worker. For rollback, drain streams and reconcile pending usage before
  reopening the older revision. Preserve the cache during rollback.
- **Later:** a new eliza pin is a rebuild, then `check`, `preflight`,
  `migrate`, `deploy`, `prices` and `smoke`; changed operator inputs are
  another `deploy`.
- **Trouble:**

  | What it says | What to do |
  |---|---|
  | `CandidateRefused` | the profile breaks a rule of Alpha's own cloud: compare it with `apps/cloud/profile/candidate.example.json` |
  | `… is missing` from `secrets` or `deploy` | fill that name in the secrets file and run `secrets` again |
  | `must lie outside the checkout and be readable by its owner alone` | move the secrets file out of the repository and `chmod 600` it |
  | `STRIPE_SECRET_KEY must be a live key in production` (or a test key in staging) | the Stripe mode does not fit the environment |
  | `… Hyperdrive is missing: run provision first`, or a render refused for an unprovisioned id | `apps/cloud/resources.json` has no resources for this environment yet: `provision --write` |
  | `zone alphaphone.dev is not owned by the selected Cloudflare account alone` | the account id or token is of another account |
  | `migrate` or `register` refuses the database identity | `DATABASE_URL` names another database than the one `databaseIdentity` was written into |
  | `wrangler … could not start` | run `pnpm install` at the root |
  | `… is missing: build @repo/cloud first` | run the command through `pnpm cloud`, which builds it |
  | every `smoke` gate answers 503 | the API Worker cannot read its profile: `deploy --component api` |
  | `smoke` fails on a fresh host | its certificate is still being issued: wait a few minutes and rerun |
  | `smoke` fails the app registration | `register` did not run against that database |

- **Rollback:** `wrangler rollback --name <worker>` in `apps/cloud`, or the
  Worker's Deployments in the dashboard. Migrations only go forward; never roll
  the API back across one without the owner. `wrangler tail <worker>` reads
  the logs.
- **Never** paste an env file, operator inputs, a token or a database URL into
  an issue, chat or pull request. Hand the owner the `smoke` output, the
  `apps/cloud/resources.json` change, where (not what) the backups are, and
  anything that needed a workaround.
- **Android release.** Release only after a signed staging build passes email
  and Google sign-in with verified App Links. On a separate device, upgrade an
  enrolled build to the signed production candidate with app data
  intact. Verify it opens signed out, then sign in again and confirm the session
  survives relaunch. The Eliza SDK keys device credentials by API origin, so
  the Alpha Cloud origin uses a dedicated namespace. Each phone signs in again.
  Existing Eliza Cloud accounts, subscriptions and Google grants stay with Eliza
  Cloud. Roll back with a newer signed build that restores the configured hosts.

### Maps through the Cloud

Maps uses Google Maps Platform through the Cloud the phone signs in to.
Alpha builds use Alpha Cloud via eliza's routes.

- **Key:** one Google Cloud project with billing, Places API (New),
  Geocoding, Routes and Map Tiles enabled, and a separate server key for
  staging and production, restricted to those four APIs, with quotas and
  billing alerts. A Worker has no fixed egress address, so the key cannot be
  IP-restricted, and Android or referrer restrictions do not cover server
  calls. The key lives only in the Cloud's secrets.
- **Allowance:** a signed-in account with an active or trialing Plus or Pro
  plan. Eliza Cloud admits 1,000 Maps requests a day on Plus and 5,000 on Pro
  (reset at 00:00 UTC), with burst and sustained buckets of 10 and 60
  (default), 20 and 120 (Plus) and 50 and 300 (Pro). Alpha Cloud instead
  charges each request's provider cost to the plan's monthly allowance and
  admits 60 requests a minute on Plus and 120 on Pro (eliza's billing
  plans). Every admitted search, details, geocode, reverse geocode, route or
  tile counts (a first screen asks 12 to 20 tiles); capabilities and the viewport copyright do not; a provider
  error, a cancellation or a lost answer after admission still counts.
- **Live checks** with a signed-in plan account against staging, recording
  only status, error code, provider and deployed version (never credentials,
  account ids, search text or coordinates). This tree has no command that
  runs the app against a deployed Cloud; use an HTTP client holding a staging
  session, and remember a browser result is not a Pixel result. Send a fresh
  `Idempotency-Key` with every request but capabilities and viewport, tiles
  included, and never resend one after a timeout or a lost answer:

  | Request | Expected |
  |---|---|
  | `GET /api/v1/maps/capabilities` | 200: Google as provider and data source, the map on, a tile URL template under `/api/v1/maps/tiles/` |
  | `POST /api/v1/maps/places/search` `{"query":"Ferry Building, San Francisco","limit":3}` | 200 with real places, provider and attribution |
  | `POST /api/v1/maps/places/details` with an id from that search | 200 with that place |
  | `POST /api/v1/maps/routes`, a walk from 37.7749,-122.4194 to 37.7955,-122.3937 | 200 with geometry, distance, duration, steps and attribution, or a typed `no_route` |
  | `GET /api/v1/maps/tiles/12/655/1583`, `Accept: image/png` | 200, image bytes, `Cache-Control: no-store` |
  | the same tile, `Accept: application/json`, a new key | 200, base64 image data and its type, `Cache-Control: no-store` |
  | `POST /api/v1/maps/tiles/viewport` `{"zoom":12,"north":37.84,"south":37.70,"east":-122.35,"west":-122.52}` | 200 with the viewport's whole copyright |

- **Refusals:**

  | Answer | Check |
  |---|---|
  | 401 `authentication_required` | the session; a signed-out probe says nothing about Maps |
  | 403 `subscription_required` (Eliza Cloud), 402 `insufficient_credits` (Alpha Cloud) | the account's organization and its active or trialing Plus or Pro plan |
  | 503 `maps_not_configured` (Eliza Cloud), 404 `capability_unavailable` (Alpha Cloud) | the provider selection, the key, the enabled APIs and tiles |
  | 503 `maps_allowance_unconfigured` or `maps_admission_unknown` (Eliza Cloud) | the allowance settings and gate binding on the Worker that admits; never replay the admitted id |
  | 429 `rate_limited`, `allowance_exhausted` | wait for `Retry-After` or the reset; see what tile browsing used |
  | 409 `idempotency_conflict` (Alpha Cloud) | a key was reused for another request |
  | 502 `provider_invalid_response`, 503 `provider_unavailable` | Google billing, API permissions and quotas, and the Worker's egress |

### Agent context and model allowance

The resident's text model is Cerebras `qwen-3.8-27b`, through the Cloud with
one key shared by every phone; the Cloud adds no text and counts no tokens.
Cerebras gives the account 150K uncached tokens (refilling 2,500 a second)
and 750K in all; a request holds its whole input (estimated about 1.24 times
high) plus its output cap, or 16,384 when it sends none, and is refused (HTTP
429, `Retry-After: 59`, uncharged) when the allowance left is smaller. The
cache reuses a request's leading text in units of 1,024 tokens (tool
definitions, then the system prompt, then the messages) for 10 to 20 minutes;
one changed byte in a tool definition makes the rest a miss. The window is
131,072 tokens and a call writes at most 40,960, reasoning included.

The [audit runbook](docs/runbooks/agent-context-audit.md)
records model-context and cache audit findings. On this
runtime the model calls are in the on-device store's `device_records`
(`logs` collection), which the audit reads. That runbook also
records what eliza's pin already settles: since elizaOS/eliza#40250 every
request with tools carries `RESTORE_CONTEXT` in one form, so it no longer
changes the cached prefix, and #40249 bounds the re-send on the direct
route. A change to what the agent sends shows:

- the audit on a phone running it: input per turn, the allowance left and
  the provider's cached share;
- the phone-action eval on the same resident before and after, in Android
  mode, with no family's pass rate lower;
- on a long conversation, a request that depends on something older than the
  inline history still resolved, by recall or a history read;
- the same tool definition digest for the same tool name across a
  conversation's turns in one view.

### Building the image

Once checks pass on `main`, GitHub signs and publishes the launcher.
Automatic Pixel builds start after the first [OS updater enrollment](docs/development.md#os-updater-enrollment-on-gcp).
The [release operator guide](docs/development.md#cut-a-pixel-release-from-github)
covers the versioned GitHub downloads and recovery of a failed job. The
[device guide](docs/development.md#check-the-update-channels-and-a-phone)
covers the first launcher update, unattended install receipts and OS enrollment.

`pnpm --filter @repo/app aosp` stages, signs, records, verifies and enrolls
Alpha's image from a launcher APK on eliza's image tools; it never flashes a
phone or publishes an update.

- **The launcher APK:** `pnpm --filter @repo/app android inputs` checks the
  build inputs. `pnpm --filter @repo/app android build --release` builds
  the debug, unsigned release and instrumentation APKs in the app's
  `artifacts/`. `pnpm --filter @repo/app android verify` checks both
  launcher APKs and their packaged Node runtime. The build needs JDK 21
  and Android SDK platform and build-tools 36. A distributable release
  comes from the Release workflow's signed candidate.
- **Staging:** `stage --target pixel10a --apk <apk> --descriptor <launcher descriptor> --aosp-source <dir> --factory-image <stock zip> --output <new dir>`
  enrolls the enabled updater on the public stable channel by default. For a private
  qualification image, pass `--purpose qualification` to use the reviewed private HTTPS
  feed. Cuttlefish image builds are blocked until that target has a qualified updater
  feed and matching OTA certificate. Pixel staging checks that the AOSP checkout carries
  eliza's `soong-app-native` patch and every patch named with `--patch`, and
  is a production stage, which needs a reviewed `--descriptor` and a
  distributable release APK; `--development` stages the owner's own build.
  Every stage gives the launcher, at first boot, every permission, role and
  access it uses (`spec/app/image/`), and `pnpm aosp launcher-check` (run by
  both staging commands and by `pnpm cli pixel-release build`), eliza's
  launcher check with Alpha's policy, refuses a launcher that is not a
  product priv-app or would still have to ask; with `--out` it reads the
  built product's defaults after every overlay Android applies. A
  Pixel build host that applied the `soong-memory` patch names it with
  `--patch soong-memory`. A Sense listener image is Pixel 10a only, staged
  with `--listener-apk`, `--listener-descriptor` and its
  `--listener-qualification`, and `--patch` `chip`, `ops`,
  `protected-power` and `sense-policy`; without the qualification it is
  refused ([`spec/app/image/`](spec/app/image/index.md)), where develop
  staged an unqualified record with `--development`. The stager takes the
  qualification's SHA-256 from the file it is given; develop instead had it
  enrolled as `listenerQualificationSha256` in its Pixel 10a product record.
- One AOSP build runs at a time, each image with a new `BUILD_NUMBER`, or
  the package manager keeps stale metadata.

### The phone: flashing, checks and rollback

Flashing a phone is the owner's decision, for an image and a phone named by
serial. Name the phone in every command (`adb -s <serial>`,
`fastboot -s <serial>`, `ALPHA_SERIAL` for tools that read it), never the
only one attached. Record outcomes without credentials, account identifiers
or conversation text.

- **Rules of a device run:** never approve a card, sheet or Android dialog;
  read a call or SMS card's target and decline it, and stop if it is not the
  one asked for. Use only the test number 415-555-0100. Spoken, open-mic,
  real-call and approved-send checks are the owner's. A check that writes
  something of the owner's (an event, a note, a reminder) runs only with the
  owner's yes for that run, and what it made is removed after. One DevTools
  client per page; agree with any other session before attaching.
- **Before:** record the image fingerprint and slot,
  the launcher's versionCode, installed path and digest, the HOME, DIALER and
  SMS role holders, the image capability and grants, and whether an update in
  `/data` shadows the system APK. Keep the image and launcher that are on the
  phone, and the AOSP staging inputs that built them: they are the rollback,
  and their digests must match the build record of the image on the phone.
  Settle any open question about the data the phone keeps before changing it.
  `adb shell dumpsys connectivity | grep "VPN CONNECTED"` prints nothing.
- **Flash:** `fastboot -s <serial> update <image.zip>`, never with `-w`. It
  writes the current slot.
- **After boot**, and again after any reboot the owner allows: the new
  fingerprint, a higher versionCode, the launcher under
  `/product/priv-app` with no update in `/data`, its signer, privileged
  permissions and roles, `adb shell pm get-app-links --user cur ai.alphacompute.alphaphone`
  showing the sign-in host verified, an external browser on the image that
  can sign in to Google (the AOSP WebView Shell cannot), the crash buffer and
  any SELinux denials of Alpha's. On each new image, open System updates,
  verify it checks the reviewed OS channel, and confirm that Android scheduled
  the updater after reboot. Use the qualified channel for the preserving A/B
  update. Compare the phone with its baseline after the update, including
  the signed-in screen, account and plan kept; Home, the app library,
  conversations, workflows and reminders; Notes, Files, Calendar and Inbox
  content present, without copying private data; Browser and Camera; and on
  an image with telephony Phone, Contacts and Messages, with the target of
  each approval card checked.
- **Maps on the Pixel**, on the reviewed release APK, signed in with a plan:
  Google imagery, search, place details and a route; location granted only
  when asked; navigation started and stopped on a safe walking route. The
  Google Maps badge is the only credit control and opens the viewport's whole
  copyright and the request disclosure at every text size, 150% and 200%
  included, and with TalkBack; it stays reachable above sheets and
  navigation after a pan, zoom, rotation and reopening. A failure shows an
  honest unavailable state, and a Google result never appears over the
  OpenFreeMap fallback. Google-derived places and routes cannot be saved,
  shared or spoken by navigation speech, and viewing them writes nothing to
  saved places; a pin the owner drops or a place saved by hand keeps Save,
  rename and Share. Saved rows from Google, or from a provider that cannot be
  verified, stay readable and removable, without rename, sharing or
  directions, and out of route-origin choices, also after a provider outage
  or change. The badge is Google's unmodified `GoogleMaps_Logo_DarkGray.svg`
  from its [attribution assets](https://developers.google.com/static/maps/documentation/images/Google_Maps_Attribution_Assets.zip),
  kept as `apps/app/src/maps/google-maps-attribution.svg`.
  These checks cover the Maps screen alone: Google-derived answers the
  assistant speaks or keeps from a Maps read need provider-aware speech and
  retention qualified under the operator's Google agreement before the
  pilot accepts them.
- **Evidence:** the APK digest, the Cloud API and admission versions, the
  device's Android build, the connectivity, each journey checked and its
  result; a rollout is complete only once the operator's live checks and the
  owner's Pixel results are recorded.
- **Repairs:** `adb shell cmd role add-role-holder android.app.role.SMS ai.alphacompute.alphaphone`
  (and `android.app.role.DIALER`) restores a lost role;
  `adb shell pm uninstall-system-updates ai.alphacompute.alphaphone` removes
  a debuggable update over the system app and keeps its data. A phone that
  cannot reach the network may hold a dead reverse-tether VPN:
  `adb shell dumpsys connectivity` shows it; stop it, then
  `adb shell pm verify-app-links --re-verify ai.alphacompute.alphaphone`.
- **Rollback:** reflash the kept image the same way, without wiping. It
  restores the system partitions, not Alpha's data, and does not establish
  cross-release `/data` read compatibility.
- **Carrier & SIM setup** (Settings → General) reads, on request, each slot's
  IMEI, each active SIM's ICCID and network, and the hardware and baseband;
  the EID is a separate read. Android decides what it may read, and shown
  identifiers say nothing of carrier compatibility, activation or working
  calls and data.

### Releases

A successful CI run for a push to `main` starts the release automatically.
GitHub opens a draft named `alpha-v<version>` for that exact launcher source.
Protected jobs build, sign and publish `ai.alphacompute.alphaphone` to the
[stable manifest](https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-update-stable.json),
which phones install from, once its anonymous download matches the signed
bytes.

The Pixel workflow checks the physical update and recovery evidence before
building a production image with the OS updater enabled. A completed release
includes the APK, factory image, OTA, AVB public key and a bundle index with
the SHA-256 digest of each download.
[Pixel 10a installation status and download](https://github.com/AlphaPhone/alpha/releases/latest) ·
[Release procedure](CONTRIBUTING.md#releasing)

On an older Alpha OS image, updating the launcher alone leaves the OS updater
disabled. When your build qualifies and the launcher offers **Enable system updates**
on Home or in **Settings → General**, tap it and confirm the installation in
Android once. The system updater can then check for new OS versions automatically.

For the **launcher**, a phone without background updates needs one install
through **Settings → General → Install update**. To qualify automatic launcher updates, record the next
advancing offer before and after the phone takes it without interaction.
Test both the stock sideload and image-preinstalled baselines on Android 14
or later. Keep the handset offline through the before capture, then restore
unmetered networking with the screen off after unlock and Android's
silent-install eligibility in place. Keep the image's release record and vbmeta digest with its
receipt. Where **Allow automatic updates** appears, the owner can approve
Alpha as an install source. See [wireless acceptance](https://github.com/AlphaPhone/alpha/issues/889).

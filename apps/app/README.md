# @repo/app

Alpha's page: Home, the built-in apps and Ask Alpha, which Android shows as the launcher. Its requirements are
[`spec/app/`](../../spec/app/index.md), one directory per area; `pnpm check` at the root generates `gen/` here and
checks this package's types, proofs, tests and page (SPEC.md, "One spec tree").

| Piece | Is |
|---|---|
| `src/runtime/` | what every area is built on: `reacting`, `following`, `hearing`, `applying` and the jobs of `reactor.vibe`; `area` of `area.tsx`; Alpha's time and the attempts' keys; each screen contained, and one page per store |
| `src/platform/` | the world as services: eliza's agent and cloud, the phone itself and its secure store, each with the layer a phone runs, which is eliza's own client of its plugin, and the one a browser runs; `plugins.vibe` lists the services of the phone's other plugins, and `adoption.vibe` moves what the earlier Alpha kept into the new stores |
| `src/areas.ts`, `src/resident.vibe` | every screen and where it is drawn; the machines that live from launch |
| `src/shell/`, `src/ask/` | the shell (Home, the trail, Back) and Ask Alpha, over eliza's turn controller: the areas to read before writing one |
| `src/sample/`, `spec/app/sample/` | the two sample areas, which only their own journeys mount: the reminders (a read, a feed, an undo window, an attempt outside, kept across restarts) and the text size (senders, an opening that asks the phone, the phone's signals, a page-wide effect) |
| `test/fakes/` | the world faked once at each boundary: the agent's and the cloud's routes for a browser's fetch, and `phone.ts`, what Capacitor's runtime calls on a phone, with eliza's plugins behind it, typed by eliza's definitions |
| `test/eliza/` | the world of a journey over eliza's real agent and cloud, and `pnpm eliza:page`; the processes themselves are `@repo/eliza-harness`'s, for the journeys `*.eliza.test.tsx` and `pnpm dev` |
| `aosp/`, `scripts/aosp.ts` | Alpha's image (`spec/app/image/`): the Cuttlefish and Pixel 10a products, the Pixel release descriptor, its one update channel, the key manifest and public certificates, and the branding, power-voice, Sense-policy and build-host patches; `pnpm aosp` stages, signs, records, updates by cable, verifies and enrolls on eliza's image tools (`@elizaos/os`) with them. It never flashes a device or publishes an update |
| `android/`, `capacitor.config.ts`, `scripts/android.ts` | Alpha's Android host: `android/host.json`, the profile eliza's consumer-host generator (`@elizaos/os`) writes the Gradle build from, in place beside Alpha's own manifests, plugin Java (`AlphaDevice`, `AlphaCarrierSetup`, `AlphaCallState`, `AlphaOngoingCall`, the Browser's native tab host `AlphaBrowser` on eliza's `browser-surface` module, and the subclasses of eliza's plugins the page registers by their eliza names) and resources under `android/app/`; `capacitor.config.ts` holds the identity `ai.alphacompute.alphaphone`, the sign-in registration and the cloud route table from `@repo/cloud`. `pnpm android build --release` (with `ELIZAOS_VERSION_CODE=N`, release signing unset, and `TELEGRAM_API_ID` and `TELEGRAM_API_HASH` set, which every phone build carries; `--without-telegram` makes one no phone installs, as CI does) checks the inputs and the eliza pin (eliza `develop`, `eliza.lock.json`), builds the agent pack (`apps/agent`), stages its runtime payload (`libeliza_node.so` per ABI, `agent.mjs`, `manifest.json`, `inventory.json`) into `android/runtime/`, builds and audits the page with the test mocks off, generates the host and builds both distributions of the launcher with eliza's `build-consumer.mjs` into `artifacts/`: `launcher-debug.apk`, `launcher-release-unsigned.apk`, `instrumentation/launcher-androidTest.apk`, `mapping/`, `build-config.json` and `sbom/`. With `--view-tasks` the page is built as the launcher that opens each app in its own Android task (`AlphaViewTaskActivity`, one `.views.<View>` alias per app, so Recents lists, switches and closes each app): there is still one page, built by Home's `MainActivity` (`AlphaPageBridge`), and `AlphaPage` moves its WebView into whichever window is in front, so Ask Alpha, voice and every app's state are the same in every task; a window the page leaves keeps a still of it for Recents, and the page's results and permission prompts open from the window holding it (`AlphaResults`); without it the launcher keeps every app in its one page, and the third mode, the launcher with the standalone apps beside it and Launcher3 installed only as a way back, is `pnpm aosp suite stage`, which stages the launcher and its first-boot policy as `pnpm aosp stage` does and checks both with `pnpm aosp launcher-check`. `build-flags.json` beside the page records which launcher it is. `pnpm android verify` checks both APKs again and writes `artifacts/apk-manifest.json`, one debug and one release row, each with eliza's release-row fields (`runtimeProfile` `native` with the local speech receipt, `cloud` without, `voiceHost`, `runtimeNotices`, `licenceBlockers`) and the blockers eliza's `apkReleaseBlockers` finds; `pnpm android inputs` lists what is missing with the command that supplies it, and `pnpm android pin` checks the eliza pin alone. Every `pnpm android` command first builds `@repo/cloud#build` through the task graph, since `capacitor.config.ts` imports it. It never signs a release, installs or flashes |
| `licenses/`, `scripts/licences.ts`, `public/licenses/` | what Alpha ships with the licence of each part (`spec/app/image/licences.md`): `pnpm licences` writes the notices the Licences page reads, `--check` says whether they are current, `--sbom FILE` writes a CycloneDX bill of materials |

## What one area offers another

An area never holds another's service in a cell to be filled once that area is built. What it offers is one of
three things, and the area that offers it owns it:

| Offered | As | Read by |
|---|---|---|
| a fact or a request another area acts on (a draft to open in Inbox, an alarm a workflow sets in Clock, a place to show in Maps, a file to share) | a resident machine of the offering area in `src/resident.vibe`, which the other area follows or tells (`following`, `tell` of `reactor.vibe`) | the machine's events and state, through the rules of both specs |
| something drawn inside another area's screen (a Maps or Calendar card in Ask Alpha, a share sheet, a notice) | a place `<area>/<name>` in `src/areas.ts`, drawn with `alpha.slot` | the screen of the area that draws it |
| what the phone, the agent or the cloud says (what this phone admits, the agent's live feed of a screen, the device headers a request names) | a service of `src/platform/` | every area |

Each port the earlier line late-filled between areas is one of those three, owned by the area that offers it:

| Earlier port | Offered by | As | Read by |
|---|---|---|---|
| Files' share targets: an email, a text, Ask Alpha | Inbox, Messages, Ask Alpha | a resident machine of each (Inbox's `mailbox`, Messages' `messages`, Ask Alpha's conversation) that Files tells with the files chosen; the sheet is the place `files/share` | Files |
| Browser's page mail | Inbox | Inbox's resident `mailbox`, told to open a draft | Browser |
| Calendar's Maps (an event's place) | Maps | a resident machine of Maps, told to show a place | Calendar |
| Workflows' Clock (prepare, confirm, retire an alarm) | Clock | a resident machine of Clock, told the alarm a workflow suggests | Workflows |
| the assistant's email (send, the account's address) | Inbox | Inbox's resident `operations`, told to send; the address followed from `mailbox` | Ask Alpha |
| Clock's own notices (current, consume) | the shell | the shell's resident `notices`, followed and told | Ask Alpha |
| Maps' chat cards | Maps | the place `maps/card` drawn in Ask Alpha's conversation | Ask Alpha |
| Camera's composer (a scan request) | Camera | a resident machine of Camera, told the request | Ask Alpha |
| Maps' relay of a conversation, Maps' and Browser's views | the agent | `Agent.feed("view", clientId)` of `src/platform/agent.vibe`, read by the screen that shows the view | Maps, Browser |
| Workflows' reply changes | Workflows | a resident machine of Workflows, followed | Ask Alpha |
| Browser's page for a turn | Browser | a resident machine of Browser holding the selected page, followed | Ask Alpha |
| the device's capabilities and the enrolled device's headers | the phone | `Device` and the headers a request names (`spec/app/platform/index.md`) | every area |
| the idle facts (a call, account work, the sign-in card) | Telephony, Account | Telephony's resident `callBar` and Account's resident machine, followed | Settings' `updating` |


## eliza's agent and cloud

Alpha's resident agent, its cloud and the phone's plugins are eliza's (`elizaOS/eliza`, branch `develop`, its Vibestack line), pinned in
[`eliza.lock.json`](../../eliza.lock.json). The agent and the cloud run as their own Node 26 processes from a checkout
outside the repository, built once per pinned commit and shared by every worktree. The page imports eliza's clients
(`@elizaos/agent`, `@elizaos/cloud`, `@elizaos/os-bridges`) through `.eliza`, a link to that checkout
which `pnpm install` makes where the checkout is built, on this package's one copy of Effect and of Capacitor.

| Command | Does |
|---|---|
| `pnpm eliza` | once per pin: clones eliza at the pin into `~/.cache/alpha/eliza-vibestack/<commit>` (`ALPHA_ELIZA_DIR` names another place, `ALPHA_ELIZA_SOURCE` a local clone to copy), installs it, builds core, the cloud, the agent, the device package and the agent's device bundle, and links `.eliza`. Worktrees that ask at once wait for the one that builds |
| `pnpm dev` | the page over a local eliza cloud (its own `serve` command, with its staging mailbox) and the agent pack the phone ships (`@repo/agent`'s build, with every plugin and action its policy allows): one signed-in, funded owner, a scripted model (or `ALPHA_DEV_MODEL=cerebras`) and a read-only plan catalog, over state of that run alone (`ALPHA_ELIZA_STATE=<dir>` keeps the agent's and the local cloud's, so a restart reopens the same chats). `ALPHA_PHONE=1` reaches them through the fake phone's plugins, so Home shows Phone, Messages and Contacts as on an Alpha image, though sign-in, Calendar, Files and Cloud speech are then the fake phone's. With a real model, `ALPHA_MODEL_TIMING_LOG=<file>` appends one JSON line per model call: when it started, its headers, first output and end in ms, the tools it called with their arguments, the start of what it wrote and what the tools answered before it |
| `ALPHA_FAKES=1 pnpm dev` | the page over the journeys' fakes, with no eliza: what the explore stage serves. `ALPHA_FAKES=phone` gives the page the fake phone's plugins, as on an Alpha image |
| `pnpm test` | the journeys in Node. `test/<area>.eliza.test.tsx` asks the run's setup for the owner named after its file, on one local cloud, with an agent of their own (`@repo/eliza-harness/owned`); a run with none of them starts nothing |
| `pnpm test:browser` | the journeys that need a real browser, in Chromium |
| `pnpm eliza:page` | `pnpm dev` and one conversation through the page in Chromium |
| `ALPHA_DEV_MODEL=cerebras node test/eliza/notes.ts` | `pnpm dev` over a real model and the owner's Notes opens in Chromium at 390x844, each typed in Ask Alpha and spoken to Talk (the page on the fake phone's plugins, `test/eliza/phone.ts`, over the same agent): by title, by topic, the most recent, and a checklist created and opened in one turn, also over a note that shares its title. One line per turn: whether the note the turn meant opened, how long the reply and the open took, and each model call's step and time from `ALPHA_MODEL_TIMING_LOG`. `ALPHA_NOTES_ORIGIN` reuses a `pnpm dev` already serving, `ALPHA_NOTES_SHOTS` keeps a screenshot of each turn, `ALPHA_NOTES_ONLY` names the cases to run and `ALPHA_NOTES_HOW` the routes (`typed`, `spoken`). A spoken turn's line also gives what Talk said and how often the phone's relay was started, stopped and hushed, and a turn whose reply stream the page dropped says when; `ALPHA_NOTES_TRACE=1` adds each change of those, sampled as the replay waits for the note, timed from the words being heard. It exits 1 when a note did not open |
| `pnpm typecheck`, `pnpm build` | `vibelang --noEmit`; `vite build` to `dist/`, each screen in its own chunk. Both stop with the command to run where eliza is not built |

## Practice in the Android browser

With the shared [website simulators](https://github.com/lalalune/vibestack-emulators) running in device mode, set `TWINS` to that checkout and `SESSION` to its local session record. Run these commands in the Alpha repository with Android SDK 36 and the API 35 default emulator image installed.

```sh
pnpm android:twins "$(node "$TWINS/qa/android.mjs" --certificate "$SESSION")"
node "$TWINS/qa/android.mjs" link "$SESSION" apps/app/artifacts/website-twins/browser-debug.apk ai.alphacompute.native.browser.twins/ai.alphacompute.nativeapp.browser.BrowserActivity --journeys
```

The first command builds a debug-only Browser APK with package suffix `.twins`. Its temporary public certificate applies only to `127.0.0.1`. The second command creates a disposable virtual phone, opens each of the 17 local websites in Alpha Browser, runs all 17 interactive journeys (including HTML5 video/audio media verification), and verifies completion before closing the device. Pass `--hold` instead of `--journeys` to keep the virtual phone open for manual exploration (press Enter to discard it), or omit both for the automated read-only tour. Sessions use separate certificates, so rebuild when starting a new device server.

For a hosted run, choose **Android emulator evidence** in GitHub Actions and select **Run the local website tour only**. The default manual run and the nightly schedule still exercise the launcher.

// @vitest-environment happy-dom
import { Effect, Layer } from "effect";
import { TestClock } from "effect/testing";
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Preferences } from "../gen/app__settings__preferences.effect.vibe";
import { Install, attemptsOf } from "../src/runtime/attempts.vibe";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Startup, Rejected as StartupRejected } from "../gen/app__startup.effect.vibe";
import * as AccessGen from "../gen/app__startup__access.ts";
import { Machine as Access } from "../gen/app__startup__access.effect.vibe";
import * as JournalGen from "../gen/app__startup__journal.ts";
import { Machine as Journal } from "../gen/app__startup__journal.effect.vibe";
import { Machine as Recovery } from "../gen/app__startup__recovery.effect.vibe";
import { Machine as UpdatePage } from "../gen/app__update__page.effect.vibe";
import { App } from "../src/App.tsx";
import { screenShown } from "../src/assistant/screen-control.vibe";
import { screenObserveOnly } from "../src/assistant/screen-dom.ts";
import { at } from "../src/areas.ts";
import { area } from "../src/runtime/ui.tsx";
import { boot } from "../src/boot.tsx";
import { ClockRecords } from "../src/clock/shelf.vibe";
import assistantArea from "../src/assistant/index.tsx";
import { Talk } from "../src/assistant/talk.vibe";
import homeArea from "../src/home/index.tsx";
import type { Platform } from "../src/platform/platform.vibe";
import { Agent } from "../src/platform/index.vibe";
import startupArea, {
  StartupDesk,
  StartupJournalView,
  clearJournal,
  harvestExit,
  pruneJournal,
  recordFailure,
  reportPageLost,
  reportUnbuildable,
  requestReload,
  requestSwitchHome,
} from "../src/startup/index.tsx";
import { closeLayer, openLayer } from "../src/shell/shell.vibe";
import { StartupSignIn, signInShelf } from "../src/startup/signIn.vibe";
import { asleep, button, closeAll, drawn, fill, hardware, later, only, open, openOver, press, underAct, until } from "./alpha.tsx";
import { accountPlatform, accountScene } from "./fakes/account.ts";
import { holdHomeRole, scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";
import * as From from "../src/runtime/senders.auth.vibe";

const react = globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean };

const startupMounts = () => [
  ...only("home", "notice"),
  at("overlay", () => Promise.resolve({ default: startupArea })),
];

function upgradedAccount(kept: Map<string, string>, canCommit = () => true) {
  return accountScene({ signedIn: false, preferences: () => ({
    get: ({ key, launcherValue }: { readonly key: string; readonly launcherValue?: string }) => {
      const settled = canCommit() && launcherValue !== undefined;
      if (settled && !kept.has(key)) kept.set(key, launcherValue);
      return Promise.resolve({ found: kept.has(key), value: kept.get(key) ?? null, launcherValueSettled: settled });
    },
    set: ({ key, value }: { readonly key: string; readonly value: string }) => {
      kept.set(key, value);
      return Promise.resolve({ ok: true });
    },
    snapshot: () => Promise.resolve({ values: Object.fromEntries(kept) }),
  }) });
}

function expectOwnerButton(name: string) {
  const target = button(name);
  expect(target && screenObserveOnly(target)).toBe(true);
}

describe("startup", () => {
  afterEach(closeAll);

  it("Shows recovery before the shell opens (spec/app/startup/recovery.md, \"Story: See that something went wrong, and get out of it\")", async () => {
    const unavailable = Layer.effectContext<Platform, never, never>(Effect.die("unavailable startup service"));
    const alpha = boot(unavailable, []);
    const host = document.body.appendChild(document.createElement("div"));
    const root = createRoot(host);
    const reload = vi.spyOn(window.location, "reload").mockImplementation(() => undefined);
    const previous = react.IS_REACT_ACT_ENVIRONMENT;
    react.IS_REACT_ACT_ENVIRONMENT = true;
    try {
      await act(async () => {
        root.render(<App alpha={alpha} />);
        await alpha.runtime.runPromiseExit(Effect.void);
      });
      // spec/app/startup/recovery.md, "The failure screen stays until the owner's Reload rebuilds the page or its process dies, and a page without WebView stays as it is"
      const dialog = host.querySelector('[role="alertdialog"]');
      const reloadBtn = [...(dialog?.querySelectorAll("button") ?? [])].find((one) => one.textContent === "Reload");
      expect([dialog?.textContent?.includes("Something went wrong"), reloadBtn?.disabled, reload.mock.calls.length]).toEqual([true, false, 0]);
      act(() => reloadBtn?.click());
      expect(reload.mock.calls).toHaveLength(1);
    } finally {
      reload.mockRestore();
      act(() => root.unmount());
      react.IS_REACT_ACT_ENVIRONMENT = previous;
      await alpha.dispose();
      host.remove();
    }
  });

  // spec/app/startup/index.md, "Story: Start in mock mode only in a test build"; spec/app/startup/index.md, "Story: Wait for the agent"
  it("Admits mock mode only in a test build, waits for the agent with timeout, and retries with backoff (spec/app/startup/index.md, \"Story: Start in mock mode only in a test build\"; spec/app/startup/index.md, \"Story: Wait for the agent\")", async () => {
    underAct();
    const world = scene();
    world.residentAvailable = false;
    window.history.replaceState(null, "", "/?mock=1");
    try {
      const { alpha } = await open(world, startupMounts());
      const runtime = startupArea.runtime(alpha);
      // spec/app/startup/index.md, "Mock mode and fixtures are admitted only in a test build"; spec/app/startup/index.md, "Mock mode shows its banner on every surface, and Exit mock mode leaves it"
      await until(alpha, runtime, Startup, (s) => s.known && s.mock === "Mocking");
      expect(document.querySelector("[data-alpha-mock-banner]")?.textContent).toContain("Mock mode");
      await press("Exit mock mode");
      await until(alpha, runtime, Startup, (s) => s.mock === "LeftMock");
      expect(document.querySelector("[data-alpha-mock-banner]")).toBeNull();

      // spec/app/startup/index.md, "A connection that has not resolved thirty seconds after start counts as unreachable"
      await later(alpha, 31_000);
      await until(alpha, runtime, Startup, (s) => s.connection === "Unreachable");
      await vi.waitFor(() => expect(document.querySelector("[data-alpha-connection-notice]")?.textContent).toContain("Alpha could not reach your assistant"));
      world.residentAvailable = true;
      await press("Try again");
      await later(alpha, 1000);
      await vi.waitFor(async () => {
        const snap = await runtime.runPromise(Effect.flatMap(StartupDesk, (desk) => Effect.sync(() => desk.snapshot())));
        expect([snap.retryCount, snap.retryBackoffMs, snap.agentHealthy]).toEqual([1, 1000, true]);
      });
    } finally {
      window.history.replaceState(null, "", "/");
    }
  });

  // spec/app/startup/index.md, "Story: Come up knowing where Alpha runs"; spec/app/startup/index.md, "Story: Show the surface that fits"
  it("Comes up knowing where Alpha runs, and tells Home its surface and the clock how the phone writes times (spec/app/startup/index.md, \"Story: Be called up as the assistant\"; spec/app/startup/index.md, \"Story: Come up knowing where Alpha runs\"; spec/app/startup/index.md, \"Story: Show the surface that fits\")", async () => {
    underAct();
    const world = { ...scene(), phone: true };
    world.settings.hour24 = true;
    world.settings.roles = world.settings.roles.map((role) => (role.role === "home" ? { ...role, held: true, holders: ["ai.alphacompute.alphaphone"] } : role));
    const launcher = await open(world, startupMounts());
    // spec/app/startup/index.md, "The first answer decides the surface, tells Home which it is, and begins the walkthrough off the assistant-only surface; every answer says what the phone admits and how it writes times"
    await until(launcher.alpha, launcher.alpha.runtime, Startup, (s) => s.known && s.launcher && !s.assistant);
    await until(launcher.alpha, homeArea.runtime(launcher.alpha), Home, (s) => s.host === "AsLauncher");
    await until(launcher.alpha, launcher.alpha.runtime, Access, (s) => s.begun);
    // spec/app/startup/index.md, "Every answer about the phone is passed on: what it admits to the shell, and how it writes times to the areas that show them"
    expect(await launcher.alpha.runtime.runPromise(ClockRecords.use((clock) => Effect.sync(() => clock.store.snapshot().hour24)))).toBe(true);
    await launcher.close();

    // spec/app/startup/index.md, "Home is told its surface, and the walkthrough begun, once, when Alpha first knows where it runs, and the walkthrough never on the assistant-only surface"
    // spec/app/startup/call.md, "Story: Listen only when I just asked for it"
    world.launcher.assistant = true;
    const assistant = await open(world, [...startupMounts(), ...only("assistant")]);
    await until(assistant.alpha, assistant.alpha.runtime, Startup, (s) => s.known && s.assistant);
    await until(assistant.alpha, homeArea.runtime(assistant.alpha), Home, (s) => s.host === "AssistantOnly");
    // spec/app/startup/index.md, "The assistant-only surface shows chat and close, and mock mode's banner, and nothing of Home"
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-assistant-surface]")).not.toBeNull());
    expect((await assistant.alpha.runtime.runPromise(Access.use((access) => access.get()))).begun).toBe(false);
    await until(assistant.alpha, assistant.alpha.runtime, Shell, (s) => s.assistant === "Full");
    await until(assistant.alpha, assistant.alpha.runtime, Startup, (s) => !s.call.called && s.connection !== "Pending");
    await vi.waitFor(() => expect(document.querySelector('textarea[aria-label="Message Alpha"]')).not.toBeNull());
    // spec/app/startup/index.md, "Story: Be called up as the assistant"; spec/app/startup/index.md, "Close asks for the assistant surface to end, which Recovery ends once"
    const draft = "Call after lunch";
    const chat = assistantArea.runtime(assistant.alpha);
    await until(assistant.alpha, chat, Composer, (state) => state.slot === "Open" && state.away === "Free");
    await fill("Message Alpha", draft);
    await until(assistant.alpha, chat, Composer, (state) => state.editor.text && state.draft.sync === "Kept");
    await press("Close", "leave");
    await until(assistant.alpha, startupArea.runtime(assistant.alpha), Recovery, (s) => s.assistant.closed);
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-assistant-surface]")).toBeNull());
    await until(assistant.alpha, assistant.alpha.runtime, Shell, (s) => s.assistant === "Bar");
    expect(chat.runSync(Talk).board.snapshot().typed).toBe(draft);
    await assistant.close();
    const next = await open(world, [...startupMounts(), ...only("assistant")]);
    await until(next.alpha, next.alpha.runtime, Shell, (s) => s.assistant === "Full");
    await until(next.alpha, assistantArea.runtime(next.alpha), Composer, (state) => state.slot === "Open" && state.editor.text);
    await vi.waitFor(() => expect(document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message Alpha"]')?.value).toBe(draft));
    expect([world.launcher.finishedTasks, world.voice.startLiveCaptureCalls, world.ask.said]).toEqual([0, 0, []]);
  });

  it('Leaves a replacement sheet alone after an assistant launch (spec/app/startup/index.md, "Story: Be called up as the assistant")', async () => {
    underAct();
    const world = { ...scene(), phone: true };
    world.launcher.assistant = true;
    const { alpha } = await open(world, [...startupMounts(), ...only("assistant")]);
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Full");
    await vi.waitFor(() => expect(button("Shrink chat")).toBeDefined());
    await press("Shrink chat");
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Sheet");
    await press("Expand chat");
    const replaced = await alpha.runtime.runPromise(Shell.use((shell) => shell.get()));
    expect(replaced.assistant).toBe("Full");
    await press("Close", "leave");
    await until(alpha, startupArea.runtime(alpha), Recovery, (state) => state.assistant.closed);
    const current = await alpha.runtime.runPromise(Shell.use((shell) => shell.get()));
    expect([current.assistant, current.route, world.launcher.finishedTasks]).toEqual(["Full", replaced.route, 0]);
  });

  it('Takes an assistant call once and permits listening only for fresh trusted voice calls (spec/app/startup/index.md, "Story: Be called up as the assistant"; spec/app/startup/call.md, "Story: Listen only when I just asked for it")', async () => {
    underAct();
    const world = { ...scene(), phone: true, image: true };
    world.launcher.assistant = true;
    const { alpha } = await open(world, startupMounts());
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Full");
    await until(alpha, alpha.runtime, Startup, (s) => s.assistant && !s.call.called && s.connection !== "Pending");
    const call = { type: "summon", origin: "WakeWord", trusted: true, locked: false, cold: false, at: 0, account: 7 } as const;
    const take = { type: "take", over: false, account: 7, now: 0 } as const;
    const receive = (event: unknown) => alpha.runtime.runPromise(Effect.flatMap(Startup, (machine) => machine.receive(event)));
    await drawn(async () => {
      await receive(call);
      await receive({ ...call, origin: "Gesture" });
      expect((await receive(take)).out).toEqual([{ tag: "Raise", origin: "Gesture", listening: false, cold: false }]);
    });
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Full");
    const duplicate = await alpha.runtime.runPromise(Effect.flatMap(Startup, (machine) => Effect.flip(machine.receive(take))));
    expect(duplicate).toBeInstanceOf(StartupRejected);
    expect([world.voice.startCloudSpeechCalls, world.voice.startLiveCaptureCalls]).toEqual([0, 0]);
    await drawn(async () => {
      for (const request of [{ ...call, trusted: false }, { ...call, locked: true }, { ...call, account: 8 }]) {
        await receive(request);
        expect((await receive(take)).out).toEqual([{ tag: "Raise", origin: "WakeWord", listening: false, cold: false }]);
      }
      await receive(call);
      expect((await receive(take)).out).toEqual([{ tag: "Raise", origin: "WakeWord", listening: true, cold: false }]);
      await receive(call);
    });
    await later(alpha, 5001);
    await drawn(async () => {
      expect((await receive(take)).out).toEqual([{ tag: "Raise", origin: "WakeWord", listening: false, cold: false }]);
    });
  });

  // spec/app/startup/access.md, "Sign-in, another panel or a running connection covers the walkthrough"; spec/app/shell/index.md, "Only a native Android visit opens text Ask, and Back or Close settles that exact visit"
  it("Keeps the confirmed owner's step under Android text Ask until Back returns the visit", async () => {
    underAct();
    const world = { ...scene(), phone: true, image: true };
    world.settings.permissionStates.notifications = "prompt";
    const visit = { ticket: 0, canReturn: true, returned: [] as number[] };
    world.settings.textAsk = visit;
    const { alpha } = await openOver(fakeWorld(world), [...startupMounts(), ...only("assistant")], { world, requireNativeSignIn: true });
    const first = (state: AccessGen.Access) => AccessGen.panel(state) === "Walkthrough" && AccessGen.nextKey(state) === "Notifications";
    await until(alpha, alpha.runtime, Access, first);
    expect(button("Close Ask Alpha")).toBeUndefined();
    await drawn(() => {
      visit.ticket = 7;
      window.dispatchEvent(new CustomEvent("alpha-text-ask"));
    });
    await until(alpha, alpha.runtime, Access, (state) => state.covered && AccessGen.panel(state) === "Hidden");
    await vi.waitFor(() => expect(button("Close Ask Alpha")).toBeDefined());
    expect(document.querySelector("[data-alpha-home-layer]")).toBeNull();
    expect(document.body.textContent).not.toContain("Step 1 of");
    await hardware("back");
    await until(alpha, alpha.runtime, Access, first);
    expect(visit.returned).toEqual([7]);
    expect(button("Close Ask Alpha")).toBeUndefined();
    expect(document.body.textContent).toContain("Step 1 of");
    expect([world.voice.startLiveCaptureCalls, world.settings.permissionRequests]).toEqual([0, []]);
  });

  // spec/app/startup/access.md, "Story: Walk through each access in order"; spec/app/startup/access.md, "Story: Be asked when Alpha is ready for it"
  it("Walks permissions in fixed order once the owner is signed in, and keeps the saved progress through a restart (spec/app/startup/access.md, \"Story: Walk through each access in order\"; spec/app/startup/access.md, \"Story: Be asked when Alpha is ready for it\")", async () => {
    underAct();
    const world = { ...scene(), phone: true };
    world.settings.permissionStates.notifications = "prompt";
    world.settings.permissionReplies.notifications = "granted";
    // spec/app/startup/access.md, "An access Android already allows passes by itself, as continued, unless Android's prompt or a request is waiting": Android has yet to ask for the microphone, so the walkthrough stops there
    world.voice.permission = "prompt";
    world.calendar.granted = true;
    const first = await openOver(fakeWorld(world), startupMounts(), { world, requireNativeSignIn: true });
    const walking = (s: AccessGen.Access) => AccessGen.panel(s) === "Walkthrough";
    // spec/app/startup/access.md, "The walkthrough shows only for an owner who is set up, with nothing over it, until its last step"
    await until(first.alpha, first.alpha.runtime, Access, (s) => walking(s) && AccessGen.nextKey(s) === "Notifications" && AccessGen.flow(s, "Notifications") === "CanRequest");
    expect(document.body.textContent).toContain("Step 1 of");
    // spec/app/shell/layers.md, "Back goes first to the layer on top; with no layer, a held phone takes Back and Home and closes nothing; then a screen with a step of its own takes Back; otherwise the shell takes them": a sheet that opens and closes over the walkthrough leaves Back with the page, so Back never leaves Alpha mid-walkthrough
    await drawn(() => first.alpha.runtime.runPromise(openLayer("walkthrough-sheet", "SheetLayer", true)));
    await drawn(() => first.alpha.runtime.runPromise(closeLayer("walkthrough-sheet")));
    expect(document.documentElement.dataset.alphaCanGoBack).toBe("true");
    // spec/app/startup/access.md, "The step's one action asks Android, opens its Settings, or checks again"
    expect(screenShown("home", 1, false, true, false)).toBeUndefined();
    expectOwnerButton("Allow");
    await press("Allow");
    await until(first.alpha, first.alpha.runtime, Access, (s) => AccessGen.flow(s, "Notifications") === "Ready");
    expect(world.settings.permissionRequests).toEqual(["notifications"]);
    // spec/app/startup/access.md, "Continue passes a step that is ready, and on one that is not asks the owner to allow it first"
    await press("Continue");
    await until(first.alpha, first.alpha.runtime, Access, (s) => AccessGen.nextKey(s) === "Microphone");
    // spec/app/startup/access.md, "Skip is available during a background location check, on an idle known step or after a twenty second stall"
    await until(first.alpha, first.alpha.runtime, Access, (s) => AccessGen.canSkip(s, "Owner"));
    await press("Skip");
    // spec/app/startup/access.md, "Every step passed is saved"
    await until(first.alpha, first.alpha.runtime, Access, (s) => AccessGen.nextKey(s) === "Camera" && s.store.status === "Loaded");
    // spec/app/startup/access.md, "Story: Look at access again": an earlier passed step can be reopened from the walkthrough and closed back to the current step.
    const reviewMic = [...document.querySelectorAll<HTMLButtonElement>('[role="dialog"] li button')]
      .find((btn) => btn.textContent?.includes("Microphone"));
    expect(reviewMic).toBeDefined();
    await drawn(() => { reviewMic?.click(); });
    await until(first.alpha, first.alpha.runtime, Access, (s) => AccessGen.panel(s) === "Review" && s.look === "AtOne" && s.target === "Microphone");
    expect(document.querySelector('[role="dialog"] [aria-current="step"]')?.textContent).toContain("Microphone");
    await press("Done");
    await until(first.alpha, first.alpha.runtime, Access, (s) => walking(s) && AccessGen.nextKey(s) === "Camera");
    // spec/app/startup/steps.md, "Each row says Allowed, or how far, or Off, Ask, Checking or Couldn't check": native rows show their Android access level.
    expect([
      document.body.textContent?.includes("Read & write"),
      document.body.textContent?.includes("Precise · while using"),
      document.body.textContent?.includes("All files"),
    ]).toEqual([true, true, true]);
    await first.close();

    // spec/app/startup/access.md, "A restart keeps exactly the choices that were saved and every asking Android showed, and reads every access again"
    world.residentAvailable = false;
    const locating = Promise.withResolvers<void>();
    onTestFinished(() => locating.resolve());
    world.maps.permissionRead = () => locating.promise;
    const second = await openOver(fakeWorld(world), startupMounts(), { world, requireNativeSignIn: true });
    await until(second.alpha, second.alpha.runtime, Access, (s) => s.begun && walking(s) && AccessGen.nextKey(s) === "Camera");
    const kept = await second.alpha.runtime.runPromise(Access.use((access) => access.get()));
    expect([AccessGen.choiceOf(kept, "Notifications"), AccessGen.choiceOf(kept, "Microphone")]).toEqual(["Allowed", "Skipped"]);

    // spec/app/startup/access.md, "A connection error or a sign-in needing attention that arrives after a quiet finish, before the sign-in has settled, shows "All set" saying so"
    await until(second.alpha, second.alpha.runtime, Startup, (s) => s.connection === "Unreachable");
    // spec/app/startup/access.md, "Skip is available during a background location check, on an idle known step or after a twenty second stall"
    await until(second.alpha, second.alpha.runtime, Access, (s) => AccessGen.nextKey(s) === "Camera" && AccessGen.canSkip(s, "Owner"));
    await press("Skip");
    await until(second.alpha, second.alpha.runtime, Access, (s) => AccessGen.nextKey(s) === "Location" && AccessGen.flow(s, "Location") === "Checking");
    await press("Skip");
    await until(second.alpha, second.alpha.runtime, Access, (s) => AccessGen.passed(s, "Location"));
    locating.resolve();
    await until(second.alpha, second.alpha.runtime, Access, (s) => AccessGen.flow(s, "Location") === "Ready");
    expect(AccessGen.choiceOf(await second.alpha.runtime.runPromise(Access.use((access) => access.get())), "Location")).toBe("Skipped");
    while (!AccessGen.completed(await second.alpha.runtime.runPromise(Access.use((access) => access.get())))) {
      await until(second.alpha, second.alpha.runtime, Access, (s) => AccessGen.completed(s) || AccessGen.canSkip(s, "Owner"));
      if (button("Skip")) await press("Skip");
    }
    // spec/app/startup/access.md, "Story: Hear that all is set"
    // spec/app/startup/finish.md, "Story: Hear that all is set"
    await until(second.alpha, second.alpha.runtime, Access, (s) => AccessGen.panel(s) === "AllSet" && s.finish.trouble === "ConnectionFailed");
    const finished = await second.alpha.runtime.runPromise(Access.use((access) => access.get()));
    expect(AccessGen.completed(finished) && AccessGen.canDone(finished, "Owner")).toBe(true);
    expect(document.body.textContent).toContain("All set");
    expect(document.body.textContent).toContain("Connection failed");
    await press("Done");
    await until(second.alpha, second.alpha.runtime, Access, (s) => AccessGen.panel(s) === "Hidden");
    await expect.poll(() => document.body.textContent).not.toContain("All set");
  });

  it("Asks nothing on a phone where Android already allows every access, and stops only at one it does not (spec/app/startup/access.md, \"An access Android already allows passes by itself, as continued, unless Android's prompt or a request is waiting\"; spec/app/image/index.md, \"Story: Start a fresh phone with nothing to allow\")", async () => {
    underAct();
    const allowing = () => {
      const world = { ...scene(), phone: true };
      world.settings.permissionStates.notifications = "granted";
      world.settings.permissionStates.camera = "granted";
      world.calendar.granted = true;
      world.photos.access = { scope: "full", images: "full", videos: "full" };
      return world;
    };
    const held = allowing();
    const report = Promise.withResolvers<void>();
    onTestFinished(() => report.resolve());
    held.settings.reportGate = report.promise;
    const fresh = await openOver(fakeWorld(held), startupMounts(), { world: held, requireNativeSignIn: true });
    // spec/app/startup/access.md, "The walkthrough shows only for an owner who is set up, with nothing over it, until its last step": our own image grants every access at first boot, so no step shows
    await until(fresh.alpha, fresh.alpha.runtime, Access, (s) => AccessGen.completed(s) && s.ahead === 7);
    expect([document.body.textContent?.includes("Step 1 of"), held.settings.permissionRequests, held.settings.opened]).toEqual([false, [], []]);
    await fresh.close();
    report.resolve();

    localStorage.clear();
    const filesOff = allowing();
    filesOff.files.access = "denied";
    const stopped = await openOver(fakeWorld(filesOff), startupMounts(), { world: filesOff, requireNativeSignIn: true });
    // spec/app/image/index.md, "Every access the startup walkthrough offers is one the image grants": all-files access is the preinstalled grant, and once the owner turns it off the walkthrough stops there
    await until(stopped.alpha, stopped.alpha.runtime, Access, (s) => AccessGen.panel(s) === "Walkthrough" && AccessGen.nextKey(s) === "Files" && s.ahead === 6);
    expect(document.body.textContent).toContain("Step 7 of");
    await stopped.close();
  });

  // spec/app/startup/recovery.md, "Story: See that something went wrong, and get out of it"; spec/app/startup/recovery.md, "Story: Keep my drafts through a rebuild"; spec/app/startup/recovery.md, "Story: Come back after the page is lost"
  it("Recovers HomeSide and AssistantSide with draft flush, Switch Home, and loss budget (spec/app/startup/recovery.md, \"Story: See that something went wrong, and get out of it\"; spec/app/startup/recovery.md, \"Story: Keep my drafts through a rebuild\"; spec/app/startup/recovery.md, \"Story: Come back after the page is lost\")", async () => {
    underAct();
    const reported = vi.spyOn(console, "error").mockImplementation(() => undefined);
    const reload = vi.spyOn(window.location, "reload").mockImplementation(() => undefined);
    onTestFinished(() => { reload.mockRestore(); reported.mockRestore(); });
    const world = { ...scene(), phone: true };
    holdHomeRole(world);
    const brokenHome = area(Layer.empty, () => { throw new Error("Home could not be drawn"); });
    const { alpha } = await open(world, [
      at("home", () => Promise.resolve({ default: brokenHome })),
      at("overlay", () => Promise.resolve({ default: startupArea })),
    ]);
    const runtime = startupArea.runtime(alpha);

    // spec/app/startup/recovery.md, "A failure before the page has drawn, or a failure to draw at any time, shows the failure screen once, cancels every dialog open on its surface, and is recorded"
    await until(alpha, runtime, Recovery, (s) => s.home.page === "Broken" && s.home.failure === "FailedToDraw");
    expect(document.querySelector('[role="alertdialog"]')?.textContent).toContain("Something went wrong");

    // spec/app/startup/actor.md, "Each event names the owner, agent or Alpha as its sender, and only the owner answers"
    expect(await runtime.runPromise(requestReload("HomeSide", From.agent))).toBe(false);
    expectOwnerButton("Reload");
    await vi.waitFor(() => expectOwnerButton("Switch Home"));

    // spec/app/startup/recovery.md, "Switch Home opens Android's choice of Home, then its default apps, then its Settings, from the failure screen or a phone without WebView, only where Alpha is Home"
    expect(await runtime.runPromise(requestSwitchHome(true, From.owner))).toBe(true);
    await until(alpha, runtime, Recovery, (s) => s.switch.status === "Loaded" && s.route === "Chooser");
    expect(world.settings.opened).toEqual(["home"]);
    world.settings.refuseRecovery = ["home", "default-apps"];
    expect(await runtime.runPromise(requestSwitchHome(true, From.owner))).toBe(true);
    await until(alpha, runtime, Recovery, (s) => s.switch.status === "Loaded" && s.route === "AndroidSettings");
    expect(world.settings.recoveryAttempts).toEqual(["home", "home", "default-apps", "system"]);
    expect(world.settings.opened).toEqual(["home", "system"]);

    // spec/app/startup/recovery.md, "Reload first asks every area holding a draft on that surface to put it on the phone, and rebuilds when they have"
    await press("Reload");
    await until(alpha, runtime, Recovery, (s) => s.home.page === "Starting" && s.home.number === 2);
    expect(reload.mock.calls).toHaveLength(1);
    // spec/app/startup/journal.md, "A failure Alpha sees itself is recorded when it happens"
    await until(alpha, runtime, Journal, (s) => s.entries.some((entry) => entry.kind === "FailedToDraw"));

    // spec/app/startup/recovery.md, "Within the budget a lost page is rebuilt at once, at most three times a minute; past it, the owner chooses on Android's Home and elsewhere Alpha waits five seconds"
    await runtime.runPromise(reportPageLost("AssistantSide", true, 1, true));
    await until(alpha, runtime, Recovery, (s) => s.assistant.number === 2);
    await runtime.runPromise(reportPageLost("AssistantSide", true, 2, true));
    await until(alpha, runtime, Recovery, (s) => s.assistant.number === 3);
    await runtime.runPromise(reportPageLost("AssistantSide", true, 3, true));
    await until(alpha, runtime, Recovery, (s) => s.assistant.number === 4 && s.quick === 3);
    await runtime.runPromise(reportPageLost("AssistantSide", true, 4, true));
    await until(alpha, runtime, Recovery, (s) => s.assistant.page === "Rebuilding" && s.assistant.wait === "Backoff");
    await later(alpha, 5000);
    await until(alpha, runtime, Recovery, (s) => s.assistant.number === 5 && s.assistant.page === "Starting");

    // spec/app/startup/recovery.md, "A phone without Android's WebView says so, is recorded, and is never rebuilt"
    await drawn(() => runtime.runPromise(reportUnbuildable("AssistantSide")));
    await until(alpha, runtime, Recovery, (s) => s.assistant.page === "Unbuildable");
  });

  // spec/app/startup/journal.md, "Story: Remember what went wrong"
  it("Keeps a journal of fifty entries over thirty days (spec/app/startup/journal.md, \"Story: Remember what went wrong\")", async () => {
    underAct();
    const world = scene();
    const first = await open(world, startupMounts());
    const firstRuntime = startupArea.runtime(first.alpha);

    // spec/app/startup/journal.md, "A new entry pushes out the oldest once fifty are held"; spec/app/startup/journal.md, "At each start the journal drops what is older than thirty days, or dated further ahead than that"
    await firstRuntime.runPromise(clearJournal(true));
    for (let i = 0; i < 55; i += 1) {
      await firstRuntime.runPromise(recordFailure("FailedToDraw"));
    }
    const after55 = await firstRuntime.runPromise(Effect.flatMap(Journal, (m) => m.get()));
    expect(after55.entries.length).toBe(JournalGen.capacity);

    await firstRuntime.runPromise(harvestExit(1, "Crashed", 1000));
    expect(await firstRuntime.runPromise(harvestExit(1, "Crashed", 2000))).toBe(false);

    await first.close();
    asleep(world, JournalGen.retention + 10_000);
    const { alpha } = await open(world, startupMounts());
    const runtime = startupArea.runtime(alpha);
    await until(alpha, runtime, Journal, (state) => state.entries.length === 0 && state.dropped > after55.dropped);
    await runtime.runPromise(recordFailure("Uncaught"));
    await runtime.runPromise(pruneJournal());
    const afterPrune = await runtime.runPromise(Effect.flatMap(Journal, (m) => m.get()));
    expect([afterPrune.entries.length, afterPrune.dropped > 0]).toEqual([1, true]);

    const host = document.body.appendChild(document.createElement("div"));
    const root = createRoot(host);
    await drawn(() => root.render(<StartupJournalView runtime={runtime} testBuild />));
    expect(host.textContent).toContain("Uncaught error");
    await drawn(() => {
      const clearBtn = [...host.querySelectorAll("button")].find((b) => b.textContent === "Clear");
      clearBtn?.click();
    });
    await until(alpha, runtime, Journal, (s) => s.entries.length === 0);
    await drawn(() => root.unmount());
    host.remove();
  });

  it('Keeps a previous launcher’s on-device choice through the upgrade and the next cold start (spec/app/settings/preferences.md, "Story: Keep my preferences through a restart"; spec/app/account/signIn.md, "Story: Sign in when Alpha needs it")', async () => {
    underAct();
    const mode = "alpha.aiMode";
    const model = "alpha.localModel";
    const before = [[mode, "local"], [model, "gemma-4-e2b-it-q4"], ["alpha.textScale", "115"]] as const;
    for (const [key, value] of before) localStorage.setItem(key, value);
    const kept = new Map<string, string>();
    let reachable = false;
    const owner = upgradedAccount(kept, () => reachable);

    for (const opening of ["uncommitted", "upgrade", "restart"]) {
      document.documentElement.style.removeProperty("font-size");
      reachable = opening !== "uncommitted";
      const { alpha, close } = await openOver(accountPlatform(owner), startupMounts(), { requireNativeSignIn: true });
      const runtime = startupArea.runtime(alpha);
      await drawn(() => runtime.runPromise(StartupSignIn.use((service) => service.check())));
      await vi.waitFor(async () => {
        const { stage, accountConfirmed } = await runtime.runPromise(Effect.map(signInShelf, (shelf) => shelf.snapshot()));
        expect({ stage, accountConfirmed }, opening).toEqual({ stage: reachable ? "Admitted" : "Required", accountConfirmed: false });
      });
      if (reachable) {
        await until(alpha, alpha.runtime, Preferences, (state) => state.size > 0);
        const preferences = await alpha.runtime.runPromise(Effect.flatMap(Preferences, (prefs) => prefs.get()));
        expect([preferences.size, document.documentElement.style.fontSize]).toEqual([115, "115%"]);
      }
      for (const [key, value] of before) {
        expect(kept.get(key)).toBe(reachable ? value : undefined);
        expect(localStorage.getItem(key)).toBe(reachable ? null : value);
      }
      await close();
    }
  });

  it('Retains operation keys and sharing opt-outs through a launcher update (spec/kit/attempt.md, "A retry keeps the number of the attempt it retries"; spec/app/settings/preferences.md, "What the phone could not read is taken as asking first, loading no images and sharing nothing")', async () => {
    underAct();
    const earlier = crypto.randomUUID();
    const later = crypto.randomUUID();
    const key = "alpha.install";
    const scope = "inbox@kept-epoch";
    const originalOperation = await Effect.runPromise(attemptsOf({ id: earlier, launch: "before" }, scope).key(7));
    const choices = { askFirst: true, images: false, shares: ["BrowserPage"] };
    const kept = new Map<string, string>();
    localStorage.setItem(key, earlier);
    localStorage.setItem("alpha.preferences", JSON.stringify(choices));
    localStorage.setItem("alpha.appearance.v1", "dark");
    for (const opening of ["uncommitted", "direct", "split", "damaged"] as const) {
      if (opening === "split") {
        kept.set(key, later);
        localStorage.setItem(key, earlier);
        kept.delete("alpha.preferences");
        localStorage.setItem("alpha.browser.device.v1", JSON.stringify({
          askBeforeAgentActions: true, autoLoadMailImages: false, agentLocationEnabled: false,
          agentBrowserPageEnabled: true, agentGmailChanges: false, agentCalendarEdits: false,
        }));
      }
      if (opening === "damaged") {
        kept.delete("alpha.preferences");
        localStorage.setItem("alpha.preferences", "{");
      }
      const canCommit = opening !== "uncommitted";
      const { alpha, close } = await openOver(accountPlatform(upgradedAccount(kept, () => canCommit)), startupMounts());
      const guarded = opening === "uncommitted" || opening === "damaged";
      await until(alpha, alpha.runtime, Preferences, (state) => state.document.read.status === (guarded ? "Failed" : "Loaded"));
      const prefs = await alpha.runtime.runPromise(Effect.flatMap(Preferences, (service) => service.get()));
      const shares = opening === "split" ? ["BrowserPage", "DriveChanges", "TelegramContext", "SlackContext", "SignalContext"] : choices.shares;
      expect([prefs.document.read.status, prefs.askFirst, prefs.images, prefs.shares], opening)
        .toEqual([guarded ? "Failed" : "Loaded", true, false, guarded ? [] : shares]);
      if (opening === "split") expect(localStorage.getItem("alpha.browser.device.v1")).toBeNull();
      if (canCommit) {
        const install = await alpha.runtime.runPromise(Install);
        const expected = opening === "direct" ? earlier : later;
        expect(install.id).toBe(expected);
        const operation = await alpha.runtime.runPromise(attemptsOf(install, scope).key(7));
        expect(operation === originalOperation).toBe(opening === "direct");
        expect(kept.get(key)).toBe(expected);
        expect(kept.get("alpha.appearance")).toBe(JSON.stringify({ theme: "Dark", legible: false }));
        expect(localStorage.getItem(key)).toBe(opening === "direct" ? null : earlier);
      } else {
        expect(kept.has(key)).toBe(false);
        expect(localStorage.getItem(key)).toBe(earlier);
      }
      await close();
    }
  });

  // spec/app/startup/index.md, "Story: Wait for the agent"; spec/app/account/signIn.md, "Story: Sign in when Alpha needs it"
  it("Suppresses the unreachable assistant banner during active first-run sign-in, probes once admitted, and still shows it when sign-in is disabled and unreachable", async () => {
    underAct();
    const connectivity = Promise.withResolvers<void>();
    onTestFinished(() => connectivity.resolve());
    const acc = accountScene({ signedIn: false, connectivityGate: connectivity.promise });
    const { alpha: signInAlpha, close: closeSignIn } = await openOver(accountPlatform(acc), startupMounts(), { requireNativeSignIn: true });
    const signInRuntime = startupArea.runtime(signInAlpha);
    await until(signInAlpha, signInRuntime, UpdatePage, (s) => s.mount === "Mounted");
    await drawn(() => signInRuntime.runPromise(StartupSignIn.use((s) => s.check())));
    await vi.waitFor(async () => {
      const read = await signInRuntime.runPromise(Effect.map(signInShelf, (s) => s.snapshot()));
      expect(read.stage).toBe("Required");
    });

    await drawn(() => signInRuntime.runPromise(TestClock.adjust(31_000)));
    await until(signInAlpha, signInRuntime, Startup, (s) => s.known && s.connection === "Unreachable");
    expect(document.querySelector("[data-alpha-connection-notice]")).toBeNull();
    expect(document.querySelector("[data-alpha-startup-mark]")).toBeNull();
    expect(screenShown("home", 1, false, true, false)).toBeUndefined();
    expect(document.body.textContent).not.toContain("Alpha could not reach your assistant");

    await drawn(() => signInRuntime.runPromise(StartupSignIn.use((s) => s.useLocalMode())));
    acc.online = false;
    await drawn(() => connectivity.resolve());
    await vi.waitFor(async () => {
      const snap = await signInRuntime.runPromise(Effect.flatMap(StartupDesk, (desk) => Effect.sync(() => desk.snapshot())));
      expect([snap.probingAfterSignIn, snap.agentHealthy]).toEqual([false, true]);
    });
    expect(document.querySelector("[data-alpha-connection-notice]")).toBeNull();
    const admitted = await signInRuntime.runPromise(Effect.map(signInShelf, (s) => s.snapshot()));
    expect([admitted.stage, admitted.connection]).toEqual(["Admitted", undefined]);
    await closeSignIn();

    const stopped = accountScene({ signedIn: true, agentState: "stopped" });
    const unreachablePlatform = Layer.provideMerge(
      Layer.effect(Agent, Effect.map(Agent, (base) => ({
        ...base,
        runtime: { ...base.runtime, request: () => Promise.reject(new Error("agent offline")) },
      }))),
      accountPlatform(stopped),
    );
    const { alpha: disabledAlpha } = await openOver(unreachablePlatform, startupMounts(), { requireNativeSignIn: false });
    // spec/app/account/index.md, "The first start is made by itself when Alpha opens": at launch, with no Account or Wallet screen opened.
    await vi.waitFor(() => expect(stopped.agentState).toBe("running"), { timeout: 10_000 });
    const disabledRuntime = startupArea.runtime(disabledAlpha);
    await until(disabledAlpha, disabledRuntime, UpdatePage, (s) => s.mount === "Mounted");
    await until(disabledAlpha, disabledRuntime, Startup, (s) => s.known && s.connection === "Unreachable");
    await vi.waitFor(async () => {
      await drawn(() => Promise.resolve());
      expect(document.querySelector("[data-alpha-connection-notice]")?.textContent ?? "").toContain("Alpha could not reach your assistant");
    });
  });

  it('Shows Ready to continue and hides Skip once the last needed onboarding permission is allowed (spec/app/startup/access.md, "Story: Walk through each access in order")', async () => {
    underAct();
    const world = { ...scene(), phone: true };
    world.settings.permissionStates.notifications = "granted";
    world.settings.permissionStates.camera = "granted";
    world.calendar.granted = false;
    world.photos.access = { scope: "full", images: "full", videos: "full" };
    const running = await openOver(fakeWorld(world), startupMounts(), { world, requireNativeSignIn: true });

    await until(running.alpha, running.alpha.runtime, Access, (s) => AccessGen.panel(s) === "Walkthrough" && AccessGen.nextKey(s) === "Calendar");
    expect(document.body.textContent).toContain("Step 5 of 7");
    expect(button("Skip")).toBeDefined();

    await press("Allow");
    await until(running.alpha, running.alpha.runtime, Access, (s) => AccessGen.flow(s, "Calendar") === "Ready");
    expect(document.body.textContent).toContain("Ready to continue");
    expect(document.body.textContent).not.toContain("Step 5 of 7");
    expect(button("Skip")).toBeUndefined();

    await press("Continue");
    await until(running.alpha, running.alpha.runtime, Access, (s) => AccessGen.completed(s));
    await running.close();
  });
});

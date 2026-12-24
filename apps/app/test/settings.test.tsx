// @vitest-environment happy-dom
import { Effect } from "effect";
import { act } from "react";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import * as Activity from "../gen/app__settings__activity.effect.vibe";
import * as Android from "../gen/app__settings__android.effect.vibe";
import * as Carrier from "../gen/app__settings__carrier.effect.vibe";
import * as Developer from "../gen/app__settings__developer.effect.vibe";
import * as Facts from "../gen/app__settings__facts.effect.vibe";
import * as Licences from "../gen/app__settings__licences.effect.vibe";
import * as LocalPii from "../gen/app__settings__localPii.effect.vibe";
import * as PaymentCards from "../gen/app__settings__paymentCards.effect.vibe";
import * as Network from "../gen/app__settings__network.effect.vibe";
import * as Prefs from "../gen/app__settings__preferences.effect.vibe";
import * as Reset from "../gen/app__settings__reset.effect.vibe";
import * as Pages from "../gen/app__settings.effect.vibe";
import * as Access from "../gen/app__account__access.effect.vibe";
import * as Walkthrough from "../gen/app__startup__access.effect.vibe";
import * as Session from "../gen/app__account__session.effect.vibe";
import * as Journal from "../gen/app__startup__journal.effect.vibe";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Collection } from "../gen/app__notices__collection.effect.vibe";
import { Machine as PhoneDetails } from "../gen/app__phone__details.effect.vibe";
import { Machine as Listener } from "../gen/app__voice__listener.effect.vibe";
import { Machine as conversationMachine } from "../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import * as Layers from "../gen/app__shell__layers.effect.vibe";
import { NOT_DISPATCHED, type DeviceOperation } from "@elizaos/agent";
import * as Plan from "../gen/app__account__plan.effect.vibe";
import { openPlanFromReply } from "../src/account/allowance.vibe";
import { showSection } from "../src/account/agent.vibe";
import { accountShelfSnapshot, googleAccessKey } from "../src/account/bridge.vibe";
import { accountRuntime } from "../src/account/index.tsx";
import { profileShelf } from "../src/account/profile.vibe";
import { executeMedia } from "../src/assistant/media-executors.ts";
import assistant from "../src/assistant/index.tsx";
import { screenAction, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import home from "../src/home/index.tsx";
import collection from "../src/notices/SettingsCollection.tsx";
import phoneDetails from "../src/phone/settingsDetails.tsx";
import { Agent } from "../src/platform/index.vibe";
import { nativeRemotePlugin } from "../src/platform/agent.vibe";
import { reportOf } from "../src/settings/about.vibe";
import { systemOperation } from "../src/settings/agent.vibe";
import type { Place } from "../src/areas.ts";
import settings from "../src/settings/index.tsx";
import { Found } from "../src/settings/phone.vibe";
import { passwordProviderShelf } from "../src/settings/passwords.vibe";
import { From, storeKey } from "../src/runtime/index.vibe";
import { button, closeAll, drawn, fill, hardware, later, only, open as openAlpha, openOver, press, pressOnTop, seen, underAct, until } from "./alpha.tsx";
import { sendTyped } from "./review-support.tsx";
import { account, checkoutSession, checkoutUrl, type CheckoutScene, type RedemptionScene } from "./fakes/cloud.ts";
import { type ListenerScene, notices } from "./fakes/settings.ts";
import { alphaImage, type Scene, scene } from "./fakes/scene.ts";
import { alsoPending, textReview } from "./fakes/text-review.ts";
import { fakeWorld } from "./fakes/world.vibe";

underAct();
afterEach(closeAll);
// spec/app/settings/index.md, "The build says once whether it is a development build, and the phone whether Alpha runs on a phone and on an Alpha image": these journeys open the development build with its developer tools.
history.replaceState(null, "", "/?tools=1");

const originalFetch = globalThis.fetch;
const shipped = vi.fn(() => Promise.resolve(Response.json(notices)));
const fetchWithNotices: typeof fetch = (input, init) => {
  const url = typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
  return url.endsWith("licenses/third-party-notices.json") ? shipped() : originalFetch(input, init);
};
vi.stubGlobal("fetch", fetchWithNotices);

const noGoogleChanges = { gmailChanges: false, calendarEdits: false, driveChanges: false };

const settingsMounts = (...more: Place[]) => only("home", "view:Settings", "settings/phone", "settings/activity", "settings/notification-collection", "overlay", ...more);
const open = (world: Scene, ...more: Place[]) => openAlpha(world, settingsMounts(...more));

/** The row, switch or choice whose title is `title`, as a person reads it: a row's title, never its decorative icon or its value beside it, and never a row on a page covered by the one open over it. */
const titled = (title: string) => [...document.querySelectorAll<HTMLElement>("button, label")].find((found) => !found.closest("[inert]") && found.querySelector("span:not([aria-hidden]) > span")?.textContent === title);

/** Press the row titled `title`; a switch's or a choice's row presses its control, as a tap on the row does. */
const tap = (title: string) => drawn(() => {
  const found = titled(title);
  if (!found) throw new Error(`no row ${title}`);
  const control = found instanceof HTMLLabelElement ? document.getElementById(found.htmlFor) : found;
  (control ?? found).click();
  return Promise.resolve();
});

const page = (alpha: Awaited<ReturnType<typeof open>>["alpha"]) => alpha.runtime.runPromise(Pages.Machine.use((pages) => pages.get())).then((state) => state.page);

// spec/app/settings/index.md, "A row opens only an admitted page that hangs from the page showing, at its top"
async function pressInGeneral(alpha: Awaited<ReturnType<typeof open>>["alpha"], label: string) {
  const chat = assistant.runtime(alpha);
  await until(alpha, chat, conversationMachine, (state) => state.observing && state.context.section === "General");
  const { context, observing } = await chat.runPromise(conversationMachine.use((conversation) => conversation.get()));
  const words = `Press ${label}`;
  const visit = screenVisit(screenShown("settings", context.revision, context.sensitive, observing, false, words), words);
  await drawn(async () => {
    const receipt = chat.runPromise(screenAction({ type: "screen_press", label }, () => Promise.resolve(true), false, visit));
    await later(alpha, 150);
    expect(await receipt).toEqual({ kind: "applied" });
  });
}

/** Back closes the Account sheet onto the top of Settings. */
async function backFromAccount(alpha: Awaited<ReturnType<typeof open>>["alpha"]) {
  await hardware("back");
  await until(alpha, alpha.runtime, Layers.Machine, (state) => !Layers.listed(state, "account"));
  expect(await page(alpha)).toBe("Top");
}

/** Account closes back to Settings' top page with focus restored to its Account row. */
async function returnedToAccountRow(alpha: Awaited<ReturnType<typeof open>>["alpha"]) {
  await until(alpha, alpha.runtime, Layers.Machine, (state) => !Layers.listed(state, "account"));
  await vi.waitFor(() => expect(document.activeElement).toBe(titled("Account")));
  expect(await page(alpha)).toBe("Top");
}

/** Alpha on a phone, its Settings open at the first page with the phone's facts read. */
async function settingsOpen(world = { ...scene(), phone: true }, ...more: Place[]) {
  return settingsOver(await open(world, ...more), world);
}

/** Settings on the phone as its owner has it: signed in, with the startup walkthrough passed step by step and closed. */
async function signedInSettingsOpen(world = { ...scene(), phone: true }) {
  const running = await openOver(fakeWorld(world), settingsMounts(), { world, requireNativeSignIn: true });
  const passed = (s: Walkthrough.Access) => s.begun && Walkthrough.completed(s);
  const walkthrough = () => running.alpha.runtime.runPromise(Walkthrough.Machine.use((access) => access.get()));
  while (!passed(await walkthrough())) {
    await until(running.alpha, running.alpha.runtime, Walkthrough.Machine, (s) => passed(s) || Walkthrough.canSkip(s, "Owner"));
    if (button("Skip")) await press("Skip");
  }
  if (Walkthrough.panel(await walkthrough()) === "AllSet") await press("Done");
  await until(running.alpha, running.alpha.runtime, Walkthrough.Machine, (s) => Walkthrough.panel(s) === "Hidden");
  return settingsOver(running, world);
}

async function settingsOver(running: Awaited<ReturnType<typeof open>>, world: Scene) {
  await until(running.alpha, home.runtime(running.alpha), Home, (state) => state.tiles.load.status === "Loaded");
  await vi.waitFor(() => expect(button("Settings")).toBeDefined(), { timeout: 15_000 });
  await press("Settings");
  await until(running.alpha, running.alpha.runtime, Shell, (s) => s.trail.at(-1) === "Settings");
  const machines = settings.runtime(running.alpha);
  return { ...running, world, machines };
}

const untilProfile = (
  alpha: Awaited<ReturnType<typeof open>>["alpha"],
  expected: object = { tag: "Read", plan: { tag: "PlanRead" } },
  timeout = 1_000,
) => drawn(async () => {
  const shelf = await alpha.runtime.runPromise(profileShelf);
  await vi.waitFor(() => expect(shelf.snapshot()).toMatchObject(expected), { timeout });
});

async function openAccountPlans(world: Scene) {
  const { alpha } = await settingsOpen(world);
  await tap("Account");
  await untilProfile(alpha);
  await viewPlans();
  return alpha;
}

async function viewPlans() {
  const plans = await vi.waitFor(() => {
    const control = [...document.querySelectorAll("summary")].find((row) => row.textContent?.trim() === "View plans");
    if (!control) throw new Error("No Plans control");
    return control;
  });
  if (!plans.closest("details")?.open) await drawn(() => plans.click());
}

function confirmBillingAccount(world: Scene, ok: boolean) {
  if (!ok) return Promise.reject(new Error("Wrong confirmation"));
  world.voice.billingVerified = world.voice.credentialId;
  return Promise.resolve({ request: 1, attempt: 1, verdict: "account-confirmed" as const });
}

describe("Settings", () => {
  it('Opens browser Notifications from App permissions and returns to Privacy (spec/app/settings/index.md, "The owner can open Notifications from App permissions")', async () => {
    const { alpha, machines } = await settingsOpen({ ...scene(), phone: false });
    await press("Privacy");
    await press("Permissions");
    await vi.waitFor(() => {
      const panel = document.querySelector('[data-settings-page="App permissions"]');
      expect(panel?.textContent).toContain("Selected");
      expect(panel?.textContent).toContain("Chosen files");
      expect(panel?.textContent).not.toContain("Calendar");
    });
    await tap("Notifications");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "PrivacyNotifications");
    await press("Back to Privacy");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "Privacy");
    await press("Back to Settings");
    await press("General");
    await tap("Notifications");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "Notifications");
    await press("Back to General");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "General");
  });

  it('A page opened from a row takes focus on its Back, off the row left under it (spec/app/shell/focus.md, "A new screen is given focus within twelve frames, unless the owner has already moved it there")', async () => {
    const { alpha, machines } = await settingsOpen({ ...scene(), phone: false });
    await drawn(() => button("Privacy")?.focus());
    await press("Privacy");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "Privacy");
    await vi.waitFor(() => expect(document.activeElement).toBe(button("Back to Settings")));
    await drawn(() => button("Permissions")?.focus());
    await press("Permissions");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "Permissions");
    await vi.waitFor(() => expect(document.activeElement).toBe(button("Back to Privacy")));
  });

  it('Account opens over Settings as a page with Back, and Back returns to its row (spec/app/settings/index.md, "Each page links to what another area owns there")', async () => {
    const { alpha } = await settingsOpen({ ...scene(), phone: true }, "settings/account");
    for (const leave of [() => press("Back to Settings"), () => hardware("back")]) {
      await vi.waitFor(() => expect(titled("Account")).toBeDefined());
      await drawn(() => titled("Account")?.focus());
      await tap("Account");
      await until(alpha, alpha.runtime, Layers.Machine, (state) => Layers.listed(state, "account"));
      await vi.waitFor(() => expect(document.activeElement).toBe(button("Back to Settings")));
      expect(document.activeElement?.closest('[data-settings-page="Account"]')).not.toBeNull();
      expect(document.querySelector("[data-alpha-assistant-host]")?.hasAttribute("inert")).toBe(false);
      await leave();
      await returnedToAccountRow(alpha);
    }
  });

  // spec/app/account/session.md, "A sign-in or sign-out the phone made outside Alpha is read back only while nothing is under way"
  it("uses another tab's session change only as a hint to verify the current browser account", async () => {
    const world = scene();
    const { alpha } = await settingsOpen(world);
    await until(alpha, alpha.runtime, Session.Machine, (s) => Session.currentSignIn(s) > 0);
    const key = storeKey(Session.Machine.key, 1);
    const hint = (changed: string | null) => drawn(() => window.dispatchEvent(new StorageEvent("storage", { key: changed, newValue: "untrusted" })));
    const active = () => alpha.runtime.runPromise(Session.Machine.use((session) => session.get()));
    const first = await active();
    const pending = Promise.withResolvers<void>();
    world.accountAnswer = pending.promise;
    const reads = world.accountReads;
    try {
      await hint(key);
      await vi.waitFor(() => expect(world.accountReads).toBeGreaterThan(reads));
    } finally {
      delete world.accountAnswer;
      await drawn(() => pending.reject(new Error("offline")));
    }
    expect((await active()).store.ticket).toBe(first.store.ticket);
    world.signedIn = false;
    await hint("unrelated");
    expect((await active()).account).toBe(first.account);
    await hint(key);
    await until(alpha, alpha.runtime, Session.Machine, (s) => s.known && s.account === 0);
    world.signedIn = true;
    await hint(null);
    await until(alpha, alpha.runtime, Session.Machine, (s) => Session.currentSignIn(s) > first.signIn);
  });

  it('Recovers an unavailable browser account only after Try again (spec/app/account/session.md, "A sign-in the phone cannot read is said so and can be read again")', async () => {
    const world = { ...scene(), signedIn: false };
    const { alpha } = await settingsOpen(world);
    await untilProfile(alpha, { tag: "SignInRequired" });
    await vi.waitFor(() => expect(titled("Account")?.textContent).toContain("Signed out"));
    await tap("Account");
    await untilProfile(alpha, { tag: "SignInRequired" });
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Unavailable"));

    world.signedIn = true;
    expect(document.querySelector('[role="dialog"]')?.textContent).not.toContain(account.email);
    await press("Try again");
    await untilProfile(alpha, { tag: "Read" });
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')?.textContent).toContain(account.email));
    await backFromAccount(alpha);

    world.signedIn = false;
    await drawn(() => titled("Account")?.focus());
    await tap("Account");
    await untilProfile(alpha, { tag: "SignInRequired" });
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Unavailable"));
    await press("Back");
    await returnedToAccountRow(alpha);
  });

  it(`On the launcher, Settings' and Workflows' first pages draw no Back and Android's Back still leaves them (spec/app/shell/index.md, "On the launcher the first page of Settings and of Workflows draws no Back, and Android's Back still leaves it")`, async () => {
    const world = { ...scene(), phone: true };
    world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: true } : role);
    const { alpha } = await settingsOpen(world);
    await vi.waitFor(() => expect(document.querySelector("main")?.hasAttribute("data-alpha-launcher")).toBe(true));
    expect(button("Back")).toBeUndefined();
    await hardware("back");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
    await press("Workflows");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.at(-1) === "Workflows");
    expect(button("Back")).toBeUndefined();
    await hardware("back");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
    for (const app of ["Inbox", "Calendar"] as const) {
      await drawn(() => {
        const tile = document.querySelector<HTMLButtonElement>(`[data-home-tile='view:${app}']`);
        if (!tile) throw new Error(`No ${app} home tile`);
        tile.click();
      });
      await until(alpha, alpha.runtime, Shell, (s) => s.trail.at(-1) === app);
      expect(button("Back")).toBeUndefined();
      expect(button("Back to apps")).toBeUndefined();
      await hardware("back");
      await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
    }
  });

  it(`Off the launcher, Settings' first page keeps its Back (spec/app/shell/index.md, "On the launcher the first page of Settings and of Workflows draws no Back, and Android's Back still leaves it")`, async () => {
    const { alpha } = await settingsOpen({ ...scene(), phone: false });
    await vi.waitFor(() => expect(button("Back")).toBeDefined());
    await press("Back");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
  });

  it("Find a setting and come back (spec/app/settings/index.md, \"Story: Find a setting and come back\"; spec/app/account/billing.md, \"Story: Pay in the browser\")", async () => {
    const { alpha, machines, world } = await settingsOpen();
    // spec/app/settings/index.md, "The build says once whether it is a development build, and the phone whether Alpha runs on a phone and on an Alpha image"
    await until(alpha, alpha.runtime, Pages.Machine, (s) => s.told && s.phone && !s.image && s.development);
    // spec/app/settings/index.md, "A row opens only an admitted page that hangs from the page showing, at its top"
    await press("General");
    expect([await page(alpha), Boolean(button("Network")), Boolean(titled("Carrier & SIM setup")), Boolean(button("Phone"))]).toEqual(["General", true, true, false]);
    await tap("Display");
    // spec/app/settings/index.md, "Back shows the parent and forgets the page it closed": Back inside Settings closes the page, and on the first page leaves the app.
    await hardware("back");
    expect(await page(alpha)).toBe("General");
    await hardware("back");
    await hardware("back");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
    // spec/app/settings/index.md, "A notice or Ask Alpha may open a section directly, at its top, and Back from it goes to its parent"
    await drawn(() => alpha.runtime.runPromise(Pages.Machine.use((pages) => pages.send({ type: "openSection", page: "Display" }))));
    await press("Settings");
    await until(alpha, alpha.runtime, Pages.Machine, (s) => s.page === "Display");
    await hardware("back");
    expect(await page(alpha)).toBe("General");
    await hardware("back");
    // spec/app/settings/index.md, "Each page links to what another area owns there": the Account row and sheet read the signed-in account and Back returns to Settings.
    await untilProfile(alpha, { tag: "Read" });
    await vi.waitFor(() => expect(titled("Account")?.textContent).toContain(account.email));
    const settingsScreen = seeScreen(document);
    expect(settingsScreen?.controls.map(({ control }) => control.label)).toContain("Account");
    expect(settingsScreen?.text).not.toContain(account.email);
    await tap("Account");
    await until(alpha, alpha.runtime, Layers.Machine, (state) => Layers.listed(state, "account"));
    await untilProfile(alpha);
    const shownBalance = new Intl.NumberFormat(undefined, { style: "currency", currency: "USD" }).format(12.5);
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')?.textContent).toContain(account.email));
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Cloud plan"]')?.textContent).toContain(shownBalance));
    const accountScreen = seeScreen(document);
    const shared = JSON.stringify([accountScreen?.text, accountScreen?.controls.map(({ control }) => control)]);
    expect(shared).not.toContain(account.email);
    expect(shared).not.toContain(shownBalance);
    await drawn(() => document.querySelector<HTMLElement>('[role="dialog"] summary')?.click());
    const offerPrice = new Intl.NumberFormat(undefined, { style: "currency", currency: "USD" }).format(19.5);
    const roundUsd = new Intl.NumberFormat(undefined, { style: "currency", currency: "USD", maximumFractionDigits: 0 });
    await vi.waitFor(() => {
      const [plus, pro] = [...document.querySelectorAll('[aria-label="Plans"] li')].map((row) => row.textContent);
      expect(plus).toContain(offerPrice);
      expect(plus).toContain(roundUsd.format(16));
      expect(pro).toContain(roundUsd.format(49));
    });
    await backFromAccount(alpha);

    world.signedIn = false;
    await tap("Account");
    await until(alpha, alpha.runtime, Layers.Machine, (state) => Layers.listed(state, "account"));
    await untilProfile(alpha, { tag: "SignInRequired" });
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Sign-in required"));
    expect(document.querySelector('[role="dialog"]')?.textContent).not.toContain(account.email);
    expect(document.querySelector('[aria-label="Cloud plan"]')).toBeNull();
    // spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone": Close Account stays in the sheet header outside the scrollable body and respects dock-safe height.
    const accountDialog = document.querySelector('[role="dialog"]');
    const closeAccount = button("Close Account");
    expect(accountDialog?.className).not.toContain("max-h-dvh");
    expect(closeAccount?.closest(".overflow-y-auto")).toBeNull();
    expect(closeAccount?.parentElement?.querySelector("h2")?.textContent).toBe("Account");
    await press("Close Account");
    await until(alpha, alpha.runtime, Layers.Machine, (state) => !Layers.listed(state, "account"));
    await vi.waitFor(() => expect(titled("Account")?.textContent).toContain("Signed out"));
    world.signedIn = true;

    // spec/app/settings/index.md, "Each page links to what another area owns there"
    await press("About");
    await tap("Agent activity");
    expect([Boolean(button("New conversation")), Boolean(button("Load conversations"))]).toEqual([true, true]);
    await press("New conversation");
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Full");
    expect((await machines.runPromise(Facts.Machine.use((facts) => facts.get()))).read.read.status).toBe("Loaded");
    expect(world.settings.opened).toEqual([]);
  });

  async function listedAction(...more: Place[]) {
    const world = { ...scene(), phone: true, image: true };
    const review = textReview(world.notes.owner, "draft-for-maya", { type: "sms_compose", query: "Maya", body: "Meet at the front door" });
    world.telephony.textReview = review;
    const { alpha, machines } = await settingsOpen(world, ...more);
    await press("About");
    await tap("Agent activity");
    // spec/app/settings/activity.md, "The journal is read only while the agent is ready, one read at a time, with ten seconds to answer"
    await until(alpha, machines, Activity.Machine, (s) => s.journal.read.status === "Loaded" && s.rows.length === 1 && s.rows.every((row) => row.declinable));
    return { alpha, machines, review };
  }

  it("Answer for what the agent did on the phone (spec/app/settings/activity.md, \"Story: Answer for what the agent did on the phone\")", async () => {
    const { alpha, machines, review } = await listedAction();
    // spec/app/settings/activity.md, "A proposal can be declined, and an unsettled action marked as happened or not, while the agent is ready, from a journal read and not being read again"; spec/app/settings/activity.md, "The owner's word goes only for an action shown that takes it, once, and is followed by reading the journal again"
    const before = (await machines.runPromise(Activity.Machine.use((activity) => activity.get()))).journal.read.ticket;
    await press("Decline");
    await until(alpha, machines, Activity.Machine, (s) => s.journal.read.status === "Loaded" && s.journal.read.ticket > before && s.wordResult === "WordTaken" && !s.rows.some((row) => row.declinable));
    expect([review.rejections, review.decisions, review.proposal.state]).toEqual([["draft-for-maya"], [], "rejected"]);
    // spec/app/settings/activity.md, "Leaving the history forgets the proposals and retires a read"
    await hardware("back");
    await until(alpha, machines, Activity.Machine, (s) => s.rows.length === 0);
  });

  it('Requires a fresh decision if a proposal number is reused (spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone")', async () => {
    const { alpha, machines, review } = await listedAction();
    review.proposal.digest = "d".repeat(64);
    await press("Decline");
    await until(alpha, machines, Activity.Machine, (s) => s.journal.read.status === "Loaded" && s.wordResult === "WordUnconfirmed" && s.rows.some((row) => row.declinable));
    expect(review.rejections).toEqual([]);
    await press("Decline");
    await until(alpha, machines, Activity.Machine, (s) => s.wordResult === "WordTaken");
    expect(review.rejections).toEqual([review.proposal.id]);
  });

  it('Leaves other enrollments out of the journal and decisions (spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone")', async () => {
    const { alpha, machines, review } = await listedAction();
    review.proposal.payload.enrollmentId = "another-enrollment";
    await press("Decline");
    await until(alpha, machines, Activity.Machine, (s) => s.journal.read.status === "Loaded" && s.wordResult === "WordUnconfirmed" && s.rows.length === 0);
    expect(review.rejections).toEqual([]);
  });

  it('Retires the old journal when a replacement agent starts serving (spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone")', async () => {
    const { alpha, machines, review } = await listedAction();
    const pending = Promise.withResolvers<void>();
    const before = (await machines.runPromise(Activity.Machine.use((machine) => machine.get()))).journal.read.ticket;
    review.proposalsGate = pending.promise;
    try {
      await drawn(() => nativeRemotePlugin().restart());
      await drawn(() => vi.waitFor(async () => {
        const current = await machines.runPromise(Activity.Machine.use((machine) => machine.get()));
        expect(current.journal.read.ticket).toBeGreaterThan(before);
        expect(current).toMatchObject({ journal: { read: { status: "Loading" } }, rows: [] });
      }));
      expect(button("Decline")).toBeUndefined();
    } finally {
      review.proposalsGate = undefined;
      await drawn(() => pending.resolve());
    }
    await until(alpha, machines, Activity.Machine, (s) => s.journal.read.status === "Loaded" && s.rows.some((row) => row.declinable));
  });

  it('Refuses an ambiguous proposal number (spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone")', async () => {
    const { alpha, machines, review } = await listedAction();
    alsoPending(review, review.proposal.id, review.proposal.payload.operation);
    await press("Decline");
    await until(alpha, machines, Activity.Machine, (s) => s.journal.read.status === "Failed" && s.wordResult === "WordUnconfirmed");
    expect(review.rejections).toEqual([]);
    const retained = await machines.runPromise(Activity.Machine.use((machine) => machine.get()));
    expect(retained.rows).toHaveLength(1);
    expect(button("Decline")).toBeUndefined();
    const failed = retained.journal.read.ticket;
    await hardware("back");
    await until(alpha, machines, Activity.Machine, (s) => s.journal.read.status === "Idle" && s.journal.read.ticket === failed && s.rows.length === 0);
    review.others.length = 0;
    await tap("Agent activity");
    await until(alpha, machines, Activity.Machine, (s) => s.journal.read.status === "Loaded" && s.journal.read.ticket > failed && s.rows.some((row) => row.declinable));
  });

  it('Retires the journal while Ask Alpha covers Settings (spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone")', async () => {
    const { alpha, machines } = await listedAction("assistant");
    const activity = () => machines.runPromise(Activity.Machine.use((machine) => machine.get()));
    const before = (await activity()).journal.read.ticket;
    await vi.waitFor(() => expect(button("New conversation")?.disabled).toBe(false));
    await press("New conversation");
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Full");
    await drawn(() => vi.waitFor(async () => expect(await activity()).toMatchObject({ journal: { read: { status: "Idle", ticket: before } }, rows: [] })));
    await hardware("back");
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Sheet");
    await hardware("back");
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Bar");
    await drawn(() => vi.waitFor(async () => {
      const current = await activity();
      expect(current.journal.read.status).toBe("Loaded");
      expect(current.journal.read.ticket).toBeGreaterThan(before);
      expect(current.rows.some((row) => row.declinable)).toBe(true);
    }));
  });

  it('Retires a delayed decision on leaving the journal (spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone")', async () => {
    const { alpha, machines, review } = await listedAction();
    const pending = Promise.withResolvers<void>();
    const before = review.pendingReads;
    review.proposalsGate = pending.promise;
    try {
      await press("Decline");
      await vi.waitFor(() => expect(review.pendingReads).toBeGreaterThan(before));
      await hardware("back");
      await until(alpha, machines, Activity.Machine, (s) => s.journal.read.status === "Idle" && s.rows.length === 0);
      review.proposalsGate = undefined;
      await tap("Agent activity");
      await until(alpha, machines, Activity.Machine, (s) => s.journal.read.status === "Loaded" && s.rows.some((row) => row.declinable));
    } finally {
      review.proposalsGate = undefined;
      await drawn(() => pending.resolve());
    }
    await press("Decline");
    await until(alpha, machines, Activity.Machine, (s) => s.journal.read.status === "Loaded" && s.wordResult === "WordTaken");
    expect(review.rejections).toEqual([review.proposal.id]);
  });

  it("See what the phone says (spec/app/settings/facts.md, \"Story: See what the phone says\")", async () => {
    const initial = { ...scene(), phone: true };
    initial.maps.precision = "approximate";
    const permission = Promise.withResolvers<void>();
    onTestFinished(() => permission.resolve());
    initial.maps.permissionRead = () => permission.promise;
    const { alpha, machines, world } = await settingsOpen(initial);
    await until(alpha, machines, Facts.Machine, (s) => s.read.read.status === "Loaded");
    permission.resolve();
    const shown = await machines.runPromise(Facts.Machine.use((facts) => facts.get()));
    // spec/app/settings/facts.md, "Only the newest asking's answer is taken, and it replaces everything shown": what the phone did not report is unavailable, never guessed.
    expect([Facts.word(shown, "Wifi"), Facts.word(shown, "Bluetooth"), Facts.word(shown, "Versions"), Facts.word(shown, "AndroidVersion"), Facts.accessWord(shown, "LocationAccess"), Facts.accessWord(shown, "CameraAccess"), Facts.accessWord(shown, "MicrophoneAccess")])
      .toEqual(["Reported", "Unavailable", "Reported", "Reported", "Approximate", "AccessUnavailable", "Off"]);
    // spec/app/settings/facts.md, "A read not answered within ten seconds is abandoned, and every fact is then unavailable"
    let answer = () => {};
    world.settings.gate = new Promise<void>((done) => { answer = done; });
    await press("General");
    await press("Refresh");
    await until(alpha, machines, Facts.Machine, (s) => s.read.read.status === "Loading");
    await later(alpha, 10_000);
    await until(alpha, machines, Facts.Machine, (s) => s.read.read.status === "Failed" && s.reported.length === 0);
    answer();
    // spec/app/settings/facts.md, "Leaving Settings retires the read in flight and forgets what was shown, so the next opening waits for a fresh answer"
    const leaveSettings = async () => {
      await hardware("home");
      await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
      await until(alpha, machines, Facts.Machine, (s) => s.reported.length === 0 && s.read.read.status !== "Loading");
    };
    await leaveSettings();
    await press("Settings");
    await until(alpha, machines, Facts.Machine, (s) => s.read.read.status === "Loaded" && s.reported.length > 0);
    // spec/app/settings/facts.md, "Opening Settings and Refresh read the phone; Alpha coming back to the front reads it again if Settings is showing"
    world.settings.facts = { ...world.settings.facts, bluetoothEnabled: true };
    await seen(false);
    await seen(true);
    await until(alpha, machines, Facts.Machine, (s) => Facts.word(s, "Bluetooth") === "Reported");
    const report = Promise.withResolvers<void>();
    onTestFinished(() => report.resolve());
    world.settings.reportGate = report.promise;
    await seen(false);
    await seen(true);
    await until(alpha, machines, Facts.Machine, (s) => s.read.read.status === "Loading");
    await leaveSettings();
    report.resolve();
  });

  it.each([3, 2])("Review retained agent records before restarting (spec/app/account/records.md, \"Story: Restart after a failure that kept records\")", async (archived) => {
    const recovery = { retained: 3, archived, starts: 0, tokens: [] as string[] };
    const world = { ...scene(), phone: true };
    world.settings.recovery = recovery;
    await settingsOpen(world);
    await press("About");
    await tap("Agent activity");
    // spec/app/settings/activity.md, "Restart Alpha is offered only when the account area says the agent needs a restart, and Try again only when it needs another try"
    expect(button("Try again")).toBeUndefined();
    await press("Restart Alpha");
    await vi.waitFor(() => expect(document.querySelector('[role="alertdialog"]')?.textContent).toContain("3 records"));
    expect(recovery.tokens).toEqual([]);
    await press("Cancel");
    await vi.waitFor(() => expect(document.querySelector('[role="alertdialog"]')).toBeNull());
    expect(recovery.tokens).toEqual([]);

    await press("Restart Alpha");
    await vi.waitFor(() => expect(document.querySelector('[role="alertdialog"]')?.textContent).toContain("3 records"));
    world.signedIn = false;
    expect(button("Archive and restart")?.dataset.story)
      .toBe('spec/app/account/records.md, "Story: Restart after a failure that kept records"');
    await press("Archive and restart", "archive");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Alpha couldn’t confirm the recovery"));
    expect(recovery.tokens).toEqual([]);
    await press("Close review");
    world.signedIn = true;

    await press("Restart Alpha");
    await vi.waitFor(() => expect(document.querySelector('[role="alertdialog"]')?.textContent).toContain("3 records"));
    expect(button("Archive and restart")?.dataset.story)
      .toBe('spec/app/account/records.md, "Story: Restart after a failure that kept records"');
    await press("Archive and restart", "archive");
    await vi.waitFor(() => {
      expect(recovery.tokens).toEqual(["1.check"]);
      if (archived === recovery.retained) expect(recovery.starts).toBe(1);
      else expect(document.body.textContent).toContain("Restart your phone");
    });
    expect(recovery.starts).toBe(archived === recovery.retained ? 1 : 0);
  });

  it.each([
    { detent: "Sheet", panel: false },
    { detent: "Full", panel: false },
    { detent: "Full", panel: true },
  ] as const)('Manage plan lowers $detent over Settings, checks the visit and opens only the current plan (panel=$panel, spec/app/account/plan.md, "Story: Manage my plan when Cloud refuses for billing")', async ({ detent, panel }) => {
    const checkout: CheckoutScene = { starts: [], confirmations: [], opened: [], returned: null, paid: false };
    const { alpha } = await settingsOpen({ ...scene(), phone: true, checkout }, ...(panel ? ["settings/account"] as const : []));
    const runtime = accountRuntime(alpha);
    await until(alpha, runtime, Session.Machine, (s) => Session.currentSignIn(s) > 0);
    await until(alpha, runtime, Plan.Machine, (s) => s.standing === "Unfunded");
    const visit = () => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.get()));
    await drawn(() => alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "raise", detent }))));
    const { route } = await visit();
    expect(await act(() => alpha.runtime.runPromise(openPlanFromReply(route - 1)))).toBe(false);
    expect((await visit()).assistant).toBe(detent);
    expect(await act(() => alpha.runtime.runPromise(openPlanFromReply(route)))).toBe(true);
    expect((await visit()).assistant).toBe("Bar");
    await until(alpha, runtime, Plan.Machine, (s) => s.funding);
    if (panel) {
      await vi.waitFor(() => {
        const tab = document.querySelector('[role="tab"][data-tab="billing"][aria-selected="true"]');
        const billing = document.getElementById(tab?.getAttribute("aria-controls") ?? "");
        expect(billing?.hidden).toBe(false);
        expect(billing?.textContent).toContain("Plus - $19.50/month");
        expect(button("Subscribe")?.closest('[role="tabpanel"]')).toBe(billing);
      });
      expect(button("Continue to Stripe")).toBeUndefined();
    } else {
      await untilProfile(alpha);
      await vi.waitFor(() => expect(button("Review Plus subscription")).toBeTruthy());
      expect(document.querySelector<HTMLDetailsElement>('[role="dialog"] details')?.open).toBe(true);
    }
    expect(checkout.starts).toEqual([]);
    expect(checkout.opened).toEqual([]);
    await backFromAccount(alpha);
    await until(alpha, runtime, Plan.Machine, (s) => !s.funding);
    const shown = await visit();
    expect(await act(() => runtime.runPromise(showSection("billing", { route: shown.route, signIn: -1 })))).toBe(false);
    expect(document.querySelector('[role="dialog"]')).toBeNull();
  });

  it('Reviews the price and confirms only the exact Stripe checkout (spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/billing.md, "Story: Keep billing to its sign-in")', async () => {
    const checkout: CheckoutScene = { starts: [], confirmations: [], opened: [], returned: null, paid: false };
    const world = { ...scene(), phone: true, checkout };
    const { alpha } = await settingsOpen(world);
    const reviewPlus = async () => {
      await untilProfile(alpha);
      await vi.waitFor(() => expect(document.querySelector('[aria-label="Cloud plan"]')?.textContent).toContain("No plan"));
      await drawn(() => document.querySelector<HTMLElement>('[role="dialog"] summary')?.click());
      await vi.waitFor(() => expect(button("Review Plus subscription")).toBeTruthy());
      await press("Review Plus subscription");
    };
    await tap("Account");
    await reviewPlus();
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Review subscription"]')?.textContent).toContain("$19.50"));
    expect(checkout.starts).toEqual([]);
    await press("Not now");
    expect(checkout.opened).toEqual([]);
    await press("Review Plus subscription");
    world.voice.credentialId = "cred-new";
    await press("Continue to Stripe");
    await vi.waitFor(() => expect(button("Review Plus subscription")).toBeTruthy());
    expect(checkout.starts).toEqual([]);
    // spec/app/account/session.md, "The store's answer is the account signed in: the same native credential keeps its sign-in number, any other takes a new one, and a store that cannot be read leaves no sign-in in use until it is read again"; spec/app/account/billing.md, "A new sign-in, or signing out, ends the visit and the checkout waiting, and leaves nothing under way or to tell"; spec/app/account/access.md, "A new sign-in, or signing out, shows all switches off until they are read again for it"; spec/app/account/billing.md, "The plans and their prices are read from Cloud, and only the newest reading is taken": back in Alpha, the new credential is a new sign-in told to every account machine, and Plans, retired on leaving, are read again for it before the next checkout opens
    const asked = (await accountRuntime(alpha).runPromise(Access.Machine.use((access) => access.get()))).read.ticket;
    await seen(false);
    await seen(true);
    await until(alpha, accountRuntime(alpha), Session.Machine, (state) => state.authority.includes("cred-new"));
    await until(alpha, accountRuntime(alpha), Access.Machine, (state) => state.read.ticket > asked);
    await reviewPlus();
    await press("Continue to Stripe");
    await vi.waitFor(() => expect(checkout.opened).toEqual([checkoutUrl]));
    expect(checkout.starts).toHaveLength(1);
    const key: unknown = expect.any(String);
    expect(checkout.starts[0]).toMatchObject({ planKey: "plus_monthly", presentation: "mobile", key });
    await seen(false);
    checkout.returned = "cs_test_other";
    await seen(true);
    await vi.waitFor(() => expect(checkout.returned).toBeNull());
    expect(checkout.confirmations).toEqual([]);
    checkout.paid = true;
    checkout.returned = checkoutSession;
    await drawn(() => window.dispatchEvent(new Event("alpha-billing-return")));
    await untilProfile(alpha, { plan: { tag: "PlanRead", name: "Plus" } });
    await vi.waitFor(() => expect(checkout.confirmations).toEqual([checkoutSession]));
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Cloud plan"]')?.textContent).toContain("Plus"));
    checkout.returned = checkoutSession;
    await drawn(() => window.dispatchEvent(new Event("alpha-billing-return")));
    expect(checkout.confirmations).toEqual([checkoutSession]);
  });

  it('clears both code drafts and the revealed referral on refresh and cached reopen (spec/app/account/codes.md, "Story: Share or apply a referral")', async () => {
    const referral = { code: "81D4E6A20F", total_referrals: 0, is_active: true };
    const world: Scene = { ...scene(), phone: true, redemption: { calls: [], referral } };
    const { alpha } = await settingsOpen(world);
    const shelf = await alpha.runtime.runPromise(profileShelf);
    const freshPlan = async (after: number) => {
      await drawn(() => new Promise<void>((resolve) => {
        const check = () => {
          const page = shelf.snapshot();
          if (page.tag !== "Read" || page.plan?.tag !== "PlanRead" || page.codeVisit === undefined || page.codeVisit <= after) return;
          unsubscribe();
          resolve();
        };
        const unsubscribe = shelf.subscribe(check);
        check();
      }));
      const page = shelf.snapshot();
      if (page.tag !== "Read" || page.plan?.tag !== "PlanRead" || page.codeVisit === undefined) throw new Error("Plan owner changed");
      expect(page.codeVisit).toBeGreaterThan(after);
      return page.codeVisit;
    };
    await tap("Account");
    const opened = await freshPlan(0);
    const form = (name: string) => {
      const field = document.querySelector<HTMLInputElement>('input[name="' + name + '"]');
      if (!field) throw new Error("Missing code input");
      return field;
    };
    const reveal = async () => {
      const input = await vi.waitFor(() => form("referral"));
      await drawn(() => input.closest("details")?.querySelector("summary")?.click());
      expect(button("Show my referral code")?.dataset.story).toBe('spec/app/account/codes.md, "Story: Share or apply a referral"');
      await press("Show my referral code", "readReferral");
      await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')?.textContent).toContain(referral.code));
    };
    await reveal();
    const old = form("referral");
    expect(button("Apply referral")?.dataset.story).toBe('spec/app/account/codes.md, "Story: Share or apply a referral"');
    await press("Apply referral", "applyReferral");
    expect(old.validity.valueMissing).toBe(true);
    expect(document.querySelector('[role="dialog"]')?.textContent).toContain(referral.code);
    old.value = "FRIEND-2026";
    form("subscriptionCode").value = "ABCD-2345-EFGH-6789";
    await drawn(() => shelf.refresh());
    await vi.waitFor(() => expect(old.isConnected).toBe(false));
    const refreshed = await freshPlan(opened);
    expect(form("referral").value).toBe("");
    expect(form("subscriptionCode").value).toBe("");
    expect(document.body.textContent).not.toContain(referral.code);
    await reveal();
    await backFromAccount(alpha);
    const check = Promise.withResolvers<void>();
    const reads = world.accountReads;
    world.accountAnswer = check.promise;
    try {
      await tap("Account");
      await vi.waitFor(() => expect(world.accountReads).toBeGreaterThan(reads));
      expect(document.querySelector('input[name="referral"]')).toBeNull();
      expect(document.body.textContent).not.toContain(referral.code);
    } finally {
      delete world.accountAnswer;
      await drawn(() => check.resolve());
    }
    await freshPlan(refreshed);
    expect(form("referral").value).toBe("");
    expect(document.body.textContent).not.toContain(referral.code);
  });

  it('Redeems the owner’s code once and refreshes the plan (spec/app/account/codes.md, "Story: Redeem a code")', async () => {
    const redemption: RedemptionScene = { calls: [] };
    const { alpha } = await settingsOpen({ ...scene(), phone: true, redemption });
    await tap("Account");
    await untilProfile(alpha);
    const control = await vi.waitFor(() => {
      const form = [...document.querySelectorAll("summary")].find((row) => row.textContent === "Redeem code");
      if (!form) throw new Error("No redemption control");
      return form;
    });
    await drawn(() => control.click());
    await fill("Redemption code", "ABCD-2345-EFGH-6789");
    expect(button("Redeem")?.dataset.story).toBe('spec/app/account/codes.md, "Story: Redeem a code"');
    await press("Redeem", "redeem");
    await untilProfile(alpha, { plan: { tag: "PlanRead", name: "Plus" } });
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Code redeemed"));
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Cloud plan"]')?.textContent).toContain("Plus"));
    const key: unknown = expect.any(String);
    expect(redemption.calls).toEqual([{ code: "ABCD2345EFGH6789", key }]);
  });

  it('only opens Manage billing with the current subscription and verified owner (spec/app/account/billing.md, "Only the signed-in owner can open the billing portal for an eligible account")', async () => {
    const checkout: CheckoutScene = { starts: [], confirmations: [], opened: [], returned: null, paid: true };
    const world = { ...scene(), phone: true, checkout };
    world.voice.startupSignIn = {
      reauthenticate: (options) => {
        if (!("email" in options) || options.email !== account.email) return Promise.reject(new Error("Wrong owner"));
        return Promise.resolve({ request: 1, attempt: 1, verdict: "code-on-its-way", expiresAt: world.now + 60_000, resendAt: world.now + 10_000 });
      },
      verify: ({ code, attempt }) => confirmBillingAccount(world, code === "123456" && attempt === 1),
    };
    const alpha = await openAccountPlans(world);
    await vi.waitFor(() => expect(button("Manage billing")).toBeDefined());
    await press("Manage billing");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Could not open billing."));
    expect(world.checkout.opened).toEqual([]);
    await vi.waitFor(() => expect(button("Email me a code")?.closest("details")?.open).toBe(true));
    await press("Email me a code");
    await vi.waitFor(() => expect(button("Verify code")).toBeDefined());
    await fill("Confirmation code", "123456");
    await press("Verify code");
    await vi.waitFor(() => expect(button("Manage billing")).toBeDefined());
    expect(world.checkout.opened).toEqual([]);
    await press("Manage billing");
    await vi.waitFor(() => expect(world.checkout.opened).toEqual(["https://billing.stripe.com/portal"]));
    expect(button("Cancel plan")).toBeUndefined();
    expect(world.checkout.starts).toEqual([]);
    await press("Stop waiting");
    await vi.waitFor(() => expect(button("Cancel plan")).toBeDefined());

    // spec/app/account/billing.md, "Coming back to Alpha with a visit open confirms and checks once for that visit"
    await press("Manage billing");
    await vi.waitFor(() => expect(checkout.opened).toHaveLength(2));
    await seen(false);
    checkout.returned = "cs_test_other";
    checkout.change = { revision: 3, ending: true, commands: [] };
    await seen(true);
    await untilProfile(alpha, { plan: { subscription: { revision: 3 } } });
    await vi.waitFor(() => expect(checkout.returned).toBeNull());
    await viewPlans();
    await vi.waitFor(() => expect(button("Keep plan")).toBeDefined());
    expect(button("Stop waiting")).toBeUndefined();
    expect(checkout).toMatchObject({ returned: null, starts: [], confirmations: [] });
  });

  it('Checks the same cancellation after a lost reply and keeps the plan only once (spec/app/account/change.md, "Story: Change or cancel my plan"; "Story: Keep plan changes to their sign-in")', async () => {
    const change = { revision: 2, ending: false, loseReply: true, commands: [] };
    const world = { ...scene(), phone: true, checkout: { starts: [], confirmations: [], opened: [], returned: null, paid: true, change } };
    const emailed: string[] = [];
    world.voice.startupSignIn = {
      reauthenticate: (options) => {
        emailed.push("email" in options ? options.email : "");
        return Promise.resolve({ request: 1, attempt: 1, verdict: "code-on-its-way", expiresAt: world.now + 60_000, resendAt: world.now + 10_000 });
      },
      sendFactorCode: ({ attempt }) => Promise.resolve({ attempt }),
      verify: ({ code, method }) => {
        if (code === "123456" && method === undefined) {
          return Promise.resolve({ request: 1, attempt: 1, verdict: "factor-asked", factors: ["totp", "sms"], expiresAt: world.now + 60_000 });
        }
        return confirmBillingAccount(world, code === "654321" && method === "sms");
      },
    };
    const alpha = await openAccountPlans(world);
    const available = (name: string) => vi.waitFor(() => expect(button(name)).toBeDefined(), { timeout: 10_000 });
    await available("Cancel plan");
    await press("Cancel plan");
    await press("Cancel plan");
    await available("Email me a code");
    expect(change.commands).toEqual([]);
    await press("Email me a code");
    await available("Verify code");
    await fill("Confirmation code", "123456");
    await press("Verify code");
    await available("Text me a code");
    await press("Text me a code");
    await available("Verify text message code");
    await fill("Confirmation code", "654321");
    await drawn(() => document.querySelector<HTMLInputElement>('[aria-label="Confirmation code"]')?.form?.requestSubmit());
    await available("Cancel plan");
    expect(emailed).toEqual([account.email]);
    expect(change.commands).toEqual([]);
    await press("Cancel plan");
    await untilProfile(alpha, { plan: { subscription: { revision: 3 } } }, 10_000);
    await available("Keep plan");
    expect(change.commands).toMatchObject([{ kind: "cancel", status: "succeeded", expectedRevision: 2, resultRevision: 3 }]);
    await press("Keep plan");
    await untilProfile(alpha, { plan: { subscription: { revision: 4 } } }, 10_000);
    await available("Cancel plan");
    expect(change.commands).toMatchObject([
      { kind: "cancel", status: "succeeded", expectedRevision: 2, resultRevision: 3 },
      { kind: "undo", status: "succeeded", expectedRevision: 3, resultRevision: 4 },
    ]);
  });

  it("Make Alpha the Home app (spec/app/settings/facts.md, \"Story: Make Alpha the Home app\")", async () => {
    const { alpha, machines } = await settingsOpen();
    await press("General");
    await until(alpha, machines, Facts.Machine, (s) => s.read.read.status === "Loaded" && s.home === "AnotherApp");
    // spec/app/settings/facts.md, "When Android's dialog closes, the phone is read again if Settings is showing, and the role shown is what that read reports"
    await tap("Set as Home");
    await until(alpha, machines, Facts.Machine, (s) => s.home === "Alpha" && s.read.read.status === "Loaded");
    expect(Boolean(titled("Set as Home"))).toBe(false);
  });

  describe.each([["a browser", false], ["a phone", true]])("in %s", (_where, phone) => {
    it("Change what only Android can change (spec/app/settings/android.md, \"Story: Change what only Android can change\"; spec/app/assistant/context.md, \"Story: Let my agent see the screen in front and work its controls\")", async () => {
      const { alpha, machines, world } = await settingsOpen({ ...scene(), phone }, "assistant");
      await until(alpha, machines, Facts.Machine, (state) => state.read.read.status === "Loaded");
      expect(Boolean(button("Refresh"))).toBe(phone);
      await press("General");
      expect(Boolean(button("Refresh"))).toBe(phone);
      // spec/app/settings/android.md, "Each Android page is offered on the Settings page it belongs to": only on a phone does General offer Wi-Fi.
      if (!phone) return void expect(titled("Wi-Fi")).toBeUndefined();
      // spec/app/settings/android.md, "Android says whether it opened that page, a nearby one, or none"
      await pressInGeneral(alpha, "Wi-Fi");
      await until(alpha, machines, Android.Machine, (s) => s.start.read.status !== "Loading");
      const exactly = await machines.runPromise(Android.Machine.use((android) => android.get()));
      expect(exactly.told).toBe("Silent");
      await pressInGeneral(alpha, "Bluetooth");
      await until(alpha, machines, Android.Machine, (s) => s.target === "BluetoothDevices" && s.start.read.status === "Loaded");
      await pressInGeneral(alpha, "Mobile data");
      await until(alpha, machines, Android.Machine, (s) => s.told === "SaidNearby");
      // spec/app/settings/android.md, "Alpha's alert, permission and photo pages open for Alpha itself, never for another app, and a channel's page names its channel"
      await tap("Notifications");
      await tap("Notifications");
      await until(alpha, machines, Android.Machine, (s) => s.target === "AlphaAlerts" && s.start.read.status === "Loaded");
      await tap("Reminders");
      await until(alpha, machines, Android.Machine, (s) => s.target === "AlertChannel" && s.start.read.status === "Loaded");
      expect(world.settings.opened).toEqual(["wifi", "bluetooth", "mobile", "notifications", "channel opaque-reminders"]);
    });
  });

  async function reviewOtherApps() {
    const { alpha, world } = await settingsOpen();
    await press("General");
    await tap("Notifications");
    await until(alpha, collection.runtime(alpha), Collection, (s) => s.panel.phase === "PolicyReady");
    await vi.waitFor(() => expect(titled("Other apps")).toBeDefined());
    await tap("Other apps");
    return world;
  }

  it('Put a sheet away with a finger (spec/app/shell/gestures.md, "Story: Put a sheet away with a finger")', async () => {
    const world = await reviewOtherApps();
    const panel = await vi.waitFor(() => {
      const sheet = document.querySelector<HTMLElement>('[role="alertdialog"]');
      if (!sheet?.textContent?.includes("Read notifications from other apps?")) throw new Error("missing review sheet");
      return sheet;
    });
    expect(panel.dataset.story).toBe('spec/app/shell/gestures.md, "Story: Put a sheet away with a finger"');
    expect(panel.dataset.quint).toBe("sheetRelease");
    const confirm = button("Turn on");
    if (!confirm) throw new Error("missing confirmation");
    Object.defineProperties(panel, {
      offsetWidth: { value: 390 },
      offsetHeight: { value: 240 },
      getBoundingClientRect: { value: () => new DOMRect(0, 200, 195, 120) },
    });
    const contact = (target: Element, type: string, x: number, y: number) => drawn(() => {
      const touch = new Touch({ target, identifier: 3, clientX: x / 2, clientY: 200 + y / 2 });
      const touches = type === "touchend" || type === "touchcancel" ? [] : [touch];
      target.dispatchEvent(new TouchEvent(type, { bubbles: true, cancelable: true, touches, changedTouches: [touch] }));
    });
    const pull = async (distance: number, from = 12, target: Element = panel) => {
      await contact(target, "touchstart", 190, from);
      await contact(target, "touchmove", 190, from + distance);
    };
    const stays = () => {
      expect(panel.isConnected).toBe(true);
      expect(panel.style.getPropertyValue("translate")).toBe("");
      expect(world.settings.mirror.enabled).toBe(false);
    };
    await pull(100, 80);
    await contact(panel, "touchend", 190, 180);
    stays();
    await pull(100, 12, confirm);
    await contact(confirm, "touchend", 190, 112);
    stays();
    await contact(panel, "touchstart", 190, 12);
    await contact(panel, "touchmove", 280, 25);
    await contact(panel, "touchend", 190, 112);
    stays();
    await pull(100);
    await contact(panel, "touchcancel", 190, 112);
    stays();
    await pull(71);
    expect(panel.style.getPropertyValue("translate")).toContain("71px");
    await contact(panel, "touchend", 190, 83);
    stays();
    await pull(72);
    expect(panel.style.getPropertyValue("translate")).toContain("72px");
    await contact(panel, "touchend", 190, 84);
    await vi.waitFor(() => expect(panel.isConnected).toBe(false));
    expect(world.settings.mirror.enabled).toBe(false);
    await vi.waitFor(() => expect(titled("Other apps")?.hasAttribute("disabled")).toBe(false));
  });

  // spec/kit/review.md, "Story: Confirm what was shown"
  it('Review notification collection and choose apps (spec/app/notices/collection.md, "Story: Manage collection in Settings")', async () => {
    const world = await reviewOtherApps();
    expect(world.settings.mirror.enabled).toBe(false);
    world.settings.mirror = { ...world.settings.mirror, revision: "changed-while-reviewing" };
    await press("Turn on");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Couldn’t update notification collection"));
    expect(world.settings.mirror).toMatchObject({ enabled: false, revision: "changed-while-reviewing" });
    await tap("Other apps");
    await press("Turn on");
    await vi.waitFor(() => expect(world.settings.mirror.enabled).toBe(true));
    await vi.waitFor(() => expect(titled("Choose apps")?.hasAttribute("disabled")).toBe(false));
    await tap("Choose apps");
    await press("Add News reader");
    await vi.waitFor(() => expect(world.settings.mirror.apps).toEqual([{
      packageName: "example.reader", label: "News reader", preview: false, available: true,
    }]));
    await vi.waitFor(() => expect(titled("History")).toBeDefined());
    await tap("History");
    await press("Turn on");
    await vi.waitFor(() => expect(world.settings.mirror.history).toBe(true));
    world.settings.mirrorHistory.push({ id: "old", appLabel: "Reading archive", at: 1000, state: "Posted" });
    await vi.waitFor(() => expect(titled("View")?.hasAttribute("disabled")).toBe(false));
    await tap("View");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Reading archive"));
    await tap("Clear");
    await press("Clear");
    await vi.waitFor(() => expect(document.body.textContent).not.toContain("Reading archive"));
    expect(world.settings.mirrorHistory).toEqual([]);
  });

  it('Manage saved passwords and choose Android autofill (spec/app/settings/facts.md, "Story: Manage my saved passwords"; spec/app/settings/android.md, "Story: Change what only Android can change")', async () => {
    const { alpha, machines, world } = await settingsOpen();
    await press("Privacy");
    await press("Password manager");
    await until(alpha, machines, Facts.Machine, (s) => s.reported.some(({ fact, value }) => fact === "AutofillService" && value === "None"));
    world.settings.autofillDestination = "system-settings";
    await tap("Use for autofill");
    await until(alpha, machines, Android.Machine, (s) => s.target === "PasswordAutofill" && s.told === "SaidNearby");
    world.settings.autofillDestination = "autofill-picker";
    await tap("Use for autofill");
    await until(alpha, machines, Android.Machine, (s) => s.start.read.status === "Loaded" && s.told === "Silent");
    expect(world.settings.opened).toEqual(["system-settings", "autofill-picker"]);

    world.settings.autofill = { supported: true, selected: "this-app" };
    await seen(false);
    await seen(true);
    await until(alpha, machines, Facts.Machine, (s) => s.reported.some(({ fact, value }) => fact === "AutofillService" && value === "Alpha"));
    expect(titled("Use for autofill")).toBeUndefined();

    world.settings.passwords.push({
      id: "entry-47", revision: 4, label: "Example account", username: "owner",
      bindings: [{ kind: "web", facet: "https://example.test", display: "example.test" }], updatedAt: 1000,
    });
    await vi.waitFor(() => expect(titled("Unlock")).toBeDefined());
    await tap("Unlock");
    await vi.waitFor(() => expect(titled("Example account")).toBeDefined());
    await fill("Search passwords", "another site");
    expect(titled("Example account")).toBeUndefined();
    await fill("Search passwords", "example.test");
    await tap("Example account");
    await vi.waitFor(() => expect(titled("Updated account")).toBeDefined());
    await fill("Search passwords", "");
    await press("Add password");
    await vi.waitFor(() => expect(titled("New account")).toBeDefined());
    expect(world.settings.passwordEdits).toEqual([{ entryId: "entry-47", expectedRevision: 4 }, undefined]);

    const choosePasswordAction = async (label: string, choice: string) => {
      await drawn(() => button(`Options for ${label}`)?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })));
      const item = () => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((row) => row.textContent === choice);
      await vi.waitFor(() => expect(item()).toBeDefined());
      await drawn(() => item()?.click());
    };
    await choosePasswordAction("Updated account", "Reveal password");
    await vi.waitFor(() => expect(world.settings.passwordRowActions[0]).toEqual({ choice: "reveal", id: "entry-47", revision: 5 }));
    await vi.waitFor(() => expect(titled("Updated account")).toBeDefined());
    await choosePasswordAction("Updated account", "Copy password");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Password copied"));
    await choosePasswordAction("New account", "Delete password");
    await press("Cancel");
    expect(world.settings.passwords.some(({ id }) => id === "entry-new")).toBe(true);
    await choosePasswordAction("New account", "Delete password");
    await press("Delete");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Password deleted"));
    expect(world.settings.passwordRowActions).toEqual([
      { choice: "reveal", id: "entry-47", revision: 5 },
      { choice: "copy", id: "entry-47", revision: 5 },
      { choice: "remove", id: "entry-new", revision: 1 },
    ]);

    await seen(false);
    await vi.waitFor(() => expect(world.settings.passwordsUnlocked).toBe(false));
    await seen(true);
    await vi.waitFor(() => expect(titled("Unlock")).toBeDefined());
    expect(titled("Updated account")).toBeUndefined();
    // spec/app/settings/facts.md, "Leaving the page or hiding Alpha forgets the list and retires the visit": Android's own screen lock hides Alpha while it asks.
    const prompt = Promise.withResolvers<void>();
    world.settings.unlockPrompt = prompt.promise;
    await tap("Unlock");
    await seen(false);
    await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    await drawn(() => prompt.resolve());
    await seen(true);
    await vi.waitFor(() => expect(titled("Updated account")).toBeDefined());
    await tap("Lock");
    await vi.waitFor(() => expect(titled("Unlock")).toBeDefined());
    expect(titled("Updated account")).toBeUndefined();
    await hardware("back");
    expect(await page(alpha)).toBe("Privacy");
  });

  it(`Shows and opens Proton Pass only from the owner's native Password manager (spec/app/settings/facts.md, "Story: Manage my saved passwords")`, async () => {
    const sceneWithProton = { ...scene(), phone: true };
    sceneWithProton.settings.passwordProvider = { installation: "absent", selection: "none", support: "available" };
    const { alpha, machines, world } = await settingsOpen(sceneWithProton);
    await press("Privacy");
    await press("Password manager");
    await until(alpha, machines, Facts.Machine, (s) => s.vault.front && s.read.read.status === "Loaded");
    const provider = machines.runSync(passwordProviderShelf);
    await drawn(() => vi.waitFor(() => expect(provider.snapshot()?.installation).toBe("absent")));
    await vi.waitFor(() => expect(button(/^Proton Pass/)?.textContent).toContain("Not installed"));
    expect(world.settings.opened).toEqual([]);
    expect(button("Get Proton Pass")).toBeUndefined();
    await press(/^Proton Pass/);
    expect(button(/^Proton Pass/)?.getAttribute("aria-expanded")).toBe("true");
    expect(button("Open Proton Pass")).toBeUndefined();
    await press("Get Proton Pass");
    await vi.waitFor(() => expect(world.settings.opened).toEqual(["password-provider install"]));

    world.settings.passwordProvider = { installation: "installed", selection: "proton", support: "available" };
    await vi.waitFor(() => expect(button("Refresh password provider status")?.disabled).toBe(false));
    await press("Refresh password provider status");
    await until(alpha, machines, Facts.Machine, (s) => s.vault.front && s.read.read.status === "Loaded");
    await drawn(() => vi.waitFor(() => expect(provider.snapshot()?.installation).toBe("installed")));
    await vi.waitFor(() => expect(button(/^Proton Pass/)?.textContent).toContain("Verified"));
    expect(button("Get Proton Pass")).toBeUndefined();
    expect(document.body.textContent).toContain("Selected");
    await press("Open Proton Pass");
    await vi.waitFor(() => expect(world.settings.opened).toEqual(["password-provider install", "password-provider open"]));
    await vi.waitFor(() => expect(button("Choose provider")?.disabled).toBe(false));
    await press("Choose provider");
    await vi.waitFor(() => expect(world.settings.opened).toEqual(["password-provider install", "password-provider open", "password-provider settings"]));
    await hardware("back");
    await vi.waitFor(() => expect(button(/^Proton Pass/)).toBeUndefined());
  });

  it('See and control the listener (spec/app/voice/listener.md, "Story: See and control the listener")', async () => {
    const pause = Promise.withResolvers<unknown>();
    const listener: ListenerScene = {
      status: { available: true, state: "LISTENING", label: "Listening", consented: true, listening: true, microphoneOpen: true },
      pauseReply: pause.promise,
      openSettings: false,
    };
    await settingsOpen({ ...scene(), phone: true });
    await press("Privacy");
    await vi.waitFor(() => expect(button("Permissions")).toBeDefined());
    expect(button("Listening settings")).toBeUndefined();
    await closeAll();

    const world = { ...scene(), phone: true, image: true };
    world.settings.listener = listener;
    const { alpha, machines } = await settingsOpen(world);
    await press("Privacy");
    await until(alpha, machines, Listener, (s) => s.known && s.report.on);
    const listening = () => {
      const row = titled("Listening");
      return row instanceof HTMLLabelElement ? document.getElementById(row.htmlFor) : undefined;
    };
    await vi.waitFor(() => expect(listening()?.getAttribute("aria-checked")).toBe("true"));
    await press("Pause listening");
    await hardware("back");
    expect(await page(alpha)).toBe("Top");
    expect(button(/^Microphone may be on/)).toBeUndefined();
    await drawn(() => pause.resolve({ ...listener.status, state: "PAUSED_USER", listening: false, microphoneOpen: false, saved: false }));
    await vi.waitFor(() => expect(button(/^Microphone may be on/)).toBeDefined());
    expect(button(/^Microphone may be on/)?.hasAttribute("place")).toBe(false);
    await press(/^Microphone may be on/);
    await vi.waitFor(() => expect(world.settings.opened).toEqual(["home"]));
    await press("Privacy");
    await press("Turn off listening");
    await vi.waitFor(() => expect(listening()?.getAttribute("aria-checked")).toBe("false"));
    expect(button(/^Microphone may be on/)).toBeUndefined();
    await press("Listening settings");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Listening settings unavailable"));
    listener.openSettings = true;
    await tap("Listening");
    await vi.waitFor(() => expect(world.settings.opened).toEqual(["home", "sense-settings"]));
    expect(listening()?.getAttribute("aria-checked")).toBe("false");

    listener.status = { available: true, state: "PAUSED_CALL", label: "Paused", consented: true, listening: false, microphoneOpen: false };
    await seen(false);
    await seen(true);
    await until(alpha, machines, Listener, (s) => s.known && s.report.paused);
    await vi.waitFor(() => expect(titled("Listening")?.textContent).toContain("Paused during a call"));
  });

  it('Opens the native destination for each App permissions row (spec/app/settings/android.md, "Each Android page is offered on the Settings page it belongs to")', async () => {
    const { alpha, world, machines } = await settingsOpen();
    await press("Privacy");
    await press("Permissions");
    await until(alpha, machines, Facts.Machine, (s) => Facts.accessWord(s, "MicrophoneAccess") === "Off");
    const android = ["Camera", "Microphone", "Location", "Calendar"];
    for (const [index, title] of android.entries()) {
      await vi.waitFor(() => expect(titled(title)?.hasAttribute("disabled")).toBe(false));
      await tap(title);
      await vi.waitFor(() => expect(world.settings.opened).toEqual(android.slice(0, index + 1).map(() => "privacy")));
      expect(document.querySelector('[role="dialog"]')).toBeNull();
    }
    await vi.waitFor(() => expect(titled("Photos")?.hasAttribute("disabled")).toBe(false));
    await tap("Photos");
    await vi.waitFor(() => expect(world.photos.settingsOpens).toBe(1));
    expect(world.photos.promptCount).toBe(0);
    await vi.waitFor(() => expect(titled("Files")?.hasAttribute("disabled")).toBe(false));
    await tap("Files");
    await vi.waitFor(() => expect(world.settings.opened.at(-1)).toBe("all-files"));
    await vi.waitFor(() => expect(titled("Notifications")?.hasAttribute("disabled")).toBe(false));
    await tap("Notifications");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "PrivacyNotifications");
    await until(alpha, collection.runtime(alpha), Collection, (s) => s.panel.phase === "PolicyReady");
    await vi.waitFor(() => expect(titled("Other apps")?.hasAttribute("disabled")).toBe(false));
    await tap("Notifications");
    await vi.waitFor(() => expect(world.settings.opened.at(-1)).toBe("notifications"));
    await press("Back to Privacy");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "Privacy");
  });

  it("Look at access again, also asked from under Ask Alpha's sheet (spec/app/startup/access.md, \"Story: Look at access again\")", async () => {
    const { alpha, world, machines } = await signedInSettingsOpen();
    await press("Privacy");
    await until(alpha, machines, Facts.Machine, (s) => Facts.accessWord(s, "MicrophoneAccess") === "Off");
    await drawn(() => alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "raise", detent: "Sheet" }))));
    await press("Review access setup");
    expect(document.querySelector('[role="dialog"]')).toBeNull();
    await hardware("back");
    await until(alpha, alpha.runtime, Shell, (where) => where.assistant === "Bar");
    const microphone = () => [...document.querySelectorAll('[role="dialog"] li')]
      .find((row) => row.textContent?.includes("Microphone"))?.querySelector("button");
    await vi.waitFor(() => expect(microphone()).toBeTruthy());
    await drawn(() => microphone()?.click());
    // spec/app/startup/access.md, "Settings opens one access of this walkthrough from its list, and the agent may ask to show one"
    await vi.waitFor(() => {
      const review = document.querySelector('[role="dialog"]');
      const current = review?.querySelector('[aria-current="step"]');
      expect([review?.querySelectorAll("li").length, current?.textContent?.includes("Microphone"), [...(review?.querySelectorAll("li button") ?? [])].map((action) => action.closest("li") === current)])
        .toEqual([7, true, [true]]);
    });
    await press("Settings");
    await vi.waitFor(() => expect(world.settings.opened).toEqual(["privacy"]));
    world.settings.hostFacts.permissions.Microphone = true;
    await seen(false);
    await seen(true);
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"] [aria-current="step"]')?.textContent).toContain("Only while using"));
    await press("Done");
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')).toBeNull());
    expect(await page(alpha)).toBe("Privacy");
  });

  it("Choose how Alpha looks, at my size, and keep it (spec/app/settings/preferences.md, \"Story: Choose how Alpha looks\"; spec/app/settings/preferences.md, \"Story: Make the text larger or smaller\"; spec/app/settings/preferences.md, \"Story: Keep my preferences through a restart\")", async () => {
    // spec/app/settings/preferences.md, "Alpha starts with the appearance and legible text it kept, or Light and ordinary text when nothing readable was kept, and the phone's look; it reads the text size and the device preferences again, and drops what was in flight"
    localStorage.setItem("alpha.appearance.v1", "dark");
    const world = { ...scene(), phone: true };
    const first = await open(world);
    await until(first.alpha, first.alpha.runtime, Prefs.Machine, (s) => s.kept === "Dark" && s.size === 100);
    expect(document.documentElement.classList.contains("dark")).toBe(true);
    await press("Settings");
    await press("General");
    await tap("Display");
    // spec/app/settings/preferences.md, "A choice shows at once and is kept on the phone, one at a time, with ten seconds to be kept"
    await press("Light");
    await until(first.alpha, first.alpha.runtime, Prefs.Machine, (s) => s.kept === "Light" && s.keeping.read.status === "Loaded");
    // spec/app/settings/preferences.md, "Legible text is turned on or off by the owner and kept with the appearance, the same way"
    const offered = seeScreen(document)?.controls.map(({ control }) => control.label);
    expect(offered).toEqual(expect.arrayContaining(["Light", "150 percent"]));
    expect(offered).not.toContain("Legible text");
    await tap("Legible text");
    await until(first.alpha, first.alpha.runtime, Prefs.Machine, (s) => s.keptLegible);
    // spec/app/settings/preferences.md, "The size shown is the one the phone says it applied; when it cannot say, Alpha says so and reads the size again"
    await press("150 percent");
    await until(first.alpha, first.alpha.runtime, Prefs.Machine, (s) => s.size === 150 && !s.changing);
    expect([document.documentElement.classList.contains("dark"), document.documentElement.hasAttribute("data-alpha-legible"), document.documentElement.style.fontSize, document.documentElement.hasAttribute("data-alpha-large-text")])
      .toEqual([false, true, "150%", true]);
    await first.close();
    const second = await open(world);
    await until(second.alpha, second.alpha.runtime, Prefs.Machine, (s) => s.kept === "Light" && s.keptLegible && s.size === 150);
  });

  it('Ask Alpha to change a volume, the appearance and the text size (spec/app/settings/facts.md, "Story: Ask Alpha to change a volume"; spec/app/settings/preferences.md, "The owner changes a preference, the agent only the appearance and the text size, and the phone none")', async () => {
    const world = { ...scene(), phone: true };
    const { alpha } = await open(world, "notice");
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.size === 100 && s.keeping.read.status !== "Loading");
    const asked = (operation: DeviceOperation, current = true) => act(() => executeMedia(alpha, operation, { proposalId: "asked", operationId: "asked", attemptId: 1 }, { current: () => Promise.resolve(current) }));
    const level = (stream: string) => world.settings.volumes.find((one) => one.stream === stream)?.current;
    expect([
      systemOperation({ type: "system_volume", stream: "media", change: "max" }),
      systemOperation({ type: "system_appearance", theme: "dark" }),
      systemOperation({ type: "system_text_size", percent: 115 }),
      systemOperation({ type: "browser_navigate", url: "https://example.com" }),
    ]).toEqual([true, true, true, false]);
    // spec/app/settings/facts.md, "A volume step is taken on the stream's own levels, stays within them, and an unmute brings back the level it had"
    expect(await asked({ type: "system_volume", stream: "media", change: "max" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "media", percent: 100, muted: false } });
    expect(await asked({ type: "system_volume", stream: "media", change: "down" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "media", percent: 88, muted: false } });
    expect(await asked({ type: "system_volume", stream: "media", change: "mute" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "media", percent: 0, muted: true } });
    expect(await asked({ type: "system_volume", stream: "media", change: "unmute" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "media", percent: 88, muted: false } });
    expect(await asked({ type: "system_volume", stream: "media", change: "up" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "media", percent: 100, muted: false } });
    expect(await asked({ type: "system_volume", stream: "ring", percent: 100 })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "ring", percent: 100, muted: false } });
    expect(await asked({ type: "system_volume", stream: "ring", change: "down" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "ring", percent: 86, muted: false } });
    world.settings.notificationPolicyAccess = false;
    expect(await asked({ type: "system_volume", stream: "ring", change: "mute" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "ring", percent: 86, muted: false } });
    expect(world.settings.ringerMode).toBe("normal");
    const notice = () => document.querySelector("[data-alpha-toast-region]")?.textContent;
    await vi.waitFor(() => expect(notice()).toMatch(/Do Not Disturb access/i));
    await later(alpha, 12_000);
    world.settings.notificationPolicyAccess = true;
    expect(await asked({ type: "system_volume", stream: "ring", change: "mute" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "ring", percent: 0, muted: true } });
    expect(world.settings.ringerMode).toBe("silent");
    expect(await asked({ type: "system_volume", stream: "ring", change: "up" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "ring", percent: 14, muted: false } });
    expect([level("music"), level("ring"), level("alarm"), world.settings.ringerMode]).toEqual([25, 1, 4, "normal"]);
    world.settings.ringerMode = "vibrate";
    expect(await asked({ type: "system_volume", stream: "ring", change: "max" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "ring", percent: 0, muted: true } });
    expect(world.settings.ringerMode).toBe("vibrate");
    await later(alpha, 12_000);
    world.settings.alarmMinimum = 1;
    expect(await asked({ type: "system_volume", stream: "alarm", change: "mute" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "alarm", percent: 57, muted: false } });
    expect([level("music"), level("ring"), level("alarm")]).toEqual([25, 7, 4]);
    await vi.waitFor(() => expect(notice()).toMatch(/didn.t mute the alarm volume/i));
    world.settings.alarmMinimum = 0;
    expect(await asked({ type: "system_volume", stream: "alarm", change: "mute" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "alarm", percent: 0, muted: true } });
    expect(await asked({ type: "system_volume", stream: "alarm", change: "up" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "alarm", percent: 14, muted: false } });
    expect(await asked({ type: "system_volume", stream: "alarm", change: "max" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "alarm", percent: 100, muted: false } });
    expect(await asked({ type: "system_volume", stream: "alarm", change: "down" })).toEqual({ kind: "applied", result: { kind: "system_volume", stream: "alarm", percent: 86, muted: false } });
    expect([level("music"), level("ring"), level("alarm")]).toEqual([25, 7, 6]);
    expect(world.settings.volumeAsks).toEqual([
      { stream: "music", volume: 25 }, { stream: "music", volume: 22 }, { stream: "music", volume: 22 }, { stream: "music", volume: 25 },
      { stream: "ring", volume: 7 }, { stream: "ring", volume: 6 }, { stream: "ring", volume: 1 }, { stream: "ring", volume: 7 },
      { stream: "alarm", volume: 1 }, { stream: "alarm", volume: 7 }, { stream: "alarm", volume: 6 },
    ]);
    expect(await asked({ type: "system_volume", stream: "media", change: "down" }, false)).toEqual({ kind: "refused", code: NOT_DISPATCHED });
    expect(level("music")).toBe(25);
    // spec/app/settings/preferences.md, "Asked to change the appearance, the agent chooses it as the owner would, and never the legible text"
    expect(await asked({ type: "system_appearance", theme: "dark" })).toEqual({ kind: "applied", result: { kind: "system_appearance", theme: "dark" } });
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.kept === "Dark" && s.keeping.read.status === "Loaded");
    expect(document.documentElement.classList.contains("dark")).toBe(true);
    expect(await asked({ type: "system_appearance", theme: "light" })).toEqual({ kind: "applied", result: { kind: "system_appearance", theme: "light" } });
    expect(document.documentElement.classList.contains("dark")).toBe(false);
    expect(await asked({ type: "system_appearance", theme: "system" })).toEqual({ kind: "applied", result: { kind: "system_appearance", theme: "system" } });
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.kept === "System" && s.keeping.read.status === "Loaded");
    // spec/app/settings/preferences.md, "Text is 75, 100, 115, 130 or 150 percent, applied by the phone, one change or read at a time"
    expect(await asked({ type: "system_text_size", change: "larger" })).toEqual({ kind: "applied", result: { kind: "system_text_size", percent: 115 } });
    expect(await asked({ type: "system_text_size", change: "smaller" })).toEqual({ kind: "applied", result: { kind: "system_text_size", percent: 100 } });
    expect(await asked({ type: "system_text_size", percent: 140 })).toEqual({ kind: "applied", result: { kind: "system_text_size", percent: 130 } });
    expect(document.documentElement.style.fontSize).toBe("130%");
    // spec/app/settings/preferences.md, "The size shown is the one the phone says it applied; when it cannot say, Alpha says so and reads the size again"
    const persist = localStorage.setItem.bind(localStorage);
    const read = localStorage.getItem.bind(localStorage);
    for (const result of ["unchanged", "saved", "unreadable"] as const) {
      const wanted = result === "unreadable" ? 100 : 150;
      const write = vi.spyOn(localStorage, "setItem");
      const inspect = vi.spyOn(localStorage, "getItem");
      try {
        write.mockImplementation((key, value) => {
          if (key !== "alpha.textScale" || result === "saved") persist(key, value);
          if (key === "alpha.textScale") throw new Error("Storage did not confirm the write");
        });
        inspect.mockImplementation((key) => {
          if (key === "alpha.textScale" && result === "unreadable") throw new Error("Storage unavailable");
          return read(key);
        });
        const reply = await asked({ type: "system_text_size", percent: wanted });
        expect(reply).toEqual(result === "saved" ? { kind: "applied", result: { kind: "system_text_size", percent: wanted } } : undefined);
        expect((await alpha.runtime.runPromise(Prefs.Machine.use((prefs) => prefs.get()))).size).toBe({ unchanged: 130, saved: 150, unreadable: 0 }[result]);
        expect(document.documentElement.style.fontSize).toBe(result === "unchanged" ? "130%" : "150%");
      } finally {
        inspect.mockRestore();
        write.mockRestore();
      }
    }
  });

  it('Ask Alpha for a section of the account (spec/agent/index.md, "The launch names Home and every Alpha app but Notes and Browser as a view the agent may show, by the id the phone opens it by")', async () => {
    const { alpha } = await settingsOpen({ ...scene(), phone: true }, "settings/account");
    const selected = () => document.querySelector('[role="tab"][aria-selected="true"]')?.textContent;
    expect(await act(() => accountRuntime(alpha).runPromise(showSection("billing")))).toBe(true);
    await until(alpha, alpha.runtime, Layers.Machine, (state) => Layers.listed(state, "account"));
    await vi.waitFor(() => expect(selected()).toBe("Billing"));
    expect(await act(() => accountRuntime(alpha).runPromise(showSection("provider")))).toBe(true);
    await vi.waitFor(() => expect(selected()).toBe("AI"));
    expect(await act(() => accountRuntime(alpha).runPromise(showSection("google")))).toBe(true);
    await vi.waitFor(() => expect(selected()).toBe("Google"));
    expect(await act(() => accountRuntime(alpha).runPromise(showSection("overview")))).toBe(true);
    await vi.waitFor(() => expect(selected()).toBe("Overview"));
  });

  it("Decide whether Alpha asks before it acts (spec/app/settings/preferences.md, \"Story: Decide whether Alpha asks before it acts\")", async () => {
    // spec/app/settings/preferences.md, "What the phone could not read is taken as asking first, loading no images and sharing nothing"
    localStorage.setItem("alpha.preferences", "{ not json");
    const { alpha, world } = await settingsOpen({ ...scene(), phone: true, signedIn: false });
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Failed");
    const unread = await alpha.runtime.runPromise(Prefs.Machine.use((prefs) => prefs.get()));
    expect([Prefs.asksBeforeActing(unread, "WebAction"), Prefs.allows(unread, "BrowserPage")]).toEqual([true, false]);
    // spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer"
    await vi.waitFor(() => expect(world.settings.consents).toEqual([noGoogleChanges]));
    // spec/app/settings/preferences.md, "When the device preferences cannot be read, the owner can recover them: the phone resets them to its defaults, and they are read again"
    await press("Privacy");
    await tap("Recover device settings");
    await press("Recover");
    // spec/app/settings/preferences.md, "A new phone starts with device defaults and no permission to change a signed-in Google account"
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && Prefs.allows(s, "BrowserPage") && Prefs.allows(s, "TelegramContext") && Prefs.allows(s, "SlackContext") && !Prefs.asksBeforeActing(s, "WebAction") && s.images);
    const recovered = await alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (prefs) => prefs.get()));
    expect([recovered.shares.includes("DriveChanges"), Prefs.allows(recovered, "DriveChanges"), recovered.agentGoogle]).toEqual([true, false, { tag: "Consents", ...noGoogleChanges }]);
    // spec/app/settings/preferences.md, "The owner changes Ask before Alpha acts, Load images or what Alpha may share only once the phone has read them, one save at a time, with ten seconds to save"
    await tap("Ask before Alpha acts");
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Loaded" && Prefs.asksBeforeActing(s, "WebAction"));
    await tap("Browser page for Alpha");
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Loaded" && !Prefs.allows(s, "BrowserPage"));
    // spec/app/settings/preferences.md, "Alpha shares the phone's location, the Browser page open, or Telegram, Slack or Signal screen context with a chat turn, and changes Gmail, Calendar or Drive, only when the phone read that the owner allowed it"
    await tap("Telegram screen");
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Loaded" && !Prefs.allows(s, "TelegramContext"));
    expect(JSON.parse(localStorage.getItem("alpha.preferences") ?? "{}")).toEqual({ askFirst: true, images: true, shares: ["AgentLocation", "GmailChanges", "CalendarEdits", "DriveChanges", "SlackContext", "SignalContext"] });
    await tap("Gmail changes");
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Loaded" && !s.shares.includes("GmailChanges"));
    await vi.waitFor(() => expect(world.settings.consents).toEqual([noGoogleChanges]));
    // spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer": a change the host refuses is put back and not saved, and a save that changes neither still saves.
    world.settings.refusesConsent = true;
    await tap("Calendar changes");
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Failed" && s.notice === "NotSaved");
    const refused = await alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (prefs) => prefs.get()));
    expect([refused.shares.includes("CalendarEdits"), Prefs.allows(refused, "CalendarEdits"), refused.agentGoogle]).toEqual([true, false, { tag: "Consents", ...noGoogleChanges }]);
    expect(JSON.parse(localStorage.getItem("alpha.preferences") ?? "{}")).toEqual({ askFirst: true, images: true, shares: ["AgentLocation", "CalendarEdits", "DriveChanges", "SlackContext", "SignalContext"] });
    const toldBefore = world.settings.told;
    await tap("Location for Alpha");
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Loaded" && !Prefs.allows(s, "AgentLocation"));
    await later(alpha, 0);
    expect([world.settings.consents, world.settings.told - toldBefore]).toEqual([[noGoogleChanges], 0]);
    // spec/app/settings/preferences.md, "A change takes effect when the phone saved it; when the phone refuses it, Alpha says it was not saved and nothing changes; when the phone does not answer in time, Alpha says it was not saved and reads the device preferences again": a change the host takes too late is what Settings shows once the phone has finished with it.
    world.settings.refusesConsent = false;
    let answer = () => undefined as void;
    world.settings.consentGate = new Promise((resolve) => { answer = resolve; });
    await tap("Gmail changes");
    await later(alpha, 10_000);
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Failed" && s.document.read.status === "Loading" && !Prefs.allows(s, "GmailChanges"));
    answer();
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && s.shares.includes("GmailChanges") && s.shares.includes("CalendarEdits"));
    await vi.waitFor(() => expect(world.settings.consents.at(-1)).toEqual(noGoogleChanges));
    world.settings.consentGate = new Promise((resolve) => { answer = resolve; });
    world.settings.refusesConsent = true;
    await tap("Gmail changes");
    await later(alpha, 10_000);
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Failed" && s.document.read.status === "Loading");
    answer();
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && s.shares.includes("GmailChanges"));
    expect([JSON.parse(localStorage.getItem("alpha.preferences") ?? "{}"), world.settings.consents.at(-1)])
      .toEqual([{ askFirst: true, images: true, shares: ["CalendarEdits", "DriveChanges", "SlackContext", "SignalContext", "GmailChanges"] }, noGoogleChanges]);

    // spec/app/settings/preferences.md, "The owner changes Ask before Alpha acts, Load images or what Alpha may share only once the phone has read them, one save at a time, with ten seconds to save"
    await closeAll();
    const phone = alphaImage();
    phone.telephony.textReview = textReview(phone.notes.owner, "privacy", { type: "screen_press", label: "Ask before Alpha acts" });
    const { alpha: launcher } = await settingsOpen(phone, "assistant");
    const chat = assistant.runtime(launcher);
    await press("Privacy");
    await until(launcher, chat, conversationMachine, (state) => state.ready && state.observing && state.context.showing.tag === "App" && state.context.showing.view === "Settings");
    const saved = () => launcher.runtime.runPromise(Prefs.Machine.use((prefs) => prefs.get()));
    const review = async (direction: "on" | "off") => {
      await until(launcher, launcher.runtime, Prefs.Machine, (state) => state.document.read.status === "Loaded" && state.saving.read.status !== "Loading");
      const before = await saved();
      await until(launcher, chat, Composer, (state) => state.slot === "Open" && state.away === "Free");
      if (document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']")?.hidden !== false) await press("Type");
      await sendTyped(launcher, chat, `Turn ${direction} the Ask before Alpha acts switch`);
      await vi.waitFor(() => expect(button(`Turn ${direction}`)?.disabled).toBe(false));
      const waiting = await saved();
      expect([waiting.saving, waiting.askFirst, seeScreen(document)?.controls ?? [], phone.ask.said])
        .toEqual([before.saving, before.askFirst, [], []]);
    };
    await review("on");
    await pressOnTop("Cancel");
    expect((await saved()).askFirst).toBe(false);
    await review("on");
    await pressOnTop("Turn on");
    await until(launcher, launcher.runtime, Prefs.Machine, (state) => state.askFirst && state.saving.read.status === "Loaded");
    await review("off");
    await hardware("back");
    await vi.waitFor(() => expect(button("Turn off")).toBeUndefined());
    expect([await page(launcher), (await saved()).askFirst]).toEqual(["Privacy", true]);
    await review("off");
    const ticket = (await saved()).document.read.ticket;
    await seen(false);
    await seen(true);
    await until(launcher, launcher.runtime, Prefs.Machine, (state) => state.document.read.ticket > ticket && state.document.read.status === "Loaded");
    await vi.waitFor(() => expect(button("Turn off")).toBeUndefined());
    expect((await saved()).askFirst).toBe(true);
    await review("off");
    await pressOnTop("Turn off");
    await until(launcher, launcher.runtime, Prefs.Machine, (state) => !state.askFirst && state.saving.read.status === "Loaded");
    expect(JSON.parse(localStorage.getItem("alpha.preferences") ?? "{}")).toMatchObject({ askFirst: false });
  });

  it("A consent the host refused after a read is told again at the next read (spec/app/settings/preferences.md, \"Story: Decide whether Alpha asks before it acts\")", async () => {
    // spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer"
    localStorage.setItem("alpha.preferences", JSON.stringify({ askFirst: true, images: false, shares: ["CalendarEdits"] }));
    const world = { ...scene(), phone: true, signedIn: false };
    world.settings.refusesConsent = true;
    const first = await open(world);
    await until(first.alpha, first.alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && s.shares.includes("CalendarEdits"));
    expect(world.settings.consents).toEqual([]);
    world.settings.refusesConsent = false;
    await press("Settings");
    await vi.waitFor(() => expect(world.settings.consents).toEqual([noGoogleChanges]));
  });

  it("The host ends on the Google consent Settings shows when a read and a save cross (spec/app/settings/preferences.md, \"Story: Decide whether Alpha asks before it acts\")", async () => {
    // spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer"
    const { alpha, world } = await settingsOpen({ ...scene(), phone: true, signedIn: false });
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && s.shares.includes("GmailChanges"));
    await vi.waitFor(() => expect(world.settings.consents).toEqual([noGoogleChanges]));
    await press("Privacy");
    // spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer": a read answers while the host is slow, the owner's save waits for the host to take the read's consent, and once the save is kept the host is told the saved consent again from Settings.
    let answer = () => undefined as void;
    world.settings.consentGate = new Promise((resolve) => { answer = resolve; });
    let told = world.settings.told;
    await seen(false);
    await seen(true);
    await vi.waitFor(() => expect(world.settings.told).toBe(told + 1));
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded");
    await tap("Gmail changes");
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Loading");
    await later(alpha, 0);
    expect(world.settings.told).toBe(told + 1);
    answer();
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Loaded" && !s.shares.includes("GmailChanges"));
    await later(alpha, 0);
    await vi.waitFor(() => expect(world.settings.consents.at(-1)).toEqual(noGoogleChanges));
    await vi.waitFor(() => expect(world.settings.told).toBe(told + 2));
    expect(JSON.parse(localStorage.getItem("alpha.preferences") ?? "{}")).toEqual({ askFirst: false, images: true, shares: ["AgentLocation", "BrowserPage", "CalendarEdits", "DriveChanges", "TelegramContext", "SlackContext", "SignalContext"] });
    // spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer": a save holds the host past both ten-second limits while the consent of the read that gave up waits its turn, so the host is told neither, and the next read tells it what the save kept.
    world.settings.consentGate = new Promise((resolve) => { answer = resolve; });
    told = world.settings.told;
    await tap("Gmail changes");
    await later(alpha, 10_000);
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Failed" && s.document.read.status === "Loading");
    await later(alpha, 10_000);
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Failed" && s.agentGoogle.tag === "Consents" && !s.agentGoogle.gmailChanges && !s.agentGoogle.calendarEdits && !s.agentGoogle.driveChanges);
    expect(world.settings.told).toBe(told + 1);
    answer();
    await vi.waitFor(() => expect(world.settings.told).toBeGreaterThan(told + 1));
    expect(JSON.parse(localStorage.getItem("alpha.preferences") ?? "{}")).toEqual({ askFirst: false, images: true, shares: ["AgentLocation", "BrowserPage", "CalendarEdits", "DriveChanges", "TelegramContext", "SlackContext", "SignalContext", "GmailChanges"] });
    await seen(false);
    await seen(true);
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && s.shares.includes("GmailChanges"));
    await vi.waitFor(() => expect(world.settings.consents.at(-1)).toEqual(noGoogleChanges));
  });

  it('Imports stored device preferences once when none are written yet (spec/app/settings/preferences.md, "The device preferences are read when Alpha starts, when Settings opens, when Alpha comes back while Settings shows, after a change the phone did not answer in time and when that recovery ends, with ten seconds to answer, never while a change or a recovery is in flight")', async () => {
    localStorage.setItem("alpha.browser.device.v1", JSON.stringify({ askBeforeAgentActions: false, agentLocationEnabled: false, autoLoadMailImages: true }));
    const { alpha } = await open({ ...scene(), phone: true, signedIn: false });
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded");
    const imported = await alpha.runtime.runPromise(Prefs.Machine.use((prefs) => prefs.get()));
    expect([imported.askFirst, imported.images, imported.shares]).toEqual([false, true, ["BrowserPage", "GmailChanges", "CalendarEdits", "DriveChanges", "TelegramContext", "SlackContext", "SignalContext"]]);
    expect(localStorage.getItem("alpha.preferences")).toBeNull();
  });

  it("Read the licences (spec/app/settings/licences.md, \"Story: Read the licences\")", async () => {
    const { alpha, machines } = await settingsOpen();
    await press("About");
    await press("Licenses");
    await until(alpha, machines, Licences.Machine, (s) => s.load.read.status === "Loaded" && s.found === 3);
    // spec/app/settings/licences.md, "Searching narrows the loaded list to the licences that match, from its top, and an empty search shows them all"
    await fill("Search components", "mpl");
    await until(alpha, machines, Licences.Machine, (s) => s.query === "mpl" && s.shown === 1);
    await fill("Search components", "1.0.0");
    await until(alpha, machines, Licences.Machine, (s) => s.query === "1.0.0" && s.shown === 1);
    // spec/app/settings/licences.md, "Back from a licence returns to the same search"
    await tap("mediabunny");
    await until(alpha, machines, Licences.Machine, (s) => s.licence === 0);
    expect(document.querySelector('[data-settings-page="License details"]')?.textContent).toContain("Check this component’s attribution.");
    await hardware("back");
    await until(alpha, machines, Licences.Machine, (s) => s.licence < 0 && s.query === "1.0.0");
    // spec/app/settings/licences.md, "Opening the page clears the search, and loads the licences unless they are loading or loaded with some found"
    await hardware("back");
    await press("Licenses");
    await until(alpha, machines, Licences.Machine, (s) => s.query === "" && s.shown === 3);
    expect(shipped).toHaveBeenCalledTimes(1);

    // spec/app/settings/index.md, "Back shows the parent and forgets the page it closed": a licence left open behind another page takes no Back.
    await tap("mediabunny");
    await until(alpha, machines, Licences.Machine, (s) => s.licence >= 0);
    await hardware("home");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.at(-1) !== "Settings");
    await press("Settings");
    await press("General");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "General");
    await hardware("back");
    expect(await page(alpha)).toBe("Top");
  });

  it("Read the problem log (spec/app/settings/developer.md, \"Story: Read the problem log\")", async () => {
    const world = { ...scene(), phone: true, now: Date.now() };
    world.settings.crashes = [{ at: world.now - 2000, source: "uncaught", errorClass: "java.lang.IllegalStateException" }, { at: world.now - 1000, source: "renderer", kind: "render", errorClass: "TypeError" }];
    const row = (session: number, stage: string, elapsedMs: number) => ({ session, stage, elapsedMs, clock: "monotonic-observed", sentFrames: 0, sentBytes: 0, receivedFrames: 0, receivedBytes: 0 });
    world.voice.streamTiming = {
      format: "alpha-cloud-stream-timing-v1",
      records: [row(4, "start", 0), row(4, "capture-open", 41), row(4, "consent-retry", 300), row(4, "stt-connected", 812), row(4, "first-frame-sent", 815), row(5, "start", 0), row(5, "stt-connected", 390)],
    };
    // spec/app/startup/journal.md, "Each exit Android reports is recorded once, at the time it happened": the next start reads the same log and records none of it again.
    const first = await open(world);
    await until(first.alpha, first.alpha.runtime, Journal.Machine, (s) => s.seen === world.now - 1000);
    await first.close();
    const { alpha, machines } = await settingsOpen(world);
    const again = await alpha.runtime.runPromise(Journal.Machine.use((journal) => journal.get()));
    expect([again.entries, again.seen]).toEqual([[{ at: world.now - 2000, kind: "Crashed" }, { at: world.now - 1000, kind: "Crashed" }], world.now - 1000]);
    await press("Developer");
    await press("Problem log");
    await until(alpha, machines, Developer.Machine, (s) => s.log.read.status === "Loaded" && s.problems === 2);
    // spec/app/settings/developer.md, "Export diagnostics shares the log and Alpha's diagnostics, one export at a time, with ten seconds to start"; spec/app/settings/developer.md, "The report copies only the fields Alpha allows, so no text, address, key or identifier can reach it"
    const sharedFiles: File[] = [];
    Object.defineProperty(navigator, "canShare", { configurable: true, value: () => true });
    Object.defineProperty(navigator, "share", { configurable: true, value: (data: ShareData) => { sharedFiles.push(...(data.files ?? [])); return Promise.resolve(); } });
    await press("Export");
    await until(alpha, machines, Developer.Machine, (s) => s.exporting.read.status === "Loaded");
    const text = await sharedFiles[0]?.text();
    const report: unknown = JSON.parse(text ?? "{}");
    if (typeof report !== "object" || report === null || !("problems" in report) ||
      typeof report.problems !== "object" || report.problems === null || !("count" in report.problems)) throw new Error("The diagnostics report has no problem count");
    expect(report.problems.count).toBe(2);
    expect(report).toEqual(expect.objectContaining({
      format: "alpha-diagnostics/v1",
      roles: [{ role: "home", held: false, available: true }, { role: "assistant", held: false, available: true }],
      permissions: { CalendarAccess: true, FilesAccess: true, LocationAccess: true, MicrophoneAccess: false, NotificationsAccess: true, PhotosAccess: false },
      talk: { format: "alpha-cloud-stream-timing-v1", sessions: [{ sttConnectedMs: 812, firstFrameSentMs: 815, consentRetry: true }, { sttConnectedMs: 390, firstFrameSentMs: null, consentRetry: false }] },
    }));
    expect([text?.includes("launcher3"), text?.includes("ai.alphacompute"), text?.includes("\"session\"")]).toEqual([false, false, false]);
    // spec/app/settings/developer.md, "Clear is offered only for a log with problems, one at a time; once the startup area answers, the log is read again": Clear asks first, and backing out clears nothing.
    await press("Clear problem log");
    await press("Cancel");
    expect(world.settings.crashes.length).toBe(2);
    await press("Clear problem log");
    await press("Clear log");
    await until(alpha, machines, Developer.Machine, (s) => s.log.read.status === "Loaded" && s.problems === 0);
    expect([world.settings.crashes, Boolean(button("Clear problem log"))]).toEqual([[], false]);
    // spec/app/settings/developer.md, "The report copies only the fields Alpha allows, so no text, address, key or identifier can reach it": of the digests the host names, only those of the packaged agent files Alpha lists, each a digest, reach the report.
    const digest = "c".repeat(64);
    const listed = reportOf({
      at: 0, native: true, problems: [], talk: undefined,
      phone: { readings: [], grants: [], alerts: [], home: "AnotherApp", assistant: "NoSuchRole", launcher: false },
      facts: { runtimeHashes: { "agent/inventory.json": digest, "agent/agent.mjs": digest, "agent/secrets.json": digest, "agent/alpha-source.json": "not a digest" } },
    });
    expect(listed.runtimeHashes).toEqual({ "agent/inventory.json": digest, "agent/agent.mjs": digest });
  });

  it("Erase all data (spec/app/settings/reset.md, \"Story: Erase all data\")", async () => {
    const { alpha, machines, world } = await settingsOpen();
    await press("General");
    // spec/app/settings/reset.md, "Only the phone's answer to the latest review counts; a cancelled review needs no word, and an unavailable reset is told as unavailable": a cancelled review erases nothing and needs no word.
    await press("Erase all data");
    await until(alpha, machines, Reset.Machine, (s) => s.review.read.status === "Failed");
    expect((await machines.runPromise(Reset.Machine.use((reset) => reset.get()))).said).toBe("Quiet");
    world.settings.reset = { status: "unavailable", message: "Reset is unavailable." };
    await press("Erase all data");
    await until(alpha, machines, Reset.Machine, (s) => s.said === "EraseUnavailable");
    expect([world.settings.reviews, (await machines.runPromise(Reset.Machine.use((reset) => reset.get()))).review.read.status]).toEqual([[1, 2], "Failed"]);
  });

  it('Shows Carrier setup guidance on the web without exposing phone identifiers (spec/app/settings/index.md, "The carrier identifiers and Phone are sensitive screens, only on a phone"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const { alpha } = await open(scene(), "assistant");
    await press("Settings");
    await press("General");
    expect(button("Wi-Fi")).toBeUndefined();
    expect(button("Default apps in Android")).toBeUndefined();
    await drawn(() => titled("Carrier & SIM setup")?.focus());
    await pressInGeneral(alpha, "Carrier & SIM setup");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Available only on an Android phone"));
    expect(await page(alpha)).toBe("CarrierInfoPage");
    expect(button("Show identifiers")).toBeUndefined();
    expect(button("Android SIM settings")).toBeUndefined();
    await hardware("back");
    await vi.waitFor(() => expect(titled("Carrier & SIM setup")).toBe(document.activeElement));
  });

  it("Join a nearby network (spec/app/settings/network.md, \"Story: Join a nearby network\"; spec/app/settings/network.md, \"Story: See whether I am online\")", async () => {
    const { alpha, machines, world } = await settingsOpen();
    await press("General");
    await press("Network");
    await until(alpha, machines, Network.Machine, (s) => s.scan === "Found" && s.found === 1 && s.online === "Validated");
    await tap("home");
    // spec/app/settings/network.md, "A passphrase fits its network before Android is asked: none for an open network, 8 to 63 printable characters for WPA2 and 1 to 63 for WPA3"
    await fill("Password for home", "short");
    expect(button("Join home")?.hasAttribute("disabled")).toBe(true);
    await fill("Password for home", "correct horse");
    await press("Join home");
    await until(alpha, machines, Network.Machine, (s) => s.joined === "Connected" && s.reading.read.status === "Loaded");
    expect(world.settings.joins).toEqual([{ ssid: "home", security: "wpa2", password: "correct horse" }]);
    // spec/app/settings/network.md, "Leaving the page retires what it asked and forgets what it found; a join in flight is Android's and goes on"
    await hardware("back");
    await until(alpha, machines, Network.Machine, (s) => s.found === 0 && s.scan === "NotScanned");
    // spec/app/settings/network.md, "Only the newest scan's answer is taken: the networks it found, or why it could not scan": Location off is said as such
    world.settings.scanRefusal = "LOCATION_DISABLED";
    await press("Network");
    await until(alpha, machines, Network.Machine, (s) => s.scan === "LocationOff" && s.found === 0);
    await vi.waitFor(() => expect(document.body.textContent).toContain("Turn on Location to scan"));
    world.settings.scanRefusal = undefined;
    await press("Scan again");
    await until(alpha, machines, Network.Machine, (s) => s.scan === "Found" && s.found === 1);
    await hardware("back");
    await until(alpha, machines, Network.Machine, (s) => s.found === 0 && s.scan === "NotScanned");

    let finishScan = () => {};
    world.settings.wifiScanGate = new Promise<void>((done) => { finishScan = done; });
    await press("Network");
    await until(alpha, machines, Network.Machine, (s) => s.scanning.read.status === "Loading");
    await hardware("back");
    await until(alpha, machines, Network.Machine, (s) => s.scanning.read.status === "Idle" && s.found === 0);
    finishScan();
    await later(alpha, 50);
    expect(await machines.runPromise(Found.use((found) => found.get()))).toEqual([]);
  });

  it("Read what my carrier needs to activate a SIM (spec/app/settings/carrier.md, \"Story: Read what my carrier needs to activate a SIM\")", async () => {
    const { alpha, machines, world } = await settingsOpen();
    world.settings.carrier.eid = { status: "not-read" };
    await press("General");
    await tap("Carrier & SIM setup");
    await until(alpha, machines, Carrier.Machine, (s) => s.showing);
    // spec/app/settings/carrier.md, "Opening the page reads nothing; leaving it, the phone locking or Alpha going to the background forgets everything it read, and an answer that comes later is refused"
    expect((await machines.runPromise(Carrier.Machine.use((carrier) => carrier.get()))).read.read.ticket).toBe(0);
    await press("Show identifiers");
    await until(alpha, machines, Carrier.Machine, (s) => s.read.read.status === "Loaded" && s.fields.length > 0);
    // spec/app/settings/carrier.md, "The EID is its own read, asked by the owner after the identifiers and only on a phone with an eSIM, so it never delays them"
    // spec/app/settings/carrier.md, "The EID is its own read, asked by the owner after the identifiers and only on a phone with an eSIM, so it never delays them": an EID Android refused or could not read yet stays not read, and can be read again.
    await press("Read EID");
    await until(alpha, machines, Carrier.Machine, (s) => s.eidRead.read.status !== "Loading");
    expect([(await machines.runPromise(Carrier.Machine.use((carrier) => carrier.get()))).eid.status, Boolean(button("Read EID"))]).toEqual(["NotRead", true]);
    world.settings.carrier.eid = { status: "available", value: "89049032000000000000000000000001" };
    await press("Read EID");
    await until(alpha, machines, Carrier.Machine, (s) => s.eid.status === "Returned");
    // spec/app/settings/carrier.md, "Copy puts one identifier Android returned on the clipboard, one copy at a time, and the page says whether it was copied"
    expect([Boolean(titled("IMEI 1")), Boolean(titled("IMEI 2")), Boolean(titled("ICCID"))]).toEqual([true, false, false]);
    await tap("IMEI 1");
    await until(alpha, machines, Carrier.Machine, (s) => s.copied === "CopiedIt");
    expect([world.settings.copied, document.querySelector('[role="status"]')?.textContent]).toEqual([["356938035643809"], "Copied"]);
    await seen(false);
    await until(alpha, machines, Carrier.Machine, (s) => s.fields.length === 0 && !s.showing);
    await seen(true);
    // spec/app/settings/timed.md, "Leaving a screen retires its asking: nothing is waited for, and a late answer is refused": a new visit forgets the identifiers and keeps the ticket without asking again.
    await until(alpha, machines, Carrier.Machine, (s) => s.showing && s.read.read.status === "Idle" && s.read.read.ticket === 1 && s.fields.length === 0 && s.eid.status === "NotRead" && s.copied === "NotCopied");
    await press("Show identifiers");
    await until(alpha, machines, Carrier.Machine, (s) => s.read.read.status === "Loaded" && s.fields.length > 0);
  });

  it('Opens Android voicemail settings from Settings -> Phone and falls back to Mobile network when unavailable (spec/app/phone/details.md, "Story: See my SIM, carrier and number on the image")', async () => {
    const unconfigured = { ...scene(), phone: true, image: true };
    unconfigured.telephony.carrier = "unconfigured";
    unconfigured.telephony.dialer = false;
    unconfigured.telephony.defaultSms = false;
    unconfigured.telephony.allowRoleChange = false;
    const { alpha } = await settingsOpen(unconfigured);
    await press("General");
    await press("Phone");
    await until(alpha, phoneDetails.runtime(alpha), PhoneDetails, (s) => s.shown && s.info.status === "Loaded");
    await vi.waitFor(() => expect(titled("Set up voicemail")).toBeDefined());
    expect(titled("Voicemail settings")).toBeUndefined();
    expect(document.querySelector('section[aria-label="Phone details"]')?.textContent).toContain("Not set up");
    // spec/app/phone/details.md, "Story: Keep Alpha as my phone and SMS app"
    const details = () => document.querySelector('section[aria-label="Phone details"]')?.textContent;
    expect(unconfigured.telephony.roleRequests).toEqual([]);
    expect(details()).toContain("com.android.dialer");
    expect(details()).toContain("com.android.messaging");
    await press("Set as default phone app", "roleAsked");
    await vi.waitFor(() => {
      expect(unconfigured.telephony.roleRequests).toEqual(["dialer"]);
      expect(titled("Set as default phone app")).toBeDefined();
    });
    expect(unconfigured.telephony.dialer).toBe(false);
    unconfigured.telephony.allowRoleChange = true;
    await press("Set as default phone app", "roleAsked");
    await vi.waitFor(() => {
      expect(unconfigured.telephony.roleRequests).toEqual(["dialer", "dialer"]);
      expect(unconfigured.telephony.dialer).toBe(true);
      expect(unconfigured.telephony.defaultSms).toBe(false);
      expect(titled("Set as default phone app")).toBeUndefined();
      expect(titled("Set as default SMS app")).toBeDefined();
      expect(details()).toContain("com.android.messaging");
    });
    await press("Set as default SMS app", "roleAsked");
    await vi.waitFor(() => {
      expect(unconfigured.telephony.roleRequests).toEqual(["dialer", "dialer", "sms"]);
      expect(unconfigured.telephony.defaultSms).toBe(true);
      expect(titled("Set as default phone app")).toBeUndefined();
      expect(titled("Set as default SMS app")).toBeUndefined();
      expect(titled("Set up voicemail")).toBeDefined();
      expect(details()).not.toContain("com.android.");
    });
    await tap("Set up voicemail");
    await vi.waitFor(() => expect(unconfigured.settings.opened).toEqual(["voicemail"]));
    await tap("Mobile network");
    await vi.waitFor(() => expect(unconfigured.settings.opened).toEqual(["voicemail", "mobile"]));
    await closeAll();

    const ready = { ...scene(), phone: true, image: true };
    ready.telephony.carrier = "ready";
    ready.settings.carrier.refusesSettings = true;
    const configured = await settingsOpen(ready);
    await press("General");
    await press("Phone");
    await until(configured.alpha, phoneDetails.runtime(configured.alpha), PhoneDetails, (s) => s.shown && s.info.status === "Loaded");
    await vi.waitFor(() => expect(titled("Voicemail settings")).toBeDefined());
    expect(titled("Set as default SMS app")).toBeUndefined();
    expect(titled("Set up voicemail")).toBeUndefined();
    expect(document.querySelector('section[aria-label="Phone details"]')?.textContent).toContain("Set up");
    await tap("Voicemail settings");
    await vi.waitFor(() => expect(ready.settings.opened).toEqual(["mobile"]));
  });

  it('Keeps Settings Privacy Google toggles and Account Google Agent access synchronized in both directions (spec/app/account/access.md, "Story: Decide what the agent may change in Google"; spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer")', async () => {
    const world = { ...scene(), phone: true, signedIn: true };
    const { alpha } = await settingsOpen(world);
    const runtime = accountRuntime(alpha);
    await until(alpha, runtime, Session.Machine, (s) => s.account > 0 && s.known);
    await until(alpha, runtime, Access.Machine, (a) => a.read.ticket > 1 && a.read.status === "Loaded");
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && !Prefs.allows(s, "GmailChanges") && !Prefs.allows(s, "CalendarEdits") && !Prefs.allows(s, "DriveChanges"));
    const initialConsent = await alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (m) => m.get()));
    expect(initialConsent.agentGoogle).toEqual({ tag: "Consents", ...noGoogleChanges });
    const initial = await runtime.runPromise(Access.Machine.use((m) => m.get()));
    expect(Access.shown(initial)).toEqual({ mail: false, calendar: false, drive: false });
    for (const [which, field] of [["MailChanges", "mail"], ["CalendarEdits", "calendar"], ["DriveChanges", "drive"]] as const) {
      await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which, on: true }, From.owner)));
      await until(alpha, runtime, Access.Machine, (a) => a.read.status === "Loaded" && !a.saving && Access.shown(a)[field]);
    }
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && Prefs.allows(s, "GmailChanges") && Prefs.allows(s, "CalendarEdits") && Prefs.allows(s, "DriveChanges"));

    await press("Privacy");
    await tap("Gmail changes");
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Loaded" && !Prefs.allows(s, "GmailChanges"));
    await until(alpha, runtime, Access.Machine, (a) => a.read.status === "Loaded" && !Access.shown(a).mail && Access.shown(a).calendar && Access.shown(a).drive);
    await vi.waitFor(() => expect(world.settings.consents.at(-1)).toEqual({ gmailChanges: false, calendarEdits: true, driveChanges: true }));

    await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which: "MailChanges", on: true }, From.owner)));
    await until(alpha, runtime, Access.Machine, (a) => a.read.status === "Loaded" && Access.shown(a).mail && !a.saving);
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && Prefs.allows(s, "GmailChanges"));
    let release = () => undefined as void;
    world.settings.consentGate = new Promise((resolve) => { release = resolve; });
    await tap("Gmail changes");
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Loading");
    await later(alpha, 10_000);
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.saving.read.status === "Failed" && s.document.read.status === "Loading");
    release();
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && !Prefs.allows(s, "GmailChanges") && Prefs.allows(s, "CalendarEdits") && Prefs.allows(s, "DriveChanges"));
    expect(world.settings.consents.at(-1)).toEqual({ gmailChanges: false, calendarEdits: true, driveChanges: true });

    const kept = localStorage.getItem("alpha.preferences");
    expect(kept).toBeTypeOf("string");
    localStorage.setItem("alpha.preferences", "{");
    await seen(false);
    await seen(true);
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Failed");
    await vi.waitFor(() => expect(world.settings.consents.at(-1)).toEqual(noGoogleChanges));
    if (kept !== null) localStorage.setItem("alpha.preferences", kept);
    await seen(false);
    await seen(true);
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && s.accountReviewed);
    await vi.waitFor(() => expect(world.settings.consents.at(-1)).toEqual({ gmailChanges: false, calendarEdits: true, driveChanges: true }));

    const owner = accountShelfSnapshot().identity;
    if (!owner) throw new Error("missing signed-in owner");
    const told = world.settings.told;
    const beforeReview = world.settings.consents.length;
    world.settings.consentGate = new Promise((resolve) => { release = resolve; });
    await seen(false);
    await seen(true);
    await vi.waitFor(() => expect(world.settings.told).toBe(told + 1));
    world.settings.consentGate = Promise.resolve();
    await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which: "DriveChanges", on: false }, From.owner)));
    await later(alpha, 0);
    release();
    await until(alpha, runtime, Access.Machine, (a) => a.read.status === "Loaded" && !a.saving && !Access.shown(a).drive);
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && !Prefs.allows(s, "DriveChanges"));
    await vi.waitFor(() => expect(world.settings.consents.at(-1)).toEqual({ gmailChanges: false, calendarEdits: true, driveChanges: false }));
    expect(world.settings.consents.slice(beforeReview)).toEqual([{ gmailChanges: false, calendarEdits: true, driveChanges: false }]);

    localStorage.setItem(googleAccessKey(owner), "{");
    await seen(false);
    await seen(true);
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded" && !Prefs.allows(s, "CalendarEdits") && !Prefs.allows(s, "DriveChanges"));
    await vi.waitFor(() => expect(world.settings.consents.at(-1)).toEqual(noGoogleChanges));
  });

  it('Unwinds Settings sub-views cleanly via Back and Escape without exposing root Back underneath, and displays build number in About when reported (spec/app/settings/index.md, "Story: Find a setting and come back")', async () => {
    const world = { ...scene(), phone: true };
    world.settings.version = "0.1.0";
    world.settings.versionCode = 1383;
    const { alpha, machines } = await settingsOpen(world);
    await until(alpha, machines, Facts.Machine, (s) => s.read.read.status === "Loaded");

    await press("General");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "General");
    expect(button("Back to Settings")).toBeDefined();
    expect(button("Back")).toBeUndefined();

    await drawn(() => {
      document.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true, cancelable: true }));
    });
    await until(alpha, machines, Pages.Machine, (s) => s.page === "Top");

    await press("About");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "About");
    const aboutPanel = document.querySelector('[data-settings-page="About"]');
    expect(aboutPanel?.textContent).toContain("0.1.0 (1383)");

    const diagnostics = reportOf({
      at: 1_700_000_000_000,
      native: true,
      facts: { versionCode: 1383 },
      phone: { readings: [{ fact: "Versions", value: "0.1.0 (1383)" }], alerts: [], grants: [], home: "Alpha", assistant: "Alpha", launcher: true },
      problems: [],
      talk: {},
    });
    expect(diagnostics.app.version).toBe("0.1.0");
    expect(diagnostics.app.versionCode).toBe(1383);
  });

  const ownerPiiPreference = "alpha.localPiiRedaction." + encodeURIComponent(JSON.stringify(["org-1", "user-1"]));

  it('replays the device preference only after sign-out is known (spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model")', async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const device = "alpha.localPiiRedaction.device";
    localStorage.setItem(device + ".pending", "false");
    localStorage.setItem(ownerPiiPreference + ".pending", "true");
    const { alpha, machines } = await settingsOpen(world);
    await press("Privacy");
    await until(alpha, alpha.runtime, Session.Machine, (s) => s.known && s.account === 0 && s.store.status === "Loaded");
    await until(alpha, machines, LocalPii.Machine, (s) => s.modelStatus === "PiiUnloaded");
    expect(world.settings.localPii.toggles).toEqual([false]);
    expect(localStorage.getItem(device)).toBe("false");
    expect(localStorage.getItem(device + ".pending")).toBeNull();
    expect(localStorage.getItem(ownerPiiPreference + ".pending")).toBe("true");
  });

  it('leaves a signed-out choice alone while the signed-in profile loads (spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model")', async () => {
    const held = Promise.withResolvers<void>();
    const world = { ...scene(), phone: true, accountAnswer: held.promise };
    const devicePending = "alpha.localPiiRedaction.device.pending";
    localStorage.setItem(devicePending, "false");
    const { alpha, machines } = await settingsOpen(world);
    try {
      await press("Privacy");
      await until(alpha, alpha.runtime, Session.Machine, (s) => s.store.status === "Loading");
      await vi.waitFor(() => expect(titled("Local PII redaction")?.querySelector('[aria-label="Locked"]')).toBeTruthy());
      expect(world.settings.localPii.toggles).toEqual([]);
    } finally {
      await drawn(() => held.resolve());
    }
    await until(alpha, alpha.runtime, Session.Machine, (s) => Session.currentSignIn(s) > 0);
    await until(alpha, machines, LocalPii.Machine, (s) => s.modelStatus === "PiiLoaded");
    expect(world.settings.localPii.toggles).toEqual([true]);
    expect(localStorage.getItem(devicePending)).toBe("false");
    expect(localStorage.getItem(ownerPiiPreference)).toBe("true");
  });

  it('keeps an owner change made during the startup read (spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model")', async () => {
    const world = { ...scene(), phone: true };
    const entered = Promise.withResolvers<void>();
    const release = Promise.withResolvers<void>();
    world.settings.localPii.beforeRead = () => { entered.resolve(); return release.promise; };
    const { alpha, machines } = await settingsOpen(world);
    try {
      await press("Privacy");
      await entered.promise;
      await tap("Local PII redaction");
      await until(alpha, machines, LocalPii.Machine, (s) => !s.enabled && s.modelStatus === "PiiUnloaded");
    } finally {
      delete world.settings.localPii.beforeRead;
      release.resolve();
    }
    await vi.waitFor(() => expect(world.settings.localPii.toggles).toEqual([false]));
    expect(world.settings.localPii.enabled).toBe(false);
  });

  it('replays only the latest unconfirmed owner choice on a new resident (spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model")', async () => {
    const world = { ...scene(), phone: true };
    const { alpha, machines } = await settingsOpen(world);
    const stop = () => alpha.runtime.runPromise(Effect.flatMap(Agent, (agent) => agent.life.stop(false)));
    const start = () => alpha.runtime.runPromise(Effect.flatMap(Agent, (agent) => agent.life.start("owner")));
    await press("Privacy");
    await until(alpha, machines, LocalPii.Machine, (s) => s.modelStatus === "PiiLoaded");
    await stop();
    await until(alpha, machines, LocalPii.Machine, (s) => !s.available);
    await tap("Local PII redaction");
    await until(alpha, machines, LocalPii.Machine, (s) => !s.enabled && !s.available);
    await vi.waitFor(() => expect(localStorage.getItem(ownerPiiPreference)).toBe("false"));
    world.settings.localPii.available = false;
    await start();
    await until(alpha, machines, LocalPii.Machine, (s) => !s.enabled && s.modelStatus === "PiiUnconfirmed");
    await tap("Local PII redaction");
    await until(alpha, machines, LocalPii.Machine, (s) => s.enabled && s.modelStatus === "PiiUnconfirmed");
    await stop();
    await until(alpha, machines, LocalPii.Machine, (s) => !s.available);
    world.settings.localPii.enabled = false;
    world.settings.localPii.available = true;
    await start();
    await until(alpha, machines, LocalPii.Machine, (s) => s.enabled && s.modelStatus === "PiiLoaded");
    expect(world.settings.localPii.toggles).toEqual([true, false, true, true]);
  });

  it('keeps an unconfirmed privacy change visible until the agent confirms it (spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model")', async () => {
    localStorage.setItem(ownerPiiPreference, "true");
    const world = { ...scene(), phone: true };
    world.settings.localPii.enabled = false;
    world.settings.localPii.available = false;
    const { alpha, machines } = await settingsOpen(world);
    await press("Privacy");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "Privacy");
    await until(alpha, machines, LocalPii.Machine, (s) => !s.enabled && s.modelStatus === "PiiUnconfirmed" && s.unloadCount === 0);
    expect(titled("Local PII redaction")?.textContent).toContain("Change unconfirmed");
    await tap("Local PII redaction");
    await until(alpha, machines, LocalPii.Machine, (s) => s.enabled && s.modelStatus === "PiiUnconfirmed" && s.loadCount === 0);
    world.settings.localPii.available = true;
    await tap("Local PII redaction");
    await until(alpha, machines, LocalPii.Machine, (s) => !s.enabled && s.modelStatus === "PiiUnloaded" && s.unloadCount === 1);
    expect(world.settings.localPii.toggles).toEqual([false, true, false]);
  });

  it('Enable or disable local PII redaction and load or unload its model from Settings › Privacy (spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model")', async () => {
    localStorage.setItem(ownerPiiPreference, "true");
    const world = { ...scene(), phone: true };
    world.settings.localPii.enabled = false;
    const otherOwner = "alpha.localPiiRedaction." + encodeURIComponent(JSON.stringify(["org-2", "user-1"]));
    localStorage.setItem(otherOwner, "true");
    localStorage.setItem(otherOwner + ".pending", "true");
    const { alpha, machines } = await settingsOpen(world);
    await press("Privacy");
    await until(alpha, machines, Pages.Machine, (s) => s.page === "Privacy");
    await until(alpha, machines, LocalPii.Machine, (s) => s.available && !s.enabled && s.modelStatus === "PiiUnloaded");
    expect(world.settings.localPii.toggles).toEqual([false]);
    expect(localStorage.getItem(ownerPiiPreference)).toBe("false");
    expect(titled("Local PII redaction")?.textContent).toContain("Local scanning off");
    expect(localStorage.getItem(otherOwner)).toBe("true");
    expect(localStorage.getItem(otherOwner + ".pending")).toBe("true");

    await tap("Local PII redaction");
    await until(alpha, machines, LocalPii.Machine, (s) => s.enabled && s.modelStatus === "PiiLoaded" && s.loadCount === 1);
    expect(world.settings.localPii.toggles).toEqual([false, true]);
    expect(localStorage.getItem(ownerPiiPreference)).toBe("true");
    expect(titled("Local PII redaction")?.textContent).toContain("Local protection ready");

    await tap("Local PII redaction");
    await until(alpha, machines, LocalPii.Machine, (s) => !s.enabled && s.modelStatus === "PiiUnloaded" && s.unloadCount === 2);
    expect(world.settings.localPii.toggles).toEqual([false, true, false]);
    expect(localStorage.getItem(ownerPiiPreference)).toBe("false");
    expect(titled("Local PII redaction")?.textContent).toContain("Local scanning off");

    await tap("Local PII redaction");
    await until(alpha, machines, LocalPii.Machine, (s) => s.enabled && s.modelStatus === "PiiLoaded" && s.loadCount === 2);
    expect(world.settings.localPii.toggles).toEqual([false, true, false, true]);
    expect(titled("Local PII redaction")?.textContent).toContain("Local protection ready");
  });

  it('Manage saved payment cards from Password manager while unlocked and clear metadata on lock (spec/app/settings/paymentCards.md, "Story: Manage saved payment cards from Password manager")', async () => {
    const { alpha, machines, world } = await settingsOpen();
    world.settings.paymentCards.push({
      id: "card-1", revision: 2, label: "Work Amex", brand: "Amex", last4: "1004",
      cardholderName: "Alpha Owner", expiryMonth: 9, expiryYear: 2028, billingZip: "94107", updatedAt: 1000,
    });
    await press("Privacy");
    await press("Password manager");
    await vi.waitFor(() => expect(titled("Unlock")).toBeDefined());
    expect(titled("Work Amex")).toBeUndefined();

    await tap("Unlock");
    await until(alpha, machines, PaymentCards.Machine, (s) => s.unlocked && s.front && !s.loading && s.rows.length === 1);
    await vi.waitFor(() => expect(titled("Work Amex")).toBeDefined());

    await tap("Work Amex");
    await vi.waitFor(() => expect(titled("Updated Visa")).toBeDefined());
    await press("Add card");
    await vi.waitFor(() => expect(titled("Personal Visa")).toBeDefined());
    expect(world.settings.paymentCardEdits).toEqual([{ entryId: "card-1", expectedRevision: 2 }, undefined]);

    const reviewRemoval = async () => {
      await drawn(() => button("Options for Personal Visa")?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })));
      const deleteItem = () => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((row) => row.textContent === "Delete card");
      await vi.waitFor(() => expect(deleteItem()).toBeDefined());
      await drawn(() => deleteItem()?.click());
      await vi.waitFor(() => expect(button("Delete")).toBeDefined());
    };
    await reviewRemoval();
    await seen(false);
    await until(alpha, machines, PaymentCards.Machine, (s) => !s.front && !s.unlocked && !s.rows.length && s.remove.tag === "NoCardRemoval");
    await seen(true);
    await vi.waitFor(() => expect(titled("Unlock")).toBeDefined());
    await tap("Unlock");
    await vi.waitFor(() => expect(titled("Personal Visa")).toBeDefined());
    expect(button("Delete")).toBeUndefined();
    await reviewRemoval();
    await press("Cancel");
    expect(world.settings.paymentCards.some(({ id }) => id === "card-new")).toBe(true);

    await reviewRemoval();
    await press("Delete");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Payment card deleted"));
    expect(world.settings.paymentCards.some(({ id }) => id === "card-new")).toBe(false);

    await tap("Lock");
    await until(alpha, machines, PaymentCards.Machine, (s) => !s.unlocked && s.rows.length === 0);
    expect(titled("Updated Visa")).toBeUndefined();
  });

  it(`Shows interactive Google Calendar sync in Settings > Privacy > Calendar without duplicating the static row or contradicting Connected status (spec/app/calendar/link.md, "Story: See whether my agent's Calendar reaches Google")`, async () => {
    const world = scene();
    world.inbox.google = {
      email: "owner@alpha.test",
      connection: "google-owner",
      capabilities: ["google.basic_identity", "google.calendar.read", "google.calendar.write"],
    };
    const { alpha } = await open(world, "settings/calendar-sync");
    await drawn(() => alpha.runtime.runPromise(Shell.use((s) => s.send({ type: "openView", view: "Settings" }))));
    await until(alpha, alpha.runtime, Pages.Machine, (s) => s.page === "Top");
    await press("Privacy");
    await press("Calendar");
    await until(alpha, alpha.runtime, Pages.Machine, (s) => s.page === "CalendarApp");

    await vi.waitFor(() => expect(document.querySelector('[data-settings-page="Calendar"]')?.textContent).toContain("Connected"));
    const calendarPage = document.querySelector('[data-settings-page="Calendar"]');
    expect(calendarPage?.querySelectorAll("button").length).toBeGreaterThan(0);
    expect([...(calendarPage?.querySelectorAll("button") ?? [])].some((btn) => btn.textContent?.startsWith("Google Calendar"))).toBe(false);
    expect(button("Link Google Calendar")).toBeUndefined();
    const checkSync = button("Check sync");
    expect(checkSync).toBeDefined();
    expect(checkSync?.className).toContain("bg-secondary");
  });

  // spec/app/settings/index.md, "Story: Find a setting and come back"; spec/app/settings/facts.md, "Story: See what the phone says"
  it("groups the Settings hub into Account & Agent, General & Privacy, and About & System with live status summaries", async () => {
    const world = { ...scene(), phone: true };
    world.settings.version = "2.4.0";
    const { alpha } = await settingsOpen(world);
    await until(alpha, alpha.runtime, Pages.Machine, (s) => s.page === "Top");

    const topPage = document.querySelector('[data-settings-page="Settings"]');
    const headings = [...(topPage?.querySelectorAll("h2") ?? [])].map((h) => h.textContent);
    expect(headings).toEqual(["Account & Agent", "General & Privacy", "About & System"]);

    await vi.waitFor(() => {
      expect(titled("General")?.textContent).toContain("Light theme");
      expect(titled("Privacy")?.textContent).toContain("Act without asking · 5 shares on");
      expect(titled("About")?.textContent).toContain("2.4.0");
    });

    await press("General");
    await until(alpha, alpha.runtime, Pages.Machine, (s) => s.page === "General");
    await press("Back to Settings");
    await until(alpha, alpha.runtime, Pages.Machine, (s) => s.page === "Top");
  });
});

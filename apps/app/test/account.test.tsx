// @vitest-environment happy-dom
// spec/app/account/index.md, "Story: Have the agent running"; spec/app/account/session.md, "Story: Hold the account signed in"; spec/app/account/signIn.md, "Story: Sign in with a code"; spec/app/account/provider.md, "Story: Use my own key"; spec/app/account/binding.md, "Story: Use Cloud AI only under the current sign-in and plan"; spec/app/account/plan.md, "Story: Know my plan"; spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/change.md, "Story: Change or cancel my plan"; spec/app/account/codes.md, "Story: Redeem a code"; spec/app/account/google.md, "Story: See my Google accounts"; spec/app/account/access.md, "Story: Decide what the agent may change in Google"; spec/app/account/outside.md, "Story: Keep the agent out of my account"; spec/app/account/records.md, "Story: Restart after a failure that kept records"
import { type Context, Effect, Layer, type ManagedRuntime, Stream } from "effect";
import * as KeyValueStore from "effect/persistence/KeyValueStore";
import { TestClock } from "effect/testing";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as Resident from "../gen/app__account.effect.vibe";
import * as Access from "../gen/app__account__access.effect.vibe";
import * as Billing from "../gen/app__account__billing.effect.vibe";
import * as Binding from "../gen/app__account__binding.effect.vibe";
import * as Change from "../gen/app__account__change.effect.vibe";
import * as Codes from "../gen/app__account__codes.effect.vibe";
import * as Google from "../gen/app__account__google.effect.vibe";
import * as Outside from "../gen/app__account__outside.effect.vibe";
import * as Plan from "../gen/app__account__plan.effect.vibe";
import * as Provider from "../gen/app__account__provider.effect.vibe";
import * as Records from "../gen/app__account__records.effect.vibe";
import * as Session from "../gen/app__account__session.effect.vibe";
import * as SignIn from "../gen/app__account__signIn.effect.vibe";
import * as Pages from "../gen/app__settings.effect.vibe";
import * as Shell from "../gen/app__shell.effect.vibe";
import * as Layers from "../gen/app__shell__layers.effect.vibe";
import * as UpdatePage from "../gen/app__update__page.effect.vibe";
import { AccountShelf } from "../src/account/bridge.vibe";
import { AccountStatus, accountPanelOverlay, accountRuntime } from "../src/account/index.tsx";
import { normalizePhoneNumber } from "../src/account/phone.ts";
import { accountLayer, accountProfile, openAccount, profileShelf } from "../src/account/profile.vibe";
import { AI_MODE_KEY, DEFAULT_LOCAL_MODEL_ID, LOCAL_MODEL_KEY, saveIosAgentHostConfig, saveIosPairedMacName } from "../src/platform/index.vibe";
import type { Platform } from "../src/platform/platform.vibe";
import type { Alpha, Resident as RootResident } from "../src/runtime/area.tsx";
import { rooted, together, untimed, whole } from "../src/runtime/index.vibe";
import { SignIn as StartupSignInView, useFirstRun } from "../src/startup/SignIn.tsx";
import { StartupSignIn, checkSignIn, signInClock, signInShelf, startupSignIn } from "../src/startup/signIn.vibe";
import { engagements } from "../src/update/activity.vibe";
import { closeAll, drawn, fill, press, seen, underAct } from "./alpha.tsx";
import { type AccountScene, accountPlatform, accountScene, makeSnapshot } from "./fakes/account.ts";

underAct();

const disposers: Array<() => Promise<void>> = [];

afterEach(async () => {
  for (const dispose of disposers.splice(0)) await dispose();
  await closeAll();
});

function LiveFirstRunSignIn({ alpha }: { readonly alpha: Alpha }) {
  const { read, flow } = useFirstRun(alpha, true);
  return <StartupSignInView alpha={alpha} read={read} state={flow} />;
}

async function bootStartupSignIn(platform: Layer.Layer<Platform | TestClock.TestClock>) {
  const startupLayer = Layer.provideMerge(
    startupSignIn(true),
    Layer.mergeAll(UpdatePage.machine(), engagements),
  );
  const startupRoot = rooted(Layer.provideMerge(whole(startupLayer), platform));
  await startupRoot.runtime.runPromise(Effect.flatMap(UpdatePage.Machine, (m) => m.send({
    type: "endUpdate",
    activation: 0,
    bridge: 0,
    ending: "Gone",
    resume: false,
    idle: true,
  })));
  await startupRoot.runtime.runPromise(checkSignIn);
  const startupAlpha: Alpha = {
    runtime: startupRoot.runtime as unknown as ManagedRuntime.ManagedRuntime<RootResident, unknown>,
    over: (layer) => startupRoot.over(layer as never),
    slot: () => null,
    back: () => Promise.resolve(undefined),
    taking: () => undefined,
    requiresSignIn: true,
    dispose: startupRoot.dispose,
  };
  const container = document.body.appendChild(document.createElement("div"));
  const reactRoot = createRoot(container);
  disposers.push(async () => {
    await drawn(() => reactRoot.unmount());
    container.remove();
    await startupRoot.dispose();
  });
  return { startupRoot, startupAlpha, container, reactRoot };
}

async function waitFor<I, S>(
  runtime: ManagedRuntime.ManagedRuntime<I, unknown>,
  key: Context.Key<I, { readonly changes: Stream.Stream<S> }>,
  predicate: (state: S) => boolean,
) {
  await drawn(() => runtime.runPromise(Effect.flatMap(key, (machine) => Stream.runHead(Stream.filter(machine.changes, predicate)))));
}

async function bootAccount(overrides: Partial<AccountScene> = {}) {
  const scene = accountScene(overrides);
  const platform = accountPlatform(scene);
  const minimalRoot = Layer.provideMerge(
    whole(together(Shell.machine(), Layers.machine(), Pages.machine(), accountProfile)),
    platform,
  );
  const root = rooted(minimalRoot);
  await root.runtime.runPromise(Effect.void);
  const alpha: Alpha = {
    runtime: root.runtime as unknown as ManagedRuntime.ManagedRuntime<RootResident, unknown>,
    over: (layer) => root.over(layer as never),
    slot: () => null,
    back: () => Promise.resolve(undefined),
    taking: () => undefined,
    requiresSignIn: false,
    dispose: root.dispose,
  };
  const OverlayScreen = accountPanelOverlay.open(alpha, "overlay");
  const container = document.body.appendChild(document.createElement("div"));
  const reactRoot = createRoot(container);
  await drawn(async () => {
    reactRoot.render(
      <>
        <AccountStatus alpha={alpha} />
        <OverlayScreen />
      </>,
    );
    await root.runtime.runPromise(Effect.void);
  });
  disposers.push(async () => {
    await drawn(() => reactRoot.unmount());
    container.remove();
    await root.dispose();
  });
  const runtime = accountRuntime(alpha);
  const advance = async (ms: number) => {
    scene.now += ms;
    await drawn(() => root.runtime.runPromise(TestClock.adjust(ms)));
  };
  return { alpha, scene, runtime, root, advance };
}

describe("Account", () => {
  it("normalizes typed phone numbers to E.164 without guessing other countries (spec/app/account/signIn.md, \"The phone writes a typed number in international form, and leaves a number already in that form as it is\")", () => {
    expect(normalizePhoneNumber(" (415) 555-0100 ")).toBe("+14155550100");
    expect(normalizePhoneNumber("1-415-555-0100")).toBe("+14155550100");
    expect(normalizePhoneNumber("0044 20 7946 0958")).toBe("+442079460958");
    expect(normalizePhoneNumber("+442079460958")).toBe("+442079460958");
    expect(normalizePhoneNumber(" ()- . ")).toBe("");
    expect(normalizePhoneNumber("442079460958")).toBe("442079460958");
    expect(normalizePhoneNumber("415-ABC-0100")).toBe("415ABC0100");
    for (const sample of [" (415) 555-0100 ", "0044 20 7946 0958", "+14155550100", "442079460958", "415-ABC-0100", ""]) {
      expect(normalizePhoneNumber(normalizePhoneNumber(sample))).toBe(normalizePhoneNumber(sample));
    }
  });

  it("signs in by email and E.164 phone OTP, enforces resend cooldown, and adopts Google tab return (spec/app/account/signIn.md, \"Story: Sign in with a code\")", async () => {
    const { scene, runtime, advance } = await bootAccount({ signedIn: false });
    await waitFor(runtime, Session.Machine, (s) => s.known && s.account === 0);

    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.sms && s.google);

    // spec/app/account/outside.md, "The agent starts nothing in the account, and a card only opens the owner's own screen"
    expect(Outside.acts("ByAgent")).toBe(false);
    expect(Outside.opens("ByAgent")).toBe(false);
    expect(SignIn.canBegin(SignIn.initial, "ByAgent")).toBe(false);

    // spec/app/account/signIn.md, "A text goes to the number in international form, an email to the address as typed, and the same number written another way waits its minute"
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "sendCode", method: "Phone", address: "(415) 555-0100", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code" && s.address === "+14155550100");
    expect(scene.sentPhones).toEqual(["+14155550100"]);

    const codeState = await runtime.runPromise(SignIn.Machine.use((m) => m.get()));
    expect(SignIn.canResend(codeState, scene.now, true)).toBe(false);
    await advance(61_000);
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "resend", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code" && s.attempt === 2 && s.work === "Resting");

    // spec/app/account/signIn.md, "The phone's answer hands the sign-in over, asks for a second check, counts a wrong code, or ends the attempt"
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "checkCode", code: "000000", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.trouble === "WrongCode" && s.wrong === 1);

    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "checkCode", code: "123456", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Closed" && s.ended === "HandedOver");
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.work === "Resting" && s.how === "Phone");
    await waitFor(runtime, Resident.Machine, (s) => s.phase === "Up" && !s.forSignIn);

    // spec/app/account/signIn.md, "Story: Sign in with Google"
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.google);
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "chooseGoogle", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Browser" && s.tab.open);
    scene.emitSignInSettled?.({ request: 99, attempt: 99, verdict: "signed-in-as", credentialId: "cred-google-2", google: "connected" });
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Closed" && s.ended === "HandedOver");
    await waitFor(runtime, Session.Machine, (s) => s.how === "Google" && s.work === "Resting");
  });

  it("keeps stored sign-in intact when Back interrupts a code or second-factor check (spec/app/account/signIn.md, \"Story: Change my mind\")", async () => {
    const { scene, runtime } = await bootAccount({ signedIn: true, nextCodeRequiresSecondFactor: "totp" });
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    const storedBefore = await runtime.runPromise(Session.Machine.use((m) => m.get()));

    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.readiness.status === "Loaded");
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "sendCode", method: "Email", address: "renew@alpha.test", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code");
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "checkCode", code: "123456", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Second" && s.factor === "Totp");

    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "cancel" })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.work === "Resting");

    const storedAfter = await runtime.runPromise(Session.Machine.use((m) => m.get()));
    expect(storedAfter.account).toBe(storedBefore.account);
    expect(storedAfter.signIn).toBe(storedBefore.signIn);
    expect(scene.signOutCalls).toBe(0);
    expect(scene.signInCancelledAttempts.length).toBeGreaterThan(0);
  });

  it("adopts an offline-completed sign-in on returning to the app and wipes bound state on sign-out (spec/app/account/session.md, \"Story: Keep my sign-in across a restart\")", async () => {
    const { scene, runtime } = await bootAccount({ signedIn: false });
    await waitFor(runtime, Session.Machine, (s) => s.known && s.account === 0);

    scene.signedIn = true;
    scene.userId = "user-offline";
    scene.credentialId = "cred-offline-1";
    await seen(false);
    await seen(true);
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.restored);
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Bound" && b.cloud);

    // spec/app/account/session.md, "Story: Sign out"
    await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "askSignOut" })));
    await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "confirmSignOut", busy: false, now: untimed })));
    await waitFor(runtime, Session.Machine, (s) => s.account === 0 && s.notice === "SignedOut" && s.work === "Resting");
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Unbound" && !b.cloud && b.signIn === 0);
    await waitFor(runtime, Google.Machine, (g) => g.links.length === 0);
    expect(scene.signOutCalls).toBe(1);
  });

  it("changes voice key without retyping Cerebras key and never switches to Cloud on key removal (spec/app/account/provider.md, \"Story: Use my own key\")", async () => {
    const { runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");

    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "openKeyForm", kind: "TextKey" })));
    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "enterKey", key: "csk-valid-key-1234" })));
    await waitFor(runtime, Provider.Machine, (p) => p.choice.showing && p.offer === "UseText");
    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "choose", busy: false, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Provider.Machine, (p) => p.mode === "OwnKey" && p.text && !p.voice && p.work === "Resting");
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Bound" && !b.cloud);

    // spec/app/account/provider.md, "A confirmed change to what the agent runs on waits for a reply in flight, then holds the agent; a voice key, or a text key saved beside Cloud, is used at once"
    const residentBefore = await runtime.runPromise(Resident.Machine.use((m) => m.get()));
    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "openKeyForm", kind: "VoiceKey" })));
    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "enterKey", key: "vk-voice-key-5678" })));
    await waitFor(runtime, Provider.Machine, (p) => p.choice.showing && p.offer === "UseVoice");
    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "choose", busy: false, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Provider.Machine, (p) => p.mode === "OwnKey" && p.text && p.voice && p.work === "Resting");
    const residentAfter = await runtime.runPromise(Resident.Machine.use((m) => m.get()));
    expect(residentAfter.halt).toBe(residentBefore.halt);

    // spec/app/account/provider.md, "A key the provider accepts is kept aside and offered with what it sends; one it refuses, or that could not be checked, changes nothing"
    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "openKeyForm", kind: "VoiceKey" })));
    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "enterKey", key: "bad-key" })));
    await waitFor(runtime, Provider.Machine, (p) => p.trouble === "KeyRefused" && p.voice && p.text);
    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "closeKeyForm" })));

    // spec/app/account/provider.md, "Removing a key leaves no provider chosen rather than switching to Cloud, removing the key in use waits for a reply in flight and holds the agent, and a removal the phone could not confirm keeps the key"
    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "removeKey", kind: "TextKey", busy: false, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Provider.Machine, (p) => p.mode === "Undecided" && !p.text && p.voice && p.work === "Resting");
  });

  it("honors the 7-day offline grace window and ends sign-in on Cloud 401 (spec/app/account/plan.md, \"Story: Know my plan\")", async () => {
    const { scene, runtime, advance } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member" && Plan.aiOn(p));

    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    scene.online = false;
    await runtime.runPromise(AccountShelf.use((s) => s.setOnline(false)));
    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "checkNow", signIn })));
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");

    await advance(31 * 86_400_000);
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Lapsed");

    scene.online = true;
    await runtime.runPromise(AccountShelf.use((s) => s.setOnline(true)));
    scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "plus_monthly", source: "subscription" });
    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "checkNow", signIn })));
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member" && p.kept.until > p.seen);

    const keptPlan = await runtime.runPromise(Plan.Machine.use((m) => m.get()));
    expect(keptPlan.kept.until - keptPlan.seen).toBe(Plan.graceWindow);

    scene.online = false;
    await runtime.runPromise(AccountShelf.use((s) => s.setOnline(false)));
    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "restart", signIn, now: untimed })));
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Grace" && Plan.aiOn(p));

    await advance(Plan.graceWindow + 10_000);
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Unavailable" && !Plan.aiOn(p));

    scene.online = true;
    await runtime.runPromise(AccountShelf.use((s) => s.setOnline(true)));
    scene.snapshotStatus = 401;
    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "checkNow", signIn })));
    await waitFor(runtime, Session.Machine, (s) => s.account === 0 && s.notice === "Ended");
  });

  const bootFreeAccount = async (startNow = 1_700_000_000_000) => {
    const booted = await bootAccount({
      now: startNow,
      signedIn: true,
      snapshot: makeSnapshot({ nowMs: startNow, planKey: "free", source: "free", balanceUsdMicros: 0 }),
    });
    await waitFor(booted.runtime, Session.Machine, (s) => s.account > 0);
    await waitFor(booted.runtime, Plan.Machine, (p) => p.standing === "Unfunded");
    return booted;
  };

  it("handles checkout, plan upgrade/cancel/keep quotes, gift redemption, and referrals (spec/app/account/billing.md, \"Story: Pay in the browser\")", async () => {
    const { scene, runtime } = await bootFreeAccount();
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));

    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "askOffers", signIn })));
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    const offersTicket = (await runtime.runPromise(Billing.Machine.use((m) => m.get()))).offers.ticket;
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "reviewPlan", tier: "Pro", ticket: offersTicket })));
    const reviewed = (await runtime.runPromise(Billing.Machine.use((m) => m.get()))).reviewNumber;

    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "choosePlan", tier: "Pro", reviewed, signIn, standing: "Unfunded", origin: "ByOwner", elsewhere: false, now: untimed })));
    await waitFor(runtime, Billing.Machine, (b) => b.visit.open && b.goal === "Subscribe");
    await vi.waitFor(() => expect(scene.openedExternalUrls.some((u) => u.includes("checkout.stripe.test"))).toBe(true));

    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "stopWaiting", now: untimed })));
    await waitFor(runtime, Billing.Machine, (b) => b.notice === "PlanActive" && !b.pending);
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member" && p.tier === "Pro");

    // spec/app/account/change.md, "Story: Change or cancel my plan"
    const memberPlan = await runtime.runPromise(Plan.Machine.use((m) => m.get()));
    await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "reviewChange", tier: "Plus", member: true, tierNow: "Pro", revision: memberPlan.revision, authorized: true, elsewhere: false })));
    await waitFor(runtime, Change.Machine, (c) => c.step === "Quoted" && c.change.showing);
    await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "confirmChange", now: untimed, authorized: true })));
    await waitFor(runtime, Change.Machine, (c) => c.notice === "ChangesAtRenewal" && c.step === "Idle");
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member" && p.tier === "Plus");

    const plusPlan = await runtime.runPromise(Plan.Machine.use((m) => m.get()));
    await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "askCancel", member: true, ending: false, elsewhere: false })));
    await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "cancelPlan", revision: plusPlan.revision, authorized: true })));
    await waitFor(runtime, Change.Machine, (c) => c.notice === "Ending");
    await waitFor(runtime, Plan.Machine, (p) => p.ending);

    const endingPlan = await runtime.runPromise(Plan.Machine.use((m) => m.get()));
    await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "keepPlan", member: true, ending: true, revision: endingPlan.revision, authorized: true, elsewhere: false })));
    await waitFor(runtime, Change.Machine, (c) => c.notice === "Continues");
    await waitFor(runtime, Plan.Machine, (p) => !p.ending);

    // spec/app/account/codes.md, "Story: Redeem a code"
    await runtime.runPromise(Codes.Machine.use((m) => m.send({ type: "redeem", code: "gift-50-abc", signIn, origin: "ByOwner", elsewhere: false })));
    await waitFor(runtime, Codes.Machine, (c) => c.notice === "Redeemed");

    // spec/app/account/codes.md, "Story: Share or apply a referral"
    await runtime.runPromise(Codes.Machine.use((m) => m.send({ type: "readReferral", signIn })));
    await waitFor(runtime, Codes.Machine, (c) => c.referral.status === "Loaded");
    const shelfSnap = runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot())));
    expect(shelfSnap.referral?.code).toBe("ALPHA-REF");

    await runtime.runPromise(Codes.Machine.use((m) => m.send({ type: "applyReferral", code: "FRIEND-2026", signIn, origin: "ByOwner", elsewhere: false })));
    await waitFor(runtime, Codes.Machine, (c) => c.notice === "ReferralApplied");
  });

  it("manages connected Google accounts, narrowing notices, disconnect sync pause, and agent write toggles (spec/app/account/google.md, \"Story: See my Google accounts\")", async () => {
    const { scene, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 1);
    await waitFor(runtime, Access.Machine, (a) => a.read.status === "Loaded");
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const firstLink = (await runtime.runPromise(Google.Machine.use((m) => m.get()))).links[0];
    const firstId = firstLink.id;

    // spec/app/account/access.md, "Story: Decide what the agent may change in Google"
    scene.agentConsentCalls.length = 0;
    await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which: "MailChanges", on: true, origin: "ByOwner" })));
    await waitFor(runtime, Access.Machine, (a) => Access.shown(a).mail && !Access.shown(a).calendar && !a.saving);
    await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which: "CalendarEdits", on: true, origin: "ByOwner" })));
    await waitFor(runtime, Access.Machine, (a) => Access.shown(a).mail && Access.shown(a).calendar && !a.saving);
    expect(scene.agentConsentCalls).toEqual([
      { gmailChanges: true, calendarEdits: false },
      { gmailChanges: true, calendarEdits: true },
    ]);

    // spec/app/account/google.md, "Story: Connect a Google account"
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: true, modify: false, send: false, signIn, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Google.Machine, (g) => g.tab.open);
    expect(scene.openedExternalUrls.some((u) => u.startsWith("https://accounts.google.com/o/oauth2/v2/auth"))).toBe(true);
    const existingGoogle = scene.googleAccounts[0];
    scene.googleAccounts = [{ ...existingGoogle, grantedCapabilities: ["google.basic_identity", "google.gmail.triage"] }];
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "stopWaiting" })));
    await waitFor(runtime, Google.Machine, (g) => g.note === "Narrowed" && !Google.maySend(g, firstId));

    // spec/app/account/google.md, "Story: Disconnect a Google account"
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "askDisconnect", account: firstId })));
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "confirmDisconnect" })));
    await waitFor(runtime, Google.Machine, (g) => g.note === "Disconnected" && g.links.length === 0);
    expect(scene.disconnectedGrantIds).toEqual(["conn-1"]);
    const shelfAfter = runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot())));
    expect(shelfAfter.pausedSyncAccounts).toContain(firstId);
    expect(shelfAfter.forgottenMailAccounts).toContain(firstId);
  });

  it("reauthenticates and opens Google consent when Connect Google requires a fresh phone session (spec/app/account/google.md, \"Story: Connect a Google account\")", async () => {
    const { scene, runtime } = await bootAccount({
      signedIn: true,
      googleAccounts: [],
      googleConnectReauthRequired: true,
      googleReauthOutcome: "confirmed",
    });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 0);
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));

    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: true, signIn, origin: "ByOwner", now: untimed })));
    await vi.waitFor(() => {
      expect(scene.googleReauthCalls).toEqual([{ method: "google" }]);
      expect(scene.openedExternalUrls).toEqual(["https://accounts.google.com/o/oauth2/v2/auth?state=alpha-account-test"]);
    });
    expect((await runtime.runPromise(Google.Machine.use((m) => m.get()))).tab.open).toBe(true);

    scene.googleAccounts = [{
      connected: true,
      identity: { email: "owner@gmail.com" },
      grantedCapabilities: ["google.basic_identity", "google.gmail.triage", "google.gmail.mailbox", "google.gmail.manage", "google.gmail.send", "google.calendar.read", "google.calendar.write"],
      connectionId: "conn-new",
      linkedAt: "2026-11-28T00:00:00Z",
    }];
    await seen(false);
    await seen(true);
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 1);
  });

  it("closes the waiting banner and reports failure or denial when Google connect cannot open or reauth is cancelled (spec/app/account/google.md, \"Story: Connect a Google account\")", async () => {
    const { scene, runtime } = await bootAccount({
      signedIn: true,
      googleAccounts: [],
      googleConnectReauthRequired: true,
      googleReauthOutcome: "cancelled",
    });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded");
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));

    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: true, signIn, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Google.Machine, (g) => !g.tab.open && g.note === "Denied" && g.list.status === "Loaded");
    expect(scene.openedExternalUrls).toEqual([]);

    scene.googleConnectReauthRequired = false;
    scene.googleConnectStatus = 503;
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: true, signIn, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Google.Machine, (g) => !g.tab.open && g.note === "Failed" && g.list.status === "Loaded");
    expect(scene.openedExternalUrls).toEqual([]);

    scene.googleConnectStatus = 200;
    scene.googleConnectAuthUrl = "https://evil.example/oauth";
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: true, signIn, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Google.Machine, (g) => !g.tab.open && g.note === "Failed" && g.list.status === "Loaded");
    expect(scene.openedExternalUrls).toEqual([]);

    scene.googleConnectAuthUrl = "https://accounts.google.com/o/oauth2/v2/auth?state=alpha-account-test";
    scene.openExternalFails = true;
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: true, signIn, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Google.Machine, (g) => !g.tab.open && g.note === "Failed" && g.list.status === "Loaded");
    expect(scene.openedExternalUrls).toEqual([]);
  });

  it("confirms via email code in Account Google view when Google reauth is unavailable (spec/app/account/google.md, \"Story: Connect a Google account\")", async () => {
    const { alpha, scene, runtime } = await bootAccount({
      signedIn: true,
      googleAccounts: [],
      methods: { email: true, sms: false, google: false },
      googleConnectReauthRequired: true,
    });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded");
    await drawn(() => alpha.runtime.runPromise(openAccount()));
    await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));

    const googleTab = [...document.querySelectorAll<HTMLElement>('[role="tab"]')].find((el) => el.textContent === "Google");
    expect(googleTab).toBeDefined();
    await drawn(() => {
      googleTab?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
      googleTab?.click();
    });
    await vi.waitFor(() => expect(document.body.textContent).toContain("Connect Google"));

    await press("Connect Google");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Confirm it’s you"));
    expect(scene.googleReauthCalls).toEqual([{ method: "email", email: "owner@alpha.test" }]);
    expect(scene.openedExternalUrls).toEqual([]);

    await press("Not now");
    await waitFor(runtime, Google.Machine, (g) => !g.tab.open && g.note === "Denied" && g.list.status === "Loaded");
    expect(scene.signInCancelledAttempts.length).toBeGreaterThan(0);

    await press("Connect Google");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Confirm it’s you"));
    await fill("Confirmation code", "000000");
    await press("Verify code");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Check the code and try again."));
    expect(scene.openedExternalUrls).toEqual([]);

    await fill("Confirmation code", "123456");
    await press("Verify code");
    await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual(["https://accounts.google.com/o/oauth2/v2/auth?state=alpha-account-test"]));
    expect(document.body.textContent).toContain("Finish connecting Google in your browser");
  });

  it("reviews and archives kept records after an agent storage failure and renders Account sheet UI (spec/app/account/records.md, \"Story: Restart after a failure that kept records\")", async () => {
    const { alpha, scene, runtime } = await bootAccount({
      signedIn: true,
      agentState: "failed",
      agentFailure: "storage",
      retainedRecords: 3,
      archivedRecords: 3,
    });
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Review");
    await waitFor(runtime, Records.Machine, (r) => r.showing && r.review.status === "Loaded" && r.kept === 3);

    const rec = await runtime.runPromise(Records.Machine.use((m) => m.get()));
    await runtime.runPromise(Records.Machine.use((m) => m.send({ type: "archive", review: rec.review.ticket, reviewing: true, held: false })));
    await waitFor(runtime, Records.Machine, (r) => r.attempt.outcome === "Confirmed" && !r.showing);
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    expect(scene.agentState).toBe("running");

    // spec/app/account/index.md, "Story: Have the agent running"
    await drawn(() => alpha.runtime.runPromise(openAccount()));
    await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));
    expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Account");
    expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Alpha Cloud session");
    await press("Close Account");
    await waitFor(alpha.runtime, Layers.Machine, (l) => !Layers.listed(l, accountLayer));
  });

  it("admits zero-sign-in local AI mode on startup, persists across restart, and stays safe on cold async runtimes (spec/app/account/provider.md, \"Story: See where my requests go\")", async () => {
    const storeMap = new Map<string, string>();
    const persistedStore = Layer.succeed(
      KeyValueStore.KeyValueStore,
      KeyValueStore.makeStringOnly({
        get: (key) => Effect.succeed(storeMap.get(key)),
        set: (key, value) => Effect.sync(() => { storeMap.set(key, value); }),
        remove: (key) => Effect.sync(() => { storeMap.delete(key); }),
        clear: Effect.sync(() => { storeMap.clear(); }),
        size: Effect.sync(() => storeMap.size),
        keys: Effect.sync(() => [...storeMap.keys()]),
      }),
    );
    const scene = accountScene({ signedIn: false });
    const platform = Layer.mergeAll(accountPlatform(scene), persistedStore);
    const { startupRoot, startupAlpha, container, reactRoot } = await bootStartupSignIn(platform);
    const initialRead = await startupRoot.runtime.runPromise(Effect.map(signInShelf, (s) => s.snapshot()));
    const initialSignInState = await startupRoot.runtime.runPromise(SignIn.Machine.use((m) => m.get()));
    expect(initialRead.stage).toBe("Required");

    await drawn(async () => {
      reactRoot.render(
        <StartupSignInView alpha={startupAlpha} read={initialRead} state={initialSignInState} />,
      );
      await startupRoot.runtime.runPromise(Effect.void);
    });

    expect(container.textContent).toContain("Use On-Device AI (No Sign-In)");
    const localBtn = Array.from(container.querySelectorAll("button")).find((btn) => btn.textContent?.includes("Use On-Device AI"));
    expect(localBtn).toBeDefined();
    await drawn(async () => {
      localBtn?.click();
      await vi.waitFor(async () => {
        const after = await startupRoot.runtime.runPromise(Effect.map(signInShelf, (s) => s.snapshot()));
        expect(after.stage).toBe("Admitted");
        expect(after.accountConfirmed).toBe(false);
      });
    });
    expect(storeMap.get(AI_MODE_KEY)).toBe("local");
    expect(storeMap.get(LOCAL_MODEL_KEY)).toBe(DEFAULT_LOCAL_MODEL_ID);

    const { startupRoot: restartedRoot } = await bootStartupSignIn(platform);
    const restartedRead = await restartedRoot.runtime.runPromise(Effect.map(signInShelf, (s) => s.snapshot()));
    expect(restartedRead.stage).toBe("Admitted");
    expect(restartedRead.accountConfirmed).toBe(false);

    const coldRoot = rooted(Layer.provideMerge(
      whole(together(Layer.effectDiscard(Effect.promise(() => Promise.resolve())), accountProfile)),
      platform,
    ));
    disposers.push(() => coldRoot.dispose());
    const coldAlpha: Alpha = {
      runtime: coldRoot.runtime as unknown as ManagedRuntime.ManagedRuntime<RootResident, unknown>,
      over: (layer) => coldRoot.over(layer as never),
      slot: () => null,
      back: () => Promise.resolve(undefined),
      taking: () => undefined,
      requiresSignIn: false,
      dispose: coldRoot.dispose,
    };
    const coldHost = document.body.appendChild(document.createElement("div"));
    const coldReactRoot = createRoot(coldHost);
    disposers.push(async () => {
      await drawn(() => coldReactRoot.unmount());
      coldHost.remove();
    });
    await drawn(async () => {
      coldReactRoot.render(<AccountStatus alpha={coldAlpha} />);
      await coldRoot.runtime.runPromise(Effect.map(profileShelf, (shelf) => { shelf.publish({ tag: "SignInRequired" }); }));
    });
    await vi.waitFor(() => expect(coldHost.textContent).toContain("On-device AI"));
  });

  it("counts down first-run sign-in resend from 60s in milliseconds, unlocks resend after 60s, and expires verification after 10 minutes (spec/app/account/signIn.md, \"Story: Sign in with a code\")", async () => {
    const startNow = 1_700_000_000_000;
    const scene = accountScene({ now: startNow, signedIn: false });
    const { startupRoot, startupAlpha, container, reactRoot } = await bootStartupSignIn(accountPlatform(scene));
    const advance = async (ms: number) => {
      scene.now += ms;
      await drawn(() => startupRoot.runtime.runPromise(TestClock.adjust(ms)));
    };

    await drawn(async () => {
      reactRoot.render(<LiveFirstRunSignIn alpha={startupAlpha} />);
      await startupRoot.runtime.runPromise(Effect.void);
    });

    let sent = false;
    await drawn(async () => {
      sent = await startupRoot.runtime.runPromise(StartupSignIn.use((s) => s.send("email", "owner@alpha.test")));
    });
    expect(sent).toBe(true);
    const afterSend = await startupRoot.runtime.runPromise(SignIn.Machine.use((m) => m.get()));
    expect(afterSend.step).toBe("Code");
    expect(afterSend.resendAt).toBe(startNow + 60_000);
    expect(afterSend.expiresAt).toBe(startNow + 600_000);

    const findResendButton = () => Array.from(container.querySelectorAll("button")).find((btn) => btn.textContent?.startsWith("Resend"));
    const findVerifyButton = () => Array.from(container.querySelectorAll("button")).find((btn) => btn.textContent === "Verify");
    await vi.waitFor(async () => {
      const ticked = await startupRoot.runtime.runPromise(Effect.map(signInClock, (s) => s.snapshot()));
      expect(ticked).toBe(startNow);
      const btn = findResendButton();
      expect(btn?.textContent).toBe("Resend · 60s");
      expect(btn?.disabled).toBe(true);
      expect(findVerifyButton()?.disabled).toBe(false);
    });
    await drawn(() => startupRoot.runtime.runPromise(Effect.repeat(Effect.yieldNow, { times: 5 })));

    await advance(15_000);
    await vi.waitFor(() => {
      const btn = findResendButton();
      expect(btn?.textContent).toBe("Resend · 45s");
      expect(btn?.disabled).toBe(true);
    });
    expect(await startupRoot.runtime.runPromise(StartupSignIn.use((s) => s.resend()))).toBe(false);

    await advance(45_000);
    await vi.waitFor(() => {
      const btn = findResendButton();
      expect(btn?.textContent).toBe("Resend");
      expect(btn?.disabled).toBe(false);
    });

    let resent = false;
    await drawn(async () => {
      resent = await startupRoot.runtime.runPromise(StartupSignIn.use((s) => s.resend()));
    });
    expect(resent).toBe(true);
    const afterResend = await startupRoot.runtime.runPromise(SignIn.Machine.use((m) => m.get()));
    expect(afterResend.attempt).toBe(2);
    expect(afterResend.resendAt).toBe(startNow + 120_000);
    await vi.waitFor(() => {
      expect(findResendButton()?.textContent).toBe("Resend · 60s");
    });
    await drawn(() => startupRoot.runtime.runPromise(Effect.repeat(Effect.yieldNow, { times: 5 })));

    await advance(600_000);
    await vi.waitFor(() => {
      expect(findVerifyButton()?.disabled).toBe(true);
    });
    expect(await startupRoot.runtime.runPromise(StartupSignIn.use((s) => s.verify("123456")))).toBe(false);
  });

  it("exposes 3-way AI mode switcher, Gemma 4 catalog, and Billing review-to-Stripe checkout inside AccountPanel (spec/app/account/billing.md, \"Story: Pay in the browser\")", async () => {
    const { alpha, scene, runtime } = await bootFreeAccount();

    await drawn(() => alpha.runtime.runPromise(openAccount()));
    await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));

    const aiTab = Array.from(document.querySelectorAll('[role="tab"]')).find((el) => el.textContent === "AI") as HTMLElement | undefined;
    expect(aiTab).toBeDefined();
    await drawn(() => {
      aiTab?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
      aiTab?.click();
    });
    expect(document.body.textContent).toContain("On-Device (No Sign-In)");
    expect(document.body.textContent).toContain("On-Device Chat Models");
    expect(document.body.textContent).toContain("On-Device Embeddings");
    expect(document.body.textContent).toContain("Gemma 4 E2B IT (Q4_0)");
    expect(document.body.textContent).toContain("Qwen 3.5 4B (Q4_K_M)");
    expect(document.body.textContent).toContain("Gemma 4 E4B IT (UD-Q2_K_XL)");
    expect(document.body.textContent).toContain("BGE Small EN v1.5 (F16)");
    expect(document.body.textContent).toContain("384-d");
    expect(document.body.textContent).toContain("Photo Graph and Memory Graph");

    const localModeBtn = Array.from(document.querySelectorAll("button")).find((btn) => btn.textContent === "On-Device (No Sign-In)");
    await drawn(async () => {
      localModeBtn?.click();
      await vi.waitFor(() => expect(runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).aiMode).toBe("local"));
    });

    const billingTab = Array.from(document.querySelectorAll('[role="tab"]')).find((el) => el.textContent === "Billing") as HTMLElement | undefined;
    expect(billingTab).toBeDefined();
    await drawn(() => {
      billingTab?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
      billingTab?.click();
    });
    expect(document.body.textContent).toContain("On-device AI");
    expect(document.body.textContent).not.toContain("No active plan (AI off)");

    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    const subscribeBtn = Array.from(document.querySelectorAll("button")).find((btn) => btn.textContent === "Subscribe");
    expect(subscribeBtn).toBeDefined();
    expect(subscribeBtn?.disabled).toBe(false);
    await drawn(async () => {
      subscribeBtn?.click();
      await waitFor(runtime, Billing.Machine, (b) => b.review.tag === "PurchaseReview");
    });
    const continueStripeBtn = Array.from(document.querySelectorAll("button")).find((btn) => btn.textContent === "Continue to Stripe");
    expect(continueStripeBtn).toBeDefined();
    await drawn(async () => {
      continueStripeBtn?.click();
      await vi.waitFor(() => expect(scene.openedExternalUrls.some((u) => u.includes("checkout.stripe.test"))).toBe(true));
    });
  });

  it("renders the redesigned iOS On-Device control center, lands directly on AI, hides dead AOSP cards, and updates AccountStatus across Apple Intelligence and Metal GGUF states (spec/app/account/provider.md, \"Story: See where my requests go\")", async () => {
    const attachIosLocalLlm = (options: {
      readonly activeModelId: string | null;
      readonly activeEmbeddingModelId: string | null;
    }): { readonly detach: () => void; readonly unloadCalls: Array<Record<string, unknown>> } => {
      const cap = (globalThis as {
        Capacitor?: {
          __alphaIOS?: boolean;
          PluginHeaders?: { name: string; methods: { name: string; rtype?: string }[] }[];
          nativePromise?: (plugin: string, method: string, args: unknown) => Promise<unknown>;
          nativeCallback?: (plugin: string, method: string, args: { eventName?: string; callbackId?: string }, hear?: (data: unknown) => void) => string;
        };
      }).Capacitor!;
      const prevAlphaIos = cap.__alphaIOS;
      const prevHeaders = cap.PluginHeaders;
      const prevPromise = cap.nativePromise;
      const prevCallback = cap.nativeCallback;

      let currentActiveModelId = options.activeModelId;
      const unloadCalls: Array<Record<string, unknown>> = [];

      const buildCatalog = () => ({
        models: [
          {
            id: "gemma-4-e2b-it-q4",
            name: "Gemma 4 E2B IT (Q4_0)",
            family: "gemma4",
            role: "chat",
            sizeBytes: 2_841_481_184,
            minRamBytes: 6_144 * 1024 * 1024,
            eligible: true,
            state: currentActiveModelId === "gemma-4-e2b-it-q4" ? "active" : "not_downloaded",
            downloadedBytes: currentActiveModelId === "gemma-4-e2b-it-q4" ? 2_841_481_184 : 0,
            active: currentActiveModelId === "gemma-4-e2b-it-q4",
            recommended: true,
            description: "Gemma 4 E2B chat model.",
          },
          {
            id: "qwen3.5-4b-q4",
            name: "Qwen 3.5 4B (Q4_K_M)",
            family: "qwen35",
            role: "chat",
            sizeBytes: 2_740_937_888,
            minRamBytes: 6_144 * 1024 * 1024,
            eligible: true,
            state: currentActiveModelId === "qwen3.5-4b-q4" ? "active" : "not_downloaded",
            downloadedBytes: currentActiveModelId === "qwen3.5-4b-q4" ? 2_740_937_888 : 0,
            active: currentActiveModelId === "qwen3.5-4b-q4",
            recommended: false,
            description: "Qwen 3.5 4B chat model.",
          },
          {
            id: "bge-small-en-v1.5-f16",
            name: "BGE Small EN v1.5 (F16)",
            family: "bge",
            role: "embedding",
            sizeBytes: 67_308_128,
            minRamBytes: 1_024 * 1024 * 1024,
            eligible: true,
            state: options.activeEmbeddingModelId === "bge-small-en-v1.5-f16" ? "active" : "not_downloaded",
            downloadedBytes: options.activeEmbeddingModelId === "bge-small-en-v1.5-f16" ? 67_308_128 : 0,
            active: options.activeEmbeddingModelId === "bge-small-en-v1.5-f16",
            description: "384-d embeddings.",
          },
        ],
        deviceRamBytes: 8 * 1024 * 1024 * 1024,
        freeDiskBytes: 32 * 1024 * 1024 * 1024,
        engineAvailable: true,
        activeModelId: currentActiveModelId,
        activeEmbeddingModelId: options.activeEmbeddingModelId,
      });
      const buildStatus = () => ({
        engineAvailable: true,
        activeModelId: currentActiveModelId,
        activeEmbeddingModelId: options.activeEmbeddingModelId,
        state: currentActiveModelId ? "ready" : "idle",
        loadingProgress: currentActiveModelId ? 1 : 0,
        error: null,
      });

      cap.__alphaIOS = true;
      cap.PluginHeaders = [
        ...(prevHeaders ?? []).filter((header) => header.name !== "ElizaLocalLlm"),
        {
          name: "ElizaLocalLlm",
          methods: [
            { name: "getCatalog", rtype: "promise" },
            { name: "getStatus", rtype: "promise" },
            { name: "downloadModel", rtype: "promise" },
            { name: "cancelDownload", rtype: "promise" },
            { name: "activateModel", rtype: "promise" },
            { name: "unloadModel", rtype: "promise" },
            { name: "unloadEmbedding", rtype: "promise" },
            { name: "deleteModel", rtype: "promise" },
            { name: "addListener" },
            { name: "removeListener" },
          ],
        },
      ];
      cap.nativePromise = (pluginName, method, args) => {
        if (pluginName === "ElizaLocalLlm") {
          if (method === "getCatalog") return Promise.resolve(buildCatalog());
          if (method === "getStatus") return Promise.resolve(buildStatus());
          if (method === "unloadModel") {
            unloadCalls.push((typeof args === "object" && args !== null ? args : {}) as Record<string, unknown>);
            currentActiveModelId = null;
            return Promise.resolve({ ok: true });
          }
          return Promise.resolve({ ok: true });
        }
        return prevPromise ? prevPromise(pluginName, method, args) : Promise.reject(new Error(`${pluginName}.${method} unimplemented`));
      };
      cap.nativeCallback = (pluginName, method, args, hear) => {
        if (pluginName === "ElizaLocalLlm") return "ios-local-llm-listener";
        return prevCallback ? prevCallback(pluginName, method, args, hear) : "";
      };

      const detach = () => {
        if (prevAlphaIos === undefined) delete cap.__alphaIOS;
        else cap.__alphaIOS = prevAlphaIos;
        if (prevHeaders === undefined) delete cap.PluginHeaders;
        else cap.PluginHeaders = prevHeaders;
        if (prevPromise === undefined) delete cap.nativePromise;
        else cap.nativePromise = prevPromise;
        if (prevCallback === undefined) delete cap.nativeCallback;
        else cap.nativeCallback = prevCallback;
      };
      return { detach, unloadCalls };
    };

    saveIosAgentHostConfig({ mode: "on-device", remoteUrl: "", hasToken: false });
    saveIosPairedMacName("");

    {
      const { alpha } = await bootAccount({ signedIn: false });
      const { detach } = attachIosLocalLlm({ activeModelId: null, activeEmbeddingModelId: null });
      const statusHost = document.body.appendChild(document.createElement("div"));
      const statusRoot = createRoot(statusHost);
      try {
        await drawn(() => {
          statusRoot.render(<AccountStatus alpha={alpha} />);
        });
        await drawn(() => alpha.runtime.runPromise(openAccount()));
        await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));

        const tabLabels = Array.from(document.querySelectorAll('[role="tab"]')).map((el) => el.textContent);
        expect(tabLabels).toEqual(["AI", "Account", "Billing", "Google"]);

        await vi.waitFor(() => {
          expect(statusHost.textContent).toContain("Apple Intelligence");
          const banner = document.querySelector('[data-testid="ios-active-engine-banner"]');
          expect(banner?.textContent).toContain("Apple Intelligence · Built-in");
          expect(document.querySelector('[data-testid="ios-model-apple-intelligence"]')?.textContent).toContain("Built-in · 0 MB · Fast");
          expect(document.querySelector('[data-testid="ios-model-apple-intelligence"]')?.textContent).toContain("Active");
          expect(document.querySelector('[data-testid="ios-model-gemma-4-e2b-it-q4"]')?.textContent).toContain("2.65 GB · Recommended");
          expect(document.querySelector('[data-testid="ios-model-qwen3.5-4b-q4"]')?.textContent).toContain("2.55 GB · Best tools");
          expect(document.querySelector('[data-testid="ios-embed-bge-small-en-v1.5-f16"]')?.textContent).toContain("Better offline photo & chat search");
        });

        const pageText = document.body.textContent ?? "";
        expect(pageText).not.toContain("On-Device (No Sign-In)");
        expect(pageText).not.toContain("Saved keys");
        expect(pageText).not.toContain("Cerebras text key");
        expect(pageText).not.toContain("Unified ElizaOS Agent (iOS)");
        expect(pageText).not.toContain("Inspect runtime");
        expect(pageText).not.toContain("TEXT_SMALL & TEXT_LARGE");
      } finally {
        await drawn(() => statusRoot.unmount());
        statusHost.remove();
        detach();
        for (const dispose of disposers.splice(0)) await dispose();
      }
    }

    {
      const { alpha } = await bootAccount({ signedIn: false });
      const { detach, unloadCalls } = attachIosLocalLlm({
        activeModelId: "qwen3.5-4b-q4",
        activeEmbeddingModelId: "bge-small-en-v1.5-f16",
      });
      const statusHost = document.body.appendChild(document.createElement("div"));
      const statusRoot = createRoot(statusHost);
      try {
        await drawn(() => {
          statusRoot.render(<AccountStatus alpha={alpha} />);
        });
        await drawn(() => alpha.runtime.runPromise(openAccount()));
        await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));

        await vi.waitFor(() => {
          expect(statusHost.textContent).toContain("Qwen 3.5 4B");
          const banner = document.querySelector('[data-testid="ios-active-engine-banner"]');
          expect(banner?.textContent).toContain("Qwen 3.5 4B · Local Metal");
          expect(document.querySelector('[data-testid="ios-embed-bge-small-en-v1.5-f16"]')?.textContent).toContain("Active · 384-d vectors");
        });

        const appleRow = document.querySelector('[data-testid="ios-model-apple-intelligence"]') as HTMLElement;
        const useAppleBtn = Array.from(appleRow.querySelectorAll("button")).find((btn) => btn.textContent === "Use");
        expect(useAppleBtn).toBeDefined();
        await drawn(() => { useAppleBtn?.click(); });
        await vi.waitFor(() => {
          expect(unloadCalls).toHaveLength(1);
          expect(document.querySelector('[data-testid="ios-active-engine-banner"]')?.textContent).toContain("Apple Intelligence · Built-in");
          expect(statusHost.textContent).toContain("Apple Intelligence");
        });
      } finally {
        await drawn(() => statusRoot.unmount());
        statusHost.remove();
        detach();
        for (const dispose of disposers.splice(0)) await dispose();
      }
    }

    {
      const { alpha } = await bootAccount({ signedIn: false });
      const { detach } = attachIosLocalLlm({
        activeModelId: "gemma-4-e2b-it-q4",
        activeEmbeddingModelId: null,
      });
      const statusHost = document.body.appendChild(document.createElement("div"));
      const statusRoot = createRoot(statusHost);
      try {
        await drawn(() => {
          statusRoot.render(<AccountStatus alpha={alpha} />);
        });
        await drawn(() => alpha.runtime.runPromise(openAccount()));
        await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));

        await vi.waitFor(() => {
          expect(document.querySelector('[data-testid="ios-active-engine-banner"]')?.textContent).toContain("Gemma 4 E2B · Local Metal");
          expect(statusHost.textContent).toContain("Gemma 4 E2B");
        });
      } finally {
        await drawn(() => statusRoot.unmount());
        statusHost.remove();
        detach();
        for (const dispose of disposers.splice(0)) await dispose();
      }
    }
  });

  it("switches cleanly across iOS API Key, Mac, Cloud modes and collapsible Cartesia Voice without exposing raw URLs, UUIDs, or writing keys to localStorage (spec/app/account/provider.md, \"Story: Use my own key\")", async () => {
    saveIosAgentHostConfig({ mode: "on-device", remoteUrl: "", hasToken: false });
    saveIosPairedMacName("");

    const { alpha } = await bootAccount({ signedIn: false });

    const cap = (globalThis as {
      Capacitor?: {
        __alphaIOS?: boolean;
        PluginHeaders?: { name: string; methods: { name: string; rtype?: string }[] }[];
        nativePromise?: (plugin: string, method: string, args: unknown) => Promise<unknown>;
        nativeCallback?: (plugin: string, method: string, args: { eventName?: string; callbackId?: string }, hear?: (data: unknown) => void) => string;
      };
    }).Capacitor!;
    const prevAlphaIos = cap.__alphaIOS;
    const prevHeaders = cap.PluginHeaders;
    const prevPromise = cap.nativePromise;
    const prevCallback = cap.nativeCallback;

    let llmConfig = {
      enabled: false,
      configured: false,
      provider: "cerebras" as "cerebras" | "openai" | "openrouter" | "anthropic" | "custom",
      baseUrl: "https://api.cerebras.ai/v1",
      model: "qwen-3.8-27b",
      maskedKey: "",
    };
    let voiceConfig = {
      enabled: false,
      configured: false,
      provider: "apple" as "cartesia" | "apple",
      modelId: "sonic-3.5",
      voiceId: "db6b0ed5-d5d3-463d-ae85-518a07d3c2b4",
      maskedKey: "",
    };
    const savedLlmPayloads: Array<Record<string, unknown>> = [];
    const testedLlmPayloads: Array<Record<string, unknown>> = [];
    const savedVoicePayloads: Array<Record<string, unknown>> = [];

    cap.__alphaIOS = true;
    cap.PluginHeaders = [
      ...(prevHeaders ?? []).filter((header) => !["ElizaLocalLlm", "ElizaDirectLlm", "ElizaDirectVoice", "ElizaQrScanner"].includes(header.name)),
      {
        name: "ElizaLocalLlm",
        methods: [
          { name: "getCatalog", rtype: "promise" },
          { name: "getStatus", rtype: "promise" },
          { name: "addListener" },
          { name: "removeListener" },
        ],
      },
      {
        name: "ElizaDirectLlm",
        methods: [
          { name: "getConfig", rtype: "promise" },
          { name: "saveConfig", rtype: "promise" },
          { name: "clearConfig", rtype: "promise" },
          { name: "testConnection", rtype: "promise" },
        ],
      },
      {
        name: "ElizaDirectVoice",
        methods: [
          { name: "getVoiceConfig", rtype: "promise" },
          { name: "saveVoiceConfig", rtype: "promise" },
        ],
      },
      {
        name: "ElizaQrScanner",
        methods: [
          { name: "isAvailable", rtype: "promise" },
          { name: "scan", rtype: "promise" },
        ],
      },
    ];
    cap.nativePromise = (pluginName, method, args) => {
      const payload = (typeof args === "object" && args !== null ? args : {}) as Record<string, unknown>;
      if (pluginName === "ElizaLocalLlm") {
        if (method === "getCatalog") {
          return Promise.resolve({
            models: [],
            deviceRamBytes: 8 * 1024 * 1024 * 1024,
            freeDiskBytes: 32 * 1024 * 1024 * 1024,
            engineAvailable: true,
            activeModelId: "qwen3.5-4b-q4",
            activeEmbeddingModelId: "bge-small-en-v1.5-f16",
          });
        }
        if (method === "getStatus") {
          return Promise.resolve({
            engineAvailable: true,
            activeModelId: "qwen3.5-4b-q4",
            activeEmbeddingModelId: "bge-small-en-v1.5-f16",
            state: "ready",
            loadingProgress: 1,
            error: null,
          });
        }
        return Promise.resolve({ ok: true });
      }
      if (pluginName === "ElizaDirectLlm") {
        if (method === "getConfig") return Promise.resolve({ ...llmConfig });
        if (method === "saveConfig") {
          savedLlmPayloads.push(payload);
          const nextApiKey = typeof payload.apiKey === "string" ? payload.apiKey.trim() : "";
          const clearKey = payload.clearKey === true;
          const nextConfigured = clearKey ? false : (nextApiKey !== "" ? true : llmConfig.configured);
          const nextMasked = clearKey
            ? ""
            : nextApiKey !== ""
              ? `${nextApiKey.slice(0, 4)}...${nextApiKey.slice(-4)}`
              : llmConfig.maskedKey;
          llmConfig = {
            enabled: typeof payload.enabled === "boolean" ? payload.enabled : llmConfig.enabled,
            configured: nextConfigured,
            provider: (typeof payload.provider === "string" ? payload.provider : llmConfig.provider) as typeof llmConfig.provider,
            baseUrl: typeof payload.baseUrl === "string" ? payload.baseUrl : llmConfig.baseUrl,
            model: typeof payload.model === "string" ? payload.model : llmConfig.model,
            maskedKey: nextMasked,
          };
          return Promise.resolve({ ok: true, config: { ...llmConfig } });
        }
        if (method === "clearConfig") {
          llmConfig = { ...llmConfig, enabled: false, configured: false, maskedKey: "" };
          return Promise.resolve({ ok: true, config: { ...llmConfig } });
        }
        if (method === "testConnection") {
          testedLlmPayloads.push(payload);
          return Promise.resolve({ ok: true, latencyMs: 64, models: ["qwen-3.8-27b", "gemma-4-31b"] });
        }
      }
      if (pluginName === "ElizaDirectVoice") {
        if (method === "getVoiceConfig") return Promise.resolve({ ...voiceConfig });
        if (method === "saveVoiceConfig") {
          savedVoicePayloads.push(payload);
          const nextKey = typeof payload.apiKey === "string" ? payload.apiKey.trim() : "";
          const clearKey = payload.clearKey === true;
          const nextConfigured = clearKey ? false : (nextKey !== "" ? true : voiceConfig.configured);
          const nextEnabled = clearKey ? false : (typeof payload.enabled === "boolean" ? payload.enabled : voiceConfig.enabled);
          voiceConfig = {
            enabled: nextEnabled,
            configured: nextConfigured,
            provider: nextEnabled && nextConfigured ? "cartesia" : "apple",
            modelId: typeof payload.modelId === "string" && payload.modelId.trim() !== "" ? payload.modelId : voiceConfig.modelId,
            voiceId: typeof payload.voiceId === "string" && payload.voiceId.trim() !== "" ? payload.voiceId : voiceConfig.voiceId,
            maskedKey: clearKey ? "" : (nextKey !== "" ? `${nextKey.slice(0, 6)}...${nextKey.slice(-4)}` : voiceConfig.maskedKey),
          };
          return Promise.resolve({ ok: true, config: { ...voiceConfig } });
        }
      }
      return prevPromise ? prevPromise(pluginName, method, args) : Promise.reject(new Error(`${pluginName}.${method} unimplemented`));
    };
    cap.nativeCallback = (pluginName, method, args, hear) => {
      if (pluginName === "ElizaLocalLlm" || pluginName === "ElizaDirectLlm") return "ios-direct-listener";
      return prevCallback ? prevCallback(pluginName, method, args, hear) : "";
    };

    const statusHost = document.body.appendChild(document.createElement("div"));
    const statusRoot = createRoot(statusHost);

    try {
      await drawn(() => {
        statusRoot.render(<AccountStatus alpha={alpha} />);
      });
      await drawn(() => alpha.runtime.runPromise(openAccount()));
      await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));

      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-active-engine-banner"]')?.textContent).toContain("Qwen 3.5 4B · Local Metal");
        expect(document.querySelector('[data-testid="ios-voice-toggle"]')?.getAttribute("aria-expanded")).toBe("false");
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("Apple Neural Voice");
      });
      expect(document.querySelector('[data-testid="ios-voice-panel"]')).toBeNull();
      expect(document.body.textContent).not.toContain("db6b0ed5-d5d3-463d-ae85-518a07d3c2b4");

      const modePicker = document.querySelector('[data-testid="ios-mode-picker"]') as HTMLElement;
      const apiKeyModeBtn = Array.from(modePicker.querySelectorAll("button")).find((btn) => btn.textContent === "API Key");
      const macModeBtn = Array.from(modePicker.querySelectorAll("button")).find((btn) => btn.textContent === "Mac");
      const cloudModeBtn = Array.from(modePicker.querySelectorAll("button")).find((btn) => btn.textContent === "Cloud");
      expect(apiKeyModeBtn).toBeDefined();
      expect(macModeBtn).toBeDefined();
      expect(cloudModeBtn).toBeDefined();

      await drawn(() => { apiKeyModeBtn?.click(); });
      const directLlmCard = document.querySelector('[data-testid="ios-direct-llm-card"]') as HTMLElement;
      expect(directLlmCard).not.toBeNull();
      expect(document.getElementById("ios-direct-llm-base-url")).toBeNull();
      expect(directLlmCard.textContent).toContain("gpt-oss-120b");

      const llmAdvancedBtn = Array.from(directLlmCard.querySelectorAll("button")).find((btn) => btn.textContent?.includes("Advanced"));
      await drawn(() => { llmAdvancedBtn?.click(); });
      expect(document.getElementById("ios-direct-llm-base-url")).not.toBeNull();

      const openAiPreset = Array.from(directLlmCard.querySelectorAll("button")).find((btn) => btn.textContent === "OpenAI");
      const anthropicPreset = Array.from(directLlmCard.querySelectorAll("button")).find((btn) => btn.textContent === "Anthropic");
      const cerebrasPreset = Array.from(directLlmCard.querySelectorAll("button")).find((btn) => btn.textContent === "Cerebras");
      await drawn(() => { openAiPreset?.click(); });
      expect((document.getElementById("ios-direct-llm-base-url") as HTMLInputElement).value).toBe("https://api.openai.com/v1");
      expect((document.getElementById("ios-direct-llm-model") as HTMLInputElement).value).toBe("gpt-4o-mini");

      await drawn(() => { anthropicPreset?.click(); });
      expect((document.getElementById("ios-direct-llm-base-url") as HTMLInputElement).value).toBe("https://api.anthropic.com/v1");
      expect((document.getElementById("ios-direct-llm-model") as HTMLInputElement).value).toBe("claude-sonnet-4-5");

      await drawn(() => { cerebrasPreset?.click(); });
      expect((document.getElementById("ios-direct-llm-base-url") as HTMLInputElement).value).toBe("https://api.cerebras.ai/v1");
      expect((document.getElementById("ios-direct-llm-model") as HTMLInputElement).value).toBe("qwen-3.8-27b");

      await fill("Direct API Key", "csk-test-secret-9999");
      const saveKeyBtn = Array.from(directLlmCard.querySelectorAll("button")).find((btn) => btn.textContent === "Save & Use");
      await drawn(() => { saveKeyBtn?.click(); });

      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-active-engine-banner"]')?.textContent).toContain("Cerebras · qwen-3.8-27b");
        expect(statusHost.textContent).toContain("Cerebras · qwen-3.8-27b");
        expect(directLlmCard.textContent).toContain("Saved in Keychain: csk-...9999");
      });
      expect(savedLlmPayloads[0]).toMatchObject({
        enabled: true,
        provider: "cerebras",
        baseUrl: "https://api.cerebras.ai/v1",
        model: "qwen-3.8-27b",
        apiKey: "csk-test-secret-9999",
      });

      const testConnBtn = Array.from(directLlmCard.querySelectorAll("button")).find((btn) => btn.textContent === "Test");
      await drawn(() => { testConnBtn?.click(); });
      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-direct-llm-test-status"]')?.textContent).toContain("Verified · 64 ms");
      });
      expect(testedLlmPayloads).toHaveLength(1);

      await drawn(() => { macModeBtn?.click(); });
      const macCard = document.querySelector('[data-testid="ios-mac-pairing-card"]') as HTMLElement;
      expect(macCard).not.toBeNull();
      expect(macCard.textContent).toContain("Scan QR Code");
      expect(document.getElementById("ios-remote-agent-url")).toBeNull();
      const manualBtn = Array.from(macCard.querySelectorAll("button")).find((btn) => btn.textContent?.includes("Manual setup"));
      await drawn(() => { manualBtn?.click(); });
      expect(document.getElementById("ios-remote-agent-url")).not.toBeNull();

      await drawn(() => { cloudModeBtn?.click(); });
      expect(document.querySelector('[data-testid="ios-cloud-mode-card"]')?.textContent).toContain("Use Alpha Cloud");

      const voiceToggle = document.querySelector('[data-testid="ios-voice-toggle"]') as HTMLElement;
      await drawn(() => { voiceToggle.click(); });
      const voicePanel = document.querySelector('[data-testid="ios-voice-panel"]') as HTMLElement;
      expect(voicePanel).not.toBeNull();
      const cartesiaBtn = Array.from(voicePanel.querySelectorAll("button")).find((btn) => btn.textContent === "Cartesia Sonic");
      await drawn(() => { cartesiaBtn?.click(); });
      expect(voicePanel.textContent).toContain("Alpha Default");
      expect(document.getElementById("ios-direct-voice-id")).toBeNull();

      const voiceAdvBtn = Array.from(voicePanel.querySelectorAll("button")).find((btn) => btn.textContent?.includes("Advanced"));
      await drawn(() => { voiceAdvBtn?.click(); });
      expect((document.getElementById("ios-direct-voice-id") as HTMLInputElement).value).toBe("db6b0ed5-d5d3-463d-ae85-518a07d3c2b4");

      await fill("Cartesia API Key", "sk_car_secret_voice_4321");
      const sonic36Btn = Array.from(voicePanel.querySelectorAll("button")).find((btn) => btn.textContent === "sonic-3.6");
      await drawn(() => { sonic36Btn?.click(); });
      const saveVoiceBtn = Array.from(voicePanel.querySelectorAll("button")).find((btn) => btn.textContent === "Save");
      await drawn(() => { saveVoiceBtn?.click(); });

      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("Cartesia · sonic-3.6");
        expect(voicePanel.textContent).toContain("Saved in Keychain: sk_car...4321");
      });
      expect(savedVoicePayloads[0]).toMatchObject({
        enabled: true,
        apiKey: "sk_car_secret_voice_4321",
        modelId: "sonic-3.6",
        voiceId: "db6b0ed5-d5d3-463d-ae85-518a07d3c2b4",
      });

      const allLocalStorageValues = Array.from({ length: globalThis.localStorage.length }, (_, idx) => {
        const key = globalThis.localStorage.key(idx);
        return key ? (globalThis.localStorage.getItem(key) ?? "") : "";
      }).join("\n");
      expect(allLocalStorageValues).not.toContain("csk-test-secret-9999");
      expect(allLocalStorageValues).not.toContain("sk_car_secret_voice_4321");

      const clearVoiceBtn = Array.from(voicePanel.querySelectorAll("button")).find((btn) => btn.textContent === "Clear");
      await drawn(() => { clearVoiceBtn?.click(); });

      await drawn(() => { apiKeyModeBtn?.click(); });
      const apiCardAgain = document.querySelector('[data-testid="ios-direct-llm-card"]') as HTMLElement;
      const clearKeyBtn = Array.from(apiCardAgain.querySelectorAll("button")).find((btn) => btn.textContent === "Clear");
      await drawn(() => { clearKeyBtn?.click(); });

      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-active-engine-banner"]')?.textContent).toContain("Qwen 3.5 4B · Local Metal");
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("Apple Neural Voice");
      });
    } finally {
      await drawn(() => statusRoot.unmount());
      statusHost.remove();
      if (prevAlphaIos === undefined) delete cap.__alphaIOS;
      else cap.__alphaIOS = prevAlphaIos;
      if (prevHeaders === undefined) delete cap.PluginHeaders;
      else cap.PluginHeaders = prevHeaders;
      if (prevPromise === undefined) delete cap.nativePromise;
      else cap.nativePromise = prevPromise;
      if (prevCallback === undefined) delete cap.nativeCallback;
      else cap.nativeCallback = prevCallback;
      for (const dispose of disposers.splice(0)) await dispose();
    }
  });

  it("keeps AccountPanel at a stable viewport height across tabs so tapping AI never jumps content or triggers Alpha Cloud (spec/app/account/provider.md, \"Story: See where my requests go\")", async () => {
    const { alpha, runtime } = await bootFreeAccount();

    await drawn(() => alpha.runtime.runPromise(openAccount()));
    await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));

    const panel = document.querySelector<HTMLElement>("[data-alpha-account-panel]");
    expect(panel).not.toBeNull();
    expect(panel?.className).toContain("min-h-[min(65dvh");
    const modeBefore = runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).aiMode;

    const aiTab = Array.from(document.querySelectorAll('[role="tab"]')).find((el) => el.textContent === "AI") as HTMLElement | undefined;
    expect(aiTab).toBeDefined();
    await drawn(() => {
      aiTab?.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true, button: 0, pointerType: "touch", isPrimary: true }));
      aiTab?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, button: 0 }));
      aiTab?.click();
    });

    expect(document.body.textContent).toContain("AI Mode");
    expect(document.body.textContent).not.toContain("Switch to Alpha Cloud?");
    expect(runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).aiMode).toBe(modeBefore);
  });
});

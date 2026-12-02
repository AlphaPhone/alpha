// @vitest-environment happy-dom
// spec/app/account/index.md, "Story: Have the agent running"; spec/app/account/session.md, "Story: Hold the account signed in"; spec/app/account/signIn.md, "Story: Sign in with a code"; spec/app/account/provider.md, "Story: Use my own key"; spec/app/account/binding.md, "Story: Use Cloud AI only under the current sign-in and plan"; spec/app/account/plan.md, "Story: Know my plan"; spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/change.md, "Story: Change or cancel my plan"; spec/app/account/codes.md, "Story: Redeem a code"; spec/app/account/google.md, "Story: See my Google accounts"; spec/app/account/access.md, "Story: Decide what the agent may change in Google"; spec/app/account/outside.md, "Story: Keep the agent out of my account"; spec/app/account/records.md, "Story: Restart after a failure that kept records"
import { type Context, Effect, Exit, Layer, type ManagedRuntime, Stream } from "effect";
import * as KeyValueStore from "effect/persistence/KeyValueStore";
import { TestClock } from "effect/testing";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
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
import { accountLayer, accountProfile, openAccount, profileLive, profileShelf } from "../src/account/profile.vibe";
import { AI_MODE_KEY, DEFAULT_LOCAL_MODEL_ID, LLM_MODE_KEY, LOCAL_MODEL_KEY, PINNED_LOCAL_MODELS, VOICE_MODE_KEY } from "../src/platform/index.vibe";
import type { Platform } from "../src/platform/platform.vibe";
import type { Alpha, Resident as RootResident } from "../src/runtime/area.tsx";
import { rooted, storeKey, together, untimed, whole } from "../src/runtime/index.vibe";
import { SignIn as StartupSignInView, useFirstRun } from "../src/startup/SignIn.tsx";
import { StartupSignIn, checkSignIn, signInClock, signInShelf, startupSignIn } from "../src/startup/signIn.vibe";
import { engagements } from "../src/update/activity.vibe";
import { button, closeAll, drawn, fill, press, pressOnTop, seen, typeInto, underAct } from "./alpha.tsx";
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

async function bootAccount(overrides: Partial<AccountScene> = {}, options: { readonly liveProfile?: boolean } = {}) {
  const scene = accountScene(overrides);
  const platform = accountPlatform(scene);
  const profileLayer = options.liveProfile
    ? Layer.provideMerge(Layer.unwrap(Effect.map(profileShelf, (shelf) => profileLive(shelf))), accountProfile)
    : accountProfile;
  const minimalRoot = Layer.provideMerge(
    whole(together(Shell.machine(), Layers.machine(), Pages.machine(), UpdatePage.machine(), profileLayer)),
    platform,
  );
  const root = rooted(minimalRoot);
  await root.runtime.runPromise(Effect.void);
  if (options.liveProfile) {
    await root.runtime.runPromise(Shell.Machine.use((m) => m.send({ type: "openView", view: "Settings" })));
  }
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
        <div data-testid="settings-status"><AccountStatus alpha={alpha} /></div>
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
  return { alpha, scene, runtime, root, container, advance };
}

async function openAccountSheet(alpha: Alpha) {
  await drawn(() => alpha.runtime.runPromise(openAccount()));
  await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));
}

async function completeEmailOtpSignIn(runtime: ReturnType<typeof accountRuntime>, email: string, code: string) {
  await press("Sign in");
  await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose");
  await submitInput("#account-signin-address", email);
  await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code" && s.work === "Resting");
  await submitInput("#account-signin-code", code);
}

async function confirmPanelSignOut() {
  await press("Sign out");
  await vi.waitFor(() => expect(document.body.textContent).toContain("Confirm sign out"));
  await pressOnTop("Confirm sign out");
}

/** A signed-out account whose owner opened sign-in and sees the ways `offered` describes. */
async function choosingSignIn(overrides: Partial<AccountScene>, offered: (s: SignIn.SignIn) => boolean) {
  const booted = await bootAccount(overrides);
  await waitFor(booted.runtime, Session.Machine, (s) => s.known && s.account === 0);
  await booted.runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
  await waitFor(booted.runtime, SignIn.Machine, (s) => s.step === "Choose" && offered(s));
  return booted;
}

/** Types `value` into the field `selector` finds and submits its form, as Enter does. */
async function submitInput(selector: string, value: string) {
  const field = await vi.waitFor(() => {
    const found = document.querySelector<HTMLInputElement>(selector);
    if (!found?.form) throw new Error(`no form field ${selector}`);
    return found;
  });
  await drawn(() => typeInto(field, value));
  await drawn(() => { field.form?.requestSubmit(); });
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

  it("signs in by email and E.164 phone OTP, enforces resend cooldown, and adopts Google tab return, with the AI kept on the phone (spec/app/account/signIn.md, \"Story: Sign in with a code\"; spec/app/account/session.md, \"Story: Use Alpha before signing in\")", async () => {
    // spec/app/account/signIn.md, "A restart ends whatever was under way and orphans an open browser visit"
    localStorage.setItem(storeKey(SignIn.Machine.key, 1), JSON.stringify({
      ...SignIn.initial, step: "Second", factor: "Passkey", ticket: 41, attempt: 23,
    }));
    localStorage.setItem(LLM_MODE_KEY, "local");
    onTestFinished(() => localStorage.removeItem(LLM_MODE_KEY));
    const { alpha, scene, runtime, advance } = await bootAccount({ signedIn: false });
    await waitFor(runtime, Session.Machine, (s) => s.known && s.account === 0);
    expect(await runtime.runPromise(SignIn.Machine.use((m) => m.get()))).toMatchObject({
      step: "Closed", factor: "Totp", ticket: 41, attempt: 23,
    });
    await drawn(() => alpha.runtime.runPromise(openAccount()));

    // spec/app/account/session.md, "Alpha asks for a sign-in only when the phone has said none is saved and neither the owner's own key nor on-device AI is in use": signed out with the AI on the phone, Overview says the account is signed out and what needs it, offers Sign in, and names where the AI runs, with no second way to choose the model there.
    const panel = () => document.querySelector('[role="dialog"]')?.textContent ?? "";
    await vi.waitFor(() => expect(panel()).toContain("Language model"));
    expect([panel().includes("Alpha account"), panel().includes("Signed out"), panel().includes("Mail, Calendar and Slack need an account."), panel().includes("This phone"), Boolean(button("Sign in")), Boolean(button("Use on-device AI"))])
      .toEqual([true, true, true, true, true, false]);

    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.sms && s.google);

    // spec/app/account/outside.md, "The agent starts nothing in the account, and a card only opens the owner's own screen"
    expect(Outside.acts("ByAgent")).toBe(false);
    expect(Outside.opens("ByAgent")).toBe(false);
    expect(SignIn.canBegin(SignIn.initial, "ByAgent")).toBe(false);

    // spec/app/account/signIn.md, "A text goes to the number in international form, an email to the address as typed, and the same number written another way waits its minute"
    await press("Phone");
    await submitInput("#account-signin-address", "(415) 555-0100");
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code" && s.address === "+14155550100");
    expect(scene.sentPhones).toEqual(["+14155550100"]);

    const codeState = await runtime.runPromise(SignIn.Machine.use((m) => m.get()));
    expect(SignIn.canResend(codeState, scene.now, true)).toBe(false);
    // spec/app/account/signIn.md, "Another code is asked for on the code step once a minute has passed since the last went out": the screen counts the minute down and offers Resend once it is over, with nothing else changing
    const resendButton = () => button(/^Resend/);
    await vi.waitFor(() => expect([resendButton()?.textContent, resendButton()?.disabled]).toEqual(["Resend in 60s", true]));
    await advance(30_000);
    await vi.waitFor(() => expect([resendButton()?.textContent, resendButton()?.disabled]).toEqual(["Resend in 30s", true]));
    await advance(31_000);
    await vi.waitFor(() => expect([resendButton()?.textContent, resendButton()?.disabled]).toEqual(["Resend code", false]));
    await press("Resend code");
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code" && s.attempt === codeState.attempt + 1 && s.work === "Resting");

    // spec/app/account/signIn.md, "The phone's answer hands the sign-in over, asks for a second check, counts a wrong code, or ends the attempt"
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "checkCode", code: "000000", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.trouble === "WrongCode" && s.wrong === 1);

    await submitInput("#account-signin-code", "123456");
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Closed" && s.ended === "HandedOver");
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.work === "Resting" && s.how === "Phone");
    await waitFor(runtime, Resident.Machine, (s) => s.phase === "Up" && !s.forSignIn);

    // spec/app/account/session.md, "Alpha asks for a sign-in only when the phone has said none is saved and neither the owner's own key nor on-device AI is in use": signed in, the AI stays on the phone, and the row opens where it is chosen.
    await vi.waitFor(() => expect(panel()).toContain("Signed in"));
    expect([panel().includes("This phone"), panel().includes("Mail, Calendar and Slack need an account."), localStorage.getItem(LLM_MODE_KEY), runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).aiMode])
      .toEqual([true, false, "local", "local"]);
    await press(/^Language model/);
    await vi.waitFor(() => expect([document.querySelector('[data-tab="provider"]')?.getAttribute("aria-selected"), panel().includes("Language Model")]).toEqual(["true", true]));

    // spec/app/account/signIn.md, "Story: Sign in with Google"
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.google);
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "chooseGoogle", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Browser" && s.tab.open);
    // spec/app/account/signIn.md, "A browser visit that does not come back within ten minutes ends, and its return is then refused": the phone answers the start only when the owner finishes in the browser, which may take minutes
    await advance(120_000);
    expect(await runtime.runPromise(SignIn.Machine.use((m) => m.get()))).toMatchObject({ step: "Browser", tab: { open: true }, trouble: "Fine" });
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

    // spec/app/account/session.md, "Story: Renew my sign-in"; spec/app/account/session.md, "Only the phone's answer stores the sign-in; one it could not store leaves the earlier sign-in, and the owner is told": signing in again as the same account renews it, with nothing to check on other devices
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "sendCode", method: "Email", address: "owner@alpha.test", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code" && s.work === "Resting");
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "checkCode", code: "123456", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Second" && s.work === "Resting");
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "checkCode", code: "654321", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Closed" && s.ended === "HandedOver");
    await waitFor(runtime, Session.Machine, (s) => s.signIn === storedBefore.signIn + 1 && s.work === "Resting");
    const renewed = await runtime.runPromise(Session.Machine.use((m) => m.get()));
    expect([renewed.account, renewed.devices]).toEqual([storedBefore.account, false]);

    // spec/app/account/session.md, "The store's answer is the account signed in: the same native credential keeps its sign-in number, any other takes a new one, and a store that cannot be read leaves no sign-in in use until it is read again"
    await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "restart" })));
    await waitFor(runtime, Session.Machine, (s) => s.store.status === "Loaded");
    const reread = await runtime.runPromise(Session.Machine.use((m) => m.get()));
    expect([reread.account, reread.signIn, reread.restored]).toEqual([storedBefore.account, renewed.signIn, false]);

    // spec/app/account/session.md, "Story: Keep my sign-in across a restart"; spec/app/account/codes.md, "Redemption belongs to one native credential, including between restarts": a cold start with the same credential keeps the sign-in, and a rotated credential takes a new one with its codes bound to it
    for (const dispose of disposers.splice(0)) await dispose();
    const cold = await bootAccount({ signedIn: true, userId: scene.userId, organizationId: scene.organizationId, credentialId: scene.credentialId });
    await waitFor(cold.runtime, Session.Machine, (s) => s.store.status === "Loaded");
    const same = await cold.runtime.runPromise(Session.Machine.use((m) => m.get()));
    expect([same.account, same.signIn, same.restored]).toEqual([reread.account, reread.signIn, false]);

    for (const dispose of disposers.splice(0)) await dispose();
    const rotated = await bootAccount({ signedIn: true, userId: scene.userId, organizationId: scene.organizationId, credentialId: "replacement-credential" });
    await waitFor(rotated.runtime, Session.Machine, (s) => s.store.status === "Loaded");
    const replacement = await rotated.runtime.runPromise(Session.Machine.use((m) => m.get()));
    expect([replacement.account, replacement.signIn, replacement.restored]).toEqual([same.account, same.signIn + 1, true]);
    await waitFor(rotated.runtime, Codes.Machine, (c) => c.authority === "replacement-credential");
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

    // spec/app/account/plan.md, "Story: Know my plan"; spec/app/account/binding.md, "Story: Use Cloud AI only under the current sign-in and plan"
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((machine) => machine.get())));
    const refresh = () => runtime.runPromise(Plan.Machine.use((machine) => machine.send({ type: "checkNow", signIn })));
    const free = makeSnapshot({ nowMs: scene.now, planKey: "free", source: "free", balanceUsdMicros: 0 });
    const grant = { complimentaryCompute: { priceMicros: 0, effectiveUntil: null }, sponsoredInference: true } as const;
    scene.snapshot = { ...free, ...grant };
    await refresh();
    await waitFor(runtime, Plan.Machine, (plan) => plan.standing === "Funded" && Plan.aiOn(plan));
    await waitFor(runtime, Binding.Machine, (binding) => binding.status === "Bound" && binding.cloud);
    const funded = await runtime.runPromise(AccountShelf.use((shelf) => Effect.sync(() => shelf.snapshot().subscription)));
    expect([funded?.planKey, funded?.credit.kind, funded?.complimentaryCompute]).toEqual(["free", "zero", grant.complimentaryCompute]);
    scene.snapshot = free;
    await refresh();
    await waitFor(runtime, Binding.Machine, (binding) => binding.status === "Bound" && !binding.cloud);
    scene.snapshot = { ...makeSnapshot({ nowMs: scene.now, planKey: "pro_monthly", source: "subscription" }), ...grant };
    await refresh();
    await waitFor(runtime, Plan.Machine, (plan) => plan.standing === "Member" && plan.tier === "Pro");
    await waitFor(runtime, Binding.Machine, (binding) => binding.status === "Bound" && binding.cloud);

    // spec/app/account/binding.md, "Only the phone's answer binds the agent; a refusal leaves it unbound to be tried again, and an answer that cannot be trusted is shown as unconfirmed"
    const bound = await runtime.runPromise(Binding.Machine.use((m) => m.get()));
    const credential = scene.credentialId;
    scene.credentialId = "replacement-credential";
    await runtime.runPromise(Binding.Machine.use((m) => m.send({ type: "unbind" })));
    await runtime.runPromise(Binding.Machine.use((m) => m.send({ type: "rebind", signIn: bound.signIn, cloud: true, busy: false, up: true })));
    await waitFor(runtime, Binding.Machine, (b) => b.ticket > bound.ticket && b.status === "Unbound");
    scene.credentialId = credential;

    // spec/app/account/plan.md, "A new sign-in, or signing out, starts the plan from nothing, and a sign-in is checked at once"
    const beforeExit = Promise.withResolvers<void>();
    scene.holdSnapshot = beforeExit.promise;
    const exitingSignIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "checkNow", signIn: exitingSignIn })));
    await vi.waitFor(() => expect(scene.holdSnapshot).toBeUndefined());

    // spec/app/account/session.md, "Story: Sign out"
    await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "askSignOut" })));
    await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "confirmSignOut", busy: false, now: untimed })));
    await waitFor(runtime, Session.Machine, (s) => s.account === 0 && s.notice === "SignedOut" && s.work === "Resting");
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Unbound" && !b.cloud && b.signIn === 0);
    await waitFor(runtime, Google.Machine, (g) => g.links.length === 0);
    beforeExit.resolve();
    await drawn(() => runtime.runPromise(Effect.repeat(Effect.yieldNow, { times: 5 })));
    const signedOut = await runtime.runPromise(AccountShelf.use((shelf) => Effect.sync(() => shelf.snapshot())));
    expect([signedOut.snapshot, signedOut.subscription]).toEqual([undefined, undefined]);
    expect(scene.signOutCalls).toBe(1);

    // spec/app/account/index.md, "The change ends when its holder lets go, and an agent stopped for it is then started on the new sign-in or key"
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && !r.forSignIn);
    expect(scene.agentState).toBe("running");
  });

  it("answers a typed key as one that could not be checked, keeps no key and leaves where requests go as it was (spec/app/account/provider.md, \"Story: Use my own key\")", async () => {
    const { alpha, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    await openAccountTab(alpha, "AI");
    const before = await runtime.runPromise(Provider.Machine.use((m) => m.get()));

    // spec/app/account/provider.md, "A key the provider accepts is kept aside and offered with what it sends; one it refuses, or that could not be checked, changes nothing"; spec/app/account/provider.md, "A key that could not be checked has the status read again"
    for (const kind of ["TextKey", "VoiceKey"] as const) {
      await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "openKeyForm", kind })));
      await submitInput("#account-provider-key", "csk-typed-key-1234");
      await waitFor(runtime, Provider.Machine, (p) => p.trouble === "KeyUnchecked" && p.report.status === "Loaded" && p.work === "Resting");
      const after = await runtime.runPromise(Provider.Machine.use((m) => m.get()));
      expect([after.mode, after.text, after.voice, after.candidate, after.choice.showing]).toEqual([before.mode, false, false, false, false]);
      await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "closeKeyForm" })));
    }
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Bound" && b.cloud);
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

  const bootFreeAccount = async (overrides: Partial<AccountScene> = {}) => {
    const startNow = 1_700_000_000_000;
    const booted = await bootAccount({
      now: startNow,
      signedIn: true,
      snapshot: makeSnapshot({ nowMs: startNow, planKey: "free", source: "free", balanceUsdMicros: 0 }),
      ...overrides,
    });
    await waitFor(booted.runtime, Session.Machine, (s) => s.account > 0);
    await waitFor(booted.runtime, Plan.Machine, (p) => p.standing === "Unfunded");
    return booted;
  };

  const selectAccountTab = async (label: string) => {
    const tab = Array.from(document.querySelectorAll<HTMLElement>('[role="tab"]')).find((el) => el.textContent === label);
    expect(tab).toBeDefined();
    await drawn(() => {
      tab?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
      tab?.click();
    });
  };

  const openAccountTab = async (alpha: Alpha, label: string) => {
    await drawn(() => alpha.runtime.runPromise(openAccount()));
    await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));
    await selectAccountTab(label);
  };

  const reviewAndChoosePro = async (runtime: ReturnType<typeof accountRuntime>, signIn: number) => {
    const offersTicket = (await runtime.runPromise(Billing.Machine.use((m) => m.get()))).offers.ticket;
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "reviewPlan", tier: "Pro", ticket: offersTicket })));
    const reviewed = (await runtime.runPromise(Billing.Machine.use((m) => m.get()))).reviewNumber;
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "choosePlan", tier: "Pro", reviewed, signIn, standing: "Unfunded", origin: "ByOwner", elsewhere: false, now: untimed })));
  };

  it('keeps the second sign-in’s checkout usable when the first confirmation arrives late (spec/app/account/billing.md, "Story: Keep billing to its sign-in")', async () => {
    const held = Promise.withResolvers<void>();
    const { scene, runtime } = await bootFreeAccount({ checkoutStatus: "embedded", confirmCheckoutStatus: "completed", holdConfirmation: held.promise });
    const free = scene.snapshot;
    const owner = () => runtime.runPromise(Session.Machine.use((m) => m.get())).then(Session.currentSignIn);
    const choose = async (signIn: number) => {
      await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "askOffers", signIn })));
      await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
      await reviewAndChoosePro(runtime, signIn);
    };
    const former = await owner();
    const priorRead = (await runtime.runPromise(Plan.Machine.use((m) => m.get()))).check.ticket;
    await choose(former);
    await vi.waitFor(() => expect(scene.holdConfirmation).toBeUndefined());
    scene.userId = "different-owner";
    scene.credentialId = "other-credential";
    scene.snapshot = free;
    scene.checkoutStatus = "open";
    await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "restart" })));
    await waitFor(runtime, Session.Machine, (s) => Session.currentSignIn(s) > former);
    const current = await owner();
    await waitFor(runtime, Plan.Machine, (p) => p.check.ticket > priorRead && p.standing === "Unfunded");
    await choose(current);
    await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual(["https://checkout.stripe.test/session/cs_2"]));
    held.resolve();
    await drawn(() => runtime.runPromise(Effect.repeat(Effect.yieldNow, { times: 10 })));
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "stopWaiting", now: untimed })));
    await waitFor(runtime, Billing.Machine, (b) => b.confirm.outcome !== "Sent");
    expect((await runtime.runPromise(Billing.Machine.use((m) => m.get()))).notice).toBe("PlanActive");
  });

  it("handles checkout, plan upgrade/cancel/keep quotes, gift redemption, and referrals (spec/app/account/billing.md, \"Story: Pay in the browser\")", async () => {
    const { alpha, scene, runtime } = await bootFreeAccount();
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));

    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "askOffers", signIn })));
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    await reviewAndChoosePro(runtime, signIn);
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
    await openAccountTab(alpha, "Billing");
    await submitInput("#account-redeem-code", "gift-50-abc");
    await waitFor(runtime, Codes.Machine, (c) => c.notice === "Redeemed");

    // spec/app/account/codes.md, "Story: Share or apply a referral"
    await runtime.runPromise(Codes.Machine.use((m) => m.send({ type: "readReferral", signIn })));
    await waitFor(runtime, Codes.Machine, (c) => c.referral.status === "Loaded");
    const shelfSnap = runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot())));
    expect(shelfSnap.referral?.code).toBe("ALPHA-REF");

    await submitInput("#account-referral-code", "FRIEND-2026");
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
    const { alpha, scene, runtime, advance } = await bootAccount({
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
    expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Alpha account");

    // spec/app/account/index.md, "Story: Come back after a failure"; spec/app/account/index.md, "After that the owner starts the agent only when asked, from Account or from the assistant's card, and the agent never starts itself"
    scene.agentStartFailuresLeft = Resident.maxTries;
    scene.agentState = "failed";
    scene.emitAgentStatus?.({ available: true, epoch: 1, requestBodyLimit: 1_048_576, state: "failed", failure: "runtime" });
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.why === "FoundDead");
    for (let tries = 0; tries < Resident.maxTries; tries += 1) {
      await advance(Resident.wait(tries));
      await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.why === "StartFailed" && r.tries === tries + 1);
    }
    expect(scene.agentStartFailuresLeft).toBe(0);
    await vi.waitFor(() => expect(button("Start agent")).toBeTruthy());
    await press("Start agent");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && r.tries === 0);
    expect(scene.agentState).toBe("running");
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

    // spec/app/account/signIn.md, "Saving the owner's own key, or continuing without an account, ends a required sign-in, and drops any code on screen"
    expect(container.textContent).toContain("The language model runs on this phone. Mail, Calendar and Slack need an account.");
    const localBtn = Array.from(container.querySelectorAll("button")).find((btn) => btn.textContent === "Continue without an account");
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
    expect(storeMap.get(LLM_MODE_KEY)).toBe("local");
    expect(storeMap.get(VOICE_MODE_KEY)).toBe("local");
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
    await vi.waitFor(() => expect(coldHost.textContent).toContain("Signed out"));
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
    const deleted: string[] = [];
    const localLlm = () => ({
      status: () => Promise.resolve({
        deviceRamMb: 8192,
        freeDiskMb: 12288,
        models: PINNED_LOCAL_MODELS.map(({ id }) => ({ id, installed: id === DEFAULT_LOCAL_MODEL_ID && deleted.length === 0 })),
      }),
      delete: ({ modelId }: { readonly modelId: string }) => {
        deleted.push(modelId);
        return Promise.resolve({ ok: true });
      },
    });
    const { alpha, scene, runtime } = await bootFreeAccount({ localLlm });

    await openAccountTab(alpha, "AI");
    expect(document.body.textContent).toContain("Language Model");
    expect(document.body.textContent).toContain("On-Device (Gemma 4)");
    expect(document.body.textContent).toContain("Voice");
    expect(document.body.textContent).toContain("On-Device (Paradee)");
    expect(document.body.textContent).toContain("Gemma 4 E2B IT (Q4_0)");
    expect(document.body.textContent).toContain("Qwen 3.5 4B (Q4_K_M)");

    // spec/app/account/provider.md, "Story: See where my requests go"
    await vi.waitFor(() => expect(button("Delete")).toBeDefined());
    await press("Delete");
    await pressOnTop("Cancel");
    await press("Delete");
    expect(deleted).toEqual([]);
    await pressOnTop("Delete model");
    await vi.waitFor(() => expect(button("Delete")).toBeUndefined());
    expect(deleted).toEqual([DEFAULT_LOCAL_MODEL_ID]);

    const localModeBtn = Array.from(document.querySelectorAll("button")).find((btn) => btn.textContent === "On-Device (Gemma 4)");
    await drawn(async () => {
      localModeBtn?.click();
      await vi.waitFor(() => expect(runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).aiMode).toBe("local"));
    });
    expect(runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).voiceMode).toBe("cloud");

    const localVoiceBtn = Array.from(document.querySelectorAll("button")).find((btn) => btn.textContent === "On-Device (Paradee)");
    await drawn(async () => {
      localVoiceBtn?.click();
      await vi.waitFor(() => expect(runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).voiceMode).toBe("local"));
    });
    expect(runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).aiMode).toBe("local");

    const cloudVoiceBtn = Array.from(document.querySelectorAll<HTMLButtonElement>("[data-alpha-voice-selector] button")).find((btn) => btn.textContent === "Alpha Cloud");
    await drawn(async () => {
      cloudVoiceBtn?.click();
      await vi.waitFor(() => expect(runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).voiceMode).toBe("cloud"));
    });
    expect(runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).aiMode).toBe("local");

    await selectAccountTab("Billing");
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

  it('settles Google sign-in back to Choose when the native sign-in bridge fails to open (spec/app/account/signIn.md, "Story: Sign in with Google")', async () => {
    // spec/app/account/signIn.md, "Only the return of the visit that is open is used, and using it closes the visit"
    const { runtime } = await choosingSignIn({ signedIn: false, googleStartFails: true }, (s) => s.google);
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "chooseGoogle", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && !s.tab.open && s.trouble === "NotSignedIn");
  });

  it('sends no code and signs no one in from a page without the phone\'s sign-in (spec/app/account/signIn.md, "Story: Sign in with a code")', async () => {
    // spec/app/account/signIn.md, "A send can fail and return to the choice with the address filled in"
    const { scene, runtime } = await choosingSignIn({ signedIn: false, phoneSignIn: false }, (s) => s.readiness.status !== "Loading" && !s.google && !s.sms);
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "sendCode", method: "Email", address: "owner@alpha.test", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.trouble === "NotSent" && s.work === "Resting");
    expect([scene.sentEmails, (await runtime.runPromise(Session.Machine.use((m) => m.get()))).account]).toEqual([[], 0]);
  });

  it('closes billing visits and surfaces a dismissible notice when Stripe portal, checkout, or external browser fails (spec/app/account/billing.md, "Story: Pay in the browser")', async () => {
    const { alpha, scene, runtime } = await bootFreeAccount();
    await openAccountTab(alpha, "Billing");
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    expect(document.body.textContent).toContain("Alpha Plus - $20.00/month");
    expect(document.body.textContent).toContain("Amount ($5 - $1000)");
    expect(document.body.textContent).not.toContain("\u2014");
    expect(document.body.textContent).not.toContain("\u2013");

    // spec/app/account/billing.md, "Adding from five to a thousand dollars of funds opens Stripe's page"
    // spec/app/account/billing.md, "A page the phone could not open in the browser is said so, and ends its visit as coming back does"
    scene.portalStatus = 503;
    await submitInput("#account-funds-amount", "25");
    await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.goal === "Fund" && b.notice === "BrowserUnopened");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Could not open Stripe billing. Try again."));
    await press("Dismiss");
    await vi.waitFor(() => expect(document.body.textContent).not.toContain("Could not open Stripe billing. Try again."));

    // spec/app/account/billing.md, "Coming back from the browser, giving up on it, or waiting too long for it, confirms a checkout of this sign-in with Cloud and checks the plan; the return itself changes nothing"
    const delayedPortal = Promise.withResolvers<void>();
    scene.holdPortal = delayedPortal.promise;
    await press("Add funds");
    await vi.waitFor(() => expect(scene.holdPortal).toBeUndefined());
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "stopWaiting", now: untimed })));
    scene.portalStatus = 200;
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "payInvoice", now: untimed })));
    await waitFor(runtime, Billing.Machine, (b) => b.visit.open && b.goal === "Pay");
    await vi.waitFor(() => expect(scene.openedExternalUrls).toContain("https://billing.stripe.test/portal"));
    await drawn(() => { delayedPortal.resolve(); });
    expect(document.body.textContent).not.toContain("Could not open Stripe billing. Try again.");
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "stopWaiting", now: untimed })));

    // spec/app/account/billing.md, "A payment a plan change needs opens Stripe's invoice page"
    scene.portalStatus = 200;
    scene.openExternalFails = true;
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "payInvoice", now: untimed })));
    await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.goal === "Pay");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Could not open Stripe billing. Try again."));
    await press("Dismiss");
    await press("Open invoice INV-001");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Could not open Stripe billing. Try again."));
    await press("Dismiss");

    // spec/app/account/billing.md, "A start that did not open is told as unavailable or unconfirmed"
    scene.openExternalFails = false;
    scene.checkoutStatusCode = 422;
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    await reviewAndChoosePro(runtime, signIn);
    await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && !b.pending && b.notice === "CheckoutUnavailable");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Checkout unavailable"));

    scene.checkoutStatusCode = 200;
    scene.checkoutStatus = "expired";
    await reviewAndChoosePro(runtime, signIn);
    await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && !b.pending && b.notice === "CheckoutUnavailable");
    scene.checkoutStatus = "open";

    scene.checkoutStatusCode = 503;
    await reviewAndChoosePro(runtime, signIn);
    await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.pending && b.notice === "ConfirmUnknown");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Rechecking plan…"));
    const addFunds = await runtime.runPromise(Effect.exit(Billing.Machine.use((m) => m.send({
      type: "addFunds", amount: 10, signIn, origin: "ByOwner", elsewhere: false, now: untimed,
    }))));
    expect(addFunds._tag).toBe("Failure");
  });

  it.each(["completed", "embedded"] as const)(`loads invoices and reconciles a %s checkout without opening a browser (spec/app/account/billing.md, "A checkout Cloud already completed closes its visit and waits for the plan read"; spec/app/account/billing.md, "Cloud opens only the current sign-in's exact checkout before its deadline")`, async (checkoutStatus) => {
    const startNow = 1_700_000_000_000;
    const { alpha, scene, runtime } = await bootAccount({
      now: startNow,
      signedIn: true,
      snapshot: makeSnapshot({ nowMs: startNow, planKey: "free", source: "free", balanceUsdMicros: 0 }),
      offers: [
        { key: "plus_monthly", name: "Alpha Plus", amountCents: 2000, currency: "usd", interval: "month", allowance: { amountUsd: "25.000000" } },
        { key: "pro_monthly", name: "Alpha Pro", amountCents: 6000, currency: "usd", interval: "month", allowance: { amountUsd: "90.000000" } },
      ],
      checkoutStatus,
      confirmCheckoutStatus: "open",
    });
    await waitFor(runtime, Session.Machine, (s) => s.account > 0);
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Unfunded");

    await openAccountTab(alpha, "Billing");
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    expect(document.body.textContent).toContain("INV-001");

    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const planRead = Promise.withResolvers<void>();
    if (checkoutStatus === "completed") scene.holdSnapshot = planRead.promise;
    await reviewAndChoosePro(runtime, signIn);
    if (checkoutStatus === "embedded") {
      // spec/app/account/billing.md, "A page that did not open is never told as anything but paid by Cloud's answer to its checkout"
      await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.pending && b.checkout.session === "cs_1" && b.confirm.outcome === "Refused" && b.notice === "BrowserUnopened");
      await vi.waitFor(() => expect(document.body.textContent).toContain("Could not open Stripe billing. Try again."));
      scene.confirmCheckoutStatus = "completed";
      await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "checkPayment", now: untimed })));
      await waitFor(runtime, Billing.Machine, (b) => !b.pending && b.confirm.outcome === "Confirmed" && b.notice === "PlanActive");
    } else {
      try {
        await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.unsettled && !b.pending && b.checkout.session === "" && b.notice === "Quiet");
        expect((await runtime.runPromise(Plan.Machine.use((m) => m.get()))).standing).toBe("Unfunded");
        const next = await runtime.runPromiseExit(Billing.Machine.use((m) => m.send({ type: "addFunds", amount: 10, signIn, origin: "ByOwner", elsewhere: false, now: untimed })));
        expect(Exit.isFailure(next)).toBe(true);
      } finally {
        planRead.resolve();
      }
      await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member" && p.tier === "Pro");
      await waitFor(runtime, Billing.Machine, (b) => !b.unsettled && b.notice === "Quiet");
    }
    expect(scene.openedExternalUrls).toEqual([]);
  });

  it('reauthenticates on Google disconnect when Cloud requires a fresh session via Google or email code (spec/app/account/google.md, "Story: Disconnect a Google account")', async () => {
    const [linked] = accountScene().googleAccounts;
    const first = await bootAccount({
      signedIn: true,
      googleAccounts: [{ ...linked, connectionId: null, identity: { email: "legacy@alpha.test" } }, linked],
      googleDisconnectReauthRequired: true,
      googleReauthOutcome: "confirmed",
    });
    await waitFor(first.runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 2);
    const [legacy, named] = (await first.runtime.runPromise(Google.Machine.use((m) => m.get()))).links;
    await first.runtime.runPromise(Google.Machine.use((m) => m.send({ type: "askDisconnect", account: legacy.id })));
    await first.runtime.runPromise(Google.Machine.use((m) => m.send({ type: "confirmDisconnect" })));
    await waitFor(first.runtime, Google.Machine, (g) => g.note === "StillConnected" && g.links.length === 2);
    expect([first.scene.googleReauthCalls, first.scene.disconnectedGrantIds]).toEqual([[], []]);

    await first.runtime.runPromise(Google.Machine.use((m) => m.send({ type: "askDisconnect", account: named.id })));
    await first.runtime.runPromise(Google.Machine.use((m) => m.send({ type: "confirmDisconnect" })));
    await waitFor(first.runtime, Google.Machine, (g) => g.note === "Disconnected" && g.links.length === 1);
    expect(first.scene.googleReauthCalls).toEqual([{ method: "google" }]);
    expect(first.scene.disconnectedGrantIds).toEqual(["conn-1"]);

    for (const dispose of disposers.splice(0)) await dispose();
    await closeAll();

    const { alpha, scene, runtime } = await bootAccount({
      signedIn: true,
      methods: { email: true, sms: false, google: false },
      googleDisconnectReauthRequired: true,
    });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 1);
    await openAccountTab(alpha, "Google");
    await vi.waitFor(() => expect(document.body.textContent).toContain("owner@gmail.com"));

    const startDisconnectEmailReauth = async () => {
      await press("Disconnect");
      await vi.waitFor(() => expect(document.body.textContent).toContain("Confirm disconnect"));
      await press("Confirm disconnect");
      await vi.waitFor(() => expect(document.body.textContent).toContain("Confirm it’s you"));
    };

    await startDisconnectEmailReauth();
    expect(scene.googleReauthCalls).toEqual([{ method: "email", email: "owner@alpha.test" }]);
    expect(scene.disconnectedGrantIds).toEqual([]);

    await press("Not now");
    await waitFor(runtime, Google.Machine, (g) => g.work === "Resting" && g.note === "StillConnected" && g.links.length === 1);
    expect(scene.disconnectedGrantIds).toEqual([]);

    await startDisconnectEmailReauth();
    await fill("Confirmation code", "123456");
    await press("Verify code");
    await waitFor(runtime, Google.Machine, (g) => g.note === "Disconnected" && g.links.length === 0);
    expect(scene.disconnectedGrantIds).toEqual(["conn-1"]);
  });

  // spec/app/account/provider.md, "Story: See where my requests go"
  it("tapping the AI tab shows the AI settings without switching provider or asking to switch to Alpha Cloud", async () => {
    const { alpha, runtime } = await bootFreeAccount();

    await drawn(() => alpha.runtime.runPromise(openAccount()));
    await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));

    const modeBefore = runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).aiMode;

    const aiTab = Array.from(document.querySelectorAll('[role="tab"]')).find((el) => el.textContent === "AI") as HTMLElement | undefined;
    expect(aiTab).toBeDefined();
    await drawn(() => {
      aiTab?.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true, button: 0, pointerType: "touch", isPrimary: true }));
      aiTab?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, button: 0 }));
      aiTab?.click();
    });

    expect(document.body.textContent).toContain("Language Model");
    expect(document.body.textContent).toContain("Voice");
    expect(document.body.textContent).not.toContain("Switch to Alpha Cloud?");
    expect(runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).aiMode).toBe(modeBefore);
  });

  // spec/app/account/provider.md, "Story: See where my requests go"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
  it("scopes AccountSheetFrame title styling to the sheet header so ListGroup headings keep caption styles", async () => {
    const { alpha } = await bootFreeAccount();
    await openAccountTab(alpha, "AI");

    const dialog = document.querySelector<HTMLElement>('[role="dialog"]');
    expect(dialog).not.toBeNull();
    expect(dialog?.className).toContain("[&>div:first-child>h2]:text-title");
    expect(dialog?.className).not.toContain("[&_h2]:");

    const headerTitle = dialog?.firstElementChild?.querySelector("h2");
    expect(headerTitle?.textContent).toBe("Account");

    const groupHeading = Array.from(dialog?.querySelectorAll("h2") ?? []).find((el) => el.textContent === "On-device models");
    expect(groupHeading).toBeDefined();
    expect(dialog?.firstElementChild?.contains(groupHeading ?? null)).toBe(false);
    expect(groupHeading?.className).toContain("text-caption");
  });

  it("completes interactive email OTP sign-in when native signInSettled fires before verify resolves, and while a read of the phone's sign-in started before it is still unanswered, keeping Resident unheld for subsequent sign-out (spec/app/account/session.md, \"Story: Store a new sign-in\"; spec/app/account/session.md, \"Story: Sign out\"; spec/app/account/session.md, \"Adopting a sign-in made outside Alpha never ends what is under way\")", async () => {
    const { alpha, scene, runtime } = await bootAccount({
      signedIn: false,
      emitSignInSettledOnVerify: true,
    });
    await waitFor(runtime, Session.Machine, (s) => s.known && s.account === 0 && s.work === "Resting");
    const statusGate = Promise.withResolvers<void>();
    const stopGate = Promise.withResolvers<void>();
    scene.holdSignInStatus = statusGate.promise;
    await seen(false);
    await seen(true);
    await vi.waitFor(() => expect(scene.holdSignInStatus).toBeUndefined());
    await openAccountSheet(alpha);

    scene.holdAgentStop = stopGate.promise;
    await completeEmailOtpSignIn(runtime, "owner@alpha.test", "123456");
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Closed" && s.ended === "HandedOver");
    await waitFor(runtime, Session.Machine, (s) => s.work === "Holding" && !s.deferred);
    statusGate.resolve();
    await drawn(() => statusGate.promise);
    stopGate.resolve();
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting" && s.how === "Email");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && !r.forSignIn);
    expect((await runtime.runPromise(Session.Machine.use((m) => m.get()))).trouble).toBe("Fine");

    await confirmPanelSignOut();
    await waitFor(runtime, Session.Machine, (s) => s.account === 0 && s.notice === "SignedOut" && s.work === "Resting");
    await waitFor(runtime, Resident.Machine, (r) => !r.forSignIn);
    expect(scene.signOutCalls).toBe(1);
  });

  it("shows signing-out progress and refreshes AccountStatus and VerifiedProfileSummary after sign-out and sign-in settle (spec/app/account/session.md, \"Story: Sign out\"; spec/app/account/session.md, \"Story: Hold the account signed in\")", async () => {
    const { alpha, scene, runtime, container } = await bootAccount(
      { signedIn: true, emitSignInSettledOnVerify: true },
      { liveProfile: true },
    );
    const statusText = () => container.querySelector('[data-testid="settings-status"]')?.textContent ?? "";
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    await vi.waitFor(() => expect(statusText()).toContain("owner@alpha.test"));

    await openAccountSheet(alpha);

    const stopGate = Promise.withResolvers<void>();
    scene.holdAgentStop = stopGate.promise;
    await confirmPanelSignOut();
    await waitFor(runtime, Session.Machine, (s) => s.work === "Leaving");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Signing out…"));

    stopGate.resolve();
    await waitFor(runtime, Session.Machine, (s) => s.account === 0 && s.notice === "SignedOut" && s.work === "Resting");
    await vi.waitFor(() => {
      const dialog = document.querySelector('[role="dialog"]')?.textContent ?? "";
      expect(dialog).toContain("Alpha accountSigned out");
      expect(dialog).not.toContain("owner@alpha.test");
    });

    await press("Close Account");
    await waitFor(alpha.runtime, Layers.Machine, (l) => !Layers.listed(l, accountLayer));
    await vi.waitFor(() => expect(statusText()).toContain("Signed out"));
    expect(statusText()).not.toContain("owner@alpha.test");

    await openAccountSheet(alpha);
    await completeEmailOtpSignIn(runtime, "owner@alpha.test", "123456");
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')?.textContent).toContain("owner@alpha.test"));

    await press("Close Account");
    await waitFor(alpha.runtime, Layers.Machine, (l) => !Layers.listed(l, accountLayer));
    await vi.waitFor(() => expect(statusText()).toContain("owner@alpha.test"));
  });

  it("reconciles an external phone sign-out and sign-in on resume (spec/app/account/session.md, \"Story: Keep my sign-in across a restart\")", async () => {
    const { scene, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");

    scene.online = false;
    await runtime.runPromise(AccountShelf.use((s) => s.setOnline(false)));
    scene.signedIn = false;
    await seen(false);
    await seen(true);
    await waitFor(runtime, Session.Machine, (s) => s.account === 0 && s.known && s.work === "Resting");
    expect(scene.signOutCalls).toBe(0);

    scene.online = true;
    await runtime.runPromise(AccountShelf.use((s) => s.setOnline(true)));
    scene.signedIn = true;
    await seen(false);
    await seen(true);
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    expect(scene.signOutCalls).toBe(0);
  });
});

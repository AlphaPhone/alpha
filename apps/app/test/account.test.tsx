// @vitest-environment happy-dom
// spec/app/account/index.md, "Story: Have the agent running"; spec/app/account/session.md, "Story: Hold the account signed in"; spec/app/account/signIn.md, "Story: Sign in with a code"; spec/app/account/provider.md, "Story: Use my own key"; spec/app/account/binding.md, "Story: Use Cloud AI only under the current sign-in and plan"; spec/app/account/plan.md, "Story: Know my plan"; spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/change.md, "Story: Change or cancel my plan"; spec/app/account/codes.md, "Story: Redeem a code"; spec/app/account/google.md, "Story: See my Google accounts"; spec/app/account/access.md, "Story: Decide what the agent may change in Google"; spec/app/account/outside.md, "Story: Keep the agent out of my account"; spec/app/account/records.md, "Story: Restart after a failure that kept records"
import { type Context, Effect, Exit, Layer, type ManagedRuntime, Schema, Stream } from "effect";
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
import { planCommandHeld, rememberCommand } from "../src/account/change.vibe";
import { accountIdNumber } from "../src/account/clock.vibe";
import { codeReceipt, referralReceipt, storedCodes } from "../src/account/codes.vibe";
import { openInvoiceLink } from "../src/account/machines.vibe";
import { AccountStatus, accountPanelOverlay, accountRuntime } from "../src/account/index.tsx";
import { normalizePhoneNumber } from "../src/account/phone.ts";
import { accountLayer, accountProfile, openAccount, profileLive, profileShelf } from "../src/account/profile.vibe";
import { shownSection } from "../src/account/sections.vibe";
import { screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { AI_MODE_KEY, Agent, DEFAULT_LOCAL_MODEL_ID, LLM_MODE_CHOSEN_KEY, LLM_MODE_KEY, LOCAL_MODEL_KEY, PINNED_LOCAL_MODELS, VOICE_MODE_CHOSEN_KEY, VOICE_MODE_KEY, activateLocalModel, readStoredLlmMode, readStoredLocalModel, saveIosAgentHostConfig, saveIosPairedMacName, setLocalLlmMode } from "../src/platform/index.vibe";
import type { Platform } from "../src/platform/platform.vibe";
import type { Alpha, Resident as RootResident } from "../src/runtime/area.tsx";
import { From, rooted, storeKey, together, untimed, whole } from "../src/runtime/index.vibe";
import { SignIn as StartupSignInView, useFirstRun } from "../src/startup/SignIn.tsx";
import { StartupSignIn, checkSignIn, signInClock, signInShelf, startupSignIn } from "../src/startup/signIn.vibe";
import { engagements } from "../src/update/activity.vibe";
import { button, closeAll, drawn, fill, press, pressOnTop, seen, typeInto, underAct } from "./alpha.tsx";
import { type AccountScene, accountPlatform, accountScene, makeSnapshot } from "./fakes/account.ts";
import { rejection } from "./fakes/phone.ts";

const typedCode = Schema.decodeUnknownSync(SignIn.Schemas.SecretCode);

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
  const overlay = accountPanelOverlay.open(alpha, "overlay");
  const container = document.body.appendChild(document.createElement("div"));
  const reactRoot = createRoot(container);
  await drawn(async () => {
    reactRoot.render(
      <>
        <div data-testid="settings-status"><AccountStatus alpha={alpha} /></div>
        {overlay}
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
  await drawn(() => alpha.runtime.runPromise(openAccount("Settings")));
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
  await press("Sign out", "askSignOut");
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
  if (field.id === "account-referral-code" || field.id === "account-redeem-code") {
    await vi.waitFor(() => expect(field.form?.querySelector<HTMLButtonElement>("button[type=submit]")?.disabled).toBe(false));
  }
  await drawn(() => { field.form?.requestSubmit(); });
}

interface IosPluginHeader {
  readonly name: string;
  readonly methods: ReadonlyArray<{ readonly name: string; readonly rtype?: string }>;
}

interface IosCapacitor {
  __alphaIOS?: boolean;
  PluginHeaders?: IosPluginHeader[];
  nativePromise?: (plugin: string, method: string, args: unknown) => Promise<unknown>;
  nativeCallback?: (plugin: string, method: string, args: { eventName?: string; callbackId?: string }, hear?: (data: unknown) => void) => string;
}

/** The `ElizaLocalLlm` plugin as an iOS host lists it for a page that reads its catalog and status. */
const localLlmListing: IosPluginHeader = {
  name: "ElizaLocalLlm",
  methods: [
    { name: "getCatalog", rtype: "promise" },
    { name: "getStatus", rtype: "promise" },
    { name: "addListener" },
    { name: "removeListener" },
  ],
};

/** `ElizaLocalLlm` with no downloadable models listed, `activeModelId` loaded or none, answering `method`. */
function uncataloguedLocalLlm(method: string, activeModelId: string | null, activeEmbeddingModelId: string | null): Promise<unknown> {
  if (method === "getCatalog") {
    return Promise.resolve({
      models: [],
      deviceRamBytes: 8 * 1024 * 1024 * 1024,
      freeDiskBytes: 32 * 1024 * 1024 * 1024,
      engineAvailable: true,
      activeModelId,
      activeEmbeddingModelId,
    });
  }
  if (method === "getStatus") {
    return Promise.resolve({
      engineAvailable: true,
      activeModelId,
      activeEmbeddingModelId,
      state: activeModelId ? "ready" : "idle",
      loadingProgress: activeModelId ? 1 : 0,
      error: null,
    });
  }
  return Promise.resolve({ ok: true });
}

/**
 * Makes the page an iOS host whose `plugins` answer through `answer` and `listen`; a call either leaves unanswered reaches
 * the plugins that were there. Returns the way back to that host.
 */
function attachIosPlugins(
  plugins: readonly IosPluginHeader[],
  answer: (pluginName: string, method: string, payload: Record<string, unknown>) => Promise<unknown> | undefined,
  listen: (pluginName: string, args: { eventName?: string; callbackId?: string }, hear?: (data: unknown) => void) => string | undefined,
): () => void {
  const cap = (globalThis as { Capacitor?: IosCapacitor }).Capacitor!;
  const prevAlphaIos = cap.__alphaIOS;
  const prevHeaders = cap.PluginHeaders;
  const prevPromise = cap.nativePromise;
  const prevCallback = cap.nativeCallback;
  const names = plugins.map((plugin) => plugin.name);
  cap.__alphaIOS = true;
  cap.PluginHeaders = [...(prevHeaders ?? []).filter((header) => !names.includes(header.name)), ...plugins];
  cap.nativePromise = (pluginName, method, args) =>
    answer(pluginName, method, (typeof args === "object" && args !== null ? args : {}) as Record<string, unknown>)
      ?? (prevPromise ? prevPromise(pluginName, method, args) : Promise.reject(new Error(`${pluginName}.${method} unimplemented`)));
  cap.nativeCallback = (pluginName, method, args, hear) =>
    listen(pluginName, args, hear) ?? (prevCallback ? prevCallback(pluginName, method, args, hear) : "");
  return () => {
    if (prevAlphaIos === undefined) delete cap.__alphaIOS;
    else cap.__alphaIOS = prevAlphaIos;
    if (prevHeaders === undefined) delete cap.PluginHeaders;
    else cap.PluginHeaders = prevHeaders;
    if (prevPromise === undefined) delete cap.nativePromise;
    else cap.nativePromise = prevPromise;
    if (prevCallback === undefined) delete cap.nativeCallback;
    else cap.nativeCallback = prevCallback;
  };
}

/** Opens Account on an iOS host, with AccountStatus drawn beside it when `statusHost` is given, runs `check`, then takes it all down. */
async function onIosAccount(alpha: Alpha, detach: () => void, check: (statusHost: HTMLElement) => Promise<void>, showStatus = true): Promise<void> {
  const statusHost = document.body.appendChild(document.createElement("div"));
  const statusRoot = createRoot(statusHost);
  try {
    if (showStatus) {
      await drawn(() => {
        statusRoot.render(<AccountStatus alpha={alpha} />);
      });
    }
    await drawn(() => alpha.runtime.runPromise(openAccount("Settings")));
    await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));
    await check(statusHost);
  } finally {
    await drawn(() => statusRoot.unmount());
    statusHost.remove();
    detach();
    for (const dispose of disposers.splice(0)) await dispose();
  }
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

  it("signs in by email and E.164 phone OTP, enforces resend cooldown, and adopts Google tab return, moving an AI the owner never chose to Alpha Cloud (spec/app/account/signIn.md, \"Story: Sign in with a code\"; spec/app/account/session.md, \"Story: Use Alpha before signing in\")", async () => {
    // spec/app/account/signIn.md, "A restart ends whatever was under way and orphans an open browser visit"
    localStorage.setItem(storeKey(SignIn.Machine.key, 1), JSON.stringify({
      ...SignIn.initial, step: "Second", factor: "Passkey", ticket: 41, attempt: 23,
    }));
    localStorage.setItem(AI_MODE_KEY, "local");
    onTestFinished(() => { for (const key of [LLM_MODE_KEY, AI_MODE_KEY, VOICE_MODE_KEY]) localStorage.removeItem(key); });
    const { alpha, scene, runtime, advance } = await bootAccount({ signedIn: false });
    await waitFor(runtime, Session.Machine, (s) => s.known && s.account === 0);
    expect(await runtime.runPromise(SignIn.Machine.use((m) => m.get()))).toMatchObject({
      step: "Closed", factor: "Totp", ticket: 41, attempt: 23,
    });
    await drawn(() => alpha.runtime.runPromise(openAccount("Settings")));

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

    // spec/app/account/signIn.md, "A code whose ten minutes are over is spent": Account resend falls back to a fresh code after native expiry.
    await advance(600_000);
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code" && s.spent && s.trouble === "CodeSpent");
    scene.signInResendRefusal = "expired";
    await press("Resend code");
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code" && s.attempt === codeState.attempt + 2 && !s.spent && s.trouble === "Fine" && s.work === "Resting");
    expect(scene.sentPhones).toEqual(["+14155550100", "+14155550100"]);
    scene.signInResendRefusal = undefined;

    // spec/app/account/signIn.md, "The phone's answer hands the sign-in over, asks for a second check, counts a wrong code, or ends the attempt"
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "checkCode", code: typedCode("000000"), now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.trouble === "WrongCode" && s.wrong === 1);

    await submitInput("#account-signin-code", "123456");
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Closed" && s.ended === "HandedOver");
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.work === "Resting" && s.how === "Phone");
    await waitFor(runtime, Resident.Machine, (s) => s.phase === "Up" && !s.forSignIn);

    // spec/app/account/session.md, "Signed in to an account whose plan allows AI, a language model or voice the owner never chose runs on Alpha Cloud, and one the owner chose stays where they put it": signed in, the language model and voice the owner never chose move to Alpha Cloud, and the row opens where it is chosen.
    await vi.waitFor(() => expect(panel()).toContain("Signed in"));
    await vi.waitFor(() => expect([panel().includes("Alpha Cloud"), panel().includes("This phone"), panel().includes("Mail, Calendar and Slack need an account."), localStorage.getItem(LLM_MODE_KEY), localStorage.getItem(VOICE_MODE_KEY), runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).aiMode])
      .toEqual([true, false, false, "cloud", "cloud", "cloud"]));
    // spec/app/assistant/context.md, "Story: Know when my words leave the phone"
    await press(/^Language model/, "disclosed");
    await vi.waitFor(() => expect([document.querySelector('[data-tab="provider"]')?.getAttribute("aria-selected"), panel().includes("Language Model")]).toEqual(["true", true]));

    // spec/app/account/signIn.md, "Story: Sign in with Google"
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.google);
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "chooseGoogle", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Browser" && s.tab.open);
    // spec/app/account/signIn.md, "A browser visit that does not come back within ten minutes ends, and its return is then refused": the phone answers the start only when the owner finishes in the browser, which may take minutes
    await advance(120_000);
    expect(await runtime.runPromise(SignIn.Machine.use((m) => m.get()))).toMatchObject({ step: "Browser", tab: { open: true }, trouble: "Fine" });
    scene.credentialId = "cred-google-2";
    scene.emitSignInSettled?.({ request: 99, attempt: 99, verdict: "signed-in-as", credentialId: scene.credentialId, google: "connected" });
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Closed" && s.ended === "HandedOver");
    await waitFor(runtime, Session.Machine, (s) => s.how === "Google" && s.work === "Resting");
  });

  it('keeps the entered code only for its own challenge (spec/app/account/signIn.md, "A typed code is secret, and what the page asks of the phone never carries the sign-in back")', async () => {
    const { alpha, scene, runtime, advance } = await choosingSignIn(
      { signedIn: false, nextCodeRequiresSecondFactor: "totp" }, (s) => s.sms,
    );
    await openAccountSheet(alpha);
    const field = (name: string) => {
      const input = document.querySelector<HTMLInputElement>(`#account-signin-${name}`);
      if (!input) throw new Error(`Missing sign-in field ${name}`);
      return input;
    };
    await drawn(() => typeInto(field("address"), "owner@alpha.test"));
    await press("Phone");
    expect(field("address").value).toBe("");
    await press("Email");
    expect(field("address").value).toBe("owner@alpha.test");
    await press("Send code");
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code" && s.work === "Resting");
    await drawn(() => typeInto(field("code"), "111111"));
    await advance(60_000);
    scene.signInResendRefusal = "unavailable";
    await press("Resend code");
    await waitFor(runtime, SignIn.Machine, (s) => s.trouble === "NotResent");
    expect(field("code").value).toBe("111111");
    scene.signInResendRefusal = undefined;
    await press("Resend code");
    await waitFor(runtime, SignIn.Machine, (s) => s.trouble === "Fine" && s.work === "Resting");
    expect(field("code").value).toBe("");
    await submitInput("#account-signin-code", "123456");
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Second");
    expect(field("second-code").value).toBe("");
    expect(button("Confirm second factor")?.disabled).toBe(true);
    await press("Back");
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose");
    expect(field("address").value).toBe("owner@alpha.test");
    await drawn(() => typeInto(field("address"), ""));
    expect(field("address").value).toBe("");
    expect(button("Send code")?.disabled).toBe(true);
  });

  it("keeps stored sign-in intact when Back interrupts a code or second-factor check (spec/app/account/signIn.md, \"Story: Change my mind\")", async () => {
    const { scene, runtime } = await bootAccount({ signedIn: true, nextCodeRequiresSecondFactor: "totp" });
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    const storedBefore = await runtime.runPromise(Session.Machine.use((m) => m.get()));

    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.readiness.status === "Loaded");
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "sendCode", method: "Email", address: "renew@alpha.test", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code");
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "checkCode", code: typedCode("123456"), now: untimed, online: true })));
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
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "checkCode", code: typedCode("123456"), now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Second" && s.work === "Resting");
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "checkCode", code: typedCode("654321"), now: untimed, online: true })));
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
    // spec/app/account/google.md, "Story: Keep Google to its sign-in"
    const status = Promise.withResolvers<void>();
    const cold = await bootAccount({
      signedIn: true, userId: scene.userId, organizationId: scene.organizationId, credentialId: scene.credentialId,
      holdSignInStatus: status.promise,
      googleAccounts: scene.googleAccounts.map((entry) => ({ ...entry, connectionId: "refreshed-grant" })),
    });
    try {
      await vi.waitFor(() => expect(cold.scene.holdSignInStatus).toBeUndefined());
      await waitFor(cold.runtime, Google.Machine, (g) => g.list.status === "Loading" || g.list.status === "Failed");
    } finally {
      status.resolve();
    }
    await waitFor(cold.runtime, Session.Machine, (s) => s.store.status === "Loaded");
    await waitFor(cold.runtime, Google.Machine, (g) => g.list.status !== "Loading");
    expect(await cold.runtime.runPromise(Google.Machine.use((m) => m.get()))).toMatchObject({
      list: { status: "Loaded" }, links: [{ id: accountIdNumber("refreshed-grant") }],
    });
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

  it.each(["Idle", "Loading", "Failed"])('retires an older provider change stored with %s status without losing the request numbers (spec/app/account/provider.md, "Story: Restart or erase")', async (status) => {
    const key = storeKey(Provider.Machine.key, 1);
    const previous = {
      ...Provider.initial, work: "Using", offer: "SaveText", candidate: true, ticket: 6,
      mode: "CloudAi", text: true, revision: 4, report: { status, ticket: 4 },
    };
    expect(Provider.parseState(previous)).toBeUndefined();
    localStorage.setItem(key, JSON.stringify(previous));
    const { runtime } = await bootAccount();
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    expect(await runtime.runPromise(Provider.Machine.use((m) => m.get()))).toMatchObject({
      work: "Resting", trouble: "Interrupted", candidate: false, ticket: 6,
      holding: false, text: false, report: { ticket: 5 },
    });
    expect(localStorage.getItem(key + ".unreadable")).toBeNull();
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

  it('forgets unsubmitted text credentials when the form closes outside its Cancel button (spec/app/account/provider.md, "Story: Restart or erase")', async () => {
    const { alpha, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    await openAccountTab(alpha, "AI");
    const provider = await runtime.runPromise(Provider.Machine);
    const input = () => document.querySelector<HTMLInputElement>("#account-provider-key");
    await runtime.runPromise(provider.send({ type: "openKeyForm", kind: "TextKey" }));
    await vi.waitFor(() => expect(input()).not.toBeNull());
    const field = input();
    if (!field) throw new Error("Missing text key field");
    await drawn(() => typeInto(field, "csk-not-for-voice"));
    expect(field.value).toBe("csk-not-for-voice");
    await runtime.runPromise(provider.send({ type: "restart" }));
    await waitFor(runtime, Provider.Machine, (p) => !p.form && p.report.status === "Loaded");
    await vi.waitFor(() => expect(input()).toBeNull());
    await runtime.runPromise(provider.send({ type: "openKeyForm", kind: "VoiceKey" }));
    await vi.waitFor(() => expect(input()?.value).toBe(""));
    expect(input()?.autocomplete).toBe("off");
  });

  it('saves only a checked and confirmed provider key beside Cloud (spec/app/account/provider.md, "Story: Use my own key")', async () => {
    let status = { mode: "CloudAi", text: false, voice: false, revision: 1 };
    const dropped: number[] = [];
    const changes: unknown[] = [];
    const { alpha, runtime, scene } = await bootAccount({
      signedIn: true,
      providerKeys: () => ({
        status: ({ ticket }: { ticket: number }) => Promise.resolve({ ticket, ...status }),
        check: ({ ticket, key }: { readonly ticket: number; readonly key: string }) =>
          Promise.resolve({ ticket, verdict: key === "csk-example" ? "Accepted" : "Refused" }),
        drop: ({ ticket }: { readonly ticket: number }) => {
          dropped.push(ticket);
          return Promise.resolve();
        },
        apply: (change: { readonly expected: number; readonly ticket: number }) => {
          changes.push(change);
          if (change.expected !== status.revision) return Promise.reject(new Error("stale"));
          status = { ...status, text: true, revision: status.revision + 1 };
          return Promise.resolve({ ...status, ticket: change.ticket });
        },
      }),
    });
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    await openAccountTab(alpha, "AI");
    const provider = await runtime.runPromise(Provider.Machine);
    const stops = scene.agentStopCalls;
    await runtime.runPromise(provider.send({ type: "openKeyForm", kind: "TextKey" }));
    await submitInput("#account-provider-key", "unsupported");
    await waitFor(runtime, Provider.Machine, (p) => p.trouble === "KeyRefused");
    await submitInput("#account-provider-key", "csk-example");
    await waitFor(runtime, Provider.Machine, (p) => p.candidate && p.choice.showing);
    expect(changes).toEqual([]);
    const declined = await runtime.runPromise(provider.send({ type: "decline" }));
    await vi.waitFor(() => expect(dropped).toEqual([declined.state.ticket]));
    await runtime.runPromise(provider.send({ type: "openKeyForm", kind: "TextKey" }));
    await submitInput("#account-provider-key", "csk-example");
    await waitFor(runtime, Provider.Machine, (p) => p.candidate && p.choice.showing);
    await vi.waitFor(() => expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Save without switching"));
    await runtime.runPromise(provider.send({ type: "saveOnly", directEngine: false }));
    await vi.waitFor(() => expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Keep your current language model"));
    const confirmed = await runtime.runPromise(provider.send({ type: "choose", busy: false, origin: "ByOwner", now: untimed }));
    await waitFor(runtime, Provider.Machine, (p) => p.text && !p.candidate && p.revision === 2);
    expect(changes).toEqual([{ action: "use", ticket: confirmed.state.ticket, expected: 1, kind: "TextKey" }]);
    expect(runtime.runSync(AccountShelf).snapshot()).toMatchObject({ hasTextKey: true, providerMode: "CloudAi" });
    expect(JSON.stringify(localStorage)).not.toContain("csk-example");
    expect(scene.agentStopCalls).toBe(stops);
  });

  it('requires an explicit decision to resume a paused agent engine after key removal (spec/app/account/provider.md, "Story: Use my own key")', async () => {
    localStorage.setItem(LLM_MODE_KEY, "own-key");
    localStorage.setItem(LLM_MODE_CHOSEN_KEY, "true");
    onTestFinished(() => {
      localStorage.removeItem(LLM_MODE_KEY);
      localStorage.removeItem(LLM_MODE_CHOSEN_KEY);
    });
    const changes: unknown[] = [];
    const { alpha, runtime } = await bootAccount({
      signedIn: true,
      providerKeys: () => ({
        status: ({ ticket }: { ticket: number }) => Promise.resolve({ ticket, mode: "Undecided", text: false, voice: false, revision: 3 }),
        check: ({ ticket }: { ticket: number }) => Promise.resolve({ ticket, verdict: "Accepted" }),
        drop: () => Promise.resolve(),
        apply: (request: unknown) => { changes.push(request); return Promise.resolve({}); },
      }),
    });
    await openAccountTab(alpha, "AI");
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    const provider = await runtime.runPromise(Provider.Machine);
    await runtime.runPromise(provider.send({ type: "openKeyForm", kind: "TextKey" }));
    await submitInput("#account-provider-key", "csk-replacement");
    await vi.waitFor(() => expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Cerebras receives your key"));
    const review = await runtime.runPromise(provider.get());
    expect(review).toMatchObject({ mode: "Undecided", text: false, offer: "UseText", candidate: true });
    expect(Provider.canSaveOnly(review, true)).toBe(false);
    expect(Provider.canSaveOnly(review, false)).toBe(true);
    expect(Provider.canChoose(review, false, "ByOwner", 0)).toBe(true);
    expect(document.querySelector("[role=alertdialog]")?.textContent).not.toContain("Save without switching");
    await runtime.runPromise(provider.send({ type: "decline" }));
    expect(changes).toEqual([]);
    expect(runtime.runSync(AccountShelf).snapshot()).toMatchObject({ aiMode: "own-key", hasTextKey: false });
  });

  it('refuses missing, mismatched or regressing status receipts (spec/app/account/provider.md, "Story: See where my requests go")', async () => {
    let reply = "current";
    const { runtime } = await bootAccount({
      signedIn: true,
      providerKeys: () => ({
        status: ({ ticket }: { ticket: number }) => Promise.resolve({
          ...(reply === "absent" ? {} : { ticket: reply === "stale" ? ticket - 1 : ticket }),
          mode: "CloudAi", text: reply === "current", voice: true, revision: reply === "older" ? 1 : 2,
        }),
      }),
    });
    const machine = await runtime.runPromise(Provider.Machine);
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    for (reply of ["absent", "stale", "older", "changed"]) {
      await runtime.runPromise(machine.send({ type: "askReport" }));
      await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Failed");
      expect(runtime.runSync(AccountShelf).snapshot()).toMatchObject({ hasTextKey: true, hasVoiceKey: true, providerRevision: 2 });
    }
  });

  it('does not present missing status as an empty key slot or saving voice as activation (spec/app/account/provider.md, "Story: Use my own key")', async () => {
    let available = false;
    const { alpha, runtime } = await bootAccount({
      signedIn: true,
      providerKeys: () => ({
        status: ({ ticket }: { ticket: number }) => Promise.resolve(available
          ? { ticket, mode: "CloudAi", text: false, voice: false, revision: 1 }
          : { ticket }),
        check: ({ ticket }: { ticket: number }) => Promise.resolve({ ticket, verdict: "Accepted" }),
        drop: () => Promise.resolve(),
      }),
    });
    await openAccountTab(alpha, "AI");
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Failed");
    await vi.waitFor(() => expect(button("Own API Key")?.disabled).toBe(true));
    expect(document.querySelector("[data-alpha-llm-selector]")?.textContent).toContain("Unconfirmed");
    available = true;
    await press("Refresh provider");
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    const provider = await runtime.runPromise(Provider.Machine);
    await runtime.runPromise(provider.send({ type: "openKeyForm", kind: "VoiceKey" }));
    await submitInput("#account-provider-key", "sk_car_example");
    await vi.waitFor(() => expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("leaves your Voice setting unchanged"));
    expect(await runtime.runPromise(provider.get())).toMatchObject({ voice: false, candidate: true });
    await runtime.runPromise(provider.send({ type: "decline" }));
  });

  it('cannot repopulate the account shelf from a status reply after erase (spec/app/account/provider.md, "Story: Restart or erase")', async () => {
    const pending = Promise.withResolvers<unknown>();
    let asked = 0;
    const { runtime } = await bootAccount({
      signedIn: true,
      providerKeys: () => ({
        status: ({ ticket }: { ticket: number }) => { asked = ticket; return pending.promise; },
      }),
    });
    await waitFor(runtime, Session.Machine, (s) => s.known && s.account > 0);
    await vi.waitFor(() => expect(asked).toBeGreaterThan(0));
    await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "erase" })));
    pending.resolve({ ticket: asked, mode: "OwnKey", text: true, voice: true, revision: 2 });
    await drawn(() => runtime.runPromise(Effect.repeat(Effect.yieldNow, { times: 10 })));
    expect(await runtime.runPromise(Provider.Machine.use((m) => m.get()))).toMatchObject({
      report: { status: "Idle" }, text: false, voice: false, mode: "Undecided", revision: 0,
    });
    expect(runtime.runSync(AccountShelf).snapshot()).toMatchObject({
      hasTextKey: false, hasVoiceKey: false, providerMode: "Undecided", providerRevision: 0,
    });
  });

  async function beginTextKeyCheck(
    retired: number[], revision: () => number, check: (input: { ticket: number }) => Promise<{ ticket: number; verdict: string }>,
  ) {
    const { alpha, runtime } = await bootAccount({
      signedIn: true,
      providerKeys: () => ({
        status: ({ ticket }: { ticket: number }) => Promise.resolve({ ticket, mode: "CloudAi", text: false, voice: revision() > 1, revision: revision() }),
        check,
        drop: ({ ticket }: { ticket: number }) => { retired.push(ticket); return Promise.resolve(); },
      }),
    });
    await openAccountTab(alpha, "AI");
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    const machine = await runtime.runPromise(Provider.Machine);
    await runtime.runPromise(machine.send({ type: "openKeyForm", kind: "TextKey" }));
    await submitInput("#account-provider-key", "csk-example");
    return { runtime, machine };
  }

  it('drops a mismatching Accepted reply and checks status again (spec/app/account/provider.md, "Story: Use my own key")', async () => {
    const retired: number[] = [];
    let offered = 0;
    const { runtime, machine } = await beginTextKeyCheck(retired, () => 1, ({ ticket }) => {
      offered = ticket;
      return Promise.resolve({ ticket: ticket + 1, verdict: "Accepted" });
    });
    await waitFor(runtime, Provider.Machine, (p) => p.trouble === "KeyUnchecked" && p.report.status === "Loaded");
    expect(offered).toBeGreaterThan(0);
    await vi.waitFor(() => expect(retired).toEqual([offered + 1]));
    expect(await runtime.runPromise(machine.get())).toMatchObject({
      mode: "CloudAi", work: "Resting", ticket: offered + 1, candidate: false, text: false, choice: { showing: false },
    });
  });

  it('retires a checked candidate when the reviewed revision changes or a hold times out (spec/app/account/provider.md, "Story: Choose Cloud or my key")', async () => {
    const { runtime, machine } = await beginTextKeyCheck([], () => 1,
      ({ ticket }) => Promise.resolve({ ticket, verdict: "Accepted" }));
    await waitFor(runtime, Provider.Machine, (p) => p.candidate && p.choice.showing);
    const checked = await runtime.runPromise(machine.get());
    expect(Provider.canSaveOnly(checked, false)).toBe(true);
    const reading = Provider.askReport(checked).state;
    expect(Provider.canSaveOnly(reading, false)).toBe(false);
    const changed = Provider.reported(reading, reading.report.ticket, true, "CloudAi", false, true, 2);
    expect(Provider.canSaveOnly(changed, false)).toBe(false);
    expect(Provider.canChoose(changed, false, "ByOwner", 0)).toBe(false);
    expect(Provider.decline(changed).out).toEqual([{ tag: "DropKey", ticket: checked.ticket + 1 }]);

    expect(Provider.canChoose(checked, false, "ByOwner", 0)).toBe(true);
    const waiting = Provider.choose(checked, false, "ByOwner", 0).state;
    const using = Provider.agentHeld(waiting, 1).state;
    for (const active of [waiting, using]) {
      const deadline = active.since + Provider.holdLimit;
      expect(Provider.canGiveUp(active, deadline)).toBe(true);
      const timedOut = Provider.giveUp(active, deadline);
      expect(timedOut.out).toEqual([
        { tag: "ReleaseAgent" },
        { tag: "DropKey", ticket: active.ticket + 1 },
        { tag: "ReadProvider", check: active.report.ticket + 1 },
      ]);
      expect(timedOut.state).toMatchObject({
        work: "Resting", candidate: false, holding: false, ticket: active.ticket + 1, report: { status: "Loading" },
      });
      expect(Provider.canUsed(timedOut.state, active.ticket)).toBe(false);
    }
  });

  it('retires a checked candidate on background and rechecks saved keys on return (spec/app/account/provider.md, "Story: Use my own key")', async () => {
    const retired: number[] = [];
    let revision = 1;
    const { runtime, machine: provider } = await beginTextKeyCheck(retired, () => revision,
      ({ ticket }) => Promise.resolve({ ticket, verdict: "Accepted" }));
    await waitFor(runtime, Provider.Machine, (p) => p.choice.showing && p.candidate);
    const checked = await runtime.runPromise(provider.get());
    const visibility = vi.spyOn(document, "visibilityState", "get");
    try {
      visibility.mockReturnValue("hidden");
      document.dispatchEvent(new Event("visibilitychange"));
      await vi.waitFor(() => expect(retired).toEqual([checked.ticket + 1]));
      expect(await runtime.runPromise(provider.get())).toMatchObject({ candidate: false, choice: { showing: false } });
      revision = 2;
      visibility.mockReturnValue("visible");
      document.dispatchEvent(new Event("visibilitychange"));
      await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded" && p.revision === 2);
      expect(runtime.runSync(AccountShelf).snapshot()).toMatchObject({ hasVoiceKey: true, providerRevision: 2 });
    } finally {
      visibility.mockRestore();
    }
  });

  it('drops a late key check when the owner leaves AI settings (spec/app/account/provider.md, "Story: Use my own key")', async () => {
    const pending = Promise.withResolvers<{ ticket: number; verdict: string }>();
    let checked = 0;
    const retired: number[] = [];
    const { runtime, machine } = await beginTextKeyCheck(retired, () => 1, ({ ticket }) => {
      checked = ticket;
      return pending.promise;
    });
    await vi.waitFor(() => expect(checked).toBeGreaterThan(0));
    await selectAccountTab("Overview");
    await vi.waitFor(() => expect(retired).toEqual([checked + 1]));
    pending.resolve({ ticket: checked, verdict: "Accepted" });
    await selectAccountTab("AI");
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded" && p.work === "Resting");
    expect(await runtime.runPromise(machine.get())).toMatchObject({ form: false, text: false, candidate: false, choice: { showing: false } });
  });

  it('refuses a removal receipt changing a different provider slot (spec/app/account/provider.md, "Story: Choose Cloud or my key")', async () => {
    let writes = 0;
    const { alpha, runtime } = await bootAccount({
      signedIn: true,
      providerKeys: () => ({
        status: ({ ticket }: { ticket: number }) => Promise.resolve({ ticket, mode: "CloudAi", text: true, voice: true, revision: 1 }),
        apply: ({ ticket }: { ticket: number }) => {
          writes++;
          return Promise.resolve({ ticket, mode: "CloudAi", text: false, voice: false, revision: 2 });
        },
      }),
    });
    await openAccountTab(alpha, "AI");
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded" && p.voice);
    await runtime.runPromise(Provider.Machine.use((machine) =>
      machine.send({ type: "removeKey", kind: "VoiceKey", busy: false, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded" && p.trouble === "NotRemoved");
    expect(writes).toBe(1);
    expect(runtime.runSync(AccountShelf).snapshot()).toMatchObject({ hasTextKey: true, hasVoiceKey: true, providerRevision: 1 });
  });

  const providerMetadata = "alpha/account/provider-meta@1";
  const localRouting = (raw?: string) => {
    const modes = [LLM_MODE_KEY, AI_MODE_KEY, VOICE_MODE_KEY];
    onTestFinished(() => {
      for (const key of [...modes, providerMetadata, LLM_MODE_CHOSEN_KEY, VOICE_MODE_CHOSEN_KEY]) localStorage.removeItem(key);
    });
    for (const key of modes) localStorage.setItem(key, "local");
    localStorage.setItem(LLM_MODE_CHOSEN_KEY, "false");
    if (raw === undefined) localStorage.removeItem(providerMetadata);
    else localStorage.setItem(providerMetadata, raw);
    return () => [LLM_MODE_CHOSEN_KEY, ...modes].map((key) => localStorage.getItem(key));
  };

  const reviewCloud = async () => {
    const cloud = Array.from(document.querySelectorAll<HTMLButtonElement>("[data-alpha-llm-selector] button"))
      .find((item) => item.textContent === "Alpha Cloud");
    expect(cloud?.disabled).toBe(false);
    await drawn(() => cloud?.click());
    await vi.waitFor(() => expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Switch to Alpha Cloud?"));
  };

  it.each(["TextKey", "VoiceKey"] as const)('does not confirm removal of an unavailable %s from display metadata (spec/app/account/provider.md, "Story: Choose Cloud or my key")', async (kind) => {
    const prior = JSON.stringify({ mode: "CloudAi", text: true, voice: true, revision: 1 });
    const routing = localRouting(prior);
    const { runtime } = await bootFreeAccount();
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    const provider = await runtime.runPromise(Provider.Machine);
    const { state } = await runtime.runPromise(provider.send({ type: "askReport" }));
    await runtime.runPromise(provider.send({
      type: "reported", ticket: state.report.ticket, ok: true, mode: "CloudAi", text: true, voice: true, revision: 1,
    }));
    await runtime.runPromise(provider.send({ type: "removeKey", kind, busy: false, origin: "ByOwner", now: untimed }));
    await waitFor(runtime, Provider.Machine, (p) => p.trouble === "NotRemoved" && p.report.status === "Loaded");
    expect(localStorage.getItem(providerMetadata)).toBe(prior);
    expect(routing()).toEqual(["false", "local", "local", "local"]);
  });

  it.each(["absent", "prior", "replacement"] as const)('refuses Cloud when the mode write fails with %s metadata (spec/app/account/provider.md, "Story: Choose Cloud or my key")', async (slot) => {
    const prior = slot === "absent" ? undefined : JSON.stringify({ mode: "OwnKey", text: true, voice: true, revision: 1 });
    const replacement = JSON.stringify({ mode: "Undecided", text: false, voice: false, revision: 2 });
    const routing = localRouting(prior);
    const sent: string[] = [];
    const { alpha, runtime } = await bootFreeAccount({
      localLlm: () => ({
        status: () => Promise.resolve({ models: [] }),
        setMode: () => { sent.push("native"); return Promise.resolve({ ok: true }); },
      }),
      agentRequest: (request) => {
        if (request.path === "/api/alpha/local-llm/mode") sent.push("agent");
        return Promise.resolve({ status: 200, data: {} });
      },
    });
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    await openAccountTab(alpha, "AI");
    await reviewCloud();
    const write = localStorage.setItem.bind(localStorage);
    let refused = false;
    const blocked = vi.spyOn(localStorage, "setItem").mockImplementation((key, value) => {
      if (key !== LLM_MODE_KEY || value !== "cloud") return write(key, value);
      refused = true;
      if (slot === "replacement") write(providerMetadata, replacement);
      throw new DOMException("full", "QuotaExceededError");
    });
    try {
      await pressOnTop("Confirm");
      await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded" && p.trouble === "NotSelected");
    } finally {
      blocked.mockRestore();
    }
    expect(refused).toBe(true);
    expect(sent).toEqual([]);
    expect(routing()).toEqual(["false", "local", "local", "local"]);
    expect(localStorage.getItem(providerMetadata)).toBe(slot === "replacement" ? replacement : prior ?? null);
    const shelf = runtime.runSync(AccountShelf).snapshot();
    expect(shelf).toMatchObject({
      aiMode: "local", voiceMode: "local", providerMode: "Undecided", hasTextKey: false, hasVoiceKey: false,
      providerRevision: slot === "replacement" ? 2 : slot === "prior" ? 1 : 0,
    });
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && !r.forKey);
  });

  it('keeps the active model when a reviewed own key is unavailable on the phone (spec/app/account/provider.md, "Story: Choose Cloud or my key")', async () => {
    const previous = JSON.stringify({ mode: "OwnKey", text: true, voice: false, revision: 1 });
    const routing = localRouting(previous);
    const { alpha, runtime } = await bootFreeAccount();
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded");
    const provider = await runtime.runPromise(Provider.Machine);
    const { state } = await runtime.runPromise(provider.send({ type: "askReport" }));
    const report = await runtime.runPromise(provider.send({
      type: "reported", ticket: state.report.ticket, ok: true, mode: "OwnKey", text: true, voice: false, revision: 1,
    }));
    expect(Provider.canOffer(report.state, "UseText", "ByAgent")).toBe(false);
    expect(Provider.canOffer(report.state, "UseText", "ByCard")).toBe(false);
    await openAccountTab(alpha, "AI");
    await press("Own API Key");
    await vi.waitFor(() => expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Cerebras receives your key"));
    await pressOnTop("Confirm");
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded" && p.trouble === "NotSelected");
    expect(routing()).toEqual(["false", "local", "local", "local"]);
    expect(localStorage.getItem(providerMetadata)).toBe(previous);
    expect(runtime.runSync(AccountShelf).snapshot()).toMatchObject({
      aiMode: "local", voiceMode: "local", providerMode: "Undecided", hasTextKey: false, providerRevision: 1,
    });
  });

  it.each([
    { mode: "Undecided", changed: false },
    { mode: "CloudAi", changed: false },
    { mode: "Undecided", changed: true },
  ] as const)('reviews Cloud from local before applying it ($mode, changed $changed) (spec/app/account/provider.md, "Story: Choose Cloud or my key")', async ({ mode, changed }) => {
    const saved = { mode, text: false, voice: false, revision: 1 };
    const routing = localRouting(JSON.stringify(saved));
    const { alpha, runtime, scene } = await bootFreeAccount();
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded" && p.mode === mode);
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    await openAccountTab(alpha, "AI");
    const stops = scene.agentStopCalls;
    const initial = ["false", "local", "local", "local"];
    const review = async () => {
      await reviewCloud();
      expect(routing()).toEqual(initial);
      expect(scene.agentStopCalls).toBe(stops);
    };
    await review();
    await pressOnTop("Cancel");
    await waitFor(runtime, Provider.Machine, (p) => !p.choice.showing);
    expect(routing()).toEqual(initial);
    expect(localStorage.getItem(providerMetadata)).toBe(JSON.stringify(saved));
    await review();
    const gate = Promise.withResolvers<void>();
    scene.holdAgentStop = gate.promise;
    try {
      await pressOnTop("Confirm");
      await vi.waitFor(() => expect(scene.holdAgentStop).toBeUndefined());
      expect(routing()).toEqual(initial);
      if (changed) localStorage.setItem(providerMetadata, JSON.stringify({ ...saved, revision: 3 }));
    } finally {
      gate.resolve();
    }
    await waitFor(runtime, Provider.Machine, (p) => p.report.status === "Loaded" && p.work === "Resting" && p.revision === (changed ? 3 : 2));
    const provider = await runtime.runPromise(Provider.Machine.use((m) => m.get()));
    expect(provider.mode).toBe(changed ? mode : "CloudAi");
    expect(provider.trouble).toBe(changed ? "NotSelected" : "Fine");
    expect(Provider.canOffer(provider, "UseCloud", "ByCard")).toBe(changed);
    expect(routing()).toEqual(changed ? initial : ["true", "cloud", "cloud", "local"]);
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && !r.forKey);
  });

  it("honors the 7-day offline grace window and ends sign-in on Cloud 401 (spec/app/account/plan.md, \"Story: Know my plan\")", async () => {
    const { scene, runtime, advance } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member" && Plan.aiOn(p));

    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    scene.online = false;
    await runtime.runPromise(AccountShelf.use((s) => s.setOnline(false)));
    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "checkNow", signIn })));
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");

    // spec/app/account/plan.md, "While Alpha is visible and the account screen shows, or AI is off, the plan is checked again once a minute, at once when it lapsed"
    await advance(31 * 86_400_000);
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Unavailable" && p.offline);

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
    expect(scene.signOutCredential).toBe(scene.credentialId);
  });

  it("keeps a funded account's AI when its hourly answer runs out offline, and checks again once the network is back (spec/app/account/plan.md, \"Story: Keep my plan up to date\")", async () => {
    const { scene, runtime, advance } = await bootFreeAccount();
    scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "free", source: "free", balanceUsdMicros: 5_000_000 });
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "checkNow", signIn })));
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Funded" && p.check.status === "Loaded");
    const funded = await runtime.runPromise(Plan.Machine.use((m) => m.get()));

    // spec/app/account/plan.md, "A member's or funded answer is checked again within a minute of running out, whether or not Alpha is visible": a renewal tried offline is tried again when the network returns.
    await seen(false);
    scene.online = false;
    await advance(funded.until - scene.now - Plan.renewMargin / 2);
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Funded" && p.check.status === "Failed");
    scene.online = true;
    scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "free", source: "free", balanceUsdMicros: 5_000_000 });
    window.dispatchEvent(new Event("online"));
    await waitFor(runtime, Plan.Machine, (p) => p.check.status === "Loaded" && p.until > funded.until);
    await seen(true);

    scene.online = false;
    await advance(3_600_000);
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Grace" && Plan.aiOn(p));

    scene.online = true;
    window.dispatchEvent(new Event("online"));
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Funded");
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
    await drawn(() => alpha.runtime.runPromise(openAccount("Settings")));
    await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));
    await selectAccountTab(label);
  };

  it('rechecks an open account when due and pauses checks while hidden (spec/app/account/plan.md, "Story: Keep my plan up to date")', async () => {
    const { alpha, runtime, scene, advance } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    const read = () => runtime.runPromise(Plan.Machine.use((m) => m.get()));
    const first = (await read()).check.ticket;
    scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "pro_monthly" });
    await advance(Plan.recheckGap);
    expect((await read()).check.ticket).toBe(first);
    await openAccountTab(alpha, "Billing");
    await waitFor(runtime, Plan.Machine, (p) => p.tier === "Pro");
    await advance(Plan.recheckGap - 1);
    expect((await read()).check.ticket).toBe(first + 1);
    scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "plus_monthly" });
    await advance(1);
    await waitFor(runtime, Plan.Machine, (p) => p.tier === "Plus");
    await seen(false);
    await advance(Plan.recheckGap);
    expect((await read()).check.ticket).toBe(first + 2);
    await seen(true);
    await waitFor(runtime, Plan.Machine, (p) => p.check.ticket === first + 3 && p.check.status === "Loaded");
  });

  it('checks one waiting plan when the connection returns (spec/app/account/plan.md, "Story: Keep my plan up to date")', async () => {
    const { runtime, scene } = await bootAccount({ signedIn: true, snapshotStatus: 503 });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Unavailable");
    const read = () => runtime.runPromise(Plan.Machine.use((m) => m.get()));
    const first = (await read()).check.ticket;
    scene.snapshotStatus = 200;
    const online = () => window.dispatchEvent(new Event("online"));
    await seen(false);
    await drawn(online);
    await waitFor(runtime, Plan.Machine, (p) => p.permit);
    expect((await read()).check.ticket).toBe(first);
    await seen(true);
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await drawn(online);
    expect(await read()).toMatchObject({ permit: false, check: { ticket: first + 1 } });
  });

  const reviewAndChoosePro = async (runtime: ReturnType<typeof accountRuntime>, signIn: number) => {
    const offersTicket = (await runtime.runPromise(Billing.Machine.use((m) => m.get()))).offers.ticket;
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "reviewPlan", tier: "Pro", ticket: offersTicket })));
    const reviewed = (await runtime.runPromise(Billing.Machine.use((m) => m.get()))).reviewNumber;
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "choosePlan", tier: "Pro", reviewed, signIn, standing: "Unfunded", origin: "ByOwner", elsewhere: false, now: untimed })));
  };

  const loadOffersAndChoosePro = async (runtime: ReturnType<typeof accountRuntime>, signIn: number) => {
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "askOffers", signIn })));
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    await reviewAndChoosePro(runtime, signIn);
  };

  // spec/app/account/billing.md, "Story: Pay in the browser"
  it.each(["offer", "session"] as const)("keeps the reserved checkout while waiting for the %s", async (stage) => {
    const { runtime, scene } = await bootFreeAccount();
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const request = "/api/v1/subscriptions/checkout";
    const held = Promise.withResolvers<void>();
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "askOffers", signIn })));
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    if (stage === "offer") scene.holdSnapshot = held.promise;
    else scene.holdAccountReply = { target: request, wait: held.promise };
    const read = () => runtime.runPromise(Billing.Machine.use((m) => m.get()));
    try {
      await reviewAndChoosePro(runtime, signIn);
      await vi.waitFor(() => expect(stage === "offer" ? scene.holdSnapshot : scene.holdAccountReply).toBeUndefined());
      const before = await read();
      expect(before.visit.open).toBe(true);
      expect(before.pending).toBe(true);
      expect(Billing.canStopWaiting(before, scene.now)).toBe(false);
      expect(Billing.canCheckPayment(before, scene.now)).toBe(false);
      expect(Billing.canResumed(before, scene.now)).toBe(false);
      expect(scene.openedExternalUrls).toEqual([]);
      expect(scene.billingRequests).toHaveLength(stage === "offer" ? 0 : 1);
      const timeout = before.visit.at + Billing.visitLimit + 1;
      expect(Billing.canVisitTimedOut(before, timeout)).toBe(true);
      const expired = Billing.visitTimedOut(before, timeout).state;
      expect(expired).toMatchObject({ visit: { open: false }, pending: true, unsettled: true, notice: "ConfirmUnknown" });
      expect(Billing.canCheckoutOpened(expired, before.visit.number, signIn, "late", "session", before.pendingEnds, timeout)).toBe(false);
      expect(Billing.quiet(Billing.planAnswered(expired))).toBe(false);
    } finally {
      held.resolve();
    }
    await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual(["https://checkout.stripe.com/session/cs_1"]));
    expect(scene.billingRequests.map((entry) => entry.target)).toEqual([request]);
    const opened = await read();
    expect(Billing.canStopWaiting(opened, scene.now)).toBe(true);
    expect(Billing.canCheckPayment(opened, scene.now)).toBe(true);
  });

  it.each(["completed", "expired"] as const)('ends a %s checkout confirmed on resume before the browser returns (spec/app/account/billing.md, "Story: Pay in the browser")', async (confirmCheckoutStatus) => {
    const { scene, runtime } = await bootFreeAccount({ confirmCheckoutStatus });
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    await loadOffersAndChoosePro(runtime, signIn);
    await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual(["https://checkout.stripe.com/session/cs_1"]));
    const open = await runtime.runPromise(Billing.Machine.use((m) => m.get()));
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "resumed", now: untimed })));
    await waitFor(runtime, Billing.Machine, (b) => b.notice === (confirmCheckoutStatus === "completed" ? "PlanActive" : "CheckoutExpired"));
    const settled = await runtime.runPromise(Billing.Machine.use((m) => m.get()));
    expect(settled.visit.open).toBe(false);
    expect(settled.pending).toBe(false);
    expect(Billing.canReturned(settled, open.visit.number, signIn, open.checkout.session, untimed)).toBe(false);
    expect(scene.openedExternalUrls).toHaveLength(1);
    expect(scene.billingRequests.map((r) => [r.target, r.expectedCredentialId, r.expectedSessionCredentialId])).toEqual([
      ["/api/v1/subscriptions/checkout", scene.credentialId, undefined],
      ["/api/v1/subscriptions/checkout/confirm", scene.credentialId, undefined],
    ]);
    const [start, confirm] = scene.billingRequests;
    const key = new Headers(start.headers).get("idempotency-key");
    expect(key).toBeTruthy();
    expect(JSON.parse(start.body ?? "{}")).toMatchObject({ planKey: "pro_monthly", idempotencyKey: key });
    expect(JSON.parse(confirm.body ?? "{}")).toEqual({ sessionId: "cs_1" });
  });

  // spec/app/account/billing.md, "Reviewing the exact offer costs nothing until the owner continues"
  it.each(["price", "plan", "credential", "expiration"] as const)("refuses checkout if the %s changed since loading offers", async (change) => {
    const { runtime, scene } = await bootFreeAccount();
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "askOffers", signIn })));
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    if (change === "price") scene.offers = scene.offers.map((o) => o.key === "pro_monthly" ? { ...o, amountCents: o.amountCents + 100 } : o);
    if (change === "plan") scene.snapshot = makeSnapshot({ nowMs: scene.now });
    if (change === "credential") scene.credentialId = "new-credential";
    if (change === "expiration") scene.keyExpiresAt = scene.now;
    await reviewAndChoosePro(runtime, signIn);
    await waitFor(runtime, Billing.Machine, (b) => b.visit.number > 0 && !b.visit.open && !b.pending);
    expect(scene.billingRequests).toEqual([]);
    expect(scene.openedExternalUrls).toEqual([]);
  });

  // spec/app/account/billing.md, "Story: Keep billing to its sign-in"
  it.each(["checkout", "portal", "before confirmation", "during confirmation"] as const)("retires the visit on native credential replacement (%s)", async (step) => {
    const { runtime, scene } = await bootFreeAccount();
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const confirming = step === "before confirmation" || step === "during confirmation";
    const gate = Promise.withResolvers<void>();
    if (step !== "before confirmation") {
      const target = confirming ? "/api/v1/subscriptions/checkout/confirm" : `/api/v1/subscriptions/${step}`;
      scene.holdAccountReply = { target, wait: gate.promise };
    }
    try {
      if (step === "portal") await runtime.runPromise(Billing.Machine.use((m) => m.send({
        type: "manageBilling", eligible: true, signIn, origin: "ByOwner", elsewhere: false, now: untimed,
      })));
      else await loadOffersAndChoosePro(runtime, signIn);
      if (confirming) {
        await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual(["https://checkout.stripe.com/session/cs_1"]));
        if (step === "before confirmation") scene.credentialId = "new-credential";
        await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "resumed", now: untimed })));
      }
      if (step !== "before confirmation") {
        await vi.waitFor(() => expect(scene.holdAccountReply).toBeUndefined());
        scene.credentialId = "new-credential";
      }
    } finally {
      gate.resolve();
    }
    await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.confirm.outcome !== "Sent");
    const settled = await runtime.runPromise(Billing.Machine.use((m) => m.get()));
    expect(settled.notice).not.toBe("PlanActive");
    expect(settled.confirm.outcome).not.toBe("Confirmed");
    expect(scene.billingRequests).toHaveLength(step === "during confirmation" ? 2 : 1);
    expect(scene.openedExternalUrls).toHaveLength(confirming ? 1 : 0);
  });

  // spec/app/account/billing.md, "Story: Pay in the browser"
  it('offers sign-in on a fresh-session refusal without reopening Stripe (spec/app/account/billing.md, "Only the signed-in owner can open the billing portal for an eligible account")', async () => {
    const { alpha, scene, runtime } = await bootFreeAccount({ portalStatus: 428 });
    await openAccountTab(alpha, "Billing");
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    await press("Manage billing");
    await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.notice === "BrowserUnopened");
    await vi.waitFor(() => expect(button("Sign in again")).toBeDefined());
    expect(document.body.textContent).not.toContain("Could not open Stripe billing. Try again.");
    await press("Sign in again");
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose");
    expect(scene.billingRequests).toHaveLength(1);
    expect(scene.openedExternalUrls).toEqual([]);
  });

  it("shows the Stripe portal only with evidence of a billing customer", async () => {
    const { alpha, runtime, scene } = await bootFreeAccount({ invoices: [] });
    await openAccountTab(alpha, "Billing");
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    expect(button("Manage billing")).toBeUndefined();
    expect(document.querySelector("#account-funds-amount")).toBeNull();
    expect(scene.billingRequests).toEqual([]);
    scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "pro_monthly" });
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "checkNow", signIn })));
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await press("Manage billing");
    await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual(["https://billing.stripe.com/portal"]));
    // spec/app/account/billing.md, "Coming back to Alpha with a visit open confirms and checks once for that visit"
    const priorRead = (await runtime.runPromise(Plan.Machine.use((m) => m.get()))).check.ticket;
    await seen(false);
    scene.checkout = { returned: "cs_old" };
    await seen(true);
    await vi.waitFor(() => expect(scene.checkout?.returned).toBeNull());
    await vi.waitFor(async () => expect((await runtime.runPromise(Plan.Machine.use((m) => m.get()))).check.ticket).toBe(priorRead + 1));
    await waitFor(runtime, Billing.Machine, (b) => !b.visit.open);
    expect(scene.billingRequests).toHaveLength(1);
  });

  it('keeps a late payment warning with its owner in Billing (spec/app/account/plan.md, "Story: Know my plan"; spec/app/account/billing.md, "Story: Keep billing to its sign-in")', async () => {
    const { now, snapshot } = accountScene();
    if (!snapshot.subscription) throw new Error("Expected a subscription");
    const { alpha, runtime, scene } = await bootAccount({
      now, snapshot: { ...snapshot, subscription: { ...snapshot.subscription, status: "past_due" } },
    });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member" && p.tier === "Plus");
    await openAccountTab(alpha, "Billing");
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    const billingPanel = () => document.querySelector('[role="tabpanel"][data-state="active"]');
    const standing = () => billingPanel()?.querySelector('[role="status"]')?.textContent;
    const paymentWarnings = () => billingPanel()?.textContent?.match(/Payment due/gu) ?? [];
    expect(standing()).toBe("Payment due");
    expect(paymentWarnings()).toHaveLength(1);
    expect(button("Manage billing")).toBeDefined();

    const former = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const delayed = Promise.withResolvers<void>();
    scene.holdSnapshot = delayed.promise;
    scene.userId = "new-owner";
    scene.credentialId = "new-credential";
    scene.snapshot = makeSnapshot({ nowMs: now, planKey: "pro_monthly" });
    try {
      await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "restart" })));
      await waitFor(runtime, Session.Machine, (s) => Session.currentSignIn(s) > former);
      await vi.waitFor(() => expect(scene.holdSnapshot).toBeUndefined());
      expect(paymentWarnings()).toHaveLength(0);
    } finally {
      delayed.resolve();
    }
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member" && p.tier === "Pro");
    expect(standing()).toBe("Active");
    expect(button("Manage billing")).toBeDefined();
  });

  it.each(["account switch", "credential renewal"] as const)('retires invoice rows and delayed reads on %s (spec/app/account/billing.md, "Story: Keep billing to its sign-in")', async (change) => {
    const { runtime, scene } = await bootFreeAccount();
    const shelf = await runtime.runPromise(AccountShelf);
    const owner = () => runtime.runPromise(Session.Machine.use((m) => m.get())).then(Session.currentSignIn);
    const offers = () => runtime.runPromise(Billing.Machine.use((m) => m.get())).then((b) => b.offers);
    const ask = (signIn: number) => runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "askOffers", signIn })));
    const former = await owner();
    await ask(former);
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    const previous = shelf.snapshot().invoices[0];
    const ticket = (await offers()).ticket;
    expect(previous.number).toBe("INV-001");
    await runtime.runPromise(shelf.setInvoiceUrl("https://invoice.stripe.com/i/previous"));
    const delayed = Promise.withResolvers<void>();
    scene.holdInvoices = delayed.promise;
    try {
      await ask(former);
      await vi.waitFor(() => expect(scene.holdInvoices).toBeUndefined());
      if (change === "account switch") scene.userId = "new-owner";
      scene.credentialId = "renewed";
      await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "restart" })));
      await waitFor(runtime, Session.Machine, (s) => Session.currentSignIn(s) > former);
      await waitFor(runtime, Billing.Machine, (b) => b.offers.status !== "Loading");
      expect(shelf.snapshot().invoices).toEqual([]);
      expect(shelf.snapshot().offers).toEqual([]);
      expect(await runtime.runPromise(shelf.invoiceUrl())).toBeUndefined();
    } finally {
      delayed.resolve();
    }
    await drawn(() => runtime.runPromise(Effect.repeat(Effect.yieldNow, { times: 10 })));
    expect(shelf.snapshot().invoices).toEqual([]);
    const current = await owner();
    const url = "https://invoice.stripe.com/i/current";
    scene.invoices = [{ ...previous, number: "INV-002", hostedInvoiceUrl: url }];
    await ask(current);
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    const row = shelf.snapshot().invoices[0];
    const latest = (await offers()).ticket;
    expect(row.number).toBe("INV-002");
    await runtime.runPromise(openInvoiceLink(previous, ticket, former));
    await runtime.runPromise(openInvoiceLink(previous, latest, current));
    await runtime.runPromise(openInvoiceLink(row, ticket, current));
    await runtime.runPromise(openInvoiceLink(row, latest, former));
    expect(scene.openedExternalUrls).toEqual([]);
    await runtime.runPromise(openInvoiceLink(row, latest, current));
    expect(scene.openedExternalUrls).toEqual([url]);
    scene.invoicesUnavailable = true;
    await ask(current);
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    expect(shelf.snapshot().invoices).toEqual([]);
    await runtime.runPromise(openInvoiceLink(row, latest, current));
    expect(scene.openedExternalUrls).toEqual([url]);
  });

  it('keeps the second sign-in’s checkout usable when the first confirmation arrives late (spec/app/account/billing.md, "Story: Keep billing to its sign-in")', async () => {
    const held = Promise.withResolvers<void>();
    const { scene, runtime } = await bootFreeAccount({ checkoutStatus: "embedded", confirmCheckoutStatus: "completed", holdConfirmation: held.promise });
    const free = scene.snapshot;
    const owner = () => runtime.runPromise(Session.Machine.use((m) => m.get())).then(Session.currentSignIn);
    const former = await owner();
    const priorRead = (await runtime.runPromise(Plan.Machine.use((m) => m.get()))).check.ticket;
    await loadOffersAndChoosePro(runtime, former);
    await vi.waitFor(() => expect(scene.holdConfirmation).toBeUndefined());
    scene.userId = "different-owner";
    scene.credentialId = "other-credential";
    scene.snapshot = free;
    scene.checkoutStatus = "open";
    await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "restart" })));
    await waitFor(runtime, Session.Machine, (s) => Session.currentSignIn(s) > former);
    const current = await owner();
    await waitFor(runtime, Plan.Machine, (p) => p.check.ticket > priorRead && p.standing === "Unfunded");
    await loadOffersAndChoosePro(runtime, current);
    await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual(["https://checkout.stripe.com/session/cs_2"]));
    held.resolve();
    await drawn(() => runtime.runPromise(Effect.repeat(Effect.yieldNow, { times: 10 })));
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "stopWaiting", now: untimed })));
    await waitFor(runtime, Billing.Machine, (b) => b.confirm.outcome !== "Sent");
    expect((await runtime.runPromise(Billing.Machine.use((m) => m.get()))).notice).toBe("PlanActive");
  });

  // spec/app/account/plan.md, "Story: Know my plan"; spec/app/account/change.md, "Story: Keep plan changes to their sign-in"
  // spec/app/account/codes.md, "Story: Keep codes to their sign-in"
  it.each(["plan", "refusal", "quote", "payment", "referral"] as const)("drops a delayed %s after native credential replacement before the next resume", async (step) => {
    const { scene, runtime, alpha } = await bootAccount({ signedIn: true, planChangeOutcome: "awaiting_payment" });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await waitFor(runtime, Codes.Machine, (c) => c.authority === scene.credentialId);
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const shelf = await runtime.runPromise(AccountShelf);
    const before = shelf.snapshot();
    const gate = Promise.withResolvers<void>();
    const target = step === "quote" ? "/api/v1/subscriptions/upgrade/review"
      : step === "payment" ? /^\/api\/v1\/subscriptions\/upgrade\/cmd_[a-f0-9]{32}\/payment$/
      : step === "referral" ? "/api/v1/referrals" : "/api/v1/billing/limits";
    scene.holdAccountReply = { target, wait: gate.promise };
    try {
      if (step === "plan" || step === "refusal") {
        scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "pro_monthly", source: "subscription" });
        if (step === "refusal") scene.snapshotStatus = 401;
        await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "checkNow", signIn })));
      } else if (step === "referral") {
        await openAccountTab(alpha, "Billing");
      } else {
        await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "reviewChange", tier: "Pro", member: true,
          tierNow: "Plus", revision: before.snapshot!.subscription!.revision, authorized: true, elsewhere: false })));
        if (step === "payment") {
          await waitFor(runtime, Change.Machine, (c) => c.step === "Quoted");
          await runtime.runPromise(shelf.setInvoiceUrl("https://invoice.stripe.com/i/old"));
          await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "confirmChange", now: untimed, authorized: true })));
        }
      }
      await vi.waitFor(() => expect(scene.holdAccountReply).toBeUndefined());
      scene.credentialId = "replacement-with-same-account";
      gate.resolve();
      if (step === "plan" || step === "refusal") await waitFor(runtime, Plan.Machine, (p) => p.check.status === "Failed");
      else if (step === "referral") await waitFor(runtime, Codes.Machine, (c) => c.referral.status === "Failed");
      else await waitFor(runtime, Change.Machine, (c) => c.step === "Idle");
      const after = shelf.snapshot();
      expect(after.snapshot).toBe(before.snapshot);
      expect(after.subscription).toBe(before.subscription);
      expect(after.referral).toBeUndefined();
      if (step === "quote") expect(after.quote).toBeUndefined();
      expect(await runtime.runPromise(shelf.invoiceUrl())).toBeUndefined();
      expect(scene.openedExternalUrls).toEqual([]);
      expect(scene.signOutCalls).toBe(0);
    } finally {
      gate.resolve();
    }
  });

  const requestProChange = async (alpha: Alpha) => {
    await openAccountTab(alpha, "Billing");
    await press("Switch to Pro", "reviewChange");
    await vi.waitFor(() => expect(button("Email me a code")).toBeDefined());
  };

  // spec/app/account/change.md, "Story: Change or cancel my plan"
  it("checks both owner factors before a panel quote and reconfirms a cancellation", async () => {
    const { alpha, runtime, scene } = await bootAccount({ signedIn: true, nextCodeRequiresSecondFactor: "totp" });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await requestProChange(alpha);
    expect(scene.changeReviews).toBe(0);
    await press("Not now");
    await press("Cancel plan", "askCancel");
    await vi.waitFor(() => expect(button("Confirm cancellation")).toBeDefined());
    await pressOnTop("Confirm cancellation", "cancelPlan");
    await vi.waitFor(() => expect(button("Email me a code")).toBeDefined());
    await press("Email me a code", "askToVerify");
    const field = 'input[aria-label="Confirmation code"]';
    await vi.waitFor(() => expect(button("Send another email")?.disabled).toBe(false));
    // spec/app/account/change.md, "A change needs the owner proven by an emailed code, and a member without one is asked to prove it": an email asked for too soon leaves the code already sent in use.
    await press("Send another email");
    await vi.waitFor(() => expect([scene.googleReauthCalls.length, button("Send another email")?.disabled]).toEqual([2, false]));
    await submitInput(field, scene.expectedCode);
    await vi.waitFor(() => expect(button("Verify authenticator code")).toBeDefined());
    expect(scene.changeRequests).toBe(0);
    await submitInput(field, scene.expectedSecondCode);
    await vi.waitFor(() => expect(button("Confirm cancellation")).toBeDefined());
    expect(scene.changeRequests).toBe(0);
    await pressOnTop("Keep plan");
    await press("Switch to Pro");
    await vi.waitFor(() => expect(button("Confirm change")).toBeDefined());
    expect(scene.changeReviews).toBe(1);
    await pressOnTop("Confirm change", "confirmChange");
    await vi.waitFor(() => expect(scene.changeRequests).toBe(1));
  });

  // spec/app/account/change.md, "Story: Change or cancel my plan"
  it("takes the texted code after another email was asked for too soon", async () => {
    const { alpha, runtime, scene } = await bootAccount({ signedIn: true, nextCodeRequiresSecondFactor: "sms" });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await requestProChange(alpha);
    await press("Email me a code", "askToVerify");
    await submitInput('input[aria-label="Confirmation code"]', scene.expectedCode);
    await vi.waitFor(() => expect(button("Text me a code")?.disabled).toBe(false));
    await press("Text me a code");
    await vi.waitFor(() => expect(button("Send another email")?.disabled).toBe(false));
    await press("Send another email");
    await vi.waitFor(() => expect([scene.googleReauthCalls.length, button("Send another email")?.disabled]).toEqual([2, false]));
    await submitInput('input[aria-label="Confirmation code"]', scene.expectedSecondCode);
    await vi.waitFor(() => expect(button("Confirm change")).toBeDefined());
    expect(scene.factorTexts).toHaveLength(1);
  });

  // spec/app/account/change.md, "Story: Change or cancel my plan"
  it("requires another code if the native verification settles after the challenge expires", async () => {
    const { alpha, runtime, scene, advance } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await requestProChange(alpha);
    await press("Email me a code", "askToVerify");
    const gate = Promise.withResolvers<void>();
    scene.holdReauthentication = gate.promise;
    try {
      await submitInput('input[aria-label="Confirmation code"]', scene.expectedCode);
      await vi.waitFor(() => expect(scene.holdReauthentication).toBeUndefined());
      await advance(600_001);
    } finally {
      gate.resolve();
    }
    await vi.waitFor(() => expect(document.body.textContent).toContain("Couldn’t confirm this account."));
    expect([scene.changeReviews, scene.changeRequests]).toEqual([0, 0]);
  });

  // spec/app/account/change.md, "Nothing is asked of Cloud while an outcome is unknown, until the plan has been checked"
  it.each(["unreadable", "damaged"] as const)("preserves a plan command on retry when the record is %s", async (failure) => {
    const root = rooted(KeyValueStore.layerMemory);
    onTestFinished(() => root.dispose());
    const store = await root.runtime.runPromise(KeyValueStore.KeyValueStore);
    const key = "alpha/account/plan-command";
    const command = { owner: "cred-1", commandId: "cmd_" + "a".repeat(32), subscriptionId: "sub-1", expectedRevision: 1, kind: "upgrade" } as const;
    const original = failure === "damaged" ? "{" : JSON.stringify(command);
    await root.runtime.runPromise(store.set(key, original));
    const guarded = failure === "damaged" ? store : {
      ...store,
      get: () => Effect.fail(new KeyValueStore.KeyValueStoreError({ key, method: "get", message: "read failed" })),
    };
    const retry = { ...command, commandId: "cmd_" + "b".repeat(32) };
    expect(await root.runtime.runPromise(Effect.provideService(planCommandHeld(command.owner), KeyValueStore.KeyValueStore, guarded))).toBe(true);
    expect(await root.runtime.runPromise(Effect.provideService(rememberCommand(retry), KeyValueStore.KeyValueStore, guarded))).toBe(false);
    expect(await root.runtime.runPromise(store.get(key))).toBe(original);
  });

  it.each(["subscription", "credential"] as const)("refuses an owner code after the reviewed %s was replaced", async (replacement) => {
    const { alpha, runtime, scene } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await requestProChange(alpha);
    await press("Email me a code", "askToVerify");
    await vi.waitFor(() => expect(button("Verify code")).toBeDefined());
    if (replacement === "credential") scene.credentialId = "replacement-with-same-account";
    else scene.snapshot = makeSnapshot({ nowMs: scene.now, source: "subscription", planKey: "plus_monthly", revision: scene.snapshot.subscription!.revision + 1 });
    await submitInput('input[aria-label="Confirmation code"]', scene.expectedCode);
    await vi.waitFor(() => expect(document.body.textContent).toContain("Couldn’t confirm this account."));
    expect(scene.changeRequests).toBe(0);
    expect(scene.changeReviews).toBe(0);
    expect(button("Confirm change")).toBeUndefined();
  });

  // spec/app/account/change.md, "Story: Change or cancel my plan"
  it("reopens only the reviewed invoice and checks the existing change without resubmitting", async () => {
    const { alpha, runtime, scene } = await bootAccount({ signedIn: true, planChangeOutcome: "awaiting_payment" });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await requestProChange(alpha);
    await press("Email me a code", "askToVerify");
    await submitInput('input[aria-label="Confirmation code"]', scene.expectedCode);
    await vi.waitFor(() => expect(button("Confirm change")).toBeDefined());
    await pressOnTop("Confirm change", "confirmChange");
    const invoice = "https://invoice.stripe.com/i/upgrade";
    await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual([invoice]));
    await press("Check status");
    await vi.waitFor(() => expect(button("Continue to Stripe")?.disabled).toBe(false));
    expect(button("Switch to Pro")?.disabled).toBe(true);
    await press("Continue to Stripe", "payInvoice");
    await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual([invoice, invoice]));
    await press("Check status");
    await vi.waitFor(() => expect(button("Check plan status")?.disabled).toBe(false));
    const original = scene.changeCommand!;
    scene.changeCommand = { ...original, commandId: "cmd_" + "0".repeat(32), status: "rejected" };
    await press("Check plan status");
    await vi.waitFor(() => expect(button("Check plan status")?.disabled).toBe(false));
    expect(button("Switch to Pro")?.disabled).toBe(true);
    scene.changeCommand = { ...original, status: "rejected" };
    await press("Check plan status");
    await vi.waitFor(() => expect(button("Switch to Pro")?.disabled).toBe(false));
    expect(button("Continue to Stripe")).toBeUndefined();
    expect(scene.changeRequests).toBe(1);
  });

  // spec/app/account/change.md, "Story: Change or cancel my plan"
  it.each(["valid", "wrong command", "stale revision", "wrong invoice origin"] as const)("checks the reviewed upgrade receipt and invoice (%s)", async (fault) => {
    const payment = fault === "valid" || fault === "wrong invoice origin";
    const { scene, runtime } = await bootAccount({
      signedIn: true, planChangeOutcome: payment ? "awaiting_payment" : "succeeded",
      ...(fault === "valid" ? {} : { planChangeFault: fault }),
    });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "reviewChange", tier: "Pro", member: true,
      tierNow: "Plus", revision: scene.snapshot.subscription!.revision, authorized: true, elsewhere: false })));
    await waitFor(runtime, Change.Machine, (c) => c.step === "Quoted");
    await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "confirmChange", now: untimed, authorized: true })));
    await waitFor(runtime, Change.Machine, (c) => c.step === "Idle" && c.attempt.id > 0);
    expect(scene.changeRequests).toBe(1);
    if (fault === "valid") {
      await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual(["https://invoice.stripe.com/i/upgrade"]));
    } else {
      const result = await runtime.runPromise(Change.Machine.use((m) => m.get()));
      expect(result.notice).toBe("OutcomeUnknown");
      expect(await runtime.runPromise(AccountShelf.use((shelf) => shelf.invoiceUrl()))).toBeUndefined();
      expect(scene.openedExternalUrls).toEqual([]);
    }
  });

  // spec/app/account/change.md, "The quote is shown for review; a plan that changed meanwhile is checked again instead"
  it.each(["immediate downgrade", "downgrade charge"] as const)("rejects an unexpected %s before allowing confirmation", async (planChangeFault) => {
    const now = 1_700_000_000_000;
    const { scene, runtime } = await bootAccount({ now, signedIn: true, planChangeFault,
      snapshot: makeSnapshot({ nowMs: now, planKey: "pro_monthly", source: "subscription" }) });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "reviewChange", tier: "Plus", member: true,
      tierNow: "Pro", revision: scene.snapshot.subscription!.revision, authorized: true, elsewhere: false })));
    await waitFor(runtime, Change.Machine, (c) => c.step !== "Quoting");
    const result = await runtime.runPromise(Change.Machine.use((m) => m.get()));
    expect(result.notice).toBe("PlanMoved");
    expect(Change.canConfirmChange(result, now, true)).toBe(false);
    expect(scene.changeRequests).toBe(0);
    expect(scene.openedExternalUrls).toEqual([]);
  });

  it("does not confirm a different quote in place of the one reviewed", async () => {
    const { scene, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    const shelf = await runtime.runPromise(AccountShelf);
    await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "reviewChange", tier: "Pro", member: true,
      tierNow: "Plus", revision: scene.snapshot.subscription!.revision, authorized: true, elsewhere: false })));
    await waitFor(runtime, Change.Machine, (c) => c.step === "Quoted");
    await runtime.runPromise(shelf.update((s) => ({ ...s, quote: s.quote && { ...s.quote, number: s.quote.number + 1 } })));
    await runtime.runPromise(Change.Machine.use((m) => m.send({ type: "confirmChange", now: untimed, authorized: true })));
    await waitFor(runtime, Change.Machine, (c) => c.notice === "NotChanged");
    expect(scene.snapshot.plan.key).toBe("plus_monthly");
  });

  it("handles checkout, plan upgrade/cancel/keep quotes, gift redemption, and referrals (spec/app/account/billing.md, \"Story: Pay in the browser\")", async () => {
    const { alpha, scene, runtime } = await bootFreeAccount();
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));

    await loadOffersAndChoosePro(runtime, signIn);
    await waitFor(runtime, Billing.Machine, (b) => b.visit.open && b.goal === "Subscribe");
    await vi.waitFor(() => expect(scene.openedExternalUrls.some((u) => u.includes("checkout.stripe.com"))).toBe(true));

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
    await vi.waitFor(() => expect(button("Redeem")?.dataset.story).toBe('spec/app/account/codes.md, "Story: Redeem a code"'));
    const gift = document.querySelector<HTMLInputElement>("#account-redeem-code");
    if (!gift) throw new Error("Missing redemption field");
    await drawn(() => typeInto(gift, "gift-50-abc"));
    await vi.waitFor(() => expect(button("Redeem")?.disabled).toBe(false));
    await press("Redeem", "redeem");
    await waitFor(runtime, Codes.Machine, (c) => c.notice === "Redeemed");

    // spec/app/account/codes.md, "Story: Share or apply a referral"
    await runtime.runPromise(Codes.Machine.use((m) => m.send({ type: "readReferral", signIn })));
    await waitFor(runtime, Codes.Machine, (c) => c.referral.status === "Loaded");
    const shelfSnap = runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot())));
    expect(shelfSnap.referral?.code).toBe("ALPHA-REF");

    const referral = document.querySelector<HTMLInputElement>("#account-referral-code");
    if (!referral) throw new Error("Missing referral field");
    expect(button("Apply referral")?.dataset.story).toBe('spec/app/account/codes.md, "Story: Share or apply a referral"');
    expect(button("Apply referral")?.disabled).toBe(true);
    await drawn(() => typeInto(referral, "FRIEND-2026"));
    await vi.waitFor(() => expect(button("Apply referral")?.disabled).toBe(false));
    await press("Apply referral", "applyReferral");
    await waitFor(runtime, Codes.Machine, (c) => c.notice === "ReferralApplied");
    expect(scene.codeCredentials).toEqual([scene.credentialId, scene.credentialId]);
  });

  // spec/app/account/codes.md, "Story: Share or apply a referral"
  it.each([
    { status: 409, error: "referral_already_applied", notice: "ReferralUsed", message: "Referral already applied" },
    { status: 409, error: "billing_state_conflict", notice: "ReferralRefused", message: "Couldn’t apply referral" },
    { status: 404, error: "not_found", notice: "ReferralInvalid", message: "Invalid referral code" },
    { status: 503, error: "service_unavailable", notice: "OutcomeUnknown", message: "Couldn’t confirm this code" },
  ])("reports the referral outcome for $error in Billing", async ({ status, error, notice, message }) => {
    const { alpha, scene, runtime } = await bootFreeAccount({ applyReferralFailure: { status, error } });
    await openAccountTab(alpha, "Billing");
    await submitInput("#account-referral-code", "FRIEND-2026");
    await waitFor(runtime, Codes.Machine, (c) => c.notice !== "Quiet");
    expect((await runtime.runPromise(Codes.Machine.use((m) => m.get()))).notice).toBe(notice);
    expect(scene.codeCredentials).toEqual([scene.credentialId]);
    await vi.waitFor(() => expect(document.body.textContent).toContain(message));
  });

  // spec/app/account/codes.md, "One code is under way at a time, none while any outcome is unknown, and a code whose outcome was unknown is never sent again"
  it.each(["redeem", "applyReferral"] as const)("keeps an uncertain %s disabled after a plan recheck", async (type) => {
    const gift = type === "redeem";
    const { alpha, runtime, scene } = await bootFreeAccount(gift
      ? { redeemOutcome: "unavailable" }
      : { applyReferralFailure: { status: 503, error: "service_unavailable" } });
    await openAccountTab(alpha, "Billing");
    const fieldId = gift ? "#account-redeem-code" : "#account-referral-code";
    const label = gift ? "Redeem" : "Apply referral";
    const original = gift ? "ABCD-2345-EFGH-6789" : "FRIEND-2026";
    await submitInput(fieldId, original);
    await waitFor(runtime, Codes.Machine, (c) => c.notice === "OutcomeUnknown" && !c.unsettled);
    const prior = await runtime.runPromise(Codes.Machine.use((m) => m.get()));
    const input = document.querySelector<HTMLInputElement>(fieldId);
    if (!input?.form) throw new Error("Expected the code form");
    const blocked = gift ? "abcd2345efgh6789" : "  friend-2026 ";
    await drawn(() => typeInto(input, blocked));
    await vi.waitFor(() => expect(input.getAttribute("aria-invalid")).toBe("true"));
    expect(button(label)?.disabled).toBe(true);
    await drawn(() => input.form?.requestSubmit());
    await drawn(() => button(label)?.click());
    expect(input.value).toBe(blocked);
    expect(scene.codeCredentials).toEqual([scene.credentialId]);
    const after = await runtime.runPromise(Codes.Machine.use((m) => m.get()));
    expect([after.redeem.id, after.apply.id]).toEqual([prior.redeem.id, prior.apply.id]);
    expect(document.body.textContent).not.toContain("Rechecking plan…");

    scene.redeemOutcome = "ok";
    delete scene.applyReferralFailure;
    await drawn(() => typeInto(input, gift ? "ABCD-2345-EFGH-6790" : "FRIEND-2027"));
    await vi.waitFor(() => expect(button(label)?.disabled).toBe(false));
    await press(label, type);
    await waitFor(runtime, Codes.Machine, (c) => c.notice === (gift ? "Redeemed" : "ReferralApplied"));
    expect(scene.codeCredentials).toEqual([scene.credentialId, scene.credentialId]);
  });

  // spec/app/account/codes.md, "One code is under way at a time, none while any outcome is unknown, and a code whose outcome was unknown is never sent again"
  it("lets an existing member retry a failed plan read without resending the code", async () => {
    const { alpha, runtime, scene } = await bootAccount({ redeemOutcome: "unavailable" });
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member");
    await openAccountTab(alpha, "Billing");
    scene.snapshotStatus = 503;
    await submitInput("#account-redeem-code", "ABCD-2345-EFGH-6789");
    await waitFor(runtime, Codes.Machine, (c) => c.unsettled);
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member" && p.check.status === "Failed");
    const retry = () => button("Retry plan check");
    await vi.waitFor(() => expect(retry()?.disabled).toBe(false));
    const held = Promise.withResolvers<void>();
    scene.holdSnapshot = held.promise;
    scene.snapshotStatus = 200;
    try {
      await drawn(() => retry()?.click());
      await vi.waitFor(() => expect(scene.holdSnapshot).toBeUndefined());
      await vi.waitFor(() => expect(retry()?.disabled).toBe(true));
      expect(document.body.textContent).toContain("Rechecking plan…");
      expect(scene.codeCredentials).toEqual([scene.credentialId]);
    } finally {
      held.resolve();
    }
    await waitFor(runtime, Codes.Machine, (c) => !c.unsettled);
    expect(retry()).toBeUndefined();
    expect(scene.codeCredentials).toEqual([scene.credentialId]);
  });

  // spec/app/account/codes.md, "Story: Keep codes to their sign-in"
  it.each(["redeem", "applyReferral"] as const)('keeps only the receipt during and after %s (spec/app/account/codes.md, "Story: Keep codes to their sign-in")', async (type) => {
    const gift = type === "redeem";
    const raw = gift ? "ABCD-2345-EFGH-6789" : "  Friend-2026  ";
    const value = gift ? "ABCD2345EFGH6789" : "FRIEND-2026";
    const { scene, runtime, root } = await bootFreeAccount({ expectedSubmittedCode: value });
    const codes = await runtime.runPromise(Codes.Machine);
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const digest = await codeReceipt(scene.credentialId, value);
    const store = await root.runtime.runPromise(KeyValueStore.KeyValueStore);
    const verify = async () => {
      const state = await runtime.runPromise(codes.get());
      expect(gift ? state.redeemCode : state.applyCode).toBe(digest);
      const kept = await root.runtime.runPromise(store.get(storeKey(Codes.Machine.key, 1)));
      expect(kept).toContain(digest);
      expect(kept).not.toContain(value);
      expect(kept).not.toContain(raw);
    };
    const gate = Promise.withResolvers<void>();
    const target = gift ? "/api/v1/subscription/redeem" : "/api/v1/referrals/apply";
    scene.holdAccountReply = { target, wait: gate.promise };
    try {
      const event = { type, signIn, code: raw, origin: "ByOwner", elsewhere: false } as const;
      if (gift) await runtime.runPromise(codes.send(event));
      else await runtime.runPromise(codes.receive(event));
      await vi.waitFor(() => expect(scene.holdAccountReply).toBeUndefined());
      await verify();
    } finally {
      gate.resolve();
    }
    await waitFor(runtime, Codes.Machine, (c) => c.notice === (gift ? "Redeemed" : "ReferralApplied"));
    await verify();
  });

  it('replaces old plaintext codes without forgetting unknown results (spec/app/account/codes.md, "Story: Keep codes to their sign-in")', async () => {
    const key = storeKey(Codes.Machine.key, 1);
    const raw = "abcd-2345-efgh-6789";
    const owner = "cred-1";
    const first = Codes.applyReferral(Codes.bind(Codes.initial, owner), "friend-2026", 1, "ByOwner", false).state;
    const lost = Codes.planAnswered(Codes.referralApplied(first, first.apply.id, "CodeUnknown").state);
    const gift = Codes.redeem(lost, raw, 1, "ByOwner", false).state;
    localStorage.setItem(key, JSON.stringify(Codes.redeemed(gift, gift.redeem.id, false, false).state));
    const root = rooted(Layer.provide(storedCodes(key), KeyValueStore.layerStorage(() => localStorage)));
    try {
      const before = await root.runtime.runPromise(Codes.Machine.use((m) => m.get()));
      const canonical = await codeReceipt(owner, "ABCD2345EFGH6789");
      const referral = await codeReceipt(owner, "FRIEND-2026");
      expect(before).toMatchObject({ authority: owner, unsettled: true, redeemCode: canonical, applyCode: referral });
      const checked = Codes.planAnswered(before);
      expect(Codes.canRedeem(checked, canonical, 1, "ByOwner", false)).toBe(false);
      expect(Codes.canApplyReferral(checked, referral, 1, "ByOwner", false)).toBe(false);
      expect(localStorage.getItem(key)).toContain(canonical);
      expect(localStorage.getItem(key)).not.toContain(raw);
      expect(localStorage.getItem(key)).not.toContain("FRIEND-2026");
      expect(localStorage.getItem(key)).not.toContain("friend-2026");
    } finally {
      await root.dispose();
    }
  });

  // spec/app/account/codes.md, "After a lost referral answer or an interrupted submission, the plan check never releases that same code"
  it("preserves compact referral receipts and excludes secrets from rejected inputs", async () => {
    const { scene, runtime, root } = await bootFreeAccount();
    const codes = await runtime.runPromise(Codes.Machine);
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const key = storeKey(Codes.Machine.key, 1);
    const store = await root.runtime.runPromise(KeyValueStore.KeyValueStore);
    const raw = "bBc2A31E03";
    const digest = await codeReceipt(scene.credentialId, raw.toLowerCase());
    const prior = Codes.applyReferral(Codes.bind(Codes.initial, scene.credentialId), digest, signIn, "ByOwner", false).state;
    const previous = Codes.planAnswered(Codes.referralApplied(prior, prior.apply.id, "CodeUnknown").state);
    await root.runtime.runPromise(store.set(key, JSON.stringify(previous)));
    for (const code of [raw, raw.toUpperCase(), raw.toLowerCase()]) {
      const denied = await runtime.runPromiseExit(codes.receive({ type: "applyReferral", signIn, code, origin: "ByOwner", elsewhere: false }));
      expect(Exit.isFailure(denied)).toBe(true);
      expect(JSON.stringify(denied)).not.toContain(code);
      expect(await referralReceipt(scene.credentialId, raw, [await codeReceipt(scene.credentialId, code)])).toBe(await codeReceipt(scene.credentialId, code));
    }
    const malformed = await runtime.runPromiseExit(codes.receive({ type: "applyReferral", code: raw }));
    expect(Exit.isFailure(malformed)).toBe(true);
    expect(JSON.stringify(malformed)).not.toContain(raw);
    expect(scene.codeCredentials).toEqual([]);
    expect((await runtime.runPromise(codes.get())).apply.id).toBe(prior.apply.id);
  });

  // spec/app/account/codes.md, "After a lost referral answer or an interrupted submission, the plan check never releases that same code"
  it("does not retire a later unknown attempt on an earlier full-panel plan read", async () => {
    const { scene, runtime, root } = await bootFreeAccount();
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const plan = await runtime.runPromise(Plan.Machine);
    const codes = await runtime.runPromise(Codes.Machine);
    const store = await root.runtime.runPromise(KeyValueStore.KeyValueStore);
    const key = storeKey(Codes.Machine.key, 1);
    const digest = await codeReceipt(scene.credentialId, "BBC2A31E03");
    const started = Codes.applyReferral(Codes.bind(Codes.initial, scene.credentialId), digest, signIn, "ByOwner", false).state;
    const lost = Codes.referralApplied(started, started.apply.id, "CodeUnknown").state;
    const first = Promise.withResolvers<void>();
    const second = Promise.withResolvers<void>();
    try {
      scene.holdSnapshot = first.promise;
      await runtime.runPromise(plan.send({ type: "checkNow", signIn }));
      await vi.waitFor(() => expect(scene.holdSnapshot).toBeUndefined());
      await root.runtime.runPromise(store.set(key, JSON.stringify(lost)));
      first.resolve();
      await waitFor(runtime, Plan.Machine, (p) => p.check.status === "Loaded");
      scene.holdSnapshot = second.promise;
      await runtime.runPromise(plan.send({ type: "checkNow", signIn }));
      await vi.waitFor(() => expect(scene.holdSnapshot).toBeUndefined());
      expect((await runtime.runPromise(codes.get())).unsettled).toBe(true);
      second.resolve();
      await waitFor(runtime, Codes.Machine, (c) => !c.unsettled && c.unknown.includes(digest));
      expect(Codes.canApplyReferral(await runtime.runPromise(codes.get()), digest, signIn, "ByOwner", false)).toBe(false);
    } finally {
      first.resolve();
      second.resolve();
    }
  });

  // spec/app/account/codes.md, "One code is under way at a time, none while any outcome is unknown, and a code whose outcome was unknown is never sent again"
  it.each(["redeem", "applyReferral"] as const)("refuses %s when its reservation could only be kept in memory", async (type) => {
    const { scene, runtime, alpha } = await bootFreeAccount();
    await openAccountTab(alpha, "Billing");
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const codes = await runtime.runPromise(Codes.Machine);
    const key = storeKey(Codes.Machine.key, 1);
    const write = localStorage.setItem.bind(localStorage);
    let rejected = 0;
    const blocked = vi.spyOn(localStorage, "setItem").mockImplementation((name, value) => {
      if (name !== key) return write(name, value);
      rejected += 1;
      throw new DOMException("full", "QuotaExceededError");
    });
    const code = type === "redeem" ? "ABCD-2345-EFGH-6789" : "BBC2A31E03";
    const request = { type, signIn, code, origin: "ByOwner", elsewhere: false } as const;
    try {
      await drawn(() => runtime.runPromise(codes.send(request)));
      await waitFor(runtime, Codes.Machine, (c) => c.notice === (type === "redeem" ? "NotRedeemed" : "ReferralRefused"));
      await vi.waitFor(() => expect(document.body.textContent).toContain("Couldn’t save the code request"));
      expect(rejected).toBeGreaterThan(0);
      expect(scene.codeCredentials).toEqual([]);
    } finally {
      blocked.mockRestore();
    }
    await drawn(() => runtime.runPromise(codes.send(request)));
    await waitFor(runtime, Codes.Machine, (c) => c.notice === (type === "redeem" ? "Redeemed" : "ReferralApplied"));
    expect(scene.codeCredentials).toEqual([scene.credentialId]);
  });

  // spec/app/account/codes.md, "Story: Keep codes to their sign-in"
  it("clears unsubmitted codes when a billing credential is replaced", async () => {
    const { alpha, scene, runtime } = await bootFreeAccount();
    await openAccountTab(alpha, "Billing");
    const fields = ["#account-redeem-code", "#account-referral-code"];
    const inputs = () => fields.map((selector) => document.querySelector<HTMLInputElement>(selector));
    await vi.waitFor(() => expect(inputs().every(Boolean)).toBe(true));
    const defaults = inputs().map((field) => field?.value);
    const drafts = ["GIFT-ALPHA", "REF-123"];
    for (const [index, field] of inputs().entries()) {
      if (field) await drawn(() => typeInto(field, drafts[index]));
    }
    expect(inputs().map((field) => field?.value)).toEqual(drafts);
    scene.credentialId = "replacement-credential";
    await drawn(() => runtime.runPromise(Session.Machine.use((m) => m.send({ type: "restart" }))));
    await waitFor(runtime, Codes.Machine, (c) => c.authority === scene.credentialId);
    await waitFor(runtime, Plan.Machine, (p) => p.standing === "Unfunded");
    await vi.waitFor(() => expect(inputs().map((field) => field?.value)).toEqual(defaults));
    expect(scene.codeCredentials).toEqual([]);
  });

  // spec/app/account/codes.md, "Redemption belongs to one native credential, including between restarts"
  it.each(["redeem", "applyReferral"] as const)("binds %s to the credential before and after the request", async (type) => {
    const { scene, runtime } = await bootAccount({ signedIn: true });
    const reviewed = scene.credentialId;
    await waitFor(runtime, Codes.Machine, (c) => c.authority === reviewed);
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const send = () => runtime.runPromise(Codes.Machine.use((m) => m.send({ type, signIn, code: "TEST-1234", origin: "ByOwner", elsewhere: false })));
    scene.credentialId = "changed-before-dispatch";
    await send();
    await waitFor(runtime, Codes.Machine, (c) => c.notice === (type === "redeem" ? "NotRedeemed" : "ReferralRefused"));
    expect(scene.codeCredentials).toEqual([]);
    scene.credentialId = reviewed;
    const gate = Promise.withResolvers<void>();
    const target = type === "redeem" ? "/api/v1/subscription/redeem" : "/api/v1/referrals/apply";
    scene.holdAccountReply = { target, wait: gate.promise };
    try {
      await send();
      await vi.waitFor(() => expect(scene.holdAccountReply).toBeUndefined());
      scene.credentialId = "changed-before-reply";
      gate.resolve();
      await waitFor(runtime, Codes.Machine, (c) => c.notice === "OutcomeUnknown");
      expect(scene.codeCredentials).toEqual([reviewed]);
    } finally {
      gate.resolve();
    }
  });

  it.each([
    { organizationId: "org:division", userId: "user", retained: true },
    { organizationId: "org", userId: "division:user", retained: false },
    { organizationId: "other", userId: "user", retained: false },
  ])("restores earlier mail and calendar switches only for their verified owner ($organizationId, $userId), leaving Drive off (spec/app/account/access.md)", async ({ organizationId, userId, retained }) => {
    const exactKey = `alpha/account/google-access/${encodeURIComponent(JSON.stringify(["org:division", "user"]))}@2`;
    const unverifiedKey = `alpha/account/google-access/${accountIdNumber(`${organizationId}:${userId}`)}@1`;
    const earlier = JSON.stringify({ mail: true, calendar: true });
    const unverified = JSON.stringify({ mail: true, calendar: true, drive: true });
    localStorage.setItem(exactKey, earlier);
    localStorage.setItem(unverifiedKey, unverified);

    const { runtime, scene } = await bootAccount({ signedIn: true, organizationId, userId });
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    await waitFor(runtime, Access.Machine, (a) => a.read.ticket > 1 && a.read.status === "Loaded");
    const access = await runtime.runPromise(Access.Machine.use((m) => m.get()));
    expect(Access.shown(access)).toEqual({ mail: retained, calendar: retained, drive: false });
    expect(scene.agentConsentCalls).toContainEqual({
      gmailChanges: retained, calendarEdits: retained, driveChanges: false, expectedCredentialId: scene.credentialId,
    });
    expect(localStorage.getItem(exactKey)).toBe(earlier);
    expect(localStorage.getItem(unverifiedKey)).toBe(unverified);
  });

  it("refuses a Drive change when the phone credential has changed since the account was reviewed", async () => {
    const { scene, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Session.Machine, (s) => s.known && s.account > 0 && s.work === "Resting");
    await waitFor(runtime, Access.Machine, (a) => a.read.ticket > 1 && a.read.status === "Loaded");
    const reviewed = scene.credentialId;
    scene.agentConsentCalls.length = 0;
    scene.credentialId = "replacement-credential";
    await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which: "DriveChanges", on: true }, From.owner)));
    await waitFor(runtime, Access.Machine, (a) => a.ticket > 0 && a.read.status === "Loaded" && !a.saving);
    const access = await runtime.runPromise(Access.Machine.use((m) => m.get()));
    expect(Access.shown(access).drive).toBe(false);
    expect(scene.agentConsentCalls).toEqual([
      { gmailChanges: false, calendarEdits: false, driveChanges: true, expectedCredentialId: reviewed },
    ]);
  });

  // spec/app/assistant/context.md, "An open Account panel reports its fixed section and tab name, and never while signing in"
  it.each([true, false])("keeps the Google list private even when it is empty (connected=%s)", async (connected) => {
    const { alpha, runtime, container, scene } = await bootAccount({ signedIn: true, ...(connected ? {} : { googleAccounts: [] }) });
    container.setAttribute("data-alpha-shell-page", "");
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === Number(connected));
    await openAccountTab(alpha, "Google");
    await vi.waitFor(() => {
      const panel = [...document.querySelectorAll("[data-screen-withheld]")].find((el) => el.textContent?.includes("Connected accounts"));
      const words = panel?.textContent ?? "";
      expect(words.includes("Connected accounts")).toBe(true);
      expect(words.includes("No Google accounts")).toBe(!connected);
      if (connected) {
        const address = scene.googleAccounts[0]?.identity?.email;
        expect(Boolean(address && words.includes(address))).toBe(true);
      }
    });
    const visible = screenShown("settings", 1, false, true, false)?.description;
    expect(visible?.view).toBe("settings");
    expect(visible?.controls.some(({ label }) => label === "Close Account")).toBe(true);
    expect(/@|Connected accounts|No Google accounts|Connect Google|Disconnect/iu.test(JSON.stringify(visible))).toBe(false);
    expect(scene.disconnectedGrantIds).toEqual([]);
    expect(scene.googleConnectCapabilities).toEqual([]);
  });

  it("manages connected Google accounts, narrowing notices, disconnect sync pause, and agent write toggles (spec/app/account/google.md, \"Story: See my Google accounts\")", async () => {
    const { alpha, scene, runtime, container } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 1);
    await waitFor(runtime, Access.Machine, (a) => a.read.status === "Loaded");
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    const firstLink = (await runtime.runPromise(Google.Machine.use((m) => m.get()))).links[0];
    const firstId = firstLink.id;

    // spec/app/account/outside.md, "Story: Keep the agent out of my account"
    container.setAttribute("data-alpha-shell-page", "");
    await openAccountTab(alpha, "Google");
    await vi.waitFor(() => expect(button("Disconnect")?.disabled).toBe(false));
    const account = screenShown("settings", 1, false, true, false);
    const visit = screenVisit(account, "Press Close Account");
    expect(screenRunNow({ type: "screen_press", label: "Close Account" }, false, visit)).toBe("ControlRunsNow");
    expect(JSON.stringify(account?.description)).not.toContain("owner@gmail.com");
    for (const label of ["Connect Google", "Disconnect", "Gmail changes", "Calendar edits", "Drive changes"]) {
      const pressControl = { type: "screen_press", label } as const;
      expect(screenRunNow(pressControl, false, visit)).toBe("ControlNotRun");
      expect(screenRunNow(pressControl, true, visit)).toBe("ControlNotRun");
    }

    // spec/app/account/access.md, "Story: Decide what the agent may change in Google"
    scene.agentConsentCalls.length = 0;
    await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which: "MailChanges", on: true }, From.owner)));
    await waitFor(runtime, Access.Machine, (a) => Access.shown(a).mail && !Access.shown(a).calendar && !a.saving);
    await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which: "CalendarEdits", on: true }, From.owner)));
    await waitFor(runtime, Access.Machine, (a) => Access.shown(a).mail && Access.shown(a).calendar && !a.saving);
    await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which: "DriveChanges", on: true }, From.owner)));
    await waitFor(runtime, Access.Machine, (a) => Access.shown(a).drive && !a.saving);
    expect(scene.agentConsentCalls).toEqual([
      { gmailChanges: true, calendarEdits: false, driveChanges: false, expectedCredentialId: scene.credentialId },
      { gmailChanges: true, calendarEdits: true, driveChanges: false, expectedCredentialId: scene.credentialId },
      { gmailChanges: true, calendarEdits: true, driveChanges: true, expectedCredentialId: scene.credentialId },
    ]);

    // spec/app/account/google.md, "Story: Connect a Google account"
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: true, modify: false, send: false, driveRead: false, driveWrite: false, signIn, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Google.Machine, (g) => g.tab.open);
    await vi.waitFor(() => expect(scene.openedExternalUrls.some((u) => u.startsWith("https://accounts.google.com/o/oauth2/v2/auth"))).toBe(true));
    expect(scene.googleConnectCapabilities[0]).not.toContain("google.drive.write");
    expect(scene.googleConnectCapabilities[0]).not.toContain("google.drive.read");
    expect(scene.googleConnectRedirectUrls).toEqual([
      expect.stringMatching(/^https:\/\/cloud\.alphaphone\.dev\/alphaphone\/connect\/return\?state=[A-Za-z0-9_-]{43}$/),
    ]);
    const existingGoogle = scene.googleAccounts[0];
    scene.googleAccounts = [{ ...existingGoogle, grantedCapabilities: ["google.basic_identity", "google.gmail.triage"] }];
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "stopWaiting" })));
    await waitFor(runtime, Google.Machine, (g) => g.note === "Narrowed" && !Google.maySend(g, firstId));

    // spec/app/account/google.md, "Story: Disconnect a Google account"
    await press("Disconnect");
    await vi.waitFor(() => expect(button("Confirm disconnect")?.disabled).toBe(false));
    const review = screenShown("settings", 2, false, true, false);
    expect(JSON.stringify(review?.description ?? {})).not.toContain("owner@gmail.com");
    expect(screenRunNow({ type: "screen_press", label: "Confirm disconnect" }, false,
      screenVisit(review, "Press Confirm disconnect"))).toBe("ControlNotRun");
    expect(scene.disconnectedGrantIds).toEqual([]);
    // spec/app/account/google.md, "Only a disconnect the readback confirmed leaves an account's sync paused"
    scene.googleManagementUnavailable = true;
    await press("Confirm disconnect");
    await waitFor(runtime, Google.Machine, (g) => g.work === "Resting" && !g.review.showing);
    const unconfirmed = await runtime.runPromise(Google.Machine.use((m) => m.get()));
    expect([unconfirmed.note, unconfirmed.list.status, unconfirmed.paused]).toEqual(["Unconfirmed", "Failed", firstId]);
    const readShelf = AccountShelf.use((s) => Effect.sync(() => s.snapshot()));
    expect(runtime.runSync(readShelf)).toMatchObject({ pausedSyncAccounts: [firstId], forgottenMailAccounts: [], googleAccounts: [{ id: firstId }] });
    scene.googleManagementUnavailable = false;
    await seen(false);
    await seen(true);
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 1);
    await vi.waitFor(() => expect(runtime.runSync(readShelf).pausedSyncAccounts).toEqual([]));
    await press("Disconnect");
    await press("Confirm disconnect");
    await waitFor(runtime, Google.Machine, (g) => g.note === "Disconnected" && g.links.length === 0);
    expect(scene.disconnectedGrantIds).toEqual(["conn-1"]);
    const shelfAfter = runtime.runSync(readShelf);
    expect(shelfAfter.pausedSyncAccounts).toContain(firstId);
    expect(shelfAfter.forgottenMailAccounts).toContain(firstId);
  });

  it('keeps a read-only mail request separate from mailbox changes (spec/app/account/google.md, "Story: Connect a Google account")', async () => {
    const { runtime, scene } = await bootAccount({ signedIn: true, googleAccounts: [] });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded");
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    await runtime.runPromise(Google.Machine.use((m) => m.send({
      type: "connect", read: true, modify: false, send: false, driveRead: false, driveWrite: false, signIn, origin: "ByOwner", now: untimed,
    })));
    await vi.waitFor(() => expect(scene.googleConnectCapabilities).toEqual([[
      "google.basic_identity", "google.calendar.read", "google.calendar.write", "google.gmail.triage",
    ]]));
  });

  it('keeps draft consent without treating it as mailbox access (spec/app/account/google.md, "Story: See my Google accounts")', async () => {
    const [row] = accountScene().googleAccounts;
    const { runtime, scene } = await bootAccount({ signedIn: true, googleAccounts: [
      { ...row, connectionId: "drafts", grantedCapabilities: ["google.gmail.drafts"] },
      { ...row, connectionId: "reading", grantedCapabilities: ["google.gmail.triage", "google.gmail.drafts"] },
      { ...row, connectionId: "mailbox", grantedCapabilities: ["google.gmail.triage", "google.gmail.mailbox"] },
    ] });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 3);
    const shelf = AccountShelf.use((s) => Effect.sync(() => s.snapshot()));
    expect(runtime.runSync(shelf).googleAccounts).toMatchObject([
      { grantId: "drafts", read: false, modify: false },
      { grantId: "reading", read: true, modify: false },
      { grantId: "mailbox", read: true, modify: true },
    ]);
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    scene.googleAccounts = [scene.googleAccounts[0]];
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "refresh", signIn })));
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 1);
    await runtime.runPromise(Google.Machine.use((m) => m.send({
      type: "connect", read: false, modify: false, send: false, driveRead: true, driveWrite: false, signIn, origin: "ByOwner", now: untimed,
    })));
    await vi.waitFor(() => expect(scene.googleConnectCapabilities).toEqual([[
      "google.basic_identity", "google.calendar.read", "google.calendar.write", "google.gmail.drafts", "google.drive.read",
    ]]));
  });

  it("requests Drive-only OAuth scopes explicitly and never imports mail or Calendar into a fresh Drive request", async () => {
    const { runtime, scene } = await bootAccount({ signedIn: true, googleAccounts: [] });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded");
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    for (const driveWrite of [false, true]) {
      await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: false, modify: false, send: false, driveRead: true, driveWrite, signIn, origin: "ByOwner", now: untimed })));
      await vi.waitFor(() => expect(scene.openedExternalUrls).toHaveLength(driveWrite ? 2 : 1));
      await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "stopWaiting" })));
      await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && !g.tab.open);
    }
    expect(scene.googleConnectCapabilities).toEqual([
      ["google.basic_identity", "google.drive.read"],
      ["google.basic_identity", "google.drive.read", "google.drive.write"],
    ]);
  });

  it("refuses ambiguous Google rows and preserves the last unambiguous read", async () => {
    const { scene, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 1);
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    scene.googleAccounts.push({ ...scene.googleAccounts[0], identity: { email: "collision@alpha.test" }, grantedCapabilities: ["google.drive.write"] });
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "refresh", signIn })));
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Failed" && g.links.length === 1);
    const shelf = runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot())));
    expect(shelf.googleAccounts).toHaveLength(1);
    expect(shelf.googleAccounts[0].driveWrite).toBe(false);
    expect(shelf.googleAccounts[0].email).toBe("owner@gmail.com");
  });

  it('forgets mail on each loss of a reconnected Google grant (spec/app/account/google.md, "Story: Disconnect a Google account")', async () => {
    const { runtime, scene } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 1);
    const id = (await runtime.runPromise(Google.Machine.use((m) => m.get()))).links[0].id;
    const [row] = scene.googleAccounts;
    const shelf = AccountShelf.use((s) => Effect.sync(() => s.snapshot()));
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));
    for (let attempt = 1; attempt <= 2; attempt++) {
      await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "askDisconnect", account: id })));
      await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "confirmDisconnect" })));
      await waitFor(runtime, Google.Machine, (g) => g.note === "Disconnected" && g.links.length === 0);
      await vi.waitFor(() => expect(runtime.runSync(shelf)).toMatchObject({ pausedSyncAccounts: [id], forgottenMailAccounts: [id] }));
      expect(scene.disconnectedGrantIds).toHaveLength(attempt);
      scene.googleAccounts = [row];
      await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "refresh", signIn })));
      await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && Google.mayRead(g, id));
      expect(runtime.runSync(shelf)).toMatchObject({ pausedSyncAccounts: [], forgottenMailAccounts: [] });
    }
  });

  it("does not disconnect a Google grant after a credential changes outside the current sheet", async () => {
    const { scene, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 1);
    const [linked] = (await runtime.runPromise(Google.Machine.use((m) => m.get()))).links;
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "askDisconnect", account: linked.id })));
    scene.credentialId = "changed-while-reviewing";
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "confirmDisconnect" })));
    await waitFor(runtime, Google.Machine, (g) => g.work === "Resting" && !g.review.showing);
    expect(scene.disconnectedGrantIds).toEqual([]);
  });

  it("never forgets the newly read Google grant while replacing an earlier sign-in without a credential (spec/app/account/google.md, \"Story: Keep Google to its sign-in\")", async () => {
    const { organizationId, userId } = accountScene();
    const account = accountIdNumber(`${organizationId}:${userId}`);
    localStorage.setItem(storeKey(Session.Machine.key, 1), JSON.stringify({
      ...Session.initial, account, signIn: 1, known: true, authority: undefined,
    }));
    localStorage.setItem(storeKey(Google.Machine.key, 1), JSON.stringify({
      ...Google.initial, links: [{ id: 2, read: true, modify: true, send: false }],
      list: { status: "Loaded", ticket: 2 },
    }));
    const { runtime } = await bootAccount({ signedIn: true, organizationId, userId });
    await waitFor(runtime, Session.Machine, (s) => s.signIn === 2 && s.authority !== "");
    await waitFor(runtime, Google.Machine, (g) => g.list.ticket === 4 && g.list.status === "Loaded" && g.links.length === 1);
    const google = await runtime.runPromise(Google.Machine.use((m) => m.get()));
    expect(google.review.revision).toBe(3);
    expect(google.links[0].id).not.toBe(2);
    await vi.waitFor(() => expect(runtime.runSync(AccountShelf.use((s) => Effect.sync(() => s.snapshot().forgottenMailAccounts)))).toEqual([2]));
  });

  const bootDisconnectedGoogle = async () => {
    const booted = await bootAccount({
      signedIn: true,
      googleAccounts: [],
    });
    await waitFor(booted.runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 0);
    return booted;
  };

  const completeGoogleConsentReturn = async (
    scene: Awaited<ReturnType<typeof bootAccount>>["scene"],
    runtime: Awaited<ReturnType<typeof bootAccount>>["runtime"],
  ) => {
    scene.googleAccounts = [{
      connected: true,
      identity: { email: "owner@gmail.com" },
      grantedCapabilities: ["google.basic_identity", "google.gmail.triage", "google.gmail.mailbox", "google.gmail.manage", "google.gmail.send", "google.calendar.read", "google.calendar.write"],
      connectionId: "conn-new",
      linkedAt: "2026-11-28T00:00:00Z",
    }];
    await seen(false);
    await seen(true);
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 1 && !g.tab.open);
  };

  it("opens Google consent at once, with no confirmation of the owner asked first, when Connect Google is tapped (spec/app/account/google.md, \"Story: Connect a Google account\")", async () => {
    const { scene, runtime } = await bootDisconnectedGoogle();
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));

    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: true, driveRead: true, driveWrite: true, signIn, origin: "ByOwner", now: untimed })));
    await vi.waitFor(() => {
      expect(scene.openedExternalUrls).toEqual(["https://accounts.google.com/o/oauth2/v2/auth?state=alpha-account-test"]);
    });
    expect(scene.googleReauthCalls).toEqual([]);
    expect(scene.googleConnectRedirectUrls).toEqual([
      expect.stringMatching(/^https:\/\/cloud\.alphaphone\.dev\/alphaphone\/connect\/return\?state=[A-Za-z0-9_-]{43}$/),
    ]);
    expect((await runtime.runPromise(Google.Machine.use((m) => m.get()))).tab.open).toBe(true);

    await completeGoogleConsentReturn(scene, runtime);
  });

  it("closes the waiting banner and re-enables Google and Drive buttons automatically once the connected account is read back on return (spec/app/account/google.md, \"A readback that shows a new or broader Google grant closes an open consent visit\")", async () => {
    onTestFinished(() => {
      shownSection.set(undefined);
    });
    const { alpha, scene, runtime } = await bootDisconnectedGoogle();
    await openAccountSheet(alpha);
    await drawn(() => { shownSection.set("google"); });

    await vi.waitFor(() => {
      expect(button("Connect Google")?.disabled).toBe(false);
      expect(button("Connect Drive for reading")?.disabled).toBe(false);
    });

    await drawn(() => { button("Connect Google")?.click(); });
    await vi.waitFor(() => {
      expect(scene.openedExternalUrls).toEqual(["https://accounts.google.com/o/oauth2/v2/auth?state=alpha-account-test"]);
      const dialog = document.querySelector('[role="dialog"]')?.textContent ?? "";
      expect(dialog).toContain("Finish connecting Google in your browser…");
      expect(button("Connect Google")?.disabled).toBe(true);
      expect(button("Connect Drive for reading")?.disabled).toBe(true);
    });

    await seen(false);
    await seen(true);
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.resumedFor === g.tab.number && g.tab.open);

    await completeGoogleConsentReturn(scene, runtime);

    await vi.waitFor(() => {
      const dialog = document.querySelector('[role="dialog"]')?.textContent ?? "";
      expect(dialog).toContain("owner@gmail.com");
      expect(dialog).not.toContain("Finish connecting Google in your browser…");
      expect(button("Connect Google")?.disabled).toBe(false);
      expect(button("Connect Drive for reading")?.disabled).toBe(false);
      expect(button("Connect Drive for reading and writing")?.disabled).toBe(false);
    });
  });

  it("closes the waiting banner and reports failure when Google connect cannot open (spec/app/account/google.md, \"Story: Connect a Google account\")", async () => {
    const { scene, runtime } = await bootAccount({
      signedIn: true,
      googleAccounts: [],
    });
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded");
    const signIn = Session.currentSignIn(await runtime.runPromise(Session.Machine.use((m) => m.get())));

    scene.googleConnectStatus = 503;
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: true, driveRead: true, driveWrite: true, signIn, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Google.Machine, (g) => !g.tab.open && g.note === "Failed" && g.list.status === "Loaded");
    expect(scene.openedExternalUrls).toEqual([]);

    scene.googleConnectStatus = 200;
    scene.googleConnectAuthUrl = "https://evil.example/oauth";
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: true, driveRead: true, driveWrite: true, signIn, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Google.Machine, (g) => !g.tab.open && g.note === "Failed" && g.list.status === "Loaded");
    expect(scene.openedExternalUrls).toEqual([]);

    scene.googleConnectAuthUrl = "https://accounts.google.com/o/oauth2/v2/auth?state=alpha-account-test";
    scene.openExternalFails = true;
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: true, driveRead: true, driveWrite: true, signIn, origin: "ByOwner", now: untimed })));
    await waitFor(runtime, Google.Machine, (g) => !g.tab.open && g.note === "Failed" && g.list.status === "Loaded");
    expect(scene.openedExternalUrls).toEqual([]);

    // spec/app/account/google.md, "A readback replaces the accounts, says when one allows less than before, and forgets the mail of every account no longer listed or no longer readable": an account the next readback lists clears the failure
    scene.googleAccounts = [{
      connected: true,
      identity: { email: "owner@gmail.com" },
      grantedCapabilities: ["google.basic_identity", "google.gmail.triage", "google.gmail.mailbox", "google.gmail.manage", "google.gmail.send"],
      connectionId: "conn-new",
      linkedAt: "2026-11-28T00:00:00Z",
    }];
    await runtime.runPromise(Google.Machine.use((m) => m.send({ type: "refresh", signIn })));
    await waitFor(runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 1 && g.note === "Quiet");
  });

  it("explains that connecting Google needs an Alpha account while keeping the local model separate, and hides the hint once signed in (spec/app/account/google.md, \"Story: Connect a Google account\")", async () => {
    const signedOutHint = "Sign in to your Alpha account to connect Google for Gmail, Calendar, and Drive. Your on-device AI model stays separate.";
    onTestFinished(() => {
      shownSection.set(undefined);
    });
    const { alpha, runtime } = await bootAccount({ signedIn: false, googleAccounts: [] });
    await waitFor(runtime, Session.Machine, (s) => s.known && s.account === 0);
    await openAccountSheet(alpha);
    await drawn(() => { shownSection.set("google"); });
    await vi.waitFor(() => {
      const dialog = document.querySelector('[role="dialog"]')?.textContent ?? "";
      expect(dialog).toContain(signedOutHint);
      expect(button("Connect Google")?.disabled).toBe(true);
    });

    await drawn(() => { shownSection.set("overview"); });
    await completeEmailOtpSignIn(runtime, "owner@alpha.test", "123456");
    await waitFor(runtime, Session.Machine, (s) => s.known && s.account > 0 && s.work === "Resting");
    await drawn(() => { shownSection.set("google"); });
    await vi.waitFor(() => {
      const dialog = document.querySelector('[role="dialog"]')?.textContent ?? "";
      expect(dialog).not.toContain(signedOutHint);
      expect(button("Connect Google")?.disabled).toBe(false);
    });
  });

  it("reviews and archives kept records after an agent storage failure and renders Account sheet UI (spec/app/account/records.md, \"Story: Restart after a failure that kept records\")", async () => {
    const { alpha, scene, runtime, advance, container } = await bootAccount({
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
    await drawn(() => alpha.runtime.runPromise(openAccount("Settings")));
    await waitFor(alpha.runtime, Layers.Machine, (l) => Layers.listed(l, accountLayer));
    expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Account");
    expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Alpha account");

    // spec/app/account/index.md, "Story: Come back after a failure"; spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
    scene.agentStartFailuresLeft = Resident.maxTries;
    scene.agentState = "failed";
    scene.emitAgentStatus?.({ available: true, epoch: 1, requestBodyLimit: 1_048_576, state: "failed", failure: "runtime" });
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.why === "FoundDead");
    for (let tries = 0; tries < Resident.maxTries; tries += 1) {
      await advance(Resident.wait(tries));
      await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.why === "StartFailed" && r.tries === tries + 1);
    }
    expect(scene.agentStartFailuresLeft).toBe(0);
    await vi.waitFor(() => expect(button("Start agent")?.disabled).toBe(false));

    // spec/app/account/outside.md, "The agent starts nothing in the account, and a card only opens the owner's own screen"
    container.setAttribute("data-alpha-shell-page", "");
    const account = screenShown("settings", 1, false, true, false, "Press Start agent");
    expect(account?.description.controls.find(({ label }) => label === "Start agent")).toMatchObject({ role: "button", disabled: true });
    const visit = screenVisit(account, "Press Start agent");
    expect(screenRunNow({ type: "screen_press", label: "Close Account" }, false, visit)).toBe("ControlRunsNow");
    const start = { type: "screen_press", label: "Start agent" } as const;
    expect(screenRunNow(start, false, visit)).toBe("ControlNotRun");
    expect(screenRunNow(start, true, visit)).toBe("ControlNotRun");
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
    for (const key of [LLM_MODE_KEY, VOICE_MODE_KEY]) storeMap.set(key, "cloud");
    for (const key of [LLM_MODE_CHOSEN_KEY, VOICE_MODE_CHOSEN_KEY]) storeMap.set(key, "true");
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
    // spec/app/account/session.md, "Signed in to an account whose plan allows AI, a language model or voice the owner never chose runs on Alpha Cloud, and one the owner chose stays where they put it": continuing without an account is not the owner's choice of the phone, even over Cloud they chose before signing out, so a later sign-in moves both to Alpha Cloud.
    expect([storeMap.get(LLM_MODE_CHOSEN_KEY), storeMap.get(VOICE_MODE_CHOSEN_KEY)]).toEqual(["false", "false"]);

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

    // spec/app/account/signIn.md, "Another code is asked for on the code step once a minute has passed since the last went out": resend recovers with a fresh code when native rejects with expired before local expiry.
    scene.signInResendRefusal = "expired";
    const emailsBeforeEarlyExpiredResend = scene.sentEmails.length;
    let resent = false;
    await drawn(async () => {
      resent = await startupRoot.runtime.runPromise(StartupSignIn.use((s) => s.resend()));
    });
    expect(resent).toBe(true);
    scene.signInResendRefusal = undefined;
    const afterResend = await startupRoot.runtime.runPromise(SignIn.Machine.use((m) => m.get()));
    expect(afterResend.attempt).toBe(2);
    expect(afterResend.resendAt).toBe(startNow + 120_000);
    expect(scene.sentEmails.length).toBe(emailsBeforeEarlyExpiredResend + 1);
    await vi.waitFor(() => {
      expect(findResendButton()?.textContent).toBe("Resend · 60s");
    });
    await drawn(() => startupRoot.runtime.runPromise(Effect.repeat(Effect.yieldNow, { times: 5 })));

    await advance(600_000);
    await vi.waitFor(async () => {
      const expired = await startupRoot.runtime.runPromise(SignIn.Machine.use((m) => m.get()));
      expect([expired.spent, expired.trouble, findVerifyButton()?.disabled]).toEqual([true, "CodeSpent", true]);
    });
    expect(await startupRoot.runtime.runPromise(StartupSignIn.use((s) => s.verify("123456")))).toBe(false);

    // spec/app/account/signIn.md, "A code whose ten minutes are over is spent": resend after native attempt expiry starts a fresh code.
    scene.signInResendRefusal = "expired";
    const emailsBeforeFreshResend = scene.sentEmails.length;
    let recovered = false;
    await drawn(async () => {
      recovered = await startupRoot.runtime.runPromise(StartupSignIn.use((s) => s.resend()));
    });
    expect(recovered).toBe(true);
    const afterRecovered = await startupRoot.runtime.runPromise(SignIn.Machine.use((m) => m.get()));
    expect([afterRecovered.attempt, afterRecovered.spent, afterRecovered.trouble, scene.sentEmails.length]).toEqual([3, false, "Fine", emailsBeforeFreshResend + 1]);
    await vi.waitFor(() => {
      expect(findVerifyButton()?.disabled).toBe(false);
    });

    // spec/app/account/signIn.md, "Story: Change my mind": Back still leaves Enter code after a resend error even when native cancel returns false.
    await advance(60_000);
    scene.signInResendRefusal = "unavailable";
    scene.signInCancelReturnsFalse = true;
    await drawn(async () => {
      await startupRoot.runtime.runPromise(StartupSignIn.use((s) => s.resend()));
    });
    await vi.waitFor(async () => {
      const afterNotResent = await startupRoot.runtime.runPromise(SignIn.Machine.use((m) => m.get()));
      expect([afterNotResent.step, afterNotResent.trouble, container.textContent?.includes("Couldn’t resend code")]).toEqual(["Code", "NotResent", true]);
    });
    const backButton = Array.from(container.querySelectorAll("button")).find((btn) => btn.textContent === "Back");
    expect(backButton).toBeDefined();
    await drawn(() => { backButton?.click(); });
    await vi.waitFor(async () => {
      const afterBack = await startupRoot.runtime.runPromise(SignIn.Machine.use((m) => m.get()));
      expect([afterBack.step, afterBack.prefill, afterBack.address]).toEqual(["Choose", true, "owner@alpha.test"]);
    });

    // spec/app/account/signIn.md, "A code is sent to an address by a way this phone offers, and a code to the same address waits its minute even from the choice"
    const onStep = (step: SignIn.Step) => vi.waitFor(async () => {
      expect((await startupRoot.runtime.runPromise(SignIn.Machine.use((m) => m.get()))).step).toBe(step);
    });
    const sendCode = () => Array.from(container.querySelectorAll("button")).find((btn) => btn.textContent?.startsWith("Send code"));
    await vi.waitFor(() => expect(sendCode()?.disabled).toBe(false));
    await drawn(() => { sendCode()?.click(); });
    await onStep("Code");
    await press("Back");
    await onStep("Choose");
    await vi.waitFor(() => expect(sendCode()?.disabled).toBe(true));
    const typeAddress = (typed: string) => drawn(() => {
      const address = container.querySelector<HTMLInputElement>("input[type=email]");
      if (address === null) throw new Error("Missing the sign-in address field");
      typeInto(address, typed);
    });
    await typeAddress("other@alpha.test");
    expect(sendCode()?.disabled).toBe(false);
    await typeAddress("owner@alpha.test");
    expect(sendCode()?.disabled).toBe(true);
    await advance(60_000);
    await vi.waitFor(() => expect(sendCode()?.disabled).toBe(false));

    // spec/app/account/signIn.md, "Story: Sign in with Google"; spec/app/account/signIn.md, "Story: Change my mind": a browser tab left unfinished keeps no one from the choice or from another sign-in, and a return that crosses Back signs no one in.
    await press("Continue with Google");
    await onStep("Browser");
    await press("Back");
    await onStep("Choose");
    expect(button("Continue without an account")?.disabled).toBe(false);
    await typeAddress("other@alpha.test");
    await press("Send code");
    await onStep("Code");
    await press("Back");
    await onStep("Choose");
    await press("Continue with Google");
    await onStep("Browser");
    await drawn(() => {
      button("Back")?.click();
      scene.emitSignInSettled?.({ request: 9, attempt: 9, verdict: "signed-in-as", credentialId: scene.credentialId, google: "not-requested" });
    });
    await vi.waitFor(() => expect(scene.signOutCredential).toBe(scene.credentialId));
    await onStep("Choose");
    expect((await startupRoot.runtime.runPromise(Effect.map(signInShelf, (s) => s.snapshot()))).stage).toBe("Required");
  });

  // spec/app/account/provider.md, "Story: See where my requests go"
  it("blocks incompatible model activation and resume while keeping cancel, unload and delete available", async () => {
    let loaded = true;
    let installed = true;
    let downloading = true;
    let firstCancel = true;
    const { alpha } = await bootFreeAccount({
      localLlm: () => ({
        status: () => Promise.resolve({
          deviceRamMb: 4096,
          freeDiskMb: 12288,
          activeModelId: DEFAULT_LOCAL_MODEL_ID,
          loaded,
          models: [
            { id: DEFAULT_LOCAL_MODEL_ID, installed, active: loaded, fit: "fits" },
            { id: "qwen3.5-4b-q4", installPhase: "cancelled" },
            { id: "gemma-4-e4b-it-q2xl", installPhase: downloading ? "downloading" : "failed" },
          ],
        }),
        cancelDownload: () => {
          const modelId = "gemma-4-e4b-it-q2xl";
          if (firstCancel) {
            firstCancel = false;
            return Promise.resolve({ ok: false, modelId });
          }
          downloading = false;
          return Promise.resolve({ ok: true, modelId });
        },
        unload: () => {
          loaded = false;
          return Promise.resolve({ ok: true });
        },
        delete: ({ modelId }: { readonly modelId: string }) => {
          installed = false;
          return Promise.resolve({ ok: true, deletedModelId: modelId });
        },
      }),
    });
    await openAccountTab(alpha, "AI");
    await vi.waitFor(() => expect(button("Unload")?.disabled).toBe(false));
    expect(document.body.textContent).toContain("Needs more RAM");
    expect(button("On-Device (Gemma 4)")?.disabled).toBe(true);
    expect(button("Resume download")?.disabled).toBe(true);
    await press("Cancel download");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Couldn’t confirm cancellation"));
    await press("Cancel download");
    await vi.waitFor(() => expect(button("Cancel download")).toBeUndefined());
    expect(document.body.textContent).not.toContain("Couldn’t confirm cancellation");
    expect(button("Download")?.disabled).toBe(true);
    await press("Unload");
    await vi.waitFor(() => expect(button("Activate")?.disabled).toBe(true));
    await press("Delete");
    await pressOnTop("Delete model");
    await vi.waitFor(() => expect(button("Delete")).toBeUndefined());
    expect([downloading, loaded, installed]).toEqual([false, false, false]);
  });

  it('requires a matching native mode receipt and shared routing before accepting a selection (spec/app/account/provider.md, "Story: Choose Cloud or my key")', async () => {
    const model = DEFAULT_LOCAL_MODEL_ID;
    const prefs = new Map([
      [LLM_MODE_KEY, "local"], [AI_MODE_KEY, "local"], [LOCAL_MODEL_KEY, model],
      [LLM_MODE_CHOSEN_KEY, "true"], [VOICE_MODE_KEY, "local"], [VOICE_MODE_CHOSEN_KEY, "true"],
    ]);
    const receipt = { ok: true, mode: "cloud", activeModelId: model };
    let response: unknown;
    let commit = false;
    const calls: unknown[] = [];
    const { runtime } = await bootFreeAccount({
      preferences: () => ({
        get: ({ key }: { readonly key: string }) => Promise.resolve({ found: prefs.has(key), value: prefs.get(key) ?? null }),
        set: ({ key, value }: { readonly key: string; readonly value: string }) => {
          prefs.set(key, value);
          return Promise.resolve({ ok: true });
        },
        snapshot: () => Promise.resolve({ values: Object.fromEntries(prefs) }),
      }),
      localLlm: () => ({
        status: () => Promise.resolve({ models: [] }),
        setMode: (request: unknown) => {
          calls.push(request);
          if (commit) {
            prefs.set(LLM_MODE_KEY, "cloud");
            prefs.set(AI_MODE_KEY, "cloud");
          }
          return response === undefined ? Promise.reject(new Error("unavailable")) : Promise.resolve(response);
        },
      }),
    });
    for (response of [undefined, { ...receipt, ok: false }, { ...receipt, mode: "local" }, { ...receipt, activeModelId: "other" }, receipt]) {
      expect(await runtime.runPromise(setLocalLlmMode("cloud", model))).toBe(false);
      expect(calls.pop()).toEqual({ mode: "cloud", modelId: model });
      expect([prefs.get(LLM_MODE_KEY), prefs.get(AI_MODE_KEY)]).toEqual(["local", "local"]);
    }
    response = receipt;
    commit = true;
    expect(await runtime.runPromise(setLocalLlmMode("cloud", model))).toBe(true);
    expect([prefs.get(LLM_MODE_KEY), prefs.get(AI_MODE_KEY), prefs.get(VOICE_MODE_KEY)]).toEqual(["cloud", "cloud", "local"]);
  });

  it("changes routing only after the native engine loads the requested model (spec/app/account/provider.md, \"Story: See where my requests go\")", async () => {
    const modelId = "qwen3.5-4b-q4";
    const ready = { ok: true, loaded: true, activeModelId: modelId, activeStatus: "ready" };
    let response: unknown;
    const { runtime } = await bootFreeAccount({
      localLlm: () => ({ activate: () => Promise.resolve(response) }),
    });
    const selection = async () => [await runtime.runPromise(readStoredLlmMode()), await runtime.runPromise(readStoredLocalModel())];
    const original = await selection();
    for (response of [undefined, { ...ready, ok: false }, { ...ready, activeModelId: DEFAULT_LOCAL_MODEL_ID },
      { ...ready, activeStatus: "failed" }, { ...ready, loaded: false }, { ...ready, loaded: undefined }]) {
      expect(await runtime.runPromise(activateLocalModel(modelId))).toBe(false);
      expect(await selection()).toEqual(original);
    }
    response = ready;
    expect(await runtime.runPromise(activateLocalModel(modelId))).toBe(true);
    expect(await selection()).toEqual(["local", modelId]);
  });

  it("exposes 3-way AI mode switcher, Gemma 4 catalog, and Billing review-to-Stripe checkout inside AccountPanel (spec/app/account/billing.md, \"Story: Pay in the browser\")", async () => {
    const deleted: string[] = [];
    let canDelete = false;
    const localLlm = () => ({
      status: () => Promise.resolve({
        deviceRamMb: 8192,
        freeDiskMb: 12288,
        models: PINNED_LOCAL_MODELS.map(({ id }) => ({ id, installed: id === DEFAULT_LOCAL_MODEL_ID && deleted.length === 0 })),
      }),
      delete: ({ modelId }: { readonly modelId: string }) => {
        if (!canDelete) return Promise.resolve({ ok: true, deletedModelId: "different-model" });
        deleted.push(modelId);
        return Promise.resolve({ ok: true, deletedModelId: modelId });
      },
      download: ({ allowMetered }: { readonly allowMetered: boolean }) => Promise.reject(allowMetered
        ? rejection("Not enough free storage for this model", "INSUFFICIENT_STORAGE")
        : rejection("Connect to Wi-Fi or confirm cellular download", "METERED_NETWORK_REQUIRED")),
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
    await vi.waitFor(() => expect(document.body.textContent).toContain("Couldn’t confirm model deletion"));
    expect(deleted).toEqual([]);
    canDelete = true;
    await press("Delete");
    await pressOnTop("Delete model");
    await vi.waitFor(() => expect(button("Delete")).toBeUndefined());
    expect(deleted).toEqual([DEFAULT_LOCAL_MODEL_ID]);
    await press("Download");
    await vi.waitFor(() => expect(button("Download on cellular")).toBeDefined());
    await press("Download on cellular");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Not enough free storage for this model"));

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
      await vi.waitFor(() => expect(scene.openedExternalUrls.some((u) => u.includes("checkout.stripe.com"))).toBe(true));
    });
  });

  it("renders the iOS On-Device control center, lands directly on AI, hides AOSP cards, and updates AccountStatus across Apple Intelligence and Metal GGUF states (spec/app/account/provider.md, \"Story: See where my requests go\")", async () => {
    const warnings = vi.spyOn(console, "warn");
    onTestFinished(() => { warnings.mockRestore(); });
    const attachIosLocalLlm = (options: {
      readonly activeModelId: string | null;
      readonly activeEmbeddingModelId: string | null;
    }): { readonly detach: () => void; readonly unloadCalls: Array<Record<string, unknown>> } => {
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

      const detach = attachIosPlugins(
        [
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
        ],
        (pluginName, method, payload) => {
          if (pluginName !== "ElizaLocalLlm") return undefined;
          if (method === "getCatalog") return Promise.resolve(buildCatalog());
          if (method === "getStatus") return Promise.resolve(buildStatus());
          if (method === "unloadModel") {
            unloadCalls.push(payload);
            currentActiveModelId = null;
            return Promise.resolve({ ok: true });
          }
          return Promise.resolve({ ok: true });
        },
        (pluginName) => (pluginName === "ElizaLocalLlm" ? "ios-local-llm-listener" : undefined),
      );
      return { detach, unloadCalls };
    };

    saveIosAgentHostConfig({ mode: "on-device", remoteUrl: "", hasToken: false });
    saveIosPairedMacName("");

    {
      const { alpha } = await bootAccount({ signedIn: false });
      const { detach } = attachIosLocalLlm({ activeModelId: null, activeEmbeddingModelId: null });
      await onIosAccount(alpha, detach, async (statusHost) => {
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
        expect(pageText).not.toContain("ElizaOS Agent (iOS)");
        expect(pageText).not.toContain("Inspect runtime");
        expect(pageText).not.toContain("TEXT_SMALL & TEXT_LARGE");
      });
    }

    {
      const { alpha } = await bootAccount({ signedIn: false });
      const { detach, unloadCalls } = attachIosLocalLlm({
        activeModelId: "qwen3.5-4b-q4",
        activeEmbeddingModelId: "bge-small-en-v1.5-f16",
      });
      await onIosAccount(alpha, detach, async (statusHost) => {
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
      });
    }

    {
      const { alpha } = await bootAccount({ signedIn: false });
      const { detach } = attachIosLocalLlm({
        activeModelId: "gemma-4-e2b-it-q4",
        activeEmbeddingModelId: null,
      });
      await onIosAccount(alpha, detach, async (statusHost) => {
        await vi.waitFor(() => {
          expect(document.querySelector('[data-testid="ios-active-engine-banner"]')?.textContent).toContain("Gemma 4 E2B · Local Metal");
          expect(statusHost.textContent).toContain("Gemma 4 E2B");
        });
      });
    }
    expect(warnings).not.toHaveBeenCalledWith(expect.stringContaining('Capacitor plugin "ElizaAgent" already registered'));
  });

  // spec/app/assistant/context.md, "Story: Know when my words leave the phone"
  it("switches cleanly across iOS API Key, Mac, Cloud modes and collapsible Cartesia Voice without exposing raw URLs, UUIDs, or writing keys to localStorage (spec/app/account/provider.md, \"Story: Use my own key\")", async () => {
    saveIosAgentHostConfig({ mode: "on-device", remoteUrl: "", hasToken: false });
    saveIosPairedMacName("");

    const { alpha } = await bootAccount({ signedIn: false });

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

    const detach = attachIosPlugins(
      [
        localLlmListing,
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
      ],
      (pluginName, method, payload) => {
        if (pluginName === "ElizaLocalLlm") return uncataloguedLocalLlm(method, "qwen3.5-4b-q4", "bge-small-en-v1.5-f16");
        if (pluginName === "ElizaDirectLlm") {
          if (method === "getConfig") return Promise.resolve({ ...llmConfig });
          if (method === "saveConfig") {
            savedLlmPayloads.push(payload);
            const nextApiKey = typeof payload.apiKey === "string" ? payload.apiKey.trim() : "";
            const clearKey = payload.clearKey === true;
            const nextConfigured = clearKey ? false : (nextApiKey !== "" ? true : llmConfig.configured && payload.provider === llmConfig.provider);
            const nextMasked = !nextConfigured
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
        return undefined;
      },
      (pluginName) => (pluginName === "ElizaLocalLlm" || pluginName === "ElizaDirectLlm" ? "ios-direct-listener" : undefined),
    );

    await onIosAccount(alpha, detach, async (statusHost) => {
      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-active-engine-banner"]')?.textContent).toContain("Qwen 3.5 4B · Local Metal");
        expect(document.querySelector('[data-testid="ios-voice-toggle"]')?.getAttribute("aria-expanded")).toBe("false");
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("Apple Voice");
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
      expect(directLlmCard.textContent).toContain("inkling-2-small");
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
      // spec/app/account/provider.md, "Story: Use my own key": the key kept for one provider switches nothing to another.
      await drawn(() => { openAiPreset?.click(); });
      expect([saveKeyBtn?.disabled, testConnBtn?.disabled]).toEqual([true, true]);
      await drawn(() => { cerebrasPreset?.click(); });
      expect([saveKeyBtn?.disabled, testConnBtn?.disabled]).toEqual([false, false]);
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
      const voicePicker = voicePanel.querySelector('[data-testid="ios-voice-engine-picker"]') as HTMLElement;
      const cartesiaBtn = Array.from(voicePicker.querySelectorAll("button")).find((btn) => btn.textContent === "Cartesia");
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
        provider: "cartesia",
        preferredProvider: "cartesia",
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
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("Apple Voice");
      });
    });
  });

  it("manages iOS 4-way Voice settings across Neural (download, progress, cancel, voice pills, preview, delete), Apple compact hint, Cartesia, and OpenAI TTS (spec/app/account/provider.md, \"Story: Use my own key\")", async () => {
    saveIosAgentHostConfig({ mode: "on-device", remoteUrl: "", hasToken: false });
    saveIosPairedMacName("");

    const { alpha } = await bootAccount({ signedIn: false });

    let localVoiceProgressListener: ((data: unknown) => void) | undefined;
    let localVoiceStatus = {
      available: true,
      installed: false,
      downloading: false,
      progress: 0,
      statusText: "Not downloaded",
      activeEngine: "none",
      activeVoiceId: "af_heart",
      voices: [
        { id: "af_heart", label: "Heart (Warm US Female)", downloaded: false, sizeBytes: 522_240 },
        { id: "af_bella", label: "Bella (Clear US Female)", downloaded: false, sizeBytes: 522_240 },
        { id: "af_sarah", label: "Sarah (Calm US Female)", downloaded: false, sizeBytes: 522_240 },
        { id: "af_sky", label: "Sky (Bright US Female)", downloaded: false, sizeBytes: 522_240 },
        { id: "am_puck", label: "Puck (Natural US Male)", downloaded: false, sizeBytes: 522_240 },
        { id: "am_michael", label: "Michael (Warm US Male)", downloaded: false, sizeBytes: 522_240 },
        { id: "am_adam", label: "Adam (Deep US Male)", downloaded: false, sizeBytes: 522_240 },
      ],
      sileroVadInstalled: false,
      totalInstalledBytes: 0,
      bundleSizeBytes: 169_789_682,
    };
    let voiceConfig = {
      enabled: false,
      configured: false,
      provider: "apple" as "auto" | "local_neural" | "apple" | "cartesia" | "openai",
      preferredProvider: "auto" as "auto" | "local_neural" | "apple" | "cartesia" | "openai",
      modelId: "sonic-3.5",
      voiceId: "db6b0ed5-d5d3-463d-ae85-518a07d3c2b4",
      maskedKey: "",
      openaiVoice: "coral",
      openAiVoiceId: "coral",
      openAiModelId: "gpt-4o-mini-tts",
      openAiFallbackKeyAvailable: true,
      activeVoiceQuality: "compact" as "premium" | "enhanced" | "compact",
      appleVoiceName: "Samantha",
      sileroVadActive: false,
      vadEngine: "rms",
      highFidelityPlayback: true,
      localNeuralAvailable: true,
      localNeuralDownloaded: false,
      localNeuralEngine: "",
    };

    const downloadedVoiceIds: string[] = [];
    const selectedVoiceIds: string[] = [];
    const previewedVoiceIds: string[] = [];
    let cancelCount = 0;
    let deleteCount = 0;
    const savedVoicePayloads: Array<Record<string, unknown>> = [];

    const detach = attachIosPlugins(
      [
        localLlmListing,
        {
          name: "ElizaDirectLlm",
          methods: [
            { name: "getConfig", rtype: "promise" },
          ],
        },
        {
          name: "ElizaDirectVoice",
          methods: [
            { name: "getVoiceConfig", rtype: "promise" },
            { name: "saveVoiceConfig", rtype: "promise" },
            { name: "getDirectVoiceConfig", rtype: "promise" },
            { name: "setDirectVoiceConfig", rtype: "promise" },
          ],
        },
        {
          name: "AlphaLocalVoice",
          methods: [
            { name: "getLocalVoiceStatus", rtype: "promise" },
            { name: "downloadLocalVoice", rtype: "promise" },
            { name: "cancelLocalVoiceDownload", rtype: "promise" },
            { name: "selectLocalVoice", rtype: "promise" },
            { name: "previewLocalVoice", rtype: "promise" },
            { name: "deleteLocalVoice", rtype: "promise" },
            { name: "addListener" },
            { name: "removeListener" },
          ],
        },
      ],
      (pluginName, method, payload) => {
        if (pluginName === "ElizaLocalLlm") return uncataloguedLocalLlm(method, null, null);
        if (pluginName === "ElizaDirectLlm") {
          return Promise.resolve({
            enabled: false,
            configured: false,
            provider: "openai",
            baseUrl: "https://api.openai.com/v1",
            model: "gpt-4o-mini",
            maskedKey: "",
          });
        }
        if (pluginName === "AlphaLocalVoice") {
          if (method === "getLocalVoiceStatus") {
            return Promise.resolve({ ...localVoiceStatus, voices: [...localVoiceStatus.voices] });
          }
          if (method === "downloadLocalVoice") {
            const voiceId = typeof payload.voiceId === "string" ? payload.voiceId : "af_heart";
            downloadedVoiceIds.push(voiceId);
            localVoiceStatus = {
              ...localVoiceStatus,
              downloading: true,
              progress: 0.12,
              statusText: "Downloading Kokoro-82M (12%)...",
            };
            return Promise.resolve({ ok: true, started: true, voiceId, status: { ...localVoiceStatus } });
          }
          if (method === "cancelLocalVoiceDownload") {
            cancelCount += 1;
            localVoiceStatus = {
              ...localVoiceStatus,
              downloading: false,
              progress: 0.12,
              statusText: "Download paused",
            };
            return Promise.resolve({ ok: true, cancelled: true, status: { ...localVoiceStatus } });
          }
          if (method === "selectLocalVoice") {
            const voiceId = typeof payload.voiceId === "string" ? payload.voiceId : "af_heart";
            selectedVoiceIds.push(voiceId);
            localVoiceStatus = {
              ...localVoiceStatus,
              installed: true,
              downloading: false,
              activeEngine: "kokoro",
              activeVoiceId: voiceId,
              voices: localVoiceStatus.voices.map((v) => (v.id === voiceId ? { ...v, downloaded: true } : v)),
            };
            voiceConfig = {
              ...voiceConfig,
              configured: true,
              provider: "local_neural",
              preferredProvider: "local_neural",
              modelId: "kokoro-82m-v1.0",
              voiceId,
              sileroVadActive: true,
              vadEngine: "silero-vad-v5",
              localNeuralDownloaded: true,
              localNeuralEngine: "kokoro-82m",
            };
            return Promise.resolve({ ok: true, status: { ...localVoiceStatus }, config: { ...voiceConfig } });
          }
          if (method === "previewLocalVoice") {
            const voiceId = typeof payload.voiceId === "string" ? payload.voiceId : "af_heart";
            previewedVoiceIds.push(voiceId);
            return Promise.resolve({ ok: true, playbackId: "preview-1", status: { ...localVoiceStatus } });
          }
          if (method === "deleteLocalVoice") {
            deleteCount += 1;
            localVoiceStatus = {
              ...localVoiceStatus,
              installed: false,
              downloading: false,
              progress: 0,
              statusText: "Not downloaded",
              activeEngine: "none",
              sileroVadInstalled: false,
              totalInstalledBytes: 0,
              voices: localVoiceStatus.voices.map((v) => ({ ...v, downloaded: false })),
            };
            voiceConfig = {
              ...voiceConfig,
              configured: false,
              provider: "apple",
              preferredProvider: "auto",
              sileroVadActive: false,
              vadEngine: "rms",
              localNeuralDownloaded: false,
              localNeuralEngine: "",
            };
            return Promise.resolve({ ok: true, status: { ...localVoiceStatus }, config: { ...voiceConfig } });
          }
        }
        if (pluginName === "ElizaDirectVoice") {
          if (method === "getVoiceConfig" || method === "getDirectVoiceConfig") {
            return Promise.resolve({ ...voiceConfig });
          }
          if (method === "saveVoiceConfig" || method === "setDirectVoiceConfig") {
            savedVoicePayloads.push(payload);
            const clearKey = payload.clearKey === true;
            const nextKey = typeof payload.apiKey === "string" ? payload.apiKey.trim() : "";
            const nextPref = (typeof payload.preferredProvider === "string"
              ? payload.preferredProvider
              : typeof payload.provider === "string"
                ? payload.provider
                : voiceConfig.preferredProvider) as typeof voiceConfig.preferredProvider;
            const nextEnabled = clearKey ? false : (typeof payload.enabled === "boolean" ? payload.enabled : voiceConfig.enabled);
            const nextOpenAiVoice = typeof payload.openaiVoice === "string" && payload.openaiVoice.trim() !== ""
              ? payload.openaiVoice.trim()
              : (nextPref === "openai" && typeof payload.voiceId === "string" && payload.voiceId.trim() !== ""
                  ? payload.voiceId.trim()
                  : voiceConfig.openaiVoice);
            const nextMasked = clearKey
              ? ""
              : nextKey !== ""
                ? `${nextKey.slice(0, 4)}...${nextKey.slice(-4)}`
                : voiceConfig.maskedKey;
            const nextProvider: typeof voiceConfig.provider = nextPref === "apple"
              ? "apple"
              : nextPref === "openai" && nextEnabled && (nextKey !== "" || voiceConfig.openAiFallbackKeyAvailable || nextMasked.startsWith("sk-"))
                ? "openai"
                : nextPref === "cartesia" && nextEnabled && (nextKey !== "" || (nextMasked !== "" && !nextMasked.startsWith("sk-")))
                  ? "cartesia"
                  : nextPref === "local_neural" && localVoiceStatus.installed
                    ? "local_neural"
                    : localVoiceStatus.installed
                      ? "local_neural"
                      : "apple";
            voiceConfig = {
              ...voiceConfig,
              enabled: nextEnabled,
              configured: nextProvider === "local_neural" || nextProvider === "openai" || nextProvider === "cartesia",
              provider: nextProvider,
              preferredProvider: nextPref,
              modelId: typeof payload.modelId === "string" && payload.modelId.trim() !== "" ? payload.modelId : voiceConfig.modelId,
              voiceId: nextProvider === "openai"
                ? nextOpenAiVoice
                : typeof payload.voiceId === "string" && payload.voiceId.trim() !== ""
                  ? payload.voiceId
                  : voiceConfig.voiceId,
              maskedKey: nextMasked,
              openaiVoice: nextOpenAiVoice,
              openAiVoiceId: nextOpenAiVoice,
            };
            return Promise.resolve({ ok: true, config: { ...voiceConfig } });
          }
        }
        return undefined;
      },
      (pluginName, args, hear) => {
        if (pluginName === "AlphaLocalVoice" && args?.eventName === "localVoiceDownloadProgress") {
          localVoiceProgressListener = hear;
          return "ios-local-voice-progress-listener";
        }
        if (pluginName === "ElizaLocalLlm" || pluginName === "ElizaDirectLlm") return "ios-voice-test-listener";
        return undefined;
      },
    );

    await onIosAccount(alpha, detach, async () => {
      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-voice-toggle"]')?.getAttribute("aria-expanded")).toBe("false");
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("Apple Voice");
      });

      const voiceToggle = document.querySelector('[data-testid="ios-voice-toggle"]') as HTMLElement;
      await drawn(() => { voiceToggle.click(); });
      const voicePanel = document.querySelector('[data-testid="ios-voice-panel"]') as HTMLElement;
      const picker = voicePanel.querySelector('[data-testid="ios-voice-engine-picker"]') as HTMLElement;
      const segmentLabels = Array.from(picker.querySelectorAll("button")).map((btn) => btn.textContent);
      expect(segmentLabels).toEqual(["Neural", "Apple", "Cartesia", "OpenAI"]);

      expect(document.querySelector('[data-testid="ios-voice-apple-panel"]')?.textContent).toContain("Wideband AVSpeechSynthesizer");
      expect(document.querySelector('[data-testid="ios-voice-apple-compact-tip"]')?.textContent).toContain(
        "For richer offline speech, use Neural (Local) or install a Premium voice in iOS Settings → Accessibility → Spoken Content.",
      );

      const neuralTab = Array.from(picker.querySelectorAll("button")).find((btn) => btn.textContent === "Neural");
      const appleTab = Array.from(picker.querySelectorAll("button")).find((btn) => btn.textContent === "Apple");
      const openAiTab = Array.from(picker.querySelectorAll("button")).find((btn) => btn.textContent === "OpenAI");

      await drawn(() => { neuralTab?.click(); });
      expect(document.querySelector('[data-testid="ios-voice-neural-install"]')?.textContent).toContain("Offline · 24 kHz · Zero API key");
      const downloadBtn = Array.from(voicePanel.querySelectorAll("button")).find((btn) => btn.textContent === "Download Neural Voice");
      expect(downloadBtn).toBeDefined();
      await drawn(() => { downloadBtn?.click(); });
      expect(downloadedVoiceIds).toEqual(["af_heart"]);

      await drawn(() => {
        localVoiceProgressListener?.({
          progress: 0.42,
          percent: 42,
          statusText: "Downloading Kokoro-82M (42%)...",
          state: "downloading",
          phase: "downloading",
        });
      });
      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-voice-neural-downloading"]')?.textContent).toContain("42%");
      });

      const cancelDownloadBtn = Array.from(voicePanel.querySelectorAll("button")).find((btn) => btn.textContent === "Cancel");
      await drawn(() => { cancelDownloadBtn?.click(); });
      await vi.waitFor(() => {
        expect(cancelCount).toBe(1);
        expect(document.querySelector('[data-testid="ios-voice-neural-install"]')).not.toBeNull();
      });

      const downloadAgainBtn = Array.from(voicePanel.querySelectorAll("button")).find((btn) => btn.textContent === "Download Neural Voice");
      await drawn(() => { downloadAgainBtn?.click(); });
      localVoiceStatus = {
        ...localVoiceStatus,
        installed: true,
        downloading: false,
        progress: 1,
        statusText: "Ready (Kokoro-82M)",
        activeEngine: "kokoro",
        activeVoiceId: "af_heart",
        sileroVadInstalled: true,
        totalInstalledBytes: 169_789_682,
        voices: localVoiceStatus.voices.map((v) => (v.id === "af_heart" ? { ...v, downloaded: true } : v)),
      };
      voiceConfig = {
        ...voiceConfig,
        configured: true,
        provider: "local_neural",
        preferredProvider: "local_neural",
        modelId: "kokoro-82m-v1.0",
        voiceId: "af_heart",
        sileroVadActive: true,
        vadEngine: "silero-vad-v5",
        localNeuralDownloaded: true,
        localNeuralEngine: "kokoro-82m",
      };
      await drawn(() => {
        localVoiceProgressListener?.({
          progress: 1,
          percent: 100,
          statusText: "Ready (Kokoro-82M)",
          state: "completed",
          phase: "completed",
          status: { ...localVoiceStatus },
          voiceConfig: { ...voiceConfig },
        });
      });

      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("Kokoro Neural · Heart");
        const installedPanel = document.querySelector('[data-testid="ios-voice-neural-installed"]');
        expect(installedPanel).not.toBeNull();
        for (const voiceName of ["Heart", "Bella", "Sarah", "Sky", "Puck", "Michael", "Adam"]) {
          expect(installedPanel?.textContent).toContain(voiceName);
        }
      });

      const bellaBtn = Array.from(voicePanel.querySelectorAll("button")).find((btn) => btn.textContent === "Bella");
      await drawn(() => { bellaBtn?.click(); });
      await vi.waitFor(() => {
        expect(selectedVoiceIds).toContain("af_bella");
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("Kokoro Neural · Bella");
      });

      const previewBtn = Array.from(voicePanel.querySelectorAll("button")).find((btn) => btn.textContent?.includes("Preview"));
      await drawn(() => { previewBtn?.click(); });
      await vi.waitFor(() => {
        expect(previewedVoiceIds).toContain("af_bella");
      });

      await drawn(() => { openAiTab?.click(); });
      const openAiPanel = document.querySelector('[data-testid="ios-voice-openai-panel"]') as HTMLElement;
      expect(openAiPanel).not.toBeNull();
      for (const chip of ["coral", "marin", "alloy", "nova"]) {
        expect(openAiPanel.textContent).toContain(chip);
      }
      const openAiKeyInput = document.getElementById("ios-direct-voice-openai-key") as HTMLInputElement;
      expect(openAiKeyInput.placeholder).toBe("Optional if OpenAI LLM key is saved");
      expect(openAiPanel.textContent).toContain("Using saved OpenAI LLM key");

      const novaBtn = Array.from(openAiPanel.querySelectorAll("button")).find((btn) => btn.textContent === "nova");
      await drawn(() => { novaBtn?.click(); });
      const saveOpenAiBtn = Array.from(openAiPanel.querySelectorAll("button")).find((btn) => btn.textContent === "Save");
      await drawn(() => { saveOpenAiBtn?.click(); });

      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("OpenAI · nova");
      });
      expect(savedVoicePayloads.at(-1)).toMatchObject({
        enabled: true,
        provider: "openai",
        preferredProvider: "openai",
        modelId: "gpt-4o-mini-tts",
        voiceId: "nova",
        openaiVoice: "nova",
      });

      await fill("OpenAI Voice API Key", "sk-openai-voice-secret-8888");
      const marinBtn = Array.from(openAiPanel.querySelectorAll("button")).find((btn) => btn.textContent === "marin");
      await drawn(() => { marinBtn?.click(); });
      const saveOpenAiAgainBtn = Array.from(openAiPanel.querySelectorAll("button")).find((btn) => btn.textContent === "Save");
      await drawn(() => { saveOpenAiAgainBtn?.click(); });
      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("OpenAI · marin");
        expect(openAiPanel.textContent).toContain("Saved in Keychain: sk-o...8888");
      });

      const allStorage = Array.from({ length: globalThis.localStorage.length }, (_, idx) => {
        const key = globalThis.localStorage.key(idx);
        return key ? (globalThis.localStorage.getItem(key) ?? "") : "";
      }).join("\n");
      expect(allStorage).not.toContain("sk-openai-voice-secret-8888");

      const clearOpenAiBtn = Array.from(openAiPanel.querySelectorAll("button")).find((btn) => btn.textContent === "Clear");
      await drawn(() => { clearOpenAiBtn?.click(); });
      await vi.waitFor(() => {
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("Kokoro Neural · Bella");
      });

      await drawn(() => { neuralTab?.click(); });
      const deleteNeuralBtn = voicePanel.querySelector<HTMLButtonElement>('button[aria-label="Delete Neural Voice"]');
      expect(deleteNeuralBtn).not.toBeNull();
      await drawn(() => { deleteNeuralBtn?.click(); });
      await vi.waitFor(() => {
        expect(deleteCount).toBe(1);
        expect(document.querySelector('[data-testid="ios-direct-voice-card"]')?.textContent).toContain("Apple Voice");
        expect(document.querySelector('[data-testid="ios-voice-neural-install"]')).not.toBeNull();
      });

      await drawn(() => { appleTab?.click(); });
      expect(document.querySelector('[data-testid="ios-voice-apple-compact-tip"]')).not.toBeNull();
    }, false);
  });

  // spec/app/account/session.md, "Story: Keep my sign-in across a restart"
  it("discards a previous owner's profile if the native credential changes during the read", async () => {
    const gate = Promise.withResolvers<void>();
    const { runtime, scene } = await bootAccount({ signedIn: true, holdAccountReply: { target: "/api/v1/user", wait: gate.promise } });
    try {
      await vi.waitFor(() => expect(scene.holdAccountReply).toBeUndefined());
      scene.credentialId = "cred-after-switch";
      scene.userId = "second-owner";
      scene.email = "second.owner@alpha.test";
    } finally {
      gate.resolve();
    }
    await waitFor(runtime, Session.Machine, (s) => s.store.status === "Loaded");
    const identity = runtime.runSync(AccountShelf.use((shelf) => Effect.succeed(shelf.snapshot().identity)));
    expect(identity).toMatchObject({ userId: scene.userId, credentialId: scene.credentialId });
    expect(identity?.email).not.toBe("owner@alpha.test");
  });

  // spec/app/account/signIn.md, "Only the return of the visit that is open is used, and using it closes the visit"
  it.each(["different credential", "reauthentication", "second factor"] as const)("checks a Google receipt for %s", async (outcome) => {
    const { runtime, scene } = await choosingSignIn({ signedIn: false }, (s) => s.google);
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "chooseGoogle", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Browser" && s.tab.open);
    const receipt = { request: 73, attempt: 47 };
    if (outcome === "second factor") {
      scene.emitSignInSettled?.({ ...receipt, verdict: "factor-asked", factors: ["totp"], expiresAt: scene.now + 600_000 });
      await waitFor(runtime, SignIn.Machine, (s) => s.step === "Second" && s.factor === "Totp");
      await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "checkCode", code: typedCode(scene.expectedSecondCode), now: untimed, online: true })));
      await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.how === "Google" && s.work === "Resting");
      return;
    }
    scene.signedIn = true;
    scene.emitSignInSettled?.(outcome === "different credential"
      ? { ...receipt, verdict: "signed-in-as", credentialId: "stale-credential", google: "connected" }
      : { ...receipt, verdict: "account-confirmed" });
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.trouble === "NotSignedIn");
    expect(await runtime.runPromise(Session.Machine.use((m) => m.get()))).toMatchObject({ account: 0, work: "Resting" });
    expect(await runtime.runPromise(AccountShelf.use((s) => s.pendingSignIn()))).toBeUndefined();
  });

  it('settles Google sign-in back to Choose when the native sign-in bridge fails to open (spec/app/account/signIn.md, "Story: Sign in with Google")', async () => {
    // spec/app/account/signIn.md, "Only the return of the visit that is open is used, and using it closes the visit"
    const { runtime } = await choosingSignIn({ signedIn: false, googleStartFails: true }, (s) => s.google);
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "chooseGoogle", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && !s.tab.open && s.trouble === "NotSignedIn");
  });

  it('reopens an unfinished Google visit, and Back from it leaves email sign-in free (spec/app/account/signIn.md, "Story: Change my mind")', async () => {
    const { runtime, scene } = await choosingSignIn({ signedIn: false }, (s) => s.google);
    const send = (event: SignIn.Event) => runtime.runPromise(SignIn.Machine.use((m) => m.send(event)));
    await send({ type: "chooseGoogle", now: untimed, online: true });
    await vi.waitFor(() => expect(scene.googleVisits).toBe(1));
    await send({ type: "reopenGoogle", now: untimed, online: true });
    await vi.waitFor(() => expect(scene.googleVisits).toBe(2));
    expect(await runtime.runPromise(SignIn.Machine.use((m) => m.get()))).toMatchObject({ step: "Browser", trouble: "Fine", tab: { open: true } });

    await send({ type: "cancel" });
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.work === "Resting");
    await send({ type: "sendCode", method: "Email", address: "owner@alpha.test", now: untimed, online: true });
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code" && s.work === "Resting");
    await send({ type: "cancel" });

    // spec/app/account/signIn.md, "Story: Sign in with Google": a visit whose start went unanswered is still open on the phone, and keeps no one from Google or a code.
    const loseVisit = async (visits: number) => {
      await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.work === "Resting");
      await send({ type: "chooseGoogle", now: untimed, online: true });
      await vi.waitFor(() => expect(scene.googleVisits).toBe(visits));
      scene.loseGoogleAnswer?.();
      await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.trouble === "NotSignedIn");
    };
    await loseVisit(3);
    await loseVisit(4);
    await send({ type: "sendCode", method: "Email", address: "other@alpha.test", now: untimed, online: true });
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Code" && s.work === "Resting");
  });

  it('offers a code only while the phone is online, as it loses and regains the network (spec/app/account/signIn.md, "Story: Choose how to sign in")', async () => {
    const { alpha, scene } = await choosingSignIn({ signedIn: false, online: false }, () => true);
    await openAccountSheet(alpha);
    await drawn(() => typeInto(document.querySelector<HTMLInputElement>("#account-signin-address")!, "owner@alpha.test"));
    const sendable = (online: boolean) => vi.waitFor(() => expect(button("Send code")?.disabled).toBe(!online));
    await sendable(false);
    for (const online of [true, false]) {
      scene.online = online;
      await drawn(() => { window.dispatchEvent(new Event(online ? "online" : "offline")); });
      await sendable(online);
    }
  });

  it('sends no code and signs no one in from a page without the phone\'s sign-in (spec/app/account/signIn.md, "Story: Sign in with a code")', async () => {
    // spec/app/account/signIn.md, "A send can fail and return to the choice with the address filled in"
    const { scene, runtime } = await choosingSignIn({ signedIn: false, phoneSignIn: false }, (s) => s.readiness.status !== "Loading" && !s.google && !s.sms);
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "sendCode", method: "Email", address: "owner@alpha.test", now: untimed, online: true })));
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Choose" && s.trouble === "NotSent" && s.work === "Resting");
    expect([scene.sentEmails, (await runtime.runPromise(Session.Machine.use((m) => m.get()))).account]).toEqual([[], 0]);
  });

  it.each(["lifetime Pro", "free"] as const)('waits for verified billing before offering a purchase after %s sign-in (spec/app/account/plan.md, "Story: Know my plan")', async (membership) => {
    const now = 1_700_000_000_000;
    const deferred = Promise.withResolvers<void>();
    const lifetime = membership === "lifetime Pro";
    const email = lifetime ? "fixture@alphacompute.ai" : "fixture@example.test";
    const base = makeSnapshot({
      nowMs: now, planKey: lifetime ? "pro_monthly" : "free", source: lifetime ? "grant" : "free", balanceUsdMicros: 0, available: 0,
    });
    const { alpha, scene, runtime } = await bootAccount({
      now, signedIn: false, holdSnapshot: deferred.promise, snapshotStatus: 503,
      snapshot: lifetime ? {
        ...base, includedPlanUsage: true,
        plan: { ...base.plan, effectiveUntil: null },
        grant: base.grant && { ...base.grant, effectiveUntil: null },
      } : base,
    });
    await waitFor(runtime, Session.Machine, (session) => session.known && session.account === 0);
    await openAccountSheet(alpha);
    await completeEmailOtpSignIn(runtime, email, scene.expectedCode);
    await waitFor(runtime, Session.Machine, (session) => session.account > 0);
    await vi.waitFor(() => expect(scene.holdSnapshot).toBeUndefined());
    await openAccountTab(alpha, "Billing");
    await waitFor(runtime, Billing.Machine, (billing) => billing.offers.status === "Loaded");

    const expectPurchasesHidden = () => {
      expect(document.querySelector("#account-funds-amount")).toBeNull();
      expect(document.querySelector("#account-redeem-code")).toBeNull();
      expect(button("Subscribe")).toBeUndefined();
    };
    expectPurchasesHidden();
    await drawn(() => deferred.resolve());
    await vi.waitFor(() => expect(button("Retry plan check")).toBeDefined());
    expectPurchasesHidden();

    scene.snapshotStatus = 200;
    await press("Retry plan check");
    await waitFor(runtime, Plan.Machine, (plan) => plan.standing === (lifetime ? "Member" : "Unfunded"));
    await vi.waitFor(() => {
      expect(document.querySelector("#account-referral-code")).not.toBeNull();
      if (lifetime) {
        expect(document.body.textContent).toContain("Unlimited cloud usage · Free for life");
        expectPurchasesHidden();
      } else {
        expect(document.querySelector("#account-funds-amount")).toBeNull();
        expect(document.querySelector("#account-redeem-code")).not.toBeNull();
        expect(button("Subscribe")).toBeDefined();
      }
    });
    expect(scene.sentEmails).toEqual([email]);
    expect(scene.openedExternalUrls).toEqual([]);
  });

  it.each([
    { source: "subscription", underlyingPlus: false },
    { source: "grant", underlyingPlus: false },
    { source: "grant", underlyingPlus: true },
  ] as const)('shows unlimited Pro from $source with underlying Plus $underlyingPlus (spec/app/account/plan.md, "Story: Know my plan")', async ({ source, underlyingPlus }) => {
    const now = 1_700_000_000_000;
    const paid = makeSnapshot({ nowMs: now, planKey: "pro_monthly", source, balanceUsdMicros: 0, available: 0 });
    const { alpha, runtime } = await bootAccount({
      now, signedIn: true,
      snapshot: {
        ...paid, includedPlanUsage: true, sponsoredInference: true,
        plan: { ...paid.plan, effectiveUntil: source === "grant" ? null : paid.plan.effectiveUntil },
        grant: paid.grant && { ...paid.grant, effectiveUntil: null },
        subscription: underlyingPlus ? makeSnapshot({ nowMs: now, planKey: "plus_monthly" }).subscription : paid.subscription,
      },
    });
    await waitFor(runtime, Plan.Machine, (plan) => plan.standing === "Member" && plan.tier === "Pro");
    await openAccountTab(alpha, "Billing");
    await vi.waitFor(() => {
      const text = document.body.textContent;
      expect(text).toContain(source === "grant" ? "Unlimited cloud usage · Free for life" : "Unlimited cloud usage included in your plan");
      expect(text).not.toContain("Add credits");
      expect(text).not.toContain("Allowance");
      expect(text).not.toContain("Credits");
      expect(Boolean(button("Cancel plan"))).toBe(source === "subscription" || underlyingPlus);
      if (underlyingPlus) {
        expect(text).toContain("Paid subscription: Alpha Plus");
        expect(button("Switch to Pro")).toBeUndefined();
      }
    });
  });

  it('closes billing visits and surfaces a dismissible notice when Stripe portal, checkout, or external browser fails (spec/app/account/billing.md, "Story: Pay in the browser")', async () => {
    const { alpha, scene, runtime } = await bootFreeAccount();
    await openAccountTab(alpha, "Billing");
    await waitFor(runtime, Billing.Machine, (b) => b.offers.status === "Loaded");
    expect(document.body.textContent).toContain("Alpha Plus - $20.00/month");
    expect(document.querySelector("#account-funds-amount")).toBeNull();
    expect(button("Manage billing")).toBeDefined();
    expect(document.body.textContent).not.toContain("\u2014");
    expect(document.body.textContent).not.toContain("\u2013");

    // spec/app/account/billing.md, "Story: Pay in the browser"
    // spec/app/account/billing.md, "A page the phone could not open in the browser is said so, and ends its visit as coming back does"
    scene.portalStatus = 503;
    await press("Manage billing");
    await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.goal === "Portal" && b.notice === "BrowserUnopened");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Could not open Stripe billing. Try again."));
    await press("Dismiss");
    await vi.waitFor(() => expect(document.body.textContent).not.toContain("Could not open Stripe billing. Try again."));

    // spec/app/account/billing.md, "Coming back from the browser, giving up on it, or waiting too long for it, confirms a checkout of this sign-in with Cloud and checks the plan; the return itself changes nothing"
    const delayedPortal = Promise.withResolvers<void>();
    scene.holdPortal = delayedPortal.promise;
    await press("Manage billing");
    await vi.waitFor(() => expect(scene.holdPortal).toBeUndefined());
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "stopWaiting", now: untimed })));
    scene.portalStatus = 200;
    await press("Manage billing");
    await waitFor(runtime, Billing.Machine, (b) => b.visit.open && b.goal === "Portal");
    await vi.waitFor(() => expect(scene.openedExternalUrls).toContain("https://billing.stripe.com/portal"));
    const portal = scene.billingRequests.at(-1);
    expect(portal).toMatchObject({ target: "/api/v1/subscriptions/portal", expectedSessionCredentialId: scene.credentialId });
    expect(portal?.expectedCredentialId).toBeUndefined();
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

    const refuse = Promise.withResolvers<void>();
    const refresh = Promise.withResolvers<void>();
    scene.checkoutStatusCode = 503;
    scene.holdAccountReply = { target: "/api/v1/subscriptions/checkout", wait: refuse.promise };
    try {
      await reviewAndChoosePro(runtime, signIn);
      await vi.waitFor(() => expect(scene.holdAccountReply).toBeUndefined());
      await vi.waitFor(() => expect(document.body.textContent).toContain("Opening Stripe…"));
      expect(document.body.textContent).not.toContain("Check status");
      scene.holdSnapshot = refresh.promise;
      refuse.resolve();
      await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.pending && b.unsettled && b.notice === "ConfirmUnknown");
      await vi.waitFor(() => expect(document.body.textContent).toContain("Rechecking plan…"));
    } finally {
      refuse.resolve();
      refresh.resolve();
    }
    await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.pending && !b.unsettled && b.notice === "ConfirmUnknown");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Payment status unconfirmed"));
    expect(document.body.textContent).not.toContain("Rechecking plan…");
    const manage = await runtime.runPromise(Effect.exit(Billing.Machine.use((m) => m.send({
      type: "manageBilling", eligible: true, signIn, origin: "ByOwner", elsewhere: false, now: untimed,
    }))));
    expect(manage._tag).toBe("Failure");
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
    if (checkoutStatus === "completed") scene.holdPlanAfterCheckout = planRead.promise;
    await reviewAndChoosePro(runtime, signIn);
    if (checkoutStatus === "embedded") {
      // spec/app/account/billing.md, "A page that did not open is never told as anything but paid by Cloud's answer to its checkout"
      await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.pending && b.checkout.session === "cs_1" && b.confirm.outcome === "Refused" && b.notice === "BrowserUnopened");
      await vi.waitFor(() => expect(document.body.textContent).toContain("Could not open Stripe billing. Try again."));
      // spec/app/account/billing.md, "Coming back to Alpha with a visit open confirms and checks once for that visit"
      await press("Dismiss");
      const code = document.querySelector<HTMLInputElement>("#account-redeem-code");
      if (!code) throw new Error("Missing code field");
      await drawn(() => typeInto(code, "GIFT-TEST"));
      expect(button("Redeem")?.disabled).toBe(true);
      const held = Promise.withResolvers<void>();
      scene.holdConfirmation = held.promise;
      scene.confirmCheckoutStatus = "completed";
      scene.checkoutStatus = "open";
      try {
        await press("Check payment status");
        await vi.waitFor(() => expect(scene.holdConfirmation).toBeUndefined());
        await vi.waitFor(() => expect(document.body.textContent).toContain("Checking payment status…"));
        expect(button("Check payment status")).toBeUndefined();
        const checking = await runtime.runPromise(Billing.Machine.use((m) => m.get()));
        expect(checking.visit.number).toBe(1);
        expect(checking.checkout).toMatchObject({ session: "cs_1", command: "cmd-chk-1", signIn });
        expect(checking.confirm).toMatchObject({ id: 2, outcome: "Sent" });
      } finally {
        held.resolve();
      }
      await waitFor(runtime, Billing.Machine, (b) => !b.pending && b.confirm.outcome === "Confirmed" && b.notice === "PlanActive");
      expect(button("Check payment status")).toBeUndefined();
      await vi.waitFor(() => expect(document.body.textContent).toContain("Plan active"));
    } else {
      try {
        await waitFor(runtime, Billing.Machine, (b) => !b.visit.open && b.unsettled && !b.pending && b.checkout.session === "" && b.notice === "Quiet");
        expect((await runtime.runPromise(Plan.Machine.use((m) => m.get()))).standing).toBe("Unfunded");
        const next = await runtime.runPromiseExit(Billing.Machine.use((m) => m.send({ type: "manageBilling", eligible: true, signIn, origin: "ByOwner", elsewhere: false, now: untimed })));
        expect(Exit.isFailure(next)).toBe(true);
      } finally {
        planRead.resolve();
      }
      await waitFor(runtime, Plan.Machine, (p) => p.standing === "Member" && p.tier === "Pro");
      await waitFor(runtime, Billing.Machine, (b) => !b.unsettled && b.notice === "Quiet");
    }
    expect(scene.openedExternalUrls).toEqual([]);
  });

  it('disconnects only the Google grant Cloud names, with no confirmation of the owner asked first (spec/app/account/google.md, "Story: Disconnect a Google account")', async () => {
    const [linked] = accountScene().googleAccounts;
    const first = await bootAccount({
      signedIn: true,
      googleAccounts: [{ ...linked, connectionId: null, identity: { email: "unnamed@alpha.test" } }, linked],
    });
    await waitFor(first.runtime, Google.Machine, (g) => g.list.status === "Loaded" && g.links.length === 2);
    const [unnamed, named] = (await first.runtime.runPromise(Google.Machine.use((m) => m.get()))).links;
    await first.runtime.runPromise(Google.Machine.use((m) => m.send({ type: "askDisconnect", account: unnamed.id })));
    await first.runtime.runPromise(Google.Machine.use((m) => m.send({ type: "confirmDisconnect" })));
    await waitFor(first.runtime, Google.Machine, (g) => g.note === "StillConnected" && g.links.length === 2);
    expect([first.scene.googleReauthCalls, first.scene.disconnectedGrantIds]).toEqual([[], []]);

    await first.runtime.runPromise(Google.Machine.use((m) => m.send({ type: "askDisconnect", account: named.id })));
    await first.runtime.runPromise(Google.Machine.use((m) => m.send({ type: "confirmDisconnect" })));
    await waitFor(first.runtime, Google.Machine, (g) => g.note === "Disconnected" && g.links.length === 1);
    expect([first.scene.googleReauthCalls, first.scene.disconnectedGrantIds]).toEqual([[], ["conn-1"]]);
  });

  // spec/app/account/provider.md, "Story: See where my requests go"
  it("tapping the AI tab shows the AI settings without switching provider or asking to switch to Alpha Cloud", async () => {
    const { alpha, runtime } = await bootFreeAccount();

    await drawn(() => alpha.runtime.runPromise(openAccount("Settings")));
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
    // spec/app/account/session.md, "A verified sign-in waits for a turn in flight to end, then for the agent to be held, before the phone stores it"
    const replying = (inFlight: boolean) => runtime.runPromise(Effect.map(AccountShelf, (s) => { s.replying.set(() => inFlight); }));
    await replying(true);
    await completeEmailOtpSignIn(runtime, "owner@alpha.test", "123456");
    await waitFor(runtime, SignIn.Machine, (s) => s.step === "Closed" && s.ended === "HandedOver");
    await waitFor(runtime, Session.Machine, (s) => s.work === "Holding" && s.deferred);
    await replying(false);
    await waitFor(runtime, Session.Machine, (s) => s.work === "Holding" && !s.deferred);
    statusGate.resolve();
    await drawn(() => statusGate.promise);
    stopGate.resolve();
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting" && s.how === "Email");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && !r.forSignIn);
    expect((await runtime.runPromise(Session.Machine.use((m) => m.get()))).trouble).toBe("Fine");

    const stopsBeforeSignOut = scene.agentStopCalls;
    await replying(true);
    await confirmPanelSignOut();
    await waitFor(runtime, Session.Machine, (s) => s.work === "Leaving" && s.deferred);
    expect([scene.agentStopCalls, scene.signOutCalls]).toEqual([stopsBeforeSignOut, 0]);
    await replying(false);
    await waitFor(runtime, Session.Machine, (s) => s.account === 0 && s.notice === "SignedOut" && s.work === "Resting");
    await waitFor(runtime, Resident.Machine, (r) => !r.forSignIn);
    expect(scene.signOutCalls).toBe(1);
  });

  it("shows signing-out progress and refreshes AccountStatus and VerifiedProfileSummary after sign-out and sign-in settle, keeping where the owner put the language model (spec/app/account/session.md, \"Story: Sign out\"; spec/app/account/session.md, \"Story: Hold the account signed in\")", async () => {
    const modes = [LLM_MODE_CHOSEN_KEY, VOICE_MODE_CHOSEN_KEY, LLM_MODE_KEY, AI_MODE_KEY, VOICE_MODE_KEY];
    onTestFinished(() => { for (const key of modes) localStorage.removeItem(key); });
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

    // spec/app/account/session.md, "Signed in to an account whose plan allows AI, a language model or voice the owner never chose runs on Alpha Cloud, and one the owner chose stays where they put it": signed out, the owner puts the language model on the phone in AI settings and leaves the voice to follow it.
    await selectAccountTab("AI");
    await press("On-Device (Gemma 4)");
    await vi.waitFor(() => expect(modes.map((key) => localStorage.getItem(key))).toEqual(["true", "false", "local", "local", null]));

    await press("Close Account");
    await waitFor(alpha.runtime, Layers.Machine, (l) => !Layers.listed(l, accountLayer));
    await vi.waitFor(() => expect(statusText()).toContain("Signed out"));
    expect(statusText()).not.toContain("owner@alpha.test");

    await openAccountSheet(alpha);
    await completeEmailOtpSignIn(runtime, "owner@alpha.test", "123456");
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')?.textContent).toContain("owner@alpha.test"));
    // spec/app/account/session.md, "Signed in to an account whose plan allows AI, a language model or voice the owner never chose runs on Alpha Cloud, and one the owner chose stays where they put it": signed in again, the voice the owner never chose moves to Alpha Cloud and the language model they put on the phone stays there.
    await vi.waitFor(() => expect(localStorage.getItem(VOICE_MODE_KEY)).toBe("cloud"));
    expect([...modes.map((key) => localStorage.getItem(key)), runtime.runSync(AccountShelf.use((s) => Effect.succeed(s.snapshot()))).aiMode])
      .toEqual(["true", "false", "local", "local", "cloud", "local"]);

    await press("Close Account");
    await waitFor(alpha.runtime, Layers.Machine, (l) => !Layers.listed(l, accountLayer));
    await vi.waitFor(() => expect(statusText()).toContain("owner@alpha.test"));
  });

  // spec/app/account/session.md, "Story: Sign out"
  it.each(["hold", "worker"] as const)("keeps a replacement credential when sign-out is pending at the %s", async (phase) => {
    const { scene, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Session.Machine, (s) => Session.currentSignIn(s) > 0 && s.work === "Resting");
    const before = await runtime.runPromise(Session.Machine.use((m) => m.get()));
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    const gate = Promise.withResolvers<void>();
    const reviewed = scene.credentialId;
    if (phase === "hold") scene.holdAgentStop = gate.promise;
    else scene.holdSignOut = gate.promise;
    try {
      await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "askSignOut" })));
      await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "confirmSignOut", busy: false, now: untimed })));
      await vi.waitFor(() => expect(phase === "hold" ? scene.holdAgentStop : scene.holdSignOut).toBeUndefined());
      scene.credentialId = "same-user-replacement";
    } finally {
      gate.resolve();
    }
    await waitFor(runtime, Session.Machine, (s) => Session.currentSignIn(s) > before.signIn && s.work === "Resting");
    await waitFor(runtime, Resident.Machine, (r) => !r.forSignIn);
    expect(scene.signedIn).toBe(true);
    expect(scene.signOutCalls).toBe(phase === "hold" ? 0 : 1);
    expect(scene.signOutCredential).toBe(phase === "hold" ? undefined : reviewed);
    expect((await runtime.runPromise(AccountShelf)).snapshot().identity?.credentialId).toBe(scene.credentialId);
  });

  // spec/app/account/session.md, "A sign-in or sign-out the phone made outside Alpha is read back only while nothing is under way"
  it("rechecks a visible phone on credential retirement, then ignores duplicate notifications", async () => {
    const { scene, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Session.Machine, (s) => Session.currentSignIn(s) > 0 && s.work === "Resting");
    const read = () => runtime.runPromise(Session.Machine.use((session) => session.get()));
    const before = await read();
    const hint = () => window.dispatchEvent(new Event("alpha-credential-retired"));
    await drawn(hint);
    expect((await read()).store.ticket).toBe(before.store.ticket);
    scene.signedIn = false;
    await drawn(() => { hint(); hint(); });
    await waitFor(runtime, Session.Machine, (s) => s.account === 0 && s.known && s.work === "Resting");
    expect((await read()).store.ticket).toBe(before.store.ticket + 1);
    expect((await runtime.runPromise(AccountShelf.use((shelf) => Effect.succeed(shelf.snapshot())))).identity).toBeUndefined();
    expect(scene.signOutCalls).toBe(0);
  });

  it("reconciles an external phone sign-out and sign-in on resume, with the AI a tool left on the phone moved to Alpha Cloud (spec/app/account/session.md, \"Story: Keep my sign-in across a restart\")", async () => {
    const modes = [LLM_MODE_KEY, AI_MODE_KEY, VOICE_MODE_KEY];
    localStorage.setItem(AI_MODE_KEY, "local");
    onTestFinished(() => { for (const key of modes) localStorage.removeItem(key); });
    const { scene, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    // spec/app/account/session.md, "Signed in to an account whose plan allows AI, a language model or voice the owner never chose runs on Alpha Cloud, and one the owner chose stays where they put it": a phone prepared with the AI on it and already signed in runs it on Alpha Cloud once its plan is checked.
    await waitFor(runtime, Plan.Machine, (p) => Plan.aiOn(p));
    await vi.waitFor(() => expect(modes.map((key) => localStorage.getItem(key))).toEqual(["cloud", "cloud", "cloud"]));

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

  it("resets Account section to Overview after closing a sheet that viewed Billing (spec/app/settings/index.md, \"Each page links to what another area owns there\")", async () => {
    const { alpha, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");

    await openAccountTab(alpha, "Billing");
    await vi.waitFor(() => expect(document.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe("Billing"));

    await press("Close Account");
    await waitFor(alpha.runtime, Layers.Machine, (l) => !Layers.listed(l, accountLayer));

    await openAccountSheet(alpha);
    await vi.waitFor(() => expect(document.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe("Overview"));
  });

  it('respects a persisted owner Stop immediately on reopening until Start agent in Account (spec/app/account/index.md, "Story: Reopen Alpha")', async () => {
    const prior = await bootAccount({ signedIn: true });
    await waitFor(prior.runtime, Resident.Machine, (r) => r.phase === "Up");
    await drawn(() => prior.alpha.runtime.runPromise(Effect.flatMap(Agent, (agent) => agent.life.stop(false))));
    expect(prior.scene.agentOwnerStopped).toBe(true);
    expect(prior.scene.agentState).toBe("stopped");
    for (const dispose of disposers.splice(0)) await dispose();

    const { alpha, runtime, scene, advance } = await bootAccount({
      signedIn: true, agentState: prior.scene.agentState, agentOwnerStopped: prior.scene.agentOwnerStopped,
    });
    await waitFor(runtime, Resident.Machine, (r) =>
      r.phase === "Down" && r.why === "CannotStart" && r.tries === 0 && Resident.ownerIsAsked(r));
    const status = await alpha.runtime.runPromise(Effect.flatMap(Agent, (agent) => agent.life.status()));
    expect(status).toMatchObject({ available: true, state: "stopped" });
    await advance(120_000);
    expect(scene.agentStartCalls).toBe(1);
    expect(scene.agentResidentStarts).toEqual([false]);
    expect(scene.agentOwnerStopped).toBe(true);

    await openAccountSheet(alpha);
    await vi.waitFor(() => expect(button("Start agent")).toBeTruthy());
    await press("Start agent");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && r.tries === 0);
    expect(scene.agentResidentStarts).toEqual([false, true]);
    expect(scene.agentOwnerStopped).toBe(false);
    expect(scene.agentState).toBe("running");
  });

  it.each(["Stopping", "Unstopped"] as const)('reopens an interrupted change from %s without starting until Retry stop (spec/app/account/index.md, "Story: Reopen Alpha")', async (phase) => {
    const prior = await bootAccount({ signedIn: true, agentStopRefused: true });
    await waitFor(prior.runtime, Resident.Machine, (r) => r.phase === "Up");
    await drawn(() => prior.runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "hold" }, From.signInChange))));
    await vi.waitFor(() => expect(prior.scene.pendingAgentStop).toBe("ForChange"));
    if (phase === "Unstopped") await prior.advance(30_000);
    await waitFor(prior.runtime, Resident.Machine, (r) => r.phase === phase);
    for (const dispose of disposers.splice(0)) await dispose();

    const { alpha, runtime, scene } = await bootAccount({
      signedIn: true, agentState: "running", pendingAgentStop: prior.scene.pendingAgentStop!,
    });
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Unstopped" && !r.forSignIn && r.why === "ForChange");
    expect(scene.agentStartCalls).toBe(0);
    expect(scene.agentStopCalls).toBe(0);
    await openAccountSheet(alpha);
    await press("Retry stop");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    expect(scene.agentStopCalls).toBe(1);
    expect(scene.pendingAgentStop).toBeUndefined();
    expect(scene.agentOwnerStopped).toBe(false);
    expect(scene.agentResidentStarts).toEqual([false]);
  });

  async function bootWithPendingStop(pendingAgentStop: "JoinedChange" | "ForChange", agentState: "running" | "stopped", lostStopReads: number) {
    const run = await bootAccount({ signedIn: true, agentState, pendingAgentStop, lostStopReads });
    const { runtime, scene } = run;
    if (lostStopReads === 2) {
      await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.why === "CannotStart");
      scene.emitAgentStatus?.({ state: "running", available: true, epoch: 2, requestBodyLimit: 1_048_576 });
    }
    return run;
  }

  it.each([0, 1, 2])('keeps a cancelled join on reopening after %i unreadable stop replies (spec/app/account/index.md, "Story: Reopen Alpha")', async (lostStopReads) => {
    const { alpha, runtime, scene } = await bootWithPendingStop("JoinedChange", "running", lostStopReads);
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Unstopped");
    const pending = await runtime.runPromise(Resident.Machine.use((m) => m.get()));
    expect(pending).toMatchObject({ why: "ForChange", cancelledJoin: true, erasing: false });
    expect(scene.agentStopCalls).toBe(0);
    await openAccountSheet(alpha);
    await press("Retry stop");
    await waitFor(runtime, Resident.Machine, (r) => Resident.ownerIsAsked(r) && r.why === "Cancelled");
    expect(scene.pendingAgentStop).toBeUndefined();
    expect(scene.agentStopCalls).toBe(1);
    expect(scene.agentOwnerStopped).toBe(false);
    expect(scene.agentResidentStarts).toEqual([]);
    await vi.waitFor(() => expect(button("Start agent")).toBeTruthy());
    await press("Start agent");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    expect(scene.agentResidentStarts).toEqual([true]);
  });

  // spec/app/account/index.md, "Rechecking the phone keeps the current stop and retires a superseded retry"
  it.each([
    ["running", 1], ["stopped", 1], ["running", 2],
  ] as const)("rechecks a %s agent after losing %i stop replies at boot", async (agentState, lostStopReads) => {
    const { runtime, scene } = await bootWithPendingStop("ForChange", agentState, lostStopReads);
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Unstopped" || r.phase === "Up");
    expect(scene.lostStopReads).toBeUndefined();
    expect(scene.agentStartCalls).toBe(0);
    expect(scene.agentStopCalls).toBe(0);
    const state = await runtime.runPromise(Resident.Machine.use((m) => m.get()));
    expect(state).toMatchObject({ phase: "Unstopped", why: "ForChange" });
    expect(Resident.canStopRetired(state, state.halt + 1, state.launch)).toBe(false);
    expect(Resident.canStopRetired(state, state.halt, state.launch + 1)).toBe(false);
    expect(Resident.canStopFound(state, state.launch, "Cancelled", false)).toBe(false);

    await drawn(() => runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "hold" }, From.signInChange))));
    delete scene.pendingAgentStop;
    scene.emitAgentStatus?.({ state: agentState, available: true, epoch: 2, requestBodyLimit: 1_048_576 });
    const held = await runtime.runPromise(Resident.Machine.use((m) => m.get()));
    expect(held.phase).toBe("Unstopped");
    expect(Resident.canStopRetired(held, held.halt, held.launch)).toBe(false);
    await drawn(() => runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "release" }, From.signInChange))));
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    expect(scene.agentStopCalls).toBe(0);
    expect(scene.agentResidentStarts).toEqual(agentState === "running" ? [] : [false]);
  });

  // spec/app/account/index.md, "Rechecking the phone keeps the current stop and retires a superseded retry"
  it("retires another page's confirmed retry without clearing the owner's Stop", async () => {
    const { scene, runtime } = await bootAccount({
      signedIn: true, agentState: "stopped", agentOwnerStopped: true, pendingAgentStop: "Cancelled",
    });
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Unstopped");
    delete scene.pendingAgentStop;
    scene.emitAgentStatus?.({ state: "stopped", available: true, epoch: 2, requestBodyLimit: 1_048_576 });
    await waitFor(runtime, Resident.Machine, (r) => Resident.ownerIsAsked(r));
    expect(scene.agentStopCalls).toBe(0);
    expect(scene.agentResidentStarts).toEqual([false]);
    expect(scene.agentOwnerStopped).toBe(true);
  });

  // spec/app/account/index.md, "Rechecking the phone keeps the current stop and retires a superseded retry"
  it("waits for both supervisors to settle when a missing key hides the stop", async () => {
    const { scene, runtime, advance } = await bootAccount({ signedIn: true, maskStoppedAgent: true, settlingStop: true });
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    await drawn(() => runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "hold" }, From.signInChange))));
    await vi.waitFor(() => expect(scene.settlingStop).toBeUndefined());
    expect(scene.pendingAgentStop).toBe("ForChange");
    expect((await runtime.runPromise(Resident.Machine.use((m) => m.get()))).phase).toBe("Stopping");
    await advance(100);
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.forSignIn);
    expect(scene.pendingAgentStop).toBeUndefined();
    expect(scene.agentStopCalls).toBe(1);
    expect(scene.agentStartCalls).toBe(0);
  });

  it.each(["Cancelled", "Erased"] as const)('retains a pending permanent %s stop and never turns it into a temporary one (spec/app/account/index.md, "Story: Reopen Alpha")', async (purpose) => {
    const { alpha, runtime, scene } = await bootAccount({ agentState: "running", pendingAgentStop: purpose });
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Unstopped" && r.why === purpose);
    await openAccountSheet(alpha);
    // spec/app/account/index.md, "The owner sees starting, ready, recovering, stopped or offline"
    await vi.waitFor(() => expect(document.body.textContent).toContain("Recovering"));
    await press("Retry stop");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.erasing === (purpose === "Erased"));
    expect(scene.agentStartCalls).toBe(0);
    expect(scene.agentOwnerStopped).toBe(true);
    expect(scene.pendingAgentStop).toBeUndefined();
  });

  it.each([false, true])('resumes after a temporary sign-in hold only if allowed by the native owner Stop (%s) (spec/app/account/index.md, "Story: Change what the agent runs on")', async (ownerStopped) => {
    const { runtime, scene, advance } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Session.Machine, (s) => s.known && s.account > 0 && s.work === "Resting");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    if (ownerStopped) {
      scene.agentOwnerStopped = true;
      scene.agentState = "stopped";
    }
    await drawn(() => runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "hold" }, From.signInChange))));
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.forSignIn && r.why === "ForChange");
    expect(scene.agentStopCalls).toBe(1);
    expect(scene.agentState).toBe("stopped");
    expect(scene.agentOwnerStopped).toBe(ownerStopped);

    await drawn(() => runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "release" }, From.signInChange))));
    if (ownerStopped) {
      await waitFor(runtime, Resident.Machine, (r) => !r.forSignIn && r.why === "CannotStart" && Resident.ownerIsAsked(r));
      await advance(120_000);
    } else {
      await waitFor(runtime, Resident.Machine, (r) => !r.forSignIn && r.phase === "Up");
    }
    expect(scene.agentStartCalls).toBe(1);
    expect(scene.agentResidentStarts).toEqual([false]);
    expect(scene.agentOwnerStopped).toBe(ownerStopped);
    expect(scene.agentState).toBe(ownerStopped ? "stopped" : "running");
  });

  it('confirms a delayed running report before clearing a refusal (spec/app/account/index.md, "A down agent that failed or could not start joins immediately when the phone reports it running")', async () => {
    const { runtime, scene } = await bootAccount({
      signedIn: true, agentState: "failed", agentFailure: "config", immediateAgentFailure: "config",
    });
    const resident = () => runtime.runPromise(Resident.Machine.use((m) => m.get()));
    await waitFor(runtime, Resident.Machine, (r) => r.why === "CannotStart" && Resident.ownerIsAsked(r));
    const refused = await resident();
    const first = Promise.withResolvers<void>();
    const second = Promise.withResolvers<void>();
    try {
      scene.holdAgentStatus = first.promise;
      scene.emitAgentStatus?.({ available: true, epoch: 1, requestBodyLimit: 1_048_576, state: "running" });
      await vi.waitFor(() => expect(scene.holdAgentStatus).toBeUndefined());
      expect(await resident()).toEqual(refused);

      scene.holdAgentStatus = second.promise;
      scene.agentState = "running";
      scene.agentFailure = undefined;
      scene.emitAgentStatus?.({ available: true, epoch: 2, requestBodyLimit: 1_048_576, state: "running" });
      first.resolve();
      await vi.waitFor(() => expect(scene.holdAgentStatus).toBeUndefined());
      expect(await resident()).toEqual(refused);
      second.resolve();
      await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && r.launch === refused.launch);
      expect(scene.agentStartCalls).toBe(1);
    } finally {
      first.resolve();
      second.resolve();
    }
  });

  it.each(["config", "credential"] as const)('stops retrying a %s refusal and joins a later launch (spec/app/account/index.md, "A start refused for a reason another start cannot fix asks the owner at once")', async (failure) => {
    const { runtime, scene, advance } = await bootAccount({
      signedIn: true, agentState: "failed", agentFailure: failure, immediateAgentFailure: failure,
    });
    await waitFor(runtime, Resident.Machine, (r) =>
      r.phase === "Down" && r.why === "CannotStart" && r.tries === 0 && Resident.ownerIsAsked(r));
    await advance(120_000);
    expect(scene.agentStartCalls).toBe(1);

    scene.agentState = "running";
    scene.agentFailure = undefined;
    scene.emitAgentStatus?.({ available: true, epoch: 3, requestBodyLimit: 1_048_576, state: "running" });
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && r.tries === 0);
    expect(scene.agentStartCalls).toBe(1);
  });

  // spec/app/account/index.md, "A request the agent did not answer makes Alpha check that it is alive, at most once every ten seconds"
  it.each(["request", "stream"])('checks an unanswered agent %s without waiting for a status report (spec/app/account/index.md, "Story: Come back after a failure")', async (kind) => {
    const { alpha, runtime, scene, advance } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Bound");
    const agent = await alpha.runtime.runPromise(Agent);
    scene.agentRequest = () => {
      scene.agentState = "failed";
      return Promise.reject(rejection("Broken"));
    };
    scene.agentStreamEnd = () => {
      scene.agentState = "failed";
      return "error";
    };
    const pending = kind === "stream" ? agent.runtime.stream("/api/chat", {}) : agent.runtime.request("/api/agents");
    await expect(pending).rejects.toThrow("TransportFailed");
    await vi.waitFor(async () => expect(await runtime.runPromise(Resident.Machine.use((m) => m.get()))).toMatchObject({
      phase: "Down", why: "FoundDead", liveness: { ticket: 1 }, checkPending: false,
    }));
    await advance(3_000);
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    expect(scene.agentResidentStarts).toEqual([false]);
  });

  it('ignores agent refusals, aborted streams and unanswered requests from a previous launch (spec/app/account/index.md, "Story: Come back after a failure")', async () => {
    const { alpha, runtime, scene, advance } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Bound");
    const agent = await alpha.runtime.runPromise(Agent);
    const read = () => agent.runtime.request("/api/agents");
    const resident = () => runtime.runPromise(Resident.Machine.use((m) => m.get()));
    scene.agentRequest = () => Promise.resolve({ status: 503, data: { error: "TransportFailed" } });
    await expect(read()).rejects.toMatchObject({ status: 503 });
    for (const code of ["Busy", "Restarted"]) {
      scene.agentRequest = () => Promise.reject(rejection(code));
      await expect(read()).rejects.toThrow("TransportFailed");
    }
    scene.agentStreamEnd = () => "aborted";
    await expect(agent.runtime.stream("/api/chat", {})).rejects.toThrow("TransportFailed");
    await advance(10_000);
    expect((await resident()).liveness.ticket).toBe(0);

    const sent = Promise.withResolvers<void>();
    const delayed = Promise.withResolvers<never>();
    scene.agentRequest = () => { sent.resolve(); return delayed.promise; };
    const previous = expect(read()).rejects.toThrow("TransportFailed");
    await sent.promise;
    await drawn(() => runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "hold" }, From.signInChange))));
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.forSignIn);
    await drawn(() => runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "release" }, From.signInChange))));
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && r.launch === 2);
    delayed.reject(rejection("Broken"));
    await previous;
    await advance(10_000);
    expect(await resident()).toMatchObject({ phase: "Up", liveness: { ticket: 0 }, checkPending: false });

    // spec/app/account/index.md, "An agent found dead is down, or waits for a review of what it kept"
    for (const [index, response] of ["rejected", "silent"].entries()) {
      const ticket = index + 1;
      const status = Promise.withResolvers<void>();
      scene.agentRequest = () => {
        scene.holdAgentStatus = status.promise;
        return Promise.reject(rejection("Broken"));
      };
      await expect(read()).rejects.toThrow("TransportFailed");
      await vi.waitFor(async () => expect((await resident()).liveness).toMatchObject({ ticket, status: "Loading" }));
      if (response === "rejected") status.reject(rejection("Broken"));
      else await advance(Resident.livenessGap);
      await vi.waitFor(async () => expect(await resident()).toMatchObject({
        phase: "Up", liveness: { ticket, status: "Loaded" }, checkPending: false,
      }));
      status.resolve();
      if (response === "rejected") await advance(Resident.livenessGap);
    }
    expect(scene.agentResidentStarts).toEqual([false]);
  });

  // spec/app/account/index.md, "A request the agent did not answer makes Alpha check that it is alive, at most once every ten seconds"
  it('checks a second death after a quick recovery once the original gap expires (spec/app/account/index.md, "Story: Come back after a failure")', async () => {
    const { runtime, scene, advance } = await bootAccount({ signedIn: true });
    const resident = () => runtime.runPromise(Resident.Machine.use((m) => m.get()));
    const failed = (epoch: number) => {
      scene.agentState = "failed";
      scene.emitAgentStatus?.({ available: true, epoch, requestBodyLimit: 1_048_576, state: "failed", failure: "runtime" });
    };
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    failed(1);
    await waitFor(runtime, Resident.Machine, (r) => r.why === "FoundDead");
    await advance(3_000);
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    expect(scene.agentResidentStarts).toEqual([false]);

    failed(2);
    await vi.waitFor(async () => expect(await resident()).toMatchObject({ phase: "Up", checkPending: true, liveness: { ticket: 1 } }));
    await advance(6_000);
    failed(2);
    await advance(999);
    expect(await resident()).toMatchObject({ phase: "Up", checkPending: true, liveness: { ticket: 1 } });
    await advance(1);
    await vi.waitFor(async () => expect(await resident()).toMatchObject({
      phase: "Down", why: "FoundDead", checkPending: false, liveness: { ticket: 2 },
    }));
    await advance(3_000);
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    expect(scene.agentResidentStarts).toEqual([false, false]);
  });

  async function holdProbeThroughFailure() {
    const { runtime, scene, advance } = await bootAccount({ signedIn: true });
    const resident = () => runtime.runPromise(Resident.Machine.use((m) => m.get()));
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Bound");
    const gate = Promise.withResolvers<void>();
    scene.holdAgentStatus = gate.promise;
    try {
      scene.emitAgentStatus?.({ available: true, epoch: 1, requestBodyLimit: 1_048_576, state: "starting" });
      await vi.waitFor(() => expect(scene.holdAgentStatus).toBeUndefined());
      scene.agentState = "failed";
      scene.emitAgentStatus?.({ available: true, epoch: 1, requestBodyLimit: 1_048_576, state: "failed", failure: "runtime" });
      await vi.waitFor(async () => expect(await resident()).toMatchObject({ checkPending: true, liveness: { status: "Loading", ticket: 1 } }));
      return { runtime, scene, advance, resident, gate };
    } catch (error) {
      gate.resolve();
      throw error;
    }
  }

  // spec/app/account/index.md, "The agent is checked only while it is up"
  it('recovers when a check never answers and ignores the old running snapshot (spec/app/account/index.md, "Story: Come back after a failure")', async () => {
    const { runtime, scene, advance, resident, gate } = await holdProbeThroughFailure();
    try {
      await advance(9_999);
      expect(await resident()).toMatchObject({ phase: "Up", checkPending: true });
      await advance(1);
      expect(await resident()).toMatchObject({ phase: "Down", why: "FoundDead", checkPending: false });
    } finally {
      gate.resolve();
    }
    await advance(2_999);
    expect(await resident()).toMatchObject({ phase: "Down", why: "FoundDead" });
    await advance(1);
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    expect(scene.agentResidentStarts).toEqual([false]);
  });

  // spec/app/account/index.md, "The agent is checked only while it is up"
  it.each([false, true])('retains a failure during a status read and cancels its recheck on hold (%s) (spec/app/account/index.md, "Story: Come back after a failure")', async (hold) => {
    const { runtime, scene, advance, resident, gate } = await holdProbeThroughFailure();
    gate.resolve();
    await vi.waitFor(async () => expect(await resident()).toMatchObject({ phase: "Up", checkPending: true, liveness: { status: "Loaded" } }));
    if (hold) {
      await drawn(() => runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "hold" }, From.signInChange))));
      await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.forSignIn);
    }
    await advance(10_000);
    await vi.waitFor(async () => expect(await resident()).toMatchObject({
      phase: "Down", why: hold ? "ForChange" : "FoundDead", checkPending: false, liveness: { ticket: hold ? 1 : 2 },
    }));
    expect(scene.agentResidentStarts).toEqual([]);
  });

  // spec/app/account/index.md, "The agent is down once the phone confirms that it stopped, and a stop it did not confirm is shown and can be tried again"
  it.each([false, true])('retries a newer failed launch and waits for a confirmed stop if a sign-in hold interrupts the retry (%s) (spec/app/account/index.md, "Story: Come back after a failure")', async (hold) => {
    const { alpha, runtime, scene, advance } = await bootAccount({
      signedIn: true, agentState: "stopped", immediateAgentFailure: "payload",
    });
    await vi.waitFor(async () => {
      const state = await runtime.runPromise(Resident.Machine.use((m) => m.get()));
      expect(state).toMatchObject({ phase: "Down", why: "StartFailed", tries: 0 });
    });
    expect(scene.agentStartCalls).toBe(1);
    const status = Promise.withResolvers<void>();
    if (hold) scene.holdAgentStatus = status.promise;
    await advance(Resident.wait(0));
    if (hold) {
      await vi.waitFor(() => expect(scene.holdAgentStatus).toBeUndefined());
      scene.agentStopRefused = true;
      await drawn(() => runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "hold" }, From.signInChange))));
      await waitFor(runtime, Resident.Machine, (r) => r.phase === "Stopping");
      status.resolve();
      await drawn(() => runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "release" }, From.signInChange))));
      await advance(30_000);
      await waitFor(runtime, Resident.Machine, (r) => r.phase === "Unstopped");
      expect(scene.agentState).toBe("failed");
      scene.agentStopRefused = false;
      await openAccountSheet(alpha);
      await press("Retry stop");
    }
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && r.tries === 0);
    expect(scene.agentStartCalls).toBe(2);
  });

  it("recovers Resident and Binding across Cloud sign-out and sign-in without a credential retry storm, and joins when the phone reports running (spec/app/account/index.md, \"Story: Change what the agent runs on\"; spec/app/account/index.md, \"A down agent that failed or could not start joins immediately when the phone reports it running\")", async () => {
    const { alpha, scene, runtime, advance } = await bootAccount({
      signedIn: true,
      requireCredentialForAgent: true,
    });
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up");
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Bound" && b.cloud);

    await openAccountSheet(alpha);
    await confirmPanelSignOut();
    await waitFor(runtime, Session.Machine, (s) => s.account === 0 && s.notice === "SignedOut" && s.work === "Resting");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.why === "CannotStart" && !r.forSignIn);
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Unbound" && !b.cloud);

    const startsWhileSignedOut = scene.agentStartCalls;
    await advance(120_000);
    expect(scene.agentStartCalls).toBe(startsWhileSignedOut);

    const stopsBeforeSignIn = scene.agentStopCalls;
    await completeEmailOtpSignIn(runtime, "owner@alpha.test", "123456");
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && !r.forSignIn);
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Bound" && b.cloud);
    expect(scene.agentStopCalls).toBe(stopsBeforeSignIn);

    scene.agentStartFailuresLeft = Resident.maxTries;
    scene.agentState = "failed";
    scene.agentFailure = undefined;
    scene.emitAgentStatus?.({ available: true, epoch: 50, requestBodyLimit: 1_048_576, state: "failed", failure: "runtime" });
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.why === "FoundDead");
    for (const attempt of [0, 1, 2, 3]) {
      await advance(Resident.wait(attempt));
      const expectedTries = attempt + 1;
      await waitFor(runtime, Resident.Machine, (r) => r.phase === "Down" && r.why === "StartFailed" && r.tries === expectedTries);
    }
    const exhausted = await runtime.runPromise(Resident.Machine.use((m) => m.get()));
    expect(Resident.ownerIsAsked(exhausted)).toBe(true);

    scene.agentState = "running";
    scene.emitAgentStatus?.({ available: true, epoch: 99, requestBodyLimit: 1_048_576, state: "running" });
    await waitFor(runtime, Resident.Machine, (r) => r.phase === "Up" && r.tries === 0);
    await waitFor(runtime, Binding.Machine, (b) => b.status === "Bound" && b.cloud);
  });

  it("resets native Google agent consent on sign-out and isolates per-account switches across Account A and Account B (spec/app/account/access.md, \"Story: Keep the switches to their sign-in, across a restart and an erase\")", async () => {
    const { alpha, scene, runtime } = await bootAccount({
      signedIn: true,
      userId: "user-a",
      email: "a@alpha.test",
      credentialId: "cred-a",
    });
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    await waitFor(runtime, Access.Machine, (a) => a.read.status === "Loaded");

    await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which: "MailChanges", on: true }, From.owner)));
    await waitFor(runtime, Access.Machine, (a) => Access.shown(a).mail && !a.saving);
    await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which: "CalendarEdits", on: true }, From.owner)));
    await waitFor(runtime, Access.Machine, (a) => Access.shown(a).mail && Access.shown(a).calendar && !a.saving);
    await runtime.runPromise(Access.Machine.use((m) => m.send({ type: "setAccess", which: "DriveChanges", on: true }, From.owner)));
    await waitFor(runtime, Access.Machine, (a) => Access.shown(a).drive && !a.saving);

    scene.agentConsentCalls.length = 0;
    await openAccountSheet(alpha);
    await confirmPanelSignOut();
    await waitFor(runtime, Session.Machine, (s) => s.account === 0 && s.work === "Resting");
    expect(scene.agentConsentCalls).toContainEqual({ gmailChanges: false, calendarEdits: false, driveChanges: false });

    scene.agentConsentCalls.length = 0;
    scene.userId = "user-b";
    scene.email = "b@alpha.test";
    scene.credentialId = "cred-b";
    await completeEmailOtpSignIn(runtime, "b@alpha.test", "123456");
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    await waitFor(runtime, Access.Machine, (a) => a.read.status === "Loaded");
    const accountBAccess = await runtime.runPromise(Access.Machine.use((m) => m.get()));
    expect(Access.shown(accountBAccess)).toEqual({ mail: false, calendar: false, drive: false });
    expect(scene.agentConsentCalls.some((call) => call.gmailChanges || call.calendarEdits || call.driveChanges)).toBe(false);

    await confirmPanelSignOut();
    await waitFor(runtime, Session.Machine, (s) => s.account === 0 && s.work === "Resting");

    scene.agentConsentCalls.length = 0;
    scene.userId = "user-a";
    scene.email = "a@alpha.test";
    scene.credentialId = "cred-a-2";
    await completeEmailOtpSignIn(runtime, "a@alpha.test", "123456");
    await waitFor(runtime, Session.Machine, (s) => s.account > 0 && s.known && s.work === "Resting");
    await waitFor(runtime, Access.Machine, (a) => a.read.status === "Loaded" && Access.shown(a).mail && Access.shown(a).calendar && Access.shown(a).drive);
    expect(scene.agentConsentCalls).toContainEqual({ gmailChanges: true, calendarEdits: true, driveChanges: true, expectedCredentialId: "cred-a-2" });
  });

  // spec/app/account/codes.md, "Leaving or refreshing the account page retires its referral without changing a submission"
  it('retires a billing referral on leaving and refuses an inactive replacement (spec/app/account/codes.md, "Story: Share or apply a referral")', async () => {
    const { alpha, runtime, scene } = await bootFreeAccount();
    await openAccountTab(alpha, "Billing");
    await waitFor(runtime, Codes.Machine, (state) => state.referral.status === "Loaded");
    const shelf = await runtime.runPromise(AccountShelf);
    const first = scene.referral.code;
    await vi.waitFor(() => expect(document.body.textContent).toContain(first));
    await selectAccountTab("AI");
    await waitFor(runtime, Codes.Machine, (state) => state.referral.status === "Idle");
    await vi.waitFor(() => expect(shelf.snapshot().referral).toBeUndefined());
    scene.referral = { ...scene.referral, code: "NO-LONGER-ACTIVE", is_active: false };
    await selectAccountTab("Billing");
    await waitFor(runtime, Codes.Machine, (state) => state.referral.status === "Failed");
    expect(shelf.snapshot().referral).toBeUndefined();
    expect(document.body.textContent).not.toContain(first);
    expect(document.body.textContent).not.toContain(scene.referral.code);
    expect(document.body.textContent).toContain("Referral unavailable");
    scene.referral = { ...scene.referral, code: "FRESH-REF", is_active: true };
    expect(button("Retry")?.dataset.story).toBe('spec/app/account/codes.md, "Story: Share or apply a referral"');
    await press("Retry", "readReferral");
    await waitFor(runtime, Codes.Machine, (state) => state.referral.status === "Loaded");
    await vi.waitFor(() => expect(document.body.textContent).toContain("FRESH-REF"));
    expect(document.body.textContent).not.toContain(first);
  });

  it('does not fetch referrals on fresh boot while signed out or before opening Billing, and loads referrals on demand in Billing when signed in (spec/app/account/codes.md, "Story: Share or apply a referral")', async () => {
    const signedOut = await bootAccount({ signedIn: false });
    await waitFor(signedOut.runtime, Session.Machine, (s) => s.known && s.account === 0);
    const signedOutCodes = await signedOut.runtime.runPromise(Codes.Machine.use((m) => m.get()));
    expect(signedOutCodes.referral.status).toBe("Idle");
    await closeAll();

    const { alpha, runtime } = await bootAccount({ signedIn: true });
    await waitFor(runtime, Session.Machine, (s) => s.known && s.account > 0);
    const beforeBilling = await runtime.runPromise(Codes.Machine.use((m) => m.get()));
    expect(beforeBilling.referral.status).toBe("Idle");

    await openAccountTab(alpha, "Billing");
    await waitFor(runtime, Codes.Machine, (state) => state.referral.status === "Loaded");
    expect(runtime.runSync(AccountShelf).snapshot().referral).toMatchObject({ code: "ALPHA-REF" });
  });
});

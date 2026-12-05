import type { BillingSnapshot } from "@elizaos/cloud";
import type { Locator, Page, Route } from "playwright";
import { checkoutSession } from "../../fakes/cloud.ts";
import type { AreaFlows, Capture, Flow, PhoneWorld, Unshown } from "../flow.ts";
import { control, openChat, send } from "./assistant.ts";
import { type Answer, answering } from "./settings.ts";

/**
 * The fake phone signed out of Alpha Cloud, whose sign-in answers as `ElizaSignInPlugin.java` does: `123456` is the
 * code, `654321` the second check, each good for ten minutes, after which the phone has ended the attempt: it refuses a
 * check or a resend of it as expired, and has nothing left to cancel. A number not in international form is refused
 * (`SignInPolicy.validPhone`). A browser sign-in not back within ten minutes is ended as expired too. `world.voice.captureSignIn` says what the next code asks for or how it fails, holds an answer
 * until it is released, and ends a Google sign-in waiting in the browser.
 */
function signedOut(world: PhoneWorld) {
  world.signedIn = false;
  const shape = {
    factor: "", ended: "", failSend: false, failResend: false, failVerify: false, failFactor: false, statusFails: false, storeFails: false, hold: false,
    release: () => undefined as unknown, finishGoogle: (how?: string) => how as unknown,
  };
  Object.assign(world.voice, { captureSignIn: shape });
  let request = 0;
  let attempt = 0;
  let until = 0;
  let phase: "idle" | "code" | "second" | "ended" = "idle";
  const refused = (code: string) => Promise.reject(Object.assign(new Error(code), { code }));
  const held = () => (shape.hold ? new Promise<void>((resolve) => { shape.release = () => resolve(); }) : Promise.resolve());
  const live = () => {
    if ((phase === "code" || phase === "second") && Date.now() >= until) phase = "ended";
    return phase === "code" || phase === "second";
  };
  const ended = (problem: string) => {
    phase = "ended";
    return { request: ++request, attempt, verdict: "ended", problem };
  };
  const again = (retry: string) => ({ request: ++request, attempt, verdict: "try-again", retry });
  const delivered = () => {
    attempt += 1;
    phase = "code";
    until = Date.now() + 600_000;
    return { request: ++request, attempt, verdict: "code-on-its-way", expiresAt: until, resendAt: Date.now() + 30_000 };
  };
  const signedIn = () => {
    if (shape.storeFails) return ended("expired");
    phase = "idle";
    world.signedIn = true;
    return { request: ++request, attempt, verdict: "signed-in-as", credentialId: world.voice.credentialId, google: "not-requested" };
  };
  const factorAsked = () => {
    phase = "second";
    until = Date.now() + 600_000;
    return { request: ++request, attempt, verdict: "factor-asked", factors: [shape.factor], expiresAt: until };
  };
  const send = async () => {
    await held();
    if (!shape.failSend) return delivered();
    attempt += 1;
    return ended("unavailable");
  };
  world.voice.startupSignIn = {
    status: ({ environment }) => shape.statusFails ? refused("unavailable") : Promise.resolve({
      environment, methodsKnown: true, email: true, sms: true, google: true, googleMode: "browser",
      account: world.signedIn
        ? { signedIn: true, userId: "user-1", organizationId: world.voice.organizationId, credentialId: world.voice.credentialId, keyExpiresAt: 4_102_444_800_000 }
        : { signedIn: false },
    }),
    startEmail: send,
    startPhone: ({ phone }) => (/^\+[1-9][0-9]{6,14}$/.test(String(phone)) ? send() : refused("invalid-input")),
    startGoogle: () => new Promise((resolve) => {
      attempt += 1;
      let open = true;
      const finish = (answer: () => unknown) => {
        if (!open) return;
        open = false;
        resolve(answer());
      };
      shape.finishGoogle = (how = "") => {
        finish(how === "cancelled" || how === "expired" ? () => ended(how) : how === "factor" ? factorAsked : signedIn);
        return undefined;
      };
    }),
    resend: async () => {
      if (!live()) return refused("expired");
      await held();
      return shape.failResend ? again("unavailable") : delivered();
    },
    cancel: () => {
      const cancelled = live();
      phase = cancelled ? "idle" : phase;
      return Promise.resolve({ cancelled });
    },
    sendFactorCode: () => shape.failFactor ? refused("unavailable") : Promise.resolve({ attempt }),
    verify: async ({ code }) => {
      if (!live()) return refused("expired");
      await held();
      if (shape.failVerify) return again("unavailable");
      if (shape.ended !== "") return ended(shape.ended);
      if (String(code) !== (phase === "second" ? "654321" : "123456")) return again("wrong-code");
      return phase === "second" || shape.factor === "" ? signedIn() : factorAsked();
    },
  };
}

/** What a flow sets on the signed-out phone's sign-in, in the page. */
interface SignInShape {
  factor: "" | "totp" | "sms";
  ended: "" | "rejected" | "too-many-attempts";
  failSend: boolean;
  failResend: boolean;
  failVerify: boolean;
  failFactor: boolean;
  statusFails: boolean;
  storeFails: boolean;
  hold: boolean;
}

/** The signed-out phone's sign-in shaped by `change`, in the page. */
async function shapeSignIn({ onPhone }: Capture, change: Partial<SignInShape>) {
  await onPhone((world, argument) => { Object.assign((world.voice as unknown as { captureSignIn: object }).captureSignIn, argument); }, change);
}

/** The answer the signed-out phone holds let go, and no later one held. */
async function releaseSignIn({ onPhone }: Capture) {
  await onPhone((world) => {
    const shape = (world.voice as unknown as { captureSignIn: { hold: boolean; release: () => void } }).captureSignIn;
    shape.hold = false;
    shape.release();
  });
}

/** The Google sign-in waiting in the browser ended: signed in, cancelled there, asking for a second check, or given up by the phone, whose `BrowserSignIn.java` ends it as expired after ten minutes. */
async function finishGoogle({ onPhone }: Capture, how: "" | "cancelled" | "expired" | "factor" = "") {
  await onPhone((world, argument) => { (world.voice as unknown as { captureSignIn: { finishGoogle: (how: unknown) => void } }).captureSignIn.finishGoogle(argument); }, how);
}

/** Waits for the sign-in screen a signed-out phone opens on. */
const signInShown = (page: Page) => page.getByRole("button", { name: "Continue with Google" }).waitFor({ timeout: 180_000 });

/** The phone's network as Android reports it, online unless told otherwise, and Alpha brought to the front again, so it reads it. */
async function network({ page, onPhone }: Capture, change: { online?: boolean; validated?: boolean; wifiActive?: boolean }) {
  await onPhone((world, argument) => {
    const { online, validated, wifiActive } = argument as { online: boolean; validated: boolean; wifiActive: boolean };
    world.settings.connectivity = { online, validated, captivePortal: false, ssid: online && wifiActive ? "home" : null };
    Object.assign(world.settings.facts, { wifiActive });
  }, { online: true, validated: true, wifiActive: true, ...change });
  await awayAndBack(page);
}

/** Types `code` into the sign-in screen's code field and verifies it. */
async function enterCode(page: Page, code: string) {
  await page.getByLabel("Code", { exact: true }).fill(code);
  await page.getByRole("button", { name: "Verify" }).click();
}

/** The owner's address typed and a code asked for, until the code field shows. */
async function codeSent(page: Page) {
  await page.getByLabel("Email", { exact: true }).fill("owner@alpha.test");
  await page.getByRole("button", { name: "Send code" }).click();
  await page.getByLabel("Code", { exact: true }).waitFor();
}

/** The page's clock, taken over before Alpha starts again in it, so every timer Alpha sets can be moved on and Alpha never reads the clock while it is being taken over. */
async function clocked(page: Page) {
  const address = page.url();
  await page.goto("about:blank");
  await page.clock.install();
  await page.goto(address);
}

/** The page's clock moved on by `ms`, as when the phone sits that long, and Alpha brought to the front again. */
async function later(page: Page, ms: number) {
  await page.clock.fastForward(ms);
  await awayAndBack(page);
  await page.waitForTimeout(2500);
}

/** The sheet's Redeem code, and its Referral where asked, open again after the sheet read the account afresh and closed them. */
async function codesOpen(page: Page, referral = false) {
  await page.waitForTimeout(2000);
  const sheet = page.getByRole("dialog");
  if (!(await page.getByLabel("Redemption code").isVisible())) await sheet.getByText("Redeem code").click();
  if (referral && !(await page.getByLabel("Friend’s code").isVisible())) await sheet.getByText("Referral", { exact: true }).click();
  await sheetEnd(page);
}

/** Settings' first page and its Account row, opened into the Account sheet. */
async function accountSheet({ page, open }: Capture) {
  await open("Settings");
  await page.locator("button[data-settings-row='account']").click();
  await page.getByRole("dialog").waitFor();
}

/** The Account sheet closed, by its Done where its top with Close is off the screen, and opened again from Settings, so it reads the account afresh. */
async function reopenSheet(page: Page, by: "Close Account" | "Done" = "Close Account") {
  await page.getByRole("button", { name: by }).click();
  await page.locator("button[data-settings-row='account']").click();
  await page.getByRole("dialog").waitFor();
}

/** The sheet's plans, opened. */
async function viewPlans(page: Page) {
  await page.getByRole("dialog").getByText("View plans").click();
}

/** Alpha in the background for a moment and then in front again, as when the owner comes back from the browser. */
async function awayAndBack(page: Page) {
  for (const state of ["hidden", "visible"] as const) {
    await page.evaluate((now) => {
      Object.defineProperty(document, "visibilityState", { configurable: true, get: () => now });
      document.dispatchEvent(new Event("visibilitychange"));
    }, state);
    await page.waitForTimeout(500);
  }
}

/** Whether `target` shows within five seconds. */
const shown = (target: Locator) => target.waitFor({ timeout: 5000 }).then(() => true, () => false);

/** Wheel the sheet under the pointer down to its end. */
async function sheetEnd(page: Page) {
  const box = await page.getByRole("dialog").boundingBox();
  if (box === null) return;
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  for (let turn = 0; turn < 5; turn += 1) await page.mouse.wheel(0, 400);
  await page.waitForTimeout(300);
}

/** A Cloud path as the fake phone's cloud plugin asks the page's server for it. */
const cloud = (path: string) => new RegExp(`/cloud/api/v1/${path}(?:\\?|$)`);

/** Cloud's answer to `path` held until `release` is called, then answered by `answer`. */
async function held(page: Page, path: string, answer: (route: Route) => Promise<void>) {
  let release = () => undefined as void;
  const gate = new Promise<void>((resolve) => { release = resolve; });
  await page.route(cloud(path), async (route) => {
    await gate;
    await answer(route);
  });
  return () => release();
}

/** Cloud's billing snapshot as the fake world answers it, with the subscription's period fixed for the whole flow, as a real Cloud keeps it. */
async function steadyPeriod(page: Page) {
  const periodStart = Date.now() - 86_400_000;
  const periodEnd = Date.now() + 30 * 86_400_000;
  await page.route(cloud("billing/limits"), async (route) => {
    const response = await route.fetch();
    if (!response.ok()) return route.fulfill({ response });
    const body = await response.json() as { data: BillingSnapshot };
    const { data } = body;
    const plan = data.plan.source === "subscription" ? { ...data.plan, effectiveUntil: periodEnd } : data.plan;
    const subscription = data.subscription === null ? null : { ...data.subscription, periodStart, periodEnd };
    return route.fulfill({ response, json: { ...body, data: { ...data, plan, subscription } } });
  });
  return periodEnd;
}

/** A billing snapshot as Cloud answers it at `at`: `key` the plan, with a balance, a month's allowance, and a subscription late on payment where `late`. */
function snapshot(key: "free" | "plus_monthly" | "pro_monthly", options: { balance?: number; allowance?: { granted: number; available: number }; late?: boolean; at?: number } = {}): BillingSnapshot {
  const now = options.at ?? Date.now();
  const periodStart = now - 86_400_000;
  const periodEnd = now + 30 * 86_400_000;
  const paid = key !== "free";
  const allowance = options.allowance;
  return {
    schemaVersion: 3,
    observedAt: now,
    account: { status: "active" },
    balance: { usdMicros: options.balance ?? 0, revision: 1 },
    plan: { key, source: paid ? "subscription" : "free", effectiveUntil: paid ? periodEnd : null },
    subscription: paid ? {
      id: "sub-1", planKey: key, status: options.late ? "past_due" : "active", periodStart, periodEnd, cancelAtPeriodEnd: false,
      pendingPlanKey: null, dunningEndsAt: options.late ? now + 3 * 86_400_000 : null, revision: 1,
      control: { action: "cancel", eligible: true, expectedSubscriptionRevision: 1 },
    } : null,
    grant: null,
    allowance: allowance === undefined ? null : {
      state: "open", granted: allowance.granted, adjustment: 0, available: allowance.available, reserved: 0,
      settled: allowance.granted - allowance.available, expired: 0, clawedBack: 0, periodStart, resetsAt: periodEnd,
    },
    funding: { inference: "allowanceThenCredits", speech: "allowanceThenCredits", maps: "allowanceThenCredits" },
  };
}

/** The sheet's plans open again, where reading the account afresh folded them away, down to Manage plan. */
async function plansOpen(page: Page) {
  await page.waitForTimeout(2000);
  if (!(await page.getByRole("region", { name: "Manage plan" }).isVisible())) await viewPlans(page);
  await page.getByRole("region", { name: "Manage plan" }).waitFor();
  await sheetEnd(page);
}

/** The id Cloud gives the plan command the owner's account sends under `key`, as the fake Cloud derives it. */
async function commandOf(key: string) {
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(["org-1", "user-1", key].join("\n"))));
  return "cmd_" + [...digest.slice(0, 16)].map((byte) => byte.toString(16).padStart(2, "0")).join("");
}

/** The phone's own Cloud sign-in changed to another account while Alpha is open: its key, and the account Cloud and the phone name for it. */
async function newSignIn({ page, onPhone }: Capture) {
  await page.route(cloud("user"), (route) => route.fulfill({ json: { success: true, data: {
    id: "user-2", email: "second.owner@alpha.test", phone: "", name: "second owner", organization_id: "org-2", organization: { id: "org-2", name: "second owner" },
  } } }));
  await page.evaluate(answering, JSON.stringify({ "ElizaSignIn.status": { over: {
    account: { signedIn: true, userId: "user-2", organizationId: "org-2", credentialId: "cred-new", keyExpiresAt: 4_102_444_800_000 },
  } } }));
  await onPhone((world) => { world.voice.credentialId = "cred-new"; });
}

/** Android erases the phone: everything Alpha kept in the page is gone before Alpha starts again. */
async function erased({ page }: Capture) {
  await page.addInitScript(() => {
    if (sessionStorage.getItem("alpha-capture-erased") !== null) return;
    sessionStorage.setItem("alpha-capture-erased", "1");
    localStorage.clear();
    void indexedDB.databases().then((all) => { for (const { name } of all) if (name !== undefined) indexedDB.deleteDatabase(name); });
  });
  await page.reload();
}

/** The owner signed in on the signed-out phone by the emailed code, through to Home. */
async function signIn(capture: Capture) {
  await signInShown(capture.page);
  await codeSent(capture.page);
  await enterCode(capture.page, "123456");
  await capture.home();
}

/** Something a flow holds back until it lets it go. */
function latch() {
  let open = () => undefined as void;
  const held = new Promise<void>((resolve) => { open = resolve; });
  return { held, open: () => open() };
}

/** A refusal as eliza's cloud answers one (`packages/cloud-worker/src/http/refusal.vibe`). */
const refusal = (status: number, error: string) => ({ status, json: { error, errorDescription: error.replaceAll("_", " "), retryable: status === 429 || status === 503 } });

/** How long eliza's cloud keeps a checkout session open (`sessionLifetime` of `cloud__billing__checkout`). */
const sessionLifetime = (23 * 60 + 55) * 60_000;

/** What Cloud says of a Stripe checkout, changed by the flow as it walks: the session the next one opens and for how long, how its start and its confirmation end, the plan and the balance, and what holds an answer back. */
interface Stripe {
  session: string;
  life: number;
  starts: "opens" | "refused" | "lost";
  answer: "open" | "completed" | "expired" | "lost";
  plan: "free" | "plus_monthly";
  balance: number;
  planDown: boolean;
  startHeld?: Promise<void>;
  answerHeld?: Promise<void>;
}

/** Cloud's checkout, its confirmation and the plan, answered as the flow says. */
async function stripe(page: Page, first: Partial<Stripe> = {}): Promise<Stripe> {
  const says: Stripe = { session: "cs_test_alphafirst", life: sessionLifetime, starts: "opens", answer: "open", plan: "free", balance: 0, planDown: false, ...first };
  const opened = new Map<string, number>();
  const url = (session: string) => `https://checkout.stripe.com/c/pay/${session}`;
  const open = (session: string) => ({ commandId: `cmd_${session}`, sessionId: session, checkoutUrl: url(session), status: "open", expiresAt: opened.get(session) ?? 0 });
  const now = () => page.evaluate(() => Date.now());
  await page.route(cloud("subscriptions/checkout"), async (route) => {
    await says.startHeld;
    if (says.starts === "refused") return route.fulfill(refusal(409, "billing_state_conflict"));
    if (says.starts === "lost") return route.abort("connectionreset");
    opened.set(says.session, (await now()) + says.life);
    return route.fulfill({ json: open(says.session) });
  });
  await page.route(cloud("subscriptions/checkout/confirm"), async (route) => {
    await says.answerHeld;
    const { sessionId } = route.request().postDataJSON() as { sessionId: string };
    if (says.answer === "lost") return route.abort("connectionreset");
    return route.fulfill({ json: says.answer === "open" ? open(sessionId) : { commandId: `cmd_${sessionId}`, status: says.answer } });
  });
  await page.route(cloud("billing/limits"), async (route) => says.planDown
    ? route.fulfill(refusal(503, "service_unavailable"))
    : route.fulfill({ json: { success: true, data: snapshot(says.plan, { at: await now(), balance: says.balance }) } }));
  return says;
}

/** Plus or Pro reviewed from the Account sheet's plans, and Continue to Stripe pressed. */
async function toStripe(page: Page, name: "Plus" | "Pro" = "Plus") {
  const review = page.getByRole("button", { name: `Review ${name} subscription` });
  if (!(await review.isVisible())) await viewPlans(page);
  await review.click();
  await page.getByRole("button", { name: "Continue to Stripe" }).click();
}

/** The owner back from Stripe's page, which names the session it ends with. */
async function backFromStripe({ page, onPhone }: Capture, session: string) {
  await onPhone((phone, argument) => { if (phone.checkout) phone.checkout.returned = typeof argument === "string" ? argument : null; }, session);
  await awayAndBack(page);
  await page.waitForTimeout(2500);
}

/** A shot of the sheet once it is wheeled down to its end. */
async function shotSheet({ page, shot }: Capture, label: string) {
  await page.waitForTimeout(1500);
  await sheetEnd(page);
  await shot(label);
}

/** What a quote for `kind` of a change costs: eliza's cloud charges the rest of the period's difference between Plus, $30, and Pro, $100, for an upgrade, and nothing now for a downgrade. */
const quoteOf = (upgrade: boolean, now: number, periodStart: number, periodEnd: number) => ({
  dueNow: { amountDueCents: upgrade ? Math.round(7000 * (periodEnd - now) / (periodEnd - periodStart)) : 0 },
  recurringEstimate: { amountDueCents: upgrade ? 10_000 : 3000 },
  effectiveAt: upgrade ? now : periodEnd, expiresAt: Math.min(periodEnd, now + quoteLifetime),
});

/** How long a quote stands at eliza's cloud (`quoteLifetime` of `cloud__billing__subscriptionCommands`). */
const quoteLifetime = 60_000;

/** What Cloud says of a member's plan and its changes, changed by the flow as it walks: the plan, how a quote, a change and the invoice of one end, the commands it keeps, and what holds an answer back. */
interface PlanCloud {
  snapshot: BillingSnapshot;
  planDown: boolean;
  quote: "given" | "refused";
  change: "applied" | "rejected" | "unpaid" | "lost";
  invoiceDown: boolean;
  readonly commands: { commandId: string; subscriptionId: string; kind: string; status: string; expectedRevision: number; resultRevision: number | null; createdAt: number }[];
  quoteHeld?: Promise<void>;
  changeHeld?: Promise<void>;
}

/** Cloud as it answers a member's plan changes, as the flow says; it refuses to undo a cancellation, whose quote Alpha never reviews (`readLatestUndoQuote` of eliza's `plan-quotes.vibe`), and offers no cancel or undo once a change at renewal is planned (`controlOf`, eliza's cloud billing subscriptions). */
async function planCloud(page: Page, first: BillingSnapshot): Promise<PlanCloud> {
  const says: PlanCloud = { snapshot: first, planDown: false, quote: "given", change: "applied", invoiceDown: false, commands: [] };
  const now = () => page.evaluate(() => Date.now());
  const apply = (kind: string) => {
    const { subscription } = says.snapshot;
    if (subscription === null) return;
    const revision = subscription.revision + 1;
    const ending = kind === "cancel" || subscription.cancelAtPeriodEnd;
    const planKey = kind === "upgrade" ? "pro_monthly" : subscription.planKey;
    const pendingPlanKey = kind === "downgrade" ? "plus_monthly" : subscription.pendingPlanKey;
    says.snapshot = {
      ...says.snapshot,
      plan: { ...says.snapshot.plan, key: planKey },
      subscription: {
        ...subscription, planKey, revision, cancelAtPeriodEnd: ending, pendingPlanKey,
        control: pendingPlanKey === null
          ? { action: ending ? "undo" : "cancel", eligible: true, expectedSubscriptionRevision: revision }
          : { action: "none", eligible: false, expectedSubscriptionRevision: revision },
      },
    };
  };
  await page.route(cloud("billing/limits"), async (route) => says.planDown
    ? route.fulfill(refusal(503, "service_unavailable"))
    : route.fulfill({ json: { success: true, data: { ...says.snapshot, observedAt: await now() } } }));
  await page.route(cloud("subscriptions/(?:upgrade|downgrade)/review"), async (route) => {
    await says.quoteHeld;
    if (says.quote === "refused") return route.fulfill(refusal(409, "stale_revision"));
    const upgrade = route.request().url().includes("/upgrade/");
    const { periodStart, periodEnd } = says.snapshot.subscription ?? { periodStart: 0, periodEnd: 0 };
    return route.fulfill({ json: {
      quoteId: "quote_alpha",
      review: {
        kind: upgrade ? "upgrade_estimate" : "downgrade_estimate", targetPlanKey: upgrade ? "pro_monthly" : "plus_monthly",
        ...quoteOf(upgrade, await now(), periodStart, periodEnd),
      },
    } });
  });
  await page.route(cloud("subscriptions/(?:upgrade/confirm|downgrade/confirm|cancel/undo|cancel)"), async (route) => {
    if (route.request().method() !== "POST") return route.fallback();
    await says.changeHeld;
    const asked = route.request().postDataJSON() as { idempotencyKey: string; expectedSubscriptionRevision: number };
    const kind = /upgrade|downgrade|undo|cancel/.exec(route.request().url().replace("cancel/undo", "undo"))?.[0] ?? "";
    if (kind === "undo") return route.fulfill(refusal(409, "billing_state_conflict"));
    const status = says.change === "rejected" ? "rejected" : says.change === "unpaid" ? "awaiting_payment" : "succeeded";
    const command = {
      commandId: await commandOf(asked.idempotencyKey), subscriptionId: says.snapshot.subscription?.id ?? "", kind, status,
      expectedRevision: asked.expectedSubscriptionRevision, resultRevision: status === "succeeded" ? asked.expectedSubscriptionRevision + 1 : null, createdAt: await now(),
    };
    if (says.change === "lost") return route.abort("connectionreset");
    if (status === "succeeded") apply(kind);
    says.commands.push(command);
    return route.fulfill({ json: command });
  });
  await page.route(cloud("subscriptions/commands"), async (route) => route.fulfill({ json: { observedAt: await now(), items: says.commands, nextCursor: null } }));
  await page.route(/\/cloud\/api\/v1\/subscriptions\/upgrade\/cmd_[0-9a-f]+\/payment/, (route) => says.invoiceDown
    ? route.fulfill(refusal(503, "provider_unavailable")) : route.fulfill({ json: { url: "https://invoice.stripe.com/i/alpha_test" } }));
  return says;
}

/** The owner confirmed with the code Cloud emails, at Manage plan's Confirm it's you. */
async function confirmOwner(page: Page) {
  await page.getByRole("button", { name: "Email me a code" }).click();
  await page.getByLabel("Confirmation code").fill("123456");
  await page.getByRole("button", { name: "Verify code" }).click();
}

/** A code typed and Redeem pressed in the sheet, whatever it shows, which must send Cloud nothing. */
async function unsentCode(page: Page) {
  let sent = 0;
  await page.route(cloud("subscription/redeem"), (route) => {
    sent += 1;
    return route.abort("connectionreset");
  });
  return async () => {
    await codesOpen(page);
    await page.getByLabel("Redemption code").fill("ABCD-2345-EFGH-6789");
    await page.getByRole("button", { name: "Redeem", exact: true }).click();
    await page.waitForTimeout(4000);
    if (sent > 0) throw new Error("the code was sent");
  };
}

/** Alpha started again, which reopens where it was left, and then the phone's Home button. */
async function reopened(capture: Capture) {
  await capture.page.reload();
  await capture.page.locator("[data-alpha-home-layer]").first().waitFor({ state: "attached" });
  await capture.press("home");
  await capture.home();
}

/** Each flow given time for a loaded machine: it opens at launch, waits up to ninety seconds for each control, then goes Home unless it begins at launch. */
const patient = (flows: readonly Flow[]): readonly Flow[] => flows.map((flow) => ({
  ...flow,
  from: "launch",
  async run(capture: Capture) {
    capture.page.setDefaultTimeout(90_000);
    if (flow.from !== "launch") await capture.home();
    await flow.run(capture);
  },
}));

const panel = "src/account/AccountPanel.tsx is the only screen that draws it, and it is mounted only at the settings/account slot (src/areas.ts:65), which Settings never draws: src/settings/Settings.tsx calls alpha.slot only for settings/update, voice, phone, about, activity and notification-collection (Settings.tsx:309-587), so the Account sheet (src/account/index.tsx:308-318) shows only the account, plan, plans and codes.";
const machines = "Its machine runs only in accountMachines (src/account/account.vibe:16-28), which only accountAreaFor builds (src/account/index.tsx:328-345), and nothing in the page opens that area.";

const unreachable: readonly Unshown[] = [
  { story: 'spec/app/account/session.md, "Story: Sign out"', why: `The only Sign out and its review are at src/account/AccountPanel.tsx:133-141. ${panel}` },
  { story: 'spec/app/account/session.md, "Story: Renew my sign-in"', why: `"Your sign-in expires soon" and Renew sign-in are only at src/account/AccountPanel.tsx:120-131. ${panel} After Cloud ends a sign-in the sheet says only "Sign-in required".` },
  { story: 'spec/app/account/provider.md, "Story: See where my requests go"', why: `The AI tab is src/account/ProviderView.tsx, drawn only at src/account/AccountPanel.tsx:152. ${panel}` },
  { story: 'spec/app/account/provider.md, "Story: Use my own key"', why: `The key form is only in src/account/ProviderView.tsx (src/account/AccountPanel.tsx:152). ${panel} The sign-in screen draws Use my own keys only when given onOwnKeys (packages/ui/src/components/startup/StartupSignIn.tsx:135), and src/startup/SignIn.tsx:107 passes none.` },
  { story: 'spec/app/account/provider.md, "Story: Choose Cloud or my key"', why: `The provider choice is only in src/account/ProviderView.tsx (src/account/AccountPanel.tsx:152). ${panel}` },
  { story: 'spec/app/account/provider.md, "Story: Restart or erase"', why: `The provider kept across a restart is shown only in src/account/ProviderView.tsx (src/account/AccountPanel.tsx:152). ${panel} ${machines}` },
  { story: 'spec/app/account/index.md, "Story: Change what the agent runs on"', why: `A change of provider or key is only in src/account/ProviderView.tsx (src/account/AccountPanel.tsx:152), and the agent held for it would show only in src/account/RecordsView.tsx (src/account/AccountPanel.tsx:144). ${panel} ${machines}` },
  { story: 'spec/app/account/index.md, "Story: Come back after a failure"', why: `Recovering, the retry waits and Start agent after four automatic starts are drawn only in src/account/RecordsView.tsx:12,46, at src/account/AccountPanel.tsx:144. ${panel} The resident machine that retries (src/account/resident.vibe) is in accountMachines too. ${machines}` },
  { story: 'spec/app/account/google.md, "Story: See my Google accounts"', why: `The Google tab is src/account/GoogleView.tsx, drawn only at src/account/AccountPanel.tsx:155. ${panel} Settings' Google & email row opens Inbox instead.` },
  { story: 'spec/app/account/google.md, "Story: Connect a Google account"', why: `Connect is only in src/account/GoogleView.tsx (src/account/AccountPanel.tsx:155). ${panel}` },
  { story: 'spec/app/account/google.md, "Story: Disconnect a Google account"', why: `Disconnect and "Couldn't confirm the Google disconnect" are only in src/account/GoogleView.tsx:18 (src/account/AccountPanel.tsx:155). ${panel}` },
  { story: 'spec/app/account/google.md, "Story: Keep Google to its sign-in"', why: `The Google accounts are listed only in src/account/GoogleView.tsx (src/account/AccountPanel.tsx:155). ${panel} ${machines}` },
  { story: 'spec/app/account/access.md, "Story: Decide what the agent may change in Google"', why: `The access switches of this story, read back per sign-in, off while loading, off while saved and unconfirmed, are drawn only at src/account/GoogleView.tsx:114-130 (src/account/AccountPanel.tsx:155), by the access machine of src/account/google.vibe:199. ${machines} The Privacy page's Gmail changes and Calendar changes switches (captures/settings/ask-first) are the device preferences of spec/app/settings/preferences.md, saved by src/settings/preferences.vibe:113-125, not this machine.` },
  { story: 'spec/app/account/access.md, "Story: Keep the switches to their sign-in, across a restart and an erase"', why: `The switches kept to a sign-in are the access machine of src/account/google.vibe:199, drawn only at src/account/GoogleView.tsx:114-130 (src/account/AccountPanel.tsx:155). ${machines} The Privacy page's switches are the device preferences of spec/app/settings/preferences.md, which do not follow a sign-in.` },
  { story: 'spec/app/account/plan.md, "Story: Add funds when Cloud refuses for billing"', why: `The funding sheet and Add funds are only in src/account/BillingView.tsx, drawn at src/account/AccountPanel.tsx:148. ${panel} The assistant's out-of-funds card opens Settings (account/agent-cards), where no funding sheet exists.` },
  { story: 'spec/app/account/plan.md, "Story: Be told on Home when AI is off"', why: `Home has no plan notice: HomeNoticeMessage (packages/ui/src/components/home/HomeNotice.tsx:12-18) holds only the launcher's notices, and the plan machine that decides NeedsPlan and KeptOffline (src/account/machines.vibe) is in accountMachines. ${machines}` },
  { story: 'spec/app/account/binding.md, "Story: Use Cloud AI only under the current sign-in and plan"', why: `No component draws BindUnknown or an unconfirmed binding, and the binding machine (src/account/resident.vibe) is in accountMachines. ${machines}` },
];

/**
 * A paid phone whose Cloud owner confirms it is them with the emailed code `123456`, and then, where
 * `world.voice.captureOwner.factors` names any, with a second code `654321`; `sends` and `texts` say whether the email
 * and the text could be sent.
 */
function confirmsByCode(world: PhoneWorld) {
  world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: true };
  const owner: { factors: string[]; sends: boolean; texts: boolean } = { factors: [], sends: true, texts: true };
  Object.assign(world.voice, { captureOwner: owner });
  let asked = false;
  const failed = () => Promise.reject(Object.assign(new Error("unavailable"), { code: "unavailable" }));
  world.voice.startupSignIn = {
    reauthenticate: () => {
      asked = false;
      return owner.sends ? Promise.resolve({ request: 1, attempt: 1, verdict: "code-on-its-way", expiresAt: Date.now() + 600_000, resendAt: Date.now() + 30_000 }) : failed();
    },
    sendFactorCode: () => (owner.texts ? Promise.resolve({ attempt: 1 }) : failed()),
    cancel: () => Promise.resolve({ cancelled: true }),
    verify: ({ code }) => {
      if (String(code) !== (asked ? "654321" : "123456")) return Promise.resolve({ request: 2, attempt: 1, verdict: "try-again", retry: "wrong-code" });
      if (!asked && owner.factors.length > 0) {
        asked = true;
        return Promise.resolve({ request: 2, attempt: 1, verdict: "factor-asked", factors: owner.factors, expiresAt: Date.now() + 600_000 });
      }
      world.voice.billingVerified = world.voice.credentialId;
      return Promise.resolve({ request: 2, attempt: 1, verdict: "account-confirmed" });
    },
  };
}

/** The owner's confirmation shaped by `change`, in the page: the second checks it asks for, and whether the email or the text is sent. */
async function shapeOwner({ onPhone }: Capture, change: { factors?: string[]; sends?: boolean; texts?: boolean }) {
  await onPhone((world, argument) => { Object.assign((world.voice as unknown as { captureOwner: object }).captureOwner, argument); }, change);
}

/** The Account sheet's plans opened on a subscription, Plus unless told otherwise, to its Manage plan controls. */
async function managePlan(capture: Capture, plan: "Plus" | "Pro" = "Plus") {
  const { page } = capture;
  await accountSheet(capture);
  await page.getByLabel("Cloud plan").getByText(plan).waitFor();
  await viewPlans(page);
  await page.getByRole("region", { name: "Manage plan" }).waitFor({ timeout: 30_000 });
  await sheetEnd(page);
}

/** Settings at Agent activity, under About. */
async function agentActivity({ page, open }: Capture) {
  await open("Settings");
  await page.getByRole("button", { name: /^About/ }).last().click();
  await page.getByRole("button", { name: /^Agent activity/ }).last().click();
  await page.waitForTimeout(2500);
}

/** The fake phone answers `answers` so from now on, at Capacitor's native boundary. */
const answer = ({ page }: Capture, answers: { readonly [call: string]: Answer }) => page.evaluate(answering, JSON.stringify(answers));

/** The fake phone answers `answers` so in every page opened from now on, from before Alpha starts. */
const answerFromLaunch = ({ page }: Capture, answers: { readonly [call: string]: Answer }) => page.addInitScript(answering, JSON.stringify(answers));

export const account: AreaFlows = {
  area: "account",
  unreachable,
  flows: patient([
    {
      id: "sign-in-email",
      title: "Sign in with an emailed code",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Choose how to sign in"',
        'spec/app/account/signIn.md, "Story: Sign in when Alpha needs it"',
        'spec/app/account/signIn.md, "Story: Sign in with a code"',
        'spec/app/account/session.md, "Story: Store a new sign-in"',
        'spec/app/account/session.md, "Story: Hold the account signed in"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await signInShown(page);
        await shot("signed out: choose how to sign in");
        await page.getByLabel("Email", { exact: true }).fill("owner@alpha.test");
        await shot("email typed");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.getByLabel("Code", { exact: true }).waitFor();
        await shot("code sent to the address");
        await enterCode(page, "000000");
        await page.getByText("Wrong code").waitFor();
        await shot("a wrong code");
        await enterCode(page, "123456");
        await capture.home();
        await shot("signed in: Home");
        await capture.open("Settings");
        await page.locator("button[data-settings-row='account']").getByText("owner@alpha.test").waitFor();
        await shot("Settings names the account signed in");
      },
    },
    {
      id: "sign-in-waiting-for-startup",
      title: "The sign-in Alpha needs, while the phone is still starting",
      from: "launch",
      phone: (world) => {
        world.signedIn = false;
        const gate = { open: () => undefined as void };
        const opened = new Promise<void>((resolve) => { gate.open = resolve; });
        Object.assign(world.voice, { captureStartup: gate });
        world.voice.startupSignIn = {
          status: async ({ environment }) => {
            await opened;
            return { environment, methodsKnown: true, email: true, sms: true, google: true, googleMode: "browser", account: { signedIn: false } };
          },
        };
      },
      stories: ['spec/app/account/signIn.md, "Story: Sign in when Alpha needs it"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await page.waitForLoadState("load");
        await page.waitForTimeout(3000);
        await shot("the phone has not said yet how to sign in");
        await onPhone((world) => { (world.voice as unknown as { captureStartup: { open: () => void } }).captureStartup.open(); });
        const retry = page.getByRole("button", { name: "Try again" });
        if (await shown(retry)) await retry.click();
        await signInShown(page);
        await shot("the phone answered: choose how to sign in");
      },
    },
    {
      id: "sign-in-code-spent",
      title: "Five wrong codes spend the code, and the wait for another",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in with a code"',
        'spec/app/account/signIn.md, "Story: Change my mind"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await clocked(page);
        await signInShown(page);
        await codeSent(page);
        for (const code of ["000001", "000002", "000003", "000004"]) {
          await enterCode(page, code);
          await page.getByText("Wrong code").waitFor();
          await page.waitForTimeout(500);
        }
        await shot("four wrong codes: still Wrong code");
        await enterCode(page, "000005");
        await page.getByText("That code expired. Ask for another code.").waitFor();
        await shot("the fifth wrong code: the code is spent");
        await page.getByRole("button", { name: "Back" }).click();
        await page.getByRole("button", { name: "Send code" }).waitFor();
        await shot("back to choosing after the spent code");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.waitForTimeout(2500);
        await shot("the same address at once: nothing sent, nothing said");
        await later(page, 61_000);
        await page.getByRole("button", { name: "Send code" }).click();
        await page.waitForTimeout(2500);
        await shot("over a minute later: the same address is still not sent a code");
        await later(page, 60_000_000);
        await page.getByRole("button", { name: "Send code" }).click();
        await page.getByLabel("Code", { exact: true }).waitFor();
        await shot("over sixteen hours later: the same address is sent a code");
      },
    },
    {
      id: "sign-in-code-ended",
      title: "Cloud refuses a code, and ends one",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in with a code"',
        'spec/app/account/signIn.md, "Story: Change my mind"',
      ],
      async run(capture) {
        const { page, shot, press } = capture;
        await signInShown(page);
        await shapeSignIn(capture, { hold: true });
        await page.getByLabel("Email", { exact: true }).fill("owner@alpha.test");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.waitForTimeout(1500);
        await shot("the code on its way: Send code busy, no Back");
        await releaseSignIn(capture);
        await page.getByLabel("Code", { exact: true }).waitFor();
        await shapeSignIn(capture, { hold: true, ended: "rejected" });
        await enterCode(page, "123456");
        await page.waitForTimeout(1500);
        await shot("the code being checked: no Back to withdraw it");
        await press("back");
        await page.waitForTimeout(1500);
        await shot("the phone's Back during the check changes nothing");
        await releaseSignIn(capture);
        await page.getByText("Couldn’t sign in. Try again.").waitFor();
        await shot("Cloud refused the sign-in: the choice, the address kept");
        await shapeSignIn(capture, { ended: "too-many-attempts" });
        await page.getByLabel("Email", { exact: true }).fill("owner+2@alpha.test");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.getByLabel("Code", { exact: true }).waitFor();
        await enterCode(page, "123456");
        await page.getByText("That code expired. Ask for another code.").waitFor();
        await shot("Cloud ended the code: it is spent");
        await page.getByRole("button", { name: "Back" }).click();
        await page.waitForTimeout(2500);
        await shot("Back on the ended code does nothing");
      },
    },
    {
      id: "sign-in-check-unanswered",
      title: "A code check Cloud never answers, and a sign-in the phone does not confirm",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in with a code"',
        'spec/app/account/session.md, "Story: Store a new sign-in"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await signInShown(page);
        await shapeSignIn(capture, { failVerify: true });
        await codeSent(page);
        await enterCode(page, "123456");
        await page.getByText("Couldn’t check your code. Try again.").waitFor();
        await shot("the check did not reach Cloud: Couldn't check your code");
        await shapeSignIn(capture, { failVerify: false, statusFails: true });
        await enterCode(page, "123456");
        await page.getByText("Sign-in unavailable").waitFor();
        await shot("Cloud signed in, but the phone does not confirm the sign-in");
        await shapeSignIn(capture, { statusFails: false });
        await page.getByRole("button", { name: "Try again" }).click();
        await capture.home();
        await shot("the phone's store read again: signed in");
      },
    },
    {
      id: "sign-in-not-stored",
      title: "A sign-in the phone could not store",
      from: "launch",
      phone: signedOut,
      stories: ['spec/app/account/session.md, "Story: Store a new sign-in"'],
      async run(capture) {
        const { page, shot } = capture;
        await signInShown(page);
        await shapeSignIn(capture, { storeFails: true });
        await codeSent(page);
        await enterCode(page, "123456");
        await page.waitForTimeout(3000);
        await shot("the right code, but the phone could not store the sign-in");
        await page.getByRole("button", { name: "Back" }).click();
        await page.waitForTimeout(2500);
        await shot("Back after it does nothing");
        await page.reload();
        await signInShown(page);
        await shot("only a restart leads back to signing in");
      },
    },
    {
      id: "sign-in-resend",
      title: "Resend a code after its wait, a resend that fails, and a code that expires",
      from: "launch",
      phone: signedOut,
      stories: ['spec/app/account/signIn.md, "Story: Sign in with a code"'],
      async run(capture) {
        const { page, shot } = capture;
        await clocked(page);
        await signInShown(page);
        await codeSent(page);
        await shot("code sent: Resend counts down");
        await later(page, 61_000);
        await shot("over a minute later: another code is still not offered");
        await later(page, 540_000);
        await shot("over ten minutes: the code has expired, and nothing says so");
        await enterCode(page, "123456");
        await page.getByText("Couldn’t check your code. Try again.").waitFor();
        await shot("the expired code checked: told only that the check failed");
        await page.getByRole("button", { name: "Back" }).click();
        await page.waitForTimeout(2500);
        await shot("Back on the expired code does nothing");
        await later(page, 59_400_000);
        await page.getByRole("button", { name: "Resend", exact: true }).waitFor();
        await shot("over sixteen hours later: Resend offered");
        await page.getByRole("button", { name: "Resend", exact: true }).click();
        await page.getByText("Couldn’t resend your code. Try again.").waitFor();
        await shot("the resend of the ended attempt failed");
        await later(page, 600_001_000);
        await shot("a week later: Verify off, nothing said");
      },
    },
    {
      id: "sign-in-phone-second",
      title: "Sign in by text and pass a second check",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in with a code"',
        'spec/app/account/signIn.md, "Story: Pass a second check"',
        'spec/app/account/signIn.md, "Story: Choose how to sign in"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await signInShown(page);
        await shapeSignIn(capture, { factor: "totp" });
        await page.getByRole("button", { name: "Continue with phone number" }).click();
        await shot("signing in by phone number");
        await page.getByLabel("Phone number").fill("(415) 555-0100");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.getByLabel("Code", { exact: true }).waitFor();
        await shot("code texted to the number in international form");
        await enterCode(page, "123456");
        await page.getByText("Authenticator").waitFor();
        await shot("a second check: authenticator code");
        await enterCode(page, "111111");
        await page.getByText("Wrong code").waitFor();
        await shot("a wrong second code");
        await enterCode(page, "654321");
        await capture.home();
        await shot("signed in after the second check");
      },
    },
    {
      id: "sign-in-second-text",
      title: "A second check by text, and one that runs out",
      from: "launch",
      phone: signedOut,
      stories: ['spec/app/account/signIn.md, "Story: Pass a second check"'],
      async run(capture) {
        const { page, shot } = capture;
        await clocked(page);
        await signInShown(page);
        await shapeSignIn(capture, { factor: "sms" });
        await codeSent(page);
        await enterCode(page, "123456");
        await page.waitForTimeout(2500);
        await shot("a second check: a code texted to the phone");
        await later(page, 601_000);
        await shot("over ten minutes: the second check ran out, and nothing says so");
        await enterCode(page, "654321");
        await page.getByText("Couldn’t check your code. Try again.").waitFor();
        await shot("the right second code: told only that the check failed");
        await page.getByRole("button", { name: "Back" }).click();
        await page.waitForTimeout(2500);
        await shot("Back on the second check that ran out does nothing");
        await later(page, 600_001_000);
        await shot("a week later: Verify off, still on the second check");
      },
    },
    {
      id: "sign-in-second-wrong",
      title: "Leave a second check, spend it, and one whose text could not be sent",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Pass a second check"',
        'spec/app/account/signIn.md, "Story: Change my mind"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await signInShown(page);
        await shapeSignIn(capture, { factor: "totp" });
        await codeSent(page);
        await enterCode(page, "123456");
        await page.getByText("Authenticator").waitFor();
        await page.getByRole("button", { name: "Back" }).click();
        await page.getByRole("button", { name: "Send code" }).waitFor();
        await shot("Back from the second check: the choice, the address kept");
        await page.getByLabel("Email", { exact: true }).fill("owner+2@alpha.test");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.getByLabel("Code", { exact: true }).waitFor();
        await enterCode(page, "123456");
        await page.getByText("Authenticator").waitFor();
        for (const code of ["000001", "000002", "000003", "000004"]) {
          await enterCode(page, code);
          await page.getByText("Wrong code").waitFor();
          await page.waitForTimeout(500);
        }
        await enterCode(page, "000005");
        await page.getByText("Couldn’t sign in. Try again.").waitFor();
        await shot("the fifth wrong second code: back to the choice");
        await shapeSignIn(capture, { factor: "sms", failFactor: true });
        await page.getByLabel("Email", { exact: true }).fill("owner+3@alpha.test");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.getByLabel("Code", { exact: true }).waitFor();
        await enterCode(page, "123456");
        await page.getByText("Couldn’t sign in. Try again.").waitFor();
        await shot("the second check's text could not be sent: back to the choice");
      },
    },
    {
      id: "sign-in-change-mind",
      title: "Change my mind while signing in",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Change my mind"',
        'spec/app/account/signIn.md, "Story: Sign in with a code"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await signInShown(page);
        await codeSent(page);
        await shot("waiting for the emailed code");
        await page.getByRole("button", { name: "Back" }).click();
        await page.getByRole("button", { name: "Send code" }).waitFor();
        await shot("changed my mind: back to choosing, address kept");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.waitForTimeout(3000);
        await shot("Send code again for the same address: nothing is sent yet");
      },
    },
    {
      id: "sign-in-google",
      title: "Sign in with Google in the browser",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in with Google"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
        'spec/app/account/signIn.md, "Story: Change my mind"',
      ],
      async run(capture) {
        const { page, shot, press } = capture;
        const google = page.getByRole("button", { name: "Continue with Google" });
        await signInShown(page);
        await google.click();
        await page.getByText("In browser").first().waitFor();
        await shot("waiting for Google sign-in in the browser, with no way back");
        await press("back");
        await page.waitForTimeout(2000);
        await shot("the phone's Back in the browser step changes nothing");
        await finishGoogle(capture, "cancelled");
        await page.getByText("Couldn’t sign in. Try again.").waitFor();
        await shot("cancelled in the browser: back to the choice");
        await shapeSignIn(capture, { factor: "totp" });
        await google.click();
        await page.getByText("In browser").first().waitFor();
        await finishGoogle(capture, "factor");
        await page.getByText("Authenticator").waitFor();
        await shot("back from the browser: a second check asked");
        await page.getByRole("button", { name: "Back" }).click();
        await google.click();
        await page.getByText("In browser").first().waitFor();
        await finishGoogle(capture);
        await capture.home();
        await shot("back from the browser, signed in");
      },
    },
    {
      id: "sign-in-google-expired",
      title: "A Google sign-in left in the browser past its time",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in with Google"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await clocked(page);
        await signInShown(page);
        await page.getByRole("button", { name: "Continue with Google" }).click();
        await page.getByText("In browser").first().waitFor();
        await later(page, 590_000);
        await shot("just under ten minutes: still In browser");
        await later(page, 12_000);
        await finishGoogle(capture, "expired");
        await page.getByText("Couldn’t sign in. Try again.").waitFor();
        await shot("over ten minutes: the visit ended, back to the choice");
        await finishGoogle(capture);
        await awayAndBack(page);
        await page.waitForTimeout(2500);
        await shot("the late return from the browser is refused: no one signed in");
        await page.getByRole("button", { name: "Continue with Google" }).click();
        await page.getByText("In browser").first().waitFor();
        await shot("Google opened again: a new visit");
      },
    },
    {
      id: "sign-in-restart",
      title: "Restart in the middle of signing in",
      from: "launch",
      phone: signedOut,
      stories: ['spec/app/account/signIn.md, "Story: Restart in the middle of signing in"'],
      async run(capture) {
        const { page, shot } = capture;
        await signInShown(page);
        await codeSent(page);
        await shot("waiting for the emailed code");
        await page.reload();
        await signInShown(page);
        await shot("Alpha restarted: signing in again from the start");
        await codeSent(page);
        await shot("a code asked for again after the restart");
        await erased(capture);
        await signInShown(page);
        await shot("erased in the middle of signing in: the choice, no address");
        await codeSent(page);
        await shot("the same address at once after the erase: its last code was forgotten");
      },
    },
    {
      id: "sign-in-restart-google",
      title: "Restart while Google sign-in is open in the browser",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Restart in the middle of signing in"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await signInShown(page);
        await page.getByRole("button", { name: "Continue with Google" }).click();
        await page.getByText("In browser").first().waitFor();
        await shot("waiting for Google sign-in in the browser");
        await page.reload();
        await signInShown(page);
        await shot("Alpha restarted: signing in again from the start");
        await onPhone((world) => {
          world.signedIn = true;
          world.voice.signedInHere?.();
        });
        await awayAndBack(page);
        await page.waitForTimeout(6000);
        await shot("the orphaned Google return: the owner is signed in, nothing said");
        await capture.home();
        await capture.open("Settings");
        await page.locator("button[data-settings-row='account']").getByText("owner@alpha.test").waitFor();
        await shot("Settings names the account the orphaned return signed in");
      },
    },
    {
      id: "sign-in-not-sent",
      title: "A sign-in code that could not be sent",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in when Alpha needs it"',
        'spec/app/account/signIn.md, "Story: Sign in with a code"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await signInShown(page);
        await shapeSignIn(capture, { failSend: true });
        await page.getByLabel("Email", { exact: true }).fill("owner@alpha.test");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.waitForTimeout(2000);
        await shot("the code could not be sent");
      },
    },
    {
      id: "sign-in-offline",
      title: "Sign in while the phone is offline",
      from: "launch",
      phone: (world) => {
        world.signedIn = false;
        world.settings.connectivity = { online: false, validated: false, captivePortal: false, ssid: null };
        world.voice.startupSignIn = {
          status: ({ environment }) => Promise.resolve({ environment, methodsKnown: true, email: true, sms: false, google: true, googleMode: "browser", account: { signedIn: false } }),
        };
      },
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in when Alpha needs it"',
        'spec/app/account/signIn.md, "Story: Choose how to sign in"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await signInShown(page);
        await shot("offline: connect to Wi-Fi to sign in");
        await page.getByRole("button", { name: "Open Wi-Fi settings" }).click();
        await page.waitForTimeout(1500);
        await shot("after Open Wi-Fi settings");
      },
    },
    {
      id: "sign-in-networks",
      title: "Sign in on a network Android could not verify, on mobile data, and with Wi-Fi settings that do not open",
      from: "launch",
      phone: signedOut,
      stories: ['spec/app/account/signIn.md, "Story: Sign in when Alpha needs it"'],
      async run(capture) {
        const { page, shot } = capture;
        await signInShown(page);
        await network(capture, { validated: false });
        await page.getByText("Android couldn’t verify internet access. Sign-in needs an internet connection.").waitFor();
        await shot("connected, but Android could not verify internet access: its notice, the ways still offered");
        await network(capture, { wifiActive: false });
        await page.getByText("Sign-in isn’t using Wi-Fi. You can use mobile data or connect to Wi-Fi.").waitFor();
        await shot("on mobile data: its notice, the ways still offered");
        await network(capture, { validated: false, wifiActive: false });
        await page.getByText("Sign-in isn’t using Wi-Fi. Android couldn’t verify internet access.").waitFor();
        await shot("on mobile data Android could not verify: the two-sentence notice");
        await answer(capture, { "ElizaSystem.openSettingsPage": { reject: "unavailable" } });
        await page.getByRole("button", { name: "Open Wi-Fi settings" }).click();
        await page.getByText("Couldn’t open Wi-Fi settings.").waitFor();
        await shot("Android would not open its Wi-Fi settings: Couldn't open Wi-Fi settings");
      },
    },
    {
      id: "sign-in-network-lost",
      title: "The network lost on the code step, on the second check and in the browser step",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in when Alpha needs it"',
        'spec/app/account/signIn.md, "Story: Sign in with a code"',
        'spec/app/account/signIn.md, "Story: Pass a second check"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const offline = page.getByText("You’re offline. Connect to Wi-Fi to sign in.");
        const lost = async () => {
          await network(capture, { online: false, validated: false });
          await offline.waitFor();
        };
        const back = async () => {
          await network(capture, {});
          await offline.waitFor({ state: "detached" });
        };
        await signInShown(page);
        await shapeSignIn(capture, { factor: "totp" });
        await codeSent(page);
        await page.getByLabel("Code", { exact: true }).fill("123456");
        await lost();
        await shot("the network lost on the code step: the notice, Verify off, Resend gone, Back still there");
        await back();
        await page.getByRole("button", { name: "Verify" }).click();
        await page.getByText("Authenticator").waitFor();
        await page.getByLabel("Code", { exact: true }).fill("654321");
        await lost();
        await shot("the network lost on the second check: the notice, Verify off, Back still there");
        await page.getByRole("button", { name: "Back" }).click();
        await page.getByRole("button", { name: "Send code" }).waitFor();
        await shot("Back taken while offline: the choice, with nothing that needs Cloud");
        await back();
        await page.getByRole("button", { name: "Continue with Google" }).click();
        await page.getByText("In browser").first().waitFor();
        await lost();
        await shot("the network lost while Google is open in the browser: the notice");
      },
    },
    {
      id: "sign-in-fewer-ways",
      title: "The sign-in choice with fewer ways, as the phone says which work",
      from: "launch",
      phone: (world) => {
        world.signedIn = false;
        const ways = { methodsKnown: true, email: true, sms: true, google: true };
        Object.assign(world.voice, { captureWays: ways });
        world.voice.startupSignIn = {
          status: ({ environment }) => Promise.resolve({ environment, ...ways, googleMode: "browser", account: { signedIn: false } }),
        };
      },
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in when Alpha needs it"',
        'spec/app/account/signIn.md, "Story: Choose how to sign in"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const google = page.getByRole("button", { name: "Continue with Google" });
        const phone = page.getByRole("button", { name: "Continue with phone number" });
        const ways = async (change: { methodsKnown: boolean; email: boolean; sms: boolean; google: boolean }) => {
          await onPhone((world, argument) => { Object.assign((world.voice as unknown as { captureWays: object }).captureWays, argument); }, change);
          await awayAndBack(page);
        };
        await signInShown(page);
        await shot("every way offered: Google, email and phone");
        await ways({ methodsKnown: true, email: true, sms: true, google: false });
        await google.waitFor({ state: "detached" });
        await shot("the phone says Google does not work: email and phone, with Try again");
        await ways({ methodsKnown: true, email: true, sms: false, google: true });
        await google.waitFor();
        await phone.waitFor({ state: "detached" });
        await shot("the phone says text does not work: Google and email, with Try again");
        await ways({ methodsKnown: true, email: true, sms: false, google: false });
        await google.waitFor({ state: "detached" });
        await shot("the phone says only email works: email alone, with Try again");
        await ways({ methodsKnown: false, email: false, sms: false, google: false });
        await page.getByRole("button", { name: "Send code" }).waitFor({ state: "detached" });
        await shot("the phone does not know its methods: not even email, only Try again");
        await page.getByRole("button", { name: "Try again" }).click();
        await page.waitForTimeout(2500);
        await shot("tried again, the methods still unknown: not even email");
      },
    },
    {
      id: "sign-in-phone-number",
      title: "A phone number that is none, and numbers the phone refuses",
      from: "launch",
      phone: signedOut,
      stories: ['spec/app/account/signIn.md, "Story: Sign in with a code"'],
      async run(capture) {
        const { page, shot } = capture;
        const field = page.getByLabel("Phone number");
        const send = async (number: string) => {
          await field.fill(number);
          await page.getByRole("button", { name: "Send code" }).click();
        };
        await signInShown(page);
        await page.getByRole("button", { name: "Continue with phone number" }).click();
        await send("( ) -");
        await page.waitForTimeout(2500);
        await shot("a number of formatting only: nothing sent, nothing said");
        await send("555-0100");
        await page.getByText("Couldn’t send a code. Try again.").waitFor();
        await shot("a bare seven digits refused by the phone: Couldn't send a code");
        await send("call me maybe");
        await page.waitForTimeout(2500);
        await page.getByText("Couldn’t send a code. Try again.").waitFor();
        await shot("letters refused by the phone: Couldn't send a code");
      },
    },
    {
      id: "sign-in-restart-second",
      title: "Restart at the second check",
      from: "launch",
      phone: signedOut,
      stories: ['spec/app/account/signIn.md, "Story: Restart in the middle of signing in"'],
      async run(capture) {
        const { page, shot } = capture;
        await signInShown(page);
        await shapeSignIn(capture, { factor: "totp" });
        await codeSent(page);
        await enterCode(page, "123456");
        await page.getByText("Authenticator").waitFor();
        await shot("the second code asked, before the restart");
        await page.reload();
        await signInShown(page);
        await shot("after the restart: the choice, no address, the second code not asked");
      },
    },
    {
      id: "sign-in-unavailable",
      title: "Sign-in is unavailable",
      from: "launch",
      phone: (world) => {
        world.signedIn = false;
        world.voice.startupSignIn = { status: () => Promise.reject(new Error("unavailable")) };
      },
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in when Alpha needs it"',
        'spec/app/account/signIn.md, "Story: Choose how to sign in"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await page.getByText("Sign-in unavailable").waitFor({ timeout: 180_000 });
        await shot("sign-in unavailable, Try again offered");
        await page.getByRole("button", { name: "Try again" }).click();
        await page.waitForTimeout(1500);
        await shot("tried again: still unavailable");
      },
    },
    {
      id: "sign-in-unreadable-after-restart",
      title: "After a restart the phone cannot read the sign-in it keeps",
      from: "launch",
      phone: (world) => {
        const gate = { readable: sessionStorage.getItem("alpha-capture-unreadable") === null };
        Object.assign(world.voice, { captureStore: gate });
        world.voice.startupSignIn = {
          status: ({ environment }) => gate.readable
            ? Promise.resolve({ environment, methodsKnown: true, email: true, sms: true, google: true, googleMode: "browser", account: { signedIn: true, userId: "user-1", organizationId: world.voice.organizationId, credentialId: world.voice.credentialId, keyExpiresAt: 4_102_444_800_000 } })
            : Promise.reject(new Error("store unreadable")),
        };
      },
      stories: ['spec/app/account/session.md, "Story: Keep my sign-in across a restart"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await capture.home();
        await shot("signed in, before the restart");
        await page.evaluate(() => sessionStorage.setItem("alpha-capture-unreadable", "1"));
        await page.reload();
        await page.getByText("Sign-in unavailable").waitFor({ timeout: 180_000 });
        await shot("after the restart the kept sign-in cannot be read: Try again offered");
        await onPhone((world) => { (world.voice as unknown as { captureStore: { readable: boolean } }).captureStore.readable = true; });
        await page.getByRole("button", { name: "Try again" }).click();
        await capture.home();
        await shot("read again: the same sign-in, Home");
        await capture.open("Settings");
        await page.locator("button[data-settings-row='account']").getByText("owner@alpha.test").waitFor();
        await shot("Settings names the same account");
      },
    },
    {
      id: "signed-in-offline-restart",
      title: "Reopen Alpha signed in while the phone is offline",
      phone: (world) => {
        if (sessionStorage.getItem("alpha-capture-offline") !== null) world.settings.connectivity = { online: false, validated: false, captivePortal: false, ssid: null };
      },
      stories: [
        'spec/app/account/session.md, "Story: Use Alpha before signing in"',
        'spec/app/account/session.md, "Story: Keep my sign-in across a restart"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await page.evaluate(() => sessionStorage.setItem("alpha-capture-offline", "1"));
        await page.route(/\/cloud\//, (route) => route.abort("internetdisconnected"));
        await reopened(capture);
        await shot("offline after a restart: Home, the saved sign-in used as it is");
        await capture.open("Settings");
        await page.waitForTimeout(2500);
        await shot("offline: Settings cannot read the account, and asks for no sign-in");
      },
    },
    {
      id: "signed-in-restart",
      title: "Keep my sign-in and plan across a restart",
      stories: [
        'spec/app/account/session.md, "Story: Keep my sign-in across a restart"',
        'spec/app/account/plan.md, "Story: Keep my plan across a restart and an erase"',
        'spec/app/account/index.md, "Story: Reopen Alpha"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").waitFor();
        await shot("signed in with a plan, before the restart");
        await reopened(capture);
        await shot("reopened: Home, no sign-in asked");
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").waitFor();
        await shot("the same account and plan after the restart");
      },
    },
    {
      id: "plan-offline-restart",
      title: "A plan read while offline, and across a restart while offline",
      stories: [
        'spec/app/account/plan.md, "Story: Know my plan"',
        'spec/app/account/plan.md, "Story: Keep my plan up to date"',
        'spec/app/account/plan.md, "Story: Keep my plan across a restart and an erase"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").waitFor();
        await shot("online: the plan as Cloud reads it");
        await page.route(cloud("billing/limits"), (route) => route.abort("internetdisconnected"));
        await reopenSheet(page);
        await page.waitForTimeout(3000);
        await shot("offline: the plan cannot be read");
        await reopened(capture);
        await accountSheet(capture);
        await page.waitForTimeout(3000);
        await shot("restarted while still offline");
        await page.unroute(cloud("billing/limits"));
        await reopenSheet(page);
        await page.getByLabel("Cloud plan").waitFor();
        await shot("back online: the plan read again");
      },
    },
    {
      id: "plan-kept-offline",
      title: "A member's plan while the phone is offline, and across a restart while offline",
      phone: (world) => {
        if (sessionStorage.getItem("alpha-capture-offline") !== null) world.settings.connectivity = { online: false, validated: false, captivePortal: false, ssid: null };
      },
      stories: [
        'spec/app/account/plan.md, "Story: Know my plan"',
        'spec/app/account/plan.md, "Story: Keep my plan up to date"',
        'spec/app/account/plan.md, "Story: Keep my plan across a restart and an erase"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const offline = (route: Route) => route.abort("internetdisconnected");
        await page.route(cloud("billing/limits"), (route) => route.fulfill({ json: { success: true, data: snapshot("plus_monthly") } }));
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").getByText("Plus").waitFor();
        await shot("online: Plus");
        await page.route(/\/cloud\//, offline);
        await page.evaluate(() => sessionStorage.setItem("alpha-capture-offline", "1"));
        await onPhone((world) => { world.settings.connectivity = { online: false, validated: false, captivePortal: false, ssid: null }; });
        await reopenSheet(page);
        await page.waitForTimeout(4000);
        await shot("the phone offline: the plan is not kept");
        await reopened(capture);
        await accountSheet(capture);
        await page.waitForTimeout(4000);
        await shot("restarted while the phone is offline: the plan is not kept");
        await page.unroute(/\/cloud\//, offline);
        await onPhone((world) => { world.settings.connectivity = { online: true, validated: true, captivePortal: false, ssid: "home" }; });
        await page.evaluate(() => {
          sessionStorage.removeItem("alpha-capture-offline");
          window.dispatchEvent(new Event("online"));
        });
        await page.waitForTimeout(4000);
        await shot("the network back with the sheet open: the plan is not checked by itself");
        await awayAndBack(page);
        await page.getByLabel("Cloud plan").getByText("Plus").waitFor();
        await shot("back from another app: the plan read again");
      },
    },
    {
      id: "plan-states",
      title: "What my plan shows: checking, Pro with usage, payment due, credits, unavailable",
      stories: ['spec/app/account/plan.md, "Story: Know my plan"'],
      async run(capture) {
        const { page, shot } = capture;
        let answer: BillingSnapshot | undefined = snapshot("pro_monthly", { balance: 3_250_000, allowance: { granted: 90_000_000, available: 27_400_000 } });
        const release = await held(page, "billing/limits", (route) => answer === undefined
          ? route.fulfill(refusal(503, "service_unavailable"))
          : route.fulfill({ json: { success: true, data: answer } }));
        await accountSheet(capture);
        await page.getByLabel("Reading Cloud plan").waitFor();
        await shot("checking the plan");
        release();
        await page.getByLabel("Cloud plan").getByText("Pro").waitFor();
        await shot("Pro, with the month's usage left");
        answer = snapshot("plus_monthly", { late: true, allowance: { granted: 25_000_000, available: 1_200_000 } });
        await reopenSheet(page);
        await page.getByLabel("Cloud plan").getByText("Payment due").waitFor();
        await shot("Plus with its payment due");
        answer = snapshot("free", { balance: 8_750_000 });
        await reopenSheet(page);
        await page.getByLabel("Cloud plan").getByText("Credits").waitFor();
        await shot("no plan, paying from credits");
        answer = { ...snapshot("free", { balance: 8_750_000, allowance: { granted: 10_000_000, available: 6_100_000 } }) };
        await reopenSheet(page);
        await page.getByLabel("Cloud plan").getByText("Usage").waitFor();
        await shot("paying from credits, with the usage Cloud reported");
        answer = snapshot("free");
        await reopenSheet(page);
        await page.getByLabel("Cloud plan").getByText("No plan").waitFor();
        await shot("no plan and no credits");
        answer = undefined;
        await reopenSheet(page);
        await page.getByText("Cloud plan unavailable").waitFor();
        await shot("Cloud could not say: plan unavailable");
        answer = snapshot("plus_monthly");
        await page.route(cloud("billing/limits"), (route) => route.fulfill({ status: 401, json: { success: false, error: "Unauthorized", code: "credential_invalid" } }));
        await reopenSheet(page);
        await page.waitForTimeout(3000);
        await shot("Cloud refused the sign-in on the plan's read");
        await page.route(cloud("user"), (route) => route.fulfill({ status: 401, json: { success: false, error: "Unauthorized", code: "credential_invalid" } }));
        await reopenSheet(page);
        await page.waitForTimeout(3000);
        await shot("Cloud refused the sign-in: sign-in required");
      },
    },
    {
      id: "plan-runs-out",
      title: "A plan that runs out while its sheet is open, and what is read again",
      stories: [
        'spec/app/account/plan.md, "Story: Know my plan"',
        'spec/app/account/plan.md, "Story: Keep my plan up to date"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await clocked(page);
        const now = () => page.evaluate(() => Date.now());
        const ending = async (life: number) => {
          const at = await now();
          const plus = snapshot("plus_monthly", { at, allowance: { granted: 25_000_000, available: 9_000_000 } });
          return { ...plus, plan: { ...plus.plan, effectiveUntil: at + life }, allowance: plus.allowance === null ? null : { ...plus.allowance, resetsAt: at + 120_000 } };
        };
        let says: BillingSnapshot | undefined = await ending(240_000);
        await page.route(cloud("billing/limits"), (route) => says === undefined
          ? route.abort("internetdisconnected") : route.fulfill({ json: { success: true, data: says } }));
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").getByText("Plus").waitFor();
        await shot("Plus, with its usage");
        says = { ...says, balance: { usdMicros: 5_000_000, revision: 2 } };
        await page.clock.fastForward(62_000);
        await page.waitForTimeout(2500);
        await shot("over a minute with the sheet open: not read again, the new balance not shown");
        await page.clock.fastForward(60_000);
        await page.waitForTimeout(2500);
        await shot("the usage's period is over: no usage shown");
        says = await ending(86_400_000);
        await page.clock.fastForward(60_000);
        await page.waitForTimeout(2500);
        await shot("within a minute of running out: not renewed");
        await page.clock.fastForward(61_000);
        await page.waitForTimeout(2500);
        await shot("the plan ran out: unavailable, not checked again");
        await page.clock.fastForward(61_000);
        await page.waitForTimeout(2500);
        await shot("a minute later: still unavailable");
        await awayAndBack(page);
        await page.waitForTimeout(3000);
        await shot("back from another app: the plan");
        says = undefined;
        await reopenSheet(page);
        await page.getByText("Cloud plan unavailable").waitFor();
        await page.context().setOffline(true);
        await page.waitForTimeout(1500);
        await shot("the network lost: the plan unavailable");
        says = await ending(86_400_000);
        await page.context().setOffline(false);
        await page.waitForTimeout(4000);
        await shot("the network back: the plan is not checked by itself");
        await reopenSheet(page);
        await page.getByLabel("Cloud plan").getByText("Plus").waitFor();
        await shot("the sheet opened again: the plan checked");
      },
    },
    {
      id: "sheet",
      title: "The Account sheet: my account, plan, plans and codes",
      world: (world) => { world.redemption = { calls: [] }; },
      stories: [
        'spec/app/account/session.md, "Story: Hold the account signed in"',
        'spec/app/account/plan.md, "Story: Know my plan"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Settings");
        await page.locator("button[data-settings-row='account']").getByText("owner@alpha.test").waitFor();
        await shot("Settings: the Account row names the account");
        await page.locator("button[data-settings-row='account']").click();
        await page.getByLabel("Cloud plan").waitFor();
        await shot("Account sheet: balance and plan");
        await viewPlans(page);
        await page.getByLabel("Plans").waitFor();
        await shot("the plans Cloud offers");
        await page.getByRole("dialog").getByText("Redeem code").click();
        await sheetEnd(page);
        await shot("Redeem code opened");
        await page.getByRole("button", { name: "Done" }).click();
        await shot("Done: back on Settings");
      },
    },
    {
      id: "plans-unavailable",
      title: "Plans while Cloud reads them, and when it cannot",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: ['spec/app/account/billing.md, "Story: Pay in the browser"'],
      async run(capture) {
        const { page, shot } = capture;
        const release = await held(page, "subscriptions/plans", (route) => route.abort("internetdisconnected"));
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").waitFor();
        await viewPlans(page);
        await page.getByLabel("Reading plans").waitFor();
        await sheetEnd(page);
        await shot("reading the plans");
        release();
        await page.getByText("Plans unavailable").waitFor();
        await sheetEnd(page);
        await shot("the plans could not be read");
      },
    },
    {
      id: "referral",
      title: "My referral code, and a friend's code applied, used or unconfirmed",
      stories: ['spec/app/account/codes.md, "Story: Share or apply a referral"'],
      async run(capture) {
        const { page, shot } = capture;
        const applies = [
          { status: 200, json: { success: true } },
          refusal(409, "referral_already_applied"),
          refusal(404, "not_found"),
          refusal(503, "service_unavailable"),
        ];
        await page.route(cloud("referrals"), (route) => route.fulfill({ json: { code: "3FA91C07BE", total_referrals: 3, is_active: true } }));
        await page.route(cloud("referrals/apply"), (route) => route.fulfill(applies.shift() ?? refusal(503, "service_unavailable")));
        await accountSheet(capture);
        await page.getByRole("dialog").getByText("Redeem code").click();
        await page.getByRole("dialog").getByText("Referral", { exact: true }).click();
        await sheetEnd(page);
        await shot("Referral opened");
        await page.getByRole("button", { name: "Show my referral code" }).click();
        await page.getByText("3FA91C07BE").waitFor();
        await sheetEnd(page);
        await shot("my own referral code");
        for (const [code, label] of [
          ["81D4E6A20F", "a friend's code applied"], ["5B07C9F31A", "a referral was already applied"],
          ["00000FFFFF", "a code Cloud does not know"], ["C2E8407D96", "Cloud did not confirm the referral"],
        ] as const) {
          await page.getByLabel("Friend’s code").fill(code);
          await page.getByRole("button", { name: "Apply referral" }).click();
          await codesOpen(page, true);
          await shot(label);
        }
      },
    },
    {
      id: "referral-unread",
      title: "My referral being read and unavailable, and a friend's code that could not be applied",
      stories: ['spec/app/account/codes.md, "Story: Share or apply a referral"'],
      async run(capture) {
        const { page } = capture;
        const release = await held(page, "referrals", (route) => route.fulfill(refusal(503, "service_unavailable")));
        await accountSheet(capture);
        await page.getByRole("dialog").getByText("Redeem code").click();
        await page.getByRole("dialog").getByText("Referral", { exact: true }).click();
        await page.getByRole("button", { name: "Show my referral code" }).click();
        await page.getByRole("button", { name: "Reading referral…" }).waitFor();
        await shotSheet(capture, "my own referral being read");
        release();
        await page.getByText("Referral unavailable").waitFor();
        await shotSheet(capture, "my own referral unavailable");
        let reads = -1;
        await page.route(cloud("user"), (route) => (reads -= 1) === 0 ? route.abort("connectionreset") : route.fallback());
        await page.getByLabel("Friend’s code").fill("81D4E6A20F");
        reads = 2;
        await page.getByRole("button", { name: "Apply referral" }).click();
        await page.getByText("The referral couldn’t be applied.").waitFor();
        await shotSheet(capture, "the account could not be read as the code was sent: The referral couldn't be applied");
      },
    },
    {
      id: "redeem",
      title: "Redeem a code",
      world: (world) => { world.redemption = { calls: [] }; },
      stories: [
        'spec/app/account/codes.md, "Story: Redeem a code"',
        'spec/app/account/codes.md, "Story: Keep codes to their sign-in"',
        'spec/app/account/plan.md, "Story: Keep my plan up to date"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await accountSheet(capture);
        await page.getByRole("dialog").getByText("Redeem code").click();
        await page.getByLabel("Redemption code").fill("ABCD-2345-EFGH-6788");
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await codesOpen(page);
        await shot("a code Cloud refuses");
        await page.getByLabel("Redemption code").fill("ABCD-2345-EFGH-6789");
        await shot("a code typed");
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await codesOpen(page);
        await page.getByText("Code redeemed").waitFor();
        await shot("code redeemed");
        await page.mouse.wheel(0, -1200);
        await page.getByLabel("Cloud plan").getByText("Plus").waitFor();
        await shot("the plan the code gave");
        await newSignIn(capture);
        await reopenSheet(page);
        await page.getByRole("dialog").getByText("second.owner@alpha.test").waitFor();
        await page.getByRole("dialog").getByText("Redeem code").click();
        await sheetEnd(page);
        await shot("reopened under a new sign-in: the redemption's notice is gone");
      },
    },
    {
      id: "redeem-unknown",
      title: "A redemption whose answer was lost, held across a restart until the plan is checked",
      world: (world) => { world.redemption = { calls: [] }; },
      stories: [
        'spec/app/account/codes.md, "Story: Redeem a code"',
        'spec/app/account/codes.md, "Story: Keep codes to their sign-in"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const planDown = (route: Route) => route.fulfill(refusal(503, "service_unavailable"));
        await page.route(cloud("subscription/redeem"), (route) => route.abort("connectionreset"));
        await accountSheet(capture);
        await page.getByRole("dialog").getByText("Redeem code").click();
        await page.getByLabel("Redemption code").fill("ABCD-2345-EFGH-6789");
        await page.route(cloud("billing/limits"), planDown);
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await codesOpen(page);
        await page.getByText(/couldn’t confirm the outcome/).waitFor();
        await shot("the outcome is unknown: Check plan, no new code");
        await reopened(capture);
        await accountSheet(capture);
        await codesOpen(page);
        await shot("after a restart: codes still held until the plan is checked");
        await page.unroute(cloud("billing/limits"), planDown);
        await page.getByRole("button", { name: "Check plan" }).click();
        await page.getByRole("button", { name: "Check plan" }).waitFor({ state: "detached" });
        await shotSheet(capture, "the plan checked: codes can be sent again");
        await page.unroute(cloud("subscription/redeem"));
        await page.getByLabel("Redemption code").fill("ABCD-2345-EFGH-6789");
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await page.waitForTimeout(3000);
        await shotSheet(capture, "the same code again: not sent, nothing said");
      },
    },
    {
      id: "redeem-restart-in-flight",
      title: "Alpha restarts while a code is being redeemed",
      world: (world) => { world.redemption = { calls: [] }; },
      stories: [
        'spec/app/account/codes.md, "Story: Redeem a code"',
        'spec/app/account/codes.md, "Story: Keep codes to their sign-in"',
      ],
      async run(capture) {
        const { page } = capture;
        const planDown = (route: Route) => route.fulfill(refusal(503, "service_unavailable"));
        const never = latch();
        await page.route(cloud("subscription/redeem"), async () => { await never.held; });
        await accountSheet(capture);
        await page.getByRole("dialog").getByText("Redeem code").click();
        await page.getByLabel("Redemption code").fill("ABCD-2345-EFGH-6789");
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await page.getByRole("button", { name: "Redeeming…" }).waitFor();
        await shotSheet(capture, "the code being redeemed");
        await page.route(cloud("billing/limits"), planDown);
        await reopened(capture);
        await accountSheet(capture);
        await codesOpen(page);
        await shotSheet(capture, "after the restart: its answer was lost, codes held until the plan is checked");
        await page.unroute(cloud("billing/limits"), planDown);
        await newSignIn(capture);
        await reopenSheet(page);
        await page.getByRole("dialog").getByText("second.owner@alpha.test").waitFor();
        await codesOpen(page);
        await shotSheet(capture, "under a new sign-in: nothing held, nothing told");
      },
    },
    {
      id: "redeem-erased",
      title: "Android erases the phone while a code's outcome is unknown",
      from: "launch",
      world: (world) => { world.redemption = { calls: [] }; },
      phone: signedOut,
      stories: ['spec/app/account/codes.md, "Story: Keep codes to their sign-in"'],
      async run(capture) {
        const { page, shot } = capture;
        const lost = (route: Route) => route.abort("connectionreset");
        const planDown = (route: Route) => route.fulfill(refusal(503, "service_unavailable"));
        await page.route(cloud("subscription/redeem"), lost);
        await signIn(capture);
        await accountSheet(capture);
        await page.getByRole("dialog").getByText("Redeem code").click();
        await page.getByLabel("Redemption code").fill("ABCD-2345-EFGH-6789");
        await page.route(cloud("billing/limits"), planDown);
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await codesOpen(page);
        await page.getByRole("button", { name: "Check plan" }).waitFor();
        await shotSheet(capture, "the outcome is unknown, before the erase");
        await erased(capture);
        await signInShown(page);
        await shot("Android erased the phone: sign-in");
        await page.unroute(cloud("billing/limits"), planDown);
        await page.unroute(cloud("subscription/redeem"), lost);
        await signIn(capture);
        await accountSheet(capture);
        await codesOpen(page);
        await shotSheet(capture, "signed in again: nothing held, nothing told");
        await page.getByLabel("Redemption code").fill("ABCD-2345-EFGH-6789");
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await codesOpen(page);
        await page.getByText("Code redeemed").waitFor();
        await shotSheet(capture, "the code forgotten by the erase can be sent again");
      },
    },
    {
      id: "checkout",
      title: "Subscribe to a plan in the browser and come back",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: [
        'spec/app/account/billing.md, "Story: Pay in the browser"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
        'spec/app/account/plan.md, "Story: Keep my plan up to date"',
        'spec/app/account/plan.md, "Story: Know my plan"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").getByText("No plan").waitFor();
        await shot("no plan and no balance");
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Plus subscription" }).click();
        await sheetEnd(page);
        await shot("reviewing Plus before paying");
        await page.getByRole("button", { name: "Not now" }).click();
        await page.getByRole("button", { name: "Review Plus subscription" }).click();
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.getByText(/Waiting for Stripe|Opening Stripe/).waitFor();
        await sheetEnd(page);
        await shot("Stripe opened in the browser: waiting");
        if (world.checkout) world.checkout.paid = true;
        await backFromStripe(capture, checkoutSession);
        await page.getByText("Payment confirmed").waitFor();
        await sheetEnd(page);
        await shot("back from Stripe: payment confirmed");
        await page.getByLabel("Cloud plan").getByText("Plus").waitFor();
        await page.mouse.wheel(0, -1200);
        await page.waitForTimeout(500);
        await shot("the plan is now Plus");
        await backFromStripe(capture, checkoutSession);
        await sheetEnd(page);
        await shot("the same return again: not taken twice, the plan as it was");
      },
    },
    {
      id: "checkout-pro-unconfirmed",
      title: "A Pro checkout whose payment Cloud cannot confirm, then one that expired",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: ['spec/app/account/billing.md, "Story: Pay in the browser"'],
      async run(capture) {
        const { page, shot } = capture;
        const says = await stripe(page);
        await accountSheet(capture);
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Pro subscription" }).click();
        await sheetEnd(page);
        await shot("reviewing Pro before paying");
        const start = latch();
        says.startHeld = start.held;
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.getByText("Opening Stripe").waitFor();
        await shotSheet(capture, "Stripe's page being opened for Pro");
        start.open();
        await page.getByText("Waiting for Stripe").waitFor();
        await shotSheet(capture, "Stripe opened for Pro: waiting");
        says.answer = "lost";
        says.planDown = true;
        await page.getByRole("button", { name: "Check payment status" }).click();
        await page.getByText("Payment status unconfirmed").waitFor();
        await shotSheet(capture, "payment status unconfirmed, the plan not read: Refresh plan");
        await page.getByRole("dialog").getByText("Redeem code").click();
        await shotSheet(capture, "while it is unknown no code can be redeemed");
        says.planDown = false;
        await reopenSheet(page);
        await viewPlans(page);
        await page.getByLabel("Plans").waitFor();
        await shotSheet(capture, "the plan read in the sheet, nothing new to buy while it is unknown");
        await page.getByRole("button", { name: "Refresh plan" }).click();
        await page.getByRole("button", { name: "Refresh plan" }).waitFor({ state: "detached" });
        await shotSheet(capture, "the plan checked: the payment can be checked again");
        says.answer = "expired";
        await page.getByRole("button", { name: "Check payment status" }).click();
        await page.getByText("Checkout expired").waitFor();
        await shotSheet(capture, "checked again: the checkout expired");
        await page.getByRole("button", { name: "Stop waiting" }).click();
        await reopenSheet(page);
        await page.waitForTimeout(2500);
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Pro subscription" }).waitFor();
        await shotSheet(capture, "stopped waiting: Subscribe offered again");
      },
    },
    {
      id: "checkout-not-opened",
      title: "A checkout Cloud refuses to open, and one it may have opened",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: ['spec/app/account/billing.md, "Story: Pay in the browser"'],
      async run(capture) {
        const { page } = capture;
        await clocked(page);
        const says = await stripe(page, { starts: "refused" });
        await accountSheet(capture);
        await toStripe(page);
        await page.getByText("Checkout unavailable").waitFor();
        await shotSheet(capture, "Cloud refused the checkout: Checkout unavailable");
        says.starts = "lost";
        await reopenSheet(page);
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Plus subscription" }).click();
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.getByText("Payment status unconfirmed").waitFor();
        await shotSheet(capture, "Cloud may have opened it: Payment status unconfirmed");
        await page.waitForTimeout(1000);
        await viewPlans(page);
        await page.getByLabel("Plans").waitFor();
        await shotSheet(capture, "the payment fenced: no Subscribe");
        await page.clock.fastForward(24 * 3_600_000 + 60_000);
        await page.waitForTimeout(3000);
        await reopenSheet(page);
        await page.waitForTimeout(3000);
        await shotSheet(capture, "past its day: Checkout expired");
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Plus subscription" }).waitFor();
        await shotSheet(capture, "past its day: Subscribe offered again");
      },
    },
    {
      id: "checkout-resumed",
      title: "Back in Alpha while Stripe's page is still open, until Alpha stops waiting",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: [
        'spec/app/account/billing.md, "Story: Pay in the browser"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
      ],
      async run(capture) {
        const { page } = capture;
        await clocked(page);
        const says = await stripe(page);
        await accountSheet(capture);
        await toStripe(page, "Pro");
        await page.getByText("Waiting for Stripe").waitFor();
        await shotSheet(capture, "Stripe opened in the browser: waiting");
        const asked = latch();
        says.answerHeld = asked.held;
        await awayAndBack(page);
        await page.waitForTimeout(2500);
        await shotSheet(capture, "back with Stripe's page open: the payment being confirmed");
        asked.open();
        await page.getByText("Payment not yet confirmed").waitFor();
        await shotSheet(capture, "not paid yet, Stripe's page still open: Stop waiting");
        await awayAndBack(page);
        await page.waitForTimeout(2500);
        await shotSheet(capture, "back again: nothing asked twice for the same visit");
        await page.clock.fastForward(31 * 60_000);
        await page.waitForTimeout(3000);
        await shotSheet(capture, "over half an hour: no longer waiting, Check payment status");
        says.answer = "completed";
        says.plan = "plus_monthly";
        await backFromStripe(capture, says.session);
        await shotSheet(capture, "the return after Alpha stopped waiting is not taken");
        await page.getByRole("button", { name: "Check payment status" }).click();
        await page.getByText("Payment confirmed").waitFor();
        await shotSheet(capture, "checked by the owner: Payment confirmed");
      },
    },
    {
      id: "checkout-two-visits",
      title: "A second visit to Stripe, and the return of the first",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: ['spec/app/account/outside.md, "Story: Visit the browser and come back"'],
      async run(capture) {
        const { page } = capture;
        const says = await stripe(page, { answer: "expired" });
        await accountSheet(capture);
        await toStripe(page);
        await page.getByText("Waiting for Stripe").waitFor();
        await shotSheet(capture, "the first visit: waiting for Stripe");
        await page.getByRole("button", { name: "Stop waiting" }).click();
        await page.getByText("Checkout expired").waitFor();
        await shotSheet(capture, "stopped waiting: the first checkout expired");
        says.session = "cs_test_alphasecond";
        says.answer = "open";
        await page.waitForTimeout(1500);
        await toStripe(page);
        await page.getByText("Waiting for Stripe").waitFor();
        await shotSheet(capture, "the second visit: waiting for Stripe");
        says.answer = "completed";
        await backFromStripe(capture, "cs_test_alphafirst");
        await shotSheet(capture, "the first visit's return is refused: still waiting");
        says.plan = "plus_monthly";
        await backFromStripe(capture, "cs_test_alphasecond");
        await page.getByText("Payment confirmed").waitFor();
        await shotSheet(capture, "the second visit's own return is taken: Payment confirmed");
      },
    },
    {
      id: "checkout-restart-lost-answer",
      title: "Alpha restarts with a payment's confirmation unanswered",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: ['spec/app/account/billing.md, "Story: Keep billing to its sign-in"'],
      async run(capture) {
        const { page } = capture;
        const says = await stripe(page);
        await accountSheet(capture);
        await toStripe(page);
        await page.getByText("Waiting for Stripe").waitFor();
        const never = latch();
        says.answerHeld = never.held;
        await page.getByRole("button", { name: "Stop waiting" }).click();
        await page.waitForTimeout(1500);
        await shotSheet(capture, "the confirmation is out, not answered");
        says.planDown = true;
        await reopened(capture);
        says.planDown = false;
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").getByText("No plan").waitFor();
        await viewPlans(page);
        await page.getByLabel("Plans").waitFor();
        await shotSheet(capture, "after the restart: no Subscribe until the plan is checked, and nothing told");
        await page.getByRole("dialog").getByText("Redeem code").click();
        await shotSheet(capture, "after the restart: no code can be redeemed either");
        await awayAndBack(page);
        await page.waitForTimeout(3000);
        if (!(await page.getByRole("button", { name: "Review Plus subscription" }).isVisible())) await viewPlans(page);
        await page.getByRole("button", { name: "Review Plus subscription" }).waitFor();
        await shotSheet(capture, "back in Alpha: the plan checked, Subscribe offered again");
      },
    },
    {
      id: "checkout-erased",
      title: "Android erases the phone while Stripe is open",
      from: "launch",
      phone: signedOut,
      stories: [
        'spec/app/account/billing.md, "Story: Keep billing to its sign-in"',
        'spec/app/account/session.md, "Story: Erase Alpha"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await stripe(page);
        await signIn(capture);
        await onPhone((phone) => { phone.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; });
        await accountSheet(capture);
        await toStripe(page);
        await page.getByText("Waiting for Stripe").waitFor();
        await shotSheet(capture, "waiting for Stripe, before the erase");
        await erased(capture);
        await signInShown(page);
        await shot("Android erased the phone: sign-in");
        await signIn(capture);
        await onPhone((phone, session) => { phone.checkout = { starts: [], confirmations: [], opened: [], returned: typeof session === "string" ? session : null, paid: false }; }, "cs_test_alphafirst");
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").getByText("No plan").waitFor();
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Plus subscription" }).waitFor();
        await shotSheet(capture, "signed in again: nothing waits, Subscribe offered");
        await awayAndBack(page);
        await page.waitForTimeout(2500);
        await shotSheet(capture, "Stripe's return after the erase is refused");
      },
    },
    {
      id: "checkout-day-old",
      title: "A checkout left open for more than a day is dropped",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: [
        'spec/app/account/billing.md, "Story: Pay in the browser"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
      ],
      async run(capture) {
        const { page } = capture;
        await clocked(page);
        const says = await stripe(page);
        await accountSheet(capture);
        await toStripe(page);
        await page.getByText("Waiting for Stripe").waitFor();
        await shotSheet(capture, "Stripe opened in the browser: waiting");
        await page.clock.fastForward(29 * 60_000);
        await page.waitForTimeout(2500);
        await shotSheet(capture, "just under half an hour: still waiting");
        await page.clock.fastForward(2 * 60_000);
        await page.getByText("Payment not yet confirmed").waitFor();
        await shotSheet(capture, "over half an hour: the visit given up, the payment can still be checked");
        await page.clock.fastForward(24 * 3_600_000);
        await page.getByText("Checkout expired").waitFor();
        await shotSheet(capture, "a day on: the checkout dropped, Checkout expired");
        await reopenSheet(page);
        await page.waitForTimeout(2500);
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Plus subscription" }).waitFor();
        await shotSheet(capture, "a day on: Subscribe offered again");
        says.life = 60_000;
        says.session = "cs_test_alphashort";
        await toStripe(page);
        await page.getByText("Waiting for Stripe").waitFor();
        await page.clock.fastForward(61_000);
        await page.getByText("Checkout expired").waitFor();
        await shotSheet(capture, "Cloud's own earlier deadline drops a checkout too");
      },
    },
    {
      id: "checkout-stop-waiting",
      title: "Stop waiting for Stripe, and a return that comes after",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: [
        'spec/app/account/outside.md, "Story: Stop waiting for an answer"',
        'spec/app/account/billing.md, "Story: Pay in the browser"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await accountSheet(capture);
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Pro subscription" }).click();
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.getByRole("button", { name: "Stop waiting" }).waitFor();
        await sheetEnd(page);
        await shot("waiting for Stripe, Stop waiting offered");
        await page.getByRole("button", { name: "Stop waiting" }).click();
        await page.waitForTimeout(1500);
        await sheetEnd(page);
        await shot("stopped waiting: payment not yet confirmed");
        await onPhone((phone, session) => { if (phone.checkout) phone.checkout.returned = typeof session === "string" ? session : null; }, checkoutSession);
        await awayAndBack(page);
        await page.waitForTimeout(2500);
        await sheetEnd(page);
        await shot("Stripe's return after Stop waiting changes nothing");
      },
    },
    {
      id: "checkout-restart",
      title: "Alpha restarts while Stripe is open",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: [
        'spec/app/account/billing.md, "Story: Keep billing to its sign-in"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
      ],
      async run(capture) {
        const { page } = capture;
        const says = await stripe(page);
        await accountSheet(capture);
        await toStripe(page);
        await page.getByText("Waiting for Stripe").waitFor();
        await shotSheet(capture, "Stripe opened in the browser: waiting");
        await reopened(capture);
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").waitFor();
        await page.getByRole("dialog").getByText("Redeem code").click();
        await shotSheet(capture, "after the restart: the wait is gone, codes off until the visit's return");
        says.answer = "completed";
        says.plan = "plus_monthly";
        await backFromStripe(capture, says.session);
        await page.getByLabel("Cloud plan").getByText("Plus").waitFor();
        await codesOpen(page);
        await shotSheet(capture, "the return after the restart: the plan checked, codes open again");
        await backFromStripe(capture, says.session);
        await shotSheet(capture, "the same return again: nothing more");
      },
    },
    {
      id: "checkout-plan-changed",
      title: "Continue to Stripe after credits reached the account since the review",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: ['spec/app/account/billing.md, "Story: Pay in the browser"'],
      async run(capture) {
        const { page } = capture;
        const says = await stripe(page);
        const reread = latch();
        await accountSheet(capture);
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Plus subscription" }).click();
        await shotSheet(capture, "reviewing Plus, before the plan changed");
        says.balance = 5_000_000;
        let reads = 0;
        await page.route(cloud("subscriptions/plans"), async (route) => {
          reads += 1;
          if (reads === 2) await reread.held;
          return route.fallback();
        });
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.getByLabel("Reading plans").waitFor();
        await shotSheet(capture, "the plan changed since the review: the review gone, the plans read again, nothing opened");
        reread.open();
        await page.getByLabel("Plans").waitFor();
        await shotSheet(capture, "the plans read again: no visit opened, nothing said");
      },
    },
    {
      id: "checkout-no-browser",
      title: "Cloud opened the checkout, but no browser could open Stripe's page",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: ['spec/app/account/billing.md, "Story: Pay in the browser"'],
      async run(capture) {
        const { page } = capture;
        await stripe(page);
        await accountSheet(capture);
        await answer(capture, { "ElizaCloud.openExternal": { reject: "no-browser" } });
        await toStripe(page);
        await page.getByText("Payment not yet confirmed").waitFor();
        await shotSheet(capture, "Stripe's page could not be opened: the visit left at once, Payment not yet confirmed, Check payment status");
      },
    },
    {
      id: "checkout-new-sign-in",
      title: "A review made under another sign-in is dropped",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: ['spec/app/account/billing.md, "Story: Keep billing to its sign-in"'],
      async run(capture) {
        const { page, shot } = capture;
        await accountSheet(capture);
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Plus subscription" }).click();
        await sheetEnd(page);
        await shot("reviewing Plus");
        await newSignIn(capture);
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.getByRole("button", { name: "Review Plus subscription" }).waitFor();
        await sheetEnd(page);
        await shot("the sign-in changed: nothing opened, review again");
        await reopenSheet(page);
        await page.getByRole("dialog").getByText("second.owner@alpha.test").waitFor();
        await shot("the sheet names the new sign-in");
      },
    },
    {
      id: "checkout-waiting-new-sign-in",
      title: "Waiting for Stripe when the sign-in changes",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: [
        'spec/app/account/billing.md, "Story: Keep billing to its sign-in"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
      ],
      async run(capture) {
        const { page } = capture;
        const says = await stripe(page);
        await accountSheet(capture);
        await toStripe(page);
        await page.getByText("Waiting for Stripe").waitFor();
        await shotSheet(capture, "the first owner waits for Stripe");
        await newSignIn(capture);
        says.answer = "completed";
        await backFromStripe(capture, says.session);
        await reopenSheet(page);
        await page.getByRole("dialog").getByText("second.owner@alpha.test").waitFor();
        await page.getByLabel("Cloud plan").getByText("No plan").waitFor();
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Plus subscription" }).waitFor();
        await shotSheet(capture, "the new owner: the return refused, nothing waits, Subscribe offered");
      },
    },
    {
      id: "cancel-plan",
      title: "Cancel my plan, confirm it is me, and try to keep it after all",
      world: (world) => {
        world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: true, change: { revision: 2, ending: false, loseReply: true, commands: [] } };
      },
      phone: confirmsByCode,
      stories: [
        'spec/app/account/change.md, "Story: Change or cancel my plan"',
        'spec/app/account/plan.md, "Story: Know my plan"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await steadyPeriod(page);
        await page.route(cloud("subscriptions/cancel/undo"), (route) => route.fulfill(refusal(409, "billing_state_conflict")));
        await managePlan(capture);
        await shot("Manage plan: renews, change or cancel");
        await page.getByRole("button", { name: "Cancel plan" }).click();
        await page.getByRole("region", { name: "Review plan cancellation" }).waitFor();
        await sheetEnd(page);
        await shot("reviewing the cancellation: the plan stays until its end");
        await page.getByRole("region", { name: "Review plan cancellation" }).getByRole("button", { name: "Not now" }).click();
        await sheetEnd(page);
        await shot("Not now: nothing cancelled");
        await page.getByRole("button", { name: "Cancel plan" }).click();
        await page.getByRole("region", { name: "Review plan cancellation" }).getByRole("button", { name: "Cancel plan" }).click();
        await page.getByText("Confirm it’s you").waitFor();
        await sheetEnd(page);
        await shot("Confirm it's you before Cloud cancels");
        await page.getByRole("button", { name: "Email me a code" }).click();
        await page.getByLabel("Confirmation code").waitFor();
        await sheetEnd(page);
        await shot("a confirmation code emailed");
        await page.getByLabel("Confirmation code").fill("111111");
        await page.getByRole("button", { name: "Verify code" }).click();
        await page.waitForTimeout(2000);
        await sheetEnd(page);
        await shot("a wrong confirmation code");
        await page.getByLabel("Confirmation code").fill("123456");
        await page.getByRole("button", { name: "Verify code" }).click();
        const review = page.getByRole("region", { name: "Review plan cancellation" });
        await review.waitFor();
        await sheetEnd(page);
        await shot("it is me: the cancellation to confirm again");
        await review.getByRole("button", { name: "Cancel plan" }).click();
        await page.waitForTimeout(4000);
        await sheetEnd(page);
        await shot("cancel sent: the sheet reads the account again and folds the plans away");
        await plansOpen(page);
        await shot("the plans read again after the lost answer: Ends, Keep plan offered");
        const status = page.getByRole("button", { name: "Check plan status" });
        if (await shown(status)) {
          await status.click();
          await page.waitForTimeout(3000);
          await plansOpen(page);
          await shot("checked: the plan ends at the end of this period");
        }
        const keep = page.getByRole("button", { name: "Keep plan" });
        if (await shown(keep)) {
          await keep.click();
          await page.waitForTimeout(3000);
          await plansOpen(page);
          await shot("Keep plan: the change was not made, the plan still ends");
        }
      },
    },
    {
      id: "switch-plan",
      title: "Review a switch to Pro, and leave it",
      world: (world) => {
        world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: true, change: { revision: 2, ending: false, commands: [] } };
      },
      phone: confirmsByCode,
      stories: [
        'spec/app/account/change.md, "Story: Change or cancel my plan"',
        'spec/app/account/change.md, "Story: Keep plan changes to their sign-in"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const periodEnd = await steadyPeriod(page);
        await page.route(cloud("subscriptions/upgrade/review"), (route) => route.fulfill({ json: {
          quoteId: "quote_alpha_pro",
          review: { kind: "upgrade_estimate", targetPlanKey: "pro_monthly", ...quoteOf(true, Date.now(), periodEnd - 31 * 86_400_000, periodEnd) },
        } }));
        await managePlan(capture);
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await page.getByText("Confirm it’s you").waitFor();
        await sheetEnd(page);
        await shot("Switch to Pro asks to confirm it is me");
        await page.getByRole("button", { name: "Email me a code" }).click();
        await page.getByLabel("Confirmation code").fill("123456");
        await page.getByRole("button", { name: "Verify code" }).click();
        await page.getByRole("region", { name: "Review plan change" }).waitFor();
        await sheetEnd(page);
        await shot("reviewing the change: due now and then each month");
        await page.getByRole("region", { name: "Review plan change" }).getByRole("button", { name: "Not now" }).click();
        await sheetEnd(page);
        await shot("Not now: the plan unchanged");
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await page.getByRole("region", { name: "Review plan change" }).waitFor();
        await sheetEnd(page);
        await shot("reviewing the change again");
        await page.route(cloud("subscriptions/upgrade/confirm"), async (route) => {
          const { idempotencyKey, expectedSubscriptionRevision } = route.request().postDataJSON() as { idempotencyKey: string; expectedSubscriptionRevision: number };
          await route.fulfill({ json: {
            commandId: await commandOf(idempotencyKey), kind: "upgrade", subscriptionId: "sub_alpha_checkout", status: "awaiting_payment",
            expectedRevision: expectedSubscriptionRevision, resultRevision: null, createdAt: Date.now(),
          } });
        });
        await page.route(/\/cloud\/api\/v1\/subscriptions\/upgrade\/cmd_[0-9a-f]+\/payment/, (route) => route.fulfill({ json: { url: "https://invoice.stripe.com/i/alpha_test" } }));
        await page.getByRole("region", { name: "Review plan change" }).getByRole("button", { name: "Confirm change" }).click();
        await plansOpen(page);
        await page.getByText("Finish payment, then come back").waitFor();
        await shot("the change needs a payment: finish it in Stripe");
        await page.getByRole("region", { name: "Manage plan" }).getByRole("button", { name: "Continue to Stripe" }).click();
        await page.waitForTimeout(2500);
        await sheetEnd(page);
        await shot("Continue to Stripe: the invoice opens outside, the sheet unchanged");
        await newSignIn(capture);
        await reopenSheet(page);
        await page.getByRole("dialog").getByText("second.owner@alpha.test").waitFor();
        await viewPlans(page);
        await page.getByRole("region", { name: "Manage plan" }).waitFor();
        await sheetEnd(page);
        await shot("under a new sign-in: the payment and the review are gone");
      },
    },
    {
      id: "change-confirm-owner",
      title: "Prove it is me before a plan changes: a code not sent, a second code, and an hour later",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        await clocked(page);
        const says = await planCloud(page, snapshot("plus_monthly", { at: await page.evaluate(() => Date.now()) }));
        await managePlan(capture);
        await shapeOwner(capture, { sends: false, factors: ["sms", "totp"] });
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await page.getByText("Confirm it’s you").waitFor();
        await page.getByRole("button", { name: "Email me a code" }).click();
        await shotSheet(capture, "the confirmation code could not be sent");
        await page.getByRole("region", { name: "Confirm your account" }).getByRole("button", { name: "Not now" }).click();
        await shotSheet(capture, "Not now: nothing asked, the plan unchanged");
        await shapeOwner(capture, { sends: true });
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await confirmOwner(page);
        await page.getByRole("button", { name: "Text me a code" }).waitFor();
        await shotSheet(capture, "a second code: by text or by authenticator");
        await shapeOwner(capture, { texts: false });
        await page.getByRole("button", { name: "Text me a code" }).click();
        await shotSheet(capture, "the text could not be sent");
        await shapeOwner(capture, { texts: true });
        await page.getByRole("button", { name: "Text me a code" }).click();
        await page.getByRole("button", { name: "Verify text message code" }).waitFor();
        await page.getByLabel("Confirmation code").fill("111111");
        await page.getByRole("button", { name: "Verify text message code" }).click();
        await shotSheet(capture, "a wrong second code");
        const quote = latch();
        says.quoteHeld = quote.held;
        await page.getByLabel("Confirmation code").fill("654321");
        const proven = await page.evaluate(() => Date.now());
        await page.getByRole("button", { name: "Verify text message code" }).click();
        await page.getByLabel("Reading plan quote").waitFor();
        await shotSheet(capture, "it is me: Cloud asked what the change costs");
        quote.open();
        const review = page.getByRole("region", { name: "Review plan change" });
        await review.waitFor();
        await shotSheet(capture, "the change's cost to review");
        await review.getByRole("button", { name: "Not now" }).click();
        await page.clock.fastForward(3_550_000 + proven - await page.evaluate(() => Date.now()));
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await review.waitFor();
        await page.clock.fastForward(Math.max(1000, 3_605_000 + proven - await page.evaluate(() => Date.now())));
        await page.getByRole("button", { name: "Confirm change" }).click();
        await page.getByText("Confirm it’s you").waitFor();
        await shotSheet(capture, "the hour's proof has lapsed: confirm it's you again, nothing changed");
      },
    },
    {
      id: "change-quote",
      title: "A change's cost that runs out, and a plan that changed under it",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        await clocked(page);
        const says = await planCloud(page, snapshot("plus_monthly", { at: await page.evaluate(() => Date.now()) }));
        await managePlan(capture);
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await confirmOwner(page);
        const review = page.getByRole("region", { name: "Review plan change" });
        await review.waitFor();
        await shotSheet(capture, "the change's cost to review");
        await page.clock.fastForward(61_000);
        await review.waitFor({ state: "detached" });
        await shotSheet(capture, "the quote ran out: the review is gone, nothing changed");
        says.quote = "refused";
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await page.waitForTimeout(3000);
        await plansOpen(page);
        await page.getByText("Your plan changed. Check it again.").waitFor();
        await shotSheet(capture, "the plan changed meanwhile: check it again");
      },
    },
    {
      id: "change-upgrade",
      title: "Move to Pro: refused, unauthorized, unknown, unpaid, and done",
      phone: confirmsByCode,
      stories: [
        'spec/app/account/change.md, "Story: Change or cancel my plan"',
        'spec/app/account/plan.md, "Story: Keep my plan up to date"',
      ],
      async run(capture) {
        const { page, onPhone } = capture;
        const says = await planCloud(page, snapshot("plus_monthly"));
        const review = page.getByRole("region", { name: "Review plan change" });
        const quoted = async () => {
          await page.getByRole("button", { name: "Switch to Pro" }).click();
          await page.waitForTimeout(3000);
          if (await page.getByRole("button", { name: "Email me a code" }).isVisible()) await confirmOwner(page);
          await review.waitFor();
        };
        const confirm = () => review.getByRole("button", { name: "Confirm change" }).click();
        await managePlan(capture);
        says.change = "rejected";
        const sent = latch();
        says.changeHeld = sent.held;
        await quoted();
        await confirm();
        await page.getByLabel("Checking your plan").waitFor();
        await shotSheet(capture, "the change sent: checking the plan");
        sent.open();
        says.changeHeld = undefined;
        await plansOpen(page);
        await page.getByText("The change was not made").waitFor();
        await shotSheet(capture, "Cloud refused it: The change was not made");
        await quoted();
        await onPhone((world) => { world.voice.billingVerified = "cred-lapsed"; });
        await confirm();
        await plansOpen(page);
        await page.getByText("Confirm it’s you").waitFor();
        await shotSheet(capture, "the proof lapsed between the quote and the confirmation: Confirm it's you");
        await confirmOwner(page);
        await review.waitFor();
        await shotSheet(capture, "proven again: the cost to review again");
        await review.getByRole("button", { name: "Not now" }).click();
        await onPhone((world) => { world.voice.billingVerified = "cred-lapsed"; });
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await page.waitForTimeout(3000);
        await plansOpen(page);
        await page.getByText("Your plan changed. Check it again.").waitFor();
        await shotSheet(capture, "the proof lapsed before the quote: told the plan changed, not asked to prove it");
        await onPhone((world) => { world.voice.billingVerified = "cred-1"; });
        says.change = "lost";
        await quoted();
        await confirm();
        await plansOpen(page);
        await page.getByText("Cloud hasn’t confirmed what happened").waitFor();
        await shotSheet(capture, "the outcome is unknown: every plan action held, Check plan status");
        await page.getByRole("button", { name: "Check plan status" }).click();
        await page.waitForTimeout(3000);
        await plansOpen(page);
        await shotSheet(capture, "checked, and Cloud still cannot say: still held");
      },
    },
    {
      id: "change-upgrade-done",
      title: "Move to Pro, by a payment first and then at once",
      phone: confirmsByCode,
      stories: [
        'spec/app/account/change.md, "Story: Change or cancel my plan"',
        'spec/app/account/plan.md, "Story: Keep my plan up to date"',
      ],
      async run(capture) {
        const { page } = capture;
        const says = await planCloud(page, snapshot("plus_monthly"));
        const review = page.getByRole("region", { name: "Review plan change" });
        await managePlan(capture);
        says.change = "unpaid";
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await confirmOwner(page);
        await review.getByRole("button", { name: "Confirm change" }).click();
        await plansOpen(page);
        await page.getByText("Finish payment, then come back").waitFor();
        await shotSheet(capture, "the change needs a payment: Finish payment, then come back");
        const command = says.commands[0];
        if (command) Object.assign(command, { status: "rejected" });
        await page.getByRole("button", { name: "Check plan status" }).click();
        await page.waitForTimeout(3000);
        await plansOpen(page);
        await shotSheet(capture, "the payment never came: checked, the plan as it was");
        says.change = "applied";
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await review.getByRole("button", { name: "Confirm change" }).click();
        await page.getByLabel("Cloud plan").getByText("Pro").waitFor();
        await plansOpen(page);
        await page.getByText("Plan changed").waitFor();
        await shotSheet(capture, "Plan changed");
        await page.mouse.wheel(0, -1600);
        await page.waitForTimeout(500);
        await capture.shot("the plan is now Pro");
      },
    },
    {
      id: "change-downgrade",
      title: "Move down to Plus at renewal",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        await planCloud(page, snapshot("pro_monthly"));
        await managePlan(capture, "Pro");
        await page.getByRole("button", { name: "Switch to Plus" }).click();
        await confirmOwner(page);
        const review = page.getByRole("region", { name: "Review plan change" });
        await review.waitFor();
        await shotSheet(capture, "reviewing the move to Plus: nothing due now, and when it changes");
        await review.getByRole("button", { name: "Confirm change" }).click();
        await plansOpen(page);
        await page.getByText("Plan changes at renewal").waitFor();
        await shotSheet(capture, "Plan changes at renewal");
      },
    },
    {
      id: "change-cancel",
      title: "Cancel my plan, and Keep plan, which Cloud refuses for want of a reviewed quote",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        await planCloud(page, snapshot("plus_monthly"));
        await managePlan(capture);
        const review = page.getByRole("region", { name: "Review plan cancellation" });
        await page.getByRole("button", { name: "Cancel plan" }).click();
        await review.getByRole("button", { name: "Cancel plan" }).click();
        await confirmOwner(page);
        await review.waitFor();
        await review.getByRole("button", { name: "Cancel plan" }).click();
        await plansOpen(page);
        await page.getByText("Plan ends at the end of this period").waitFor();
        await shotSheet(capture, "Plan ends at the end of this period, Keep plan offered");
        await page.getByRole("button", { name: "Keep plan" }).click();
        await plansOpen(page);
        await page.getByText("The change was not made").waitFor();
        await shotSheet(capture, "Keep plan: the change was not made, the plan still ends");
      },
    },
    {
      id: "change-paid",
      title: "A plan change's invoice that cannot be read, then paid in Stripe",
      phone: confirmsByCode,
      stories: [
        'spec/app/account/change.md, "Story: Change or cancel my plan"',
        'spec/app/account/plan.md, "Story: Keep my plan up to date"',
      ],
      async run(capture) {
        const { page } = capture;
        const says = await planCloud(page, snapshot("plus_monthly"));
        const manage = page.getByRole("region", { name: "Manage plan" });
        await managePlan(capture);
        says.change = "unpaid";
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await confirmOwner(page);
        await page.getByRole("region", { name: "Review plan change" }).getByRole("button", { name: "Confirm change" }).click();
        await plansOpen(page);
        await page.getByText("Finish payment, then come back").waitFor();
        says.invoiceDown = true;
        await manage.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.waitForTimeout(4000);
        await shotSheet(capture, "Continue to Stripe while Cloud cannot give the invoice: nothing opens, nothing said");
        says.invoiceDown = false;
        await manage.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.waitForTimeout(2500);
        const command = says.commands[0];
        const { subscription } = says.snapshot;
        if (command === undefined || subscription === null) throw new Error("no plan change was sent");
        const revision = subscription.revision + 1;
        Object.assign(command, { status: "succeeded", resultRevision: revision });
        says.snapshot = {
          ...says.snapshot, plan: { ...says.snapshot.plan, key: "pro_monthly" },
          subscription: { ...subscription, planKey: "pro_monthly", revision, control: { action: "cancel", eligible: true, expectedSubscriptionRevision: revision } },
        };
        await shotSheet(capture, "the invoice paid in Stripe, before the plan is checked");
        await page.getByRole("button", { name: "Check plan status" }).click();
        await page.getByLabel("Cloud plan").getByText("Pro").waitFor();
        await plansOpen(page);
        await shotSheet(capture, "Check plan status after paying: the plan is Pro, and nothing says it changed");
        await page.mouse.wheel(0, -1600);
        await page.waitForTimeout(500);
        await capture.shot("the top of the sheet after paying: Pro");
      },
    },
    {
      id: "change-held",
      title: "Switch and Cancel plan pressed while a payment visit is open",
      world: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      phone: (world) => { world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false }; },
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        const says = await stripe(page);
        await accountSheet(capture);
        await toStripe(page);
        await page.getByText("Waiting for Stripe").waitFor();
        says.plan = "plus_monthly";
        await reopenSheet(page);
        await page.getByLabel("Cloud plan").getByText("Plus").waitFor();
        await plansOpen(page);
        await shotSheet(capture, "Plus bought while the visit to Stripe is still open: Switch and Cancel plan offered");
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await page.waitForTimeout(4000);
        await shotSheet(capture, "Switch to Pro pressed while the visit is open: nothing happens, nothing said");
        await page.getByRole("button", { name: "Cancel plan" }).click();
        await page.waitForTimeout(4000);
        await shotSheet(capture, "Cancel plan pressed while the visit is open: nothing happens, nothing said");
      },
    },
    {
      id: "change-held-by-code",
      title: "Switch and Cancel plan pressed while a code's outcome is unknown",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        const says = await planCloud(page, snapshot("plus_monthly"));
        await page.route(cloud("subscription/redeem"), (route) => route.abort("connectionreset"));
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").getByText("Plus").waitFor();
        await page.getByRole("dialog").getByText("Redeem code").click();
        await page.getByLabel("Redemption code").fill("ABCD-2345-EFGH-6789");
        says.planDown = true;
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await codesOpen(page);
        await page.getByText(/couldn’t confirm the outcome/).waitFor();
        says.planDown = false;
        await reopenSheet(page);
        await page.getByLabel("Cloud plan").getByText("Plus").waitFor();
        await plansOpen(page);
        await shotSheet(capture, "a code's outcome unknown: Switch and Cancel plan offered");
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await page.waitForTimeout(4000);
        await shotSheet(capture, "Switch to Pro pressed while a code is unknown: nothing happens, nothing said");
        await page.getByRole("button", { name: "Cancel plan" }).click();
        await page.waitForTimeout(4000);
        await shotSheet(capture, "Cancel plan pressed while a code is unknown: nothing happens, nothing said");
      },
    },
    {
      id: "change-holds-codes",
      title: "A code redeemed while a plan change waits for me",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        const says = await planCloud(page, snapshot("plus_monthly"));
        const redeem = await unsentCode(page);
        await managePlan(capture);
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await page.getByText("Confirm it’s you").waitFor();
        await redeem();
        await shotSheet(capture, "a code redeemed while Confirm it's you is asked: nothing sent, nothing said");
        says.change = "unpaid";
        await confirmOwner(page);
        await page.getByRole("region", { name: "Review plan change" }).getByRole("button", { name: "Confirm change" }).click();
        await plansOpen(page);
        await page.getByText("Finish payment, then come back").waitFor();
        await redeem();
        await shotSheet(capture, "a code redeemed while the change needs a payment: nothing sent, nothing said");
      },
    },
    {
      id: "change-code-late",
      title: "The emailed confirmation code typed after its time ran out",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        await clocked(page);
        await planCloud(page, snapshot("plus_monthly", { at: await page.evaluate(() => Date.now()) }));
        await managePlan(capture);
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await page.getByRole("button", { name: "Email me a code" }).click();
        await page.getByLabel("Confirmation code").waitFor();
        await page.clock.fastForward(601_000);
        await page.waitForTimeout(2000);
        await shotSheet(capture, "ten minutes on: the code's time ran out, and nothing says so");
        await page.getByLabel("Confirmation code").fill("123456");
        await page.getByRole("button", { name: "Verify code" }).click();
        await page.getByText("Couldn’t confirm this account.").waitFor();
        await shotSheet(capture, "the late code: back to Email me a code, Couldn't confirm this account");
      },
    },
    {
      id: "change-restart-asked",
      title: "Alpha restarts while a plan change asks me to confirm it, and while it needs a payment",
      phone: confirmsByCode,
      stories: [
        'spec/app/account/change.md, "Story: Keep plan changes to their sign-in"',
        'spec/app/account/change.md, "Story: Change or cancel my plan"',
      ],
      async run(capture) {
        const { page } = capture;
        const says = await planCloud(page, snapshot("plus_monthly"));
        const redeem = await unsentCode(page);
        await managePlan(capture);
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await page.getByText("Confirm it’s you").waitFor();
        await shotSheet(capture, "Confirm it's you asked, before the restart");
        await reopened(capture);
        await managePlan(capture);
        await page.waitForTimeout(2000);
        await shotSheet(capture, "after the restart: the ask is gone, the plan's actions offered");
        await redeem();
        await shotSheet(capture, "after the restart a code redeemed: nothing sent, nothing said");
        const member = says.snapshot;
        says.snapshot = snapshot("free");
        await page.mouse.wheel(0, -2400);
        await page.waitForTimeout(1500);
        await capture.shot("the tall sheet wheeled back up: its title and Close are off the top of the screen");
        await reopenSheet(page, "Done");
        await page.getByLabel("Cloud plan").getByText("No plan").waitFor();
        await viewPlans(page);
        await page.getByRole("button", { name: "Review Plus subscription" }).click();
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.waitForTimeout(5000);
        await shotSheet(capture, "the plan over, Subscribe's Continue to Stripe pressed: nothing opened, nothing said");
        says.snapshot = member;
        says.change = "unpaid";
        await reopenSheet(page, "Done");
        await page.getByLabel("Cloud plan").getByText("Plus").waitFor();
        await plansOpen(page);
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await confirmOwner(page);
        await page.getByRole("region", { name: "Review plan change" }).getByRole("button", { name: "Confirm change" }).click();
        await plansOpen(page);
        await page.getByText("Finish payment, then come back").waitFor();
        await shotSheet(capture, "a payment needed, before the restart: Continue to Stripe");
        await reopened(capture);
        await managePlan(capture);
        await page.getByText("Finish payment, then come back").waitFor();
        await shotSheet(capture, "after the restart: Finish payment, then come back, and no Continue to Stripe");
        await page.getByRole("button", { name: "Check plan status" }).click();
        await page.waitForTimeout(3000);
        await plansOpen(page);
        await shotSheet(capture, "Check plan status pressed: the payment still owed");
      },
    },
    {
      id: "change-restart",
      title: "Alpha restarts during a plan's review, and with a change unanswered",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Keep plan changes to their sign-in"'],
      async run(capture) {
        const { page } = capture;
        const says = await planCloud(page, snapshot("plus_monthly"));
        const review = page.getByRole("region", { name: "Review plan change" });
        await managePlan(capture);
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await confirmOwner(page);
        await review.waitFor();
        await shotSheet(capture, "the review open, before the restart");
        await reopened(capture);
        await managePlan(capture);
        await shotSheet(capture, "after the restart: the review ended, the plan's actions offered");
        await page.getByRole("button", { name: "Switch to Pro" }).click();
        await confirmOwner(page);
        await review.waitFor();
        const never = latch();
        says.changeHeld = never.held;
        await review.getByRole("button", { name: "Confirm change" }).click();
        await page.getByLabel("Checking your plan").waitFor();
        await shotSheet(capture, "the change sent, not answered");
        await reopened(capture);
        await managePlan(capture);
        await page.getByText("Cloud hasn’t confirmed what happened").waitFor();
        await shotSheet(capture, "after the restart: its answer was lost, every plan action held");
        await newSignIn(capture);
        await reopenSheet(page);
        await page.getByRole("dialog").getByText("second.owner@alpha.test").waitFor();
        await plansOpen(page);
        await shotSheet(capture, "under a new sign-in: nothing held, nothing told");
      },
    },
    {
      id: "change-erased",
      title: "Android erases the phone during a plan's review",
      from: "launch",
      phone: signedOut,
      stories: ['spec/app/account/change.md, "Story: Keep plan changes to their sign-in"'],
      async run(capture) {
        const { page, shot } = capture;
        await planCloud(page, snapshot("plus_monthly"));
        await signIn(capture);
        await managePlan(capture);
        await page.getByRole("button", { name: "Cancel plan" }).click();
        await page.getByRole("region", { name: "Review plan cancellation" }).waitFor();
        await shotSheet(capture, "reviewing the cancellation, before the erase");
        await erased(capture);
        await signInShown(page);
        await shot("Android erased the phone: sign-in");
        await signIn(capture);
        await managePlan(capture);
        await shotSheet(capture, "signed in again: no review, the plan's actions offered");
      },
    },
    {
      id: "agent-life",
      title: "The agent ready, gone and not started again by itself, and the phone offline",
      stories: [
        'spec/app/account/index.md, "Story: Have the agent running"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await agentActivity(capture);
        await shot("Agent activity: the agent is ready");
        await page.evaluate(() => (globalThis as unknown as { Capacitor: { nativePromise: (name: string, method: string, options: object) => Promise<unknown> } }).Capacitor.nativePromise("ElizaAgent", "stop", {}).catch(() => undefined));
        await page.getByRole("button", { name: "Try again" }).waitFor();
        await shot("the agent went down: The agent could not start");
        await page.waitForTimeout(5000);
        await shot("five seconds later: not recovering, not started again by itself");
        await page.getByRole("button", { name: "Try again" }).click();
        await page.getByRole("button", { name: "Try again" }).waitFor({ state: "detached" });
        await page.waitForTimeout(1500);
        await shot("started by the owner: ready again");
        await onPhone((world) => { world.settings.connectivity = { online: false, validated: false, captivePortal: false, ssid: null }; });
        await page.context().setOffline(true);
        await awayAndBack(page);
        await page.waitForTimeout(3000);
        await shot("the phone offline: Agent activity does not say offline");
        await page.context().setOffline(false);
      },
    },
    {
      id: "agent-starting-at-open",
      title: "Alpha opens while the phone is still starting the agent, then finds it stopped",
      stories: [
        'spec/app/account/index.md, "Story: Have the agent running"',
        'spec/app/account/index.md, "Story: Reopen Alpha"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const down = (state: string) => ({
          "ElizaAgent.getStatus": { resolve: { available: true, epoch: 1, requestBodyLimit: 1_048_576, state } },
          "ElizaAgent.request": { reject: "NotReady" }, "ElizaAgent.requestStream": { reject: "NotReady" }, "ElizaAgent.subscribeEvents": { reject: "NotReady" },
        } as const);
        await answerFromLaunch(capture, down("starting"));
        await reopened(capture);
        await page.waitForTimeout(4000);
        await shot("Home while the agent is starting");
        await agentActivity(capture);
        await shot("Agent activity: the agent is starting");
        await answerFromLaunch(capture, { ...down("stopped"), "ElizaAgent.start": "never" });
        await reopened(capture);
        await page.waitForTimeout(4000);
        await shot("Home, the agent stopped when Alpha opened");
        await agentActivity(capture);
        await shot("Agent activity: stopped when Alpha opened, not started by itself");
        await page.getByRole("button", { name: "Try again" }).click();
        await page.waitForTimeout(2000);
        await shot("Try again: the agent is starting, with nothing to cancel it");
      },
    },
    {
      id: "records-review",
      title: "Review what the agent's failure kept: reading, unread, archiving, and a phone restart after a lost answer",
      phone: (world) => {
        world.settings.recovery = { retained: 3, archived: 3, starts: 0, tokens: [] };
        Object.assign(world.settings.hostFacts, { bootCount: Number(sessionStorage.getItem("alpha-capture-boot") ?? "4") });
        if (sessionStorage.getItem("alpha-capture-erased") === "1") world.signedIn = false;
      },
      stories: [
        'spec/app/account/records.md, "Story: Restart after a failure that kept records"',
        'spec/app/account/records.md, "Story: Reopen Alpha during a review"',
        'spec/app/account/index.md, "Story: Reopen Alpha"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const restart = page.getByRole("button", { name: "Restart Alpha" });
        const banner = page.getByText("Restart your phone before trying again");
        const reboot = (boot: string) => page.evaluate((count) => sessionStorage.setItem("alpha-capture-boot", count), boot);
        await agentActivity(capture);
        await restart.waitFor();
        await answer(capture, { "ElizaAgent.reviewRecovery": "never" });
        await restart.click();
        await page.getByText("Checking retained records").waitFor();
        await shot("reading what the failure kept");
        await page.getByText("Alpha couldn’t confirm the recovery").waitFor({ timeout: 30_000 });
        await shot("the records could not be read");
        await page.getByRole("button", { name: "Close review" }).click();
        await restart.waitFor();
        await shot("the review closed: Restart Alpha offered again");
        await answer(capture, { "ElizaAgent.reviewRecovery": "usual", "ElizaAgent.archiveRecovery": { resolve: { kind: "unavailable" } } });
        await restart.click();
        await page.getByRole("alertdialog").waitFor();
        await shot("the records read: archive 3 and restart");
        await answer(capture, { "ElizaAgent.archiveRecovery": "never" });
        await page.getByRole("button", { name: "Archive and restart" }).click();
        await page.waitForTimeout(2000);
        await shot("archiving the records");
        await reopened(capture);
        await agentActivity(capture);
        await banner.waitFor();
        await shot("after reopening: the archive's answer was lost, restart the phone");
        await reopened(capture);
        await agentActivity(capture);
        await banner.waitFor();
        await shot("reopened again, the phone not restarted: still unknown");
        await reboot("5");
        await reopened(capture);
        await agentActivity(capture);
        await restart.waitFor();
        await shot("after a phone restart: a new archive offered");
        await restart.click();
        await page.getByRole("alertdialog").waitFor();
        await shot("after a phone restart: the records read again");
        await answer(capture, { "ElizaAgent.archiveRecovery": { resolve: { kind: "unavailable" } } });
        await page.getByRole("button", { name: "Archive and restart" }).click();
        await banner.waitFor();
        await shot("the phone could not say whether they were archived: restart the phone");
        await erased(capture);
        await page.getByText("Sign-in unavailable").or(page.getByRole("button", { name: "Send code" })).first().waitFor();
        await shot("Android erased the phone: sign-in");
        await page.evaluate(() => sessionStorage.setItem("alpha-capture-erased", "2"));
        await page.reload();
        await capture.home();
        await agentActivity(capture);
        await restart.waitFor();
        await shot("signed in again after the erase: no archive to settle");
        await restart.click();
        await page.getByRole("alertdialog").waitFor();
        await page.getByRole("button", { name: "Archive and restart" }).click();
        await page.getByRole("alertdialog").waitFor({ state: "detached" });
        await page.waitForTimeout(2500);
        await shot("all archived: the agent running again");
      },
    },
    {
      id: "records-changed",
      title: "Archive pressed after the agent changed since its records were read",
      phone: (world) => { world.settings.recovery = { retained: 3, archived: 3, starts: 0, tokens: [] }; },
      stories: ['spec/app/account/records.md, "Story: Restart after a failure that kept records"'],
      async run(capture) {
        const { page, shot } = capture;
        const restart = page.getByRole("button", { name: "Restart Alpha" });
        await agentActivity(capture);
        await restart.click();
        await page.getByRole("alertdialog").waitFor();
        await shot("the records read: archive 3 and restart");
        await answer(capture, { "ElizaAgent.getStatus": { over: { epoch: 2 } } });
        await page.getByRole("button", { name: "Archive and restart" }).click();
        await page.waitForTimeout(4000);
        await shot("the agent changed since the records were read: nothing archived, the count dropped");
        await answer(capture, { "ElizaAgent.getStatus": "usual" });
        if (await shown(page.getByRole("button", { name: "Close review" }))) {
          await page.getByRole("button", { name: "Close review" }).click();
          await restart.click();
          await page.getByRole("button", { name: "Archive and restart" }).waitFor();
          await shot("the records read again: archive 3 and restart");
        }
      },
    },
    {
      id: "records-no-boot",
      title: "An uncertain archive on a phone that cannot say which boot it is on",
      phone: (world) => { world.settings.recovery = { retained: 3, archived: 3, starts: 0, tokens: [] }; },
      stories: ['spec/app/account/records.md, "Story: Reopen Alpha during a review"'],
      async run(capture) {
        const { page, shot } = capture;
        const banner = page.getByText("Restart your phone before trying again");
        await agentActivity(capture);
        await page.getByRole("button", { name: "Restart Alpha" }).click();
        await page.getByRole("alertdialog").waitFor();
        await answer(capture, { "ElizaAgent.archiveRecovery": { resolve: { kind: "unavailable" } } });
        await page.getByRole("button", { name: "Archive and restart" }).click();
        await banner.waitFor();
        await shot("the archive uncertain, the phone's boot number unavailable: Restart your phone");
        for (const label of ["reopened: still Restart your phone", "reopened again: still Restart your phone"]) {
          await reopened(capture);
          await agentActivity(capture);
          await banner.waitFor();
          await shot(label);
        }
      },
    },
    {
      id: "over-inbox",
      title: "The Account sheet over Inbox, from Connect Eliza Cloud",
      stories: ['spec/app/account/plan.md, "Story: Know my plan"'],
      async run(capture) {
        const { page, shot, world, onPhone } = capture;
        world.signedIn = false;
        await onPhone((phone) => { phone.signedIn = false; });
        await capture.open("Inbox");
        await page.getByRole("button", { name: "Connect Eliza Cloud" }).first().click();
        await page.getByRole("dialog").getByText("Sign-in required").waitFor();
        await shot("the Account sheet over Inbox: Sign-in required, no plan and no codes");
        world.signedIn = true;
        await onPhone((phone) => { phone.signedIn = true; });
        await page.getByRole("button", { name: "Close Account" }).click();
        await page.getByRole("button", { name: "Connect Eliza Cloud" }).first().click();
        await page.getByRole("dialog").getByText("owner@alpha.test").waitFor();
        await page.waitForTimeout(2500);
        await shot("signed in again, the Account sheet over Inbox: the account, with no plan, balance, plans or codes");
      },
    },
    {
      id: "over-inbox-browser",
      title: "Alpha's account dialog over Inbox in a browser",
      device: "browser",
      world: (world) => { world.signedIn = false; },
      stories: ['spec/app/account/plan.md, "Story: Know my plan"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await capture.open("Inbox");
        await page.getByRole("button", { name: "Connect Eliza Cloud" }).first().click();
        await page.getByRole("dialog").getByText("Unavailable").waitFor();
        await page.waitForTimeout(2500);
        await shot("in a browser, over Inbox: Unavailable and Try again");
        world.signedIn = true;
        await page.getByRole("button", { name: "Try again" }).click();
        await page.getByRole("dialog").getByText("owner@alpha.test").waitFor();
        await page.waitForTimeout(2500);
        await shot("read again: the account over Inbox, with no plan, balance, plans or codes");
      },
    },
    {
      id: "agent-cards",
      title: "A card the assistant shows only opens my own screen",
      stories: ['spec/app/account/outside.md, "Story: Keep the agent out of my account"'],
      async run(capture) {
        const { page, world, shot } = capture;
        await openChat(page);
        await control(page, "Expand chat").click();
        for (const [said, refusal, card, label] of [
          ["Buy me more credits", { failureKind: "insufficient_credits", cloudCode: "allowance_exhausted", planAction: "funding" }, "Manage plan", "out of funds: the card offers Manage plan"],
          ["Sign me in again", { failureKind: "credential_invalid", planAction: "sign-in" }, /^Sign in/, "a refused key: the card offers Sign in"],
        ] as const) {
          Object.assign(world.ask, { refusal });
          await send(page, said);
          await control(page, card).waitFor();
          await shot(label);
          world.ask.refusal = undefined;
          await control(page, card).click();
          await page.waitForTimeout(2000);
          await shot(`${label.split(":")[0]}: the card opened Settings, nothing bought or signed`);
          await capture.press("home");
          await capture.home();
          await openChat(page);
        }
      },
    },
    {
      id: "erase",
      title: "Android erases the phone: Alpha starts with nothing",
      phone: (world) => { if (sessionStorage.getItem("alpha-capture-erased") !== null) world.signedIn = false; },
      stories: [
        'spec/app/account/session.md, "Story: Erase Alpha"',
        'spec/app/account/plan.md, "Story: Keep my plan across a restart and an erase"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").waitFor();
        await shot("signed in with a plan, before the erase");
        await page.getByRole("button", { name: "Close Account" }).click();
        await page.getByRole("button", { name: "General", exact: true }).click();
        const erase = page.getByRole("button", { name: /Erase all data/ }).first();
        await erase.scrollIntoViewIfNeeded();
        await shot("Erase all data, before Android's review");
        world.signedIn = false;
        await page.evaluate(() => {
          localStorage.clear();
          sessionStorage.setItem("alpha-capture-erased", "1");
        });
        await page.reload();
        await page.waitForTimeout(8000);
        await shot("Android erased the phone: Alpha opens as new");
      },
    },
    {
      id: "signed-out-later",
      title: "The sign-in ends while Alpha is open",
      stories: [
        'spec/app/account/signIn.md, "Story: Sign in when Alpha needs it"',
        'spec/app/account/session.md, "Story: Hold the account signed in"',
      ],
      async run(capture) {
        const { page, shot, onPhone, world } = capture;
        await accountSheet(capture);
        await page.getByLabel("Cloud plan").waitFor();
        await shot("signed in");
        await page.getByRole("button", { name: "Close Account" }).click();
        world.signedIn = false;
        await onPhone((phone) => { phone.signedIn = false; });
        await awayAndBack(page);
        await page.waitForTimeout(2500);
        await shot("the sign-in ended: what Alpha shows");
        const row = page.locator("button[data-settings-row='account']");
        if (await row.isVisible()) {
          await row.click();
          await page.waitForTimeout(1500);
          await shot("Account sheet after the sign-in ended");
        }
      },
    },
    {
      id: "browser-before-sign-in",
      title: "Use Alpha in a browser before signing in",
      device: "browser",
      world: (world) => { world.signedIn = false; },
      stories: [
        'spec/app/account/session.md, "Story: Use Alpha before signing in"',
        'spec/app/account/session.md, "Story: Hold the account signed in"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await shot("Home in a browser, signed out");
        await capture.open("Settings");
        await page.locator("button[data-settings-row='account']").getByText("Signed out").waitFor();
        await shot("Settings: Signed out");
        await page.locator("button[data-settings-row='account']").click();
        await page.getByText("Unavailable").waitFor();
        await shot("the account cannot be read: Try again");
        world.signedIn = true;
        await page.getByRole("button", { name: "Try again" }).click();
        await page.getByRole("dialog").getByText("owner@alpha.test").waitFor();
        await shot("read again: the account and plan");
      },
    },
  ]),
};

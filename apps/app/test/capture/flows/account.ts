import type { BillingSnapshot } from "@elizaos/cloud";
import type { Locator, Page, Route } from "playwright";
import { checkoutSession } from "../../fakes/cloud.ts";
import type { Scene } from "../../fakes/scene.ts";
import type { AreaFlows, Capture, PhoneWorld, Unshown } from "../flow.ts";
import { awayAndBack } from "../steps.ts";
import { control, openChat, send } from "./assistant.ts";
import { type Answer, answering, patient, reopened } from "./settings.ts";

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
  await awayAndBack(page, 500);
}

async function signInRefused(page: Page) {
  await page.getByRole("button", { name: "Send code" }).waitFor();
  await page.getByRole("status").filter({ hasText: "Couldn’t sign in" }).waitFor();
}

const connectionNotice = (page: Page) => page.getByRole("complementary", { name: "Sign-in connection" });

/** Types `code` into the sign-in screen's code field and verifies it. */
async function enterCode(page: Page, code: string) {
  await page.getByLabel("Code", { exact: true }).fill(code);
  await page.getByRole("button", { name: "Verify" }).click();
}

/** The owner's address typed and a code asked for, until the code field shows. */
async function codeSent(page: Page, email = "owner@alpha.test") {
  await page.getByLabel("Email", { exact: true }).fill(email);
  await page.getByRole("button", { name: "Send code" }).click();
  await page.getByLabel("Code", { exact: true }).waitFor();
}

async function reachAuthenticator(capture: Capture) {
  await signInShown(capture.page);
  await shapeSignIn(capture, { factor: "totp" });
  await codeSent(capture.page);
  await enterCode(capture.page, "123456");
  await capture.page.getByText("Authenticator").waitFor();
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
  await awayAndBack(page, 500);
  await page.waitForTimeout(2500);
}

const accountPanel = (page: Page) => page.getByRole("dialog", { name: "Account", exact: true });
const billing = (page: Page) => accountPanel(page).getByRole("tabpanel", { name: "Billing", exact: true });
const planName = (page: Page, name: "Plus" | "Pro") => billing(page).getByText(`Alpha ${name}`, { exact: true });
const planStatus = (page: Page, text: string) => billing(page).getByText(text, { exact: true });
const giftCode = (page: Page) => billing(page).getByLabel("Redeem code", { exact: true });
const friendCode = (page: Page) => billing(page).getByLabel("Friend’s referral code", { exact: true });
const retryPlan = (page: Page) => billing(page).getByRole("button", { name: "Retry plan check", exact: true });
const closeAccount = (page: Page) => accountPanel(page).getByRole("button", { name: "Back to Settings", exact: true }).click();

function subscription(page: Page, name: "Plus" | "Pro") {
  return billing(page).getByRole("region", { name: "Plans", exact: true })
    .locator(":scope > div > div").filter({ has: page.getByText(new RegExp(`^(?:Alpha )?${name} - `)) })
    .getByRole("button", { name: "Subscribe", exact: true });
}

async function codesOpen(page: Page) {
  await friendCode(page).waitFor();
  await sheetEnd(page);
}

async function viewPlans(page: Page) {
  const tab = accountPanel(page).getByRole("tab", { name: "Billing", exact: true });
  if (await tab.getAttribute("aria-selected") !== "true") await tab.click();
  await billing(page).waitFor();
}

async function openBilling(page: Page) {
  await page.locator("button[data-settings-row='account']").click();
  await viewPlans(page);
}

async function accountSheet({ page, open }: Capture) {
  await open("Settings");
  await openBilling(page);
}

async function reopenSheet(page: Page) {
  await closeAccount(page);
  await openBilling(page);
}

async function restartBilling(capture: Capture) {
  await reopened(capture);
  await accountSheet(capture);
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

const planAction = (page: Page, name: string) => billing(page).getByRole("button", { name, exact: true });
const ownerPrompt = (page: Page) => billing(page).getByRole("region", { name: "Confirm your account", exact: true });
const planReview = (page: Page, plan: "Plus" | "Pro" = "Pro") =>
  page.getByRole("alertdialog", { name: "Switch to Alpha " + plan + "?", exact: true });
const cancelReview = (page: Page) => page.getByRole("alertdialog", { name: "Cancel your plan?", exact: true });

async function plansOpen(page: Page) {
  await billing(page).waitFor();
  await billing(page).getByRole("button", { name: /^(Cancel plan|Keep plan)$/ }).waitFor();
}

async function shotPlan({ page, shot }: Capture, label: string) {
  if (!(await page.getByRole("alertdialog").isVisible())) {
    const prompt = ownerPrompt(page);
    const target = (await prompt.isVisible()) ? prompt : billing(page).getByRole("button", { name: /^(Cancel plan|Keep plan)$/ });
    if (await target.isVisible()) await target.scrollIntoViewIfNeeded();
  }
  await shot(label);
}

async function heldPlan(page: Page) {
  for (const name of ["Switch to Pro", "Cancel plan"]) {
    const action = planAction(page, name);
    await action.waitFor();
    if (await action.isEnabled()) throw new Error(name + " must wait for the outstanding action");
  }
}

async function reopenForNewOwner(page: Page, resumed = false) {
  if (!resumed) await awayAndBack(page, 500);
  await reopenSheet(page);
  await accountPanel(page).locator("[data-screen-withheld]").getByText("second.owner@alpha.test", { exact: true }).waitFor();
  const previous = billing(page).getByText(/^(Code redeemed|Rechecking plan…|Check your plan before using another code|Couldn’t confirm this code|Check plan status|Finish payment on Stripe|Continue to Stripe|Waiting for Stripe…)$/);
  if (await previous.count() || await ownerPrompt(page).isVisible() || await page.getByRole("alertdialog").isVisible()) {
    throw new Error("The previous owner’s billing action survived a sign-in change");
  }
}

async function switchedPlanOwner(capture: Capture) {
  await newSignIn(capture);
  await reopenForNewOwner(capture.page);
  await plansOpen(capture.page);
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
  await capture.onPhone((world) => {
    if (!world.signedIn || !world.voice.signedInHere) throw new Error("The phone did not settle the emailed sign-in");
    world.voice.signedInHere();
  });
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

async function toStripe(page: Page, name: "Plus" | "Pro" = "Plus") {
  await subscription(page, name).click();
  await page.getByRole("button", { name: "Continue to Stripe" }).click();
}

/** The owner back from Stripe's page, which names the session it ends with. */
async function backFromStripe({ page, onPhone }: Capture, session: string) {
  await onPhone((phone, argument) => { if (phone.checkout) phone.checkout.returned = typeof argument === "string" ? argument : null; }, session);
  await awayAndBack(page, 500);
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
  change: "applied" | "rejected" | "unpaid" | "lost" | "reply-lost";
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
    if (says.change === "reply-lost") return route.abort("connectionreset");
    return route.fulfill({ json: command });
  });
  await page.route(cloud("subscriptions/commands"), async (route) => route.fulfill({ json: { observedAt: await now(), items: says.commands, nextCursor: null } }));
  await page.route(/\/cloud\/api\/v1\/subscriptions\/upgrade\/cmd_[0-9a-f]+\/payment/, (route) => says.invoiceDown
    ? route.fulfill(refusal(503, "provider_unavailable")) : route.fulfill({ json: { url: "https://invoice.stripe.com/i/alpha_test" } }));
  return says;
}

async function confirmOwner(page: Page) {
  const prompt = ownerPrompt(page);
  await prompt.getByRole("button", { name: "Email me a code", exact: true }).click();
  await prompt.getByLabel("Confirmation code", { exact: true }).fill("123456");
  await prompt.getByRole("button", { name: "Verify code", exact: true }).click();
}

/** A code typed and Redeem pressed in the sheet, whatever it shows, which must send Cloud nothing. */
async function unsentCode(page: Page) {
  let sent = 0;
  await page.route(cloud("subscription/redeem"), (route) => {
    sent += 1;
    return route.abort("connectionreset");
  });
  return async () => {
    const field = giftCode(page);
    await field.fill("ABCD-2345-EFGH-6789");
    const redeem = planAction(page, "Redeem");
    if (await redeem.isEnabled()) await redeem.click();
    else await field.press("Enter");
    await page.waitForTimeout(4000);
    if (sent > 0) throw new Error("the code was sent");
  };
}

const unreachable: readonly Unshown[] = [
  {
    story: 'spec/app/account/binding.md, "Story: Use Cloud AI only under the current sign-in and plan"',
    why: "An unanswered binding check produces BindUnknown in src/account/resident.vibe. The account panel in src/account/AccountPanel.tsx shows the selected language model without a separate binding status.",
  },
];

async function accountOverview({ open, page }: Capture) {
  await open("Settings");
  await page.locator("button[data-settings-row='account']").click();
  const panel = accountPanel(page);
  await panel.getByRole("tab", { name: "Overview", selected: true }).waitFor();
  return panel;
}

async function accountSection(panel: Locator, name: "AI" | "Google") {
  await panel.getByRole("tab", { name, exact: true }).click();
  const section = panel.getByRole("tabpanel", { name, exact: true });
  await section.waitFor();
  return section;
}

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

async function managePlan(capture: Capture, plan: "Plus" | "Pro" = "Plus") {
  const { page } = capture;
  await accountSheet(capture);
  await planName(page, plan).waitFor();
  await plansOpen(page);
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

const checkoutWorld = (world: Scene) => {
  world.checkout = { starts: [], confirmations: [], opened: [], returned: null, paid: false };
};

async function unknownRedeem(capture: Capture, planDown: (route: Route) => Promise<void>) {
  const { page } = capture;
  await accountSheet(capture);
  await giftCode(page).scrollIntoViewIfNeeded();
  await giftCode(page).fill("ABCD-2345-EFGH-6789");
  await page.route(cloud("billing/limits"), planDown);
  await page.getByRole("button", { name: "Redeem", exact: true }).click();
  await codesOpen(page);
}

async function openStripe(capture: Capture, plan: "Plus" | "Pro" = "Plus", label = "Stripe opened in the browser: waiting") {
  const { page } = capture;
  const says = await stripe(page);
  await accountSheet(capture);
  await toStripe(page, plan);
  await page.getByText("Waiting for Stripe").waitFor();
  await shotSheet(capture, label);
  return says;
}

async function clockedPlan(capture: Capture) {
  const { page } = capture;
  await clocked(page);
  const says = await planCloud(page, snapshot("plus_monthly", { at: await page.evaluate(() => Date.now()) }));
  await managePlan(capture);
  return says;
}

async function planChangedCheck(capture: Capture, label: string) {
  const { page } = capture;
  await planAction(page, "Switch to Pro").click();
  await page.waitForTimeout(3000);
  await plansOpen(page);
  await planStatus(page, "Refreshing plan…").waitFor();
  await shotPlan(capture, label);
}

async function openPlusReview(capture: Capture) {
  const { page } = capture;
  const says = await planCloud(page, snapshot("plus_monthly"));
  const review = planReview(page);
  await managePlan(capture);
  return { says, review };
}

async function confirmUnpaidUpgrade(capture: Capture, start = true) {
  const { page } = capture;
  if (start) await planAction(page, "Switch to Pro").click();
  await confirmOwner(page);
  await planReview(page).getByRole("button", { name: "Confirm change" }).click();
  await plansOpen(page);
  await planStatus(page, "Finish payment on Stripe").waitFor();
  await planAction(page, "Check status").click();
  await planStatus(page, "Waiting for Stripe…").waitFor({ state: "hidden" });
}

async function switchToProConfirm(capture: Capture) {
  const { page } = capture;
  const says = await planCloud(page, snapshot("plus_monthly"));
  const redeem = await unsentCode(page);
  await managePlan(capture);
  await planAction(page, "Switch to Pro").click();
  await ownerPrompt(page).getByText("Confirm it’s you", { exact: true }).waitFor();
  return { says, redeem };
}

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
        await page.getByRole("alert").filter({ hasText: "Code expired" }).waitFor();
        await shot("the fifth wrong code: the code is spent");
        await page.getByRole("button", { name: "Back" }).click();
        await page.getByRole("button", { name: "Send code" }).waitFor();
        await shot("back to choosing after the spent code");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.waitForTimeout(2500);
        await page.getByRole("button", { name: "Send code" }).waitFor();
        await shot("the same address during the wait stays on the choice");
        await later(page, 61_000);
        await page.getByRole("button", { name: "Send code" }).click();
        await page.getByLabel("Code", { exact: true }).waitFor();
        await shot("after the minute the same address receives a new code");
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
        await signInRefused(page);
        await shot("Cloud refused the sign-in: the choice, the address kept");
        await shapeSignIn(capture, { ended: "too-many-attempts" });
        await codeSent(page, "owner+2@alpha.test");
        await enterCode(page, "123456");
        await page.getByRole("alert").filter({ hasText: "Code expired" }).waitFor();
        await shot("Cloud ended the code: it is spent");
        await page.getByRole("button", { name: "Back" }).click();
        await page.getByRole("button", { name: "Send code" }).waitFor();
        await shot("Back after Cloud ended the code returns to the choice");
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
        await page.getByRole("alert").filter({ hasText: "Couldn’t check code" }).waitFor();
        await shot("the check did not reach Cloud and the owner can try again");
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
        await page.getByRole("status").filter({ hasText: "Code expired" }).waitFor();
        await shot("the right code, but the phone could not store the sign-in");
        await page.getByRole("button", { name: "Back" }).click();
        await signInShown(page);
        await shot("Back returns to choosing how to sign in");
        await page.reload();
        await signInShown(page);
        await shot("the phone still needs a sign-in after restart");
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
        const verify = page.getByRole("button", { name: "Verify", exact: true });
        const resend = page.getByRole("button", { name: "Resend", exact: true });
        await page.getByRole("button", { name: /^Resend · \d+s$/, disabled: true }).waitFor();
        await shot("code sent and Resend counts down");
        await later(page, 61_000);
        await resend.waitFor();
        await shot("another code is offered after the minute");
        await shapeSignIn(capture, { failResend: true });
        await resend.click();
        await page.getByRole("alert").filter({ hasText: "Couldn’t resend code" }).waitFor();
        if (!(await verify.isEnabled())) throw new Error("The original code should still be usable");
        await shot("the resend failed and the original code is still usable");
        await later(page, 540_000);
        await page.getByRole("alert").filter({ hasText: "Code expired" }).waitFor();
        await page.getByLabel("Code", { exact: true }).fill("123456");
        if (!(await verify.isDisabled())) throw new Error("An expired code cannot be verified");
        await shot("the original code expired and Verify is off");
        await shapeSignIn(capture, { failResend: false });
        await resend.click();
        await page.getByRole("button", { name: "Verify", disabled: false }).waitFor();
        await page.getByRole("button", { name: /^Resend · \d+s$/, disabled: true }).waitFor();
        await shot("a fresh code after expiry");
        await enterCode(page, "123456");
        await capture.home();
        await shot("signed in using the fresh code");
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
        await page.getByText("Phone code", { exact: true }).waitFor();
        await shot("a second check with a code texted to the phone");
        await later(page, 601_000);
        await page.getByRole("status").filter({ hasText: "Code expired" }).waitFor();
        await signInShown(page);
        await page.getByLabel("Code", { exact: true }).waitFor({ state: "detached" });
        if (await page.getByLabel("Email", { exact: true }).inputValue() !== "owner@alpha.test") throw new Error("The expired second check lost the email address");
        await shot("the second check expired and the owner must start again");
        await codeSent(page);
        await enterCode(page, "123456");
        await page.getByText("Phone code", { exact: true }).waitFor();
        await enterCode(page, "654321");
        await capture.home();
        await shot("signed in after a fresh code and second check");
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
        await reachAuthenticator(capture);
        await page.getByRole("button", { name: "Back" }).click();
        await page.getByRole("button", { name: "Send code" }).waitFor();
        await shot("Back from the second check: the choice, the address kept");
        await codeSent(page, "owner+2@alpha.test");
        await enterCode(page, "123456");
        await page.getByText("Authenticator").waitFor();
        for (const code of ["000001", "000002", "000003", "000004"]) {
          await enterCode(page, code);
          await page.getByText("Wrong code").waitFor();
          await page.waitForTimeout(500);
        }
        await enterCode(page, "000005");
        await signInRefused(page);
        await shot("the fifth wrong second code: back to the choice");
        await shapeSignIn(capture, { factor: "sms", failFactor: true });
        await page.getByLabel("Email", { exact: true }).fill("owner+3@alpha.test");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.getByLabel("Code", { exact: true }).waitFor();
        await enterCode(page, "123456");
        await signInRefused(page);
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
        await shot("waiting for Google sign-in in the browser");
        await press("back");
        await google.waitFor();
        await shot("the phone's Back leaves the browser step for the choice");
        await finishGoogle(capture, "cancelled");
        await google.click();
        await page.getByText("In browser").first().waitFor();
        await finishGoogle(capture, "cancelled");
        await signInRefused(page);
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
        await signInRefused(page);
        await shot("over ten minutes: the visit ended, back to the choice");
        await finishGoogle(capture);
        await awayAndBack(page, 500);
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
        await awayAndBack(page, 500);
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
        await connectionNotice(page).getByRole("status").filter({ hasText: "No internet access" }).waitFor();
        await shot("connected, but Android could not verify internet access: its notice, the ways still offered");
        await network(capture, { wifiActive: false });
        await connectionNotice(page).getByRole("status").filter({ hasText: "Using mobile data" }).waitFor();
        await shot("on mobile data: its notice, the ways still offered");
        await network(capture, { validated: false, wifiActive: false });
        await connectionNotice(page).getByRole("status").filter({ hasText: "Mobile data · No internet" }).waitFor();
        await shot("mobile data with no verified internet access");
        await answer(capture, { "ElizaSystem.openSettingsPage": { reject: "unavailable" } });
        await connectionNotice(page).getByRole("button", { name: "Open Wi-Fi settings" }).click();
        await connectionNotice(page).getByRole("alert").filter({ hasText: "Couldn’t open Wi-Fi settings." }).waitFor();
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
        const offline = connectionNotice(page).getByRole("status").filter({ hasText: "Offline · Connect Wi-Fi" });
        const lost = async () => {
          await network(capture, { online: false, validated: false });
          await offline.waitFor();
          await connectionNotice(page).getByRole("button", { name: "Open Wi-Fi settings" }).waitFor();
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
          await awayAndBack(page, 500);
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
        await page.getByRole("status").filter({ hasText: "Couldn’t send code" }).waitFor();
        await shot("a bare seven digits refused by the phone: Couldn’t send code");
        await send("call me maybe");
        await page.waitForTimeout(2500);
        await page.getByRole("status").filter({ hasText: "Couldn’t send code" }).waitFor();
        await shot("letters refused by the phone: Couldn’t send code");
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
        await reachAuthenticator(capture);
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
        const check = async () => {
          await accountSheet(capture);
          await accountPanel(page).getByText("owner@alpha.test", { exact: true }).waitFor();
          await planStatus(page, "$12.50").waitFor();
        };
        await check();
        await shot("signed in with a plan, before the restart");
        await reopened(capture);
        await shot("reopened: Home, no sign-in asked");
        await check();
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
        await planStatus(page, "$12.50").waitFor();
        await shot("online: the plan as Cloud reads it");
        await page.route(cloud("billing/limits"), (route) => route.abort("internetdisconnected"));
        await reopenSheet(page);
        await shot("the plan while the service is unreachable");
        await restartBilling(capture);
        await planStatus(page, "Unavailable").waitFor();
        await shot("the plan could not be checked after restart");
        await page.unroute(cloud("billing/limits"));
        await retryPlan(page).click();
        await planStatus(page, "$12.50").waitFor();
        await shot("back online and the plan checked again");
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
        await restartBilling(capture);
        await planName(page, "Plus").waitFor();
        await shot("online: Plus");
        await page.route(/\/cloud\//, offline);
        await page.evaluate(() => sessionStorage.setItem("alpha-capture-offline", "1"));
        await onPhone((world) => { world.settings.connectivity = { online: false, validated: false, captivePortal: false, ssid: null }; });
        await reopenSheet(page);
        await page.waitForTimeout(4000);
        await shot("the phone offline before restart");
        await restartBilling(capture);
        await planStatus(page, "Offline grace").waitFor();
        await shot("the same sign-in keeps its plan offline after restart");
        await page.unroute(/\/cloud\//, offline);
        await onPhone((world) => { world.settings.connectivity = { online: true, validated: true, captivePortal: false, ssid: "home" }; });
        await page.evaluate(() => {
          sessionStorage.removeItem("alpha-capture-offline");
          window.dispatchEvent(new Event("online"));
        });
        await planName(page, "Plus").waitFor();
        await shot("the plan is checked on reconnection with Billing still open");
        await awayAndBack(page, 500);
        await planName(page, "Plus").waitFor();
        await shot("still on the same plan after returning from another app");
      },
    },
    {
      id: "plan-states",
      title: "What my plan shows: checking, Pro with usage, payment due, credits, unavailable",
      stories: ['spec/app/account/plan.md, "Story: Know my plan"'],
      async run(capture) {
        const { page, shot } = capture;
        await clocked(page);
        let answer: BillingSnapshot | undefined = snapshot("pro_monthly", { balance: 3_250_000, allowance: { granted: 90_000_000, available: 27_400_000 } });
        const release = await held(page, "billing/limits", (route) => answer === undefined
          ? route.fulfill(refusal(503, "service_unavailable"))
          : route.fulfill({ json: { success: true, data: answer } }));
        await restartBilling(capture);
        await planStatus(page, "Checking…").waitFor();
        await shot("checking the plan");
        release();
        await planName(page, "Pro").waitFor();
        await planStatus(page, "$3.25").waitFor();
        await planStatus(page, "70%").waitFor();
        await shot("Pro, with the month's usage left");
        answer = snapshot("plus_monthly", { late: true, allowance: { granted: 25_000_000, available: 1_200_000 } });
        await page.clock.fastForward(61_000);
        await planStatus(page, "Payment due").waitFor();
        await planName(page, "Plus").waitFor();
        if (await planStatus(page, "Payment due").count() !== 1 || await planStatus(page, "Active").count()) throw new Error("Conflicting payment status");
        await shot("Plus with its payment due");
        answer = snapshot("free", { balance: 8_750_000 });
        await page.clock.fastForward(61_000);
        await planStatus(page, "$8.75").waitFor();
        await shot("no plan, paying from credits");
        answer = { ...snapshot("free", { balance: 8_750_000, allowance: { granted: 10_000_000, available: 6_100_000 } }) };
        await page.clock.fastForward(61_000);
        await billing(page).getByLabel("Allowance used").waitFor();
        await planStatus(page, "39%").waitFor();
        await shot("paying from credits, with the usage Cloud reported");
        answer = snapshot("free");
        await page.clock.fastForward(61_000);
        await planStatus(page, "No plan").waitFor();
        await planStatus(page, "$0.00").waitFor();
        await shot("no plan and no credits");
        answer = undefined;
        await page.clock.fastForward(61_000);
        await planStatus(page, "Unavailable").waitFor();
        await shot("Cloud could not say: plan unavailable");
        const denied = (route: Route) => route.fulfill({ status: 401, json: { error: { code: "credential_invalid", reason: "token_revoked" } } });
        await page.route(cloud("billing/limits"), denied);
        await retryPlan(page).click();
        await accountPanel(page).getByText("Sign-in ended").waitFor();
        await capture.onPhone((world) => {
          if (world.signedIn) throw new Error("The rejected credential is still active");
        });
        await shot("the plan check refused the sign-in");
        await page.route(cloud("user"), denied);
        await reopenSheet(page);
        await accountPanel(page).getByRole("tab", { name: "Overview" }).click();
        await accountPanel(page).getByRole("button", { name: "Sign in", exact: true }).waitFor();
        await shot("Cloud refused the sign-in and the owner can sign in again");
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
        await restartBilling(capture);
        await planName(page, "Plus").waitFor();
        await shot("Plus, with its usage");
        says = { ...says, balance: { usdMicros: 5_000_000, revision: 2 } };
        await page.clock.fastForward(62_000);
        await planStatus(page, "$5.00").waitFor();
        await shot("the new balance after one minute with Billing still open");
        says = { ...says, allowance: null };
        await page.clock.fastForward(61_000);
        await billing(page).getByLabel("Allowance used").waitFor({ state: "detached" });
        await shot("the plan no longer has a usage allowance");
        says = await ending(180_000);
        await page.clock.fastForward(61_000);
        await billing(page).getByLabel("Allowance used").waitFor();
        await shot("the plan renewed before its original deadline");
        await page.clock.fastForward(61_000);
        await planName(page, "Plus").waitFor();
        await shot("Plus is still active past the first deadline");
        says = undefined;
        await page.clock.fastForward(62_000);
        await planStatus(page, "Unavailable").waitFor();
        await shot("the renewed plan expired and Cloud cannot verify another");
        await page.context().setOffline(true);
        await shot("the phone went offline during a failed plan check");
        says = await ending(86_400_000);
        await page.context().setOffline(false);
        await planName(page, "Plus").waitFor();
        await shot("reconnecting checked the plan without closing Billing");
      },
    },
    {
      id: "panel-sign-out",
      title: "Keep a sign-in, then confirm removal of the reviewed sign-in",
      stories: ['spec/app/account/session.md, "Story: Sign out"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const panel = await accountOverview(capture);
        const signOut = panel.getByRole("button", { name: "Sign out", exact: true });
        const review = page.getByRole("alertdialog", { name: "Sign out of Alpha Cloud?" });
        await signOut.click();
        await review.waitFor();
        await shot("Check what signing out removes");
        await review.getByRole("button", { name: "Keep signed in" }).click();
        await signOut.waitFor();
        await onPhone((world) => { if (!world.signedIn) throw new Error("Cancelling removed the sign-in"); });
        await shot("The same account stays signed in");
        await signOut.click();
        await review.getByRole("button", { name: "Confirm sign out" }).click();
        await page.waitForFunction(() => !(globalThis as unknown as { alphaCapture: { world: PhoneWorld } }).alphaCapture.world.signedIn);
        await signOut.waitFor({ state: "hidden" });
        await panel.getByRole("button", { name: "Sign in", exact: true }).waitFor();
        await onPhone((world) => {
          if (world.signedIn || world.mailLease.held) throw new Error("Sign-out left the prior account or its mail lease active");
        });
        await shot("The phone confirmed sign-out");
      },
    },
    {
      id: "panel-renew",
      title: "Review an expiring sign-in and return without renewing",
      stories: ['spec/app/account/session.md, "Story: Renew my sign-in"'],
      phone(world) {
        const keyExpiresAt = Date.now() + 3_600_000;
        world.voice.startupSignIn = {
          status: ({ environment }) => Promise.resolve({
            environment, methodsKnown: true, email: true, sms: false, google: false, googleMode: "browser",
            account: { signedIn: true, userId: world.voice.userId, organizationId: world.voice.organizationId,
              credentialId: world.voice.credentialId, keyExpiresAt },
          }),
        };
      },
      async run(capture) {
        const panel = await accountOverview(capture);
        const renew = panel.getByRole("button", { name: "Renew sign-in" });
        await panel.getByText("Sign-in expires soon", { exact: true }).waitFor();
        await capture.shot("The current sign-in expires soon");
        await renew.click();
        await panel.getByText("Sign in to Alpha Cloud", { exact: true }).waitFor();
        await capture.shot("Renewal asks the owner to sign in");
        await panel.getByRole("button", { name: "Back", exact: true }).click();
        await renew.waitFor();
        await capture.onPhone((world) => { if (!world.signedIn) throw new Error("Cancelling renewal signed out"); });
        await capture.shot("Backing out keeps the original sign-in");
      },
    },
    {
      id: "panel-provider",
      title: "Inspect the language model and reject an unverified provider change",
      stories: [
        'spec/app/account/provider.md, "Story: See where my requests go"',
        'spec/app/account/provider.md, "Story: Use my own key"',
      ],
      async run(capture) {
        const ai = await accountSection(await accountOverview(capture), "AI");
        const language = ai.locator("[data-alpha-llm-selector]");
        const personal = language.getByRole("button", { name: "Own API Key" });
        await personal.waitFor();
        await capture.shot("The selected model and available providers");
        await personal.click();
        const key = ai.getByLabel("Cerebras API key", { exact: true });
        await key.scrollIntoViewIfNeeded();
        const check = ai.getByRole("button", { name: "Check key", exact: true });
        if (await check.isEnabled()) throw new Error("An empty key can be checked");
        await capture.shot("An empty key cannot be checked");
        await key.fill("fixture-without-a-provider-key");
        await check.click();
        const problem = ai.getByText("Couldn’t verify key", { exact: true });
        await problem.scrollIntoViewIfNeeded();
        if (await personal.getAttribute("aria-pressed") === "true" || await key.inputValue()) throw new Error("An unchecked key was selected or kept in the form");
        await capture.shot("The phone could not verify the key and the provider stayed unchanged");
      },
    },
    {
      id: "panel-google",
      title: "Inspect and disconnect a Google account only after owner confirmation",
      stories: [
        'spec/app/account/google.md, "Story: See my Google accounts"',
        'spec/app/account/google.md, "Story: Connect a Google account"',
        'spec/app/account/google.md, "Story: Disconnect a Google account"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        let removed = false;
        let attempted = false;
        await page.route(cloud("eliza/google/accounts"), (route) => route.fulfill({ json: removed ? [] : [{
          connected: true, identity: { email: "work@northpoint.example" }, connectionId: "capture-work",
          linkedAt: "2026-01-01T00:00:00Z", grantedCapabilities: ["google.gmail.triage", "google.gmail.send"],
        }] }));
        await page.route(cloud("eliza/google/connect/initiate"), (route) => {
          attempted = true;
          return route.fulfill({ json: { authUrl: "invalid-consent-target" } });
        });
        await page.route(cloud("eliza/google/disconnect"), (route) => {
          removed = (route.request().postDataJSON() as { grantId?: string }).grantId === "capture-work";
          return route.fulfill({ json: { ok: removed } });
        });
        await reopened(capture);
        const google = await accountSection(await accountOverview(capture), "Google");
        const account = google.getByText("work@northpoint.example", { exact: true });
        const disconnect = google.getByRole("button", { name: "Disconnect", exact: true });
        const review = page.getByRole("alertdialog", { name: "Disconnect Google account?" });
        await account.waitFor();
        await google.getByText("Read · Send", { exact: true }).waitFor();
        await shot("Cloud reports the linked account and its permissions");
        await google.getByRole("button", { name: "Connect Google", exact: true }).click();
        await google.getByText("Couldn’t connect Google", { exact: true }).waitFor();
        if (!attempted) throw new Error("The failed consent visit did not reach Cloud");
        await shot("An invalid consent destination leaves the existing account in place");
        await disconnect.click();
        await review.getByText(/work@northpoint[.]example/).waitFor();
        await shot("The review identifies the Google account");
        await review.getByRole("button", { name: "Keep connected" }).click();
        await account.waitFor();
        if (removed) throw new Error("Cancelling removed the Google account");
        await disconnect.click();
        await review.getByRole("button", { name: "Confirm disconnect" }).click();
        await google.getByText("Google disconnected", { exact: true }).waitFor();
        await google.getByText("No Google accounts", { exact: true }).waitFor();
        if (!removed || await account.count()) throw new Error("Google disconnect disagrees with Cloud");
        await shot("A fresh Cloud list confirms disconnection");
      },
    },
    {
      id: "panel-cloud-review",
      title: "Review the Cloud destination, wait for the agent and reopen the saved choice",
      stories: [
        'spec/app/account/provider.md, "Story: Choose Cloud or my key"',
        'spec/app/account/provider.md, "Story: See where my requests go"',
        'spec/app/account/provider.md, "Story: Restart or erase"',
        'spec/app/account/index.md, "Story: Change what the agent runs on"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const ai = await accountSection(await accountOverview(capture), "AI");
        const cloudButton = ai.locator("[data-alpha-llm-selector]").getByRole("button", { name: "Alpha Cloud", exact: true });
        const review = page.getByRole("alertdialog", { name: "Switch to Alpha Cloud?" });
        await cloudButton.click();
        await review.getByText("Alpha Cloud receives your message, conversation and the context you allow.").waitFor();
        await shot("The destination and shared context before confirmation");
        await review.getByRole("button", { name: "Cancel", exact: true }).click();
        await cloudButton.click();
        await answer(capture, { "ElizaAgent.stop": "held" });
        try {
          await review.getByRole("button", { name: "Confirm", exact: true }).click();
          await ai.getByText("Applying provider change…", { exact: true }).scrollIntoViewIfNeeded();
          await shot("The change waits for the agent to stop");
        } finally {
          await answer(capture, { "ElizaAgent.stop": "usual" });
        }
        const selected = cloudButton.and(page.locator('button[aria-pressed="true"]:disabled'));
        await selected.waitFor();
        await shot("Alpha Cloud is selected");
        await reopened(capture);
        await accountSection(await accountOverview(capture), "AI");
        await selected.waitFor();
        await shot("The saved Cloud selection after Alpha reopens");
      },
    },
    {
      id: "panel-google-switch",
      title: "Keep Google grants and write access with their owner across reopen and account change",
      stories: [
        'spec/app/account/google.md, "Story: Keep Google to its sign-in"',
        'spec/app/account/access.md, "Story: Decide what the agent may change in Google"',
        'spec/app/account/access.md, "Story: Keep the switches to their sign-in, across a restart and an erase"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        let first = true;
        await page.route(cloud("eliza/google/accounts"), (route) => route.fulfill({ json: [{
          connected: true, identity: { email: first ? "first@northpoint.example" : "next@northpoint.example" },
          connectionId: first ? "first-grant" : "next-grant", linkedAt: "2026-01-01T00:00:00Z",
          grantedCapabilities: ["google.gmail.triage", "google.gmail.manage"],
        }] }));
        await reopened(capture);
        const google = await accountSection(await accountOverview(capture), "Google");
        const mail = (checked: boolean) => google.locator('#account-google-access-mail:enabled[aria-checked="' + String(checked) + '"]');
        const firstAccount = google.getByText("first@northpoint.example", { exact: true });
        await firstAccount.waitFor();
        await mail(false).click();
        await mail(true).waitFor();
        await onPhone((world) => {
          const saved = world.settings.consents.at(-1);
          if (!saved?.gmailChanges || saved.calendarEdits || saved.driveChanges) throw new Error("The phone did not enable only Gmail");
        });
        await shot("Only the reviewed Gmail switch is on");
        await reopened(capture);
        await accountSection(await accountOverview(capture), "Google");
        await mail(true).scrollIntoViewIfNeeded();
        await shot("The same owner sees the saved switch after Alpha reopens");
        first = false;
        await newSignIn(capture);
        await reopenForNewOwner(page);
        await accountSection(accountPanel(page), "Google");
        await google.getByText("next@northpoint.example", { exact: true }).waitFor();
        await mail(false).scrollIntoViewIfNeeded();
        if (await firstAccount.count()) throw new Error("The former owner’s Google account was kept");
        await onPhone((world) => {
          const saved = world.settings.consents.at(-1);
          if (!saved || saved.gmailChanges || saved.calendarEdits || saved.driveChanges) throw new Error("The new sign-in inherited a permission");
        });
        await shot("A different owner has different Google accounts and no write access");
      },
    },
    {
      id: "panel-start-agent",
      title: "Start Alpha after the phone refused a launch without a credential",
      stories: [
        'spec/app/account/index.md, "Story: Have the agent running"',
        'spec/app/account/index.md, "Story: Come back after a failure"',
      ],
      phone: (world) => { world.platform.agentCredentialMissing = true; },
      async run(capture) {
        const panel = await accountOverview(capture);
        const start = panel.getByRole("button", { name: "Start agent", exact: true });
        await start.scrollIntoViewIfNeeded();
        if (await start.getAttribute("data-screen-observe-only") === null) throw new Error("Owner start is exposed to screen control");
        await capture.shot("The failed start needs the owner");
        await capture.onPhone((world) => { delete world.platform.agentCredentialMissing; });
        await start.click();
        await panel.getByText("Alpha assistant", { exact: true }).waitFor({ state: "hidden" });
        await capture.shot("The owner restarted Alpha and the recovery card closed");
      },
    },
    {
      id: "panel-records",
      title: "Approve only the reading on the Account recovery card",
      stories: ['spec/app/account/records.md, "Story: Restart after a failure that kept records"'],
      phone: (world) => { world.settings.recovery = { retained: 3, archived: 3, starts: 0, tokens: [] }; },
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Settings");
        await page.locator("button[data-settings-row='account']").click();
        const review = page.getByRole("alertdialog", { name: "Archive kept records?" });
        const count = review.getByText("3 records kept. Archive and restart.", { exact: true });
        await count.waitFor();
        await shot("Only the count from the current reading is offered");
        await review.getByRole("button", { name: "Close review" }).click();
        await accountPanel(page).getByRole("button", { name: "Review kept records" }).click();
        await count.waitFor();
        await capture.onPhone((world) => { if (world.settings.recovery?.tokens.length) throw new Error("Closing the review archived records"); });
        await answer(capture, { "ElizaAgent.reviewRecovery": { reject: "stale" } });
        await review.getByRole("button", { name: "Archive and restart" }).click();
        await review.waitFor({ state: "hidden" });
        await accountPanel(page).getByText("Alpha assistant", { exact: true }).waitFor({ state: "hidden" });
        await page.waitForFunction(() => ((globalThis as unknown as { alphaCapture: { world: PhoneWorld } }).alphaCapture.world.settings.recovery?.starts ?? 0) > 0);
        await capture.onPhone((world) => {
          const recovery = world.settings.recovery;
          if (!recovery || recovery.tokens.length !== 1 || recovery.starts !== 1) throw new Error("Expected one archive and one restart");
        });
        await shot("The reviewed archive completed and Alpha restarted");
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
        await accountPanel(page).getByRole("tab", { name: "Overview", selected: true }).waitFor();
        await shot("the account overview");
        await viewPlans(page);
        await planStatus(page, "$12.50").waitFor();
        await shot("balance and plan");
        await billing(page).getByRole("region", { name: "Plans" }).waitFor();
        await shot("the plans Cloud offers");
        await giftCode(page).scrollIntoViewIfNeeded();
        await shot("gift and referral codes");
        await closeAccount(page);
        await page.locator("button[data-settings-row='account']").waitFor();
        await shot("back in Settings");
      },
    },
    {
      id: "plans-unavailable",
      title: "Plans while Cloud reads them, and when it cannot",
      world: checkoutWorld,
      stories: ['spec/app/account/billing.md, "Story: Pay in the browser"'],
      async run(capture) {
        const { page, shot } = capture;
        const release = await held(page, "subscriptions/plans", (route) => route.abort("internetdisconnected"));
        await accountSheet(capture);
        await planStatus(page, "No plan").waitFor();
        await page.getByLabel("Reading plans").waitFor();
        await sheetEnd(page);
        await shot("reading the plans");
        release();
        await billing(page).getByRole("button", { name: "Retry plans" }).waitFor();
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
        await codesOpen(page);
        await shot("referrals on the Billing tab");
        await page.getByText("3FA91C07BE").waitFor();
        await sheetEnd(page);
        await shot("my own referral code");
        for (const [code, expected] of [
          ["81D4E6A20F", "Referral applied"], ["5B07C9F31A", "Referral already applied"],
          ["00000FFFFF", "Invalid referral code"], ["C2E8407D96", "Couldn’t confirm this code"],
        ] as const) {
          await friendCode(page).fill(code);
          await page.getByRole("button", { name: "Apply referral" }).click();
          const result = billing(page).getByText(expected, { exact: true });
          await result.scrollIntoViewIfNeeded();
          await shot(expected);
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
        await billing(page).getByLabel("Loading referral").waitFor();
        await shotSheet(capture, "my own referral being read");
        release();
        await page.getByText("Referral unavailable").waitFor();
        await shotSheet(capture, "my own referral unavailable");
        await page.route(cloud("referrals/apply"), (route) => route.fulfill(refusal(409, "billing_state_conflict")));
        await friendCode(page).fill("81D4E6A20F");
        await page.getByRole("button", { name: "Apply referral" }).click();
        await page.getByText("Couldn’t apply referral").waitFor();
        await shotSheet(capture, "the referral could not be applied");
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
        await giftCode(page).scrollIntoViewIfNeeded();
        await giftCode(page).fill("ABCD-2345-EFGH-6788");
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await billing(page).getByText("Couldn’t redeem code").waitFor();
        await shot("a code Cloud refuses");
        await giftCode(page).fill("ABCD-2345-EFGH-6789");
        await shot("a code typed");
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await codesOpen(page);
        await page.getByText("Code redeemed").waitFor();
        await shot("code redeemed");
        await page.mouse.wheel(0, -1200);
        await planName(page, "Plus").waitFor();
        if (capture.world.redemption?.calls.length !== 1) throw new Error("Expected exactly one accepted redemption");
        await shot("the plan the code gave");
        await newSignIn(capture);
        await page.route(cloud("billing/limits"), (route) => route.fulfill({ json: { success: true, data: snapshot("free") } }));
        await reopenForNewOwner(page);
        await planStatus(page, "No plan").waitFor();
        await giftCode(page).scrollIntoViewIfNeeded();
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
        let attempts = 0;
        await page.route(cloud("subscription/redeem"), (route) => {
          attempts += 1;
          return route.abort("connectionreset");
        });
        await unknownRedeem(capture, planDown);
        await planStatus(page, "Check your plan before using another code").waitFor();
        await shot("the connection dropped after sending the code");
        await restartBilling(capture);
        await planStatus(page, "Unavailable").waitFor();
        const code = giftCode(page);
        if (await code.isVisible() && await planAction(page, "Redeem").isEnabled()) throw new Error("Redemption resumed before verifying the plan");
        await shot("the plan check is still unavailable after restart");
        await page.unroute(cloud("billing/limits"), planDown);
        await retryPlan(page).click();
        await code.fill("abcd2345efgh6789");
        await billing(page).locator("input[aria-invalid=true]").and(code).waitFor();
        await billing(page).getByRole("button", { name: "Redeem", exact: true, disabled: true }).waitFor();
        await code.press("Enter");
        await shot("the original code cannot be submitted twice");
        await code.fill("ABCD-2345-EFGH-6790");
        await billing(page).getByRole("button", { name: "Redeem", exact: true, disabled: false }).waitFor();
        if (attempts !== 1) throw new Error("An uncertain redemption was repeated");
        await shot("a different code can be submitted after verification");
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
        await giftCode(page).scrollIntoViewIfNeeded();
        await giftCode(page).fill("ABCD-2345-EFGH-6789");
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await billing(page).locator('button[data-quint="redeem"][aria-busy="true"]').waitFor();
        await shotSheet(capture, "the code being redeemed");
        await page.route(cloud("billing/limits"), planDown);
        await reopened(capture);
        await accountSheet(capture);
        await codesOpen(page);
        await shotSheet(capture, "after the restart: its answer was lost, codes held until the plan is checked");
        await page.unroute(cloud("billing/limits"), planDown);
        await newSignIn(capture);
        await reopenForNewOwner(page);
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
        await unknownRedeem(capture, planDown);
        await billing(page).getByText("Check your plan before using another code").waitFor();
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
        await giftCode(page).fill("ABCD-2345-EFGH-6789");
        await page.getByRole("button", { name: "Redeem", exact: true }).click();
        await codesOpen(page);
        await page.getByText("Code redeemed").waitFor();
        if (capture.world.redemption?.calls.length !== 1) throw new Error("Expected one redemption after erasure");
        await shotSheet(capture, "the code forgotten by the erase can be sent again");
      },
    },
    {
      id: "checkout",
      title: "Subscribe to a plan in the browser and come back",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: [
        'spec/app/account/billing.md, "Story: Pay in the browser"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
        'spec/app/account/plan.md, "Story: Keep my plan up to date"',
        'spec/app/account/plan.md, "Story: Know my plan"',
        'spec/app/account/plan.md, "Story: Be told on Home when AI is off"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        const dismiss = page.getByRole("button", { name: "Dismiss plan notice" }).and(page.locator('[data-quint="dismissHomeNotice"]'));
        await page.getByText("Cloud AI is off. Choose a plan in Account.").waitFor();
        await shot("Home explains why Cloud AI is off");
        await dismiss.click();
        await dismiss.waitFor({ state: "hidden" });
        await shot("Home after dismissing the plan notice");
        await accountSheet(capture);
        await planStatus(page, "No plan").waitFor();
        await planStatus(page, "$0.00").waitFor();
        const checkout = world.checkout;
        if (!checkout) throw new Error("No test checkout");
        await shot("no plan and no balance");
        await viewPlans(page);
        await subscription(page, "Plus").click();
        await planStatus(page, "Plus · $30.00/month").waitFor();
        await sheetEnd(page);
        await shot("reviewing Plus before paying");
        await page.getByRole("button", { name: "Not now" }).click();
        await subscription(page, "Plus").click();
        await planStatus(page, "Plus · $30.00/month").waitFor();
        if (checkout.starts.at(0) !== undefined) throw new Error("Reviewing the offer started checkout");
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await billing(page).getByText(/Waiting for Stripe/).waitFor();
        await sheetEnd(page);
        await shot("Stripe opened in the browser: waiting");
        checkout.paid = true;
        await backFromStripe(capture, checkoutSession);
        await billing(page).getByText("Plan active").waitFor();
        await sheetEnd(page);
        await shot("back from Stripe: payment confirmed");
        await planName(page, "Plus").waitFor();
        await page.mouse.wheel(0, -1200);
        await page.waitForTimeout(500);
        await shot("the plan is now Plus");
        await backFromStripe(capture, checkoutSession);
        const [started] = checkout.starts;
        if (checkout.starts.length !== 1 || started?.planKey !== "plus_monthly" || started.presentation !== "mobile"
          || checkout.confirmations.length !== 1 || checkout.confirmations[0] !== checkoutSession) throw new Error("Expected one Plus checkout and one confirmation");
        await planName(page, "Plus").waitFor();
        await sheetEnd(page);
        await shot("the same return again: not taken twice, the plan as it was");
      },
    },
    {
      id: "checkout-pro-unconfirmed",
      title: "A Pro checkout whose payment Cloud cannot confirm, then one that expired",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: ['spec/app/account/billing.md, "Story: Pay in the browser"'],
      async run(capture) {
        const { page, shot } = capture;
        const says = await stripe(page);
        await accountSheet(capture);
        await viewPlans(page);
        await subscription(page, "Pro").click();
        await sheetEnd(page);
        await shot("reviewing Pro before paying");
        const start = latch();
        says.startHeld = start.held;
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.getByText("Opening Stripe").waitFor();
        if (await page.getByRole("button", { name: /^(Check status|Check payment status)$/ }).count()) {
          throw new Error("Checkout controls appeared before Stripe supplied a session");
        }
        await shotSheet(capture, "Stripe's page being opened for Pro");
        start.open();
        await page.getByText("Waiting for Stripe").waitFor();
        await shotSheet(capture, "Stripe opened for Pro: waiting");
        says.answer = "lost";
        says.planDown = true;
        await billing(page).getByRole("button", { name: "Check status" }).click();
        await billing(page).getByText("Rechecking plan…").waitFor();
        await retryPlan(page).waitFor();
        await shotSheet(capture, "payment status unconfirmed and the plan unavailable");
        if (await giftCode(page).isVisible()) throw new Error("Redemption offered without a verified plan");
        await shotSheet(capture, "redemption unavailable while payment is unknown");
        says.planDown = false;
        await retryPlan(page).click();
        await page.getByText("Payment status unconfirmed").waitFor();
        await shotSheet(capture, "the plan checked and the original payment available to check again");
        says.answer = "expired";
        await page.getByRole("button", { name: "Check payment status" }).click();
        await page.getByText("Checkout expired").waitFor();
        await shotSheet(capture, "checked again: the checkout expired");
        await billing(page).getByRole("button", { name: "Check status", exact: true }).waitFor({ state: "detached" });
        await reopenSheet(page);
        await page.waitForTimeout(2500);
        await viewPlans(page);
        await subscription(page, "Pro").waitFor();
        await shotSheet(capture, "stopped waiting: Subscribe offered again");
      },
    },
    {
      id: "checkout-not-opened",
      title: "A checkout Cloud refuses to open, and one it may have opened",
      world: checkoutWorld,
      phone: checkoutWorld,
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
        await subscription(page, "Plus").click();
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.getByText("Payment status unconfirmed").waitFor();
        await shotSheet(capture, "Cloud may have opened it: Payment status unconfirmed");
        await page.waitForTimeout(1000);
        await viewPlans(page);
        await billing(page).getByRole("region", { name: "Plans" }).waitFor();
        if (await subscription(page, "Plus").isEnabled()) throw new Error("The unconfirmed checkout still owns the purchase");
        await shotSheet(capture, "the payment is still reserved");
        await page.clock.fastForward(24 * 3_600_000 + 60_000);
        await page.waitForTimeout(3000);
        await reopenSheet(page);
        await page.waitForTimeout(3000);
        await shotSheet(capture, "past its day: Checkout expired");
        await viewPlans(page);
        await subscription(page, "Plus").waitFor();
        await shotSheet(capture, "past its day: Subscribe offered again");
      },
    },
    {
      id: "checkout-resumed",
      title: "Back in Alpha while Stripe's page is still open, until Alpha stops waiting",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: [
        'spec/app/account/billing.md, "Story: Pay in the browser"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
      ],
      async run(capture) {
        const { page } = capture;
        await clocked(page);
        const says = await openStripe(capture, "Plus");
        const asked = latch();
        says.answerHeld = asked.held;
        const confirmations: string[] = [];
        page.on("request", (request) => {
          if (cloud("subscriptions/checkout/confirm").test(request.url())) {
            const { sessionId } = request.postDataJSON() as { sessionId: string };
            confirmations.push(sessionId);
          }
        });
        const expectChecks = (count: number, step: string) => {
          if (confirmations.length !== count || confirmations.some((session) => session !== says.session)) {
            throw new Error(`${step}: expected ${count} checks of the original checkout, saw ${confirmations.length}`);
          }
        };
        await awayAndBack(page, 500);
        await page.waitForTimeout(2500);
        await shotSheet(capture, "back with Stripe's page open: the payment being confirmed");
        asked.open();
        await billing(page).getByText("Not yet paid").waitFor();
        await shotSheet(capture, "not paid yet, Stripe's page still open: Check status");
        await awayAndBack(page, 500);
        await page.waitForTimeout(2500);
        expectChecks(1, "Returning to the same visit twice");
        await shotSheet(capture, "back again: nothing asked twice for the same visit");
        await page.clock.fastForward(31 * 60_000);
        await page.waitForTimeout(3000);
        const check = planAction(page, "Check payment status");
        await check.waitFor();
        // spec/app/account/billing.md, "Coming back from the browser, giving up on it, or waiting too long for it, confirms a checkout of this sign-in with Cloud and checks the plan; the return itself changes nothing"
        expectChecks(2, "Timing out the visit");
        await shotSheet(capture, "over half an hour: no longer waiting, Check payment status");
        says.answer = "completed";
        says.plan = "plus_monthly";
        await backFromStripe(capture, says.session);
        await check.waitFor();
        expectChecks(2, "Ignoring a late return");
        await shotSheet(capture, "the return after Alpha stopped waiting is not taken");
        await check.click();
        await billing(page).getByText("Plan active").waitFor();
        await planName(page, "Plus").waitFor();
        expectChecks(3, "Checking payment manually");
        await shotSheet(capture, "checked by the owner: Payment confirmed");
      },
    },
    {
      id: "checkout-two-visits",
      title: "A second visit to Stripe, and the return of the first",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: ['spec/app/account/outside.md, "Story: Visit the browser and come back"'],
      async run(capture) {
        const { page } = capture;
        const says = await stripe(page, { answer: "expired" });
        await accountSheet(capture);
        await toStripe(page);
        await page.getByText("Waiting for Stripe").waitFor();
        await shotSheet(capture, "the first visit: waiting for Stripe");
        await billing(page).getByRole("button", { name: "Check status", exact: true }).click();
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
        await billing(page).getByText("Plan active").waitFor();
        await shotSheet(capture, "the second visit's own return is taken: Payment confirmed");
      },
    },
    {
      id: "checkout-restart-lost-answer",
      title: "Alpha restarts with a payment's confirmation unanswered",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: ['spec/app/account/billing.md, "Story: Keep billing to its sign-in"'],
      async run(capture) {
        const { page } = capture;
        const says = await stripe(page);
        await accountSheet(capture);
        await toStripe(page);
        await page.getByText("Waiting for Stripe").waitFor();
        const never = latch();
        says.answerHeld = never.held;
        await billing(page).getByRole("button", { name: "Check status", exact: true }).click();
        await page.waitForTimeout(1500);
        await shotSheet(capture, "the confirmation is out, not answered");
        says.planDown = true;
        await reopened(capture);
        await accountSheet(capture);
        await retryPlan(page).waitFor();
        if (await subscription(page, "Plus").isVisible() || await giftCode(page).isVisible()) {
          throw new Error("An unchecked account offered another purchase or redemption");
        }
        await shotSheet(capture, "after the restart while the plan remains unconfirmed");
        says.planDown = false;
        await awayAndBack(page, 500);
        await planStatus(page, "No plan").waitFor();
        await subscription(page, "Plus").waitFor();
        await shotSheet(capture, "the plan checked after returning to Alpha");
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
        let confirmations = 0;
        const confirmation = cloud("subscriptions/checkout/confirm");
        page.on("request", (request) => { if (confirmation.test(request.url())) confirmations += 1; });
        await erased(capture);
        await signInShown(page);
        await shot("Android erased the phone: sign-in");
        await signIn(capture);
        await onPhone((phone, session) => { phone.checkout = { starts: [], confirmations: [], opened: [], returned: typeof session === "string" ? session : null, paid: false }; }, "cs_test_alphafirst");
        await accountSheet(capture);
        await planStatus(page, "No plan").waitFor();
        await viewPlans(page);
        await subscription(page, "Plus").waitFor();
        await shotSheet(capture, "signed in again: nothing waits, Subscribe offered");
        await awayAndBack(page, 500);
        await page.waitForTimeout(2500);
        await subscription(page, "Plus").waitFor();
        if (confirmations > 0 || await planAction(page, "Check payment status").isVisible()) {
          throw new Error("An erased checkout was confirmed or offered again");
        }
        await shotSheet(capture, "Stripe's return after the erase is refused");
      },
    },
    {
      id: "checkout-day-old",
      title: "A checkout left open for more than a day is dropped",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: [
        'spec/app/account/billing.md, "Story: Pay in the browser"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
      ],
      async run(capture) {
        const { page } = capture;
        await clocked(page);
        const says = await openStripe(capture);
        await page.clock.fastForward(29 * 60_000);
        await page.waitForTimeout(2500);
        await shotSheet(capture, "just under half an hour: still waiting");
        await page.clock.fastForward(2 * 60_000);
        await billing(page).getByText("Not yet paid").waitFor();
        await shotSheet(capture, "over half an hour: the visit given up, the payment can still be checked");
        await page.clock.fastForward(24 * 3_600_000);
        await page.getByText("Checkout expired").waitFor();
        await shotSheet(capture, "a day on: the checkout dropped, Checkout expired");
        await reopenSheet(page);
        await page.waitForTimeout(2500);
        await viewPlans(page);
        await subscription(page, "Plus").waitFor();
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
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: [
        'spec/app/account/outside.md, "Story: Stop waiting for an answer"',
        'spec/app/account/billing.md, "Story: Pay in the browser"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await accountSheet(capture);
        await viewPlans(page);
        await subscription(page, "Pro").click();
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await billing(page).getByRole("button", { name: "Check status", exact: true }).waitFor();
        await sheetEnd(page);
        await shot("waiting for Stripe, Stop waiting offered");
        await billing(page).getByRole("button", { name: "Check status", exact: true }).click();
        await page.waitForTimeout(1500);
        await sheetEnd(page);
        await shot("stopped waiting: payment not yet confirmed");
        await onPhone((phone, session) => { if (phone.checkout) phone.checkout.returned = typeof session === "string" ? session : null; }, checkoutSession);
        await awayAndBack(page, 500);
        await page.waitForTimeout(2500);
        await sheetEnd(page);
        await shot("Stripe's return after Stop waiting changes nothing");
      },
    },
    {
      id: "checkout-restart",
      title: "Alpha restarts while Stripe is open",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: [
        'spec/app/account/billing.md, "Story: Keep billing to its sign-in"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
      ],
      async run(capture) {
        const { page } = capture;
        const says = await openStripe(capture);
        await reopened(capture);
        await accountSheet(capture);
        await planStatus(page, "No plan").waitFor();
        await giftCode(page).scrollIntoViewIfNeeded();
        await shotSheet(capture, "after the restart: the wait is gone, codes off until the visit's return");
        says.answer = "completed";
        says.plan = "plus_monthly";
        await backFromStripe(capture, says.session);
        await planName(page, "Plus").waitFor();
        await codesOpen(page);
        await shotSheet(capture, "the return after the restart: the plan checked, codes open again");
        await backFromStripe(capture, says.session);
        await shotSheet(capture, "the same return again: nothing more");
      },
    },
    {
      id: "checkout-plan-changed",
      title: "Continue to Stripe after credits reached the account since the review",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: ['spec/app/account/billing.md, "Story: Pay in the browser"'],
      async run(capture) {
        const { page } = capture;
        const says = await stripe(page);
        const reread = latch();
        await accountSheet(capture);
        await viewPlans(page);
        await subscription(page, "Plus").click();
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
        await billing(page).getByRole("region", { name: "Plans" }).waitFor();
        await shotSheet(capture, "the plans read again: no visit opened, nothing said");
      },
    },
    {
      id: "checkout-no-browser",
      title: "Cloud opened the checkout, but no browser could open Stripe's page",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: ['spec/app/account/billing.md, "Story: Pay in the browser"'],
      async run(capture) {
        const { page } = capture;
        await stripe(page);
        await accountSheet(capture);
        await answer(capture, { "ElizaCloud.openExternal": { reject: "no-browser" } });
        await toStripe(page);
        await billing(page).getByText("Could not open Stripe billing. Try again.").waitFor();
        await billing(page).getByRole("button", { name: "Check payment status" }).waitFor();
        await shotSheet(capture, "the browser failed and the existing checkout can be checked");
      },
    },
    {
      id: "checkout-new-sign-in",
      title: "A review made under another sign-in is dropped",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: ['spec/app/account/billing.md, "Story: Keep billing to its sign-in"'],
      async run(capture) {
        const { page, shot } = capture;
        await accountSheet(capture);
        await viewPlans(page);
        await subscription(page, "Plus").click();
        await sheetEnd(page);
        await shot("reviewing Plus");
        await newSignIn(capture);
        await page.getByRole("button", { name: "Continue to Stripe" }).click();
        await planAction(page, "Continue to Stripe").waitFor({ state: "hidden" });
        if (capture.world.checkout?.starts.length !== 0) throw new Error("The prior owner's review opened a checkout");
        await subscription(page, "Plus").waitFor();
        await sheetEnd(page);
        await capture.onPhone((phone) => {
          if (phone.checkout?.opened.length !== 0) throw new Error("Started checkout for a stale review");
        });
        await shot("the sign-in changed: nothing opened, review again");
        await reopenForNewOwner(page);
        await shot("the sheet names the new sign-in");
      },
    },
    {
      id: "checkout-waiting-new-sign-in",
      title: "Waiting for Stripe when the sign-in changes",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: [
        'spec/app/account/billing.md, "Story: Keep billing to its sign-in"',
        'spec/app/account/outside.md, "Story: Visit the browser and come back"',
      ],
      async run(capture) {
        const { page } = capture;
        const says = await openStripe(capture, "Plus", "the first owner waits for Stripe");
        await newSignIn(capture);
        says.answer = "completed";
        await backFromStripe(capture, says.session);
        await reopenForNewOwner(page, true);
        await planStatus(page, "No plan").waitFor();
        await viewPlans(page);
        await subscription(page, "Plus").waitFor();
        await shotSheet(capture, "the new owner: the return refused, nothing waits, Subscribe offered");
      },
    },
    {
      id: "cancel-plan",
      title: "Cancel my plan, confirm it is me, and try to keep it after all",
      phone: confirmsByCode,
      stories: [
        'spec/app/account/change.md, "Story: Change or cancel my plan"',
        'spec/app/account/plan.md, "Story: Know my plan"',
      ],
      async run(capture) {
        const { page } = capture;
        const says = await planCloud(page, snapshot("plus_monthly"));
        says.change = "reply-lost";
        await managePlan(capture);
        await shotPlan(capture, "Current plan with switch and cancel controls");
        await planAction(page, "Cancel plan").click();
        await cancelReview(page).waitFor();
        await shotPlan(capture, "reviewing the cancellation: the plan stays until its end");
        await cancelReview(page).getByRole("button", { name: "Keep plan", exact: true }).click();
        await cancelReview(page).waitFor({ state: "hidden" });
        await shotPlan(capture, "Keep plan leaves the subscription unchanged");
        await planAction(page, "Cancel plan").click();
        await cancelReview(page).getByRole("button", { name: "Confirm cancellation", exact: true }).click();
        await ownerPrompt(page).getByText("Confirm it’s you", { exact: true }).waitFor();
        await shotPlan(capture, "Confirm it's you before Cloud cancels");
        await ownerPrompt(page).getByRole("button", { name: "Email me a code", exact: true }).click();
        await ownerPrompt(page).getByLabel("Confirmation code", { exact: true }).waitFor();
        await shotPlan(capture, "a confirmation code emailed");
        await ownerPrompt(page).getByLabel("Confirmation code", { exact: true }).fill("111111");
        await ownerPrompt(page).getByRole("button", { name: "Verify code", exact: true }).click();
        await page.waitForTimeout(2000);
        await shotPlan(capture, "a wrong confirmation code");
        await ownerPrompt(page).getByLabel("Confirmation code", { exact: true }).fill("123456");
        await ownerPrompt(page).getByRole("button", { name: "Verify code", exact: true }).click();
        const review = cancelReview(page);
        await review.waitFor();
        await shotPlan(capture, "it is me: the cancellation to confirm again");
        await review.getByRole("button", { name: "Confirm cancellation", exact: true }).click();
        const keep = planAction(page, "Keep plan");
        await keep.waitFor();
        if (says.commands.length !== 1 || says.commands[0]?.kind !== "cancel" || !says.snapshot.subscription?.cancelAtPeriodEnd) {
          throw new Error("The missing reply did not reconcile to a single cancellation");
        }
        await shotPlan(capture, "The cancellation applied even though the reply was lost");
        await keep.click();
        await planStatus(page, "Plan unchanged").waitFor();
        await keep.waitFor();
        if (says.commands.length !== 1 || !says.snapshot.subscription?.cancelAtPeriodEnd) throw new Error("The refused reversal changed the plan");
        await shotPlan(capture, "The reversal was refused and the plan still ends this period");
      },
    },
    {
      id: "switch-plan",
      title: "Review a switch to Pro, and leave it",
      phone: confirmsByCode,
      stories: [
        'spec/app/account/change.md, "Story: Change or cancel my plan"',
        'spec/app/account/change.md, "Story: Keep plan changes to their sign-in"',
      ],
      async run(capture) {
        const { page } = capture;
        const says = await planCloud(page, snapshot("plus_monthly"));
        says.change = "unpaid";
        await managePlan(capture);
        await planAction(page, "Switch to Pro").click();
        await ownerPrompt(page).getByText("Confirm it’s you", { exact: true }).waitFor();
        await shotPlan(capture, "Switch to Pro asks to confirm it is me");
        await confirmOwner(page);
        await planReview(page).waitFor();
        await shotPlan(capture, "reviewing the change: due now and then each month");
        await planReview(page).getByRole("button", { name: "Not now" }).click();
        await planReview(page).waitFor({ state: "hidden" });
        await shotPlan(capture, "Not now leaves the subscription unchanged");
        await planAction(page, "Switch to Pro").click();
        await planReview(page).waitFor();
        await shotPlan(capture, "reviewing the change again");
        if (says.commands.length > 0) throw new Error("Dismissing the first quote sent a command");
        await planReview(page).getByRole("button", { name: "Confirm change" }).click();
        await plansOpen(page);
        await planStatus(page, "Finish payment on Stripe").waitFor();
        await capture.shot("the change needs a payment: finish it in Stripe");
        await planAction(page, "Check status").click();
        await planAction(page, "Continue to Stripe").click();
        await planStatus(page, "Waiting for Stripe…").waitFor();
        if (says.commands.length !== 1 || says.commands[0]?.status !== "awaiting_payment") throw new Error("The invoice did not belong to the original command");
        await shotPlan(capture, "The original Stripe invoice opened again");
        await switchedPlanOwner(capture);
        await shotPlan(capture, "under a new sign-in: the payment and the review are gone");
      },
    },
    {
      id: "change-confirm-owner",
      title: "Prove it is me before a plan changes: a code not sent, a second code, and an hour later",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        const says = await clockedPlan(capture);
        await shapeOwner(capture, { sends: false, factors: ["sms", "totp"] });
        await planAction(page, "Switch to Pro").click();
        await ownerPrompt(page).getByText("Confirm it’s you", { exact: true }).waitFor();
        await ownerPrompt(page).getByRole("button", { name: "Email me a code", exact: true }).click();
        await ownerPrompt(page).getByText("Couldn’t confirm this account.").waitFor();
        await shotPlan(capture, "the confirmation code could not be sent");
        await ownerPrompt(page).getByRole("button", { name: "Not now" }).click();
        await shotPlan(capture, "Not now: nothing asked, the plan unchanged");
        await shapeOwner(capture, { sends: true });
        await planAction(page, "Switch to Pro").click();
        await confirmOwner(page);
        await ownerPrompt(page).getByRole("button", { name: "Text me a code", exact: true }).waitFor();
        await shotPlan(capture, "a second code: by text or by authenticator");
        await shapeOwner(capture, { texts: false });
        await ownerPrompt(page).getByRole("button", { name: "Text me a code", exact: true }).click();
        await ownerPrompt(page).getByText("Couldn’t send a text message.").waitFor();
        await shotPlan(capture, "the text could not be sent");
        await shapeOwner(capture, { texts: true });
        await ownerPrompt(page).getByRole("button", { name: "Text me a code", exact: true }).click();
        await ownerPrompt(page).getByRole("button", { name: "Verify text message code", exact: true }).waitFor();
        await ownerPrompt(page).getByLabel("Confirmation code", { exact: true }).fill("111111");
        await ownerPrompt(page).getByRole("button", { name: "Verify text message code", exact: true }).click();
        await ownerPrompt(page).getByText("Check the code and try again.").waitFor();
        await shotPlan(capture, "a wrong second code");
        const quote = latch();
        says.quoteHeld = quote.held;
        await ownerPrompt(page).getByLabel("Confirmation code", { exact: true }).fill("654321");
        const proven = await page.evaluate(() => Date.now());
        await ownerPrompt(page).getByRole("button", { name: "Verify text message code", exact: true }).click();
        await billing(page).getByLabel("Reading plan quote").waitFor();
        await shotPlan(capture, "it is me: Cloud asked what the change costs");
        quote.open();
        const review = planReview(page);
        await review.waitFor();
        await shotPlan(capture, "the change's cost to review");
        await review.getByRole("button", { name: "Not now" }).click();
        await page.clock.fastForward(3_585_000 + proven - await page.evaluate(() => Date.now()));
        await planAction(page, "Switch to Pro").click();
        await review.waitFor();
        await page.clock.fastForward(Math.max(1000, 3_605_000 + proven - await page.evaluate(() => Date.now())));
        await review.getByRole("button", { name: "Confirm change", exact: true }).click();
        await ownerPrompt(page).getByText("Confirm it’s you", { exact: true }).waitFor();
        await shotPlan(capture, "the hour's proof has lapsed: confirm it's you again, nothing changed");
      },
    },
    {
      id: "change-quote",
      title: "A change's cost that runs out, and a plan that changed under it",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        const says = await clockedPlan(capture);
        await planAction(page, "Switch to Pro").click();
        await confirmOwner(page);
        const review = planReview(page);
        await review.waitFor();
        await shotPlan(capture, "the change's cost to review");
        await page.clock.fastForward(61_000);
        await review.waitFor({ state: "detached" });
        await shotPlan(capture, "the quote ran out: the review is gone, nothing changed");
        says.quote = "refused";
        await planChangedCheck(capture, "the plan changed meanwhile: check it again");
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
        const review = planReview(page);
        const quoted = async () => {
          await planAction(page, "Switch to Pro").click();
          await ownerPrompt(page).or(review).waitFor();
          if (await ownerPrompt(page).isVisible()) await confirmOwner(page);
          await review.waitFor();
        };
        const confirm = () => review.getByRole("button", { name: "Confirm change" }).click();
        await managePlan(capture);
        says.change = "rejected";
        const sent = latch();
        says.changeHeld = sent.held;
        await quoted();
        await confirm();
        await billing(page).getByLabel("Checking your plan").waitFor();
        await shotPlan(capture, "the change sent: checking the plan");
        sent.open();
        says.changeHeld = undefined;
        await plansOpen(page);
        await planStatus(page, "Plan unchanged").waitFor();
        await shotPlan(capture, "Cloud refused it: Plan unchanged");
        await quoted();
        await onPhone((world) => { world.voice.billingVerified = "cred-lapsed"; });
        await confirm();
        await plansOpen(page);
        await ownerPrompt(page).getByText("Confirm it’s you", { exact: true }).waitFor();
        await shotPlan(capture, "the proof lapsed between the quote and the confirmation: Confirm it's you");
        await confirmOwner(page);
        await review.waitFor();
        await shotPlan(capture, "proven again: the cost to review again");
        await review.getByRole("button", { name: "Not now" }).click();
        await onPhone((world) => { world.voice.billingVerified = "cred-lapsed"; });
        await planChangedCheck(capture, "the proof lapsed before the quote: told the plan changed, not asked to prove it");
        await onPhone((world) => { world.voice.billingVerified = "cred-1"; });
        says.change = "lost";
        await quoted();
        await confirm();
        await plansOpen(page);
        await planStatus(page, "Rechecking plan…").waitFor();
        await shotPlan(capture, "the outcome is unknown: every plan action held, Check plan status");
        await planAction(page, "Check plan status").click();
        await page.waitForTimeout(3000);
        await plansOpen(page);
        await shotPlan(capture, "checked, and Cloud still cannot say: still held");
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
        const { says, review } = await openPlusReview(capture);
        says.change = "unpaid";
        await confirmUnpaidUpgrade(capture);
        await shotPlan(capture, "the change needs a payment: Finish payment on Stripe");
        const command = says.commands[0];
        if (command) Object.assign(command, { status: "rejected" });
        await planAction(page, "Check plan status").click();
        await page.waitForTimeout(3000);
        await plansOpen(page);
        await shotPlan(capture, "the payment never came: checked, the plan as it was");
        says.change = "applied";
        await planAction(page, "Switch to Pro").click();
        await review.getByRole("button", { name: "Confirm change" }).click();
        await planName(page, "Pro").waitFor();
        await plansOpen(page);
        await planStatus(page, "Plan updated").waitFor();
        await shotPlan(capture, "Plan updated");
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
        await planAction(page, "Switch to Plus").click();
        await confirmOwner(page);
        const review = planReview(page, "Plus");
        await review.waitFor();
        await shotPlan(capture, "reviewing the move to Plus: nothing due now, and when it changes");
        await review.getByRole("button", { name: "Confirm change" }).click();
        await plansOpen(page);
        await planStatus(page, "Changes at renewal").waitFor();
        await shotPlan(capture, "Changes at renewal");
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
        const review = cancelReview(page);
        await planAction(page, "Cancel plan").click();
        await review.getByRole("button", { name: "Confirm cancellation", exact: true }).click();
        await confirmOwner(page);
        await review.waitFor();
        await review.getByRole("button", { name: "Confirm cancellation", exact: true }).click();
        await plansOpen(page);
        await planStatus(page, "Ends this period").waitFor();
        await shotPlan(capture, "Ends this period, Keep plan offered");
        await planAction(page, "Keep plan").click();
        await plansOpen(page);
        await planStatus(page, "Plan unchanged").waitFor();
        await shotPlan(capture, "Keep plan: the change was not made, the plan still ends");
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
        const manage = billing(page);
        await managePlan(capture);
        says.change = "unpaid";
        await confirmUnpaidUpgrade(capture);
        says.invoiceDown = true;
        await manage.getByRole("button", { name: "Continue to Stripe" }).click();
        await page.waitForTimeout(4000);
        await shotPlan(capture, "Retry after the invoice could not be read");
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
        await shotPlan(capture, "the invoice paid in Stripe, before the plan is checked");
        await planAction(page, "Check status").click();
        await planName(page, "Pro").waitFor();
        await planAction(page, "Check plan status").waitFor({ state: "hidden" });
        await plansOpen(page);
        if (says.commands.length !== 1) throw new Error("Checking the paid invoice repeated the upgrade");
        await shotPlan(capture, "Stripe returned and the original upgrade settled on Pro");
        await page.mouse.wheel(0, -1600);
        await page.waitForTimeout(500);
        await capture.shot("the top of the sheet after paying: Pro");
      },
    },
    {
      id: "change-held",
      title: "Switch and Cancel plan disabled while a payment visit is open",
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        const says = await stripe(page);
        await accountSheet(capture);
        await toStripe(page);
        await planStatus(page, "Waiting for Stripe…").waitFor();
        says.plan = "plus_monthly";
        await reopenSheet(page);
        await planName(page, "Plus").waitFor();
        await plansOpen(page);
        await heldPlan(page);
        await shotPlan(capture, "Switch and Cancel plan disabled while the Stripe visit is open");
      },
    },
    {
      id: "change-held-by-code",
      title: "Switch and Cancel plan disabled while a code's outcome is unknown",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { page } = capture;
        const says = await planCloud(page, snapshot("plus_monthly"));
        await page.route(cloud("subscription/redeem"), (route) => route.abort("connectionreset"));
        await accountSheet(capture);
        await planName(page, "Plus").waitFor();
        await giftCode(page).scrollIntoViewIfNeeded();
        await giftCode(page).fill("ABCD-2345-EFGH-6789");
        const release = await held(page, "billing/limits", (route) => route.fulfill({ json: { success: true, data: says.snapshot } }));
        try {
          await planAction(page, "Redeem").click();
          await planStatus(page, "Rechecking plan…").waitFor();
          await heldPlan(page);
          await shotPlan(capture, "Switch and Cancel plan disabled while the code outcome is unknown");
        } finally {
          release();
        }
      },
    },
    {
      id: "change-holds-codes",
      title: "A code redeemed while a plan change waits for me",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Change or cancel my plan"'],
      async run(capture) {
        const { says, redeem } = await switchToProConfirm(capture);
        await redeem();
        await shotPlan(capture, "a code redeemed while Confirm it's you is asked: nothing sent, nothing said");
        says.change = "unpaid";
        await confirmUnpaidUpgrade(capture, false);
        await redeem();
        await shotPlan(capture, "a code redeemed while the change needs a payment: nothing sent, nothing said");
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
        await planAction(page, "Switch to Pro").click();
        await ownerPrompt(page).getByRole("button", { name: "Email me a code", exact: true }).click();
        await ownerPrompt(page).getByLabel("Confirmation code", { exact: true }).waitFor();
        await page.clock.fastForward(601_000);
        await page.waitForTimeout(2000);
        await shotPlan(capture, "ten minutes on: the code's time ran out, and nothing says so");
        await ownerPrompt(page).getByLabel("Confirmation code", { exact: true }).fill("123456");
        await ownerPrompt(page).getByRole("button", { name: "Verify code", exact: true }).click();
        await planStatus(page, "Couldn’t confirm this account.").waitFor();
        await shotPlan(capture, "the late code: back to Email me a code, Couldn't confirm this account");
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
        const { says, redeem } = await switchToProConfirm(capture);
        await shotPlan(capture, "Confirm it's you asked, before the restart");
        await redeem();
        await reopened(capture);
        await managePlan(capture);
        await ownerPrompt(page).waitFor({ state: "hidden" });
        if (await planAction(page, "Switch to Pro").isDisabled()) throw new Error("The retired review still blocks plan changes");
        await giftCode(page).fill("ABCD-2345-EFGH-6789");
        await billing(page).getByRole("button", { name: "Redeem", exact: true, disabled: false }).waitFor();
        await shotPlan(capture, "The interrupted prompt is gone and actions are available again");
        const member = says.snapshot;
        says.snapshot = snapshot("free");
        await reopenSheet(page);
        await planStatus(page, "No plan").waitFor();
        await subscription(page, "Plus").click();
        await planAction(page, "Continue to Stripe").waitFor();
        if (await planAction(page, "Continue to Stripe").isDisabled()) throw new Error("The retired review still blocks checkout");
        await shotPlan(capture, "The expired subscription can be reviewed for a new purchase");
        await planAction(page, "Not now").click();
        says.snapshot = member;
        says.change = "unpaid";
        await reopenSheet(page);
        await planName(page, "Plus").waitFor();
        await plansOpen(page);
        await confirmUnpaidUpgrade(capture);
        await shotPlan(capture, "a payment needed, before the restart: Continue to Stripe");
        await reopened(capture);
        await managePlan(capture);
        await planStatus(page, "Finish payment on Stripe").waitFor();
        await shotPlan(capture, "After restart the unpaid change still needs the owner’s attention");
        await planAction(page, "Check plan status").click();
        await page.waitForTimeout(3000);
        await plansOpen(page);
        await planAction(page, "Continue to Stripe").waitFor();
        if (says.commands.length !== 1) throw new Error("Restarting repeated the upgrade");
        await shotPlan(capture, "The original invoice is available again after checking its status");
      },
    },
    {
      id: "change-restart",
      title: "Alpha restarts during a plan's review, and with a change unanswered",
      phone: confirmsByCode,
      stories: ['spec/app/account/change.md, "Story: Keep plan changes to their sign-in"'],
      async run(capture) {
        const { page } = capture;
        const { says, review } = await openPlusReview(capture);
        await planAction(page, "Switch to Pro").click();
        await confirmOwner(page);
        await review.waitFor();
        await shotPlan(capture, "the review open, before the restart");
        await reopened(capture);
        await managePlan(capture);
        await shotPlan(capture, "after the restart: the review ended, the plan's actions offered");
        await planAction(page, "Switch to Pro").click();
        await confirmOwner(page);
        await review.waitFor();
        const never = latch();
        says.changeHeld = never.held;
        await review.getByRole("button", { name: "Confirm change" }).click();
        await billing(page).getByLabel("Checking your plan").waitFor();
        await shotPlan(capture, "the change sent, not answered");
        await reopened(capture);
        await managePlan(capture);
        await planStatus(page, "Rechecking plan…").waitFor();
        await shotPlan(capture, "after the restart: its answer was lost, every plan action held");
        await switchedPlanOwner(capture);
        await shotPlan(capture, "under a new sign-in: nothing held, nothing told");
      },
    },
    {
      id: "change-erased",
      title: "Android erases the phone during a plan's review",
      from: "launch",
      phone: signedOut,
      stories: ['spec/app/account/change.md, "Story: Keep plan changes to their sign-in"'],
      async run(capture) {
        const { page } = capture;
        await planCloud(page, snapshot("plus_monthly"));
        await signIn(capture);
        await managePlan(capture);
        await planAction(page, "Cancel plan").click();
        await cancelReview(page).waitFor();
        await shotPlan(capture, "reviewing the cancellation, before the erase");
        await erased(capture);
        await signInShown(page);
        await capture.shot("Android erased the phone: sign-in");
        await signIn(capture);
        await managePlan(capture);
        await shotPlan(capture, "signed in again: no review, the plan's actions offered");
      },
    },
    {
      id: "agent-life",
      title: "The agent recovers after an interruption and the phone goes offline",
      stories: [
        'spec/app/account/index.md, "Story: Have the agent running"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await agentActivity(capture);
        await shot("Agent activity: the agent is ready");
        await page.evaluate(() => (globalThis as unknown as { Capacitor: { nativePromise: (name: string, method: string, options: object) => Promise<unknown> } }).Capacitor.nativePromise("ElizaAgent", "stop", {}).catch(() => undefined));
        await page.getByRole("button", { name: "Try again" }).waitFor();
        await shot("the agent went down");
        await page.getByRole("button", { name: "Refresh phone actions" }).waitFor();
        await page.getByRole("button", { name: "Try again" }).waitFor({ state: "detached" });
        await shot("the agent recovered without a manual start");
        await onPhone((world) => { world.settings.connectivity = { online: false, validated: false, captivePortal: false, ssid: null }; });
        await page.context().setOffline(true);
        await awayAndBack(page, 500);
        await page.waitForTimeout(3000);
        await shot("Agent activity with the phone offline");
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
        const banner = page.getByText("Archive unconfirmed. Restart your phone.", { exact: true });
        const reboot = (boot: string) => page.evaluate((count) => sessionStorage.setItem("alpha-capture-boot", count), boot);
        await agentActivity(capture);
        await restart.waitFor();
        await answer(capture, { "ElizaAgent.reviewRecovery": "never" });
        await restart.click();
        await page.getByText("Checking records…").waitFor();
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
        const banner = page.getByText("Archive unconfirmed. Restart your phone.", { exact: true });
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
      title: "The Account sheet over Inbox, from Sign in",
      stories: ['spec/app/account/plan.md, "Story: Know my plan"'],
      async run(capture) {
        const { page, shot, world, onPhone } = capture;
        world.signedIn = false;
        await onPhone((phone) => { phone.signedIn = false; });
        await awayAndBack(page, 500);
        await capture.home();
        await capture.open("Inbox");
        await page.getByRole("button", { name: "Sign in", exact: true }).click();
        const sheet = accountPanel(page);
        await sheet.getByRole("button", { name: "Sign in", exact: true }).waitFor();
        await sheet.getByText("Mail, Calendar and Slack need an account.", { exact: true }).waitFor();
        await shot("the Account sheet over Inbox offers sign-in without a plan or codes");
        world.signedIn = true;
        await onPhone((phone) => {
          phone.signedIn = true;
          phone.voice.signedInHere?.();
        });
        await sheet.getByText("owner@alpha.test", { exact: true }).waitFor();
        if (await sheet.getByLabel("Cloud plan").count() || await sheet.getByLabel("Redeem code").count()) {
          throw new Error("Inbox exposed account billing controls");
        }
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
        await page.getByRole("button", { name: "Sign in", exact: true }).click();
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
      world: checkoutWorld,
      phone: checkoutWorld,
      stories: [
        'spec/app/account/outside.md, "Story: Keep the agent out of my account"',
        'spec/app/account/plan.md, "Story: Manage my plan when Cloud refuses for billing"',
      ],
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
          if (card === "Manage plan") {
            const offers = billing(page).getByRole("region", { name: "Plans" });
            await offers.waitFor();
            await offers.scrollIntoViewIfNeeded();
            if (world.checkout?.starts.length) throw new Error("Manage plan started checkout");
            await capture.onPhone((phone) => {
              if (phone.checkout?.opened.length) throw new Error("Manage plan opened Stripe");
            });
            await shot("The current offers are open and no purchase has started");
            await closeAccount(page);
            await capture.press("home");
            await capture.home();
            await openChat(page);
          } else {
            await page.locator("button[data-settings-row='account']").waitFor();
            await shot("The sign-in card opens Settings for the owner");
          }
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
        await planStatus(page, "$12.50").waitFor();
        await shot("signed in with a plan, before the erase");
        await closeAccount(page);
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
        await planStatus(page, "$12.50").waitFor();
        await shot("signed in");
        await closeAccount(page);
        world.signedIn = false;
        await onPhone((phone) => { phone.signedIn = false; });
        await awayAndBack(page, 500);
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

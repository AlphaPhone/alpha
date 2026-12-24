// spec/app/account/session.md, "Story: Hold the account signed in"; spec/app/account/signIn.md, "Story: Choose how to sign in"; spec/app/account/plan.md, "Story: Know my plan"; spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/google.md, "Story: See my Google accounts"
import type { BillingSnapshot, GoogleStatus, PlanOffer, Referral, SubscriptionCommand } from "@elizaos/cloud";
import type { AgentEvents, AgentStatus, ElizaAgentPlugin, ElizaCloudPlugin, ElizaSignInPlugin, NativeCloudRequest } from "@elizaos/os-bridges";
import { Effect, Layer } from "effect";
import { TestClock } from "effect/testing";
import type { InvoicePage } from "../../src/account/bridge.vibe";
import { type Platform, phonePlatform } from "../../src/platform/platform.vibe";
import { type CheckoutScene, takeBillingReturn } from "./cloud.ts";
import { accountStatus } from "./inbox.ts";
import { type Faked, plugIn, plugin, rejection, unavailableMessagesReview, unavailableWalletKeys } from "./phone.ts";
import { type Route, answering, readJsonBody } from "./routes.ts";

/** Mutable Google account entry served by the fake Cloud Google endpoints. */
export type FakeGoogleEntry = Pick<GoogleStatus, "connected" | "identity" | "grantedCapabilities" | "connectionId" | "linkedAt">;

/** Mutable boundary state driving the fake native plugins and Cloud routes for Account tests. */
export interface AccountScene {
  now: number;
  online: boolean;
  connectivityGate?: Promise<void>;
  signedIn: boolean;
  userId: string;
  organizationId: string;
  credentialId: string;
  email: string;
  phone: string | null;
  name: string;
  keyExpiresAt: number;
  methods: { readonly email: boolean; readonly sms: boolean; readonly google: boolean };
  nextCodeRequiresSecondFactor: "totp" | "sms" | null;
  expectedCode: string;
  expectedSecondCode: string;
  signInCancelledAttempts: number[];
  signInResendRefusal?: "unavailable" | "expired";
  signInCancelReturnsFalse?: boolean;
  /** How many Google visits the phone opened in its browser. */
  googleVisits: number;
  /** Gives up waiting on the open Google visit as Core does for a suite app, which leaves the visit open. */
  loseGoogleAnswer?: () => void;
  /** The attempts the phone texted a second-check code to. */
  factorTexts: number[];
  factorTextFails?: boolean;
  signOutCalls: number;
  holdSignOut?: Promise<void>;
  signOutCredential?: unknown;
  sentPhones: string[];
  sentEmails: string[];
  openedExternalUrls: string[];
  snapshot: BillingSnapshot;
  snapshotStatus: number;
  offers: PlanOffer[];
  invoices: InvoicePage["invoices"];
  checkoutStatus: "open" | "embedded" | "completed" | "expired";
  checkoutStatusCode: number;
  checkout?: Pick<CheckoutScene, "returned">;
  billingRequests: NativeCloudRequest[];
  holdPlanAfterCheckout?: Promise<void>;
  portalStatus: number;
  holdPortal?: Promise<void>;
  holdInvoices?: Promise<void>;
  invoicesUnavailable?: boolean;
  holdConfirmation?: Promise<void>;
  holdSnapshot?: Promise<void>;
  confirmCheckoutStatus: "open" | "completed" | "expired";
  holdAccountReply?: { readonly target: string | RegExp; readonly wait: Promise<void> };
  planChangeFault?: "wrong command" | "stale revision" | "wrong invoice origin" | "immediate downgrade" | "downgrade charge";
  changeReviews: number;
  changeRequests: number;
  changeCommand?: SubscriptionCommand;
  planChangeOutcome: "succeeded" | "awaiting_payment" | "rejected";
  referral: Referral;
  redeemOutcome: "ok" | "invalid" | "unavailable";
  applyReferralFailure?: { readonly status: number; readonly error: string };
  codeCredentials: Array<string | undefined>;
  expectedSubmittedCode?: string;
  googleAccounts: FakeGoogleEntry[];
  googleManagementUnavailable?: boolean;
  googleConnectAuthUrl: string;
  googleConnectRedirectUrls: Array<string | undefined>;
  googleConnectCapabilities: unknown[];
  googleConnectStatus: number;
  googleStartFails: boolean;
  /** Whether the phone's own sign-in plugin is there: a plain browser page has none. */
  phoneSignIn: boolean;
  googleReauthOutcome: "confirmed" | "cancelled" | "failed";
  googleReauthCalls: Array<{ readonly method: string; readonly email?: string }>;
  openExternalFails: boolean;
  disconnectedGrantIds: string[];
  agentConsentCalls: Array<{ readonly expectedCredentialId?: string; readonly gmailChanges: boolean; readonly calendarEdits: boolean; readonly driveChanges: boolean }>;
  agentConsentRefused: boolean;
  agentState: "running" | "starting" | "stopped" | "failed" | "unavailable";
  agentFailure: "storage" | "credential" | "config" | "payload" | undefined;
  immediateAgentFailure?: "credential" | "config" | "payload";
  agentStartFailuresLeft: number;
  requireCredentialForAgent?: boolean;
  agentStartCalls: number;
  /** The owner's Stop survives a new launcher runtime and temporary holds. */
  agentOwnerStopped: boolean;
  /** Explicit flag actually received on each resident start, excluding transport starts. */
  agentResidentStarts: (boolean | undefined)[];
  agentStopCalls: number;
  pendingAgentStop?: "Cancelled" | "Erased" | "ForChange" | "JoinedChange";
  lostStopReads?: number;
  maskStoppedAgent?: boolean;
  settlingStop?: boolean;
  agentStopRefused: boolean;
  holdAgentStop?: Promise<void>;
  /** Delay delivery of the next native status snapshot, keeping what the phone read. */
  holdAgentStatus?: Promise<void>;
  /** The phone's reply to a request relayed to its agent. */
  agentRequest?: ElizaAgentPlugin["request"];
  /** End a relayed stream before the agent sends a head. */
  agentStreamEnd?: () => "error" | "aborted";
  /** Holds the next answer to the phone's sign-in status read until it settles. */
  holdSignInStatus?: Promise<void>;
  holdReauthentication?: Promise<void>;
  emitSignInSettledOnVerify?: boolean;
  retainedRecords: number;
  archivedRecords: number;
  recoveryReviews: number;
  recoveryArchives: string[];
  emitSignInSettled?: (receipt: unknown) => void;
  emitAgentStatus?: (status: AgentStatus) => void;
  localLlm?: Faked;
  providerKeys?: Faked;
  preferences?: Faked;
}

/** Builds a default BillingSnapshot for a given plan key, balance, and clock time. */
export function makeSnapshot(options: {
  readonly nowMs: number;
  readonly planKey?: "free" | "plus_monthly" | "pro_monthly";
  readonly source?: "subscription" | "grant" | "free";
  readonly balanceUsdMicros?: number;
  readonly cancelAtPeriodEnd?: boolean;
  readonly revision?: number;
  readonly granted?: number;
  readonly available?: number;
}): BillingSnapshot {
  const planKey = options.planKey ?? "plus_monthly";
  const source = options.source ?? (planKey === "free" ? "free" : "subscription");
  const periodStart = options.nowMs - 86_400_000;
  const periodEnd = options.nowMs + 30 * 86_400_000;
  const revision = options.revision ?? 1;
  const cancelAtPeriodEnd = options.cancelAtPeriodEnd ?? false;
  const hasSub = source === "subscription" && planKey !== "free";
  const balanceUsdMicros = options.balanceUsdMicros ?? 0;
  const funded = hasSub || source === "grant" || balanceUsdMicros > 0;
  const lane = hasSub || source === "grant" ? "allowanceThenCredits" : balanceUsdMicros > 0 ? "creditsOnly" : "refused";
  const granted = options.granted ?? 1000;
  const available = options.available ?? 600;
  return {
    schemaVersion: 3,
    observedAt: options.nowMs,
    account: { status: "active" },
    balance: { usdMicros: balanceUsdMicros, revision: 1 },
    plan: { key: planKey, source, effectiveUntil: hasSub || source === "grant" ? periodEnd : null },
    subscription: hasSub ? {
      id: "sub-1",
      planKey,
      status: "active",
      periodStart,
      periodEnd,
      cancelAtPeriodEnd,
      pendingPlanKey: null,
      dunningEndsAt: null,
      revision,
      control: { action: cancelAtPeriodEnd ? "undo" : "cancel", eligible: true, expectedSubscriptionRevision: revision },
    } : null,
    grant: source === "grant" && planKey !== "free" ? {
      id: "grant-1",
      planKey,
      family: "promo",
      effectiveFrom: periodStart,
      effectiveUntil: periodEnd,
      revoked: false,
    } : null,
    allowance: funded ? {
      state: "open",
      granted,
      adjustment: 0,
      available,
      reserved: 0,
      settled: granted - available,
      expired: 0,
      clawedBack: 0,
      periodStart,
      resetsAt: periodEnd,
    } : null,
    funding: { inference: lane, speech: lane, maps: lane },
  };
}

/** Creates a fresh AccountScene with realistic defaults for Account journeys. */
export function accountScene(overrides: Partial<AccountScene> = {}): AccountScene {
  const now = overrides.now ?? 1_700_000_000_000;
  return {
    now,
    online: true,
    signedIn: true,
    userId: "user-1",
    organizationId: "org-1",
    credentialId: "cred-1",
    email: "owner@alpha.test",
    phone: null,
    name: "Owner",
    keyExpiresAt: now + 30 * 86_400_000,
    methods: { email: true, sms: true, google: true },
    nextCodeRequiresSecondFactor: null,
    expectedCode: "123456",
    expectedSecondCode: "654321",
    signInCancelledAttempts: [],
    googleVisits: 0,
    factorTexts: [],
    signOutCalls: 0,
    sentPhones: [],
    sentEmails: [],
    openedExternalUrls: [],
    snapshot: makeSnapshot({ nowMs: now, planKey: "plus_monthly", source: "subscription" }),
    snapshotStatus: 200,
    offers: [
      { key: "plus_monthly", name: "Alpha Plus", amountCents: 2000, currency: "usd", interval: "month", allowance: { amountUsd: "20" } },
      { key: "pro_monthly", name: "Alpha Pro", amountCents: 6000, currency: "usd", interval: "month", allowance: { amountUsd: "80" } },
    ],
    invoices: [
      { id: "inv-1", number: "INV-001", date: now - 86_400_000, status: "paid", amountDueCents: 2000, amountPaidCents: 2000, currency: "usd", hostedInvoiceUrl: "https://invoice.stripe.com/i/first" },
    ],
    checkoutStatus: "open",
    checkoutStatusCode: 200,
    billingRequests: [],
    portalStatus: 200,
    confirmCheckoutStatus: "completed",
    planChangeOutcome: "succeeded",
    changeReviews: 0,
    changeRequests: 0,
    referral: { code: "ALPHA-REF", total_referrals: 2, is_active: true },
    redeemOutcome: "ok",
    codeCredentials: [],
    googleAccounts: [
      {
        connected: true,
        identity: { email: "owner@gmail.com" },
        grantedCapabilities: ["google.basic_identity", "google.gmail.triage", "google.gmail.mailbox", "google.gmail.manage", "google.gmail.send", "google.calendar.read", "google.calendar.write"],
        connectionId: "conn-1",
        linkedAt: "2026-01-01T00:00:00Z",
      },
    ],
    googleConnectAuthUrl: "https://accounts.google.com/o/oauth2/v2/auth?state=alpha-account-test",
    googleConnectRedirectUrls: [],
    googleConnectCapabilities: [],
    googleConnectStatus: 200,
    googleStartFails: false,
    phoneSignIn: true,
    googleReauthOutcome: "confirmed",
    googleReauthCalls: [],
    openExternalFails: false,
    disconnectedGrantIds: [],
    agentConsentCalls: [],
    agentConsentRefused: false,
    agentState: "running",
    agentFailure: undefined,
    agentStartFailuresLeft: 0,
    agentStartCalls: 0,
    agentOwnerStopped: false,
    agentResidentStarts: [],
    agentStopCalls: 0,
    agentStopRefused: false,
    retainedRecords: 0,
    archivedRecords: 0,
    recoveryReviews: 0,
    recoveryArchives: [],
    ...overrides,
  };
}

const toBase64 = (bytes: Uint8Array) => btoa(Array.from(bytes, (one) => String.fromCharCode(one)).join(""));

function accountCloudRoutes(scene: AccountScene): Route[] {
  let visit = 0;
  const stripePage = () => ({
    commandId: `cmd-chk-${visit}`, sessionId: `cs_${visit}`, expiresAt: scene.now + 3_600_000,
  });
  return [
    (req, url) => (req.method === "GET" && url.pathname === "/api/v1/user"
      ? Response.json({
        success: true,
        data: {
          id: scene.userId,
          email: scene.email,
          ...(scene.phone === null ? {} : { phone: scene.phone }),
          name: scene.name,
          organization_id: scene.organizationId,
          organization: { id: scene.organizationId, name: scene.name },
        },
      })
      : undefined),
    (req, url) => (req.method === "DELETE" && url.pathname === "/api/v1/api-keys/current" ? new Response(null, { status: 204 }) : undefined),
    (req, url) => {
      if (req.method !== "GET" || url.pathname !== "/api/v1/billing/limits") return undefined;
      const error = scene.snapshotStatus === 401 ? { code: "credential_invalid", reason: "token_revoked" } : { code: "service_unavailable" };
      const response = Response.json(scene.snapshotStatus === 200 ? { data: scene.snapshot } : { error }, { status: scene.snapshotStatus });
      const held = scene.holdSnapshot;
      scene.holdSnapshot = undefined;
      return held === undefined ? response : held.then(() => response);
    },
    (req, url) => (req.method === "GET" && url.pathname === "/api/v1/subscriptions/plans" ? Response.json({ plans: scene.offers }) : undefined),
    (req, url) => {
      if (req.method !== "GET" || url.pathname !== "/api/v1/billing/invoices") return undefined;
      const held = scene.holdInvoices;
      scene.holdInvoices = undefined;
      const response = scene.invoicesUnavailable ? new Response(null, { status: 503 })
        : Response.json({ invoices: scene.invoices, nextCursor: null });
      return held === undefined ? response : held.then(() => response);
    },
    (req, url) => {
      if (req.method !== "POST" || url.pathname !== "/api/v1/subscriptions/checkout") return undefined;
      if (scene.checkoutStatusCode !== 200) return Response.json({ error: { code: "checkout_unavailable" } }, { status: scene.checkoutStatusCode });
      visit += 1;
      const page = stripePage();
      if (scene.checkoutStatus === "open") {
        return Response.json({ status: "open", ...page, checkoutUrl: `https://checkout.stripe.com/session/${page.sessionId}` });
      }
      if (scene.checkoutStatus === "embedded") {
        return Response.json({
          status: "open", ...page, uiMode: "embedded",
          clientSecret: "fixture-client-secret", publishableKey: "fixture-publishable-key",
          amountDueCents: 6000, currency: "usd", interval: "month",
        });
      }
      if (scene.checkoutStatus === "completed") {
        if (scene.holdPlanAfterCheckout !== undefined) {
          scene.holdSnapshot = scene.holdPlanAfterCheckout;
          scene.holdPlanAfterCheckout = undefined;
        }
        scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "pro_monthly", source: "subscription" });
      }
      return Response.json({ status: scene.checkoutStatus, commandId: page.commandId });
    },
    (req, url) => {
      if (req.method !== "POST" || url.pathname !== "/api/v1/subscriptions/checkout/confirm") return undefined;
      const page = stripePage();
      if (scene.confirmCheckoutStatus === "completed") {
        scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "pro_monthly", source: "subscription" });
        const response = Response.json({ status: "completed", commandId: page.commandId });
        const held = scene.holdConfirmation;
        scene.holdConfirmation = undefined;
        return held === undefined ? response : held.then(() => response);
      }
      return Response.json({ status: scene.confirmCheckoutStatus, ...page, checkoutUrl: `https://checkout.stripe.com/session/${page.sessionId}` });
    },
    (req, url) => {
      if (req.method !== "POST" || url.pathname !== "/api/v1/subscriptions/portal") return undefined;
      const response = scene.portalStatus === 200 ? Response.json({ url: "https://billing.stripe.com/portal" })
        : Response.json({ error: { code: "portal_unavailable" } }, { status: scene.portalStatus });
      const held = scene.holdPortal;
      scene.holdPortal = undefined;
      return held === undefined ? response : held.then(() => response);
    },
    (req, url) => {
      if (req.method !== "POST" || (url.pathname !== "/api/v1/subscriptions/upgrade/review" && url.pathname !== "/api/v1/subscriptions/downgrade/review")) return undefined;
      scene.changeReviews += 1;
      const upgrade = url.pathname.includes("upgrade");
      return Response.json({
        quoteId: upgrade ? "quote-up-1" : "quote-down-1",
        review: {
          kind: upgrade ? "upgrade_estimate" : "downgrade_estimate",
          targetPlanKey: upgrade ? "pro_monthly" : "plus_monthly",
          dueNow: { amountDueCents: upgrade ? 4000 : scene.planChangeFault === "downgrade charge" ? 100 : 0 },
          recurringEstimate: { amountDueCents: upgrade ? 6000 : 2000 },
          effectiveAt: upgrade || scene.planChangeFault === "immediate downgrade" ? scene.now : scene.snapshot.subscription?.periodEnd,
          expiresAt: scene.now + 600_000,
        },
      });
    },
    // spec/app/account/change.md, "Story: Change or cancel my plan"
    (req, url) => {
      if (req.method === "GET" && url.pathname === "/api/v1/subscriptions/commands") {
        return Response.json({ observedAt: scene.now, items: scene.changeCommand ? [scene.changeCommand] : [], nextCursor: null });
      }
      const sub = scene.snapshot.subscription;
      if (!sub) return undefined;
      if (req.method === "GET" && url.pathname === "/api/v1/subscriptions/cancel/undo/review") {
        return Response.json({
          kind: "renewal_estimate", quoteId: "quote-undo-1", subscriptionId: sub.id, expectedSubscriptionRevision: sub.revision,
          planKey: sub.planKey, renewalAt: sub.periodEnd, amountDueCents: 2000, currency: "usd", observedAt: scene.now, expiresAt: scene.now + 600_000,
        });
      }
      if (req.method !== "POST") return undefined;
      const payment = scene.changeCommand;
      if (payment?.kind === "upgrade" && payment.status === "awaiting_payment" &&
          url.pathname === `/api/v1/subscriptions/upgrade/${payment.commandId}/payment`) {
        return Response.json({ url: scene.planChangeFault === "wrong invoice origin"
          ? "https://checkout.stripe.com/i/unrelated" : "https://invoice.stripe.com/i/upgrade" });
      }
      const kind = url.pathname === "/api/v1/subscriptions/upgrade/confirm" ? "upgrade"
        : url.pathname === "/api/v1/subscriptions/downgrade/confirm" ? "downgrade"
        : url.pathname === "/api/v1/subscriptions/cancel" ? "cancel"
        : url.pathname === "/api/v1/subscriptions/cancel/undo" ? "undo" : undefined;
      if (!kind) return undefined;
      scene.changeRequests += 1;
      return (async () => {
        const { quoteId, subscriptionId, expectedSubscriptionRevision, idempotencyKey } = await readJsonBody(req);
        const change = kind === "upgrade" || kind === "downgrade";
        const targetMatches = change ? quoteId === (kind === "upgrade" ? "quote-up-1" : "quote-down-1")
          : subscriptionId === sub.id && sub.control.eligible && sub.control.action === kind &&
            sub.control.expectedSubscriptionRevision === sub.revision && (kind !== "undo" || quoteId === "quote-undo-1");
        if (!targetMatches || typeof idempotencyKey !== "string" || !idempotencyKey || expectedSubscriptionRevision !== sub.revision) {
          return new Response(null, { status: 409 });
        }
        const digest = new Uint8Array(await crypto.subtle.digest("SHA-256",
          new TextEncoder().encode([scene.organizationId, scene.userId, idempotencyKey].join("\n"))));
        const id = "cmd_" + [...digest.slice(0, 16)].map((byte) => byte.toString(16).padStart(2, "0")).join("");
        const commandId = scene.planChangeFault === "wrong command" ? "cmd_" + "0".repeat(32) : id;
        const status = change ? scene.planChangeOutcome : "succeeded";
        const revision = scene.planChangeFault === "stale revision" ? sub.revision : sub.revision + 1;
        if (status === "succeeded" && commandId === id && revision > sub.revision) {
          scene.snapshot = makeSnapshot({
            nowMs: scene.now, source: "subscription", revision, cancelAtPeriodEnd: kind === "cancel",
            planKey: kind === "upgrade" ? "pro_monthly" : kind === "downgrade" ? "plus_monthly" : sub.planKey,
          });
        }
        scene.changeCommand = {
          commandId, kind, subscriptionId: sub.id, expectedRevision: sub.revision,
          status, resultRevision: status === "succeeded" ? revision : null, createdAt: scene.now,
        };
        return Response.json(scene.changeCommand);
      })();
    },
    (req, url) => {
      if (req.method !== "POST" || url.pathname !== "/api/v1/subscription/redeem") return undefined;
      if (scene.redeemOutcome === "invalid") return Response.json({ error: { code: "invalid_code" } }, { status: 400 });
      if (scene.redeemOutcome === "unavailable") return Response.json({ error: { code: "service_unavailable" } }, { status: 503 });
      return Response.json({
        replayed: false,
        grant: { id: "grant-redeem-1", planKey: "plus_monthly", family: "gift", effectiveFrom: scene.now, effectiveUntil: 4_102_444_800_000, revoked: false },
        entitlement: { plan: { key: "plus_monthly", source: "grant", effectiveUntil: 4_102_444_800_000 } },
      });
    },
    (req, url) => (req.method === "GET" && url.pathname === "/api/v1/referrals" ? Response.json(scene.referral) : undefined),
    (req, url) => {
      if (req.method !== "POST" || url.pathname !== "/api/v1/referrals/apply") return undefined;
      const failure = scene.applyReferralFailure;
      if (failure) return Response.json({ error: failure.error }, { status: failure.status });
      return Response.json({ success: true });
    },
    (req, url) => {
      if (req.method !== "GET" || url.pathname !== "/api/v1/eliza/google/status") return;
      const [only] = scene.googleAccounts;
      if (scene.googleAccounts.length > 1) return new Response(null, { status: 400 });
      return Response.json(accountStatus(only?.connected && only.identity && only.connectionId
        ? { email: only.identity.email, connection: only.connectionId, capabilities: only.grantedCapabilities } : undefined));
    },
    (req, url) => (req.method === "GET" && url.pathname === "/api/v1/eliza/google/accounts"
      ? scene.googleManagementUnavailable ? new Response(null, { status: 503 }) : Response.json(scene.googleAccounts) : undefined),
    (req, url) => {
      if (req.method !== "POST" || url.pathname !== "/api/v1/eliza/google/connect/initiate") return undefined;
      if (scene.googleConnectStatus !== 200) return Response.json({ error: { code: "unavailable" } }, { status: scene.googleConnectStatus });
      return req.json().catch(() => ({})).then((raw: unknown) => {
        const redirectUrl = typeof raw === "object" && raw !== null && "redirectUrl" in raw ? raw.redirectUrl : undefined;
        if (redirectUrl !== undefined && (typeof redirectUrl !== "string" || !/^https:\/\/cloud\.alphaphone\.dev\/alphaphone\/connect\/return\?state=[A-Za-z0-9_-]{43}$/.test(redirectUrl))) {
          return Response.json({ error: { code: "invalid_request" } }, { status: 400 });
        }
        scene.googleConnectRedirectUrls.push(redirectUrl);
        scene.googleConnectCapabilities.push(typeof raw === "object" && raw !== null && "capabilities" in raw ? raw.capabilities : undefined);
        return Response.json({ authUrl: scene.googleConnectAuthUrl });
      });
    },
    (req, url) => {
      if (req.method !== "POST" || url.pathname !== "/api/v1/eliza/google/disconnect") return undefined;
      if (scene.googleManagementUnavailable) return new Response(null, { status: 503 });
      return req.json().catch(() => ({})).then((raw) => {
        const body = raw as { grantId?: string };
        const grantId = body.grantId ?? "";
        scene.disconnectedGrantIds.push(grantId);
        scene.googleAccounts = scene.googleAccounts.filter((item) => item.connectionId !== grantId);
        return Response.json({ ok: true });
      });
    },
  ];
}

function accountPlugins(scene: AccountScene): Record<string, Faked> {
  const cloudAnswer = answering(accountCloudRoutes(scene));
  let attemptCounter = 0;
  let requestCounter = 0;
  const activeAttempts = new Map<number, { secondFactorPending: boolean; reauth: boolean }>();

  const elizaSignInFake = plugin<ElizaSignInPlugin, { signInSettled: unknown }>((emit) => {
    const googleStarts: ((receipt: unknown) => void)[] = [];
    let googleAttempt = 0;
    let reauthenticationAllowedAt = 0;
    scene.emitSignInSettled = (receipt) => {
      if (googleStarts.length > 0 && typeof receipt === "object" && receipt !== null && "attempt" in receipt &&
        "verdict" in receipt && receipt.verdict === "factor-asked") {
        activeAttempts.set(Number(receipt.attempt), { secondFactorPending: true, reauth: false });
      }
      emit("signInSettled", receipt);
      for (const answer of googleStarts.splice(0)) answer(receipt);
    };
    const currentAccount = () => scene.signedIn
      ? { signedIn: true, userId: scene.userId, organizationId: scene.organizationId, credentialId: scene.credentialId, keyExpiresAt: scene.keyExpiresAt }
      : { signedIn: false };
    const startCode = (reauth = false) => {
      if (googleStarts.length > 0) return Promise.reject(rejection("busy"));
      requestCounter += 1;
      attemptCounter += 1;
      activeAttempts.set(attemptCounter, { secondFactorPending: false, reauth });
      return Promise.resolve({
        request: requestCounter,
        attempt: attemptCounter,
        verdict: "code-on-its-way",
        expiresAt: scene.now + 600_000,
        resendAt: scene.now + 60_000,
      });
    };
    return {
      startEmail: ({ email }) => {
        scene.sentEmails.push(email);
        return startCode();
      },
      startPhone: ({ phone }) => {
        scene.sentPhones.push(phone);
        if (!/^\+\d{7,15}$/.test(phone)) {
          requestCounter += 1;
          attemptCounter += 1;
          return Promise.resolve({ request: requestCounter, attempt: attemptCounter, verdict: "try-again", retry: "invalid-input" });
        }
        return startCode();
      },
      startGoogle: () => (googleStarts.length > 0 ? Promise.reject(rejection("busy"))
        : scene.googleStartFails ? Promise.reject(rejection("browser-unavailable"))
        : new Promise((answer, refuse) => {
          scene.googleVisits += 1;
          googleAttempt = ++attemptCounter;
          googleStarts.push(answer);
          scene.loseGoogleAnswer = () => { refuse(rejection("unavailable")); };
        })),
      upgradeMailLease: () => Promise.resolve({ request: ++requestCounter, attempt: ++attemptCounter, verdict: "account-confirmed" }),
      cancelMailLeaseUpgrade: () => Promise.resolve({ cancelled: true }),
      reauthenticate: (options) => {
        const email = "email" in options ? options.email : undefined;
        scene.googleReauthCalls.push({ method: options.method, ...(email === undefined ? {} : { email }) });
        if (options.method === "google") {
          requestCounter += 1;
          attemptCounter += 1;
          if (scene.googleReauthOutcome === "confirmed") {
            return Promise.resolve({ request: requestCounter, attempt: attemptCounter, verdict: "account-confirmed" });
          }
          if (scene.googleReauthOutcome === "cancelled") {
            return Promise.resolve({ request: requestCounter, attempt: attemptCounter, verdict: "ended", problem: "cancelled" });
          }
          return Promise.resolve({ request: requestCounter, attempt: attemptCounter, verdict: "try-again", retry: "unavailable" });
        }
        if (scene.now < reauthenticationAllowedAt) return Promise.reject(rejection("busy"));
        reauthenticationAllowedAt = scene.now + 60_000;
        return startCode(true);
      },
      resend: ({ attempt }) => {
        if (scene.signInResendRefusal !== undefined) return Promise.reject(rejection(scene.signInResendRefusal));
        return Promise.resolve({ request: ++requestCounter, attempt, verdict: "code-on-its-way", expiresAt: scene.now + 600_000, resendAt: scene.now + 60_000 });
      },
      verify: ({ attempt, code, method }) => {
        requestCounter += 1;
        const entry = activeAttempts.get(Number(attempt));
        if (!entry) return Promise.resolve({ request: requestCounter, attempt, verdict: "try-again", retry: "expired" });
        const settleConfirmed = () => {
          if (entry.reauth) {
            const held = scene.holdReauthentication;
            scene.holdReauthentication = undefined;
            const request = requestCounter;
            return Promise.resolve(held).then(() => ({ request, attempt, verdict: "account-confirmed" as const }));
          }
          scene.signedIn = true;
          const receipt = { request: requestCounter, attempt, verdict: "signed-in-as" as const, credentialId: scene.credentialId, google: "not-requested" as const };
          if (scene.emitSignInSettledOnVerify) {
            emit("signInSettled", receipt);
          }
          return Promise.resolve(receipt);
        };
        if (method !== undefined || entry.secondFactorPending) {
          if (String(code) !== scene.expectedSecondCode) {
            return Promise.resolve({ request: requestCounter, attempt, verdict: "try-again", retry: "wrong-code" });
          }
          return settleConfirmed();
        }
        if (String(code) !== scene.expectedCode) {
          return Promise.resolve({ request: requestCounter, attempt, verdict: "try-again", retry: "wrong-code" });
        }
        if (scene.nextCodeRequiresSecondFactor !== null) {
          entry.secondFactorPending = true;
          return Promise.resolve({ request: requestCounter, attempt, verdict: "factor-asked", factors: [scene.nextCodeRequiresSecondFactor], expiresAt: scene.now + 600_000 });
        }
        return settleConfirmed();
      },
      sendFactorCode: ({ attempt }) => {
        scene.factorTexts.push(Number(attempt));
        return scene.factorTextFails ? Promise.reject(rejection("unavailable")) : Promise.resolve({ attempt });
      },
      cancel: ({ attempt }) => {
        scene.signInCancelledAttempts.push(Number(attempt));
        if (googleStarts.length > 0) {
          const live = Number(attempt) === googleAttempt;
          if (live) for (const answer of googleStarts.splice(0)) answer({ request: ++requestCounter, attempt, verdict: "ended", problem: "cancelled" });
          return Promise.resolve({ cancelled: live });
        }
        activeAttempts.delete(Number(attempt));
        return Promise.resolve({ cancelled: scene.signInCancelReturnsFalse !== true });
      },
      signOut: async (options) => {
        scene.signOutCalls += 1;
        const expected = "expectedCredentialId" in options ? options.expectedCredentialId : undefined;
        scene.signOutCredential = expected;
        const held = scene.holdSignOut;
        scene.holdSignOut = undefined;
        await held;
        if (expected !== undefined && expected !== scene.credentialId) throw rejection("wrong-account");
        scene.signedIn = false;
        return { account: { signedIn: false } };
      },
      status: async ({ environment }) => {
        const held = scene.holdSignInStatus;
        scene.holdSignInStatus = undefined;
        await held;
        return {
          environment,
          methodsKnown: true,
          email: scene.methods.email,
          sms: scene.methods.sms,
          google: scene.methods.google,
          googleMode: "browser",
          account: currentAccount(),
        };
      },
      serviceInfo: ({ environment }) => Promise.resolve({ environment, outcome: "service_unavailable" }),
    };
  });

  const elizaCloudFake = plugin<ElizaCloudPlugin>(() => ({
    async request(request: NativeCloudRequest) {
      const { method, target, headers, body, expectedCredentialId } = request;
      if (target === "/api/v1/subscriptions/checkout" || target === "/api/v1/subscriptions/checkout/confirm" || target === "/api/v1/subscriptions/portal" ||
          /^\/api\/v1\/subscriptions\/upgrade\/cmd_[a-f0-9]{32}\/payment$/.test(target)) {
        scene.billingRequests.push(request);
      }
      if (target === "/api/v1/subscription/redeem" || target === "/api/v1/referrals/apply") {
        scene.codeCredentials.push(expectedCredentialId);
        if (expectedCredentialId !== scene.credentialId) throw rejection("sign-in-required");
        if (scene.expectedSubmittedCode !== undefined) {
          const sent = await readJsonBody(new Request(new URL(target, "http://cloud.phone"), { method, body }));
          if (sent.code !== scene.expectedSubmittedCode) throw rejection("invalid-request");
        }
      }
      if (target.startsWith("/api/v1/api-keys/")) throw rejection("not-listed");
      if (!scene.signedIn) throw rejection("sign-in-required");
      if (method === "GET" && target.startsWith("/api/v1/billing/invoices?")) {
        throw rejection("not-listed");
      }
      const response = await cloudAnswer(new Request(new URL(target, "http://cloud.phone"), {
        method,
        headers: { ...headers, ...(body === undefined ? {} : { "content-type": "application/json" }) },
        body,
      })).catch(() => { throw rejection("network"); });
      const held = scene.holdAccountReply;
      if (held && (typeof held.target === "string" ? held.target === target : held.target.test(target))) {
        scene.holdAccountReply = undefined;
        await held.wait;
      }
      const etag = response.headers.get("etag");
      const contentType = response.headers.get("content-type");
      const retryAfter = response.headers.get("retry-after");
      const cacheControl = response.headers.get("cache-control");
      return {
        status: response.status,
        body: toBase64(new Uint8Array(await response.arrayBuffer())),
        ...(etag === null ? {} : { etag }),
        ...(contentType === null ? {} : { contentType }),
        ...(retryAfter === null ? {} : { retryAfter }),
        ...(cacheControl === null ? {} : { cacheControl }),
      };
    },
    readGrant: () => Promise.reject(rejection("grant-unknown")),
    cancel: () => Promise.resolve({ cancelled: false }),
    openExternal: ({ url }) => {
      if (scene.openExternalFails) return Promise.reject(rejection("no-browser"));
      scene.openedExternalUrls.push(url);
      return Promise.resolve({ opened: true });
    },
  }));

  const elizaAgentFake = plugin<ElizaAgentPlugin, AgentEvents>((emit) => {
    let reviewedStop: AccountScene["pendingAgentStop"];
    let currentReview: string | undefined;
    scene.emitAgentStatus = (status) => emit("status", status);
    let epoch = scene.immediateAgentFailure === "config" || scene.immediateAgentFailure === "credential" ? 0 : 1;
    const currentStatus = (): AgentStatus => {
      const base = { available: scene.agentState !== "unavailable", epoch, requestBodyLimit: 1_048_576 } as const;
      if (scene.agentState === "failed") {
        return { ...base, state: "failed", failure: scene.agentFailure ?? "runtime" };
      }
      if (scene.agentState === "running") return { ...base, state: "running" };
      if (scene.agentState === "starting") return { ...base, state: "starting" };
      if (scene.agentState === "stopped" && scene.maskStoppedAgent) return { ...base, state: "failed", failure: "config" };
      if (scene.agentState === "stopped") return { ...base, state: "stopped" };
      return { ...base, state: "unavailable" };
    };
    const launch = async (fails: boolean, failure?: "storage" | "credential") => {
      await Promise.resolve();
      emit("status", currentStatus());
      await Promise.resolve();
      scene.agentFailure = fails ? failure : undefined;
      scene.agentState = fails ? "failed" : "running";
      emit("status", currentStatus());
    };
    return {
      getStatus: async () => {
        const snapshot = currentStatus();
        const held = scene.holdAgentStatus;
        if (held) {
          delete scene.holdAgentStatus;
          await held;
        }
        return snapshot;
      },
      start: (options?: { readonly resident?: boolean; readonly explicit?: boolean }) => {
        scene.agentStartCalls += 1;
        const answered = currentStatus();
        if (options?.resident === true) scene.agentResidentStarts.push(options.explicit);
        if (options?.resident === true && options.explicit === true) scene.agentOwnerStopped = false;
        if (scene.agentOwnerStopped) {
          return Promise.resolve({ available: false, state: "unavailable", epoch: 0, requestBodyLimit: answered.requestBodyLimit } as const);
        }
        if (scene.agentState === "failed" && scene.agentFailure === "storage") return Promise.resolve(answered);
        if (scene.immediateAgentFailure !== undefined) {
          scene.agentState = "failed";
          scene.agentFailure = scene.immediateAgentFailure;
          epoch = scene.immediateAgentFailure === "payload" ? epoch + 1 : 0;
          delete scene.immediateAgentFailure;
          return Promise.resolve(currentStatus());
        }
        const missingCredential = scene.requireCredentialForAgent === true && !scene.signedIn;
        const fails = missingCredential || scene.agentStartFailuresLeft > 0;
        if (!missingCredential && scene.agentStartFailuresLeft > 0) scene.agentStartFailuresLeft -= 1;
        epoch += 1;
        scene.agentFailure = undefined;
        scene.agentState = "starting";
        void launch(fails, missingCredential ? "credential" : undefined);
        return Promise.resolve(answered);
      },
      checkStop: ({ confirm, inspect }: { confirm: boolean; inspect: boolean }) => {
        if (scene.lostStopReads) {
          if (--scene.lostStopReads === 0) delete scene.lostStopReads;
          return Promise.reject(rejection("Stop read unavailable"));
        }
        if (inspect) return Promise.resolve({ purpose: scene.pendingAgentStop !== reviewedStop ? "retired" : "" });
        if (confirm && scene.settlingStop) {
          delete scene.settlingStop;
          return Promise.resolve({ purpose: "settling" });
        }
        if (confirm && scene.agentState === "stopped") delete scene.pendingAgentStop;
        if (!confirm) reviewedStop = scene.pendingAgentStop;
        return Promise.resolve({ purpose: scene.pendingAgentStop ?? "" });
      },
      stop: (options?: { readonly temporary?: boolean; readonly resident?: boolean; readonly erasing?: boolean; readonly cancelledJoin?: boolean }) => {
        scene.agentStopCalls += 1;
        const answered = currentStatus();
        if (options?.resident) {
          if (reviewedStop !== scene.pendingAgentStop) return Promise.resolve({ ...answered, state: "unavailable", available: false } as const);
          const purpose = options.temporary ? (options.cancelledJoin ? "JoinedChange" : "ForChange") : options.erasing ? "Erased" : "Cancelled";
          if (reviewedStop && reviewedStop !== purpose && purpose !== "Erased") {
            return Promise.resolve({ ...answered, state: "unavailable", available: false } as const);
          }
          scene.pendingAgentStop = purpose;
          reviewedStop = scene.pendingAgentStop;
        }
        if (scene.agentStopRefused) return Promise.resolve(answered);
        if (options?.temporary !== true) scene.agentOwnerStopped = true;
        const held = scene.holdAgentStop;
        scene.holdAgentStop = undefined;
        if (held !== undefined) {
          void held.then(() => {
            scene.agentState = "stopped";
            emit("status", currentStatus());
          });
          return Promise.resolve(answered);
        }
        scene.agentState = "stopped";
        emit("status", currentStatus());
        return Promise.resolve(answered);
      },
      restart: () => {
        if (!scene.agentOwnerStopped) scene.agentState = "running";
        return Promise.resolve(currentStatus());
      },
      request: (route) => scene.agentRequest?.(route) ?? Promise.resolve({ status: 200, data: { ready: scene.agentState === "running" } }),
      requestStream: ({ id }) => {
        if (scene.agentStreamEnd) emit("streamEnd", { id, kind: scene.agentStreamEnd() });
        return Promise.resolve({ id });
      },
      abort: () => Promise.resolve({ aborted: false }),
      subscribeEvents: ({ id }) => Promise.resolve({ id }),
      unsubscribeEvents: () => Promise.resolve({ aborted: false }),
      ...unavailableWalletKeys,
      ...unavailableMessagesReview,
      reviewRecovery: () => {
        if (scene.agentState !== "failed" || scene.agentFailure !== "storage" || scene.retainedRecords <= 0) {
          return Promise.resolve({ kind: "unavailable" });
        }
        scene.recoveryReviews += 1;
        currentReview = `${epoch}.check-${scene.recoveryReviews}`;
        return Promise.resolve({ kind: "reviewable", reviewToken: currentReview, retainedCount: scene.retainedRecords });
      },
      archiveRecovery: ({ reviewToken }) => {
        scene.recoveryArchives.push(reviewToken);
        if (reviewToken !== currentReview || scene.agentState !== "failed" || scene.agentFailure !== "storage" || scene.retainedRecords <= 0) {
          return Promise.resolve({ kind: "unavailable" });
        }
        currentReview = undefined;
        const count = scene.archivedRecords > 0 ? scene.archivedRecords : scene.retainedRecords;
        if (count <= scene.retainedRecords) scene.retainedRecords -= count;
        if (scene.retainedRecords === 0) {
          scene.agentFailure = undefined;
          scene.agentState = "stopped";
        }
        return Promise.resolve({ kind: "archived", archivedCount: count });
      },
    };
  });

  const alphaDeviceFake: Faked = () => ({
    takeBillingReturn: () => takeBillingReturn(scene.checkout),
    haptic: () => Promise.resolve(),
    recommendedTimeout: () => Promise.resolve({ timeoutMs: 5000 }),
    setSystemBarAppearance: () => Promise.resolve(),
    setAgentGoogleConsent: (consent: { gmailChanges: boolean; calendarEdits: boolean; driveChanges: boolean; expectedCredentialId?: string }) => {
      scene.agentConsentCalls.push(consent);
      const stale = consent.expectedCredentialId !== undefined && consent.expectedCredentialId !== scene.credentialId;
      return stale || scene.agentConsentRefused ? Promise.reject(new Error("consent refused")) : Promise.resolve();
    },
    diagnosticsFacts: () => Promise.resolve({}),
    copyText: () => Promise.resolve(),
  });

  const elizaWiFiFake: Faked = () => ({
    getConnectivity: async () => {
      await scene.connectivityGate;
      return { online: scene.online, validated: scene.online, captivePortal: false, ssid: null };
    },
    connectivity: () => Promise.resolve({ online: scene.online, transport: scene.online ? "wifi" : "none" }),
  });

  return {
    ...(scene.phoneSignIn ? { ElizaSignIn: elizaSignInFake } : {}),
    ...(scene.preferences ? { AlphaPreferences: scene.preferences } : {}),
    ...(scene.localLlm ? { AlphaLocalLlm: scene.localLlm } : {}),
    ...(scene.providerKeys ? { AlphaProviderKeys: scene.providerKeys } : {}),
    ElizaCloud: elizaCloudFake,
    ElizaAgent: elizaAgentFake,
    AlphaDevice: alphaDeviceFake,
    ElizaWiFi: elizaWiFiFake,
  };
}

/** Builds a test Platform layer wired to AccountScene's native plugins, Cloud routes, and TestClock. */
export function accountPlatform(scene: AccountScene): Layer.Layer<Platform | TestClock.TestClock> {
  const plugged = Layer.effectDiscard(Effect.acquireRelease(Effect.sync(() => plugIn(accountPlugins(scene))), (unplug) => Effect.sync(unplug)));
  const platform = Layer.provide(phonePlatform(), plugged);
  const clock = Layer.provideMerge(Layer.effectDiscard(TestClock.setTime(scene.now)), TestClock.layer());
  return Layer.provideMerge(platform, clock);
}

// @vitest-environment happy-dom
import { type Context, Effect, Exit, Layer, Schema, Stream } from "effect";
import * as KeyValueStore from "effect/persistence/KeyValueStore";
import { TestClock } from "effect/testing";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as Resident from "../gen/app__account.effect.vibe";
import * as Billing from "../gen/app__account__billing.effect.vibe";
import * as Binding from "../gen/app__account__binding.effect.vibe";
import * as PlanChange from "../gen/app__account__change.effect.vibe";
import * as Codes from "../gen/app__account__codes.effect.vibe";
import * as GoogleLinks from "../gen/app__account__google.effect.vibe";
import * as Outside from "../gen/app__account__outside.ts";
import * as Plan from "../gen/app__account__plan.effect.vibe";
import * as Provider from "../gen/app__account__provider.effect.vibe";
import * as Records from "../gen/app__account__records.effect.vibe";
import * as Session from "../gen/app__account__session.effect.vibe";
import * as SignIn from "../gen/app__account__signIn.effect.vibe";
import * as Pages from "../gen/app__settings.effect.vibe";
import * as Shell from "../gen/app__shell.effect.vibe";
import * as Layers from "../gen/app__shell__layers.effect.vibe";
import * as UpdatePage from "../gen/app__update__page.effect.vibe";
import { allowanceOwner, allowanceSpent } from "../src/account/allowance.vibe";
import { accountMachines, sheetCommerce } from "../src/account/account.vibe";
import { choosePurchase, storedBilling } from "../src/account/billing.vibe";
import { AccountShelf } from "../src/account/bridge.vibe";
import { beginBillingVerification, ChangeReviewPort, chooseChange, confirmReviewedChange, dismissReviewedChange, manageSubscription, payInvoice, settleBillingVerification } from "../src/account/change.vibe";
import { checkCodePlan, readReferral, submitCode, visibleCodes } from "../src/account/codes.vibe";
import { accountProfile, closeCatalog, openAccount, openCatalog, profileShelf } from "../src/account/profile.vibe";
import { From, rooted, together, untimed, whole } from "../src/runtime/index.vibe";
import { seen } from "./alpha.tsx";
import { type AccountScene, accountPlatform, accountScene, makeSnapshot } from "./fakes/account.ts";

const cleanups: Array<() => Promise<void>> = [];

afterEach(async () => {
  while (cleanups.length > 0) {
    const finish = cleanups.pop();
    if (finish) await finish();
  }
  localStorage.clear();
  sessionStorage.clear();
});

async function startAccountRuntime(overrides: Partial<AccountScene> = {}) {
  const scene = accountScene(overrides);
  const stack = Layer.provideMerge(
    whole(together(
      Shell.machine(),
      Layers.machine(),
      Pages.machine(),
      UpdatePage.machine(),
      accountProfile,
      accountMachines,
    )),
    accountPlatform(scene),
  );
  const root = rooted(stack);
  cleanups.push(() => root.dispose());
  await root.runtime.runPromise(Effect.void);

  type AccountEnv = Layer.Success<typeof stack>;
  const wait = <I extends AccountEnv, S>(
    key: Context.Key<I, { readonly changes: Stream.Stream<S> }>,
    matches: (state: S) => boolean,
  ): Promise<S> =>
    root.runtime.runPromise(
      Effect.flatMap(key, (machine) =>
        Stream.runHead(Stream.filter(machine.changes, matches)).pipe(
          Effect.map((found) => {
            if (found._tag !== "Some") throw new Error("machine stream ended before matching state");
            return found.value;
          }),
        ),
      ),
    );

  const stepClock = async (ms: number) => {
    scene.now += ms;
    await root.runtime.runPromise(TestClock.adjust(ms));
  };

  return { scene, runtime: root.runtime, wait, stepClock };
}

async function startSignedInAccount(overrides: Partial<AccountScene> = {}) {
  const started = await startAccountRuntime(overrides);
  const signedIn = await started.wait(Session.Machine, (s) => s.known && s.account > 0);
  return { ...started, signIn: Session.currentSignIn(signedIn) };
}

async function reportProvider(
  started: Awaited<ReturnType<typeof startAccountRuntime>>,
  fields: { readonly mode: "CloudAi" | "OwnKey"; readonly text: boolean; readonly voice: boolean; readonly revision: number },
) {
  await started.wait(Resident.Machine, (s) => s.phase === "Up");
  await started.wait(Provider.Machine, (s) => s.report.status === "Loaded");
  const asked = await started.runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "askReport" })));
  return started.runtime.runPromise(
    Provider.Machine.use((m) => m.send({ type: "reported", ticket: asked.state.report.ticket, ok: true, ...fields })),
  );
}

function deferred() {
  let release!: () => void;
  const promise = new Promise<void>((resolve) => {
    release = resolve;
  });
  return { promise, release };
}

async function compactAccount(scene: AccountScene) {
  const root = rooted(Layer.provideMerge(whole(together(
    Shell.machine(), Layers.machine(), Pages.machine(), accountProfile, sheetCommerce,
  )), accountPlatform(scene)));
  cleanups.push(() => root.dispose());
  const { runtime } = root;
  const shelf = await runtime.runPromise(profileShelf);
  await runtime.runPromise(Shell.Machine.use((m) => m.send({ type: "openView", view: "Settings" })));
  const open = async () => {
    await runtime.runPromise(openAccount("Settings"));
    await vi.waitFor(() => expect(shelf.snapshot()).toMatchObject({ tag: "Read", plan: { tag: "PlanRead" } }));
    await runtime.runPromise(openCatalog());
    return vi.waitFor(() => {
      const catalog = shelf.catalog();
      if (!catalog?.buyer) throw new Error("Plans have no current owner");
      return { ...catalog, buyer: catalog.buyer };
    });
  };
  const catalog = await open();
  const reopen = async () => {
    await runtime.runPromise(Layers.Machine.use((m) => m.send({ type: "closeLayer", id: "account" })));
    await vi.waitFor(() => expect(shelf.catalog()).toBeUndefined());
    expect((await open()).ticket).toBeGreaterThan(catalog.ticket);
  };
  return { runtime, shelf, catalog, reopen };
}

describe("Account story specifications", () => {
  it('never releases a newer unknown code from an earlier plan check (spec/app/account/codes.md, "Story: Keep codes to their sign-in")', async () => {
    const scene = accountScene();
    const first = Codes.applyReferral(Codes.bind(Codes.initial, scene.credentialId), "first", 1, "ByOwner", false).state;
    const lost = Codes.referralApplied(first, first.apply.id, "CodeUnknown").state;
    const root = rooted(Layer.merge(Codes.machine(lost), accountPlatform(scene)));
    cleanups.push(() => root.dispose());
    const { runtime } = root;
    const codes = await runtime.runPromise(Codes.Machine);
    const gate = deferred();
    scene.holdSnapshot = gate.promise;
    const checked = runtime.runPromise(checkCodePlan());
    try {
      await vi.waitFor(() => expect(scene.holdSnapshot).toBeUndefined());
      await runtime.runPromise(codes.send({ type: "planAnswered" }));
      const next = await runtime.runPromise(codes.send({ type: "redeem", signIn: 1, code: "second", origin: "ByOwner", elsewhere: false }));
      await runtime.runPromise(codes.send({ type: "redeemed", attempt: next.state.redeem.id, ok: false, known: false }));
    } finally {
      gate.release();
    }
    await checked;
    expect((await runtime.runPromise(codes.get())).unsettled).toBe(true);
    await runtime.runPromise(checkCodePlan());
    const settled = await runtime.runPromise(codes.get());
    expect(settled.unsettled).toBe(false);
    expect(Codes.canRedeem(settled, "second", 1, "ByOwner", false)).toBe(false);
  });

  it('allows only the eligible owner to manage billing (spec/app/account/billing.md, "Only the signed-in owner can open the billing portal for an eligible account")', async () => {
    const { scene, runtime, wait, signIn } = await startSignedInAccount();
    await wait(Plan.Machine, (p) => p.standing === "Member");
    const event = { type: "manageBilling", signIn, origin: "ByOwner", elsewhere: false, eligible: true, now: untimed } as const;
    for (const denied of [{ origin: "ByCard" }, { origin: "ByAgent" }, { eligible: false }, { elsewhere: true }, { signIn: 0 }] as const) {
      expect(Exit.isFailure(await runtime.runPromiseExit(Billing.Machine.use((m) => m.send({ ...event, ...denied }))))).toBe(true);
    }
    expect(scene.billingRequests).toEqual([]);
    await runtime.runPromise(Billing.Machine.use((m) => m.send(event)));
    await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual(["https://billing.stripe.com/portal"]));
    expect(Exit.isFailure(await runtime.runPromiseExit(Billing.Machine.use((m) => m.send(event))))).toBe(true);
    const returned = await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "resumed", now: untimed })));
    expect(returned.state).toMatchObject({ goal: "Portal", visit: { open: false }, pending: false, notice: "Quiet" });
    expect(returned.out).toEqual([{ tag: "CheckPlan" }]);
    expect(scene.billingRequests).toHaveLength(1);
    const [portal] = scene.billingRequests;
    expect(portal).toMatchObject({ target: "/api/v1/subscriptions/portal", expectedSessionCredentialId: scene.credentialId });
    expect(portal.expectedCredentialId).toBeUndefined();
    expect(portal.body).toBeUndefined();
  });

  it.each(["redeem", "applyReferral"] as const)('rejects a delayed %s from a retired Settings visit (spec/app/account/codes.md, "Story: Keep codes to their sign-in")', async (kind) => {
    const scene = accountScene();
    const { runtime, shelf, reopen } = await compactAccount(scene);
    const page = shelf.snapshot();
    if (page.tag !== "Read" || page.codeVisit === undefined) throw new Error("Missing code visit");
    const gate = deferred();
    scene.holdAccountReply = { target: "/api/v1/user", wait: gate.promise };
    const attempt = runtime.runPromise(submitCode(page.codeVisit, kind === "redeem" ? "ABCD-2345-EFGH-6789" : "FRIEND-2026", kind));
    try {
      await vi.waitFor(() => expect(scene.holdAccountReply).toBeUndefined());
      if (kind === "redeem") scene.credentialId = "replacement";
      await reopen();
    } finally {
      gate.release();
    }
    expect(await attempt).toBe(false);
    expect(await runtime.runPromise(submitCode(page.codeVisit, "FRIEND-2026", "applyReferral"))).toBe(false);
    expect(scene.codeCredentials).toEqual([]);
  });

  it.each(["replaced", "outage"] as const)('reconciles referral visibility when the plan read is unconfirmed (%s) (spec/app/account/codes.md, "Story: Keep codes to their sign-in")', async (result) => {
    const scene = accountScene();
    const { runtime, shelf } = await compactAccount(scene);
    const gate = deferred();
    scene.holdSnapshot = gate.promise;
    if (result === "outage") scene.snapshotStatus = 503;
    shelf.refresh();
    const current = () => runtime.runPromise(Codes.Machine.use((m) => m.get()));
    let visit: number;
    try {
      visit = await vi.waitFor(() => {
        const page = shelf.snapshot();
        if (scene.holdSnapshot !== undefined || page.tag !== "Read" || page.plan?.tag !== "CheckingPlan" || page.codeVisit === undefined) {
          throw new Error("Waiting for plan check");
        }
        return page.codeVisit;
      });
      await runtime.runPromise(readReferral(visit));
      await vi.waitFor(async () => expect((await current()).referral.status).toBe("Loaded"));
      if (result === "replaced") scene.credentialId = "replacement";
    } finally {
      gate.release();
    }
    await vi.waitFor(() => expect(shelf.snapshot()).toMatchObject({ tag: "Read", plan: { tag: "PlanUnavailable" } }));
    const expected = result === "replaced" ? undefined : { code: scene.referral.code };
    expect(await runtime.runPromise(visibleCodes(visit, await current()))).toEqual(expected);
    expect(shelf.snapshot()).toMatchObject({ codeVisit: result === "replaced" ? undefined : visit });
  });

  it('retires a delayed referral before a fresh explicit read by the same owner (spec/app/account/codes.md, "Story: Share or apply a referral")', async () => {
    const scene = accountScene();
    const { runtime, shelf, reopen } = await compactAccount(scene);
    const current = () => runtime.runPromise(Codes.Machine.use((m) => m.get()));
    const page = shelf.snapshot();
    if (page.tag !== "Read" || page.codeVisit === undefined) throw new Error("Missing code visit");
    const gate = deferred();
    scene.holdAccountReply = { target: "/api/v1/referrals", wait: gate.promise };
    try {
      await runtime.runPromise(readReferral(page.codeVisit));
      await vi.waitFor(() => expect(scene.holdAccountReply).toBeUndefined());
      const old = (await current()).referral;
      expect(old.status).toBe("Loading");
      await reopen();
      const freshVisit = await vi.waitFor(() => {
        const fresh = shelf.snapshot();
        if (fresh.tag !== "Read" || fresh.plan?.tag !== "PlanRead" || fresh.codeVisit === undefined) throw new Error("Missing fresh code visit");
        expect(fresh.codeVisit).not.toBe(page.codeVisit);
        return fresh.codeVisit;
      });
      expect(await runtime.runPromise(visibleCodes(page.codeVisit, await current()))).toBeUndefined();
      await runtime.runPromise(readReferral(page.codeVisit));
      expect((await current()).referral).toMatchObject({ status: "Idle", ticket: old.ticket });
      scene.referral = { ...scene.referral, code: "NEW-REF" };
      await runtime.runPromise(readReferral(freshVisit));
      await vi.waitFor(async () => expect((await current()).referral.status).toBe("Loaded"));
      const latest = await current();
      expect(Codes.canReferralRead(latest, old.ticket)).toBe(false);
      expect(latest.referral.ticket).toBeGreaterThan(old.ticket);
      expect(await runtime.runPromise(visibleCodes(page.codeVisit, latest))).toBeUndefined();
      expect(await runtime.runPromise(visibleCodes(freshVisit, latest))).toEqual({ code: "NEW-REF" });
    } finally {
      gate.release();
    }
  });

  it.each(["allowed", "reauth", "replaced", "reopened", "collapsed"] as const)('binds a compact billing portal to the native owner (%s) (spec/app/account/billing.md, "Story: Keep billing to its sign-in")', async (outcome) => {
    const scene = accountScene({ portalStatus: outcome === "reauth" ? 428 : 200 });
    const { runtime, shelf, catalog, reopen } = await compactAccount(scene);
    if (!scene.snapshot.subscription) throw new Error("Expected a paid plan");
    const gate = deferred();
    scene.holdPortal = gate.promise;
    try {
      expect(await runtime.runPromise(manageSubscription(catalog.buyer, scene.snapshot.subscription, catalog.ticket))).toBe(true);
      await vi.waitFor(() => expect(scene.holdPortal).toBeUndefined());
      expect(scene.billingRequests[0]).toMatchObject({ target: "/api/v1/subscriptions/portal", expectedSessionCredentialId: scene.credentialId });
      window.dispatchEvent(new Event("alpha-billing-return"));
      await runtime.runPromise(TestClock.adjust(1));
      expect(await runtime.runPromise(Billing.Machine.use((m) => m.get()))).toMatchObject({ goal: "Portal", visit: { open: true } });
      if (outcome === "replaced") scene.credentialId = "replacement";
      if (outcome === "reopened") await reopen();
      if (outcome === "collapsed") await runtime.runPromise(closeCatalog(shelf.publishCatalog));
    } finally {
      gate.release();
    }
    if (outcome === "allowed") {
      await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual(["https://billing.stripe.com/portal"]));
    } else {
      await vi.waitFor(async () => expect(await runtime.runPromise(Billing.Machine.use((m) => m.get()))).toMatchObject({
        visit: { open: false }, notice: "BrowserUnopened",
      }));
      expect(scene.openedExternalUrls).toEqual([]);
    }
    expect(scene.billingRequests).toHaveLength(1);
  });

  it('keeps the original checkout but never launches it from a reopened sheet (spec/app/account/billing.md, "Story: Pay in the browser")', async () => {
    const scene = accountScene({ confirmCheckoutStatus: "open" });
    scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "free" });
    const { runtime, catalog, shelf, reopen } = await compactAccount(scene);
    const offer = catalog.offers.find((offer) => offer.key === "plus_monthly");
    if (!offer) throw new Error("Expected a Plus offer");
    const review = await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "reviewPlan", tier: "Plus", ticket: catalog.ticket })));
    const gate = deferred();
    scene.holdAccountReply = { target: "/api/v1/subscriptions/checkout", wait: gate.promise };
    try {
      await runtime.runPromise(choosePurchase(catalog, offer, review.state.reviewNumber, shelf.refresh));
      await vi.waitFor(() => expect(scene.holdAccountReply).toBeUndefined());
      await reopen();
    } finally {
      gate.release();
    }
    await vi.waitFor(async () => expect(await runtime.runPromise(Billing.Machine.use((m) => m.get()))).toMatchObject({
      goal: "Subscribe", visit: { open: false }, notice: "BrowserUnopened", pending: true,
    }));
    expect(scene.openedExternalUrls).toEqual([]);
    await vi.waitFor(() => expect(scene.billingRequests.map((request) => request.target)).toEqual([
      "/api/v1/subscriptions/checkout", "/api/v1/subscriptions/checkout/confirm",
    ]));
  });

  it(`reports a missing invoice without opening a portal (spec/app/account/billing.md, "A payment a plan change needs opens Stripe's invoice page")`, async () => {
    const { scene, runtime, wait } = await startSignedInAccount();
    await wait(Plan.Machine, (p) => p.standing === "Member");
    await runtime.runPromise(Billing.Machine.use((m) => m.send({ type: "payInvoice", now: untimed })));
    await vi.waitFor(async () => expect(await runtime.runPromise(Billing.Machine.use((m) => m.get()))).toMatchObject({
      goal: "Pay", visit: { open: false }, notice: "BrowserUnopened",
    }));
    expect(scene.billingRequests).toEqual([]);
    expect(scene.openedExternalUrls).toEqual([]);
  });

  it.each(["Upgrade", "Cancel"] as const)('refuses an old decision for another %s review of the same subscription (spec/app/account/change.md, "Story: Change or cancel my plan")', async (choice) => {
    const scene = accountScene({});
    const { runtime } = await compactAccount(scene);
    const subscription = scene.snapshot.subscription;
    if (!subscription) throw new Error("Expected a paid plan");
    const machine = await runtime.runPromise(PlanChange.Machine);
    const ask = async () => {
      expect(await runtime.runPromise(chooseChange(choice, subscription))).toBe(true);
      if ((await runtime.runPromise(machine.get())).notice === "ConfirmItIsYou") {
        expect(await runtime.runPromise(beginBillingVerification())).toMatchObject({ tag: "EnterCode" });
        expect(await runtime.runPromise(settleBillingVerification(scene.expectedCode))).toEqual({ tag: "Verified" });
      }
      const kind = choice === "Upgrade" ? "change" : "leave";
      const shown = await vi.waitFor(async () => {
        const review = (await runtime.runPromise(machine.get()))[kind];
        expect(review.showing).toBe(true);
        return review.shown;
      });
      const view = await runtime.runPromise(ChangeReviewPort.use((port) => port.get()));
      return { kind, shown, view } as const;
    };
    const first = await ask();
    const delayed = confirmReviewedChange(first);
    expect(await runtime.runPromise(dismissReviewedChange(first))).toBe(true);
    const next = await ask();
    expect(next.shown).toBeGreaterThan(first.shown);
    expect(await runtime.runPromise(delayed)).toBe(false);
    expect(await runtime.runPromise(dismissReviewedChange(first))).toBe(false);
    expect((await runtime.runPromise(machine.get()))[next.kind].showing).toBe(true);
    expect(scene.changeRequests).toBe(0);
    expect(await runtime.runPromise(confirmReviewedChange(next))).toBe(true);
    if (choice === "Upgrade") await vi.waitFor(() => expect(scene.changeRequests).toBe(1));
    else expect((await runtime.runPromise(machine.get())).notice).toBe("ConfirmItIsYou");
  });

  // spec/app/account/change.md, "Story: Change or cancel my plan"; spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/billing.md, "Story: Keep billing to its sign-in"
  it.each(["returned", "waiting", "replaced", "reopened", "unopened", "wrong origin"] as const)("keeps a compact upgrade invoice in its own billing visit (%s)", async (outcome) => {
    const scene = accountScene({ planChangeOutcome: "awaiting_payment", openExternalFails: outcome === "unopened" });
    if (outcome === "wrong origin") scene.planChangeFault = "wrong invoice origin";
    const { runtime, catalog, reopen } = await compactAccount(scene);
    const subscription = scene.snapshot.subscription;
    if (!subscription) throw new Error("Expected a paid plan");
    const billing = await runtime.runPromise(Billing.Machine);
    const change = await runtime.runPromise(PlanChange.Machine);
    expect(await runtime.runPromise(chooseChange("Upgrade", subscription))).toBe(true);
    expect(await runtime.runPromise(beginBillingVerification())).toMatchObject({ tag: "EnterCode" });
    expect(await runtime.runPromise(settleBillingVerification(scene.expectedCode))).toEqual({ tag: "Verified" });
    await vi.waitFor(async () => expect((await runtime.runPromise(change.get())).step).toBe("Quoted"));
    const gate = deferred();
    scene.holdAccountReply = { target: /^\/api\/v1\/subscriptions\/upgrade\/cmd_[a-f0-9]{32}\/payment$/, wait: gate.promise };
    try {
      const view = await runtime.runPromise(ChangeReviewPort.use((port) => port.get()));
      const shown = (await runtime.runPromise(change.get())).change.shown;
      expect(await runtime.runPromise(confirmReviewedChange({ view, kind: "change", shown }))).toBe(true);
      await vi.waitFor(() => expect(scene.holdAccountReply).toBeUndefined());
      expect(await runtime.runPromise(billing.get())).toMatchObject({ goal: "Pay", visit: { open: true }, pending: false });
      const state = await runtime.runPromise(change.get());
      expect(state.notice).toBe("FinishPayment");
      await runtime.runPromise(payInvoice(state.attempt.id, catalog.ticket));
      expect(scene.billingRequests).toHaveLength(1);
      expect(scene.billingRequests[0]).toMatchObject({
        target: `/api/v1/subscriptions/upgrade/${scene.changeCommand?.commandId}/payment`,
        expectedSessionCredentialId: scene.credentialId,
      });
      if (outcome === "replaced") scene.credentialId = "replacement";
      if (outcome === "reopened") await reopen();
    } finally {
      gate.release();
    }
    if (outcome !== "returned" && outcome !== "waiting") {
      await vi.waitFor(async () => expect(await runtime.runPromise(billing.get())).toMatchObject({
        visit: { open: false }, notice: "BrowserUnopened",
      }));
      expect(scene.openedExternalUrls).toEqual([]);
      if (outcome !== "unopened") return;
      scene.openExternalFails = false;
      await runtime.runPromise(payInvoice((await runtime.runPromise(change.get())).attempt.id, catalog.ticket));
    }
    await vi.waitFor(() => expect(scene.openedExternalUrls).toEqual(["https://invoice.stripe.com/i/upgrade"]));
    expect(await runtime.runPromise(billing.get())).toMatchObject({ visit: { open: true }, notice: "Quiet" });
    const command = scene.changeCommand;
    if (!command) throw new Error("Expected the reviewed upgrade");
    if (outcome !== "waiting") {
      const revision = subscription.revision + 1;
      scene.changeCommand = { ...command, status: "succeeded", resultRevision: revision };
      scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "pro_monthly", revision });
    }
    await seen(false, true);
    await vi.waitFor(async () => expect(await runtime.runPromise(billing.get())).toMatchObject({
      goal: "Pay", visit: { open: false }, pending: false, notice: "Quiet",
    }));
    await vi.waitFor(async () => expect((await runtime.runPromise(change.get())).notice).toBe(
      outcome === "waiting" ? "FinishPayment" : "Quiet",
    ));
    expect(scene.changeRequests).toBe(1);
    expect(scene.billingRequests).toHaveLength(outcome === "unopened" ? 2 : 1);
  });

  it.each(["Fund", "Subscribe"] as const)('recovers an earlier %s visit without replaying it (spec/app/account/billing.md, "Story: Keep billing to its sign-in")', async (goal) => {
    const key = "alpha/app/account/billing@1";
    const earlier = {
      ...Billing.initial, goal, amount: 35, visit: { number: 7, at: 50, open: true, orphan: false },
      ...(goal === "Subscribe" ? { pending: true, pendingEnds: 20_000, checkout: { signIn: 9, command: "cmd", session: "cs_7" }, confirm: { id: 4, outcome: "Sent" } } : {}),
    };
    const restarted = await Effect.runPromise(Effect.gen(function* () {
      const store = yield* KeyValueStore.KeyValueStore;
      yield* store.set(key, JSON.stringify(earlier));
      return yield* Billing.Machine.use((m) => m.send({ type: "restart" })).pipe(Effect.provide(storedBilling(key)));
    }).pipe(Effect.provide(KeyValueStore.layerMemory)));
    expect(restarted.state).toMatchObject({
      goal: goal === "Fund" ? "Portal" : "Subscribe", visit: { number: 7, open: false, orphan: true },
      pending: false, checkout: Billing.noCheckout, unsettled: goal === "Subscribe",
      confirm: goal === "Subscribe" ? { id: 4, outcome: "Unknown" } : Billing.initial.confirm,
    });
    expect(restarted.state).not.toHaveProperty("amount");
    expect(restarted.out).toEqual([{ tag: "CheckPlan" }]);
  });

  it('isolates plan changes per sign-in, marks interrupted attempts unknown on restart, and wipes on erase (spec/app/account/change.md, "Story: Keep plan changes to their sign-in")', async () => {
    const { runtime, wait } = await startAccountRuntime({ planChangeOutcome: "succeeded" });
    await wait(Session.Machine, (s) => s.known && s.account > 0);
    await wait(Plan.Machine, (s) => s.standing === "Member");

    const requested = await runtime.runPromise(
      PlanChange.Machine.use((m) => m.send({ type: "reviewChange", tier: "Pro", member: true, tierNow: "Plus", revision: 1, authorized: true, elsewhere: false })),
    );
    expect(requested.state.step).toBe("Quoting");
    const quoted = await wait(PlanChange.Machine, (s) => s.step === "Quoted");
    expect(quoted.quote).toBeGreaterThan(0);

    const settling = await runtime.runPromise(
      PlanChange.Machine.use((m) => m.send({ type: "confirmChange", now: untimed, authorized: true })),
    );
    expect(settling.state.step).toBe("Settling");
    expect(settling.state.attempt.outcome).toBe("Sent");
    const sentAttempt = settling.state.attempt.id;

    const restarted = await runtime.runPromise(PlanChange.Machine.use((m) => m.send({ type: "restart" })));
    expect(restarted.state.step).toBe("Idle");
    expect(restarted.state.unsettled).toBe(true);
    expect(restarted.state.notice).toBe("OutcomeUnknown");
    expect(PlanChange.canReviewChange(restarted.state, "Pro", true, "Plus", 2, true, false)).toBe(false);

    const switched = await runtime.runPromise(PlanChange.Machine.use((m) => m.send({ type: "reset", signIn: 2 })));
    expect(switched.state.step).toBe("Idle");
    expect(switched.state.unsettled).toBe(false);
    expect(switched.state.notice).toBe("Quiet");
    expect(PlanChange.canConcluded(switched.state, sentAttempt)).toBe(false);

    const erased = await runtime.runPromise(PlanChange.Machine.use((m) => m.send({ type: "erase" })));
    expect(erased.state.step).toBe("Idle");
    expect(erased.state.unsettled).toBe(false);
    expect(erased.state.notice).toBe("Quiet");
    expect(PlanChange.canConcluded(erased.state, sentAttempt)).toBe(false);
  });

  it('scopes Google links to the active sign-in, preserves links across restart, and forgets all on sign-out or erase (spec/app/account/google.md, "Story: Keep Google to its sign-in")', async () => {
    const { scene, runtime, wait, signIn } = await startSignedInAccount();

    const listed = await wait(GoogleLinks.Machine, (s) => s.list.status === "Loaded" && s.links.length === 1);
    const linkId = listed.links[0].id;
    expect(GoogleLinks.mayRead(listed, linkId)).toBe(true);

    const visiting = await runtime.runPromise(
      GoogleLinks.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: true, driveRead: false, driveWrite: false, signIn, origin: "ByOwner", now: untimed })),
    );
    expect(visiting.state.tab.open).toBe(true);
    const oldTab = visiting.state.tab.number;

    const restarted = await runtime.runPromise(GoogleLinks.Machine.use((m) => m.send({ type: "restart", signIn })));
    expect(restarted.state.links).toHaveLength(1);
    expect(restarted.state.tab.open).toBe(false);
    expect(restarted.state.tab.orphan).toBe(true);

    await wait(GoogleLinks.Machine, (s) => s.list.status === "Loaded");
    await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "askSignOut", origin: "ByOwner" })));
    await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "confirmSignOut", busy: false, now: untimed })));

    const signedOutGoogle = await wait(GoogleLinks.Machine, (s) => s.links.length === 0 && !s.tab.open);
    expect(GoogleLinks.canReturned(signedOutGoogle, oldTab)).toBe(false);
    expect(scene.signOutCalls).toBe(1);
    await vi.waitFor(async () => {
      const shelf = await runtime.runPromise(AccountShelf.use((s) => Effect.sync(() => s.snapshot())));
      expect(shelf.forgottenMailAccounts).toContain(linkId);
    });

    const erased = await runtime.runPromise(GoogleLinks.Machine.use((m) => m.send({ type: "erase" })));
    expect(erased.state.links).toEqual([]);
  });

  // spec/app/account/index.md, "A down agent that failed is started again after 3, 10, 30 and then 60 seconds, four times at most"
  it.each([false, true])("keeps the retry deadline across a clock rollback unless held (%s)", async (hold) => {
    const { scene, runtime, wait, stepClock } = await startAccountRuntime({ agentState: "stopped", agentStartFailuresLeft: 1 });
    const first = await wait(Resident.Machine, (s) => s.phase === "Down" && s.why === "StartFailed");
    expect(scene.agentResidentStarts).toEqual([false]);
    await stepClock(1);
    scene.now -= 60_000;
    await runtime.runPromise(TestClock.setTime(scene.now));
    if (hold) await runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "hold" }, From.signInChange)));
    await stepClock(Resident.wait(0) - 2);
    await seen(false, true);
    expect(scene.agentResidentStarts).toEqual([false]);
    await stepClock(1);
    await seen(false, true);
    if (hold) {
      await stepClock(60_000);
      expect(await runtime.runPromise(Resident.Machine.use((m) => m.get()))).toMatchObject({
        phase: "Down", forSignIn: true, why: "ForChange", launch: first.launch,
      });
      expect(scene.agentResidentStarts).toEqual([false]);
      await runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "release" }, From.signInChange)));
    }
    const up = await wait(Resident.Machine, (s) => s.phase === "Up");
    expect(up.launch).toBe(first.launch + 1);
    expect(scene.agentResidentStarts).toEqual([false, false]);
  });

  it('counts a pending check across a clock rollback (spec/app/account/index.md, "A request the agent did not answer makes Alpha check that it is alive, at most once every ten seconds")', async () => {
    const { scene, runtime, wait, stepClock } = await startAccountRuntime();
    await wait(Binding.Machine, (s) => s.status === "Bound");
    const read = deferred();
    scene.holdAgentStatus = read.promise;
    const doubt = () => runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "doubt", now: untimed }, From.signInChange)));
    try {
      const first = await doubt();
      await vi.waitFor(() => expect(scene.holdAgentStatus).toBeUndefined());
      await stepClock(3_000);
      scene.now -= 60_000;
      await runtime.runPromise(TestClock.setTime(scene.now));
      scene.agentState = "failed";
      expect((await doubt()).state.checkPending).toBe(true);
      await stepClock(4_000);
      read.release();
      await wait(Resident.Machine, Resident.waitsForCheck);
      await stepClock(2_999);
      await seen(false, true);
      expect(await runtime.runPromise(Resident.Machine.use((m) => m.get()))).toMatchObject({
        phase: "Up", checkPending: true, liveness: { ticket: first.state.liveness.ticket },
      });
      await stepClock(1);
      await seen(false, true);
      const down = await wait(Resident.Machine, (s) => s.why === "FoundDead");
      expect(down.checkedAt - first.state.checkedAt).toBe(Resident.livenessGap);
      expect(down.liveness.ticket).toBe(first.state.liveness.ticket + 1);
      expect(down.checkPending).toBe(false);
    } finally {
      read.release();
    }
  });

  it('keeps the resident agent in review until kept records are archived or Alpha is erased (spec/app/account/index.md, "Story: Restart after a failure that kept records")', async () => {
    const { runtime, wait } = await startAccountRuntime({
      agentState: "failed",
      agentFailure: "storage",
      retainedRecords: 3,
    });

    const inReview = await wait(Resident.Machine, (s) => s.phase === "Review");
    expect(Resident.seen(true, inReview)).toBe("SeenRecovering");
    expect(Resident.canStart(inReview, "ByOwner")).toBe(false);
    expect(Resident.canCleared(inReview)).toBe(true);

    const readRecords = await wait(Records.Machine, (s) => s.review.status === "Loaded" && s.kept === 3);
    expect(readRecords.kept).toBe(3);

    await runtime.runPromise(
      Records.Machine.use((m) => m.send({ type: "archive", review: readRecords.review.ticket, reviewing: true, held: false })),
    );
    const recovered = await wait(Resident.Machine, (s) => s.phase === "Up");
    expect(recovered.tries).toBe(0);

    const heldRuntime = await startAccountRuntime({
      agentState: "failed",
      agentFailure: "storage",
      retainedRecords: 2,
    });
    await heldRuntime.wait(Resident.Machine, (s) => s.phase === "Review");
    const heldInReview = await heldRuntime.runtime.runPromise(
      Resident.Machine.use((m) => m.send({ type: "hold" }, From.updatePause)),
    );
    expect(heldInReview.state.phase).toBe("Review");
    const clearedWhileHeld = await heldRuntime.runtime.runPromise(
      Resident.Machine.use((m) => m.send({ type: "cleared" }, From.signInChange)),
    );
    expect(clearedWhileHeld.state.phase).toBe("Down");
    expect(clearedWhileHeld.state.why).toBe("ForChange");
  });

  async function cancelJoin() {
    const run = await startAccountRuntime({ agentState: "unavailable" });
    const { scene, runtime, wait } = run;
    await wait(Resident.Machine, (s) => Resident.ownerIsAsked(s));
    const read = deferred();
    scene.agentState = "running";
    scene.holdAgentStatus = read.promise;
    try {
      const joining = await runtime.runPromise(Resident.Machine.use((m) =>
        m.send({ type: "start", found: true, origin: "ByOwner" }, From.signInChange)));
      await vi.waitFor(() => expect(scene.holdAgentStatus).toBeUndefined());
      const cancelled = await runtime.runPromise(Resident.Machine.use((m) =>
        m.send({ type: "cancelStart", ticket: joining.state.launch }, From.signInChange)));
      expect(cancelled.out).toEqual([]);
      expect(cancelled.state).toMatchObject({ phase: "Down", why: "LeftRunning" });
      expect(scene.agentStopCalls).toBe(0);
      return run;
    } finally {
      read.release();
    }
  }

  it('rejoins the running agent after a cancelled join (spec/app/account/index.md, "A cancelled start stops the agent only if that start launched it")', async () => {
    const { runtime, scene, wait, stepClock } = await cancelJoin();
    await stepClock(Resident.livenessGap);
    const left = await runtime.runPromise(Resident.Machine.use((m) => m.get()));
    expect(left).toMatchObject({ phase: "Down", why: "LeftRunning" });
    expect(scene.agentState).toBe("running");
    expect(scene.agentStopCalls).toBe(0);
    const joined = await runtime.runPromise(Resident.Machine.use((m) =>
      m.send({ type: "start", found: true, origin: "ByOwner" }, From.signInChange)));
    const up = await wait(Resident.Machine, (s) => s.phase === "Up");
    expect(up.launch).toBe(left.launch + 1);
    expect(up.launch).toBe(joined.state.launch);
    expect(scene.agentResidentStarts).toEqual([]);
    expect(scene.agentStopCalls).toBe(0);
  });

  const holders: Resident.Changer[] = ["SignInChange", "KeyChange", "UpdatePause"];
  it.each(holders)('waits for a cancelled join to stop before acknowledging %s (spec/app/account/index.md, "Story: Change what the agent runs on")', async (by) => {
    const sender = by === "SignInChange" ? From.signInChange : by === "KeyChange" ? From.keyChange : From.updatePause;
    const { runtime, scene, wait } = await cancelJoin();
    const stop = deferred();
    scene.holdAgentStop = stop.promise;
    try {
      const holding = by === "UpdatePause"
        ? Resident.hold(await runtime.runPromise(Resident.Machine.use((m) => m.get())), by)
        : await runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "hold" }, sender)));
      if (by === "UpdatePause") {
        // spec/app/update/page.md, "A pending update is read for this page, never an older one than the page has taken up"
        await runtime.runPromise(UpdatePage.Machine.use((m) => m.send({
          type: "read", activation: 1, bridge: 1, stage: "Paused", canContinue: false, automatic: false,
        })));
      }
      const s = await wait(Resident.Machine, (r) => Resident.holds(r, by));
      expect(s).toEqual(holding.state);
      expect(s.phase).toBe("Stopping");
      expect(holding.out).toEqual([{ tag: "Halt", start: s.launch, ticket: s.halt, temporary: true }, { tag: "Unbind" }]);
      await vi.waitFor(() => expect(scene.pendingAgentStop).toBe("JoinedChange"));
      const missed = Resident.halted(s, s.halt, false, 0);
      expect(missed.out).toEqual([]);
      const retry = Resident.retryStop(missed.state);
      expect(retry.out).toEqual([{ tag: "Halt", start: s.launch, ticket: s.halt + 1, temporary: true }]);
      const down = Resident.halted(retry.state, retry.state.halt, true, 0);
      expect(down.out).toEqual([{ tag: "Held", by }]);
      expect(down.state.why).toBe("Cancelled");
      if (by === "UpdatePause") {
        const reopened = Resident.reopened(s, false);
        const resumed = Resident.retryStop(reopened.state);
        expect(Resident.halted(resumed.state, resumed.state.halt, true, 0).state.why).toBe("Cancelled");
        const erased = Resident.erase(reopened.state);
        expect(Resident.retryStop(erased.state).out).toMatchObject([{ tag: "Halt", temporary: false }]);
      }
      const early = Resident.release(s, by);
      const late = Resident.halted(early.state, s.halt, true, 0);
      expect(late.out).toEqual([]);
      expect(Resident.ownerIsAsked(late.state)).toBe(true);
    } finally {
      stop.release();
    }
    const held = await wait(Resident.Machine, (s) => s.phase === "Down" && s.why === "Cancelled");
    expect(Resident.holds(held, by)).toBe(true);
    const released = by === "UpdatePause"
      ? Resident.release(held, by)
      : await runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "release" }, sender)));
    if (by === "UpdatePause") {
      await runtime.runPromise(UpdatePage.Machine.use((m) => m.send({
        type: "endUpdate", activation: 1, bridge: 1, ending: "Gone", resume: false, idle: true,
      })));
    }
    expect(released.out).toEqual([]);
    const unheld = await wait(Resident.Machine, (r) => !Resident.holds(r, by));
    expect(unheld).toEqual(released.state);
    expect(Resident.ownerIsAsked(unheld)).toBe(true);
    expect(scene.agentState).toBe("stopped");
    expect(scene.agentStopCalls).toBe(1);
    expect(scene.agentOwnerStopped).toBe(false);
    expect(scene.agentResidentStarts).toEqual([]);
  });

  it('stops an agent left running by a cancelled join when erasing (spec/app/account/index.md, "Erasing Alpha stops the agent, and nothing starts it again")', async () => {
    const { runtime, scene, wait } = await cancelJoin();
    const erased = await runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "erase" }, From.signInChange)));
    expect(erased.out).toContainEqual({ tag: "Halt", start: erased.state.launch, ticket: erased.state.halt, temporary: false });
    await wait(Resident.Machine, (s) => s.phase === "Down" && s.erasing);
    expect(scene.agentState).toBe("stopped");
    expect(scene.agentOwnerStopped).toBe(true);
    expect(scene.agentStopCalls).toBe(1);
  });

  it('rejects a late inspection after a new launch discovers a stop with the same number (spec/app/account/index.md, "Rechecking the phone keeps the current stop and retires a superseded retry")', async () => {
    const { scene, runtime, wait } = await startAccountRuntime({ agentState: "running", pendingAgentStop: "Cancelled" });
    const old = await wait(Resident.Machine, (s) => s.phase === "Unstopped" && s.why === "Cancelled");
    scene.pendingAgentStop = "ForChange";
    scene.emitAgentStatus?.({ state: "running", available: true, epoch: 2, requestBodyLimit: 1_048_576 });
    const found = await wait(Resident.Machine, (s) => s.phase === "Unstopped" && s.why === "ForChange");
    expect(found.launch).toBe(old.launch + 1);
    expect(found.halt).toBe(old.halt);
    const stale = await runtime.runPromiseExit(Resident.Machine.use((m) =>
      m.send({ type: "stopRetired", ticket: old.halt, launch: old.launch }, From.signInChange)));
    expect(Exit.isFailure(stale)).toBe(true);
    expect(await runtime.runPromise(Resident.Machine.use((m) => m.get()))).toEqual(found);
    expect(Resident.canStopRetired(found, found.halt, found.launch)).toBe(true);
    expect(scene.agentStopCalls).toBe(0);
    expect(scene.agentResidentStarts).toEqual([]);
  });

  it('preserves review, update holds, and unconfirmed stops across reopen, clearing unconfirmed stops on reboot (spec/app/account/index.md, "Story: Reopen Alpha")', async () => {
    const stopGate = deferred();
    const { runtime, wait } = await startAccountRuntime({ holdAgentStop: stopGate.promise });
    await wait(Resident.Machine, (s) => s.phase === "Up");

    const pausing = await runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "hold" }, From.updatePause)));
    expect(pausing.state.phase).toBe("Stopping");
    expect(pausing.out).toContainEqual({ tag: "Halt", start: pausing.state.launch, ticket: pausing.state.halt, temporary: true });

    const early = Resident.release(pausing.state, "UpdatePause");
    const stopped = Resident.halted(early.state, early.state.halt, true, 0);
    expect(stopped.out).toEqual([{ tag: "Launch", ticket: pausing.state.launch + 1, join: false, explicit: false }]);
    const reopenedSameBoot = await runtime.runPromise(
      Resident.Machine.use((m) => m.send({ type: "reopened", rebooted: false }, From.signInChange)),
    );
    expect(reopenedSameBoot.state.phase).toBe("Unstopped");
    expect(reopenedSameBoot.state.forUpdate).toBe(true);
    const retried = Resident.retryStop(reopenedSameBoot.state);
    expect(retried.out).toEqual([{ tag: "Halt", start: pausing.state.launch, ticket: pausing.state.halt + 1, temporary: true }]);
    const erased = Resident.erase(reopenedSameBoot.state);
    expect(Resident.retryStop(erased.state).out).toMatchObject([{ tag: "Halt", temporary: false }]);
    await wait(Binding.Machine, (s) => s.status === "Unbound");

    const reopenedAfterReboot = await runtime.runPromise(
      Resident.Machine.use((m) => m.send({ type: "reopened", rebooted: true }, From.signInChange)),
    );
    expect(reopenedAfterReboot.state.phase).toBe("Down");
    expect(reopenedAfterReboot.state.forUpdate).toBe(true);
    const released = Resident.release(reopenedAfterReboot.state, "UpdatePause");
    expect(Resident.canBoot(released.state)).toBe(true);
    const boot = Resident.boot(released.state, false);
    expect(boot.out).toEqual([{ tag: "Launch", ticket: boot.state.launch, join: false, explicit: false }]);
    const refused = Resident.started(boot.state, boot.state.launch, "RefusedToStart", 0);
    expect(Resident.canStart(refused.state, "ByAgent")).toBe(false);
    expect(Resident.canStart(refused.state, "ByCard")).toBe(false);
    expect(Resident.canStart(refused.state, "ByOwner")).toBe(true);
    const resumed = Resident.start(refused.state, false, "ByOwner");
    expect(resumed.out).toEqual([{ tag: "Launch", ticket: resumed.state.launch, join: false, explicit: true }]);
    const cancelled = Resident.cancelStart(resumed.state, resumed.state.launch);
    expect(cancelled.out).toContainEqual({ tag: "Halt", start: resumed.state.launch, ticket: cancelled.state.halt, temporary: false });
    stopGate.release();

    const reviewRun = await startAccountRuntime({
      agentState: "failed",
      agentFailure: "storage",
      retainedRecords: 2,
    });
    await reviewRun.wait(Resident.Machine, (s) => s.phase === "Review");
    const reviewReopened = await reviewRun.runtime.runPromise(
      Resident.Machine.use((m) => m.send({ type: "reopened", rebooted: true }, From.signInChange)),
    );
    expect(reviewReopened.state.phase).toBe("Review");
  });

  it('tracks browser visit numbers, single returns, timeouts, clock rollback, and orphaned restarts (spec/app/account/outside.md, "Story: Visit the browser and come back")', async () => {
    const { scene, runtime, wait, stepClock } = await startAccountRuntime();
    const signedIn = await wait(Session.Machine, (s) => s.known && s.account > 0);
    const signIn = Session.currentSignIn(signedIn);
    await wait(GoogleLinks.Machine, (s) => s.list.status === "Loaded");

    const first = await runtime.runPromise(
      GoogleLinks.Machine.use((m) => m.send({ type: "connect", read: true, modify: false, send: false, driveRead: false, driveWrite: false, signIn, origin: "ByOwner", now: untimed })),
    );
    expect(first.state.tab.open).toBe(true);
    expect(first.state.tab.number).toBe(1);
    expect(Outside.canReturn(first.state.tab, 1)).toBe(true);
    expect(Outside.canReturn(first.state.tab, 2)).toBe(false);

    const returned = await runtime.runPromise(
      GoogleLinks.Machine.use((m) => m.send({ type: "returned", tab: 1, result: "Granted" })),
    );
    expect(returned.state.tab.open).toBe(false);
    expect(GoogleLinks.canReturned(returned.state, 1)).toBe(false);
    await wait(GoogleLinks.Machine, (s) => s.list.status === "Loaded");

    const second = await runtime.runPromise(
      GoogleLinks.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: false, driveRead: false, driveWrite: false, signIn, origin: "ByOwner", now: untimed })),
    );
    expect(second.state.tab.number).toBe(2);
    expect(Outside.overdue(second.state.tab, second.state.tab.at - 1, GoogleLinks.consentLimit)).toBe(true);
    await stepClock(GoogleLinks.consentLimit);
    const timedOut = await wait(GoogleLinks.Machine, (s) => !s.tab.open && s.tab.number === 2);
    expect(GoogleLinks.canReturned(timedOut, 2)).toBe(false);
    expect(scene.openedExternalUrls.length).toBeGreaterThanOrEqual(1);

    const third = await runtime.runPromise(
      GoogleLinks.Machine.use((m) => m.send({ type: "connect", read: true, modify: true, send: true, driveRead: false, driveWrite: false, signIn, origin: "ByOwner", now: untimed })),
    );
    const orphaned = await runtime.runPromise(GoogleLinks.Machine.use((m) => m.send({ type: "restart", signIn })));
    expect(orphaned.state.tab.open).toBe(false);
    expect(orphaned.state.tab.orphan).toBe(true);
    expect(GoogleLinks.canReturnedCold(orphaned.state, third.state.tab.number)).toBe(true);
    const cold = await runtime.runPromise(
      GoogleLinks.Machine.use((m) => m.send({ type: "returnedCold", tab: third.state.tab.number })),
    );
    expect(cold.state.tab.orphan).toBe(false);
    expect(GoogleLinks.canReturnedCold(cold.state, third.state.tab.number)).toBe(false);
  });

  it('retires in-flight reads so stale answers cannot alter state afterward (spec/app/account/outside.md, "Story: Stop waiting for an answer")', async () => {
    const snapGate = deferred();
    const { scene, runtime, wait } = await startAccountRuntime({ holdSnapshot: snapGate.promise });
    const signedIn = await wait(Session.Machine, (s) => s.known && s.account > 0);
    const signIn = Session.currentSignIn(signedIn);
    const loading = await wait(Plan.Machine, (s) => s.check.status === "Loading");
    const staleTicket = loading.check.ticket;

    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "erase" })));
    const erased = await runtime.runPromise(Plan.Machine.use((m) => m.get()));
    expect(Plan.canChecked(erased, staleTicket, signIn)).toBe(false);

    snapGate.release();
    await Effect.runPromise(Effect.yieldNow);
    const afterStale = await runtime.runPromise(Plan.Machine.use((m) => m.get()));
    expect(afterStale.standing).toBe("Checking");

    expect(Outside.retire({ status: "Loading", ticket: staleTicket })).toEqual({ status: "Failed", ticket: staleTicket });
    expect(SignIn.canBegin(await runtime.runPromise(SignIn.Machine.use((m) => m.get())), "ByAgent")).toBe(false);
    expect(GoogleLinks.canConnect(await runtime.runPromise(GoogleLinks.Machine.use((m) => m.get())), true, false, false, false, false, signIn, "ByAgent", scene.now)).toBe(false);
  });

  it('turns Cloud AI off on a current sign-in billing refusal and gates the funding sheet accordingly (spec/app/account/plan.md, "Story: Manage my plan when Cloud refuses for billing")', async () => {
    const { scene, runtime, wait, signIn } = await startSignedInAccount();
    const member = await wait(Plan.Machine, (s) => s.standing === "Member");
    expect(Plan.aiOn(member)).toBe(true);
    expect(Plan.canOpenFunding(member, signIn, "ByOwner")).toBe(false);

    const chargedTo = await runtime.runPromise(allowanceOwner());
    expect(chargedTo).toBe(signIn);
    expect(await runtime.runPromise(allowanceSpent(chargedTo + 1))).toBe(false);
    expect(await runtime.runPromise(Plan.Machine.use((m) => m.get()))).toEqual(member);
    expect(await runtime.runPromise(allowanceSpent(chargedTo))).toBe(true);
    const refused = await wait(Plan.Machine, (s) => s.standing === "Declined");
    expect(refused.refusal).toBe("AllowanceUsed");
    expect(Plan.aiOn(refused)).toBe(false);
    expect(Plan.canOpenFunding(refused, signIn, "ByAgent")).toBe(false);
    expect(Plan.canOpenFunding(refused, signIn, "ByCard")).toBe(true);

    const fundingOpen = await runtime.runPromise(
      Plan.Machine.use((m) => m.send({ type: "openFunding", signIn, origin: "ByCard" })),
    );
    expect(fundingOpen.state.funding).toBe(true);

    const closed = await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "closeFunding" })));
    expect(closed.state.funding).toBe(false);

    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "openFunding", signIn, origin: "ByCard" })));
    scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "free", source: "free", balanceUsdMicros: 5_000_000 });
    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "checkNow", signIn })));
    const admittedAgain = await wait(Plan.Machine, (s) => s.standing === "Funded");
    expect(Plan.aiOn(admittedAgain)).toBe(true);
    expect(admittedAgain.funding).toBe(false);
  });

  it('shows Home AI-off notices once while uncovered and clears dismissal when notice meaning changes (spec/app/account/plan.md, "Story: Be told on Home when AI is off")', async () => {
    const now = 1_700_000_000_000;
    const { scene, runtime, wait } = await startAccountRuntime({ now });
    const signedIn = await wait(Session.Machine, (s) => s.known && s.account > 0);
    const signIn = Session.currentSignIn(signedIn);
    await wait(Plan.Machine, (s) => s.standing === "Member");

    scene.online = false;
    await runtime.runPromise(AccountShelf.use((s) => s.setOnline(false)));
    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "restart", signIn, now: untimed })));
    const grace = await wait(Plan.Machine, (s) => s.standing === "Grace");
    expect(Plan.homeNotice(grace)).toBe("KeptOffline");
    expect(Plan.onHome(grace, false)).toBe(true);
    expect(Plan.onHome(grace, true)).toBe(false);
    expect(Plan.canDismissHomeNotice(grace)).toBe(true);

    const dismissed = await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "dismissHomeNotice" })));
    expect(Plan.onHome(dismissed.state, false)).toBe(false);
    expect(Plan.canDismissHomeNotice(dismissed.state)).toBe(false);

    scene.online = true;
    await runtime.runPromise(AccountShelf.use((s) => s.setOnline(true)));
    scene.snapshot = makeSnapshot({ nowMs: scene.now, planKey: "free", source: "free", balanceUsdMicros: 0 });
    await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "checkNow", signIn })));
    const unfunded = await wait(Plan.Machine, (s) => s.standing === "Unfunded");
    expect(Plan.homeNotice(unfunded)).toBe("NeedsPlan");
    expect(unfunded.dismissed).toBe("NoNotice");
    expect(Plan.onHome(unfunded, false)).toBe(true);
  });

  it('throttles visible rechecks to one minute while renewing expiring plans in the background (spec/app/account/plan.md, "Story: Keep my plan up to date")', async () => {
    const now = 1_700_000_000_000;
    const expiringSnap = makeSnapshot({ nowMs: now, planKey: "pro_monthly", source: "subscription" });
    const shortEnd = now + Plan.renewMargin + 2 * Plan.recheckGap;
    const { runtime, wait, stepClock } = await startAccountRuntime({
      now,
      snapshot: {
        ...expiringSnap,
        plan: { ...expiringSnap.plan, effectiveUntil: shortEnd },
        subscription: expiringSnap.subscription ? { ...expiringSnap.subscription, periodEnd: shortEnd } : null,
      },
    });
    const signedIn = await wait(Session.Machine, (s) => s.known && s.account > 0);
    const signIn = Session.currentSignIn(signedIn);
    const funded = await wait(Plan.Machine, (s) => s.standing === "Member");

    expect(Plan.canRecheck(funded, funded.checkedAt + 30_000, signIn, true, true)).toBe(false);
    expect(Plan.canRecheck(funded, funded.checkedAt + Plan.recheckGap, signIn, false, true)).toBe(false);
    expect(Plan.canRecheck(funded, funded.checkedAt + Plan.recheckGap, signIn, true, true)).toBe(true);

    await stepClock(Plan.recheckGap);
    const rechecked = await runtime.runPromise(
      Plan.Machine.use((m) => m.send({ type: "recheck", now: untimed, signIn, visible: true, open: true })),
    );
    expect(rechecked.state.check.status).toBe("Loading");
    const refreshed = await wait(Plan.Machine, (s) => s.check.status === "Loaded" && s.check.ticket === rechecked.state.check.ticket);

    expect(Plan.canRenew(refreshed, refreshed.until - Plan.renewMargin - 1, signIn)).toBe(false);
    expect(Plan.canRenew(refreshed, refreshed.until - Plan.renewMargin, signIn)).toBe(true);
    await stepClock(refreshed.until - Plan.renewMargin - refreshed.checkedAt);
    const renewed = await runtime.runPromise(
      Plan.Machine.use((m) => m.send({ type: "renew", now: untimed, signIn })),
    );
    expect(renewed.state.check.status).toBe("Loading");
    await wait(Plan.Machine, (s) => s.check.status === "Loaded" && s.check.ticket === renewed.state.check.ticket);
  });

  it('retains offline plan records across same-account restarts and wipes all state on erase (spec/app/account/plan.md, "Story: Keep my plan across a restart and an erase")', async () => {
    const { runtime, wait } = await startAccountRuntime();
    const signedIn = await wait(Session.Machine, (s) => s.known && s.account > 0);
    const signIn = Session.currentSignIn(signedIn);
    const member = await wait(Plan.Machine, (s) => s.standing === "Member");
    expect(member.kept.signIn).toBe(signIn);

    const sameAccountRestart = await runtime.runPromise(
      Plan.Machine.use((m) => m.send({ type: "restart", signIn, now: untimed })),
    );
    expect(sameAccountRestart.state.standing).toBe("Checking");
    expect(sameAccountRestart.state.kept).toEqual(member.kept);
    expect(sameAccountRestart.state.check.status).toBe("Loading");
    const restartedTicket = sameAccountRestart.state.check.ticket;

    const otherAccountRestart = await runtime.runPromise(
      Plan.Machine.use((m) => m.send({ type: "restart", signIn: signIn + 1, now: untimed })),
    );
    expect(otherAccountRestart.state.kept).toEqual(Plan.nobody);

    const erased = await runtime.runPromise(Plan.Machine.use((m) => m.send({ type: "erase" })));
    expect(erased.state.kept).toEqual(Plan.nobody);
    expect(erased.state.dismissed).toBe("NoNotice");
    expect(Plan.canChecked(erased.state, restartedTicket, signIn)).toBe(false);
  });

  it('requires confirmation before switching between Cloud and own key and waits for active replies (spec/app/account/provider.md, "Story: Choose Cloud or my key")', async () => {
    const started = await startAccountRuntime();
    const { scene, runtime, wait } = started;
    const reported = await reportProvider(started, { mode: "CloudAi", text: true, voice: false, revision: 1 });
    expect(Provider.canOffer(reported.state, "UseText", "ByAgent")).toBe(false);
    expect(Provider.canOffer(reported.state, "UseText", "ByCard")).toBe(true);

    const offered = await runtime.runPromise(
      Provider.Machine.use((m) => m.send({ type: "offer", what: "UseText", origin: "ByCard" })),
    );
    expect(offered.state.choice.showing).toBe(true);
    expect(Provider.canChoose(offered.state, true, "ByOwner", scene.now)).toBe(false);
    expect(Provider.canChoose(offered.state, false, "ByCard", scene.now)).toBe(false);
    expect(Provider.canChoose(offered.state, false, "ByOwner", scene.now)).toBe(true);

    await runtime.runPromise(
      Provider.Machine.use((m) => m.send({ type: "choose", busy: false, origin: "ByOwner", now: untimed })),
    );
    await wait(Provider.Machine, (s) => s.work === "Resting" && s.report.status === "Loaded");
    expect(scene.agentStopCalls).toBeGreaterThanOrEqual(1);

    const ownReported = await reportProvider(started, { mode: "OwnKey", text: true, voice: false, revision: 2 });
    expect(Provider.ownKeyInUse(ownReported.state)).toBe(true);
    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "offer", what: "UseCloud", origin: "ByOwner" })));
    const declined = await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "decline" })));
    expect(declined.state.choice.showing).toBe(false);
    expect(declined.state.mode).toBe("OwnKey");
  });

  it('keeps a provider change on the reviewed revision through the reply (spec/app/account/provider.md, "Story: Choose Cloud or my key")', async () => {
    const stopGate = deferred();
    const { runtime, wait } = await startAccountRuntime({ holdAgentStop: stopGate.promise });
    await wait(Resident.Machine, (s) => s.phase === "Up");
    await wait(Provider.Machine, (s) => s.report.status === "Loaded");
    const stored = { mode: "Undecided", text: false, voice: false, revision: 1 } as const;
    const updated = { ...stored, revision: 2 };
    expect(await runtime.runPromise(AccountShelf.use((s) => s.writeProviderMeta(stored, false)))).toBe(true);
    const requested = await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "askReport" })));
    const current = await wait(Provider.Machine, (s) => s.report.status === "Loaded" && s.report.ticket === requested.state.report.ticket);
    expect(current).toMatchObject(stored);

    const reading = Provider.askReport(current).state;
    const loaded = Provider.reported(reading, reading.report.ticket, true, "CloudAi", true, false, 1);
    const offered = Provider.offer(loaded, "UseText", "ByOwner");
    const checking = Provider.askReport(offered).state;
    expect(Provider.canChoose(checking, false, "ByOwner", 1)).toBe(false);
    const changed = Provider.reported(checking, checking.report.ticket, true, "CloudAi", true, false, 2);
    expect(Provider.canChoose(changed, false, "ByOwner", 1)).toBe(false);
    expect(Provider.canRemoveKey(Provider.askReport(loaded).state, "TextKey", false, "ByOwner", 1)).toBe(false);

    const waiting = Provider.choose(offered, false, "ByOwner", 1).state;
    expect(Provider.canAskReport(waiting)).toBe(false);
    const selecting = Provider.agentHeld(waiting, 2);
    expect(selecting.out).toEqual([{ tag: "SelectProvider", mode: "OwnKey", ticket: selecting.state.ticket, expected: 1 }]);
    expect(Provider.canAskReport(selecting.state)).toBe(false);
    // spec/app/account/provider.md, "A choice can be refused for an older revision"
    const refused = Provider.selected(selecting.state, selecting.state.ticket, false, 2);
    expect(refused.out).toEqual([{ tag: "ReleaseAgent" }, { tag: "ReadProvider", check: selecting.state.report.ticket + 1 }]);
    expect(refused.state).toMatchObject({
      trouble: "NotSelected", mode: "CloudAi", text: true, voice: false, revision: 1,
      work: "Resting", holding: false, report: { status: "Loading" },
    });
    for (const revision of [0, 1, 3]) {
      expect(Provider.selected(selecting.state, selecting.state.ticket, true, revision)).toEqual(refused);
    }
    const selected = Provider.selected(selecting.state, selecting.state.ticket, true, 2);
    expect(selected.state).toMatchObject({ mode: "OwnKey", revision: 2, work: "Resting", holding: false });
    expect(selected.out).toEqual([{ tag: "ReleaseAgent" }]);

    try {
      await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "offer", what: "UseCloud", origin: "ByOwner" })));
      await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "choose", busy: false, origin: "ByOwner", now: untimed })));
      await wait(Resident.Machine, (s) => s.forKey && s.phase === "Stopping");
      expect(await runtime.runPromise(AccountShelf.use((s) => s.writeProviderMeta(updated, false)))).toBe(true);
    } finally {
      stopGate.release();
    }
    const settled = await wait(Provider.Machine, (s) => s.work === "Resting" && s.report.status === "Loaded");
    expect(settled).toMatchObject({ ...updated, trouble: "NotSelected", holding: false });
    await wait(Resident.Machine, (s) => !s.forKey && s.phase === "Up");
    const readingAfterRelease = await runtime.runPromise(AccountShelf.use((s) => s.readProviderMeta()));
    expect(readingAfterRelease.meta).toEqual(updated);
  });

  async function chooseTextKey(started: Awaited<ReturnType<typeof startAccountRuntime>>, voice: boolean) {
    const { runtime } = started;
    await reportProvider(started, { mode: "CloudAi", text: true, voice, revision: 1 });
    await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "offer", what: "UseText", origin: "ByOwner" })));
    return runtime.runPromise(
      Provider.Machine.use((m) => m.send({ type: "choose", busy: false, origin: "ByOwner", now: untimed })),
    );
  }

  it('releases a pending key hold when the stop is never confirmed (spec/app/account/provider.md, "Story: Choose Cloud or my key")', async () => {
    const stopGate = deferred();
    const started = await startAccountRuntime({ holdAgentStop: stopGate.promise });
    const { wait, stepClock } = started;
    try {
      const waiting = await chooseTextKey(started, false);
      await wait(Resident.Machine, (s) => s.forKey && s.phase === "Stopping");
      const rollback = waiting.state.since - 1;
      expect(Provider.canGiveUp(waiting.state, rollback)).toBe(true);
      const { ticket, since } = waiting.state;
      expect(Provider.canDeadlineElapsed(waiting.state, ticket, since, Provider.holdLimit - 1)).toBe(false);
      expect(Provider.canDeadlineElapsed(waiting.state, ticket + 1, since, Provider.holdLimit)).toBe(false);
      expect(Provider.canDeadlineElapsed(waiting.state, ticket, since - 1, -1)).toBe(false);
      for (const elapsed of [-1, Provider.holdLimit]) {
        expect(Provider.canDeadlineElapsed(waiting.state, ticket, since, elapsed)).toBe(true);
        expect(Provider.deadlineElapsed(waiting.state, ticket, since, elapsed)).toEqual(Provider.giveUp(waiting.state, since + elapsed));
      }
      expect(Provider.giveUp(waiting.state, rollback).out.map((effect) => effect.tag)).toEqual(["ReleaseAgent", "ReadProvider"]);
      await stepClock(Provider.holdLimit);
      const ended = await wait(Provider.Machine, (s) => s.trouble === "Unconfirmed" && s.report.status === "Loaded");
      expect(Provider.canAgentHeld(ended)).toBe(false);
      await wait(Resident.Machine, (s) => !s.forKey);
    } finally {
      stopGate.release();
    }
  });

  // spec/app/account/provider.md, "A change the agent or the phone never answers is given up after two minutes: the agent is let go and the status read again"
  it.each([0, 120_000])("releases a waiting key hold on return after a clock rollback and %i elapsed milliseconds", async (elapsed) => {
    const stopGate = deferred();
    const started = await startAccountRuntime({ holdAgentStop: stopGate.promise });
    const { runtime, scene, wait, stepClock } = started;
    try {
      await chooseTextKey(started, false);
      await wait(Resident.Machine, (s) => s.forKey && s.phase === "Stopping");
      await stepClock(1);
      scene.now -= 60_000;
      await runtime.runPromise(TestClock.setTime(scene.now));
      if (elapsed > 0) await stepClock(elapsed);
      await seen(false, true);
      await vi.waitFor(async () => {
        expect(await runtime.runPromise(Provider.Machine.use((m) => m.get()))).toMatchObject({
          work: "Resting", trouble: "Unconfirmed", holding: false, report: { status: "Loaded" },
        });
        expect(await runtime.runPromise(Resident.Machine.use((m) => m.get()))).toMatchObject({ forKey: false });
      });
    } finally {
      stopGate.release();
    }
  });

  it('resets provider to undecided and flags interrupted changes on restart, clearing keys on erase (spec/app/account/provider.md, "Story: Restart or erase")', async () => {
    const stopGate = deferred();
    const started = await startAccountRuntime({ holdAgentStop: stopGate.promise });
    const { runtime, wait } = started;
    const waiting = await chooseTextKey(started, true);
    expect(waiting.state.work).toBe("Waiting");

    const restarted = await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "restart" })));
    expect(restarted.state.mode).toBe("Undecided");
    expect(restarted.state.text).toBe(false);
    expect(restarted.state.voice).toBe(false);
    expect(restarted.state.trouble).toBe("Interrupted");
    expect(restarted.state.report.status).toBe("Loading");
    stopGate.release();

    await wait(Provider.Machine, (s) => s.report.status === "Loaded");
    const erased = await runtime.runPromise(Provider.Machine.use((m) => m.send({ type: "erase" })));
    expect(erased.state.mode).toBe("Undecided");
    expect(erased.state.text).toBe(false);
    expect(erased.state.voice).toBe(false);
    expect(erased.state.work).toBe("Resting");
  });

  it.each(["credential", "hold"] as const)('refuses archive after a change of %s (spec/app/account/records.md, "Story: Restart after a failure that kept records")', async (change) => {
    const { scene, runtime, wait } = await startAccountRuntime({ signedIn: true, agentState: "failed", agentFailure: "storage", retainedRecords: 3 });
    const read = await wait(Records.Machine, (s) => s.showing && s.review.status === "Loaded");
    const gate = deferred();
    scene.holdAgentStatus = gate.promise;
    try {
      await runtime.runPromise(Records.Machine.use((m) => m.send({ type: "archive", review: read.review.ticket, reviewing: true, held: false })));
      await vi.waitFor(() => expect(scene.holdAgentStatus).toBeUndefined());
      if (change === "credential") scene.credentialId = "new-credential";
      else await runtime.runPromise(Resident.Machine.use((m) => m.send({ type: "hold" }, From.updatePause)));
    } finally {
      gate.release();
    }
    const refused = await wait(Records.Machine, (s) => s.attempt.outcome === "Refused");
    expect(refused.review.status).toBe("Failed");
    expect(scene.recoveryArchives).toEqual([]);
    expect(scene.retainedRecords).toBe(3);
    expect((await runtime.runPromise(Resident.Machine.use((m) => m.get()))).phase).toBe("Review");
  });

  async function expectReviewedArchive(scene: AccountScene, runtime: Awaited<ReturnType<typeof startAccountRuntime>>["runtime"]) {
    expect(scene.recoveryArchives).toEqual(["1.check-1"]);
    expect((await runtime.runPromise(Resident.Machine.use((m) => m.get()))).phase).toBe("Review");
  }

  it('requires a fresh review of the remainder after a partial archive (spec/app/account/records.md, "Story: Restart after a failure that kept records")', async () => {
    const { scene, runtime, wait } = await startAccountRuntime({ agentState: "failed", agentFailure: "storage", retainedRecords: 3, archivedRecords: 1 });
    const read = await wait(Records.Machine, (s) => s.showing && s.review.status === "Loaded");
    await runtime.runPromise(Records.Machine.use((m) => m.send({ type: "archive", review: read.review.ticket, reviewing: true, held: false })));
    const rest = await wait(Records.Machine, (s) => s.review.status === "Loaded" && s.kept === 2);
    expect(Records.canArchive(rest, read.review.ticket, true, false)).toBe(false);
    expect(scene.recoveryReviews).toBe(2);
    await expectReviewedArchive(scene, runtime);
  });

  it('treats an archive count above the reviewed total as unconfirmed (spec/app/account/records.md, "Story: Restart after a failure that kept records")', async () => {
    const { scene, runtime, wait } = await startAccountRuntime({ agentState: "failed", agentFailure: "storage", retainedRecords: 3, archivedRecords: 4 });
    const read = await wait(Records.Machine, (s) => s.showing && s.review.status === "Loaded");
    await runtime.runPromise(Records.Machine.use((m) => m.send({ type: "archive", review: read.review.ticket, reviewing: true, held: false })));
    const unresolved = await wait(Records.Machine, (s) => s.attempt.outcome === "Unknown");
    expect(Records.phoneMustRestart(unresolved)).toBe(true);
    expect(scene.recoveryReviews).toBe(1);
    await expectReviewedArchive(scene, runtime);
  });

  it('preserves unknown archive outcomes across app reopen and clears them only on a device reboot (spec/app/account/records.md, "Story: Reopen Alpha during a review")', async () => {
    const { runtime, wait } = await startAccountRuntime({
      agentState: "failed",
      agentFailure: "storage",
      retainedRecords: 3,
      archivedRecords: 1,
    });
    const read = await wait(Records.Machine, (s) => s.review.status === "Loaded" && s.kept === 3);
    const archiving = await runtime.runPromise(
      Records.Machine.use((m) => m.send({ type: "archive", review: read.review.ticket, reviewing: true, held: false })),
    );
    expect(archiving.state.attempt.outcome).toBe("Sent");

    const sameBootReopen = await runtime.runPromise(
      Records.Machine.use((m) => m.send({ type: "reopened", rebooted: false, reviewing: true })),
    );
    expect(sameBootReopen.state.attempt.outcome).toBe("Unknown");
    expect(Records.phoneMustRestart(sameBootReopen.state)).toBe(true);

    const readAfterReopen = await wait(Records.Machine, (s) => s.review.status === "Loaded" && s.review.ticket === sameBootReopen.state.review.ticket);
    expect(Records.canArchive(readAfterReopen, readAfterReopen.review.ticket, true, false)).toBe(false);

    const bootTen = await runtime.runPromise(
      Records.Machine.use((m) => m.send({ type: "launched", boot: 10 })),
    );
    expect(bootTen.state.boot).toBe(10);
    expect(bootTen.state.attempt.outcome).toBe("Unknown");

    const sameBootLaunch = await runtime.runPromise(
      Records.Machine.use((m) => m.send({ type: "launched", boot: 10 })),
    );
    expect(sameBootLaunch.state.attempt.outcome).toBe("Unknown");

    const rebootedLaunch = await runtime.runPromise(
      Records.Machine.use((m) => m.send({ type: "launched", boot: 11 })),
    );
    expect(rebootedLaunch.state.boot).toBe(11);
    expect(rebootedLaunch.state.attempt.outcome).toBe("Planned");
  });

  it('clears the active sign-in, authority, notices, and in-flight work when Alpha is erased (spec/app/account/session.md, "Story: Erase Alpha")', async () => {
    const { runtime, wait } = await startAccountRuntime();
    const loaded = await wait(Session.Machine, (s) => s.known && s.account > 0);
    expect(loaded.authority).not.toBe("");

    const shelf = await runtime.runPromise(AccountShelf);
    const identity = shelf.snapshot().identity;
    expect(identity).toBeDefined();
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
    await wait(SignIn.Machine, (s) => s.readiness.status === "Loaded");
    await runtime.runPromise(SignIn.Machine.use((m) => m.send({
      type: "sendCode", method: "Email", address: "owner@example.test", now: untimed, online: true,
    })));
    const code = await wait(SignIn.Machine, (s) => s.step === "Code" && s.work === "Resting");
    expect(await runtime.runPromise(shelf.nativeAttempt(code.attempt))).toBeDefined();
    await runtime.runPromise(shelf.setPendingSignIn({ ...identity!, account: loaded.account, method: "Email", created: false }));
    await runtime.runPromise(shelf.setRecordsReview({ check: 1, owner: loaded.authority, epoch: 1, count: 3, token: "recovery" }));
    await runtime.runPromise(shelf.setInvoiceUrl("https://example.test/invoice"));

    const erased = await runtime.runPromise(Session.Machine.use((m) => m.send({ type: "erase" })));
    expect(erased.state.account).toBe(0);
    expect(erased.state.authority).toBe("");
    expect(erased.state.created).toBe(false);
    expect(erased.state.known).toBe(true);
    expect(erased.state.work).toBe("Resting");
    expect(Session.onHome(erased.state)).toBe(false);
    expect(shelf.snapshot().identity).toBeUndefined();
    expect(await runtime.runPromise(shelf.pendingSignIn())).toBeUndefined();
    expect(await runtime.runPromise(shelf.takeRecordsReview(1))).toBeUndefined();
    expect(await runtime.runPromise(shelf.invoiceUrl())).toBeUndefined();
    expect(await runtime.runPromise(shelf.latestNativeAttempt())).toBeUndefined();
    expect(await runtime.runPromise(shelf.nativeAttempt(code.attempt))).toBeUndefined();
    const closed = await runtime.runPromise(SignIn.Machine.use((m) => m.get()));
    expect(closed).toMatchObject({ step: "Closed", sentTo: "", address: "" });
    expect(SignIn.canVerified(closed, code.ticket, "Passed", loaded.account)).toBe(false);
    expect(Session.canSignInRead(erased.state, loaded.store.ticket, loaded.account)).toBe(false);
    expect(Session.canSignInStored(erased.state, loaded.ticket)).toBe(false);
    expect(Session.canSignedOut(erased.state, loaded.ticket)).toBe(false);
  });

  it('offers email before method discovery finishes, blocks agent-initiated opens, and honors offline guards (spec/app/account/signIn.md, "Story: Choose how to sign in")', async () => {
    const { scene, runtime, wait } = await startAccountRuntime({
      signedIn: false,
      methods: { email: true, sms: true, google: true },
    });
    await wait(Session.Machine, (s) => s.known && s.account === 0);

    const before = await runtime.runPromise(SignIn.Machine.use((m) => m.get()));
    expect(SignIn.canBegin(before, "ByAgent")).toBe(false);

    const opened = await runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
    expect(opened.state.step).toBe("Choose");
    expect(SignIn.offered(opened.state, "Email")).toBe(true);

    const ready = await wait(SignIn.Machine, (s) => s.readiness.status === "Loaded" && s.google && s.sms);
    expect(SignIn.offered(ready, "Google")).toBe(true);
    expect(SignIn.offered(ready, "Phone")).toBe(true);
    expect(SignIn.canSendCode(ready, "Email", "owner@example.test", scene.now, false)).toBe(false);
    expect(SignIn.canSendCode(ready, "Email", "owner@example.test", scene.now, true)).toBe(true);

    await runtime.runPromise(
      SignIn.Machine.use((m) => m.send({ type: "sendCode", method: "Email", address: "owner@example.test", now: untimed, online: true })),
    );
    const atCode = await wait(SignIn.Machine, (s) => s.step === "Code" && s.work === "Resting");
    expect(atCode.sentTo).toBe("owner@example.test");
    expect(scene.sentEmails).toContain("owner@example.test");
  });

  it('grants a fresh ten-minute window for TOTP or SMS second checks and returns to Choose on expiry (spec/app/account/signIn.md, "Story: Pass a second check")', async () => {
    const totpRun = await startAccountRuntime({
      signedIn: false,
      nextCodeRequiresSecondFactor: "totp",
      expectedCode: "123456",
    });
    await totpRun.wait(Session.Machine, (s) => s.known && s.account === 0);
    await totpRun.runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
    await totpRun.wait(SignIn.Machine, (s) => s.step === "Choose");
    await totpRun.runtime.runPromise(
      SignIn.Machine.use((m) => m.send({ type: "sendCode", method: "Email", address: "owner@example.test", now: untimed, online: true })),
    );
    await totpRun.wait(SignIn.Machine, (s) => s.step === "Code" && s.work === "Resting");

    const secretCode = Schema.decodeUnknownSync(SignIn.Schemas.SecretCode)("123456");
    await totpRun.runtime.runPromise(
      SignIn.Machine.use((m) => m.send({ type: "checkCode", code: secretCode, now: untimed, online: true })),
    );
    const totpStep = await totpRun.wait(SignIn.Machine, (s) => s.step === "Second" && s.work === "Resting");
    expect(totpStep.factor).toBe("Totp");
    expect(totpStep.expiresAt).toBe(totpRun.scene.now + SignIn.secondLife);
    expect(SignIn.canExpire(totpStep, totpStep.expiresAt - 1)).toBe(false);

    await totpRun.stepClock(SignIn.secondLife);
    const expired = await totpRun.wait(SignIn.Machine, (s) => s.step === "Choose" && s.trouble === "TooLate");
    expect(expired.trouble).toBe("TooLate");

    const smsRun = await startAccountRuntime({
      signedIn: false,
      nextCodeRequiresSecondFactor: "sms",
      expectedCode: "123456",
    });
    await smsRun.wait(Session.Machine, (s) => s.known && s.account === 0);
    await smsRun.runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "begin", origin: "ByOwner" })));
    await smsRun.wait(SignIn.Machine, (s) => s.step === "Choose");
    await smsRun.runtime.runPromise(
      SignIn.Machine.use((m) => m.send({ type: "sendCode", method: "Email", address: "sms@example.test", now: untimed, online: true })),
    );
    await smsRun.wait(SignIn.Machine, (s) => s.step === "Code" && s.work === "Resting");
    await smsRun.runtime.runPromise(
      SignIn.Machine.use((m) => m.send({ type: "checkCode", code: secretCode, now: untimed, online: true })),
    );
    const smsStep = await smsRun.wait(SignIn.Machine, (s) => s.step === "Second" && s.work === "Resting");
    expect(smsStep.factor).toBe("Sms");
    expect(smsRun.scene.factorTexts).toEqual([1]);
    expect(SignIn.canCancel(smsStep)).toBe(true);
    const cancelled = await smsRun.runtime.runPromise(Effect.exit(SignIn.Machine.use((m) => m.send({ type: "cancel" }))));
    expect(Exit.isSuccess(cancelled)).toBe(true);

    const returnFromGoogle = async (attempt: number) => {
      await smsRun.wait(SignIn.Machine, (s) => s.step === "Choose" && s.work === "Resting");
      const visits = smsRun.scene.googleVisits;
      await smsRun.runtime.runPromise(SignIn.Machine.use((m) => m.send({ type: "chooseGoogle", now: untimed, online: true })));
      await vi.waitFor(() => expect(smsRun.scene.googleVisits).toBe(visits + 1));
      smsRun.scene.emitSignInSettled?.({ request: attempt, attempt, verdict: "factor-asked", factors: ["sms"], expiresAt: smsRun.scene.now + 600_000 });
    };
    smsRun.scene.factorTextFails = true;
    await returnFromGoogle(50);
    await smsRun.wait(SignIn.Machine, (s) => s.step === "Choose" && s.trouble === "NotSignedIn");
    expect(smsRun.scene.signInCancelledAttempts).toContain(50);

    smsRun.scene.factorTextFails = false;
    await returnFromGoogle(51);
    await smsRun.wait(SignIn.Machine, (s) => s.step === "Second" && s.factor === "Sms");
    expect(smsRun.scene.factorTexts).toEqual([1, 50, 51]);
  });
});

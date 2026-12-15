// spec/app/account/plan.md, "Story: Know my plan"; spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/change.md, "Story: Change or cancel my plan"; spec/app/account/codes.md, "Story: Redeem a code"; spec/app/account/codes.md, "Story: Share or apply a referral"
import { Banner, Button, Card, CardTitle, ConfirmDialog, Input, Label, ListGroup, ListRow, Progress, Spinner, StatusDot } from "@repo/ui";
import { ExternalLink, RefreshCw } from "lucide-react";
import { Effect, Exit } from "effect";
import { useState } from "react";
import { type Notice as BillingNotice, quiet as billingQuiet } from "../../gen/app__account__billing.ts";
import { useMachine as useBilling } from "../../gen/app__account__billing.react.ts";
import type { Notice as ChangeNotice } from "../../gen/app__account__change.ts";
import { useMachine as useChange } from "../../gen/app__account__change.react.ts";
import { mayShareReferral, type Codes, type Notice as CodesNotice } from "../../gen/app__account__codes.ts";
import { useMachine as useCodes } from "../../gen/app__account__codes.react.ts";
import { aiOn, type Standing } from "../../gen/app__account__plan.ts";
import { useMachine as usePlan } from "../../gen/app__account__plan.react.ts";
import { currentSignIn } from "../../gen/app__account__session.ts";
import { useMachine as useSession } from "../../gen/app__account__session.react.ts";
import { useMachine as useSignIn } from "../../gen/app__account__signIn.react.ts";
import { untimed } from "../runtime/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import type { PlanOffer } from "@elizaos/cloud";
import { authorityOf, type InvoiceEntry } from "./bridge.vibe";
import { formatDate, planUsageDescription, formatUsdCents, formatUsdMicros } from "./phone.ts";
import { billingSubscription } from "./profile.vibe";
import { permitsAction, samePlan } from "./change-cloud.vibe";
import { ChangeReviewPort, type ChangeReview, chooseChange, confirmReviewedChange, dismissReviewedChange, payInvoice } from "./change.vibe";
import { ConfirmBillingOwner } from "./ManagePlan.tsx";
import { codeReceipt, codeStorageIssue, giftValue, referralReceipt } from "./codes.vibe";
import { billingInFront, checkPanelChange, openInvoiceLink } from "./machines.vibe";
import { type AccountRuntime, useAccountShelf } from "./useAccount.ts";

const standingLabels: Record<Standing, string> = {
  Checking: "Checking…",
  Member: "Active",
  Funded: "Credits",
  Unfunded: "No plan",
  Grace: "Offline grace",
  Lapsed: "Plan check expired",
  Unavailable: "Unavailable",
  Rejected: "Sign-in refused",
  Declined: "Billing needed",
};

const billingNotices: Partial<Record<BillingNotice, string>> = {
  PlanActive: "Plan active",
  NotYetPaid: "Not yet paid",
  CheckoutExpired: "Checkout expired",
  ConfirmUnknown: "Rechecking plan…",
  CheckoutUnavailable: "Checkout unavailable",
  BrowserUnopened: "Could not open Stripe billing. Try again.",
};

const changeNotices: Partial<Record<ChangeNotice, string>> = {
  Changed: "Plan updated",
  ChangesAtRenewal: "Changes at renewal",
  Ending: "Ends this period",
  Continues: "Plan continues",
  FinishPayment: "Finish payment on Stripe",
  NotFinished: "Processing change…",
  NotChanged: "Plan unchanged",
  PlanMoved: "Refreshing plan…",
  OutcomeUnknown: "Rechecking plan…",
  ConfirmItIsYou: "Confirm it’s you",
};

const codesNotices: Partial<Record<CodesNotice, string>> = {
  Redeemed: "Code redeemed",
  NotRedeemed: "Couldn’t redeem code",
  ReferralApplied: "Referral applied",
  ReferralInvalid: "Invalid referral code",
  ReferralUsed: "Referral already applied",
  ReferralRefused: "Couldn’t apply referral",
  OutcomeUnknown: "Couldn’t confirm this code",
};

// spec/app/account/codes.md, "One code is under way at a time, none while any outcome is unknown, and a code whose outcome was unknown is never sent again"
type CodeDraft = {
  readonly text: string;
  readonly authority: string;
  readonly receipt?: string;
};

function useCodeDraft(kind: "gift" | "referral", state: Codes | undefined) {
  const [draft, setDraft] = useState<CodeDraft>();
  const current = draft?.authority === state?.authority ? draft : undefined;
  const value = current?.text ?? "";
  const invalid = current?.receipt !== undefined && (!current.receipt || state?.unknown.includes(current.receipt) === true);
  const check = current?.receipt ?? "";
  const edit = (text: string) => {
    if (!state || !text) {
      setDraft(undefined);
      return;
    }
    const next = { text, authority: state.authority };
    setDraft(next);
    if (!text.trim()) return;
    const digest = kind === "gift" ? codeReceipt(next.authority, giftValue(text)) : referralReceipt(next.authority, text, state.unknown);
    const finish = (receipt: string) => setDraft((active) => active === next ? { ...next, receipt } : active);
    void digest.then(finish, () => finish(""));
  };
  return { value, edit, invalid, check };
}

/** Gift/promo code redemption and referral sharing/application card. */
function CodesCard({ runtime, signIn, elsewhere, showRedemption }: { readonly runtime: AccountRuntime; readonly signIn: number; readonly elsewhere: boolean; readonly showRedemption: boolean }) {
  const codes = useTimed(runtime, useCodes);
  const shelf = useAccountShelf(runtime);
  const codeState = codes.state;
  const gift = useCodeDraft("gift", codeState);
  const friend = useCodeDraft("referral", codeState);
  if (!codeState) return null;
  const referral = shelf.referral;
  const front = runtime.runSyncExit(billingInFront);
  const foreground = Exit.isSuccess(front) && front.value;
  const redeem = { type: "redeem", code: gift.value.trim(), signIn, origin: "ByOwner", elsewhere } as const;
  const applyReferral = { type: "applyReferral", code: friend.value.trim(), signIn, origin: "ByOwner", elsewhere } as const;
  const canRedeem = codes.can({ ...redeem, code: gift.check });
  const canApply = codes.can({ ...applyReferral, code: friend.check });

  return (
    <Card className="space-y-3 p-4">
      <CardTitle>{showRedemption ? "Gift & referral codes" : "Referral codes"}</CardTitle>
      {showRedemption && <form
        noValidate
        className="flex items-end gap-2"
        onSubmit={(event) => {
          event.preventDefault();
          if (!canRedeem) return;
          gift.edit("");
          void codes.send(redeem);
        }}
      >
        <div className="flex-1 space-y-1">
          <Label htmlFor="account-redeem-code">Redeem code</Label>
          <Input
            id="account-redeem-code"
            data-secret=""
            placeholder="GIFT-XXXX"
            value={gift.value}
            invalid={gift.invalid}
            onChange={(event) => gift.edit(event.target.value)}
          />
        </div>
        <Button
          type="submit"
          size="sm"
          consequence="outward"
          data-story='spec/app/account/codes.md, "Story: Redeem a code"' data-quint="redeem"
          loading={codeState.redeem.outcome === "Sent"}
          disabled={!canRedeem}
        >
          Redeem
        </Button>
      </form>}

      <form
        noValidate
        className="flex items-end gap-2"
        onSubmit={(event) => {
          event.preventDefault();
          if (!canApply) return;
          friend.edit("");
          void codes.send(applyReferral);
        }}
      >
        <div className="flex-1 space-y-1">
          <Label htmlFor="account-referral-code">Friend’s referral code</Label>
          <Input
            id="account-referral-code"
            data-secret=""
            placeholder="FRIEND-2026"
            value={friend.value}
            invalid={friend.invalid}
            onChange={(event) => friend.edit(event.target.value)}
          />
        </div>
        <Button
          type="submit"
          size="sm"
          variant="secondary"
          consequence="outward"
          data-story='spec/app/account/codes.md, "Story: Share or apply a referral"' data-quint="applyReferral"
          loading={codeState.apply.outcome === "Sent"}
          disabled={!canApply}
        >
          Apply referral
        </Button>
      </form>

      {referral?.is_active && mayShareReferral(codeState, shelf.identity?.credentialId ?? "", referral.ticket, "ByOwner", foreground) ? (
        <div data-screen-withheld="" className="flex items-center justify-between gap-2 text-sm">
          <span className="select-all font-medium">{referral.code}</span>
          <span className="text-caption text-muted-foreground">{referral.total_referrals} used</span>
        </div>
      ) : codeState.referral.status === "Loading" ? (
        <Spinner size="sm" label="Loading referral" />
      ) : (
        <div className="flex items-center justify-between gap-2">
          {codeState.referral.status === "Failed" && <span className="text-sm text-muted-foreground">Referral unavailable</span>}
          <Button
            size="sm"
            variant="ghost"
            data-story='spec/app/account/codes.md, "Story: Share or apply a referral"' data-quint="readReferral"
            disabled={!codes.can({ type: "readReferral", signIn })}
            onClick={() => { void codes.send({ type: "readReferral", signIn }); }}
          >
            {codeState.referral.status === "Failed" ? "Retry" : "Show my referral code"}
          </Button>
        </div>
      )}
    </Card>
  );
}

/** Plan offers list and Stripe invoice history cards. */
function OffersAndInvoices({
  runtime,
  offers,
  invoices,
  signIn,
  offersTicket,
  billing,
}: {
  readonly runtime: AccountRuntime;
  readonly offers: ReadonlyArray<PlanOffer>;
  readonly invoices: ReadonlyArray<InvoiceEntry>;
  readonly signIn: number;
  readonly offersTicket: number;
  readonly billing: ReturnType<typeof useBilling>;
}) {
  return (
    <>
      {offers.length > 0 ? (
        <ListGroup heading="Plans">
          {offers.map((offer) => {
            const tier = offer.key === "pro_monthly" ? "Pro" : "Plus";
            const reviewEvent = { type: "reviewPlan", tier, ticket: offersTicket } as const;
            return (
              <ListRow
                key={offer.key}
                title={`${offer.name} - ${formatUsdCents(offer.amountCents)}/${offer.interval}`}
                detail={planUsageDescription(offer)}
                trailing={
                  <Button
                    size="sm"
                    consequence="outward"
                    disabled={!billing.can(reviewEvent)}
                    onClick={() => { void billing.send(reviewEvent); }}
                  >
                    Subscribe
                  </Button>
                }
              />
            );
          })}
        </ListGroup>
      ) : null}

      {invoices.length > 0 ? (
        <ListGroup heading="Invoices">
          {invoices.map((inv) => (
            <ListRow
              key={inv.id}
              title={inv.number ?? inv.id}
              detail={`${formatDate(inv.date)} · ${inv.status}`}
              trailing={(
                <div className="flex items-center gap-2">
                  <span className="text-sm font-medium">{formatUsdCents(inv.amountPaidCents || inv.amountDueCents)}</span>
                  {inv.hostedInvoiceUrl ? (
                    <Button
                      size="sm"
                      variant="ghost"
                      aria-label={`Open invoice ${inv.number ?? inv.id}`}
                      onClick={() => { runtime.runFork(openInvoiceLink(inv, offersTicket, signIn)); }}
                    >
                      <ExternalLink aria-hidden className="size-3.5" />
                    </Button>
                  ) : null}
                </div>
              )}
            />
          ))}
        </ListGroup>
      ) : null}
    </>
  );
}

function CheckoutStatus({ billing }: { readonly billing: ReturnType<typeof useBilling> }) {
  const state = billing.state;
  if (!state) return null;
  // spec/app/account/billing.md, "Coming back to Alpha with a visit open confirms and checks once for that visit"
  const stopWaiting = { type: "stopWaiting", now: untimed } as const;
  const checkPayment = { type: "checkPayment", now: untimed } as const;
  if (state.visit.open) {
    if (!billing.can(stopWaiting)) return <p role="status" className="text-sm">Opening Stripe…</p>;
    return (
      <Banner
        variant="info"
        action={<Button size="sm" variant="secondary" onClick={() => { void billing.send(stopWaiting); }}>Check status</Button>}
      >
        Waiting for Stripe…
      </Banner>
    );
  }
  if (state.confirm.outcome === "Sent") return <p role="status" className="text-sm">Checking payment status…</p>;
  if (!billing.can(checkPayment)) return null;
  return (
    <Banner
      variant="info"
      action={<Button size="sm" variant="secondary" onClick={() => { void billing.send(checkPayment); }}>Check payment status</Button>}
    >
      Check the existing checkout without opening Stripe again.
    </Banner>
  );
}

/** Plan standing, checkout, invoices, plan changes, gift/promo code redemption, and referrals view. */
export function BillingView({ runtime }: { readonly runtime: AccountRuntime }) {
  const [checkingChange, setCheckingChange] = useState(false);
  const session = useTimed(runtime, useSession);
  const signInFlow = useTimed(runtime, useSignIn);
  const renew = { type: "begin", origin: "ByOwner" } as const;
  const plan = useTimed(runtime, usePlan);
  const billing = useTimed(runtime, useBilling);
  const change = useTimed(runtime, useChange);
  const codes = useTimed(runtime, useCodes);
  const shelf = useAccountShelf(runtime);

  const sesState = session.state;
  const planState = plan.state;
  const billState = billing.state;
  const chgState = change.state;
  const codeState = codes.state;
  if (!sesState || !planState || !billState || !chgState || !codeState) return null;

  const signIn = currentSignIn(sesState);
  const ownerCurrent = signIn > 0 && sesState.work === "Resting" && sesState.store.status !== "Loading"
    && shelf.identity !== undefined && authorityOf(shelf.identity) === sesState.authority;
  const verifyPortal = ownerCurrent && shelf.verifyOwnerRequested && billState.goal === "Portal" && billState.notice === "BrowserUnopened";
  const isMember = planState.standing === "Member";
  const paymentDue = ownerCurrent && isMember && shelf.subscription?.plan.tag === "PlanPaid" && shelf.subscription.plan.warning;
  const personalCompute = shelf.subscription?.complimentaryCompute && (isMember || planState.standing === "Funded");
  const includedUsage = shelf.snapshot?.includedPlanUsage === true;
  const meteredUsage = shelf.snapshot !== undefined && !includedUsage
    && (isMember || planState.standing === "Funded" || planState.standing === "Unfunded");
  const lifetimePlan = includedUsage && shelf.snapshot?.plan.source === "grant" && shelf.snapshot.plan.effectiveUntil === null;
  const managingSubscription = isMember && ownerCurrent ? billingSubscription(shelf.snapshot) : undefined;
  const billingTier = managingSubscription?.planKey === "pro_monthly" ? "Pro" : "Plus";
  const localAiActive = shelf.aiMode === "local" && !aiOn(planState);
  const otherTier = billingTier === "Pro" ? "Plus" : "Pro";
  const checking = planState.check.status === "Loading";
  const retryPlan = planState.standing === "Unavailable" || planState.standing === "Lapsed" || codeState.unsettled;
  const offersCurrent = ownerCurrent && billState.offers.status === "Loaded";
  const billingBusy = !billingQuiet(billState);
  const verifying = chgState.notice === "ConfirmItIsYou";
  const outstanding = chgState.unsettled || chgState.notice === "FinishPayment";
  const changeBusy = chgState.step !== "Idle" || outstanding || chgState.leave.showing || verifying;
  const view = runtime.runSync(Effect.flatMap(ChangeReviewPort, (port) => port.get()));
  const payment = outstanding && ownerCurrent ? view.payment : undefined;
  const codesBusy = codeState.redeem.outcome === "Sent" || codeState.apply.outcome === "Sent" || codeState.unsettled;
  const eligible = ownerCurrent && shelf.snapshot?.account.status === "active" &&
    (managingSubscription !== undefined || (offersCurrent && shelf.invoices.length > 0));
  const unavailable = billingBusy || changeBusy || codesBusy;
  const manage = { type: "manageBilling", signIn, origin: "ByOwner", elsewhere: changeBusy || codesBusy, eligible, now: untimed } as const;
  return (
    <div className="space-y-3">
      <Card className="space-y-3 p-4">
        <div className="flex items-center justify-between gap-2">
          <CardTitle>{isMember ? `Alpha ${planState.tier}` : "Alpha Cloud Plan"}</CardTitle>
          <StatusDot
            status={aiOn(planState) || localAiActive ? "ok" : planState.standing === "Checking" ? "busy" : "warn"}
            label={aiOn(planState) ? "AI on" : localAiActive ? "On-device AI" : "AI off"}
            showLabel
          />
        </div>
        {!localAiActive && (!personalCompute || isMember) ? (
          <p role="status" className="text-sm text-muted-foreground">{paymentDue ? "Payment due" : standingLabels[planState.standing]}</p>
        ) : null}
        {includedUsage ? <p className="text-sm text-muted-foreground">{lifetimePlan ? "Unlimited cloud usage · Free for life" : "Unlimited cloud usage included in your plan"}</p>
          : personalCompute ? <p className="text-sm text-muted-foreground">Unlimited cloud chat and speech · Free for life</p> : null}
        {lifetimePlan && managingSubscription ? <p className="text-sm text-muted-foreground">Paid subscription: Alpha {billingTier}</p> : null}
        {planState.standing === "Grace" && planState.kept.until > 0 ? (
          <p className="text-caption text-muted-foreground">Grace until {formatDate(planState.kept.until)}</p>
        ) : null}
        {meteredUsage && planState.usage >= 0 ? (
          <div className="space-y-1.5">
            <div className="flex items-center justify-between text-caption text-muted-foreground">
              <span>Allowance</span>
              <span className="font-medium tabular-nums text-foreground">{planState.usage}%</span>
            </div>
            <Progress aria-label="Allowance used" value={planState.usage} />
          </div>
        ) : null}
        {meteredUsage && shelf.snapshot ? (
          <div className="flex items-baseline justify-between text-sm">
            <span className="text-muted-foreground">Credits</span>
            <span className="font-semibold tabular-nums">{formatUsdMicros(shelf.snapshot.balance.usdMicros)}</span>
          </div>
        ) : null}
        <div className="flex flex-wrap gap-2">
          {retryPlan && plan.can({ type: "checkNow", signIn }) ? (
            <Button
              size="sm"
              variant="secondary"
              aria-label="Retry plan check"
              disabled={checking}
              onClick={() => { void plan.send({ type: "checkNow", signIn }); }}
            >
              <RefreshCw aria-hidden className="size-3.5" />
              Retry
            </Button>
          ) : null}
          {billState.offers.status === "Loading" && <Spinner label="Reading plans" />}
          {chgState.step === "Quoting" && <Spinner label="Reading plan quote" />}
          {(chgState.step === "Settling" || checkingChange) && <Spinner label="Checking your plan" />}
          {billState.offers.status === "Failed" && billing.can({ type: "askOffers", signIn }) ? (
            <Button
              size="sm"
              variant="secondary"
              onClick={() => { void billing.send({ type: "askOffers", signIn }); }}
            >
              Retry plans
            </Button>
          ) : null}
          {managingSubscription && !planState.ending ? (
            <>
              {!lifetimePlan && (
                <Button
                  size="sm"
                  consequence="outward"
                  data-story='spec/app/account/change.md, "Story: Change or cancel my plan"' data-quint="reviewChange"
                  disabled={unavailable || !permitsAction(managingSubscription, otherTier === "Pro" ? "upgrade" : "downgrade")}
                  onClick={() => runtime.runFork(chooseChange(otherTier === "Pro" ? "Upgrade" : "Downgrade", managingSubscription, shelf.identity?.credentialId))}
                >
                  Switch to {otherTier}
                </Button>
              )}
              <Button
                size="sm"
                variant="ghost"
                consequence="destructive"
                data-story='spec/app/account/change.md, "Story: Change or cancel my plan"' data-quint="askCancel"
                disabled={unavailable || !permitsAction(managingSubscription, "cancel")}
                onClick={() => runtime.runFork(chooseChange("Cancel", managingSubscription, shelf.identity?.credentialId))}
              >
                Cancel plan
              </Button>
            </>
          ) : null}
          {managingSubscription && planState.ending ? (
            <Button
              size="sm"
              consequence="outward"
              data-story='spec/app/account/change.md, "Story: Change or cancel my plan"' data-quint="keepPlan"
              disabled={unavailable || !permitsAction(managingSubscription, "undo")}
              onClick={() => runtime.runFork(chooseChange("Keep", managingSubscription, shelf.identity?.credentialId))}
            >
              Keep plan
            </Button>
          ) : null}
        </div>
      </Card>

      {billingNotices[billState.notice] ? (
        <Banner
          variant={billState.notice === "PlanActive" ? "info" : "warn"}
          action={<Button size="sm" variant="ghost" onClick={() => { void billing.send({ type: "dismissNotice" }); }}>Dismiss</Button>}
        >
          {verifyPortal ? (
            <>
              Sign in again, then select Manage billing.
              <Button size="sm" variant="secondary" disabled={!signInFlow.can(renew)} onClick={() => { void signInFlow.send(renew); }}>
                Sign in again
              </Button>
            </>
          ) : billState.notice === "ConfirmUnknown" && !billState.unsettled
            ? "Payment status unconfirmed" : billingNotices[billState.notice]}
        </Banner>
      ) : null}

      {verifying && ownerCurrent ? (
        <ConfirmBillingOwner key={sesState.authority} runtime={runtime} />
      ) : !verifying && changeNotices[chgState.notice] ? (
        <Banner
          variant={chgState.notice === "Changed" || chgState.notice === "Continues" || chgState.notice === "ChangesAtRenewal" || chgState.notice === "Ending" ? "info" : "warn"}
          action={outstanding ? (
            <Button size="sm" variant="secondary" disabled={!ownerCurrent || billingBusy || checkingChange} onClick={() => {
              setCheckingChange(true);
              void runtime.runPromise(checkPanelChange()).finally(() => setCheckingChange(false));
            }}>Check plan status</Button>
          ) : <Button size="sm" variant="ghost" onClick={() => { void change.send({ type: "dismissNotice" }); }}>Dismiss</Button>}
        >
          {changeNotices[chgState.notice]}
        </Banner>
      ) : null}

      {payment && payment.buyer.credentialId === shelf.identity?.credentialId && !billingBusy && offersCurrent && (
        <Button size="sm" consequence="outward" disabled={checkingChange || codesBusy}
          data-story='spec/app/account/billing.md, "Story: Pay in the browser"' data-quint="payInvoice"
          onClick={() => runtime.runFork(payInvoice(chgState.attempt.id, billState.offers.ticket))}>
          Continue to Stripe
        </Button>
      )}

      {codesNotices[codeState.notice] ? (
        <Banner
          variant={codeState.notice === "Redeemed" || codeState.notice === "ReferralApplied" ? "info" : "warn"}
          action={<Button size="sm" variant="ghost" onClick={() => { void codes.send({ type: "dismissNotice" }); }}>Dismiss</Button>}
        >
          {codeState.notice === "OutcomeUnknown" && codeState.unsettled
            ? checking ? "Rechecking plan…" : "Check your plan before using another code"
            : codeStorageIssue(codeState) ?? codesNotices[codeState.notice]}
        </Banner>
      ) : null}

      <CheckoutStatus billing={billing} />

      {billState.review.tag === "PurchaseReview" && ownerCurrent && (
        <PurchaseReview billing={billing} offers={shelf.offers} signIn={signIn} standing={planState.standing} elsewhere={changeBusy || codesBusy} />
      )}

      <OffersAndInvoices
        runtime={runtime}
        offers={meteredUsage && offersCurrent ? shelf.offers : []}
        invoices={offersCurrent ? shelf.invoices : []}
        signIn={signIn}
        offersTicket={billState.offers.ticket}
        billing={billing}
      />

      {eligible && (
        <Button size="sm" variant="secondary" consequence="outward" disabled={!billing.can(manage)}
          onClick={() => { void billing.send(manage); }}>
          Manage billing
        </Button>
      )}

      {ownerCurrent && codeState.authority === shelf.identity?.credentialId && (
        <CodesCard key={signIn} showRedemption={meteredUsage} runtime={runtime} signIn={signIn} elsewhere={billingBusy || changeBusy} />
      )}

      {view.selection && view.selection.buyer.credentialId === shelf.identity?.credentialId
        && samePlan(view.selection.subscription, managingSubscription) && (
          <PlanReviewDialogs runtime={runtime} state={chgState} view={view} quote={shelf.quote} />
        )}
    </div>
  );
}

function PlanReviewDialogs({ runtime, state, view, quote }: {
  readonly runtime: AccountRuntime;
  readonly state: NonNullable<ReturnType<typeof useChange>["state"]>;
  readonly view: ChangeReview;
  readonly quote: ReturnType<typeof useAccountShelf>["quote"];
}) {
  const selected = view.selection;
  if (!selected) return null;
  const change = { view, kind: "change", shown: state.change.shown } as const;
  const leave = { view, kind: "leave", shown: state.leave.shown } as const;
  return (
    <>
      <ConfirmDialog
        open={state.step === "Quoted" && state.change.showing && quote !== undefined && quote === view.quote && quote.number === state.quote}
        screen="asks"
        data-story='spec/app/account/change.md, "Story: Change or cancel my plan"' data-quint="confirmChange"
        title={`Switch to Alpha ${state.target}?`}
        confirmLabel="Confirm change"
        cancelLabel="Not now"
        onConfirm={() => runtime.runFork(confirmReviewedChange(change))}
        onCancel={() => runtime.runFork(dismissReviewedChange(change))}
      >
        {quote
          ? <>
              {formatUsdCents(quote.answer.review.dueNow.amountDueCents)} now · {formatUsdCents(quote.answer.review.recurringEstimate.amountDueCents)}/mo
              {quote.direction === "downgrade" && <p>Changes {formatDate(quote.answer.review.effectiveAt)}</p>}
            </>
          : undefined}
      </ConfirmDialog>

      <ConfirmDialog
        open={state.leave.showing && selected.choice === "Cancel"}
        screen="asks"
        data-story='spec/app/account/change.md, "Story: Change or cancel my plan"' data-quint="cancelPlan"
        title="Cancel your plan?"
        confirmLabel="Confirm cancellation"
        cancelLabel="Keep plan"
        destructive
        onConfirm={() => runtime.runFork(confirmReviewedChange(leave))}
        onCancel={() => runtime.runFork(dismissReviewedChange(leave))}
      >
        Active until {formatDate(selected.subscription.periodEnd)}
      </ConfirmDialog>
    </>
  );
}

function PurchaseReview({ billing, offers, signIn, standing, elsewhere }: {
  readonly billing: ReturnType<typeof useBilling>;
  readonly offers: readonly PlanOffer[];
  readonly signIn: number;
  readonly standing: Standing;
  readonly elsewhere: boolean;
}) {
  const review = billing.state?.review;
  if (review?.tag !== "PurchaseReview") return null;
  const reviewedOffer = offers.find((offer) => (offer.key === "pro_monthly" ? "Pro" : "Plus") === review.tier);
  const chooseReviewedEvent = {
    type: "choosePlan", tier: review.tier, reviewed: review.number, signIn, standing, origin: "ByOwner", elsewhere, now: untimed,
  } as const;
  return (
    <Card className="space-y-3 p-4">
      <CardTitle>
        {reviewedOffer ? `${reviewedOffer.name} · ${formatUsdCents(reviewedOffer.amountCents)}/${reviewedOffer.interval}` : `Alpha ${review.tier}`}
      </CardTitle>
      <div className="flex flex-wrap gap-2">
        <Button
          size="sm"
          variant="secondary"
          onClick={() => { void billing.send({ type: "closePurchaseReview" }); }}
        >
          Not now
        </Button>
        <Button
          size="sm"
          consequence="outward"
          disabled={!billing.can(chooseReviewedEvent)}
          onClick={() => { void billing.send(chooseReviewedEvent); }}
        >
          Continue to Stripe
        </Button>
      </div>
    </Card>
  );
}

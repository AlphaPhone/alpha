// spec/app/account/change.md, "Story: Change or cancel my plan"; spec/app/account/change.md, "Story: Keep plan changes to their sign-in"
import type { PlanOffer, SnapshotSubscription } from "@elizaos/cloud";
import { Button, Input, Spinner, dateFormat } from "@repo/ui";
import { Effect, type Layer } from "effect";
import { useState } from "react";
import { useMachine } from "../../gen/app__account__change.react.ts";
import { useMachine as useBilling } from "../../gen/app__account__billing.react.ts";
import * as Change from "../../gen/app__account__change.ts";
import type { Resident, Shown } from "../runtime/ui.tsx";
import type { AccountWrites } from "./profile.vibe";
import type { checkout } from "./billing.vibe";
import type { codes } from "./codes.vibe";
import { beginBillingVerification, ChangeReviewPort, checkPlanChange, chooseChange, confirmReviewedChange, dismissReviewedChange, leaveBillingVerification, type managePlan, payInvoice, sendBillingFactor, settleBillingVerification } from "./change.vibe";
import { samePlan } from "./change-cloud.vibe";
import type { BillingVerification } from "./change-authority.vibe";

type Services = Resident | AccountWrites | Layer.Success<ReturnType<typeof managePlan>> | Layer.Success<ReturnType<typeof checkout>> | Layer.Success<ReturnType<typeof codes>>;
type Props = Pick<Shown<Services>, "runtime"> & {
  readonly subscription: SnapshotSubscription;
  readonly offers: readonly PlanOffer[];
  readonly refresh: () => void;
  readonly manageBilling: Effect.Effect<boolean, never, Services>;
};

const currency = new Intl.NumberFormat(undefined, { style: "currency", currency: "USD" });
const date = dateFormat({ dateStyle: "medium" });
const notices: Record<Change.Notice, string> = {
  Quiet: "", Changed: "Plan changed", ChangesAtRenewal: "Changes at renewal",
  Ending: "Ends this period", Continues: "Plan continues",
  FinishPayment: "Finish payment on Stripe", NotFinished: "Processing change…",
  NotChanged: "Plan unchanged", PlanMoved: "Plan changed",
  OutcomeUnknown: "Status unconfirmed", ConfirmItIsYou: "",
};

/** Controls and reviews for the authenticated owner’s active subscription. */
export function ManagePlan({ runtime, subscription, offers, refresh, manageBilling }: Props) {
  const billing = useBilling(runtime);
  const { state } = useMachine(runtime);
  const [checking, setChecking] = useState(false);
  if (state === undefined) return null;
  const view = runtime.runSync(Effect.flatMap(ChangeReviewPort, (shelf) => shelf.get()));
  const ownReview = view.selection !== undefined && samePlan(view.selection.subscription, subscription);
  const quote = ownReview && state.step === "Quoted" ? view.quote : undefined;
  const cancellation = ownReview && state.leave.showing;
  const requiresOwner = ownReview && state.notice === "ConfirmItIsYou";
  const invoice = view.payment?.command.subscriptionId === subscription.id && (state.unsettled || state.notice === "FinishPayment");
  const target = subscription.planKey === "plus_monthly" ? "pro_monthly" : "plus_monthly";
  const next = offers.find((offer) => offer.key === target);
  const bill = billing.state;
  const managing = bill?.goal === "Portal" || (bill?.goal === "Pay" && invoice);
  const visiting = bill?.visit.open === true;
  const working = checking || state.step === "Quoting" || state.step === "Settling";
  const eligibleChange = next !== undefined && subscription.status === "active" && subscription.pendingPlanKey === null;
  const showControls = Change.quiet(state) && !requiresOwner && state.notice !== "FinishPayment";
  const act = (choice: Parameters<typeof chooseChange>[0]) => {
    runtime.runFork(chooseChange(choice, subscription));
  };
  return (
    <section aria-label="Manage plan" className="mt-2 grid gap-3 border-t border-border pt-3">
      <p className="text-sm text-muted-foreground">
        {subscription.cancelAtPeriodEnd ? "Ends" : "Renews"} {date.format(subscription.periodEnd)}
      </p>
      {managing && visiting && <Button variant="ghost" onClick={() => void billing.send({ type: "stopWaiting", now: 0 })}>Stop waiting</Button>}
      {managing && !visiting && bill.notice === "BrowserUnopened" && <p role="status" className="text-sm">Could not open billing. {requiresOwner ? "Confirm your account, then tap Manage billing again." : "Try again."}</p>}
      {showControls && !visiting && <div className="flex flex-wrap gap-2">
        <Button variant="secondary" consequence="outward" disabled={working || !bill || bill.pending || bill.unsettled} onClick={() => {
          runtime.runFork(manageBilling);
        }}>
          Manage billing
        </Button>
        {eligibleChange && <Button variant="secondary" disabled={working} data-story='spec/app/account/change.md, "Story: Change or cancel my plan"' data-quint="reviewChange" onClick={() => act(target === "pro_monthly" ? "Upgrade" : "Downgrade")}>
          Switch to {next.name}
        </Button>}
        {subscription.control.eligible && subscription.control.action === "undo" &&
          <Button variant="secondary" disabled={working} consequence="outward"
            data-story='spec/app/account/change.md, "Story: Change or cancel my plan"' data-quint="keepPlan" onClick={() => act("Keep")}>
            Keep plan
          </Button>}
        {subscription.control.eligible && subscription.control.action === "cancel" &&
          <Button variant="secondary" disabled={working} consequence="outward"
            data-story='spec/app/account/change.md, "Story: Change or cancel my plan"' data-quint="askCancel" onClick={() => act("Cancel")}>
            Cancel plan
          </Button>}
      </div>}
      {working && <Spinner label={state.step === "Quoting" ? "Reading plan quote" : "Checking your plan"} />}
      {quote && <section aria-label="Review plan change" className="grid gap-2 rounded-tile border border-border p-3">
        <h3 className="text-sm font-semibold">Review plan change</h3>
        <p className="text-sm">Due now {currency.format(quote.answer.review.dueNow.amountDueCents / 100)}</p>
        <p className="text-sm">Then {currency.format(quote.answer.review.recurringEstimate.amountDueCents / 100)} per month</p>
        {quote.direction === "downgrade" && <p className="text-sm">Changes {date.format(quote.answer.review.effectiveAt)}</p>}
        <div className="flex flex-wrap gap-2">
          <Button consequence="outward" data-story='spec/app/account/change.md, "Story: Change or cancel my plan"' data-quint="confirmChange" onClick={() => runtime.runFork(confirmReviewedChange({ view, kind: "change", shown: state.change.shown }))}>Confirm change</Button>
          <Button variant="secondary" onClick={() => runtime.runFork(dismissReviewedChange({ view, kind: "change", shown: state.change.shown }))}>Not now</Button>
        </div>
      </section>}
      {cancellation && <section aria-label="Review plan cancellation" className="grid gap-2 rounded-tile border border-border p-3">
        <p className="text-sm">Ends {date.format(subscription.periodEnd)}</p>
        <div className="flex flex-wrap gap-2">
          <Button consequence="destructive" data-story='spec/app/account/change.md, "Story: Change or cancel my plan"' data-quint="cancelPlan" onClick={() => runtime.runFork(confirmReviewedChange({ view, kind: "leave", shown: state.leave.shown }))}>Cancel plan</Button>
          <Button variant="secondary" onClick={() => runtime.runFork(dismissReviewedChange({ view, kind: "leave", shown: state.leave.shown }))}>Not now</Button>
        </div>
      </section>}
      {requiresOwner && <ConfirmBillingOwner runtime={runtime} />}
      {(ownReview || state.unsettled || state.notice === "FinishPayment") && notices[state.notice] && <p role="status" className="text-sm">{notices[state.notice]}</p>}
      {invoice && bill && billing.can({ type: "payInvoice", now: 0 }) &&
        <Button consequence="outward" data-story='spec/app/account/billing.md, "Story: Pay in the browser"' data-quint="payInvoice" onClick={() => runtime.runFork(payInvoice(state.attempt.id, bill.offers.ticket))}>Continue to Stripe</Button>}
      {(state.unsettled || state.notice === "FinishPayment") && <Button variant="secondary" disabled={checking} onClick={() => {
        setChecking(true);
        void runtime.runPromise(checkPlanChange(refresh)).finally(() => setChecking(false));
      }}>
        Check plan status
      </Button>}
    </section>
  );
}

/** The challenge belongs to this visit. Closing it drops the typed code and the selected factor. */
export function ConfirmBillingOwner({ runtime }: Pick<Shown<Effect.Services<ReturnType<typeof beginBillingVerification>>>, "runtime">) {
  const [code, setCode] = useState("");
  const [checking, setChecking] = useState(false);
  const [verification, setVerification] = useState<BillingVerification>();
  const [verificationError, setVerificationError] = useState("");
  const [sentSms, setSentSms] = useState(false);
  const entered = verification?.tag !== "UseFactor" ? undefined
    : sentSms && verification.factors.includes("sms") ? "sms" : verification.factors.find((factor) => factor === "totp");
  const begin = () => {
    setChecking(true);
    setVerificationError("");
    void runtime.runPromise(beginBillingVerification())
      .then((answer) => {
        setVerification(answer);
        setCode("");
        if ("tooSoon" in answer) setVerificationError("No new email yet. Use the last code, or try again in a minute.");
        else setSentSms(false);
      })
      .catch(() => setVerificationError("Couldn’t request the confirmation code."))
      .finally(() => setChecking(false));
  };
  const verify = (factor?: "sms" | "totp") => {
    setChecking(true);
    setVerificationError("");
    void runtime.runPromise(settleBillingVerification(code, factor))
      .then((answer) => {
        if (answer.tag === "TryAgain") setVerificationError("Check the code and try again.");
        else setVerification(answer);
        setCode("");
      })
      .catch(() => setVerificationError("Couldn’t confirm this account."))
      .finally(() => setChecking(false));
  };
  const sendSms = () => {
    setChecking(true);
    void runtime.runPromise(sendBillingFactor())
      .then((sent) => { setSentSms(sent); setVerificationError(sent ? "" : "Couldn’t send a text message."); })
      .catch(() => setVerificationError("Couldn’t send a text message."))
      .finally(() => setChecking(false));
  };
  return (
    <section data-screen-withheld="" aria-label="Confirm your account" className="grid gap-2 rounded-tile border border-border p-3">
      <h3 className="text-sm font-semibold">Confirm it’s you</h3>
      <p className="text-sm text-muted-foreground">Email verification required</p>
      {verification?.tag === "EnterCode" || verification?.tag === "UseFactor" ? <form noValidate className="grid gap-2" onSubmit={(event) => {
        event.preventDefault();
        if (checking || !code.trim()) return;
        if (verification.tag === "EnterCode") verify();
        else if (entered) verify(entered);
      }}>
        <Input data-secret="" aria-label="Confirmation code" autoComplete="one-time-code" inputMode="numeric"
          value={code} onChange={(event) => setCode(event.currentTarget.value)} />
        <div className="flex flex-wrap gap-2">
          {verification.tag === "EnterCode"
            ? <Button type="submit" disabled={checking || !code.trim()}>Verify code</Button>
            : verification.factors.map((factor) => factor === "sms" && !sentSms ? (
              <Button key={factor} disabled={checking} onClick={sendSms}>Text me a code</Button>
            ) : (
              <Button key={factor} type={factor === entered ? "submit" : "button"} disabled={checking || !code.trim()} onClick={factor === entered ? undefined : () => verify(factor)}>
                Verify {factor === "totp" ? "authenticator" : "text message"} code
              </Button>
            ))}
          <Button variant="secondary" disabled={checking} onClick={begin}>Send another email</Button>
        </div>
      </form> : <Button data-story='spec/app/account/change.md, "Story: Change or cancel my plan"' data-quint="askToVerify" disabled={checking} onClick={begin}>Email me a code</Button>}
      {(verification?.tag === "Unavailable" || verificationError) && <p role="status" className="text-sm">
        {verificationError || "Couldn’t confirm this account."}
      </p>}
      <Button variant="secondary" disabled={checking} onClick={() => runtime.runFork(leaveBillingVerification())}>Not now</Button>
    </section>
  );
}

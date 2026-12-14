// spec/app/account/billing.md, "The plans and their prices are read from Cloud, and only the newest reading is taken"; spec/app/settings/index.md, "Each page links to what another area owns there"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"; spec/kit/read.md, "Story: Read from outside"
import { AuthMark, Button, cn, Dialog, DialogContent, DialogTitle, Input, Sheet, SheetContent, Spinner, StatusDot } from "@repo/ui";
import { ChevronDown, RotateCw, Ticket } from "lucide-react";
import { normalizeSubscriptionCode, type SnapshotSubscription } from "@elizaos/cloud";
import { Effect, Exit, Layer } from "effect";
import { type ReactNode, useCallback, useRef, useState, useSyncExternalStore } from "react";
import type * as Billing from "../../gen/app__account__billing.effect.vibe";
import { useMachine as useCodes } from "../../gen/app__account__codes.react.ts";
import { useMachine as useBilling } from "../../gen/app__account__billing.react.ts";
import { useMachine as useSettings } from "../../gen/app__settings.react.ts";
import { useMachine } from "../../gen/app__shell__layers.react.ts";
import { type Layers, listed, top } from "../../gen/app__shell__layers.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { showing } from "../../gen/app__shell.ts";
import { isIOS } from "../platform/index.vibe";
import { area, type Alpha, type Area, type Resident, type Shown, useStore } from "../runtime/ui.tsx";
import { AccountPanel } from "./AccountPanel.tsx";
import { useIosLiveAiSummary } from "./ProviderView.tsx";
import { accountMachines, sheetMachines, usesSheetCommerce } from "./account.vibe";
import { type checkout, choosePurchase, recheckPlan, tierOf } from "./billing.vibe";
import { checkCodePlan, type codes, codeStorageIssue, readReferral, submitCode, visibleCodes } from "./codes.vibe";
import { type managePlan, manageSubscription } from "./change.vibe";
import { planUsageDescription } from "./phone.ts";
import { ManagePlan } from "./ManagePlan.tsx";
import { shownSection } from "./sections.vibe";
import { type AccountWrites, accountLayer, closeCatalog, openCatalog, type Catalog, type Profile, type ProfileShelf, profileLive, profileShelf, settingsIsInFront } from "./profile.vibe";
import type { AccountRuntime } from "./useAccount.ts";

const usd = new Intl.NumberFormat(undefined, { style: "currency", currency: "USD" });
const planDate = new Intl.DateTimeFormat(undefined, { dateStyle: "medium" });
type CodeRuntime = Layer.Success<ReturnType<typeof codes>> | AccountWrites;

const credits = (micros: number) => usd.format(micros / 1_000_000);
const roundUsd = new Intl.NumberFormat(undefined, { style: "currency", currency: "USD", maximumFractionDigits: 0 });
const price = (cents: number) => (cents % 100 === 0 ? roundUsd : usd).format(cents / 100);

/** Account balance and allowance as returned by the current Cloud plan read. */
function AccountPlan({ plan }: { plan: NonNullable<Extract<Profile, { tag: "Read" }>["plan"]> }) {
  if (plan.tag === "CheckingPlan") return <Spinner label="Reading Cloud plan" className="text-muted-foreground" />;
  if (plan.tag === "PlanUnavailable") return <p role="status" className="text-sm text-muted-foreground">Cloud plan unavailable</p>;
  return (
    <dl aria-label="Cloud plan" className="mt-4 grid grid-cols-2 gap-x-4 gap-y-3 text-sm">
      {!plan.includedUsage ? <div>
        <dt className="text-muted-foreground">Balance</dt>
        <dd className="text-base font-semibold">{credits(plan.balanceMicros)}</dd>
      </div> : null}
      <div>
        <dt className="text-muted-foreground">Plan</dt>
        <dd className="text-base font-semibold">{plan.complimentaryCompute && plan.name === "No plan" ? "No subscription" : plan.name}
          {plan.paymentDue ? <span className="block text-sm font-normal text-muted-foreground">Payment due</span> : null}
        </dd>
      </div>
      {plan.includedUsage ? <div className="col-span-2">
        <dt className="text-muted-foreground">Cloud usage</dt>
        <dd>{plan.includedUsage === "lifetime" ? "Unlimited · Free for life" : "Unlimited · Included in your plan"}</dd>
      </div> : plan.complimentaryCompute ? <div className="col-span-2">
        <dt className="text-muted-foreground">Cloud chat and speech</dt>
        <dd>Unlimited · Free for life</dd>
      </div> : null}
      {!plan.includedUsage && plan.allowance ? <div className="col-span-2">
        <dt className="text-muted-foreground">Usage</dt>
        <dd>{credits(plan.allowance.availableMicros)} remaining · Resets {planDate.format(plan.allowance.resetsAt)}</dd>
      </div> : null}
    </dl>
  );
}

/** The account read in the open sheet, in the form Cloud confirmed. */
function AccountDetails({ profile }: { profile: Profile }) {
  if (profile.tag === "Reading") return <Spinner label="Reading account" className="text-muted-foreground" />;
  if (profile.tag === "SignInRequired") return <p role="status" className="text-sm text-muted-foreground">Sign-in required</p>;
  if (profile.tag === "Unavailable") return <p role="status" className="text-sm text-muted-foreground">Couldn’t read your account</p>;
  return (
    <div data-screen-withheld="" className="min-w-0 wrap-anywhere">
      <p className="text-sm text-muted-foreground">{profile.contact || profile.name || "Signed in"}</p>
      {profile.contact && profile.name && profile.contact !== profile.name ? <p className="text-sm text-muted-foreground">{profile.name}</p> : null}
      {profile.plan ? <AccountPlan plan={profile.plan} /> : null}
    </div>
  );
}

/** The offers the owner can inspect in the open Account sheet. */
type CheckoutRuntime = Layer.Success<ReturnType<typeof checkout>>;
type PlanRuntime = Layer.Success<ReturnType<typeof managePlan>>;

function Plans({ runtime, shelf, canSubscribe, subscription, lifetimePlan }: {
  runtime: Shown<Resident | CheckoutRuntime | CodeRuntime | PlanRuntime>["runtime"];
  shelf: ProfileStore;
  canSubscribe: boolean;
  lifetimePlan: boolean;
  subscription: SnapshotSubscription | undefined;
}) {
  const { state, can, send } = useBilling(runtime);
  const catalog = useSyncExternalStore(shelf.subscribe, shelf.catalog, shelf.catalog);
  const fromBilling = useStore(shownSection) === "billing";
  const offers = catalog && state?.offers.status === "Loaded" && state.offers.ticket === catalog.ticket ? catalog.offers : undefined;
  const failed = state?.offers.status === "Failed";
  const selected = state?.review;
  const shown = catalog && selected?.tag === "PurchaseReview" && catalog.ticket === selected.ticket
    ? offers?.find((offer) => tierOf(offer) === selected.tier) : undefined;
  const closeReview = { type: "closePurchaseReview" } as const;
  const managing = catalog !== undefined && (state?.goal === "Portal" ||
    (state?.goal === "Pay" && (state.visit.open || state.notice === "BrowserUnopened")));
  return (
    <details open={fromBilling || managing || undefined} aria-busy={state?.offers.status === "Loading" || undefined} className="group mt-4 border-t border-border pt-3" onToggle={(event) => {
      if (event.currentTarget.open && (fromBilling || managing)) return;
      if (!event.currentTarget.open && fromBilling) shownSection.set(undefined);
      runtime.runFork(event.currentTarget.open ? openCatalog() : closeCatalog(shelf.publishCatalog));
    }}>
      <summary className="flex min-h-11 cursor-pointer list-none items-center justify-between gap-3 rounded-md text-sm font-medium focus-visible:outline-2 focus-visible:outline-ring [&::-webkit-details-marker]:hidden">
        View plans
        <ChevronDown aria-hidden className="size-4 group-open:rotate-180" />
      </summary>
      {offers?.length ? (
        <ul aria-label="Plans" className="grid gap-3 pb-1">
          {offers.map((offer) => {
            const review = { type: "reviewPlan", tier: tierOf(offer), ticket: catalog?.ticket ?? 0 } as const;
            const usage = planUsageDescription(offer);
            return (
              <li key={offer.key} className="grid gap-1 rounded-tile border border-border p-4">
                <div className="flex flex-wrap items-baseline justify-between gap-x-3">
                  <strong className="text-lg font-semibold">{offer.name}</strong>
                  <span className="text-sm">{price(offer.amountCents)}<span className="text-muted-foreground">/month</span></span>
                </div>
                {usage ? <p className="text-sm text-muted-foreground">{usage}</p> : null}
                {canSubscribe && catalog?.buyer && !shown && can(review)
                  ? <Button className="mt-2" aria-label={`Review ${offer.name} subscription`} onClick={() => void send(review)}>Subscribe</Button> : null}
              </li>
            );
          })}
        </ul>
      ) : failed || offers ? <p role="status" className="text-sm text-muted-foreground">{failed ? "Plans unavailable" : "No plans available"}</p>
        : <Spinner label="Reading plans" className="text-muted-foreground" />}
      {subscription && catalog?.buyer && offers ? (
        <ManagePlan key={`${subscription.id}:${catalog.ticket}`} runtime={runtime} subscription={subscription} offers={lifetimePlan ? [] : offers}
          refresh={shelf.refresh} manageBilling={manageSubscription(catalog.buyer, subscription, catalog.ticket)} />
      ) : null}
      {canSubscribe && shown && catalog && selected?.tag === "PurchaseReview" ? (
        <section aria-label="Review subscription" className="mt-3 grid gap-2 rounded-tile border border-border p-4">
          <p className="text-sm font-medium">{shown.name} · {price(shown.amountCents)}/month</p>
          <div className="grid grid-cols-2 gap-2">
            <Button variant="secondary" onClick={() => void send(closeReview)}>Not now</Button>
            <Button onClick={() => runtime.runFork(choosePurchase(catalog, shown, selected.number, shelf.refresh))}>Continue to Stripe</Button>
          </div>
        </section>
      ) : null}
    </details>
  );
}

const notices: Record<Billing.Notice, string> = {
  Quiet: "",
  PlanActive: "Payment confirmed",
  NotYetPaid: "Payment not yet confirmed",
  CheckoutExpired: "Checkout expired",
  ConfirmUnknown: "Payment status unconfirmed",
  CheckoutUnavailable: "Checkout unavailable",
  BrowserUnopened: "Could not open Stripe billing. Try again.",
};

function PurchaseStatus({ runtime }: { runtime: Shown<Resident | CheckoutRuntime>["runtime"] }) {
  const { state, can, send } = useBilling(runtime);
  if (!state || state.goal !== "Subscribe") return null;
  const stop = { type: "stopWaiting", now: 0 } as const;
  const check = { type: "checkPayment", now: 0 } as const;
  if (!state.visit.open && !notices[state.notice] && !can(check)) return null;
  return (
    <div className="mt-2 grid gap-1">
      {notices[state.notice] ? <p role="status" className="text-sm">{notices[state.notice]}</p> : null}
      {state.visit.open && state.notice === "Quiet"
        ? <p role="status" className="text-sm">{state.checkout.session ? "Waiting for Stripe" : "Opening Stripe"}</p> : null}
      {can(stop) ? <Button variant="ghost" onClick={() => void send(stop)}>Stop waiting</Button> : null}
      {can(check) ? <Button variant="ghost" onClick={() => void send(check)}>Check payment status</Button> : null}
      {state.unsettled ? <Button variant="ghost" onClick={() => runtime.runFork(recheckPlan())}>Refresh plan</Button> : null}
    </div>
  );
}
const readingProfile: Profile = { tag: "Reading" };

interface ProfileStore {
  readonly subscribe: (listener: () => void) => () => void;
  readonly snapshot: () => Profile;
  readonly catalog: () => Catalog | undefined;
  readonly refresh: () => void;
  readonly publishCatalog: (value: Catalog | undefined) => void;
}

const profileStores = new WeakMap<Alpha, ProfileStore>();

function profileStoreFor(alpha: Alpha): ProfileStore {
  let held = profileStores.get(alpha);
  if (held !== undefined) return held;
  const listeners = new Set<() => void>();
  let live: ProfileShelf | undefined;
  let unsubscribeLive: (() => void) | undefined;
  let connecting = false;
  let currentProfile: Profile = readingProfile;
  let currentCatalog: Catalog | undefined;

  const notify = () => {
    for (const listener of listeners) listener();
  };

  const attach = (shelf: ProfileShelf) => {
    live = shelf;
    currentProfile = shelf.snapshot();
    currentCatalog = shelf.catalog();
    unsubscribeLive?.();
    unsubscribeLive = shelf.subscribe(() => {
      currentProfile = shelf.snapshot();
      currentCatalog = shelf.catalog();
      notify();
    });
    notify();
  };

  const immediate = alpha.runtime.runSyncExit(profileShelf);
  if (Exit.isSuccess(immediate)) {
    attach(immediate.value);
  }

  const ensureConnected = () => {
    if (live !== undefined || connecting) return;
    connecting = true;
    void alpha.runtime.runPromise(profileShelf).then(
      (shelf) => {
        connecting = false;
        attach(shelf);
      },
      () => {
        connecting = false;
      },
    );
  };

  held = {
    subscribe: (listener) => {
      listeners.add(listener);
      ensureConnected();
      return () => {
        listeners.delete(listener);
      };
    },
    snapshot: () => (live ? live.snapshot() : currentProfile),
    catalog: () => (live ? live.catalog() : currentCatalog),
    refresh: () => {
      if (live) {
        live.refresh();
      } else {
        void alpha.runtime.runPromise(profileShelf).then((shelf) => {
          attach(shelf);
          shelf.refresh();
        }, () => undefined);
      }
    },
    publishCatalog: (value) => {
      currentCatalog = value;
      live?.publishCatalog(value);
    },
  };
  profileStores.set(alpha, held);
  return held;
}

/** The verified account shown below the Account row in Settings. */
export function AccountStatus({ alpha }: { alpha: Alpha }) {
  const current = useStore(profileStoreFor(alpha));
  const iosSummary = useIosLiveAiSummary(false);
  const onIOS = isIOS();

  if (onIOS) {
    if (current.tag === "Read") {
      return <StatusDot data-screen-withheld="" status="ok" label={current.contact || "Signed in"} showLabel
        className="flex gap-3 text-caption leading-normal text-muted-foreground [&_circle]:fill-current [&_circle]:stroke-none [&_svg]:size-2 [&_svg]:text-status-ok" />;
    }
    if (iosSummary !== undefined) {
      return <StatusDot data-screen-withheld="" status="ok" label={iosSummary.shortLabel} showLabel
        className="flex gap-3 text-caption leading-normal text-muted-foreground [&_circle]:fill-current [&_circle]:stroke-none [&_svg]:size-2 [&_svg]:text-status-ok" />;
    }
    if (current.tag === "Reading") return null;
    const label = current.tag === "SignInRequired" ? "Signed out" : "Account unavailable";
    return <StatusDot data-screen-withheld="" status="off" label={label} showLabel
      className="flex gap-3 text-caption leading-normal text-muted-foreground [&_circle]:fill-current [&_circle]:stroke-none [&_svg]:size-2 [&_svg]:text-current" />;
  }
  if (current.tag === "Reading") return null;
  const ok = current.tag === "Read";
  const label = current.tag === "Read"
    ? current.contact || "Signed in"
    : current.tag === "SignInRequired"
      ? "Signed out"
      : "Account unavailable";
  return <StatusDot data-screen-withheld="" status={ok ? "ok" : "off"} label={label} showLabel
    className={cn("flex gap-3 text-caption leading-normal text-muted-foreground [&_circle]:fill-current [&_circle]:stroke-none [&_svg]:size-2 [&_svg]:text-current", ok && "[&_svg]:text-status-ok")} />;
}

/** The browser's account recovery page is contained in Alpha's phone canvas. */
function BrowserAccount({ open, reading, inbox, retry, close }: { open: boolean; reading: boolean; inbox: boolean; retry: () => void; close: () => void }) {
  const [host, setHost] = useState<HTMLDivElement | null>(null);
  const openerRef = useRef<Element | null>(null);
  const panelRef = useRef<HTMLDivElement>(null);
  const connect = useCallback((node: HTMLDivElement | null) => {
    if (node) {
      const document = node.ownerDocument;
      const page = document.querySelector("[data-alpha-shell-page]");
      const active = document.activeElement;
      const signIn = '[data-focus-key="inbox-signedOut"]';
      openerRef.current = inbox && active?.matches(`${signIn}, input[type=search]`) && page?.contains(active) ? active
        : page?.querySelector(inbox ? signIn : 'button[data-settings-row="account"]') ?? null;
    }
    setHost(node);
  }, [inbox]);
  return (
    <div ref={connect} className="pointer-events-none absolute inset-0 z-sheet">
      {host && <Dialog open={open} onOpenChange={(shown) => { if (!shown) close(); }}>
        <DialogContent ref={panelRef} container={host} overlayClassName="absolute bg-black/24 dark:bg-black/24"
          aria-describedby={undefined}
          onOpenAutoFocus={(event) => { event.preventDefault(); panelRef.current?.focus({ preventScroll: true }); }}
          onCloseAutoFocus={(event) => {
            event.preventDefault();
            const opener = openerRef.current;
            if (opener instanceof HTMLElement && opener.isConnected && opener.ownerDocument.activeElement === opener.ownerDocument.body && !opener.closest("[inert], [hidden]")) {
              opener.focus({ preventScroll: true });
            }
          }}
          className="absolute inset-x-0 top-auto bottom-0 max-h-full max-w-120 translate-y-0 gap-0 overflow-auto rounded-t-sheet rounded-b-none bg-background px-5.5 pt-5 pb-7 text-foreground">
          <AuthMark className="mb-6" />
          <DialogTitle className="mb-7 font-sans text-panel-title font-semibold">Alpha</DialogTitle>
          {reading
            ? <Spinner label="Reading account" className="mb-3 text-muted-foreground" />
            : <p role="alert" className="mb-3 rounded-sm bg-status-error/12 p-3 text-sm leading-status text-status-error">Unavailable</p>}
          <Button variant="ghost" className="h-11.5 w-full gap-3 rounded-lg px-3 py-2.5 text-base leading-snug font-medium text-primary hover:bg-transparent"
            onClick={retry} disabled={reading}><RotateCw aria-hidden className="size-5.5" />Try again</Button>
          <Button variant="ghost" className="mt-5 h-11 w-full rounded-full text-base leading-snug font-medium text-muted-foreground hover:bg-transparent" onClick={close}>Back</Button>
        </DialogContent>
      </Dialog>}
    </div>
  );
}

// spec/app/account/codes.md, "Story: Redeem a code"; spec/app/account/codes.md, "Story: Share or apply a referral"
function AccountCodes({ runtime, visit, showRedemption }: Pick<Shown<Resident | CheckoutRuntime | CodeRuntime | PlanRuntime>, "runtime"> & { visit: number; showRedemption: boolean }) {
  const { state } = useCodes(runtime);
  const billing = useBilling(runtime).state;
  if (state === undefined || billing === undefined) return null;
  const sending = state.redeem.outcome === "Sent" || state.apply.outcome === "Sent";
  const offered = runtime.runSyncExit(visibleCodes(visit, state));
  if (Exit.isFailure(offered) || offered.value === undefined) return null;
  const ownCode = offered.value.code;
  const busy = sending || state.unsettled || billing.unsettled || billing.pending || billing.visit.open || billing.visit.orphan;
  const message = codeStorageIssue(state) ?? (state.notice === "Redeemed" ? "Code redeemed" : state.notice === "NotRedeemed" ? "Couldn’t redeem code"
    : state.notice === "ReferralApplied" ? "Referral applied"
    : state.notice === "ReferralInvalid" ? "Invalid referral code"
    : state.notice === "ReferralUsed" ? "Referral already applied"
    : state.notice === "ReferralRefused" ? "Couldn’t apply referral"
    : state.notice === "OutcomeUnknown" ? "Status unconfirmed · Check plan" : "");
  return (
    <>
      {showRedemption && <details className="rounded-lg border px-3 py-2">
        <summary className="flex min-h-9 cursor-pointer items-center gap-2 rounded-sm text-sm font-medium">
          <Ticket aria-hidden className="size-4" />Redeem code
        </summary>
        <form className="flex flex-col gap-3 pt-2" onSubmit={(event) => {
          event.preventDefault();
          const input = event.currentTarget.elements.namedItem("subscriptionCode");
          if (!(input instanceof HTMLInputElement)) return;
          const code = normalizeSubscriptionCode(input.value);
          if (code === null) {
            input.setCustomValidity("Enter a valid redemption code.");
            input.reportValidity();
            return;
          }
          const entered = input.value;
          void runtime.runPromise(submitCode(visit, code)).then((sent) => { if (sent && input.value === entered) input.value = ""; });
        }}>
          <label className="flex flex-col gap-1 text-sm">
            Code
            <Input aria-label="Redemption code" data-secret="" name="subscriptionCode" maxLength={64} autoComplete="off" spellCheck={false} required disabled={busy}
              onInput={(event) => event.currentTarget.setCustomValidity("")} />
          </label>
          <Button type="submit" disabled={busy} data-story='spec/app/account/codes.md, "Story: Redeem a code"' data-quint="redeem">
            {sending ? "Redeeming…" : "Redeem"}
          </Button>
        </form>
      </details>}
      {message !== "" && <p role="status" className="text-sm text-muted-foreground">{message}</p>}
      {state.unsettled && <Button type="button" variant="ghost" onClick={() => runtime.runFork(checkCodePlan())}>Check plan</Button>}
      <details className="rounded-lg border px-3 py-2">
        <summary className="min-h-9 cursor-pointer rounded-sm text-sm font-medium">Referral</summary>
        {ownCode !== undefined ? <p data-screen-withheld="" className="select-all text-sm">Your referral code <strong>{ownCode}</strong></p> : (
          <Button type="button" variant="ghost" onClick={() => runtime.runFork(readReferral(visit))} disabled={state.referral.status === "Loading"}
            data-story='spec/app/account/codes.md, "Story: Share or apply a referral"' data-quint="readReferral">
            {state.referral.status === "Loading" ? "Reading referral…" : "Show my referral code"}
          </Button>
        )}
        {state.referral.status === "Failed" && <p role="status" className="text-sm">Referral unavailable</p>}
        <form className="mt-3 flex flex-col gap-3" onSubmit={(event) => {
          event.preventDefault();
          const input = event.currentTarget.elements.namedItem("referral");
          if (!(input instanceof HTMLInputElement)) return;
          const entered = input.value;
          void runtime.runPromise(submitCode(visit, entered, "applyReferral")).then((sent) => { if (sent && input.value === entered) input.value = ""; });
        }}>
          <label className="flex flex-col gap-1 text-sm">Friend’s code<Input name="referral" data-secret="" maxLength={100} autoComplete="off" required disabled={busy} /></label>
          <Button type="submit" variant="secondary" disabled={busy}
            data-story='spec/app/account/codes.md, "Story: Share or apply a referral"' data-quint="applyReferral">Apply referral</Button>
        </form>
      </details>
    </>
  );
}

/** Where the account sheet is: undefined while it is not listed, true on top, false under another layer. */
const accountAt = (layers: Layers | undefined) => layers === undefined || !listed(layers, accountLayer) ? undefined : top(layers).id === accountLayer;

/** Styled bottom sheet container hosting the Account area above Settings or Inbox. */
function AccountSheetFrame({ open, onClose, children }: { open: boolean; onClose: () => void; children: ReactNode }) {
  return (
    <Sheet open={open} onOpenChange={(next) => { if (!next) onClose(); }}>
      <SheetContent
        title="Account"
        closeLabel="Close Account"
        className={cn(
          "max-w-105 gap-2.5 bg-background text-foreground [&>div:first-child>h2]:flex [&>div:first-child>h2]:items-center [&>div:first-child>h2]:text-title",
          isIOS()
            ? "max-h-[min(84dvh,calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top)_-_--spacing(31)))] px-6 pt-7 pb-[max(--spacing(5),var(--alpha-safe-bottom))] [&>div:first-child>h2]:min-h-10"
            : "px-6.5 pt-9 pb-[max(--spacing(7),var(--alpha-safe-bottom))] [&>div:first-child>h2]:min-h-12",
        )}
        actions={<Button variant="secondary" className="mt-2 rounded-lg" onClick={onClose}>Done</Button>}
      >
        {children}
      </SheetContent>
    </Sheet>
  );
}

type SheetCommerce = Shown<Resident | CheckoutRuntime | CodeRuntime | PlanRuntime>["runtime"];

function AccountSheetBody({ runtime, alpha, commerce, panel, open, onClose }: Shown<Resident> & { commerce?: SheetCommerce; panel?: AccountRuntime; open: boolean; onClose: () => void }) {
  const profile = profileStoreFor(alpha);
  const { state: settings } = useSettings(runtime);
  const { state: shell } = useShell(runtime);
  const shown = useStore(profile);
  const plan = shown.tag === "Read" && shown.plan?.tag === "PlanRead" ? shown.plan : undefined;
  const lifetimePlan = plan?.includedUsage === "lifetime";
  const settingsAccount = shell !== undefined && settings !== undefined && settingsIsInFront(shell, settings);
  if (settingsAccount && alpha.slot("settings/account") != null) return null;
  if (settings?.told && !settings.phone && shown.tag !== "Read") {
    return <BrowserAccount open={open} reading={shown.tag === "Reading"} inbox={shell !== undefined && showing(shell, "Inbox")} retry={profile.refresh} close={onClose} />;
  }
  return (
    <AccountSheetFrame open={open} onClose={onClose}>
      {shown.tag === "SignInRequired" && panel
        ? <ShelvedPanel runtime={panel} shelf={profile} />
        : <AccountDetails profile={shown} />}
      {settingsAccount && commerce && shown.tag === "Read" ? <>
        {shown.purchase === "Matches" ? <PurchaseStatus runtime={commerce} /> : null}
        {plan && (!lifetimePlan || plan.subscription) ? <Plans runtime={commerce} shelf={profile}
          lifetimePlan={lifetimePlan}
          canSubscribe={plan.name === "No plan"}
          subscription={plan.subscription}
        /> : null}
        {open && shown.codeVisit !== undefined ? <AccountCodes key={shown.codeVisit} visit={shown.codeVisit} runtime={commerce} showRedemption={plan !== undefined && !plan.includedUsage} /> : null}
      </> : null}
    </AccountSheetFrame>
  );
}

function AccountSheet({ runtime, alpha, commerce, panel }: Shown<Resident> & { commerce?: SheetCommerce; panel?: AccountRuntime }) {
  const { state: open, can, send } = useMachine(runtime, accountAt);
  if (open === undefined) return null;
  const close = { type: "closeLayer", id: accountLayer } as const;
  return <AccountSheetBody runtime={runtime} alpha={alpha} commerce={commerce} panel={panel} open={open} onClose={() => { if (can(close)) void send(close); }} />;
}

/** Account over Settings, whose checkout is the sheet's own. */
function SheetAccount({ alpha, runtime }: Shown<Layer.Success<typeof sheetMachines> | Resident>) {
  return <AccountSheet alpha={alpha} runtime={runtime} commerce={runtime} />;
}

const sheetAccount = area(sheetMachines, SheetAccount);

const profileAccount = area(Layer.unwrap(Effect.map(profileShelf, (shelf) => profileLive(shelf))), AccountSheet);

/** Account over Inbox, whose signed-out owner signs in on the full panel, its runtime made with the sheet's. */
function profileAccountOpen(alpha: Alpha) {
  return <AccountSheet runtime={profileAccount.runtime(alpha)} alpha={alpha} panel={accountArea.runtime(alpha)} />;
}

function hasSheetCommerce(alpha: Alpha) {
  return usesSheetCommerce((place) => alpha.slot(place) != null);
}

/** Account above Inbox or Settings, sharing the active Settings surface's checkout owner. */
export default {
  open(alpha, place) {
    return hasSheetCommerce(alpha) ? sheetAccount.open(alpha, place) : profileAccountOpen(alpha);
  },
} satisfies Area;

/** The full Account panel, over the profile the store holds now. */
function ShelvedPanel({ runtime, shelf }: { runtime: AccountRuntime; shelf: ProfileStore }) {
  const profile = useStore(shelf);
  return <AccountPanel runtime={runtime} profile={profile} />;
}

/** The full Account panel in its sheet, over the profile Alpha's store holds. */
function AccountOverlay({ alpha, runtime }: Shown<Layer.Success<typeof accountMachines> | Resident>) {
  const { state: open, can, send } = useMachine(runtime, accountAt);
  if (open === undefined) return null;
  const close = { type: "closeLayer", id: accountLayer } as const;
  return (
    <AccountSheetFrame open={open} onClose={() => { if (can(close)) void send(close); }}>
      <ShelvedPanel runtime={runtime} shelf={profileStoreFor(alpha)} />
    </AccountSheetFrame>
  );
}

const accountArea = area(accountMachines, AccountOverlay);

/** Exposes the account area's managed runtime for tests and Settings embedding. */
export function accountRuntime(alpha: Alpha) {
  return hasSheetCommerce(alpha) ? sheetAccount.runtime(alpha) : accountArea.runtime(alpha);
}

/** Overlay Account area rendering the full Account panel inside a sheet. */
export const accountPanelOverlay: Area = accountArea;

/** Settings-embedded Account area rendered at the `settings/account` slot. */
export const accountSettingsArea: Area = {
  open(alpha) {
    return <ShelvedPanel runtime={accountRuntime(alpha)} shelf={profileStoreFor(alpha)} />;
  },
};

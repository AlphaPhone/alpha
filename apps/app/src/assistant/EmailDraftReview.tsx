// spec/app/inbox/drafts.md, "Story: Write a message"; spec/app/inbox/sending.md, "Story: Send a draft I reviewed"
import { Effect, Exit, type ManagedRuntime } from "effect";
import { Mail as MailIcon } from "lucide-react";
import { memo, useMemo, useState } from "react";
import type { Machine as InboxMachine } from "../../gen/app__inbox.effect.vibe";
import { useMachine as useInbox } from "../../gen/app__inbox.react.ts";
import type { Machine as DraftsMachine } from "../../gen/app__inbox__drafts.effect.vibe";
import { useMachine as useDrafts } from "../../gen/app__inbox__drafts.react.ts";
import type { Machine as ShellMachine } from "../../gen/app__shell.effect.vibe";
import type { Letters } from "../inbox/composer.vibe";
import type { Telephony } from "../platform/index.vibe";
import { Mail } from "../inbox/gmail.vibe";
import { type EmailDraftAvailability, type EmailDraftOffer, emailDraftAvailability, openEmailDraft, showInbox } from "../inbox/handoff.vibe";
import type { Board } from "./talk.vibe";

type EmailDraftServices = InboxMachine | DraftsMachine | Letters | Mail | ShellMachine | Telephony;

export interface EmailDraftReviewProps {
  runtime: ManagedRuntime.ManagedRuntime<EmailDraftServices, unknown>;
  board: Board;
  offer: EmailDraftOffer;
}

function availabilityNote(status: EmailDraftAvailability): string | undefined {
  switch (status) {
    case "ready": return undefined;
    case "draft-open": return "Finish or close the current draft in Inbox first.";
    case "signed-out": return "Sign in to Alpha Cloud in Inbox to open and send this email.";
    case "not-connected": return "Connect Gmail in Inbox to open and send this email.";
    case "choose-account": return "Choose a Gmail account in Inbox to open and send this email.";
    case "checking": return "Checking Gmail access...";
    case "unreachable": return "Gmail could not be reached right now. Open Inbox to retry or connect Gmail.";
  }
}

function Recipients({ addresses }: { addresses: readonly string[] }) {
  if (addresses.length === 0) return null;
  if (addresses.length === 1) {
    return <small className="mt-1 block text-meta text-muted-foreground wrap-anywhere">To: {addresses[0] ?? ""}</small>;
  }
  return (
    <div className="mt-1 grid gap-0.5">
      <small className="block text-meta text-muted-foreground">To ({addresses.length} recipients)</small>
      <ul aria-label="Email recipient list" className="m-0 grid list-none gap-0.5 p-0 text-meta text-foreground wrap-anywhere">
        {addresses.map((address) => <li key={address}>{address}</li>)}
      </ul>
    </div>
  );
}

/**
 * Inline email draft review card in Ask Alpha, styled after `SmsReviewCard`: one grey rounded tile with two rows.
 * A draft Inbox could take opens at once and its card arrives settled; the pending card is what the owner sees when it
 * could not (signed out, Gmail not connected, or a draft open that cannot be set aside).
 * Shows From (when connected), every recipient in full, optional Subject, the body in a clean white box, and an honest
 * status note with Alpha blue `Open draft` (or `Open Inbox` when Gmail is unavailable) plus `Decline`.
 * Settled cards stay with their conversation showing the drafted content and honest status (`Opened in Inbox.` or `Not sent.`).
 * Nothing is ever sent from this card; sending stays with the owner in Inbox.
 */
export const EmailDraftReview = memo(function EmailDraftReview({ runtime, board, offer }: EmailDraftReviewProps) {
  const inbox = useInbox(runtime).state;
  const drafts = useDrafts(runtime).state;
  const mail = useMemo(() => runtime.runSync(Mail), [runtime]);
  const [opening, setOpening] = useState(false);

  const named = offer.draft.contacts ?? [];
  const addressed = [...offer.draft.to, ...named];
  const title = addressed.length === 0 ? "New email" : `Email to ${addressed.join(", ")}`;
  const subject = offer.draft.subject.trim();
  const body = offer.draft.body;
  const availability = emailDraftAvailability(inbox, drafts, mail.ownerConfirmed());
  const ready = availability === "ready";
  const selectedAccount = inbox?.selected.account ?? 0;
  const liveFrom = selectedAccount > 0 && inbox?.signedIn && mail.ownerConfirmed() ? mail.email(selectedAccount) : "";
  const from = offer.status === "pending" ? liveFrom : (offer.from ?? "");

  if (offer.status === "opened" || offer.status === "dismissed") {
    const statusText = offer.status === "opened" ? "Opened in Inbox." : "Not sent.";
    return (
      <section aria-label={title} data-screen-withheld="" data-alpha-email-review={offer.status}
        className="overflow-hidden rounded-tile bg-secondary px-4 py-3 text-foreground">
        <div className="flex items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <MailIcon aria-hidden className="size-4 shrink-0 text-muted-foreground" />
            <div className="text-sm font-semibold text-muted-foreground">Email draft</div>
          </div>
          <small role="status" className="text-meta font-medium text-muted-foreground">{statusText}</small>
        </div>
        {from !== "" ? <small className="mt-1 block text-meta text-muted-foreground wrap-anywhere">From: {from}</small> : null}
        <Recipients addresses={offer.status === "opened" ? addressed.filter((one) => !(offer.unaddressed ?? []).includes(one)) : addressed} />
        {offer.unaddressed?.length ? <small role="status" className="mt-0.5 block text-meta text-muted-foreground wrap-anywhere">No single email address in Contacts for {offer.unaddressed.join(", ")}.</small> : null}
        {subject !== "" ? <small className="mt-0.5 block text-meta text-muted-foreground wrap-anywhere">Subject: {subject}</small> : null}
        {body !== "" ? (
          <p data-alpha-email-review-body="" className="mt-1.5 mb-0 max-h-36 overflow-y-auto text-sm leading-details whitespace-pre-wrap text-muted-foreground wrap-anywhere">
            {body}
          </p>
        ) : null}
      </section>
    );
  }

  const settle = (status: "opened" | "dismissed", sender: string, unaddressed: readonly string[] = []) => {
    const current = board.snapshot().emailDrafts;
    board.change({
      emailDrafts: current.map((item) => item.id === offer.id && item.status === "pending"
        ? { ...item, status, ...(sender !== "" ? { from: sender } : {}), ...(unaddressed.length > 0 ? { unaddressed } : {}) }
        : item),
    });
  };

  const handleOpen = () => {
    if (opening) return;
    setOpening(true);
    const work = ready ? openEmailDraft(offer.draft, selectedAccount) : Effect.as(showInbox(), undefined);
    void runtime.runPromiseExit(work).then((exit) => {
      if (Exit.isSuccess(exit) && exit.value !== undefined) settle("opened", exit.value.from, exit.value.unaddressed);
    }).finally(() => {
      setOpening(false);
    });
  };

  const note = availabilityNote(availability);
  const actionClass = "inline-flex min-h-9 shrink-0 items-center rounded-full px-4 text-sm font-semibold transition-colors duration-fast ease-standard focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring disabled:cursor-default disabled:opacity-50";

  return (
    <section aria-label={title} data-screen-withheld="" data-alpha-email-review="pending"
      className="overflow-hidden rounded-tile bg-secondary text-foreground">
      <div className="px-4 pt-3.5 pb-3 text-left">
        <div className="flex items-center gap-2">
          <MailIcon aria-hidden className="size-4 shrink-0 text-alpha" />
          <div className="text-sm font-semibold">Review email</div>
        </div>
        {from !== "" ? <small className="mt-1 block text-meta text-muted-foreground wrap-anywhere">From: {from}</small> : null}
        <Recipients addresses={addressed} />
        {subject !== "" ? (
          <small className="mt-0.5 block text-meta text-muted-foreground wrap-anywhere">Subject: {subject}</small>
        ) : null}
        {body !== "" ? (
          <span data-alpha-email-review-body=""
            className="mt-2 block max-h-48 overflow-y-auto rounded-sm bg-background px-3 py-2.5 text-base leading-details font-medium whitespace-pre-wrap text-foreground wrap-anywhere ring-1 ring-border ring-inset">
            {body}
          </span>
        ) : null}
        {note !== undefined ? (
          <small role="status" className="mt-1.5 block text-meta text-muted-foreground wrap-anywhere">
            {note}
          </small>
        ) : null}
      </div>
      <div className="flex items-center justify-end gap-2 border-t border-border/60 px-4 py-2.5">
        <button
          type="button"
          aria-label="Decline email draft"
          data-alpha-email-decline=""
          disabled={opening}
          className={`${actionClass} bg-accent text-secondary-foreground hover:bg-accent/80 active:bg-accent/70`}
          onClick={() => settle("dismissed", from)}
        >
          Decline
        </button>
        <button
          type="button"
          aria-label={ready ? "Open email draft" : "Open Inbox"}
          data-alpha-email-open={ready ? "draft" : "inbox"}
          disabled={opening}
          className={`${actionClass} bg-alpha text-alpha-foreground hover:bg-alpha/90 active:bg-alpha/80`}
          onClick={handleOpen}
        >
          {ready ? "Open draft" : "Open Inbox"}
        </button>
      </div>
    </section>
  );
});

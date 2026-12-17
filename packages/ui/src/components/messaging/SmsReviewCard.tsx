import type { MouseEvent } from "react";
import { MessageSquare } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";

export type SmsReviewCardProps = {
  /** Who the text goes to: the number, or the contact's name. */
  to: string;
  /** The number under the contact's name, when `to` is a name. */
  number?: string;
  /** The text exactly as it will be sent. */
  body: string;
  /** A quieter line under the text, such as the SIM it goes from. */
  note?: string;
  /** A quieter line under the note, such as a touch-confirmation hint. */
  hint?: string;
  /** The review identifier this card shows, set as `data-alpha-review`. */
  review?: string;
  /** Sends this exact text; offered only while the owner may approve it. */
  onSend?: (event: MouseEvent<HTMLButtonElement>) => void;
  /** Declines the text; nothing is sent. */
  onDecline?: () => void;
  /** Send is shown but can't be pressed, such as while the decision is being made. */
  sendDisabled?: boolean;
  /** Decline is shown but can't be pressed. */
  declineDisabled?: boolean;
  className?: string;
};

/**
 * A text the agent asks to send, for the owner to approve: a compact rounded review card showing Review SMS,
 * who it goes to, the text as it will go in a full-width box, an optional quiet SIM note (shown only on multi-SIM
 * phones), and one bottom action bar with Decline and Alpha blue Send.
 * Nothing is sent until the owner presses Send.
 *
 * @model spec/app/contacts/agent.md
 */
export function SmsReviewCard({ to, number, body, note, hint, review, onSend, onDecline, sendDisabled = false, declineDisabled = false, className }: SmsReviewCardProps) {
  const actionBtn = cn(focusRing, "inline-flex min-h-9 shrink-0 items-center rounded-full px-4 text-sm font-semibold transition-colors duration-fast ease-standard disabled:cursor-default disabled:opacity-50");
  return (
    <section aria-label={`Text to ${to}`} data-screen-withheld="" data-alpha-sms-review="" data-alpha-review={review}
      className={cn("overflow-hidden rounded-tile bg-secondary text-foreground", className)}>
      <div className="px-4 pt-3.5 pb-3 text-left">
        <div className="flex items-center gap-2">
          <MessageSquare aria-hidden className="size-4 shrink-0 text-alpha" />
          <div className="text-sm font-semibold">Send text</div>
        </div>
        <small className="mt-1 block text-meta text-muted-foreground wrap-anywhere">To: {to}{number ? (number.startsWith("(") ? ` ${number}` : ` (${number})`) : ""}</small>
        <span data-alpha-telephony-review-body="" className="mt-2 block rounded-sm bg-background px-3 py-2.5 text-lg leading-details font-medium whitespace-pre-wrap text-foreground wrap-anywhere ring-1 ring-border ring-inset">{body}</span>
        {note ? <small className="mt-1.5 block text-meta text-muted-foreground wrap-anywhere">{note}</small> : null}
        {hint ? <small className="mt-1 block text-meta">{hint}</small> : null}
      </div>
      {onDecline || onSend ? (
        <div className="flex items-center justify-end gap-2 border-t border-border/60 px-4 py-2.5">
          {onDecline ? (
            <button type="button" aria-label="Decline" disabled={declineDisabled} className={cn(actionBtn, "bg-accent text-secondary-foreground hover:bg-accent/80 active:bg-accent/70")} onClick={onDecline}>
              Decline
            </button>
          ) : null}
          {onSend ? (
            <button type="button" aria-label="Send this text" data-alpha-review-send="" disabled={sendDisabled} className={cn(actionBtn, "bg-alpha text-alpha-foreground hover:bg-alpha/90 active:bg-alpha/80")} onClick={onSend}>
              Send
            </button>
          ) : null}
        </div>
      ) : null}
    </section>
  );
}

import { Hash, Send } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import type { AssistantCardFrameProps } from "../assistant/AssistantCardFrame.tsx";
import { Banner } from "../Banner.tsx";
import { Button } from "../Button.tsx";
import { StatusDot } from "../StatusDot.tsx";
import { Textarea } from "../Textarea.tsx";

/** Honest delivery outcome of a staged Ask Alpha message draft. */
export type MessageDraftStatus = "draft" | "sending" | "sent" | "failed" | "unknown";

export type AssistantMessageDraftCardProps = Pick<AssistantCardFrameProps, "settled" | "className"> & {
  /** Messaging platform the draft targets. */
  platform: "Telegram" | "Slack";
  /** Destination label, such as `"Acme · #design"` or `"Ana Lima"`. */
  target: string;
  /** Optional reply or thread context shown beneath the target. */
  replyContext?: string;
  /** Full staged message text. */
  body: string;
  /** Updates the draft text inline before sending; read-only when omitted. */
  onBodyChange?: (body: string) => void;
  /** Honest delivery state of this draft revision. */
  status?: MessageDraftStatus;
  /** The review identifier this card shows, set as `data-alpha-review` while the draft waits to be sent. */
  review?: string;
  /** Failure or uncertainty detail shown when `status` is `"failed"` or `"unknown"`. */
  error?: string;
  /** Sends this exact draft; offered only while sending is permitted. */
  onSend?: () => void;
  /** Opens the destination conversation in Telegram or Slack. */
  onOpenInApp?: () => void;
  /** Declines and dismisses the staged draft. */
  onDecline?: () => void;
};

/**
 * Staged Ask Alpha message draft card for Telegram and Slack: displays platform, target and optional thread or reply
 * context, inline editable message body, honest delivery status and explicit `Decline`, `Open in app` and `Send` controls.
 */
export function AssistantMessageDraftCard({
  platform,
  target,
  replyContext,
  body,
  onBodyChange,
  status = "draft",
  review,
  error,
  onSend,
  onOpenInApp,
  onDecline,
  settled = false,
  className,
}: AssistantMessageDraftCardProps) {
  const sending = status === "sending";
  const editable = !settled && (status === "draft" || status === "failed") && Boolean(onBodyChange);
  const canSend = !settled && (status === "draft" || status === "sending" || status === "failed") && Boolean(onSend);
  const canDecline = !settled && status !== "sent" && Boolean(onDecline);
  const hasActions = canSend || Boolean(onOpenInApp) || canDecline;
  const secondaryBtn = cn(focusRing, "inline-flex min-h-9 shrink-0 items-center rounded-action bg-accent px-4 text-sm font-semibold text-foreground disabled:cursor-default disabled:opacity-50");
  return (
    <section
      role="group"
      aria-label={`${platform} message to ${target}`}
      data-screen-withheld=""
      data-alpha-review={canSend ? review : undefined}
      className={cn("overflow-hidden rounded-tile bg-secondary text-foreground", className)}
    >
      <div className="px-4 pt-3.5 pb-3 text-left">
        <div className="flex items-center gap-2">
          <span aria-hidden className={cn("flex size-4 shrink-0 items-center justify-center [&_svg]:size-4", settled ? "text-muted-foreground" : "text-alpha")}>
            {platform === "Slack" ? <Hash /> : <Send />}
          </span>
          <span className={cn("min-w-0 flex-1 text-sm font-semibold break-words", settled && "text-muted-foreground")}>{`${platform} · ${target}`}</span>
          {status === "sent" ? <StatusDot status="ok" label="Sent" showLabel /> : null}
        </div>
        {replyContext ? <small className="mt-1 block text-meta text-muted-foreground wrap-anywhere">{replyContext}</small> : null}
        {status === "failed" ? <div className="mt-2"><Banner variant="destructive">{error ?? "Message not sent"}</Banner></div> : null}
        {status === "unknown" ? (
          <div className="mt-2"><Banner variant="warn">{error ?? `Delivery unconfirmed. Check ${platform} before sending again.`}</Banner></div>
        ) : null}
        <div className="mt-2">
          {editable ? (
            <Textarea
              aria-label={`Message to ${target}`}
              rows={2}
              className="resize-none bg-background text-base leading-details"
              value={body}
              disabled={sending}
              onChange={(event) => onBodyChange?.(event.target.value)}
            />
          ) : (
            <p className="m-0 rounded-sm bg-background px-3 py-2.5 text-base leading-details font-medium whitespace-pre-line text-foreground wrap-anywhere ring-1 ring-border ring-inset">
              {body}
            </p>
          )}
        </div>
      </div>
      {hasActions && !settled ? (
        <div className="flex flex-wrap items-center justify-end gap-2 border-t border-border/60 px-4 py-2.5">
          {canDecline ? (
            <button type="button" disabled={sending} className={secondaryBtn} onClick={onDecline}>
              Decline
            </button>
          ) : null}
          {onOpenInApp ? (
            <button type="button" disabled={sending} className={secondaryBtn} onClick={onOpenInApp}>
              Open in app
            </button>
          ) : null}
          {canSend ? (
            <Button variant="primary" size="sm" data-alpha-review-send="" loading={sending} disabled={body.trim() === ""} onClick={onSend}>
              Send
            </Button>
          ) : null}
        </div>
      ) : null}
    </section>
  );
}

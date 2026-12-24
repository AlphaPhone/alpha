import { type ComponentProps, Fragment, type KeyboardEvent, type MouseEvent, type ReactNode, useState } from "react";
import { AlertCircle, Check, CheckCheck, Copy, CornerUpLeft, Ellipsis, Forward, MessageSquare, Pencil, Pin, PinOff, Trash2 } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Avatar } from "../Avatar.tsx";
import { Button } from "../Button.tsx";
import { Menu, MenuContent, MenuItem, MenuTrigger } from "../Menu.tsx";
import { Sheet, SheetContent } from "../Sheet.tsx";
import { Spinner } from "../Spinner.tsx";
import type { MessageReaction } from "./ReactionBar.tsx";

/** Delivery state of an outgoing message. */
export type MessageDeliveryStatus = "sending" | "sent" | "delivered" | "read" | "failed";

/** A reaction the message actions offer: its emoji, its name in words, and what its service calls it when that is not the emoji. */
export type QuickReaction = Required<Pick<MessageReaction, "emoji" | "label">> & Pick<MessageReaction, "value">;

/** Inline reference to the message being replied to. */
export type MessageReplyQuote = {
  /** Display name of the quoted author. */
  sender: string;
  /** Short excerpt of the quoted message. */
  excerpt: string;
  /** Jumps to the quoted message in the timeline when pressed. */
  onJump?: () => void;
};

/** A person the message mentions, drawn as their picture and name in place of the mention. */
export type MessageMention = {
  readonly kind: "mention";
  /** The name the mention reads as, without the leading `@`. */
  readonly name: string;
  /** The person's picture, with their initials standing in without a `src`; a mention without it shows no picture. */
  readonly picture?: { readonly src?: string };
  /** Opens who the person is; without it the mention is not a control. */
  readonly onOpen?: () => void;
};

/** Safe pure-React formatted inline or block span inside a message body (such as Slack mrkdwn). */
export type MessageFormatPart =
  | { readonly kind: "bold"; readonly children: readonly MessageBodyPart[] }
  | { readonly kind: "italic"; readonly children: readonly MessageBodyPart[] }
  | { readonly kind: "strike"; readonly children: readonly MessageBodyPart[] }
  | { readonly kind: "code"; readonly text: string }
  | { readonly kind: "codeblock"; readonly text: string }
  | { readonly kind: "quote"; readonly children: readonly MessageBodyPart[] };

/** A piece of a message body: plain text, a mention, or a formatted mrkdwn node. */
export type MessageBodyPart = string | MessageMention | MessageFormatPart;

/** Thread reply summary displayed beneath a parent message. */
export type MessageThreadSummary = {
  /** Number of replies in the thread. */
  replyCount: number;
  /** Formatted timestamp of the latest reply, when available. */
  lastReplyTime?: string;
  /** Opens the thread drawer or pane. */
  onOpen: () => void;
};

export type MessageItemProps = Omit<ComponentProps<"article">, "children" | "onCopy"> & {
  /** Visual layout: Telegram-style chat bubble, wide broadcast channel card, or Slack-style author-grouped row. */
  layout: "bubble" | "compact" | "channel";
  /** Display name of the author. */
  sender: string;
  /** Optional author avatar URL. */
  avatarSrc?: string;
  /** Hides repeated sender identity for consecutive messages by the same author. */
  grouped?: boolean;
  /** Next message in the timeline continues the same author's consecutive run. */
  groupedAfter?: boolean;
  /** Message was sent by the current user. */
  own?: boolean;
  /** Shows the author's avatar column on incoming bubbles (used for group chats, omitted in 1:1 DMs and channels). */
  showAvatar?: boolean;
  /** Shows the author's name inside incoming bubbles (used for group chats, omitted in 1:1 DMs and channels). */
  showSender?: boolean;
  /** Opens the message sender's profile when their avatar or name is tapped. */
  onOpenSender?: () => void;
  /** Formatted timestamp of the message. */
  time: string;
  /** Message body: text, or structured mentions and formatted spans. */
  body: string | readonly MessageBodyPart[];
  /** Optional rich formatted body rendered in place of `body` (while `body` still supplies plain text excerpts). */
  richBody?: ReactNode;
  /** Optional media or attachment content shown above the message body. */
  media?: ReactNode;
  /** Optional rich attachment or link preview shown inside the message below the body. */
  afterBody?: ReactNode;
  /** Optional interactive controls (such as inline bot buttons) shown directly beneath the bubble. */
  belowBubble?: ReactNode;
  /** Bleeds inline photo media edge-to-edge inside the bubble or channel card frame. */
  mediaBleed?: boolean;
  /** Optional quoted reply reference shown above the body. */
  replyTo?: MessageReplyQuote;
  /** Marks the message as edited after sending. */
  edited?: boolean;
  /** Marks the message as pinned in the conversation. */
  pinned?: boolean;
  /** Delivery status for outgoing messages. */
  status?: MessageDeliveryStatus;
  /** Optional short failure explanation when `status` is `"failed"`. */
  errorText?: string;
  /** Retries sending a failed message; offered only when `status` is `"failed"`. */
  onRetry?: () => void;
  /** Discards a failed message; offered only when `status` is `"failed"`. */
  onDiscard?: () => void;
  /** Optional Slack thread summary footer with reply count and open action. */
  thread?: MessageThreadSummary;
  /** Starts an inline reply or thread reply to this message. */
  onReply?: () => void;
  /** Label for the reply action (`Reply` by default; e.g. `Reply in thread` in Slack channels). */
  replyLabel?: string;
  /** Copies this message's text to the clipboard. */
  onCopy?: () => void;
  /** Opens a forward picker for this message. */
  onForward?: () => void;
  /** Pins or unpins this message in the conversation. */
  onPin?: () => void;
  /** Opens edit mode for this message. */
  onEdit?: () => void;
  /** Requests deletion of this message. */
  onDelete?: () => void;
  /** Applies the chosen quick reaction to this message, named by its `value` when it has one and its emoji otherwise. */
  onReact?: (emoji: string) => void;
  /** The quick reactions the message actions offer, when the app's service does not take the usual six. */
  quickReactions?: readonly QuickReaction[];
  /** Whether message actions open as a dropdown menu (default) or a mobile bottom sheet. */
  actionPresentation?: "menu" | "sheet";
  /** Optional short preview excerpt shown at the top of the message action sheet. */
  actionExcerpt?: string;
  /** Controlled open state of the message actions menu. */
  actionsOpen?: boolean;
  /** Controlled open change handler for the message actions menu. */
  onActionsOpenChange?: (open: boolean) => void;
  /** Slot for a `ReactionBar` below the message body. */
  reactions?: ReactNode;
  /** Opens a tapped http or https link inside the message body. */
  onOpenLink?: (href: string) => void;
  /** Temporarily highlights this message, such as after jumping from a quoted reply. */
  highlighted?: boolean;
};

type MessageBodySegment =
  | { readonly kind: "text"; readonly value: string; readonly key: number }
  | { readonly kind: "link"; readonly value: string; readonly href: string; readonly key: number };

const MESSAGE_LINK_PATTERN = /https?:\/\/[^\s<>|]+/giu;

function trimUrlToken(candidate: string): string {
  let clean = candidate.replace(/[.,!?;:]+$/u, "");
  while (clean.endsWith(")")) {
    const opens = (clean.match(/\(/gu) ?? []).length;
    const closes = (clean.match(/\)/gu) ?? []).length;
    if (closes <= opens) break;
    clean = clean.slice(0, -1);
  }
  return clean;
}

function parseSafeHttpUrl(raw: string): string | undefined {
  const parsed = URL.parse(raw);
  if (!parsed) return undefined;
  if (parsed.protocol !== "https:" && parsed.protocol !== "http:") return undefined;
  if (!parsed.hostname || parsed.username !== "" || parsed.password !== "") return undefined;
  return parsed.href;
}

function segmentMessageBody(body: string): readonly MessageBodySegment[] {
  const segments: MessageBodySegment[] = [];
  let cursor = 0;
  for (const hit of body.matchAll(MESSAGE_LINK_PATTERN)) {
    const index = hit.index;
    if (index === undefined) continue;
    const raw = trimUrlToken(hit[0]);
    const href = parseSafeHttpUrl(raw);
    if (href === undefined) continue;
    if (index > cursor) segments.push({ kind: "text", value: body.slice(cursor, index), key: cursor });
    segments.push({ kind: "link", value: raw, href, key: index });
    cursor = index + raw.length;
  }
  if (cursor < body.length) segments.push({ kind: "text", value: body.slice(cursor), key: cursor });
  return segments;
}

function partLength(part: MessageBodyPart): number {
  if (typeof part === "string") return part.length;
  if (part.kind === "mention") return part.name.length;
  if (part.kind === "code" || part.kind === "codeblock") return part.text.length;
  return part.children.reduce((sum, child) => sum + partLength(child) + 1, 1);
}

function Mention({ mention, inverted }: { mention: MessageMention; inverted: boolean }) {
  const inner = (
    <>
      {mention.picture ? <Avatar size="xs" name={mention.name} src={mention.picture.src} aria-hidden /> : null}
      <span>@{mention.name}</span>
    </>
  );
  const base = cn(
    "inline-flex max-w-full items-center gap-1 rounded-full py-px pr-1.5 align-baseline font-medium",
    inverted ? "bg-primary-foreground/20 text-primary-foreground" : "bg-primary/10 text-primary",
    mention.picture ? "pl-0.5" : "pl-1.5",
  );
  if (!mention.onOpen) return <span className={base}>{inner}</span>;
  return (
    <button
      type="button"
      onClick={mention.onOpen}
      className={cn(
        focusRing,
        base,
        "relative transition-colors duration-fast ease-standard before:absolute before:-inset-x-1 before:-inset-y-3 motion-reduce:transition-none",
        inverted ? "hover:bg-primary-foreground/30" : "hover:bg-primary/20",
      )}
    >
      {inner}
    </button>
  );
}

function MessageBody({
  body,
  inverted = false,
  onOpenLink,
}: {
  body: string | readonly MessageBodyPart[];
  inverted?: boolean;
  onOpenLink?: (href: string) => void;
}) {
  if (typeof body !== "string") {
    const placed = body.reduce<{ readonly at: number; readonly parts: readonly { readonly part: MessageBodyPart; readonly at: number }[] }>(
      (sofar, part) => ({ at: sofar.at + partLength(part) + 1, parts: [...sofar.parts, { part, at: sofar.at }] }),
      { at: 0, parts: [] },
    ).parts;
    return (
      <>
        {placed.map(({ part, at }) => {
          if (typeof part === "string") return <MessageBody key={at} body={part} inverted={inverted} onOpenLink={onOpenLink} />;
          if (part.kind === "mention") return <Mention key={at} mention={part} inverted={inverted} />;
          if (part.kind === "bold") return <strong key={at} className="font-semibold"><MessageBody body={part.children} inverted={inverted} onOpenLink={onOpenLink} /></strong>;
          if (part.kind === "italic") return <em key={at} className="italic"><MessageBody body={part.children} inverted={inverted} onOpenLink={onOpenLink} /></em>;
          if (part.kind === "strike") return <del key={at} className="line-through opacity-80"><MessageBody body={part.children} inverted={inverted} onOpenLink={onOpenLink} /></del>;
          if (part.kind === "code") {
            return (
              <code
                key={at}
                className={cn(
                  "rounded-sm px-1 py-0.5 font-mono text-sm",
                  inverted ? "bg-primary-foreground/15 text-primary-foreground" : "bg-secondary text-foreground",
                )}
              >
                {part.text}
              </code>
            );
          }
          if (part.kind === "codeblock") {
            return (
              <span
                key={at}
                className={cn(
                  "my-1 block overflow-x-auto rounded-md border px-2.5 py-2 font-mono text-xs leading-relaxed whitespace-pre-wrap",
                  inverted ? "border-primary-foreground/25 bg-primary-foreground/15 text-primary-foreground" : "border-border/70 bg-secondary/80 text-foreground",
                )}
              >
                <code>{part.text}</code>
              </span>
            );
          }
          return (
            <span
              key={at}
              className={cn(
                "my-0.5 block border-l-2 pl-2.5",
                inverted ? "border-primary-foreground/60 text-primary-foreground/90" : "border-muted-foreground/50 text-muted-foreground",
              )}
            >
              <MessageBody body={part.children} inverted={inverted} onOpenLink={onOpenLink} />
            </span>
          );
        })}
      </>
    );
  }
  const segments = segmentMessageBody(body);
  if (segments.length === 0) return null;
  if (segments.length === 1 && segments[0]?.kind === "text") return <>{segments[0].value}</>;
  return (
    <>
      {segments.map((segment) => (
        segment.kind === "text" ? (
          <Fragment key={segment.key}>{segment.value}</Fragment>
        ) : (
          <a
            key={segment.key}
            href={segment.href}
            target="_blank"
            rel="noopener noreferrer"
            className={cn(
              focusRing,
              "wrap-anywhere underline underline-offset-2",
              inverted ? "text-primary-foreground" : "text-primary",
            )}
            onClick={onOpenLink ? (event) => {
              event.preventDefault();
              event.stopPropagation();
              onOpenLink(segment.href);
            } : undefined}
          >
            {segment.value}
          </a>
        )
      ))}
    </>
  );
}

function DeliveryMark({ status, inverted }: { status?: MessageDeliveryStatus; inverted: boolean }) {
  if (!status) return null;
  if (status === "sending") return <Spinner size="sm" role="status" aria-label="Sending" className={cn("size-3", inverted ? "text-primary-foreground/80" : "text-muted-foreground")} />;
  if (status === "sent") return <Check role="img" aria-label="Sent" className={cn("size-3.5 shrink-0", inverted ? "text-primary-foreground/85" : "text-muted-foreground")} />;
  if (status === "delivered") return <CheckCheck role="img" aria-label="Delivered" className={cn("size-3.5 shrink-0", inverted ? "text-primary-foreground/85" : "text-muted-foreground")} />;
  if (status === "read") {
    return (
      <span
        role="img"
        aria-label="Read"
        className={cn("inline-flex shrink-0 items-center gap-0.5 text-2xs font-medium", inverted ? "text-primary-foreground" : "text-primary")}
      >
        <CheckCheck aria-hidden className="size-3.5 shrink-0" />
        <span aria-hidden>Read</span>
      </span>
    );
  }
  return <AlertCircle role="img" aria-label="Failed to send" className={cn("size-3.5 shrink-0", inverted ? "text-primary-foreground" : "text-destructive")} />;
}

function ReplyQuote({ replyTo, inverted }: { replyTo: MessageReplyQuote; inverted: boolean }) {
  const inner = (
    <>
      <span
        aria-hidden
        className={cn(
          "absolute inset-y-1.5 left-1.5 w-[3px] rounded-full",
          inverted ? "bg-primary-foreground/85" : "bg-primary",
        )}
      />
      <span className={cn("truncate text-xs leading-tight font-semibold", inverted ? "text-primary-foreground" : "text-primary")}>{replyTo.sender}</span>
      <span className={cn("line-clamp-1 text-xs leading-snug", inverted ? "text-primary-foreground/85" : "text-foreground/70")}>{replyTo.excerpt}</span>
    </>
  );
  const base = cn(
    "relative flex max-w-full flex-col gap-0.5 overflow-hidden rounded-lg py-1.5 pr-2.5 pl-3.5 text-left",
    inverted ? "bg-primary-foreground/15" : "bg-primary/8 dark:bg-primary/15",
  );
  if (replyTo.onJump) {
    return (
      <button
        type="button"
        onClick={replyTo.onJump}
        className={cn(
          focusRing,
          base,
          "transition-colors duration-fast ease-standard motion-reduce:transition-none",
          inverted ? "hover:bg-primary-foreground/25" : "hover:bg-primary/14",
        )}
      >
        {inner}
      </button>
    );
  }
  return <div className={base}>{inner}</div>;
}

const QUICK_REACTIONS: readonly QuickReaction[] = [
  { emoji: "👍", label: "Thumbs up" },
  { emoji: "❤️", label: "Heart" },
  { emoji: "😂", label: "Laugh" },
  { emoji: "🔥", label: "Fire" },
  { emoji: "👀", label: "Eyes" },
  { emoji: "🎉", label: "Party" },
];

function plainBodyText(body: string | readonly MessageBodyPart[]): string {
  if (typeof body === "string") return body;
  return body.map((part) => {
    if (typeof part === "string") return part;
    if (part.kind === "mention") return `@${part.name}`;
    if (part.kind === "code" || part.kind === "codeblock") return part.text;
    return plainBodyText(part.children);
  }).join("").trim();
}

const actionSheetRowClass = cn(
  focusRing,
  "flex min-h-11 w-full items-center gap-3 rounded-xl px-3 text-left text-base font-medium text-foreground transition-colors duration-fast ease-standard motion-reduce:transition-none hover:bg-accent active:bg-accent",
);

const srOnlyActionsTriggerClass = cn(
  focusRing,
  "sr-only focus-visible:not-sr-only focus-visible:absolute focus-visible:top-1.5 focus-visible:right-1.5 focus-visible:z-10 focus-visible:inline-flex focus-visible:size-7 focus-visible:items-center focus-visible:justify-center focus-visible:rounded-full focus-visible:border focus-visible:border-border/70 focus-visible:bg-popover focus-visible:text-foreground focus-visible:shadow-sm",
);

function MessageActionSheet({
  sender,
  excerpt,
  open,
  onOpenChange,
  triggerClassName,
  visuallyHiddenTrigger,
  replyLabel,
  pinned,
  onReply,
  onCopy,
  onForward,
  onPin,
  onReact,
  quickReactions = QUICK_REACTIONS,
  onEdit,
  onDelete,
}: Pick<MessageItemProps, "pinned" | "onReply" | "onCopy" | "onForward" | "onPin" | "onReact" | "quickReactions" | "onEdit" | "onDelete"> & {
  sender: string;
  excerpt: string | undefined;
  open: boolean;
  onOpenChange: (next: boolean) => void;
  triggerClassName: string;
  visuallyHiddenTrigger: boolean;
  replyLabel: string;
}) {
  const handleTriggerKey = (event: KeyboardEvent<HTMLButtonElement>) => {
    if (event.key !== "Enter" && event.key !== " ") return;
    event.preventDefault();
    onOpenChange(true);
  };
  const chooseAction = (action: () => void) => () => {
    onOpenChange(false);
    action();
  };
  return (
    <>
      <button
        type="button"
        aria-label="Message actions"
        aria-haspopup="dialog"
        aria-expanded={open}
        data-state={open ? "open" : "closed"}
        onClick={() => onOpenChange(true)}
        onKeyDown={handleTriggerKey}
        className={visuallyHiddenTrigger ? srOnlyActionsTriggerClass : cn(
          focusRing,
          "inline-flex size-7 items-center justify-center rounded-full border border-border/70 bg-popover/95 text-muted-foreground shadow-sm transition-opacity duration-fast ease-standard motion-reduce:transition-none hover:bg-accent hover:text-foreground focus-visible:opacity-100 data-[state=open]:opacity-100",
          triggerClassName,
        )}
      >
        <Ellipsis aria-hidden className="size-4" />
      </button>
      <Sheet open={open} onOpenChange={onOpenChange}>
        <SheetContent
          title={sender}
          description={excerpt ? <span className="line-clamp-2">{excerpt}</span> : undefined}
          closeLabel="Close message actions"
          className="bottom-0"
        >
          <div role="menu" aria-label="Message actions" className="flex flex-col gap-3 pb-1">
            {onReact ? (
              <div role="group" aria-label="Quick reactions" className="flex items-center justify-between gap-1 rounded-action bg-secondary/80 p-1.5">
                {quickReactions.map((reaction) => (
                  <button
                    key={reaction.emoji}
                    type="button"
                    role="menuitem"
                    aria-label={`React with ${reaction.label}`}
                    onClick={chooseAction(() => onReact(reaction.value ?? reaction.emoji))}
                    className={cn(
                      focusRing,
                      "inline-flex size-10 flex-1 items-center justify-center rounded-full text-xl transition-colors duration-fast ease-standard motion-reduce:transition-none hover:bg-accent active:scale-95",
                    )}
                  >
                    <span aria-hidden>{reaction.emoji}</span>
                  </button>
                ))}
              </div>
            ) : null}
            <div className="flex flex-col gap-0.5">
              {onReply ? (
                <button type="button" role="menuitem" onClick={chooseAction(onReply)} className={actionSheetRowClass}>
                  <CornerUpLeft aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
                  <span>{replyLabel}</span>
                </button>
              ) : null}
              {onCopy ? (
                <button type="button" role="menuitem" onClick={chooseAction(onCopy)} className={actionSheetRowClass}>
                  <Copy aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
                  <span>Copy</span>
                </button>
              ) : null}
              {onForward ? (
                <button type="button" role="menuitem" onClick={chooseAction(onForward)} className={actionSheetRowClass}>
                  <Forward aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
                  <span>Forward</span>
                </button>
              ) : null}
              {onPin ? (
                <button type="button" role="menuitem" onClick={chooseAction(onPin)} className={actionSheetRowClass}>
                  {pinned ? <PinOff aria-hidden className="size-4.5 shrink-0 text-muted-foreground" /> : <Pin aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />}
                  <span>{pinned ? "Unpin" : "Pin"}</span>
                </button>
              ) : null}
              {onEdit ? (
                <button type="button" role="menuitem" onClick={chooseAction(onEdit)} className={actionSheetRowClass}>
                  <Pencil aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
                  <span>Edit</span>
                </button>
              ) : null}
              {onDelete ? (
                <>
                  <div role="separator" className="my-1 h-px bg-border/50" />
                  <button
                    type="button"
                    role="menuitem"
                    onClick={chooseAction(onDelete)}
                    className={cn(actionSheetRowClass, "text-destructive hover:bg-destructive/10 active:bg-destructive/15")}
                  >
                    <Trash2 aria-hidden className="size-4.5 shrink-0" />
                    <span>Delete</span>
                  </button>
                </>
              ) : null}
            </div>
          </div>
        </SheetContent>
      </Sheet>
    </>
  );
}

function MessageActions({
  presentation,
  sender,
  excerpt,
  align,
  open,
  onOpenChange,
  triggerClassName,
  visuallyHiddenTrigger = false,
  replyLabel,
  ...handlers
}: Pick<MessageItemProps, "pinned" | "onReply" | "onCopy" | "onForward" | "onPin" | "onReact" | "quickReactions" | "onEdit" | "onDelete"> & {
  presentation: "menu" | "sheet";
  sender: string;
  excerpt: string | undefined;
  align: "start" | "end";
  open: boolean;
  onOpenChange: (next: boolean) => void;
  triggerClassName: string;
  visuallyHiddenTrigger?: boolean;
  replyLabel: string;
}) {
  const { pinned, onReply, onCopy, onForward, onPin, onReact, quickReactions = QUICK_REACTIONS, onEdit, onDelete } = handlers;
  if (!onReact && !onReply && !onCopy && !onForward && !onPin && !onEdit && !onDelete) return null;
  if (presentation === "sheet") {
    return (
      <MessageActionSheet
        sender={sender}
        excerpt={excerpt}
        open={open}
        onOpenChange={onOpenChange}
        triggerClassName={triggerClassName}
        visuallyHiddenTrigger={visuallyHiddenTrigger}
        replyLabel={replyLabel}
        {...handlers}
      />
    );
  }
  return (
    <Menu open={open} onOpenChange={onOpenChange}>
      <MenuTrigger asChild>
        <button
          type="button"
          aria-label="Message actions"
          className={cn(
            focusRing,
            "inline-flex size-7 items-center justify-center rounded-full border border-border/70 bg-popover/95 text-muted-foreground shadow-sm transition-opacity duration-fast ease-standard motion-reduce:transition-none hover:bg-accent hover:text-foreground focus-visible:opacity-100 data-[state=open]:opacity-100",
            triggerClassName,
          )}
        >
          <Ellipsis aria-hidden className="size-4" />
        </button>
      </MenuTrigger>
      <MenuContent align={align}>
        {onReact ? (
          <div role="group" aria-label="Quick reactions" className="flex items-center justify-between gap-1 border-b border-border/60 px-2 py-1.5">
            {quickReactions.map((reaction) => (
              <MenuItem
                key={reaction.emoji}
                aria-label={`React with ${reaction.label}`}
                onSelect={() => onReact(reaction.value ?? reaction.emoji)}
                className="min-h-10 min-w-10 flex-1 justify-center rounded-full px-0 text-lg"
              >
                <span aria-hidden>{reaction.emoji}</span>
              </MenuItem>
            ))}
          </div>
        ) : null}
        {onReply ? (
          <MenuItem onSelect={onReply}>
            <CornerUpLeft aria-hidden />
            <span>{replyLabel}</span>
          </MenuItem>
        ) : null}
        {onCopy ? (
          <MenuItem onSelect={onCopy}>
            <Copy aria-hidden />
            <span>Copy</span>
          </MenuItem>
        ) : null}
        {onForward ? (
          <MenuItem onSelect={onForward}>
            <Forward aria-hidden />
            <span>Forward</span>
          </MenuItem>
        ) : null}
        {onPin ? (
          <MenuItem onSelect={onPin}>
            {pinned ? <PinOff aria-hidden /> : <Pin aria-hidden />}
            <span>{pinned ? "Unpin" : "Pin"}</span>
          </MenuItem>
        ) : null}
        {onEdit ? (
          <MenuItem onSelect={onEdit}>
            <Pencil aria-hidden />
            <span>Edit</span>
          </MenuItem>
        ) : null}
        {onDelete ? (
          <MenuItem destructive onSelect={onDelete}>
            <Trash2 aria-hidden />
            <span>Delete</span>
          </MenuItem>
        ) : null}
      </MenuContent>
    </Menu>
  );
}

function FailureBar({ errorText, onRetry, onDiscard }: Pick<MessageItemProps, "errorText" | "onRetry" | "onDiscard">) {
  return (
    <div className="flex flex-wrap items-center gap-2 pt-1">
      <span className="text-xs font-medium text-destructive">{errorText ?? "Not sent"}</span>
      {onRetry ? <Button variant="outline" size="sm" onClick={onRetry}>Retry</Button> : null}
      {onDiscard ? <Button variant="ghost" size="sm" onClick={onDiscard}>Discard</Button> : null}
    </div>
  );
}

function ThreadFooter({ thread }: { thread: MessageThreadSummary }) {
  const countLabel = thread.replyCount === 1 ? "1 reply" : `${thread.replyCount} replies`;
  return (
    <button
      type="button"
      onClick={thread.onOpen}
      className={cn(
        focusRing,
        "inline-flex min-h-9 w-fit items-center gap-2 rounded-lg px-2 py-1 text-xs font-medium text-primary transition-colors duration-fast ease-standard motion-reduce:transition-none hover:bg-accent",
      )}
    >
      <MessageSquare aria-hidden className="size-3.5 shrink-0" />
      <span>{countLabel}</span>
      {thread.lastReplyTime ? <span className="font-normal text-muted-foreground">{thread.lastReplyTime}</span> : null}
    </button>
  );
}

const SENDER_NAME_COLORS = [
  "text-primary",
  "text-ok",
  "text-warn",
  "text-info",
  "text-voice-paused",
] as const;

function senderNameColor(sender: string): string {
  let hash = 2166136261;
  for (let index = 0; index < sender.length; index += 1) {
    hash = Math.imul(hash ^ sender.charCodeAt(index), 16777619) >>> 0;
  }
  return SENDER_NAME_COLORS[hash % SENDER_NAME_COLORS.length] ?? "text-primary";
}

function metaSpacerClass(time: string, edited: boolean, pinned: boolean, hasStatus: boolean): string {
  const units = (time.length > 5 ? 4 : 3) + (edited ? 3 : 0) + (pinned ? 1 : 0) + (hasStatus ? 1 : 0);
  if (units <= 3) return "w-14";
  if (units === 4) return "w-17";
  if (units === 5) return "w-20";
  if (units === 6) return "w-24";
  if (units === 7) return "w-28";
  return "w-32";
}

function bubbleRadius(own: boolean, grouped: boolean, groupedAfter: boolean): string {
  if (own) {
    if (!grouped) return "rounded-action rounded-br-box";
    if (grouped && groupedAfter) return "rounded-action rounded-r-box";
    return "rounded-action rounded-tr-box rounded-br-box";
  }
  if (!grouped) return "rounded-action rounded-bl-box";
  if (grouped && groupedAfter) return "rounded-action rounded-l-box";
  return "rounded-action rounded-tl-box rounded-bl-box";
}

function InlineBodyWithMeta({
  body,
  richBody,
  inverted,
  onOpenLink,
  meta,
  spacerClass,
}: {
  body: string | readonly MessageBodyPart[];
  richBody?: ReactNode;
  inverted: boolean;
  onOpenLink?: (href: string) => void;
  meta: ReactNode;
  spacerClass: string;
}) {
  const spacer = <span aria-hidden className={cn("inline-block align-bottom select-none", spacerClass)} />;
  return (
    <div className="relative">
      {richBody !== undefined ? (
        <div className="min-w-0 text-base leading-detail wrap-anywhere whitespace-pre-line">
          {richBody}
          {spacer}
        </div>
      ) : (
        <p className="min-w-0 text-base leading-detail wrap-anywhere whitespace-pre-line">
          <MessageBody body={body} inverted={inverted} onOpenLink={onOpenLink} />
          {spacer}
        </p>
      )}
      <span className="pointer-events-none absolute right-0 bottom-0 leading-none">{meta}</span>
    </div>
  );
}

function CardSurfaceContent({
  showSender,
  sender,
  onOpenSender,
  replyTo,
  inverted,
  media,
  mediaBleed,
  hasBody,
  body,
  richBody,
  afterBody,
  onOpenLink,
  meta,
  overlayMeta,
  spacerClass,
  bodyPadding,
}: {
  showSender: boolean;
  sender: string;
  onOpenSender?: () => void;
  replyTo?: MessageReplyQuote;
  inverted: boolean;
  media?: ReactNode;
  mediaBleed: boolean;
  hasBody: boolean;
  body: string | readonly MessageBodyPart[];
  richBody?: ReactNode;
  afterBody?: ReactNode;
  onOpenLink?: (href: string) => void;
  meta: ReactNode;
  overlayMeta: ReactNode;
  spacerClass: string;
  bodyPadding: string;
}) {
  const senderHeader = showSender ? (
    onOpenSender ? (
      <button
        type="button"
        onClick={onOpenSender}
        className={cn(focusRing, "w-fit max-w-full truncate rounded-sm text-left text-xs leading-tight font-semibold hover:underline", senderNameColor(sender))}
      >
        {sender}
      </button>
    ) : (
      <span className={cn("truncate text-xs leading-tight font-semibold", senderNameColor(sender))}>{sender}</span>
    )
  ) : null;

  if (mediaBleed && media !== undefined) {
    const hasLower = hasBody || afterBody !== undefined;
    return (
      <>
        {senderHeader || replyTo ? (
          <div className="flex flex-col gap-1 px-3 pt-2 pb-1.5">
            {senderHeader}
            {replyTo ? <ReplyQuote replyTo={replyTo} inverted={inverted} /> : null}
          </div>
        ) : null}
        <div className="relative w-full">
          {media}
          {!hasLower ? (
            <span className="pointer-events-none absolute right-2 bottom-2 inline-flex items-center rounded-full bg-camera-panel/80 px-2 py-0.5 leading-none backdrop-blur-xs">
              {overlayMeta}
            </span>
          ) : null}
        </div>
        {hasLower ? (
          <div className={cn("flex flex-col gap-1.5", bodyPadding)}>
            {afterBody !== undefined ? (
              <>
                {hasBody ? (
                  <div className="min-w-0 text-base leading-detail wrap-anywhere whitespace-pre-line">
                    {richBody ?? <MessageBody body={body} inverted={inverted} onOpenLink={onOpenLink} />}
                  </div>
                ) : null}
                {afterBody}
                <div className="flex items-center justify-end pt-0.5">{meta}</div>
              </>
            ) : (
              <InlineBodyWithMeta body={body} richBody={richBody} inverted={inverted} onOpenLink={onOpenLink} meta={meta} spacerClass={spacerClass} />
            )}
          </div>
        ) : null}
      </>
    );
  }

  return (
    <>
      {senderHeader}
      {replyTo ? <ReplyQuote replyTo={replyTo} inverted={inverted} /> : null}
      {media}
      {afterBody !== undefined ? (
        <>
          {hasBody ? (
            <div className="min-w-0 text-base leading-detail wrap-anywhere whitespace-pre-line">
              {richBody ?? <MessageBody body={body} inverted={inverted} onOpenLink={onOpenLink} />}
            </div>
          ) : null}
          {afterBody}
          <div className="flex items-center justify-end pt-0.5">{meta}</div>
        </>
      ) : hasBody || media === undefined ? (
        <InlineBodyWithMeta body={body} richBody={richBody} inverted={inverted} onOpenLink={onOpenLink} meta={meta} spacerClass={spacerClass} />
      ) : (
        <div className="flex items-center justify-end pt-0.5">{meta}</div>
      )}
    </>
  );
}

function isInteractiveTarget(target: EventTarget | null): boolean {
  return target instanceof Element && target.closest("a, button, input, textarea, [role='menuitem']") !== null;
}

function hasTextSelection(node: Element): boolean {
  return node.ownerDocument.getSelection()?.isCollapsed === false;
}

function messageActionGestures(hasActions: boolean, openMenu: () => void) {
  return {
    onClick: (event: MouseEvent<HTMLElement>) => {
      if (!hasActions || isInteractiveTarget(event.target) || hasTextSelection(event.currentTarget)) return;
      openMenu();
    },
    onContextMenu: (event: MouseEvent<HTMLElement>) => {
      if (!hasActions || isInteractiveTarget(event.target) || hasTextSelection(event.currentTarget)) return;
      event.preventDefault();
      openMenu();
    },
  };
}

function CompactMessageView({
  sender,
  avatarSrc,
  grouped,
  onOpenSender,
  time,
  body,
  richBody,
  media,
  afterBody,
  belowBubble,
  replyTo,
  edited,
  failed,
  errorText,
  onRetry,
  onDiscard,
  thread,
  reactions,
  onOpenLink,
  highlighted,
  hasActions,
  hasBody,
  gestures,
  meta,
  actionsNode,
  className,
  articleProps,
}: {
  sender: string;
  avatarSrc?: string;
  grouped: boolean;
  onOpenSender?: () => void;
  time: string;
  body: string | readonly MessageBodyPart[];
  richBody?: ReactNode;
  media?: ReactNode;
  afterBody?: ReactNode;
  belowBubble?: ReactNode;
  replyTo?: MessageReplyQuote;
  edited: boolean;
  failed: boolean;
  errorText?: string;
  onRetry?: () => void;
  onDiscard?: () => void;
  thread?: MessageThreadSummary;
  reactions?: ReactNode;
  onOpenLink?: (href: string) => void;
  highlighted: boolean;
  hasActions: boolean;
  hasBody: boolean;
  gestures: ReturnType<typeof messageActionGestures>;
  meta: ReactNode;
  actionsNode: ReactNode;
  className?: string;
  articleProps: Omit<ComponentProps<"article">, "children" | "onCopy">;
}) {
  const avatarNode = grouped ? (
    <span aria-hidden className="w-8 shrink-0" />
  ) : onOpenSender ? (
    <button
      type="button"
      onClick={onOpenSender}
      className={cn(focusRing, "mt-0.5 shrink-0 rounded-md")}
    >
      <span className="sr-only">{`Open ${sender} profile`}</span>
      <Avatar size="sm" shape="rounded" name={sender} src={avatarSrc} aria-hidden />
    </button>
  ) : (
    <Avatar size="sm" shape="rounded" name={sender} src={avatarSrc} aria-hidden className="mt-0.5" />
  );
  return (
    <article
      aria-label={`${sender} at ${time}`}
      data-highlighted={highlighted ? "true" : undefined}
      {...gestures}
      className={cn(
        "group/msg relative flex scroll-mt-4 items-start gap-2.5 px-3 text-foreground transition-colors duration-slow ease-standard motion-reduce:transition-none",
        grouped ? "py-0.5" : "pt-2.5 pb-0.5",
        hasActions && "hover:bg-secondary/45",
        highlighted && "rounded-tile bg-accent/60 ring-2 ring-primary/40",
        className,
      )}
      {...articleProps}
    >
      {avatarNode}
      <div className="flex min-w-0 flex-1 flex-col gap-0.5">
        {!grouped ? (
          <div className="flex min-w-0 items-baseline gap-2">
            {onOpenSender ? (
              <button
                type="button"
                onClick={onOpenSender}
                className={cn(focusRing, "truncate rounded-sm text-sm font-semibold text-foreground hover:underline")}
              >
                {sender}
              </button>
            ) : (
              <span className="truncate text-sm font-semibold">{sender}</span>
            )}
            {meta}
          </div>
        ) : null}
        {replyTo ? <ReplyQuote replyTo={replyTo} inverted={false} /> : null}
        {media}
        {hasBody || media === undefined ? (
          richBody !== undefined ? (
            <div className={cn("min-w-0 text-base leading-snug wrap-anywhere whitespace-pre-line", failed && "rounded-md border border-destructive px-2.5 py-1.5")}>
              {richBody}
            </div>
          ) : (
            <p className={cn("min-w-0 text-base leading-snug wrap-anywhere whitespace-pre-line", failed && "rounded-md border border-destructive px-2.5 py-1.5")}>
              <MessageBody body={body} onOpenLink={onOpenLink} />
            </p>
          )
        ) : null}
        {afterBody}
        {belowBubble}
        {grouped && edited ? <div className="flex items-center gap-1">{meta}</div> : null}
        {failed ? <FailureBar errorText={errorText} onRetry={onRetry} onDiscard={onDiscard} /> : null}
        {reactions ? <div className="pt-1">{reactions}</div> : null}
        {thread ? <ThreadFooter thread={thread} /> : null}
      </div>
      {actionsNode}
    </article>
  );
}

/**
 * One timeline message supporting Telegram-style bubbles, wide broadcast channel cards, and Slack-style
 * author-grouped compact rows, with inline reply quotes, edited and delivery markers, failed retry/discard
 * actions, thread summaries, tap-to-act quick actions and reactions.
 */
export function MessageItem({
  layout,
  sender,
  avatarSrc,
  grouped = false,
  groupedAfter = false,
  own = false,
  showAvatar = true,
  showSender = true,
  onOpenSender,
  time,
  body,
  richBody,
  media,
  afterBody,
  belowBubble,
  mediaBleed = false,
  replyTo,
  edited = false,
  pinned = false,
  status,
  errorText,
  onRetry,
  onDiscard,
  thread,
  onReply,
  replyLabel = "Reply",
  onCopy,
  onForward,
  onPin,
  onEdit,
  onDelete,
  onReact,
  quickReactions,
  actionPresentation = "menu",
  actionExcerpt,
  actionsOpen,
  onActionsOpenChange,
  reactions,
  onOpenLink,
  highlighted = false,
  className,
  ...props
}: MessageItemProps) {
  const [uncontrolledOpen, setUncontrolledOpen] = useState(false);
  const controlled = actionsOpen !== undefined;
  const menuOpen = controlled ? actionsOpen : uncontrolledOpen;
  const setMenuOpen = (next: boolean) => {
    if (!controlled) setUncontrolledOpen(next);
    onActionsOpenChange?.(next);
  };
  const hasActions = Boolean(onReact || onReply || onCopy || onForward || onPin || onEdit || onDelete);
  const failed = status === "failed";
  const hasBody = richBody !== undefined || (typeof body === "string" ? body !== "" : body.length > 0);
  const inverted = layout === "bubble" && own;
  const sheetTitle = own ? "Your message" : sender;
  const sheetExcerpt = actionExcerpt ?? plainBodyText(body);
  const gestures = messageActionGestures(hasActions, () => { setMenuOpen(true); });

  const meta = (
    <span className={cn("inline-flex items-center gap-1 whitespace-nowrap tabular-nums select-none", inverted ? "text-2xs text-primary-foreground/80" : "text-2xs text-muted-foreground")}>
      {pinned ? <Pin role="img" aria-label="Pinned" className={cn("size-3 shrink-0", inverted ? "text-primary-foreground/85" : "text-primary")} /> : null}
      {edited ? <span>edited</span> : null}
      <span>{time}</span>
      <DeliveryMark status={status} inverted={inverted} />
    </span>
  );
  const overlayMeta = (
    <span className="inline-flex items-center gap-1 text-2xs whitespace-nowrap text-dial-foreground tabular-nums select-none">
      {pinned ? <Pin role="img" aria-label="Pinned" className="size-3 shrink-0 text-dial-foreground/90" /> : null}
      {edited ? <span>edited</span> : null}
      <span>{time}</span>
      <DeliveryMark status={status} inverted />
    </span>
  );
  const spacerClass = metaSpacerClass(time, edited, pinned, status !== undefined);
  const renderActions = (align: "start" | "end", triggerClassName: string, visuallyHiddenTrigger = false) => (
    <MessageActions
      presentation={actionPresentation}
      sender={sheetTitle}
      excerpt={sheetExcerpt}
      align={align}
      open={menuOpen}
      onOpenChange={setMenuOpen}
      visuallyHiddenTrigger={visuallyHiddenTrigger}
      triggerClassName={triggerClassName}
      replyLabel={replyLabel}
      pinned={pinned}
      onReply={onReply}
      onCopy={onCopy}
      onForward={onForward}
      onPin={onPin}
      onReact={onReact}
      quickReactions={quickReactions}
      onEdit={onEdit}
      onDelete={onDelete}
    />
  );

  if (layout === "compact") {
    return (
      <CompactMessageView
        sender={sender}
        avatarSrc={avatarSrc}
        grouped={grouped}
        onOpenSender={onOpenSender}
        time={time}
        body={body}
        richBody={richBody}
        media={media}
        afterBody={afterBody}
        belowBubble={belowBubble}
        replyTo={replyTo}
        edited={edited}
        failed={failed}
        errorText={errorText}
        onRetry={onRetry}
        onDiscard={onDiscard}
        thread={thread}
        reactions={reactions}
        onOpenLink={onOpenLink}
        highlighted={highlighted}
        hasActions={hasActions}
        hasBody={hasBody}
        gestures={gestures}
        meta={meta}
        actionsNode={renderActions("end", "absolute top-1 right-2 opacity-0 group-hover/msg:opacity-100")}
        className={className}
        articleProps={props}
      />
    );
  }

  const sharedSurface = {
    sender,
    replyTo,
    media,
    mediaBleed,
    hasBody,
    body,
    richBody,
    afterBody,
    onOpenLink,
    meta,
    overlayMeta,
    spacerClass,
  };

  if (layout === "channel") {
    return (
      <article
        aria-label={`${sender} at ${time}`}
        data-highlighted={highlighted ? "true" : undefined}
        className={cn("group/msg flex min-w-0 scroll-mt-4 flex-col gap-1.5 px-2.5", grouped ? "pt-1.5" : "pt-2.5", className)}
        {...props}
      >
        <div
          data-alpha-bubble={own ? "own" : "incoming"}
          {...gestures}
          className={cn(
            "relative flex w-full min-w-0 flex-col gap-1.5 rounded-action border border-border/50 bg-secondary/75 text-foreground transition-colors duration-slow ease-standard motion-reduce:transition-none",
            mediaBleed ? "overflow-hidden p-0" : "px-3.5 py-2.5",
            failed && "border-destructive",
            highlighted && "ring-2 ring-primary/60",
          )}
        >
          <CardSurfaceContent {...sharedSurface} showSender={false} inverted={false} bodyPadding="px-3.5 pt-2 pb-2.5" />
          {renderActions("end", "absolute top-2 right-2 opacity-0 group-hover/msg:opacity-100", actionPresentation === "sheet")}
        </div>
        {belowBubble ? <div className="w-full">{belowBubble}</div> : null}
        {failed ? <FailureBar errorText={errorText} onRetry={onRetry} onDiscard={onDiscard} /> : null}
        {reactions ? <div className="pl-0.5">{reactions}</div> : null}
        {thread ? <ThreadFooter thread={thread} /> : null}
      </article>
    );
  }

  const showBubbleAvatar = !own && showAvatar;
  const renderAvatarHere = showBubbleAvatar && !groupedAfter;
  const showBubbleSender = !own && showSender && !grouped;
  const photoOnly = mediaBleed && !hasBody && afterBody === undefined;

  return (
    <article
      aria-label={`${own ? "You" : sender} at ${time}`}
      data-highlighted={highlighted ? "true" : undefined}
      className={cn(
        "group/msg flex min-w-0 scroll-mt-4 flex-col gap-1",
        showBubbleAvatar ? "px-2" : "px-2.5",
        grouped ? "pt-[3px]" : "pt-2",
        own ? "items-end" : "items-start",
        className,
      )}
      {...props}
    >
      <div className={cn("flex min-w-0 items-end gap-1.5", showBubbleAvatar ? "max-w-[94%]" : "max-w-[85%]", own && "flex-row-reverse")}>
        {showBubbleAvatar ? (
          renderAvatarHere ? (
            onOpenSender ? (
              <button
                type="button"
                onClick={onOpenSender}
                className={cn(focusRing, "shrink-0 rounded-full")}
              >
                <span className="sr-only">{`Open ${sender} profile`}</span>
                <Avatar size="sm" name={sender} src={avatarSrc} aria-hidden />
              </button>
            ) : (
              <Avatar size="sm" name={sender} src={avatarSrc} aria-hidden />
            )
          ) : (
            <span aria-hidden className="w-8 shrink-0" />
          )
        ) : null}
        <div
          data-alpha-bubble={own ? "own" : "incoming"}
          {...gestures}
          className={cn(
            "relative flex min-w-0 flex-col gap-1 transition-colors duration-slow ease-standard motion-reduce:transition-none",
            mediaBleed ? "overflow-hidden p-0" : "px-3 py-1.5",
            bubbleRadius(own, grouped, groupedAfter),
            photoOnly
              ? "bg-muted/30 text-foreground"
              : own
                ? "bg-primary text-primary-foreground"
                : "border border-border/45 bg-secondary/90 text-foreground",
            failed && "border border-destructive",
            highlighted && "ring-2 ring-primary/60",
          )}
        >
          <CardSurfaceContent {...sharedSurface} showSender={showBubbleSender} onOpenSender={onOpenSender} inverted={own} bodyPadding="px-3 pt-1.5 pb-2" />
          {renderActions(
            own ? "end" : "start",
            cn("absolute -top-2 opacity-0 group-hover/msg:opacity-100", own ? "-left-2" : "-right-2"),
            actionPresentation === "sheet",
          )}
        </div>
      </div>
      {belowBubble ? <div className={cn("min-w-0", showBubbleAvatar ? "max-w-[94%] pl-9.5" : "max-w-[85%]")}>{belowBubble}</div> : null}
      {failed ? <FailureBar errorText={errorText} onRetry={onRetry} onDiscard={onDiscard} /> : null}
      {reactions ? <div className={cn(showBubbleAvatar && "pl-9.5")}>{reactions}</div> : null}
      {thread ? <ThreadFooter thread={thread} /> : null}
    </article>
  );
}

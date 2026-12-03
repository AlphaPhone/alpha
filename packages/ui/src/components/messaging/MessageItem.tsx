import { type ComponentProps, Fragment, type ReactNode } from "react";
import { AlertCircle, Check, CheckCheck, CornerUpLeft, Ellipsis, MessageSquare, Pencil, Trash2 } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Avatar } from "../Avatar.tsx";
import { Button } from "../Button.tsx";
import { Menu, MenuContent, MenuItem, MenuTrigger } from "../Menu.tsx";
import { Spinner } from "../Spinner.tsx";

/** Delivery state of an outgoing message. */
export type MessageDeliveryStatus = "sending" | "sent" | "read" | "failed";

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

/** A piece of a message body: text, whose links are drawn as links, or a person it mentions. */
export type MessageBodyPart = string | MessageMention;

/** Thread reply summary displayed beneath a parent message. */
export type MessageThreadSummary = {
  /** Number of replies in the thread. */
  replyCount: number;
  /** Formatted timestamp of the latest reply, when available. */
  lastReplyTime?: string;
  /** Opens the thread drawer or pane. */
  onOpen: () => void;
};

export type MessageItemProps = Omit<ComponentProps<"article">, "children"> & {
  /** Visual layout: Telegram-style chat bubble or Slack-style author-grouped row. */
  layout: "bubble" | "compact";
  /** Display name of the author. */
  sender: string;
  /** Optional author avatar URL. */
  avatarSrc?: string;
  /** Hides repeated sender identity for consecutive messages by the same author. */
  grouped?: boolean;
  /** Message was sent by the current user. */
  own?: boolean;
  /** Formatted timestamp of the message. */
  time: string;
  /** Message body: text, or text between the people it mentions. */
  body: string | readonly MessageBodyPart[];
  /** Optional media or attachment content shown above the message body. */
  media?: ReactNode;
  /** Optional quoted reply reference shown above the body. */
  replyTo?: MessageReplyQuote;
  /** Marks the message as edited after sending. */
  edited?: boolean;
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
  /** Opens edit mode for this message. */
  onEdit?: () => void;
  /** Requests deletion of this message. */
  onDelete?: () => void;
  /** Applies the chosen quick reaction emoji to this message. */
  onReact?: (emoji: string) => void;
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

function Mention({ mention }: { mention: MessageMention }) {
  const inner = (
    <>
      {mention.picture ? <Avatar size="xs" name={mention.name} src={mention.picture.src} aria-hidden /> : null}
      <span>@{mention.name}</span>
    </>
  );
  const base = cn("inline-flex max-w-full items-center gap-1 rounded-full bg-primary/10 py-px pr-1.5 align-baseline font-medium text-primary", mention.picture ? "pl-0.5" : "pl-1.5");
  if (!mention.onOpen) return <span className={base}>{inner}</span>;
  return (
    <button
      type="button"
      onClick={mention.onOpen}
      className={cn(focusRing, base, "relative transition-colors duration-fast ease-standard before:absolute before:-inset-x-1 before:-inset-y-3 motion-reduce:transition-none hover:bg-primary/20")}
    >
      {inner}
    </button>
  );
}

function MessageBody({ body, onOpenLink }: { body: string | readonly MessageBodyPart[]; onOpenLink?: (href: string) => void }) {
  if (typeof body !== "string") {
    const placed = body.reduce<{ readonly at: number; readonly parts: readonly { readonly part: MessageBodyPart; readonly at: number }[] }>(
      (sofar, part) => ({ at: sofar.at + (typeof part === "string" ? part.length : part.name.length) + 1, parts: [...sofar.parts, { part, at: sofar.at }] }),
      { at: 0, parts: [] },
    ).parts;
    return (
      <>
        {placed.map(({ part, at }) => (
          typeof part === "string"
            ? <MessageBody key={at} body={part} onOpenLink={onOpenLink} />
            : <Mention key={at} mention={part} />
        ))}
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
            className={cn(focusRing, "wrap-anywhere text-primary underline underline-offset-2")}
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

function DeliveryMark({ status }: { status?: MessageDeliveryStatus }) {
  if (!status) return null;
  if (status === "sending") return <Spinner size="sm" role="status" aria-label="Sending" className="size-3.5 text-muted-foreground" />;
  if (status === "sent") return <Check role="img" aria-label="Sent" className="size-3.5 shrink-0 text-muted-foreground" />;
  if (status === "read") return <CheckCheck role="img" aria-label="Read" className="size-3.5 shrink-0 text-primary" />;
  return <AlertCircle role="img" aria-label="Failed to send" className="size-3.5 shrink-0 text-destructive" />;
}

function ReplyQuote({ replyTo }: { replyTo: MessageReplyQuote }) {
  const inner = (
    <>
      <span className="truncate text-xs font-semibold text-foreground">{replyTo.sender}</span>
      <span className="line-clamp-2 text-xs text-muted-foreground">{replyTo.excerpt}</span>
    </>
  );
  const base = "flex max-w-full flex-col gap-0.5 rounded-sm border-l-2 border-primary bg-muted/60 px-2.5 py-1.5 text-left";
  if (replyTo.onJump) {
    return (
      <button type="button" onClick={replyTo.onJump} className={cn(focusRing, base, "transition-colors duration-fast ease-standard motion-reduce:transition-none hover:bg-accent")}>
        {inner}
      </button>
    );
  }
  return <div className={base}>{inner}</div>;
}

const QUICK_REACTIONS = [
  { emoji: "👍", label: "Thumbs up" },
  { emoji: "❤️", label: "Heart" },
  { emoji: "😂", label: "Laugh" },
  { emoji: "🔥", label: "Fire" },
  { emoji: "👀", label: "Eyes" },
] as const;

function MessageActions({
  align,
  onReply,
  onReact,
  onEdit,
  onDelete,
}: Pick<MessageItemProps, "onReply" | "onReact" | "onEdit" | "onDelete"> & { align: "start" | "end" }) {
  if (!onReact && !onReply && !onEdit && !onDelete) return null;
  return (
    <Menu>
      <MenuTrigger asChild>
        <button
          type="button"
          aria-label="Message actions"
          className={cn(
            focusRing,
            "inline-flex min-h-11 min-w-11 shrink-0 items-center justify-center rounded-full text-muted-foreground/75 transition-colors duration-fast ease-standard motion-reduce:transition-none hover:bg-accent hover:text-foreground data-[state=open]:bg-accent data-[state=open]:text-foreground",
          )}
        >
          <Ellipsis aria-hidden className="size-4.5" />
        </button>
      </MenuTrigger>
      <MenuContent align={align}>
        {onReact ? (
          <div role="group" aria-label="Quick reactions" className="flex items-center justify-between gap-1 border-b border-border/60 px-2 py-1.5">
            {QUICK_REACTIONS.map((reaction) => (
              <MenuItem
                key={reaction.emoji}
                aria-label={`React with ${reaction.label}`}
                onSelect={() => onReact(reaction.emoji)}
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
            <span>Reply</span>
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
        "inline-flex min-h-11 w-fit items-center gap-2 rounded-lg px-2 py-1 text-xs font-medium text-primary transition-colors duration-fast ease-standard motion-reduce:transition-none hover:bg-accent",
      )}
    >
      <MessageSquare aria-hidden className="size-3.5 shrink-0" />
      <span>{countLabel}</span>
      {thread.lastReplyTime ? <span className="font-normal text-muted-foreground">{thread.lastReplyTime}</span> : null}
    </button>
  );
}

/**
 * One timeline message supporting Telegram-style bubbles and Slack-style author-grouped compact rows, with inline
 * reply quotes, edited and delivery markers, failed retry/discard actions, thread summaries, quick actions and reactions.
 */
export function MessageItem({
  layout,
  sender,
  avatarSrc,
  grouped = false,
  own = false,
  time,
  body,
  media,
  replyTo,
  edited = false,
  status,
  errorText,
  onRetry,
  onDiscard,
  thread,
  onReply,
  onEdit,
  onDelete,
  onReact,
  reactions,
  onOpenLink,
  highlighted = false,
  className,
  ...props
}: MessageItemProps) {
  const failed = status === "failed";
  const hasBody = typeof body === "string" ? body !== "" : body.length > 0;
  const meta = (
    <span className="inline-flex items-center gap-1.5 text-xs text-muted-foreground">
      {edited ? <span>edited</span> : null}
      <span>{time}</span>
      <DeliveryMark status={status} />
    </span>
  );
  const actions = (
    <MessageActions
      align={layout === "compact" || own ? "end" : "start"}
      onReply={onReply}
      onReact={onReact}
      onEdit={onEdit}
      onDelete={onDelete}
    />
  );
  if (layout === "compact") {
    return (
      <article
        aria-label={`${sender} at ${time}`}
        data-highlighted={highlighted ? "true" : undefined}
        className={cn(
          "flex scroll-mt-4 items-start gap-3 px-4 py-1.5 text-foreground transition-colors duration-slow ease-standard motion-reduce:transition-none",
          highlighted && "rounded-tile bg-accent/60 ring-2 ring-primary/40",
          className,
        )}
        {...props}
      >
        {grouped ? <span aria-hidden className="w-8 shrink-0" /> : <Avatar size="sm" name={sender} src={avatarSrc} aria-hidden className="mt-0.5" />}
        <div className="flex min-w-0 flex-1 flex-col gap-1">
          {!grouped ? (
            <div className="flex items-center justify-between gap-2">
              <div className="flex min-w-0 items-baseline gap-2">
                <span className="truncate text-sm font-semibold">{sender}</span>
                {meta}
              </div>
              {actions}
            </div>
          ) : null}
          {replyTo ? <ReplyQuote replyTo={replyTo} /> : null}
          {media}
          <div className="flex items-start justify-between gap-2">
            {hasBody || media === undefined ? (
              <p className={cn("min-w-0 flex-1 text-base wrap-anywhere whitespace-pre-line", failed && "rounded-md border border-destructive px-2.5 py-1.5")}>
                <MessageBody body={body} onOpenLink={onOpenLink} />
              </p>
            ) : <span className="min-w-0 flex-1" />}
            {grouped ? (
              <div className="flex shrink-0 items-center gap-1">
                {meta}
                {actions}
              </div>
            ) : null}
          </div>
          {failed ? <FailureBar errorText={errorText} onRetry={onRetry} onDiscard={onDiscard} /> : null}
          {reactions}
          {thread ? <ThreadFooter thread={thread} /> : null}
        </div>
      </article>
    );
  }
  return (
    <article
      aria-label={`${own ? "You" : sender} at ${time}`}
      data-highlighted={highlighted ? "true" : undefined}
      className={cn("flex min-w-0 scroll-mt-4 flex-col gap-1.5 px-3 py-1", own ? "items-end pl-10" : "items-start pr-10", className)}
      {...props}
    >
      <div className={cn("flex max-w-full min-w-0 items-end gap-1.5", own && "flex-row-reverse")}>
        {!own && !grouped ? <Avatar size="sm" name={sender} src={avatarSrc} aria-hidden /> : !own ? <span aria-hidden className="w-8 shrink-0" /> : null}
        <div
          className={cn(
            "flex min-w-0 flex-col gap-1.5 rounded-tile px-3.5 py-2.5 transition-colors duration-slow ease-standard motion-reduce:transition-none",
            own ? "bg-secondary text-secondary-foreground" : "border border-border bg-card text-card-foreground",
            failed && "border border-destructive",
            highlighted && "bg-accent/60 ring-2 ring-primary/50",
          )}
        >
          {!own && !grouped ? <span className="text-xs font-semibold text-primary">{sender}</span> : null}
          {replyTo ? <ReplyQuote replyTo={replyTo} /> : null}
          {media}
          {hasBody || media === undefined ? <p className="text-base wrap-anywhere whitespace-pre-line"><MessageBody body={body} onOpenLink={onOpenLink} /></p> : null}
          <div className="flex items-center justify-end gap-2">{meta}</div>
        </div>
        {actions}
      </div>
      {failed ? <FailureBar errorText={errorText} onRetry={onRetry} onDiscard={onDiscard} /> : null}
      {reactions}
      {thread ? <ThreadFooter thread={thread} /> : null}
    </article>
  );
}

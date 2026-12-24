import { type ComponentProps, Fragment, type ReactNode, memo, useState } from "react";
import { cn } from "../../lib/cn.ts";
import { type MessageBodyPart, type MessageDeliveryStatus, MessageItem, type QuickReaction } from "./MessageItem.tsx";
import { type MessageReaction, ReactionBar } from "./ReactionBar.tsx";

/** One message of a chat timeline, already projected from its app's wire shape, with what may be done to it. */
export type ChatTimelineMessage = {
  /** Number naming the message within its conversation; every callback is called with it. */
  id: number;
  /** Display name of the author. */
  sender: string;
  /** Optional author avatar URL. */
  avatarSrc?: string | undefined;
  /** Message was sent by the current user. */
  own: boolean;
  /** Hides repeated sender identity for consecutive messages by the same author. */
  grouped?: boolean;
  /** Next message continues the same author's consecutive run (for grouped bubble corners and bottom avatar placement). */
  groupedAfter?: boolean;
  /** Shows the author's avatar gutter on incoming bubbles (enabled for group chats, omitted in 1:1 DMs and channels). */
  showAvatar?: boolean;
  /** Shows the author's name above incoming bubble text (enabled for group chats, omitted in 1:1 DMs and channels). */
  showSender?: boolean;
  /** Optional day divider pill label (`Today`, `Yesterday`, `Dec 2`); drawn when it changes from the previous message. */
  dateLabel?: string | undefined;
  /** Formatted timestamp of the message. */
  time: string;
  /** Optional delivery state for outgoing bubbles. */
  status?: MessageDeliveryStatus | undefined;
  /** Message body: text, or structured mentions and formatted spans. */
  body: string | readonly MessageBodyPart[];
  /** Optional rich formatted body rendered in place of `body` while `body` supplies plain excerpts. */
  richBody?: ReactNode;
  /** Optional media or attachment content shown above the body. */
  media?: ReactNode;
  /** Optional rich attachment or link preview shown inside the message below the body. */
  afterBody?: ReactNode;
  /** Optional interactive controls (such as inline bot buttons) shown directly beneath the bubble. */
  belowBubble?: ReactNode;
  /** Bleeds inline photo media edge-to-edge against the bubble or channel card frame. */
  mediaBleed?: boolean;
  /** Marks the message as edited after sending. */
  edited: boolean;
  /** Marks the message as pinned in the conversation. */
  pinned?: boolean;
  /** Author of the quoted message this one replies to. */
  quoteSender?: string | undefined;
  /** Excerpt of the quoted message this one replies to. */
  quoteExcerpt?: string | undefined;
  /** Id of the quoted message; with `onJumpToQuote`, the quote jumps to it. */
  quoteId?: number | undefined;
  /** Marks the message the reader just jumped to. */
  highlighted?: boolean | undefined;
  /** Aggregated reactions on the message. */
  reactions: ReadonlyArray<MessageReaction>;
  /** Number of thread replies; a thread footer shows only when given. */
  replyCount?: number | undefined;
  /** Formatted timestamp of the latest thread reply. */
  lastReplyTime?: string | undefined;
  /** Offers opening the sender's profile from their avatar or name. */
  canOpenSender?: boolean;
  /** Offers the reply action. */
  canReply: boolean;
  /** Offers copying this message's text. */
  canCopy?: boolean;
  /** Offers forwarding this message to another chat. */
  canForward?: boolean;
  /** Offers pinning or unpinning this message. */
  canPin?: boolean;
  /** Optional short plain-text preview shown at the top of the message action sheet. */
  excerpt?: string | undefined;
  /** Offers the quick reactions and lets reaction chips toggle. */
  canReact: boolean;
  /** Offers the edit action. */
  canEdit: boolean;
  /** Offers the delete action. */
  canRemove: boolean;
};

/** What the timeline asks of its app, by message id. Pass stable functions so unchanged rows are not drawn again. */
type ChatTimelineHandlers = {
  /** Starts a reply to the message. */
  onReply: (id: number) => void;
  /** Copies the message text to the clipboard. */
  onCopy?: ((id: number) => void) | undefined;
  /** Opens a forward picker for message `id`. */
  onForward?: ((id: number) => void) | undefined;
  /** Pins or unpins message `id` in the active conversation. */
  onPin?: ((id: number, unpin: boolean) => void) | undefined;
  /** Adds (`add`) or removes the current user's reaction, named by its `value` when it has one and its emoji otherwise. */
  onReact: (id: number, emoji: string, add: boolean) => void;
  /** Starts editing the message. */
  onEdit: (id: number) => void;
  /** Asks to delete the message. */
  onDelete: (id: number) => void;
  /** Opens the message's thread. */
  onOpenThread?: ((id: number) => void) | undefined;
  /** Jumps to the quoted message `id`, written by `sender`. */
  onJumpToQuote?: ((id: number, sender: string) => void) | undefined;
  /** Opens the sender profile for message `id`. */
  onOpenSender?: ((id: number) => void) | undefined;
};

export type ChatTimelineProps = Omit<ComponentProps<"div">, "children" | "onCopy"> & ChatTimelineHandlers & {
  /** Visual layout of every message: Telegram-style bubbles, wide broadcast channel cards, or Slack-style compact rows. */
  layout: "bubble" | "compact" | "channel";
  /** Presentation for tap/long-press message actions: dropdown menu (default) or mobile bottom sheet. */
  actionPresentation?: "menu" | "sheet";
  /** Label for the reply action (`Reply` by default; e.g. `Reply in thread` for Slack). */
  replyLabel?: string;
  /** The quick reactions every message offers, when the app's service does not take the usual six; pass a stable list. */
  quickReactions?: readonly QuickReaction[];
  /** Messages in display order. */
  messages: ReadonlyArray<ChatTimelineMessage>;
};

type ItemProps = ChatTimelineMessage & ChatTimelineHandlers & Pick<ChatTimelineProps, "quickReactions"> & {
  layout: "bubble" | "compact" | "channel";
  actionPresentation: "menu" | "sheet";
  replyLabel?: string;
};

const itemContainment = "[contain-intrinsic-size:auto_4rem] [content-visibility:auto] focus-within:[content-visibility:visible]";

function sameReactions(a: ReadonlyArray<MessageReaction>, b: ReadonlyArray<MessageReaction>): boolean {
  return a.length === b.length && a.every((item, index) => {
    const other = b[index];
    return other !== undefined
      && item.emoji === other.emoji
      && item.count === other.count
      && item.reacted === other.reacted
      && item.label === other.label
      && item.value === other.value;
  });
}

function sameItem(a: ItemProps, b: ItemProps): boolean {
  const keys = new Set([...Object.keys(a), ...Object.keys(b)]) as Set<keyof ItemProps>;
  for (const key of keys) {
    if (key === "reactions") continue;
    if (!Object.is(a[key], b[key])) return false;
  }
  return sameReactions(a.reactions, b.reactions);
}

const ChatTimelineItem = memo(function ChatTimelineItem({
  layout,
  actionPresentation,
  replyLabel,
  quickReactions,
  id,
  sender,
  avatarSrc,
  own,
  grouped,
  groupedAfter,
  showAvatar,
  showSender,
  time,
  status,
  body,
  richBody,
  media,
  afterBody,
  belowBubble,
  mediaBleed,
  edited,
  pinned,
  quoteSender,
  quoteExcerpt,
  quoteId,
  highlighted,
  reactions,
  replyCount,
  lastReplyTime,
  canOpenSender,
  canReply,
  canCopy,
  canForward,
  canPin,
  excerpt,
  canReact,
  canEdit,
  canRemove,
  onReply,
  onCopy,
  onForward,
  onPin,
  onReact,
  onEdit,
  onDelete,
  onOpenThread,
  onJumpToQuote,
  onOpenSender,
}: ItemProps) {
  const [menuOpen, setMenuOpen] = useState(false);
  const react = (emoji: string) => { onReact(id, emoji, !reactions.some((item) => (item.value ?? item.emoji) === emoji && item.reacted === true)); };
  return (
    <MessageItem
      data-message-id={id}
      tabIndex={-1}
      layout={layout}
      className={itemContainment}
      sender={sender}
      avatarSrc={avatarSrc}
      grouped={grouped}
      groupedAfter={groupedAfter}
      showAvatar={showAvatar}
      showSender={showSender}
      onOpenSender={canOpenSender && onOpenSender ? () => { onOpenSender(id); } : undefined}
      own={own}
      time={time}
      status={status}
      body={body}
      richBody={richBody}
      media={media}
      afterBody={afterBody}
      belowBubble={belowBubble}
      mediaBleed={mediaBleed}
      edited={edited}
      pinned={pinned ?? false}
      highlighted={highlighted ?? false}
      replyTo={quoteSender === undefined ? undefined : {
        sender: quoteSender,
        excerpt: quoteExcerpt ?? "",
        ...(quoteId === undefined || onJumpToQuote === undefined ? {} : { onJump: () => { onJumpToQuote(quoteId, quoteSender); } }),
      }}
      actionPresentation={actionPresentation}
      actionExcerpt={excerpt}
      replyLabel={replyLabel}
      actionsOpen={menuOpen}
      onActionsOpenChange={setMenuOpen}
      onReply={canReply ? () => { onReply(id); } : undefined}
      onCopy={canCopy && onCopy ? () => { onCopy(id); } : undefined}
      onForward={canForward && onForward ? () => { onForward(id); } : undefined}
      onPin={canPin && onPin ? () => { onPin(id, pinned === true); } : undefined}
      onReact={canReact ? react : undefined}
      quickReactions={quickReactions}
      onEdit={canEdit ? () => { onEdit(id); } : undefined}
      onDelete={canRemove ? () => { onDelete(id); } : undefined}
      thread={replyCount === undefined || onOpenThread === undefined
        ? undefined
        : { replyCount, lastReplyTime, onOpen: () => { onOpenThread(id); } }}
      reactions={reactions.length > 0 ? (
        <ReactionBar
          reactions={reactions}
          onToggle={canReact ? react : undefined}
          onAdd={canReact ? () => { setMenuOpen(true); } : undefined}
        />
      ) : undefined}
    />
  );
}, sameItem);

/**
 * A chat's messages as `MessageItem` rows with optional day separator pills and reply, react, edit, delete, sender
 * profile and thread actions by message id. Each row is drawn again only when what it shows changes, and rows off
 * screen skip layout and paint.
 */
export const ChatTimeline = memo(function ChatTimeline({
  layout,
  actionPresentation = "menu",
  replyLabel,
  quickReactions,
  messages,
  onReply,
  onCopy,
  onForward,
  onPin,
  onReact,
  onEdit,
  onDelete,
  onOpenThread,
  onJumpToQuote,
  onOpenSender,
  className,
  ...props
}: ChatTimelineProps) {
  return (
    <div data-screen-withheld="" className={cn("flex flex-col", className)} {...props}>
      {messages.map((message, index) => {
        const prevDate = index > 0 ? messages[index - 1]?.dateLabel : undefined;
        const showDate = Boolean(message.dateLabel) && message.dateLabel !== prevDate;
        return (
          <Fragment key={message.id}>
            {showDate && message.dateLabel ? (
              <div role="separator" aria-label={message.dateLabel} data-alpha-date-divider="" className="my-2.5 flex justify-center">
                <span className="rounded-full bg-secondary/85 px-3 py-0.5 text-2xs font-medium text-muted-foreground">
                  {message.dateLabel}
                </span>
              </div>
            ) : null}
            <ChatTimelineItem
              {...message}
              layout={layout}
              actionPresentation={actionPresentation}
              replyLabel={replyLabel}
              quickReactions={quickReactions}
              onReply={onReply}
              onCopy={onCopy}
              onForward={onForward}
              onPin={onPin}
              onReact={onReact}
              onEdit={onEdit}
              onDelete={onDelete}
              onOpenThread={onOpenThread}
              onJumpToQuote={onJumpToQuote}
              onOpenSender={onOpenSender}
            />
          </Fragment>
        );
      })}
    </div>
  );
});

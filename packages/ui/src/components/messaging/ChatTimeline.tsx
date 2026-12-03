import { type ComponentProps, type ReactNode, memo } from "react";
import { cn } from "../../lib/cn.ts";
import { type MessageBodyPart, MessageItem } from "./MessageItem.tsx";
import { type MessageReaction, ReactionBar } from "./ReactionBar.tsx";

/** One message of a chat timeline, already projected from its app's wire shape, with what may be done to it. */
export type ChatTimelineMessage = {
  /** Number naming the message within its conversation; every callback is called with it. */
  id: number;
  /** Display name of the author. */
  sender: string;
  /** Message was sent by the current user. */
  own: boolean;
  /** Hides repeated sender identity for consecutive messages by the same author. */
  grouped?: boolean;
  /** Formatted timestamp of the message. */
  time: string;
  /** Message body: text, or text between the people it mentions. */
  body: string | readonly MessageBodyPart[];
  /** Optional media or attachment content shown above the body. */
  media?: ReactNode;
  /** Marks the message as edited after sending. */
  edited: boolean;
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
  /** Offers the reply action. */
  canReply: boolean;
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
};

export type ChatTimelineProps = Omit<ComponentProps<"div">, "children"> & ChatTimelineHandlers & {
  /** Visual layout of every message: Telegram-style bubbles or Slack-style compact rows. */
  layout: "bubble" | "compact";
  /** Messages in display order. */
  messages: ReadonlyArray<ChatTimelineMessage>;
};

type ItemProps = ChatTimelineMessage & ChatTimelineHandlers & { layout: "bubble" | "compact" };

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
  id,
  sender,
  own,
  grouped,
  time,
  body,
  media,
  edited,
  quoteSender,
  quoteExcerpt,
  quoteId,
  highlighted,
  reactions,
  replyCount,
  lastReplyTime,
  canReply,
  canReact,
  canEdit,
  canRemove,
  onReply,
  onReact,
  onEdit,
  onDelete,
  onOpenThread,
  onJumpToQuote,
}: ItemProps) {
  const react = (emoji: string) => { onReact(id, emoji, !reactions.some((item) => (item.value ?? item.emoji) === emoji && item.reacted === true)); };
  return (
    <MessageItem
      data-message-id={id}
      tabIndex={-1}
      layout={layout}
      className={itemContainment}
      sender={sender}
      grouped={grouped}
      own={own}
      time={time}
      body={body}
      media={media}
      edited={edited}
      highlighted={highlighted ?? false}
      replyTo={quoteSender === undefined ? undefined : {
        sender: quoteSender,
        excerpt: quoteExcerpt ?? "",
        ...(quoteId === undefined || onJumpToQuote === undefined ? {} : { onJump: () => { onJumpToQuote(quoteId, quoteSender); } }),
      }}
      onReply={canReply ? () => { onReply(id); } : undefined}
      onReact={canReact ? react : undefined}
      onEdit={canEdit ? () => { onEdit(id); } : undefined}
      onDelete={canRemove ? () => { onDelete(id); } : undefined}
      thread={replyCount === undefined || onOpenThread === undefined
        ? undefined
        : { replyCount, lastReplyTime, onOpen: () => { onOpenThread(id); } }}
      reactions={reactions.length > 0 ? (
        <ReactionBar reactions={reactions} onToggle={canReact ? react : undefined} />
      ) : undefined}
    />
  );
}, sameItem);

/**
 * A chat's messages as `MessageItem` rows with reply, react, edit, delete and thread actions by message id. Each row
 * is drawn again only when what it shows changes, and rows off screen skip layout and paint.
 */
export const ChatTimeline = memo(function ChatTimeline({
  layout,
  messages,
  onReply,
  onReact,
  onEdit,
  onDelete,
  onOpenThread,
  onJumpToQuote,
  className,
  ...props
}: ChatTimelineProps) {
  return (
    <div data-screen-withheld="" className={cn("flex flex-col", className)} {...props}>
      {messages.map((message) => (
        <ChatTimelineItem
          key={message.id}
          {...message}
          layout={layout}
          onReply={onReply}
          onReact={onReact}
          onEdit={onEdit}
          onDelete={onDelete}
          onOpenThread={onOpenThread}
          onJumpToQuote={onJumpToQuote}
        />
      ))}
    </div>
  );
});

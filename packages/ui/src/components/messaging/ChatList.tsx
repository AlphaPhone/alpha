import { type ComponentProps, memo } from "react";
import { cn } from "../../lib/cn.ts";
import { ConversationRow, type ConversationRowProps } from "./ConversationRow.tsx";

/** One conversation of a chat list, already projected from its app's wire shape. */
export type ChatListEntry = Pick<
  ConversationRowProps,
  "title" | "kind" | "avatarSrc" | "avatar" | "density" | "online" | "time" | "preview" | "previewSender" | "muted" | "pinned" | "unreadCount" | "mentionCount"
> & {
  /** Key naming the conversation; `onSelect` is called with it. */
  id: string;
  /** Offers opening the conversation; `false` shows the row without it. */
  selectable?: boolean;
};

export type ChatListProps = Omit<ComponentProps<"ul">, "children" | "onSelect"> & {
  /** Conversations in display order. */
  entries: ReadonlyArray<ChatListEntry>;
  /** Opens the conversation `id`. Pass a stable function so unchanged rows are not drawn again. */
  onSelect: (id: string) => void;
  /** Draws subtle hairlines between consecutive conversation rows. */
  dividers?: boolean;
  /** Renders full-bleed mobile chat rows tucked 12px from screen edges with inset hairline dividers aligned under row text. */
  edgeToEdge?: boolean;
  /** Uses 48px circular avatars across every row when `"large"`. */
  avatarSize?: "default" | "large";
};

const entryContainment = "[contain-intrinsic-size:auto_4.5rem] [content-visibility:auto] focus-within:[content-visibility:visible]";
const insetDividers = "[&>li+li]:relative [&>li+li]:before:pointer-events-none [&>li+li]:before:absolute [&>li+li]:before:top-0 [&>li+li]:before:right-0 [&>li+li]:before:left-[4.5rem] [&>li+li]:before:h-px [&>li+li]:before:bg-border/50";

const ChatListItem = memo(function ChatListItem({
  id,
  selectable,
  onSelect,
  edgeToEdge,
  avatarSize,
  ...entry
}: ChatListEntry & { onSelect: (id: string) => void; edgeToEdge: boolean; avatarSize: "default" | "large" }) {
  return (
    <ConversationRow
      {...entry}
      edgeToEdge={edgeToEdge}
      avatarSize={avatarSize}
      onSelect={selectable === false ? undefined : () => { onSelect(id); }}
    />
  );
});

/** A list of `ConversationRow`s whose rows are drawn again only when what they show changes, and skip layout and paint off screen. */
export const ChatList = memo(function ChatList({
  entries,
  onSelect,
  dividers = false,
  edgeToEdge = false,
  avatarSize = "default",
  className,
  ...props
}: ChatListProps) {
  return (
    <ul
      className={cn(
        "flex flex-col",
        dividers ? (edgeToEdge ? insetDividers : "divide-y divide-border/50") : "gap-1",
        className,
      )}
      {...props}
    >
      {entries.map((entry) => (
        <li key={entry.id} className={entryContainment}>
          <ChatListItem {...entry} edgeToEdge={edgeToEdge} avatarSize={avatarSize} onSelect={onSelect} />
        </li>
      ))}
    </ul>
  );
});

import type { RefCallback } from "react";
import { Archive, Ellipsis, Forward, Mail, Reply, Trash2 } from "lucide-react";
import { Button } from "../Button.tsx";
import { LogoMark, Mark } from "../Mark.tsx";
import { Menu, MenuContent, MenuItem, MenuTrigger } from "../Menu.tsx";

export type InboxMessageActionsProps = {
  /** Fits all message controls into the reader's header menu. */
  compact?: boolean;
  /** Binds the standalone reader's menu and its available local drafts. */
  thinActions?: {
    readonly trigger: { readonly ref: RefCallback<HTMLButtonElement>; readonly "data-alpha-suite-control": string };
    readonly menu: { readonly "data-alpha-suite-layer": string; readonly "data-alpha-suite-describe": string };
    readonly choices: {
      readonly [kind in "Reply" | "ReplyAll" | "Forward"]?: { readonly ref: RefCallback<HTMLDivElement>; readonly "data-alpha-suite-control": string };
    };
  } | undefined;
  /** The message is unread: marking offers "Mark read"; else "Mark unread". */
  unread?: boolean;
  /** Starts a reply, to the Reply-To address when there is one; offered while the account may send. */
  onReply?: () => void;
  /** Starts a reply to everyone on it. */
  onReplyAll?: () => void;
  /** Starts a forward, carrying the original's attachments where the account can. */
  onForward?: () => void;
  /** Marks the message read or unread, as `unread` says it is not. */
  onToggleRead?: () => void;
  /** Reviews archiving it; offered while the account may change the mailbox. */
  onArchive?: () => void;
  /** Reviews moving it to Trash; offered while the account may change the mailbox. */
  onTrash?: () => void;
  /** Hands the message on screen to Ask Alpha; offered once it has loaded. */
  onAskAlpha?: () => void;
};

/**
 * What can be done with the message open: reply, ask Alpha about it, and the rest in a menu.
 *
 * @model spec/app/inbox/message.md
 */
export function InboxMessageActions({ compact = false, thinActions, unread = false, onReply, onReplyAll, onForward, onToggleRead, onArchive, onTrash, onAskAlpha }: InboxMessageActionsProps) {
  const more = onReplyAll || onForward || onToggleRead || onArchive || onTrash || (compact && (onReply || onAskAlpha));
  const choices = thinActions?.choices;
  return (
    <div role="toolbar" aria-label="Message" className="flex items-center gap-2">
      {!compact && onReply ? <Button onClick={onReply}><Reply />Reply</Button> : null}
      {!compact && onAskAlpha ? <Button onClick={onAskAlpha} className="bg-alpha text-alpha-foreground hover:bg-alpha/90"><Mark aria-hidden role="presentation" />Ask Alpha</Button> : null}
      {more ? (
        <Menu>
          <MenuTrigger asChild><Button {...thinActions?.trigger} variant={compact ? "ghost" : "secondary"} size="icon" aria-label="More actions" className={compact ? "ml-auto size-11! min-w-11!" : "ml-auto"}><Ellipsis /></Button></MenuTrigger>
          <MenuContent {...thinActions?.menu} className={compact ? "min-w-52" : undefined}>
            {compact && onReply ? <MenuItem {...choices?.Reply} data-consequence={choices?.Reply ? "none" : undefined}
              data-story='spec/app/inbox/drafts.md, "Story: Write a message"' data-quint="compose" onSelect={onReply}><Reply className="size-5.5" />Reply</MenuItem> : null}
            {onReplyAll ? <MenuItem {...choices?.ReplyAll} data-consequence={choices?.ReplyAll ? "none" : undefined}
              data-story='spec/app/inbox/drafts.md, "Story: Write a message"' data-quint="compose" onSelect={onReplyAll}><Reply className="size-5.5" />Reply all</MenuItem> : null}
            {onForward ? <MenuItem {...choices?.Forward} data-consequence={choices?.Forward ? "none" : undefined}
              data-story='spec/app/inbox/drafts.md, "Story: Write a message"' data-quint="compose" onSelect={onForward}><Forward className="size-5.5" />Forward</MenuItem> : null}
            {compact && onAskAlpha ? <MenuItem onSelect={onAskAlpha}><LogoMark className="size-5" />Ask Alpha</MenuItem> : null}
            {onToggleRead ? <MenuItem onSelect={onToggleRead}><Mail className="size-5.5" />{unread ? "Mark read" : "Mark unread"}</MenuItem> : null}
            {onArchive ? <MenuItem onSelect={onArchive}><Archive className="size-5.5" />Archive</MenuItem> : null}
            {onTrash ? <MenuItem onSelect={onTrash}><Trash2 className="size-5.5" />Move to Trash</MenuItem> : null}
          </MenuContent>
        </Menu>
      ) : null}
    </div>
  );
}

// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "The open chat is read again when its row in the list names a newer message than the chat shows"
import type { SignalAttachmentMime, SignalChat, SignalMessage, SignalProposal } from "@elizaos/plugin-signal-client";
import {
  AppHeader,
  AttachMediaSheet,
  Avatar,
  Banner,
  Button,
  ChatComposer,
  ChatTimeline,
  type ChatTimelineMessage,
  ConfirmDialog,
  Input,
  ListGroup,
  ListRow,
  Mark,
  SearchField,
  Spinner,
  cn,
  focusRing,
  formatDateDivider,
  formatListTime,
  formatMessageClock,
  pageMark,
} from "@repo/ui";
import {
  ChevronLeft,
  FileText,
  Image,
  Info,
  Pencil,
  Search,
  Shield,
  ShieldAlert,
  ShieldCheck,
  Timer,
  X,
} from "lucide-react";
import { useCallback, useMemo, useRef, useState } from "react";
import { JumpToLatestButton, type TimelineRuntime, useChatScroll, useReplyJump } from "../messaging/timeline.tsx";
import {
  asSignalAttachmentMime,
  formatDisappearingShort,
  signalDeliveryStatus,
} from "./helpers.ts";
import type { SignalDesk, SignalShown } from "./desk.vibe";
import { SignalProposalCard } from "./Sheets.tsx";

type RunDesk = (work: (desk: SignalDesk.Shape) => ReturnType<SignalDesk.Shape["look"]>) => void;

const GROUP_WINDOW_MS = 300_000;
const coversDock = pageMark("alpha-covers-dock");

function sameSender(a: SignalMessage | undefined, b: SignalMessage): boolean {
  if (a === undefined || a.out !== b.out) return false;
  if (b.out) return true;
  return a.senderId === b.senderId;
}

function canGroupSignal(a: SignalMessage | undefined, b: SignalMessage | undefined, dateA: string, dateB: string): boolean {
  if (a === undefined || b === undefined) return false;
  if (dateA !== dateB || !sameSender(a, b)) return false;
  return Math.abs(b.timestamp - a.timestamp) <= GROUP_WINDOW_MS;
}

function messageBodyText(message: SignalMessage): string {
  if (message.deletedForEveryone === true) return "You deleted this message.";
  return message.text;
}

function SignalThreadHeader({
  chat,
  verified,
  safetyChanged,
  disappearingSec,
  subtitle,
  onCloseChat,
  onOpenInfo,
  onToggleSearch,
  onOpenAlpha,
}: {
  readonly chat: SignalChat;
  readonly verified: boolean;
  readonly safetyChanged: boolean;
  readonly disappearingSec: number;
  readonly subtitle: string;
  readonly onCloseChat: () => void;
  readonly onOpenInfo: () => void;
  readonly onToggleSearch: () => void;
  readonly onOpenAlpha: () => void;
}) {
  return (
    <AppHeader
      title={chat.title}
      detail
      leading={(
        <Button variant="ghost" size="icon" aria-label="Back to chats" onClick={onCloseChat}>
          <ChevronLeft aria-hidden />
        </Button>
      )}
      titleControl={(
        <button
          type="button"
          onClick={onOpenInfo}
          aria-label={`${chat.title} info`}
          className={cn(focusRing, "flex min-h-11 min-w-0 flex-1 items-center gap-2.5 rounded-lg px-1.5 text-left")}
        >
          {chat.kind === "NoteToSelf" ? (
            <span className="flex size-9 shrink-0 items-center justify-center rounded-full bg-alpha text-alpha-foreground">
              <Pencil aria-hidden className="size-4" />
            </span>
          ) : (
            <Avatar name={chat.title} size="sm" />
          )}
          <span className="flex min-w-0 flex-1 flex-col">
            <span className="truncate text-base font-semibold text-foreground">{chat.title}</span>
            <span className="flex items-center gap-1 truncate text-xs text-muted-foreground">
              {verified ? <ShieldCheck aria-hidden className="size-3.5 shrink-0 text-ok" /> : null}
              {safetyChanged ? <ShieldAlert aria-hidden className="size-3.5 shrink-0 text-warn" /> : null}
              {disappearingSec > 0 ? <Timer aria-hidden className="size-3.5 shrink-0" /> : null}
              <span className="truncate">{subtitle}</span>
            </span>
          </span>
        </button>
      )}
      className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 border-b border-border/60"
    >
      <Button variant="ghost" size="icon" aria-label="Search in chat" onClick={onToggleSearch}>
        <Search aria-hidden />
      </Button>
      <Button variant="ghost" size="icon" aria-label="Ask Alpha about this chat" onClick={onOpenAlpha}>
        <span className="flex size-8 items-center justify-center rounded-full bg-alpha text-alpha-foreground">
          <Mark aria-hidden className="size-6" />
        </span>
      </Button>
      <Button variant="ghost" size="icon" aria-label="Chat info" onClick={onOpenInfo}>
        <Info aria-hidden />
      </Button>
    </AppHeader>
  );
}

function SignalInChatSearchBar({
  chat,
  query,
  searching,
  matches,
  now,
  onQueryChange,
  onClose,
  onJump,
}: {
  readonly chat: SignalChat;
  readonly query: string;
  readonly searching: boolean;
  readonly matches: readonly SignalMessage[] | undefined;
  readonly now: number;
  readonly onQueryChange: (value: string) => void;
  readonly onClose: () => void;
  readonly onJump: (id: number, sender: string) => void;
}) {
  return (
    <div className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 flex-col gap-2 border-b border-border/60 bg-background px-3 py-2">
      <div className="flex items-center gap-1.5">
        <div className="min-w-0 flex-1">
          <SearchField
            aria-label="Search in chat"
            placeholder={`Search in ${chat.title}`}
            clearLabel="Clear chat search"
            value={query}
            onValueChange={onQueryChange}
          />
        </div>
        <Button variant="ghost" size="icon" aria-label="Close chat search" onClick={onClose}>
          <X aria-hidden />
        </Button>
      </div>
      {query.trim() !== "" ? (
        searching ? (
          <div className="flex justify-center py-2"><Spinner size="sm" label="Searching messages" /></div>
        ) : (matches?.length ?? 0) === 0 ? (
          <p className="px-2 pb-1 text-xs text-muted-foreground">No matching messages</p>
        ) : (
          <div className="max-h-48 overflow-y-auto">
            <ListGroup aria-label="Chat search results">
              {matches?.map((hit) => (
                <ListRow
                  key={hit.id}
                  title={hit.out ? "You" : hit.senderName ?? chat.title}
                  detail={hit.text}
                  trailing={formatListTime(hit.timestamp, now)}
                  onClick={() => onJump(hit.id, hit.out ? "You" : (hit.senderName ?? chat.title))}
                />
              ))}
            </ListGroup>
          </div>
        )
      ) : null}
    </div>
  );
}

function SignalThreadBanners({
  chat,
  actionError,
  isRequestPending,
  isSafetyChanged,
  pendingProposal,
  onOpenSafety,
  onEditProposal,
  runDesk,
}: {
  readonly chat: SignalChat;
  readonly actionError: string | undefined;
  readonly isRequestPending: boolean;
  readonly isSafetyChanged: boolean;
  readonly pendingProposal: SignalProposal | undefined;
  readonly onOpenSafety: () => void;
  readonly onEditProposal: (text: string) => void;
  readonly runDesk: RunDesk;
}) {
  return (
    <>
      {actionError ? (
        <div className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 px-3 pt-2">
          <Banner
            variant="destructive"
            action={<Button variant="ghost" size="sm" onClick={() => runDesk((desk) => desk.clearError())}>Dismiss</Button>}
          >
            {actionError}
          </Banner>
        </div>
      ) : null}

      {isRequestPending ? (
        <div
          data-signal-request-banner=""
          className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 flex-col gap-2.5 border-b border-border/60 bg-secondary px-4 py-3"
        >
          <div className="flex items-start gap-2.5 text-sm text-secondary-foreground">
            <Shield aria-hidden className="mt-0.5 size-4 shrink-0 text-primary" />
            <span>{`Message request · ${chat.phone ?? chat.title} wants to message you. Read receipts stay off until accepted.`}</span>
          </div>
          <div className="flex gap-2">
            <Button variant="primary" size="sm" className="min-h-11 flex-1" onClick={() => runDesk((desk) => desk.respondRequest(chat.chat, "accept"))}>
              Accept
            </Button>
            <Button variant="secondary" size="sm" className="min-h-11 flex-1" onClick={() => runDesk((desk) => desk.respondRequest(chat.chat, "delete"))}>
              Delete
            </Button>
            <Button variant="destructive" size="sm" className="min-h-11 flex-1" onClick={() => runDesk((desk) => desk.respondRequest(chat.chat, "block"))}>
              Block
            </Button>
          </div>
        </div>
      ) : null}

      {isSafetyChanged ? (
        <div
          data-signal-safety-banner=""
          className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 flex-col gap-2.5 border-b border-warn/40 bg-secondary px-4 py-3"
        >
          <div className="flex items-start gap-2.5 text-sm text-foreground">
            <ShieldAlert aria-hidden className="mt-0.5 size-4 shrink-0 text-warn" />
            <span>{`Safety number changed with ${chat.title}. Sending is paused until you verify.`}</span>
          </div>
          <Button variant="primary" size="sm" className="min-h-11 w-full" onClick={onOpenSafety}>
            Verify safety number
          </Button>
        </div>
      ) : null}

      {pendingProposal !== undefined ? (
        <div className="mx-auto w-full max-w-(--breakpoint-md) shrink-0">
          <SignalProposalCard
            proposal={pendingProposal}
            onApprove={() => runDesk((desk) => desk.approve())}
            onDecline={() => runDesk((desk) => desk.decline())}
            onEdit={() => onEditProposal(pendingProposal.text)}
          />
        </div>
      ) : null}
    </>
  );
}

function buildTimelineMessages(
  orderedMessages: readonly SignalMessage[],
  messageById: ReadonlyMap<number, SignalMessage>,
  chat: SignalChat,
  now: number,
  composerLocked: boolean,
  highlightedId: number | undefined,
): readonly ChatTimelineMessage[] {
  const dates = orderedMessages.map((msg) => formatDateDivider(msg.timestamp, now));
  return orderedMessages.map((msg, index) => {
    const prev = orderedMessages[index - 1];
    const next = orderedMessages[index + 1];
    const dateLabel = dates[index] ?? "";
    const grouped = canGroupSignal(prev, msg, dates[index - 1] ?? "", dateLabel);
    const groupedAfter = canGroupSignal(msg, next, dateLabel, dates[index + 1] ?? "");
    const quoted = msg.quote ?? (msg.replyTo !== undefined ? (() => {
      const refMsg = messageById.get(msg.replyTo);
      return refMsg === undefined
        ? undefined
        : { id: refMsg.id, author: refMsg.out ? "You" : (refMsg.senderName ?? chat.title), text: refMsg.text };
    })() : undefined);
    const deleted = msg.deletedForEveryone === true;
    return {
      id: msg.id,
      sender: msg.out ? "You" : (msg.senderName ?? chat.title),
      own: msg.out,
      grouped,
      groupedAfter,
      showAvatar: chat.kind === "GroupV2" && !msg.out,
      showSender: chat.kind === "GroupV2" && !msg.out,
      dateLabel,
      time: formatMessageClock(msg.timestamp),
      status: msg.out && !deleted ? signalDeliveryStatus(msg.receiptStatus) : undefined,
      body: messageBodyText(msg),
      media: msg.attachments && msg.attachments.length > 0 && !deleted ? (
        <div className="flex flex-col gap-1.5">
          {msg.attachments.map((att) => (
            <div
              key={att.id}
              className={cn(
                "flex items-center gap-2 rounded-lg px-2.5 py-1.5 text-xs",
                msg.out ? "bg-primary-foreground/15 text-primary-foreground" : "bg-background/80 text-foreground",
              )}
            >
              {att.mime.startsWith("image/") ? <Image aria-hidden className="size-4 shrink-0" /> : <FileText aria-hidden className="size-4 shrink-0" />}
              <span className="truncate font-medium">{att.fileName ?? att.mime}</span>
            </div>
          ))}
        </div>
      ) : undefined,
      edited: !deleted && ((msg.editCount ?? 0) > 0 || msg.editedAt !== undefined),
      quoteSender: !deleted ? quoted?.author : undefined,
      quoteExcerpt: !deleted ? quoted?.text : undefined,
      quoteId: !deleted ? quoted?.id : undefined,
      highlighted: highlightedId === msg.id,
      reactions: deleted ? [] : msg.reactions.map((r) => ({ emoji: r.emoji, count: r.count, reacted: r.chosen })),
      canReply: !deleted && !composerLocked,
      canCopy: !deleted && msg.text !== "",
      canReact: !deleted && !composerLocked,
      canEdit: !deleted && msg.out && !composerLocked,
      canRemove: !deleted,
    };
  });
}

interface StagedAttachment {
  readonly fileName: string;
  readonly mime: SignalAttachmentMime;
  readonly base64: string;
  readonly sizeLabel: string;
  readonly caption: string;
}

function SignalThreadFooter({
  chat,
  composerLocked,
  isRequestPending,
  isBlocked,
  isSafetyChanged,
  composerTarget,
  composerDraft,
  editTarget,
  replyTarget,
  onSwapTarget,
  onDraftChange,
  onCancelContext,
  onAttach,
  onSend,
  onOpenSafety,
  runDesk,
}: {
  readonly chat: SignalChat;
  readonly composerLocked: boolean;
  readonly isRequestPending: boolean;
  readonly isBlocked: boolean;
  readonly isSafetyChanged: boolean;
  readonly composerTarget: "chat" | "alpha";
  readonly composerDraft: string;
  readonly editTarget: SignalMessage | undefined;
  readonly replyTarget: SignalMessage | undefined;
  readonly onSwapTarget: () => void;
  readonly onDraftChange: (value: string) => void;
  readonly onCancelContext: () => void;
  readonly onAttach: () => void;
  readonly onSend: () => void;
  readonly onOpenSafety: () => void;
  readonly runDesk: RunDesk;
}) {
  if (composerLocked) {
    return (
      <div
        data-signal-composer-locked=""
        className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 items-center justify-between gap-3 border-t border-border/60 bg-secondary px-4 pt-3 pb-[max(clamp(1.25rem,5.5vw,1.5rem),calc(var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))+0.625rem))] in-data-[alpha-surface=app]:pb-2"
      >
        <span className="text-sm font-medium text-muted-foreground">
          {isRequestPending
            ? "Accept this message request to reply."
            : isBlocked
              ? "Contact blocked"
              : "Verify changed safety number to send."}
        </span>
        {isBlocked ? (
          <Button variant="secondary" size="sm" className="min-h-11" onClick={() => runDesk((desk) => desk.respondRequest(chat.chat, "accept"))}>
            Unblock
          </Button>
        ) : isSafetyChanged ? (
          <Button variant="primary" size="sm" className="min-h-11" onClick={onOpenSafety}>
            Verify
          </Button>
        ) : null}
      </div>
    );
  }
  return (
    <ChatComposer
      unified
      target={composerTarget}
      targetAvatar={{ name: chat.title }}
      onSwapTarget={onSwapTarget}
      value={composerDraft}
      onValueChange={onDraftChange}
      placeholder={composerTarget === "alpha" ? `Ask Alpha about ${chat.title}…` : "Signal message"}
      label={composerTarget === "alpha" ? "Ask Alpha" : "Signal message"}
      context={
        editTarget !== undefined
          ? { kind: "edit", excerpt: editTarget.text }
          : replyTarget !== undefined
            ? { kind: "reply", sender: replyTarget.out ? "You" : (replyTarget.senderName ?? chat.title), excerpt: replyTarget.text }
            : undefined
      }
      onCancelContext={onCancelContext}
      onAttach={composerTarget === "chat" ? onAttach : undefined}
      attachLabel="Attach media"
      sendLabel={composerTarget === "alpha" ? "Ask Alpha" : "Send"}
      onSend={onSend}
    />
  );
}

function SignalAttachmentPicker({
  open,
  chatId,
  onOpenChange,
  runDesk,
}: {
  readonly open: boolean;
  readonly chatId: string;
  readonly onOpenChange: (open: boolean) => void;
  readonly runDesk: RunDesk;
}) {
  const [attachError, setAttachError] = useState<string | undefined>(undefined);
  const [stagedUpload, setStagedUpload] = useState<StagedAttachment | undefined>(undefined);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const handlePickFile = (file: File | undefined) => {
    if (file === undefined) return;
    const mime = asSignalAttachmentMime(file.type || "text/plain");
    if (mime === undefined) {
      setAttachError("Unsupported file type for Signal attachment.");
      return;
    }
    setAttachError(undefined);
    const reader = new FileReader();
    reader.onload = () => {
      const result = typeof reader.result === "string" ? reader.result : "";
      const comma = result.indexOf(",");
      const base64 = comma >= 0 ? result.slice(comma + 1) : result;
      setStagedUpload({
        fileName: file.name,
        mime,
        base64,
        sizeLabel: `${Math.max(1, Math.round(file.size / 1024))} KB`,
        caption: "",
      });
    };
    reader.readAsDataURL(file);
  };

  return (
    <AttachMediaSheet
      open={open}
      onOpenChange={(next) => {
        onOpenChange(next);
        if (!next) {
          setAttachError(undefined);
          setStagedUpload(undefined);
        }
      }}
      title="Send attachment"
      error={attachError}
      tiles={[
        {
          id: "photo",
          label: "Photo",
          icon: <Image aria-hidden className="size-5" />,
          onSelect: () => fileInputRef.current?.click(),
        },
        {
          id: "file",
          label: "File",
          icon: <FileText aria-hidden className="size-5" />,
          onSelect: () => fileInputRef.current?.click(),
        },
      ]}
      staged={stagedUpload === undefined ? undefined : {
        fileName: stagedUpload.fileName,
        detail: stagedUpload.sizeLabel,
        icon: stagedUpload.mime.startsWith("image/") ? <Image aria-hidden className="size-5" /> : <FileText aria-hidden className="size-5" />,
        caption: stagedUpload.caption,
        onCaptionChange: (value) => setStagedUpload((cur) => (cur ? { ...cur, caption: value } : undefined)),
        onClear: () => setStagedUpload(undefined),
        submitLabel: "Send attachment",
        onSubmit: () => {
          const upload = stagedUpload;
          setStagedUpload(undefined);
          onOpenChange(false);
          runDesk((desk) => desk.sendAttachment(
            chatId,
            { mime: upload.mime, base64: upload.base64, fileName: upload.fileName },
            upload.caption,
          ));
        },
      }}
    >
      <Input
        ref={fileInputRef}
        type="file"
        hidden
        className="hidden"
        aria-label="Choose Signal attachment"
        onChange={(event) => handlePickFile(event.target.files?.[0])}
      />
    </AttachMediaSheet>
  );
}

function threadSubtitle(chat: SignalChat, typing: boolean, disappearingSec: number): string {
  const parts: string[] = [];
  if (chat.kind === "GroupV2") {
    const count = chat.memberCount ?? chat.members?.length ?? 0;
    if (count > 0) parts.push(`${count} members`);
  } else if (chat.kind === "NoteToSelf") {
    parts.push("Private notes");
  } else if (typing) {
    parts.push("Typing…");
  }
  if (disappearingSec > 0) parts.push(formatDisappearingShort(disappearingSec));
  return parts.join(" · ") || "Encrypted";
}

/** Signal-faithful Conversation Thread view with contextual banners, grouped timeline, quote jump, attachments, and unified Chat/Alpha composer. */
export function SignalThreadView({
  runtime,
  shown,
  chat,
  composerDraft,
  onComposerDraftChange,
  onCloseChat,
  onOpenInfo,
  onOpenSafety,
  onOpenAlpha,
  onCopy,
  runDesk,
}: {
  readonly runtime: TimelineRuntime;
  readonly shown: SignalShown;
  readonly chat: SignalChat;
  readonly composerDraft: string;
  readonly onComposerDraftChange: (value: string) => void;
  readonly onCloseChat: () => void;
  readonly onOpenInfo: () => void;
  readonly onOpenSafety: () => void;
  readonly onOpenAlpha: () => void;
  readonly onCopy: (text: string, label?: string) => void;
  readonly runDesk: RunDesk;
}) {
  const [composerTarget, setComposerTarget] = useState<"chat" | "alpha">("chat");
  const [editingMsgId, setEditingMsgId] = useState<number | undefined>(undefined);
  const [inChatSearchOpen, setInChatSearchOpen] = useState(false);
  const [inChatQuery, setInChatQuery] = useState("");
  const [attachOpen, setAttachOpen] = useState(false);

  const convState = shown.conversation.state;
  const conversationKey = `${chat.chat}:${shown.status?.auth.credentialRev ?? 0}`;
  const { awayFromBottom, bindScroll, jumpToBottom, handleJumpBlur } = useChatScroll(runtime, conversationKey);
  const { highlightedId, announcement, jumpTo, bindJumpScroller } = useReplyJump(runtime, conversationKey);

  const orderedMessages = useMemo(
    () => [...shown.conversation.messages].reverse().filter((m) => m.deletedForMe !== true),
    [shown.conversation.messages],
  );
  const messageById = useMemo(
    () => new Map(orderedMessages.map((m) => [m.id, m])),
    [orderedMessages],
  );

  const replyTarget = convState.replyTo > 0 ? messageById.get(convState.replyTo) : undefined;
  const editTarget = editingMsgId !== undefined ? messageById.get(editingMsgId) : undefined;
  const pendingProposal = shown.proposal !== undefined && shown.proposal.chat === chat.chat ? shown.proposal : undefined;
  const typing = shown.typingChats[chat.chat] === true || chat.typing === true;

  const isRequestPending = convState.requestState === "PendingRequest" || chat.requestState === "PendingRequest";
  const isBlocked = convState.requestState === "Blocked" || chat.blocked;
  const isSafetyChanged = convState.safetyState === "Changed" || chat.safetyState === "Changed";
  const composerLocked = isRequestPending || isBlocked || isSafetyChanged;

  const disappearingSec = convState.disappearingSeconds || chat.disappearingSeconds;
  const subtitle = threadSubtitle(chat, typing, disappearingSec);

  const timelineMessages = useMemo(
    () => buildTimelineMessages(orderedMessages, messageById, chat, shown.now, composerLocked, highlightedId),
    [chat, composerLocked, highlightedId, messageById, orderedMessages, shown.now],
  );

  const handleReply = useCallback((id: number) => {
    setEditingMsgId(undefined);
    runDesk((desk) => desk.chat({ type: "setReply", msg: id }));
  }, [runDesk]);

  const handleCopyMsg = useCallback((id: number) => {
    const found = messageById.get(id);
    if (found && found.text !== "") onCopy(found.text, "Copied message");
  }, [messageById, onCopy]);

  const handleReact = useCallback((id: number, emoji: string) => {
    runDesk((desk) => desk.chat({ type: "react", msg: id, emoji }));
  }, [runDesk]);

  const handleEdit = useCallback((id: number) => {
    const found = messageById.get(id);
    if (found === undefined) return;
    runDesk((desk) => desk.chat({ type: "clearReply" }));
    setEditingMsgId(id);
    onComposerDraftChange(found.text);
  }, [messageById, onComposerDraftChange, runDesk]);

  const handleDelete = useCallback((id: number) => {
    const found = messageById.get(id);
    if (found === undefined) return;
    if (found.out) {
      runDesk((desk) => desk.chat({ type: "askDeleteForEveryone", msg: id }));
    } else {
      runDesk((desk) => desk.chat({ type: "deleteForMe", msg: id }));
    }
  }, [messageById, runDesk]);

  const handleSend = () => {
    const trimmed = composerDraft.trim();
    if (trimmed === "") return;
    if (composerTarget === "alpha") {
      onComposerDraftChange("");
      onOpenAlpha();
      runDesk((desk) => desk.askAlpha(trimmed));
      return;
    }
    if (composerLocked) return;
    if (editTarget !== undefined) {
      const targetId = editTarget.id;
      const editCount = editTarget.editCount ?? 0;
      setEditingMsgId(undefined);
      onComposerDraftChange("");
      runDesk((desk) => desk.chat({ type: "edit", msg: targetId, text: trimmed, editCount }));
      return;
    }
    onComposerDraftChange("");
    runDesk((desk) => desk.chat({ type: "send", text: trimmed }));
  };

  const bindCombinedScroll = useCallback((element: HTMLElement | null) => {
    const cleanScroll = bindScroll(element);
    const cleanJump = bindJumpScroller(element);
    return () => {
      cleanScroll?.();
      cleanJump?.();
    };
  }, [bindJumpScroller, bindScroll]);

  return (
    <div
      ref={coversDock}
      data-signal-surface="thread"
      data-alpha-signal-conversation={chat.chat}
      className="flex h-full min-h-0 flex-col bg-background pt-[var(--alpha-safe-top)] text-foreground"
    >
      <SignalThreadHeader
        chat={chat}
        verified={convState.safetyState === "Verified"}
        safetyChanged={isSafetyChanged}
        disappearingSec={disappearingSec}
        subtitle={subtitle}
        onCloseChat={onCloseChat}
        onOpenInfo={onOpenInfo}
        onToggleSearch={() => {
          if (inChatSearchOpen) {
            setInChatQuery("");
            runDesk((desk) => desk.clearChatSearch());
          }
          setInChatSearchOpen((prev) => !prev);
        }}
        onOpenAlpha={onOpenAlpha}
      />

      {inChatSearchOpen ? (
        <SignalInChatSearchBar
          chat={chat}
          query={inChatQuery}
          searching={shown.chatSearching}
          matches={shown.chatFound?.messages}
          now={shown.now}
          onQueryChange={(next) => {
            setInChatQuery(next);
            runDesk((desk) => desk.searchChat(chat.chat, next));
          }}
          onClose={() => {
            setInChatSearchOpen(false);
            setInChatQuery("");
            runDesk((desk) => desk.clearChatSearch());
          }}
          onJump={(id, sender) => {
            jumpTo(id, sender);
            setInChatSearchOpen(false);
          }}
        />
      ) : null}

      <SignalThreadBanners
        chat={chat}
        actionError={shown.actionError}
        isRequestPending={isRequestPending}
        isSafetyChanged={isSafetyChanged}
        pendingProposal={pendingProposal}
        onOpenSafety={onOpenSafety}
        onEditProposal={(text) => {
          onComposerDraftChange(text);
          runDesk((desk) => desk.decline());
        }}
        runDesk={runDesk}
      />

      {announcement ? <div role="status" className="sr-only">{announcement}</div> : null}

      <div
        ref={bindCombinedScroll}
        role="region"
        aria-label={chat.title}
        tabIndex={0}
        data-away-from-bottom={awayFromBottom ? "true" : undefined}
        className="relative mx-auto min-h-0 w-full max-w-(--breakpoint-md) flex-1 overflow-y-auto px-3 py-3"
      >
        <div role="log" aria-label={`Messages with ${chat.title}`} className="flex flex-col gap-1">
          <ChatTimeline
            layout="bubble"
            actionPresentation="sheet"
            messages={timelineMessages}
            onReply={handleReply}
            onCopy={handleCopyMsg}
            onReact={handleReact}
            onEdit={handleEdit}
            onDelete={handleDelete}
            onJumpToQuote={jumpTo}
          />
          {typing && !isRequestPending ? (
            <div aria-label={`${chat.title} is typing`} className="mt-1 self-start rounded-tile bg-secondary px-3 py-2 text-xs text-muted-foreground">
              Typing…
            </div>
          ) : null}
          <div data-alpha-scroll-sentinel="" className="h-px w-full" />
        </div>
        {awayFromBottom ? <JumpToLatestButton onClick={jumpToBottom} onBlur={handleJumpBlur} /> : null}
      </div>

      <SignalThreadFooter
        chat={chat}
        composerLocked={composerLocked}
        isRequestPending={isRequestPending}
        isBlocked={isBlocked}
        isSafetyChanged={isSafetyChanged}
        composerTarget={composerTarget}
        composerDraft={composerDraft}
        editTarget={editTarget}
        replyTarget={replyTarget}
        onSwapTarget={() => setComposerTarget((prev) => (prev === "chat" ? "alpha" : "chat"))}
        onDraftChange={(next) => {
          onComposerDraftChange(next);
          if (composerTarget === "chat") {
            runDesk((desk) => desk.sendTyping(chat.chat, next.trim() !== ""));
          }
        }}
        onCancelContext={() => {
          setEditingMsgId(undefined);
          runDesk((desk) => desk.chat({ type: "clearReply" }));
        }}
        onAttach={() => setAttachOpen(true)}
        onSend={handleSend}
        onOpenSafety={onOpenSafety}
        runDesk={runDesk}
      />

      <SignalAttachmentPicker
        open={attachOpen}
        chatId={chat.chat}
        onOpenChange={setAttachOpen}
        runDesk={runDesk}
      />

      <ConfirmDialog
        open={convState.deleteReview.showing && convState.pendingDelete > 0}
        title="Delete for everyone?"
        destructive
        confirmLabel="Delete for everyone"
        cancelLabel="Cancel"
        onCancel={() => runDesk((desk) => desk.chat({ type: "dismissDeleteForEveryone" }))}
        onConfirm={() => runDesk((desk) => desk.chat({ type: "confirmDeleteForEveryone" }))}
      >
        Removes this message for all participants in this chat.
      </ConfirmDialog>
    </div>
  );
}

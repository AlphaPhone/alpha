// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "The open chat is read again when its row in the list names a newer message than the chat shows"
import { blobOf, decodeBase64 } from "@elizaos/plugin-files-client";
import type {
  SignalAttachmentMime,
  SignalChat,
  SignalMessage,
  SignalProposal,
} from "@elizaos/plugin-signal-client";
import { Effect, type ManagedRuntime } from "effect";
import {
  AppHeader,
  AssistantPhotoPreview,
  AttachMediaSheet,
  Avatar,
  Banner,
  Button,
  ChatComposer,
  Input,
  ListGroup,
  ListRow,
  MessageItem,
  ReactionBar,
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
  ChevronDown,
  ChevronLeft,
  ChevronUp,
  FileText,
  Forward,
  Image,
  Mic,
  Pencil,
  Pin,
  Search,
  Shield,
  ShieldAlert,
  ShieldCheck,
  Timer,
  X,
} from "lucide-react";
import { Fragment, type ReactNode, useCallback, useMemo, useRef, useState } from "react";
import { flushSync } from "react-dom";
import { JumpToLatestButton, type TimelineRuntime, useChatScroll, useReplyJump } from "../messaging/timeline.tsx";
import { saveBrowserCopy } from "../platform/index.vibe";
import { ForwardMessageSheet } from "./AccountSheets.tsx";
import {
  SIGNAL_MAX_ATTACHMENT_BYTES,
  asSignalAttachmentMime,
  formatAttachmentSize,
  formatDisappearingShort,
  groupSenderLabel,
  safeLabel,
  signalAvatarSrc,
  signalDeliveryStatus,
  signalPersonLabel,
} from "./helpers.ts";
import { SignalDesk, type SignalShown, signalCanPost } from "./desk.vibe";
import { SignalProposalCard } from "./Sheets.tsx";
import {
  SignalAttachmentCard,
  SignalDeleteChoiceSheet,
  SignalMessageActionSheet,
  SignalMessageInfoSheet,
  SignalTypingBubble,
  SignalUndoSendBanner,
} from "./SignalWidgets.tsx";
import { type SignalVoiceRecorder, beginSignalVoiceRecording } from "./voiceRecorder.ts";

type ThreadRuntime = TimelineRuntime & ManagedRuntime.ManagedRuntime<SignalDesk, unknown>;
type RunDesk = (work: (desk: SignalDesk.Shape) => Effect.Effect<unknown, never, never>) => void;

const GROUP_WINDOW_MS = 300_000;
const coversDock = pageMark("alpha-covers-dock");
const MEDIA_ACCEPT = "image/jpeg,image/png,image/webp,image/gif,video/mp4";
const FILE_ACCEPT = "audio/aac,audio/ogg,application/pdf,text/plain,image/*,video/mp4,*/*";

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
  if (message.deletedForEveryone === true) {
    return message.out ? "You deleted this message." : "This message was deleted.";
  }
  return message.text;
}

function highlightMatches(text: string, query: string): ReactNode {
  const needle = query.trim();
  if (needle === "" || text === "") return undefined;
  const lowerText = text.toLowerCase();
  const lowerNeedle = needle.toLowerCase();
  if (!lowerText.includes(lowerNeedle)) return undefined;
  const nodes: ReactNode[] = [];
  let cursor = 0;
  let index = lowerText.indexOf(lowerNeedle, cursor);
  while (index !== -1) {
    if (index > cursor) nodes.push(<Fragment key={`t-${cursor}`}>{text.slice(cursor, index)}</Fragment>);
    const end = index + needle.length;
    nodes.push(
      <mark key={`m-${index}`} className="rounded-sm bg-warn/30 px-0.5 text-foreground">
        {text.slice(index, end)}
      </mark>,
    );
    cursor = end;
    index = lowerText.indexOf(lowerNeedle, cursor);
  }
  if (cursor < text.length) nodes.push(<Fragment key={`t-${cursor}`}>{text.slice(cursor)}</Fragment>);
  return <>{nodes}</>;
}

function SignalThreadHeader({
  chat,
  avatarSrc,
  verified,
  safetyChanged,
  disappearingSec,
  subtitle,
  onCloseChat,
  onOpenInfo,
  onToggleSearch,
}: {
  readonly chat: SignalChat;
  readonly avatarSrc: string | undefined;
  readonly verified: boolean;
  readonly safetyChanged: boolean;
  readonly disappearingSec: number;
  readonly subtitle: string;
  readonly onCloseChat: () => void;
  readonly onOpenInfo: () => void;
  readonly onToggleSearch: () => void;
}) {
  const displayTitle = safeLabel(chat);
  const showMetaRow = subtitle !== "" || verified || safetyChanged || disappearingSec > 0;
  return (
    <AppHeader
      title={displayTitle}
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
          aria-label={`${displayTitle} info`}
          className={cn(focusRing, "flex min-h-11 min-w-0 flex-1 items-center gap-2.5 rounded-lg px-1.5 text-left")}
        >
          {chat.kind === "NoteToSelf" ? (
            <span className="flex size-9 shrink-0 items-center justify-center rounded-full bg-alpha text-alpha-foreground">
              <Pencil aria-hidden className="size-4" />
            </span>
          ) : (
            <Avatar name={displayTitle} src={signalAvatarSrc(avatarSrc)} size="sm" />
          )}
          <span className="flex min-w-0 flex-1 flex-col">
            <span className="truncate text-base font-semibold text-foreground">{displayTitle}</span>
            {showMetaRow ? (
              <span className="flex items-center gap-1 truncate text-xs text-muted-foreground">
                {verified ? <ShieldCheck role="img" aria-label="Verified" className="size-3.5 shrink-0 text-ok" /> : null}
                {safetyChanged ? <ShieldAlert role="img" aria-label="Safety number changed" className="size-3.5 shrink-0 text-warn" /> : null}
                {disappearingSec > 0 ? <Timer aria-hidden className="size-3.5 shrink-0" /> : null}
                {subtitle !== "" ? <span className="truncate">{subtitle}</span> : null}
              </span>
            ) : null}
          </span>
        </button>
      )}
      className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 border-b border-border/60"
    >
      <Button variant="ghost" size="icon" aria-label="Search in chat" onClick={onToggleSearch}>
        <Search aria-hidden />
      </Button>
    </AppHeader>
  );
}

function SignalInChatSearchBar({
  chat,
  query,
  searching,
  matches,
  matchIndex,
  now,
  onQueryChange,
  onStepMatch,
  onClose,
  onJump,
}: {
  readonly chat: SignalChat;
  readonly query: string;
  readonly searching: boolean;
  readonly matches: readonly SignalMessage[];
  readonly matchIndex: number;
  readonly now: number;
  readonly onQueryChange: (value: string) => void;
  readonly onStepMatch: (delta: -1 | 1) => void;
  readonly onClose: () => void;
  readonly onJump: (id: number, sender: string) => void;
}) {
  return (
    <div className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 flex-col gap-2 border-b border-border/60 bg-background px-3 py-2">
      <div className="flex items-center gap-1.5">
        <div className="min-w-0 flex-1">
          <SearchField
            aria-label="Search in chat"
            placeholder={`Search in ${safeLabel(chat)}`}
            clearLabel="Clear chat search"
            value={query}
            onValueChange={onQueryChange}
          />
        </div>
        {matches.length > 0 ? (
          <div className="flex items-center gap-0.5">
            <span className="px-1.5 text-xs text-muted-foreground tabular-nums">
              {`${Math.min(matchIndex + 1, matches.length)}/${matches.length}`}
            </span>
            <Button variant="ghost" size="icon" aria-label="Previous match" onClick={() => onStepMatch(-1)}>
              <ChevronUp aria-hidden className="size-4" />
            </Button>
            <Button variant="ghost" size="icon" aria-label="Next match" onClick={() => onStepMatch(1)}>
              <ChevronDown aria-hidden className="size-4" />
            </Button>
          </div>
        ) : null}
        <Button variant="ghost" size="icon" aria-label="Close chat search" onClick={onClose}>
          <X aria-hidden />
        </Button>
      </div>
      {query.trim() !== "" ? (
        searching ? (
          <div className="flex justify-center py-2"><Spinner size="sm" label="Searching messages" /></div>
        ) : matches.length === 0 ? (
          <p className="px-2 pb-1 text-xs text-muted-foreground">No matching messages</p>
        ) : (
          <div className="max-h-44 overflow-y-auto">
            <ListGroup aria-label="Chat search results">
              {matches.map((hit) => {
                const hitSender = hit.out ? "You" : signalPersonLabel(hit.senderName, safeLabel(chat));
                return (
                  <ListRow
                    key={hit.id}
                    title={hitSender}
                    detail={hit.text}
                    trailing={formatListTime(hit.timestamp, now)}
                    onClick={() => onJump(hit.id, hitSender)}
                  />
                );
              })}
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
            <span>{`${safeLabel(chat)} wants to message you.`}</span>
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
            <span>{`Safety number changed with ${safeLabel(chat)}.`}</span>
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
            onApprove={() => runDesk((desk) => desk.approve(pendingProposal))}
            onDecline={() => runDesk((desk) => desk.decline(pendingProposal))}
            onEdit={() => onEditProposal(pendingProposal.text)}
          />
        </div>
      ) : null}
    </>
  );
}

type VoicePhase = "requesting" | "recording" | "finishing";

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
  voicePhase,
  sending,
  composerDraft,
  editTarget,
  replyTarget,
  replySender,
  onDraftChange,
  onCancelContext,
  onAttach,
  onStartVoice,
  onCancelVoice,
  onSendVoice,
  onSend,
  onOpenSafety,
  runDesk,
}: {
  readonly chat: SignalChat;
  readonly composerLocked: boolean;
  readonly isRequestPending: boolean;
  readonly isBlocked: boolean;
  readonly isSafetyChanged: boolean;
  readonly voicePhase: VoicePhase | undefined;
  readonly sending: boolean;
  readonly composerDraft: string;
  readonly editTarget: SignalMessage | undefined;
  readonly replyTarget: SignalMessage | undefined;
  readonly replySender: string | undefined;
  readonly onDraftChange: (value: string) => void;
  readonly onCancelContext: () => void;
  readonly onAttach: () => void;
  readonly onStartVoice: () => void;
  readonly onCancelVoice: () => void;
  readonly onSendVoice: () => void;
  readonly onSend: () => void;
  readonly onOpenSafety: () => void;
  readonly runDesk: RunDesk;
}) {
  if (composerLocked) {
    return (
      <div
        ref={coversDock}
        data-signal-composer-locked=""
        className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 items-center justify-between gap-3 border-t border-border/60 bg-secondary px-4 pt-3 pb-[max(clamp(1.25rem,5.5vw,1.5rem),calc(var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))+0.625rem))] in-data-[alpha-surface=app]:pb-2"
      >
        <span className="text-sm font-medium text-muted-foreground">
          {isRequestPending
            ? "Accept this message request to reply."
            : isBlocked
              ? "Contact blocked"
              : isSafetyChanged
                ? "Verify safety number to send."
                : !chat.isMember
                  ? "You are no longer a member of this chat."
                  : "Only administrators can post here."}
        </span>
        {isBlocked ? (
          <Button variant="secondary" size="sm" className="min-h-11" onClick={() => runDesk((desk) => desk.blockChat(chat.chat, false))}>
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
  if (voicePhase !== undefined) {
    return (
      <div
        ref={coversDock}
        data-signal-voice-recording=""
        className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 items-center justify-between gap-3 border-t border-border/60 bg-secondary px-4 pt-3 pb-[max(clamp(1.25rem,5.5vw,1.5rem),calc(var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))+0.625rem))] in-data-[alpha-surface=app]:pb-2"
      >
        <span role="status" className="inline-flex items-center gap-2 text-sm font-medium text-foreground">
          <Mic aria-hidden className="size-4 text-destructive motion-safe:animate-pulse" />
          {voicePhase === "requesting" ? "Waiting for microphone…" : voicePhase === "finishing" ? "Preparing voice message…" : "Recording voice message…"}
        </span>
        <div className="flex items-center gap-2">
          <Button variant="ghost" size="sm" className="min-h-11" onClick={onCancelVoice}>
            Cancel
          </Button>
          <Button variant="primary" size="sm" className="min-h-11" disabled={voicePhase !== "recording"} onClick={onSendVoice}>
            Send voice
          </Button>
        </div>
      </div>
    );
  }
  return (
    <ChatComposer
      floatingDock
      value={composerDraft}
      onValueChange={onDraftChange}
      placeholder="Signal message"
      label="Signal message"
      context={
        editTarget !== undefined
          ? { kind: "edit", excerpt: editTarget.text }
          : replyTarget !== undefined
            ? { kind: "reply", sender: replySender ?? safeLabel(chat), excerpt: replyTarget.text }
            : undefined
      }
      onCancelContext={onCancelContext}
      onAttach={onAttach}
      onTalk={!editTarget ? onStartVoice : undefined}
      sending={sending}
      attachLabel="Attach media"
      sendLabel="Send"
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
  const [fileAccept, setFileAccept] = useState<string>(MEDIA_ACCEPT);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const openPicker = (accept: string) => {
    setFileAccept(accept);
    if (fileInputRef.current) {
      fileInputRef.current.accept = accept;
      fileInputRef.current.click();
    }
  };

  const handlePickFile = (file: File | undefined) => {
    if (file === undefined) return;
    if (file.size > SIGNAL_MAX_ATTACHMENT_BYTES) {
      setAttachError("File is too large (max 4 MB).");
      return;
    }
    const mime = asSignalAttachmentMime(file.type || "application/octet-stream") ?? "application/octet-stream";
    setAttachError(undefined);
    const reader = new FileReader();
    reader.onerror = () => {
      setAttachError("Couldn't read that file.");
    };
    reader.onload = () => {
      const result = typeof reader.result === "string" ? reader.result : "";
      const comma = result.indexOf(",");
      const base64 = comma >= 0 ? result.slice(comma + 1) : result;
      setStagedUpload({
        fileName: file.name,
        mime,
        base64,
        sizeLabel: formatAttachmentSize(file.size),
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
          label: "Photo or video",
          icon: <Image aria-hidden className="size-5" />,
          onSelect: () => openPicker(MEDIA_ACCEPT),
        },
        {
          id: "file",
          label: "File",
          icon: <FileText aria-hidden className="size-5" />,
          onSelect: () => openPicker(FILE_ACCEPT),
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
        accept={fileAccept}
        aria-label="Choose Signal attachment"
        onChange={(event) => {
          handlePickFile(event.target.files?.[0]);
          event.target.value = "";
        }}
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
    parts.push("Message yourself");
  } else if (typing) {
    parts.push("Typing…");
  }
  if (disappearingSec > 0) parts.push(formatDisappearingShort(disappearingSec));
  return parts.join(" · ");
}

function SignalMessageTimeline({
  chat,
  shown,
  orderedMessages,
  messageById,
  dates,
  unreadDividerIndex,
  canLoadOlder,
  composerLocked,
  highlightedId,
  inChatSearchOpen,
  inChatQuery,
  typing,
  isRequestPending,
  onJumpToQuote,
  onOpenMessageActions,
  onOpenLightbox,
  onDownloadAttachment,
  runDesk,
}: {
  readonly chat: SignalChat;
  readonly shown: SignalShown;
  readonly orderedMessages: readonly SignalMessage[];
  readonly messageById: ReadonlyMap<number, SignalMessage>;
  readonly dates: readonly string[];
  readonly unreadDividerIndex: number;
  readonly canLoadOlder: boolean;
  readonly composerLocked: boolean;
  readonly highlightedId: number | undefined;
  readonly inChatSearchOpen: boolean;
  readonly inChatQuery: string;
  readonly typing: boolean;
  readonly isRequestPending: boolean;
  readonly onJumpToQuote: (id: number, sender: string) => void;
  readonly onOpenMessageActions: (id: number) => void;
  readonly onOpenLightbox: (src: string, name: string) => void;
  readonly onDownloadAttachment: (id: string, name: string) => void;
  readonly runDesk: RunDesk;
}) {
  const displayTitle = safeLabel(chat);
  return (
    <div role="log" aria-label={`Messages with ${displayTitle}`} data-screen-withheld="" className="flex flex-col gap-1">
      {canLoadOlder ? (
        <div className="mb-2 flex justify-center">
          <Button
            variant="secondary"
            size="sm"
            className="min-h-10 rounded-full px-4 text-xs"
            onClick={() => runDesk((target) => target.chat({ type: "loadOlder" }))}
          >
            Load earlier messages
          </Button>
        </div>
      ) : null}

      {orderedMessages.map((msg, index) => {
        const prev = orderedMessages[index - 1];
        const next = orderedMessages[index + 1];
        const dateLabel = dates[index] ?? "";
        const prevDate = index > 0 ? dates[index - 1] : undefined;
        const showDate = Boolean(dateLabel) && dateLabel !== prevDate;
        const grouped = canGroupSignal(prev, msg, prevDate ?? "", dateLabel);
        const groupedAfter = canGroupSignal(msg, next, dateLabel, dates[index + 1] ?? "");
        const deleted = msg.deletedForEveryone === true;
        const sender = msg.out
          ? "You"
          : chat.kind === "GroupV2"
            ? groupSenderLabel(msg, shown.allChats, shown.uniqueDirectNames)
            : signalPersonLabel(msg.senderName, displayTitle);
        const quoted = msg.quote !== undefined
          ? { ...msg.quote, author: signalPersonLabel(msg.quote.author, displayTitle) }
          : (msg.replyTo !== undefined ? (() => {
            const refMsg = messageById.get(msg.replyTo);
            if (refMsg === undefined) return undefined;
            const refSender = refMsg.out
              ? "You"
              : chat.kind === "GroupV2"
                ? groupSenderLabel(refMsg, shown.allChats, shown.uniqueDirectNames)
                : signalPersonLabel(refMsg.senderName, displayTitle);
            return { id: refMsg.id, author: refSender, text: refMsg.text };
          })() : undefined);
        const bodyText = messageBodyText(msg);
        const richBody = !deleted && inChatSearchOpen && inChatQuery.trim() !== ""
          ? highlightMatches(bodyText, inChatQuery)
          : undefined;
        const forwardedNode = msg.forwarded === true && !deleted ? (
          <span data-signal-forwarded="" className="inline-flex items-center gap-1 text-2xs font-medium opacity-75">
            <Forward aria-hidden className="size-3" />
            Forwarded
          </span>
        ) : undefined;
        const attachmentsNode = msg.attachments && msg.attachments.length > 0 && !deleted ? (
          <div className="flex flex-col gap-1.5">
            {msg.attachments.map((att) => (
              <SignalAttachmentCard
                key={att.id}
                attachment={att}
                own={msg.out}
                loaded={shown.attachments[att.id]}
                loading={shown.loadingAttachments[att.id] === true}
                error={shown.attachmentErrors[att.id]}
                onLoad={() => runDesk((target) => target.getAttachment(att.id))}
                onOpenImage={onOpenLightbox}
                onDownload={() => onDownloadAttachment(att.id, att.fileName ?? att.id)}
              />
            ))}
          </div>
        ) : undefined;
        const mediaNode = forwardedNode !== undefined || attachmentsNode !== undefined ? (
          <div className="flex flex-col gap-1">
            {forwardedNode}
            {attachmentsNode}
          </div>
        ) : undefined;

        return (
          <Fragment key={msg.id}>
            {showDate ? (
              <div role="separator" aria-label={dateLabel} data-alpha-date-divider="" className="my-2.5 flex justify-center">
                <span className="rounded-full bg-secondary/85 px-3 py-0.5 text-2xs font-medium text-muted-foreground">
                  {dateLabel}
                </span>
              </div>
            ) : null}
            {index === unreadDividerIndex ? (
              <div
                role="separator"
                aria-label={`${shown.chatUnreadAnchor} unread messages`}
                data-signal-unread-divider=""
                className="my-2 flex justify-center"
              >
                <span className="rounded-full bg-primary/15 px-3 py-0.5 text-xs font-semibold text-primary">
                  {shown.chatUnreadAnchor === 1 ? "1 unread message" : `${shown.chatUnreadAnchor} unread messages`}
                </span>
              </div>
            ) : null}
            <MessageItem
              data-message-id={msg.id}
              data-receipt-status={msg.out && !deleted ? msg.receiptStatus : undefined}
              tabIndex={-1}
              layout="bubble"
              sender={sender}
              own={msg.out}
              grouped={grouped}
              groupedAfter={groupedAfter}
              showAvatar={chat.kind === "GroupV2" && !msg.out}
              showSender={chat.kind === "GroupV2" && !msg.out}
              time={formatMessageClock(msg.timestamp)}
              status={msg.out && !deleted ? signalDeliveryStatus(msg.receiptStatus) : undefined}
              body={bodyText}
              richBody={richBody}
              media={mediaNode}
              edited={!deleted && ((msg.editCount ?? 0) > 0 || msg.editedAt !== undefined)}
              highlighted={highlightedId === msg.id}
              replyTo={!deleted && quoted !== undefined ? {
                sender: quoted.author,
                excerpt: quoted.text,
                onJump: () => onJumpToQuote(quoted.id, quoted.author),
              } : undefined}
              reactions={!deleted && msg.reactions.length > 0 ? (
                <ReactionBar
                  reactions={msg.reactions.map((r) => ({ emoji: r.emoji, count: r.count, reacted: r.chosen }))}
                  onToggle={!composerLocked ? (emoji) => {
                    const chosen = msg.reactions.some((r) => r.chosen && r.emoji === emoji);
                    runDesk((target) => target.chat({ type: "react", msg: msg.id, emoji: chosen ? "" : emoji }));
                  } : undefined}
                  onAdd={!composerLocked ? () => onOpenMessageActions(msg.id) : undefined}
                />
              ) : undefined}
              onClick={(event) => {
                if (deleted) return;
                const targetEl = event.target instanceof Element ? event.target : null;
                if (targetEl?.closest("a, button, input, textarea, audio") !== null) return;
                onOpenMessageActions(msg.id);
              }}
              onContextMenu={(event) => {
                if (deleted) return;
                const targetEl = event.target instanceof Element ? event.target : null;
                if (targetEl?.closest("a, button, input, textarea, audio") !== null) return;
                event.preventDefault();
                onOpenMessageActions(msg.id);
              }}
            />
          </Fragment>
        );
      })}

      {typing && !isRequestPending ? <SignalTypingBubble label={`${displayTitle} is typing`} /> : null}
      <div data-alpha-scroll-sentinel="" className="h-px w-full" />
    </div>
  );
}

function SignalPinnedMessageBanner({
  chat,
  pinnedMessage,
  canUnpin,
  onJump,
  onUnpin,
}: {
  readonly chat: SignalChat;
  readonly pinnedMessage: SignalMessage | undefined;
  readonly canUnpin: boolean;
  readonly onJump: (id: number, sender: string) => void;
  readonly onUnpin: () => void;
}) {
  const pinnedId = chat.pinnedMessageId;
  if (pinnedId === undefined) return null;
  const sender = pinnedMessage?.out ? "You" : signalPersonLabel(pinnedMessage?.senderName, safeLabel(chat));
  const preview = pinnedMessage?.text && pinnedMessage.text !== "" ? pinnedMessage.text : "Pinned message";

  return (
    <div
      data-signal-pinned-banner=""
      className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 items-center gap-2 border-b border-border/60 bg-secondary/75 px-3 py-1.5"
    >
      <button
        type="button"
        onClick={() => onJump(pinnedId, sender)}
        className={cn(focusRing, "flex min-h-10 min-w-0 flex-1 items-center gap-2 rounded-lg px-1 text-left")}
      >
        <Pin aria-hidden className="size-4 shrink-0 text-primary" />
        <span className="min-w-0 flex-1 truncate text-xs font-medium text-foreground">
          {preview}
        </span>
      </button>
      {canUnpin ? (
        <Button variant="ghost" size="icon" aria-label="Unpin message" onClick={onUnpin}>
          <X aria-hidden className="size-4" />
        </Button>
      ) : null}
    </div>
  );
}

function SignalThreadOverlays({
  runtime,
  desk,
  chat,
  allChats,
  chatThumbnails,
  composerLocked,
  attachOpen,
  actionTarget,
  forwardTarget,
  infoTarget,
  deleteTarget,
  lightbox,
  onAttachOpenChange,
  onCloseActions,
  onOpenForward,
  onCloseForward,
  onOpenInfo,
  onStartEdit,
  onOpenDelete,
  onCloseInfo,
  onCloseDelete,
  onCloseLightbox,
  onCopy,
  onClearEditing,
  runDesk,
}: {
  readonly runtime: ThreadRuntime;
  readonly desk: SignalDesk.Shape;
  readonly chat: SignalChat;
  readonly allChats: readonly SignalChat[];
  readonly chatThumbnails: Readonly<Record<string, string>>;
  readonly composerLocked: boolean;
  readonly attachOpen: boolean;
  readonly actionTarget: SignalMessage | undefined;
  readonly forwardTarget: SignalMessage | undefined;
  readonly infoTarget: SignalMessage | undefined;
  readonly deleteTarget: SignalMessage | undefined;
  readonly lightbox: { readonly src: string; readonly name: string } | undefined;
  readonly onAttachOpenChange: (open: boolean) => void;
  readonly onCloseActions: () => void;
  readonly onOpenForward: (id: number) => void;
  readonly onCloseForward: () => void;
  readonly onOpenInfo: (id: number) => void;
  readonly onStartEdit: (msg: SignalMessage) => void;
  readonly onOpenDelete: (id: number) => void;
  readonly onCloseInfo: () => void;
  readonly onCloseDelete: () => void;
  readonly onCloseLightbox: () => void;
  readonly onCopy: (text: string, label?: string) => void;
  readonly onClearEditing: () => void;
  readonly runDesk: RunDesk;
}) {
  return (
    <>
      <SignalAttachmentPicker
        open={attachOpen}
        chatId={chat.chat}
        onOpenChange={onAttachOpenChange}
        runDesk={runDesk}
      />

      <SignalMessageActionSheet
        message={actionTarget}
        senderName={actionTarget?.out ? "You" : signalPersonLabel(actionTarget?.senderName, safeLabel(chat))}
        composerLocked={composerLocked}
        isPinned={actionTarget !== undefined && chat.pinnedMessageId === actionTarget.id}
        onClose={onCloseActions}
        onReact={(emoji) => {
          if (actionTarget !== undefined) {
            runDesk((target) => target.chat({ type: "react", msg: actionTarget.id, emoji }));
          }
        }}
        onReply={() => {
          if (actionTarget !== undefined) {
            onClearEditing();
            runDesk((target) => target.chat({ type: "setReply", msg: actionTarget.id }));
          }
        }}
        onForward={() => {
          if (actionTarget !== undefined) onOpenForward(actionTarget.id);
        }}
        onPin={() => {
          if (actionTarget !== undefined) {
            const nextPin = chat.pinnedMessageId === actionTarget.id ? null : actionTarget.id;
            runDesk((target) => target.pinMessage(chat.chat, nextPin));
          }
        }}
        onCopy={() => {
          if (actionTarget !== undefined && actionTarget.text !== "") {
            onCopy(actionTarget.text, "Copied message");
          }
        }}
        onInfo={() => {
          if (actionTarget !== undefined) onOpenInfo(actionTarget.id);
        }}
        onEdit={() => {
          if (actionTarget !== undefined) onStartEdit(actionTarget);
        }}
        onDelete={() => {
          if (actionTarget !== undefined) onOpenDelete(actionTarget.id);
        }}
      />

      <ForwardMessageSheet
        open={forwardTarget !== undefined}
        message={forwardTarget}
        fromChat={chat.chat}
        chats={allChats}
        chatThumbnails={chatThumbnails}
        onOpenChange={(open) => { if (!open) onCloseForward(); }}
        onForward={(toChat) => {
          if (forwardTarget !== undefined) {
            runDesk((target) => target.forwardMessage(chat.chat, toChat, forwardTarget.id));
          }
        }}
      />

      <SignalMessageInfoSheet
        message={infoTarget}
        chatTitle={safeLabel(chat)}
        onClose={onCloseInfo}
      />

      <SignalDeleteChoiceSheet
        open={deleteTarget !== undefined}
        forEveryone={deleteTarget?.out === true && desk.chatCan({ type: "askDeleteForEveryone", msg: deleteTarget.id })}
        onClose={onCloseDelete}
        onDeleteForMe={() => {
          if (deleteTarget !== undefined) {
            runDesk((target) => target.chat({ type: "deleteForMe", msg: deleteTarget.id }));
          }
        }}
        onDeleteForEveryone={() => {
          if (deleteTarget !== undefined) {
            const msgId = deleteTarget.id;
            void runtime.runPromise(desk.chat({ type: "askDeleteForEveryone", msg: msgId })).then((asked) => {
              if (asked) {
                runDesk((target) => target.chat({ type: "confirmDeleteForEveryone" }));
              }
            });
          }
        }}
      />

      {lightbox !== undefined ? (
        <AssistantPhotoPreview
          open
          src={lightbox.src}
          name={lightbox.name}
          onOpenChange={(next) => { if (!next) onCloseLightbox(); }}
        />
      ) : null}
    </>
  );
}

function useSignalVoiceControl(chatId: string, runDesk: RunDesk) {
  const [voiceError, setVoiceError] = useState<string | undefined>(undefined);
  const [voicePhase, setVoicePhase] = useState<VoicePhase | undefined>(undefined);
  const activeRef = useRef<{ controller: AbortController; recorder?: SignalVoiceRecorder } | undefined>(undefined);

  const handleCancelVoice = useCallback(() => {
    const pending = activeRef.current;
    if (!pending) return;
    activeRef.current = undefined;
    pending.controller.abort();
    setVoicePhase(undefined);
  }, []);

  const handleStartVoice = () => {
    if (activeRef.current) return;
    const controller = new AbortController();
    const { signal } = controller;
    activeRef.current = { controller };
    window.addEventListener("pagehide", handleCancelVoice, { signal });
    document.addEventListener("visibilitychange", () => {
      if (document.hidden) handleCancelVoice();
    }, { signal });
    setVoiceError(undefined);
    setVoicePhase("requesting");
    const failed = (error: string) => {
      if (activeRef.current?.controller !== controller) return;
      handleCancelVoice();
      setVoiceError(error);
    };
    void beginSignalVoiceRecording(signal, failed).then((result) => {
      if (activeRef.current?.controller !== controller) return;
      if (!result.ok) return failed(result.error);
      activeRef.current.recorder = result.value;
      setVoicePhase("recording");
    });
  };

  const handleSendVoice = () => {
    const pending = activeRef.current;
    if (!pending?.recorder) return;
    const recorder = pending.recorder;
    delete pending.recorder;
    setVoicePhase("finishing");
    void recorder.stop().then((result) => {
      if (activeRef.current !== pending) return;
      handleCancelVoice();
      if (!result.ok) {
        setVoiceError(result.error);
        return;
      }
      runDesk((target) => target.sendAttachment(chatId, result.value, ""));
    });
  };

  return {
    voiceError,
    clearVoiceError: () => setVoiceError(undefined),
    voicePhase,
    handleStartVoice,
    handleCancelVoice,
    handleSendVoice,
  };
}

function useSignalInChatSearch(
  chat: SignalChat,
  orderedMessages: readonly SignalMessage[],
  serverHits: readonly SignalMessage[] | undefined,
  jumpTo: (id: number, sender: string) => void,
  runDesk: RunDesk,
) {
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState("");
  const [matchIndex, setMatchIndex] = useState(0);

  const matches = useMemo(() => {
    const trimmed = query.trim().toLowerCase();
    if (!open || trimmed === "") return [];
    if (serverHits !== undefined && serverHits.length > 0) return serverHits;
    return orderedMessages.filter((m) => m.deletedForEveryone !== true && m.text.toLowerCase().includes(trimmed));
  }, [open, orderedMessages, query, serverHits]);

  const toggle = () => {
    if (open) {
      setQuery("");
      setMatchIndex(0);
      runDesk((target) => target.clearChatSearch());
    }
    setOpen((prev) => !prev);
  };

  const close = () => {
    setOpen(false);
    setQuery("");
    setMatchIndex(0);
    runDesk((target) => target.clearChatSearch());
  };

  const setSearchQuery = (next: string) => {
    setQuery(next);
    setMatchIndex(0);
    runDesk((target) => target.searchChat(chat.chat, next));
  };

  const stepMatch = (delta: -1 | 1) => {
    if (matches.length === 0) return;
    const nextIdx = (matchIndex + delta + matches.length) % matches.length;
    setMatchIndex(nextIdx);
    const hit = matches[nextIdx];
    if (hit !== undefined) {
      jumpTo(hit.id, hit.out ? "You" : signalPersonLabel(hit.senderName, safeLabel(chat)));
    }
  };

  return { open, query, matches, matchIndex, toggle, close, setSearchQuery, stepMatch };
}

/** Jumps to a message of the open chat, loading earlier pages until it is there. */
function useSignalMessageJump({
  runtime,
  desk,
  chatId,
  jumpTo,
  onNotify,
}: {
  readonly runtime: ThreadRuntime;
  readonly desk: SignalDesk.Shape;
  readonly chatId: string;
  readonly jumpTo: (id: number, sender: string, justLoaded?: boolean) => void;
  readonly onNotify: (label: string) => void;
}) {
  const [seeking, setSeeking] = useState(false);
  const seekRef = useRef(0);
  const openMessage = useCallback((id: number, sender: string) => {
    const seek = ++seekRef.current;
    const older = { type: "loadOlder" } as const;
    const loaded = () => desk.shown.get().conversation.messages.some((message) => message.id === id);
    const current = () => seekRef.current === seek && desk.shown.get().conversation.state.chat === chatId;
    if (loaded()) {
      setSeeking(false);
      jumpTo(id, sender);
      return;
    }
    setSeeking(true);
    void runtime.runPromise(Effect.gen(function* () {
      while (current() && !loaded() && desk.chatCan(older)) yield* desk.chat(older);
    })).then(() => {
      if (seekRef.current !== seek) return;
      // eslint-disable-next-line @eslint-react/dom-no-flush-sync -- the jump finds its message in the page, so the loaded one must be drawn first
      flushSync(() => setSeeking(false));
      if (!current()) return;
      if (loaded()) jumpTo(id, sender, true);
      else onNotify("Couldn’t load that message");
    });
  }, [chatId, desk, jumpTo, onNotify, runtime]);
  return { seeking, openMessage };
}

function useSignalThreadActions({
  runtime,
  desk,
  composerDraft,
  composerLocked,
  editTarget,
  onComposerDraftChange,
  onClearEditing,
  onCancelVoice,
}: {
  readonly runtime: ThreadRuntime;
  readonly desk: SignalDesk.Shape;
  readonly composerDraft: string;
  readonly composerLocked: boolean;
  readonly editTarget: SignalMessage | undefined;
  readonly onComposerDraftChange: (value: string) => void;
  readonly onClearEditing: () => void;
  readonly onCancelVoice: () => void;
}) {
  const [sending, setSending] = useState(false);
  const inFlightRef = useRef(false);
  const editId = editTarget?.id;
  const draft = useMemo(
    () => ({ text: composerDraft, locked: composerLocked, editId }),
    [composerDraft, composerLocked, editId],
  );
  const draftRef = useRef<typeof draft | undefined>(undefined);
  const bindThread = useCallback((node: HTMLElement | null) => {
    if (!node) return;
    draftRef.current = draft;
    return () => {
      draftRef.current = undefined;
      onCancelVoice();
    };
  }, [draft, onCancelVoice]);

  const handleDownloadAttachment = useCallback((attId: string, fileName: string) => {
    void runtime.runPromise(desk.getAttachment(attId)).then((data) => {
      if (!draftRef.current || data === undefined || data.base64 === "") return;
      const bytes = decodeBase64(data.base64);
      if (bytes === undefined) return;
      const blob = blobOf([bytes], data.mime);
      void runtime.runPromise(saveBrowserCopy(data.fileName ?? fileName, blob));
    });
  }, [desk, runtime]);

  const handleSend = () => {
    const trimmed = draft.text.trim();
    if (!trimmed || draft.locked || inFlightRef.current || draftRef.current !== draft) return;
    const action = draft.editId !== undefined
      ? desk.chat({ type: "edit", msg: draft.editId, text: trimmed, editCount: editTarget?.editCount ?? 0 })
      : desk.chat({ type: "send", text: trimmed, attachmentIds: [] });
    inFlightRef.current = true;
    setSending(true);
    const complete = (ok: boolean) => {
      inFlightRef.current = false;
      if (!draftRef.current) return;
      setSending(false);
      if (!ok || draftRef.current !== draft) return;
      if (draft.editId !== undefined) onClearEditing();
      onComposerDraftChange("");
    };
    void runtime.runPromise(action).then(complete, () => complete(false));
  };

  return { bindThread, handleDownloadAttachment, handleSend, sending };
}

interface SignalThreadProps {
  readonly runtime: ThreadRuntime;
  readonly shown: SignalShown;
  readonly chat: SignalChat;
  readonly canLoadOlder: boolean;
  readonly composerDraft: string;
  readonly onComposerDraftChange: (value: string) => void;
  readonly onCloseChat: () => void;
  readonly onOpenInfo: () => void;
  readonly onOpenSafety: () => void;
  readonly onCopy: (text: string, label?: string) => void;
  readonly onNotify: (label: string) => void;
  readonly runDesk: RunDesk;
}

/** Signal-faithful Conversation Thread view with inline media, voice notes, custom reactions, message info, and delete options. */
export function SignalThreadView({
  runtime,
  shown,
  chat,
  canLoadOlder,
  composerDraft,
  onComposerDraftChange,
  onCloseChat,
  onOpenInfo,
  onOpenSafety,
  onCopy,
  onNotify,
  runDesk,
}: SignalThreadProps) {
  const desk = useMemo(() => runtime.runSync(SignalDesk), [runtime]);
  const [editing, setEditing] = useState<SignalMessage | undefined>(undefined);
  const [attachOpen, setAttachOpen] = useState(false);
  const [actionMsgId, setActionMsgId] = useState<number | undefined>(undefined);
  const [forwardMsgId, setForwardMsgId] = useState<number | undefined>(undefined);
  const [infoMsgId, setInfoMsgId] = useState<number | undefined>(undefined);
  const [deleteTargetId, setDeleteTargetId] = useState<number | undefined>(undefined);
  const [lightbox, setLightbox] = useState<{ readonly src: string; readonly name: string } | undefined>(undefined);
  const voice = useSignalVoiceControl(chat.chat, runDesk);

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
  const { seeking, openMessage } = useSignalMessageJump({ runtime, desk, chatId: chat.chat, jumpTo, onNotify });
  const search = useSignalInChatSearch(chat, orderedMessages, shown.chatFound?.messages, openMessage, runDesk);

  const replyTarget = convState.replyTo > 0 ? messageById.get(convState.replyTo) : undefined;
  const editTarget = editing !== undefined ? messageById.get(editing.id) ?? editing : undefined;
  const actionTarget = actionMsgId !== undefined ? messageById.get(actionMsgId) : undefined;
  const forwardTarget = forwardMsgId !== undefined ? messageById.get(forwardMsgId) : undefined;
  const infoTarget = infoMsgId !== undefined ? messageById.get(infoMsgId) : undefined;
  const deleteTarget = deleteTargetId !== undefined ? messageById.get(deleteTargetId) : undefined;
  const pinnedMessage = chat.pinnedMessageId !== undefined ? messageById.get(chat.pinnedMessageId) : undefined;
  const pendingProposal = shown.proposal !== undefined && shown.proposal.chat === chat.chat ? shown.proposal : undefined;
  const typing = shown.typingChats[chat.chat] === true || chat.typing === true;

  const isRequestPending = convState.requestState === "PendingRequest" || chat.requestState === "PendingRequest";
  const isBlocked = convState.requestState === "Blocked" || chat.requestState === "Blocked" || chat.blocked;
  const isSafetyChanged = convState.safetyState === "Changed" || chat.safetyState === "Changed";
  const isVerified = !isSafetyChanged && (convState.safetyState === "Verified" || chat.safetyState === "Verified");
  const composerLocked = !signalCanPost(shown, chat);

  const disappearingSec = convState.chat === chat.chat ? convState.disappearingSeconds : chat.disappearingSeconds;
  const subtitle = threadSubtitle(chat, typing, disappearingSec);
  const newestUnreadIndex = shown.chatUnreadAnchor > 0
    ? orderedMessages.findLastIndex((message) => message.timestamp <= shown.chatUnreadThrough)
    : -1;
  const candidateUnreadIndex = newestUnreadIndex + 1 - shown.chatUnreadAnchor;
  const unreadDividerIndex = newestUnreadIndex >= 0 && candidateUnreadIndex >= 0 && orderedMessages[candidateUnreadIndex]?.out !== true
    ? candidateUnreadIndex
    : -1;

  const { bindThread, handleDownloadAttachment, handleSend, sending } = useSignalThreadActions({
    runtime,
    desk,
    composerDraft,
    composerLocked,
    editTarget,
    onComposerDraftChange,
    onClearEditing: () => setEditing(undefined),
    onCancelVoice: voice.handleCancelVoice,
  });

  const discardEdit = () => {
    if (editing === undefined) return;
    setEditing(undefined);
    onComposerDraftChange("");
  };

  const bindCombinedScroll = useCallback((element: HTMLElement | null) => {
    const cleanScroll = bindScroll(element);
    const cleanJump = bindJumpScroller(element);
    return () => {
      cleanScroll?.();
      cleanJump?.();
    };
  }, [bindJumpScroller, bindScroll]);

  const dates = useMemo(
    () => orderedMessages.map((msg) => formatDateDivider(msg.timestamp, shown.now)),
    [orderedMessages, shown.now],
  );

  return (
    <div
      ref={bindThread}
      data-signal-surface="thread"
      data-alpha-signal-conversation={chat.chat}
      className="flex h-full min-h-0 flex-col bg-background pt-[var(--alpha-safe-top)] text-foreground"
    >
      <SignalThreadHeader
        chat={chat}
        avatarSrc={shown.chatThumbnails[chat.chat]}
        verified={isVerified}
        safetyChanged={isSafetyChanged}
        disappearingSec={disappearingSec}
        subtitle={subtitle}
        onCloseChat={() => { voice.handleCancelVoice(); onCloseChat(); }}
        onOpenInfo={() => { voice.handleCancelVoice(); onOpenInfo(); }}
        onToggleSearch={search.toggle}
      />

      {search.open ? (
        <SignalInChatSearchBar
          chat={chat}
          query={search.query}
          searching={shown.chatSearching || seeking}
          matches={search.matches}
          matchIndex={search.matchIndex}
          now={shown.now}
          onQueryChange={search.setSearchQuery}
          onStepMatch={search.stepMatch}
          onClose={search.close}
          onJump={openMessage}
        />
      ) : null}

      <SignalPinnedMessageBanner
        chat={chat}
        pinnedMessage={pinnedMessage}
        canUnpin={!composerLocked}
        onJump={openMessage}
        onUnpin={() => runDesk((target) => target.pinMessage(chat.chat, null))}
      />

      <SignalThreadBanners
        chat={chat}
        actionError={voice.voiceError ?? shown.actionError}
        isRequestPending={isRequestPending}
        isSafetyChanged={isSafetyChanged}
        pendingProposal={pendingProposal}
        onOpenSafety={onOpenSafety}
        onEditProposal={onComposerDraftChange}
        runDesk={(work) => {
          voice.clearVoiceError();
          runDesk(work);
        }}
      />

      <SignalUndoSendBanner
        undoable={shown.undoableSend}
        now={shown.now}
        onUndo={() => {
          const item = shown.undoableSend;
          if (item !== undefined) runDesk((target) => target.undoAutoSend(item.id));
        }}
        onDismiss={() => runDesk((target) => target.dismissUndo())}
      />

      {announcement ? <div role="status" className="sr-only">{announcement}</div> : null}

      <div
        ref={bindCombinedScroll}
        role="region"
        aria-label={safeLabel(chat)}
        tabIndex={0}
        data-alpha-chat-scroller=""
        data-away-from-bottom={awayFromBottom ? "true" : undefined}
        className="relative mx-auto min-h-0 w-full max-w-(--breakpoint-md) flex-1 overflow-y-auto px-3 py-3"
      >
        <SignalMessageTimeline
          chat={chat}
          shown={shown}
          orderedMessages={orderedMessages}
          messageById={messageById}
          dates={dates}
          unreadDividerIndex={unreadDividerIndex}
          canLoadOlder={canLoadOlder}
          composerLocked={composerLocked}
          highlightedId={highlightedId}
          inChatSearchOpen={search.open}
          inChatQuery={search.query}
          typing={typing}
          isRequestPending={isRequestPending}
          onJumpToQuote={openMessage}
          onOpenMessageActions={(id) => { voice.handleCancelVoice(); setActionMsgId(id); }}
          onOpenLightbox={(src, name) => { voice.handleCancelVoice(); setLightbox({ src, name }); }}
          onDownloadAttachment={handleDownloadAttachment}
          runDesk={runDesk}
        />
        {orderedMessages.length > 0 ? <JumpToLatestButton onClick={jumpToBottom} onBlur={handleJumpBlur} /> : null}
      </div>

      <SignalThreadFooter
        chat={chat}
        composerLocked={composerLocked}
        isRequestPending={isRequestPending}
        isBlocked={isBlocked}
        isSafetyChanged={isSafetyChanged}
        voicePhase={voice.voicePhase}
        sending={sending}
        composerDraft={composerDraft}
        editTarget={editTarget}
        replyTarget={replyTarget}
        replySender={replyTarget === undefined
          ? undefined
          : replyTarget.out
            ? "You"
            : chat.kind === "GroupV2"
              ? groupSenderLabel(replyTarget, shown.allChats, shown.uniqueDirectNames)
              : signalPersonLabel(replyTarget.senderName, safeLabel(chat))}
        onDraftChange={(next) => {
          onComposerDraftChange(next);
          runDesk((target) => target.sendTyping(chat.chat, next.trim() !== ""));
        }}
        onCancelContext={() => {
          discardEdit();
          runDesk((target) => target.chat({ type: "clearReply" }));
        }}
        onAttach={() => setAttachOpen(true)}
        onStartVoice={voice.handleStartVoice}
        onCancelVoice={voice.handleCancelVoice}
        onSendVoice={voice.handleSendVoice}
        onSend={handleSend}
        onOpenSafety={onOpenSafety}
        runDesk={runDesk}
      />

      <SignalThreadOverlays
        runtime={runtime}
        desk={desk}
        chat={chat}
        allChats={shown.allChats}
        chatThumbnails={shown.chatThumbnails}
        composerLocked={composerLocked}
        attachOpen={attachOpen}
        actionTarget={actionTarget}
        forwardTarget={forwardTarget}
        infoTarget={infoTarget}
        deleteTarget={deleteTarget}
        lightbox={lightbox}
        onAttachOpenChange={setAttachOpen}
        onCloseActions={() => setActionMsgId(undefined)}
        onOpenForward={setForwardMsgId}
        onCloseForward={() => setForwardMsgId(undefined)}
        onOpenInfo={setInfoMsgId}
        onStartEdit={(msg) => {
          runDesk((target) => target.chat({ type: "clearReply" }));
          setEditing(msg);
          onComposerDraftChange(msg.text);
        }}
        onOpenDelete={setDeleteTargetId}
        onCloseInfo={() => setInfoMsgId(undefined)}
        onCloseDelete={() => setDeleteTargetId(undefined)}
        onCloseLightbox={() => setLightbox(undefined)}
        onCopy={onCopy}
        onClearEditing={discardEdit}
        runDesk={runDesk}
      />
    </div>
  );
}

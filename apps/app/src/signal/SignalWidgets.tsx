// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
import type {
  SignalAttachment,
  SignalAttachmentData,
  SignalMessage,
  SignalReceiptStatus,
} from "@elizaos/plugin-signal-client";
import {
  Banner,
  Button,
  Input,
  ListGroup,
  ListRow,
  Sheet,
  SheetContent,
  Spinner,
  cn,
  focusRing,
  formatMessageClock,
} from "@repo/ui";
import {
  AlertCircle,
  Check,
  CheckCheck,
  Copy,
  CornerUpLeft,
  Download,
  FileText,
  Forward,
  Image,
  Info,
  Pencil,
  Pin,
  PinOff,
  Play,
  Plus,
  Trash2,
  Undo2,
} from "lucide-react";
import { useCallback, useRef, useState } from "react";
import type { SignalUndoableSend } from "./desk.vibe";
import {
  SIGNAL_INLINE_IMAGE_AUTO_LOAD_BYTES,
  formatAttachmentSize,
  formatDisappearingLabel,
  signalPersonLabel,
  signalReceiptTick,
} from "./helpers.ts";

const QUICK_SIGNAL_EMOJIS = ["❤️", "👍", "😂", "😮", "🔥", "✅"] as const;
const EXTENDED_SIGNAL_EMOJIS = [
  "❤️", "👍", "👎", "😂", "😮", "😢", "😡", "🔥", "🎉", "🙏", "👀", "✅", "💯", "👏", "🤔", "🙌",
] as const;

/** Distinct outgoing receipt ticks: spinner (sending), single check (sent), double check (delivered), filled accent double check (read). */
export function SignalReceiptTicks({
  status,
  inverted = false,
}: {
  readonly status: SignalReceiptStatus | undefined;
  readonly inverted?: boolean;
}) {
  const tick = signalReceiptTick(status);
  if (tick === undefined) return null;
  if (tick.kind === "sending") {
    return (
      <Spinner
        size="sm"
        role="status"
        aria-label={tick.label}
        data-signal-receipt="sending"
        className={cn("size-3", inverted ? "text-primary-foreground/80" : "text-muted-foreground")}
      />
    );
  }
  if (tick.kind === "failed") {
    return (
      <AlertCircle
        role="img"
        aria-label={tick.label}
        data-signal-receipt="failed"
        className={cn("size-3.5 shrink-0", inverted ? "text-primary-foreground" : "text-destructive")}
      />
    );
  }
  if (tick.kind === "sent") {
    return (
      <Check
        role="img"
        aria-label={tick.label}
        data-signal-receipt="sent"
        className={cn("size-3.5 shrink-0", inverted ? "text-primary-foreground/80" : "text-muted-foreground")}
      />
    );
  }
  if (tick.kind === "delivered") {
    return (
      <CheckCheck
        role="img"
        aria-label={tick.label}
        data-signal-receipt="delivered"
        className={cn("size-3.5 shrink-0", inverted ? "text-primary-foreground/85" : "text-muted-foreground")}
      />
    );
  }
  return (
    <span
      role="img"
      aria-label={tick.label}
      data-signal-receipt="read"
      className={cn(
        "inline-flex size-4 shrink-0 items-center justify-center rounded-full",
        inverted ? "bg-primary-foreground text-primary" : "bg-primary text-primary-foreground",
      )}
    >
      <CheckCheck aria-hidden className="size-3" />
    </span>
  );
}

/** Animated 3-dot Signal typing indicator bubble shown at the bottom of an active thread. */
export function SignalTypingBubble({ label }: { readonly label: string }) {
  return (
    <div
      role="status"
      aria-label={label}
      data-signal-typing-bubble=""
      className="mt-1 inline-flex items-center gap-1 self-start rounded-tile bg-secondary px-3.5 py-2.5"
    >
      <span aria-hidden className="size-2 rounded-full bg-muted-foreground/70 motion-safe:animate-pulse" />
      <span aria-hidden className="size-2 rounded-full bg-muted-foreground/70 [animation-delay:150ms] motion-safe:animate-pulse" />
      <span aria-hidden className="size-2 rounded-full bg-muted-foreground/70 [animation-delay:300ms] motion-safe:animate-pulse" />
    </div>
  );
}

/** Renders one Signal attachment with inline image preview + lightbox trigger, audio player, or tap-to-download file card. */
export function SignalAttachmentCard({
  attachment,
  own,
  loaded,
  loading,
  error,
  onLoad,
  onOpenImage,
  onDownload,
}: {
  readonly attachment: SignalAttachment;
  readonly own: boolean;
  readonly loaded: SignalAttachmentData | undefined;
  readonly loading: boolean;
  readonly error: string | undefined;
  readonly onLoad: () => void;
  readonly onOpenImage: (src: string, name: string) => void;
  readonly onDownload: () => void;
}) {
  const isImage = attachment.mime.startsWith("image/");
  const isAudio = attachment.voiceNote === true || attachment.mime.startsWith("audio/");
  const displayName = attachment.fileName ?? (isImage ? "Photo" : isAudio ? "Voice message" : "File");
  const sizeLabel = formatAttachmentSize(attachment.size);
  const dataUrl = loaded !== undefined && loaded.base64 !== ""
    ? `data:${loaded.mime};base64,${loaded.base64}`
    : undefined;
  const autoRequestedRef = useRef<string | undefined>(undefined);
  const bindAutoLoad = useCallback((node: HTMLDivElement | null) => {
    if (
      node !== null
      && isImage
      && attachment.size <= SIGNAL_INLINE_IMAGE_AUTO_LOAD_BYTES
      && loaded === undefined
      && !loading
      && error === undefined
      && autoRequestedRef.current !== attachment.id
    ) {
      autoRequestedRef.current = attachment.id;
      onLoad();
    }
  }, [attachment.id, attachment.size, error, isImage, loaded, loading, onLoad]);

  if (isImage && dataUrl !== undefined) {
    return (
      <div className="flex flex-col gap-1" data-signal-attachment-id={attachment.id}>
        <button
          type="button"
          aria-label={`View ${displayName}`}
          onClick={() => onOpenImage(dataUrl, displayName)}
          className={cn(focusRing, "overflow-hidden rounded-lg text-left")}
        >
          <img
            src={dataUrl}
            alt={displayName}
            className="max-h-56 w-full max-w-64 rounded-lg object-cover"
          />
        </button>
        <div className="flex items-center justify-between gap-2 px-0.5 text-2xs">
          <span className="truncate opacity-80">{`${displayName} · ${sizeLabel}`}</span>
          <button
            type="button"
            aria-label={`Download ${displayName}`}
            onClick={onDownload}
            className={cn(focusRing, "inline-flex items-center gap-1 rounded-sm px-1.5 py-0.5 font-medium underline-offset-2 hover:underline")}
          >
            <Download aria-hidden className="size-3" />
            Save
          </button>
        </div>
      </div>
    );
  }

  if (isAudio && dataUrl !== undefined) {
    return (
      <div
        data-signal-attachment-id={attachment.id}
        className={cn(
          "flex flex-col gap-1.5 rounded-lg p-2",
          own ? "bg-primary-foreground/15 text-primary-foreground" : "bg-background/85 text-foreground",
        )}
      >
        <audio controls src={dataUrl} aria-label={displayName} className="h-9 max-w-60" />
        <div className="flex items-center justify-between gap-2 text-2xs opacity-85">
          <span className="truncate">{`${displayName} · ${sizeLabel}`}</span>
          <button
            type="button"
            aria-label={`Download ${displayName}`}
            onClick={onDownload}
            className={cn(focusRing, "inline-flex items-center gap-1 rounded-sm px-1 py-0.5 hover:underline")}
          >
            <Download aria-hidden className="size-3" />
            Save
          </button>
        </div>
      </div>
    );
  }

  return (
    <div
      ref={bindAutoLoad}
      data-signal-attachment-id={attachment.id}
      className={cn(
        "flex items-center gap-2.5 rounded-lg px-2.5 py-2 text-xs",
        own ? "bg-primary-foreground/15 text-primary-foreground" : "bg-background/85 text-foreground",
      )}
    >
      <span className="shrink-0">
        {loading ? (
          <Spinner size="sm" label={`Loading ${displayName}`} />
        ) : isImage ? (
          <Image aria-hidden className="size-4" />
        ) : isAudio ? (
          <Play aria-hidden className="size-4" />
        ) : (
          <FileText aria-hidden className="size-4" />
        )}
      </span>
      <div className="min-w-0 flex-1">
        <div className="truncate font-medium">{displayName}</div>
        <div className="truncate text-2xs opacity-80">{error ?? sizeLabel}</div>
      </div>
      {isImage || isAudio ? (
        <button
          type="button"
          disabled={loading}
          aria-label={isImage ? `Preview ${displayName}` : `Play ${displayName}`}
          onClick={onLoad}
          className={cn(
            focusRing,
            "inline-flex min-h-9 shrink-0 items-center rounded-md px-2.5 text-xs font-semibold",
            own ? "bg-primary-foreground/20 text-primary-foreground" : "bg-secondary text-secondary-foreground",
          )}
        >
          {isImage ? "Preview" : "Play"}
        </button>
      ) : (
        <button
          type="button"
          disabled={loading}
          aria-label={`Download ${displayName}`}
          onClick={onDownload}
          className={cn(
            focusRing,
            "inline-flex min-h-9 shrink-0 items-center gap-1 rounded-md px-2.5 text-xs font-semibold",
            own ? "bg-primary-foreground/20 text-primary-foreground" : "bg-secondary text-secondary-foreground",
          )}
        >
          <Download aria-hidden className="size-3.5" />
          Download
        </button>
      )}
    </div>
  );
}

const actionSheetRowClass = cn(
  focusRing,
  "flex min-h-11 w-full items-center gap-3 rounded-xl px-3 text-left text-base font-medium text-foreground transition-colors duration-fast ease-standard hover:bg-accent active:bg-accent",
);

/** Signal message action sheet with quick reactions, custom emoji picker, reply, forward, pin, copy, info, edit, and delete. */
export function SignalMessageActionSheet({
  message,
  senderName,
  composerLocked,
  isPinned,
  onClose,
  onReact,
  onReply,
  onForward,
  onPin,
  onCopy,
  onInfo,
  onEdit,
  onDelete,
}: {
  readonly message: SignalMessage | undefined;
  readonly senderName: string;
  readonly composerLocked: boolean;
  readonly isPinned: boolean;
  readonly onClose: () => void;
  readonly onReact: (emoji: string) => void;
  readonly onReply: () => void;
  readonly onForward: () => void;
  readonly onPin: () => void;
  readonly onCopy: () => void;
  readonly onInfo: () => void;
  readonly onEdit: () => void;
  readonly onDelete: () => void;
}) {
  const [emojiExpanded, setEmojiExpanded] = useState(false);
  const [customEmoji, setCustomEmoji] = useState("");

  if (message === undefined) return null;
  const deleted = message.deletedForEveryone === true;
  const canInteract = !deleted && !composerLocked;

  const choose = (fn: () => void) => {
    setEmojiExpanded(false);
    setCustomEmoji("");
    onClose();
    fn();
  };

  return (
    <Sheet
      open
      onOpenChange={(next) => {
        if (!next) {
          setEmojiExpanded(false);
          setCustomEmoji("");
          onClose();
        }
      }}
    >
      <SheetContent
        title={message.out ? "Your message" : senderName}
        description={message.text ? <span className="line-clamp-2">{message.text}</span> : undefined}
        closeLabel="Close message actions"
        className="bottom-0"
      >
        <div role="menu" aria-label="Message actions" className="flex flex-col gap-3 pb-1">
          {canInteract ? (
            <div className="flex flex-col gap-2">
              <div role="group" aria-label="Quick reactions" className="flex items-center justify-between gap-1 rounded-action bg-secondary/80 p-1.5">
                {QUICK_SIGNAL_EMOJIS.map((emoji) => (
                  <button
                    key={emoji}
                    type="button"
                    role="menuitem"
                    aria-label={`React with ${emoji}`}
                    onClick={() => choose(() => onReact(emoji))}
                    className={cn(focusRing, "inline-flex size-10 flex-1 items-center justify-center rounded-full text-xl hover:bg-accent active:scale-95")}
                  >
                    <span aria-hidden>{emoji}</span>
                  </button>
                ))}
                <button
                  type="button"
                  aria-label="More reactions"
                  aria-expanded={emojiExpanded}
                  onClick={() => setEmojiExpanded((cur) => !cur)}
                  className={cn(focusRing, "inline-flex size-10 shrink-0 items-center justify-center rounded-full text-muted-foreground hover:bg-accent hover:text-foreground")}
                >
                  <Plus aria-hidden className="size-4" />
                </button>
              </div>
              {emojiExpanded ? (
                <div data-signal-emoji-picker="" className="flex flex-col gap-2 rounded-tile bg-secondary/60 p-2.5">
                  <div className="grid grid-cols-8 gap-1">
                    {EXTENDED_SIGNAL_EMOJIS.map((emoji) => (
                      <button
                        key={emoji}
                        type="button"
                        aria-label={`Pick ${emoji}`}
                        onClick={() => choose(() => onReact(emoji))}
                        className={cn(focusRing, "inline-flex size-9 items-center justify-center rounded-lg text-lg hover:bg-accent")}
                      >
                        <span aria-hidden>{emoji}</span>
                      </button>
                    ))}
                  </div>
                  <form
                    className="flex gap-2"
                    onSubmit={(event) => {
                      event.preventDefault();
                      const trimmed = customEmoji.trim();
                      if (trimmed !== "") choose(() => onReact(trimmed));
                    }}
                  >
                    <Input
                      aria-label="Custom emoji"
                      placeholder="Type emoji"
                      value={customEmoji}
                      onChange={(event) => setCustomEmoji(event.target.value)}
                    />
                    <Button type="submit" variant="secondary" size="sm" disabled={customEmoji.trim() === ""}>
                      React
                    </Button>
                  </form>
                </div>
              ) : null}
            </div>
          ) : null}

          <div className="flex flex-col gap-0.5">
            {canInteract ? (
              <button type="button" role="menuitem" onClick={() => choose(onReply)} className={actionSheetRowClass}>
                <CornerUpLeft aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
                <span>Reply</span>
              </button>
            ) : null}
            {canInteract ? (
              <button type="button" role="menuitem" onClick={() => choose(onForward)} className={actionSheetRowClass}>
                <Forward aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
                <span>Forward</span>
              </button>
            ) : null}
            {canInteract ? (
              <button type="button" role="menuitem" onClick={() => choose(onPin)} className={actionSheetRowClass}>
                {isPinned ? (
                  <PinOff aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
                ) : (
                  <Pin aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
                )}
                <span>{isPinned ? "Unpin" : "Pin"}</span>
              </button>
            ) : null}
            {!deleted && message.text !== "" ? (
              <button type="button" role="menuitem" onClick={() => choose(onCopy)} className={actionSheetRowClass}>
                <Copy aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
                <span>Copy</span>
              </button>
            ) : null}
            {!deleted ? (
              <button type="button" role="menuitem" onClick={() => choose(onInfo)} className={actionSheetRowClass}>
                <Info aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
                <span>Message info</span>
              </button>
            ) : null}
            {canInteract && message.out ? (
              <button type="button" role="menuitem" onClick={() => choose(onEdit)} className={actionSheetRowClass}>
                <Pencil aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
                <span>Edit</span>
              </button>
            ) : null}
            {!deleted ? (
              <>
                <div role="separator" className="my-1 h-px bg-border/50" />
                <button
                  type="button"
                  role="menuitem"
                  onClick={() => choose(onDelete)}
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
  );
}

/** Sheet displaying delivery status, timestamps, sender, and disappearing timer for a Signal message. */
export function SignalMessageInfoSheet({
  message,
  chatTitle,
  onClose,
}: {
  readonly message: SignalMessage | undefined;
  readonly chatTitle: string;
  readonly onClose: () => void;
}) {
  if (message === undefined) return null;
  const tick = message.out ? signalReceiptTick(message.receiptStatus) : undefined;
  return (
    <Sheet open onOpenChange={(next) => { if (!next) onClose(); }}>
      <SheetContent title="Message info" closeLabel="Close message info" data-signal-message-info="">
        <div className="flex flex-col gap-4">
          {message.text !== "" ? (
            <p className="rounded-tile bg-secondary px-3.5 py-2.5 text-sm whitespace-pre-line text-foreground wrap-anywhere">
              {message.text}
            </p>
          ) : null}
          <ListGroup aria-label="Message details">
            <ListRow
              title="From"
              trailing={<span className="text-sm text-muted-foreground">{message.out ? "You" : signalPersonLabel(message.senderName, chatTitle)}</span>}
            />
            <ListRow
              title="Sent"
              trailing={<span className="text-sm text-muted-foreground tabular-nums">{formatMessageClock(message.timestamp)}</span>}
            />
            {message.editedAt !== undefined ? (
              <ListRow
                title="Edited"
                trailing={<span className="text-sm text-muted-foreground tabular-nums">{formatMessageClock(message.editedAt)}</span>}
              />
            ) : null}
            {tick !== undefined ? (
              <ListRow
                title="Status"
                trailing={(
                  <span className="inline-flex items-center gap-1.5 text-sm text-muted-foreground">
                    <SignalReceiptTicks status={message.receiptStatus} />
                    <span>{tick.label}</span>
                  </span>
                )}
              />
            ) : null}
            {message.forwarded === true ? (
              <ListRow
                title="Forwarded"
                trailing={<span className="text-sm text-muted-foreground">Yes</span>}
              />
            ) : null}
            {message.expiresInSeconds !== undefined && message.expiresInSeconds > 0 ? (
              <ListRow
                title="Disappears after"
                trailing={<span className="text-sm text-muted-foreground">{formatDisappearingLabel(message.expiresInSeconds)}</span>}
              />
            ) : null}
          </ListGroup>
        </div>
      </SheetContent>
    </Sheet>
  );
}

/** Delete choice sheet offering "Delete for me", and "Delete for everyone" where the open chat allows it. */
export function SignalDeleteChoiceSheet({
  open,
  forEveryone,
  onClose,
  onDeleteForMe,
  onDeleteForEveryone,
}: {
  readonly open: boolean;
  readonly forEveryone: boolean;
  readonly onClose: () => void;
  readonly onDeleteForMe: () => void;
  readonly onDeleteForEveryone: () => void;
}) {
  return (
    <Sheet open={open} onOpenChange={(next) => { if (!next) onClose(); }}>
      <SheetContent title="Delete message?" closeLabel="Cancel delete" className="bottom-0" data-signal-delete-sheet="">
        <div className="flex flex-col gap-2.5 pb-1">
          {forEveryone ? (
            <Button
              variant="destructive"
              className="min-h-12 w-full"
              onClick={() => {
                onClose();
                onDeleteForEveryone();
              }}
            >
              Delete for everyone
            </Button>
          ) : null}
          <Button
            variant={forEveryone ? "secondary" : "destructive"}
            className="min-h-12 w-full"
            onClick={() => {
              onClose();
              onDeleteForMe();
            }}
          >
            Delete for me
          </Button>
          <Button variant="ghost" className="min-h-11 w-full" onClick={onClose}>
            Cancel
          </Button>
        </div>
      </SheetContent>
    </Sheet>
  );
}

/** Undo banner shown during the active undo window after an Ask Alpha auto-reply sends. */
export function SignalUndoSendBanner({
  undoable,
  now,
  onUndo,
  onDismiss,
}: {
  readonly undoable: SignalUndoableSend | undefined;
  readonly now: number;
  readonly onUndo: () => void;
  readonly onDismiss: () => void;
}) {
  if (undoable === undefined || undoable.expiresAt <= now) return null;
  const secondsLeft = Math.max(1, Math.ceil((undoable.expiresAt - now) / 1000));
  return (
    <div data-signal-undo-banner="" className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 px-3 pb-2">
      <Banner
        variant="info"
        action={(
          <div className="flex items-center gap-1">
            <Button variant="primary" size="sm" className="min-h-9 gap-1" onClick={onUndo}>
              <Undo2 aria-hidden className="size-3.5" />
              Undo
            </Button>
            <Button variant="ghost" size="sm" className="min-h-9" onClick={onDismiss}>
              Dismiss
            </Button>
          </div>
        )}
      >
        {`Sent by Alpha · ${secondsLeft}s`}
      </Banner>
    </div>
  );
}

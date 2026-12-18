import { type MouseEvent, type PointerEvent, type RefCallback, useRef, useState } from "react";
import { Archive, Check, Paperclip, Star } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { resolveSenderAvatar } from "./senderAvatarPalette.ts";

export type InboxMessageRowProps = {
  /** Who it is from, as the sender wrote the name. */
  sender: string;
  /** Raw sender header or email address used to derive the deterministic brand/domain avatar palette. */
  senderAddress?: string;
  /** Optional photo or brand icon URL; falls back cleanly to the tinted monogram circle when missing or failed. */
  avatarUrl?: string;
  /** The monogram on the round avatar; derived from the sender's name when left out. */
  initial?: string;
  /** The subject line. */
  subject: string;
  /** The first words of the body, in quieter type. */
  snippet: string;
  /** When it arrived, already worded for the list: a time today, else a date. */
  time: string;
  /** Not yet read: the sender is bold and a dot marks it. */
  unread?: boolean;
  /** Marked with a star. */
  starred?: boolean;
  /** Carries at least one attachment. */
  attachment?: boolean;
  /** Is among the messages chosen for archiving or Trash. */
  chosen?: boolean;
  /** The message open beside this list. */
  current?: boolean;
  /** The list is in selection mode and pressing the row chooses it. */
  selecting?: boolean;
  /** Opens the message. */
  onOpen?: () => void;
  /** Identifies this fully drawn message by its position for an owner-reviewed opening. */
  thinOpen?: { readonly label: string; readonly bind: RefCallback<HTMLButtonElement> };
  /** Chooses or unchooses the message while selecting from a list read afresh. */
  onChosenChange?: (chosen: boolean) => void;
  /** Called by a left swipe, which archives the message with Undo. */
  onSwipe?: () => void;
  /** Toggles the message's star directly without opening the message or entering selection mode. */
  onToggleStar?: () => void;
};

const swipeDistance = 72;

/**
 * One message of the list: its sender, subject, first words and time, over the archive mark a left swipe reveals.
 * Pressing the row opens it or chooses it in selection mode; a left swipe archives it with Undo; tapping Star toggles its star directly.
 *
 * @model spec/app/inbox/index.md
 */
export function InboxMessageRow({
  sender, senderAddress, avatarUrl, initial, subject, snippet, time, unread = false, starred = false,
  attachment = false, chosen = false, current = false, selecting = false, onOpen, thinOpen, onChosenChange, onSwipe, onToggleStar,
}: InboxMessageRowProps) {
  const swipeFromRef = useRef<{ pointer: number; x: number; y: number; canArchive: boolean } | undefined>(undefined);
  const suppressClickRef = useRef(false);
  const [failedAvatarUrl, setFailedAvatarUrl] = useState<string>();
  const avatar = resolveSenderAvatar(senderAddress, sender);
  const showAvatarImage = Boolean(avatarUrl) && failedAvatarUrl !== avatarUrl;
  const showStarButton = !selecting && Boolean(onToggleStar);
  const start = (event: PointerEvent<HTMLButtonElement>) => {
    if (!event.isPrimary || event.button !== 0) return;
    suppressClickRef.current = false;
    swipeFromRef.current = { pointer: event.pointerId, x: event.clientX, y: event.clientY, canArchive: !selecting && !!onSwipe };
  };
  const end = (event: PointerEvent<HTMLButtonElement>) => {
    const from = swipeFromRef.current;
    if (from?.pointer !== event.pointerId) return;
    swipeFromRef.current = undefined;
    const left = from.x - event.clientX;
    if (Math.abs(left) >= swipeDistance && Math.abs(left) > Math.abs(from.y - event.clientY)) {
      suppressClickRef.current = true;
      if (left > 0 && from.canArchive && !selecting) onSwipe?.();
    }
  };
  const activate = (event: MouseEvent<HTMLButtonElement>) => {
    const suppressed = suppressClickRef.current;
    suppressClickRef.current = false;
    if (suppressed && event.detail !== 0) return;
    if (selecting) onChosenChange?.(!chosen);
    else onOpen?.();
  };
  const row = {
    type: "button",
    "aria-current": current || undefined,
    disabled: selecting ? !onChosenChange : !onOpen,
    onClick: activate,
    onPointerDown: start,
    onPointerUp: end,
    onPointerCancel: () => { swipeFromRef.current = undefined; },
    onLostPointerCapture: () => { swipeFromRef.current = undefined; },
    className: cn(
      focusRing,
      "relative flex min-w-0 flex-1 touch-pan-y items-start gap-3.5 py-3.25 pl-5 text-left focus-visible:-outline-offset-focus disabled:opacity-50",
      showStarButton ? "pr-1" : "pr-5",
    ),
  } as const;
  const content = (
    <>
      {unread ? <span className="sr-only">Unread</span> : null}
      {selecting ? (
        <span aria-hidden className={cn("mt-2 grid size-6 flex-none place-items-center rounded-box border text-background", chosen ? "border-foreground bg-foreground" : "border-muted-foreground")}>
          {chosen ? <Check className="size-4" /> : null}
        </span>
      ) : null}
      <span
        aria-hidden
        data-avatar-tone={avatar.tone.id}
        className={cn(
          "relative flex size-11 shrink-0 items-center justify-center overflow-hidden rounded-full text-sm font-semibold ring-1 ring-inset",
          showAvatarImage ? "bg-background ring-border/60" : cn(avatar.tone.containerClass, avatar.tone.foregroundClass, avatar.tone.ringClass),
        )}
      >
        {showAvatarImage ? (
          <img
            src={avatarUrl}
            alt=""
            loading="lazy"
            decoding="async"
            referrerPolicy="no-referrer"
            onError={() => setFailedAvatarUrl(avatarUrl)}
            className="size-full rounded-full object-cover"
          />
        ) : (
          initial ?? avatar.initials
        )}
      </span>
      <span className="flex min-w-0 flex-1 flex-col">
        <span className="flex min-h-4.25 items-center gap-1.5 leading-tight">
          <span className={cn("min-w-0 truncate text-base leading-tight", unread ? "font-bold" : "font-medium")}>{sender}</span>
          <span className="flex-1" />
          {starred && !showStarButton ? <Star aria-hidden className="size-3.5 shrink-0 fill-warn text-warn" /> : null}
          {attachment ? <Paperclip aria-hidden className="size-3.5 shrink-0 text-muted-foreground" /> : null}
          <span className="shrink-0 text-xs leading-tight whitespace-nowrap text-muted-foreground">{time}</span>
        </span>
        <span className="mt-0.5 flex min-h-4.25 items-center gap-2 leading-tight">
          <span data-inbox-subject="" className={cn("min-w-0 flex-1 truncate text-subject leading-tight", unread && "font-semibold")}>{subject}</span>
          <span aria-hidden className={cn("size-2 shrink-0 rounded-full", unread && "bg-primary")} />
        </span>
        <span data-screen-withheld="" className="mt-0.5 block min-h-4 truncate text-snippet leading-tight text-muted-foreground">{snippet}</span>
      </span>
      {attachment ? <span className="sr-only">Has attachments</span> : null}
      {starred && !showStarButton ? <span className="sr-only">Starred</span> : null}
    </>
  );
  return (
    <div className="relative touch-pan-y overflow-hidden">
      <span aria-hidden className="absolute inset-0 flex items-center justify-end bg-secondary px-6 text-muted-foreground"><Archive className="size-5.5" /></span>
      <div className={cn("relative flex w-full touch-pan-y items-stretch bg-background", current && "bg-secondary")}>
        {thinOpen && !selecting ? (
          <button {...row} ref={thinOpen.bind} data-screen-label={thinOpen.label} data-screen-value-withheld=""
            data-story='spec/app/inbox/message.md, "Story: Read a message"' data-quint="open"
            data-alpha-suite-control="inbox-message" data-screen-fully-visible="">{content}</button>
        ) : (
          <button {...row} role={selecting ? "checkbox" : undefined} aria-checked={selecting ? chosen : undefined} data-screen-value-withheld="">{content}</button>
        )}
        {showStarButton ? (
          <button
            type="button"
            aria-label={starred ? "Remove star" : "Star"}
            aria-pressed={starred}
            onPointerDown={(event) => event.stopPropagation()}
            onClick={(event) => {
              event.stopPropagation();
              onToggleStar?.();
            }}
            className={cn(
              focusRing,
              "mr-2 grid size-11 shrink-0 place-items-center self-center rounded-full text-muted-foreground transition-colors hover:text-foreground focus-visible:-outline-offset-focus",
              starred && "text-warn hover:text-warn/80",
            )}
          >
            <Star aria-hidden className={cn("size-4.5", starred && "fill-current")} />
          </button>
        ) : null}
      </div>
    </div>
  );
}

// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
import {
  Avatar,
  Banner,
  Button,
  Checkbox,
  cn,
  focusRing,
  Input,
  Label,
  ListGroup,
  ListRow,
  SearchField,
  Sheet,
  SheetContent,
  Spinner,
  Textarea,
} from "@repo/ui";
import type {
  Change,
  Person,
  TelegramChat,
  TelegramForwardResult,
  TelegramMemberRole,
  TelegramMessage,
  TelegramPeerProfile,
  TelegramProfileMember,
  TelegramProfilePhotoUpload,
  TelegramSendMediaKind,
  UpdateMeProfileInput,
} from "@elizaos/plugin-telegram-client";
import { Bell, BellOff, Bookmark, Camera, Copy, FileText, Forward, Image, MessageSquare, Mic, Pin, Square, Trash2, Users, X } from "lucide-react";
import { type ChangeEvent, type ReactNode, useId, useRef, useState } from "react";
import { sized } from "../files/entries.vibe";
import { type TelegramMeProfileOutcome, type TelegramPhotos, telegramMediaLabel } from "./desk.vibe";
import {
  type ActiveVoiceRecorder,
  type PreparedMediaUpload,
  prepareProfilePhotoFile,
  prepareTelegramMediaFile,
  startVoiceNoteRecorder,
} from "./mediaUpload.ts";

export type TelegramProfileTarget = {
  readonly kind: "chat" | "sender";
  readonly peer: string;
  readonly name: string;
  readonly handle?: string | undefined;
  readonly avatarSrc?: string | undefined;
  readonly saved?: boolean | undefined;
  readonly subtitle?: string | undefined;
};

export function cleanHandle(username: string | undefined): string | undefined {
  if (!username) return undefined;
  const clean = username.trim().replace(/^@+/u, "");
  return clean === "" ? undefined : `@${clean}`;
}

function roleLabel(role: TelegramMemberRole): string | undefined {
  if (role === "creator") return "Owner";
  if (role === "admin") return "Admin";
  if (role === "restricted") return "Restricted";
  return undefined;
}

function photoSrcOf(photos: TelegramPhotos, peer: string, revision: string | undefined): string | undefined {
  const entry = photos.get(peer);
  return entry !== undefined && entry.revision === revision ? entry.src : undefined;
}

export function SavedMessagesBadge({ size = "md" }: { size?: "sm" | "md" | "lg" }) {
  const box = size === "lg" ? "size-16" : size === "sm" ? "size-8" : "size-10";
  const icon = size === "lg" ? "size-7" : size === "sm" ? "size-4" : "size-5";
  return (
    <span
      role="img"
      aria-label="Saved Messages"
      className={cn("inline-flex shrink-0 items-center justify-center rounded-full bg-primary text-primary-foreground", box)}
    >
      <Bookmark aria-hidden className={cn(icon, "fill-current")} />
    </span>
  );
}

const SavedBadge = SavedMessagesBadge;

function SheetField({ id, label, hint, children }: { id: string; label: string; hint?: string | undefined; children: ReactNode }) {
  return (
    <div className="flex flex-col gap-1.5">
      <div className="flex items-baseline justify-between gap-2">
        <Label htmlFor={id}>{label}</Label>
        {hint ? <span className="text-xs text-muted-foreground tabular-nums">{hint}</span> : null}
      </div>
      {children}
    </div>
  );
}

function memberCountText(loaded: TelegramPeerProfile | undefined): string | undefined {
  if (loaded?.memberCount === undefined) return undefined;
  if (loaded.kind === "BroadcastChannel") {
    return loaded.memberCount === 1 ? "1 subscriber" : `${loaded.memberCount} subscribers`;
  }
  return loaded.memberCount === 1 ? "1 member" : `${loaded.memberCount} members`;
}

/**
 * Clickable Telegram peer/sender profile bottom sheet showing bio, phone, common groups,
 * and paginated group members with cached avatars and 1-tap DM entry.
 */
export function PeerProfileSheet({
  target,
  loaded,
  loading,
  error,
  photos,
  selfPeer,
  canMessage,
  canToggleMute,
  muted,
  onMessagePeer,
  onCopyHandle,
  onToggleMute,
  onLoadMoreMembers,
  onRetry,
  onClose,
}: {
  target: TelegramProfileTarget | undefined;
  loaded: TelegramPeerProfile | undefined;
  loading: boolean;
  error: string | undefined;
  photos: TelegramPhotos;
  selfPeer: string;
  canMessage: boolean;
  canToggleMute: boolean;
  muted: boolean;
  onMessagePeer: (peer: string, handle?: string) => void;
  onCopyHandle: (handle: string) => void;
  onToggleMute: () => void;
  onLoadMoreMembers: (peer: string, offset: number) => void;
  onRetry: (peer: string) => void;
  onClose: () => void;
}) {
  const active = target !== undefined && loaded?.chat === target.peer ? loaded : undefined;
  const displayName = target?.saved ? "Saved Messages" : (active?.title || target?.name || "Profile");
  const displayHandle = target?.saved ? undefined : (cleanHandle(active?.username) ?? target?.handle);
  const avatarSrc = target === undefined || target.saved
    ? undefined
    : (photoSrcOf(photos, target.peer, active?.photoVersion) ?? target.avatarSrc);
  const countLabel = memberCountText(active);
  const subtitle = target === undefined
    ? undefined
    : [target.subtitle, countLabel].filter(Boolean).join(" · ") || undefined;
  const members = active?.members ?? [];
  const isGroup = active?.kind === "GroupChat" || active?.kind === "Supergroup";
  const showMembersSection = isGroup || members.length > 0 || active?.canViewMembers === false;
  const hasInfoCard = Boolean(active?.about || active?.phone || (active?.commonChatsCount !== undefined && active.commonChatsCount > 0));

  return (
    <Sheet open={target !== undefined} onOpenChange={(open) => { if (!open) onClose(); }}>
      <SheetContent title={displayName} closeLabel="Close profile" className="bottom-0">
        {target === undefined ? null : (
          <div data-alpha-telegram-profile-sheet="" className="flex flex-col gap-4 pb-2">
            <div className="flex flex-col items-center gap-2.5 text-center">
              {target.saved ? (
                <SavedBadge size="lg" />
              ) : (
                <Avatar size="lg" name={displayName} src={avatarSrc} />
              )}
              <div className="flex flex-col items-center gap-0.5">
                {displayHandle ? <p className="text-sm font-medium text-primary">{displayHandle}</p> : null}
                {subtitle ? <p className="text-xs text-muted-foreground">{subtitle}</p> : null}
              </div>
              <div className="flex w-full flex-wrap justify-center gap-2 pt-0.5">
                {canMessage ? (
                  <Button
                    onClick={() => {
                      onClose();
                      onMessagePeer(target.peer, displayHandle);
                    }}
                  >
                    <MessageSquare aria-hidden />
                    Message
                  </Button>
                ) : null}
                {displayHandle ? (
                  <Button variant="secondary" onClick={() => onCopyHandle(displayHandle)}>
                    <Copy aria-hidden />
                    Copy {displayHandle}
                  </Button>
                ) : null}
                {target.kind === "chat" && canToggleMute ? (
                  <Button variant="secondary" onClick={onToggleMute}>
                    {muted ? <Bell aria-hidden /> : <BellOff aria-hidden />}
                    {muted ? "Unmute notifications" : "Mute notifications"}
                  </Button>
                ) : null}
              </div>
            </div>

            {loading && active === undefined ? (
              <div className="flex justify-center py-3">
                <Spinner size="sm" label="Loading profile details" />
              </div>
            ) : null}

            {error ? (
              <Banner
                variant="warn"
                action={<Button size="sm" variant="outline" onClick={() => onRetry(target.peer)}>Retry</Button>}
              >
                {error}
              </Banner>
            ) : null}

            {hasInfoCard ? (
              <div className="flex flex-col gap-2.5 rounded-xl bg-secondary/60 px-3.5 py-3 text-left">
                {active?.about ? (
                  <div className="flex flex-col gap-0.5">
                    <span className="text-xs font-medium text-muted-foreground">Bio</span>
                    <p className="text-sm leading-snug wrap-anywhere whitespace-pre-line text-foreground">{active.about}</p>
                  </div>
                ) : null}
                {active?.phone ? (
                  <div className="flex flex-col gap-0.5">
                    <span className="text-xs font-medium text-muted-foreground">Phone</span>
                    <p className="text-sm text-foreground tabular-nums">{active.phone}</p>
                  </div>
                ) : null}
                {active?.commonChatsCount !== undefined && active.commonChatsCount > 0 ? (
                  <div className="flex items-center gap-1.5 text-xs text-muted-foreground">
                    <Users aria-hidden className="size-3.5 shrink-0" />
                    <span>{active.commonChatsCount === 1 ? "1 group in common" : `${active.commonChatsCount} groups in common`}</span>
                  </div>
                ) : null}
              </div>
            ) : null}

            {showMembersSection ? (
              <div className="flex flex-col gap-2 text-left">
                <div className="flex items-center justify-between px-1">
                  <span className="text-xs font-semibold tracking-caps text-muted-foreground uppercase">
                    {active?.memberCount !== undefined ? `Members (${active.memberCount})` : "Members"}
                  </span>
                </div>
                {active?.canViewMembers === false ? (
                  <p className="rounded-xl bg-secondary/50 px-3.5 py-2.5 text-xs text-muted-foreground">
                    Member list isn&apos;t visible for this chat.
                  </p>
                ) : members.length > 0 ? (
                  <div className="flex flex-col gap-2">
                    <div className="max-h-60 overflow-y-auto overscroll-contain">
                      <ListGroup aria-label="Group members">
                        {members.map((member: TelegramProfileMember) => {
                          const handle = cleanHandle(member.username);
                          const badge = roleLabel(member.role);
                          const isSelf = member.id === selfPeer;
                          const canOpenDm = !isSelf && member.id.startsWith("user:");
                          return (
                            <ListRow
                              key={member.id}
                              leading={<Avatar size="sm" name={member.name} src={photoSrcOf(photos, member.id, member.photoVersion)} aria-hidden />}
                              title={isSelf ? `${member.name} (you)` : member.name}
                              detail={handle}
                              trailing={badge ? (
                                <span className="rounded-full bg-secondary px-2 py-0.5 text-xs font-medium text-muted-foreground">{badge}</span>
                              ) : undefined}
                              onClick={canOpenDm ? () => {
                                onClose();
                                onMessagePeer(member.id, handle);
                              } : undefined}
                            />
                          );
                        })}
                      </ListGroup>
                    </div>
                    {active?.nextMembersOffset !== undefined ? (
                      <div className="flex justify-center">
                        <Button
                          size="sm"
                          variant="secondary"
                          loading={loading}
                          onClick={() => onLoadMoreMembers(target.peer, active.nextMembersOffset!)}
                        >
                          Load more members
                        </Button>
                      </div>
                    ) : null}
                  </div>
                ) : !loading ? (
                  <p className="px-1 text-xs text-muted-foreground">No members listed.</p>
                ) : null}
              </div>
            ) : null}
          </div>
        )}
      </SheetContent>
    </Sheet>
  );
}

/**
 * Edit Own Telegram Profile & PFP bottom sheet (`POST /api/telegram/account/me/profile`).
 */
export function EditOwnProfileSheet({
  open,
  owner,
  avatarSrc,
  meAbout,
  onSave,
  onClose,
}: {
  open: boolean;
  owner: Person | undefined;
  avatarSrc: string | undefined;
  meAbout: string | undefined;
  onSave: (input: UpdateMeProfileInput) => Promise<TelegramMeProfileOutcome>;
  onClose: () => void;
}) {
  const [firstNameDraft, setFirstNameDraft] = useState<string | undefined>(undefined);
  const [lastNameDraft, setLastNameDraft] = useState<string | undefined>(undefined);
  const [aboutDraft, setAboutDraft] = useState<string | undefined>(undefined);
  const [stagedPhoto, setStagedPhoto] = useState<{ readonly upload: TelegramProfilePhotoUpload; readonly previewSrc: string } | undefined>(undefined);
  const [clearPhoto, setClearPhoto] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | undefined>(undefined);
  const fileInputRef = useRef<HTMLInputElement>(null);

  const reset = () => {
    setFirstNameDraft(undefined);
    setLastNameDraft(undefined);
    setAboutDraft(undefined);
    setStagedPhoto(undefined);
    setClearPhoto(false);
    setSaving(false);
    setError(undefined);
  };

  const firstName = firstNameDraft ?? owner?.firstName ?? "";
  const lastName = lastNameDraft ?? owner?.lastName ?? "";
  const about = aboutDraft ?? meAbout ?? "";
  const displayName = [firstName.trim(), lastName.trim()].filter(Boolean).join(" ") || owner?.username || "Telegram account";
  const previewSrc = stagedPhoto?.previewSrc ?? (clearPhoto ? undefined : avatarSrc);
  const hasPhotoToClear = !clearPhoto && (stagedPhoto !== undefined || avatarSrc !== undefined || owner?.photoVersion !== undefined);

  const trimmedFirst = firstName.trim();
  const trimmedLast = lastName.trim();
  const changed = trimmedFirst !== (owner?.firstName ?? "")
    || trimmedLast !== (owner?.lastName ?? "")
    || (aboutDraft !== undefined && aboutDraft !== (meAbout ?? ""))
    || stagedPhoto !== undefined
    || clearPhoto;

  const handleFileChange = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file) return;
    setError(undefined);
    const prepared = await prepareProfilePhotoFile(file);
    if (!prepared.ok) {
      setError(prepared.error);
      return;
    }
    setStagedPhoto(prepared.value);
    setClearPhoto(false);
  };

  const handleSubmit = async () => {
    if (saving || trimmedFirst === "" || !changed) return;
    setSaving(true);
    setError(undefined);
    const payload: UpdateMeProfileInput = {
      ...(trimmedFirst !== (owner?.firstName ?? "") ? { firstName: trimmedFirst } : {}),
      ...(trimmedLast !== (owner?.lastName ?? "") ? { lastName: trimmedLast } : {}),
      ...(aboutDraft !== undefined && aboutDraft !== (meAbout ?? "") ? { about: aboutDraft } : {}),
      ...(stagedPhoto !== undefined ? { photo: stagedPhoto.upload } : {}),
      ...(clearPhoto && stagedPhoto === undefined ? { clearPhoto: true } : {}),
    };
    const outcome = await onSave(payload);
    if (!outcome.ok) {
      setSaving(false);
      setError(outcome.message);
      return;
    }
    reset();
    onClose();
  };

  return (
    <Sheet
      open={open}
      onOpenChange={(next) => {
        if (!next) {
          reset();
          onClose();
        }
      }}
    >
      <SheetContent
        title="Edit profile"
        closeLabel="Close edit profile"
        className="bottom-0"
        actions={(
          <Button
            variant="primary"
            loading={saving}
            disabled={saving || trimmedFirst === "" || !changed}
            onClick={() => void handleSubmit()}
          >
            Save profile
          </Button>
        )}
      >
        <div data-alpha-telegram-me-profile="" className="flex flex-col gap-4 pb-1">
          <div className="flex flex-col items-center gap-2.5">
            <Avatar size="lg" name={displayName} src={previewSrc} />
            <Input
              ref={fileInputRef}
              type="file"
              hidden
              aria-label="Choose profile photo"
              accept="image/jpeg,image/png,image/webp"
              className="hidden"
              onChange={(event) => void handleFileChange(event)}
            />
            <div className="flex flex-wrap justify-center gap-2">
              <Button
                size="sm"
                variant="secondary"
                disabled={saving}
                onClick={() => fileInputRef.current?.click()}
              >
                <Camera aria-hidden />
                Change photo
              </Button>
              {hasPhotoToClear ? (
                <Button
                  size="sm"
                  variant="ghost"
                  disabled={saving}
                  onClick={() => {
                    setStagedPhoto(undefined);
                    setClearPhoto(true);
                    setError(undefined);
                  }}
                >
                  <Trash2 aria-hidden />
                  Remove photo
                </Button>
              ) : null}
            </div>
          </div>

          {error ? <Banner variant="destructive">{error}</Banner> : null}

          <div className="flex flex-col gap-3">
            <SheetField id="telegram-me-first-name" label="First name">
              <Input
                id="telegram-me-first-name"
                aria-label="First name"
                maxLength={64}
                disabled={saving}
                value={firstName}
                onChange={(event) => setFirstNameDraft(event.target.value)}
              />
            </SheetField>
            <SheetField id="telegram-me-last-name" label="Last name">
              <Input
                id="telegram-me-last-name"
                aria-label="Last name"
                maxLength={64}
                placeholder="Optional"
                disabled={saving}
                value={lastName}
                onChange={(event) => setLastNameDraft(event.target.value)}
              />
            </SheetField>
            <SheetField id="telegram-me-about" label="Bio" hint={`${about.length}/140`}>
              <Textarea
                id="telegram-me-about"
                aria-label="Bio"
                rows={3}
                maxLength={140}
                placeholder="A few words about you"
                disabled={saving}
                value={about}
                onChange={(event) => setAboutDraft(event.target.value)}
              />
            </SheetField>
          </div>
        </div>
      </SheetContent>
    </Sheet>
  );
}

/**
 * Forward Message bottom sheet with searchable chat picker and optional Hide sender toggle.
 */
export function ForwardMessageSheet({
  message,
  senderName,
  chats,
  photos,
  selfUserId,
  onForward,
  onClose,
}: {
  message: TelegramMessage | undefined;
  senderName: string;
  chats: readonly TelegramChat[];
  photos: TelegramPhotos;
  selfUserId: number | undefined;
  onForward: (targetChat: TelegramChat, dropAuthor: boolean) => Promise<TelegramForwardResult>;
  onClose: () => void;
}) {
  const [query, setQuery] = useState("");
  const [dropAuthor, setDropAuthor] = useState(false);
  const [sendingTo, setSendingTo] = useState<string | undefined>(undefined);
  const [error, setError] = useState<string | undefined>(undefined);
  const dropAuthorId = useId();

  const reset = () => {
    setQuery("");
    setDropAuthor(false);
    setSendingTo(undefined);
    setError(undefined);
  };

  const titleFor = (chat: TelegramChat) =>
    selfUserId !== undefined && selfUserId > 0 && chat.chat === `user:${selfUserId}` ? "Saved Messages" : chat.title;

  const trimmed = query.trim().toLowerCase();
  const destinations = chats.filter((one) => {
    if (!one.canPost) return false;
    if (trimmed === "") return true;
    return titleFor(one).toLowerCase().includes(trimmed) || (one.username?.toLowerCase().includes(trimmed) ?? false);
  });

  const excerpt = message?.text || (message?.media === undefined ? "Message" : telegramMediaLabel(message.media));

  const sendTo = async (target: TelegramChat) => {
    if (sendingTo !== undefined) return;
    setSendingTo(target.chat);
    setError(undefined);
    const result = await onForward(target, dropAuthor);
    if (result.outcome === "delivered") {
      reset();
      onClose();
      return;
    }
    setSendingTo(undefined);
    setError(result.outcome === "unknown"
      ? "Telegram didn't confirm forwarding. Check the destination chat."
      : (result.reason || "Couldn't forward this message."));
  };

  return (
    <Sheet
      open={message !== undefined}
      onOpenChange={(next) => {
        if (!next) {
          reset();
          onClose();
        }
      }}
    >
      <SheetContent title="Forward message" closeLabel="Close forward picker" className="bottom-0">
        {message === undefined ? null : (
          <div data-alpha-telegram-forward-sheet="" className="flex flex-col gap-3 pb-1">
            <div className="flex flex-col gap-0.5 rounded-xl border-l-2 border-primary bg-secondary/70 px-3 py-2 text-left">
              <span className="truncate text-xs font-semibold text-foreground">{senderName}</span>
              <span className="line-clamp-2 text-xs text-muted-foreground">{excerpt}</span>
            </div>

            <div className="flex items-center gap-2 px-1">
              <Checkbox
                id={dropAuthorId}
                aria-label="Hide sender name"
                checked={dropAuthor}
                disabled={sendingTo !== undefined}
                onCheckedChange={(checked) => setDropAuthor(checked === true)}
              />
              <Label htmlFor={dropAuthorId} className="text-sm font-normal text-foreground">
                Hide sender name
              </Label>
            </div>

            <SearchField
              aria-label="Search chats to forward to"
              placeholder="Search chats"
              clearLabel="Clear forward search"
              value={query}
              onValueChange={setQuery}
            />

            {error ? <Banner variant="destructive">{error}</Banner> : null}

            {destinations.length === 0 ? (
              <p className="py-4 text-center text-sm text-muted-foreground">No chats available</p>
            ) : (
              <div className="max-h-72 overflow-y-auto overscroll-contain">
                <ListGroup aria-label="Forward destinations">
                  {destinations.map((target) => {
                    const saved = selfUserId !== undefined && selfUserId > 0 && target.chat === `user:${selfUserId}`;
                    const label = titleFor(target);
                    const busy = sendingTo === target.chat;
                    return (
                      <ListRow
                        key={target.chat}
                        leading={saved ? <SavedBadge size="sm" /> : <Avatar size="sm" name={label} src={photoSrcOf(photos, target.chat, target.photoVersion)} aria-hidden />}
                        title={label}
                        detail={saved ? "Saved messages" : cleanHandle(target.username)}
                        trailing={busy ? <Spinner size="sm" label={`Forwarding to ${label}`} /> : <Forward aria-hidden className="size-4 text-muted-foreground" />}
                        onClick={sendingTo === undefined ? () => void sendTo(target) : undefined}
                      />
                    );
                  })}
                </ListGroup>
              </div>
            )}
          </div>
        )}
      </SheetContent>
    </Sheet>
  );
}

/**
 * Compact single-line pinned message banner directly below the chat header.
 */
export function PinnedMessageBanner({
  excerpt,
  busy,
  onJump,
  onUnpin,
}: {
  excerpt: string;
  busy: boolean;
  onJump: () => void;
  onUnpin: () => void;
}) {
  return (
    <div
      data-alpha-telegram-pinned-banner=""
      className="mx-auto flex min-h-11 w-full max-w-(--breakpoint-md) shrink-0 items-center gap-2 border-b border-border/60 bg-secondary/50 px-3 py-1.5"
    >
      <span aria-hidden className="h-7 w-0.5 shrink-0 rounded-full bg-primary" />
      <button
        type="button"
        onClick={onJump}
        className={cn(
          focusRing,
          "flex min-w-0 flex-1 items-center gap-2 rounded-lg py-0.5 text-left transition-colors duration-fast ease-standard hover:bg-accent/40",
        )}
      >
        <Pin aria-hidden className="size-3.5 shrink-0 text-primary" />
        <span className="flex min-w-0 flex-1 flex-col">
          <span className="text-2xs leading-tight font-semibold text-primary">Pinned message</span>
          <span className="truncate text-xs leading-snug text-foreground">{excerpt}</span>
        </span>
      </button>
      <Button
        variant="ghost"
        size="icon"
        aria-label="Unpin message"
        disabled={busy}
        className="size-8 shrink-0 rounded-full text-muted-foreground hover:text-foreground"
        onClick={onUnpin}
      >
        <X aria-hidden className="size-4" />
      </Button>
    </div>
  );
}

/**
 * Compact Photo / File / Voice Note attachment sheet wired to `POST /api/telegram/account/send-media`.
 */
export function AttachMediaSheet({
  open,
  chatTitle,
  replySender,
  replyExcerpt,
  onSend,
  onClose,
}: {
  open: boolean;
  chatTitle: string;
  replySender?: string | undefined;
  replyExcerpt?: string | undefined;
  onSend: (upload: PreparedMediaUpload, caption: string) => Promise<Change>;
  onClose: () => void;
}) {
  const [staged, setStaged] = useState<PreparedMediaUpload | undefined>(undefined);
  const [caption, setCaption] = useState("");
  const [sending, setSending] = useState(false);
  const [recording, setRecording] = useState(false);
  const [error, setError] = useState<string | undefined>(undefined);
  const photoInputRef = useRef<HTMLInputElement>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const voiceInputRef = useRef<HTMLInputElement>(null);
  const recorderRef = useRef<ActiveVoiceRecorder | undefined>(undefined);

  const reset = () => {
    recorderRef.current?.cancel();
    recorderRef.current = undefined;
    setRecording(false);
    setStaged(undefined);
    setCaption("");
    setSending(false);
    setError(undefined);
  };

  const pickFile = async (event: ChangeEvent<HTMLInputElement>, kind: TelegramSendMediaKind) => {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file) return;
    setError(undefined);
    const prepared = await prepareTelegramMediaFile(file, kind);
    if (!prepared.ok) {
      setError(prepared.error);
      return;
    }
    setStaged(prepared.value);
  };

  const toggleRecording = async () => {
    if (sending) return;
    setError(undefined);
    if (recording && recorderRef.current !== undefined) {
      const current = recorderRef.current;
      recorderRef.current = undefined;
      setRecording(false);
      const recorded = await current.stop();
      if (!recorded.ok) {
        setError(recorded.error);
        return;
      }
      setStaged(recorded.value);
      return;
    }
    const started = await startVoiceNoteRecorder();
    if (!started.ok) {
      setError(started.error);
      return;
    }
    recorderRef.current = started.value;
    setRecording(true);
  };

  const submit = async () => {
    if (staged === undefined || sending) return;
    setSending(true);
    setError(undefined);
    const result = await onSend(staged, caption.trim());
    if (result.outcome === "delivered") {
      reset();
      onClose();
      return;
    }
    setSending(false);
    setError(result.outcome === "unknown"
      ? "Telegram didn't confirm sending this attachment. Check the chat before trying again."
      : (result.reason || "Couldn't send attachment."));
  };

  const tileClass = cn(
    focusRing,
    "flex min-h-20 flex-1 flex-col items-center justify-center gap-1.5 rounded-xl border border-border/70 bg-secondary/60 px-2 py-3 text-sm font-medium text-foreground transition-colors duration-fast ease-standard hover:bg-accent active:bg-accent disabled:pointer-events-none disabled:opacity-50",
  );

  return (
    <Sheet
      open={open}
      onOpenChange={(next) => {
        if (!next) {
          reset();
          onClose();
        }
      }}
    >
      <SheetContent
        title={`Send to ${chatTitle}`}
        closeLabel="Close attachments"
        className="bottom-0"
        actions={staged === undefined ? undefined : (
          <Button variant="primary" loading={sending} disabled={sending} onClick={() => void submit()}>
            {staged.kind === "photo" ? "Send photo" : staged.kind === "voice" ? "Send voice note" : "Send file"}
          </Button>
        )}
      >
        <div data-alpha-telegram-attach-sheet="" className="flex flex-col gap-3 pb-1">
          <Input
            ref={photoInputRef}
            type="file"
            hidden
            aria-label="Choose photo"
            accept="image/jpeg,image/png,image/webp"
            className="hidden"
            onChange={(event) => void pickFile(event, "photo")}
          />
          <Input
            ref={fileInputRef}
            type="file"
            hidden
            aria-label="Choose file"
            accept=".pdf,.txt,.csv,.json,image/jpeg,image/png,image/webp,image/gif,audio/ogg,audio/mpeg,audio/mp4,audio/webm"
            className="hidden"
            onChange={(event) => void pickFile(event, "file")}
          />
          <Input
            ref={voiceInputRef}
            type="file"
            hidden
            aria-label="Choose voice note file"
            accept="audio/ogg,audio/opus,audio/mpeg,audio/mp4,audio/webm"
            className="hidden"
            onChange={(event) => void pickFile(event, "voice")}
          />

          {replySender ? (
            <div className="flex flex-col gap-0.5 rounded-xl border-l-2 border-primary bg-secondary/60 px-3 py-1.5 text-left">
              <span className="truncate text-xs font-semibold text-foreground">Replying to {replySender}</span>
              {replyExcerpt ? <span className="truncate text-xs text-muted-foreground">{replyExcerpt}</span> : null}
            </div>
          ) : null}

          {error ? <Banner variant="destructive">{error}</Banner> : null}

          {staged === undefined ? (
            <div className="flex flex-col gap-3">
              <div className="flex items-stretch gap-2">
                <button type="button" disabled={recording} onClick={() => photoInputRef.current?.click()} className={tileClass}>
                  <Image aria-hidden className="size-5 text-primary" />
                  <span>Photo</span>
                </button>
                <button type="button" disabled={recording} onClick={() => fileInputRef.current?.click()} className={tileClass}>
                  <FileText aria-hidden className="size-5 text-primary" />
                  <span>File</span>
                </button>
                <button
                  type="button"
                  onClick={() => void toggleRecording()}
                  className={cn(tileClass, recording && "border-destructive/60 bg-destructive/10 text-destructive")}
                >
                  {recording ? <Square aria-hidden className="size-5 fill-current" /> : <Mic aria-hidden className="size-5 text-primary" />}
                  <span>{recording ? "Stop" : "Voice note"}</span>
                </button>
              </div>
              <div className="flex items-center justify-between px-1 text-xs text-muted-foreground">
                <span>Max 4 MB per attachment</span>
                <button
                  type="button"
                  disabled={recording}
                  onClick={() => voiceInputRef.current?.click()}
                  className={cn(focusRing, "rounded-sm font-medium text-primary hover:underline disabled:opacity-50")}
                >
                  Choose audio file
                </button>
              </div>
            </div>
          ) : (
            <div className="flex flex-col gap-3">
              <div className="flex items-center gap-3 rounded-xl border border-border/70 bg-secondary/50 p-2.5">
                {staged.previewSrc ? (
                  <img src={staged.previewSrc} alt={staged.fileName} className="size-14 shrink-0 rounded-lg object-cover" />
                ) : (
                  <span className="flex size-12 shrink-0 items-center justify-center rounded-lg bg-background">
                    {staged.kind === "voice" ? <Mic aria-hidden className="size-5 text-primary" /> : <FileText aria-hidden className="size-5 text-primary" />}
                  </span>
                )}
                <div className="flex min-w-0 flex-1 flex-col">
                  <span className="truncate text-sm font-medium text-foreground">{staged.fileName}</span>
                  <span className="truncate text-xs text-muted-foreground">
                    {[sized(staged.size), staged.mime, staged.duration !== undefined ? `${staged.duration}s` : undefined].filter(Boolean).join(" · ")}
                  </span>
                </div>
                <Button
                  variant="ghost"
                  size="sm"
                  disabled={sending}
                  onClick={() => {
                    setStaged(undefined);
                    setError(undefined);
                  }}
                >
                  Change
                </Button>
              </div>
              <SheetField id="telegram-media-caption" label="Caption" hint={`${caption.length}/1024`}>
                <Input
                  id="telegram-media-caption"
                  aria-label="Caption"
                  maxLength={1024}
                  placeholder="Add a caption (optional)"
                  disabled={sending}
                  value={caption}
                  onChange={(event) => setCaption(event.target.value)}
                />
              </SheetField>
            </div>
          )}
        </div>
      </SheetContent>
    </Sheet>
  );
}

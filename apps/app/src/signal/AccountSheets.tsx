// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"
import type {
  SignalAccountProfile,
  SignalChat,
  SignalMessage,
} from "@elizaos/plugin-signal-client";
import type { Effect } from "effect";
import {
  Avatar,
  Banner,
  Button,
  Input,
  Label,
  ListGroup,
  ListRow,
  SearchField,
  Sheet,
  SheetContent,
  Switch,
} from "@repo/ui";
import { Pencil, Upload } from "lucide-react";
import { useRef, useState } from "react";
import { reencodeImage } from "../assistant/image-encode.ts";
import { SIGNAL_MAX_ATTACHMENT_BYTES, safeLabel, signalAvatarSrc } from "./helpers.ts";
import type { SignalDesk } from "./desk.vibe";

/** The longest base64 payload whose data URL fits the 262,144 characters the agent accepts as a profile photo. */
const AVATAR_BASE64_CAP = 262_144 - "data:image/jpeg;base64,".length;

type RunDeskResult = <A>(work: (desk: SignalDesk.Shape) => Effect.Effect<A, never, never>) => Promise<A>;

function useSheetSave(runDeskResult: RunDeskResult, onClose: () => void) {
  const [saving, setSaving] = useState(false);
  const save = <A,>(work: (desk: SignalDesk.Shape) => Effect.Effect<A | undefined, never, never>) => {
    if (saving) return;
    setSaving(true);
    void runDeskResult(work).then((updated) => {
      setSaving(false);
      if (updated !== undefined) onClose();
    });
  };
  return { saving, resetSaving: () => setSaving(false), save };
}

/** Searchable sheet to forward a Signal message to another accepted conversation. */
export function ForwardMessageSheet({
  open,
  message,
  fromChat,
  chats,
  chatThumbnails = {},
  onOpenChange,
  onForward,
}: {
  readonly open: boolean;
  readonly message: SignalMessage | undefined;
  readonly fromChat: string;
  readonly chats: readonly SignalChat[];
  readonly chatThumbnails?: Readonly<Record<string, string>>;
  readonly onOpenChange: (open: boolean) => void;
  readonly onForward: (toChat: string) => void;
}) {
  const [query, setQuery] = useState("");
  const needle = query.trim().toLowerCase();
  const targets = chats.filter((chat) =>
    chat.requestState === "Accepted"
    && !chat.blocked
    && (needle === "" || chat.title.toLowerCase().includes(needle) || (chat.phone?.toLowerCase().includes(needle) ?? false)),
  );

  return (
    <Sheet
      open={open && message !== undefined}
      onOpenChange={(next) => {
        if (!next) setQuery("");
        onOpenChange(next);
      }}
    >
      <SheetContent
        title="Forward to"
        closeLabel="Close forward"
        data-signal-forward-sheet=""
      >
        <div className="flex flex-col gap-3">
          {message !== undefined && message.text !== "" ? (
            <p className="line-clamp-2 rounded-tile bg-secondary px-3 py-2 text-sm text-secondary-foreground">
              {message.text}
            </p>
          ) : null}
          <SearchField
            aria-label="Search chats to forward"
            placeholder="Search chats"
            clearLabel="Clear forward search"
            value={query}
            onValueChange={setQuery}
          />
          {targets.length === 0 ? (
            <p className="px-2 py-4 text-center text-sm text-muted-foreground">No matching chats</p>
          ) : (
            <ListGroup aria-label="Forward destinations">
              {targets.map((chat) => {
                const chatLabel = safeLabel(chat);
                return (
                  <ListRow
                    key={chat.chat}
                    title={chat.chat === fromChat ? `${chatLabel} (Current)` : chatLabel}
                    detail={chat.phone}
                    leading={chat.kind === "NoteToSelf" ? (
                      <span className="flex size-8 shrink-0 items-center justify-center rounded-full bg-alpha text-alpha-foreground">
                        <Pencil aria-hidden className="size-3.5" />
                      </span>
                    ) : (
                      <Avatar name={chatLabel} src={signalAvatarSrc(chatThumbnails[chat.chat])} size="sm" />
                    )}
                    onClick={() => {
                      setQuery("");
                      onOpenChange(false);
                      onForward(chat.chat);
                    }}
                  />
                );
              })}
            </ListGroup>
          )}
        </div>
      </SheetContent>
    </Sheet>
  );
}

/** Sheet for editing the owner's Signal profile (display name, about, username, and avatar). */
export function ProfileEditSheet({
  open,
  profile,
  actionError,
  onOpenChange,
  runDeskResult,
}: {
  readonly open: boolean;
  readonly profile: SignalAccountProfile | undefined;
  readonly actionError: string | undefined;
  readonly onOpenChange: (open: boolean) => void;
  readonly runDeskResult: RunDeskResult;
}) {
  const [wasOpen, setWasOpen] = useState(open);
  const [displayName, setDisplayName] = useState(profile?.displayName ?? "");
  const [about, setAbout] = useState(profile?.about ?? "");
  const [username, setUsername] = useState(profile?.username ?? "");
  const [avatar, setAvatar] = useState<string | undefined>(profile?.avatar);
  const { saving, resetSaving, save } = useSheetSave(runDeskResult, () => onOpenChange(false));
  const [localError, setLocalError] = useState<string | undefined>(undefined);
  const avatarInputRef = useRef<HTMLInputElement | null>(null);

  if (open !== wasOpen) {
    setWasOpen(open);
    if (open) {
      setDisplayName(profile?.displayName ?? "");
      setAbout(profile?.about ?? "");
      setUsername(profile?.username ?? "");
      setAvatar(profile?.avatar);
      resetSaving();
      setLocalError(undefined);
    }
  }

  const handleAvatarPick = (file: File | undefined) => {
    if (file === undefined) return;
    if (file.size > SIGNAL_MAX_ATTACHMENT_BYTES) {
      setLocalError("Photo is too large (max 4 MB).");
      return;
    }
    setLocalError(undefined);
    const unreadable = () => {
      setLocalError("Couldn't read that photo.");
    };
    const fits = Math.ceil(file.size / 3) * 4 <= AVATAR_BASE64_CAP;
    void (fits ? Promise.resolve(file) : reencodeImage(file, [1024, 640, 320], [85, 72, 60], AVATAR_BASE64_CAP)).then((photo) => {
      if (photo === undefined) {
        unreadable();
        return;
      }
      const reader = new FileReader();
      reader.onerror = unreadable;
      reader.onload = () => {
        const result = typeof reader.result === "string" ? reader.result : "";
        if (result !== "") setAvatar(result);
      };
      reader.readAsDataURL(photo);
    }, unreadable);
  };

  const submit = () => {
    const trimmedName = displayName.trim();
    if (trimmedName === "") {
      setLocalError("Enter a display name.");
      return;
    }
    const cleanUsername = username.trim().replace(/^@+/u, "");
    setLocalError(undefined);
    save((desk) => desk.updateProfile({
      displayName: trimmedName,
      about: about.trim(),
      username: cleanUsername,
      ...(avatar !== undefined ? { avatar } : {}),
    }));
  };

  const error = localError ?? actionError;

  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent
        title="Profile"
        closeLabel="Close profile"
        data-signal-profile-sheet=""
        actions={(
          <Button variant="primary" data-consequence="outward" loading={saving} disabled={saving || displayName.trim() === ""} onClick={submit}>
            Save
          </Button>
        )}
      >
        <div className="flex flex-col gap-4">
          {error ? <Banner variant="destructive">{error}</Banner> : null}
          <div className="flex flex-col items-center gap-2.5">
            <Avatar name={displayName || profile?.displayName || "Signal"} src={avatar} size="lg" />
            <div className="flex items-center gap-2">
              <Button
                variant="secondary"
                size="sm"
                className="min-h-11 gap-1.5"
                onClick={() => avatarInputRef.current?.click()}
              >
                <Upload aria-hidden className="size-4" />
                Change photo
              </Button>
              {avatar ? (
                <Button variant="ghost" size="sm" className="min-h-11" onClick={() => setAvatar("")}>
                  Remove
                </Button>
              ) : null}
            </div>
            <Input
              ref={avatarInputRef}
              type="file"
              hidden
              className="hidden"
              accept="image/jpeg,image/png,image/webp"
              aria-label="Profile photo"
              onChange={(event) => {
                handleAvatarPick(event.target.files?.[0]);
                event.target.value = "";
              }}
            />
          </div>

          <div className="flex flex-col gap-1.5">
            <Label htmlFor="signal-profile-name">Display name</Label>
            <Input
              id="signal-profile-name"
              aria-label="Display name"
              placeholder="Your name"
              value={displayName}
              onChange={(event) => {
                setLocalError(undefined);
                setDisplayName(event.target.value);
              }}
            />
          </div>

          <div className="flex flex-col gap-1.5">
            <Label htmlFor="signal-profile-about">About</Label>
            <Input
              id="signal-profile-about"
              aria-label="About"
              placeholder="Write a short bio"
              value={about}
              onChange={(event) => setAbout(event.target.value)}
            />
          </div>

          <div className="flex flex-col gap-1.5">
            <Label htmlFor="signal-profile-username">Username</Label>
            <Input
              id="signal-profile-username"
              aria-label="Signal username"
              placeholder="name.01"
              className="font-mono"
              value={username}
              onChange={(event) => setUsername(event.target.value)}
            />
          </div>
        </div>
      </SheetContent>
    </Sheet>
  );
}

/** Sensitive sheet to change the Signal PIN and toggle Registration Lock. */
export function PinLockSheet({
  open,
  regLock,
  pinSet,
  actionError,
  onOpenChange,
  runDeskResult,
}: {
  readonly open: boolean;
  readonly regLock: boolean;
  readonly pinSet: boolean;
  readonly actionError: string | undefined;
  readonly onOpenChange: (open: boolean) => void;
  readonly runDeskResult: RunDeskResult;
}) {
  const [wasOpen, setWasOpen] = useState(open);
  const [currentPin, setCurrentPin] = useState("");
  const [newPin, setNewPin] = useState("");
  const [nextRegLock, setNextRegLock] = useState(regLock);
  const { saving, resetSaving, save } = useSheetSave(runDeskResult, () => onOpenChange(false));
  const [localError, setLocalError] = useState<string | undefined>(undefined);

  if (open !== wasOpen) {
    setWasOpen(open);
    if (open) {
      setCurrentPin("");
      setNewPin("");
      setNextRegLock(regLock);
      resetSaving();
      setLocalError(undefined);
    }
  }

  const trimmedNewPin = newPin.trim();
  const changed = trimmedNewPin !== "" || nextRegLock !== regLock;

  const submit = () => {
    if (trimmedNewPin !== "" && trimmedNewPin.length < 4) {
      setLocalError("Enter a Signal PIN with at least 4 characters.");
      return;
    }
    setLocalError(undefined);
    const trimmedCurrent = currentPin.trim();
    save((desk) => desk.updatePin({
      ...(trimmedNewPin !== "" ? { pin: trimmedNewPin } : {}),
      ...(trimmedCurrent !== "" ? { currentPin: trimmedCurrent } : {}),
      regLock: nextRegLock,
    }));
  };

  const error = localError ?? actionError;

  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent
        title="Signal PIN"
        closeLabel="Close Signal PIN"
        data-alpha-sensitive="true"
        data-signal-pin-sheet=""
        actions={(
          <Button variant="primary" loading={saving} disabled={saving || !changed} onClick={submit}>
            Save
          </Button>
        )}
      >
        <div className="flex flex-col gap-4">
          {error ? <Banner variant="destructive">{error}</Banner> : null}

          {pinSet ? (
            <div className="flex flex-col gap-1.5">
              <Label htmlFor="signal-current-pin">Current PIN</Label>
              <Input
                id="signal-current-pin"
                aria-label="Current Signal PIN"
                type="password"
                placeholder="Optional"
                className="font-mono"
                value={currentPin}
                onChange={(event) => {
                  setLocalError(undefined);
                  setCurrentPin(event.target.value);
                }}
              />
            </div>
          ) : null}

          <div className="flex flex-col gap-1.5">
            <Label htmlFor="signal-new-pin">{pinSet ? "New Signal PIN" : "Create Signal PIN"}</Label>
            <Input
              id="signal-new-pin"
              aria-label="New Signal PIN"
              type="password"
              placeholder="At least 4 characters"
              className="font-mono"
              value={newPin}
              onChange={(event) => {
                setLocalError(undefined);
                setNewPin(event.target.value);
              }}
            />
          </div>

          <ListGroup>
            <ListRow
              title="Registration Lock"
              detail="Require PIN to re-register this number"
              trailing={(
                <Switch
                  aria-label="Registration Lock"
                  checked={nextRegLock}
                  onCheckedChange={setNextRegLock}
                />
              )}
            />
          </ListGroup>
        </div>
      </SheetContent>
    </Sheet>
  );
}

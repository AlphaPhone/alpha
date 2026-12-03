// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "Story: Sign in to Telegram again now that my agent holds it"
import {
  AppHeader,
  AssistantMessageDraftCard,
  AssistantPhotoPreview,
  Avatar,
  AuthStepFrame,
  Banner,
  Button,
  ChatComposer,
  ChatList,
  type ChatListEntry,
  ChatTimeline,
  type ChatTimelineMessage,
  cn,
  ConfirmDialog,
  type ConversationKind,
  ConversationRow,
  EmptyState,
  Input,
  Label,
  Menu,
  MenuContent,
  MenuItem,
  MenuTrigger,
  Screen,
  SearchField,
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  Sheet,
  SheetContent,
  Skeleton,
  Spinner,
  Tabs,
  TabsList,
  TabsTrigger,
  WalletQr,
  dateFormat,
  focusRing,
} from "@repo/ui";
import { blobOf, decodeBase64 } from "@elizaos/plugin-files-client";
import { ConversationMachine, telegramMediaMaxBytes, type ChatKind, type Person, type Status, type TelegramChat, type TelegramMessage, type TelegramMessageMedia } from "@elizaos/plugin-telegram-client";
import type { ManagedRuntime } from "effect";
import { Archive, Bell, BellOff, Check, ChevronDown, Ellipsis, FileText, Folder, Image, LogOut, MessageSquare, SquarePen } from "lucide-react";
import { type ReactNode, memo, useCallback, useMemo, useState } from "react";
import { telegramShowsChats } from "../../gen/app__telegram.ts";
import { sized } from "../files/entries.vibe";
import { backButton, messagingComposerClearance } from "../messaging/back.tsx";
import { JumpToLatestButton, useChatScroll, useReplyJump } from "../messaging/timeline.tsx";
import { saveBrowserCopy } from "../platform/index.vibe";
import { useStore } from "../runtime/ui.tsx";
import { launcherTop } from "../shell/ui.tsx";
import {
  TelegramDesk,
  type TelegramMedia,
  type TelegramMediaEntry,
  type TelegramPhotos,
  type TelegramShown,
  isDownloadableMedia,
  isInlineImageMedia,
  mediaKey,
  photoVersionOf,
  telegramMediaLabel,
} from "./desk.vibe";
import {
  DEFAULT_TELEGRAM_COUNTRY,
  TELEGRAM_COUNTRIES,
  countryByCode,
  matchTelegramCountry,
  normalizeTelegramPhone,
  stripCountryPrefix,
} from "./phone.ts";

/** The runtime the Telegram screen reads: the Telegram desk Alpha keeps from launch. */
export type TelegramRuntime = ManagedRuntime.ManagedRuntime<TelegramDesk, unknown>;

export interface TelegramScreenProps {
  runtime: TelegramRuntime;
  onBack?: (() => void) | undefined;
}

type Desk = TelegramDesk.Shape;
type Filter = TelegramShown["list"]["state"]["selected"]["tab"];
type ChatState = TelegramShown["conversation"]["state"];

const PRIMARY_FILTERS: ReadonlyArray<{ readonly value: Exclude<Filter, "ArchivedChats" | "FolderChats">; readonly label: string }> = [
  { value: "AllChats", label: "All" },
  { value: "UnreadChats", label: "Unread" },
  { value: "PersonalChats", label: "Personal" },
  { value: "GroupChats", label: "Groups" },
  { value: "ChannelChats", label: "Channels" },
];

const TROUBLE: Partial<Record<Status["auth"]["trouble"], string>> = {
  InvalidPhone: "That phone number isn’t valid.",
  WrongCode: "That code isn’t right.",
  ExpiredCode: "That code expired. Ask for a new one.",
  WrongPassword: "That password isn’t right.",
  Unreachable: "Couldn’t reach Telegram.",
  BotRefused: "Bot accounts can’t sign in here.",
  SessionRevoked: "Telegram ended this sign-in.",
};

const kinds: Readonly<Record<ChatKind, ConversationKind>> = {
  DirectMessage: "direct", GroupChat: "group", Supergroup: "group", BroadcastChannel: "channel-public",
};

const QUICK_REACTION = "👍";

const clock = dateFormat({ hour: "2-digit", minute: "2-digit" });

function timeOf(seconds: number): string {
  return seconds > 0 ? clock.format(seconds * 1000) : "";
}

function chatTitle(chat: Pick<TelegramChat, "title"> | undefined, chatId: string, selfUserId: number | undefined, fallback?: string): string {
  if (selfUserId !== undefined && selfUserId > 0 && chatId === `user:${selfUserId}`) return "Saved Messages";
  return chat?.title ?? fallback ?? chatId;
}

function chatHandle(chat: Pick<TelegramChat, "chat" | "username"> | undefined, selfUserId: number | undefined): string | undefined {
  if (!chat?.username) return undefined;
  if (selfUserId !== undefined && selfUserId > 0 && chat.chat === `user:${selfUserId}`) return undefined;
  const clean = chat.username.trim().replace(/^@+/u, "");
  return clean === "" ? undefined : `@${clean}`;
}

function sameSender(previous: TelegramMessage | undefined, current: TelegramMessage): boolean {
  if (previous === undefined || previous.out !== current.out) return false;
  if (current.out) return true;
  if (previous.from !== undefined || current.from !== undefined) return previous.from === current.from;
  return previous.fromName === current.fromName;
}

function useDesk(runtime: TelegramRuntime): { desk: Desk; shown: TelegramShown; photos: TelegramPhotos; media: TelegramMedia } {
  const desk = useMemo(() => runtime.runSync(TelegramDesk), [runtime]);
  return { desk, shown: useStore(desk.shown), photos: useStore(desk.photos), media: useStore(desk.media) };
}

function messagePreview(message: TelegramMessage | undefined, fallback?: string): string | undefined {
  return message?.text || (message?.media === undefined ? fallback : telegramMediaLabel(message.media));
}

function isTextDocument(mime: string): boolean {
  return mime === "text/plain" || mime === "text/csv" || mime === "application/json";
}

function decodedTextOf(base64: string): string | undefined {
  const bytes = decodeBase64(base64);
  return bytes === undefined ? undefined : new TextDecoder().decode(bytes);
}

function photoSrc(photos: TelegramPhotos, chat: string, revision: string | undefined): string | undefined {
  const photo = photos.get(chat);
  return photo !== undefined && photo.revision === revision ? photo.src : undefined;
}

function personName(person: Person): string {
  return [person.firstName, person.lastName].filter(Boolean).join(" ").trim() || person.username || "Telegram account";
}

function run(runtime: TelegramRuntime, work: (desk: Desk) => ReturnType<Desk["look"]>): void {
  void runtime.runPromise(work(runtime.runSync(TelegramDesk)));
}

function Field({ id, label, children }: { id: string; label: string; children: ReactNode }) {
  return (
    <div className="flex flex-col gap-1.5">
      <Label htmlFor={id}>{label}</Label>
      {children}
    </div>
  );
}

function SignIn({ runtime, shown, onBack }: { runtime: TelegramRuntime; shown: TelegramShown; onBack?: (() => void) | undefined }) {
  const [countryCode, setCountryCode] = useState(DEFAULT_TELEGRAM_COUNTRY.code);
  const [phone, setPhone] = useState("");
  const [code, setCode] = useState("");
  const [password, setPassword] = useState("");
  const status = shown.status;
  if (status === undefined) {
    return (
      <Screen as="div" title="Telegram" leading={backButton(onBack)} className={launcherTop}>
        {shown.absent
          ? <EmptyState title="Telegram isn’t on this phone yet" icon={<MessageSquare />} />
          : <div className="flex justify-center py-8"><Spinner label="Loading Telegram" /></div>}
      </Screen>
    );
  }
  const { auth } = status;
  const busy = shown.asking || auth.work !== "Idle";
  const wait = auth.floodUntil > status.now ? `Too many attempts — wait ${Math.max(1, Math.ceil((auth.floodUntil - status.now) / 1000))}s.` : undefined;
  const error = status.configured ? TROUBLE[auth.trouble] : "Telegram sign-in isn’t set up on this phone.";
  const back = () => run(runtime, (desk) => desk.step({ kind: "back" }));
  const country = countryByCode(countryCode);
  const normalizedPhone = normalizeTelegramPhone(country.dial, phone);
  const submitPhone = () => {
    if (busy || !status.configured || normalizedPhone === undefined) return;
    run(runtime, (desk) => desk.step({ kind: "phone", phone: normalizedPhone }));
  };
  const handlePhoneChange = (next: string) => {
    setPhone(next);
    const matched = matchTelegramCountry(next);
    if (matched !== undefined) setCountryCode(matched.code);
  };
  const handleCountryChange = (nextCode: string) => {
    setPhone((current) => stripCountryPrefix(current, country.dial));
    setCountryCode(nextCode);
  };
  const frame = (content: Parameters<typeof AuthStepFrame>[0]) => (
    <Screen as="div" title="Telegram" leading={backButton(onBack)} className={launcherTop} data-alpha-sensitive="true" data-alpha-telegram-auth={auth.stage}>
      <AuthStepFrame {...content} />
    </Screen>
  );
  if (auth.stage === "CodePending") {
    return frame({
      platform: "Telegram", title: "Enter the code", subtitle: status.code ? `Sent to ${status.code.phone}` : undefined, error, waitNotice: wait, onBack: back,
      primaryAction: { label: "Verify", loading: busy, disabled: busy || code.trim() === "", onClick: () => { run(runtime, (desk) => desk.step({ kind: "code", code: code.trim() })); setCode(""); } },
      secondaryAction: auth.resendAt <= status.now ? { label: "Send a new code", disabled: busy, onClick: () => run(runtime, (desk) => desk.step({ kind: "resend" })) } : undefined,
      children: (
        <Field id="telegram-code" label="Code">
          <Input id="telegram-code" aria-label="Code" inputMode="numeric" autoComplete="one-time-code" autoCorrect="off" autoCapitalize="none" spellCheck={false} value={code} disabled={busy} onChange={(event) => setCode(event.target.value)} />
        </Field>
      ),
    });
  }
  if (auth.stage === "TwoFactorRequired") {
    return frame({
      platform: "Telegram", title: "Two-step password", subtitle: status.passwordHint ? `Hint: ${status.passwordHint}` : undefined, error, waitNotice: wait, onBack: back,
      primaryAction: { label: "Unlock", loading: busy, disabled: busy || password === "", onClick: () => { run(runtime, (desk) => desk.step({ kind: "password", password })); setPassword(""); } },
      children: (
        <Field id="telegram-password" label="Password">
          <Input id="telegram-password" aria-label="Password" type="password" value={password} disabled={busy} onChange={(event) => setPassword(event.target.value)} />
        </Field>
      ),
    });
  }
  if (auth.stage === "QrPending") {
    const qr = status.qrUrl ? <WalletQr value={status.qrUrl} label="Telegram sign-in QR code" />
      : auth.work === "PollingQr" ? <Spinner label="Getting a sign-in code" /> : undefined;
    return frame({
      platform: "Telegram", title: "Scan with Telegram", subtitle: "Settings › Devices › Link Desktop Device", error, waitNotice: wait, onBack: back,
      primaryAction: auth.qrExpiresAt <= status.now ? { label: "New code", disabled: busy, onClick: () => run(runtime, (desk) => desk.step({ kind: "qr" })) } : undefined,
      secondaryAction: { label: "Use phone number", onClick: back },
      children: qr && <div className="flex flex-col items-center gap-3 rounded-lg border border-border bg-secondary p-4">{qr}</div>,
    });
  }
  return frame({
    platform: "Telegram", title: auth.stage === "SessionExpired" ? "Sign in again" : "Sign in to Telegram", error, waitNotice: wait,
    primaryAction: { label: "Send code", loading: busy, disabled: busy || !status.configured || normalizedPhone === undefined, onClick: submitPhone },
    secondaryAction: { label: "Sign in with QR", disabled: busy || !status.configured, onClick: () => run(runtime, (desk) => desk.step({ kind: "qr" })) },
    children: (
      <Field id="telegram-phone" label="Phone number">
        <div className="flex items-center gap-2">
          <Select value={country.code} disabled={busy} onValueChange={handleCountryChange}>
            <SelectTrigger
              id="telegram-country-code"
              aria-label="Country code"
              className="w-30 shrink-0 px-3 tabular-nums [&_[data-country-name]]:hidden"
            />
            <SelectContent className="max-h-72 min-w-60">
              {TELEGRAM_COUNTRIES.map((option) => (
                <SelectItem key={option.code} value={option.code} textValue={`${option.name} ${option.code} ${option.dial}`}>
                  <span className="inline-flex items-center gap-2">
                    <span className="font-medium tabular-nums">{option.code} {option.dial}</span>
                    <span data-country-name className="text-muted-foreground">{option.name}</span>
                  </span>
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
          <Input
            id="telegram-phone"
            name="phone"
            aria-label="Phone number"
            type="tel"
            inputMode="tel"
            autoComplete="tel-national"
            autoCorrect="off"
            autoCapitalize="none"
            spellCheck={false}
            enterKeyHint="send"
            placeholder="555 010 1234"
            className="min-w-0 flex-1 tabular-nums"
            value={phone}
            disabled={busy}
            onChange={(event) => handlePhoneChange(event.target.value)}
            onKeyDown={(event) => {
              if (event.key === "Enter" && !event.nativeEvent.isComposing) {
                event.preventDefault();
                submitPhone();
              }
            }}
          />
        </div>
      </Field>
    ),
  });
}

function AccountMenu({ owner, avatarSrc, onNewChat, onSignOut }: { owner: Person | undefined; avatarSrc: string | undefined; onNewChat: () => void; onSignOut: () => void }) {
  const name = owner === undefined ? undefined : personName(owner);
  return (
    <Menu>
      <MenuTrigger asChild>
        <Button variant="ghost" size="icon" aria-label="Telegram options"><Ellipsis aria-hidden /></Button>
      </MenuTrigger>
      <MenuContent sideOffset={8}>
        {name === undefined ? null : (
          <div className="flex items-center gap-2 px-2 py-1.5">
            <Avatar name={name} src={avatarSrc} size="sm" aria-hidden />
            <span className="min-w-0 truncate text-sm font-medium">{name}</span>
          </div>
        )}
        <MenuItem onSelect={onNewChat}><SquarePen aria-hidden />New chat</MenuItem>
        <MenuItem destructive onSelect={onSignOut}><LogOut aria-hidden />Sign out</MenuItem>
      </MenuContent>
    </Menu>
  );
}

function proposalContent(runtime: TelegramRuntime, shown: TelegramShown): ReactNode {
  const { proposal, decided } = shown;
  if (proposal !== undefined) {
    return (
      <AssistantMessageDraftCard
        platform="Telegram"
        target={proposal.title}
        body={proposal.text}
        status="draft"
        review={`telegram-proposal-${proposal.id}`}
        onSend={() => run(runtime, (desk) => desk.approve())}
        onDecline={() => run(runtime, (desk) => desk.decline())}
      />
    );
  }
  if (decided === "NotDelivered") return <Banner variant="destructive">Not sent</Banner>;
  if (decided === "Unsure" || decided === "Stale") return <Banner variant="warn">Telegram didn’t confirm Alpha’s message. Check the chat before sending again.</Banner>;
  return null;
}

function Proposal({ runtime, shown, className }: { runtime: TelegramRuntime; shown: TelegramShown; className?: string }) {
  const content = proposalContent(runtime, shown);
  if (content === null) return null;
  return className === undefined ? content : <div className={className}>{content}</div>;
}

function opening(chat: TelegramChat) {
  return { type: "openChat", chat: chat.chat, kind: chat.kind, canPost: chat.canPost, front: true } as const;
}

function ChatFilters({ runtime, desk, shown, onClearQuery }: { runtime: TelegramRuntime; desk: Desk; shown: TelegramShown; onClearQuery: () => void }) {
  const { list } = shown;
  const { selected } = list.state;
  const archivedActive = selected.tab === "ArchivedChats";
  const activeFolder = selected.tab === "FolderChats" ? list.folders.find((one) => one.id === selected.folderId) : undefined;
  const moreSelected = archivedActive || selected.tab === "FolderChats";
  const moreLabel = archivedActive ? "Archived" : selected.tab === "FolderChats" ? (activeFolder?.title ?? "Folder") : "More";
  const choose = (tab: Filter, folderId = 0) => {
    const event = { type: "chooseFilter", tab, folderId } as const;
    onClearQuery();
    if (desk.listCan(event)) run(runtime, (d) => d.list(event));
  };
  const archivedEvent = archivedActive ? { type: "chooseFilter", tab: "AllChats", folderId: 0 } as const : { type: "chooseFilter", tab: "ArchivedChats", folderId: 0 } as const;
  return (
    <div className="flex items-center gap-2">
      <Tabs
        className="min-w-0 flex-1"
        value={moreSelected ? "" : selected.tab}
        onValueChange={(next) => {
          const tab = PRIMARY_FILTERS.find((one) => one.value === next);
          if (tab !== undefined) choose(tab.value, 0);
        }}
      >
        <TabsList
          aria-label="Chat filters"
          className="w-full touch-pan-x snap-x snap-proximity flex-nowrap overflow-x-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
        >
          {PRIMARY_FILTERS.map((tab) => (
            <TabsTrigger
              key={tab.value}
              value={tab.value}
              onClick={(event) => {
                event.currentTarget.scrollIntoView?.({ block: "nearest", inline: "nearest" });
                const current = desk.shown.get().list.state.selected;
                if (current.tab !== tab.value || current.folderId !== 0) choose(tab.value, 0);
              }}
              className="flex-none shrink-0 snap-start px-3.5 whitespace-nowrap"
            >
              {tab.label}
            </TabsTrigger>
          ))}
        </TabsList>
      </Tabs>
      <Menu>
        <MenuTrigger asChild>
          <Button
            variant="secondary"
            size="sm"
            aria-label={moreSelected ? `${moreLabel}, more filters` : "More filters"}
            className={cn(
              "h-12 max-w-36 shrink-0 gap-1.5 rounded-full px-3.5",
              moreSelected && "bg-foreground text-background hover:bg-foreground active:bg-foreground",
            )}
          >
            <span className="truncate">{moreLabel}</span>
            <ChevronDown aria-hidden className="size-4 shrink-0" />
          </Button>
        </MenuTrigger>
        <MenuContent sideOffset={8} aria-label="More chat filters" className="max-h-72 overflow-y-auto">
          <MenuItem
            role="menuitemradio"
            aria-checked={archivedActive}
            disabled={!desk.listCan(archivedEvent)}
            onSelect={() => choose(archivedEvent.tab, 0)}
          >
            <Archive aria-hidden className="size-4.5" />
            <span className="min-w-0 flex-1">Archived</span>
            <Check aria-hidden className={cn("size-4.5", !archivedActive && "invisible")} />
          </MenuItem>
          {list.folders.map((folder) => {
            const active = selected.tab === "FolderChats" && selected.folderId === folder.id;
            const event = active ? { type: "chooseFilter", tab: "AllChats", folderId: 0 } as const : { type: "chooseFilter", tab: "FolderChats", folderId: folder.id } as const;
            return (
              <MenuItem
                key={folder.id}
                role="menuitemradio"
                aria-checked={active}
                disabled={!desk.listCan(event)}
                onSelect={() => choose(event.tab, event.folderId)}
              >
                <Folder aria-hidden className="size-4.5" />
                <span className="min-w-0 flex-1 truncate">{folder.title}</span>
                <Check aria-hidden className={cn("size-4.5", !active && "invisible")} />
              </MenuItem>
            );
          })}
        </MenuContent>
      </Menu>
    </div>
  );
}

function Chats({ runtime, desk, shown, photos, onBack, onSignOut }: { runtime: TelegramRuntime; desk: Desk; shown: TelegramShown; photos: TelegramPhotos; onBack?: (() => void) | undefined; onSignOut: () => void }) {
  const [query, setQuery] = useState("");
  const [finding, setFinding] = useState(false);
  const [name, setName] = useState("");
  const { list } = shown;
  const { state } = list;
  const now = (shown.status?.now ?? 0);
  const owner = shown.status?.user;
  const selfUserId = owner?.id;
  const ownerPeer = owner === undefined ? "" : `user:${owner.id}`;
  const searching = state.selected.query !== "";
  const { chats } = list;
  const conversation = shown.conversation.state;
  const entries = useMemo(() => chats.map((chat): ChatListEntry => ({
    id: chat.chat,
    title: chatTitle(chat, chat.chat, selfUserId),
    kind: kinds[chat.kind],
    avatarSrc: photoSrc(photos, chat.chat, chat.photoVersion),
    time: chat.lastMessage ? timeOf(chat.lastMessage.date) : undefined,
    preview: messagePreview(chat.lastMessage, chatHandle(chat, selfUserId)),
    muted: chat.muteUntil * 1000 > now,
    pinned: chat.pinned,
    unreadCount: chat.unread,
    mentionCount: chat.mentions,
    selectable: ConversationMachine.enabled(conversation, opening(chat)),
  })), [chats, now, selfUserId, conversation, photos]);
  const openChat = useCallback((id: string) => {
    const chat = desk.shown.get().list.chats.find((one) => one.chat === id);
    if (chat !== undefined && desk.chatCan(opening(chat))) run(runtime, (d) => d.chat(opening(chat)));
  }, [runtime, desk]);
  return (
    <Screen
      as="div"
      title="Telegram"
      leading={backButton(onBack)}
      actions={<AccountMenu owner={owner} avatarSrc={photoSrc(photos, ownerPeer, photoVersionOf(shown, ownerPeer))} onNewChat={() => setFinding(true)} onSignOut={onSignOut} />}
      className={launcherTop}
      data-alpha-telegram-list
    >
      <Proposal runtime={runtime} shown={shown} />
      <SearchField
        aria-label="Search Telegram"
        placeholder="Search"
        value={query}
        clearLabel="Clear search"
        onValueChange={(next) => {
          setQuery(next);
          run(runtime, (d) => d.search(next));
        }}
      />
      <ChatFilters runtime={runtime} desk={desk} shown={shown} onClearQuery={() => setQuery("")} />
      {state.failure === "Offline" || state.failure === "Unreachable" ? (
        <Banner
          variant="destructive"
          action={desk.listCan({ type: "refresh" }) ? <Button size="sm" variant="outline" onClick={() => run(runtime, (d) => d.list({ type: "refresh" }))}>Retry</Button> : undefined}
        >
          Couldn’t load chats
        </Banner>
      ) : null}
      {state.list.status === "Loading" && list.chats.length === 0 ? (
        <div className="flex flex-col gap-2">
          <Skeleton className="h-16 w-full rounded-lg" />
          <Skeleton className="h-16 w-full rounded-lg" />
        </div>
      ) : list.chats.length === 0 && !searching ? (
        <EmptyState title="No chats" icon={<MessageSquare />} />
      ) : list.chats.length === 0 && searching && (shown.found?.messages.length ?? 0) === 0 ? (
        <EmptyState title="No results" icon={<MessageSquare />} />
      ) : (
        <ChatList aria-label="Telegram chats" entries={entries} onSelect={openChat} />
      )}
      {searching && (shown.found?.messages.length ?? 0) > 0 ? (
        <ul aria-label="Messages" className="flex flex-col gap-1">
          {shown.found?.messages.map((message) => {
            const chat = shown.found?.chats.find((one) => one.chat === message.chat);
            const opens = { type: "openChat", chat: message.chat, kind: chat?.kind ?? "DirectMessage", canPost: chat?.canPost ?? true, front: true } as const;
            return (
              <li key={`${message.chat}:${message.id}`}>
                <ConversationRow
                  title={chatTitle(chat, message.chat, selfUserId, message.fromName)}
                  kind={kinds[opens.kind]}
                  avatarSrc={photoSrc(photos, message.chat, photoVersionOf(shown, message.chat))}
                  preview={messagePreview(message)}
                  time={timeOf(message.date)}
                  onSelect={desk.chatCan(opens) ? () => run(runtime, (d) => d.chat(opens)) : undefined}
                />
              </li>
            );
          })}
        </ul>
      ) : null}
      {desk.listCan({ type: "loadMore" }) ? (
        <div className="flex justify-center pt-1">
          <Button variant="secondary" onClick={() => run(runtime, (d) => d.list({ type: "loadMore" }))}>Load more</Button>
        </div>
      ) : null}
      <Sheet open={finding} onOpenChange={(open) => { setFinding(open); if (!open) setName(""); }}>
        <SheetContent
          title="New chat"
          closeLabel="Close new chat"
          actions={(
            <Button
              variant="primary"
              disabled={name.trim() === ""}
              onClick={() => {
                setFinding(false);
                run(runtime, (d) => d.findPerson(name));
                setName("");
              }}
            >
              Open
            </Button>
          )}
        >
          <Field id="telegram-person" label="Username or phone number">
            <Input id="telegram-person" aria-label="Username or phone number" placeholder="@username" value={name} onChange={(event) => setName(event.target.value)} />
          </Field>
        </SheetContent>
      </Sheet>
      {shown.missing ? <Banner variant="warn">No one by that name on Telegram.</Banner> : null}
    </Screen>
  );
}

function MessageMediaView({ media, entry, onRetry, onOpenPhoto, onOpenDocument }: {
  media: TelegramMessageMedia;
  entry: TelegramMediaEntry | undefined;
  onRetry: () => void;
  onOpenPhoto: (src: string, name: string) => void;
  onOpenDocument: () => void;
}) {
  const label = telegramMediaLabel(media);
  const sizeText = media.size === undefined ? undefined : sized(media.size);
  const current = entry !== undefined && entry.id === media.id ? entry : undefined;
  if (isInlineImageMedia(media)) {
    if (current?.status === "ready") {
      return (
        <button
          type="button"
          aria-label={`Open ${label}`}
          onClick={() => onOpenPhoto(current.src, label)}
          className={cn(focusRing, "block overflow-hidden rounded-md bg-muted/40 text-left")}
        >
          <img src={current.src} alt={label} className="block max-h-72 max-w-full rounded-md object-contain" />
        </button>
      );
    }
    if (current?.status === "unavailable") {
      return (
        <button
          type="button"
          onClick={onRetry}
          className={cn(focusRing, "flex items-center gap-2.5 rounded-md bg-muted/60 px-3 py-2 text-left text-xs text-muted-foreground")}
        >
          <Image aria-hidden className="size-4 shrink-0" />
          <span>{label} unavailable - Tap to retry</span>
        </button>
      );
    }
    return (
      <div className="flex items-center gap-2.5 rounded-md bg-muted/60 px-3 py-2.5 text-xs text-muted-foreground">
        <Spinner size="sm" label={`Loading ${label}`} />
        <span className="truncate">{[label, sizeText].filter(Boolean).join(" / ")}</span>
      </div>
    );
  }
  const downloadable = isDownloadableMedia(media);
  const detail = !downloadable
    ? (media.size !== undefined && media.size > telegramMediaMaxBytes ? "Over 4 MB" : "Unsupported type")
    : current?.status === "loading" ? "Loading..." : current?.status === "unavailable" ? "Unavailable - Tap to retry" : "Tap to open";
  const subtitle = [sizeText, detail].filter(Boolean).join(" / ");
  const icon = media.kind === "photo" ? <Image aria-hidden className="size-4 shrink-0 text-primary" /> : <FileText aria-hidden className="size-4 shrink-0 text-primary" />;
  const tile = (
    <>
      <span className="flex size-8 shrink-0 items-center justify-center rounded-sm bg-background">{icon}</span>
      <span className="flex min-w-0 flex-col">
        <span className="truncate text-sm font-medium text-foreground">{label}</span>
        <span className="truncate text-xs text-muted-foreground">{subtitle}</span>
      </span>
    </>
  );
  if (!downloadable) {
    return <div data-telegram-media-unsupported="" className="flex max-w-full min-w-0 items-center gap-2.5 rounded-md bg-muted/60 px-2.5 py-2">{tile}</div>;
  }
  return (
    <button
      type="button"
      onClick={onOpenDocument}
      className={cn(focusRing, "flex max-w-full min-w-0 items-center gap-2.5 rounded-md bg-muted/60 px-2.5 py-2 text-left transition-colors duration-fast ease-standard hover:bg-accent")}
    >
      {tile}
    </button>
  );
}

function DocumentSheet({ runtime, target, entry, onRetry, onClose }: {
  runtime: TelegramRuntime;
  target: { readonly chat: string; readonly messageId: number; readonly media: TelegramMessageMedia } | undefined;
  entry: TelegramMediaEntry | undefined;
  onRetry: () => void;
  onClose: () => void;
}) {
  const [saved, setSaved] = useState<"idle" | "saved" | "failed">("idle");
  const media = target?.media;
  const label = media === undefined ? "File" : telegramMediaLabel(media);
  const current = media !== undefined && entry !== undefined && entry.id === media.id ? entry : undefined;
  const ready = current?.status === "ready" ? current : undefined;
  const previewText = useMemo(() => (ready !== undefined && isTextDocument(ready.mime) ? decodedTextOf(ready.base64) : undefined), [ready]);
  const saveFile = () => {
    const bytes = ready === undefined ? undefined : decodeBase64(ready.base64);
    if (ready === undefined || bytes === undefined) { setSaved("failed"); return; }
    void runtime.runPromise(saveBrowserCopy(ready.name ?? label, blobOf([bytes], ready.mime))).then((ok) => setSaved(ok ? "saved" : "failed"));
  };
  return (
    <Sheet open={target !== undefined} onOpenChange={(open) => { if (!open) { setSaved("idle"); onClose(); } }}>
      <SheetContent
        title={label}
        closeLabel="Close file"
        actions={ready === undefined ? undefined : <Button variant="primary" onClick={saveFile}>Save copy</Button>}
      >
        {media === undefined ? null : (
          <div className="flex flex-col gap-3">
            <p className="text-xs text-muted-foreground">{[media.mime, media.size === undefined ? undefined : sized(media.size)].filter(Boolean).join(" / ")}</p>
            {saved === "saved" ? <Banner variant="info">Saved copy to downloads.</Banner> : null}
            {saved === "failed" ? <Banner variant="warn">Could not start file download on this device.</Banner> : null}
            {current === undefined || current.status === "loading" ? (
              <div className="flex justify-center py-6"><Spinner label={`Loading ${label}`} /></div>
            ) : current.status === "unavailable" ? (
              <Banner variant="warn" action={<Button size="sm" variant="outline" onClick={onRetry}>Retry</Button>}>Could not load this file.</Banner>
            ) : previewText !== undefined ? (
              <pre className="max-h-[60dvh] overflow-auto rounded-md bg-secondary p-3 font-mono text-xs whitespace-pre-wrap [overflow-wrap:anywhere]">{previewText}</pre>
            ) : (
              <p className="text-sm text-muted-foreground">Ready to save or open with your device viewer.</p>
            )}
          </div>
        )}
      </SheetContent>
    </Sheet>
  );
}

/** A chat's messages, as the conversation's `state` allows acting on them; typing in the composer draws none of it again. */
const Timeline = memo(function Timeline({ runtime, desk, state, messages, media, title, highlightedId, onEdit, onJump, onOpenPhoto, onOpenDocument }: {
  runtime: TelegramRuntime; desk: Desk; state: ChatState; messages: readonly TelegramMessage[]; media: TelegramMedia; title: string; highlightedId: number | undefined;
  onEdit: (id: number) => void;
  onJump: (id: number, sender: string) => void;
  onOpenPhoto: (src: string, name: string) => void;
  onOpenDocument: (message: TelegramMessage) => void;
}) {
  const byId = new Map(messages.map((message) => [message.id, message]));
  const sender = (one: TelegramMessage) => one.out ? "You" : one.fromName ?? title;
  const rows = messages.map((message, index): ChatTimelineMessage => {
    const quoted = message.replyTo === undefined ? undefined : byId.get(message.replyTo);
    const attachment = message.media;
    return {
      id: message.id,
      sender: sender(message),
      grouped: sameSender(index > 0 ? messages[index - 1] : undefined, message),
      own: message.out,
      time: timeOf(message.date),
      body: message.text,
      media: attachment === undefined ? undefined : (
        <MessageMediaView
          media={attachment}
          entry={media.get(mediaKey(state.chat, message.id))}
          onRetry={() => run(runtime, (d) => d.readMedia(state.chat, message.id, attachment.id))}
          onOpenPhoto={onOpenPhoto}
          onOpenDocument={() => onOpenDocument(message)}
        />
      ),
      edited: message.editDate !== undefined,
      quoteSender: quoted === undefined ? undefined : sender(quoted),
      quoteExcerpt: messagePreview(quoted),
      quoteId: quoted?.id,
      highlighted: highlightedId === message.id,
      reactions: message.reactions.map((reaction) => ({ emoji: reaction.emoji, count: reaction.count, reacted: reaction.chosen })),
      canReply: ConversationMachine.enabled(state, { type: "setReply", msg: message.id }),
      canReact: ConversationMachine.enabled(state, { type: "react", msg: message.id, emoji: QUICK_REACTION }),
      canEdit: message.out && message.text !== "" && ConversationMachine.enabled(state, { type: "edit", msg: message.id, text: message.text }),
      canRemove: ConversationMachine.enabled(state, { type: "askDelete", msg: message.id }),
    };
  });
  const reply = useCallback((msg: number) => run(runtime, (d) => d.chat({ type: "setReply", msg })), [runtime]);
  const react = useCallback((msg: number, emoji: string) => {
    const event = { type: "react", msg, emoji } as const;
    if (desk.chatCan(event)) run(runtime, (d) => d.chat(event));
  }, [runtime, desk]);
  const remove = useCallback((msg: number) => run(runtime, (d) => d.chat({ type: "askDelete", msg })), [runtime]);
  return (
    <ChatTimeline
      role="log"
      aria-label="Telegram messages"
      className="gap-1.5"
      layout="bubble"
      messages={rows}
      onReply={reply}
      onReact={react}
      onEdit={onEdit}
      onDelete={remove}
      onJumpToQuote={onJump}
    />
  );
});

function Chat({ runtime, desk, shown, photos, media }: { runtime: TelegramRuntime; desk: Desk; shown: TelegramShown; photos: TelegramPhotos; media: TelegramMedia }) {
  const [draft, setDraft] = useState("");
  const [editing, setEditing] = useState<{ readonly id: number; readonly text: string } | undefined>(undefined);
  const [photoPreview, setPhotoPreview] = useState<{ readonly src: string; readonly name: string } | undefined>(undefined);
  const [openedDocument, setOpenedDocument] = useState<{ readonly chat: string; readonly messageId: number; readonly media: TelegramMessageMedia } | undefined>(undefined);
  const { conversation, list } = shown;
  const { state } = conversation;
  const row = list.chats.find((one) => one.chat === state.chat) ?? shown.found?.chats.find((one) => one.chat === state.chat);
  const person = shown.person;
  const title = chatTitle(row, state.chat, shown.status?.user?.id, person !== undefined && state.chat === `user:${person.id}` ? personName(person) : undefined);
  const handle = chatHandle(row, shown.status?.user?.id);
  const avatarSrc = photoSrc(photos, state.chat, photoVersionOf(shown, state.chat));
  const muted = (row?.muteUntil ?? 0) * 1000 > (shown.status?.now ?? 0) || list.state.mutedChats.includes(state.chat);
  const muting = { type: "toggleMute", chat: state.chat, muted: !muted } as const;
  const messages = useMemo(() => [...conversation.messages].reverse(), [conversation.messages]);
  const startEdit = useCallback((id: number) => {
    const text = messages.find((message) => message.id === id)?.text;
    if (text === undefined) return;
    setEditing({ id, text });
    setDraft(text);
  }, [messages]);
  const openPhoto = useCallback((src: string, name: string) => setPhotoPreview({ src, name }), []);
  const openDocument = useCallback((message: TelegramMessage) => {
    if (message.media === undefined) return;
    setOpenedDocument({ chat: state.chat, messageId: message.id, media: message.media });
    run(runtime, (d) => d.readMedia(state.chat, message.id, message.media!.id));
  }, [runtime, state.chat]);
  const { highlightedId, announcement, jumpTo, bindJumpScroller } = useReplyJump(runtime, state.chat);
  const { awayFromBottom, bindScroll, jumpToBottom, handleJumpBlur } = useChatScroll(runtime, state.chat);
  const bindScroller = useCallback((element: HTMLDivElement | null) => {
    const cleanScroll = bindScroll(element);
    const cleanJump = bindJumpScroller(element);
    return () => {
      cleanScroll?.();
      cleanJump?.();
    };
  }, [bindScroll, bindJumpScroller]);
  const replying = state.replyTo > 0 ? messages.find((one) => one.id === state.replyTo) : undefined;
  const text = draft.trim();
  const sending = editing !== undefined ? { type: "edit", msg: editing.id, text } as const : { type: "send", text } as const;
  const told = conversation.told;
  return (
    <div
      data-alpha-telegram-conversation
      className={`flex h-full min-h-0 flex-col bg-background text-foreground ${launcherTop}`}
    >
      <span role="status" aria-live="polite" className="sr-only">{announcement}</span>
      <AppHeader
        title={title}
        detail
        leading={desk.chatCan({ type: "closeChat" }) ? backButton(() => run(runtime, (d) => d.chat({ type: "closeChat" })), "Back to chats") : undefined}
        className="mx-auto w-full max-w-(--breakpoint-md) shrink-0"
      >
        {avatarSrc === undefined ? null : <Avatar size="sm" name={title} src={avatarSrc} aria-hidden />}
        {handle ? <span className="max-w-32 truncate text-xs text-muted-foreground">{handle}</span> : null}
        {desk.listCan(muting) ? (
          <Menu>
            <MenuTrigger asChild>
              <Button variant="ghost" size="icon" aria-label="Chat options"><Ellipsis aria-hidden /></Button>
            </MenuTrigger>
            <MenuContent sideOffset={8}>
              <MenuItem onSelect={() => run(runtime, (d) => d.list(muting))}>
                {muted ? <Bell aria-hidden /> : <BellOff aria-hidden />}
                {muted ? "Unmute chat" : "Mute chat"}
              </MenuItem>
            </MenuContent>
          </Menu>
        ) : null}
      </AppHeader>
      <Proposal
        runtime={runtime}
        shown={shown}
        className="mx-auto max-h-[45%] w-full max-w-(--breakpoint-md) shrink-0 overflow-y-auto px-3 pt-2"
      />
      <div
        key={state.chat}
        ref={bindScroller}
        role="region"
        aria-label={title}
        tabIndex={-1}
        data-alpha-chat-scroller=""
        data-away-from-bottom={awayFromBottom ? "true" : undefined}
        className="min-h-0 flex-1 overflow-y-auto overscroll-contain px-3 py-2"
      >
        <div className="mx-auto flex w-full max-w-(--breakpoint-md) flex-col gap-2 pb-12">
          {desk.chatCan({ type: "loadOlder" }) ? (
            <div className="flex justify-center">
              <Button size="sm" variant="secondary" onClick={() => run(runtime, (d) => d.chat({ type: "loadOlder" }))}>Load older messages</Button>
            </div>
          ) : null}
          {state.read.status === "Loading" && messages.length === 0 ? <div className="flex justify-center py-6"><Spinner label="Loading messages" /></div> : null}
          {state.read.status === "Failed" ? <Banner variant="destructive">Couldn’t load messages</Banner> : null}
          {!ConversationMachine.composable(state) ? <Banner variant="warn">Read-only channel</Banner> : null}
          {told?.outcome === "not-delivered" ? <Banner variant="destructive">Not sent</Banner> : null}
          {told?.outcome === "unknown" ? <Banner variant="warn">Telegram didn’t confirm. Check the chat before trying again.</Banner> : null}
          <Timeline
            runtime={runtime}
            desk={desk}
            state={state}
            messages={messages}
            media={media}
            title={title}
            highlightedId={highlightedId}
            onEdit={startEdit}
            onJump={jumpTo}
            onOpenPhoto={openPhoto}
            onOpenDocument={openDocument}
          />
          <div data-alpha-scroll-sentinel="" aria-hidden className="h-0 w-0 shrink-0" />
        </div>
        {messages.length > 0 ? <JumpToLatestButton onClick={jumpToBottom} onBlur={handleJumpBlur} /> : null}
      </div>
      {ConversationMachine.composable(state) ? (
        <ChatComposer
          className={messagingComposerClearance}
          targetAvatar={{ name: title, src: avatarSrc }}
          value={draft}
          onValueChange={setDraft}
          placeholder={editing ? "Edit message" : `Message ${title}`}
          label={editing ? "Edit message" : "Message"}
          context={editing
            ? { kind: "edit", excerpt: editing.text }
            : replying ? { kind: "reply", sender: replying.out ? "You" : replying.fromName ?? title, excerpt: messagePreview(replying, "") ?? "" } : undefined}
          onCancelContext={editing
            ? () => { setEditing(undefined); setDraft(""); }
            : desk.chatCan({ type: "clearReply" }) ? () => run(runtime, (d) => d.chat({ type: "clearReply" })) : undefined}
          sending={state.op.outcome === "Sent"}
          sendLabel={editing ? "Save edit" : "Send"}
          onSend={desk.chatCan(sending) ? () => {
            setDraft("");
            setEditing(undefined);
            run(runtime, (d) => d.chat(sending));
          } : undefined}
        />
      ) : null}
      <AssistantPhotoPreview
        open={photoPreview !== undefined}
        onOpenChange={(open) => { if (!open) setPhotoPreview(undefined); }}
        src={photoPreview?.src ?? ""}
        name={photoPreview?.name ?? "Photo"}
      />
      <DocumentSheet
        runtime={runtime}
        target={openedDocument}
        entry={openedDocument === undefined ? undefined : media.get(mediaKey(openedDocument.chat, openedDocument.messageId))}
        onRetry={() => {
          if (openedDocument !== undefined) run(runtime, (d) => d.readMedia(openedDocument.chat, openedDocument.messageId, openedDocument.media.id));
        }}
        onClose={() => setOpenedDocument(undefined)}
      />
      <ConfirmDialog
        open={state.deleteReview.showing}
        title="Delete message?"
        confirmLabel="Delete"
        destructive
        onConfirm={() => { if (desk.chatCan({ type: "confirmDelete" })) run(runtime, (d) => d.chat({ type: "confirmDelete" })); }}
        onCancel={() => { if (desk.chatCan({ type: "dismissDelete" })) run(runtime, (d) => d.chat({ type: "dismissDelete" })); }}
      />
    </div>
  );
}

/**
 * Telegram on the phone: the owner's account as the agent holds it, through eliza's Telegram client and its chat list
 * and conversation machines. Each control is offered only when those machines allow its event.
 */
export function TelegramScreen({ runtime, onBack }: TelegramScreenProps) {
  const { desk, shown, photos, media } = useDesk(runtime);
  const [leaving, setLeaving] = useState(false);
  if (shown.status === undefined || !telegramShowsChats(shown.status.auth.stage)) return <SignIn runtime={runtime} shown={shown} onBack={onBack} />;
  return (
    <>
      {shown.conversation.state.chat !== ""
        ? <Chat key={shown.conversation.state.chat} runtime={runtime} desk={desk} shown={shown} photos={photos} media={media} />
        : <Chats runtime={runtime} desk={desk} shown={shown} photos={photos} onBack={onBack} onSignOut={() => setLeaving(true)} />}
      <ConfirmDialog
        open={leaving}
        title="Sign out of Telegram?"
        confirmLabel="Sign out"
        destructive
        onConfirm={() => {
          setLeaving(false);
          run(runtime, (d) => d.signOut());
        }}
        onCancel={() => setLeaving(false)}
      />
    </>
  );
}

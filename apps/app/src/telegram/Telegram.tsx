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
  ListGroup,
  ListRow,
  Mark,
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
  focusRing,
  formatDateDivider,
  formatListTime,
  formatMessageClock,
  pageMark,
} from "@repo/ui";
import { blobOf, decodeBase64 } from "@elizaos/plugin-files-client";
import { ConversationMachine, telegramMediaMaxBytes, type ChatKind, type Person, type Status, type TelegramChat, type TelegramMessage, type TelegramMessageMedia } from "@elizaos/plugin-telegram-client";
import { Effect, type ManagedRuntime } from "effect";
import { Bell, BellOff, Ellipsis, FileText, Image, LogOut, MessageSquare, Search, SquarePen, Terminal, UserPen, X } from "lucide-react";
import { type ReactNode, memo, useCallback, useMemo, useState } from "react";
import { telegramShowsChats } from "../../gen/app__telegram.ts";
import { sized } from "../files/entries.vibe";
import { CopyToast, backButton, messagingClockNow, openMessagingAlpha, useCopyToast } from "../messaging/back.tsx";
import { JumpToLatestButton, useChatScroll, useReplyJump } from "../messaging/timeline.tsx";
import { saveBrowserCopy } from "../platform/index.vibe";
import { useStore } from "../runtime/ui.tsx";
import { launcherTop } from "../shell/ui.tsx";
import { BotCommandMenu, BotInlineKeyboard, BotReplyKeyboardTray } from "./BotMarkup.tsx";
import { MiniAppSheet, type MiniAppSession } from "./MiniAppSheet.tsx";
import { RichText, type RichTextHandlers, hasRichTextContent } from "./RichText.tsx";
import {
  AttachMediaSheet,
  EditOwnProfileSheet,
  ForwardMessageSheet,
  PeerProfileSheet,
  PinnedMessageBanner,
  SavedMessagesBadge,
  type TelegramProfileTarget,
  cleanHandle,
} from "./Stage2Sheets.tsx";
import { WebPageEmbed } from "./WebPageEmbed.tsx";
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
import type { PreparedMediaUpload } from "./mediaUpload.ts";
import {
  DEFAULT_TELEGRAM_COUNTRY,
  TELEGRAM_COUNTRIES,
  countryByCode,
  matchTelegramCountry,
  normalizeTelegramPhone,
  stripCountryPrefix,
} from "./phone.ts";
import {
  type ActiveBotComposerMarkup,
  type TelegramBotCommand,
  activeBotComposerMarkup,
  parseSafeHttpUrl,
  stage3ExtrasFor,
} from "./stage3.ts";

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
const GROUP_WINDOW_SECONDS = 300;
const coversDock = pageMark("alpha-covers-dock");

function timeOf(seconds: number): string {
  return formatMessageClock(seconds * 1000);
}

function listTimeOf(seconds: number, nowMs: number): string | undefined {
  const formatted = formatListTime(seconds * 1000, nowMs);
  return formatted === "" ? undefined : formatted;
}

function isSavedMessages(chatId: string, selfUserId: number | undefined): boolean {
  return selfUserId !== undefined && selfUserId > 0 && chatId === `user:${selfUserId}`;
}

function chatTitle(chat: Pick<TelegramChat, "title"> | undefined, chatId: string, selfUserId: number | undefined, fallback?: string): string {
  if (isSavedMessages(chatId, selfUserId)) return "Saved Messages";
  return chat?.title ?? fallback ?? chatId;
}

function chatHandle(chat: Pick<TelegramChat, "chat" | "username"> | undefined, selfUserId: number | undefined): string | undefined {
  if (!chat?.username || isSavedMessages(chat.chat, selfUserId)) return undefined;
  return cleanHandle(chat.username);
}

function messageFromUsername(message: TelegramMessage): string | undefined {
  return cleanHandle(message.fromUsername);
}

function chatKindSubtitle(kind: ChatKind, saved: boolean, muted: boolean): string {
  const base = saved ? "Saved messages"
    : kind === "GroupChat" || kind === "Supergroup" ? "Group"
    : kind === "BroadcastChannel" ? "Channel"
    : "Direct message";
  return muted ? `${base} · Muted` : base;
}

function previewSenderOf(chat: TelegramChat, saved: boolean): string | undefined {
  const last = chat.lastMessage;
  if (last === undefined || saved) return undefined;
  if (last.out) return "You";
  if ((chat.kind === "GroupChat" || chat.kind === "Supergroup") && last.fromName) return last.fromName;
  return undefined;
}

function sameSender(previous: TelegramMessage | undefined, current: TelegramMessage): boolean {
  if (previous === undefined || previous.out !== current.out) return false;
  if (current.out) return true;
  if (previous.from !== undefined || current.from !== undefined) return previous.from === current.from;
  return previous.fromName === current.fromName;
}

function canGroupTelegram(a: TelegramMessage | undefined, b: TelegramMessage | undefined, dateA: string, dateB: string): boolean {
  if (a === undefined || b === undefined) return false;
  if (dateA !== dateB || !sameSender(a, b)) return false;
  return Math.abs(b.date - a.date) <= GROUP_WINDOW_SECONDS;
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
  const wait = auth.floodUntil > status.now ? `Too many attempts - wait ${Math.max(1, Math.ceil((auth.floodUntil - status.now) / 1000))}s.` : undefined;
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

function AccountMenu({
  owner,
  avatarSrc,
  onEditProfile,
  onNewChat,
  onSignOut,
}: {
  owner: Person | undefined;
  avatarSrc: string | undefined;
  onEditProfile: () => void;
  onNewChat: () => void;
  onSignOut: () => void;
}) {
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
        <MenuItem onSelect={onEditProfile}><UserPen aria-hidden />Edit profile</MenuItem>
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
  const activeValue = selected.tab === "FolderChats" ? `folder:${selected.folderId}` : selected.tab;
  const choose = (tab: Filter, folderId = 0) => {
    const event = { type: "chooseFilter", tab, folderId } as const;
    onClearQuery();
    if (desk.listCan(event)) run(runtime, (d) => d.list(event));
  };
  const selectValue = (next: string) => {
    if (next.startsWith("folder:")) {
      const folderId = Number(next.slice("folder:".length));
      if (Number.isInteger(folderId) && folderId > 0) choose("FolderChats", folderId);
      return;
    }
    if (next === "ArchivedChats") {
      choose("ArchivedChats", 0);
      return;
    }
    const tab = PRIMARY_FILTERS.find((one) => one.value === next);
    if (tab !== undefined) choose(tab.value, 0);
  };
  return (
    <Tabs value={activeValue} onValueChange={selectValue}>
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
        {list.folders.map((folder) => {
          const value = `folder:${folder.id}`;
          const active = selected.tab === "FolderChats" && selected.folderId === folder.id;
          return (
            <TabsTrigger
              key={value}
              value={value}
              onClick={(event) => {
                event.currentTarget.scrollIntoView?.({ block: "nearest", inline: "nearest" });
                if (active) choose("AllChats", 0);
                else choose("FolderChats", folder.id);
              }}
              className="flex-none shrink-0 snap-start px-3.5 whitespace-nowrap"
            >
              {folder.title}
            </TabsTrigger>
          );
        })}
        <TabsTrigger
          value="ArchivedChats"
          onClick={(event) => {
            event.currentTarget.scrollIntoView?.({ block: "nearest", inline: "nearest" });
            if (selected.tab === "ArchivedChats") choose("AllChats", 0);
            else choose("ArchivedChats", 0);
          }}
          className="flex-none shrink-0 snap-start px-3.5 whitespace-nowrap"
        >
          Archived
        </TabsTrigger>
      </TabsList>
    </Tabs>
  );
}

function Chats({ runtime, desk, shown, photos, onBack, onSignOut }: { runtime: TelegramRuntime; desk: Desk; shown: TelegramShown; photos: TelegramPhotos; onBack?: (() => void) | undefined; onSignOut: () => void }) {
  const [query, setQuery] = useState("");
  const [finding, setFinding] = useState(false);
  const [editingMe, setEditingMe] = useState(false);
  const [name, setName] = useState("");
  const { toast, notify } = useCopyToast(runtime);
  const { list } = shown;
  const { state } = list;
  const { chats } = list;
  const now = shown.status?.now ?? messagingClockNow(runtime, chats.reduce((max, one) => Math.max(max, (one.lastMessage?.date ?? 0) * 1000), 0));
  const owner = shown.status?.user;
  const selfUserId = owner?.id;
  const ownerPeer = owner === undefined ? "" : `user:${owner.id}`;
  const ownerAvatarSrc = photoSrc(photos, ownerPeer, photoVersionOf(shown, ownerPeer));
  const ownerLabel = owner === undefined ? "Account" : personName(owner);
  const openEditProfile = useCallback(() => {
    setEditingMe(true);
    if (ownerPeer !== "" && shown.meAbout === undefined) {
      run(runtime, (d) => d.loadProfile(ownerPeer));
    }
  }, [ownerPeer, runtime, shown.meAbout]);
  const searching = state.selected.query !== "";
  const conversation = shown.conversation.state;
  const entries = useMemo(() => chats.map((chat): ChatListEntry => {
    const saved = isSavedMessages(chat.chat, selfUserId);
    return {
      id: chat.chat,
      title: chatTitle(chat, chat.chat, selfUserId),
      kind: kinds[chat.kind],
      avatar: saved ? <SavedMessagesBadge /> : undefined,
      avatarSrc: saved ? undefined : photoSrc(photos, chat.chat, chat.photoVersion),
      time: chat.lastMessage ? listTimeOf(chat.lastMessage.date, now) : undefined,
      previewSender: previewSenderOf(chat, saved),
      preview: messagePreview(chat.lastMessage, chatHandle(chat, selfUserId)),
      muted: chat.muteUntil * 1000 > now,
      pinned: chat.pinned,
      unreadCount: chat.unread,
      mentionCount: chat.mentions,
      selectable: ConversationMachine.enabled(conversation, opening(chat)),
    };
  }), [chats, now, selfUserId, conversation, photos]);
  const openChat = useCallback((id: string) => {
    const chat = desk.shown.get().list.chats.find((one) => one.chat === id);
    if (chat !== undefined && desk.chatCan(opening(chat))) run(runtime, (d) => d.chat(opening(chat)));
  }, [runtime, desk]);
  return (
    <Screen
      as="div"
      title="Telegram"
      leading={backButton(onBack)}
      actions={(
        <div className="flex shrink-0 items-center gap-0.5">
          {owner !== undefined ? (
            <button
              type="button"
              aria-label="Edit profile"
              onClick={openEditProfile}
              className={cn(focusRing, "inline-flex size-10 shrink-0 items-center justify-center rounded-full transition-colors duration-fast ease-standard hover:bg-accent active:bg-accent")}
            >
              <Avatar name={ownerLabel} src={ownerAvatarSrc} size="sm" aria-hidden />
            </button>
          ) : null}
          <Button variant="ghost" size="icon" aria-label="New chat" onClick={() => setFinding(true)}>
            <SquarePen aria-hidden />
          </Button>
          <AccountMenu owner={owner} avatarSrc={ownerAvatarSrc} onEditProfile={openEditProfile} onNewChat={() => setFinding(true)} onSignOut={onSignOut} />
        </div>
      )}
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
        <ChatList aria-label="Telegram chats" dividers entries={entries} onSelect={openChat} />
      )}
      {searching && (shown.found?.messages.length ?? 0) > 0 ? (
        <ul aria-label="Messages" className="flex flex-col divide-y divide-border/50">
          {shown.found?.messages.map((message) => {
            const chat = shown.found?.chats.find((one) => one.chat === message.chat);
            const saved = isSavedMessages(message.chat, selfUserId);
            const opens = { type: "openChat", chat: message.chat, kind: chat?.kind ?? "DirectMessage", canPost: chat?.canPost ?? true, front: true } as const;
            return (
              <li key={`${message.chat}:${message.id}`}>
                <ConversationRow
                  title={chatTitle(chat, message.chat, selfUserId, message.fromName)}
                  kind={kinds[opens.kind]}
                  avatar={saved ? <SavedMessagesBadge /> : undefined}
                  avatarSrc={saved ? undefined : photoSrc(photos, message.chat, photoVersionOf(shown, message.chat))}
                  preview={messagePreview(message)}
                  time={listTimeOf(message.date, now)}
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
      <EditOwnProfileSheet
        open={editingMe}
        owner={owner}
        avatarSrc={ownerAvatarSrc}
        meAbout={shown.meAbout}
        onSave={async (input) => {
          const outcome = await runtime.runPromise(desk.updateMeProfile(input));
          if (outcome.ok) notify("Profile updated");
          return outcome;
        }}
        onClose={() => setEditingMe(false)}
      />
      <CopyToast message={toast} />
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
        className="bottom-0"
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

function InChatSearchBar({
  query,
  searching,
  matches,
  nowMs,
  chatTitle,
  onQueryChange,
  onSelectMatch,
  onClose,
}: {
  query: string;
  searching: boolean;
  matches: readonly TelegramMessage[] | undefined;
  nowMs: number;
  chatTitle: string;
  onQueryChange: (next: string) => void;
  onSelectMatch: (message: TelegramMessage) => void;
  onClose: () => void;
}) {
  const trimmed = query.trim();
  const hits = matches ?? [];
  return (
    <div data-alpha-telegram-chat-search="" className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 flex-col gap-2 border-b border-border/60 bg-background px-3 py-2">
      <div className="flex items-center gap-1.5">
        <div className="min-w-0 flex-1">
          <SearchField
            aria-label="Search in chat"
            placeholder="Search in chat"
            clearLabel="Clear chat search"
            value={query}
            onValueChange={onQueryChange}
          />
        </div>
        <Button variant="ghost" size="icon" aria-label="Close chat search" onClick={onClose}>
          <X aria-hidden />
        </Button>
      </div>
      {trimmed !== "" ? (
        searching ? (
          <div className="flex justify-center py-2"><Spinner size="sm" label="Searching messages" /></div>
        ) : hits.length === 0 ? (
          <p className="px-2 pb-1 text-xs text-muted-foreground">No matching messages</p>
        ) : (
          <div className="max-h-52 overflow-y-auto overscroll-contain">
            <ListGroup aria-label="Chat search results">
              {hits.map((match) => (
                <ListRow
                  key={match.id}
                  title={match.out ? "You" : match.fromName ?? chatTitle}
                  detail={messagePreview(match, "Message")}
                  trailing={listTimeOf(match.date, nowMs)}
                  onClick={() => onSelectMatch(match)}
                />
              ))}
            </ListGroup>
          </div>
        )
      ) : null}
    </div>
  );
}

/** A chat's messages, as the conversation's `state` allows acting on them; typing in the composer draws none of it again. */
const Timeline = memo(function Timeline({
  runtime, desk, shown, state, messages, photos, media, title, highlightedId, pinnedId, richTextHandlers, pendingBotButtonKey, onBotCallback, onOpenWebApp, onSwitchInline, onCopy, onForward, onPin, onEdit, onJump, onOpenPhoto, onOpenDocument, onOpenSender,
}: {
  runtime: TelegramRuntime;
  desk: Desk;
  shown: TelegramShown;
  state: ChatState;
  messages: readonly TelegramMessage[];
  photos: TelegramPhotos;
  media: TelegramMedia;
  title: string;
  highlightedId: number | undefined;
  pinnedId: number | undefined;
  richTextHandlers: RichTextHandlers;
  pendingBotButtonKey: string | undefined;
  onBotCallback: (messageId: number, data: string, buttonKey: string) => void;
  onOpenWebApp: (title: string, url: string) => void;
  onSwitchInline: (query: string, samePeer: boolean) => void;
  onCopy: (message: TelegramMessage) => void;
  onForward: (message: TelegramMessage) => void;
  onPin: (message: TelegramMessage, unpin: boolean) => void;
  onEdit: (id: number) => void;
  onJump: (id: number, sender: string) => void;
  onOpenPhoto: (src: string, name: string) => void;
  onOpenDocument: (message: TelegramMessage) => void;
  onOpenSender: (message: TelegramMessage) => void;
}) {
  const byId = new Map(messages.map((message) => [message.id, message]));
  const isGroup = state.kind === "GroupChat" || state.kind === "Supergroup";
  const nowMs = shown.status?.now ?? messagingClockNow(runtime, messages.reduce((max, one) => Math.max(max, one.date * 1000), 0));
  const dateLabels = messages.map((message) => formatDateDivider(message.date * 1000, nowMs));
  const sender = (one: TelegramMessage) => one.out ? "You" : one.fromName ?? title;
  const rows = messages.map((message, index): ChatTimelineMessage => {
    const quoted = message.replyTo === undefined ? undefined : byId.get(message.replyTo);
    const attachment = message.media;
    const extras = stage3ExtrasFor(message, shown.stage3ByMessage);
    const inlineRows = extras?.replyMarkup?.kind === "inline" ? extras.replyMarkup.rows : undefined;
    const hasStage3 = hasRichTextContent(message.text, extras?.entities) || extras?.webPage !== undefined || (inlineRows !== undefined && inlineRows.length > 0);
    const mediaEntry = media.get(mediaKey(state.chat, message.id));
    const mediaNode = attachment === undefined ? undefined : (
      <MessageMediaView
        media={attachment}
        entry={mediaEntry}
        onRetry={() => run(runtime, (d) => d.readMedia(state.chat, message.id, attachment.id))}
        onOpenPhoto={onOpenPhoto}
        onOpenDocument={() => onOpenDocument(message)}
      />
    );
    const renderedMedia = hasStage3 ? (
      <div className="flex min-w-0 flex-col gap-1">
        {mediaNode}
        {message.text !== "" ? (
          <RichText text={message.text} entities={extras?.entities} inverted={message.out} handlers={richTextHandlers} />
        ) : null}
        {extras?.webPage !== undefined ? (
          <WebPageEmbed webPage={extras.webPage} thumbnailEntry={mediaEntry} inverted={message.out} />
        ) : null}
        {inlineRows !== undefined && inlineRows.length > 0 ? (
          <BotInlineKeyboard
            messageId={message.id}
            rows={inlineRows}
            pendingButtonKey={pendingBotButtonKey}
            inverted={message.out}
            onCallback={onBotCallback}
            onOpenWebApp={onOpenWebApp}
            onSwitchInline={onSwitchInline}
          />
        ) : null}
      </div>
    ) : mediaNode;
    const dateLabel = dateLabels[index] ?? "";
    const previous = index > 0 ? messages[index - 1] : undefined;
    const next = index + 1 < messages.length ? messages[index + 1] : undefined;
    const prevDate = index > 0 ? (dateLabels[index - 1] ?? "") : "";
    const nextDate = index + 1 < messages.length ? (dateLabels[index + 1] ?? "") : "";
    const showGroupIdentity = isGroup && !message.out;
    const senderAvatar = showGroupIdentity && message.from !== undefined
      ? photoSrc(photos, message.from, photoVersionOf(shown, message.from))
      : undefined;
    return {
      id: message.id,
      sender: sender(message),
      avatarSrc: senderAvatar,
      grouped: canGroupTelegram(previous, message, prevDate, dateLabel),
      groupedAfter: canGroupTelegram(message, next, dateLabel, nextDate),
      showAvatar: showGroupIdentity,
      showSender: showGroupIdentity,
      dateLabel: dateLabel || undefined,
      own: message.out,
      status: message.out ? "sent" : undefined,
      time: timeOf(message.date),
      body: hasStage3 ? "" : message.text,
      media: renderedMedia,
      edited: message.editDate !== undefined,
      pinned: pinnedId === message.id,
      quoteSender: quoted === undefined ? undefined : sender(quoted),
      quoteExcerpt: messagePreview(quoted),
      quoteId: quoted?.id,
      highlighted: highlightedId === message.id,
      reactions: message.reactions.map((reaction) => ({ emoji: reaction.emoji, count: reaction.count, reacted: reaction.chosen })),
      canOpenSender: showGroupIdentity && message.from !== undefined,
      canReply: ConversationMachine.enabled(state, { type: "setReply", msg: message.id }),
      canCopy: message.text !== "",
      canForward: true,
      canPin: state.canPost || state.kind === "DirectMessage",
      excerpt: messagePreview(message),
      canReact: ConversationMachine.enabled(state, { type: "react", msg: message.id, emoji: QUICK_REACTION }),
      canEdit: message.out && message.text !== "" && ConversationMachine.enabled(state, { type: "edit", msg: message.id, text: message.text }),
      canRemove: ConversationMachine.enabled(state, { type: "askDelete", msg: message.id }),
    };
  });
  const reply = useCallback((msg: number) => run(runtime, (d) => d.chat({ type: "setReply", msg })), [runtime]);
  const copyMessage = useCallback((msgId: number) => {
    const target = messages.find((one) => one.id === msgId);
    if (target !== undefined && target.text !== "") onCopy(target);
  }, [messages, onCopy]);
  const forwardMessage = useCallback((msgId: number) => {
    const target = messages.find((one) => one.id === msgId);
    if (target !== undefined) onForward(target);
  }, [messages, onForward]);
  const pinMessage = useCallback((msgId: number, unpin: boolean) => {
    const target = messages.find((one) => one.id === msgId);
    if (target !== undefined) onPin(target, unpin);
  }, [messages, onPin]);
  const react = useCallback((msg: number, emoji: string) => {
    const event = { type: "react", msg, emoji } as const;
    if (desk.chatCan(event)) run(runtime, (d) => d.chat(event));
  }, [runtime, desk]);
  const remove = useCallback((msg: number) => run(runtime, (d) => d.chat({ type: "askDelete", msg })), [runtime]);
  const handleOpenSender = useCallback((msgId: number) => {
    const target = messages.find((one) => one.id === msgId);
    if (target !== undefined) onOpenSender(target);
  }, [messages, onOpenSender]);
  return (
    <ChatTimeline
      role="log"
      aria-label="Telegram messages"
      layout="bubble"
      actionPresentation="sheet"
      messages={rows}
      onReply={reply}
      onCopy={copyMessage}
      onForward={forwardMessage}
      onPin={pinMessage}
      onReact={react}
      onEdit={onEdit}
      onDelete={remove}
      onJumpToQuote={onJump}
      onOpenSender={handleOpenSender}
    />
  );
});

function ChannelFooter({
  canToggleMute,
  muted,
  onAskAlpha,
  onToggleMute,
}: {
  canToggleMute: boolean;
  muted: boolean;
  onAskAlpha: () => void;
  onToggleMute: () => void;
}) {
  return (
    <div
      ref={coversDock}
      data-alpha-channel-footer=""
      className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 bg-background px-[3.9%] pt-1.5 pb-[max(clamp(1.25rem,5.5vw,1.5rem),calc(var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))+0.625rem))] in-data-[alpha-surface=app]:pb-2"
    >
      <div className="flex min-h-[clamp(3.75rem,16vw,4.25rem)] items-center gap-1.5 rounded-dock bg-secondary py-1.5 pr-2 pl-2.25 shadow-dock dark:shadow-dock-dark">
        <Button
          size="icon"
          aria-label="Ask Alpha"
          className="size-11 shrink-0 overflow-hidden rounded-full bg-alpha text-alpha-foreground hover:bg-alpha/90"
          onClick={onAskAlpha}
        >
          <Mark aria-hidden className="size-[118%]" />
        </Button>
        {canToggleMute ? (
          <Button
            variant="ghost"
            className="min-h-11 flex-1 rounded-full text-sm font-medium text-foreground"
            onClick={onToggleMute}
          >
            {muted ? <Bell aria-hidden className="size-4" /> : <BellOff aria-hidden className="size-4" />}
            <span>{muted ? "Unmute" : "Mute"}</span>
          </Button>
        ) : (
          <span className="flex-1 text-center text-sm text-muted-foreground">Broadcast channel</span>
        )}
      </div>
    </div>
  );
}

function ChatHeaderTitle({
  title,
  subtitle,
  saved,
  avatarSrc,
  onOpenProfile,
}: {
  title: string;
  subtitle: string | undefined;
  saved: boolean;
  avatarSrc: string | undefined;
  onOpenProfile: () => void;
}) {
  return (
    <button
      type="button"
      aria-label={`Open ${title} profile`}
      onClick={onOpenProfile}
      className={cn(
        focusRing,
        "inline-flex min-h-11 min-w-0 flex-1 items-center gap-2.5 rounded-xl px-1.5 py-1 text-left transition-colors duration-fast ease-standard hover:bg-accent/60 active:bg-accent",
      )}
    >
      {saved ? <SavedMessagesBadge size="sm" /> : <Avatar size="sm" name={title} src={avatarSrc} aria-hidden />}
      <span className="flex min-w-0 flex-1 flex-col">
        <span className="truncate text-base leading-snug font-semibold text-foreground">{title}</span>
        {subtitle ? <span className="truncate text-xs leading-tight text-muted-foreground">{subtitle}</span> : null}
      </span>
    </button>
  );
}

function ChatOptionsMenu({
  canToggleMute,
  muted,
  onOpenSearch,
  onToggleMute,
}: {
  canToggleMute: boolean;
  muted: boolean;
  onOpenSearch: () => void;
  onToggleMute: () => void;
}) {
  return (
    <Menu>
      <MenuTrigger asChild>
        <Button variant="ghost" size="icon" aria-label="Chat options"><Ellipsis aria-hidden /></Button>
      </MenuTrigger>
      <MenuContent sideOffset={8}>
        <MenuItem onSelect={onOpenSearch}>
          <Search aria-hidden />
          <span>Search in chat</span>
        </MenuItem>
        {canToggleMute ? (
          <MenuItem onSelect={onToggleMute}>
            {muted ? <Bell aria-hidden /> : <BellOff aria-hidden />}
            <span>{muted ? "Unmute chat" : "Mute chat"}</span>
          </MenuItem>
        ) : null}
      </MenuContent>
    </Menu>
  );
}

function senderProfileTarget(
  message: TelegramMessage,
  shown: TelegramShown,
  photos: TelegramPhotos,
  selfUserId: number | undefined,
): TelegramProfileTarget | undefined {
  const peer = message.from;
  if (peer === undefined) return undefined;
  const knownChat = shown.list.chats.find((one) => one.chat === peer) ?? shown.found?.chats.find((one) => one.chat === peer);
  const senderSaved = isSavedMessages(peer, selfUserId);
  const senderName = message.fromName ?? knownChat?.title ?? peer;
  const senderHandle = messageFromUsername(message) ?? chatHandle(knownChat, selfUserId);
  return {
    kind: "sender",
    peer,
    name: senderSaved ? "Saved Messages" : senderName,
    handle: senderHandle,
    avatarSrc: senderSaved ? undefined : photoSrc(photos, peer, photoVersionOf(shown, peer)),
    saved: senderSaved,
    subtitle: senderSaved ? "Saved messages" : peer.startsWith("user:") ? "Telegram user" : "Telegram peer",
  };
}

function ChatFooter({
  runtime,
  desk,
  state,
  title,
  avatarSrc,
  composable,
  muted,
  muting,
  draft,
  editing,
  replying,
  botCommands,
  activeBotMarkup,
  commandsOpen,
  botKeyboardCollapsed,
  onToggleCommands,
  onSelectCommand,
  onCloseCommands,
  onToggleBotKeyboard,
  onDismissBotMarkup,
  onPressBotKey,
  onDraftChange,
  onClearEdit,
  onOpenAlpha,
  onOpenAttach,
}: {
  runtime: TelegramRuntime;
  desk: Desk;
  state: TelegramShown["conversation"]["state"];
  title: string;
  avatarSrc: string | undefined;
  composable: boolean;
  muted: boolean;
  muting: { readonly type: "toggleMute"; readonly chat: string; readonly muted: boolean };
  draft: string;
  editing: { readonly id: number; readonly text: string } | undefined;
  replying: TelegramMessage | undefined;
  botCommands: readonly TelegramBotCommand[];
  activeBotMarkup: ActiveBotComposerMarkup | undefined;
  commandsOpen: boolean;
  botKeyboardCollapsed: boolean;
  onToggleCommands: () => void;
  onSelectCommand: (command: TelegramBotCommand) => void;
  onCloseCommands: () => void;
  onToggleBotKeyboard: () => void;
  onDismissBotMarkup: () => void;
  onPressBotKey: (text: string) => void;
  onDraftChange: (value: string) => void;
  onClearEdit: () => void;
  onOpenAlpha: () => void;
  onOpenAttach: () => void;
}) {
  if (!composable) {
    return (
      <ChannelFooter
        canToggleMute={desk.listCan(muting)}
        muted={muted}
        onAskAlpha={onOpenAlpha}
        onToggleMute={() => run(runtime, (d) => d.list(muting))}
      />
    );
  }
  const text = draft.trim();
  const sending = editing !== undefined ? { type: "edit", msg: editing.id, text } as const : { type: "send", text } as const;
  const slashPrefix = draft.startsWith("/") && !draft.includes(" ") ? draft : "";
  const showCommandsPopover = botCommands.length > 0 && (commandsOpen || slashPrefix !== "");
  const composerPlaceholder = editing ? "Edit message" : (activeBotMarkup?.placeholder ?? "Message");
  return (
    <>
      <BotCommandMenu
        commands={botCommands}
        open={showCommandsPopover}
        filterQuery={slashPrefix}
        onSelect={onSelectCommand}
        onClose={onCloseCommands}
      />
      {botCommands.length > 0 ? (
        <div className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 items-center justify-between px-3 pt-1">
          <button
            type="button"
            aria-expanded={showCommandsPopover}
            onClick={onToggleCommands}
            className={cn(
              focusRing,
              "inline-flex items-center gap-1.5 rounded-full border border-border/70 bg-secondary/70 px-2.5 py-1 text-xs font-medium text-foreground transition-colors duration-fast ease-standard hover:bg-accent",
            )}
          >
            <Terminal aria-hidden className="size-3.5 text-primary" />
            <span>/ Commands</span>
          </button>
        </div>
      ) : null}
      {activeBotMarkup !== undefined ? (
        <BotReplyKeyboardTray
          markup={activeBotMarkup}
          collapsed={botKeyboardCollapsed}
          sending={state.op.outcome === "Sent"}
          onToggleCollapse={onToggleBotKeyboard}
          onDismiss={onDismissBotMarkup}
          onPressKey={onPressBotKey}
        />
      ) : null}
      <ChatComposer
        unified
        onSwapTarget={onOpenAlpha}
        onAttach={onOpenAttach}
        attachLabel="Attach media"
        targetAvatar={{ name: title, src: avatarSrc }}
        value={draft}
        onValueChange={onDraftChange}
        placeholder={composerPlaceholder}
        label={editing ? "Edit message" : "Message"}
        context={editing
          ? { kind: "edit", excerpt: editing.text }
          : replying ? { kind: "reply", sender: replying.out ? "You" : replying.fromName ?? title, excerpt: messagePreview(replying, "") ?? "" } : undefined}
        onCancelContext={editing
          ? () => { onClearEdit(); onDraftChange(""); }
          : desk.chatCan({ type: "clearReply" }) ? () => run(runtime, (d) => d.chat({ type: "clearReply" })) : undefined}
        sending={state.op.outcome === "Sent"}
        sendLabel={editing ? "Save edit" : "Send"}
        onSend={desk.chatCan(sending) ? () => {
          onDraftChange("");
          onClearEdit();
          run(runtime, (d) => d.chat(sending));
        } : undefined}
      />
    </>
  );
}

function ChatOverlays({
  runtime,
  desk,
  shown,
  photos,
  media,
  title,
  selfUserId,
  ownerPeer,
  muted,
  muting,
  profile,
  canMessageProfile,
  forwarding,
  attaching,
  replying,
  toast,
  photoPreview,
  openedDocument,
  miniApp,
  callbackAlert,
  onCloseProfile,
  onOpenPeerDm,
  onCopyHandle,
  onForward,
  onCloseForward,
  onSendMedia,
  onCloseAttach,
  onClosePhotoPreview,
  onCloseDocument,
  onCloseMiniApp,
  onCloseCallbackAlert,
}: {
  runtime: TelegramRuntime;
  desk: Desk;
  shown: TelegramShown;
  photos: TelegramPhotos;
  media: TelegramMedia;
  title: string;
  selfUserId: number | undefined;
  ownerPeer: string;
  muted: boolean;
  muting: { readonly type: "toggleMute"; readonly chat: string; readonly muted: boolean };
  profile: TelegramProfileTarget | undefined;
  canMessageProfile: boolean;
  forwarding: TelegramMessage | undefined;
  attaching: boolean;
  replying: TelegramMessage | undefined;
  toast: string | undefined;
  photoPreview: { readonly src: string; readonly name: string } | undefined;
  openedDocument: { readonly chat: string; readonly messageId: number; readonly media: TelegramMessageMedia } | undefined;
  miniApp: MiniAppSession | undefined;
  callbackAlert: string | undefined;
  onCloseProfile: () => void;
  onOpenPeerDm: (peer: string, peerHandle?: string) => void;
  onCopyHandle: (value: string) => void;
  onForward: Parameters<typeof ForwardMessageSheet>[0]["onForward"];
  onCloseForward: () => void;
  onSendMedia: Parameters<typeof AttachMediaSheet>[0]["onSend"];
  onCloseAttach: () => void;
  onClosePhotoPreview: () => void;
  onCloseDocument: () => void;
  onCloseMiniApp: () => void;
  onCloseCallbackAlert: () => void;
}) {
  const { conversation, list } = shown;
  const { state } = conversation;
  const forwardSender = forwarding === undefined ? title : (forwarding.out ? "You" : forwarding.fromName ?? title);
  return (
    <>
      <PeerProfileSheet
        target={profile}
        loaded={shown.profile}
        loading={shown.profileLoading}
        error={shown.profileError}
        photos={photos}
        selfPeer={ownerPeer}
        canMessage={canMessageProfile}
        canToggleMute={desk.listCan(muting)}
        muted={muted}
        onMessagePeer={onOpenPeerDm}
        onCopyHandle={onCopyHandle}
        onToggleMute={() => run(runtime, (d) => d.list(muting))}
        onLoadMoreMembers={(peer, offset) => run(runtime, (d) => d.loadProfile(peer, { append: true, offset }))}
        onRetry={(peer) => run(runtime, (d) => d.loadProfile(peer))}
        onClose={onCloseProfile}
      />
      <ForwardMessageSheet
        message={forwarding}
        senderName={forwardSender}
        chats={list.chats}
        photos={photos}
        selfUserId={selfUserId}
        onForward={onForward}
        onClose={onCloseForward}
      />
      <AttachMediaSheet
        open={attaching}
        chatTitle={title}
        replySender={replying === undefined ? undefined : (replying.out ? "You" : replying.fromName ?? title)}
        replyExcerpt={replying === undefined ? undefined : messagePreview(replying)}
        onSend={onSendMedia}
        onClose={onCloseAttach}
      />
      <CopyToast message={toast} />
      <AssistantPhotoPreview
        open={photoPreview !== undefined}
        onOpenChange={(open) => { if (!open) onClosePhotoPreview(); }}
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
        onClose={onCloseDocument}
      />
      <MiniAppSheet session={miniApp} onClose={onCloseMiniApp} />
      <Sheet open={callbackAlert !== undefined} onOpenChange={(open) => { if (!open) onCloseCallbackAlert(); }}>
        <SheetContent
          title={title}
          closeLabel="Close bot alert"
          className="bottom-0"
          actions={<Button variant="primary" onClick={onCloseCallbackAlert}>OK</Button>}
        >
          {callbackAlert !== undefined ? (
            <p data-alpha-telegram-bot-alert="" className="text-sm leading-relaxed wrap-anywhere whitespace-pre-line text-foreground">
              {callbackAlert}
            </p>
          ) : null}
        </SheetContent>
      </Sheet>
      <ConfirmDialog
        open={state.deleteReview.showing}
        title="Delete message?"
        confirmLabel="Delete"
        destructive
        onConfirm={() => { if (desk.chatCan({ type: "confirmDelete" })) run(runtime, (d) => d.chat({ type: "confirmDelete" })); }}
        onCancel={() => { if (desk.chatCan({ type: "dismissDelete" })) run(runtime, (d) => d.chat({ type: "dismissDelete" })); }}
      />
    </>
  );
}

function useChatStage2Actions({
  runtime,
  desk,
  chatId,
  replyTo,
  selfUserId,
  forwarding,
  notify,
}: {
  runtime: TelegramRuntime;
  desk: Desk;
  chatId: string;
  replyTo: number;
  selfUserId: number | undefined;
  forwarding: TelegramMessage | undefined;
  notify: (message: string) => void;
}) {
  const [pinBusy, setPinBusy] = useState(false);
  const [pinNotice, setPinNotice] = useState<string | undefined>(undefined);
  const openPeerDm = useCallback((peer: string, peerHandle?: string) => {
    run(runtime, (d) => Effect.gen(function* () {
      if (d.chatCan({ type: "closeChat" })) yield* d.chat({ type: "closeChat" });
      const openDirect = { type: "openChat", chat: peer, kind: "DirectMessage", canPost: true, front: true } as const;
      if (d.chatCan(openDirect)) {
        yield* d.chat(openDirect);
      } else if (peerHandle) {
        yield* d.findPerson(peerHandle);
      }
    }));
  }, [runtime]);
  const handlePinMessage = useCallback((message: TelegramMessage, unpin: boolean) => {
    if (pinBusy) return;
    setPinBusy(true);
    setPinNotice(undefined);
    void runtime.runPromise(desk.pin({ chat: chatId, message: message.id, unpin })).then((result) => {
      setPinBusy(false);
      if (result.outcome === "delivered") {
        if (!result.pinned) notify("Unpinned message");
        return;
      }
      setPinNotice(result.outcome === "unknown"
        ? "Telegram didn't confirm pinning. Check the chat before trying again."
        : (result.reason || (unpin ? "Couldn't unpin message." : "Couldn't pin message.")));
    });
  }, [chatId, desk, notify, pinBusy, runtime]);
  const handleForwardTo = useCallback(async (targetChat: TelegramChat, dropAuthor: boolean) => {
    if (forwarding === undefined) return { outcome: "not-delivered" as const, messages: [], reason: "No message selected." };
    const result = await runtime.runPromise(desk.forward({
      fromChat: chatId,
      toChat: targetChat.chat,
      messages: [forwarding.id],
      dropAuthor,
    }));
    if (result.outcome === "delivered") {
      notify(`Forwarded to ${chatTitle(targetChat, targetChat.chat, selfUserId)}`);
    }
    return result;
  }, [chatId, desk, forwarding, notify, runtime, selfUserId]);
  const handleSendMedia = useCallback(async (upload: PreparedMediaUpload, caption: string) => {
    const result = await runtime.runPromise(desk.sendMedia({
      chat: chatId,
      kind: upload.kind,
      mime: upload.mime,
      base64: upload.base64,
      fileName: upload.fileName,
      ...(caption === "" ? {} : { caption }),
      ...(replyTo > 0 ? { replyTo } : {}),
      ...(upload.duration === undefined ? {} : { duration: upload.duration }),
    }));
    if (result.outcome === "delivered") {
      notify(upload.kind === "photo" ? "Sent photo" : upload.kind === "voice" ? "Sent voice note" : "Sent file");
    }
    return result;
  }, [chatId, desk, notify, replyTo, runtime]);
  return { pinBusy, pinNotice, openPeerDm, handlePinMessage, handleForwardTo, handleSendMedia };
}

function useChatStage3Actions({
  runtime,
  desk,
  shown,
  photos,
  chatId,
  selfUserId,
  botHandle,
  composable,
  activeBotMarkup,
  setDraft,
  setSearchingInChat,
  setChatQuery,
  openProfileTarget,
  notify,
  copy,
}: {
  runtime: TelegramRuntime;
  desk: Desk;
  shown: TelegramShown;
  photos: TelegramPhotos;
  chatId: string;
  selfUserId: number | undefined;
  botHandle: string | undefined;
  composable: boolean;
  activeBotMarkup: ActiveBotComposerMarkup | undefined;
  setDraft: (value: string) => void;
  setSearchingInChat: (open: boolean) => void;
  setChatQuery: (query: string) => void;
  openProfileTarget: (target: TelegramProfileTarget) => void;
  notify: (message: string) => void;
  copy: (text: string, label?: string) => void;
}) {
  const [pendingBotButtonKey, setPendingBotButtonKey] = useState<string | undefined>(undefined);
  const [callbackAlert, setCallbackAlert] = useState<string | undefined>(undefined);
  const [miniApp, setMiniApp] = useState<MiniAppSession | undefined>(undefined);
  const [commandsOpen, setCommandsOpen] = useState(false);
  const [dismissedMarkupId, setDismissedMarkupId] = useState<number | undefined>(undefined);
  const [botKeyboardCollapsed, setBotKeyboardCollapsed] = useState(false);

  const visibleBotMarkup = activeBotMarkup !== undefined && dismissedMarkupId !== activeBotMarkup.messageId
    ? activeBotMarkup
    : undefined;

  const handleBotCallback = useCallback((messageId: number, data: string, buttonKey: string) => {
    if (pendingBotButtonKey !== undefined) return;
    setPendingBotButtonKey(buttonKey);
    void runtime.runPromise(desk.pressBotCallback(chatId, messageId, data)).then((outcome) => {
      setPendingBotButtonKey(undefined);
      if (!outcome.ok) {
        notify(outcome.message);
        return;
      }
      if (outcome.answer.alert && outcome.answer.message) {
        setCallbackAlert(outcome.answer.message);
      } else if (outcome.answer.message) {
        notify(outcome.answer.message);
      }
      if (outcome.answer.url) {
        const safeUrl = parseSafeHttpUrl(outcome.answer.url);
        if (safeUrl !== undefined) window.open(safeUrl, "_blank", "noopener,noreferrer");
      }
    });
  }, [chatId, desk, notify, pendingBotButtonKey, runtime]);

  const handleOpenWebApp = useCallback((appTitle: string, url: string) => {
    setMiniApp({ title: appTitle, loading: true });
    void runtime.runPromise(desk.requestWebApp({ chat: chatId, url })).then((outcome) => {
      setMiniApp(outcome.ok
        ? { title: appTitle, url: outcome.url }
        : { title: appTitle, error: outcome.message });
    });
  }, [chatId, desk, runtime]);

  const handleSwitchInline = useCallback((query: string) => {
    const prefix = botHandle ? `${botHandle} ` : "";
    setDraft(`${prefix}${query}`.trimStart());
    notify("Inserted inline query");
  }, [botHandle, notify, setDraft]);

  const handleCommandAction = useCallback((command: string) => {
    const normalized = command.startsWith("/") ? command : `/${command}`;
    setCommandsOpen(false);
    if (composable && desk.chatCan({ type: "send", text: normalized })) {
      setDraft("");
      run(runtime, (d) => d.chat({ type: "send", text: normalized }));
      return;
    }
    setDraft(normalized);
  }, [composable, desk, runtime, setDraft]);

  const handlePressBotKey = useCallback((text: string) => {
    if (!composable || !desk.chatCan({ type: "send", text })) return;
    if (visibleBotMarkup?.singleUse) setDismissedMarkupId(visibleBotMarkup.messageId);
    run(runtime, (d) => d.chat({ type: "send", text }));
  }, [composable, desk, runtime, visibleBotMarkup]);

  const richTextHandlers = useMemo<RichTextHandlers>(() => ({
    onMentionClick: (mentionHandle) => {
      const bare = mentionHandle.replace(/^@+/u, "").toLowerCase();
      const known = shown.list.chats.find((one) => one.username?.toLowerCase() === bare)
        ?? shown.found?.chats.find((one) => one.username?.toLowerCase() === bare);
      if (known !== undefined) {
        const isSelf = isSavedMessages(known.chat, selfUserId);
        openProfileTarget({
          kind: known.chat === chatId ? "chat" : "sender",
          peer: known.chat,
          name: chatTitle(known, known.chat, selfUserId),
          handle: chatHandle(known, selfUserId) ?? cleanHandle(bare),
          avatarSrc: isSelf ? undefined : photoSrc(photos, known.chat, photoVersionOf(shown, known.chat)),
          saved: isSelf,
          subtitle: known.chat.startsWith("user:") ? "Telegram user" : "Telegram peer",
        });
        return;
      }
      run(runtime, (d) => d.findPerson(mentionHandle));
    },
    onMentionUserClick: (userId, label) => {
      const peer = `user:${userId}`;
      const known = shown.list.chats.find((one) => one.chat === peer) ?? shown.found?.chats.find((one) => one.chat === peer);
      const isSelf = isSavedMessages(peer, selfUserId);
      openProfileTarget({
        kind: peer === chatId ? "chat" : "sender",
        peer,
        name: isSelf ? "Saved Messages" : (known?.title ?? (label || peer)),
        handle: chatHandle(known, selfUserId),
        avatarSrc: isSelf ? undefined : photoSrc(photos, peer, photoVersionOf(shown, peer)),
        saved: isSelf,
        subtitle: isSelf ? "Saved messages" : "Telegram user",
      });
    },
    onCommandClick: handleCommandAction,
    onHashtagClick: (tag) => {
      setSearchingInChat(true);
      setChatQuery(tag);
      run(runtime, (d) => d.searchChat(chatId, tag));
    },
    onCopyCode: (code) => copy(code, "Copied code"),
  }), [chatId, copy, handleCommandAction, openProfileTarget, photos, runtime, selfUserId, setChatQuery, setSearchingInChat, shown]);

  return {
    pendingBotButtonKey,
    callbackAlert,
    miniApp,
    commandsOpen,
    botKeyboardCollapsed,
    visibleBotMarkup,
    richTextHandlers,
    setCallbackAlert,
    setMiniApp,
    setCommandsOpen,
    setDismissedMarkupId,
    setBotKeyboardCollapsed,
    handleBotCallback,
    handleOpenWebApp,
    handleSwitchInline,
    handleCommandAction,
    handlePressBotKey,
  };
}

function Chat({ runtime, desk, shown, photos, media }: { runtime: TelegramRuntime; desk: Desk; shown: TelegramShown; photos: TelegramPhotos; media: TelegramMedia }) {
  const [draft, setDraft] = useState("");
  const [editing, setEditing] = useState<{ readonly id: number; readonly text: string } | undefined>(undefined);
  const [photoPreview, setPhotoPreview] = useState<{ readonly src: string; readonly name: string } | undefined>(undefined);
  const [openedDocument, setOpenedDocument] = useState<{ readonly chat: string; readonly messageId: number; readonly media: TelegramMessageMedia } | undefined>(undefined);
  const [profile, setProfile] = useState<TelegramProfileTarget | undefined>(undefined);
  const [forwarding, setForwarding] = useState<TelegramMessage | undefined>(undefined);
  const [attaching, setAttaching] = useState(false);
  const [searchingInChat, setSearchingInChat] = useState(false);
  const [chatQuery, setChatQuery] = useState("");
  const { toast, notify, copy } = useCopyToast(runtime);
  const { conversation, list } = shown;
  const { state } = conversation;
  const selfUserId = shown.status?.user?.id;
  const ownerPeer = selfUserId === undefined ? "" : `user:${selfUserId}`;
  const saved = isSavedMessages(state.chat, selfUserId);
  const row = list.chats.find((one) => one.chat === state.chat) ?? shown.found?.chats.find((one) => one.chat === state.chat);
  const person = shown.person;
  const title = chatTitle(row, state.chat, selfUserId, person !== undefined && state.chat === `user:${person.id}` ? personName(person) : undefined);
  const handle = chatHandle(row, selfUserId);
  const avatarSrc = saved ? undefined : photoSrc(photos, state.chat, photoVersionOf(shown, state.chat));
  const muted = (row?.muteUntil ?? 0) * 1000 > (shown.status?.now ?? 0) || list.state.mutedChats.includes(state.chat);
  const muting = { type: "toggleMute", chat: state.chat, muted: !muted } as const;
  const composable = ConversationMachine.composable(state);
  const messages = useMemo(() => [...conversation.messages].reverse(), [conversation.messages]);
  const pinnedId = shown.pinnedByChat[state.chat];
  const pinnedMessage = pinnedId === undefined ? undefined : messages.find((one) => one.id === pinnedId);
  const { pinBusy, pinNotice, openPeerDm, handlePinMessage, handleForwardTo, handleSendMedia } = useChatStage2Actions({
    runtime,
    desk,
    chatId: state.chat,
    replyTo: state.replyTo,
    selfUserId,
    forwarding,
    notify,
  });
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
  const openProfileTarget = useCallback((target: TelegramProfileTarget) => {
    setProfile(target);
    run(runtime, (d) => d.loadProfile(target.peer));
  }, [runtime]);
  const closeProfile = useCallback(() => {
    setProfile(undefined);
    run(runtime, (d) => d.clearProfile());
  }, [runtime]);
  const botCommands = shown.botCommandsByChat[state.chat] ?? [];
  const activeBotMarkup = useMemo(() => activeBotComposerMarkup(messages, shown.stage3ByMessage), [messages, shown.stage3ByMessage]);
  const stage3 = useChatStage3Actions({
    runtime, desk, shown, photos, chatId: state.chat, selfUserId, botHandle: handle, composable, activeBotMarkup,
    setDraft, setSearchingInChat, setChatQuery, openProfileTarget, notify, copy,
  });
  const openChatProfile = useCallback(() => {
    openProfileTarget({
      kind: "chat",
      peer: state.chat,
      name: title,
      handle,
      avatarSrc,
      saved,
      subtitle: chatKindSubtitle(state.kind, saved, muted),
    });
  }, [avatarSrc, handle, muted, openProfileTarget, saved, state.chat, state.kind, title]);
  const openSenderProfile = useCallback((message: TelegramMessage) => {
    const target = senderProfileTarget(message, shown, photos, selfUserId);
    if (target !== undefined) openProfileTarget(target);
  }, [openProfileTarget, photos, selfUserId, shown]);
  const closeChatSearch = useCallback(() => {
    setSearchingInChat(false);
    setChatQuery("");
    run(runtime, (d) => d.clearChatSearch());
  }, [runtime]);
  const copyMessage = useCallback((message: TelegramMessage) => { copy(message.text, "Copied message"); }, [copy]);
  const copyHandle = useCallback((value: string) => { copy(value, `Copied ${value}`); }, [copy]);
  const openAlpha = useCallback(() => { openMessagingAlpha(runtime); }, [runtime]);
  const nowMs = shown.status?.now ?? messagingClockNow(runtime, messages.reduce((max, one) => Math.max(max, one.date * 1000), 0));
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
  const told = conversation.told;
  const headerSubtitle = handle ?? (state.kind !== "DirectMessage" || muted ? chatKindSubtitle(state.kind, saved, muted) : undefined);
  const canMessageProfile = profile !== undefined
    && profile.kind === "sender"
    && profile.peer.startsWith("user:")
    && profile.peer !== state.chat
    && profile.peer !== ownerPeer;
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
        titleControl={<ChatHeaderTitle title={title} subtitle={headerSubtitle} saved={saved} avatarSrc={avatarSrc} onOpenProfile={openChatProfile} />}
        className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 border-b border-border/50"
      >
        <ChatOptionsMenu
          canToggleMute={desk.listCan(muting)}
          muted={muted}
          onOpenSearch={() => setSearchingInChat(true)}
          onToggleMute={() => run(runtime, (d) => d.list(muting))}
        />
      </AppHeader>
      {pinnedMessage !== undefined ? (
        <PinnedMessageBanner
          excerpt={messagePreview(pinnedMessage, "Pinned message") ?? "Pinned message"}
          busy={pinBusy}
          onJump={() => jumpTo(pinnedMessage.id, pinnedMessage.out ? "You" : pinnedMessage.fromName ?? title)}
          onUnpin={() => handlePinMessage(pinnedMessage, true)}
        />
      ) : null}
      {searchingInChat ? (
        <InChatSearchBar
          query={chatQuery}
          searching={shown.chatSearching}
          matches={shown.chatFound?.messages}
          nowMs={nowMs}
          chatTitle={title}
          onQueryChange={(next) => {
            setChatQuery(next);
            run(runtime, (d) => d.searchChat(state.chat, next));
          }}
          onSelectMatch={(match) => {
            closeChatSearch();
            jumpTo(match.id, match.out ? "You" : match.fromName ?? title);
          }}
          onClose={closeChatSearch}
        />
      ) : null}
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
        className="min-h-0 flex-1 overflow-y-auto overscroll-contain px-0 py-2"
      >
        <div className="mx-auto flex w-full max-w-(--breakpoint-md) flex-col gap-1 pb-12">
          {desk.chatCan({ type: "loadOlder" }) ? (
            <div className="flex justify-center px-2.5">
              <Button size="sm" variant="secondary" onClick={() => run(runtime, (d) => d.chat({ type: "loadOlder" }))}>Load older messages</Button>
            </div>
          ) : null}
          {state.read.status === "Loading" && messages.length === 0 ? <div className="flex justify-center py-6"><Spinner label="Loading messages" /></div> : null}
          {state.read.status === "Failed" ? <Banner variant="destructive" className="mx-2.5">Couldn’t load messages</Banner> : null}
          {told?.outcome === "not-delivered" ? <Banner variant="destructive" className="mx-2.5">Not sent</Banner> : null}
          {told?.outcome === "unknown" ? <Banner variant="warn" className="mx-2.5">Telegram didn’t confirm. Check the chat before trying again.</Banner> : null}
          {pinNotice ? <Banner variant="warn" className="mx-2.5">{pinNotice}</Banner> : null}
          <Timeline
            runtime={runtime} desk={desk} shown={shown} state={state} messages={messages} photos={photos} media={media} title={title}
            highlightedId={highlightedId} pinnedId={pinnedId}
            richTextHandlers={stage3.richTextHandlers} pendingBotButtonKey={stage3.pendingBotButtonKey}
            onBotCallback={stage3.handleBotCallback} onOpenWebApp={stage3.handleOpenWebApp} onSwitchInline={stage3.handleSwitchInline}
            onCopy={copyMessage} onForward={setForwarding} onPin={handlePinMessage} onEdit={startEdit}
            onJump={jumpTo} onOpenPhoto={openPhoto} onOpenDocument={openDocument} onOpenSender={openSenderProfile}
          />
          <div data-alpha-scroll-sentinel="" aria-hidden className="h-0 w-0 shrink-0" />
        </div>
        {messages.length > 0 ? <JumpToLatestButton onClick={jumpToBottom} onBlur={handleJumpBlur} /> : null}
      </div>
      <ChatFooter
        runtime={runtime} desk={desk} state={state} title={title} avatarSrc={avatarSrc} composable={composable}
        muted={muted} muting={muting} draft={draft} editing={editing} replying={replying}
        botCommands={botCommands} activeBotMarkup={stage3.visibleBotMarkup} commandsOpen={stage3.commandsOpen}
        botKeyboardCollapsed={stage3.botKeyboardCollapsed}
        onToggleCommands={() => stage3.setCommandsOpen((open) => !open)}
        onSelectCommand={(item) => stage3.handleCommandAction(`/${item.command}`)}
        onCloseCommands={() => {
          stage3.setCommandsOpen(false);
          if (draft.startsWith("/") && !draft.includes(" ")) setDraft("");
        }}
        onToggleBotKeyboard={() => stage3.setBotKeyboardCollapsed((collapsed) => !collapsed)}
        onDismissBotMarkup={() => {
          if (stage3.visibleBotMarkup !== undefined) stage3.setDismissedMarkupId(stage3.visibleBotMarkup.messageId);
        }}
        onPressBotKey={stage3.handlePressBotKey}
        onDraftChange={setDraft} onClearEdit={() => setEditing(undefined)} onOpenAlpha={openAlpha} onOpenAttach={() => setAttaching(true)}
      />
      <ChatOverlays
        runtime={runtime} desk={desk} shown={shown} photos={photos} media={media} title={title}
        selfUserId={selfUserId} ownerPeer={ownerPeer} muted={muted} muting={muting}
        profile={profile} canMessageProfile={canMessageProfile} forwarding={forwarding} attaching={attaching}
        replying={replying} toast={toast} photoPreview={photoPreview} openedDocument={openedDocument}
        miniApp={stage3.miniApp} callbackAlert={stage3.callbackAlert}
        onCloseProfile={closeProfile} onOpenPeerDm={openPeerDm} onCopyHandle={copyHandle} onForward={handleForwardTo}
        onCloseForward={() => setForwarding(undefined)} onSendMedia={handleSendMedia} onCloseAttach={() => setAttaching(false)}
        onClosePhotoPreview={() => setPhotoPreview(undefined)} onCloseDocument={() => setOpenedDocument(undefined)}
        onCloseMiniApp={() => stage3.setMiniApp(undefined)} onCloseCallbackAlert={() => stage3.setCallbackAlert(undefined)}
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

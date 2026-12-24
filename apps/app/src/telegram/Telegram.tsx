// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "Story: Sign in to Telegram through my agent"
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
  type QuickReaction,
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
import { ConversationMachine, telegramMediaMaxBytes, type ChatKind, type Person, type Status, type TelegramBotCommand, type TelegramChat, type TelegramInlineButton, type TelegramMessage, type TelegramMessageMedia, type TelegramReplyMarkup } from "@elizaos/plugin-telegram-client";
import { Effect, type ManagedRuntime } from "effect";
import { Bell, BellOff, Ellipsis, FileText, Image, LogOut, MessageSquare, Search, SquarePen, Terminal, UserPen, X } from "lucide-react";
import { type ReactNode, type Ref, type RefCallback, type RefObject, memo, use, useCallback, useMemo, useRef, useState } from "react";
import { flushSync } from "react-dom";
import { telegramShowsChats } from "../../gen/app__telegram.ts";
import { bindScreenControlVisit, bindScreenFill, screenControlVisit } from "../assistant/screen-dom.ts";
import { suiteScreenDestination, suiteScreenMenu, useChatSheet } from "../assistant/suite-web-screen.ts";
import { sized } from "../files/entries.vibe";
import { CopyToast, backButton, hasMessagingListVisit, messagingClockNow, openMessagingAlpha, useCopyToast, useMessagingListVisit } from "../messaging/back.tsx";
import { JumpToLatestButton, useChatScroll, useReplyJump } from "../messaging/timeline.tsx";
import { saveBrowserCopy } from "../platform/index.vibe";
import { useStore } from "../runtime/ui.tsx";
import { launcherTop } from "../shell/ui.tsx";
import { StandaloneView } from "../surface.ts";
import {
  AttachMediaSheet,
  EditOwnProfileSheet,
  ForwardMessageSheet,
  PeerProfileSheet,
  PinnedMessageBanner,
  SavedMessagesBadge,
  type TelegramProfileTarget,
  cleanHandle,
} from "./ChatActionSheets.tsx";
import {
  TELEGRAM_SERVICE_ACCOUNT,
  TelegramBotCommandMenu,
  TelegramCallbackAlertDialog,
  TelegramFormattedBody,
  TelegramInlineKeyboard,
  TelegramReplyKeyboard,
  TelegramWebAppSheet,
  TelegramWebPageCard,
  type TelegramEntityHandlers,
  isTelegramServiceMessage,
  openSafeTelegramUrl,
  safeTelegramWebAppUrl,
} from "./RichContent.tsx";
import {
  TelegramDesk,
  type TelegramListRead,
  type TelegramMedia,
  type TelegramMediaEntry,
  type TelegramPhotos,
  type TelegramShown,
  isDownloadableMedia,
  isInlineImageMedia,
  knownChatOf,
  mediaKey,
  photoVersionOf,
  telegramMediaLabel,
  telegramSession,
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

/** The runtime the Telegram screen reads: the Telegram desk Alpha keeps from launch. */
export type TelegramRuntime = ManagedRuntime.ManagedRuntime<TelegramDesk, unknown>;

export interface TelegramScreenProps {
  runtime: TelegramRuntime;
  onBack?: (() => void) | undefined;
}

type Desk = TelegramDesk.Shape;
type Filter = TelegramShown["list"]["state"]["selected"]["tab"];
type ChatState = TelegramShown["conversation"]["state"];
type NewChatDraft = { readonly listOwner: string | undefined; readonly name: string; readonly revision: number };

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
  DirectMessage: "direct", GroupChat: "group", Supergroup: "group", BroadcastChannel: "group",
};

const QUICK_REACTION = "👍";
/** Quick reactions out of the set Telegram takes, each sent as Telegram writes it. */
const QUICK_REACTIONS: readonly QuickReaction[] = [
  { emoji: QUICK_REACTION, label: "Thumbs up" },
  { emoji: "❤️", value: "\u2764", label: "Heart" },
  { emoji: "🤣", label: "Laugh" },
  { emoji: "🔥", label: "Fire" },
  { emoji: "👀", label: "Eyes" },
  { emoji: "🎉", label: "Party" },
];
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
  return chat?.title || fallback || chatId;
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

function run(runtime: TelegramRuntime, work: (desk: Desk) => ReturnType<Desk["look" | "decline"]>): void {
  void runtime.runPromiseExit(work(runtime.runSync(TelegramDesk)));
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
          : shown.unreachable
            ? (
              <EmptyState title="Telegram unreachable" icon={<MessageSquare />}>
                <p className="text-sm text-muted-foreground">Could not reach the Alpha agent. Start Alpha or try again.</p>
                <Button variant="secondary" onClick={() => run(runtime, (desk) => desk.look())}>Try again</Button>
              </EmptyState>
            )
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
  options,
  onEditProfile,
  onNewChat,
  onSignOut,
}: {
  owner: Person | undefined;
  avatarSrc: string | undefined;
  options: ReturnType<typeof suiteScreenMenu> | undefined;
  onEditProfile: () => void;
  onNewChat: () => void;
  onSignOut: () => void;
}) {
  const name = owner === undefined ? undefined : personName(owner);
  return (
    <Menu>
      <MenuTrigger asChild>
        <Button {...options?.trigger} variant="ghost" size="icon" aria-label="Telegram options"><Ellipsis aria-hidden /></Button>
      </MenuTrigger>
      <MenuContent {...options?.menu} sideOffset={8}>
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
  const pillClass = "min-h-9 min-w-0 flex-none shrink-0 snap-start rounded-full bg-secondary/80 px-3.5 text-sm font-medium whitespace-nowrap text-muted-foreground hover:text-foreground data-[state=active]:bg-foreground data-[state=active]:text-background";
  return (
    <Tabs value={activeValue} onValueChange={selectValue}>
      <TabsList
        aria-label="Chat filters"
        className="-mx-4 w-[calc(100%+2rem)] touch-pan-x snap-x snap-proximity flex-nowrap gap-1.5 overflow-x-auto rounded-none bg-transparent px-3 py-0.5 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
      >
        {PRIMARY_FILTERS.map((tab) => (
          <TabsTrigger
            key={tab.value}
            value={tab.value}
            data-alpha-suite-control=""
            onClick={(event) => {
              event.currentTarget.scrollIntoView?.({ block: "nearest", inline: "nearest" });
              const current = desk.shown.get().list.state.selected;
              if (current.tab !== tab.value || current.folderId !== 0) choose(tab.value, 0);
            }}
            className={pillClass}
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
              className={pillClass}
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
          className={pillClass}
        >
          Archived
        </TabsTrigger>
      </TabsList>
    </Tabs>
  );
}

function telegramListIdentity({ status, list: { state } }: TelegramShown) {
  return status?.auth.stage === "Authenticated" && status.user !== undefined
    ? [status.user.id, status.auth.account, status.auth.credentialRev, state.selected.tab, state.selected.folderId] as const
    : undefined;
}

function telegramListVisit(shown: TelegramShown): string | undefined {
  const identity = telegramListIdentity(shown);
  const state = shown.list.state;
  return identity !== undefined && state.list.status === "Loaded" && state.selected.query === ""
    ? JSON.stringify([...identity, state.list.ticket])
    : undefined;
}

function editNewChat(draft: NewChatDraft, name: string): NewChatDraft {
  return { ...draft, name, revision: draft.revision + 1 };
}

function bindLauncherNewChat(element: HTMLElement | null, draft: NewChatDraft | false, desk: Desk, edit: (next: NewChatDraft) => void) {
  if (!element) return undefined;
  const unbind = bindScreenControlVisit(element, draft);
  if (!draft || !(element instanceof HTMLInputElement)) return unbind;
  const sheet = element.closest("[data-alpha-telegram-new-chat]");
  const current = (expected: NewChatDraft) => {
    const latest = desk.shown.get();
    return sheet !== null && sheet.isConnected && sheet.getAttribute("data-state") === "open" && sheet.contains(element)
      && screenControlVisit(element) === expected && element.value === expected.name
      && JSON.stringify(telegramListIdentity(latest)) === expected.listOwner && latest.proposal === undefined;
  };
  const unfill = bindScreenFill(element, (value) => {
    if (!current(draft) || /[\r\n]/u.test(value) || (element.maxLength >= 0 && value.length > element.maxLength)) return undefined;
    const nextVisit = editNewChat(draft, value);
    return {
      nextVisit,
      apply: () => { element.focus({ preventScroll: true }); edit(nextVisit); },
      confirmed: () => current(nextVisit),
    };
  });
  return () => { unfill(); unbind(); };
}

function telegramChatVisit({ status, conversation: { state }, proposal }: TelegramShown): string | undefined {
  return status?.auth.stage === "Authenticated" && status.user !== undefined && state.signedIn && state.chat !== ""
    && state.read.status === "Loaded" && state.replyTo === 0 && state.op.outcome !== "Sent" && !state.deleteReview.showing && proposal === undefined
    ? JSON.stringify([status.user.id, status.auth.account, status.auth.credentialRev, state.chat, state.read.ticket])
    : undefined;
}

function sameTelegramListSurface(latest: TelegramShown, searchScope: string | undefined, panel: Element, contained: Element) {
  return JSON.stringify(telegramListIdentity(latest)) === searchScope
    && latest.conversation.state.chat === "" && latest.proposal === undefined && panel.isConnected && panel.contains(contained)
    && panel.ownerDocument.visibilityState === "visible" && panel.closest("[hidden],[inert],[aria-hidden='true']") === null;
}

function useTelegramChatsThinBindings({
  runtime, desk, state, chats, query, queryRevision, searchScope, searchRevision, readTicket, offersSearch, offersLoadMore,
  loadMore, finderVisit, finderRevision, newChat, name, listFrameRef, typeQuery, typeNewChat,
}: {
  readonly runtime: TelegramRuntime;
  readonly desk: Desk;
  readonly state: TelegramShown["list"]["state"];
  readonly chats: ReadonlyArray<TelegramChat>;
  readonly query: string;
  readonly queryRevision: number;
  readonly searchScope: string | undefined;
  readonly searchRevision: string | undefined;
  readonly readTicket: string | undefined;
  readonly offersSearch: boolean;
  readonly offersLoadMore: boolean;
  readonly loadMore: { readonly type: "loadMore" };
  readonly finderVisit: string | undefined;
  readonly finderRevision: string | undefined;
  readonly newChat: NewChatDraft | undefined;
  readonly name: string;
  readonly listFrameRef: RefObject<HTMLDivElement | null>;
  readonly typeQuery: (next: string) => void;
  readonly typeNewChat: (next: string) => void;
}) {
  const clearReadRef = useRef<TelegramListRead | undefined>(undefined);
  const pageReadRef = useRef<TelegramListRead | undefined>(undefined);
  const changeSearch = (next: string, read = clearReadRef.current) => {
    clearReadRef.current = undefined;
    typeQuery(next);
    run(runtime, (d) => d.search(next, read));
  };
  const loadNextPage = () => {
    const read = pageReadRef.current;
    pageReadRef.current = undefined;
    run(runtime, (d) => d.list(loadMore, read));
  };
  const searchVisit = (ticket: number, revision: number) => `${ticket}:${revision}`;
  const prepareSearch = (input: HTMLInputElement, next: string) => {
    const panel = input.closest("[data-alpha-telegram-list]");
    if (!panel || !offersSearch || searchRevision === undefined || input.value !== query || next.length > 4_000) return undefined;
    const expected = next.trim();
    if (!desk.listCan({ type: "search", query: expected })) return undefined;
    const current = () => {
      const latest = desk.shown.get();
      const active = latest.list.state;
      return sameTelegramListSurface(latest, searchScope, panel, input) && active.list.status === "Loaded"
        && active.list.ticket === state.list.ticket && active.selected.query === state.selected.query;
    };
    if (!current() || panel.getAttribute("data-alpha-draft-revision") !== searchRevision) return undefined;
    let ticket: number | undefined;
    const read: TelegramListRead = { current, started: (issued) => { ticket = issued; } };
    const confirmed = () => {
      const latest = desk.shown.get();
      const active = latest.list.state;
      const result = panel.querySelector("[data-alpha-telegram-list-read]");
      return ticket !== undefined && sameTelegramListSurface(latest, searchScope, panel, input) && active.list.ticket === ticket
        && active.list.status === "Loaded" && active.selected.query === expected && input.value === next
        && panel.getAttribute("data-alpha-draft-revision") === searchVisit(ticket, queryRevision + 1)
        && (expected !== "" || latest.found === undefined) && result !== null && result.getAttribute("data-alpha-telegram-list-read") === String(ticket)
        && (result.checkVisibility?.() ?? result.getClientRects().length > 0);
    };
    return { panel, read, confirmed };
  };
  const bindSearch = (input: HTMLInputElement | null) => {
    if (input === null) return undefined;
    return bindScreenFill(input, (next) => {
      const target = prepareSearch(input, next);
      return target === undefined ? undefined : { apply: () => changeSearch(next, target.read), confirmed: target.confirmed, retainedField: true };
    });
  };
  const bindClearSearch = (button: HTMLButtonElement | null) => {
    if (!button) return undefined;
    return suiteScreenDestination(button, () => {
      const input = button.parentElement?.querySelector<HTMLInputElement>("input[type='search']");
      const pending = input && prepareSearch(input, "");
      if (!pending || !pending.panel.contains(button)) return undefined;
      clearReadRef.current = pending.read;
      return (shown) => shown === pending.panel && !button.isConnected && pending.confirmed();
    }, JSON.stringify([searchScope, searchRevision]), "read");
  };
  const bindLoadMore = (button: HTMLButtonElement | null) => {
    if (!button || !offersLoadMore) return undefined;
    return suiteScreenDestination(button, () => {
      const panel = button.closest("[data-alpha-telegram-list]");
      const list = panel?.querySelector("ul[data-alpha-telegram-list-read]");
      if (!panel || !list || list.getAttribute("data-alpha-telegram-list-read") !== readTicket) return undefined;
      const original = Array.from(list.children);
      const ids = chats.map(({ chat }) => chat);
      const existing = new Set(ids);
      const sameList = (latest: TelegramShown) => sameTelegramListSurface(latest, searchScope, panel, list)
        && latest.list.state.selected.query === "";
      const current = () => {
        const latest = desk.shown.get();
        const active = latest.list.state;
        return sameList(latest) && active.list.status === "Loaded" && active.list.ticket === state.list.ticket
          && active.cursor === state.cursor && panel.contains(button) && panel.getAttribute("data-alpha-draft-revision") === searchRevision
          && latest.list.chats.length === ids.length && ids.every((id, index) => latest.list.chats[index]?.chat === id)
          && list.children.length === original.length && original.every((row, index) => list.children[index] === row);
      };
      if (ids.length !== original.length || !current() || !desk.listCan(loadMore)) return undefined;
      let ticket: number | undefined;
      pageReadRef.current = { current, started: (issued) => { ticket = issued; } };
      return (drawn) => {
        const latest = desk.shown.get();
        const active = latest.list.state;
        const rows = latest.list.chats;
        const appended = rows.slice(ids.length).some(({ chat }, index) => {
          const row = list.children.item(ids.length + index);
          return !existing.has(chat) && row !== null && (row.checkVisibility?.() ?? row.getClientRects().length > 0);
        });
        return drawn === panel && ticket !== undefined && sameList(latest) && active.list.status === "Loaded" && active.list.ticket === ticket
          && active.pages === state.pages + 1 && active.cursor !== state.cursor
          && panel.getAttribute("data-alpha-draft-revision") === searchVisit(ticket, queryRevision)
          && list.getAttribute("data-alpha-telegram-list-read") === String(ticket) && rows.length > ids.length && list.children.length === rows.length
          && ids.every((id, index) => rows[index]?.chat === id) && original.every((row, index) => list.children[index] === row) && appended;
      };
    }, JSON.stringify([searchScope, searchRevision, state.cursor]), "read");
  };
  const sameChats = (list: Element, visit: string) => {
    const latest = desk.shown.get();
    return listFrameRef.current === list && list.isConnected && hasMessagingListVisit(list, visit)
      && telegramListVisit(latest) === visit && latest.proposal === undefined && latest.conversation.state.chat === "";
  };
  const options = finderVisit !== undefined && searchRevision !== undefined && newChat === undefined
    ? suiteScreenMenu({
      layer: "telegram-options",
      source: JSON.stringify([finderVisit, searchRevision]),
      current(button) {
        const list = listFrameRef.current;
        return list !== null && list.contains(button) && sameChats(list, finderVisit)
          && list.dataset.alphaDraftRevision === searchRevision && list.querySelector<HTMLInputElement>("input[type='search']")?.value === "";
      },
    }) : undefined;
  const bindOpenNewChat = (button: HTMLButtonElement | null) => {
    if (!button || finderVisit === undefined) return undefined;
    return suiteScreenDestination(button, () => {
      const list = listFrameRef.current;
      if (!list || !list.contains(button) || !sameChats(list, finderVisit) || newChat !== undefined) return undefined;
      return (sheet) => sameChats(list, finderVisit) && sheet.hasAttribute("data-alpha-telegram-new-chat")
        && sheet.getAttribute("data-state") === "open" && sheet.querySelector<HTMLInputElement>("#telegram-person")?.value === ""
        && sheet.querySelector("[data-alpha-suite-control='telegram-chat-filters']") !== null;
    }, finderVisit);
  };
  const currentFinder = (element: HTMLElement) => {
    const list = listFrameRef.current;
    const sheet = element.closest("[data-alpha-telegram-new-chat]");
    if (!list || !sheet || !sheet.isConnected || finderVisit === undefined || finderRevision === undefined || !sameChats(list, finderVisit)
      || sheet.getAttribute("data-state") !== "open" || sheet.getAttribute("data-alpha-draft-revision") !== finderRevision) return undefined;
    return { list, sheet, visit: finderVisit, ticket: state.list.ticket };
  };
  const bindNewChatName = (input: HTMLInputElement | null) => input === null ? undefined : bindScreenFill(input, (next) => {
    const held = currentFinder(input);
    if (!held || newChat === undefined || input.value !== name || next.length > 4_000) return undefined;
    return { apply: () => typeNewChat(next), confirmed: () => sameChats(held.list, held.visit) && held.sheet.contains(input)
      && input.value === next && held.sheet.getAttribute("data-alpha-draft-revision") === `${held.ticket}:${newChat.revision + 1}` };
  });
  const bindCloseNewChat = (button: HTMLButtonElement | null) => {
    if (!button) return undefined;
    return suiteScreenDestination(button, () => {
      const held = currentFinder(button);
      if (!held || held.sheet.querySelector<HTMLInputElement>("#telegram-person")?.value !== name) return undefined;
      return (anchor) => anchor === held.list && sameChats(held.list, held.visit) && !held.sheet.isConnected;
    }, finderRevision);
  };
  return { changeSearch, loadNextPage, bindSearch, bindClearSearch, bindLoadMore, bindOpenNewChat, bindNewChatName, bindCloseNewChat, options };
}

function Chats({ runtime, desk, shown, photos, onBack }: {
  runtime: TelegramRuntime; desk: Desk; shown: TelegramShown; photos: TelegramPhotos; onBack?: (() => void) | undefined;
}) {
  const [leaving, setLeaving] = useState(false);
  const standalone = use(StandaloneView) === "Telegram" && !leaving;
  const thinList = standalone ? telegramListVisit(shown) : undefined;
  const bindList = useMessagingListVisit(thinList);
  const listFrameRef = useRef<HTMLDivElement>(null);
  const attachList = useCallback((element: HTMLDivElement | null) => {
    listFrameRef.current = element;
    return bindList(element);
  }, [bindList]);
  const listQuery = shown.list.state.selected.query;
  const [draftQuery, setDraftQuery] = useState<ChatSearch>({ query: listQuery, revision: 0 });
  const [drawnListQuery, setDrawnListQuery] = useState(listQuery);
  const { query, revision: queryRevision } = draftQuery;
  if (drawnListQuery !== listQuery) {
    setDrawnListQuery(listQuery);
    if (listQuery === "" && query.trim() === drawnListQuery) setDraftQuery({ query: "", revision: queryRevision + 1 });
  }
  const [newChat, setNewChat] = useState<NewChatDraft>();
  const [editingMe, setEditingMe] = useState(false);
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
  const openEditProfile = () => {
    setEditingMe(true);
    if (ownerPeer !== "" && shown.meAbout === undefined) {
      run(runtime, (d) => d.loadProfile(ownerPeer));
    }
  };
  const searching = state.selected.query !== "";
  const identity = telegramListIdentity(shown);
  const listOwner = identity === undefined ? undefined : JSON.stringify(identity);
  const searchScope = standalone && identity !== undefined && shown.proposal === undefined && shown.conversation.state.chat === ""
    && newChat === undefined && !editingMe ? listOwner : undefined;
  const searchVisit = (ticket: number, revision: number) => `${ticket}:${revision}`;
  const searchRevision = searchScope === undefined ? undefined : searchVisit(state.list.ticket, queryRevision);
  const readTicket = state.list.status === "Loaded" ? String(state.list.ticket) : undefined;
  const offersSearch = searchScope !== undefined && readTicket !== undefined && query.trim() === state.selected.query;
  const typeQuery = (next: string) => setDraftQuery((draft) => ({ query: next, revision: draft.revision + 1 }));
  const loadMore = { type: "loadMore" } as const;
  const canLoadMore = desk.listCan(loadMore);
  const offersLoadMore = canLoadMore && searchScope !== undefined && readTicket !== undefined
    && query === "" && !searching && state.cursor !== "" && chats.length > 0;
  const name = newChat?.name ?? "";
  const openNewChat = () => setNewChat({ listOwner, name: "", revision: 0 });
  const typeNewChat = (next: string) => setNewChat((draft) => draft && editNewChat(draft, next));
  const ownsDraft = listOwner !== undefined && newChat !== undefined && newChat.listOwner === listOwner;
  const launcherDraft = !standalone && ownsDraft && shown.proposal === undefined ? newChat : false;
  const bindLauncherDraft: RefCallback<HTMLElement> | undefined = standalone ? undefined
    : (element) => bindLauncherNewChat(element, launcherDraft, desk, (next) => setNewChat((held) => held === launcherDraft ? next : held));
  const finderVisit = standalone && thinList !== undefined && query === "" && listOwner !== undefined
    && !editingMe && shown.proposal === undefined && shown.conversation.state.chat === "" ? thinList : undefined;
  const finderRevision = ownsDraft && finderVisit !== undefined
    ? `${state.list.ticket}:${newChat.revision}` : undefined;
  const { changeSearch, loadNextPage, bindSearch, bindClearSearch, bindLoadMore, bindOpenNewChat, bindNewChatName, bindCloseNewChat, options } = useTelegramChatsThinBindings({
    runtime, desk, state, chats, query, queryRevision, searchScope, searchRevision, readTicket, offersSearch, offersLoadMore,
    loadMore, finderVisit, finderRevision, newChat, name, listFrameRef, typeQuery, typeNewChat,
  });
  const conversation = shown.conversation.state;
  const entries = useMemo(() => chats.map((chat): ChatListEntry => {
    const saved = isSavedMessages(chat.chat, selfUserId);
    return {
      id: chat.chat,
      title: chatTitle(chat, chat.chat, selfUserId),
      kind: kinds[chat.kind],
      avatar: saved ? <SavedMessagesBadge size="chat" /> : undefined,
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
      ref={attachList}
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
          <Button variant="ghost" size="icon" aria-label="New chat" onClick={openNewChat}
            ref={finderVisit !== undefined && newChat === undefined ? bindOpenNewChat : undefined}
            data-alpha-suite-control={finderVisit !== undefined && newChat === undefined ? "telegram-new-chat" : undefined}>
            <SquarePen aria-hidden />
          </Button>
          <AccountMenu owner={owner} avatarSrc={ownerAvatarSrc} options={options} onEditProfile={openEditProfile} onNewChat={openNewChat} onSignOut={() => setLeaving(true)} />
        </div>
      )}
      className={launcherTop}
      data-alpha-telegram-list
      data-alpha-suite-layer="telegram-chat-filters"
      data-alpha-draft-revision={searchRevision}
    >
      <Proposal runtime={runtime} shown={shown} />
      <SearchField
        ref={offersSearch ? bindSearch : undefined}
        aria-label="Search Telegram"
        placeholder="Search"
        value={query}
        clearLabel="Clear search"
        clearButtonProps={offersSearch && searching ? { ref: bindClearSearch, "data-alpha-suite-control": "telegram-chat-filters", "data-consequence": "none" } : undefined}
        className="-mx-1 [&_input]:h-10"
        data-alpha-suite-control={offersSearch ? "" : undefined}
        data-screen-value-withheld=""
        onValueChange={changeSearch}
      />
      <ChatFilters runtime={runtime} desk={desk} shown={shown} onClearQuery={() => typeQuery("")} />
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
        <EmptyState title="No chats" icon={<MessageSquare />} data-alpha-telegram-list-read={readTicket} />
      ) : list.chats.length === 0 && searching && (shown.found?.messages.length ?? 0) === 0 ? (
        <EmptyState title="No results" icon={<MessageSquare />} data-alpha-telegram-list-read={readTicket} />
      ) : (
        <ChatList aria-label="Telegram chats" data-screen-withheld="" dividers edgeToEdge avatarSize="large" className="-mx-4" entries={entries} onSelect={openChat}
          data-alpha-telegram-list-read={readTicket} />
      )}
      {searching && (shown.found?.messages.length ?? 0) > 0 ? (
        <ul aria-label="Messages" data-screen-withheld="" className="-mx-4 flex flex-col divide-y divide-border/50">
          {shown.found?.messages.map((message) => {
            const chat = shown.found?.chats.find((one) => one.chat === message.chat);
            const saved = isSavedMessages(message.chat, selfUserId);
            const opens = { type: "openChat", chat: message.chat, kind: chat?.kind ?? "DirectMessage", canPost: chat?.canPost ?? true, front: true } as const;
            return (
              <li key={`${message.chat}:${message.id}`}>
                <ConversationRow
                  title={chatTitle(chat, message.chat, selfUserId, message.fromName)}
                  kind={kinds[opens.kind]}
                  avatar={saved ? <SavedMessagesBadge size="chat" /> : undefined}
                  avatarSrc={saved ? undefined : photoSrc(photos, message.chat, photoVersionOf(shown, message.chat))}
                  edgeToEdge
                  avatarSize="large"
                  preview={messagePreview(message)}
                  time={listTimeOf(message.date, now)}
                  onSelect={desk.chatCan(opens) ? () => run(runtime, (d) => d.chat(opens)) : undefined}
                />
              </li>
            );
          })}
        </ul>
      ) : null}
      {canLoadMore ? (
        <div className="flex justify-center pt-1">
          <Button variant="secondary" onClick={loadNextPage} ref={offersLoadMore ? bindLoadMore : undefined}
            data-alpha-suite-control={offersLoadMore ? "telegram-chat-filters" : undefined}>Load more</Button>
        </div>
      ) : null}
      <Sheet open={newChat !== undefined} onOpenChange={(open) => { if (open) openNewChat(); else setNewChat(undefined); }}>
        <SheetContent
          withAskAlpha={launcherDraft !== false}
          title="New chat"
          closeLabel="Close new chat"
          data-alpha-telegram-new-chat=""
          data-alpha-suite-layer={finderRevision === undefined ? undefined : "telegram-new-chat"}
          data-alpha-draft-revision={finderRevision}
          closeButtonProps={finderRevision === undefined ? bindLauncherDraft && { ref: bindLauncherDraft }
            : { ref: bindCloseNewChat, "data-alpha-suite-control": "telegram-chat-filters" }}
          actions={(
            <Button
              variant="primary"
              disabled={!ownsDraft || name.trim() === ""}
              data-screen-withheld=""
              onClick={() => {
                setNewChat(undefined);
                run(runtime, (d) => d.findPerson(name, telegramSession(shown.status)));
              }}
            >
              Open
            </Button>
          )}
        >
          <Field id="telegram-person" label="Username or phone number">
            <Input id="telegram-person" aria-label="Username or phone number" placeholder="@username" value={name}
              ref={finderRevision === undefined ? bindLauncherDraft : bindNewChatName} data-alpha-suite-control={finderRevision === undefined ? undefined : ""}
              data-screen-value-withheld="" onChange={(event) => typeNewChat(event.target.value)} />
          </Field>
        </SheetContent>
      </Sheet>
      <ConfirmDialog
        open={leaving}
        title="Sign out of Telegram?"
        confirmLabel="Sign out"
        destructive
        onConfirm={() => {
          setLeaving(false);
          run(runtime, (d) => d.signOut(telegramSession(shown.status)));
        }}
        onCancel={() => setLeaving(false)}
      />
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

function MessageMediaView({ media, entry, own, onRetry, onOpenPhoto, onOpenDocument }: {
  media: TelegramMessageMedia;
  entry: TelegramMediaEntry | undefined;
  own: boolean;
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
          className={cn(focusRing, "block w-full overflow-hidden bg-muted/30 text-left")}
        >
          <img src={current.src} alt={label} className="block max-h-80 w-full object-cover" />
        </button>
      );
    }
    if (current?.status !== "loading") {
      return (
        <button
          type="button"
          onClick={onRetry}
          className={cn(
            focusRing,
            "flex items-center gap-2.5 rounded-xl px-2.5 py-2 text-left text-xs",
            own ? "bg-primary-foreground/15 text-primary-foreground" : "bg-background/60 text-muted-foreground",
          )}
        >
          <Image aria-hidden className="size-4 shrink-0" />
          <span>{current === undefined ? `${label} - Tap to load` : `${label} unavailable - Tap to retry`}</span>
        </button>
      );
    }
    return (
      <div className={cn("flex items-center gap-2.5 rounded-xl px-2.5 py-2 text-xs", own ? "bg-primary-foreground/15 text-primary-foreground/90" : "bg-background/60 text-muted-foreground")}>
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
  const icon = media.kind === "photo"
    ? <Image aria-hidden className={cn("size-4.5 shrink-0", own ? "text-primary-foreground" : "text-primary")} />
    : <FileText aria-hidden className={cn("size-4.5 shrink-0", own ? "text-primary-foreground" : "text-primary")} />;
  const tile = (
    <>
      <span className={cn("flex size-10 shrink-0 items-center justify-center rounded-full", own ? "bg-primary-foreground/20" : "bg-primary/12")}>{icon}</span>
      <span className="flex min-w-0 flex-col">
        <span className={cn("truncate text-sm leading-snug font-medium", own ? "text-primary-foreground" : "text-foreground")}>{label}</span>
        <span className={cn("truncate text-xs leading-snug", own ? "text-primary-foreground/80" : "text-muted-foreground")}>{subtitle}</span>
      </span>
    </>
  );
  if (!downloadable) {
    return <div data-telegram-media-unsupported="" className="flex max-w-full min-w-0 items-center gap-2.5 py-0.5">{tile}</div>;
  }
  return (
    <button
      type="button"
      onClick={onOpenDocument}
      className={cn(focusRing, "flex max-w-full min-w-0 items-center gap-2.5 rounded-xl py-0.5 pr-1 text-left transition-opacity duration-fast ease-standard hover:opacity-85")}
    >
      {tile}
    </button>
  );
}

type TelegramDocumentTarget = { readonly chat: string; readonly messageId: number; readonly media: TelegramMessageMedia };
type DocumentCopy = { readonly target: TelegramDocumentTarget; readonly pending: number; readonly result: "idle" | "saved" | "failed" };

function DocumentSheet({ runtime, target, entry, onRetry, onClose, closeForAlpha }: {
  runtime: TelegramRuntime;
  target: TelegramDocumentTarget | undefined;
  entry: TelegramMediaEntry | undefined;
  onRetry: () => void;
  onClose: () => void;
  closeForAlpha?: RefCallback<HTMLButtonElement> | undefined;
}) {
  const [copy, setCopy] = useState<DocumentCopy>();
  const copying = copy?.target === target ? copy : undefined;
  const saved = copying?.result ?? "idle";
  const saving = (copying?.pending ?? 0) > 0;
  const close = saving ? undefined : closeForAlpha;
  const media = target?.media;
  const label = media === undefined ? "File" : telegramMediaLabel(media);
  const current = media !== undefined && entry !== undefined && entry.id === media.id ? entry : undefined;
  const ready = current?.status === "ready" ? current : undefined;
  const previewText = useMemo(() => (ready !== undefined && isTextDocument(ready.mime) ? decodedTextOf(ready.base64) : undefined), [ready]);
  const saveFile = () => {
    if (target === undefined) return;
    const bytes = ready === undefined ? undefined : decodeBase64(ready.base64);
    if (ready === undefined || bytes === undefined) {
      setCopy((current) => ({ target, pending: current?.target === target ? current.pending : 0, result: "failed" }));
      return;
    }
    setCopy((current) => current?.target === target ? { ...current, pending: current.pending + 1 } : { target, pending: 1, result: "idle" });
    const finish = (ok: boolean) => setCopy((current) => current?.target === target
      ? { ...current, pending: current.pending - 1, result: ok ? "saved" : "failed" } : current);
    void runtime.runPromise(saveBrowserCopy(ready.name ?? label, blobOf([bytes], ready.mime))).then(finish, () => finish(false));
  };
  return (
    <Sheet open={target !== undefined} onOpenChange={(open) => { if (!open) { setCopy(undefined); onClose(); } }}>
      <SheetContent
        title={<span data-screen-withheld="">{label}</span>}
        aria-label="File"
        closeLabel="Close file"
        data-screen-withheld={saving ? "" : undefined}
        data-alpha-suite-layer={close === undefined ? undefined : "telegram-file"}
        closeButtonProps={close === undefined ? undefined : { ref: close, "data-alpha-suite-control": "telegram-composer" }}
        className="bottom-0"
        actions={ready === undefined ? undefined : <Button variant="primary" data-screen-withheld="" onClick={saveFile}>Save copy</Button>}
      >
        {media === undefined ? null : (
          <div data-screen-withheld="" className="flex flex-col gap-3">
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

type ChatSearch = { readonly query: string; readonly revision: number };
type ThinChatSearchBar = {
  readonly panel: Ref<HTMLDivElement>;
  readonly query: RefCallback<HTMLInputElement>;
  readonly clear: RefCallback<HTMLButtonElement>;
  readonly close: RefCallback<HTMLButtonElement>;
  readonly chatLayer: string;
  readonly revision: number;
};

function InChatSearchBar({
  query,
  searching,
  matches,
  nowMs,
  chatTitle,
  onQueryChange,
  onSelectMatch,
  onClose,
  thin,
}: {
  query: string;
  searching: boolean;
  matches: readonly TelegramMessage[] | undefined;
  nowMs: number;
  chatTitle: string;
  onQueryChange: (next: string) => void;
  onSelectMatch: (message: TelegramMessage) => void;
  onClose: () => void;
  thin?: ThinChatSearchBar;
}) {
  const trimmed = query.trim();
  const hits = matches ?? [];
  return (
    <div ref={thin?.panel} data-alpha-telegram-chat-search="" data-alpha-suite-layer={thin ? "telegram-chat-search" : undefined}
      data-alpha-draft-revision={thin?.revision} className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 flex-col gap-2 border-b border-border/60 bg-background px-3 py-2">
      <div className="flex items-center gap-1.5">
        <div className="min-w-0 flex-1">
          <SearchField
            ref={thin?.query}
            aria-label="Search in chat"
            placeholder="Search in chat"
            clearLabel="Clear chat search"
            clearButtonProps={thin ? { ref: thin.clear, "data-alpha-suite-control": "telegram-chat-search", "data-consequence": "none" } : undefined}
            value={query}
            onValueChange={onQueryChange}
            data-alpha-suite-control={thin ? "" : undefined}
            data-screen-value-withheld={thin ? "" : undefined}
          />
        </div>
        <Button ref={thin?.close} variant="ghost" size="icon" aria-label="Close chat search"
          data-alpha-suite-control={thin?.chatLayer} onClick={onClose}>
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
  runtime, desk, shown, state, messages, photos, media, title, highlightedId, pinnedId, pendingBotActionKey, entityHandlers, onCopy, onForward, onPin, onEdit, onJump, onOpenPhoto, onOpenDocument, onOpenSender, onBotCallback, onBotWebApp, onSwitchInline,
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
  pendingBotActionKey: string | undefined;
  entityHandlers: TelegramEntityHandlers;
  onCopy: (message: TelegramMessage) => void;
  onForward: (message: TelegramMessage) => void;
  onPin: (message: TelegramMessage, unpin: boolean) => void;
  onEdit: (id: number) => void;
  onJump: (id: number, sender: string) => void;
  onOpenPhoto: (src: string, name: string) => void;
  onOpenDocument: (message: TelegramMessage) => void;
  onOpenSender: (message: TelegramMessage) => void;
  onBotCallback: (messageId: number, data: string, key: string) => void;
  onBotWebApp: (messageId: number, button: Extract<TelegramInlineButton, { readonly kind: "webApp" }>, key: string) => void;
  onSwitchInline: (query: string) => void;
}) {
  const byId = new Map(messages.map((message) => [message.id, message]));
  const isGroup = state.kind === "GroupChat" || state.kind === "Supergroup";
  const isChannel = state.kind === "BroadcastChannel";
  const nowMs = shown.status?.now ?? messagingClockNow(runtime, messages.reduce((max, one) => Math.max(max, one.date * 1000), 0));
  const dateLabels = messages.map((message) => formatDateDivider(message.date * 1000, nowMs));
  const sender = (one: TelegramMessage) => one.out ? "You" : one.fromName ?? title;
  const rows = messages.map((message, index): ChatTimelineMessage => {
    const isService = isTelegramServiceMessage(state.chat, message);
    const quoted = message.replyTo === undefined ? undefined : byId.get(message.replyTo);
    const attachment = isService ? undefined : message.media;
    const mediaEntry = attachment === undefined ? undefined : media.get(mediaKey(state.chat, message.id));
    const mediaBleed = attachment !== undefined
      && isInlineImageMedia(attachment)
      && mediaEntry?.id === attachment.id
      && mediaEntry.status === "ready";
    const inverted = message.out && !isChannel;
    const richBody = isService
      ? (message.text === "" ? undefined : <span>{message.text}</span>)
      : (message.text !== "" && message.entities !== undefined && message.entities.length > 0
        ? (
          <TelegramFormattedBody
            text={message.text}
            entities={message.entities}
            inverted={inverted}
            handlers={entityHandlers}
          />
        )
        : undefined);
    const afterBody = !isService && message.webPage !== undefined ? (
      <TelegramWebPageCard
        webPage={message.webPage}
        photoEntry={attachment === undefined ? media.get(mediaKey(state.chat, message.id)) : undefined}
        own={inverted}
      />
    ) : undefined;
    const belowBubble = !isService && message.replyMarkup?.kind === "inline" ? (
      <TelegramInlineKeyboard
        messageId={message.id}
        markup={message.replyMarkup}
        pendingKey={pendingBotActionKey}
        onCallback={onBotCallback}
        onWebApp={onBotWebApp}
        onSwitchInline={onSwitchInline}
      />
    ) : undefined;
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
      grouped: !isChannel && canGroupTelegram(previous, message, prevDate, dateLabel),
      groupedAfter: !isChannel && canGroupTelegram(message, next, dateLabel, nextDate),
      showAvatar: showGroupIdentity,
      showSender: showGroupIdentity,
      dateLabel: dateLabel || undefined,
      own: message.out,
      status: message.out ? "sent" : undefined,
      time: timeOf(message.date),
      body: message.text,
      richBody,
      mediaBleed,
      media: attachment === undefined ? undefined : (
        <MessageMediaView
          media={attachment}
          entry={mediaEntry}
          own={message.out}
          onRetry={() => run(runtime, (d) => d.readMedia(state.chat, message.id, attachment.id))}
          onOpenPhoto={onOpenPhoto}
          onOpenDocument={() => onOpenDocument(message)}
        />
      ),
      afterBody,
      belowBubble,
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
  const react = useCallback((msg: number, emoji: string, add: boolean) => {
    const event = { type: "react", msg, emoji: add ? emoji : "" } as const;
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
      layout={isChannel ? "channel" : "bubble"}
      actionPresentation="sheet"
      quickReactions={QUICK_REACTIONS}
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
        "-ml-1 inline-flex min-h-11 min-w-0 flex-1 items-center gap-2.5 rounded-xl px-1.5 py-1 text-left transition-colors duration-fast ease-standard hover:bg-accent/60 active:bg-accent",
      )}
    >
      {saved ? <SavedMessagesBadge size="sm" /> : <Avatar size="sm" name={title} src={avatarSrc} className="size-9 text-sm" aria-hidden />}
      <span className="flex min-w-0 flex-1 flex-col">
        <span className="truncate text-base leading-tight font-semibold text-foreground">{title}</span>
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
  thin,
}: {
  canToggleMute: boolean;
  muted: boolean;
  onOpenSearch: () => void;
  onToggleMute: () => void;
  thin?: { readonly trigger: RefCallback<HTMLButtonElement>; readonly menu: Ref<HTMLDivElement>; readonly search: RefCallback<HTMLDivElement> };
}) {
  return (
    <Menu>
      <MenuTrigger asChild>
        <Button ref={thin?.trigger} variant="ghost" size="icon" aria-label="Chat options"
          data-alpha-suite-control={thin ? "telegram-chat-options" : undefined}><Ellipsis aria-hidden /></Button>
      </MenuTrigger>
      <MenuContent ref={thin?.menu} sideOffset={8} data-alpha-suite-layer={thin ? "telegram-chat-options" : undefined}>
        <MenuItem ref={thin?.search} data-alpha-suite-control={thin ? "telegram-chat-search" : undefined} onSelect={onOpenSearch}>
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
  const knownChat = knownChatOf(shown, peer);
  const senderSaved = isSavedMessages(peer, selfUserId);
  const senderName = message.fromName || knownChat?.title || peer;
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

function resolveReplyPrompt(chatId: string, messages: readonly TelegramMessage[]): {
  readonly messageId: number | undefined;
  readonly keyboard: Extract<TelegramReplyMarkup, { readonly kind: "keyboard" }> | undefined;
  readonly placeholder: string | undefined;
} {
  if (chatId === TELEGRAM_SERVICE_ACCOUNT) return { messageId: undefined, keyboard: undefined, placeholder: undefined };
  for (let index = messages.length - 1; index >= 0; index -= 1) {
    const message = messages[index];
    if (message === undefined || isTelegramServiceMessage(chatId, message)) continue;
    const markup = message.replyMarkup;
    if (markup === undefined || markup.kind === "inline") continue;
    if (markup.kind === "hide") return { messageId: undefined, keyboard: undefined, placeholder: undefined };
    if (markup.kind === "forceReply") return { messageId: message.id, keyboard: undefined, placeholder: markup.placeholder };
    return { messageId: message.id, keyboard: markup, placeholder: markup.placeholder };
  }
  return { messageId: undefined, keyboard: undefined, placeholder: undefined };
}

type ComposerSend = Extract<ConversationMachine.Event, { type: "send" | "edit" }>;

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
  thinDraft,
  thinAttach,
  botCommands,
  replyKeyboard,
  replyPlaceholder,
  commandsOpen,
  onCommandsOpenChange,
  onSendQuickText,
  onDismissReplyKeyboard,
  onDraftChange,
  onClearEdit,
  onSend,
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
  thinDraft: boolean;
  thinAttach: ReturnType<typeof useChatSheet>["trigger"];
  botCommands: readonly TelegramBotCommand[];
  replyKeyboard: Extract<TelegramReplyMarkup, { readonly kind: "keyboard" }> | undefined;
  replyPlaceholder: string | undefined;
  commandsOpen: boolean;
  onCommandsOpenChange: (open: boolean) => void;
  onSendQuickText: (text: string, dismissKeyboard?: boolean) => void;
  onDismissReplyKeyboard: () => void;
  onDraftChange: (value: string) => void;
  onClearEdit: () => void;
  onSend: (sending: ComposerSend) => void;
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
  const slashTriggered = editing === undefined && draft.startsWith("/") && !draft.includes(" ") && botCommands.length > 0;
  const showCommands = editing === undefined && botCommands.length > 0 && (commandsOpen || slashTriggered);
  const composerBusy = state.op.outcome === "Sent";
  return (
    <>
      {showCommands ? (
        <TelegramBotCommandMenu
          commands={botCommands}
          filter={slashTriggered ? draft : ""}
          disabled={composerBusy}
          onSelect={(command) => {
            onCommandsOpenChange(false);
            onDraftChange("");
            onSendQuickText(command);
          }}
          onClose={() => {
            onCommandsOpenChange(false);
            if (slashTriggered) onDraftChange("");
          }}
        />
      ) : null}
      {replyKeyboard !== undefined && !showCommands && editing === undefined ? (
        <TelegramReplyKeyboard
          markup={replyKeyboard}
          disabled={composerBusy}
          onSelect={(label) => onSendQuickText(label, replyKeyboard.singleUse === true)}
          onDismiss={onDismissReplyKeyboard}
        />
      ) : null}
      {botCommands.length > 0 && !showCommands && editing === undefined ? (
        <div className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 items-center px-[3.9%] pt-1">
          <Button
            size="sm"
            variant="secondary"
            className="h-7 rounded-full px-2.5 text-xs font-medium"
            onClick={() => onCommandsOpenChange(true)}
          >
            <Terminal aria-hidden className="size-3.5" />
            <span>Commands</span>
          </Button>
        </div>
      ) : null}
      <ChatComposer
        floatingDock
        thinDraft={thinDraft}
        thinAttach={thinAttach}
        onSwapTarget={onOpenAlpha}
        onAttach={onOpenAttach}
        attachLabel="Attach media"
        targetAvatar={{ name: title, src: avatarSrc }}
        value={draft}
        onValueChange={onDraftChange}
        placeholder={editing ? "Edit message" : (replyPlaceholder || "Message")}
        label={editing ? "Edit message" : "Message"}
        context={editing
          ? { kind: "edit", excerpt: editing.text }
          : replying ? { kind: "reply", sender: replying.out ? "You" : replying.fromName ?? title, excerpt: messagePreview(replying, "") ?? "" } : undefined}
        onCancelContext={editing
          ? () => { onClearEdit(); onDraftChange(""); }
          : desk.chatCan({ type: "clearReply" }) ? () => run(runtime, (d) => d.chat({ type: "clearReply" })) : undefined}
        sending={composerBusy}
        sendLabel={editing ? "Save edit" : "Send"}
        onSend={desk.chatCan(sending) ? () => {
          onCommandsOpenChange(false);
          onSend(sending);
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
  thinClose,
  replying,
  toast,
  photoPreview,
  openedDocument,
  webAppLaunch,
  callbackAlert,
  closeDocumentForAlpha,
  onCloseProfile,
  closeProfileForAlpha,
  onOpenPeerDm,
  onCopyHandle,
  onCopyUrl,
  onForward,
  onCloseForward,
  onSendMedia,
  onCloseAttach,
  onClosePhotoPreview,
  onCloseDocument,
  onCloseWebApp,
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
  thinClose: ReturnType<typeof useChatSheet>["close"];
  replying: TelegramMessage | undefined;
  toast: string | undefined;
  photoPreview: { readonly src: string; readonly name: string } | undefined;
  openedDocument: TelegramDocumentTarget | undefined;
  webAppLaunch: { readonly title: string; readonly url: string } | undefined;
  callbackAlert: { readonly title: string; readonly message: string; readonly url?: string } | undefined;
  closeDocumentForAlpha?: RefCallback<HTMLButtonElement> | undefined;
  onCloseProfile: () => void;
  closeProfileForAlpha?: RefCallback<HTMLButtonElement> | undefined;
  onOpenPeerDm: (peer: string, peerHandle?: string) => void;
  onCopyHandle: (value: string) => void;
  onCopyUrl: (url: string) => void;
  onForward: Parameters<typeof ForwardMessageSheet>[0]["onForward"];
  onCloseForward: () => void;
  onSendMedia: Parameters<typeof AttachMediaSheet>[0]["onSend"];
  onCloseAttach: () => void;
  onClosePhotoPreview: () => void;
  onCloseDocument: () => void;
  onCloseWebApp: () => void;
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
        closeForAlpha={closeProfileForAlpha}
      />
      <ForwardMessageSheet
        message={forwarding}
        senderName={forwardSender}
        chats={[...shown.destinations, ...list.chats.filter((one) => !shown.destinations.some((offered) => offered.chat === one.chat))]}
        reading={shown.destinationsReading}
        photos={photos}
        selfUserId={selfUserId}
        onSearch={(query) => run(runtime, (d) => d.findDestinations(query))}
        onForward={onForward}
        onClose={onCloseForward}
      />
      <AttachMediaSheet
        open={attaching}
        thinClose={thinClose}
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
        closeForAlpha={closeDocumentForAlpha}
        onRetry={() => {
          if (openedDocument !== undefined) run(runtime, (d) => d.readMedia(openedDocument.chat, openedDocument.messageId, openedDocument.media.id));
        }}
        onClose={onCloseDocument}
      />
      <ConfirmDialog
        open={state.deleteReview.showing}
        title="Delete message?"
        confirmLabel="Delete"
        destructive
        onConfirm={() => { if (desk.chatCan({ type: "confirmDelete" })) run(runtime, (d) => d.chat({ type: "confirmDelete" })); }}
        onCancel={() => { if (desk.chatCan({ type: "dismissDelete" })) run(runtime, (d) => d.chat({ type: "dismissDelete" })); }}
      />
      <TelegramWebAppSheet launch={webAppLaunch} onCopyUrl={onCopyUrl} onClose={onCloseWebApp} />
      <TelegramCallbackAlertDialog alert={callbackAlert} onClose={onCloseCallbackAlert} />
    </>
  );
}

function useChatPrimaryActions({
  runtime,
  desk,
  session,
  chatId,
  replyTo,
  selfUserId,
  forwarding,
  notify,
}: {
  runtime: TelegramRuntime;
  desk: Desk;
  session: string;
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
        yield* d.findPerson(peerHandle, session);
      }
    }));
  }, [runtime, session]);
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

function useChatExtendedActions({
  runtime,
  desk,
  session,
  chatId,
  title,
  handle,
  messages,
  notify,
  openPeerDm,
  onSetDraft,
  onSearchTag,
}: {
  runtime: TelegramRuntime;
  desk: Desk;
  session: string;
  chatId: string;
  title: string;
  handle: string | undefined;
  messages: readonly TelegramMessage[];
  notify: (message: string) => void;
  openPeerDm: (peer: string, peerHandle?: string) => void;
  onSetDraft: (value: string) => void;
  onSearchTag: (tag: string) => void;
}) {
  const [pendingBotActionKey, setPendingBotActionKey] = useState<string | undefined>(undefined);
  const [callbackAlert, setCallbackAlert] = useState<{ readonly title: string; readonly message: string; readonly url?: string } | undefined>(undefined);
  const [webAppLaunch, setWebAppLaunch] = useState<{ readonly title: string; readonly url: string } | undefined>(undefined);
  const [commandsOpen, setCommandsOpen] = useState(false);
  const [dismissedKeyboardId, setDismissedKeyboardId] = useState<number | undefined>(undefined);

  const runBotEffect = useCallback(<T extends { readonly ok: true } | { readonly ok: false; readonly message: string }>(
    key: string,
    work: Effect.Effect<T>,
    onSuccess: (value: Extract<T, { readonly ok: true }>) => void,
  ) => {
    const startRev = desk.shown.get().status?.auth.credentialRev;
    setPendingBotActionKey(key);
    void runtime.runPromiseExit(work).then((exit) => {
      const current = desk.shown.get();
      if (current.conversation.state.chat !== chatId || current.status?.auth.credentialRev !== startRev) return;
      setPendingBotActionKey((pending) => (pending === key ? undefined : pending));
      if (exit._tag !== "Success") return;
      if (!exit.value.ok) {
        notify(exit.value.message);
        return;
      }
      onSuccess(exit.value as Extract<T, { readonly ok: true }>);
    });
  }, [chatId, desk, notify, runtime]);

  const handleBotCallback = useCallback((messageId: number, data: string, key: string) => {
    if (pendingBotActionKey !== undefined || chatId === TELEGRAM_SERVICE_ACCOUNT) return;
    runBotEffect(key, desk.botCallback({ chat: chatId, message: messageId, data }), ({ answer }) => {
      if (answer.alert && answer.message) {
        setCallbackAlert({
          title,
          message: answer.message,
          ...(answer.url === undefined ? {} : { url: answer.url }),
        });
        return;
      }
      if (answer.message) notify(answer.message);
      if (answer.url) openSafeTelegramUrl(answer.url);
    });
  }, [chatId, desk, notify, pendingBotActionKey, runBotEffect, title]);

  const handleBotWebApp = useCallback((
    messageId: number,
    button: Extract<TelegramInlineButton, { readonly kind: "webApp" }>,
    key: string,
  ) => {
    if (pendingBotActionKey !== undefined || chatId === TELEGRAM_SERVICE_ACCOUNT) return;
    const safeUrl = safeTelegramWebAppUrl(button.url);
    if (safeUrl === undefined) {
      notify("Mini Apps can only open verified HTTPS links.");
      return;
    }
    const target = messages.find((one) => one.id === messageId);
    const botPeer = target?.from?.startsWith("user:") ? target.from : chatId.startsWith("user:") ? chatId : undefined;
    if (botPeer === undefined) {
      setWebAppLaunch({ title: button.text, url: safeUrl });
      return;
    }
    runBotEffect(
      key,
      desk.requestWebApp({ chat: chatId, ...(botPeer === chatId ? {} : { bot: botPeer }), url: safeUrl }),
      ({ url }) => setWebAppLaunch({ title: button.text, url }),
    );
  }, [chatId, desk, messages, notify, pendingBotActionKey, runBotEffect]);

  const handleSwitchInline = useCallback((query: string) => {
    const trimmed = query.trim();
    const next = handle ? `${handle} ${trimmed}`.trim() : trimmed;
    onSetDraft(next === "" ? "" : `${next} `);
  }, [handle, onSetDraft]);

  const replyPrompt = useMemo(() => resolveReplyPrompt(chatId, messages), [messages, chatId]);
  const activeReplyKeyboard = replyPrompt.messageId !== undefined && dismissedKeyboardId !== replyPrompt.messageId
    ? replyPrompt.keyboard
    : undefined;
  const dismissReplyKeyboard = useCallback(() => {
    if (replyPrompt.messageId !== undefined) setDismissedKeyboardId(replyPrompt.messageId);
  }, [replyPrompt.messageId]);
  const sendQuickText = useCallback((text: string, dismissKeyboard = false) => {
    const trimmed = text.trim();
    if (trimmed === "") return;
    if (dismissKeyboard && replyPrompt.messageId !== undefined) setDismissedKeyboardId(replyPrompt.messageId);
    const send = { type: "send", text: trimmed } as const;
    if (desk.chatCan(send)) run(runtime, (d) => d.chat(send));
  }, [desk, replyPrompt.messageId, runtime]);
  const entityHandlers = useMemo<TelegramEntityHandlers>(() => ({
    onOpenMention: (username) => run(runtime, (d) => Effect.gen(function* () {
      yield* d.findPerson(username, session);
      if (d.shown.get().missing) notify(`Couldn’t open ${username}`);
    })),
    onOpenUserId: (userId) => openPeerDm(`user:${userId}`),
    onSearchTag,
    onRunBotCommand: (command) => sendQuickText(command),
  }), [notify, onSearchTag, openPeerDm, runtime, sendQuickText, session]);

  return {
    pendingBotActionKey,
    callbackAlert,
    webAppLaunch,
    commandsOpen,
    setCommandsOpen,
    activeReplyKeyboard,
    replyPlaceholder: replyPrompt.placeholder,
    dismissReplyKeyboard,
    sendQuickText,
    entityHandlers,
    handleBotCallback,
    handleBotWebApp,
    handleSwitchInline,
    closeCallbackAlert: () => setCallbackAlert(undefined),
    closeWebApp: () => setWebAppLaunch(undefined),
  };
}

function resolveChatTitle(shown: TelegramShown, row: TelegramChat | undefined, selfUserId: number | undefined): string {
  const { state, messages } = shown.conversation;
  const person = shown.person;
  const profileTitle = shown.profile?.chat === state.chat ? shown.profile.title : undefined;
  const broadcastTitle = state.kind === "BroadcastChannel"
    ? messages.find((one) => one.from === state.chat && one.fromName !== undefined && one.fromName !== "")?.fromName
    : undefined;
  return chatTitle(row, state.chat, selfUserId, profileTitle || (person !== undefined && state.chat === `user:${person.id}` ? personName(person) : broadcastTitle));
}

function useChatProfileActions({
  runtime,
  shown,
  photos,
  chatId,
  kind,
  title,
  handle,
  avatarSrc,
  saved,
  muted,
  selfUserId,
  ownerPeer,
}: {
  runtime: TelegramRuntime;
  shown: TelegramShown;
  photos: TelegramPhotos;
  chatId: string;
  kind: ChatKind;
  title: string;
  handle: string | undefined;
  avatarSrc: string | undefined;
  saved: boolean;
  muted: boolean;
  selfUserId: number | undefined;
  ownerPeer: string;
}) {
  const [profile, setProfile] = useState<TelegramProfileTarget | undefined>(undefined);
  const openProfileTarget = useCallback((target: TelegramProfileTarget) => {
    setProfile(target);
    run(runtime, (d) => d.loadProfile(target.peer));
  }, [runtime]);
  const closeProfile = useCallback(() => {
    setProfile(undefined);
    run(runtime, (d) => d.clearProfile());
  }, [runtime]);
  const openChatProfile = useCallback(() => {
    openProfileTarget({
      kind: "chat",
      peer: chatId,
      name: title,
      handle,
      avatarSrc,
      saved,
      subtitle: chatKindSubtitle(kind, saved, muted),
    });
  }, [avatarSrc, chatId, handle, kind, muted, openProfileTarget, saved, title]);
  const openSenderProfile = useCallback((message: TelegramMessage) => {
    const target = senderProfileTarget(message, shown, photos, selfUserId);
    if (target !== undefined) openProfileTarget(target);
  }, [openProfileTarget, photos, selfUserId, shown]);
  const canMessageProfile = profile !== undefined
    && profile.kind === "sender"
    && profile.peer.startsWith("user:")
    && profile.peer !== chatId
    && profile.peer !== ownerPeer;
  return { profile, canMessageProfile, closeProfile, openChatProfile, openSenderProfile };
}

function bindTelegramBack(desk: Desk, state: TelegramShown["conversation"]["state"], close: { readonly type: "closeChat" }, thinList?: string) {
  return (button: HTMLButtonElement | null) => {
    if (button === null || thinList === undefined) return;
    return suiteScreenDestination(button, () => {
      const source = button.closest("[data-alpha-telegram-conversation]");
      const parent = source?.closest("[data-alpha-view='Telegram']");
      const current = desk.shown.get();
      const conversation = current.conversation.state;
      if (!source || !parent || !desk.chatCan(close) || telegramListVisit(current) !== thinList
        || conversation.chat !== state.chat || conversation.read.ticket !== state.read.ticket || conversation.read.status !== "Loaded"
        || current.openedFrom?.chat !== state.chat || current.proposal !== undefined || current.chatSearching
        || conversation.replyTo !== 0 || conversation.op.outcome === "Sent" || conversation.deleteReview.showing
        || source.querySelector<HTMLTextAreaElement>("textarea[data-alpha-suite-control]")?.value !== "") return undefined;
      return (anchor) => {
        const restored = desk.shown.get();
        const list = anchor.closest("[data-alpha-telegram-list]");
        return anchor.closest("[data-alpha-view='Telegram']") === parent && !source.isConnected
          && hasMessagingListVisit(list, thinList)
          && restored.conversation.state.chat === "" && telegramListVisit(restored) === thinList;
      };
    }, JSON.stringify([thinList, state.chat, state.read.ticket]));
  };
}

type ChatSearchStage = "chat" | "menu" | "search";

function useTelegramChatThinBindings({
  desk, shown, state, standalone, ordinaryChat, unobstructed, composable, saved,
  profile, openedDocument, draft, searchingInChat, chatSearch, pinBusy, searchChat,
}: {
  readonly desk: Desk;
  readonly shown: TelegramShown;
  readonly state: TelegramShown["conversation"]["state"];
  readonly standalone: boolean;
  readonly ordinaryChat: boolean;
  readonly unobstructed: boolean;
  readonly composable: boolean;
  readonly saved: boolean;
  readonly profile: ReturnType<typeof useChatProfileActions>["profile"];
  readonly openedDocument: TelegramDocumentTarget | undefined;
  readonly draft: string;
  readonly searchingInChat: boolean;
  readonly chatSearch: ChatSearch | undefined;
  readonly pinBusy: boolean;
  readonly searchChat: (query: string) => void;
}) {
  const chatRef = useRef<HTMLDivElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const searchRef = useRef<HTMLDivElement>(null);
  const searchVisit = standalone && unobstructed && draft === "" && !pinBusy ? telegramChatVisit(shown) : undefined;
  const profileVisit = standalone && ordinaryChat && composable && state.kind === "DirectMessage" && !saved
    && openedDocument === undefined && profile?.kind === "chat" && profile.peer === state.chat
    && draft === "" && !searchingInChat && !shown.chatSearching && !pinBusy
    ? telegramChatVisit(shown) : undefined;
  const bindProfileClose = (button: HTMLButtonElement | null) => {
    if (!button || profileVisit === undefined || profile === undefined) return undefined;
    return suiteScreenDestination(button, () => {
      const sheet = button.closest("[data-alpha-suite-layer='telegram-profile'][data-state='open']");
      const chat = chatRef.current;
      const timeline = chat?.querySelector("[data-alpha-chat-scroller]");
      const composer = chat?.querySelector<HTMLTextAreaElement>("textarea");
      if (!sheet || !chat || !timeline || !composer || composer.value !== "" || telegramChatVisit(desk.shown.get()) !== profileVisit) return undefined;
      return (drawn) => {
        const latest = desk.shown.get();
        return drawn === chat && chatRef.current === chat && chat.contains(timeline) && chat.contains(composer) && composer.value === ""
          && !sheet.isConnected && telegramChatVisit(latest) === profileVisit
          && latest.profile === undefined && !latest.profileLoading && latest.profileError === undefined;
      };
    }, profile);
  };
  const fileVisit = standalone && ordinaryChat && composable && state.kind === "DirectMessage" && profile === undefined
    && openedDocument?.chat === state.chat && draft === "" && !searchingInChat && !shown.chatSearching && !pinBusy
    ? telegramChatVisit(shown) : undefined;
  const bindFileClose = (button: HTMLButtonElement | null) => {
    if (!button || fileVisit === undefined || openedDocument === undefined) return undefined;
    const file = openedDocument;
    const sameFile = () => {
      const latest = desk.shown.get();
      return telegramChatVisit(latest) === fileVisit && latest.conversation.messages.some(({ id, media }) =>
        id === file.messageId && media?.id === file.media.id && media.kind === file.media.kind
        && media.name === file.media.name && media.mime === file.media.mime && media.size === file.media.size);
    };
    return suiteScreenDestination(button, () => {
      const sheet = button.closest("[data-alpha-suite-layer='telegram-file'][data-state='open']");
      const chat = chatRef.current;
      const timeline = chat?.querySelector("[data-alpha-chat-scroller]");
      const row = timeline?.querySelector(`[data-message-id="${file.messageId}"]`);
      const composer = chat?.querySelector<HTMLTextAreaElement>("textarea");
      if (!sheet || !chat || !timeline || !row || !composer || composer.value !== "" || !sameFile()) return undefined;
      return (drawn) => drawn === chat && chatRef.current === chat && chat.contains(timeline) && timeline.contains(row)
        && !sheet.isConnected && chat.contains(composer) && composer.value === "" && sameFile();
    }, JSON.stringify([fileVisit, file.messageId, file.media.id]));
  };
  const searchStage = (stage: ChatSearchStage) => stage === "chat" ? chatRef.current : stage === "menu" ? menuRef.current : searchRef.current;
  const searchCurrent = () => searchVisit !== undefined && telegramChatVisit(desk.shown.get()) === searchVisit;
  const bindSearchStage = (control: HTMLElement | null, from: ChatSearchStage, to: ChatSearchStage) => {
    if (control === null || searchVisit === undefined) return undefined;
    return suiteScreenDestination(control, () => {
      const chat = chatRef.current;
      const timeline = chat?.querySelector("[data-alpha-chat-scroller]");
      const source = searchStage(from);
      if (!chat?.isConnected || !timeline || !source?.contains(control) || !searchCurrent()) return undefined;
      return (anchor) => {
        if (chatRef.current !== chat || !chat.contains(timeline) || anchor !== searchStage(to) || !searchCurrent()
          || (from !== "chat" && source.isConnected && source.dataset.state !== "closed")) return false;
        if (to === "menu") return anchor.getAttribute("data-state") === "open" && anchor.querySelector("[data-alpha-suite-control='telegram-chat-search']") !== null;
        if (to === "search") return chat.contains(anchor) && anchor.querySelector("input[data-alpha-suite-control]") !== null;
        const latest = desk.shown.get();
        return !latest.chatSearching && latest.chatFound === undefined && anchor.querySelector("[data-alpha-suite-control='telegram-chat-options']") !== null;
      };
    }, JSON.stringify([searchVisit, from, to]));
  };
  const bindChatQuery = (input: HTMLInputElement | null) => {
    if (input === null || !chatSearch || searchVisit === undefined) return undefined;
    const current = () => searchCurrent() && searchRef.current?.contains(input) === true && chatRef.current?.contains(input) === true;
    return bindScreenFill(input, (query) => current() && input.value === chatSearch.query && query.length <= 4_000 ? {
      apply: () => searchChat(query),
      confirmed: () => current() && input.value === query,
    } : undefined);
  };
  const bindClearChatQuery = (button: HTMLButtonElement | null) => {
    if (!button || !chatSearch || chatSearch.query === "" || searchVisit === undefined) return undefined;
    const revision = String(chatSearch.revision);
    return suiteScreenDestination(button, () => {
      const chat = chatRef.current;
      const panel = searchRef.current;
      const timeline = chat?.querySelector("[data-alpha-chat-scroller]");
      const input = panel?.querySelector<HTMLInputElement>("input[type='search']");
      if (!chat || !panel || !timeline || !input || !chat.contains(panel) || !panel.contains(button)
        || panel.getAttribute("data-alpha-draft-revision") !== revision || input.value !== chatSearch.query || !searchCurrent()) return undefined;
      const next = String(chatSearch.revision + 1);
      return (arrived) => {
        const latest = desk.shown.get();
        return arrived === panel && searchRef.current === panel && chatRef.current === chat
          && chat.contains(panel) && chat.contains(timeline) && panel.contains(input) && !button.isConnected
          && panel.getAttribute("data-alpha-draft-revision") === next && input.value === ""
          && searchCurrent() && !latest.chatSearching && latest.chatFound === undefined
          && panel.querySelector("[aria-label='Chat search results'],[aria-label='Searching messages']") === null;
      };
    }, JSON.stringify([searchVisit, revision]));
  };
  return { chatRef, menuRef, searchRef, searchVisit, profileVisit, bindProfileClose, fileVisit, bindFileClose, bindSearchStage, bindChatQuery, bindClearChatQuery };
}

/** Opens the chat search's match, loading older messages until the chat holds it. */
function useChatMatch({ runtime, desk, found, title, closeChatSearch, jumpTo, notify }: {
  readonly runtime: TelegramRuntime;
  readonly desk: Desk;
  readonly found: TelegramShown["chatFound"];
  readonly title: string;
  readonly closeChatSearch: () => void;
  readonly jumpTo: ReturnType<typeof useReplyJump>["jumpTo"];
  readonly notify: (label: string) => void;
}) {
  const [seekingMatch, setSeekingMatch] = useState(false);
  const openMatch = (match: TelegramMessage) => {
    const sender = match.out ? "You" : match.fromName ?? title;
    const loaded = () => desk.shown.get().conversation.messages.some((one) => one.id === match.id);
    const reveal = () => {
      closeChatSearch();
      jumpTo(match.id, sender, true);
    };
    if (loaded()) {
      reveal();
      return;
    }
    const searchOpen = () => desk.shown.get().chatFound === found;
    const older = { type: "loadOlder" } as const;
    setSeekingMatch(true);
    void runtime.runPromise(Effect.gen(function* () {
      while (!loaded() && searchOpen() && desk.chatCan(older)) yield* desk.chat(older);
    })).then(() => {
      // eslint-disable-next-line @eslint-react/dom-no-flush-sync -- the jump finds its message in the page, so the loaded one must be drawn first
      flushSync(() => setSeekingMatch(false));
      if (!searchOpen()) return;
      if (loaded()) reveal();
      else notify("Couldn’t load that message");
    });
  };
  return { seekingMatch, openMatch };
}

function Chat({ runtime, desk, shown, photos, media, thinList, standalone }: {
  runtime: TelegramRuntime; desk: Desk; shown: TelegramShown; photos: TelegramPhotos; media: TelegramMedia; thinList?: string; standalone: boolean;
}) {
  const [draft, setDraft] = useState("");
  const [editing, setEditing] = useState<{ readonly id: number; readonly text: string } | undefined>(undefined);
  const [photoPreview, setPhotoPreview] = useState<{ readonly src: string; readonly name: string } | undefined>(undefined);
  const [openedDocument, setOpenedDocument] = useState<TelegramDocumentTarget>();
  const [forwarding, setForwarding] = useState<TelegramMessage | undefined>(undefined);
  const [chatSearch, setChatSearch] = useState<ChatSearch>();
  const searchingInChat = chatSearch !== undefined;
  const { toast, notify, copy } = useCopyToast(runtime);
  const { conversation, list } = shown;
  const { state } = conversation;
  const session = telegramSession(shown.status);
  const selfUserId = shown.status?.user?.id;
  const ownerPeer = selfUserId === undefined ? "" : `user:${selfUserId}`;
  const saved = isSavedMessages(state.chat, selfUserId);
  const row = knownChatOf(shown, state.chat);
  const title = resolveChatTitle(shown, row, selfUserId);
  const handle = chatHandle(row, selfUserId);
  const avatarSrc = saved ? undefined : photoSrc(photos, state.chat, photoVersionOf(shown, state.chat));
  const muted = (row?.muteUntil ?? 0) * 1000 > (shown.status?.now ?? 0) || list.state.mutedChats.includes(state.chat);
  const muting = { type: "toggleMute", chat: state.chat, muted: !muted } as const;
  const composable = ConversationMachine.composable(state);
  const messages = useMemo(() => [...conversation.messages].reverse(), [conversation.messages]);
  const pinnedId = shown.pinnedByChat[state.chat];
  const pinnedMessage = pinnedId === undefined ? undefined : messages.find((one) => one.id === pinnedId);
  const { profile, canMessageProfile, closeProfile, openChatProfile, openSenderProfile } = useChatProfileActions({
    runtime, shown, photos, chatId: state.chat, kind: state.kind, title, handle, avatarSrc, saved, muted, selfUserId, ownerPeer,
  });
  const { pinBusy, pinNotice, openPeerDm, handlePinMessage, handleForwardTo, handleSendMedia } = useChatPrimaryActions({
    runtime, desk, session, chatId: state.chat, replyTo: state.replyTo, selfUserId, forwarding, notify,
  });
  const searchTagInChat = useCallback((tag: string) => {
    setChatSearch((search) => ({ query: tag, revision: (search?.revision ?? 0) + 1 }));
    run(runtime, (d) => d.searchChat(state.chat, tag));
  }, [runtime, state.chat]);
  const extended = useChatExtendedActions({
    runtime, desk, session, chatId: state.chat, title, handle, messages, notify, openPeerDm, onSetDraft: setDraft, onSearchTag: searchTagInChat,
  });
  const startEdit = useCallback((id: number) => {
    const text = messages.find((message) => message.id === id)?.text;
    if (text === undefined) return;
    setEditing({ id, text });
    setDraft(text);
  }, [messages]);
  const openPhoto = useCallback((src: string, name: string) => setPhotoPreview({ src, name }), []);
  const openDocument = useCallback((message: TelegramMessage) => {
    const { media } = message;
    if (media === undefined) return;
    setOpenedDocument({ chat: state.chat, messageId: message.id, media });
    run(runtime, (d) => d.readMedia(state.chat, message.id, media.id));
  }, [runtime, state.chat]);
  const openForward = useCallback((message: TelegramMessage) => {
    setForwarding(message);
    run(runtime, (d) => d.findDestinations(""));
  }, [runtime]);
  const closeChatSearch = useCallback(() => {
    setChatSearch(undefined);
    run(runtime, (d) => d.clearChatSearch());
  }, [runtime]);
  const openChatSearch = () => setChatSearch((search) => search ?? { query: "", revision: 0 });
  const searchChat = (query: string) => {
    setChatSearch((search) => search === undefined ? search : { query, revision: search.revision + 1 });
    run(runtime, (d) => d.searchChat(state.chat, query));
  };
  const copyMessage = useCallback((message: TelegramMessage) => { copy(message.text, "Copied message"); }, [copy]);
  const copyHandle = useCallback((value: string) => { copy(value, `Copied ${value}`); }, [copy]);
  const copyUrl = useCallback((url: string) => { copy(url, "Copied link"); }, [copy]);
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
  const cleanChat = state.replyTo === 0 && editing === undefined
    && forwarding === undefined && photoPreview === undefined && shown.proposal === undefined
    && state.op.outcome !== "Sent" && !state.deleteReview.showing;
  const visit = standalone && cleanChat && profile === undefined && openedDocument === undefined && composable
    && state.kind !== "BroadcastChannel" && draft === "" && !searchingInChat && !shown.chatSearching && !pinBusy
    ? telegramChatVisit(shown) : undefined;
  const attachments = useChatSheet("telegram-attachments", visit, () => {
    const latest = desk.shown.get();
    return visit !== undefined && !latest.chatSearching && telegramChatVisit(latest) === visit
      && ConversationMachine.composable(latest.conversation.state);
  });
  const ordinaryChat = cleanChat && !attachments.open;
  const unobstructed = ordinaryChat && profile === undefined && openedDocument === undefined;
  const canOfferDraft = shown.status?.auth.stage === "Authenticated" && composable && state.kind !== "BroadcastChannel" && unobstructed;
  const thinDraft = canOfferDraft && !searchingInChat;
  const chatLayer = canOfferDraft ? "telegram-composer" : "telegram-chat";
  const { chatRef, menuRef, searchRef, searchVisit, profileVisit, bindProfileClose, fileVisit, bindFileClose, bindSearchStage, bindChatQuery, bindClearChatQuery } = useTelegramChatThinBindings({
    desk, shown, state, standalone, ordinaryChat, unobstructed, composable, saved,
    profile, openedDocument, draft, searchingInChat, chatSearch, pinBusy, searchChat,
  });
  const sendComposed = (sending: ComposerSend) => {
    const { replyTo } = state;
    const toldBefore = conversation.told;
    setDraft("");
    setEditing(undefined);
    run(runtime, (d) => Effect.gen(function* () {
      yield* d.chat(sending);
      const { told } = d.shown.get().conversation;
      if (told === toldBefore || told?.outcome !== "not-delivered" || chatRef.current?.querySelector("textarea")?.value !== "") return;
      setDraft(sending.text);
      setEditing(editing);
      const replyAgain = { type: "setReply", msg: replyTo } as const;
      if (replyTo > 0 && d.shown.get().conversation.state.replyTo === 0 && d.chatCan(replyAgain)) yield* d.chat(replyAgain);
    }));
  };
  const { seekingMatch, openMatch } = useChatMatch({ runtime, desk, found: shown.chatFound, title, closeChatSearch, jumpTo, notify });
  const close = { type: "closeChat" } as const;
  const offersBack = thinList !== undefined && thinDraft && draft === "" && desk.chatCan(close) && state.read.status === "Loaded"
    && shown.openedFrom?.chat === state.chat && !shown.chatSearching && !pinBusy;
  const bindBack = bindTelegramBack(desk, state, close, thinList);
  const told = conversation.told;
  const headerSubtitle = handle ?? (state.kind !== "DirectMessage" || muted ? chatKindSubtitle(state.kind, saved, muted) : undefined);
  return (
    <div
      ref={chatRef}
      data-alpha-telegram-conversation
      data-alpha-suite-layer={thinDraft ? chatLayer : !searchingInChat && searchVisit !== undefined ? chatLayer : undefined}
      className={`flex h-full min-h-0 flex-col bg-background text-foreground ${launcherTop}`}
    >
      <span role="status" aria-live="polite" className="sr-only">{announcement}</span>
      <AppHeader
        title={title}
        detail
        leading={backButton(() => run(runtime, (d) => d.chat(close)), "Back to chats",
          offersBack ? { layer: "telegram-chat-filters", bind: bindBack } : undefined)}
        titleControl={<ChatHeaderTitle title={title} subtitle={headerSubtitle} saved={saved} avatarSrc={avatarSrc} onOpenProfile={openChatProfile} />}
        className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 border-b border-border/50"
      >
        <ChatOptionsMenu
          canToggleMute={desk.listCan(muting)}
          muted={muted}
          onOpenSearch={openChatSearch}
          onToggleMute={() => run(runtime, (d) => d.list(muting))}
          thin={!searchingInChat && searchVisit !== undefined ? {
            trigger: (button) => bindSearchStage(button, "chat", "menu"), menu: menuRef,
            search: (item) => bindSearchStage(item, "menu", "search"),
          } : undefined}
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
      {chatSearch !== undefined ? (
        <InChatSearchBar
          query={chatSearch.query}
          searching={shown.chatSearching || seekingMatch}
          matches={shown.chatFound?.messages}
          nowMs={nowMs}
          chatTitle={title}
          onQueryChange={searchChat}
          onSelectMatch={openMatch}
          onClose={closeChatSearch}
          thin={searchVisit === undefined ? undefined : {
            panel: searchRef, query: bindChatQuery, clear: bindClearChatQuery, chatLayer, revision: chatSearch.revision,
            close: (button) => bindSearchStage(button, "search", "chat"),
          }}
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
            <div className="flex justify-center px-2.5 pt-1 pb-0.5">
              <Button size="sm" variant="secondary" className="h-8 rounded-full px-3.5 text-xs font-medium text-muted-foreground hover:text-foreground" onClick={() => run(runtime, (d) => d.chat({ type: "loadOlder" }))}>Load older messages</Button>
            </div>
          ) : null}
          {state.read.status === "Loading" && messages.length === 0 ? <div className="flex justify-center py-6"><Spinner label="Loading messages" /></div> : null}
          {state.read.status === "Failed" ? <Banner variant="destructive" className="mx-2.5">Couldn’t load messages</Banner> : null}
          {told?.outcome === "not-delivered" ? <Banner variant="destructive" className="mx-2.5">Not sent</Banner> : null}
          {told?.outcome === "unknown" ? <Banner variant="warn" className="mx-2.5">Telegram didn’t confirm. Check the chat before trying again.</Banner> : null}
          {pinNotice ? <Banner variant="warn" className="mx-2.5">{pinNotice}</Banner> : null}
          <Timeline
            runtime={runtime}
            desk={desk}
            shown={shown}
            state={state}
            messages={messages}
            photos={photos}
            media={media}
            title={title}
            highlightedId={highlightedId}
            pinnedId={pinnedId}
            pendingBotActionKey={extended.pendingBotActionKey}
            entityHandlers={extended.entityHandlers}
            onCopy={copyMessage}
            onForward={openForward}
            onPin={handlePinMessage}
            onEdit={startEdit}
            onJump={jumpTo}
            onOpenPhoto={openPhoto}
            onOpenDocument={openDocument}
            onOpenSender={openSenderProfile}
            onBotCallback={extended.handleBotCallback}
            onBotWebApp={extended.handleBotWebApp}
            onSwitchInline={extended.handleSwitchInline}
          />
          <div data-alpha-scroll-sentinel="" aria-hidden className="h-0 w-0 shrink-0" />
        </div>
        {messages.length > 0 ? <JumpToLatestButton onClick={jumpToBottom} onBlur={handleJumpBlur} /> : null}
      </div>
      <ChatFooter runtime={runtime} desk={desk} state={state} title={title} avatarSrc={avatarSrc} composable={composable}
        muted={muted} muting={muting} draft={draft} editing={editing} replying={replying} thinDraft={thinDraft}
        botCommands={state.chat === TELEGRAM_SERVICE_ACCOUNT ? [] : shown.botCommands} replyKeyboard={extended.activeReplyKeyboard}
        replyPlaceholder={extended.replyPlaceholder} commandsOpen={extended.commandsOpen} onCommandsOpenChange={extended.setCommandsOpen}
        onSendQuickText={extended.sendQuickText} onDismissReplyKeyboard={extended.dismissReplyKeyboard} onDraftChange={setDraft}
        onClearEdit={() => setEditing(undefined)} onSend={sendComposed} onOpenAlpha={openAlpha} onOpenAttach={attachments.onOpen}
        thinAttach={attachments.trigger} />
      <ChatOverlays runtime={runtime} desk={desk} shown={shown} photos={photos} media={media} title={title} selfUserId={selfUserId}
        ownerPeer={ownerPeer} muted={muted} muting={muting} profile={profile} canMessageProfile={canMessageProfile} forwarding={forwarding}
        attaching={attachments.open} thinClose={attachments.close} replying={replying} toast={toast} photoPreview={photoPreview} openedDocument={openedDocument}
        webAppLaunch={extended.webAppLaunch} callbackAlert={extended.callbackAlert}
        closeDocumentForAlpha={fileVisit === undefined ? undefined : bindFileClose} onCloseProfile={closeProfile}
        closeProfileForAlpha={profileVisit === undefined ? undefined : bindProfileClose} onOpenPeerDm={openPeerDm}
        onCopyHandle={copyHandle} onCopyUrl={copyUrl} onForward={handleForwardTo} onCloseForward={() => setForwarding(undefined)}
        onSendMedia={handleSendMedia} onCloseAttach={attachments.onClose} onClosePhotoPreview={() => setPhotoPreview(undefined)}
        onCloseDocument={() => setOpenedDocument(undefined)} onCloseWebApp={extended.closeWebApp} onCloseCallbackAlert={extended.closeCallbackAlert} />
    </div>
  );
}

/**
 * Telegram on the phone: the owner's account as the agent holds it, through eliza's Telegram client and its chat list
 * and conversation machines. Each control is offered only when those machines allow its event.
 */
export function TelegramScreen({ runtime, onBack }: TelegramScreenProps) {
  const { desk, shown, photos, media } = useDesk(runtime);
  const standalone = use(StandaloneView) === "Telegram";
  const session = telegramSession(shown.status);
  if (shown.status === undefined || !telegramShowsChats(shown.status.auth.stage)) return <SignIn runtime={runtime} shown={shown} onBack={onBack} />;
  return shown.conversation.state.chat !== ""
    ? <Chat key={`${session}:${shown.conversation.state.chat}`} runtime={runtime} desk={desk} shown={shown} photos={photos} media={media}
        thinList={standalone ? telegramListVisit(shown) : undefined} standalone={standalone} />
    : <Chats key={session} runtime={runtime} desk={desk} shown={shown} photos={photos} onBack={onBack} />;
}

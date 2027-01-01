// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "A search goes to the agent once typing pauses, and clearing it shows the chats at once"
import type { ChatListMachine, SignalChat } from "@elizaos/plugin-signal-client";
import type { Effect } from "effect";
import {
  AppHeader,
  Avatar,
  Banner,
  Button,
  EmptyState,
  ListGroup,
  ListRow,
  Menu,
  MenuContent,
  MenuItem,
  MenuTrigger,
  SearchField,
  Tabs,
  TabsList,
  TabsTrigger,
  cn,
  dockClearance,
  focusRing,
  formatListTime,
} from "@repo/ui";
import {
  Archive,
  Bell,
  BellOff,
  CheckCheck,
  ChevronLeft,
  Ellipsis,
  Laptop,
  MessageCircle,
  Pencil,
  Pin,
  RefreshCw,
  Settings,
  ShieldAlert,
  SquarePen,
  Timer,
  Users,
} from "lucide-react";
import { useMemo, useState } from "react";
import { bindScreenControlVisit } from "../assistant/screen-dom.ts";
import {
  compareSignalChats,
  formatDisappearingShort,
  groupSenderLabel,
  proposalOutcomeMessage,
  safeLabel,
  signalAvatarSrc,
  signalPersonLabel,
} from "./helpers.ts";
import type { SignalDesk, SignalShown } from "./desk.vibe";
import { SignalProposalCard } from "./Sheets.tsx";
import { SignalReceiptTicks, SignalUndoSendBanner } from "./SignalWidgets.tsx";

type RunDesk = (work: (desk: SignalDesk.Shape) => Effect.Effect<unknown, never, never>) => void;
type SignalTabFilter = ChatListMachine.Filter;

const FILTER_TABS: ReadonlyArray<{ readonly value: SignalTabFilter; readonly label: string }> = [
  { value: "AllChats", label: "All" },
  { value: "UnreadChats", label: "Unread" },
  { value: "GroupChats", label: "Groups" },
  { value: "RequestsChats", label: "Requests" },
  { value: "ArchivedChats", label: "Archived" },
];

function previewOfChat(chat: SignalChat): string | undefined {
  const last = chat.lastMessage;
  if (last === undefined) return undefined;
  if (last.deletedForEveryone === true) return "Message deleted";
  if (last.text !== "") return last.text;
  const attachment = last.attachments?.[0];
  if (attachment === undefined) return undefined;
  if (attachment.voiceNote === true || attachment.mime.startsWith("audio/")) return "Voice message";
  if (attachment.mime.startsWith("image/")) return "Photo";
  if (attachment.mime.startsWith("video/")) return "Video";
  return attachment.fileName ?? "Attachment";
}

function previewSenderOfChat(
  chat: SignalChat,
  allChats: readonly SignalChat[],
  uniqueDirectNames: Readonly<Record<string, boolean>>,
): string | undefined {
  const last = chat.lastMessage;
  if (last === undefined || chat.kind === "NoteToSelf") return undefined;
  if (last.out) return "You";
  if (chat.kind === "GroupV2") return groupSenderLabel(last, allChats, uniqueDirectNames);
  return undefined;
}

function emptyChatsCopy(tab: SignalTabFilter, searchQuery: string): { readonly title: string; readonly detail?: string; readonly offerSync?: boolean } {
  if (searchQuery !== "") {
    return { title: "No matching chats", detail: `No Signal conversations match "${searchQuery}".` };
  }
  switch (tab) {
    case "UnreadChats":
      return { title: "No unread chats", detail: "You're all caught up." };
    case "GroupChats":
      return { title: "No groups yet", detail: "Create a group or sync from your primary phone." };
    case "RequestsChats":
      return { title: "No message requests" };
    case "ArchivedChats":
      return { title: "No archived chats" };
    case "DirectChats":
    case "NoteToSelf":
    case "AllChats":
      return {
        title: "No conversations yet",
        detail: "Sync your contacts and chats from your primary Signal phone, or start a new chat.",
        offerSync: true,
      };
  }
}

function SignalChatsHeader({
  syncing,
  listedRead,
  onBack,
  onSyncFromPhone,
  onOpenNewGroup,
  onOpenLinkedDevices,
  onMarkListedRead,
  onOpenSettings,
}: {
  readonly syncing: boolean;
  readonly listedRead: SignalShown["listedRead"];
  readonly onBack?: (() => void) | undefined;
  readonly onSyncFromPhone: () => void;
  readonly onOpenNewGroup: () => void;
  readonly onOpenLinkedDevices: () => void;
  readonly onMarkListedRead: (item: HTMLElement) => void;
  readonly onOpenSettings: () => void;
}) {
  return (
    <AppHeader
      title="Signal"
      leading={onBack ? (
        <Button variant="ghost" size="icon" aria-label="Back" onClick={onBack}>
          <ChevronLeft aria-hidden />
        </Button>
      ) : undefined}
      className="mx-auto w-full max-w-(--breakpoint-md) shrink-0"
    >
      <Menu>
        <MenuTrigger asChild>
          <Button variant="ghost" size="icon" aria-label="Signal options">
            <Ellipsis aria-hidden />
          </Button>
        </MenuTrigger>
        <MenuContent align="end">
          <MenuItem disabled={syncing} onSelect={onSyncFromPhone}>
            <RefreshCw aria-hidden className={cn("size-4", syncing && "animate-spin")} />
            Sync from phone
          </MenuItem>
          <MenuItem onSelect={onOpenNewGroup}>
            <Users aria-hidden className="size-4" />
            New group
          </MenuItem>
          <MenuItem onSelect={onOpenLinkedDevices}>
            <Laptop aria-hidden className="size-4" />
            Linked devices
          </MenuItem>
          <MenuItem
            data-consequence="outward"
            data-screen-press-receipt=""
            ref={(item) => item ? bindScreenControlVisit(item, listedRead) : undefined}
            onSelect={(event) => {
              if (event.target instanceof HTMLElement) onMarkListedRead(event.target);
            }}
          >
            <CheckCheck aria-hidden className="size-4" />
            Mark listed chats read
          </MenuItem>
          <MenuItem onSelect={onOpenSettings}>
            <Settings aria-hidden className="size-4" />
            Settings
          </MenuItem>
        </MenuContent>
      </Menu>
    </AppHeader>
  );
}

function SignalChatListRow({
  chat,
  avatarSrc,
  allChats,
  uniqueDirectNames,
  typing,
  now,
  onSelect,
  onPin,
  onMute,
  onArchive,
}: {
  readonly chat: SignalChat;
  readonly avatarSrc: string | undefined;
  readonly allChats: readonly SignalChat[];
  readonly uniqueDirectNames: Readonly<Record<string, boolean>>;
  readonly typing: boolean;
  readonly now: number;
  readonly onSelect: () => void;
  readonly onPin: () => void;
  readonly onMute: () => void;
  readonly onArchive: () => void;
}) {
  const displayTitle = safeLabel(chat);
  const preview = previewOfChat(chat);
  const previewSender = previewSenderOfChat(chat, allChats, uniqueDirectNames);
  const time = chat.lastMessage ? formatListTime(chat.lastMessage.timestamp, now) || undefined : undefined;
  const hasUnread = chat.unread > 0;
  const showOutgoingTick = !typing && chat.lastMessage?.out === true && chat.lastMessage.deletedForEveryone !== true;
  const badgeText = chat.unread > 99 ? "99+" : String(chat.unread);

  return (
    <div className="flex items-center transition-colors duration-fast ease-standard hover:bg-accent/60">
      <button
        type="button"
        onClick={onSelect}
        className={cn(
          focusRing,
          "flex min-h-[4.5rem] min-w-0 flex-1 items-center gap-3 px-3 py-2.5 text-left text-foreground focus-visible:-outline-offset-focus active:bg-accent",
        )}
      >
        <span className="relative flex shrink-0">
          {chat.kind === "NoteToSelf" ? (
            <span className="flex size-10 shrink-0 items-center justify-center rounded-full bg-alpha text-alpha-foreground">
              <Pencil aria-hidden className="size-4" />
            </span>
          ) : (
            <Avatar size="md" name={displayTitle} src={signalAvatarSrc(avatarSrc)} aria-hidden />
          )}
        </span>
        <span className="flex min-w-0 flex-1 flex-col gap-0.5">
          <span className="flex items-center gap-1.5">
            <span
              className={cn(
                "min-w-0 flex-1 truncate text-prose leading-snug",
                hasUnread ? "font-semibold text-foreground" : "font-medium text-foreground",
              )}
            >
              {displayTitle}
            </span>
            {chat.disappearingSeconds > 0 ? (
              <Timer
                role="img"
                aria-label={`Disappearing ${formatDisappearingShort(chat.disappearingSeconds)}`}
                className="size-3.5 shrink-0 text-muted-foreground"
              />
            ) : null}
            {chat.safetyState === "Changed" ? (
              <ShieldAlert
                role="img"
                aria-label="Safety number changed"
                className="size-3.5 shrink-0 text-warn"
              />
            ) : null}
            {chat.pinned && !chat.archived ? (
              <Pin role="img" aria-label="Pinned" className="size-3.5 shrink-0 text-muted-foreground" />
            ) : null}
            {chat.muted ? (
              <BellOff role="img" aria-label="Muted" className="size-3.5 shrink-0 text-muted-foreground" />
            ) : null}
            {time ? (
              <span
                className={cn(
                  "shrink-0 text-xs tabular-nums",
                  hasUnread && !chat.muted ? "font-medium text-primary" : "text-muted-foreground",
                )}
              >
                {time}
              </span>
            ) : null}
          </span>
          <span className="flex items-center gap-2">
            {typing ? (
              <span className="min-w-0 flex-1 truncate text-sm font-medium text-primary">Typing…</span>
            ) : (
              <span
                data-screen-withheld=""
                className={cn(
                  "flex min-w-0 flex-1 items-center gap-1 truncate text-sm leading-snug",
                  hasUnread && !chat.muted ? "text-foreground/90" : "text-muted-foreground",
                )}
              >
                {showOutgoingTick ? <SignalReceiptTicks status={chat.lastMessage?.receiptStatus} /> : null}
                <span className="min-w-0 truncate">
                  {previewSender ? <span className="font-medium text-foreground">{`${previewSender}: `}</span> : null}
                  {preview}
                </span>
              </span>
            )}
            {hasUnread ? (
              <span
                aria-label={`${chat.unread} unread`}
                className={cn(
                  "inline-flex h-5.5 min-w-5.5 shrink-0 items-center justify-center rounded-full px-1.5 text-xs font-semibold tabular-nums",
                  chat.muted ? "bg-muted text-muted-foreground" : "bg-primary text-primary-foreground",
                )}
              >
                {badgeText}
              </span>
            ) : null}
          </span>
        </span>
      </button>
      <div className="pr-1">
        <Menu>
          <MenuTrigger asChild>
            <Button variant="ghost" size="icon" aria-label={`Actions for ${displayTitle}`} className="size-10 text-muted-foreground">
              <Ellipsis aria-hidden className="size-4" />
            </Button>
          </MenuTrigger>
          <MenuContent align="end" aria-label="Chat actions">
            <MenuItem onSelect={onPin}>
              <Pin aria-hidden className="size-4" />
              {chat.pinned ? "Unpin" : "Pin"}
            </MenuItem>
            <MenuItem onSelect={onMute}>
              {chat.muted ? <Bell aria-hidden className="size-4" /> : <BellOff aria-hidden className="size-4" />}
              {chat.muted ? "Unmute" : "Mute"}
            </MenuItem>
            <MenuItem onSelect={onArchive}>
              <Archive aria-hidden className="size-4" />
              {chat.archived ? "Unarchive" : "Archive"}
            </MenuItem>
          </MenuContent>
        </Menu>
      </div>
    </div>
  );
}

/** Telegram-aligned Signal Chats List view with always-accessible search, dynamic filter rail, sync action, and dock-aware layout. */
export function SignalChatsView({
  shown,
  canLoadMore,
  onMarkListedRead,
  onBack,
  onOpenChat,
  onOpenNewChat,
  onOpenNewGroup,
  onOpenLinkedDevices,
  onOpenSettings,
  onEditProposal,
  runDesk,
}: {
  readonly shown: SignalShown;
  readonly canLoadMore: boolean;
  readonly onMarkListedRead: (item: HTMLElement) => void;
  readonly onBack?: (() => void) | undefined;
  readonly onOpenChat: (chat: SignalChat) => void;
  readonly onOpenNewChat: () => void;
  readonly onOpenNewGroup: () => void;
  readonly onOpenLinkedDevices: () => void;
  readonly onOpenSettings: () => void;
  readonly onEditProposal: () => void;
  readonly runDesk: RunDesk;
}) {
  const machineQuery = shown.list.state.selected.query;
  const [prevMachineQuery, setPrevMachineQuery] = useState(machineQuery);
  const [searchText, setSearchText] = useState(machineQuery);

  if (machineQuery !== prevMachineQuery) {
    setPrevMachineQuery(machineQuery);
    setSearchText(machineQuery);
  }

  const activeTab = shown.list.state.selected.tab;
  const unreadTotal = shown.list.attention.unread;
  const requestCount = shown.list.attention.requests;
  const searchQuery = searchText.trim();
  const outcomeBanner = proposalOutcomeMessage(shown.decidedOpKind, shown.decided);

  const visibleTabs = useMemo(
    () => FILTER_TABS.filter((tab) => tab.value !== "RequestsChats" || requestCount > 0 || activeTab === "RequestsChats"),
    [activeTab, requestCount],
  );

  const visibleChats = useMemo(
    () => [...shown.list.chats].sort(compareSignalChats),
    [shown.list.chats],
  );

  const chatById = useMemo(() => {
    const map = new Map<string, SignalChat>();
    for (const chat of shown.allChats) map.set(chat.chat, chat);
    for (const chat of visibleChats) map.set(chat.chat, chat);
    return map;
  }, [shown.allChats, visibleChats]);

  const handleSearchChange = (next: string) => {
    setSearchText(next);
    runDesk((desk) => desk.search(next));
  };

  const empty = emptyChatsCopy(activeTab, searchQuery);

  return (
    <div
      data-signal-surface="chats"
      data-story='spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"' data-quint="signalShowsChats"
      className="relative flex h-full min-h-0 flex-col bg-background pt-[var(--alpha-safe-top)] text-foreground"
    >
      <SignalChatsHeader
        syncing={shown.syncing}
        listedRead={shown.listedRead}
        onBack={onBack}
        onSyncFromPhone={() => runDesk((desk) => desk.syncFromPhone())}
        onOpenNewGroup={onOpenNewGroup}
        onOpenLinkedDevices={onOpenLinkedDevices}
        onMarkListedRead={onMarkListedRead}
        onOpenSettings={onOpenSettings}
      />

      <div className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 flex-col gap-2 px-3 pb-2">
        <SearchField
          aria-label="Search Signal"
          placeholder="Search Signal chats & messages"
          clearLabel="Clear Signal search"
          value={searchText}
          onValueChange={handleSearchChange}
        />

        <Tabs
          value={activeTab}
          onValueChange={(next) => runDesk((desk) => desk.list({ type: "chooseFilter", tab: next as SignalTabFilter }))}
        >
          <TabsList aria-label="Filter Signal chats" className="gap-1 overflow-x-auto">
            {visibleTabs.map((tab) => {
              const count = tab.value === "UnreadChats" ? unreadTotal : tab.value === "RequestsChats" ? requestCount : 0;
              return (
                <TabsTrigger key={tab.value} value={tab.value} data-screen-label={tab.label} className="shrink-0 gap-1.5 px-3 text-xs whitespace-nowrap">
                  <span>{tab.label}</span>
                  {count > 0 ? (
                    <span className="inline-flex min-w-5 items-center justify-center rounded-full bg-primary px-1.5 text-2xs font-bold text-primary-foreground tabular-nums">
                      {count}
                    </span>
                  ) : null}
                </TabsTrigger>
              );
            })}
          </TabsList>
        </Tabs>
      </div>

      {shown.syncNotice ? (
        <div className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 px-3 pb-2">
          <Banner
            variant="info"
            action={<Button variant="ghost" size="sm" onClick={() => runDesk((desk) => desk.dismissSyncNotice())}>Dismiss</Button>}
          >
            {shown.syncNotice}
          </Banner>
        </div>
      ) : null}

      {shown.actionError ? (
        <div className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 px-3 pb-2">
          <Banner
            variant="destructive"
            action={<Button variant="ghost" size="sm" onClick={() => runDesk((desk) => desk.clearError())}>Dismiss</Button>}
          >
            {shown.actionError}
          </Banner>
        </div>
      ) : null}

      {shown.proposal !== undefined ? (
        <div className="mx-auto w-full max-w-(--breakpoint-md) shrink-0">
          <SignalProposalCard
            proposal={shown.proposal}
            onApprove={() => runDesk((desk) => desk.approve(shown.proposal))}
            onDecline={() => runDesk((desk) => desk.decline(shown.proposal))}
            onEdit={onEditProposal}
          />
        </div>
      ) : outcomeBanner !== undefined ? (
        <div className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 px-3 pb-2">
          <Banner variant={shown.decided === "NotDelivered" ? "destructive" : "warn"}>{outcomeBanner}</Banner>
        </div>
      ) : null}

      <SignalUndoSendBanner
        undoable={shown.undoableSend}
        now={shown.now}
        onUndo={() => {
          const item = shown.undoableSend;
          if (item !== undefined) runDesk((desk) => desk.undoAutoSend(item.id));
        }}
        onDismiss={() => runDesk((desk) => desk.dismissUndo())}
      />

      <div className="relative mx-auto flex min-h-0 w-full max-w-(--breakpoint-md) flex-1 flex-col">
        <main
          aria-label="Signal chats"
          className={cn(
            dockClearance,
            "min-h-0 w-full flex-1 overflow-y-auto px-1 pb-[calc(var(--alpha-dock-bar-clearance,0px)+var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))+5.5rem)]",
          )}
        >
          {searchQuery !== "" && shown.found !== undefined && shown.found.messages.length > 0 ? (
            <section aria-label="Messages" className="mb-3 px-2">
              <ListGroup aria-label="Matching Signal messages">
                {shown.found.messages.map((message) => {
                  const target = shown.found?.chats.find((c) => c.chat === message.chat) ?? chatById.get(message.chat);
                  const rowTitle = target !== undefined ? safeLabel(target) : signalPersonLabel(message.senderName);
                  return (
                    <ListRow
                      key={`${message.chat}:${message.id}`}
                      title={rowTitle}
                      detail={message.text}
                      trailing={formatListTime(message.timestamp, shown.now)}
                      onClick={() => {
                        if (target !== undefined) onOpenChat(target);
                      }}
                    />
                  );
                })}
              </ListGroup>
            </section>
          ) : null}

          {visibleChats.length === 0 ? (
            <EmptyState title={empty.title} icon={<MessageCircle />}>
              {empty.detail ? (
                <p className="text-sm text-muted-foreground">{empty.detail}</p>
              ) : null}
              {empty.offerSync ? (
                <Button
                  variant="secondary"
                  className="mt-2 min-h-11 gap-2"
                  loading={shown.syncing}
                  disabled={shown.syncing}
                  onClick={() => runDesk((desk) => desk.syncFromPhone())}
                >
                  <RefreshCw aria-hidden className="size-4" />
                  Sync from phone
                </Button>
              ) : null}
            </EmptyState>
          ) : (
            <ul className="flex flex-col divide-y divide-border/50">
              {visibleChats.map((chat) => (
                <li key={chat.chat}>
                  <SignalChatListRow
                    chat={chat}
                    avatarSrc={shown.chatThumbnails[chat.chat]}
                    allChats={shown.allChats}
                    uniqueDirectNames={shown.uniqueDirectNames}
                    typing={shown.typingChats[chat.chat] === true || chat.typing === true}
                    now={shown.now}
                    onSelect={() => onOpenChat(chat)}
                    onPin={() => runDesk((desk) => desk.pinChat(chat.chat, !chat.pinned))}
                    onMute={() => runDesk((desk) => desk.muteChat(chat.chat, !chat.muted))}
                    onArchive={() => runDesk((desk) => desk.archiveChat(chat.chat, !chat.archived))}
                  />
                </li>
              ))}
            </ul>
          )}

          {canLoadMore ? (
            <div className="flex justify-center py-3">
              <Button
                variant="secondary"
                size="sm"
                className="min-h-11 rounded-full px-4"
                onClick={() => runDesk((desk) => desk.list({ type: "loadMore" }))}
              >
                Load more
              </Button>
            </div>
          ) : null}
        </main>

        <Button
          variant="primary"
          size="icon"
          aria-label="New chat"
          className="absolute right-4 bottom-[calc(var(--alpha-dock-bar-clearance,0px)+var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))+1rem)] z-20 size-14 rounded-full shadow-float dark:shadow-float-dark"
          onClick={onOpenNewChat}
        >
          <SquarePen aria-hidden className="size-5" />
        </Button>
      </div>
    </div>
  );
}

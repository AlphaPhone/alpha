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
  Mark,
  Menu,
  MenuContent,
  MenuItem,
  MenuTrigger,
  SearchField,
  Tabs,
  TabsList,
  TabsTrigger,
  cn,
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
  Search,
  Settings,
  ShieldAlert,
  SquarePen,
  Timer,
  Users,
} from "lucide-react";
import { useMemo, useState } from "react";
import { formatDisappearingShort, proposalOutcomeMessage } from "./helpers.ts";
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

function previewSenderOfChat(chat: SignalChat): string | undefined {
  const last = chat.lastMessage;
  if (last === undefined || chat.kind === "NoteToSelf") return undefined;
  if (last.out) return "You";
  if (chat.kind === "GroupV2" && last.senderName) return last.senderName;
  return undefined;
}

function SignalChatsHeader({
  ownerName,
  ownerAvatar,
  onBack,
  onToggleSearch,
  onOpenAlpha,
  onOpenNewGroup,
  onOpenLinkedDevices,
  onMarkListedRead,
  onOpenSettings,
}: {
  readonly ownerName: string;
  readonly ownerAvatar?: string | undefined;
  readonly onBack?: (() => void) | undefined;
  readonly onToggleSearch: () => void;
  readonly onOpenAlpha: () => void;
  readonly onOpenNewGroup: () => void;
  readonly onOpenLinkedDevices: () => void;
  readonly onMarkListedRead: () => void;
  readonly onOpenSettings: () => void;
}) {
  return (
    <AppHeader
      title="Signal"
      leading={(
        <div className="flex items-center gap-0.5">
          {onBack ? (
            <Button variant="ghost" size="icon" aria-label="Back" onClick={onBack}>
              <ChevronLeft aria-hidden />
            </Button>
          ) : null}
          <button
            type="button"
            aria-label="Signal settings"
            onClick={onOpenSettings}
            className={cn(focusRing, "flex size-11 shrink-0 items-center justify-center rounded-full")}
          >
            <Avatar name={ownerName} src={ownerAvatar} size="sm" />
          </button>
        </div>
      )}
      className="mx-auto w-full max-w-(--breakpoint-md) shrink-0"
    >
      <Button variant="ghost" size="icon" aria-label="Search Signal" onClick={onToggleSearch}>
        <Search aria-hidden />
      </Button>
      <Button variant="ghost" size="icon" aria-label="Ask Alpha in Signal" onClick={onOpenAlpha}>
        <span className="flex size-8 items-center justify-center rounded-full bg-alpha text-alpha-foreground">
          <Mark aria-hidden className="size-6" />
        </span>
      </Button>
      <Menu>
        <MenuTrigger asChild>
          <Button variant="ghost" size="icon" aria-label="Signal options">
            <Ellipsis aria-hidden />
          </Button>
        </MenuTrigger>
        <MenuContent align="end">
          <MenuItem onSelect={onOpenNewGroup}>
            <Users aria-hidden className="size-4" />
            New group
          </MenuItem>
          <MenuItem onSelect={onOpenLinkedDevices}>
            <Laptop aria-hidden className="size-4" />
            Linked devices
          </MenuItem>
          <MenuItem onSelect={onMarkListedRead}>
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
  typing,
  now,
  onSelect,
  onPin,
  onMute,
  onArchive,
}: {
  readonly chat: SignalChat;
  readonly typing: boolean;
  readonly now: number;
  readonly onSelect: () => void;
  readonly onPin: () => void;
  readonly onMute: () => void;
  readonly onArchive: () => void;
}) {
  const preview = previewOfChat(chat);
  const previewSender = previewSenderOfChat(chat);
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
            <Avatar size="md" name={chat.title} aria-hidden />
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
              {chat.title}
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
            <Button variant="ghost" size="icon" aria-label={`Actions for ${chat.title}`} className="size-10 text-muted-foreground">
              <Ellipsis aria-hidden className="size-4" />
            </Button>
          </MenuTrigger>
          <MenuContent align="end">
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

/** Signal-faithful Chats List view with owner avatar, search, Ask Alpha trigger, filter tabs, quick chat actions, and compose FAB. */
export function SignalChatsView({
  shown,
  canLoadMore,
  onBack,
  onOpenChat,
  onOpenAlpha,
  onOpenNewChat,
  onOpenNewGroup,
  onOpenLinkedDevices,
  onOpenSettings,
  onEditProposal,
  runDesk,
}: {
  readonly shown: SignalShown;
  readonly canLoadMore: boolean;
  readonly onBack?: (() => void) | undefined;
  readonly onOpenChat: (chat: SignalChat) => void;
  readonly onOpenAlpha: () => void;
  readonly onOpenNewChat: () => void;
  readonly onOpenNewGroup: () => void;
  readonly onOpenLinkedDevices: () => void;
  readonly onOpenSettings: () => void;
  readonly onEditProposal: () => void;
  readonly runDesk: RunDesk;
}) {
  const machineQuery = shown.list.state.selected.query;
  const [prevMachineQuery, setPrevMachineQuery] = useState(machineQuery);
  const [searchOpen, setSearchOpen] = useState(machineQuery !== "");
  const [searchText, setSearchText] = useState(machineQuery);

  if (machineQuery !== prevMachineQuery) {
    setPrevMachineQuery(machineQuery);
    setSearchText(machineQuery);
    if (machineQuery === "") setSearchOpen(false);
  }

  const activeTab = shown.list.state.selected.tab;
  const ownerName = shown.status?.profile?.displayName ?? "Signal";
  const unreadTotal = shown.list.attention.unread;
  const requestCount = shown.list.attention.requests;
  const searchQuery = searchText.trim();
  const outcomeBanner = proposalOutcomeMessage(shown.decidedOpKind, shown.decided);

  const visibleChats = useMemo(
    () => [...shown.list.chats].sort((a, b) => Number(b.pinned) - Number(a.pinned)),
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

  return (
    <div
      data-signal-surface="chats"
      data-story='spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"' data-quint="signalShowsChats"
      className="relative flex h-full min-h-0 flex-col bg-background pt-[var(--alpha-safe-top)] text-foreground"
    >
      <SignalChatsHeader
        ownerName={ownerName}
        ownerAvatar={shown.status?.profile?.avatar}
        onBack={onBack}
        onToggleSearch={() => {
          if (searchOpen && searchText !== "") handleSearchChange("");
          setSearchOpen((prev) => !prev);
        }}
        onOpenAlpha={onOpenAlpha}
        onOpenNewGroup={onOpenNewGroup}
        onOpenLinkedDevices={onOpenLinkedDevices}
        onMarkListedRead={() => runDesk((desk) => desk.markListedRead())}
        onOpenSettings={onOpenSettings}
      />

      <div className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 flex-col gap-2 px-3 pb-2">
        {searchOpen ? (
          <SearchField
            aria-label="Search Signal"
            placeholder="Search Signal chats & messages"
            clearLabel="Clear Signal search"
            value={searchText}
            onValueChange={handleSearchChange}
          />
        ) : null}

        <Tabs
          value={activeTab}
          onValueChange={(next) => runDesk((desk) => desk.list({ type: "chooseFilter", tab: next as SignalTabFilter }))}
        >
          <TabsList aria-label="Filter Signal chats" className="gap-1 overflow-x-auto">
            {FILTER_TABS.map((tab) => {
              const count = tab.value === "UnreadChats" ? unreadTotal : tab.value === "RequestsChats" ? requestCount : 0;
              return (
                <TabsTrigger key={tab.value} value={tab.value} className="shrink-0 gap-1.5 px-3 text-xs whitespace-nowrap">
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
        <main aria-label="Signal chats" className="min-h-0 w-full flex-1 overflow-y-auto px-1 pb-24">
          {searchQuery !== "" && shown.found !== undefined && shown.found.messages.length > 0 ? (
            <section aria-label="Messages" className="mb-3 px-2">
              <ListGroup aria-label="Matching Signal messages">
                {shown.found.messages.map((message) => {
                  const target = shown.found?.chats.find((c) => c.chat === message.chat) ?? chatById.get(message.chat);
                  return (
                    <ListRow
                      key={`${message.chat}:${message.id}`}
                      title={target?.title ?? message.senderName ?? message.chat}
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
            <EmptyState title="No conversations" icon={<MessageCircle />} />
          ) : (
            <ul className="flex flex-col divide-y divide-border/50">
              {visibleChats.map((chat) => (
                <li key={chat.chat}>
                  <SignalChatListRow
                    chat={chat}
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
          className="absolute right-4 bottom-4 z-20 size-14 rounded-full shadow-float dark:shadow-float-dark"
          onClick={onOpenNewChat}
        >
          <SquarePen aria-hidden className="size-5" />
        </Button>
      </div>
    </div>
  );
}

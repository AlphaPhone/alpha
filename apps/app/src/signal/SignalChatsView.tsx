// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "A search goes to the agent once typing pauses, and clearing it shows the chats at once"
import type { ChatListMachine, SignalChat } from "@elizaos/plugin-signal-client";
import {
  AppHeader,
  Avatar,
  Banner,
  Button,
  ChatList,
  type ChatListEntry,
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
  pageMark,
} from "@repo/ui";
import {
  CheckCheck,
  ChevronLeft,
  Ellipsis,
  Laptop,
  MessageCircle,
  Pencil,
  Search,
  Settings,
  Sparkles,
  SquarePen,
  Users,
} from "lucide-react";
import { useCallback, useMemo, useState } from "react";
import { formatDisappearingShort, signalConversationKind } from "./helpers.ts";
import type { SignalDesk, SignalShown } from "./desk.vibe";
import { SignalProposalCard } from "./Sheets.tsx";

type RunDesk = (work: (desk: SignalDesk.Shape) => ReturnType<SignalDesk.Shape["look"]>) => void;
type SignalTabFilter = ChatListMachine.Filter;
const coversDock = pageMark("alpha-covers-dock");

const FILTER_TABS: ReadonlyArray<{ readonly value: SignalTabFilter; readonly label: string }> = [
  { value: "AllChats", label: "All" },
  { value: "UnreadChats", label: "Unread" },
  { value: "GroupChats", label: "Groups" },
  { value: "RequestsChats", label: "Requests" },
  { value: "ArchivedChats", label: "Archived" },
];

function previewOfChat(chat: SignalChat, typing: boolean): string | undefined {
  if (typing) return "Typing…";
  const last = chat.lastMessage;
  if (last === undefined) return undefined;
  if (last.deletedForEveryone === true) return "Message deleted";
  if (last.text !== "") return last.text;
  const attachment = last.attachments?.[0];
  return attachment === undefined ? undefined : (attachment.fileName ?? (attachment.mime.startsWith("image/") ? "Photo" : "Attachment"));
}

function previewSenderOfChat(chat: SignalChat): string | undefined {
  const last = chat.lastMessage;
  if (last === undefined || chat.kind === "NoteToSelf") return undefined;
  if (last.out) return "You";
  if (chat.kind === "GroupV2" && last.senderName) return last.senderName;
  return undefined;
}

function chatListTitle(chat: SignalChat): string {
  const suffixParts: string[] = [];
  if (chat.disappearingSeconds > 0) suffixParts.push(formatDisappearingShort(chat.disappearingSeconds));
  if (chat.safetyState === "Changed") suffixParts.push("Safety changed");
  return suffixParts.length === 0 ? chat.title : `${chat.title} · ${suffixParts.join(" · ")}`;
}

function SignalChatsHeader({
  ownerName,
  onBack,
  onToggleSearch,
  onOpenAlpha,
  onOpenNewGroup,
  onOpenLinkedDevices,
  onMarkAllRead,
  onOpenSettings,
}: {
  readonly ownerName: string;
  readonly onBack?: (() => void) | undefined;
  readonly onToggleSearch: () => void;
  readonly onOpenAlpha: () => void;
  readonly onOpenNewGroup: () => void;
  readonly onOpenLinkedDevices: () => void;
  readonly onMarkAllRead: () => void;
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
            <Avatar name={ownerName} size="sm" />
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
          <MenuItem onSelect={onMarkAllRead}>
            <CheckCheck aria-hidden className="size-4" />
            Mark all read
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

/** Signal-faithful Chats List view with owner avatar, search, Ask Alpha trigger, filter tabs, proposal card, and compose FAB. */
export function SignalChatsView({
  shown,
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
  const [searchOpen, setSearchOpen] = useState(false);
  const [searchText, setSearchText] = useState(shown.list.state.selected.query);

  const activeTab = shown.list.state.selected.tab;
  const ownerName = shown.status?.profile?.displayName ?? "Signal";
  const unreadTotal = shown.list.attention.unread;
  const requestCount = shown.list.attention.requests;
  const searchQuery = searchText.trim();

  const visibleChats = useMemo(() => {
    const sorted = [...shown.list.chats].sort((a, b) => Number(b.pinned) - Number(a.pinned));
    return sorted;
  }, [shown.list.chats]);

  const chatById = useMemo(
    () => new Map(visibleChats.map((chat) => [chat.chat, chat])),
    [visibleChats],
  );

  const entries: readonly ChatListEntry[] = useMemo(() => visibleChats.map((chat) => ({
    id: chat.chat,
    title: chatListTitle(chat),
    kind: signalConversationKind(chat.kind),
    avatar: chat.kind === "NoteToSelf" ? (
      <span className="flex size-10 shrink-0 items-center justify-center rounded-full bg-alpha text-alpha-foreground">
        <Pencil aria-hidden className="size-4" />
      </span>
    ) : undefined,
    time: chat.lastMessage ? formatListTime(chat.lastMessage.timestamp, shown.now) || undefined : undefined,
    preview: previewOfChat(chat, shown.typingChats[chat.chat] === true || chat.typing === true),
    previewSender: previewSenderOfChat(chat),
    muted: chat.muted,
    pinned: chat.pinned && !chat.archived,
    unreadCount: chat.unread,
  })), [shown.now, shown.typingChats, visibleChats]);

  const handleSelectChat = useCallback((id: string) => {
    const found = chatById.get(id);
    if (found !== undefined) onOpenChat(found);
  }, [chatById, onOpenChat]);

  const handleSearchChange = (next: string) => {
    setSearchText(next);
    runDesk((desk) => desk.search(next));
  };

  return (
    <div
      data-signal-surface="chats"
      className="relative flex h-full min-h-0 flex-col bg-background pt-[var(--alpha-safe-top)] text-foreground"
    >
      <SignalChatsHeader
        ownerName={ownerName}
        onBack={onBack}
        onToggleSearch={() => {
          if (searchOpen && searchText !== "") handleSearchChange("");
          setSearchOpen((prev) => !prev);
        }}
        onOpenAlpha={onOpenAlpha}
        onOpenNewGroup={onOpenNewGroup}
        onOpenLinkedDevices={onOpenLinkedDevices}
        onMarkAllRead={() => runDesk((desk) => desk.markAllRead())}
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
          <TabsList aria-label="Filter Signal chats" className="overflow-x-auto">
            {FILTER_TABS.map((tab) => {
              const count = tab.value === "UnreadChats" ? unreadTotal : tab.value === "RequestsChats" ? requestCount : 0;
              return (
                <TabsTrigger key={tab.value} value={tab.value} className="gap-1.5 px-3 text-xs whitespace-nowrap">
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
            onApprove={() => runDesk((desk) => desk.approve())}
            onDecline={() => runDesk((desk) => desk.decline())}
            onEdit={onEditProposal}
          />
        </div>
      ) : shown.decided === "NotDelivered" ? (
        <div className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 px-3 pb-2">
          <Banner variant="destructive">Signal did not send this message.</Banner>
        </div>
      ) : shown.decided === "Unsure" || shown.decided === "Stale" ? (
        <div className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 px-3 pb-2">
          <Banner variant="warn">Signal did not confirm Alpha&apos;s message. Check the chat before sending again.</Banner>
        </div>
      ) : null}

      <div className="relative mx-auto flex min-h-0 w-full max-w-(--breakpoint-md) flex-1 flex-col">
        <main aria-label="Signal chats" className="min-h-0 w-full flex-1 overflow-y-auto px-1 pb-20">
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

          {entries.length === 0 ? (
            <EmptyState
              title="No conversations"
              icon={<MessageCircle />}
            >
              {searchQuery !== "" ? (
                <p className="text-sm text-muted-foreground">Try another name or keyword.</p>
              ) : null}
            </EmptyState>
          ) : (
            <ChatList
              entries={entries}
              onSelect={handleSelectChat}
              dividers
              edgeToEdge
            />
          )}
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

      <div
        ref={coversDock}
        className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 border-t border-border/60 bg-background px-3 pt-2 pb-[max(clamp(1.25rem,5.5vw,1.5rem),calc(var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))+0.625rem))] in-data-[alpha-surface=app]:pb-2"
      >
        <button
          type="button"
          aria-label="Ask Alpha about Signal"
          onClick={onOpenAlpha}
          className={cn(
            focusRing,
            "flex min-h-12 w-full items-center gap-3 rounded-dock bg-secondary px-3 py-1.5 text-left text-sm font-medium text-secondary-foreground shadow-dock transition-colors duration-fast ease-standard hover:bg-accent dark:shadow-dock-dark",
          )}
        >
          <span className="flex size-9 shrink-0 items-center justify-center rounded-full bg-alpha text-alpha-foreground">
            <Mark aria-hidden className="size-7" />
          </span>
          <span className="min-w-0 flex-1 truncate">Ask Alpha · Summarize, draft, or manage Signal</span>
          <Sparkles aria-hidden className="size-4 shrink-0 text-primary" />
        </button>
      </div>
    </div>
  );
}

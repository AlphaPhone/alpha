// spec/app/slack/index.md, "Story: Switch workspaces and browse Slack conversations with strict isolation"; spec/app/slack/auth.md, "Story: Connect and manage my Slack workspaces with user tokens only"; spec/app/slack/conversation.md, "Story: Read Slack channels and threaded replies accurately"; spec/app/slack/composer.md, "Story: Draft and send Slack messages and thread replies safely"
import {
  type AuthScopeItem,
  AppHeader,
  AuthStepFrame,
  Banner,
  Button,
  ChatComposer,
  ChatList,
  type ChatListEntry,
  ChatTimeline,
  type ChatTimelineMessage,
  ConfirmDialog,
  type ConversationKind,
  EmptyState,
  ListGroup,
  ListRow,
  Menu,
  MenuContent,
  MenuItem,
  MenuTrigger,
  type MessageReaction,
  Screen,
  SearchField,
  Sheet,
  SheetContent,
  Skeleton,
  Spinner,
  Tabs,
  TabsList,
  TabsTrigger,
} from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { ArrowLeft, Bell, BellOff, ChevronDown, Hash, LogOut, MessageSquare, Plus, RefreshCw } from "lucide-react";
import { memo, useCallback, useMemo, useState, useSyncExternalStore } from "react";
import type { Machine as WorkspacesMachine, Section } from "../../gen/app__slack.effect.vibe";
import { useMachine as useWorkspaces } from "../../gen/app__slack.react.ts";
import type { Machine as AgentMachine } from "../../gen/app__slack__agent.effect.vibe";
import { type Machine as AuthMachine, type Trouble, sensitive } from "../../gen/app__slack__auth.effect.vibe";
import type { Auth } from "../../gen/app__slack__auth.ts";
import { useMachine as useAuth } from "../../gen/app__slack__auth.react.ts";
import type { Machine as ComposerMachine } from "../../gen/app__slack__composer.effect.vibe";
import type { TargetKey } from "../../gen/app__slack__composer.ts";
import { useMachine as useComposer } from "../../gen/app__slack__composer.react.ts";
import type { Machine as ConversationMachine } from "../../gen/app__slack__conversation.effect.vibe";
import { type Conversation, enabled } from "../../gen/app__slack__conversation.ts";
import { useMachine as useConversation } from "../../gen/app__slack__conversation.react.ts";
import type { Machine as NoticesMachine } from "../../gen/app__slack__notices.effect.vibe";
import type { SlackChannelSummary, SlackMessage, SlackUser } from "../platform/index.vibe";
import { shallow, useTimed, useTyped } from "../runtime/ui.tsx";
import { swapComposerTarget } from "../messaging/composer.ts";
import { untimed } from "../runtime/index.vibe";
import type { Time } from "../runtime/index.vibe";
import {
  type SlackLedgerStore,
  type WorkspaceMeta,
  SlackLedger,
  channelTitleOf,
  convKindOf,
  formatSlackTs,
  userNameOf,
} from "./ledger.vibe";

/** Minimum Effect runtime services required by `SlackScreen`. */
export type SlackRuntime = ManagedRuntime.ManagedRuntime<
  AuthMachine | WorkspacesMachine | ConversationMachine | ComposerMachine | AgentMachine | NoticesMachine | SlackLedger | Time,
  unknown
>;

export interface SlackScreenProps {
  /** Runtime providing the Slack spec machines, non-secret ledger, and Alpha clock. */
  runtime: SlackRuntime;
}

const SLACK_CONSENT_SCOPES: AuthScopeItem[] = [
  { scope: "channels:read · channels:history", description: "Browse public channels and read their messages" },
  { scope: "groups:read · groups:history", description: "Browse private channels and read their messages" },
  { scope: "im:read · im:history · mpim:read", description: "Read direct messages and group DMs" },
  { scope: "chat:write · reactions:write", description: "Send, edit, delete messages and toggle reactions as you" },
  { scope: "search:read · users:read · team:read", description: "Search workspace messages and show workspace member names" },
];

const TROUBLE_MESSAGES: Partial<Record<Trouble, string>> = {
  BotTokenRejected: "Bot tokens (xoxb-) are not supported. Connect with your Slack user account (xoxp-).",
  StateMismatch: "OAuth state mismatch. Please start connecting again.",
  ExchangeFailed: "Could not complete Slack sign-in. Try again.",
  WorkspaceRevoked: "A workspace session was revoked. Reconnect to continue using it.",
  ConsentDeclined: "Scope consent was declined.",
  Offline: "You appear to be offline.",
};

const SECTION_TABS: ReadonlyArray<{ readonly value: Section; readonly label: string }> = [
  { value: "AllConversations", label: "All" },
  { value: "UnreadConversations", label: "Unread" },
  { value: "MentionsAndThreads", label: "Mentions" },
  { value: "Channels", label: "Channels" },
  { value: "DirectMessages", label: "DMs" },
];

const QUICK_REACTION = "thumbsup";
const nowhere: TargetKey = { workspace: 0, channel: 0, threadTs: 0 };

const present = (state: unknown) => state !== undefined;
const gateOf = (state: Auth | undefined) => state === undefined ? undefined : { step: state.step, connected: state.connected.length };
const openChannelOf = (state: Conversation | undefined) => state?.channel;

type ConversationSend = ReturnType<typeof useConversation>["send"];
type Editing = { readonly ts: number; readonly original: string; readonly draft: string };

function uiKindOf(ch: SlackChannelSummary): ConversationKind {
  if (ch.is_im) return "direct";
  if (ch.is_mpim) return "group";
  if (ch.is_private || ch.is_group) return "channel-private";
  return "channel-public";
}

function ledgerOf(runtime: SlackRuntime): SlackLedgerStore {
  return runtime.runSync(Effect.flatMap(SlackLedger, (store) => Effect.succeed(store)));
}

/** What `read` gives from the ledger now, drawn again only when that value changes: `read` returns the ledger's own stable values. */
function useLedger<T>(ledger: SlackLedgerStore, read: (ledger: SlackLedgerStore) => T): T {
  const subscribe = useCallback((listener: () => void) => ledger.subscribe(listener), [ledger]);
  const snapshot = () => read(ledger);
  return useSyncExternalStore(subscribe, snapshot, snapshot);
}

function messageReactions(msg: SlackMessage, ownerId: string): ReadonlyArray<MessageReaction> {
  return (msg.reactions ?? []).map((r) => ({
    emoji: r.name,
    count: r.count,
    reacted: r.users.includes(ownerId),
    label: r.name,
  }));
}

/** The opening and closing of a conversation, sent to the conversation and composer machines together. */
function useConversationMoves(runtime: SlackRuntime) {
  const { can: canConverse, send: converse } = useConversation(runtime, present);
  const { can: canCompose, send: compose } = useComposer(runtime, present);
  const openChannel = useCallback((workspace: number, channel: number, summary: SlackChannelSummary | undefined) => {
    const kind = summary ? convKindOf(summary) : "PublicChannel";
    if (canConverse({ type: "openChannel", workspace, channel, kind, front: true })) {
      void converse({ type: "openChannel", workspace, channel, kind, front: true });
    }
    if (canCompose({ type: "openTarget", workspace, channel, threadTs: 0 }, "Owner")) {
      void compose({ type: "openTarget", workspace, channel, threadTs: 0 }, "Owner");
    }
  }, [canConverse, converse, canCompose, compose]);
  const openThread = useCallback((workspace: number, channel: number, threadTs: number) => {
    if (canConverse({ type: "openThread", threadTs })) void converse({ type: "openThread", threadTs });
    if (canCompose({ type: "openTarget", workspace, channel, threadTs }, "Owner")) {
      void compose({ type: "openTarget", workspace, channel, threadTs }, "Owner");
    }
  }, [canConverse, converse, canCompose, compose]);
  const closeThread = (workspace: number, channel: number) => {
    if (canConverse({ type: "closeThread" })) void converse({ type: "closeThread" });
    if (canCompose({ type: "openTarget", workspace, channel, threadTs: 0 }, "Owner")) {
      void compose({ type: "openTarget", workspace, channel, threadTs: 0 }, "Owner");
    }
  };
  const closeChannel = () => {
    if (canConverse({ type: "closeChannel" })) void converse({ type: "closeChannel" });
    if (canCompose({ type: "closeTarget" }, "Owner")) void compose({ type: "closeTarget" }, "Owner");
  };
  return { openChannel, openThread, closeThread, closeChannel };
}

function SlackAuthView({ runtime, ledger, hasExistingWorkspaces }: { runtime: SlackRuntime; ledger: SlackLedgerStore; hasExistingWorkspaces: boolean }) {
  const auth = useAuth(runtime);
  const pending = useLedger(ledger, (l) => l.pendingOAuth());
  const state = auth.state;
  if (!state) return null;
  const troubleText = TROUBLE_MESSAGES[state.trouble];

  const authAttrs = {
    "data-alpha-slack-auth": state.step,
    "data-alpha-sensitive": String(sensitive(state)),
  };

  if (state.step === "ScopeConsent") {
    return (
      <Screen title="Slack" {...authAttrs}>
        <AuthStepFrame
          platform="Slack"
          title="Review Slack user scopes"
          subtitle="Alpha connects strictly as your personal Slack user account (xoxp-)."
          accountNotice="User account · no bot token"
          error={troubleText}
          scopes={SLACK_CONSENT_SCOPES}
          onBack={auth.can({ type: "declineConsent" }) ? () => void auth.send({ type: "declineConsent" }) : undefined}
          primaryAction={{
            label: "Approve & connect",
            disabled: !auth.can({ type: "approveConsent", online: true }),
            onClick: () => void auth.send({ type: "approveConsent", online: true }),
          }}
          secondaryAction={auth.can({ type: "declineConsent" }) ? {
            label: "Cancel",
            onClick: () => void auth.send({ type: "declineConsent" }),
          } : undefined}
        />
      </Screen>
    );
  }

  if (state.step === "BrowserOAuth") {
    return (
      <Screen title="Slack" {...authAttrs}>
        <AuthStepFrame
          platform="Slack"
          title="Continue in Slack"
          subtitle="Complete OAuth2 PKCE user sign-in in your browser to link this workspace."
          accountNotice="User account · no bot token"
          error={troubleText}
          onBack={auth.can({ type: "cancelOAuth" }) ? () => void auth.send({ type: "cancelOAuth" }) : undefined}
          secondaryAction={auth.can({ type: "cancelOAuth" }) ? {
            label: "Cancel",
            onClick: () => void auth.send({ type: "cancelOAuth" }),
          } : undefined}
        >
          <div className="flex items-center gap-2 text-sm text-muted-foreground">
            <Spinner size="sm" />
            <span>{pending ? "Waiting for OAuth callback..." : "Preparing PKCE request..."}</span>
          </div>
        </AuthStepFrame>
      </Screen>
    );
  }

  if (state.step === "Exchanging") {
    return (
      <Screen title="Slack" {...authAttrs}>
        <AuthStepFrame
          platform="Slack"
          title="Verifying user token"
          subtitle="Checking that Slack issued an xoxp- user token."
          accountNotice="User account · no bot token"
          primaryAction={{ label: "Verifying...", loading: true, disabled: true }}
        />
      </Screen>
    );
  }

  return (
    <Screen title="Slack" {...authAttrs}>
      <AuthStepFrame
        platform="Slack"
        title={hasExistingWorkspaces ? "Add Slack workspace" : "Connect Slack"}
        subtitle="Sign in with your own Slack user account across one or more workspaces."
        accountNotice="User account · no bot token"
        error={troubleText}
        primaryAction={{
          label: "Connect workspace",
          disabled: !auth.can({ type: "startConnect" }),
          onClick: () => void auth.send({ type: "startConnect" }),
        }}
      />
    </Screen>
  );
}

/** A channel's or thread's messages, as the conversation's state allows acting on them; typing in the composer draws none of it again. */
const SlackTimeline = memo(function SlackTimeline({ ledger, messages, users, ownerId, isThread, conversation, send, onStartEdit, onOpenThread }: {
  ledger: SlackLedgerStore;
  messages: ReadonlyArray<SlackMessage>;
  users: ReadonlyMap<string, SlackUser>;
  ownerId: string;
  isThread: boolean;
  conversation: Conversation;
  send: ConversationSend;
  onStartEdit: (ts: number, body: string) => void;
  onOpenThread: (threadTs: number) => void;
}) {
  const rows = messages.map((msg, idx): ChatTimelineMessage => {
    const prev = idx > 0 ? messages[idx - 1] : undefined;
    const own = msg.user === ownerId;
    const id = ledger.tsNumOf(conversation.workspace, conversation.channel, msg.ts);
    const threadable = !isThread && enabled(conversation, { type: "openThread", threadTs: id });
    const replyCount = msg.reply_count ?? 0;
    return {
      id,
      sender: userNameOf(users, msg.user),
      own,
      grouped: prev !== undefined && prev.user === msg.user && !isThread,
      time: formatSlackTs(msg.ts),
      body: msg.text,
      edited: Boolean(msg.edited),
      reactions: messageReactions(msg, ownerId),
      replyCount: threadable && replyCount > 0 ? replyCount : undefined,
      lastReplyTime: msg.latest_reply ? formatSlackTs(msg.latest_reply) : undefined,
      canReply: threadable,
      canReact: enabled(conversation, { type: "toggleReact", ts: id, emoji: QUICK_REACTION, add: true }),
      canEdit: own && enabled(conversation, { type: "startEdit", ts: id }),
      canRemove: own && enabled(conversation, { type: "askDelete", ts: id }),
    };
  });
  const react = useCallback((ts: number, emoji: string, add: boolean) => { void send({ type: "toggleReact", ts, emoji, add }); }, [send]);
  const askDelete = useCallback((ts: number) => { void send({ type: "askDelete", ts }); }, [send]);
  return (
    <ChatTimeline
      layout="compact"
      className="divide-y divide-border/40"
      messages={rows}
      quickReaction={QUICK_REACTION}
      onReply={onOpenThread}
      onReact={react}
      onEdit={onStartEdit}
      onDelete={askDelete}
      onOpenThread={onOpenThread}
    />
  );
});

function SlackMuteToggle({ runtime, channel, mutedHere }: { runtime: SlackRuntime; channel: number; mutedHere: boolean }) {
  const workspaces = useWorkspaces(runtime);
  const isMuted = (workspaces.state?.mutedChannels.includes(channel) ?? false) || mutedHere;
  const toggle = { type: "toggleMute", channel, muted: !isMuted } as const;
  return (
    <Button
      variant="ghost"
      size="icon"
      aria-label={isMuted ? "Unmute channel" : "Mute channel"}
      disabled={!workspaces.can(toggle)}
      onClick={() => void workspaces.send(toggle)}
    >
      {isMuted ? <BellOff /> : <Bell />}
    </Button>
  );
}

/** The composer bar: the only part of a conversation a keystroke draws again. */
function SlackComposerBar({ runtime, ledger, channelLabel, isThread, editing, onEditDraft, onCancelEdit, onSaveEdit }: {
  runtime: SlackRuntime;
  ledger: SlackLedgerStore;
  channelLabel: string;
  isThread: boolean;
  editing: Editing | undefined;
  onEditDraft: (draft: string) => void;
  onCancelEdit: () => void;
  onSaveEdit: (() => void) | undefined;
}) {
  const composer = useTimed(runtime, useComposer);
  const compState = composer.state;
  const target = compState?.active ?? nowhere;
  const draftText = useLedger(ledger, (l) => l.draftText(target));
  const alphaText = useLedger(ledger, (l) => l.alphaRequestText(target));
  const stagedDraft = useLedger(ledger, (l) => l.stagedAlphaDraft(target));
  if (!compState) return null;
  const isAlphaBar = compState.barTarget === "AlphaTarget";
  const stagedText = compState.slot.author === "AlphaWrote" ? stagedDraft : undefined;
  const sendingNow = compState.sendOp.outcome === "Recorded" || compState.sendOp.outcome === "Sent";
  const alphaSend = { type: "sendAlphaRequest", workspace: target.workspace, channel: target.channel, threadTs: target.threadTs } as const;

  return (
    <ChatComposer
      className="pb-24"
      target={isAlphaBar ? "alpha" : "chat"}
      targetAvatar={{ name: channelLabel }}
      onSwapTarget={() => { swapComposerTarget(composer, isAlphaBar); }}
      value={editing ? editing.draft : isAlphaBar ? alphaText : draftText}
      placeholder={isAlphaBar ? "Ask Alpha about this Slack conversation" : isThread ? "Reply in thread..." : `Message ${channelLabel}`}
      context={editing ? { kind: "edit", excerpt: editing.original } : undefined}
      onCancelContext={editing ? onCancelEdit : undefined}
      broadcast={isThread ? compState.replyBroadcast : undefined}
      onBroadcastChange={isThread && composer.can({ type: "toggleBroadcast", on: !compState.replyBroadcast }, "Owner")
        ? (checked) => void composer.send({ type: "toggleBroadcast", on: checked }, "Owner")
        : undefined}
      stagedDraft={stagedText ? {
        text: stagedText,
        sending: sendingNow,
        onSend: composer.can({ type: "send" }, "Owner") ? () => void composer.send({ type: "send" }, "Owner") : undefined,
        onEdit: composer.can({ type: "typeDraft", empty: false }, "Owner")
          ? () => {
              ledger.setDraftText(target, stagedText);
              ledger.setStagedAlphaDraft(target, undefined);
              void composer.send({ type: "typeDraft", empty: false }, "Owner");
            }
          : undefined,
        onUndo: composer.can({ type: "undoAlphaDraft", now: untimed }, "Owner")
          ? () => {
              ledger.setStagedAlphaDraft(target, undefined);
              void composer.send({ type: "undoAlphaDraft", now: untimed }, "Owner");
            }
          : undefined,
      } : undefined}
      sending={sendingNow}
      onValueChange={(next) => {
        if (editing) {
          onEditDraft(next);
          return;
        }
        if (isAlphaBar) {
          ledger.setAlphaRequestText(target, next);
          const typed = { type: "typeAlphaRequest", workspace: target.workspace, channel: target.channel, threadTs: target.threadTs, text: next } as const;
          if (composer.can(typed, "Owner")) void composer.send(typed, "Owner");
          return;
        }
        ledger.setDraftText(target, next);
        const empty = next.trim() === "";
        if (composer.can({ type: "typeDraft", empty }, "Owner")) {
          void composer.send({ type: "typeDraft", empty }, "Owner");
        }
      }}
      onSend={editing
        ? onSaveEdit
        : isAlphaBar
          ? (composer.can(alphaSend, "Owner")
              ? () => {
                  ledger.setAlphaRequestText(target, "");
                  void composer.send(alphaSend, "Owner");
                }
              : undefined)
          : (composer.can({ type: "send" }, "Owner") ? () => void composer.send({ type: "send" }, "Owner") : undefined)}
    />
  );
}

function SlackChannelView({ runtime, ledger }: { runtime: SlackRuntime; ledger: SlackLedgerStore }) {
  const conv = useConversation(runtime);
  const moves = useConversationMoves(runtime);
  const [editing, setEditing] = useState<Editing | undefined>(undefined);
  const convState = conv.state;
  const workspace = convState?.workspace ?? 0;
  const channel = convState?.channel ?? 0;
  const threadTs = convState?.threadTs ?? 0;
  const isThread = threadTs > 0;
  const channelSummary = useLedger(ledger, (l) => l.channelOf(workspace, channel));
  const users = useLedger(ledger, (l) => l.usersOf(workspace));
  const ownerId = useLedger(ledger, (l) => l.workspaceMeta(workspace)?.ownerUserId ?? "");
  const rateNotice = useLedger(ledger, (l) => l.rateLimitNotice());
  const messages = useLedger(ledger, (l) => isThread ? l.threadMessagesOf(workspace, channel, threadTs) : l.channelMessagesOf(workspace, channel));
  const startEdit = useCallback((ts: number, body: string) => { setEditing({ ts, original: body, draft: body }); }, []);
  const editDraft = useCallback((draft: string) => { setEditing((was) => was && { ...was, draft }); }, []);
  const cancelEdit = useCallback(() => { setEditing(undefined); }, []);
  const { openThread: openThreadIn } = moves;
  const openThread = useCallback((ts: number) => { openThreadIn(workspace, channel, ts); }, [openThreadIn, workspace, channel]);
  if (!convState) return null;

  const channelLabel = channelSummary
    ? (channelSummary.is_im || channelSummary.is_mpim ? channelTitleOf(channelSummary, users, ownerId) : `#${channelSummary.name}`)
    : "Channel";
  const saveEdit = editing && editing.draft.trim() !== "" && conv.can({ type: "startEdit", ts: editing.ts })
    ? () => {
        ledger.setPendingEdit(workspace, channel, editing.ts, editing.draft.trim());
        void conv.send({ type: "startEdit", ts: editing.ts });
        setEditing(undefined);
      }
    : undefined;

  return (
    <div className="flex h-full min-h-0 flex-col bg-background text-foreground">
      <AppHeader
        title={isThread ? `Thread · ${channelLabel}` : channelLabel}
        leading={(
          <Button
            variant="ghost"
            size="icon"
            aria-label={isThread ? "Back to channel" : "Back to conversations"}
            onClick={() => {
              setEditing(undefined);
              if (isThread) moves.closeThread(workspace, channel);
              else moves.closeChannel();
            }}
          >
            <ArrowLeft />
          </Button>
        )}
      >
        {!isThread ? <SlackMuteToggle runtime={runtime} channel={channel} mutedHere={Boolean(channelSummary?.is_muted)} /> : null}
      </AppHeader>

      <main className="min-h-0 flex-1 overflow-y-auto px-2 py-2">
        {rateNotice ? <Banner variant="warn" className="mb-2">{rateNotice}</Banner> : null}
        {!isThread && conv.can({ type: "loadOlderChannel" }) ? (
          <div className="mb-2 flex justify-center">
            <Button variant="secondary" size="sm" onClick={() => void conv.send({ type: "loadOlderChannel" })}>
              Load older messages
            </Button>
          </div>
        ) : null}
        {isThread && conv.can({ type: "loadOlderThread" }) ? (
          <div className="mb-2 flex justify-center">
            <Button variant="secondary" size="sm" onClick={() => void conv.send({ type: "loadOlderThread" })}>
              Load older replies
            </Button>
          </div>
        ) : null}
        {(isThread ? convState.threadRead.status === "Loading" : convState.channelRead.status === "Loading") && messages.length === 0 ? (
          <div className="flex flex-col gap-2 px-3">
            <Skeleton className="h-14 w-full" />
            <Skeleton className="h-14 w-full" />
          </div>
        ) : messages.length === 0 ? (
          <EmptyState title={isThread ? "No replies yet" : "No messages yet"} icon={<MessageSquare />} />
        ) : (
          <SlackTimeline
            ledger={ledger}
            messages={messages}
            users={users}
            ownerId={ownerId}
            isThread={isThread}
            conversation={convState}
            send={conv.send}
            onStartEdit={startEdit}
            onOpenThread={openThread}
          />
        )}
      </main>

      <SlackComposerBar
        runtime={runtime}
        ledger={ledger}
        channelLabel={channelLabel}
        isThread={isThread}
        editing={editing}
        onEditDraft={editDraft}
        onCancelEdit={cancelEdit}
        onSaveEdit={saveEdit}
      />

      <ConfirmDialog
        open={convState.deleteReview.showing}
        title="Delete this Slack message?"
        confirmLabel="Delete"
        destructive
        onConfirm={() => { if (conv.can({ type: "confirmDelete" })) void conv.send({ type: "confirmDelete" }); }}
        onCancel={() => { if (conv.can({ type: "dismissDelete" })) void conv.send({ type: "dismissDelete" }); }}
      >
        This removes the message from the workspace for everyone.
      </ConfirmDialog>
    </div>
  );
}

function SlackWorkspaceListView({ runtime, ledger }: { runtime: SlackRuntime; ledger: SlackLedgerStore }) {
  const auth = useAuth(runtime);
  const workspaces = useWorkspaces(runtime);
  const { openChannel } = useConversationMoves(runtime);
  const [switcherOpen, setSwitcherOpen] = useState(false);
  const [confirmSignOut, setConfirmSignOut] = useState<WorkspaceMeta | undefined>(undefined);
  const authState = auth.state;
  const wsState = workspaces.state;
  const activeWorkspace = wsState?.selected.workspace ?? 0;
  const mutedChannels = wsState?.mutedChannels;
  const connected = authState?.connected;
  const conversations = useLedger(ledger, (l) => l.conversationsOf(activeWorkspace));
  const searchMatches = useLedger(ledger, (l) => l.searchMatchesOf(activeWorkspace));
  const users = useLedger(ledger, (l) => l.usersOf(activeWorkspace));
  const activeMeta = useLedger(ledger, (l) => l.workspaceMeta(activeWorkspace));
  const metas = useLedger(ledger, (l) => l.workspaceMetas());
  const rateNotice = useLedger(ledger, (l) => l.rateLimitNotice());
  const ownerId = activeMeta?.ownerUserId ?? "";
  const [query, typeQuery] = useTyped(wsState?.selected.query ?? "", (next) => {
    const search = { type: "search", query: next, now: untimed } as const;
    return workspaces.can(search) ? workspaces.send(search) : undefined;
  });
  const connectedMetas = useMemo(
    () => (connected ?? []).flatMap((link) => metas.filter((meta) => meta.num === link.workspace)),
    [connected, metas],
  );
  const entries = useMemo(() => conversations.map((ch): ChatListEntry => {
    const unreadCount = ch.unread_count_display ?? ch.unread_count ?? 0;
    const hasMention = ownerId !== "" && (ch.latest?.text ?? "").includes(`<@${ownerId}>`) && unreadCount > 0;
    return {
      id: ch.id,
      title: channelTitleOf(ch, users, ownerId),
      kind: uiKindOf(ch),
      preview: ch.latest?.text,
      previewSender: ch.latest ? userNameOf(users, ch.latest.user) : undefined,
      time: ch.latest ? formatSlackTs(ch.latest.ts) : undefined,
      muted: (mutedChannels ?? []).includes(ledger.channelNumOf(activeWorkspace, ch.id)) || Boolean(ch.is_muted),
      unreadCount,
      mentionCount: hasMention ? 1 : 0,
    };
  }), [conversations, users, ownerId, mutedChannels, ledger, activeWorkspace]);
  const openConversation = useCallback((id: string) => {
    const num = ledger.channelNumOf(activeWorkspace, id);
    openChannel(activeWorkspace, num, ledger.channelOf(activeWorkspace, num));
  }, [ledger, activeWorkspace, openChannel]);
  if (!authState || !wsState) return null;

  const showingSearch = wsState.selected.query !== "";

  return (
    <Screen
      title={activeMeta?.name ?? "Slack"}
      actions={(
        <div className="flex items-center gap-1">
          <Button variant="ghost" size="sm" aria-label="Switch workspace" onClick={() => setSwitcherOpen(true)}>
            <ChevronDown className="size-4" />
            <span>Workspaces</span>
          </Button>
          <Button
            variant="ghost"
            size="icon"
            aria-label="Refresh Slack"
            disabled={!workspaces.can({ type: "refresh" })}
            onClick={() => void workspaces.send({ type: "refresh" })}
          >
            <RefreshCw />
          </Button>
          <Menu>
            <MenuTrigger asChild>
              <Button variant="ghost" size="icon" aria-label="Slack options">
                <Plus />
              </Button>
            </MenuTrigger>
            <MenuContent>
              <MenuItem disabled={!auth.can({ type: "startConnect" })} onSelect={() => void auth.send({ type: "startConnect" })}>
                <Plus aria-hidden />
                <span>Add workspace</span>
              </MenuItem>
              {activeMeta ? (
                <MenuItem
                  destructive
                  disabled={!auth.can({ type: "signOutWorkspace", workspace: activeMeta.num })}
                  onSelect={() => setConfirmSignOut(activeMeta)}
                >
                  <LogOut aria-hidden />
                  <span>Sign out {activeMeta.name}</span>
                </MenuItem>
              ) : null}
            </MenuContent>
          </Menu>
        </div>
      )}
    >
      {authState.trouble === "WorkspaceRevoked" ? <Banner variant="destructive">{TROUBLE_MESSAGES.WorkspaceRevoked}</Banner> : null}
      {rateNotice ? <Banner variant="warn">{rateNotice}</Banner> : null}
      {wsState.saved ? <Banner variant="info">Showing saved workspace cache</Banner> : null}
      {wsState.failure !== "Fine" ? (
        <Banner variant="destructive">
          {wsState.failure === "Revoked" ? "Workspace token revoked. Reconnect to continue." : "Could not reach Slack."}
        </Banner>
      ) : null}

      <SearchField
        aria-label="Search Slack messages"
        placeholder="Search (in:#channel, from:@user)"
        value={query}
        onValueChange={typeQuery}
      />

      <Tabs
        value={wsState.selected.section}
        onValueChange={(next) => {
          const choose = { type: "chooseSection", section: next as Section } as const;
          if (workspaces.can(choose)) void workspaces.send(choose);
        }}
      >
        <TabsList aria-label="Slack sections">
          {SECTION_TABS.map((tab) => (
            <TabsTrigger key={tab.value} value={tab.value}>{tab.label}</TabsTrigger>
          ))}
        </TabsList>
      </Tabs>

      {wsState.list.status === "Loading" && conversations.length === 0 && !showingSearch ? (
        <div className="flex flex-col gap-2">
          <Skeleton className="h-16 w-full" />
          <Skeleton className="h-16 w-full" />
        </div>
      ) : showingSearch ? (
        searchMatches.length === 0 ? (
          <EmptyState title="No matching messages" icon={<Hash />} />
        ) : (
          <ListGroup>
            {searchMatches.map((match) => {
              const chNum = ledger.channelNumOf(activeWorkspace, match.channel.id);
              return (
                <ListRow
                  key={`${match.channel.id}:${match.ts}`}
                  title={`#${match.channel.name} · ${match.username}`}
                  detail={match.text}
                  trailing={formatSlackTs(match.ts)}
                  onClick={() => openChannel(activeWorkspace, chNum, ledger.channelOf(activeWorkspace, chNum))}
                />
              );
            })}
          </ListGroup>
        )
      ) : conversations.length === 0 ? (
        <EmptyState title="No conversations here" icon={<Hash />} />
      ) : (
        <div className="flex flex-col gap-1">
          <ChatList aria-label="Slack conversations" entries={entries} onSelect={openConversation} />
          {workspaces.can({ type: "loadMore" }) ? (
            <div className="flex justify-center pt-2">
              <Button variant="secondary" onClick={() => void workspaces.send({ type: "loadMore" })}>
                Load more
              </Button>
            </div>
          ) : null}
        </div>
      )}

      <Sheet open={switcherOpen} onOpenChange={setSwitcherOpen}>
        <SheetContent
          title="Slack workspaces"
          description="Each workspace keeps its own isolated user token, cache, drafts and notices."
          actions={(
            <Button
              variant="primary"
              disabled={!auth.can({ type: "startConnect" })}
              onClick={() => {
                setSwitcherOpen(false);
                void auth.send({ type: "startConnect" });
              }}
            >
              Add workspace
            </Button>
          )}
        >
          <ListGroup>
            {connectedMetas.map((meta) => (
              <div key={meta.teamId} className="flex items-center gap-1 pr-2">
                <ListRow
                  className="min-w-0 flex-1"
                  title={meta.name}
                  detail={`Team ${meta.teamId}`}
                  selected={meta.num === activeWorkspace}
                  onClick={() => {
                    setSwitcherOpen(false);
                    if (workspaces.can({ type: "switchWorkspace", workspace: meta.num })) {
                      void workspaces.send({ type: "switchWorkspace", workspace: meta.num });
                    }
                  }}
                />
                <Button
                  variant="ghost"
                  size="sm"
                  aria-label={`Sign out ${meta.name}`}
                  disabled={!auth.can({ type: "signOutWorkspace", workspace: meta.num })}
                  onClick={() => {
                    setSwitcherOpen(false);
                    setConfirmSignOut(meta);
                  }}
                >
                  Sign out
                </Button>
              </div>
            ))}
          </ListGroup>
        </SheetContent>
      </Sheet>

      <ConfirmDialog
        open={confirmSignOut !== undefined}
        title={confirmSignOut ? `Sign out of ${confirmSignOut.name}?` : "Sign out?"}
        confirmLabel="Sign out"
        destructive
        onConfirm={() => {
          if (confirmSignOut && auth.can({ type: "signOutWorkspace", workspace: confirmSignOut.num })) {
            void auth.send({ type: "signOutWorkspace", workspace: confirmSignOut.num });
          }
          setConfirmSignOut(undefined);
        }}
        onCancel={() => setConfirmSignOut(undefined)}
      >
        This revokes your user token and wipes local cache, drafts and notices for this workspace only.
      </ConfirmDialog>
    </Screen>
  );
}

/** First-class multi-workspace Slack user-account screen driven strictly by the Slack spec machines. */
export function SlackScreen({ runtime }: SlackScreenProps) {
  const ledger = useMemo(() => ledgerOf(runtime), [runtime]);
  const gate = useAuth(runtime, gateOf, shallow).state;
  const listReady = useWorkspaces(runtime, present).state;
  const channel = useConversation(runtime, openChannelOf).state;
  const composerReady = useComposer(runtime, present).state;

  if (!gate || !listReady || channel === undefined || !composerReady) {
    return (
      <Screen title="Slack">
        <Skeleton className="h-16 w-full" />
      </Screen>
    );
  }
  if (gate.connected === 0 || gate.step !== "Idle") {
    return <SlackAuthView runtime={runtime} ledger={ledger} hasExistingWorkspaces={gate.connected > 0} />;
  }
  return channel > 0 ? <SlackChannelView runtime={runtime} ledger={ledger} /> : <SlackWorkspaceListView runtime={runtime} ledger={ledger} />;
}

// spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/slack/index.md, "Story: Know who a message mentions"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Sign in to Slack again now that my agent holds it"
import {
  AppHeader,
  AssistantMessageDraftCard,
  AttachMediaSheet,
  AuthStepFrame,
  Avatar,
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
  Input,
  ListGroup,
  ListRow,
  Menu,
  MenuContent,
  MenuItem,
  MenuTrigger,
  type MessageMention,
  Screen,
  SearchField,
  Sheet,
  SheetContent,
  Skeleton,
  Spinner,
  Tabs,
  TabsList,
  TabsTrigger,
  cn,
  focusRing,
  formatDateDivider,
  formatListTime,
  formatMessageClock,
} from "@repo/ui";
import {
  slackScreenEnabled,
  type SlackAccountView, type SlackConversationView, type SlackDraftView, type SlackMessageView, type SlackScreen, type SlackScreenEvent, type SlackSection, type SlackUserView,
} from "@elizaos/plugin-slack-client";
import type { ManagedRuntime } from "effect";
import { Bell, BellOff, ChevronDown, Copy, Ellipsis, FileText, Hash, Image, Info, Lock, LogOut, MessageSquare, Plus, SquarePen, Terminal, Users } from "lucide-react";
import { type ChangeEvent, memo, useCallback, useMemo, useRef, useState } from "react";
import { slackMentionOpensProfile, slackMentionReads } from "../../gen/app__slack.ts";
import { CopyToast, backButton, messagingClockNow, openMessagingAlpha, useCopyToast } from "../messaging/back.tsx";
import { JumpToLatestButton, useChatScroll } from "../messaging/timeline.tsx";
import { useStore } from "../runtime/ui.tsx";
import { launcherTop } from "../shell/ui.tsx";
import { SlackDesk, type SlackPerson, type SlackShown, type SlackUploadOutcome, sectionCounts } from "./desk.vibe";
import {
  formatSlackSearchChannel,
  formatSlackText,
  formatSlackTitle,
  safeSlackHref,
  type SlackMentionText,
  slackReactionCode,
  slackReactionGlyph,
  slackReactionLabel,
  slackTextParts,
} from "./format.ts";
import {
  type PreparedSlackUpload,
  type SlackAttachKind,
  formatSlackAttachmentSize,
  prepareSlackMediaFile,
} from "./mediaUpload.ts";
import { SlackMessageContent, type SlackRichCallbacks } from "./RichContent.tsx";
import {
  type SlackCommandView,
  type SlackConversationExtras,
  type SlackMessageExtras,
  type SlackUserExtras,
  decodeSlackConversationExtras,
  decodeSlackMessageExtras,
  decodeSlackUserExtras,
} from "./richWire.ts";

/** The runtime the Slack screen reads: the Slack desk Alpha keeps from launch. */
export type SlackRuntime = ManagedRuntime.ManagedRuntime<SlackDesk, unknown>;

export interface SlackScreenProps {
  runtime: SlackRuntime;
  onBack?: (() => void) | undefined;
}

type Desk = SlackDesk.Shape;

const SECTION_TABS: ReadonlyArray<{ readonly value: SlackSection; readonly label: string; readonly counted: boolean }> = [
  { value: "SlackAllSection", label: "All", counted: false },
  { value: "SlackUnreadSection", label: "Unread", counted: true },
  { value: "SlackMentionsSection", label: "Mentions", counted: true },
  { value: "SlackChannelsSection", label: "Channels", counted: false },
  { value: "SlackDirectSection", label: "DMs", counted: false },
];

const kinds: Readonly<Record<SlackConversationView["kind"], ConversationKind>> = {
  channel: "channel-public", private: "channel-private", direct: "direct", group: "group",
};

const GROUP_WINDOW_SECONDS = 300;

function tsToMs(ts: string): number {
  const seconds = Number(ts);
  return Number.isFinite(seconds) && seconds > 0 ? seconds * 1000 : 0;
}

function timeOf(ts: string): string {
  return formatMessageClock(tsToMs(ts));
}

function listTimeOf(ts: string, nowMs: number): string | undefined {
  const formatted = formatListTime(tsToMs(ts), nowMs);
  return formatted === "" ? undefined : formatted;
}

function oldestFirst(messages: readonly SlackMessageView[]): readonly SlackMessageView[] {
  return [...messages].sort((a, b) => Number(a.ts) - Number(b.ts));
}

function threadReplyPreview(count: number): string | undefined {
  if (count <= 0) return undefined;
  return count === 1 ? "1 thread reply" : `${count} thread replies`;
}

/** What the directory answered about the members the shown workspace's messages mention, by member id. */
type Directory = Readonly<Record<string, SlackPerson>>;

const nobody: Directory = {};

function directoryOf(shown: SlackShown, desk: Desk): Directory {
  const account = desk.accountShown();
  return account === undefined ? nobody : shown.directory[account.accountId] ?? nobody;
}

function personName(user: SlackUserView): string {
  return user.realName || user.name;
}

function pictureOf(user: SlackUserView): string | undefined {
  return "image" in user && typeof user.image === "string" && user.image !== "" ? user.image : undefined;
}

function directoryUserOf(directory: Directory, member: string): SlackUserView | undefined {
  const person = directory[member];
  return person?.kind === "found" ? person.user : undefined;
}

// spec/app/slack/index.md, "A mention reads as the person the workspace's directory names, as the label Slack gave it until then, and never as their member id; only a person the directory found opens a profile"
function mentionOf(person: SlackPerson | undefined, label: string | undefined, open: (user: SlackUserView) => void): MessageMention {
  const labelled = label?.replace(/^@+/u, "") || undefined;
  const user = person?.kind === "found" ? person.user : undefined;
  const [answered, found] = [person !== undefined, user !== undefined];
  const reads = slackMentionReads(answered, found, labelled !== undefined);
  const name = reads === "SlackMentionNamed" && user !== undefined ? personName(user)
    : reads === "SlackMentionLabelled" && labelled !== undefined ? labelled
    : reads === "SlackMentionUnknown" ? "unknown member"
    : "…";
  return {
    kind: "mention", name,
    ...(user === undefined ? {} : { picture: { src: pictureOf(user) } }),
    ...(user !== undefined && slackMentionOpensProfile(answered, found) ? { onOpen: () => open(user) } : {}),
  };
}

function mentionText(directory: Directory): SlackMentionText {
  return (member, label) => mentionOf(directory[member], label, () => undefined).name;
}

function messageExtrasOf(
  richMessages: Readonly<Record<string, SlackMessageExtras>> | undefined,
  message: SlackMessageView,
): SlackMessageExtras | undefined {
  const observed = richMessages?.[message.ts];
  const inline = decodeSlackMessageExtras(message);
  if (observed === undefined) return inline;
  if (inline === undefined) return observed;
  return { ...observed, ...inline };
}

function conversationExtrasOf(
  richConversations: Readonly<Record<string, SlackConversationExtras>> | undefined,
  conversation: SlackConversationView | undefined,
): SlackConversationExtras | undefined {
  if (conversation === undefined) return undefined;
  const observed = richConversations?.[conversation.id];
  const inline = decodeSlackConversationExtras(conversation);
  if (observed === undefined) return inline;
  if (inline === undefined) return observed;
  return { ...observed, ...inline };
}

function userExtrasOf(
  richUsers: Readonly<Record<string, SlackUserExtras>> | undefined,
  user: SlackUserView | undefined,
): SlackUserExtras | undefined {
  if (user === undefined) return undefined;
  const observed = richUsers?.[user.id];
  const inline = decodeSlackUserExtras(user);
  if (observed === undefined) return inline;
  if (inline === undefined) return observed;
  return { ...observed, ...inline };
}

function formatStatusEmoji(raw: string | undefined): string | undefined {
  if (raw === undefined || raw.trim() === "") return undefined;
  const trimmed = raw.trim();
  if (trimmed.startsWith(":") && trimmed.endsWith(":") && trimmed.length > 2) {
    return slackReactionGlyph(trimmed.slice(1, -1));
  }
  return trimmed;
}

function openExternalSlackUrl(href: string): void {
  const safe = safeSlackHref(href, true);
  if (safe === undefined) return;
  window.open(safe, "_blank", "noopener,noreferrer");
}

/** A message being edited: the draft it starts from, with each mention written as it reads, and the Slack token each of those stands for, in order. */
type Editing = { readonly ts: string; readonly original: string; readonly draft: string; readonly mentions: readonly { readonly reads: string; readonly token: string }[] };

function editingOf(message: SlackMessageView, directory: Directory): Editing {
  const parts = slackTextParts(message.text);
  const reads = (member: string, label: string | undefined) => `@${mentionText(directory)(member, label)}`;
  return {
    ts: message.ts,
    original: formatSlackText(message.text, mentionText(directory)),
    draft: parts.map((part) => part.kind === "text" ? part.text : reads(part.member, part.label)).join(""),
    mentions: parts.flatMap((part) => part.kind === "text" ? [] : [{ reads: reads(part.member, part.label), token: part.token }]),
  };
}

function editedText(editing: Editing, draft: string): string {
  return editing.mentions.reduce(({ text, from }, { reads, token }) => {
    const at = text.indexOf(reads, from);
    return at === -1 ? { text, from } : { text: `${text.slice(0, at)}${token}${text.slice(at + reads.length)}`, from: at + token.length };
  }, { text: draft, from: 0 }).text;
}

/** The direct conversation `open` is, when it is the one with `user`. */
function directWith(open: SlackConversationView | undefined, extras: SlackConversationExtras | undefined, user: string): string | undefined {
  const peer = extras?.peer ?? (open !== undefined && "peer" in open && typeof open.peer === "string" ? open.peer : undefined);
  return open !== undefined && peer === user ? open.id : undefined;
}

function conversationKindLabel(kind: SlackConversationView["kind"]): string {
  if (kind === "channel") return "Public channel";
  if (kind === "private") return "Private channel";
  if (kind === "group") return "Group message";
  return "Direct message";
}

function Profile({
  runtime,
  desk,
  shown,
  person,
  extras,
  openExtras,
  onCopyHandle,
  onClose,
}: {
  runtime: SlackRuntime;
  desk: Desk;
  shown: SlackShown;
  person: SlackUserView | undefined;
  extras: SlackUserExtras | undefined;
  openExtras: SlackConversationExtras | undefined;
  onCopyHandle: (handle: string) => void;
  onClose: () => void;
}) {
  const theirs = person === undefined ? undefined : directWith(shown.open, openExtras, person.id);
  const channel = theirs === undefined ? undefined : desk.numberShown("channel", theirs);
  const messages = theirs === undefined || (channel !== undefined && desk.can({ type: "openConversation", channel }));
  const handle = person === undefined || person.name === "" ? undefined : `@${person.name}`;
  const statusEmoji = formatStatusEmoji(extras?.statusEmoji);
  const hasStatus = Boolean(statusEmoji || extras?.statusText);
  return (
    <Sheet open={person !== undefined} onOpenChange={(next) => { if (!next) onClose(); }}>
      <SheetContent title={person === undefined ? "Profile" : personName(person)} closeLabel="Close profile" className="bottom-0">
        {person === undefined ? null : (
          <div className="flex flex-col items-center gap-3 pb-2 text-center">
            <Avatar size="lg" shape="rounded" name={personName(person)} src={pictureOf(person)} />
            <div className="flex flex-col items-center gap-1">
              <div className="flex flex-wrap items-center justify-center gap-1.5">
                {handle ? <p className="text-sm font-medium text-primary">{handle}</p> : null}
                {extras?.isBot ? (
                  <span className="rounded-full bg-secondary px-2 py-0.5 text-2xs font-semibold tracking-caps text-muted-foreground uppercase">
                    Bot
                  </span>
                ) : null}
              </div>
              {extras?.title ? <p className="text-sm text-foreground/85">{extras.title}</p> : null}
              {hasStatus ? (
                <p className="inline-flex max-w-full items-center gap-1.5 rounded-full bg-secondary/80 px-3 py-1 text-xs text-muted-foreground">
                  {statusEmoji ? <span aria-hidden>{statusEmoji}</span> : null}
                  {extras?.statusText ? <span className="truncate">{extras.statusText}</span> : null}
                </p>
              ) : null}
              {person.deactivated ? <p className="text-xs text-muted-foreground">Deactivated account</p> : null}
            </div>
            <div className="flex w-full flex-wrap justify-center gap-2 pt-1">
              {messages ? (
                <Button
                  onClick={() => {
                    onClose();
                    run(runtime, (d) => d.openDirect(person.id));
                  }}
                >
                  <MessageSquare aria-hidden />
                  Message
                </Button>
              ) : null}
              {handle ? (
                <Button variant="secondary" onClick={() => onCopyHandle(handle)}>
                  <Copy aria-hidden />
                  Copy {handle}
                </Button>
              ) : null}
            </div>
          </div>
        )}
      </SheetContent>
    </Sheet>
  );
}

function ChannelInfoSheet({
  runtime,
  conversation,
  extras,
  workspaceName,
  peer,
  open,
  onOpenPeer,
  onClose,
}: {
  runtime: SlackRuntime;
  conversation: SlackConversationView | undefined;
  extras: SlackConversationExtras | undefined;
  workspaceName: string | undefined;
  peer: SlackUserView | undefined;
  open: boolean;
  onOpenPeer: (user: SlackUserView) => void;
  onClose: () => void;
}) {
  const title = formatSlackTitle(conversation);
  const isChannel = conversation?.kind === "channel" || conversation?.kind === "private";
  const displayTitle = isChannel && title.startsWith("#") ? title.slice(1) : title;
  const topic = extras?.topic;
  const purpose = extras?.purpose;
  const members = extras?.memberCount;
  const peerAvatar = extras?.peerImage ?? (peer === undefined ? undefined : pictureOf(peer));
  const subtitleParts = conversation === undefined ? [] : [
    conversationKindLabel(conversation.kind),
    workspaceName,
    conversation.muted ? "Muted" : undefined,
  ].filter(Boolean);
  return (
    <Sheet open={open && conversation !== undefined} onOpenChange={(next) => { if (!next) onClose(); }}>
      <SheetContent title={displayTitle || "Channel info"} closeLabel="Close channel info" className="bottom-0">
        {conversation === undefined ? null : (
          <div className="flex flex-col gap-4 pb-2">
            <div className="flex flex-col items-center gap-2 text-center">
              {isChannel ? (
                <span aria-hidden className="flex size-14 items-center justify-center rounded-xl bg-secondary text-muted-foreground">
                  {conversation.kind === "private" ? <Lock className="size-6" /> : <Hash className="size-6" />}
                </span>
              ) : (
                <Avatar size="lg" shape="rounded" name={displayTitle} src={peerAvatar} />
              )}
              <div className="flex flex-col items-center gap-0.5">
                {subtitleParts.length > 0 ? <p className="text-xs text-muted-foreground">{subtitleParts.join(" \u00b7 ")}</p> : null}
                {members !== undefined ? (
                  <p className="inline-flex items-center gap-1 text-xs font-medium text-muted-foreground">
                    <Users aria-hidden className="size-3.5" />
                    <span>{members === 1 ? "1 member" : `${members} members`}</span>
                  </p>
                ) : null}
              </div>
            </div>
            {topic ? (
              <div className="rounded-xl bg-secondary/70 px-3.5 py-2.5">
                <p className="text-xs font-semibold tracking-caps text-muted-foreground uppercase">Topic</p>
                <p className="mt-0.5 text-sm text-foreground">{topic}</p>
              </div>
            ) : null}
            {purpose ? (
              <div className="rounded-xl bg-secondary/70 px-3.5 py-2.5">
                <p className="text-xs font-semibold tracking-caps text-muted-foreground uppercase">Description</p>
                <p className="mt-0.5 text-sm text-foreground">{purpose}</p>
              </div>
            ) : null}
            <div className="flex w-full flex-wrap justify-center gap-2">
              <Button
                variant="secondary"
                onClick={() => run(runtime, (d) => d.mute(conversation.id, !conversation.muted))}
              >
                {conversation.muted ? <Bell aria-hidden /> : <BellOff aria-hidden />}
                {conversation.muted ? "Unmute conversation" : "Mute conversation"}
              </Button>
              {peer !== undefined ? (
                <Button
                  onClick={() => {
                    onClose();
                    onOpenPeer(peer);
                  }}
                >
                  <Info aria-hidden />
                  View profile
                </Button>
              ) : null}
            </div>
          </div>
        )}
      </SheetContent>
    </Sheet>
  );
}

function useDesk(runtime: SlackRuntime): { desk: Desk; shown: SlackShown } {
  const desk = useMemo(() => runtime.runSync(SlackDesk), [runtime]);
  return { desk, shown: useStore(desk.shown) };
}

function run(runtime: SlackRuntime, work: (desk: Desk) => ReturnType<Desk["look"]>): void {
  void runtime.runPromise(work(runtime.runSync(SlackDesk)));
}

function Connect({ runtime, shown, onBack }: { runtime: SlackRuntime; shown: SlackShown; onBack?: (() => void) | undefined }) {
  const unconfigured = shown.signIn === "unconfigured";
  const subtitle = unconfigured
    ? undefined
    : shown.joining
      ? "Approve Alpha in your browser. If Slack stops on \"Get the Slack app\", close the browser and try again."
      : "Approve Alpha in your browser. If Slack asks you to get its app after signing in, close the browser and tap Connect workspace again.";
  const handleBack = shown.joining && shown.accounts.length > 0
    ? () => run(runtime, (desk) => desk.stopJoining())
    : shown.joining
      ? () => {
        run(runtime, (desk) => desk.stopJoining());
        onBack?.();
      }
      : onBack;
  return (
    <Screen as="div" title="Slack" leading={backButton(handleBack)} className={launcherTop} data-alpha-sensitive="true">
      <AuthStepFrame
        platform="Slack"
        title={shown.accounts.length > 0 ? "Add workspace" : "Connect Slack"}
        subtitle={subtitle}
        error={unconfigured ? "Slack sign-in isn’t set up on this phone." : shown.trouble}
        primaryAction={{
          label: shown.joining ? "Waiting for Slack" : "Connect workspace",
          loading: shown.joining,
          disabled: shown.joining || shown.signIn !== "available",
          onClick: () => run(runtime, (desk) => desk.connect()),
        }}
        secondaryAction={shown.joining ? { label: "Cancel", onClick: () => run(runtime, (desk) => desk.stopJoining()) } : undefined}
      />
    </Screen>
  );
}

function Drafts({ runtime, drafts, dismissed, onDismiss, className }: {
  runtime: SlackRuntime;
  drafts: readonly SlackDraftView[];
  dismissed: ReadonlySet<string>;
  onDismiss: (id: string) => void;
  className?: string;
}) {
  const [edited, setEdited] = useState<Readonly<Record<string, string>>>({});
  const [approving, setApproving] = useState<ReadonlySet<string>>(() => new Set());
  const waitingDrafts = drafts.filter((draft) =>
    !dismissed.has(draft.id)
    && (draft.phase === "open" || draft.phase === "posting" || draft.phase === "unconfirmed" || draft.phase === "not_sent")
  );
  if (waitingDrafts.length === 0) return null;
  return (
    <div className={className === undefined ? "flex flex-col gap-2" : `flex flex-col gap-2 ${className}`}>
      {waitingDrafts.map((draft) => {
        const body = edited[draft.id] ?? draft.text;
        const sending = draft.phase === "posting" || (draft.phase === "open" && approving.has(draft.id));
        const status = sending ? "sending"
          : draft.phase === "unconfirmed" ? "unknown"
          : draft.phase === "not_sent" ? "failed"
          : "draft";
        const error = draft.phase === "unconfirmed"
          ? "Slack didn’t confirm this post. Check the conversation before sending again."
          : draft.phase === "not_sent"
            ? "Slack didn’t send this message."
            : undefined;
        const approveDraft = () => {
          if (approving.has(draft.id)) return;
          setApproving((current) => new Set(current).add(draft.id));
          void runtime.runPromise(runtime.runSync(SlackDesk).approve(draft.id, draft.revision, body)).finally(() => {
            setApproving((current) => {
              if (!current.has(draft.id)) return current;
              const next = new Set(current);
              next.delete(draft.id);
              return next;
            });
          });
        };
        return (
          <AssistantMessageDraftCard
            key={draft.id}
            platform="Slack"
            target={`${draft.teamName} · ${draft.destination}`}
            replyContext={draft.threadTs === undefined ? undefined : "In a thread"}
            body={body}
            onBodyChange={draft.phase === "open" && !sending ? (next) => setEdited((current) => ({ ...current, [draft.id]: next })) : undefined}
            status={status}
            review={draft.id}
            error={error}
            onSend={sending ? () => undefined : draft.phase === "open" && body.trim() !== "" ? approveDraft : undefined}
            onDecline={draft.phase === "open" && !sending
              ? () => run(runtime, (desk) => desk.decline(draft.id))
              : draft.phase === "not_sent" || draft.phase === "unconfirmed"
                ? () => onDismiss(draft.id)
                : undefined}
          />
        );
      })}
    </div>
  );
}

function NewMessage({ runtime, shown, open, onClose }: { runtime: SlackRuntime; shown: SlackShown; open: boolean; onClose: () => void }) {
  const [query, setQuery] = useState("");
  const close = () => {
    setQuery("");
    run(runtime, (desk) => desk.findPeople(""));
    onClose();
  };
  return (
    <Sheet open={open} onOpenChange={(next) => { if (!next) close(); }}>
      <SheetContent title="New message" closeLabel="Close new message" className="bottom-0">
        <SearchField
          aria-label="Find a person"
          placeholder="Name"
          clearLabel="Clear search"
          value={query}
          onValueChange={(next) => {
            setQuery(next);
            run(runtime, (desk) => desk.findPeople(next));
          }}
        />
        {shown.people.length === 0 ? (
          <EmptyState title={query.trim() === "" ? "Search your workspace" : "No people found"} icon={<MessageSquare />} />
        ) : (
          <ListGroup>
            {shown.people.map((person) => (
              <ListRow
                key={person.id}
                leading={<Avatar size="sm" shape="rounded" name={personName(person)} src={pictureOf(person)} aria-hidden />}
                title={personName(person)}
                detail={person.realName ? `@${person.name}` : undefined}
                onClick={() => {
                  setQuery("");
                  onClose();
                  run(runtime, (desk) => desk.openDirect(person.id));
                }}
              />
            ))}
          </ListGroup>
        )}
      </SheetContent>
    </Sheet>
  );
}

function canGroupSlack(a: SlackMessageView | undefined, b: SlackMessageView | undefined, dateA: string, dateB: string): boolean {
  if (a === undefined || b === undefined) return false;
  if (a.user !== b.user || dateA !== dateB) return false;
  return Math.abs(Number(b.ts) - Number(a.ts)) <= GROUP_WINDOW_SECONDS;
}

const SLACK_USER_ID = /^[UW][A-Z0-9]+$/u;

function fallbackPermalink(account: SlackAccountView | undefined, channelId: string | undefined): string | undefined {
  if (account === undefined || channelId === undefined || channelId === "") return undefined;
  return `https://app.slack.com/client/${encodeURIComponent(account.teamId)}/${encodeURIComponent(channelId)}`;
}

/** A conversation's or thread's messages, as the screen machine's `screen` allows acting on them; typing in the composer draws none of it again. */
const Timeline = memo(function Timeline({
  runtime,
  desk,
  screen,
  account,
  openChannelId,
  messages,
  directory,
  richMessages,
  isThread,
  canOpenChannel,
  onOpenChannel,
  onCopy,
  onEdit,
  onProfile,
  onNotice,
}: {
  runtime: SlackRuntime;
  desk: Desk;
  screen: SlackScreen;
  account: SlackAccountView | undefined;
  openChannelId: string | undefined;
  messages: readonly SlackMessageView[];
  directory: Directory;
  richMessages: Readonly<Record<string, SlackMessageExtras>> | undefined;
  isThread: boolean;
  canOpenChannel: (channelId: string) => boolean;
  onOpenChannel: (channelId: string) => void;
  onCopy: (message: SlackMessageView) => void;
  onEdit: (message: SlackMessageView) => void;
  onProfile: (user: SlackUserView, lookup?: boolean) => void;
  onNotice: (message: string) => void;
}) {
  const [removing, setRemoving] = useState<string | undefined>(undefined);
  const ordered = oldestFirst(messages);
  const nowMs = messagingClockNow(runtime, ordered.reduce((max, one) => Math.max(max, tsToMs(one.ts)), 0));
  const dateLabels = ordered.map((one) => formatDateDivider(tsToMs(one.ts), nowMs));
  const named = mentionText(directory);
  const resolveMention = useCallback(
    (member: string, label: string | undefined): MessageMention => mentionOf(directory[member], label, (user) => onProfile(user)),
    [directory, onProfile],
  );
  const defaultLink = fallbackPermalink(account, openChannelId);
  const rows = ordered.flatMap((message, index): ChatTimelineMessage[] => {
    const thread = desk.numberShown("thread", message.ts);
    if (thread === undefined) return [];
    const dateLabel = dateLabels[index] ?? "";
    const previous = index > 0 ? ordered[index - 1] : undefined;
    const next = index + 1 < ordered.length ? ordered[index + 1] : undefined;
    const prevDate = index > 0 ? (dateLabels[index - 1] ?? "") : "";
    const nextDate = index + 1 < ordered.length ? (dateLabels[index + 1] ?? "") : "";
    const author = directoryUserOf(directory, message.user);
    const extras = messageExtrasOf(richMessages, message);
    const opens = !isThread && slackScreenEnabled(screen, { type: "openThread", thread });
    const callbacks: SlackRichCallbacks = {
      resolveMention,
      canOpenChannel,
      onOpenChannel,
      onOpenUrl: openExternalSlackUrl,
      onBlockActionNotice: onNotice,
      messagePermalink: extras?.permalink ?? defaultLink,
    };
    return [{
      id: thread,
      sender: message.userName,
      avatarSrc: extras?.userImage ?? (author === undefined ? undefined : pictureOf(author)),
      grouped: !isThread && canGroupSlack(previous, message, prevDate, dateLabel),
      groupedAfter: !isThread && canGroupSlack(message, next, dateLabel, nextDate),
      dateLabel: dateLabel || undefined,
      own: message.own,
      time: timeOf(message.ts),
      body: "",
      media: <SlackMessageContent text={message.text} extras={extras} callbacks={callbacks} />,
      excerpt: formatSlackText(message.text, named),
      edited: message.edited,
      reactions: message.reactions.map((reaction) => ({
        value: reaction.name,
        emoji: slackReactionGlyph(reaction.name),
        count: reaction.count,
        reacted: reaction.mine,
        label: slackReactionLabel(reaction.name),
      })),
      replyCount: opens && message.replyCount > 0 ? message.replyCount : undefined,
      lastReplyTime: message.latestReply ? timeOf(message.latestReply) : undefined,
      canOpenSender: author !== undefined || SLACK_USER_ID.test(message.user),
      canReply: opens,
      canCopy: message.text !== "",
      canReact: true,
      canEdit: message.own,
      canRemove: message.own,
    }];
  });
  const openThread = useCallback((thread: number) => run(runtime, (d) => d.act({ type: "openThread", thread })), [runtime]);
  const messageOf = useCallback((thread: number) => {
    const ts = desk.idOf("thread", thread);
    const { messages: history, replies } = desk.shown.get();
    return [...history, ...replies].find((one) => one.ts === ts);
  }, [desk]);
  const copy = useCallback((thread: number) => {
    const message = messageOf(thread);
    if (message !== undefined && message.text !== "") onCopy(message);
  }, [messageOf, onCopy]);
  const react = useCallback((thread: number, picked: string) => {
    const message = messageOf(thread);
    if (message === undefined) return;
    const matched = message.reactions.find((reaction) => reaction.name === picked);
    const name = matched?.name ?? slackReactionCode(picked);
    const existing = matched ?? message.reactions.find((reaction) => reaction.name === name)
      ?? (name === "+1" ? message.reactions.find((reaction) => reaction.name === "thumbsup") : undefined);
    run(runtime, (d) => d.react(message.ts, existing?.name ?? name, !(existing?.mine ?? false)));
  }, [runtime, messageOf]);
  const edit = useCallback((thread: number) => {
    const message = messageOf(thread);
    if (message !== undefined) onEdit(message);
  }, [messageOf, onEdit]);
  const remove = useCallback((thread: number) => { setRemoving(desk.idOf("thread", thread)); }, [desk]);
  const openSender = useCallback((thread: number) => {
    const message = messageOf(thread);
    if (message === undefined) return;
    const author = directoryUserOf(directory, message.user);
    if (author !== undefined) {
      onProfile(author);
      return;
    }
    if (!SLACK_USER_ID.test(message.user)) return;
    const extras = messageExtrasOf(richMessages, message);
    onProfile({
      id: message.user,
      name: message.userName,
      realName: message.userName,
      ...(extras?.userImage === undefined ? {} : { image: extras.userImage }),
    }, true);
  }, [directory, messageOf, onProfile, richMessages]);
  return (
    <>
      <ChatTimeline
        role="log"
        aria-label={isThread ? "Thread replies" : "Slack messages"}
        layout="compact"
        actionPresentation="sheet"
        replyLabel="Reply in thread"
        messages={rows}
        onReply={openThread}
        onCopy={copy}
        onReact={react}
        onEdit={edit}
        onDelete={remove}
        onOpenThread={openThread}
        onOpenSender={openSender}
      />
      <ConfirmDialog
        open={removing !== undefined}
        title="Delete message?"
        confirmLabel="Delete"
        destructive
        onConfirm={() => {
          const ts = removing;
          setRemoving(undefined);
          if (ts !== undefined) run(runtime, (d) => d.remove(ts));
        }}
        onCancel={() => setRemoving(undefined)}
      >
        Deletes for everyone.
      </ConfirmDialog>
    </>
  );
});

function ThreadStarterCard({
  starter,
  extras,
  replyCount,
  directory,
  callbacks,
}: {
  starter: SlackMessageView;
  extras: SlackMessageExtras | undefined;
  replyCount: number;
  directory: Directory;
  callbacks: SlackRichCallbacks;
}) {
  const author = directoryUserOf(directory, starter.user);
  const avatarSrc = extras?.userImage ?? (author === undefined ? undefined : pictureOf(author));
  const dividerLabel = replyCount === 1 ? "1 reply" : `${replyCount} replies`;
  return (
    <div data-alpha-slack-thread-starter="" className="px-3 pt-2 pb-1">
      <div className="flex items-start gap-2.5">
        <Avatar size="sm" shape="rounded" name={starter.userName} src={avatarSrc} aria-hidden className="mt-0.5 shrink-0" />
        <div className="flex min-w-0 flex-1 flex-col gap-0.5">
          <div className="flex min-w-0 items-baseline gap-2">
            <span className="truncate text-sm font-semibold text-foreground">{starter.userName}</span>
            <span className="shrink-0 text-2xs text-muted-foreground tabular-nums">{timeOf(starter.ts)}</span>
          </div>
          <SlackMessageContent text={starter.text} extras={extras} callbacks={callbacks} />
        </div>
      </div>
      <div className="mt-3 flex items-center gap-2.5 text-xs font-medium text-muted-foreground">
        <span>{dividerLabel}</span>
        <span aria-hidden className="h-px flex-1 bg-border/60" />
      </div>
    </div>
  );
}

function SlashCommandBar({
  commands,
  draft,
  onPick,
}: {
  commands: readonly SlackCommandView[];
  draft: string;
  onPick: (command: SlackCommandView) => void;
}) {
  if (!draft.startsWith("/") || draft.includes("\n") || commands.length === 0) return null;
  const typed = (draft.split(/\s+/u)[0] ?? "").toLowerCase();
  const hasArgs = draft.includes(" ");
  const matches = commands.filter((cmd) => (hasArgs ? cmd.name.toLowerCase() === typed : cmd.name.toLowerCase().startsWith(typed)));
  if (matches.length === 0) return null;
  return (
    <div
      data-alpha-slack-commands=""
      role="listbox"
      aria-label="Slash commands"
      className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 border-t border-border/50 bg-background/95 px-2.5 py-1.5"
    >
      <div className="flex flex-col gap-0.5">
        {matches.slice(0, 5).map((cmd) => (
          <button
            key={cmd.name}
            type="button"
            role="option"
            aria-selected={false}
            onClick={() => onPick(cmd)}
            className={cn(
              focusRing,
              "flex min-h-9 w-full items-center gap-2 rounded-lg px-2 py-1 text-left transition-colors duration-fast ease-standard hover:bg-accent/70 active:bg-accent",
            )}
          >
            <Terminal aria-hidden className="size-3.5 shrink-0 text-primary" />
            <span className="shrink-0 font-mono text-xs font-semibold text-foreground">{cmd.usage}</span>
            {cmd.description ? <span className="min-w-0 flex-1 truncate text-xs text-muted-foreground">{cmd.description}</span> : null}
          </button>
        ))}
      </div>
    </div>
  );
}

function ConversationHeader({
  runtime,
  desk,
  open,
  isThread,
  isChannel,
  title,
  displayTitle,
  subtitle,
  dmAvatarSrc,
  closing,
  onClearEditing,
  onOpenInfo,
}: {
  runtime: SlackRuntime;
  desk: Desk;
  open: SlackConversationView | undefined;
  isThread: boolean;
  isChannel: boolean;
  title: string;
  displayTitle: string;
  subtitle: string | undefined;
  dmAvatarSrc: string | undefined;
  closing: SlackScreenEvent;
  onClearEditing: () => void;
  onOpenInfo: () => void;
}) {
  const headerVisual = isThread ? (
    <span aria-hidden className="flex size-8 shrink-0 items-center justify-center rounded-md bg-secondary text-muted-foreground">
      <MessageSquare className="size-4" />
    </span>
  ) : isChannel ? (
    <span aria-hidden className="flex size-8 shrink-0 items-center justify-center rounded-md bg-secondary text-muted-foreground">
      {open?.kind === "private" ? <Lock className="size-4" /> : <Hash className="size-4" />}
    </span>
  ) : (
    <Avatar size="sm" shape="rounded" name={title} src={dmAvatarSrc} aria-hidden />
  );
  const headerText = (
    <span className="flex min-w-0 flex-1 flex-col">
      <span className="truncate text-base leading-snug font-semibold text-foreground">
        {isThread ? "Thread" : displayTitle}
      </span>
      {subtitle ? (
        <span className="truncate text-xs leading-tight text-muted-foreground">{subtitle}</span>
      ) : null}
    </span>
  );
  return (
    <AppHeader
      title={isThread ? `Thread \u00b7 ${title}` : title}
      detail
      leading={desk.can(closing) ? backButton(() => { onClearEditing(); run(runtime, (d) => d.act(closing)); }, isThread ? "Back to channel" : "Back to conversations") : undefined}
      titleControl={!isThread && open !== undefined ? (
        <button
          type="button"
          aria-label={`Open ${title} info`}
          onClick={onOpenInfo}
          className={cn(
            focusRing,
            "inline-flex min-h-11 min-w-0 flex-1 items-center gap-2.5 rounded-xl px-1.5 py-1 text-left transition-colors duration-fast ease-standard hover:bg-accent/60 active:bg-accent",
          )}
        >
          {headerVisual}
          {headerText}
        </button>
      ) : (
        <div className="flex min-w-0 flex-1 items-center gap-2.5 px-1">
          {headerVisual}
          {headerText}
        </div>
      )}
      className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 border-b border-border/50"
    >
      {!isThread && open !== undefined ? (
        <Menu>
          <MenuTrigger asChild>
            <Button variant="ghost" size="icon" aria-label="Conversation options"><Ellipsis aria-hidden /></Button>
          </MenuTrigger>
          <MenuContent sideOffset={8}>
            <MenuItem onSelect={onOpenInfo}>
              <Info aria-hidden />
              <span>{isChannel ? "Channel info" : "Conversation info"}</span>
            </MenuItem>
            <MenuItem onSelect={() => run(runtime, (d) => d.mute(open.id, !open.muted))}>
              {open.muted ? <Bell aria-hidden /> : <BellOff aria-hidden />}
              <span>{open.muted ? "Unmute conversation" : "Mute conversation"}</span>
            </MenuItem>
          </MenuContent>
        </Menu>
      ) : null}
    </AppHeader>
  );
}

function Conversation({ runtime, desk, shown, dismissed, onDismiss }: {
  runtime: SlackRuntime;
  desk: Desk;
  shown: SlackShown;
  dismissed: ReadonlySet<string>;
  onDismiss: (id: string) => void;
}) {
  const [draft, setDraft] = useState("");
  const [editing, setEditing] = useState<Editing | undefined>(undefined);
  const [infoOpen, setInfoOpen] = useState(false);
  const [attachOpen, setAttachOpen] = useState(false);
  const { toast, notify, copy } = useCopyToast(runtime);
  const { screen, open } = shown;
  const account = desk.accountShown();
  const isThread = screen.thread > 0;
  const title = formatSlackTitle(open);
  const isChannel = open?.kind === "channel" || open?.kind === "private";
  const displayTitle = isChannel && title.startsWith("#") ? title.slice(1) : title;
  const messages = isThread ? shown.replies : shown.messages;
  const loading = isThread ? screen.repliesLoading : screen.historyLoading;
  const closing: SlackScreenEvent = isThread ? { type: "closeThread" } : { type: "closeConversation" };
  const sendable = draft.trim() !== "" && (editing !== undefined || desk.can({ type: "send" }));
  const [profile, setProfile] = useState<SlackUserView | undefined>(undefined);
  const directory = directoryOf(shown, desk);
  const richMessages = account === undefined ? undefined : shown.richMessages[account.accountId];
  const richConversations = account === undefined ? undefined : shown.richConversations[account.accountId];
  const richUsers = account === undefined ? undefined : shown.richUsers[account.accountId];
  const openExtras = conversationExtrasOf(richConversations, open);
  const dmPeerId = openExtras?.peer ?? (open !== undefined && "peer" in open && typeof open.peer === "string" ? open.peer : undefined);
  const dmPeer = dmPeerId === undefined ? undefined : directoryUserOf(directory, dmPeerId);
  const dmAvatarSrc = openExtras?.peerImage ?? (dmPeer === undefined ? undefined : pictureOf(dmPeer));
  const resolvedProfile = profile === undefined ? undefined : directoryUserOf(directory, profile.id) ?? profile;
  const profileExtras = userExtrasOf(richUsers, resolvedProfile);
  const conversationKey = `${open?.id ?? ""}:${screen.thread}`;
  const { awayFromBottom, bindScroll, jumpToBottom, handleJumpBlur } = useChatScroll(runtime, conversationKey);
  const openProfile = (user: SlackUserView, lookup = false) => {
    setProfile(user);
    if (lookup) {
      void runtime.runPromise(desk.lookupPerson(user.id)).then((found) => {
        if (found !== undefined) setProfile((current) => (current?.id === found.id ? found : current));
      });
    }
  };
  const canOpenChannel = (channelId: string) => {
    if (channelId === open?.id) return false;
    const channelNum = desk.numberShown("channel", channelId);
    if (channelNum !== undefined) return desk.can({ type: "openConversation", channel: channelNum });
    return shown.conversations.some((one) => one.id === channelId);
  };
  const openChannelById = (channelId: string) => {
    const channelNum = desk.numberOf("channel", channelId);
    if (desk.can({ type: "openConversation", channel: channelNum })) {
      setEditing(undefined);
      run(runtime, (d) => d.act({ type: "openConversation", channel: channelNum }));
    }
  };
  const startEdit = useCallback((message: SlackMessageView) => {
    const started = editingOf(message, directoryOf(desk.shown.get(), desk));
    setEditing(started);
    setDraft(started.draft);
  }, [desk]);
  const copyMessage = useCallback((message: SlackMessageView) => {
    copy(formatSlackText(message.text, mentionText(directoryOf(desk.shown.get(), desk))), "Copied message");
  }, [copy, desk]);
  const copyHandle = useCallback((handle: string) => { copy(handle, `Copied ${handle}`); }, [copy]);
  const openAlpha = useCallback(() => { openMessagingAlpha(runtime); }, [runtime]);
  const headerSubtitle = isThread
    ? `in ${title}`
    : open?.muted
      ? (openExtras?.topic ? `Muted \u00b7 ${openExtras.topic}` : "Muted")
      : openExtras?.topic;
  const threadTs = isThread ? desk.idOf("thread", screen.thread) : undefined;
  const threadStarter = isThread && threadTs !== undefined && !shown.replies.some((one) => one.ts === threadTs)
    ? shown.messages.find((one) => one.ts === threadTs)
    : undefined;
  const starterCallbacks: SlackRichCallbacks | undefined = threadStarter === undefined ? undefined : {
    resolveMention: (member, label) => mentionOf(directory[member], label, (user) => openProfile(user)),
    canOpenChannel,
    onOpenChannel: openChannelById,
    onOpenUrl: openExternalSlackUrl,
    onBlockActionNotice: notify,
    messagePermalink: messageExtrasOf(richMessages, threadStarter)?.permalink ?? fallbackPermalink(account, open?.id),
  };
  return (
    <div
      data-alpha-slack-conversation
      className={`flex h-full min-h-0 flex-col bg-background text-foreground ${launcherTop}`}
    >
      <ConversationHeader
        runtime={runtime}
        desk={desk}
        open={open}
        isThread={isThread}
        isChannel={isChannel}
        title={title}
        displayTitle={displayTitle}
        subtitle={headerSubtitle}
        dmAvatarSrc={dmAvatarSrc}
        closing={closing}
        onClearEditing={() => setEditing(undefined)}
        onOpenInfo={() => setInfoOpen(true)}
      />
      <Drafts
        runtime={runtime}
        drafts={shown.drafts}
        dismissed={dismissed}
        onDismiss={onDismiss}
        className="mx-auto max-h-[45%] w-full max-w-(--breakpoint-md) shrink-0 overflow-y-auto px-3 pt-2"
      />
      <div
        key={conversationKey}
        ref={bindScroll}
        role="region"
        aria-label={isThread ? `Thread in ${title}` : `${title} messages`}
        tabIndex={-1}
        data-alpha-chat-scroller=""
        data-away-from-bottom={awayFromBottom ? "true" : undefined}
        className="min-h-0 flex-1 overflow-y-auto overscroll-contain px-0 py-2"
      >
        <div className="mx-auto flex w-full max-w-(--breakpoint-md) flex-col pb-12">
          {shown.told?.kind === "not_sent" ? <Banner variant="destructive" className="mx-3 mb-2">Not sent</Banner> : null}
          {shown.told?.kind === "unconfirmed" ? <Banner variant="warn" className="mx-3 mb-2">Slack didn’t confirm the message. Check before sending again.</Banner> : null}
          {!isThread && shown.older !== undefined ? (
            <div className="mb-2 flex justify-center px-3">
              <Button variant="secondary" size="sm" onClick={() => run(runtime, (d) => d.loadOlder())}>Load older messages</Button>
            </div>
          ) : null}
          {threadStarter !== undefined && starterCallbacks !== undefined ? (
            <ThreadStarterCard
              starter={threadStarter}
              extras={messageExtrasOf(richMessages, threadStarter)}
              replyCount={messages.length}
              directory={directory}
              callbacks={starterCallbacks}
            />
          ) : null}
          {loading && messages.length === 0 ? (
            <div className="flex flex-col gap-2 px-3">
              <Skeleton className="h-14 w-full" />
              <Skeleton className="h-14 w-full" />
            </div>
          ) : messages.length === 0 ? (
            <EmptyState title={isThread ? "No replies yet" : "No messages yet"} icon={<MessageSquare />} />
          ) : (
            <Timeline
              runtime={runtime}
              desk={desk}
              screen={screen}
              account={account}
              openChannelId={open?.id}
              messages={messages}
              directory={directory}
              richMessages={richMessages}
              isThread={isThread}
              canOpenChannel={canOpenChannel}
              onOpenChannel={openChannelById}
              onCopy={copyMessage}
              onEdit={startEdit}
              onProfile={openProfile}
              onNotice={notify}
            />
          )}
          <div data-alpha-scroll-sentinel="" aria-hidden className="h-0 w-0 shrink-0" />
        </div>
        {messages.length > 0 ? <JumpToLatestButton onClick={jumpToBottom} onBlur={handleJumpBlur} /> : null}
      </div>
      <ChannelInfoSheet
        runtime={runtime}
        conversation={open}
        extras={openExtras}
        workspaceName={account?.teamName}
        peer={dmPeer}
        open={infoOpen}
        onOpenPeer={(user) => openProfile(user)}
        onClose={() => setInfoOpen(false)}
      />
      <Profile
        runtime={runtime}
        desk={desk}
        shown={shown}
        person={resolvedProfile}
        extras={profileExtras}
        openExtras={openExtras}
        onCopyHandle={copyHandle}
        onClose={() => setProfile(undefined)}
      />
      <SlackAttachSheet
        open={attachOpen}
        title={title}
        isThread={isThread}
        threadExcerpt={isThread && messages[0] !== undefined ? formatSlackText(messages[0].text, mentionText(directory)) : undefined}
        onUpload={(upload, caption) => runtime.runPromise(desk.uploadFile({
          base64: upload.base64,
          fileName: upload.fileName,
          mimeType: upload.mimeType,
          ...(caption === "" ? {} : { comment: caption }),
        }))}
        onClose={() => setAttachOpen(false)}
      />
      <CopyToast message={toast} />
      {!editing ? (
        <SlashCommandBar
          commands={shown.commands}
          draft={draft}
          onPick={(cmd) => setDraft(`${cmd.name} `)}
        />
      ) : null}
      <ChatComposer
        unified
        onSwapTarget={openAlpha}
        targetAvatar={{ name: title }}
        onAttach={!editing && desk.can({ type: "send" }) ? () => setAttachOpen(true) : undefined}
        attachLabel="Attach media"
        value={draft}
        placeholder={isThread ? "Reply..." : "Message"}
        label={isThread ? "Reply\u2026" : `Message ${title}`}
        context={editing ? { kind: "edit", excerpt: editing.original } : undefined}
        onCancelContext={editing ? () => { setEditing(undefined); setDraft(""); } : undefined}
        sending={screen.sending > 0}
        sendLabel={editing ? "Save edit" : "Send"}
        onValueChange={setDraft}
        onSend={sendable ? () => {
          const text = draft.trim();
          setDraft("");
          if (editing !== undefined) {
            const { ts } = editing;
            const edited = editedText(editing, text);
            setEditing(undefined);
            run(runtime, (d) => d.edit(ts, edited));
            return;
          }
          if (text.startsWith("/")) {
            const space = text.search(/\s/u);
            const rawCmd = (space === -1 ? text : text.slice(0, space)).toLowerCase();
            const matched = shown.commands.find((one) => one.name.toLowerCase() === rawCmd);
            if (matched !== undefined) {
              const args = space === -1 ? "" : text.slice(space + 1).trim();
              void runtime.runPromise(desk.runCommand(matched.name, args)).then((outcome) => {
                notify(outcome.outcome === "ok" ? outcome.result.message : outcome.reason);
              });
              return;
            }
          }
          run(runtime, (d) => d.write(text, false));
        } : undefined}
      />
    </div>
  );
}

function SlackAttachSheet({
  open,
  title,
  isThread,
  threadExcerpt,
  onUpload,
  onClose,
}: {
  open: boolean;
  title: string;
  isThread: boolean;
  threadExcerpt?: string | undefined;
  onUpload: (upload: PreparedSlackUpload, caption: string) => Promise<SlackUploadOutcome>;
  onClose: () => void;
}) {
  const [staged, setStaged] = useState<PreparedSlackUpload | undefined>(undefined);
  const [caption, setCaption] = useState("");
  const [sending, setSending] = useState(false);
  const [error, setError] = useState<string | undefined>(undefined);
  const photoInputRef = useRef<HTMLInputElement>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);

  const reset = () => {
    setStaged(undefined);
    setCaption("");
    setSending(false);
    setError(undefined);
  };

  const pickFile = async (event: ChangeEvent<HTMLInputElement>, kind: SlackAttachKind) => {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file) return;
    setError(undefined);
    const prepared = await prepareSlackMediaFile(file, kind);
    if (!prepared.ok) {
      setError(prepared.error);
      return;
    }
    setStaged(prepared.value);
  };

  const submit = async () => {
    if (staged === undefined || sending) return;
    setSending(true);
    setError(undefined);
    const result = await onUpload(staged, caption.trim());
    if (result.outcome === "uploaded") {
      reset();
      onClose();
      return;
    }
    setSending(false);
    setError(result.outcome === "unconfirmed"
      ? "Slack did not confirm uploading this attachment. Check the conversation before trying again."
      : result.reason);
  };

  return (
    <AttachMediaSheet
      open={open}
      onOpenChange={(next) => {
        if (!next) {
          reset();
          onClose();
        }
      }}
      title={isThread ? `Send in thread · ${title}` : `Send to ${title}`}
      closeLabel="Close attachments"
      sheetDataAttr="slack"
      context={isThread ? { label: `Replying in ${title} thread`, excerpt: threadExcerpt } : undefined}
      error={error}
      tiles={[
        { id: "photo", label: "Photo", icon: <Image aria-hidden className="size-5 text-primary" />, onSelect: () => photoInputRef.current?.click() },
        { id: "file", label: "File", icon: <FileText aria-hidden className="size-5 text-primary" />, onSelect: () => fileInputRef.current?.click() },
      ]}
      footerHint={<span>Max 4 MB per attachment</span>}
      staged={staged === undefined ? undefined : {
        fileName: staged.fileName,
        detail: `${formatSlackAttachmentSize(staged.size)} · ${staged.mimeType}`,
        previewSrc: staged.previewSrc,
        icon: <FileText aria-hidden className="size-5 text-primary" />,
        caption,
        onCaptionChange: setCaption,
        onClear: () => {
          setStaged(undefined);
          setError(undefined);
        },
        sending,
        submitLabel: staged.kind === "photo" ? "Send photo" : "Send file",
        onSubmit: () => void submit(),
      }}
    >
      <Input
        ref={photoInputRef}
        type="file"
        hidden
        aria-label="Choose photo"
        accept="image/jpeg,image/png,image/webp,image/gif"
        className="hidden"
        onChange={(event) => void pickFile(event, "photo")}
      />
      <Input
        ref={fileInputRef}
        type="file"
        hidden
        aria-label="Choose file"
        className="hidden"
        onChange={(event) => void pickFile(event, "file")}
      />
    </AttachMediaSheet>
  );
}

function WorkspacesSheet({
  runtime,
  desk,
  shown,
  activeAccountId,
  open,
  onOpenChange,
}: {
  runtime: SlackRuntime;
  desk: Desk;
  shown: SlackShown;
  activeAccountId: string | undefined;
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent
        title="Workspaces"
        closeLabel="Close workspaces"
        actions={(
          <Button
            variant="secondary"
            disabled={shown.joining || shown.signIn !== "available"}
            onClick={() => {
              onOpenChange(false);
              run(runtime, (d) => d.connect());
            }}
          >
            <Plus aria-hidden />
            Add workspace
          </Button>
        )}
      >
        <ListGroup>
          {shown.accounts.map((one) => {
            const workspace = desk.numberShown("workspace", one.accountId);
            const chooses: SlackScreenEvent | undefined = workspace === undefined ? undefined : { type: "chooseWorkspace", workspace };
            return (
              <ListRow
                key={one.accountId}
                title={one.teamName}
                detail={one.userName}
                selected={one.accountId === activeAccountId}
                onClick={() => {
                  onOpenChange(false);
                  if (chooses !== undefined && desk.can(chooses)) run(runtime, (d) => d.act(chooses));
                }}
              />
            );
          })}
        </ListGroup>
      </SheetContent>
    </Sheet>
  );
}

function Workspace({ runtime, desk, shown, dismissed, onDismiss, onBack }: {
  runtime: SlackRuntime;
  desk: Desk;
  shown: SlackShown;
  dismissed: ReadonlySet<string>;
  onDismiss: (id: string) => void;
  onBack?: (() => void) | undefined;
}) {
  const [switching, setSwitching] = useState(false);
  const [writing, setWriting] = useState(false);
  const [leaving, setLeaving] = useState<string | undefined>(undefined);
  const [draftQuery, setDraftQuery] = useState<{
    readonly text: string;
    readonly expected: string;
    readonly fromTicket: number;
    readonly fromQuery: string;
  }>(() => ({ text: shown.screen.query, expected: shown.screen.query, fromTicket: -1, fromQuery: shown.screen.query }));
  const { screen } = shown;
  const query = draftQuery.expected === screen.query || (draftQuery.fromTicket === screen.listTicket && draftQuery.fromQuery === screen.query)
    ? draftQuery.text
    : screen.query;
  const account = desk.accountShown();
  const teamLabel = account?.teamName ?? "Slack";
  const searching = screen.query !== "";
  const leavingAccount = shown.accounts.find((one) => one.accountId === leaving);
  const counts = sectionCounts(shown, account?.accountId);
  const directory = directoryOf(shown, desk);
  const richConversations = account === undefined ? undefined : shown.richConversations[account.accountId];
  const named = mentionText(directory);
  const { conversations } = shown;
  const nowMs = messagingClockNow(runtime, conversations.reduce((max, one) => Math.max(max, tsToMs(one.latestTs)), 0));
  const entries: ChatListEntry[] = conversations.map((conversation) => {
    const channel = desk.numberShown("channel", conversation.id);
    const extras = conversationExtrasOf(richConversations, conversation);
    const peerId = extras?.peer ?? ("peer" in conversation && typeof conversation.peer === "string" ? conversation.peer : undefined);
    const peer = peerId === undefined ? undefined : directoryUserOf(directory, peerId);
    return {
      id: conversation.id,
      title: formatSlackTitle(conversation),
      kind: kinds[conversation.kind],
      avatarSrc: extras?.peerImage ?? (peer === undefined ? undefined : pictureOf(peer)),
      density: "compact",
      time: conversation.latestTs ? listTimeOf(conversation.latestTs, nowMs) : undefined,
      preview: threadReplyPreview(conversation.threadReplies),
      muted: conversation.muted,
      unreadCount: conversation.unread,
      mentionCount: conversation.mentions,
      selectable: channel !== undefined && slackScreenEnabled(screen, { type: "openConversation", channel }),
    };
  });
  const channelEntries = entries.filter((entry) => entry.kind === "channel-public" || entry.kind === "channel-private");
  const directEntries = entries.filter((entry) => entry.kind === "direct" || entry.kind === "group");
  const groupedAll = screen.section === "SlackAllSection" && !searching && channelEntries.length > 0 && directEntries.length > 0;
  const openConversation = useCallback((id: string) => {
    const channel = desk.numberShown("channel", id);
    const opens: SlackScreenEvent | undefined = channel === undefined ? undefined : { type: "openConversation", channel };
    if (opens !== undefined && desk.can(opens)) run(runtime, (d) => d.act(opens));
  }, [runtime, desk]);
  return (
    <Screen
      as="div"
      title={teamLabel}
      leading={backButton(onBack)}
      titleControl={(
        <button
          type="button"
          onClick={() => setSwitching(true)}
          aria-label={`Switch workspace, ${teamLabel}`}
          className={cn(
            focusRing,
            "inline-flex min-h-11 min-w-0 flex-1 items-center gap-2 rounded-xl px-1.5 py-1 text-left transition-colors duration-fast ease-standard hover:bg-accent/60 active:bg-accent",
          )}
        >
          <Avatar size="sm" shape="rounded" name={teamLabel} aria-hidden className="bg-primary text-primary-foreground" />
          <span className="min-w-0 truncate text-lg font-semibold text-foreground">{teamLabel}</span>
          <ChevronDown aria-hidden className="size-4 shrink-0 text-muted-foreground" />
        </button>
      )}
      className={cn("bg-background", launcherTop)}
      data-alpha-slack-list
      actions={(
        <div className="flex shrink-0 items-center">
          <Button variant="ghost" size="icon" aria-label="New message" disabled={account === undefined} onClick={() => setWriting(true)}>
            <SquarePen aria-hidden />
          </Button>
          <Menu>
            <MenuTrigger asChild>
              <Button variant="ghost" size="icon" aria-label="Slack options"><Ellipsis aria-hidden /></Button>
            </MenuTrigger>
            <MenuContent sideOffset={8}>
              <MenuItem disabled={account === undefined} onSelect={() => setWriting(true)}><SquarePen aria-hidden /><span>New message</span></MenuItem>
              <MenuItem onSelect={() => setSwitching(true)}><Hash aria-hidden /><span>Workspaces</span></MenuItem>
              <MenuItem disabled={shown.joining || shown.signIn !== "available"} onSelect={() => run(runtime, (d) => d.connect())}><Plus aria-hidden /><span>Add workspace</span></MenuItem>
              {account ? (
                <MenuItem destructive onSelect={() => setLeaving(account.accountId)}><LogOut aria-hidden /><span>Sign out {account.teamName}</span></MenuItem>
              ) : null}
            </MenuContent>
          </Menu>
        </div>
      )}
    >
      {shown.trouble ? <Banner variant="destructive">{shown.trouble}</Banner> : null}
      <Drafts runtime={runtime} drafts={shown.drafts} dismissed={dismissed} onDismiss={onDismiss} />
      <SearchField
        aria-label="Search Slack"
        placeholder="Search"
        clearLabel="Clear search"
        value={query}
        onValueChange={(next) => {
          setDraftQuery({ text: next, expected: next.trim(), fromTicket: screen.listTicket, fromQuery: screen.query });
          const event: SlackScreenEvent = { type: "search", query: next.trim() };
          if (desk.can(event)) run(runtime, (d) => d.act(event));
        }}
      />
      <Tabs
        value={screen.section}
        onValueChange={(next) => {
          const tab = SECTION_TABS.find((one) => one.value === next);
          if (tab === undefined) return;
          const event: SlackScreenEvent = { type: "chooseSection", section: tab.value };
          setDraftQuery({ text: "", expected: "", fromTicket: -1, fromQuery: "" });
          if (desk.can(event)) run(runtime, (d) => d.act(event));
        }}
      >
        <TabsList aria-label="Slack sections" className="max-w-full flex-nowrap overflow-x-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
          {SECTION_TABS.map((tab) => {
            const showCount = tab.counted && counts[tab.value] > 0;
            return (
              <TabsTrigger
                key={tab.value}
                value={tab.value}
                className="flex-none shrink-0 px-2.5 whitespace-nowrap"
                onClick={(event) => {
                  event.currentTarget.scrollIntoView?.({ block: "nearest", inline: "nearest" });
                }}
              >
                {tab.label}
                {showCount ? <span className="ml-1 tabular-nums opacity-75">{counts[tab.value]}</span> : null}
              </TabsTrigger>
            );
          })}
        </TabsList>
      </Tabs>
      {screen.listing && shown.conversations.length === 0 ? (
        <div className="flex flex-col gap-2">
          <Skeleton className="h-12 w-full" />
          <Skeleton className="h-12 w-full" />
        </div>
      ) : shown.conversations.length === 0 && !searching ? (
        <EmptyState title="No conversations" icon={<Hash />} />
      ) : shown.conversations.length === 0 && searching && shown.matches.length === 0 ? (
        <EmptyState title="No results" icon={<Hash />} />
      ) : (
        <div className="flex flex-col gap-2">
          {groupedAll ? (
            <div role="region" aria-label="Slack conversations" className="flex flex-col gap-3">
              <div className="flex flex-col gap-0.5">
                <h2 className="px-3 text-xs font-semibold tracking-caps text-muted-foreground uppercase">Channels</h2>
                <ChatList aria-label="Channels" entries={channelEntries} onSelect={openConversation} />
              </div>
              <div className="flex flex-col gap-0.5">
                <h2 className="px-3 text-xs font-semibold tracking-caps text-muted-foreground uppercase">Direct messages</h2>
                <ChatList aria-label="Direct messages" entries={directEntries} onSelect={openConversation} />
              </div>
            </div>
          ) : (
            <ChatList aria-label="Slack conversations" entries={entries} onSelect={openConversation} />
          )}
          {shown.more !== undefined && !screen.listing ? (
            <div className="flex justify-center pt-2">
              <Button variant="secondary" onClick={() => run(runtime, (d) => d.loadMore())}>Load more</Button>
            </div>
          ) : null}
        </div>
      )}
      {searching && shown.matches.length > 0 ? (
        <ListGroup aria-label="Messages">
          {shown.matches.map((match) => {
            const channel = desk.numberShown("channel", match.channel);
            const opens: SlackScreenEvent | undefined = channel === undefined ? undefined : { type: "openConversation", channel };
            const channelLabel = formatSlackSearchChannel(match.channel, match.channelName, shown.conversations);
            const rowTitle = channelLabel === ""
              ? match.userName
              : channelLabel === match.userName
                ? channelLabel
                : `${channelLabel} · ${match.userName}`;
            return (
              <ListRow
                key={`${match.channel}:${match.ts}`}
                title={rowTitle}
                detail={formatSlackText(match.text, named)}
                trailing={listTimeOf(match.ts, nowMs)}
                onClick={opens !== undefined && desk.can(opens) ? () => run(runtime, (d) => d.act(opens)) : undefined}
              />
            );
          })}
        </ListGroup>
      ) : null}
      <WorkspacesSheet
        runtime={runtime}
        desk={desk}
        shown={shown}
        activeAccountId={account?.accountId}
        open={switching}
        onOpenChange={setSwitching}
      />
      <NewMessage runtime={runtime} shown={shown} open={writing} onClose={() => setWriting(false)} />
      <ConfirmDialog
        open={leavingAccount !== undefined}
        title={leavingAccount ? `Sign out of ${leavingAccount.teamName}?` : "Sign out?"}
        confirmLabel="Sign out"
        destructive
        onConfirm={() => {
          const id = leaving;
          setLeaving(undefined);
          if (id !== undefined) run(runtime, (d) => d.signOut(id));
        }}
        onCancel={() => setLeaving(undefined)}
      />
    </Screen>
  );
}

/**
 * Slack on the phone: the owner's workspaces as the agent holds them, read through eliza's Slack client and screen
 * machine. Each control is offered only when that machine allows its event.
 */
export function SlackScreen({ runtime, onBack }: SlackScreenProps) {
  const { desk, shown } = useDesk(runtime);
  const [dismissed, setDismissed] = useState<ReadonlySet<string>>(() => new Set());
  const dismissDraft = useCallback((id: string) => {
    setDismissed((current) => (current.has(id) ? current : new Set(current).add(id)));
  }, []);
  if (shown.signIn === "unknown" && shown.accounts.length === 0) {
    return (
      <Screen as="div" title="Slack" leading={backButton(onBack)} className={launcherTop}>
        <div className="flex justify-center py-8"><Spinner label="Loading Slack" /></div>
      </Screen>
    );
  }
  if (shown.accounts.length === 0 || shown.joining) return <Connect runtime={runtime} shown={shown} onBack={onBack} />;
  if (shown.screen.channel > 0) {
    return (
      <Conversation
        key={`${shown.screen.workspace}:${shown.screen.channel}:${shown.screen.thread}`}
        runtime={runtime}
        desk={desk}
        shown={shown}
        dismissed={dismissed}
        onDismiss={dismissDraft}
      />
    );
  }
  return <Workspace key={shown.screen.workspace} runtime={runtime} desk={desk} shown={shown} dismissed={dismissed} onDismiss={dismissDraft} onBack={onBack} />;
}

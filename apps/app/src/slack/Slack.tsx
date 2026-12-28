// spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/slack/index.md, "Story: Search my Slack workspace"; spec/app/slack/index.md, "Story: Know who a message mentions"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Sign in to Slack through my agent"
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
  type MessageBodyPart,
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
  type SlackConversationView, type SlackDraftView, type SlackMessageView, type SlackScreen, type SlackScreenEvent, type SlackSection, type SlackUserView,
} from "@elizaos/plugin-slack-client";
import { Effect, type Fiber, type ManagedRuntime } from "effect";
import { Bell, BellOff, ChevronDown, Copy, Ellipsis, FileText, Hash, Image, Info, Lock, LogOut, MessageSquare, Plus, SquarePen, Users } from "lucide-react";
import { type ChangeEvent, memo, use, useCallback, useMemo, useRef, useState } from "react";
import { slackMentionOpensProfile, slackMentionReads, slackPinsToBottom } from "../../gen/app__slack.ts";
import { bindScreenControlVisit, bindScreenFill, claimScreenPress, screenControlVisit } from "../assistant/screen-dom.ts";
import { suiteScreenDestination, suiteScreenMenu, useChatSheet } from "../assistant/suite-web-screen.ts";
import { useAttachmentTask } from "../messaging/attachments.ts";
import { BackButton, CopyToast, backButton, hasMessagingListVisit, messagingClockNow, openMessagingAlpha, useCopyToast, useMessagingListVisit } from "../messaging/back.tsx";
import { JumpToLatestButton, useChatScroll } from "../messaging/timeline.tsx";
import { useStore } from "../runtime/ui.tsx";
import { launcherTop } from "../shell/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { SlackDesk, type SlackPerson, type SlackRetry, type SlackSearchRead, type SlackShown, type SlackUploadOutcome, sectionCounts } from "./desk.vibe";
import {
  formatSlackSearchChannel,
  formatSlackStatusEmoji,
  formatSlackText,
  formatSlackTitle,
  slackMentionLabel,
  slackSender,
  parseSlackSlashCommand,
  type SlackMentionText,
  slackMessageSummary,
  slackMrkdwnParts,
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
import { SlackCommandTray, SlackRichContent, hasSlackRichContent } from "./RichMessage.tsx";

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
  return user.image !== undefined && user.image !== "" ? user.image : undefined;
}

function conversationPeerImage(conversation: SlackConversationView | undefined, peer: SlackUserView | undefined): string | undefined {
  if (conversation?.peerImage !== undefined && conversation.peerImage !== "") return conversation.peerImage;
  return peer === undefined ? undefined : pictureOf(peer);
}

function directoryUserOf(directory: Directory, member: string): SlackUserView | undefined {
  const person = directory[member];
  return person?.kind === "found" ? person.user : undefined;
}

// spec/app/slack/index.md, "A mention reads as the person the workspace's directory names, as the label Slack gave it until then, and never as their member id; only a person the directory found opens a profile"
function mentionOf(directory: Directory, member: string, label: string | undefined, open: (user: SlackUserView) => void): MessageMention {
  const person = directory[member];
  const labelled = slackMentionLabel(member, label?.replace(/^@+/u, ""));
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
  return (member, label) => mentionOf(directory, member, label, () => undefined).name;
}

/** A message's body: Slack mrkdwn and directory-resolved mentions as pure React nodes, or plain text when unformatted. */
function bodyOf(text: string, directory: Directory, open: (user: SlackUserView) => void): string | readonly MessageBodyPart[] {
  return slackMrkdwnParts(text, (member, label) => mentionOf(directory, member, label, open));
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
function directWith(open: SlackConversationView | undefined, user: string): string | undefined {
  return open !== undefined && open.peer === user ? open.id : undefined;
}

function trimmedText(value: string | undefined): string | undefined {
  const cleaned = value?.trim();
  return cleaned === undefined || cleaned === "" ? undefined : cleaned;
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
  onCopyHandle,
  onClose,
}: {
  runtime: SlackRuntime;
  desk: Desk;
  shown: SlackShown;
  person: SlackUserView | undefined;
  onCopyHandle: (handle: string) => void;
  onClose: () => void;
}) {
  const theirs = person === undefined ? undefined : directWith(shown.open, person.id);
  const channel = theirs === undefined ? undefined : desk.numberShown("channel", theirs);
  const messages = theirs === undefined || (channel !== undefined && desk.can({ type: "openConversation", channel }));
  const handle = person === undefined || person.name === "" ? undefined : `@${person.name}`;
  const roleTitle = person === undefined ? undefined : trimmedText(person.title);
  const statusEmoji = person === undefined ? undefined : formatSlackStatusEmoji(person.statusEmoji);
  const statusText = person === undefined ? undefined : trimmedText(person.statusText);
  const statusLine = [statusEmoji, statusText].filter(Boolean).join(" ");
  return (
    <Sheet open={person !== undefined} onOpenChange={(next) => { if (!next) onClose(); }}>
      <SheetContent title={person === undefined ? "Profile" : personName(person)} closeLabel="Close profile" className="bottom-0">
        {person === undefined ? null : (
          <div className="flex flex-col items-center gap-3 pb-2 text-center">
            <Avatar size="lg" shape="rounded" name={personName(person)} src={pictureOf(person)} />
            <div className="flex flex-col items-center gap-1">
              <div className="flex flex-wrap items-center justify-center gap-1.5">
                {handle ? <p className="text-sm font-medium text-primary">{handle}</p> : null}
                {person.isBot ? <span className="rounded-full bg-secondary px-2 py-0.5 text-xs font-medium text-muted-foreground">Bot</span> : null}
              </div>
              {roleTitle ? <p className="text-sm text-foreground">{roleTitle}</p> : null}
              {statusLine !== "" ? <p className="text-xs text-muted-foreground">{statusLine}</p> : null}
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
  workspaceName,
  peer,
  open,
  thinClose,
  onOpenPeer,
  onClose,
}: {
  runtime: SlackRuntime;
  conversation: SlackConversationView | undefined;
  workspaceName: string | undefined;
  peer: SlackUserView | undefined;
  open: boolean;
  thinClose: ReturnType<typeof useChatSheet>["close"];
  onOpenPeer: (user: SlackUserView) => void;
  onClose: () => void;
}) {
  const title = formatSlackTitle(conversation);
  const isChannel = conversation?.kind === "channel" || conversation?.kind === "private";
  const displayTitle = isChannel && title.startsWith("#") ? title.slice(1) : title;
  const topic = trimmedText(conversation?.topic);
  const purpose = trimmedText(conversation?.purpose);
  const members = conversation?.memberCount !== undefined && conversation.memberCount > 0 ? conversation.memberCount : undefined;
  const subtitleParts = conversation === undefined ? [] : [
    conversationKindLabel(conversation.kind),
    workspaceName,
    conversation.muted ? "Muted" : undefined,
  ].filter(Boolean);
  return (
    <Sheet open={open && conversation !== undefined} onOpenChange={(next) => { if (!next) onClose(); }}>
      <SheetContent title={displayTitle || "Channel info"} closeLabel="Close channel info" className="bottom-0"
        data-alpha-suite-layer={thinClose?.layer} closeButtonProps={thinClose?.button}>
        {conversation === undefined ? null : (
          <div className="flex flex-col gap-4 pb-2" onClickCapture={thinClose?.takeOver} data-screen-withheld={thinClose ? "" : undefined}>
            <div className="flex flex-col items-center gap-2 text-center">
              {isChannel ? (
                <span aria-hidden className="flex size-14 items-center justify-center rounded-xl bg-secondary text-muted-foreground">
                  {conversation.kind === "private" ? <Lock className="size-6" /> : <Hash className="size-6" />}
                </span>
              ) : (
                <Avatar size="lg" shape="rounded" name={displayTitle} src={conversationPeerImage(conversation, peer)} />
              )}
              <div className="flex flex-col items-center gap-0.5">
                {subtitleParts.length > 0 ? <p className="text-xs text-muted-foreground">{subtitleParts.join(" · ")}</p> : null}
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

function awaitingReview(draft: SlackDraftView, dismissed: ReadonlySet<string>): boolean {
  return !dismissed.has(draft.id)
    && (draft.phase === "open" || draft.phase === "posting" || draft.phase === "unconfirmed" || draft.phase === "not_sent");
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
  const waitingDrafts = drafts.filter((draft) => awaitingReview(draft, dismissed));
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

type PersonSearch = { readonly visit: string | undefined; readonly query: string; readonly revision: number };

function NewMessage({ runtime, shown, draft, currentList, onChange, onClose }: {
  runtime: SlackRuntime;
  shown: SlackShown;
  draft: PersonSearch | undefined;
  currentList: (() => Element | undefined) | undefined;
  onChange: (draft: PersonSearch) => void;
  onClose: () => void;
}) {
  const query = draft?.query ?? "";
  const standalone = use(StandaloneView) === "Slack";
  const thin = standalone && currentList !== undefined;
  const launcherDraft = !standalone && currentList && draft ? draft : false;
  const bindLauncher = (element: HTMLElement | null) => element ? bindScreenControlVisit(element, launcherDraft) : undefined;
  const edit = (current: PersonSearch, next: string) => ({ ...current, query: next, revision: current.revision + 1 });
  const change = (next: PersonSearch) => {
    onChange(next);
    run(runtime, (desk) => desk.findPeople(next.query));
  };
  const close = () => {
    run(runtime, (desk) => desk.findPeople(""));
    onClose();
  };
  const currentFinder = (element: HTMLElement) => {
    const list = currentList?.();
    const sheet = element.closest("[data-alpha-slack-new-message]");
    if (!list || !sheet?.isConnected || sheet.getAttribute("data-state") !== "open"
      || sheet.getAttribute("data-alpha-draft-revision") !== String(draft?.revision)
      || sheet.querySelector<HTMLInputElement>("input[type='search']")?.value !== query) return undefined;
    return { list, sheet };
  };
  const bindPerson = (input: HTMLInputElement | null) => {
    if (!input || !draft) return undefined;
    const unbind = bindScreenControlVisit(input, draft);
    const unfill = bindScreenFill(input, (next) => {
      const held = currentFinder(input);
      if (!held || input.value !== query || next.length > 4_000) return undefined;
      const nextVisit = edit(draft, next);
      return {
        nextVisit,
        apply: () => change(nextVisit),
        confirmed: () => currentList?.() === held.list && held.sheet.contains(input) && input.value === next
          && screenControlVisit(input) === nextVisit && held.sheet.getAttribute("data-alpha-draft-revision") === String(nextVisit.revision),
      };
    });
    return () => { unfill(); unbind(); };
  };
  const bindClose = (button: HTMLButtonElement | null) => {
    if (!button || !draft) return undefined;
    return suiteScreenDestination(button, () => {
      const held = currentFinder(button);
      if (!held) return undefined;
      return (anchor) => anchor === held.list && currentList?.() === anchor && !held.sheet.isConnected;
    }, draft);
  };
  return (
    <Sheet open={draft !== undefined} onOpenChange={(next) => { if (!next) close(); }}>
      <SheetContent
        title="New message" closeLabel="Close new message" className={launcherDraft ? undefined : "bottom-0"}
        withAskAlpha={!!launcherDraft}
        data-alpha-slack-new-message=""
        data-alpha-suite-layer={thin ? "slack-new-dm" : undefined}
        data-alpha-draft-revision={currentList ? draft?.revision : undefined}
        closeButtonProps={thin ? { ref: bindClose, "data-alpha-suite-control": "slack-sections" } : {
          ref: bindLauncher, "data-screen-press-receipt": "",
          onClick: (event) => {
            const button = event.currentTarget;
            claimScreenPress(button, () => {
              const held = currentFinder(button);
              if (!held) {
                event.preventDefault();
                return Promise.resolve(false as const);
              }
              return Promise.resolve({ destination: "same-view" as const, confirmed: () => !held.sheet.isConnected && currentList?.() === held.list
                && !button.ownerDocument.querySelector("[data-alpha-slack-new-message]") });
            });
          },
        }}
      >
        <SearchField
          aria-label="Find a person"
          placeholder="Name"
          clearLabel="Clear search"
          value={query}
          ref={thin || launcherDraft ? bindPerson : bindLauncher}
          clearButtonProps={{ ref: bindLauncher }}
          data-alpha-suite-control={thin ? "" : undefined}
          data-screen-value-withheld=""
          onValueChange={(next) => { if (draft) change(edit(draft, next)); }}
        />
        <div className="contents" data-alpha-slack-people="" data-screen-withheld="">
          {query.trim() === "" || shown.people.length === 0 ? (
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
                    onClose();
                    run(runtime, (desk) => desk.openDirect(person.id));
                  }}
                />
              ))}
            </ListGroup>
          )}
        </div>
      </SheetContent>
    </Sheet>
  );
}

function canGroupSlack(a: SlackMessageView | undefined, b: SlackMessageView | undefined, dateA: string, dateB: string): boolean {
  if (a === undefined || b === undefined) return false;
  if (a.user !== b.user || dateA !== dateB) return false;
  return Math.abs(Number(b.ts) - Number(a.ts)) <= GROUP_WINDOW_SECONDS;
}

/** A conversation's or thread's messages, as the screen machine's `screen` allows acting on them; typing in the composer draws none of it again. */
const Timeline = memo(function Timeline({ runtime, desk, screen, messages, directory, isThread, onCopy, onEdit, onProfile, onNotice }: {
  runtime: SlackRuntime; desk: Desk; screen: SlackScreen; messages: readonly SlackMessageView[]; directory: Directory; isThread: boolean;
  onCopy: (message: SlackMessageView) => void; onEdit: (message: SlackMessageView) => void; onProfile: (user: SlackUserView) => void; onNotice: (text: string) => void;
}) {
  const [removing, setRemoving] = useState<string | undefined>(undefined);
  const ordered = oldestFirst(messages);
  const nowMs = messagingClockNow(runtime, ordered.reduce((max, one) => Math.max(max, tsToMs(one.ts)), 0));
  const dateLabels = ordered.map((one) => formatDateDivider(tsToMs(one.ts), nowMs));
  const named = mentionText(directory);
  const resolveMention = useCallback(
    (member: string, label: string | undefined) => mentionOf(directory, member, label, onProfile),
    [directory, onProfile],
  );
  const rows = ordered.flatMap((message, index): ChatTimelineMessage[] => {
    const thread = desk.numberShown("thread", message.ts);
    if (thread === undefined) return [];
    const dateLabel = dateLabels[index] ?? "";
    const previous = index > 0 ? ordered[index - 1] : undefined;
    const next = index + 1 < ordered.length ? ordered[index + 1] : undefined;
    const prevDate = index > 0 ? (dateLabels[index - 1] ?? "") : "";
    const nextDate = index + 1 < ordered.length ? (dateLabels[index + 1] ?? "") : "";
    const author = directoryUserOf(directory, message.user);
    const opens = !isThread && slackScreenEnabled(screen, { type: "openThread", thread });
    const rich = hasSlackRichContent(message);
    const summary = slackMessageSummary(message, named);
    return [{
      id: thread,
      sender: slackSender(message),
      avatarSrc: message.userImage && message.userImage !== "" ? message.userImage : author === undefined ? undefined : pictureOf(author),
      grouped: !isThread && canGroupSlack(previous, message, prevDate, dateLabel),
      groupedAfter: !isThread && canGroupSlack(message, next, dateLabel, nextDate),
      dateLabel: dateLabel || undefined,
      own: message.own,
      time: timeOf(message.ts),
      body: rich ? "" : bodyOf(message.text, directory, onProfile),
      media: rich ? <SlackRichContent message={message} resolveMention={resolveMention} onNotice={onNotice} /> : undefined,
      excerpt: summary,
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
      canOpenSender: author !== undefined,
      canReply: opens,
      canCopy: summary !== "",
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
    if (message !== undefined && slackMessageSummary(message, named) !== "") onCopy(message);
  }, [messageOf, named, onCopy]);
  const react = useCallback((thread: number, picked: string) => {
    const message = messageOf(thread);
    if (message === undefined) return;
    const named = message.reactions.find((reaction) => reaction.name === picked);
    const name = named?.name ?? slackReactionCode(picked);
    const existing = named ?? message.reactions.find((reaction) => reaction.name === name)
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
    if (author !== undefined) onProfile(author);
  }, [directory, messageOf, onProfile]);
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

function slackListVisit({ screen, joining, trouble }: SlackShown, account: ReturnType<Desk["accountShown"]>): string | undefined {
  return account !== undefined && !joining && trouble === undefined && screen.workspace !== 0
    && screen.query === "" && !screen.listing && screen.listTicket !== 0
    ? JSON.stringify([account.accountId, account.teamId, account.userId, screen.workspace, screen.section, screen.listTicket])
    : undefined;
}

function useSlackConversationControls({ runtime, desk, shown, closing, thinList, offersBack, offersThreadBack, dismissed, onClearEdit }: {
  runtime: SlackRuntime;
  desk: Desk;
  shown: SlackShown;
  closing: SlackScreenEvent;
  thinList?: string;
  offersBack: boolean;
  offersThreadBack: boolean;
  dismissed: ReadonlySet<string>;
  onClearEdit: () => void;
}) {
  const draftFieldRef = useRef<HTMLTextAreaElement>(null);
  const { screen, open } = shown;
  const sameConversation = (current: SlackShown) => slackListVisit(current, desk.accountShown()) === thinList
    && current.open?.id === open?.id && current.screen.channel === screen.channel
    && current.screen.historyTicket === screen.historyTicket && !current.screen.historyLoading;
  const sameThread = (current: SlackShown) => sameConversation(current) && current.screen.thread === screen.thread
    && current.screen.repliesTicket === screen.repliesTicket && !current.screen.repliesLoading && current.screen.sending === 0
    && !current.drafts.some((draft) => awaitingReview(draft, dismissed));
  const conversationVisit = JSON.stringify([thinList, screen.channel, screen.historyTicket]);
  const available = (current: SlackShown) => desk.can(closing) && sameConversation(current) && current.screen.thread === 0
    && current.screen.sending === 0 && !current.drafts.some((draft) => awaitingReview(draft, dismissed));
  const currentConversation = (button: HTMLButtonElement) => {
    const source = button.closest("[data-alpha-slack-conversation]");
    const field = draftFieldRef.current;
    return source && field && source.contains(field) && field.value === "" && available(desk.shown.get()) ? source : undefined;
  };
  const eligible = offersBack && screen.sending === 0 && !shown.commandSending;
  const currentComposer = () => {
    const latest = desk.shown.get();
    return available(latest) && !latest.commandSending && desk.can({ type: "send" });
  };
  const visit = eligible ? conversationVisit : undefined;
  const attachments = useChatSheet("slack-attachments", visit, currentComposer);
  const info = useChatSheet("slack-info", visit, currentComposer);
  const options = eligible && !attachments.open && !info.open ? suiteScreenMenu({
    layer: "slack-conversation-options",
    source: conversationVisit,
    current: (button) => currentConversation(button) !== undefined && !desk.shown.get().commandSending,
  }) : undefined;
  const bindBack = (button: HTMLButtonElement | null) => {
    if (button === null || thinList === undefined) return;
    return suiteScreenDestination(button, () => {
      const source = currentConversation(button);
      const parent = source?.closest("[data-alpha-view='Slack']");
      if (!source || !parent) return undefined;
      return (anchor) => {
        const restored = desk.shown.get();
        return anchor.closest("[data-alpha-view='Slack']") === parent && !source.isConnected
          && hasMessagingListVisit(anchor.closest("[data-alpha-slack-list]"), thinList)
          && restored.screen.channel === 0 && slackListVisit(restored, desk.accountShown()) === thinList;
      };
    }, conversationVisit);
  };
  const bindThreadBack = (button: HTMLButtonElement | null) => {
    if (button === null || !offersThreadBack) return;
    return suiteScreenDestination(button, () => {
      const source = button.closest("[data-alpha-slack-conversation]");
      const parent = source?.closest("[data-alpha-view='Slack']");
      const field = draftFieldRef.current;
      if (!source || !parent || !field || !source.contains(field) || field.value !== "" || !desk.can(closing)
        || !sameThread(desk.shown.get())) return undefined;
      return (anchor) => {
        const restored = desk.shown.get();
        return anchor.closest("[data-alpha-view='Slack']") === parent && !source.isConnected
          && anchor.querySelector("textarea[data-alpha-suite-control]") !== null
          && restored.screen.thread === 0 && sameConversation(restored);
      };
    }, JSON.stringify([thinList, screen.channel, screen.historyTicket, screen.thread, screen.repliesTicket]));
  };
  const close = () => {
    const field = draftFieldRef.current;
    const text = field?.value;
    const stillOpen = () => field === draftFieldRef.current && field?.value === text
      && (!offersThreadBack || sameThread(desk.shown.get()))
      && (!offersBack || (slackListVisit(desk.shown.get(), desk.accountShown()) === thinList
        && field?.closest("[data-alpha-slack-conversation]")?.querySelector("[data-alpha-suite-control='slack-sections']") != null));
    onClearEdit();
    run(runtime, (d) => d.act(closing, stillOpen));
  };
  return { draftFieldRef, bindBack, bindThreadBack, close, options, attachments, info };
}

function useSlackTimelineScroll(runtime: SlackRuntime, conversationKey: string) {
  const { awayFromBottom, bindScroll, jumpToBottom, handleJumpBlur } = useChatScroll(runtime, conversationKey);
  const scrollerRef = useRef<HTMLDivElement | null>(null);
  const pinToBottomRef = useRef(true);
  const sendScrollPendingRef = useRef(false);
  const settleScrollFiberRef = useRef<Fiber.Fiber<void, unknown> | undefined>(undefined);
  const scrollToBottomNow = useCallback((el?: HTMLDivElement | null) => {
    const target = el ?? scrollerRef.current;
    if (!target) return;
    target.scrollTop = target.scrollHeight;
    settleScrollFiberRef.current?.interruptUnsafe();
    settleScrollFiberRef.current = runtime.runFork(
      Effect.andThen(
        Effect.sleep("16 millis"),
        Effect.sync(() => {
          settleScrollFiberRef.current = undefined;
          if (!target.isConnected) return;
          if (slackPinsToBottom(pinToBottomRef.current, sendScrollPendingRef.current)) {
            target.scrollTop = target.scrollHeight;
            sendScrollPendingRef.current = false;
          }
        }),
      ),
    );
  }, [runtime]);
  const bindSlackScroll = useCallback((element: HTMLDivElement | null) => {
    scrollerRef.current = element;
    const unbindBase = bindScroll(element);
    if (!element) return unbindBase;
    pinToBottomRef.current = true;
    sendScrollPendingRef.current = false;
    element.scrollTop = element.scrollHeight;
    const onScroll = () => {
      if (sendScrollPendingRef.current) return;
      pinToBottomRef.current = element.scrollHeight - element.scrollTop - element.clientHeight <= 48;
    };
    element.addEventListener("scroll", onScroll, { passive: true });
    const keepPinned = () => {
      if (slackPinsToBottom(pinToBottomRef.current, sendScrollPendingRef.current)) {
        scrollToBottomNow(element);
      }
    };
    let resize: ResizeObserver | undefined;
    if (typeof ResizeObserver === "function") {
      resize = new ResizeObserver(keepPinned);
      resize.observe(element);
      if (element.firstElementChild) resize.observe(element.firstElementChild);
    }
    let mutation: MutationObserver | undefined;
    if (typeof MutationObserver === "function") {
      mutation = new MutationObserver(keepPinned);
      mutation.observe(element, { childList: true, subtree: true });
    }
    return () => {
      element.removeEventListener("scroll", onScroll);
      mutation?.disconnect();
      resize?.disconnect();
      settleScrollFiberRef.current?.interruptUnsafe();
      settleScrollFiberRef.current = undefined;
      scrollerRef.current = null;
      unbindBase?.();
    };
  }, [bindScroll, scrollToBottomNow]);
  const requestScrollToBottom = useCallback(() => {
    pinToBottomRef.current = true;
    sendScrollPendingRef.current = true;
    scrollToBottomNow();
  }, [scrollToBottomNow]);
  const onFocusField = useCallback(() => {
    if (pinToBottomRef.current) scrollToBottomNow();
  }, [scrollToBottomNow]);
  const onJumpToLatest = useCallback(() => {
    pinToBottomRef.current = true;
    jumpToBottom();
  }, [jumpToBottom]);
  return { awayFromBottom, bindSlackScroll, onJumpToLatest, handleJumpBlur, requestScrollToBottom, onFocusField };
}

function Conversation({ runtime, desk, shown, dismissed, onDismiss, thinList }: {
  runtime: SlackRuntime;
  desk: Desk;
  shown: SlackShown;
  dismissed: ReadonlySet<string>;
  onDismiss: (id: string) => void;
  thinList?: string;
}) {
  const [draft, setDraft] = useState("");
  const [editing, setEditing] = useState<Editing | undefined>(undefined);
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
  const canClose = desk.can(closing);
  const canSend = desk.can({ type: "send" });
  const sendable = draft.trim() !== "" && !shown.commandSending && (editing !== undefined || canSend);
  const [profile, setProfile] = useState<SlackUserView | undefined>(undefined);
  const ordinaryComposer = account !== undefined && open !== undefined && editing === undefined
    && profile === undefined && canSend
    && !shown.drafts.some((draft) => awaitingReview(draft, dismissed));
  const thinDraft = ordinaryComposer && !isThread;
  const offersBack = thinList !== undefined && thinDraft && draft === "" && canClose && !screen.historyLoading
    && shown.conversations.some(({ id }) => id === open?.id);
  const offersThreadBack = thinList !== undefined && ordinaryComposer && isThread && draft === "" && canClose
    && !screen.historyLoading && !screen.repliesLoading && screen.repliesTicket !== 0 && screen.sending === 0;
  const { draftFieldRef, bindBack, bindThreadBack, close, options, attachments, info } = useSlackConversationControls({
    runtime, desk, shown, closing, thinList, offersBack, offersThreadBack, dismissed, onClearEdit: () => setEditing(undefined),
  });
  const covered = attachments.open || info.open;
  const directory = directoryOf(shown, desk);
  const dmPeer = open?.peer !== undefined ? directoryUserOf(directory, open.peer) : undefined;
  const conversationKey = `${open?.id ?? ""}:${screen.thread}`;
  const { awayFromBottom, bindSlackScroll, onJumpToLatest, handleJumpBlur, requestScrollToBottom, onFocusField } = useSlackTimelineScroll(runtime, conversationKey);
  const startEdit = (message: SlackMessageView) => {
    const started = editingOf(message, directoryOf(desk.shown.get(), desk));
    setEditing(started);
    setDraft(started.draft);
    run(runtime, (d) => d.clearCommandFeedback());
  };
  const copyMessage = useCallback((message: SlackMessageView) => {
    copy(slackMessageSummary(message, mentionText(directoryOf(desk.shown.get(), desk))), "Copied message");
  }, [copy, desk]);
  const copyHandle = useCallback((handle: string) => { copy(handle, `Copied ${handle}`); }, [copy]);
  const openAlpha = useCallback(() => { openMessagingAlpha(runtime); }, [runtime]);
  const channelTopic = trimmedText(open?.topic);
  const headerSubtitle = isThread ? `in ${title}` : open?.muted ? "Muted" : channelTopic;
  const headerVisual = isThread ? (
    <span aria-hidden className="flex size-8 shrink-0 items-center justify-center rounded-md bg-secondary text-muted-foreground">
      <MessageSquare className="size-4" />
    </span>
  ) : isChannel ? (
    <span aria-hidden className="flex size-8 shrink-0 items-center justify-center rounded-md bg-secondary text-muted-foreground">
      {open?.kind === "private" ? <Lock className="size-4" /> : <Hash className="size-4" />}
    </span>
  ) : (
    <Avatar size="sm" shape="rounded" name={title} src={conversationPeerImage(open, dmPeer)} aria-hidden />
  );
  const headerText = (
    <span className="flex min-w-0 flex-1 flex-col">
      <span className="truncate text-base leading-snug font-semibold text-foreground">
        {isThread ? "Thread" : displayTitle}
      </span>
      {headerSubtitle ? (
        <span className="truncate text-xs leading-tight text-muted-foreground">{headerSubtitle}</span>
      ) : null}
    </span>
  );
  return (
    <div
      data-alpha-slack-conversation
      data-alpha-suite-layer={covered ? undefined : thinDraft ? "slack-composer" : offersThreadBack ? "slack-thread" : undefined}
      className={`flex h-full min-h-0 flex-col bg-background text-foreground ${launcherTop}`}
    >
      <AppHeader
        title={isThread ? `Thread · ${title}` : title}
        detail
        leading={canClose ? <BackButton onBack={close} label={isThread ? "Back to channel" : "Back to conversations"}
          thin={offersBack ? { layer: "slack-sections", bind: bindBack }
            : offersThreadBack ? { layer: "slack-composer", bind: bindThreadBack } : undefined} /> : undefined}
        titleControl={!isThread && open !== undefined ? (
          <button
            type="button"
            aria-label={`Open ${title} info`}
            {...info.trigger}
            data-screen-label={info.trigger ? "Conversation info" : undefined}
            onClick={info.onOpen}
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
              <Button {...options?.trigger} variant="ghost" size="icon" aria-label="Conversation options"><Ellipsis aria-hidden /></Button>
            </MenuTrigger>
            <MenuContent {...options?.menu} sideOffset={8} overChat>
              <MenuItem onSelect={info.onOwnerOpen}>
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
      <Drafts
        runtime={runtime}
        drafts={shown.drafts}
        dismissed={dismissed}
        onDismiss={onDismiss}
        className="mx-auto max-h-[45%] w-full max-w-(--breakpoint-md) shrink-0 overflow-y-auto px-3 pt-2"
      />
      <div
        key={conversationKey}
        ref={bindSlackScroll}
        role="region"
        aria-label={isThread ? `Thread in ${title}` : `${title} messages`}
        tabIndex={-1}
        data-alpha-chat-scroller=""
        data-away-from-bottom={awayFromBottom ? "true" : undefined}
        className="min-h-0 flex-1 overflow-y-auto overscroll-contain px-0 py-2"
      >
        <div className="mx-auto flex w-full max-w-(--breakpoint-md) flex-col pb-12">
          {shown.commandFeedback?.kind === "error" ? <Banner variant="destructive" className="mx-3 mb-2">{shown.commandFeedback.text}</Banner> : null}
          {shown.commandFeedback?.kind === "ok" ? <Banner variant="info" className="mx-3 mb-2">{shown.commandFeedback.text}</Banner> : null}
          {shown.told?.kind === "not_sent" ? <Banner variant="destructive" className="mx-3 mb-2">Not sent</Banner> : null}
          {shown.told?.kind === "unconfirmed" ? <Banner variant="warn" className="mx-3 mb-2">Slack didn’t confirm the message. Check before sending again.</Banner> : null}
          {!isThread && shown.older !== undefined ? (
            <div className="mb-2 flex justify-center px-3">
              <Button variant="secondary" size="sm" onClick={() => run(runtime, (d) => d.loadOlder())}>Load older messages</Button>
            </div>
          ) : null}
          {loading && messages.length === 0 ? (
            <div className="flex flex-col gap-2 px-3">
              <Skeleton className="h-14 w-full" />
              <Skeleton className="h-14 w-full" />
            </div>
          ) : messages.length === 0 ? (
            <EmptyState title={isThread ? "No replies yet" : "No messages yet"} icon={<MessageSquare />} />
          ) : (
            <Timeline runtime={runtime} desk={desk} screen={screen} messages={messages} directory={directory} isThread={isThread} onCopy={copyMessage} onEdit={startEdit} onProfile={setProfile} onNotice={notify} />
          )}
          <div data-alpha-scroll-sentinel="" aria-hidden className="h-0 w-0 shrink-0" />
        </div>
        {messages.length > 0 ? <JumpToLatestButton onClick={onJumpToLatest} onBlur={handleJumpBlur} /> : null}
      </div>
      <ChannelInfoSheet
        runtime={runtime}
        conversation={open}
        workspaceName={account?.teamName}
        peer={dmPeer}
        open={info.open}
        thinClose={info.close}
        onOpenPeer={setProfile}
        onClose={info.onClose}
      />
      <Profile runtime={runtime} desk={desk} shown={shown} person={profile} onCopyHandle={copyHandle} onClose={() => setProfile(undefined)} />
      <SlackAttachSheet
        open={attachments.open}
        thinClose={attachments.close}
        title={title}
        isThread={isThread}
        threadExcerpt={isThread && messages[0] !== undefined ? formatSlackText(messages[0].text, mentionText(directory)) : undefined}
        onUpload={(upload, caption) => runtime.runPromise(desk.uploadFile({
          base64: upload.base64, fileName: upload.fileName, mimeType: upload.mimeType,
          ...(caption === "" ? {} : { comment: caption }),
        })).then((outcome) => { if (outcome.outcome === "uploaded") requestScrollToBottom(); return outcome; })}
        onClose={attachments.onClose}
      />
      <CopyToast message={toast} />
      {!editing ? (
        <SlackCommandTray
          commands={shown.commands}
          draft={draft}
          onPick={(next) => {
            if (shown.commandFeedback !== undefined) run(runtime, (d) => d.clearCommandFeedback());
            setDraft(next);
          }}
        />
      ) : null}
      <ChatComposer
        floatingDock
        className="in-data-[alpha-field-keyboard]:pb-2 focus-within:pb-2"
        thinDraft={thinDraft && !covered}
        thinAttach={attachments.trigger}
        fieldRef={draftFieldRef}
        onFocusField={onFocusField}
        onSwapTarget={openAlpha}
        targetAvatar={{ name: title }}
        onAttach={!editing && canSend ? attachments.onOpen : undefined}
        attachLabel="Attach media"
        value={draft}
        placeholder={isThread ? "Reply..." : "Message"}
        label={isThread ? "Reply…" : `Message ${title}`}
        context={editing ? { kind: "edit", excerpt: editing.original } : undefined}
        onCancelContext={editing ? () => { setEditing(undefined); setDraft(""); } : undefined}
        sending={screen.sending > 0 || shown.commandSending}
        sendLabel={editing ? "Save edit" : "Send"}
        onValueChange={(next) => {
          if (shown.commandFeedback !== undefined) run(runtime, (d) => d.clearCommandFeedback());
          setDraft(next);
        }}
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
          const slash = parseSlackSlashCommand(text);
          if (slash !== undefined) {
            run(runtime, (d) => d.runCommand(slash.command, slash.text));
            return;
          }
          requestScrollToBottom();
          run(runtime, (d) => d.write(text, false));
        } : undefined}
      />
    </div>
  );
}

function SlackAttachSheet({
  open,
  thinClose,
  title,
  isThread,
  threadExcerpt,
  onUpload,
  onClose,
}: {
  open: boolean;
  thinClose: ReturnType<typeof useChatSheet>["close"];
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
  const task = useAttachmentTask();

  const reset = () => {
    task.cancel();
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
    const signal = task.begin();
    const prepared = await prepareSlackMediaFile(file, kind);
    if (signal.aborted) return;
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
    const signal = task.begin();
    const result = await onUpload(staged, caption.trim());
    if (signal.aborted) return;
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
      bodyProps={{ ref: task.ref }}
      thinClose={sending || caption !== "" ? undefined : thinClose}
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

function useSlackSearchBindings({
  runtime, desk, screen, account, query, offersSearch, setDraftQuery,
}: {
  readonly runtime: SlackRuntime;
  readonly desk: Desk;
  readonly screen: SlackScreen;
  readonly account: ReturnType<Desk["accountShown"]>;
  readonly query: string;
  readonly offersSearch: boolean;
  readonly setDraftQuery: (next: { readonly text: string; readonly expected: string; readonly fromTicket: number; readonly fromQuery: string }) => void;
}) {
  const clearReadRef = useRef<SlackSearchRead | undefined>(undefined);
  const changeSearch = (next: string, read = clearReadRef.current) => {
    clearReadRef.current = undefined;
    const expected = next.trim();
    setDraftQuery({ text: next, expected, fromTicket: screen.listTicket, fromQuery: screen.query });
    if (desk.can({ type: "search", query: expected })) run(runtime, (d) => d.search(expected, read));
  };
  const prepareSearch = (input: HTMLInputElement, next: string) => {
    const workspace = input.closest("[data-alpha-slack-list]");
    if (!workspace) return undefined;
    const expected = next.trim();
    const sameWorkspace = (latest: SlackShown) => {
      const linked = desk.accountShown();
      return account !== undefined && linked?.accountId === account.accountId && linked.teamId === account.teamId
        && linked.userId === account.userId && latest.screen.workspace === screen.workspace
        && latest.screen.section === screen.section && latest.screen.channel === 0
        && !latest.joining && latest.trouble === undefined && workspace.contains(input)
        && workspace.closest("[hidden],[inert],[aria-hidden='true']") === null;
    };
    const current = () => {
      const latest = desk.shown.get();
      return sameWorkspace(latest) && latest.screen.listTicket === screen.listTicket
        && latest.screen.query === screen.query && latest.loadedListTicket === screen.listTicket && !latest.screen.listing;
    };
    if (!offersSearch || !current() || input.value !== query || next.length > 4_000
      || !desk.can({ type: "search", query: expected })) return undefined;
    let ticket: number | undefined;
    const read: SlackSearchRead = { current, started: (issued) => { ticket = issued; } };
    const confirmed = () => {
      const latest = desk.shown.get();
      return ticket !== undefined && sameWorkspace(latest) && latest.screen.listTicket === ticket
        && !latest.screen.listing && latest.loadedListTicket === ticket && latest.screen.query === expected && input.value === next
        && workspace.getAttribute("data-alpha-slack-read") === String(ticket)
        && workspace.querySelector("[data-alpha-slack-result]")?.checkVisibility() === true;
    };
    return { workspace, read, confirmed };
  };
  return {
    changeSearch,
    bindSearch: (input: HTMLInputElement | null) => input === null ? undefined : bindScreenFill(input, (next) => {
      const pending = prepareSearch(input, next);
      if (!pending) return undefined;
      return { retainedField: true, apply: () => changeSearch(next, pending.read), confirmed: pending.confirmed };
    }),
    bindClear: (button: HTMLButtonElement | null) => {
      if (button === null) return undefined;
      return suiteScreenDestination(button, () => {
        const input = button.parentElement?.querySelector<HTMLInputElement>("input[type='search']");
        const pending = input && prepareSearch(input, "");
        if (!pending || !pending.workspace.contains(button)) return undefined;
        clearReadRef.current = pending.read;
        return (shown) => shown === pending.workspace && !button.isConnected && pending.confirmed();
      }, String(screen.listTicket), "read");
    },
  };
}

function useSlackListControls({ desk, shown, listVisit, dismissed, ordinary, query, writing }: {
  desk: Desk; shown: SlackShown; listVisit: string | undefined; dismissed: ReadonlySet<string>;
  ordinary: boolean; query: string; writing: PersonSearch | undefined;
}) {
  const standalone = use(StandaloneView) === "Slack";
  const bindList = useMessagingListVisit(listVisit);
  const listRef = useRef<HTMLDivElement>(null);
  const attachList = useCallback((element: HTMLDivElement | null) => {
    listRef.current = element;
    return bindList(element);
  }, [bindList]);
  const unfiltered = ordinary && listVisit !== undefined && query === "" && !shown.drafts.some((draft) => awaitingReview(draft, dismissed));
  const offersListControls = standalone && unfiltered && !writing;
  const launcher = useMemo(() => !standalone && unfiltered && !writing ? { listVisit } : false, [standalone, unfiltered, listVisit, writing]);
  const currentList = () => {
    const list = listRef.current;
    const latest = desk.shown.get();
    return unfiltered && list?.isConnected && hasMessagingListVisit(list, listVisit) && slackListVisit(latest, desk.accountShown()) === listVisit
      && latest.loadedListTicket === shown.screen.listTicket && latest.screen.channel === 0
      && list.querySelector<HTMLInputElement>("input[type='search']")?.value === ""
      && !latest.drafts.some((draft) => awaitingReview(draft, dismissed)) ? list : undefined;
  };
  const options = offersListControls
    ? suiteScreenMenu({
      layer: "slack-options",
      source: listVisit,
      current: (button) => currentList()?.contains(button) === true,
    }) : undefined;
  const bindNewMessage = (button: HTMLButtonElement | null) => {
    if (!button) return undefined;
    if (!offersListControls) return bindScreenControlVisit(button, launcher);
    return suiteScreenDestination(button, () => {
      const list = currentList();
      if (!list?.contains(button)) return undefined;
      return (sheet) => currentList() === list && sheet.getAttribute("data-state") === "open"
        && sheet.getAttribute("data-alpha-draft-revision") === "0"
        && sheet.querySelector<HTMLInputElement>("input[data-alpha-suite-control]")?.value === ""
        && sheet.querySelector("[data-alpha-suite-control='slack-sections']") !== null;
    }, listVisit);
  };
  const openNewMessage = (open: (draft: PersonSearch) => void, button?: HTMLButtonElement) => {
    const draft = { visit: unfiltered ? listVisit : undefined, query: "", revision: 0 };
    if (button && claimScreenPress(button, () => {
      const list = currentList();
      if (!launcher || !list?.contains(button)) return Promise.resolve(false as const);
      open(draft);
      return Promise.resolve({ destination: "same-view" as const, confirmed: () => {
        const input = button.ownerDocument.querySelector<HTMLInputElement>("[data-alpha-slack-new-message][data-state='open'] input[type='search']");
        return currentList() === list && input?.value === "" && screenControlVisit(input) === draft;
      } });
    })) return;
    open(draft);
  };
  return { attachList, offersListControls, options, bindNewMessage, openNewMessage,
    currentList: unfiltered && writing?.visit === listVisit ? currentList : undefined };
}

function Workspace({ runtime, desk, shown, dismissed, onDismiss, onBack }: {
  runtime: SlackRuntime;
  desk: Desk;
  shown: SlackShown;
  dismissed: ReadonlySet<string>;
  onDismiss: (id: string) => void;
  onBack?: (() => void) | undefined;
}) {
  const standalone = use(StandaloneView) === "Slack";
  const [switching, setSwitching] = useState(false);
  const [writing, setWriting] = useState<PersonSearch>();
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
  const named = mentionText(directory);
  const { conversations } = shown;
  const nowMs = messagingClockNow(runtime, conversations.reduce((max, one) => Math.max(max, tsToMs(one.latestTs)), 0));
  const entries: ChatListEntry[] = conversations.map((conversation) => {
    const channel = desk.numberShown("channel", conversation.id);
    const peer = conversation.peer !== undefined ? directoryUserOf(directory, conversation.peer) : undefined;
    return {
      id: conversation.id,
      title: formatSlackTitle(conversation),
      kind: kinds[conversation.kind],
      avatarSrc: conversationPeerImage(conversation, peer),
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
  const loaded = !screen.listing && shown.loadedListTicket === screen.listTicket;
  const ordinary = loaded && account !== undefined && screen.workspace > 0 && !shown.joining
    && shown.trouble === undefined && !switching && leaving === undefined;
  const offersSearch = standalone && ordinary && !writing;
  const { changeSearch, bindSearch, bindClear } = useSlackSearchBindings({ runtime, desk, screen, account, query, offersSearch, setDraftQuery });
  const { attachList, offersListControls, options, bindNewMessage, openNewMessage, currentList } = useSlackListControls({
    desk, shown, listVisit: slackListVisit(shown, account), dismissed, ordinary, query, writing,
  });
  const openConversation = useCallback((id: string) => {
    const channel = desk.numberShown("channel", id);
    const opens: SlackScreenEvent | undefined = channel === undefined ? undefined : { type: "openConversation", channel };
    if (opens !== undefined && desk.can(opens)) run(runtime, (d) => d.act(opens));
  }, [runtime, desk]);
  return (
    <Screen
      ref={attachList}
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
      className={launcherTop}
      data-alpha-slack-list
      data-alpha-suite-layer={standalone ? "slack-sections" : undefined}
      data-alpha-slack-read={standalone && loaded ? screen.listTicket : undefined}
      actions={(
        <div className="flex shrink-0 items-center">
          <Button variant="ghost" size="icon" aria-label="New message" disabled={account === undefined}
            onClick={(event) => openNewMessage(setWriting, event.currentTarget)} ref={bindNewMessage}
            data-screen-press-receipt={standalone ? undefined : ""}
            data-alpha-suite-control={offersListControls ? "slack-new-dm" : undefined}>
            <SquarePen aria-hidden />
          </Button>
          <Menu>
            <MenuTrigger asChild>
              <Button {...options?.trigger} variant="ghost" size="icon" aria-label="Slack options"><Ellipsis aria-hidden /></Button>
            </MenuTrigger>
            <MenuContent {...options?.menu} sideOffset={8}>
              <MenuItem disabled={account === undefined} onSelect={() => openNewMessage(setWriting)}><SquarePen aria-hidden /><span>New message</span></MenuItem>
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
        ref={offersSearch ? bindSearch : undefined}
        data-alpha-suite-control={offersSearch ? "" : undefined}
        data-alpha-draft-revision={offersSearch ? screen.listTicket : undefined}
        data-screen-value-withheld={standalone ? "" : undefined}
        clearButtonProps={offersSearch && searching ? { ref: bindClear, "data-alpha-suite-control": "slack-sections", "data-consequence": "none" } : undefined}
        onValueChange={changeSearch}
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
                data-screen-label={tab.label}
                data-alpha-suite-control={!tab.counted || offersListControls ? "" : undefined}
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
        <EmptyState title="No conversations" icon={<Hash />} data-alpha-slack-result="" />
      ) : shown.conversations.length === 0 && searching && shown.matches.length === 0 ? (
        <EmptyState title="No results" icon={<Hash />} data-alpha-slack-result="" />
      ) : (
        <div className="flex flex-col gap-2" data-alpha-slack-result={shown.conversations.length > 0 ? "" : undefined}>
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
        <ListGroup aria-label="Messages" data-alpha-slack-result="">
          {shown.matches.map((match) => {
            const channel = desk.numberShown("channel", match.channel);
            const opens: SlackScreenEvent | undefined = channel === undefined ? undefined : { type: "openConversation", channel };
            const channelLabel = formatSlackSearchChannel(match, shown.conversations);
            const sender = slackSender(match);
            const rowTitle = channelLabel === ""
              ? sender
              : channelLabel === sender
                ? channelLabel
                : `${channelLabel} · ${sender}`;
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
      <NewMessage runtime={runtime} shown={shown} draft={writing} onChange={setWriting} onClose={() => setWriting(undefined)}
        currentList={currentList} />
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

function SlackUnreachable({ runtime, desk, shown }: { runtime: SlackRuntime; desk: Desk; shown: SlackShown }) {
  const offersRetry = use(StandaloneView) === "Slack" && !shown.joining && shown.trouble === undefined && shown.screen.workspace === 0;
  const retryRead = useRef<SlackRetry | undefined>(undefined);
  const bindRetry = (button: HTMLButtonElement | null) => {
    if (!button) return undefined;
    return suiteScreenDestination(button, () => {
      if (!button.isConnected || desk.shown.get() !== shown) return undefined;
      let loaded: (() => boolean) | undefined;
      retryRead.current = { failed: shown, started: (current) => { loaded = current; } };
      return (anchor) => {
        const latest = desk.shown.get();
        const visit = slackListVisit(latest, desk.accountShown());
        return !button.isConnected && loaded?.() === true && visit !== undefined && hasMessagingListVisit(anchor, visit)
          && latest.screen.channel === 0 && anchor.getAttribute("data-alpha-slack-read") === String(latest.screen.listTicket)
          && anchor.querySelector("[data-alpha-slack-result]")?.checkVisibility() === true;
      };
    }, shown, "read");
  };
  const retry = () => {
    const read = retryRead.current ?? { failed: shown };
    retryRead.current = undefined;
    run(runtime, (d) => d.reload(read));
  };
  return (
    <EmptyState title="Slack unreachable" icon={<Hash />} data-alpha-suite-layer={offersRetry ? "slack-list-unreachable" : undefined}>
      <p className="text-sm text-muted-foreground">Could not reach the Alpha agent. Start Alpha or try again.</p>
      <Button variant="secondary" onClick={retry} ref={offersRetry ? bindRetry : undefined}
        data-alpha-suite-control={offersRetry ? "slack-sections" : undefined} data-consequence="none">Try again</Button>
    </EmptyState>
  );
}

/**
 * Slack on the phone: the owner's workspaces as the agent holds them, read through eliza's Slack client and screen
 * machine. Each control is offered only when that machine allows its event.
 */
export function SlackScreen({ runtime, onBack }: SlackScreenProps) {
  const { desk, shown } = useDesk(runtime);
  const thinList = use(StandaloneView) === "Slack" ? slackListVisit(shown, desk.accountShown()) : undefined;
  const [dismissed, setDismissed] = useState<ReadonlySet<string>>(() => new Set());
  const dismissDraft = useCallback((id: string) => {
    setDismissed((current) => (current.has(id) ? current : new Set(current).add(id)));
  }, []);
  if (shown.signIn === "unknown" && shown.accounts.length === 0) {
    return (
      <Screen as="div" title="Slack" leading={backButton(onBack)} className={launcherTop}>
        {shown.unreachable ? <SlackUnreachable runtime={runtime} desk={desk} shown={shown} /> : (
          <div className="flex justify-center py-8"><Spinner label="Loading Slack" /></div>
        )}
      </Screen>
    );
  }
  if (shown.accounts.length === 0 || shown.joining) return <Connect runtime={runtime} shown={shown} onBack={onBack} />;
  if (shown.screen.channel > 0) {
    return (
      <Conversation
        key={`${desk.accountShown()?.accountId ?? ""}:${shown.screen.workspace}:${shown.screen.channel}:${shown.screen.thread}`}
        runtime={runtime}
        desk={desk}
        shown={shown}
        dismissed={dismissed}
        onDismiss={dismissDraft}
        thinList={thinList}
      />
    );
  }
  const account = desk.accountShown();
  const workspace = JSON.stringify([shown.screen.workspace, account?.accountId, account?.teamId, account?.userId]);
  return <Workspace key={workspace} runtime={runtime} desk={desk} shown={shown} dismissed={dismissed} onDismiss={dismissDraft} onBack={onBack} />;
}

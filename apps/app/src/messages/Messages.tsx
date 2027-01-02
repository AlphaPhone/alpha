// spec/app/messages/index.md, "Story: See my conversations"; spec/app/messages/index.md, "Story: Read a conversation"; spec/app/messages/index.md, "Story: Act on a message"; spec/app/messages/index.md, "Story: Start a new message"; spec/app/messages/composer.md, "Story: Keep my draft"; spec/app/messages/composer.md, "Story: Send a message"
import { MMS_ATTACHMENT_TYPES, MMS_MAX_BODY, MMS_MAX_RECIPIENTS, sensitiveReadingText } from "@elizaos/os-bridges";
import type { MessageRow, ThreadRow } from "@elizaos/os-bridges";
import { Alert, AppHeader, Avatar, Banner, Button, Chip, EmptyState, Input, Mark, MessageAttachmentsMenu, MessagePictureChip, RecipientField, SearchField, Sheet, SheetContent, Spinner, Textarea, cn, dateFormat, focusRing, watchMessageMenu } from "@repo/ui";
import { Effect, type Layer, type ManagedRuntime } from "effect";
import { ArrowUp, Check, ChevronDown, ChevronLeft, ChevronRight, ChevronUp, CircleAlert, Image as PictureIcon, MessageSquare, Mic, Pencil, Phone as Call, RefreshCw, Search, Square, UserPlus, X } from "lucide-react";
import { memo, use, useCallback, useMemo, useRef, useState, useSyncExternalStore, type MouseEvent, type PointerEvent, type RefCallback } from "react";
import type { Canvas } from "../../gen/app__shell__keyboard.ts";
import { type Shell, enabled } from "../../gen/app__shell.ts";
import { Machine as PhoneMachine } from "../../gen/app__phone.effect.vibe";
import { useMachine as usePhone } from "../../gen/app__phone.react.ts";
import { liveCall } from "../../gen/app__phone.ts";
import { type Messages as MessagesState, addsRecipient, content, continuesRun, marksSender, namesSender, noChoices, noMatches, noThreads, removing, smsNeeded, stampsMessage, tagChangeAfter, threadsFailed, toIsFull } from "../../gen/app__messages.ts";
import { Machine as MessagesMachine, canSearch, canSearchAsked } from "../../gen/app__messages.effect.vibe";
import { useMachine as useMessages } from "../../gen/app__messages.react.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { useMachine as useCanvas } from "../../gen/app__shell__keyboard.react.ts";
import { delivered, sentAll, uncertain } from "../../gen/app__messages__sending.ts";
import { useMachine as useComposer } from "../../gen/app__messages__composer.react.ts";
import { Machine as ComposerMachine } from "../../gen/app__messages__composer.effect.vibe";
import { type Composer as ComposerState, bound as heldReply, offersSend } from "../../gen/app__messages__composer.ts";
import { Time } from "../runtime/index.vibe";
import { addressees, callerInitials, displayNumber, sameDay, sameNumber, shortCode, shortWhen, writingTo } from "../comms/index.vibe";
import { Drafts, type NewMessageHandoff, attachAll, discardMessageDraft, editNewMessage, messageRecipients, newDraftHeld, openMessageDraft, prepare, removeMessagePicture, retryMessageHandoff, sameSubscription, startNewMessage, supported, takeSavedMessageDraft, writeMessageDraft } from "./composer.vibe";
import { Conversations, type CopyReport, Inbox, type Texts, titleOf } from "./messages.vibe";
import { CommsBar, useCommsDock } from "../comms/ui.tsx";
import { commsHeld } from "../comms/index.vibe";
import { type Resident, shallow, useStore, useTyped } from "../runtime/ui.tsx";
import { externalStore, untimed } from "../runtime/index.vibe";
import { useMachine as useVoice } from "../../gen/app__voice.react.ts";
import { phoneLook, recorderEvents, recorderLook } from "./bar.ts";
import { dictateMessage, type voiceArea } from "./dictation.vibe";
import { DeleteMessageDialog } from "./DeleteMessageDialog.tsx";
import { MessageActionMenu, type MessageActions } from "./MessageActionMenu.tsx";
import { NewMessageDock } from "./NewMessageDock.tsx";
import { useNewRecipientTitle } from "./new-recipient.ts";
import { bindScreenFill } from "../assistant/screen-dom.ts";
import { suiteScreenDestination, useChatSheet } from "../assistant/suite-web-screen.ts";
import { StandaloneView } from "../surface.ts";

export interface MessagesProps {
  /** Provides Messages' and the composer's machines, both resident, Phone's, for whether a call may be an emergency call, and what they count. */
  runtime: ManagedRuntime.ManagedRuntime<Resident | Layer.Success<typeof voiceArea>, unknown>;
  onBack?: (() => void) | undefined;
  onOpenLink?: ((href: string) => void) | undefined;
}


type MessagesUI = ReturnType<typeof useMessages>;
type HandoffProps = { handoff?: NewMessageHandoff | undefined; discardHandoff: () => void };

const header = "flex min-h-12 shrink-0 items-center gap-1 px-2";
/**
 * The top of the Messages list: 8px under the status bar, then the serif "Messages" title with Search and New message at its end.
 * The title row is at least 56px so above 150% text it grows with its wrapped title; Search stays at a fixed 56px.
 */
const messagesTop = "mt-[max(var(--alpha-native-inset-top,0px),env(safe-area-inset-top))] in-data-[alpha-call-strip-over]:mt-0";
const messagesHeader = cn(messagesTop, "shrink-0 in-data-[alpha-launcher]:min-h-14 in-data-[alpha-launcher]:gap-1 in-data-[alpha-launcher]:[&>button[aria-label]:not([aria-label^=Back])]:size-11 in-data-[alpha-launcher]:[&>button[aria-label]:not([aria-label^=Back])]:min-w-11");
const accessPill = "min-h-13 rounded-group bg-foreground px-7 text-lg font-semibold text-background focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring disabled:opacity-50";
const draftAction = "min-h-11 rounded-tile text-base focus-visible:outline-2 focus-visible:outline-ring";
const notice = "mx-2 basis-full text-caption leading-detail text-muted-foreground";
const textLink = "min-h-11 underline focus-visible:outline-2 focus-visible:outline-ring";
const accessoryChip = "inline-flex min-h-11 items-center rounded-tile text-sm font-semibold focus-visible:outline-2 focus-visible:outline-ring disabled:opacity-50";
const contactRow = cn(focusRing, "flex min-h-15 w-full items-center gap-3 px-5 py-1.5 text-left hover:bg-accent focus-visible:-outline-offset-focus");
const messageURL = /\bhttps?:\/\/[^\s<>"']+/giu;
const noMessages: ReadonlyArray<MessageRow> = [];

function avatarName(title: string) {
  return callerInitials(title) === "#" ? "#" : title;
}

/** The contact's name for `number` among `names`, matched as the phone matches numbers. */
function nameFor(number: string, names: ReadonlyMap<string, string>): string | undefined {
  return names.get(number) || Array.from(names).find(([held]) => sameNumber(held, number))?.[1];
}

/** Two of a group's people, their initials overlapping. */
function Faces({ labels, large }: { labels: ReadonlyArray<string>; large: boolean }) {
  const [first = "", second = ""] = labels;
  const face = large ? "size-8 text-xs" : "size-6.5 text-2xs";
  return (
    <span aria-hidden data-alpha-stage-avatar className={cn("relative shrink-0", large ? "size-12" : "size-9")}>
      <Avatar name={avatarName(first)} className={cn("absolute top-0 left-0 bg-accent font-bold", face)} />
      <Avatar name={avatarName(second)} className={cn("absolute right-0 bottom-0 font-bold ring-2 ring-background", face)} />
    </span>
  );
}

/** A message's time for chat bubbles: the time today, and the date before it on another day. `today` is the start of the local day. */
function stamp(at: number, today: number): string {
  const date = new Date(at);
  const day = new Date(today);
  const time = dateFormat({ hour: "numeric", minute: "2-digit" }).format(date);
  if (sameDay(date, day)) return time;
  return `${dateFormat({ month: "short", day: "numeric", year: date.getFullYear() === day.getFullYear() ? undefined : "numeric" }).format(date)} · ${time}`;
}

const routeOf = (shell: Shell | undefined) => shell?.route;
/** Whether the shell offers Contacts, which a conversation's title and Add contact open. */
const contactsOf = (shell: Shell | undefined) => shell !== undefined
  && (enabled(shell, { type: "openView", view: "Contacts" }) || enabled(shell, { type: "openCommsView", view: "Contacts" }));
const launcherOf = (canvas: Canvas | undefined) => canvas?.launcher ?? false;
const messagesDraftLayer = "messages-new";
const messagesListLayer = "messages-list";
const loadedThreads = "loaded-threads";
const loadedContacts = "loaded-contacts";
const messagesSearchLayer = "messages-search";
const clearedSearch = "cleared-search";
const messagesConversationLayer = "messages-conversation";
const replyField = "[data-alpha-messages-composer] textarea";
const codeDigits = /(?<!\p{Nd})\p{Nd}(?:[ -]?\p{Nd}){3,7}(?!\p{Nd})/u;
const codeWords = /\b(?:otp|totp|code|verification|verify|passcode|two[ -]?factor|2fa|mfa|sign[ -]?in|auth|one[ -]?time|do not share|pin)\b/iu;
const credentials = /\b(?:password|passphrase|magic link|(?:backup|recovery|authenticator) codes?|(?:recovery|seed) phrase|(?:private|secret|recovery|api) key|access token|approve (?:this )?(?:sign|log)[ -]?in|(?:login|sign[ -]?in) request)\b/iu;
const mixedCode = /\b(?:otp|passcode|(?:security|login|verification|auth|your) code)\b(?: is)?[ :=#-]+(?=[a-z0-9]*\d)[a-z0-9]{4,10}\b/iu;
const privateAccount = /\b(?:passkey|account recovery|wire transfer|ach transfer|direct deposit|bank account|routing number|account (?:number|balance)|low balance|overdraft|card (?:ending in|number)|(?:credit|debit) card|cvv|cvc|iban|pin (?:number|changed)|ssn|social security|fraud alert|suspicious charge|withdrawal|transaction alert|payment (?:sent|received|declined|authorized))\b/iu;
const financialAmount = /\b(?:(?:payment|deposit(?: received| of)?|balance) ?:? ?[+-]? ?\p{Sc}|(?:(?:charge|transfer) of|balance is|deposited|withdrawn|charged|spent(?! \d+(?:[.,]\d+)? ?(?:seconds?|minutes?|hours?|days?|weeks?|months?|years?)\b)) [+-]? ?\p{Sc}?) ?[+-]? ?\d/iu;
function privatePhoneMessage(row: MessageRow): boolean {
  if ("incomplete" in row) return true;
  const words = row.body.normalize("NFKC").replace(/\p{Cf}/gu, "").replace(/\p{Pd}/gu, "-").replace(/\s+/gu, " ");
  return sensitiveReadingText(words) || credentials.test(words) || mixedCode.test(words)
    || (codeDigits.test(words) && codeWords.test(words)) || privateAccount.test(words) || financialAmount.test(words);
}
const settledTextReply = (reply: ComposerState, thread: number) =>
  reply.thread === thread && reply.slot.draft.sync === "Kept" && !reply.saveFailed
    && reply.pictures === 0 && reply.savedPictures === 0 && reply.pendingClear.id === 0 && !heldReply(reply);
const settledEmptyReply = (reply: ComposerState, thread: number) => reply.slot.author === "Nobody" && settledTextReply(reply, thread);
const ordinaryReply = (reply: ComposerState, thread: number) => settledTextReply(reply, thread)
  && (reply.slot.author === "Nobody" || reply.slot.author === "OwnerWrote");
const sameReply = (shown: ComposerState, live: ComposerState, thread: number) => ordinaryReply(live, thread)
  && live.slot.author === shown.slot.author
  && live.slot.draft.base === shown.slot.draft.base && live.slot.draft.edits === shown.slot.draft.edits;
const conversationIsReady = (page: MessagesState, thread: number, ticket: number) =>
  page.front && page.pane === "Conversation" && page.thread === thread && page.page.ticket === ticket
    && page.page.status === "Loaded" && !page.people && !page.confirming && !removing(page) && page.returning === 0;

const toField = "input[aria-label='To'][data-alpha-suite-control]";
type ThreadsLayer = typeof messagesListLayer | typeof messagesSearchLayer;
const readableThreads = (state: MessagesState) => state.front && state.pane === "Threads" && !smsNeeded(state);
const threadsLayer = (state: MessagesState, standalone: boolean): ThreadsLayer | undefined => standalone && readableThreads(state)
  ? state.searching ? messagesSearchLayer : messagesListLayer : undefined;
const settledThreads = (state: MessagesState) => readableThreads(state) && state.list.status === "Loaded";
const readyThreads = (state: MessagesState) => settledThreads(state) && !state.searching;
const ordinaryThreads = (state: MessagesState) => readyThreads(state) && state.chip === "AllThreads" && !state.sought;
const readySearch = (state: MessagesState) => settledThreads(state) && state.searching;
const messagesListVisit = (state: MessagesState) => readyThreads(state) || (
  state.front && state.pane === "Threads" && !state.searching && smsNeeded(state) && state.list.status === "Failed")
  ? `${state.newDraft.visit}:${state.list.ticket}:${state.sms.grant}:${state.sms.asked}`
  : undefined;
const currentMessages = (runtime: MessagesProps["runtime"]) => runtime.runSync(Effect.flatMap(MessagesMachine, (machine) => machine.get()));

const startOfDay = (at: number) => new Date(at).setHours(0, 0, 0, 0);

const wholeComposer = (composer: ComposerState | undefined) => composer;
/** What the conversation's composer shows, and its guards read, of its draft: who wrote it, whether it is kept, in conflict or to be saved again, and whether it was ever saved. */
const draftLook = ({ slot: { author, draft }, saveFailed }: ComposerState) =>
  `${author}:${draft.sync === "Kept" || draft.sync === "Conflicted" ? draft.sync : saveFailed && draft.sync === "Edited" ? "Retry" : "Unsaved"}:${draft.base > 0}`;
/**
 * Whether two states of the composer differ only in how its draft is being edited and saved, which each key moves: the
 * conversation's composer, whose field shows the typed text itself, is drawn again only when what it shows of the
 * draft, or the suggestion's read, changes. @throws {never}
 */
const besideTheEdits = (previous: ComposerState | undefined, next: ComposerState | undefined) =>
  previous === next || previous !== undefined && next !== undefined
    && shallow({ ...previous, slot: next.slot, suggestion: next.suggestion, carriedDraft: next.carriedDraft, saved: next.saved }, next)
    && draftLook(previous) === draftLook(next)
    && previous.suggestion.status === next.suggestion.status && previous.suggestion.ticket === next.suggestion.ticket;
const threadsOf = (texts: Texts) => texts.threads;
const soughtOf = (texts: Texts) => texts.sought;
const namesOf = (texts: Texts) => texts.names;
const namingOf = (texts: Texts) => texts.naming;
const messagesOf = (texts: Texts) => texts.messages;
const messagesThreadOf = (texts: Texts) => texts.messagesThread;
const deleteTargetOf = (texts: Texts) => texts.deleteTarget;
const choicesOf = (texts: Texts) => texts.choices;
const typedOf = (texts: Texts) => texts.typed;

/** What Messages last read, as the screens read it: told of each change. */
function useTexts(runtime: MessagesProps["runtime"]) {
  return useMemo(() => runtime.runSync(Effect.map(Inbox, (inbox) => inbox.texts)), [runtime]);
}

function clearChoice(runtime: MessagesProps["runtime"]) {
  runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.set({ chosen: "", copyRequest: undefined })));
}

/**
 * Messages: the conversation list, one conversation with its composer, and the picker that starts a new message.
 * Only the owner's Send sends. Alpha's draft is marked as Alpha's and never sends itself.
 * @model spec/app/messages/index.md
 */
export const Messages = memo(function Messages({ runtime, onBack, onOpenLink }: MessagesProps) {
  const messages = useMessages(runtime);
  const route = useShell(runtime, routeOf).state;
  const dock = useCommsDock(runtime);
  const standalone = use(StandaloneView) === "Messages";
  const [view, setView] = useState<HTMLElement | null>(null);
  const { handoffs, touch } = runtime.runSync(Effect.map(Drafts, (drafts) => ({ handoffs: drafts.messageHandoff, touch: drafts.messageTouches.touch })));
  const pending = useSyncExternalStore(handoffs.subscribe, handoffs.get, handoffs.get);
  const handoff = pending !== undefined && pending.route === route ? pending : undefined;
  const discardHandoff = useCallback(() => { if (handoff !== undefined) handoffs.replace(handoff, undefined); }, [handoffs, handoff]);
  if (messages.cause) return <Alert variant="destructive" className="m-4">Couldn’t open Messages</Alert>;
  const { state } = messages;
  if (!state) return null;
  const layer = threadsLayer(state, standalone);
  const listAnchor = layer === messagesListLayer ? messagesListVisit(state) : undefined;
  return (
    <section ref={setView} data-alpha-messages data-sheet={dock.open ? "open" : "closed"} aria-label="Messages"
      data-alpha-suite-layer={layer}
      data-alpha-suite-ready={listAnchor !== undefined ? loadedThreads : standalone && readySearch(state) && !state.sought ? clearedSearch : undefined}
      data-alpha-messages-list-visit={listAnchor}
      onPointerDownCapture={touch} onKeyDownCapture={touch} onFocusCapture={touch}
      onClickCapture={touch} onInputCapture={touch} onWheelCapture={touch}
      className="group/messages relative flex h-full min-h-0 flex-col overflow-hidden data-[sheet=closed]:pt-2">
      {state.pane === "Threads" && <Threads runtime={runtime} messages={messages} onBack={onBack} handoff={handoff} discardHandoff={discardHandoff} />}
      {state.pane === "Conversation" && <Conversation key={state.thread} runtime={runtime} messages={messages} onOpenLink={onOpenLink} view={view} />}
      {state.pane === "Picker" && <PicturePicker key="handoff" runtime={runtime} messages={messages} />}
      {state.pane === "New" && <NewMessage key={state.newDraft.visit} runtime={runtime} messages={messages} handoff={handoff} discardHandoff={discardHandoff} />}
    </section>
  );
});

function bindNewMessageOpen(runtime: MessagesProps["runtime"], listVisit: string): RefCallback<HTMLButtonElement> {
  return (button) => {
    if (!button) return;
    return suiteScreenDestination(button, () => {
      const root = button.closest("[data-alpha-messages]");
      const before = currentMessages(runtime);
      if (!root || messagesListVisit(before) !== listVisit) return undefined;
      return (anchor) => {
        const after = currentMessages(runtime);
        return !button.isConnected && anchor.closest("[data-alpha-messages]") === root
          && after.front && after.pane === "New" && after.newDraft.visit === before.newDraft.visit + 1
          && anchor.getAttribute("data-alpha-messages-draft-visit") === String(after.newDraft.visit)
          && anchor.querySelector(toField) !== null;
      };
    }, listVisit, "local-draft");
  };
}

function Threads({ runtime, messages: { state, can, send }, onBack, handoff, discardHandoff }: MessagesProps & HandoffProps & { messages: MessagesUI }) {
  const launcher = useCanvas(runtime, launcherOf).state;
  const standalone = use(StandaloneView) === "Messages";
  const [draftOpening, setDraftOpening] = useState<"Opening" | "Failed">();
  const texts = useTexts(runtime);
  const threads = useStore(texts, threadsOf);
  const sought = useStore(texts, soughtOf);
  const names = useStore(texts, namesOf);
  const pendingSearchRef = useRef<Promise<unknown>>(Promise.resolve());
  const searchGenRef = useRef(0);
  const [searchGeneration, setSearchGeneration] = useState(0);
  const bumpSearchGen = () => {
    const next = searchGenRef.current + 1;
    searchGenRef.current = next;
    setSearchGeneration(next);
    return next;
  };
  const trackSearch = (sent: Promise<unknown>) => {
    const prev = pendingSearchRef.current;
    pendingSearchRef.current = Promise.all([prev, sent.catch(() => undefined)]).then(() => undefined);
    return sent;
  };
  const clearAfterPending = (wait: Promise<unknown>, token: number, asked: boolean) => runtime.runPromiseExit(Effect.gen(function* () {
    yield* Effect.promise(() => wait);
    if (searchGenRef.current !== token) return;
    const machine = yield* MessagesMachine;
    const current = yield* machine.get();
    if (asked ? !canSearchAsked(current) : !canSearch(current, false)) return;
    yield* (yield* Inbox).set({ sought: "" });
    yield* Effect.exit(machine.send(asked ? { type: "searchAsked" } : { type: "search", typed: false, now: untimed }));
  }));
  const search = (typed: string) => {
    const nonEmpty = typed.trim() !== "";
    const event = { type: "search", typed: nonEmpty, now: untimed } as const;
    if (can(event)) {
      bumpSearchGen();
      runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.set({ sought: typed })));
      return trackSearch(send(event));
    }
    if (nonEmpty || !can({ type: "search", typed: true, now: untimed })) return;
    const token = bumpSearchGen();
    const wait = pendingSearchRef.current;
    runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.set({ sought: "" })));
    return trackSearch(clearAfterPending(wait, token, false));
  };
  const heldQuery = state?.sought ? sought : "";
  const [query, typeQuery, clearQuery] = useTyped(heldQuery, search);
  const dropSearch = () => {
    const token = bumpSearchGen();
    const wait = pendingSearchRef.current;
    clearQuery();
    runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.set({ sought: "" })));
    void clearAfterPending(wait, token, true);
  };
  const open = useCallback((row: ThreadRow) => {
    clearChoice(runtime);
    const thread = runtime.runSync(Effect.flatMap(Conversations, (numbering) => numbering.of({ id: row.id, addresses: "incomplete" in row ? [] : row.addresses })));
    if (can({ type: "openThread", thread })) {
      discardHandoff();
      void send({ type: "openThread", thread });
    }
  }, [runtime, can, send, discardHandoff]);
  if (!state) return null;
  const { searching } = state;
  const thinSearch = !smsNeeded(state);
  const thinSearchButton = standalone && readySearch(state) && query === sought
    && (state.sought ? query !== "" : query === "" && can({ type: "closeSearch" }));
  const searchRevision = `${state.list.ticket}:${searchGeneration}:${state.chip}:${state.sms.grant}:${state.newDraft.visit}`;
  const now = runtime.runSync(Effect.flatMap(Time, (time) => time.latest()));
  const openSearch = { type: "openSearch" } as const;
  const closeSearch = () => {
    clearQuery();
    runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.set({ sought: "" })));
    void send({ type: "closeSearch" });
  };
  const allow = { type: "allow", need: "SmsAccess" } as const;
  const settings = { type: "goToSettings", need: "SmsAccess" } as const;
  const openable = can({ type: "openThread", thread: 1 });
  const all = { type: "pickChip", chip: "AllThreads" } as const;
  const unread = { type: "pickChip", chip: "UnreadThreads" } as const;
  const newMessage = { type: "newMessage" } as const;
  const olderThreads = { type: "olderThreads" } as const;
  const retryThreads = { type: "retryThreads" } as const;
  const handoffOpening = handoff?.phase === "Opening";
  const handoffFailed = handoff?.phase === "OpenFailed";
  const listVisit = standalone ? messagesListVisit(state) : undefined;
  const layer = threadsLayer(state, standalone);
  const failedAtRoot = layer !== undefined && threadsFailed(state);
  const thinNew = listVisit !== undefined && handoff === undefined && draftOpening !== "Opening";
  const thinOlder = standalone && ordinaryThreads(state) && can(olderThreads) && threads.length > 0 && handoff === undefined && draftOpening === undefined;
  const thinFilters = layer !== undefined && settledThreads(state) && handoff === undefined && draftOpening === undefined
    && query === heldQuery && can(state.chip === "AllThreads" ? unread : all);
  const bindOlder: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || !thinOlder) return;
    return suiteScreenDestination(button, () => {
      const root = button.closest("[data-alpha-messages]");
      const header = root?.querySelector("[data-alpha-messages-header]");
      const viewport = button.closest("[data-alpha-messages-threads]");
      const list = viewport?.querySelector("ul");
      const before = currentMessages(runtime);
      const readInbox = () => runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.get()));
      const held = readInbox();
      if (!root || !header || !list || !ordinaryThreads(before) || !before.moreThreads || held.sought !== ""
        || messagesListVisit(before) !== listVisit || held.threads !== threads || held.threadsNext === undefined
        || before.threads !== list.children.length || before.threads !== threads.length) return undefined;
      const prefix = Array.from(list.children);
      return (anchor) => {
        const after = currentMessages(runtime);
        const arrived = readInbox();
        return anchor === root && root.contains(header) && root.contains(list) && ordinaryThreads(after)
          && after.list.ticket === before.list.ticket + 1 && after.newDraft.visit === before.newDraft.visit
          && after.sms.grant === before.sms.grant && arrived.sought === ""
          && anchor.getAttribute("data-alpha-messages-list-visit") === messagesListVisit(after)
          && after.threads === list.children.length && after.threads === arrived.threads.length
          && threads.every((row, index) => arrived.threads[index]?.id === row.id && list.children[index] === prefix[index])
          && (after.moreThreads ? after.threads > prefix.length && arrived.threadsNext !== undefined && arrived.threadsNext !== held.threadsNext
            : arrived.threadsNext === undefined);
      };
    }, listVisit);
  };
  // spec/app/messages/index.md, "The search field opens over the list, and Back closes it with what it typed"
  const bindSearchButton: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || !thinSearchButton) return;
    return suiteScreenDestination(button, () => {
      const root = button.closest("[data-alpha-messages]");
      const header = button.closest("[data-alpha-messages-search-header]");
      const input = header?.querySelector<HTMLInputElement>("input[type=search]");
      const viewport = root?.querySelector("[data-alpha-messages-threads]");
      const before = currentMessages(runtime);
      const readInbox = () => runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.get()));
      const held = readInbox();
      if (!root || !header || !input || !viewport || !readySearch(before) || before.sought !== state.sought || before.list.ticket !== state.list.ticket
        || before.chip !== state.chip || before.sms.grant !== state.sms.grant || before.newDraft.visit !== state.newDraft.visit
        || searchGenRef.current !== searchGeneration || input.value !== query || held.sought !== query || held.threads !== threads) return undefined;
      const list = viewport.querySelector("ul");
      return (anchor) => {
        const after = currentMessages(runtime);
        const shown = readInbox();
        const rows = viewport.querySelector("ul");
        if (anchor !== root || !root.contains(viewport) || after.sought || shown.sought !== "" || after.chip !== before.chip
          || after.sms.grant !== before.sms.grant || after.newDraft.visit !== before.newDraft.visit
          || viewport.getAttribute("data-alpha-messages-list-read") !== String(after.list.ticket)
          || after.threads !== shown.threads.length || after.threads !== (rows?.children.length ?? 0)) return false;
        if (before.sought) return readySearch(after) && root.contains(header) && header.contains(input) && input.value === ""
          && after.list.ticket === before.list.ticket + 1 && searchGenRef.current === searchGeneration + 1;
        return readyThreads(after) && !header.isConnected && !input.isConnected && root.querySelector("[data-alpha-messages-header]") !== null
          && anchor.getAttribute("data-alpha-messages-list-visit") === messagesListVisit(after)
          && after.list.ticket === before.list.ticket && searchGenRef.current === searchGeneration && rows === list && shown.threads === threads;
      };
    }, searchRevision);
  };
  // spec/app/messages/index.md, "The filter chip starts a new list at once, the search once typing pauses, and Retry reads it again"
  const bindRead = (chip?: MessagesState["chip"]): RefCallback<HTMLButtonElement> => (button) => {
    if (!button) return;
    return suiteScreenDestination(button, () => {
      const root = button.closest("[data-alpha-messages]");
      const header = root?.querySelector("[data-alpha-messages-search-header],[data-alpha-messages-header]");
      const input = header?.querySelector<HTMLInputElement>("input[type=search]") ?? null;
      const viewport = root?.querySelector("[data-alpha-messages-threads]");
      const before = currentMessages(runtime);
      const readInbox = () => runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.get()));
      if (!root || !header || !viewport || before.searching !== searching || before.sought !== state.sought || before.list.ticket !== state.list.ticket
        || before.chip !== state.chip || before.sms.grant !== state.sms.grant || before.newDraft.visit !== state.newDraft.visit
        || (chip === undefined ? !threadsFailed(before) : !settledThreads(before) || button.getAttribute("aria-pressed") !== "false")
        || searchGenRef.current !== searchGeneration || readInbox().sought !== sought || (searching && input?.value !== heldQuery)) return undefined;
      return (anchor) => {
        const after = currentMessages(runtime);
        const shown = readInbox();
        return anchor === root && root.contains(header) && root.contains(viewport)
          && (input === null || (header.contains(input) && input.value === heldQuery)) && shown.sought === sought
          && settledThreads(after) && after.searching === searching && after.sought === before.sought && after.chip === (chip ?? before.chip)
          && after.newDraft.visit === before.newDraft.visit && (chip === undefined || (root.contains(button) && button.getAttribute("aria-pressed") === "true"))
          && after.list.ticket === before.list.ticket + 1 && after.sms.grant === before.sms.grant && searchGenRef.current === searchGeneration
          && viewport.getAttribute("data-alpha-messages-list-read") === String(after.list.ticket)
          && after.threads === shown.threads.length && after.threads === (viewport.querySelector("ul")?.children.length ?? 0);
      };
    }, searchRevision, "read");
  };
  const openNew = async () => {
    if (draftOpening === "Opening" || handoffOpening || !can(newMessage)) return;
    if (handoff?.phase === "OpenFailed") {
      await runtime.runPromise(retryMessageHandoff(handoff)).catch(() => false);
      return;
    }
    setDraftOpening("Opening");
    const opened = await runtime.runPromise(startNewMessage()).catch(() => false);
    setDraftOpening(opened ? undefined : "Failed");
  };
  return (
    <>
      {searching ? (
        <header className={cn("flex h-13 shrink-0 items-center gap-0.5 px-2 in-data-[alpha-launcher]:h-14", messagesTop)} data-alpha-messages-search-header
          data-alpha-suite-layer={thinSearch && !standalone ? messagesSearchLayer : undefined}>
          {!launcher && <Button variant="ghost" size="icon" className="size-13 rounded-lg" aria-label="Back to messages" data-alpha-suite-control="messages-list" onClick={closeSearch}><ChevronLeft /></Button>}
          <div role="search" aria-label="Search messages" className="min-w-0 flex-1">
            <SearchField autoFocus keepClear aria-label="Search conversations" data-alpha-suite-control="" placeholder="Search conversations"
              value={query} onValueChange={typeQuery} onClear={query === "" ? closeSearch : undefined}
              clearLabel={query === "" ? "Close search" : "Clear search"}
              onKeyDown={(event) => { if (event.key === "Escape") { event.preventDefault(); closeSearch(); } }}
              className="[&_button]:size-13 [&_button]:min-w-13 [&_button]:rounded-tile [&_input:focus-visible]:outline-none"
              clearButtonProps={thinSearchButton ? { ref: bindSearchButton, "data-alpha-suite-control": state.sought ? messagesSearchLayer : messagesListLayer,
                "data-alpha-suite-ready": state.sought ? clearedSearch : loadedThreads, "data-consequence": "none" } : undefined} />
          </div>
        </header>
      ) : (
        <AppHeader title="Messages" className={messagesHeader} data-alpha-messages-header="" data-alpha-stage-header=""
          data-alpha-suite-layer={layer === undefined && (thinSearch || thinNew) ? messagesListLayer : undefined}
          data-alpha-messages-list-visit={layer === undefined ? listVisit : undefined}
          leading={onBack && <Button variant="ghost" size="icon" className="rounded-lg" aria-label="Back to apps" onClick={onBack}><ChevronLeft /></Button>}>
          {can(openSearch) && <Button variant="ghost" size="icon" className="rounded-tile" aria-label="Search messages" data-alpha-messages-search data-alpha-suite-control={messagesSearchLayer} onClick={() => { runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.set({ sought: "" }))); void send(openSearch); }}><Search className="size-5" /></Button>}
          {can(newMessage) && <Button variant="ghost" size="icon" className="rounded-tile" aria-label="New message" data-alpha-messages-new
            ref={thinNew ? bindNewMessageOpen(runtime, listVisit) : undefined} data-alpha-suite-control={thinNew ? messagesDraftLayer : undefined}
            disabled={draftOpening === "Opening" || handoffOpening} onClick={() => void openNew()}><Pencil className="size-5" /></Button>}
        </AppHeader>
      )}
      {(draftOpening === "Opening" || handoffOpening) && <div className="flex items-center gap-2 px-4 py-1 text-caption text-muted-foreground"><Spinner size="sm" label="Opening draft" /><span>Opening draft</span></div>}
      {(draftOpening === "Failed" || handoffFailed) && can(newMessage) && <Banner variant="warn" action={<Button size="sm" onClick={() => void openNew()}>Retry</Button>}>Couldn’t open draft</Banner>}
      {smsNeeded(state) && (can(allow) || can(settings)) && (
        <ThreadsAccessPrompt allow={can(allow) ? () => void send(allow) : undefined} openSettings={() => void send(settings)} />
      )}
      {!smsNeeded(state) && (
        <>
          <ThreadsFilterBar chip={state.chip} showQuery={!searching && state.sought} query={query}
            filters={thinFilters ? { layer, bind: bindRead } : undefined}
            onAll={() => { if (can(all)) void send(all); }}
            onUnread={(next) => { const target = next ? unread : all; if (can(target)) void send(target); }}
            onClearSearch={() => void search("")} />
          <div data-alpha-messages-threads data-alpha-messages-list-read={state.list.status === "Loaded" ? state.list.ticket : undefined}
            className="min-h-0 flex-1 touch-pan-y overflow-y-auto overscroll-contain py-1">
            {state.list.status === "Loading" && state.threads === 0 && <div className="flex justify-center py-8"><Spinner label="Reading conversations" /></div>}
            {threadsFailed(state) && <Banner variant="destructive" className="mx-4 my-2" action={can(retryThreads) && <Button size="sm" variant="outline"
              ref={failedAtRoot ? bindRead() : undefined} data-alpha-suite-control={failedAtRoot ? layer : undefined}
              onClick={() => void send(retryThreads)}>Retry</Button>}>Couldn’t load conversations</Banner>}
            <ThreadsEmpty state={state} showAll={can(all) ? () => void send(all) : undefined} />
            {state.threads > 0 && (
              <ul aria-label="Conversations" data-screen-withheld={standalone ? "" : undefined}>
                {threads.map((row) => <ThreadItem key={row.id} row={row} names={names} when={shortWhen(row.date, now)} openable={openable} open={open} />)}
              </ul>
            )}
            {can(olderThreads) && <div className="grid place-items-center py-2"><Button size="icon" variant="secondary" aria-label="Older conversations"
              ref={thinOlder ? bindOlder : undefined} data-alpha-suite-control={thinOlder ? messagesListLayer : undefined}
              data-alpha-suite-ready={thinOlder ? loadedThreads : undefined} onClick={() => void send(olderThreads)}><ChevronDown className="size-5" /></Button></div>}
          </div>
        </>
      )}
      <CommsBar runtime={runtime} onBeforeOpen={searching ? undefined : dropSearch} closed={smsNeeded(state) ? undefined : (ask, talk) => (
        <ThreadsAskForm query={query} onType={typeQuery} onAsk={() => { const asked = query.trim(); dropSearch(); ask(asked); }} talk={talk} />
      )} />
    </>
  );
}

/** SMS permission prompt shown when Messages cannot read threads yet. */
function ThreadsAccessPrompt({ allow, openSettings }: { allow: (() => void) | undefined; openSettings: () => void }) {
  return (
    <EmptyState className="flex-1 justify-center" icon={<MessageSquare />} title="SMS access">
      {allow ? <button type="button" data-alpha-messages-allow className={accessPill} onClick={allow}>Allow SMS read access</button>
        : <button type="button" className={accessPill} onClick={openSettings}>Open Settings for SMS access</button>}
    </EmptyState>
  );
}

/** Bottom Search-or-Ask form inside the Messages CommsBar. */
function ThreadsAskForm({ query, onType, onAsk, talk }: { query: string; onType: (value: string) => void; onAsk: () => void; talk: (() => void) | undefined }) {
  return (
    <form className="flex min-w-0 flex-1 items-center gap-1" onSubmit={(event) => { event.preventDefault(); onAsk(); }}>
      <Input data-alpha-composer aria-label="Search or ask" placeholder="Search or ask" value={query} onChange={(event) => onType(event.target.value)} className="h-11 min-w-0 flex-1 rounded-none border-0 bg-transparent py-2.75 pr-0.5 pl-2 shadow-none focus-visible:outline-none" />
      {query.trim() !== "" ? <Button size="icon" variant="ghost" type="submit" aria-label="Ask Alpha"><ArrowUp /></Button>
        : talk && <Button size="icon" variant="ghost" type="button" aria-label="Talk" onClick={talk}><Mic /></Button>}
    </form>
  );
}

/** Persistent All / Unread filter chips above the conversation list, plus any active bar search chip. */
function ThreadsFilterBar({ chip, showQuery, query, filters, onAll, onUnread, onClearSearch }: {
  chip: MessagesState["chip"]; showQuery: boolean; query: string; onAll: () => void; onUnread: (next: boolean) => void; onClearSearch: () => void;
  filters: { layer: ThreadsLayer; bind: (choice: MessagesState["chip"]) => RefCallback<HTMLButtonElement> } | undefined;
}) {
  const control = (choice: MessagesState["chip"]) => filters && (chip === choice
    ? { "data-alpha-suite-control": "", "data-screen-observe-only": "" }
    : { "data-alpha-suite-control": filters.layer, ref: filters.bind(choice) });
  return (
    <div className="flex shrink-0 flex-wrap items-center gap-2 px-4 pb-2 empty:hidden" role="group" aria-label="Filter conversations">
      <Chip {...control("AllThreads")} pressed={chip === "AllThreads"} data-consequence="none" onPressedChange={onAll}>All</Chip>
      <Chip {...control("UnreadThreads")} pressed={chip === "UnreadThreads"} data-consequence="none" onPressedChange={onUnread}>Unread</Chip>
      {showQuery && <Chip data-screen-label="Current search" onClear={onClearSearch} clearLabel="Clear the search" clearConsequence="none" className="min-h-11 [&>button_svg]:size-3.5">{query}</Chip>}
    </div>
  );
}

/** Empty state for the conversation list, including a 1-tap Show all action when Unread has no matches. */
function ThreadsEmpty({ state, showAll }: { state: MessagesState; showAll: (() => void) | undefined }) {
  if (noMatches(state) && state.chip === "UnreadThreads" && !state.sought) {
    return (
      <EmptyState icon={<MessageSquare />} title="No unread messages">
        {showAll && <Button variant="secondary" onClick={showAll}>Show all</Button>}
      </EmptyState>
    );
  }
  if (!noThreads(state) && !noMatches(state)) return null;
  return <EmptyState icon={<MessageSquare />} title={noMatches(state) ? "No matches" : "No conversations"} />;
}

/** One conversation in the list, drawn again only when what it shows changes. */
const ThreadItem = memo(function ThreadItem({ row, names, when, openable, open }: { row: ThreadRow; names: ReadonlyMap<string, string>; when: string; openable: boolean; open: (row: ThreadRow) => void }) {
  const complete = "incomplete" in row ? undefined : row;
  const title = complete ? titleOf(complete.addresses, names) || "Conversation" : "Unavailable";
  return (
    <li className="[contain-intrinsic-size:auto_4.25rem] [content-visibility:auto] focus-within:[content-visibility:visible]">
      <button type="button" disabled={!openable} aria-label={title} aria-description={complete?.unread ? "Unread" : undefined} onClick={() => open(row)} className={`${contactRow} min-h-17 items-start py-2.5`}>
        {complete && complete.addresses.length > 1 ? <Faces large labels={complete.addresses.map((address) => nameFor(address, names) || displayNumber(address))} />
          : <Avatar name={avatarName(title)} aria-hidden className="size-12 text-md font-bold" />}
        <span className="flex min-w-0 flex-1 flex-col gap-0.75">
          <span className="flex items-center gap-1.5">
            {complete?.unread && <span aria-hidden className="size-2 shrink-0 rounded-full bg-primary" />}
            <span className={`min-w-0 flex-1 truncate text-md ${complete?.unread ? "font-bold" : "font-semibold"}`}>{title}</span>
            <span className="shrink-0 text-sm text-muted-foreground tabular-nums">{when}</span>
          </span>
          <span data-screen-withheld="" className={`block truncate text-base ${complete?.unread ? "text-foreground" : "text-muted-foreground"}`}>{complete?.snippet ?? "Open in messaging app"}</span>
        </span>
      </button>
    </li>
  );
});

/** Inline URL text, escaped by React. Whitespace and punctuation outside each URL are preserved. */
const MessageText = memo(function MessageText({ text, onOpenLink }: { text: string; onOpenLink?: MessagesProps["onOpenLink"] }) {
  const parts = [];
  let consumed = 0;
  for (const matched of text.matchAll(messageURL)) {
    const found = matched[0];
    const offset = matched.index;
    if (offset === undefined) continue;
    const raw = found.replace(/[.,!?;:]+$/u, "").replace(/\)+$/u, (ending) => {
      const excess = (found.match(/\)/gu)?.length ?? 0) - (found.match(/\(/gu)?.length ?? 0);
      return ending.slice(0, Math.max(0, ending.length - Math.max(0, excess)));
    });
    const parsed = URL.parse(raw);
    if (!parsed?.hostname || parsed.username || parsed.password) continue;
    parts.push(text.slice(consumed, offset), (
      <a className="underline underline-offset-2" href={parsed.href} target="_blank" rel="noopener noreferrer" key={offset} onClick={onOpenLink ? (event) => {
        event.preventDefault();
        event.stopPropagation();
        onOpenLink(parsed.href);
      } : undefined}>{raw}</a>
    ));
    consumed = offset + raw.length;
  }
  return <>{parts}{text.slice(consumed)}</>;
});

/** Picture mark beside a picture message's label: a frame with a hill line, stroked. */
function PictureGlyph() {
  return (
    <svg aria-hidden viewBox="0 0 24 24" className="size-4 shrink-0" fill="none" stroke="currentColor" strokeWidth={2} strokeLinecap="round" strokeLinejoin="round">
      <path d="M4 5h16v14H4zM4 15l4-4 4 4 3-3 5 5" />
    </svg>
  );
}

// spec/app/messages/index.md, "Story: Act on a message"
// spec/app/messages/index.md, "In a conversation with several people, each run of received messages names its sender"
const Bubble = memo(function Bubble({ row, today, deletable, choose, actions, hold, onOpenLink, sender, mark, beside, stamped }: { row: MessageRow; today: number; deletable: boolean; choose: (id: string, toggle?: boolean) => void; actions?: MessageActions | undefined; hold: (held: () => void) => () => void; onOpenLink?: MessagesProps["onOpenLink"]; sender?: string | undefined; mark?: string | undefined; beside: boolean; stamped: boolean }) {
  const triggerRef = useRef<HTMLDivElement>(null);
  const pointerRef = useRef<{ id: number; x: number; y: number; cancel: () => void } | undefined>(undefined);
  const skipTapRef = useRef(false);
  const [keyboardMenu, setKeyboardMenu] = useState(false);
  const release = useCallback(() => {
    pointerRef.current?.cancel();
    pointerRef.current = undefined;
  }, []);
  const trigger = useCallback((node: HTMLDivElement | null) => {
    triggerRef.current = node;
    if (!node) return;
    return () => { release(); triggerRef.current = null; };
  }, [release]);
  const watchMenu = useCallback((node: HTMLDivElement | null) => {
    if (node && !actions?.covered) return watchMessageMenu(node, () => choose(""), { within: triggerRef.current, dismissOnSelection: false });
  }, [actions?.covered, choose]);
  const complete = "incomplete" in row ? undefined : row;
  const outgoing = complete?.direction === "outgoing";
  const failed = complete?.status === "failed";
  const status = !complete || !outgoing ? "" : failed ? "Not sent" : complete.status === "pending" ? "Sending…" : complete.kind === "sms" && complete.deliveryReport === "complete" ? "Delivered" : complete.status === "sent" ? "Sent" : "";
  const actionable = !complete || !!complete.body || deletable;
  const selectable = (event: MouseEvent) => actionable && !(event.target instanceof Element && event.target.closest("a")) && document.getSelection()?.isCollapsed !== false;
  const showActions = (toggle = false, keyboard = false) => {
    setKeyboardMenu(keyboard);
    choose(row.id, toggle);
  };
  const begin = (event: PointerEvent) => {
    if (!event.isPrimary || event.button !== 0) return;
    release();
    skipTapRef.current = false;
    if (!selectable(event)) return;
    const { pointerId: id, clientX: x, clientY: y } = event;
    const cancel = hold(() => {
      if (pointerRef.current?.id !== id || document.getSelection()?.isCollapsed === false) return;
      skipTapRef.current = true;
      showActions();
    });
    pointerRef.current = { id, x, y, cancel };
  };
  const cancel = (event: PointerEvent) => {
    if (pointerRef.current?.id !== event.pointerId) return;
    skipTapRef.current = true;
    release();
  };
  const moved = (event: PointerEvent) => {
    const started = pointerRef.current;
    if (started && Math.hypot(event.clientX - started.x, event.clientY - started.y) > 12) cancel(event);
  };
  const label = complete ? complete.body || "Picture" : "Open in messaging app";
  return (
    <div className={cn("flex min-w-0 flex-col", beside ? "max-w-[min(20rem,100%)]" : "max-w-[min(17.5rem,100%)]", outgoing ? "items-end self-end" : "items-start self-start")}>
      {sender && <span className={cn("pt-1.5 text-caption font-semibold text-muted-foreground", beside ? "pl-12" : "pl-1.5")}>{sender}</span>}
      <div className="flex max-w-full min-w-0 items-end gap-2">
        {beside && (mark ? <Avatar name={avatarName(mark)} aria-label={mark} className="mb-4.5 size-8 shrink-0 bg-accent text-2xs font-bold" /> : <span aria-hidden className="w-8 shrink-0" />)}
        <div ref={trigger} data-alpha-message-id={row.id} data-alpha-sms-outgoing={outgoing}
          role={actionable ? "button" : undefined} tabIndex={actionable ? 0 : undefined}
          aria-label={actionable ? `Message actions: ${label}` : undefined}
          aria-haspopup={actionable && complete ? "menu" : undefined} aria-expanded={actionable ? Boolean(actions) : undefined}
          className={cn(focusRing, "flex max-w-full min-w-0 flex-col gap-0.5 rounded-tile", outgoing ? "items-end" : "items-start")}
          onClick={(event) => {
            const suppressed = event.detail !== 0 && skipTapRef.current;
            skipTapRef.current = false;
            if (!suppressed && selectable(event)) showActions(true, event.detail === 0);
          }}
          onContextMenu={(event) => {
            if (!selectable(event)) return;
            event.preventDefault();
            release();
            skipTapRef.current = true;
            showActions();
          }}
          onPointerDown={begin}
          onPointerMove={moved}
          onPointerLeave={cancel}
          onPointerCancel={cancel}
          onLostPointerCapture={cancel}
          onPointerUp={(event) => { if (pointerRef.current?.id === event.pointerId) release(); }}
          onKeyDown={(event) => {
            if (!actionable || event.target !== event.currentTarget) return;
            if (event.key === "ContextMenu" || (event.shiftKey && event.key === "F10") || event.key === "Enter" || event.key === " ") {
              event.preventDefault();
              showActions(true, true);
            }
          }}>
          {!complete ? <p data-alpha-message-body className="rounded-tile bg-secondary px-4 py-2.75 text-body leading-detail text-muted-foreground">{label}</p> : (
            <>
              {complete.attachments > 0 && <span className="flex items-center gap-1.5 text-caption text-muted-foreground"><PictureGlyph />{complete.attachments === 1 ? "Picture" : `${complete.attachments} pictures`}</span>}
              {complete.body && <p data-alpha-message-body className={`rounded-tile px-4 py-2.75 text-body leading-detail whitespace-pre-wrap wrap-anywhere ${outgoing ? "bg-foreground text-background" : "bg-secondary text-secondary-foreground"}`}><MessageText text={complete.body} onOpenLink={onOpenLink} /></p>}
            </>
          )}
          {stamped && <span data-alpha-message-meta title={new Date(row.date).toLocaleString()} className="px-1.5 text-2xs text-muted-foreground">{[stamp(row.date, today), status].filter(Boolean).join(" · ")}</span>}
          {failed && <CircleAlert className="size-4 text-hangup" role="img" aria-label="Message failed" />}
        </div>
      </div>
      {actions && <MessageActionMenu ref={watchMenu} actions={actions} focusOnOpen={keyboardMenu} close={() => { choose(""); triggerRef.current?.focus({ preventScroll: true }); }} />}
    </div>
  );
});

/** One conversation: provider rows, their actions, and the draft belonging to this exact thread. */
function Conversation({ runtime, messages: { state, can, send }, onOpenLink, view }: MessagesProps & { messages: MessagesUI; view: HTMLElement | null }) {
  const phone = usePhone(runtime, phoneLook, shallow).state;
  const standalone = use(StandaloneView) === "Messages";
  const reply = useComposer(runtime).state;
  const contactsOffered = useShell(runtime, contactsOf).state;
  const [selected, setSelected] = useState("");
  const cancelFocusRef = useRef<{ id: string; element: HTMLElement } | undefined>(undefined);
  const scrollRef = useRef<HTMLDivElement>(null);
  const nearEndRef = useRef(true);
  const earlierAnchorRef = useRef<{ height: number; top: number; oldestId: string | undefined } | null>(null);
  const texts = useTexts(runtime);
  const messagesThread = useStore(texts, messagesThreadOf);
  const read = useStore(texts, messagesOf);
  const names = useStore(texts, namesOf);
  const naming = useStore(texts, namingOf);
  const deleteTarget = useStore(texts, deleteTargetOf);
  const today = startOfDay(runtime.runSync(Effect.flatMap(Time, (time) => time.latest())));
  const rows = state?.shown.rows && messagesThread === state.thread ? read : noMessages;
  const privateConversation = useMemo(() => standalone && rows.some(privatePhoneMessage), [standalone, rows]);
  const chronological = useMemo(() => rows.toReversed(), [rows]);
  const oldest = chronological[0]?.id;
  const latest = rows[0]?.id;
  const anchor = useCallback((element: HTMLDivElement | null) => {
    const viewport = scrollRef.current;
    if (!element || !viewport) return;
    const saved = earlierAnchorRef.current;
    if (saved && element.dataset.oldest !== (saved.oldestId ?? "")) {
      earlierAnchorRef.current = null;
      viewport.scrollTop = saved.top + (viewport.scrollHeight - saved.height);
      return;
    }
    if (nearEndRef.current) viewport.scrollTop = viewport.scrollHeight;
  }, []);
  const thread = state?.thread;
  const viewport = useCallback((element: HTMLDivElement | null) => {
    void thread;
    scrollRef.current = element;
    if (!element) return;
    nearEndRef.current = true;
    earlierAnchorRef.current = null;
    element.scrollTop = element.scrollHeight;
    if (typeof ResizeObserver === "undefined") return () => { scrollRef.current = null; };
    const resize = new ResizeObserver(() => {
      const saved = earlierAnchorRef.current;
      if (saved && element.scrollHeight !== saved.height) {
        earlierAnchorRef.current = null;
        element.scrollTop = saved.top + (element.scrollHeight - saved.height);
        return;
      }
      if (nearEndRef.current) element.scrollTop = element.scrollHeight;
    });
    resize.observe(element);
    const log = element.querySelector('[role="log"]');
    if (log) resize.observe(log);
    return () => { resize.disconnect(); scrollRef.current = null; };
  }, [thread]);
  const choose = useCallback((id: string, toggle = false) => {
    const next = runtime.runSync(Effect.flatMap(Inbox, (inbox) => Effect.flatMap(inbox.get(), ({ chosen }) => {
      const picked = toggle && chosen === id ? "" : id;
      return picked === chosen ? Effect.succeed(picked) : Effect.as(inbox.set({ chosen: picked, copyRequest: undefined }), picked);
    })));
    setSelected(next);
  }, [runtime]);
  const hold = useCallback((held: () => void) => {
    const fiber = runtime.runFork(commsHeld(held));
    return () => fiber.interruptUnsafe();
  }, [runtime]);
  if (!state || !phone) return null;
  const conversation = runtime.runSync(Effect.flatMap(Conversations, (numbering) => numbering.get(state.thread)));
  const conversationId = conversation._tag === "Some" ? conversation.value.id : "";
  const addresses = conversation._tag === "Some" ? conversation.value.addresses : [];
  const title = titleOf(addresses, names) || "Conversation";
  const labels = addresses.map((address) => nameFor(address, names) || displayNumber(address));
  const several = addresses.length > 1;
  const person = (at: number) => ({ type: "openPerson", at, count: addresses.length }) as const;
  const people = { type: "openPeople", count: addresses.length } as const;
  const unnamed = addresses.length === 1 && naming && nameFor(addresses[0] ?? "", names) === undefined;
  const openTitle = contactsOffered && (several ? can(people) && (() => void send(people)) : can(person(0)) && (() => void send(person(0))));
  const showsOrdinary = standalone && conversationId !== "" && addresses.length === 1
    && messageRecipients(addresses[0] ?? "").length === 1 && !shortCode(addresses[0] ?? "")
    && conversationIsReady(state, state.thread, state.page.ticket) && messagesThread === state.thread
    && rows.length > 0 && !privateConversation && selected === "";
  const thinBack = showsOrdinary && reply !== undefined && ordinaryReply(reply, state.thread) && can({ type: "back" });
  const currentConversation = () => {
    const live = currentMessages(runtime);
    const inbox = runtime.runSync(Effect.flatMap(Inbox, (owner) => owner.get()));
    return showsOrdinary && conversationIsReady(live, state.thread, state.page.ticket)
      && inbox.messagesThread === state.thread && inbox.messages.length > 0 && !inbox.messages.some(privatePhoneMessage)
      && inbox.chosen === "" && inbox.copyRequest === undefined && inbox.deleteTarget === undefined ? live : undefined;
  };
  const bindBack: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || !thinBack || !reply) return;
    return suiteScreenDestination(button, () => {
      const root = button.closest("[data-alpha-messages]");
      const field = button.closest("[data-alpha-messages-conversation]")?.querySelector<HTMLTextAreaElement>(replyField);
      const live = currentConversation();
      const currentDraft = () => runtime.runSync(Effect.flatMap(ComposerMachine, (machine) => machine.get()));
      const draft = currentDraft();
      if (!root || !field || root.querySelector("[data-alpha-bar-recorder]") !== null
        || !sameReply(reply, draft, state.thread) || !live) return undefined;
      const keepsText = draft.slot.author === "OwnerWrote";
      const matchesReply = keepsText ? runtime.runSync(Effect.flatMap(Drafts, (drafts) => Effect.map(drafts.text(state.thread), (body) => {
        const saved = drafts.conversations.reference(state.thread);
        return body !== "" && body === field.value && saved?.source.kind === "thread" && saved.revision === draft.slot.draft.base;
      }))) : field.value === "";
      if (!matchesReply) return undefined;
      return (anchor) => {
        const after = currentMessages(runtime);
        return !button.isConnected && !field.isConnected && anchor.closest("[data-alpha-messages]") === root
          && (!keepsText || currentDraft().thread === 0)
          && readyThreads(after) && after.list.ticket === live.list.ticket + 1
          && anchor.getAttribute("data-alpha-messages-list-visit") === messagesListVisit(after);
      };
    }, `${state.thread}:${state.page.ticket}:${reply.slot.author}:${reply.slot.draft.base}:${reply.slot.draft.edits}`);
  };
  const senderOf = (row: MessageRow) => "incomplete" in row ? "" : row.direction === "incoming" ? row.addresses[0] ?? "" : "owner";
  const selectedRow = rows.find((row) => row.id === selected);
  const confirm = { type: "confirmDelete", clear: phone.clear } as const;
  const canDelete = !!selectedRow && !("incomplete" in selectedRow) && can(confirm);
  const keep = { type: "keep" } as const;
  const cancelDelete = () => {
    if (!can(keep)) return;
    const trigger = Array.from(view?.querySelectorAll<HTMLElement>("[data-alpha-message-id]") ?? []).find((node) => node.dataset.alphaMessageId === selected);
    cancelFocusRef.current = trigger ? { id: selected, element: trigger } : undefined;
    void send(keep);
  };
  const focusAfterCancel = (event: Event) => {
    const focused = cancelFocusRef.current;
    cancelFocusRef.current = undefined;
    if (!focused?.element.isConnected) return;
    const current = runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.get()));
    if (current.chosen !== focused.id || current.messagesThread !== state.thread) return;
    event.preventDefault();
    choose("");
    focused.element.focus({ preventScroll: true });
  };
  const deletable = state.smsApp && state.removal.outcome !== "Unknown" && can({ type: "askDelete" });
  const actions = selectedRow && !("incomplete" in selectedRow) && content(state) ? state.confirming ? {
    covered: true,
    copy: selectedRow.body ? (report: CopyReport) => report(undefined) : undefined,
    remove: () => undefined,
  } : {
    copy: selectedRow.body && can({ type: "copy" }) ? (report: CopyReport) => {
      runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.set({ copyRequest: { row: selectedRow, report } })));
      void send({ type: "copy" }).then((result) => { if (result._tag !== "Success") report("failed"); });
    } : undefined,
    remove: deletable ? () => {
      const { id, kind, threadId, date } = selectedRow;
      runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.set({ deleteTarget: { id, kind, threadId, date } })));
      void send({ type: "askDelete" });
    } : undefined,
  } : undefined;
  return (
    <div data-alpha-messages-conversation="" className="flex min-h-0 flex-1 flex-col"
      data-screen-withheld={standalone && removing(state) ? "pending-message-deletion"
        : standalone && (privateConversation || several || actions?.copy || actions?.remove || state.page.status === "Failed") ? "" : undefined}
      data-alpha-suite-layer={showsOrdinary ? messagesConversationLayer : undefined} data-alpha-suite-describe={showsOrdinary ? "" : undefined}>
      <header className={cn(header, "pb-2", messagesTop)} data-alpha-navigation-header data-alpha-stage-header>
        {(can({ type: "back" }) || state.confirming) && <Button variant="ghost" size="icon" aria-label="Back"
          ref={thinBack ? bindBack : undefined} data-alpha-suite-control={thinBack ? messagesListLayer : undefined}
          onClick={() => { clearChoice(runtime); void send({ type: "back" }); }}><ChevronLeft /></Button>}
        <h1 data-screen-withheld={standalone ? "" : undefined} className="flex min-w-0 flex-1 text-lg font-bold">
          <button type="button" disabled={!openTitle} onClick={openTitle || undefined}
            aria-description={!openTitle ? undefined : several ? "Shows the people in it" : unnamed ? "Adds the number to contacts" : "Opens the contact"}
            className={cn(focusRing, "flex min-h-11 min-w-0 flex-1 items-center gap-2.5 rounded-tile pr-2 text-left disabled:opacity-100")}>
            {several ? <Faces labels={labels} large={false} />
              : <Avatar name={avatarName(title)} aria-hidden size="sm" data-alpha-stage-avatar className="text-caption font-bold group-data-[sheet=closed]/messages:size-9" />}
            <span data-alpha-messages-title className="min-w-0 truncate">{title}</span>
            {openTitle && <ChevronRight aria-hidden className="size-4 shrink-0 text-muted-foreground" />}
          </button>
        </h1>
        {addresses.length === 1 && (can({ type: "call" }) || state.confirming) && <Button variant="ghost" size="icon" data-screen-withheld=""
          aria-label={`Call ${title}`} onClick={() => void send({ type: "call" })}><Call /></Button>}
      </header>
      {unnamed && contactsOffered && !shortCode(addresses[0] ?? "") && can(person(0)) && (
        <div className="flex shrink-0 px-4 pb-2 pl-14">
          <Button variant="outline" size="sm" className="min-h-10 gap-2 rounded-full" onClick={() => void send(person(0))}><UserPlus aria-hidden className="size-4.5" />Add contact</Button>
        </div>
      )}
      <Sheet open={state.people} onOpenChange={(open) => { if (!open && can({ type: "closePeople" })) void send({ type: "closePeople" }); }}>
        <SheetContent title={`${addresses.length} people`} container={view ?? undefined} closeLabel="Close">
          <ul aria-label="People" className="-mx-5">
            {addresses.map((number, at) => {
              const name = nameFor(number, names);
              return (
                <li key={number}>
                  <button type="button" className={contactRow} disabled={!can(person(at))} onClick={() => void send(person(at))}
                    aria-description={name ? "Opens the contact" : "Adds the number to contacts"}>
                    <Avatar name={avatarName(name ?? displayNumber(number))} aria-hidden className="size-11 text-base font-bold" />
                    <span className="flex min-w-0 flex-1 flex-col">
                      <span className="truncate text-md font-semibold">{name ?? displayNumber(number)}</span>
                      <span className="text-sm text-muted-foreground tabular-nums">{name ? displayNumber(number) : "Add contact"}</span>
                    </span>
                    <ChevronRight aria-hidden className="size-4 shrink-0 text-muted-foreground" />
                  </button>
                </li>
              );
            })}
          </ul>
        </SheetContent>
      </Sheet>
      <div ref={viewport} data-alpha-messages-thread className="min-h-0 flex-1 touch-pan-y overflow-y-auto overscroll-contain px-4 pb-3.5" onScroll={(event) => {
        const viewport = event.currentTarget;
        nearEndRef.current = viewport.scrollHeight - viewport.scrollTop - viewport.clientHeight < 64;
      }}>
        <div className="flex min-h-full flex-col gap-1.5">
          {state.page.status === "Loading" && state.shown.rows === 0 && <div className="flex justify-center py-8"><Spinner label="Reading conversation" /></div>}
          {state.page.status === "Failed" && <Banner variant="destructive" className="my-2">Couldn’t load conversation</Banner>}
          {can({ type: "earlierMessages" }) && <Button className="self-center" size="icon" variant="secondary" aria-label="Older messages" onClick={() => {
            if (scrollRef.current) earlierAnchorRef.current = { height: scrollRef.current.scrollHeight, top: scrollRef.current.scrollTop, oldestId: oldest };
            void send({ type: "earlierMessages" });
          }}><ChevronUp className="size-5" /></Button>}
          <div role="log" aria-label="Messages" data-screen-withheld="" className="mt-auto flex flex-col gap-1.5">
            {chronological.map((row, at) => {
              const before = chronological[at - 1];
              const after = chronological[at + 1];
              const who = senderOf(row);
              const incoming = who !== "" && who !== "owner";
              const continues = before !== undefined && continuesRun(who !== "" && senderOf(before) === who, row.date - before.date);
              const continued = after !== undefined && continuesRun(who !== "" && senderOf(after) === who, after.date - row.date);
              const settled = "incomplete" in row || (row.status !== "pending" && row.status !== "failed");
              const label = incoming ? nameFor(who, names) || displayNumber(who) : undefined;
              return <Bubble key={row.id} row={row} today={today} deletable={deletable || (state.confirming && row.id === selected)} choose={choose} hold={hold} actions={row.id === selected && (actions?.copy || actions?.remove) ? actions : undefined} onOpenLink={onOpenLink}
                sender={namesSender(several, incoming, continues) ? label : undefined} mark={marksSender(several, incoming, continued) ? label : undefined}
                beside={several && incoming} stamped={stampsMessage(continued, settled)} />;
            })}
          </div>
          {selectedRow && "incomplete" in selectedRow && can({ type: "openElsewhere" }) && <Button size="sm" variant="outline" className="self-start" onClick={() => void send({ type: "openElsewhere" })}>Open in messaging app</Button>}
          <div key={`${latest ?? ""}:${oldest ?? ""}`} data-oldest={oldest ?? ""} ref={latest ? anchor : undefined} aria-hidden />
        </div>
      </div>
      {state.removal.outcome === "Unknown" && <p role="status" className={`${notice} px-3`}>Delete status unconfirmed</p>}
      {state.removal.outcome === "Refused" && deleteTarget && conversationId !== "" && deleteTarget.threadId === conversationId && <p role="status" className={`${notice} px-3`}>Not deleted</p>}
      <DeleteMessageDialog open={state.confirming} container={view} standalone={standalone}
        canDelete={canDelete} onCancel={cancelDelete}
        onDelete={() => {
          if (!canDelete || !can(confirm)) return;
          choose("");
          void send(confirm);
        }}
        onCloseAutoFocus={focusAfterCancel} />
      <Compose runtime={runtime} title={title} labels={labels} addresses={addresses} thread={state.thread}
        currentReply={showsOrdinary ? {
          visit: JSON.stringify([conversationId, state.thread, state.page.ticket]),
          current: () => currentConversation() !== undefined,
        } : undefined} />
    </div>
  );
}

function ReplyAttachments({ media, visit, current }: {
  media: NonNullable<Parameters<typeof MessageAttachmentsMenu>[0]["media"]>;
  visit: string | undefined;
  current: () => boolean;
}) {
  const thin = useChatSheet("messages-attachments", visit, current);
  return <MessageAttachmentsMenu privateSheet media={media} thin={thin} />;
}

/** The thread's one person-target input, or its complete draft while the Alpha sheet is up. */
function Compose({ runtime, title, labels, addresses, thread, currentReply }: MessagesProps & {
  title: string; labels: ReadonlyArray<string>; addresses: ReadonlyArray<string>; thread: number;
  currentReply?: { readonly visit: string; readonly current: () => boolean } | undefined;
}) {
  const standalone = use(StandaloneView) === "Messages";
  const composer = useComposer(runtime, wholeComposer, besideTheEdits);
  const phone = usePhone(runtime, phoneLook, shallow).state;
  const dock = useCommsDock(runtime);
  const voice = useVoice(runtime, recorderLook, shallow);
  const fieldRef = useRef<HTMLTextAreaElement>(null);
  const picturesInputRef = useRef<HTMLInputElement>(null);
  const cameraInputRef = useRef<HTMLInputElement>(null);
  const focusRef = useRef(false);
  const subscriptionChoice = useMemo(() => runtime.runSync(Effect.map(Drafts, (drafts) => drafts.subscriptionChoice)), [runtime]);
  const simChoice = useSyncExternalStore(subscriptionChoice.subscribe, subscriptionChoice.get, subscriptionChoice.get);
  const simControls = useCallback((node: HTMLDivElement | null) => {
    if (node) return () => subscriptionChoice.leave(thread);
  }, [subscriptionChoice, thread]);
  const selectedSim = simChoice?.thread === thread ? simChoice.subscription : undefined;
  const { state, can, send } = composer;
  const write = (next: string) => {
    const event = { type: "typeText", empty: next.length === 0 } as const;
    if (!can(event)) return;
    return runtime.runPromise(writeMessageDraft(thread, next));
  };
  const [text, type] = useTyped(state?.thread !== thread || state.slot.author === "Nobody" ? "" : runtime.runSync(Effect.flatMap(Drafts, (drafts) => drafts.text(thread))), write);
  const media = useMemo(() => ({ camera: () => cameraInputRef.current?.click(), files: () => picturesInputRef.current?.click() }), []);
  if (!state || !phone || addresses.length === 0) return <CommsBar runtime={runtime} />;
  const clearance = !standalone && !dock.open && "in-data-[alpha-detent-drawn]:mb-16";
  if (state.thread !== thread) return <>
    <div className={cn("flex max-h-[34%] shrink-0 flex-col overflow-y-auto empty:hidden", clearance)}>
      {state.thread === 0 && <button type="button" className={`${textLink} mx-4`} onClick={() => void runtime.runPromise(openMessageDraft(thread))}>Open saved draft</button>}
      {state.saveFailed && can({ type: "retrySave" }) && <Banner variant="warn" action={<Button size="sm" onClick={() => void send({ type: "retrySave" })}>Retry save</Button>}>Previous draft not saved</Banner>}
      {state.slot.draft.sync === "Conflicted" && <Banner variant="warn" action={<>
        {can({ type: "keepMine" }) && <Button size="sm" onClick={() => void send({ type: "keepMine" })}>Keep mine</Button>}
        {can({ type: "takeSaved" }) && <Button size="sm" variant="outline" onClick={() => void runtime.runPromise(takeSavedMessageDraft(state.thread))}>Use saved</Button>}
      </>}>Previous draft conflict</Banner>}
    </div>
    <CommsBar runtime={runtime} />
  </>;
  const person = { label: title, initials: callerInitials(title) };
  const pictures = runtime.runSync(Effect.flatMap(Drafts, (drafts) => drafts.pictures(thread)));
  const subscriptions = runtime.runSync(Effect.flatMap(Drafts, (drafts) => drafts.subscriptions()));
  const outgoing = state.outgoing;
  const here = outgoing.thread === thread;
  const checking = here && uncertain(outgoing);
  const sendNow = { type: "send", supported: runtime.runSync(supported(state.recipients, pictures.length)), clear: phone.clear } as const;
  const simReady = selectedSim === undefined ? state.sims <= 1 : subscriptions.some((sim) => sameSubscription(sim, selectedSim));
  const offered = (checking || simReady && (Boolean(text.trim()) || pictures.length > 0) && text.length <= MMS_MAX_BODY) && offersSend(state, sendNow.supported, sendNow.clear);
  const sendable = offered && can(sendNow);
  const submit = (event: MouseEvent<HTMLButtonElement>) => {
    if (!sendable) return;
    const trustedTap = event.nativeEvent.isTrusted && event.currentTarget.matches("[data-alpha-bar-send],[data-alpha-draft-send]");
    if (!checking && !runtime.runSync(prepare(thread, selectedSim, trustedTap))) return;
    void send(sendNow);
  };
  const edit = () => {
    if (!can({ type: "typeText", empty: false })) return;
    void write(text);
    if (!dock.open) { fieldRef.current?.focus(); return; }
    focusRef.current = true;
    dock.close();
  };
  const sendLabel = checking ? "Check send status" : "Send";
  const alpha = state.slot.author === "AlphaWrote";
  const recipients = addresses.join(", ");
  const addressed = title === addresses.map(displayNumber).join(", ") ? recipients : `${title} · ${recipients}`;
  const draft = text && (alpha || dock.open);
  const editable = can({ type: "typeText", empty: text.length === 0 });
  const attachment = { type: "attach", fits: true } as const;
  const canPicture = runtime.runSync(supported(state.recipients, 1)) && can(attachment);
  const handoff = { type: "handOff", supported: sendNow.supported } as const;
  const recorder = voice.state?.recorder;
  const recording = recorder?.field === "MessagesBar" && recorder.stage !== "Closed";
  const thinReply = currentReply !== undefined && phone.clear && !phone.live && !dock.open && !recording && editable && text === "" && settledEmptyReply(state, thread);
  const liveDraft = () => runtime.runSync(Effect.flatMap(ComposerMachine, (machine) => machine.get()));
  const body = () => runtime.runSync(Effect.flatMap(Drafts, (drafts) => drafts.text(thread)));
  const currentEmptyReply = () => thinReply && currentReply.current() && sameReply(state, liveDraft(), thread)
    && body() === "" && runtime.runSync(Effect.flatMap(PhoneMachine, (machine) => machine.get())).telecom === "NoCall";
  const bindReply: RefCallback<HTMLTextAreaElement> = (element) => {
    fieldRef.current = element;
    if (!element) return;
    if (focusRef.current) { focusRef.current = false; element.focus(); }
    if (!thinReply) return;
    const base = state.slot.draft.base;
    const edits = state.slot.draft.edits;
    const detach = bindScreenFill(element, (value) => {
      const conversation = element.closest("[data-alpha-messages-conversation]");
      const here = () => conversation?.contains(element) === true && element.isConnected
        && fieldRef.current === element;
      const ready = () => here() && element.hasAttribute("data-alpha-suite-control")
        && !element.readOnly && element.value === "" && currentEmptyReply();
      if (value.trim() === "" || value.length > element.maxLength || !ready()) return undefined;
      let staged = false;
      return {
        retainedField: true,
        apply: () => { void runtime.runPromise(writeMessageDraft(thread, value, Effect.sync(ready))).then((result) => { staged = result; }, () => undefined); },
        confirmed: () => {
          if (!staged || !here() || !currentReply.current() || element.value !== value || body() !== value) return false;
          const live = liveDraft();
          return live.thread === thread && live.slot.author === "OwnerWrote" && live.slot.draft.sync === "Kept" && !live.saveFailed
            && live.slot.draft.base === base + 1 && live.slot.draft.edits === edits + 1 && live.pictures === 0 && live.savedPictures === 0
            && live.pendingClear.id === 0 && !heldReply(live);
        },
      };
    });
    return () => { detach(); if (fieldRef.current === element) fieldRef.current = null; };
  };
  const { retry, discard, stop } = recorderEvents;
  const messageForm = recording ? (
    <div data-alpha-composer data-alpha-bar-recorder="" aria-label="Message dictation" role="group" className="flex min-w-0 flex-1 items-center gap-2">
      <span className="min-w-0 flex-1"><span role="status" className="sr-only">{recorder.stage === "Recording" ? "Recording" : recorder.stage === "Recorded" ? "Couldn’t transcribe" : recorder.stage === "Transcribing" ? "Transcribing" : "Starting microphone"}</span></span>
      {voice.state?.retry && <Button variant="ghost" size="icon" aria-label="Try transcription again" onClick={() => void voice.send(retry)}><RefreshCw /></Button>}
      {voice.state?.discard && <Button variant="ghost" size="icon" aria-label="Discard transcription" onClick={() => void voice.send(discard)}><X /></Button>}
      {voice.state?.stop && <Button size="icon" aria-label="Stop recording" onClick={() => void voice.send(stop)}><Square fill="currentColor" /></Button>}
    </div>
  ) : (
    <div data-alpha-composer data-alpha-messages-composer className="flex min-w-0 flex-1 items-center gap-1">
      {canPicture && (standalone ? <ReplyAttachments key={thread} media={media}
        visit={thinReply ? JSON.stringify([currentReply.visit, state.slot.draft.base, state.slot.draft.edits]) : undefined}
        current={() => currentEmptyReply() && runtime.runSync(supported(state.recipients, 1))} />
        : <MessageAttachmentsMenu media={media} />)}
      <Textarea className="max-h-[min(10.5rem,28dvh)] min-h-11 min-w-0 flex-1 overflow-y-auto rounded-none border-0 bg-transparent py-2.75 pr-0.5 pl-2 leading-field shadow-none focus-visible:outline-none" aria-label={writingTo(labels)} placeholder={writingTo(labels)} rows={1} value={text} maxLength={MMS_MAX_BODY} readOnly={!editable}
        data-screen-label={standalone ? "Message" : undefined} data-screen-value-withheld={standalone ? "" : undefined}
        data-alpha-suite-control={thinReply ? "" : undefined}
        data-alpha-draft-revision={thinReply ? `${state.slot.draft.base}:${state.slot.draft.edits}` : undefined} ref={bindReply}
        onChange={(event) => type(event.target.value)} />
      {offered && <Button size="icon" className="disabled:opacity-100" aria-label={sendLabel} data-alpha-bar-send data-screen-withheld={checking ? undefined : ""} disabled={!sendable} onClick={submit}>{checking ? <RefreshCw /> : <ArrowUp />}</Button>}
      {editable && !phone.live && voice.state?.dictate && <Button variant="ghost" size="icon" data-screen-withheld={standalone ? "" : undefined}
        aria-label={`Dictate a text to ${addressees(labels) || "them"}`} onClick={() => void runtime.runPromise(dictateMessage(thread))}><Mic /></Button>}
    </div>
  );
  return (
    <>
      {draft && (
        <div data-alpha-draft-bubble={alpha ? "alpha" : "owner"} data-screen-withheld={standalone ? "" : undefined}
          role="group" aria-label={alpha ? `Message draft to ${addressed}` : "Your draft, not sent"}
          className={`mx-3 my-2 flex max-h-[55%] max-w-[84%] min-h-0 shrink flex-col gap-2 self-end overflow-y-auto rounded-xl rounded-br-box border-[1.5px] border-dashed px-3.5 py-2.5 wrap-anywhere text-foreground ${alpha ? "border-alpha bg-background" : "border-muted-foreground bg-secondary"}`}>
          <span aria-hidden className="flex items-center gap-1.5 text-xs text-muted-foreground">
            {alpha && <span className="inline-flex size-4.5 shrink-0 items-center justify-center overflow-hidden rounded-full bg-alpha text-alpha-foreground"><Mark aria-hidden className="size-[118%]" /></span>}
            {alpha ? `To ${addressed}` : "Your draft"}
          </span>
          <p data-screen-withheld="" className="text-body leading-detail whitespace-pre-wrap">{text}</p>
          <div className="sticky bottom-0 flex shrink-0 flex-wrap justify-end gap-2 bg-inherit">
            {can({ type: "undo" }) && <button type="button" className={`${draftAction} px-3`} onClick={() => void runtime.runPromise(discardMessageDraft(thread))}>Don’t send</button>}
            {editable && <button type="button" className={`${draftAction} px-4 inset-ring-[1.5px] inset-ring-muted-foreground`} data-alpha-draft-edit onClick={edit}>Edit</button>}
            {dock.open && <button type="button" className={`${draftAction} bg-alpha px-4.5 font-semibold text-alpha-foreground disabled:opacity-50`} data-alpha-draft-send data-screen-withheld={checking ? undefined : ""} disabled={!sendable} onClick={submit}>{sendLabel}</button>}
          </div>
        </div>
      )}
      <div ref={simControls} data-alpha-messages-accessories className={cn("flex max-h-[34%] shrink-0 flex-wrap items-center gap-x-2 gap-y-1 overflow-y-auto px-3 text-caption text-muted-foreground empty:hidden", clearance, pictures.length > 0 && "pb-1.5")}>
        {state.slot.draft.sync === "Conflicted" && (
          <Banner variant="warn" action={<>
            {can({ type: "keepMine" }) && <Button size="sm" onClick={() => void send({ type: "keepMine" })}>Keep mine</Button>}
            {can({ type: "takeSaved" }) && <Button size="sm" variant="outline" onClick={() => void runtime.runPromise(takeSavedMessageDraft(thread))}>Use saved</Button>}
          </>}>Draft conflict</Banner>
        )}
        {state.saveFailed && <Banner variant="warn" action={can({ type: "retrySave" }) && <Button size="sm" onClick={() => void send({ type: "retrySave" })}>Retry save</Button>}>Draft not saved</Banner>}
        {state.pendingClear.source === "ConversationDraft" && state.pendingClear.thread === thread && can({ type: "clearSentDraft" }) && <button type="button" className={textLink} onClick={() => void send({ type: "clearSentDraft" })}>Clear saved draft</button>}
        {checking && <p role="status" data-alpha-messages-notice className={notice}>Send status unconfirmed</p>}
        {here && outgoing.denied && <p role="status" data-alpha-messages-notice className={notice}>Not sent</p>}
        {here && outgoing.op.outcome === "Refused" && !outgoing.denied && outgoing.failed > 0 && <p role="status" data-alpha-messages-notice className={notice}>Some recipients not reached</p>}
        {here && (outgoing.denied || outgoing.op.outcome === "Refused" && outgoing.failed > 0) && <CircleAlert className="mx-2 size-4 text-hangup" role="img" aria-label="Message failed" />}
        {here && sentAll(outgoing) && <p role="status" data-alpha-messages-notice className={notice}>{`${delivered(outgoing) ? "Delivered" : "Sent"} to ${title}`}</p>}
        {pictures.map((picture, at) => (
          <MessagePictureChip key={picture.name} name={picture.name} disabled={!can({ type: "detach" })} onRemove={() => {
            if (!can({ type: "detach" })) return;
            void runtime.runPromise(removeMessagePicture(thread, at));
          }} />
        ))}
        {(subscriptions.length > 1 || selectedSim !== undefined && subscriptions.length === 1) && (
          <div className="flex flex-wrap gap-1.5" role="group" aria-label="SIM">
            {subscriptions.map((subscription, at) => {
              const pick = { type: "pickSim", sim: at + 1 } as const;
              const canPick = can(pick);
              const samePosition = state.simInfo.grant === "Granted" && (state.sim === pick.sim || state.sims === 1);
              const picked = selectedSim !== undefined && sameSubscription(subscription, selectedSim);
              return <button type="button" key={subscription.id} aria-pressed={picked} disabled={!canPick && !samePosition} className={`${accessoryChip} px-3.5 ${picked ? "bg-foreground text-background" : "bg-secondary text-foreground"}`}
                onClick={() => {
                  if (!canPick && !samePosition) return;
                  subscriptionChoice.pick(thread, subscription);
                  if (canPick) void send(pick);
                }}>{subscription.displayName || `SIM ${subscription.slot + 1}`}</button>;
            })}
          </div>
        )}
        {(["SendAccess", "SimAccess"] as const).map((need) => {
          const right = need === "SendAccess" ? "SMS send" : "SIM";
          if (need === "SimAccess" && state.sims <= 1) return null;
          const allow = { type: "allow", need } as const;
          const settings = { type: "goToSettings", need } as const;
          if (can(allow)) return <button type="button" key={need} className={textLink} onClick={() => void send(allow)}>{`Allow ${right} access`}</button>;
          if (can(settings)) return <button type="button" key={need} className={textLink} onClick={() => void send(settings)}>{`Open Settings for ${right} access`}</button>;
          return null;
        })}
        {can(handoff) && <button type="button" className={textLink} onClick={() => void send(handoff)}>{pictures.length > 0 ? "Review text in messaging app" : "Review in messaging app"}</button>}
      </div>
      {([["Attach a picture", picturesInputRef, false], ["Take a picture", cameraInputRef, true]] as const).map(([label, input, camera]) => (
        <Input key={label} ref={input} hidden className="hidden" type="file" aria-label={label} multiple={!camera} capture={camera ? "environment" : undefined} accept={MMS_ATTACHMENT_TYPES.join(",")} disabled={!canPicture} onChange={(event) => {
          const files = [...(event.target.files ?? [])];
          event.target.value = "";
          if (files.length > 0) void runtime.runPromise(attachAll(files));
        }} />
      ))}
      <CommsBar runtime={runtime} person={person} messageDraft closed={messageForm} />
    </>
  );
}

type NewTextEdit = {
  readonly body?: string | undefined;
  readonly to?: string | undefined;
};

type NewTextSave = { readonly status: "Saving" | "Failed"; readonly edit: NewTextEdit };

const recipientList = (numbers: ReadonlyArray<string>) => numbers.join(", ");

/** A recipient choice from Files or Photos: the picture's conversation, chosen from the contacts or by a typed number. */
function PicturePicker({ runtime, messages: { state, can, send } }: MessagesProps & { messages: MessagesUI }) {
  const [typed, setTyped] = useState("");
  const texts = useTexts(runtime);
  const choices = useStore(texts, choicesOf);
  const looked = useStore(texts, typedOf);
  if (!state) return null;
  const find = (text: string) => {
    setTyped(text);
    runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.set({ typed: text.split(",").at(-1)?.trim() ?? "" })));
    const typing = { type: "typeChoices", now: untimed } as const;
    if (can(typing)) void send(typing);
  };
  const choice = (typedIn: boolean) => ({ type: state.offeredPicture > 0 ? "choosePictureRecipient" : "choose", thread: 1, typed: typedIn }) as const;
  const open = (addresses: ReadonlyArray<string>, typedIn: boolean) => {
    clearChoice(runtime);
    const thread = runtime.runSync(Effect.flatMap(Conversations, (numbering) => numbering.of({ id: "", addresses })));
    const event = { ...choice(typedIn), thread };
    if (can(event)) void send(event);
  };
  const offer = state.offeredPicture > 0 ? runtime.runSync(Effect.flatMap(Drafts, (drafts) => drafts.offeredPicture())) : undefined;
  const to = typed.split(",").map((part) => part.trim());
  const numbers = messageRecipients(typed);
  const allow = { type: "allow", need: "ContactsAccess" } as const;
  const settings = { type: "goToSettings", need: "ContactsAccess" } as const;
  return (
    <>
      <header data-alpha-navigation-header className={cn(header, "pr-4 pb-2", messagesTop)}>
        {can({ type: "back" }) && <Button variant="ghost" size="icon" aria-label="Back" onClick={() => void send({ type: "back" })}><ChevronLeft /></Button>}
        <form className="min-w-0 flex-1" onSubmit={(event) => { event.preventDefault(); if (numbers.length > 0) open(numbers, true); }}>
          <Input type="text" aria-label="To" placeholder="To" autoComplete="off" autoCapitalize="none" autoCorrect="off" spellCheck={false} maxLength={230}
            value={typed} onChange={(event) => find(event.target.value)} className="h-11 rounded-tile border-0 px-4 text-body leading-normal focus-visible:outline-none" />
        </form>
      </header>
      {offer?.ticket === state.offeredPicture && (
        <div aria-label="Picture for this message" className="flex px-5 py-2">
          <Chip clearLabel={`Remove ${offer.picture.name}`} onClear={can({ type: "clearPictureOffer", ticket: offer.ticket }) ? () => void send({ type: "clearPictureOffer", ticket: offer.ticket }) : undefined}>
            <PictureIcon aria-hidden />{offer.picture.name}
          </Chip>
        </div>
      )}
      <div data-alpha-messages-picks className="min-h-0 flex-1 touch-pan-y overflow-y-auto overscroll-contain pb-2">
        {numbers.length > 0 && <div className="px-5 py-1"><Button variant="outline" disabled={!can(choice(true))} onClick={() => open(numbers, true)}>{numbers.length === 1 ? `Text ${numbers[0]}` : `Text ${numbers.length} recipients`}</Button></div>}
        {state.picker.status === "Loading" && state.choices === 0 && <div className="flex justify-center py-4"><Spinner size="sm" label="Loading contacts" /></div>}
        {state.picker.status === "Failed" && can({ type: "findChoices" }) && <Banner variant="destructive" className="mx-4 my-2" action={<Button size="sm" variant="outline" onClick={() => void send({ type: "findChoices" })}>Retry</Button>}>Couldn’t load contacts</Banner>}
        {can(allow) && <button type="button" className={`${textLink} mx-4`} onClick={() => void send(allow)}>Allow Contacts access</button>}
        {can(settings) && <button type="button" className={`${textLink} mx-4`} onClick={() => void send(settings)}>Open Settings for Contacts access</button>}
        {noChoices(state) && <EmptyState title={looked === "" ? "No contacts with a number" : "No matching contacts"} />}
        {state.choices > 0 && (
          <ul aria-label="Contacts" data-alpha-messages-contact-picker>
            {choices.flatMap((contact) => contact.phones.map((phone) => (
              <li key={`${contact.id}:${phone}`}>
                <button type="button" className={contactRow} aria-label={contact.name} aria-description={phone} disabled={to.length === 1 && !can(choice(false))} onClick={() => {
                  if (to.length === 1) open([phone], false);
                  else find([...to.slice(0, -1), phone].join(", "));
                }}>
                  <Avatar name={contact.name} aria-hidden className="size-11 text-base font-bold" />
                  <span className="min-w-0 flex-1 truncate text-md font-semibold">{contact.name}</span>
                  <span className="shrink-0 text-sm text-muted-foreground tabular-nums">{displayNumber(phone)}</span>
                </button>
              </li>
            )))}
          </ul>
        )}
        {can({ type: "loadMoreChoices" }) && <button type="button" className={`${textLink} mx-4`} onClick={() => void send({ type: "loadMoreChoices" })}>More contacts</button>}
      </div>
      <CommsBar runtime={runtime} />
    </>
  );
}

function bindNewMessageMore({
  button, runtime, inputRef, saves, state, kept, choices, rows, thinMore, draftWitness, readNewDraft, readyPicker,
}: {
  readonly button: HTMLButtonElement | null;
  readonly runtime: MessagesProps["runtime"];
  readonly inputRef: { readonly current: HTMLInputElement | null };
  readonly saves: { snapshot(): NewTextSave | undefined };
  readonly state: MessagesState;
  readonly kept: { readonly revision: number; readonly body: string; readonly recipients: string; readonly pictures: ReadonlyArray<unknown> };
  readonly choices: ReadonlyArray<unknown>;
  readonly rows: ReadonlyArray<{ readonly contact: { readonly id: string }; readonly phone: string }>;
  readonly thinMore: boolean;
  readonly draftWitness: string | undefined;
  readonly readNewDraft: () => { readonly revision: number; readonly body: string; readonly recipients: string; readonly pictures: ReadonlyArray<unknown> };
  readonly readyPicker: (page: MessagesState) => boolean;
}) {
  if (!button || !thinMore || draftWitness === undefined) return;
  return suiteScreenDestination(button, () => {
    const panel = button.closest("[data-alpha-messages-draft-visit]");
    const viewport = button.closest("[data-alpha-messages-picks]");
    const list = viewport?.querySelector("[data-alpha-messages-contact-picker]");
    const to = inputRef.current;
    if (!panel || !viewport || !list || !to) return undefined;
    const retainsDraft = () => {
      const draft = readNewDraft();
      return inputRef.current === to && panel.contains(to) && to.value === "" && saves.snapshot() === undefined
        && panel.getAttribute("data-alpha-draft-revision") === draftWitness && draft.recipients === "" && draft.pictures.length === 0
        && draft.revision === kept.revision && draft.body === kept.body;
    };
    const before = currentMessages(runtime);
    const readChoices = () => runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.get()));
    const held = readChoices();
    if (!retainsDraft() || !readyPicker(before) || !before.moreChoices || before.picker.ticket !== state.picker.ticket
      || held.typed !== "" || held.choicesNext === undefined || held.choices !== choices || before.choices !== choices.length
      || list.children.length !== rows.length) return undefined;
    const prefix = Array.from(list.children);
    return (anchor) => {
      const after = currentMessages(runtime);
      const arrived = readChoices();
      const shown = arrived.choices.flatMap((contact) => contact.phones.map((phone) => ({ contact, phone })));
      const more = viewport.querySelector("[data-alpha-messages-more-contacts]");
      return anchor === panel && panel.contains(viewport) && viewport.contains(list) && retainsDraft() && readyPicker(after)
        && after.picker.ticket === before.picker.ticket + 1 && arrived.typed === "" && after.choices === arrived.choices.length
        && list.children.length === shown.length
        && rows.every(({ contact, phone }, index) => shown[index]?.contact.id === contact.id && shown[index].phone === phone && list.children[index] === prefix[index])
        && (after.moreChoices ? more !== null && shown.length > prefix.length && arrived.choicesNext !== undefined && arrived.choicesNext !== held.choicesNext
          : more === null && arrived.choicesNext === undefined);
    };
  }, `${draftWitness}:${state.picker.ticket}`);
}

function bindNewMessageBack({ button, runtime, saves, fresh, draftWitness, sameDraft }: {
  readonly button: HTMLButtonElement | null;
  readonly runtime: MessagesProps["runtime"];
  readonly saves: { snapshot(): NewTextSave | undefined };
  readonly fresh: MessagesState["newDraft"];
  readonly draftWitness: string | undefined;
  readonly sameDraft: (page: MessagesState) => boolean;
}) {
  if (!button || draftWitness === undefined) return;
  return suiteScreenDestination(button, () => {
    const root = button.closest("[data-alpha-messages]");
    const source = button.closest("[data-alpha-messages-draft-visit]");
    const before = currentMessages(runtime);
    if (!root || !source || !sameDraft(before) || before.newDraft.picking !== fresh.picking || saves.snapshot() !== undefined) return undefined;
    return (anchor) => {
      if (anchor.closest("[data-alpha-messages]") !== root) return false;
      const after = currentMessages(runtime);
      return fresh.picking
        ? anchor === source && sameDraft(after) && !after.newDraft.picking
        : !source.isConnected && after.newDraft.visit === fresh.visit && after.list.ticket === before.list.ticket + 1
          && anchor.getAttribute("data-alpha-messages-list-visit") === messagesListVisit(after);
    };
  }, draftWitness);
}

/**
 * The owner's New message: its recipients as tags over the contacts the phone holds now, and its own draft below.
 * Each tag is a contact's name, or the number no contact holds; the contacts are read again whenever To opens.
 */
function NewMessage({ runtime, messages: { state, can, send }, handoff, discardHandoff }: MessagesProps & HandoffProps & { messages: MessagesUI }) {
  const composer = useComposer(runtime);
  const texts = useTexts(runtime);
  const standalone = use(StandaloneView) === "Messages";
  const [queryDraft, setQueryDraft] = useState(() => ({ text: typedOf(texts.snapshot()), revision: 0 }));
  const { text: query, revision: queryRevision } = queryDraft;
  const setQuery = (text: string) => setQueryDraft((old) => old.text === text ? old : { text, revision: old.revision + 1 });
  const [selected, setSelected] = useState<string>();
  const [saves] = useState(() => externalStore<NewTextSave | undefined>(undefined));
  const textSave = useStore(saves);
  const inputRef = useRef<HTMLInputElement>(null);
  const messageRef = useRef<HTMLTextAreaElement>(null);
  const choices = useStore(texts, choicesOf);
  const looked = useStore(texts, typedOf);
  const fresh = state?.pane === "New" ? state.newDraft : undefined;
  const contactsAllowed = state?.book.grant === "Granted";
  const { names } = useNewRecipientTitle(runtime, fresh, contactsAllowed);
  const prefill = fresh !== undefined && handoff !== undefined && "visit" in handoff && handoff.visit === fresh.visit ? handoff : undefined;
  const textIsSaved = useCallback(() => saves.snapshot() === undefined && prefill === undefined, [saves, prefill]);
  const showSave = saves.set;
  // spec/app/messages/index.md, "The owner can write before choosing To, then adjust To without moving or losing the message"
  const flushText = async (visit: number) => {
    let saving = saves.snapshot();
    while (saving?.status === "Saving") {
      const { body, to } = saving.edit;
      const edit = { ...(body === undefined ? {} : { body }), ...(to === undefined ? {} : { recipients: to }) };
      const saved = await runtime.runPromise(editNewMessage(visit, edit)).catch(() => false);
      const latest = saves.snapshot();
      if (latest === undefined) return;
      if (!saved) {
        showSave({ ...latest, status: "Failed" });
        return;
      }
      const remaining = { body: latest.edit.body === body ? undefined : latest.edit.body, to: latest.edit.to === to ? undefined : latest.edit.to };
      saving = remaining.body === undefined && remaining.to === undefined ? undefined : { status: "Saving", edit: remaining };
      showSave(saving);
    }
  };
  const saveText = (visit: number, edit: NewTextEdit) => {
    const previous = saves.snapshot();
    showSave({ status: "Saving", edit: { ...previous?.edit, ...edit } });
    if (previous?.status !== "Saving") void flushText(visit);
  };
  if (!state || !fresh) return null;
  const editable = !composer.state || !newDraftHeld(composer.state, fresh.revision);
  const readNewDraft = () => runtime.runSync(Effect.flatMap(Drafts, (drafts) => drafts.newDraft()));
  const kept = readNewDraft();
  const chosen = messageRecipients(textSave?.edit.to ?? prefill?.address ?? kept.recipients);
  const picked = (number: string) => chosen.some((one) => sameNumber(one, number));
  const holder = (number: string) => choices.find((contact) => contact.phones.some((phone) => sameNumber(phone, number)));
  const named = (number: string) => names.get(number) || holder(number)?.name;
  const tags = chosen.map((number) => {
    const name = named(number);
    return { key: number, label: name || displayNumber(number), contact: Boolean(name), ...(name ? { detail: displayNumber(number) } : {}) };
  });
  const showList = fresh.picking || chosen.length === 0;
  const openContacts = { type: "openNewContacts", visit: fresh.visit } as const;
  const closeContacts = { type: "closeNewContacts", visit: fresh.visit } as const;
  const loadMore = { type: "loadMoreChoices" } as const;
  const lookFor = (text: string, typing: boolean) => {
    runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.set({ typed: text.trim() })));
    const find = typing ? { type: "typeChoices", now: untimed } as const : { type: "findChoices" } as const;
    if (can(openContacts)) void send(openContacts);
    else if (can(find)) void send(find);
  };
  const search = (text: string, typing: boolean) => {
    setQuery(text);
    setSelected(undefined);
    lookFor(text, typing);
  };
  const address = (numbers: ReadonlyArray<string>) => {
    if (!editable) return;
    if (prefill !== undefined) discardHandoff();
    setSelected(undefined);
    saveText(fresh.visit, { to: recipientList(numbers) });
  };
  // spec/app/messages/index.md, "To takes a number once, up to the phone's limit, and says when it is full"
  const add = (...numbers: ReadonlyArray<string>) => {
    const { to, left } = numbers.reduce<{ to: ReadonlyArray<string>; left: ReadonlyArray<string> }>((so, number) => {
      const already = so.to.some((one) => sameNumber(one, number));
      if (addsRecipient(so.to.length, MMS_MAX_RECIPIENTS, already)) return { ...so, to: [...so.to, number] };
      return already ? so : { ...so, left: [...so.left, number] };
    }, { to: chosen, left: [] });
    if (to.length > chosen.length) address(to);
    const rest = left.join(", ");
    if (rest !== "" || query !== "") {
      setQuery(rest);
      lookFor(rest, false);
    } else if (can(openContacts)) void send(openContacts);
  };
  const remove = (number: string) => address(chosen.filter((one) => one !== number));
  const typedNumber = messageRecipients(query).length === 1 && !/,/.test(query) ? messageRecipients(query)[0] : undefined;
  const rows = choices.flatMap((contact) => contact.phones.map((phone) => ({ contact, phone, on: picked(phone) })));
  const commit = (text: string) => {
    const parts = text.split(/[,;]/u).map((part) => part.trim()).filter((part) => part !== "");
    const numbers = parts.flatMap((part) => messageRecipients(part).slice(0, 1));
    const first = state.picker.status === "Loaded" && looked === parts[0] ? rows.find((row) => !row.on) : undefined;
    if (parts.length > 0 && numbers.length === parts.length) add(...numbers);
    else if (parts.length === 1 && first !== undefined) add(first.phone);
    else search(text.replace(/[,;]\s*$/u, ""), false);
  };
  const typing = (text: string) => {
    if (/[,;]/u.test(text)) commit(text);
    else search(text, true);
  };
  const thinDraft = standalone && state.front && editable && handoff === undefined && textSave === undefined;
  const draftWitnessAt = (revision: number) => `${fresh.visit}:${revision}:${fresh.picking}:${queryRevision}`;
  const draftWitness = thinDraft ? draftWitnessAt(fresh.revision) : undefined;
  const isUnaddressedTextDraft = (draft: typeof kept) => draft.recipients === "" && draft.pictures.length === 0;
  const thinBody = thinDraft && fresh.recipient === 0 && query === "" && kept.revision === fresh.revision && kept.body === "" && isUnaddressedTextDraft(kept);
  const sameDraft = (page: MessagesState) => page.front && page.pane === "New"
    && page.newDraft.visit === fresh.visit && page.newDraft.revision === fresh.revision;
  const readyPicker = (page: MessagesState) => sameDraft(page) && page.newDraft.picking === fresh.picking && page.newDraft.recipient === 0
    && page.picker.status === "Loaded" && page.book.grant === "Granted";
  const thinPicker = thinDraft && query === "" && kept.revision === fresh.revision && isUnaddressedTextDraft(kept) && readyPicker(state);
  const thinMore = thinPicker && can(loadMore) && rows.length > 0;
  const bindTo: RefCallback<HTMLInputElement> = (input) => {
    inputRef.current = input;
    if (!input || !thinDraft) return;
    const live = () => input.isConnected && inputRef.current === input && sameDraft(currentMessages(runtime)) && saves.snapshot() === undefined;
    const detach = bindScreenFill(input, (value) => /[,;]/u.test(value) || value.length > input.maxLength || !live() ? undefined : {
      apply: () => typing(value),
      confirmed: () => live() && input.value === value,
    });
    return () => { detach(); if (inputRef.current === input) inputRef.current = null; };
  };
  const bindBody: RefCallback<HTMLTextAreaElement> = (field) => {
    messageRef.current = field;
    if (!field || !thinBody || draftWitness === undefined) return;
    const detach = bindScreenFill(field, (value) => {
      const panel = field.closest("[data-alpha-messages-draft-visit]");
      const to = inputRef.current;
      const here = () => panel?.contains(field) === true && to !== null && panel.contains(to)
        && messageRef.current === field && inputRef.current === to && field.isConnected && to.value === "" && saves.snapshot() === undefined;
      const ready = () => {
        if (!here() || panel?.getAttribute("data-alpha-draft-revision") !== draftWitness || field.readOnly || field.value !== "") return false;
        const live = currentMessages(runtime);
        const draft = readNewDraft();
        return sameDraft(live) && live.newDraft.recipient === 0 && live.newDraft.picking === fresh.picking
          && draft.revision === fresh.revision && draft.body === "" && isUnaddressedTextDraft(draft)
          && !liveCall(runtime.runSync(Effect.flatMap(PhoneMachine, (machine) => machine.get())));
      };
      if (value.trim() === "" || value.length > field.maxLength || !ready()) return undefined;
      let saved = false;
      return {
        retainedField: true,
        apply: () => { void runtime.runPromise(editNewMessage(fresh.visit, { body: value }, { revision: fresh.revision, picking: fresh.picking }, Effect.sync(ready)))
          .then((result) => { saved = result; }, () => undefined); },
        confirmed: () => {
          if (!saved || !here() || field.value !== value || panel?.getAttribute("data-alpha-draft-revision") !== draftWitnessAt(fresh.revision + 1)) return false;
          const live = currentMessages(runtime);
          const draft = readNewDraft();
          return live.front && live.pane === "New" && live.newDraft.visit === fresh.visit && live.newDraft.picking === fresh.picking
            && live.newDraft.recipient === 0 && live.newDraft.revision === fresh.revision + 1
            && draft.revision === live.newDraft.revision && draft.body === value && isUnaddressedTextDraft(draft);
        },
      };
    });
    return () => { detach(); if (messageRef.current === field) messageRef.current = null; };
  };
  const bindMore: RefCallback<HTMLButtonElement> = (button) => bindNewMessageMore({
    button, runtime, inputRef, saves, state, kept, choices, rows, thinMore, draftWitness, readNewDraft, readyPicker,
  });
  const bindBack: RefCallback<HTMLButtonElement> = (button) => bindNewMessageBack({
    button, runtime, saves, fresh, draftWitness, sameDraft,
  });
  // spec/app/messages/index.md, "Backspace in an empty To field selects the last tag, and a second Backspace removes it"
  const pressed = (key: "Backspace" | "Other") => {
    const change = tagChangeAfter(tags.length, selected !== undefined, query !== "", key === "Backspace" ? "Backspace" : "OtherKey");
    switch (change) {
      case "SelectLastTag": setSelected(tags.at(-1)?.key); break;
      case "RemoveSelectedTag": if (selected !== undefined) remove(selected); break;
      case "UnselectTag": setSelected(undefined); break;
      case "KeepTags": break;
      default: { const _exhaustive: never = change; return _exhaustive; }
    }
  };
  const full = toIsFull(chosen.length, MMS_MAX_RECIPIENTS);
  const offerTyped = !full && typedNumber !== undefined && !picked(typedNumber) && !rows.some((row) => sameNumber(row.phone, typedNumber));
  const allow = { type: "allow", need: "ContactsAccess" } as const;
  const settings = { type: "goToSettings", need: "ContactsAccess" } as const;
  return (
    <div className="flex min-h-0 flex-1 flex-col" data-alpha-suite-layer={thinDraft ? messagesDraftLayer : undefined}
      data-messages-return={state.front && editable && handoff === undefined && textSave === undefined
        ? `${fresh.visit}:${fresh.revision}:${queryRevision}` : undefined}
      data-recipient-picker={fresh.picking ? "open" : "closed"}
      data-alpha-draft-revision={draftWitness} data-alpha-messages-draft-visit={thinDraft ? fresh.visit : undefined}
      data-alpha-suite-ready={thinPicker ? loadedContacts : undefined}>
      <header data-alpha-navigation-header className={cn(header, "items-start pr-3 pb-2", messagesTop)}>
        {can({ type: "back" }) && <Button variant="ghost" size="icon" aria-label="Back" disabled={textSave?.status === "Saving"}
          ref={thinDraft ? bindBack : undefined} data-alpha-suite-control={thinDraft ? fresh.picking ? messagesDraftLayer : messagesListLayer : undefined}
          onClick={() => void send({ type: "back" })}><ChevronLeft /></Button>}
        <RecipientField tags={tags} selected={selected} query={query} placeholder="Name or number" readOnly={!editable}
          inputRef={thinDraft ? bindTo : inputRef} screenControl={thinDraft}
          onQuery={typing}
          onSelect={(key) => { setSelected(key); inputRef.current?.focus(); }}
          onRemove={remove} onKey={pressed} onCommit={commit}
          onFocus={() => { if (can(openContacts)) { runtime.runSync(Effect.flatMap(Inbox, (inbox) => inbox.set({ typed: query.trim() }))); void send(openContacts); } }} />
      </header>
      {full && <p role="status" className={`${notice} px-3`}>{`To is full: a group message goes to at most ${MMS_MAX_RECIPIENTS} people`}</p>}
      <div data-alpha-messages-picks className="min-h-0 flex-1 touch-pan-y overflow-y-auto overscroll-contain pb-2">
        {showList && <>
          {offerTyped && typedNumber !== undefined && <button type="button" className={contactRow} onClick={() => add(typedNumber)}>
            <span aria-hidden className="flex size-11 shrink-0 items-center justify-center rounded-full bg-foreground text-background"><MessageSquare className="size-5" /></span>
            <span className="min-w-0 flex-1 truncate text-md font-semibold">{`Text ${displayNumber(typedNumber)}`}</span>
          </button>}
          {state.picker.status === "Loading" && rows.length === 0 && <div className="flex justify-center py-4"><Spinner size="sm" label="Loading contacts" /></div>}
          {state.picker.status === "Failed" && can({ type: "findChoices" }) && <Banner variant="destructive" className="mx-4 my-2" action={<Button size="sm" variant="outline" onClick={() => void send({ type: "findChoices" })}>Retry</Button>}>Couldn’t load contacts</Banner>}
          {can(allow) && <button type="button" className={`${textLink} mx-4`} onClick={() => void send(allow)}>Allow Contacts access</button>}
          {can(settings) && <button type="button" className={`${textLink} mx-4`} onClick={() => void send(settings)}>Open Settings for Contacts access</button>}
          {noChoices(state) && !offerTyped && <EmptyState title={looked === "" ? "No contacts with a number" : "No matching contacts"} />}
          {state.choices > 0 && (
            <ul aria-label="Contacts" data-alpha-messages-contact-picker data-screen-withheld={standalone ? "" : undefined}>
              {rows.map(({ contact, phone, on }) => (
                <li key={`${contact.id}:${phone}`}>
                  <button type="button" className={contactRow} aria-pressed={on} aria-label={contact.name} aria-description={displayNumber(phone)} disabled={!editable || full && !on}
                    onClick={() => (on ? remove(chosen.find((one) => sameNumber(one, phone)) ?? phone) : add(phone))}>
                    <Avatar name={contact.name} aria-hidden className="size-11 text-base font-bold" />
                    <span className="min-w-0 flex-1 truncate text-md font-semibold">{contact.name}</span>
                    <span className="shrink-0 text-sm text-muted-foreground tabular-nums">{displayNumber(phone)}</span>
                    {on && <Check aria-hidden className="size-5 shrink-0 text-primary" />}
                  </button>
                </li>
              ))}
            </ul>
          )}
          {can(loadMore) && <button type="button" className={`${textLink} mx-4`} data-alpha-messages-more-contacts=""
            ref={thinMore ? bindMore : undefined} data-alpha-suite-control={thinMore ? messagesDraftLayer : undefined}
            data-alpha-suite-ready={thinMore ? loadedContacts : undefined} onClick={() => void send(loadMore)}>More contacts</button>}
        </>}
      </div>
      <NewMessageDock runtime={runtime} scope={fresh} contactsAllowed={contactsAllowed} draft={kept} textarea={messageRef}
        screenBody={thinBody ? bindBody : undefined} labels={tags.map((tag) => tag.label)}
        body={textSave?.edit.body ?? kept.body} saveStatus={textSave?.status ?? (prefill?.phase === "Saving" ? "Saving" : prefill?.phase === "SaveFailed" ? "Failed" : undefined)} textIsSaved={textIsSaved}
        onFocus={() => {
          if (typedNumber !== undefined) add(typedNumber);
          setSelected(undefined);
          if (can(closeContacts) && (chosen.length > 0 || typedNumber !== undefined)) void send(closeContacts);
        }}
        addressing={query.trim() !== ""}
        closeContacts={() => can(closeContacts) ? send(closeContacts) : Promise.resolve()}
        onBody={(body) => saveText(fresh.visit, { body })}
        onRetrySave={() => {
          if (textSave?.status === "Failed") saveText(fresh.visit, {});
          else if (prefill?.phase === "SaveFailed") void runtime.runPromise(retryMessageHandoff(prefill)).catch(() => false);
        }} />
    </div>
  );
}

// spec/app/assistant/index.md, "Story: Ask Alpha something"; spec/app/assistant/index.md, "Story: Stop a reply"; spec/app/assistant/chats.md, "Story: Find my conversations"; spec/app/assistant/reply.md, "Story: Hear a brief acknowledgment and still get the whole answer"
import {
  Alert, AssistantCard, AssistantCardFrame, AssistantDeviceReceipt, AssistantTranscript, Button, Sheet, SheetContent, SmsReviewCard, Textarea,
  type AssistantTurnNoteProps,
} from "@repo/ui";
import type { MapsCard } from "@elizaos/plugin-maps-client";
import { Effect } from "effect";
import { FileText } from "lucide-react";
import { type FormEvent, type ReactNode, memo, useCallback, useId, useMemo } from "react";
import { type Conversation as Talking, Machine as ConversationMachine } from "../../gen/app__assistant.effect.vibe";
import { askable, inFlight, pending } from "../../gen/app__assistant.ts";
import { useMachine as useConversation } from "../../gen/app__assistant.react.ts";
import { loading as pageLoading, sendResumesFollowing } from "../../gen/app__assistant__chats.ts";
import { useMachine as useChats } from "../../gen/app__assistant__chats.react.ts";
import { useMachine as useCards } from "../../gen/app__assistant__cards.react.ts";
import { offerShown, reviewCardAnchor } from "../../gen/app__assistant__cards.ts";
import { type Composer as Writing, type Event as ComposerEvent, Machine as ComposerMachine } from "../../gen/app__assistant__composer.effect.vibe";
import { enabled as composerAllows, textLimit } from "../../gen/app__assistant__composer.ts";
import { useMachine as useComposer } from "../../gen/app__assistant__composer.react.ts";
import { live as replyLive, liveAddsToHistory } from "../../gen/app__assistant__reply.ts";
import { useMachine as useReply } from "../../gen/app__assistant__reply.react.ts";
import { Machine as ShellMachine, showing } from "../../gen/app__shell.effect.vibe";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { shownInAskAlpha } from "../../gen/app__calendar__agent.ts";
import { AskedRequest, asked, boundIn, filedBy } from "../calendar/asked.ts";
import { displayNumber } from "../comms/index.vibe";
import { handToMaps } from "../maps/handoff.ts";
import type { EmailDraftOffer } from "../inbox/handoff.vibe";
import { useStore } from "../runtime/ui.tsx";
import type { AssistantProps } from "./Assistant.tsx";
import { freedom, holds } from "./assistant.vibe";
import { EmailDraftReview } from "./EmailDraftReview.tsx";
import { useMessageRows, useSeen } from "./history.tsx";
import { type MediaCard, type MediaNote, MediaReview, namedReviewQuery } from "./media-review.vibe";
import { holdMessagePress } from "./message-actions.vibe";
import { ReplyFailure, UntoldSteps } from "./ReplyFailure.tsx";
import {
  actionsOf, actionUnits, type RecordingSummary, reviewRecordingSummary, saveRecordingSummary, summaryActions, summaryUnits,
} from "./recording-summary.vibe";
import { type Attached, type Line, type Seen, Talk } from "./talk.vibe";
import { replyBlocks } from "./words.ts";

const emptyLines: readonly Line[] = [];
const settings = { type: "openView", view: "Settings" } as const;
const maps = { type: "openView", view: "Maps" } as const;
export const back = { type: "goBack" } as const;
const check = { type: "checkForReply" } as const;

function turnOf(talking: Talking, label: string, writing: boolean, live: boolean): AssistantTurnNoteProps["status"] | undefined {
  const { turn, check } = talking;
  if (turn.stopping) return "stopping";
  if (check === "Aborting" || talking.recheck.status === "Loading") return "checking";
  if (check === "Finished") return "finished";
  if (check === "StoppedForSure") return "stopped";
  if (check === "NotRecorded") return "neverArrived";
  if (check === "LookLater") return "lookLater";
  if (turn.send.outcome === "Recorded" || turn.send.outcome === "Sent") return "sending";
  // spec/app/assistant/reply.md, "The planning label shows until the first settled text, and provisional text is neither shown nor spoken": a reply still being written with neither text shown nor a label shows as replying.
  if (turn.reply === "Streaming") return label !== "" || (!writing && live) ? "replying" : undefined;
  if (turn.reply === "Broken") return "cutOff";
  if (turn.reply === "Stopped") return "stopped";
  if (turn.send.outcome === "Unknown") return "unknown";
  return undefined;
}

function DeviceReview({ runtime, card }: { runtime: AssistantProps["runtime"]; card: MediaCard }) {
  const decide = (approve: boolean, confirmation?: "Tap") => void runtime.runPromise(Effect.flatMap(MediaReview, (review) => review.decide(card, approve, confirmation)));
  const deciding = card.decision === "Deciding";
  const unavailable = card.decision === "Unconfirmed";
  const text = card.operation.type === "sms_send" ? { body: card.operation.body, recipients: card.operation.recipients }
    : card.operation.type === "sms_compose" && card.composeLine !== undefined
      ? { body: card.operation.body ?? "", recipients: card.phone?.tag === "Exact" ? [card.phone.selected.number]
        : "target" in card.operation && card.operation.target.kind === "number" ? [card.operation.target.number] : [] }
      : undefined;
  const line = card.sms?.subscription ?? card.composeLine?.subscription;
  const textCard = text !== undefined && card.phone?.tag !== "Choices" && card.phone?.tag !== "Unavailable" && card.notice === undefined;
  const decisionCard = text === undefined && card.phone?.tag !== "Choices" && card.phone?.tag !== "Unavailable" && card.notice === undefined;
  return (
    <div className="grid gap-2" aria-busy={deciding}>
      {card.phone?.tag === "Choices" ? (
        <div role="group" aria-label="Choose a phone number" className="grid gap-2 rounded-sheet bg-secondary p-3">
          <p className="font-semibold">Choose a number for {namedReviewQuery(card.operation)}</p>
          {card.phone.options.map((choice, index) => (
            <Button key={`${choice.contact}\n${choice.number}`} variant="ghost" className="h-auto min-h-11 justify-start text-left whitespace-normal" disabled={card.decision !== undefined}
              onClick={() => void runtime.runPromise(Effect.flatMap(MediaReview, (review) => review.choosePhone(card, index)))}>
              {choice.name} · {displayNumber(choice.number)}
            </Button>
          ))}
          {card.phone.more && <p className="text-sm text-muted-foreground">More contacts matched</p>}
        </div>
      ) : card.phone?.tag === "Unavailable" ? (
        <Alert role="status">{card.phone.reason}</Alert>
      ) : card.notice !== undefined ? (
        <Alert role="status">{`${card.title}: ${card.detail}. ${card.notice}`}</Alert>
      ) : text !== undefined ? (
        <SmsReviewCard review={card.id} body={text.body}
          to={card.phone?.tag === "Exact" ? card.phone.selected.name : card.recipientName ?? text.recipients.map(displayNumber).join(", ")}
          number={card.phone?.tag === "Exact" ? displayNumber(card.phone.selected.number) : card.recipientName !== undefined ? text.recipients.map(displayNumber).join(", ") : undefined}
          note={line === undefined ? undefined : `SIM ${line.slot + 1} · ${line.displayName}`}
          sendDisabled={deciding || unavailable} declineDisabled={deciding}
          onSend={(event) => decide(true, event.nativeEvent.isTrusted ? "Tap" : undefined)} onDecline={unavailable ? undefined : () => decide(false)} />
      ) : (
        <AssistantCard card={{ kind: "decision", variant: "proposal", title: card.title, detail: card.detail, waiting: deciding, action: card.operation.type === "sms_compose" ? "Open draft" : card.operation.type === "browser_navigate" ? "Open" : "Approve",
          ...(unavailable ? {} : { onDecline: () => decide(false), declineDisabled: deciding }) }}
          onHandOn={unavailable ? undefined : () => decide(true)} />
      )}
      {card.reasked && card.operation.type === "browser_navigate" && !unavailable && (
        <p role="status" className="text-sm text-muted-foreground">Tap Open to open this page.</p>
      )}
      {unavailable
        ? <Alert role="status">Decision unconfirmed · Check Activity</Alert>
        : !textCard && !decisionCard && <Button className="justify-self-end" variant="ghost" disabled={deciding} onClick={() => decide(false)}>Decline</Button>}
    </div>
  );
}

// spec/app/assistant/cards.md, "The owner reviews the summary before it can be saved"
function RecordingSummaryReview({ runtime, offer }: { runtime: AssistantProps["runtime"]; offer: RecordingSummary }) {
  const card = useCards(offer.runtime);
  const formId = useId();
  const headingId = useId();
  const actionItemsId = useId();
  const dismiss = { type: "dismissSummary" } as const;
  const dismissReview = () => { if (card.can(dismiss)) void card.send(dismiss); };
  const outcome = card.state?.save.outcome;
  const message = card.state?.settled ? "Recording unavailable"
    : outcome === "Confirmed" ? "Saved to Notes"
    : outcome === "Unknown" ? "Save unconfirmed · Check Notes"
    : outcome === "Sent" ? "Saving…"
    : outcome === "Refused" ? "Couldn’t save" : undefined;
  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!card.can({ type: "saveToNotes" })) return;
    const values = new FormData(event.currentTarget);
    const summary = values.get("summary");
    const actions = values.get("actions");
    if (typeof summary !== "string" || typeof actions !== "string") return;
    if (summary.trim() === "") {
      const field = event.currentTarget.elements.namedItem("summary");
      if (field instanceof HTMLTextAreaElement) {
        field.setCustomValidity("Enter a summary.");
        field.reportValidity();
      }
      return;
    }
    const field = event.currentTarget.elements.namedItem("actions");
    const items = actionsOf(actions);
    if (items.length > summaryActions || items.some((item) => item.length > actionUnits)) {
      if (field instanceof HTMLTextAreaElement) {
        field.setCustomValidity(`Use up to ${summaryActions} lines of ${actionUnits} characters each.`);
        field.reportValidity();
      }
      return;
    }
    void runtime.runPromise(saveRecordingSummary(offer, summary, actions));
  };
  return <>
    {card.state && <AssistantCardFrame icon={<FileText />} title="Review summary note" detail={offer.source.title}
      settled={card.state.settled || outcome === "Confirmed" || outcome === "Unknown"}
      onOpen={card.can({ type: "reviewSummary" }) ? () => void runtime.runPromise(reviewRecordingSummary(offer)) : undefined}>
      {message && <p role="status" className="text-sm text-muted-foreground">{message}</p>}
    </AssistantCardFrame>}
    <Sheet open={card.state?.reviewing === true} onOpenChange={(open) => { if (!open) dismissReview(); }}>
      <SheetContent title="Review recording summary" description={offer.source.title} actions={<>
        <Button variant="secondary" onClick={dismissReview}>Cancel</Button>
        <Button type="submit" form={formId} disabled={!card.can({ type: "saveToNotes" })}>Save recording summary</Button>
      </>}>
        <form id={formId} onSubmit={submit} className="grid gap-3">
          <label htmlFor={headingId} className="grid gap-1.5 text-sm font-medium">
            Summary
            <Textarea id={headingId} aria-label="Summary" name="summary" defaultValue={offer.words} maxLength={summaryUnits} required
              onInput={(event) => event.currentTarget.setCustomValidity("")} />
          </label>
          <label htmlFor={actionItemsId} className="grid gap-1.5 text-sm font-medium">
            Action items
            <Textarea id={actionItemsId} aria-label="Action items" name="actions" placeholder="One action per line" maxLength={summaryActions * (actionUnits + 1)}
              onInput={(event) => event.currentTarget.setCustomValidity("")} />
          </label>
        </form>
      </SheetContent>
    </Sheet>
  </>;
}

/**
 * Whether the composer reads the same to the transcript: the fields its rows' quote and edit-again guards, a share
 * answer's edit, the turn's check and the conversation's freedom read. Typing changes them only when the box fills or
 * empties or a save of the draft starts or ends, so for most keystrokes the transcript keeps the composer it last drew.
 */
const sameForRows = (before: Writing | undefined, after: Writing | undefined) => before === after || (before !== undefined && after !== undefined
  && before.slot === after.slot && before.away === after.away && before.editor.text === after.editor.text && before.unsettled === after.unsettled && holds(before) === holds(after));
const whole = (writing: Writing | undefined) => writing;
/** Whether the turn's reply is still being written: neither settled nor ended. */
const writingLive = (reply: Parameters<typeof replyLive>[0] | undefined) => reply !== undefined && replyLive(reply);
/** The board's words the transcript draws: never what is typed, so a keystroke leaves it alone. */
const shownSeen = (seen: Seen) => ({
  pages: seen.pages, reply: seen.reply, replyUntold: seen.replyUntold, label: seen.label, failure: seen.failure,
  media: seen.media, mediaNotes: seen.mediaNotes, recordingSummary: seen.recordingSummary, emailDrafts: seen.emailDrafts,
});

// spec/app/assistant/cards.md, "A pending phone-step review card stays anchored to the turn that offered it"
function mediaAnchor(card: MediaCard, drawn: ReadonlyArray<{ readonly id: string; readonly author: "owner" | "alpha" }>): string | undefined {
  const offerReply = card.offeredBy?.reply;
  const offerReplyDrawn = offerReply !== undefined && drawn.some((row) => row.id === offerReply);
  const askedAt = drawn.findIndex((row) => row.id === card.message);
  const next = askedAt >= 0 ? drawn[askedAt + 1] : undefined;
  const requestReplyDrawn = next !== undefined && next.author === "alpha";
  switch (reviewCardAnchor(offerReplyDrawn, askedAt >= 0, requestReplyDrawn)) {
    case "OfferReply": return offerReply;
    case "RequestReply": return next?.id;
    case "RequestMessage": return card.message;
    case "TranscriptFoot": return undefined;
  }
}

interface LiveTranscriptProps extends Pick<AssistantProps, "runtime" | "messageActions" | "calendarReview"> {
  canReadAloud: boolean;
  onPreview?: (file: Attached) => void;
  /** Whether the conversation is open: its messages can be held and voice interim shows. */
  open: boolean;
  /** Whether the transcript is currently laid out on screen (including while dragging up from the bar). */
  visible?: boolean;
  interim: ReactNode;
  retry: () => void;
  /** Facts from the current screen shown in the transcript. */
  briefing: ReactNode;
  /** The card about the owner's draft, drawn last whatever the page's state. */
  standing: ReactNode;
}

/**
 * The conversation showing, with the reply being written and what stands under it. It reads only what it draws, so a
 * keystroke in the composer, which changes none of it, never draws it again.
 */
export const LiveTranscript = memo(function LiveTranscript({ runtime, messageActions, calendarReview, canReadAloud, onPreview, open, visible, interim, retry, briefing, standing }: LiveTranscriptProps) {
  const conversation = useConversation(runtime);
  const chats = useChats(runtime);
  const writing = useComposer(runtime, whole, sameForRows).state;
  const shell = useShell(runtime);
  const writingNow = useReply(runtime, writingLive).state;
  const board = useMemo(() => runtime.runSync(Effect.map(Talk, (talk) => talk.board)), [runtime]);
  const seen = useSeen(board, shownSeen);
  const replyWords = useMemo(() => replyBlocks(seen.reply, true).words, [seen.reply]);
  const [talking, shown] = [conversation.state, chats.state];
  const free = talking && shown && writing ? freedom(talking, writing, shown.chosen) : { replying: true, holding: true };
  const calendar = useStore(asked);
  const holdMessage = useCallback((held: () => void) => {
    const fiber = runtime.runFork(holdMessagePress(held));
    return () => fiber.interruptUnsafe();
  }, [runtime]);
  const page = shown === undefined || (shown.page.status === "Idle" && shown.chosen === 0) ? undefined : seen.pages.get(shown.page.ticket);
  const lines = page?.lines ?? emptyLines;
  const later = page?.bounds?.later;
  const sendId = conversation.state?.turn.send.id;
  const newest = later === undefined;
  const following = useMemo(() => sendId === undefined ? undefined
    : { id: sendId, resumesAfter: (previous: number) => sendResumesFollowing(newest, previous, sendId) }, [newest, sendId]);
  const onSettingsPage = shell.state && showing(shell.state, "Settings") && shell.state.assistant !== "Bar" && shell.can(back);
  const settingsAction = shell.can(settings) ? settings : onSettingsPage ? back : undefined;
  const onSettings = useCallback(() => {
    if (settingsAction) void runtime.runPromiseExit(Effect.flatMap(ShellMachine, (machine) => machine.send(settingsAction)));
  }, [runtime, settingsAction]);
  const { send: sendChats } = chats;
  // spec/app/maps/index.md, "A map card in the conversation opens its place on the phone's map once Maps is on screen, never over navigation": a search card hands Maps its search; spec/app/assistant/chats.md, "A map card opens Maps once for the message it is in"
  const onOpenMaps = useCallback((card: MapsCard, message: number) => {
    void sendChats({ type: "openedMaps", message }).then((opened) => {
      if (opened._tag !== "Success") return;
      const query = card.kind === "places" || card.kind === "locate" ? card.query : undefined;
      handToMaps(query !== undefined && query.trim() !== "" ? query : undefined);
      void runtime.runPromiseExit(Effect.flatMap(ShellMachine, (machine) => machine.send(maps)));
    });
  }, [runtime, sendChats]);
  const mapsShowing = Boolean(shell.state && showing(shell.state, "Maps"));
  // spec/app/maps/index.md, "Story: Let the agent help with Maps"; spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
  const onChoose = useCallback((question: string, value: string) => {
    if (board.snapshot().typed.trim() !== "") return;
    const edit = { type: "edit", blank: false, long: value.length > textLimit } as const;
    const current = runtime.runSyncExit(Effect.all([Effect.flatMap(ComposerMachine, (machine) => machine.get()), Effect.flatMap(ConversationMachine, (machine) => machine.get())]));
    if (current._tag !== "Success" || !composerAllows(current.value[0], edit)) return;
    const answer = { type: "hold", askable: askable(current.value[1]) } as const;
    const send = (event: ComposerEvent) => runtime.runPromiseExit(Effect.flatMap(ComposerMachine, (machine) => machine.send(event)));
    void sendChats({ type: "answerQuestion", question }).then(async (taken) => {
      if (taken._tag !== "Success") return;
      board.type(value);
      await send(edit);
      board.hold(value);
      board.type("");
      const sent = await send(answer);
      if (sent._tag !== "Success") void sendChats({ type: "unanswered", question });
    });
  }, [board, runtime, sendChats]);
  const rows = useMessageRows({
    runtime, board, lines, later, chats: shown, writing, ...free, actions: messageActions, canReadAloud,
    settled: Boolean(talking && !inFlight(talking.turn) && !pending(talking)),
    onSettings: settingsAction ? onSettings : undefined,
    onPreview,
    onOpenMaps: shell.can(maps) || mapsShowing ? onOpenMaps : undefined,
    onChoose,
  });
  if (!talking || !shown || !writing) return null;
  const checkable = conversation.can(check) && !writing.unsettled && (talking.turn.send.outcome === "Unknown" || talking.turn.reply === "Stopped" || talking.check === "LookLater");
  // spec/app/assistant/chats.md, "Older or newer messages are read around a message of the conversation showing"
  const earlier = page?.bounds?.earlier;
  const readEarlier = { type: "scroll", around: board.numbered(earlier ?? "") } as const;
  const readLater = { type: "scroll", around: board.numbered(later ?? "") } as const;
  const told = turnOf(talking, seen.label, replyWords !== "", writingNow);
  const status = writing.unsettled && (told === "checking" || told === "lookLater") ? undefined : told;
  const onOpenLink = messageActions?.openLink;
  // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined"
  const writingReply = replyWords !== "" || seen.replyUntold.length > 0 ? [{
    id: "reply", author: "alpha", text: replyWords, onOpenLink,
    ...(seen.replyUntold.length === 0 ? {} : { children: <UntoldSteps untold={seen.replyUntold} /> }),
  } as const] : [];
  // spec/app/assistant/cards.md, "A pending phone-step review card stays anchored to the turn that offered it"
  const activeMedia = talking.context.sensitive ? [] : seen.media.filter((card) => card.conversation === shown.chosen && card.revision === talking.context.revision);
  const mediaRow = (card: MediaCard) => ({
    id: `media ${card.id}`, author: "alpha" as const, text: "", children: <DeviceReview runtime={runtime} card={card} />,
  });
  // spec/app/calendar/agent.md, "The card shows in Ask Alpha too, under the reply that filed its request, typed or spoken"
  const bound = boundIn(calendar, shown.chosen);
  const latestFiled = calendar.filed.some((one) => one.conversation === shown.chosen && one.message === lines.at(-1)?.id);
  const calendarCard = calendarReview !== undefined && !talking.context.sensitive && shownInAskAlpha(calendar.shown, bound !== undefined, latestFiled)
    ? [{ id: `calendar review ${bound ?? ""}`, author: "alpha" as const, text: "",
      children: <AskedRequest.Provider value={bound}>{calendarReview}</AskedRequest.Provider> }] : [];
  // spec/app/calendar/agent.md, "The card shows in Ask Alpha too, under the reply that filed its request, typed or spoken": how a change ended draws under the reply that filed it, as v119 kept each reply's own card, so it never reads as a later reply's; a filing reply that draws no row here keeps the outcome at the foot so it is never lost.
  const filer = calendar.shown === "ChangeEnded" ? filedBy(calendar, shown.chosen) : undefined;
  const drawn = [...rows.messages, ...(rows.messagesAfterLater ?? [])];
  const endedUnder = filer !== undefined && drawn.some((row) => row.id === filer) ? filer : undefined;
  const mediaAnchors = new Map(activeMedia.map((card) => [card.id, mediaAnchor(card, drawn)]));
  // spec/app/assistant/cards.md, "A phone step's result chip stands under the reply that offered it, and a reply that only offered the review gives way to it"
  const notes = talking.context.sensitive ? [] : seen.mediaNotes.filter((note) => note.conversation === shown.chosen);
  const currentConversationId = board.known(shown.chosen)?.record.id;
  const emailOffers = talking.context.sensitive ? [] : seen.emailDrafts.filter((item) =>
    currentConversationId !== undefined ? item.conversationId === currentConversationId : shown.chosen > 0 && item.conversation === shown.chosen);
  const emailRow = (item: EmailDraftOffer) => ({
    id: `email draft ${item.id}`,
    author: "alpha" as const,
    text: "",
    children: <EmailDraftReview runtime={runtime} board={board} offer={item} />,
  });
  const emailDrawn = (item: EmailDraftOffer) => drawn.some((row) => row.id === item.message);
  const offerDrawn = (note: MediaNote) => note.offer !== undefined && drawn.some((row) => row.id === note.offer?.reply);
  const receipt = (note: MediaNote) => ({ id: `media result ${note.offer?.card ?? "latest"}`, author: "alpha" as const, text: "", children: <AssistantDeviceReceipt text={note.text} /> });
  const under = (placed: typeof rows.messages) => activeMedia.length === 0 && notes.length === 0 && emailOffers.length === 0 && endedUnder === undefined ? placed : placed.flatMap((row) => {
    const anchoredMedia = activeMedia.filter((card) => mediaAnchors.get(card.id) === row.id).map(mediaRow);
    const chips = notes.filter((note) => offerDrawn(note) && note.offer?.reply === row.id);
    const emailCards = emailOffers.filter((item) => emailDrawn(item) && item.message === row.id).map(emailRow);
    const offer = chips.every((note) => note.offer === undefined || offerShown(note.offer.only, seen.media.some((card) => card.id === note.offer?.card), true));
    return [...(offer ? [row] : []), ...anchoredMedia, ...chips.map(receipt), ...emailCards, ...(row.id === endedUnder ? calendarCard : [])];
  });
  const unplacedMediaCards = activeMedia.filter((card) => mediaAnchors.get(card.id) === undefined).map(mediaRow);
  const unplacedEmailDrafts = emailOffers.filter((item) => !emailDrawn(item)).map(emailRow);
  const offer = seen.recordingSummary;
  const recordingSummary = offer !== undefined && !talking.context.sensitive && offer.conversation === shown.chosen
    && lines.some((line) => !line.mine && line.id === offer.message)
    ? [{ id: `recording summary ${offer.message}`, author: "alpha" as const, text: "",
      children: <RecordingSummaryReview runtime={runtime} offer={offer} /> }] : [];
  const mediaNote = notes.filter((note, at) => note.offer === undefined || (at === notes.length - 1 && !offerDrawn(note))).map(receipt);
  const failure = seen.failure;
  const liveFix = failure?.kind === "OutOfFunds" ? "FundingFix" : failure?.fix ?? "NoFix";
  const readAgain = failure?.messageId !== undefined && lines.some((line) => line.id === failure.messageId && line.failure === failure.kind);
  const failed = failure === undefined || (readAgain && !liveAddsToHistory(failure.kind, liveFix, failure.waitMs)) ? [] : [{ id: "failure", author: "alpha", text: "", children: <ReplyFailure kind={failure.kind} fix={liveFix} waitMs={failure.waitMs} cutOff={failure.cutOff} live onRetry={retry} onSettings={settingsAction ? onSettings : undefined} /> } as const];
  return (
    <AssistantTranscript
      className="flex-1"
      messages={under(rows.messages)}
      send={following}
      messagesAfterLater={rows.messagesAfterLater && under(rows.messagesAfterLater)}
      holdMessage={open ? holdMessage : undefined}
      briefing={briefing}
      liveMessages={[...writingReply, ...failed, ...unplacedMediaCards, ...unplacedEmailDrafts, ...(endedUnder === undefined ? calendarCard : []), ...mediaNote, ...recordingSummary]}
      standing={standing}
      interim={open && shown.around === 0 && !talking.context.sensitive ? interim : undefined}
      position={{ page: `${shown.chosen}/${shown.page.ticket}`, around: board.messageId(shown.around), earlier, later }}
      visible={visible ?? open}
      // spec/app/assistant/chats.md, "A conversation made new here shows what it holds while its page is read"
      status={pageLoading(shown) ? "loading" : shown.page.status === "Failed" ? "failed" : "loaded"}
      turn={status === undefined ? undefined : { status, label: seen.label === "" ? undefined : seen.label, onCheck: checkable ? () => void conversation.send(check) : undefined }}
      onRetry={chats.can({ type: "reread" }) ? () => void chats.send({ type: "reread" }) : undefined}
      onEarlier={earlier !== undefined && chats.can(readEarlier) ? () => void chats.send(readEarlier) : undefined}
      onLater={later !== undefined && chats.can(readLater) ? () => void chats.send(readLater) : undefined}
      onReturnToOriginal={chats.can({ type: "returnToOriginal", ...free }) ? () => void chats.send({ type: "returnToOriginal", ...free }) : undefined}
    />
  );
});

// spec/app/assistant/index.md, "Story: Ask Alpha something"; spec/app/assistant/index.md, "Story: Stop a reply"; spec/app/assistant/chats.md, "Story: Find my conversations"; spec/app/assistant/reply.md, "Story: Hear a brief acknowledgment and still get the whole answer"
import { openingReceipt, screenViewIds } from "./views.vibe";
import {
  Alert, AssistantCard, AssistantCardFrame, AssistantDeviceReceipt, AssistantSteps, AssistantTranscript, Button, Sheet, SheetContent, SmsReviewCard, Textarea,
  type AssistantTurnNoteProps,
} from "@repo/ui";
import type { MapsCard } from "@elizaos/plugin-maps-client";
import { Effect } from "effect";
import { ChevronRight, FileText, FileWarning } from "lucide-react";
import { type FormEvent, type ReactNode, memo, useCallback, useDeferredValue, useId, useMemo } from "react";
import type { Conversation as Talking } from "../../gen/app__assistant.effect.vibe";
import { askable, inFlight, pending } from "../../gen/app__assistant.ts";
import { useMachine as useConversation } from "../../gen/app__assistant.react.ts";
import { loading as pageLoading, making, sendResumesFollowing, unsure } from "../../gen/app__assistant__chats.ts";
import { useMachine as useChats } from "../../gen/app__assistant__chats.react.ts";
import { useMachine as useCards } from "../../gen/app__assistant__cards.react.ts";
import { draftDrawnAtFoot, offerShown, reviewCardAnchor, reviewShown } from "../../gen/app__assistant__cards.ts";
import { type Composer as Writing, type Event as ComposerEvent, Machine as ComposerMachine } from "../../gen/app__assistant__composer.effect.vibe";
import { canHoldAnswer, enabled as composerAllows } from "../../gen/app__assistant__composer.ts";
import { useMachine as useComposer } from "../../gen/app__assistant__composer.react.ts";
import { live as replyLive, liveAddsToHistory } from "../../gen/app__assistant__reply.ts";
import { useMachine as useVoice } from "../../gen/app__voice.react.ts";
import { useMachine as useReply } from "../../gen/app__assistant__reply.react.ts";
import { Machine as ShellMachine, showing } from "../../gen/app__shell.effect.vibe";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { shownInAskAlpha } from "../../gen/app__calendar__agent.ts";
import { AskedRequest, boundIn, filedBy } from "../calendar/asked.ts";
import { CalendarReviews } from "../calendar/reviews.vibe";
import { callerInitials, displayNumber } from "../comms/index.vibe";
import { handToMaps } from "../maps/handoff.ts";
import { cardPlaceShown, mapsCardDirections, openMapsDirections } from "./maps-context.vibe";
import { currentSurface } from "../surface.ts";
import type { EmailDraftOffer } from "../inbox/handoff.vibe";
import { openPlanFromReply } from "../account/allowance.vibe";
import { shallow, useStore } from "../runtime/ui.tsx";
import type { AssistantProps } from "./Assistant.tsx";
import { answerChoice, checkAgain, damagedCopyKept, draftCardOf, holds, itWasSent, keepBoth, type ReplyChoice, reviewsLeaveChoicesFree, voiceLeavesChoicesFree } from "./assistant.vibe";
import { EmailDraftReview } from "./EmailDraftReview.tsx";
import { HeldConversation, useMessageRows, useSeen } from "./history.tsx";
import { mapsCardQuery } from "./maps-cards.tsx";
import { type MediaCard, type MediaNote, MediaReview, namedReviewQuery } from "./media-review.vibe";
import { holdMessagePress } from "./message-actions.vibe";
import { NewContactReview } from "./NewContactReview.tsx";
import { ReplyFailure, UntoldSteps } from "./ReplyFailure.tsx";
import {
  actionsOf, actionUnits, type RecordingSummary, reviewRecordingSummary, saveRecordingSummary, summaryActions, summaryUnits,
} from "./recording-summary.vibe";
import { type Attached, type Board, type Line, type Seen, Talk } from "./talk.vibe";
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

const withdrawnBecause = { ReviewWithdrawn: "the screen changed. Ask again from this screen", ReviewSuperseded: "a newer message was sent. Ask again to review it" } as const;

/** A phone step Alpha asks the owner to review, drawn again only when the card changes. */
const DeviceReview = memo(function DeviceReview({ runtime, card, withdrawn }: { runtime: AssistantProps["runtime"]; card: MediaCard; withdrawn?: keyof typeof withdrawnBecause }) {
  if (withdrawn !== undefined) return <AssistantCard settled card={{ kind: "decision", variant: "proposal", title: card.title, detail: `${card.detail.replace(/\.$/u, "")}. Withdrawn because ${withdrawnBecause[withdrawn]}.` }} />;
  const decide = (approve: boolean, confirmation?: "Tap", contactCreateMode?: "save" | "edit") =>
    void runtime.runPromiseExit(Effect.flatMap(MediaReview, (review) => review.decide(card, approve, confirmation, contactCreateMode)));
  const deciding = card.decision === "Deciding";
  const unavailable = card.decision === "Unconfirmed";
  const text = card.operation.type === "sms_send" ? { body: card.operation.body, recipients: card.operation.recipients }
    : card.operation.type === "sms_compose" && card.composeLine !== undefined
      ? { body: card.operation.body ?? "", recipients: card.phone?.tag === "Exact" ? [card.phone.selected.number]
        : "target" in card.operation && card.operation.target.kind === "number" ? [card.operation.target.number] : [] }
      : undefined;
  const line = card.sms !== undefined
    ? (card.sms.multiple ? card.sms.subscription : undefined)
    : card.composeLine?.multiple ? card.composeLine.subscription : undefined;
  const newContactCard = card.operation.type === "contact_create" && card.notice === undefined;
  const textCard = text !== undefined && card.phone?.tag !== "Choices" && card.phone?.tag !== "Unavailable" && card.notice === undefined;
  const decisionCard = !newContactCard && text === undefined && card.phone?.tag !== "Choices" && card.phone?.tag !== "Unavailable" && card.notice === undefined;
  return (
    <div className="grid gap-2" aria-busy={deciding}>
      {card.phone?.tag === "Choices" ? (
        <div role="group" aria-label="Choose a phone number" className="grid gap-2.5 rounded-tile bg-secondary p-3.5">
          <p className="text-sm font-semibold text-foreground">Choose a number for {namedReviewQuery(card.operation)}</p>
          <div className="grid gap-1.5">
            {card.phone.options.map((choice, index) => (
              <Button
                key={`${choice.contact}\n${choice.number}`}
                variant="outline"
                className="h-auto min-h-14 w-full justify-start gap-3 rounded-action border-border/80 bg-background px-3.5 py-2.5 text-left whitespace-normal shadow-sm"
                disabled={card.decision !== undefined}
                onClick={() => void runtime.runPromise(Effect.flatMap(MediaReview, (review) => review.choosePhone(card, index)))}
              >
                <span aria-hidden className="flex size-9 shrink-0 items-center justify-center rounded-full bg-secondary text-xs font-bold text-foreground">
                  {callerInitials(choice.name)}
                </span>
                <span className="flex min-w-0 flex-1 flex-col gap-0.5">
                  <span className="truncate text-sm font-semibold text-foreground">{choice.name}</span>
                  <span className="text-xs font-normal text-muted-foreground tabular-nums">{displayNumber(choice.number)}</span>
                </span>
                <ChevronRight aria-hidden className="size-4 shrink-0 text-muted-foreground" />
              </Button>
            ))}
          </div>
          {card.phone.more && <p className="text-xs text-muted-foreground">More contacts matched</p>}
        </div>
      ) : card.phone?.tag === "Unavailable" ? (
        <Alert role="status">{card.phone.reason}</Alert>
      ) : card.notice !== undefined ? (
        <Alert role="status">{`${card.title}: ${card.detail}. ${card.notice}`}</Alert>
      ) : card.operation.type === "contact_create" ? (
        <NewContactReview
          review={card.id}
          contact={card.operation.contact}
          canSave={card.contactWritable !== false && !unavailable}
          disabled={deciding}
          onSave={unavailable ? undefined : () => decide(true, "Tap", "save")}
          onEdit={unavailable ? undefined : () => decide(true, "Tap", "edit")}
          onDecline={unavailable ? undefined : () => decide(false)}
        />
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
        : !textCard && !decisionCard && !newContactCard && <Button className="justify-self-end" variant="secondary" size="sm" disabled={deciding} onClick={() => decide(false)}>Decline</Button>}
    </div>
  );
});

// spec/app/assistant/cards.md, "The owner reviews the summary before it can be saved"
/** The summary of a recording for the owner to review before it is saved, drawn again only when the offer or its card changes. */
const RecordingSummaryReview = memo(function RecordingSummaryReview({ runtime, offer }: { runtime: AssistantProps["runtime"]; offer: RecordingSummary }) {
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
      <SheetContent data-screen-withheld="" title="Review recording summary" description={offer.source.title} actions={<>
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
});

const recoverKeep = { type: "recover", keep: true } as const;
const recoverDiscard = { type: "recover", keep: false } as const;
const retryDraft = { type: "retry" } as const;
const openDraft = { type: "open" } as const;
/** What the card about the draft draws of the composer, and which of its answers the rules allow now: never the draft's counts of edits and saves. */
const draftDrawn = (writing: Writing | undefined) => writing === undefined ? undefined : {
  slot: writing.slot, unsettled: writing.unsettled, failing: writing.failing,
  keep: composerAllows(writing, recoverKeep), discard: composerAllows(writing, recoverDiscard), replace: composerAllows(writing, { type: "replaceSaved" }),
  restore: composerAllows(writing, { type: "restoreSaved" }), retry: composerAllows(writing, retryDraft), reopen: composerAllows(writing, openDraft),
};
const draftSeen = (seen: Seen) => ({ saved: seen.saved, mending: seen.mending });
const readyOf = (talking: Talking | undefined) => talking?.ready === true;

// spec/app/assistant/composer.md, "A damaged slot is recovered on the owner's word"; spec/app/assistant/composer.md, "Retry writes the draft again after storage failed"; spec/app/assistant/composer.md, "The slot is opened when the composer is shown, and opened again after it could not be read"; spec/app/assistant/composer.md, "A message that may already have been sent is checked by itself, and what the read found settles it"
/** The one card the conversation shows about the draft once Alpha could not settle it by itself; never by the field. It reads only what it draws, so typing never draws it. */
const DraftCard = memo(function DraftCard({ runtime, board }: { runtime: AssistantProps["runtime"]; board: Board }) {
  const composer = useComposer(runtime, draftDrawn, shallow);
  const ready = useConversation(runtime, readyOf).state;
  const { saved, mending } = useSeen(board, draftSeen);
  const writing = composer.state;
  const due = writing === undefined ? undefined : draftCardOf(writing, mending);
  if (writing === undefined || due === undefined) return null;
  const button = (label: string, onClick: () => void) => <Button key={label} variant="secondary" size="sm" onClick={onClick}>{label}</Button>;
  const small = (label: string, offered: boolean, event: ComposerEvent) => offered ? button(label, () => void composer.send(event)) : null;
  const card = (title: string, actions: ReactNode, children?: ReactNode) => (
    <AssistantCardFrame key="draft" icon={<FileWarning />} title={title} actions={actions}>{children}</AssistantCardFrame>
  );
  if (due === "Damaged") {
    return card("Your saved draft is damaged", <>{damagedCopyKept() ? small("Keep a copy", writing.keep, recoverKeep) : null}{small("Discard", writing.discard, recoverDiscard)}</>);
  }
  if (due === "Unchecked") {
    return card("This may already have been sent", <>
      {ready ? button("Check again", () => void runtime.runPromise(checkAgain())) : null}
      {writing.replace ? button("It was sent", () => void runtime.runPromise(itWasSent())) : null}
      {writing.restore ? button("Put back in the field", () => void runtime.runPromise(keepBoth())) : null}
    </>, saved === "" ? undefined : <p className="line-clamp-3 break-words text-muted-foreground">{saved}</p>);
  }
  if (due === "Unkept") return card("Alpha cannot keep your draft", small("Try again", writing.retry, retryDraft));
  return card("Alpha cannot open your draft", small("Try again", writing.reopen, openDraft));
});

/**
 * Whether the composer reads the same to the transcript: the fields its rows' quote and edit-again guards and the turn's
 * check read. Typing changes them only when the box fills or empties, never as a save of the draft starts or lands, so a
 * keystroke draws the transcript again at most then. Whether the composer holds the conversation, which each save
 * changes, is read only by the controls that leave it (`HeldConversation`).
 */
const sameForRows = (before: Writing | undefined, after: Writing | undefined) => before === after || (before !== undefined && after !== undefined
  && before.slot === after.slot && before.away === after.away && before.editor.text === after.editor.text && before.unsettled === after.unsettled
  && before.binding.owner === after.binding.owner && before.binding.conversation === after.binding.conversation
  && canHoldAnswer(before, true) === canHoldAnswer(after, true));
const whole = (writing: Writing | undefined) => writing;
/** Whether the turn's reply is still being written: neither settled nor ended. */
const writingLive = (reply: Parameters<typeof replyLive>[0] | undefined) => reply !== undefined && replyLive(reply);
/** The board's static conversation fields: excludes live streaming reply text, label, steps, and pending reads so token deltas never re-render the historical transcript rows. */
const historySeen = (seen: Seen) => ({
  empty: seen.typed === "", waitingToSend: seen.waitingToSend, pages: seen.pages,
  media: seen.media, mediaNotes: seen.mediaNotes, recordingSummary: seen.recordingSummary, emailDrafts: seen.emailDrafts,
});
/** The board's live streaming fields, subscribed only by `StreamingTranscriptView`. */
const streamingSeen = (seen: Seen) => ({
  reply: seen.reply, replyUntold: seen.replyUntold, label: seen.label, steps: seen.steps, failure: seen.failure, pendingReads: seen.pendingReads,
});

// spec/app/assistant/cards.md, "A pending phone-step review card stays anchored to the turn that offered it"
/** The drawn row a review card stands under: the reply that offered it, the reply to the request that asked for it, or that request; none sends it to the foot. */
function cardAnchor(offerReply: string | undefined, request: string, drawn: ReadonlyArray<{ readonly id: string; readonly author: "owner" | "alpha" }>): string | undefined {
  const offerReplyDrawn = offerReply !== undefined && drawn.some((row) => row.id === offerReply);
  const askedAt = drawn.findIndex((row) => row.id === request);
  const next = askedAt >= 0 ? drawn[askedAt + 1] : undefined;
  const requestReplyDrawn = next !== undefined && next.author === "alpha";
  switch (reviewCardAnchor(offerReplyDrawn, askedAt >= 0, requestReplyDrawn)) {
    case "OfferReply": return offerReply;
    case "RequestReply": return next?.id;
    case "RequestMessage": return request;
    case "TranscriptFoot": return undefined;
  }
}

interface LiveTranscriptProps extends Pick<AssistantProps, "runtime" | "messageActions" | "calendarReview" | "contactReview" | "availabilityReview" | "messagingDrafts"> {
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
  /** Whether the card about the owner's draft is drawn, last whatever the page's state: never where another app's bar stands in for Ask Alpha. */
  draftCard: boolean;
}

interface StreamingTranscriptViewProps {
  runtime: AssistantProps["runtime"];
  board: Board;
  chosen: number;
  talking: Talking;
  writing: Writing;
  lines: readonly Line[];
  messages: Parameters<typeof AssistantTranscript>[0]["messages"];
  messagesAfterLater: Parameters<typeof AssistantTranscript>[0]["messagesAfterLater"];
  staticLiveMessages: NonNullable<Parameters<typeof AssistantTranscript>[0]["liveMessages"]>;
  following: Parameters<typeof AssistantTranscript>[0]["send"];
  holdMessage: Parameters<typeof AssistantTranscript>[0]["holdMessage"];
  briefing: ReactNode;
  standing: ReactNode;
  interim: ReactNode;
  position: Parameters<typeof AssistantTranscript>[0]["position"];
  visible: boolean;
  status: Parameters<typeof AssistantTranscript>[0]["status"];
  openingText: string;
  preparing: boolean;
  shellViews: readonly string[] | undefined;
  checkable: boolean;
  onCheck: () => void;
  onRetry: Parameters<typeof AssistantTranscript>[0]["onRetry"];
  onEarlier: Parameters<typeof AssistantTranscript>[0]["onEarlier"];
  onLater: Parameters<typeof AssistantTranscript>[0]["onLater"];
  onReturnToOriginal: Parameters<typeof AssistantTranscript>[0]["onReturnToOriginal"];
  onOpenLink: ((href: string) => void) | undefined;
  retry: () => void;
  onSettings: ((action: "funding" | "signIn") => void) | undefined;
}

/** Subscribes solely to live reply streaming state so token deltas never re-run message row or review-card calculations in `LiveTranscript`. */
const StreamingTranscriptView = memo(function StreamingTranscriptView({
  runtime, board, chosen, talking, writing, lines, messages, messagesAfterLater, staticLiveMessages,
  following, holdMessage, briefing, standing, interim, position, visible, status: pageStatus,
  openingText, preparing, shellViews, checkable, onCheck, onRetry, onEarlier, onLater, onReturnToOriginal,
  onOpenLink, retry, onSettings,
}: StreamingTranscriptViewProps) {
  const writingNow = useReply(runtime, writingLive).state;
  const live = useSeen(board, streamingSeen);
  const streamed = useDeferredValue(live.reply);
  const reply = live.reply.startsWith(streamed) ? streamed : live.reply;
  const replyWords = useMemo(() => replyBlocks(reply, true).words, [reply]);
  // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined"
  const writingReply = useMemo(() => replyWords !== "" || live.replyUntold.length > 0 ? [{
    id: "reply", author: "alpha", text: replyWords, streaming: true, onOpenLink,
    ...(live.replyUntold.length === 0 ? {} : { children: <UntoldSteps untold={live.replyUntold} /> }),
  } as const] : [], [onOpenLink, replyWords, live.replyUntold]);
  // spec/app/assistant/reply.md, "Each step the agent takes shows in the order it started, running until the agent says it was done, proposed or not done"
  const stepsShown = useMemo(() => !writingNow || live.steps.length < 2 ? [] : [{
    id: "steps", author: "alpha", text: "", children: <AssistantSteps steps={live.steps} />,
  } as const], [live.steps, writingNow]);
  const opening = preparing && shellViews !== undefined && !talking.context.sensitive && openingText !== "" && replyWords === ""
    ? openingReceipt(openingText, shellViews) : undefined;
  const pendingRead = talking.context.sensitive ? undefined : live.pendingReads.find((item) => item.conversation === chosen);
  const label = live.label || opening || pendingRead?.label;
  const told = turnOf(talking, label ?? "", replyWords !== "", writingNow) ?? (opening !== undefined ? "sending" : pendingRead !== undefined ? "replying" : undefined);
  const status = writing.unsettled && (told === "checking" || told === "lookLater") ? undefined : told;
  // spec/app/assistant/reply.md, "A failed reply offers the fix the agent named, and a limit reached shows its live wait, never sending the message again"; spec/app/assistant/reply.md, "Out of funds is refused before any output, is never spoken, and offers only Manage plan"
  const liveMessages = useMemo(() => {
    const failure = live.failure;
    // spec/app/account/plan.md, "Story: Manage my plan when Cloud refuses for billing"
    const liveFix = failure?.fix ?? "NoFix";
    const readAgain = failure?.messageId !== undefined && lines.some((line) => line.id === failure.messageId && line.failure === failure.kind);
    const failed = failure === undefined || (readAgain && !liveAddsToHistory(failure.kind, liveFix, failure.waitMs)) ? [] : [{ id: "failure", author: "alpha", text: "", children: <ReplyFailure kind={failure.kind} fix={liveFix} waitMs={failure.waitMs} cutOff={failure.cutOff} live runtime={runtime} onRetry={retry} onSettings={onSettings} /> } as const];
    return [...writingReply, ...stepsShown, ...failed, ...staticLiveMessages];
  }, [live.failure, lines, runtime, retry, onSettings, writingReply, stepsShown, staticLiveMessages]);
  return (
    <AssistantTranscript
      className="flex-1"
      messages={messages}
      send={following}
      messagesAfterLater={messagesAfterLater}
      holdMessage={holdMessage}
      briefing={briefing}
      liveMessages={liveMessages}
      standing={standing}
      interim={interim}
      position={position}
      visible={visible}
      status={pageStatus}
      turn={status === undefined ? undefined : { status, label: label || undefined, onCheck: checkable ? onCheck : undefined }}
      onRetry={onRetry}
      onEarlier={onEarlier}
      onLater={onLater}
      onReturnToOriginal={onReturnToOriginal}
    />
  );
});

/**
 * The conversation showing, with the reply being written and what stands under it. It reads only what it draws, so a
 * keystroke in the composer, which changes none of it, never draws it again. Streaming tokens are isolated in
 * `StreamingTranscriptView` so historical message rows and anchors never recompute per delta.
 */
export const LiveTranscript = memo(function LiveTranscript({ runtime, messageActions, calendarReview, contactReview, availabilityReview, messagingDrafts, canReadAloud, onPreview, open, visible, interim, retry, briefing, draftCard }: LiveTranscriptProps) {
  const conversation = useConversation(runtime);
  const chats = useChats(runtime);
  const writing = useComposer(runtime, whole, sameForRows).state;
  const shell = useShell(runtime);
  const voiceFree = useVoice(runtime, voiceLeavesChoicesFree).state;
  const board = useMemo(() => runtime.runSync(Effect.map(Talk, (talk) => talk.board)), [runtime]);
  const seen = useSeen(board, historySeen);
  const [talking, shown] = [conversation.state, chats.state];
  const replying = talking === undefined || inFlight(talking.turn);
  const filings = useMemo(() => runtime.runSync(CalendarReviews).asked, [runtime]);
  const calendar = useStore(filings);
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
  const route = shell.state?.route;
  const onSettings = useCallback((action: "funding" | "signIn") => {
    if (!settingsAction || route === undefined) return;
    if (action === "funding") void runtime.runPromiseExit(openPlanFromReply(route));
    else void runtime.runPromiseExit(Effect.flatMap(ShellMachine, (machine) => machine.send(settingsAction, (s) => s.route === route)));
  }, [runtime, settingsAction, route]);
  const { send: sendChats } = chats;
  const mapsShowing = Boolean(shell.state && showing(shell.state, "Maps"));
  const mapsAction = shell.can(maps) ? maps : (mapsShowing && shell.state?.assistant !== "Bar" && shell.can(back)) ? back : undefined;
  // spec/app/maps/index.md, "A map card in the conversation opens its place on the phone's map once Maps is on screen, never over navigation": a search card hands Maps its search; spec/app/assistant/chats.md, "A map card opens Maps once for the message it is in"
  const onOpenMaps = useCallback((card: MapsCard, message: number) => {
    void sendChats({ type: "openedMaps", message }).then(async (opened) => {
      if (opened._tag !== "Success") return;
      const directions = mapsCardDirections(card);
      if (directions !== undefined && currentSurface().mode === "overlay") {
        await runtime.runPromiseExit(openMapsDirections(directions, `maps-card-${crypto.randomUUID()}`));
        return;
      }
      if (mapsAction) {
        const shown = await runtime.runPromiseExit(Effect.flatMap(ShellMachine, (machine) => machine.send(mapsAction)));
        if (shown._tag !== "Success") return;
      }
      const handled = await runtime.runPromiseExit(cardPlaceShown(card));
      if (handled._tag === "Success" && !handled.value) handToMaps(mapsCardQuery(card));
    });
  }, [mapsAction, runtime, sendChats]);
  // spec/app/maps/index.md, "Story: Let the agent help with Maps"; spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
  const onChoose = useCallback((offer: Omit<ReplyChoice, "route">) => {
    if (route !== undefined) void runtime.runPromiseExit(answerChoice({ ...offer, route }));
  }, [runtime, route]);
  const canChoose = open && voiceFree && seen.empty && seen.waitingToSend === undefined
    && shown !== undefined && !making(shown) && !unsure(shown)
    && talking !== undefined && askable(talking) && !pending(talking)
    && writing !== undefined && canHoldAnswer(writing, true)
    && writing.binding.owner === board.draftSeat?.number && writing.binding.conversation === shown.chosen
    && reviewsLeaveChoicesFree(board, shown.chosen, talking.context.revision, calendar);
  const onOpenLink = messageActions?.openLink;
  const sensitive = talking?.context.sensitive === true;
  const standing = useMemo(() => {
    const inlineSlots = !sensitive && (contactReview !== undefined || availabilityReview !== undefined || messagingDrafts !== undefined);
    if (!inlineSlots && !draftCard) return undefined;
    return (
      <>
        {!sensitive ? contactReview : null}
        {!sensitive ? availabilityReview : null}
        {!sensitive ? messagingDrafts : null}
        {draftCard ? <DraftCard runtime={runtime} board={board} /> : null}
      </>
    );
  }, [availabilityReview, board, contactReview, draftCard, messagingDrafts, runtime, sensitive]);
  const returnToOriginal = useCallback(() => {
    const now = runtime.runSyncExit(Effect.flatMap(ComposerMachine, (machine) => machine.get()));
    if (now._tag === "Success" && shown !== undefined) void sendChats({ type: "returnToOriginal", replying, holding: holds(now.value) });
  }, [replying, runtime, sendChats, shown]);
  const rows = useMessageRows({
    runtime, board, lines, later, chats: shown, writing, replying, actions: messageActions, canReadAloud,
    settled: Boolean(talking && !inFlight(talking.turn) && !pending(talking)),
    onSettings: settingsAction ? onSettings : undefined,
    onPreview,
    onOpenMaps: shell.can(maps) || mapsShowing ? onOpenMaps : undefined,
    onChoose, canChoose,
  });
  const shellViews = useMemo(
    () => shell.state === undefined ? undefined : screenViewIds(shell.state.image, shell.state.contacts),
    [shell.state],
  );
  const { send: sendConversation } = conversation;
  const onCheck = useCallback(() => { void sendConversation(check); }, [sendConversation]);
  if (!talking || !shown || !writing) return null;
  const checkable = conversation.can(check) && !writing.unsettled && (talking.turn.send.outcome === "Unknown" || talking.turn.reply === "Stopped" || talking.check === "LookLater");
  // spec/app/assistant/chats.md, "Older or newer messages are read around a message of the conversation showing"
  const earlier = page?.bounds?.earlier;
  const readEarlier = { type: "scroll", around: board.numbered(earlier ?? "") } as const;
  const readLater = { type: "scroll", around: board.numbered(later ?? "") } as const;
  const waiting = seen.waitingToSend?.binding.owner === writing.binding.owner && seen.waitingToSend.binding.conversation === writing.binding.conversation
    ? seen.waitingToSend.text : undefined;
  const preparing = waiting !== undefined || board.sendWhenMade > 0 || writing.away === "Marking" || writing.away === "Asked";
  const openingText = waiting ?? (board.sendWhenMade > 0 ? board.snapshot().typed : board.outgoing);
  // spec/app/assistant/cards.md, "A phone step's review is live only on the screen its reply was asked from, and once that screen changes an undecided one says it was withdrawn"; spec/app/assistant/cards.md, "A pending phone-step review card stays anchored to the turn that offered it"
  const activeMedia = seen.media.flatMap((card) => {
    const newerSent = card.spoken === undefined && card.spokenSms === undefined && card.reviewRequest !== undefined && card.reviewRequest !== board.lastSentId;
    const how = reviewShown(card.revision, talking.context.revision, newerSent, card.notice !== undefined, card.decision !== undefined);
    return talking.context.sensitive || card.asked === true || card.conversation !== shown.chosen || how === "ReviewHeld" ? [] : [{ card, withdrawn: how === "ReviewLive" ? undefined : how }];
  });
  const mediaRow = ({ card, withdrawn }: { readonly card: MediaCard; readonly withdrawn?: keyof typeof withdrawnBecause }) => ({
    id: `media ${card.id}`, author: "alpha" as const, text: "", children: <DeviceReview runtime={runtime} card={card} withdrawn={withdrawn} />,
  });
  // spec/app/calendar/agent.md, "The card shows in Ask Alpha too, under the reply that filed its request, typed or spoken"
  const bound = boundIn(calendar, shown.chosen);
  const latestFiled = calendar.filed.some((one) => one.conversation === shown.chosen && one.message === lines.at(-1)?.id);
  const calendarCard = calendarReview !== undefined && !talking.context.sensitive && shownInAskAlpha(calendar.shown, bound !== undefined, latestFiled)
    ? [{ id: `calendar review ${bound ?? ""}`, author: "alpha" as const, text: "",
      children: <AskedRequest.Provider value={bound}>{calendarReview}</AskedRequest.Provider> }] : [];
  // spec/app/calendar/agent.md, "The card shows in Ask Alpha too, under the reply that filed its request, typed or spoken": a calendar card draws under the reply that filed it, so it never reads as a later reply's; a filing reply that draws no row here keeps the card at the foot so it is never lost.
  const filer = filedBy(calendar, shown.chosen);
  const drawn = [...rows.messages, ...(rows.messagesAfterLater ?? [])];
  const calendarUnder = filer !== undefined && drawn.some((row) => row.id === filer) ? filer : undefined;
  const mediaAnchors = new Map(activeMedia.map(({ card }) => [card.id, cardAnchor(card.offeredBy?.reply, card.message, drawn)]));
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
  const emailAnchors = new Map(emailOffers.map((item) => [item.id, cardAnchor(item.message, item.id, drawn)]));
  const offer = seen.recordingSummary;
  const recordingSummary = offer !== undefined && !talking.context.sensitive && offer.conversation === shown.chosen
    && lines.some((line) => !line.mine && line.id === offer.message)
    ? [{ id: `recording summary ${offer.message}`, author: "alpha" as const, text: "",
      children: <RecordingSummaryReview runtime={runtime} offer={offer} /> }] : [];
  const summaryUnder = recordingSummary.length > 0 && offer !== undefined && drawn.some((row) => row.id === offer.message) ? offer.message : undefined;
  const offerDrawn = (note: MediaNote) => note.offer !== undefined && drawn.some((row) => row.id === note.offer?.reply);
  const receipt = (note: MediaNote) => ({ id: note.offer === undefined ? "media result latest" : `media result ${JSON.stringify([note.offer.reply, note.offer.card])}`, author: "alpha" as const, text: "", children: <AssistantDeviceReceipt text={note.text} /> });
  const under = (placed: typeof rows.messages) => activeMedia.length === 0 && notes.length === 0 && emailOffers.length === 0 && calendarUnder === undefined && summaryUnder === undefined ? placed : placed.flatMap((row) => {
    const anchoredMedia = activeMedia.filter(({ card }) => mediaAnchors.get(card.id) === row.id).map(mediaRow);
    const chips = notes.filter((note) => offerDrawn(note) && note.offer?.reply === row.id);
    const emailCards = emailOffers.filter((item) => emailAnchors.get(item.id) === row.id).map(emailRow);
    const offer = chips.every((note) => note.offer === undefined || offerShown(note.offer.only, seen.media.some((card) => card.id === note.offer?.card), true));
    return [...(offer ? [row] : []), ...anchoredMedia, ...chips.filter((note) => note.text.trim() !== "").map(receipt), ...emailCards, ...(row.id === calendarUnder ? calendarCard : []), ...(row.id === summaryUnder ? recordingSummary : [])];
  });
  const unplacedMediaCards = activeMedia.filter(({ card }) => mediaAnchors.get(card.id) === undefined).map(mediaRow);
  const unplacedEmailDrafts = emailOffers.filter((item) => draftDrawnAtFoot(item.status === "pending", emailAnchors.get(item.id) !== undefined)).map(emailRow);
  const mediaNote = notes.filter((note) => note.text.trim() !== "" && note.offer === undefined).map(receipt);
  const renderedMessages = under(rows.messages);
  const renderedAfterLater = rows.messagesAfterLater && under(rows.messagesAfterLater);
  const staticLiveMessages = [...unplacedMediaCards, ...unplacedEmailDrafts, ...(calendarUnder === undefined ? calendarCard : []), ...mediaNote, ...(summaryUnder === undefined ? recordingSummary : [])];
  return (
    <HeldConversation runtime={runtime}>
      <StreamingTranscriptView
        runtime={runtime}
        board={board}
        chosen={shown.chosen}
        talking={talking}
        writing={writing}
        lines={lines}
        messages={renderedMessages}
        messagesAfterLater={renderedAfterLater}
        staticLiveMessages={staticLiveMessages}
        following={following}
        holdMessage={open ? holdMessage : undefined}
        briefing={briefing}
        standing={standing}
        interim={open && shown.around === 0 && !talking.context.sensitive ? interim : undefined}
        position={{ page: `${shown.chosen}/${shown.page.ticket}`, around: board.messageId(shown.around), earlier, later }}
        visible={visible ?? open}
        // spec/app/assistant/chats.md, "A conversation made new here shows what it holds while its page is read"
        status={pageLoading(shown) ? "loading" : shown.page.status === "Failed" ? "failed" : "loaded"}
        openingText={openingText}
        preparing={preparing}
        shellViews={shellViews}
        checkable={checkable}
        onCheck={onCheck}
        onRetry={chats.can({ type: "reread" }) ? () => void chats.send({ type: "reread" }) : undefined}
        onEarlier={earlier !== undefined && chats.can(readEarlier) ? () => void chats.send(readEarlier) : undefined}
        onLater={later !== undefined && chats.can(readLater) ? () => void chats.send(readLater) : undefined}
        onReturnToOriginal={chats.can({ type: "returnToOriginal", replying, holding: false }) ? returnToOriginal : undefined}
        onOpenLink={onOpenLink}
        retry={retry}
        onSettings={settingsAction ? onSettings : undefined}
      />
    </HeldConversation>
  );
});

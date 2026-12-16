// spec/app/assistant/chats.md, "Story: Find my conversations"; spec/app/assistant/chats.md, "Story: Reuse words from a message"; spec/app/assistant/reply.md, "A recognized tool block outside a fence becomes its card; inside a fence every line stays code"
import { AssistantConversationHeldContext, AssistantSearchSheet, Button, type AssistantAttachment, type AssistantMessageProps, type AssistantTranscriptProps } from "@repo/ui";
import type { MapsCard } from "@elizaos/plugin-maps-client";
import { Effect, type ManagedRuntime } from "effect";
import { type ReactNode, memo, useMemo } from "react";
import { type Readable, shallow, useStore } from "../runtime/ui.tsx";
import * as Conversation from "../../gen/app__assistant.effect.vibe";
import { useMachine as useConversation } from "../../gen/app__assistant.react.ts";
import * as Chats from "../../gen/app__assistant__chats.effect.vibe";
import { useMachine as useChats } from "../../gen/app__assistant__chats.react.ts";
import * as Composer from "../../gen/app__assistant__composer.effect.vibe";
import { useMachine as useComposer } from "../../gen/app__assistant__composer.react.ts";
import type * as Search from "../../gen/app__assistant__search.effect.vibe";
import { useMachine as useSearch } from "../../gen/app__assistant__search.react.ts";
import { isIOS } from "../platform/index.vibe";
import { holds, type ReplyChoice } from "./assistant.vibe";
import type { MessageSelection } from "./message-actions.vibe";
import { pictureOf } from "./attachments.vibe";
import { MapsCardView, mapsCardsOf } from "./maps-cards.tsx";
import { replyBlocks, wordsOf } from "./words.ts";
import { ReplyFailure, UntoldSteps } from "./ReplyFailure.tsx";
import type { Attached, Board, Line, Seen, StoredNotice } from "./talk.vibe";

/** A stored system notice as v119 showed it, in one line of Alpha's words: a runtime error asks to send again only when it answered the owner's message. */
function noticeText(kind: StoredNotice, answeredOwner: boolean): string {
  const noProvider = "No AI provider · Open Settings";
  const degraded = "Agent degraded";
  switch (kind) {
    case "model-unavailable": return noProvider;
    case "runtime-error": return answeredOwner ? "Agent error · Send again" : degraded;
    case "model-and-runtime-error": return `${noProvider}\n${degraded}`;
  }
}

export interface MessageActions {
  copy: (selection: MessageSelection) => void;
  useInEmail?: (selection: MessageSelection) => void;
  openLink?: (href: string) => void;
  reading?: { readonly message: number; readonly stop: () => void };
}

function mapCardSignature(card: MapsCard): string {
  switch (card.kind) {
    case "place": return `place:${card.place.name}:${card.place.formattedAddress ?? ""}`;
    case "places": return `places:${card.query}:${card.near?.name ?? ""}`;
    case "route": return `route:${card.origin.name}:${card.destination.name}:${card.travelMode}`;
    case "handoff": return `handoff:${card.handoffKind}:${card.place.name}:${card.webUri}`;
    case "locate": return `locate:${card.intent}:${card.query ?? ""}:${card.destination?.name ?? ""}`;
  }
}

export function chip(file: Attached): AssistantAttachment {
  const { id, name, mimeType } = file;
  return mimeType.startsWith("image/") ? { id, name, kind: "image", src: pictureOf(file) } : { id, name, kind: "file" };
}

/** The part of the board `pick` takes, as a store that says it changed only when a picked field did. @throws {never} */
function picked<T>(board: Board, pick: (seen: Seen) => T): Readable<T> {
  let last: { readonly from: Seen; readonly shown: T } | undefined;
  return {
    subscribe: board.subscribe,
    snapshot: () => {
      const from = board.snapshot();
      if (last?.from === from) return last.shown;
      const next = pick(from);
      last = { from, shown: last !== undefined && shallow(last.shown, next) ? last.shown : next };
      return last.shown;
    },
  };
}

/** What a screen shows of the board's words: it is drawn again only when `pick`'s fields change. `pick` is a module-level function. */
export function useSeen<T>(board: Board, pick: (seen: Seen) => T): T {
  return useStore(useMemo(() => picked(board, pick), [board, pick]));
}

type HistoryRow = AssistantMessageProps & { id: string };
type MessageRows = Pick<AssistantTranscriptProps, "messages" | "messagesAfterLater">;
const empty: MessageRows = { messages: [] };

interface HistoryProps {
  runtime: ManagedRuntime.ManagedRuntime<Chats.Machine | Composer.Machine, unknown>;
  board: Board;
  lines: readonly Line[];
  later?: string;
  chats: Chats.Chats | undefined;
  writing: Composer.Composer | undefined;
  replying: boolean;
  settled: boolean;
  canReadAloud: boolean;
  actions?: MessageActions;
  onSettings?: (action: "funding" | "signIn") => void;
  onPreview?: (file: Attached) => void;
  /** Opens Maps on what the newest agent message's Maps card shows, offered while that message's cards have not opened it. */
  onOpenMaps?: (card: MapsCard, message: number) => void;
  /** Sends an answer to the newest agent message's share question as the owner's words, once for that question. */
  onChoose: (offer: Omit<ReplyChoice, "route">) => void;
  canChoose: boolean;
}

/** A row as last built for its line, with what it was built from. */
const builtRows = new WeakMap<Line, { readonly from: readonly unknown[]; readonly row: HistoryRow }>();

/** The row `build` makes for `line` from `from`, or the one it made before from the same, so a row whose line and controls stayed as they were is not drawn again. @throws {never} */
function rowFor(line: Line, from: readonly unknown[], build: () => HistoryRow): HistoryRow {
  const known = builtRows.get(line);
  if (known !== undefined && shallow(known.from, from)) return known.row;
  const row = build();
  builtRows.set(line, { from, row });
  return row;
}

/** Whether the composer holds the conversation showing, as a draft that is not yet kept does; nothing known yet holds it. */
export const heldOf = (writing: Composer.Composer | undefined) => writing === undefined || holds(writing);
const chosenOf = (chats: Chats.Chats | undefined) => chats?.chosen;

// spec/app/assistant/chats.md, "Story: Find my conversations"
/**
 * Whether the composer holds the conversation showing, for the controls that would leave it: a fork, and the way back to
 * the original. It is read here alone and given only to those controls as they are drawn, so the save of each keystroke
 * draws no message again.
 */
export function HeldConversation({ runtime, children }: { runtime: ManagedRuntime.ManagedRuntime<Chats.Machine | Composer.Machine, unknown>; children: ReactNode }) {
  const held = useComposer(runtime, heldOf).state;
  return <AssistantConversationHeldContext value={held}>{children}</AssistantConversationHeldContext>;
}

/** Recorded rows and their controls are rebuilt only when their data or available actions change, and a row is kept for its line while neither does. */
export function useMessageRows({ runtime, board, lines, later, chats, writing, replying, settled, canReadAloud, actions, onSettings, onPreview, onOpenMaps, onChoose, canChoose }: HistoryProps): MessageRows {
  const prepared = useMemo(() => lines.map((line) => {
    const seenCards = new Map<string, number>();
    const plain = line.mine || line.phoneCommand === true;
    const cards = (plain ? [] : mapsCardsOf(line.text).cards).map((card) => {
      const base = mapCardSignature(card);
      const count = (seenCards.get(base) ?? 0) + 1;
      seenCards.set(base, count);
      return { key: `${base}#${count}`, card };
    });
    return {
      line,
      cards,
      reply: plain ? { words: line.text, choices: [] } : replyBlocks(line.text),
    };
  }), [lines]);
  return useMemo(() => {
    if (!chats || !writing || prepared.length === 0) return empty;
    const chat = (event: Chats.Event, isCurrent?: (state: Chats.Chats) => boolean) => void runtime.runPromiseExit(Effect.flatMap(Chats.Machine, (machine) => machine.send(event, isCurrent)));
    const compose = (event: Composer.Event) => void runtime.runPromiseExit(Effect.flatMap(Composer.Machine, (machine) => machine.send(event)));
    const here = (current: Chats.Chats) => current.chosen === chats.chosen && current.page.ticket === chats.page.ticket;
    const forkAt = (message: number) => {
      const now = runtime.runSyncExit(Effect.flatMap(Composer.Machine, (machine) => machine.get()));
      if (now._tag === "Success") chat({ type: "fork", message, replying, holding: holds(now.value) }, here);
    };
    const messages: HistoryRow[] = [];
    const messagesAfterLater: HistoryRow[] = [];
    let pastLater = false;
    for (const [at, { line, cards, reply: { words: text, choices } }] of prepared.entries()) {
      const rows = pastLater ? messagesAfterLater : messages;
      if (line.id === later) pastLater = true;
      // spec/app/assistant/context.md, "A reviewed email or voice-note transcript flag travels in structured turn context, never inside the owner's request text": a send of only the reviewed email or transcript draws no empty bubble of the owner's.
      const untold = line.untold ?? [];
      // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined": a reply with no text that marks a step is its notices.
      if (text.trim() === "" && cards.length === 0 && choices.length === 0 && line.failure === undefined && line.notice === undefined && untold.length === 0 && !line.attachments?.length && line.quote === undefined) continue;
      const message = board.numbered(line.id);
      const live = !line.mine && message > 0 && message <= chats.messages && !replying && chats.page.status === "Loaded"
        && at === prepared.length - 1 && later === undefined && line.failure === undefined;
      const open = live && onOpenMaps !== undefined && Chats.enabled(chats, { type: "openedMaps", message }) ? onOpenMaps : undefined;
      const recorded = message > 0 && settled;
      const blank = text.trim() === "";
      const copy = actions?.copy;
      const addToEmail = actions?.useInEmail;
      const quote = { type: "quote", message, recorded } as const;
      const editAgain = { type: "editAgain", message, mine: line.mine, recorded } as const;
      // spec/app/assistant/chats.md, "Story: Hear a message"
      const readAloud = { type: "readAloud", message, mine: line.mine } as const;
      const reading = actions?.reading;
      const stopReading = reading !== undefined && reading.message === message && Chats.enabled(chats, readAloud) ? reading.stop : undefined;
      const previous = prepared[at - 1]?.line;
      // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
      const seat = board.draftSeat;
      const asked = live && seat !== undefined ? choices.filter((choice) => Chats.canAnswerQuestion(chats, choice.id)) : [];
      const forkable = !isIOS() && recorded && Chats.enabled(chats, { type: "fork", message, replying, holding: false });
      const quotable = Composer.enabled(writing, quote);
      const editable = Composer.enabled(writing, editAgain);
      const copyable = copy !== undefined && Chats.copyableText(recorded, blank);
      const emailable = addToEmail !== undefined && Chats.textForEmail(recorded, blank, line.mine);
      const readable = canReadAloud && recorded && !blank && Chats.enabled(chats, readAloud);
      rows.push(rowFor(line, [
        text, previous?.mine === true, live, open, onChoose, asked.length > 0 && canChoose, seat, asked.map((choice) => choice.id).join("\n"), onSettings, chats.chosen, chats.page.ticket, message,
        forkable, quotable, editable, copyable && copy, emailable && addToEmail, actions?.openLink, stopReading, readable, onPreview,
      ], () => {
        const selection = { conversation: chats.chosen, page: chats.page.ticket, message };
        return {
          id: line.id,
          author: line.mine ? "owner" : "alpha",
          ...(line.phoneCommand === true ? { literal: true } : {}),
          text: line.notice === undefined ? text : noticeText(line.notice, previous?.mine === true),
          attachments: line.attachments?.map(chip),
          quote: line.quote === undefined ? undefined : wordsOf({ mine: false, text: line.quote }),
          children: line.notice !== undefined || cards.length === 0 && choices.length === 0 && line.failure === undefined && untold.length === 0 ? undefined : <>
            {cards.map(({ key, card }) => <MapsCardView key={key} card={card} settled={!live} onOpen={open === undefined ? undefined : () => open(card, message)} />)}
            {seat === undefined ? null : asked.map((choice) => (
              <div key={choice.id} className="flex flex-wrap gap-2">
                {choice.options.map((option) => <Button key={option.value} variant="secondary" size="sm" disabled={!canChoose}
                  data-story={`spec/app/assistant/chats.md, "Story: Act on Alpha's newest answer"`} data-quint="answerQuestion"
                  onClick={() => onChoose({ seat, selection, line, question: choice.id, value: option.value })}>{option.label}</Button>)}
              </div>
            ))}
            <UntoldSteps untold={untold} />
            {line.failure === undefined ? null : <ReplyFailure kind={line.failure} onSettings={onSettings} />}
          </>,
          onFork: forkable ? () => forkAt(message) : undefined,
          onQuote: quotable ? () => compose(quote) : undefined,
          onCopy: copyable ? () => copy(selection) : undefined,
          onUseInEmail: emailable ? () => addToEmail(selection) : undefined,
          onEditAgain: editable ? () => { board.type(line.text); compose(editAgain); } : undefined,
          onOpenLink: actions?.openLink,
          onReadAloud: stopReading ?? (readable ? () => chat(readAloud) : undefined),
          readAloudActive: stopReading !== undefined,
          onPreview: onPreview && line.attachments?.length ? (id) => {
            const file = line.attachments?.find((one) => one.id === id);
            if (file) onPreview(file);
          } : undefined,
        };
      }));
    }
    return { messages, messagesAfterLater: messagesAfterLater.length === 0 ? undefined : messagesAfterLater };
  }, [actions, board, canChoose, canReadAloud, chats, later, onChoose, onOpenMaps, onPreview, onSettings, prepared, replying, runtime, settled, writing]);
}

// spec/app/assistant/search.md, "Story: Search my conversations"; spec/app/assistant/chats.md, "The list of conversations is read whenever it is shown"
/** The board's words search shows: the hits found and the conversations' names. */
const hitsSeen = (seen: Seen) => ({ hits: seen.hits, titles: seen.titles });
const replyingOf = (talking: Conversation.Conversation | undefined) => talking === undefined || Conversation.inFlight(talking.turn);
const unread = () => false;

/**
 * Search over every conversation, in its sheet over Ask Alpha. It reads what it shows itself, so it is drawn again only
 * when that changes, and whether the composer holds the conversation only while the sheet is open, so typing under a
 * closed sheet never draws it.
 */
export const HistorySheets = memo(function HistorySheets({ runtime, board, returnSearchFocus }: {
  runtime: ManagedRuntime.ManagedRuntime<Chats.Machine | Composer.Machine | Search.Machine | Conversation.Machine, unknown>;
  board: Board;
  returnSearchFocus: () => void;
}) {
  const search = useSearch(runtime);
  const finding = search.state;
  const chosen = useChats(runtime, chosenOf).state;
  const replying = useConversation(runtime, replyingOf).state;
  const held = useComposer(runtime, finding?.open === true ? heldOf : unread).state;
  const seen = useSeen(board, hitsSeen);
  if (chosen === undefined || finding === undefined) return null;
  const free = { replying, holding: held };
  return (
    <AssistantSearchSheet
      open={finding.open}
      onReturnFocus={returnSearchFocus}
      onOpenChange={(open) => { if (!open && search.can({ type: "closeSearch" })) void search.send({ type: "closeSearch" }); }}
      search={{
        hits: seen.hits.slice(0, finding.hits.status === "Loading" && finding.shown === 0 ? seen.hits.length : finding.shown).map((hit, at) => ({ id: String(at + 1), chat: seen.titles.get(hit.conversation) ?? "Ask Alpha", snippet: hit.text })),
        status: finding.hits.status === "Idle" ? "idle" : finding.hits.status === "Loading" ? "loading" : finding.hits.status === "Failed" ? "failed" : "loaded",
        blocked: free.replying || free.holding,
        onWordsChange: (words) => {
          const find = { type: "find", words: words.trim() } as const;
          if (search.can(find)) void search.send(find);
        },
        onMore: search.can({ type: "more" }) ? () => void search.send({ type: "more" }) : undefined,
        onOpenHit: (id) => {
          const hit = seen.hits[Number(id) - 1];
          if (hit === undefined) return;
          const open = { type: "openHit", hit: Number(id), conversation: hit.conversation, message: hit.message, here: hit.conversation === chosen, ...free } as const;
          if (search.can(open)) void search.send(open);
        },
      }}
    />
  );
});

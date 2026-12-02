// spec/app/assistant/chats.md, "Story: Find my conversations"; spec/app/assistant/chats.md, "Story: Reuse words from a message"; spec/app/assistant/reply.md, "A recognized tool block outside a fence becomes its card; inside a fence every line stays code"
import { AssistantSearchSheet, Button, type AssistantAttachment, type AssistantMessageProps, type AssistantTranscriptProps } from "@repo/ui";
import type { MapsCard } from "@elizaos/plugin-maps-client";
import { Effect, type ManagedRuntime } from "effect";
import { useMemo } from "react";
import { type Readable, shallow, useStore } from "../runtime/ui.tsx";
import * as Chats from "../../gen/app__assistant__chats.effect.vibe";
import type { useMachine as useChats } from "../../gen/app__assistant__chats.react.ts";
import * as Composer from "../../gen/app__assistant__composer.effect.vibe";
import type { useMachine as useSearch } from "../../gen/app__assistant__search.react.ts";
import { isIOS } from "../platform/index.vibe";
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
  holding: boolean;
  settled: boolean;
  canReadAloud: boolean;
  actions?: MessageActions;
  onSettings?: () => void;
  onPreview?: (file: Attached) => void;
  /** Opens Maps on what the newest agent message's Maps card shows, offered while that message's cards have not opened it. */
  onOpenMaps?: (card: MapsCard, message: number) => void;
  /** Sends an answer to the newest agent message's share question as the owner's words, once for that question. */
  onChoose?: (question: string, value: string) => void;
}

/** Recorded rows and their controls are rebuilt only when their data or available actions change. */
export function useMessageRows({ runtime, board, lines, later, chats, writing, replying, holding, settled, canReadAloud, actions, onSettings, onPreview, onOpenMaps, onChoose }: HistoryProps): MessageRows {
  const prepared = useMemo(() => lines.map((line) => {
    const seenCards = new Map<string, number>();
    const cards = (line.mine ? [] : mapsCardsOf(line.text).cards).map((card) => {
      const base = mapCardSignature(card);
      const count = (seenCards.get(base) ?? 0) + 1;
      seenCards.set(base, count);
      return { key: `${base}#${count}`, card };
    });
    return {
      line,
      cards,
      reply: line.mine ? { words: line.text, choices: [] } : replyBlocks(line.text),
    };
  }), [lines]);
  return useMemo(() => {
    if (!chats || !writing || prepared.length === 0) return empty;
    const chat = (event: Chats.Event, isCurrent?: (state: Chats.Chats) => boolean) => void runtime.runPromiseExit(Effect.flatMap(Chats.Machine, (machine) => machine.send(event, isCurrent)));
    const compose = (event: Composer.Event) => void runtime.runPromiseExit(Effect.flatMap(Composer.Machine, (machine) => machine.send(event)));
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
      const live = !line.mine && message > 0 && message === chats.messages && !replying;
      const open = live && onOpenMaps !== undefined && Chats.enabled(chats, { type: "openedMaps", message }) ? onOpenMaps : undefined;
      const recorded = message > 0 && settled;
      const selection = { conversation: chats.chosen, page: chats.page.ticket, message };
      const blank = text.trim() === "";
      const copy = actions?.copy;
      const addToEmail = actions?.useInEmail;
      const fork = { type: "fork", message, replying, holding } as const;
      const quote = { type: "quote", message, recorded } as const;
      const editAgain = { type: "editAgain", message, mine: line.mine, recorded } as const;
      const readAloud = { type: "readAloud", message, mine: line.mine } as const;
      const reading = actions?.reading;
      const stopReading = reading !== undefined && reading.message === message && Chats.enabled(chats, readAloud) ? reading.stop : undefined;
      const previous = prepared[at - 1]?.line;
      rows.push({
        id: line.id,
        author: line.mine ? "owner" : "alpha",
        text: line.notice === undefined ? text : noticeText(line.notice, previous?.mine === true),
        attachments: line.attachments?.map(chip),
        quote: line.quote === undefined ? undefined : wordsOf({ mine: false, text: line.quote }),
        children: line.notice !== undefined || cards.length === 0 && choices.length === 0 && line.failure === undefined && untold.length === 0 ? undefined : <>
          {cards.map(({ key, card }) => <MapsCardView key={key} card={card} settled={!live} onOpen={open === undefined ? undefined : () => open(card, message)} />)}
          {live && onChoose !== undefined ? choices.map((choice) => (
            <div key={choice.id} className="flex flex-wrap gap-2">
              {choice.options.map((option) => <Button key={option.value} variant="secondary" size="sm" onClick={() => onChoose(choice.id, option.value)}>{option.label}</Button>)}
            </div>
          )) : null}
          <UntoldSteps untold={untold} />
          {line.failure === undefined ? null : <ReplyFailure kind={line.failure} onSettings={onSettings} />}
        </>,
        onFork: !isIOS() && recorded && Chats.enabled(chats, fork) ? () => chat(fork, (current) => current.chosen === chats.chosen && current.page.ticket === chats.page.ticket) : undefined,
        onQuote: Composer.enabled(writing, quote) ? () => compose(quote) : undefined,
        onCopy: copy && Chats.copyableText(recorded, blank) ? () => copy(selection) : undefined,
        onUseInEmail: addToEmail && Chats.textForEmail(recorded, blank, line.mine) ? () => addToEmail(selection) : undefined,
        onEditAgain: Composer.enabled(writing, editAgain) ? () => { board.type(line.text); compose(editAgain); } : undefined,
        onOpenLink: actions?.openLink,
        onReadAloud: stopReading ?? (canReadAloud && recorded && !blank && Chats.enabled(chats, readAloud) ? () => chat(readAloud) : undefined),
        readAloudActive: stopReading !== undefined,
        onPreview: onPreview && line.attachments?.length ? (id) => {
          const file = line.attachments?.find((one) => one.id === id);
          if (file) onPreview(file);
        } : undefined,
      });
    }
    return { messages, messagesAfterLater: messagesAfterLater.length === 0 ? undefined : messagesAfterLater };
  }, [actions, board, canReadAloud, chats, holding, later, onChoose, onOpenMaps, onPreview, onSettings, prepared, replying, runtime, settled, writing]);
}

// spec/app/assistant/search.md, "Story: Search my conversations"; spec/app/assistant/chats.md, "The list of conversations is read whenever it is shown"
export function useHistorySheets(
  chats: ReturnType<typeof useChats>,
  search: ReturnType<typeof useSearch>,
  seen: Pick<Seen, "hits" | "titles">,
  free: { replying: boolean; holding: boolean },
  beginSearch: (() => void) | undefined,
  returnSearchFocus: () => void,
) {
  const shown = chats.state;
  const finding = search.state;
  const searchHistory = beginSearch !== undefined && search.can({ type: "openSearch" }) ? beginSearch : undefined;
  const sheets = shown && finding ? (
    <>
      <AssistantSearchSheet
        open={finding.open}
        onReturnFocus={returnSearchFocus}
        onOpenChange={(open) => { if (!open && search.can({ type: "closeSearch" })) void search.send({ type: "closeSearch" }); }}
        search={{
          hits: seen.hits.slice(0, finding.shown).map((hit, at) => ({ id: String(at + 1), chat: seen.titles.get(hit.conversation) ?? "Ask Alpha", snippet: hit.text })),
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
            const open = { type: "openHit", hit: Number(id), conversation: hit.conversation, message: hit.message, here: hit.conversation === shown.chosen, ...free } as const;
            if (search.can(open)) void search.send(open);
          },
        }}
      />
    </>
  ) : null;
  return { search: searchHistory, sheets };
}

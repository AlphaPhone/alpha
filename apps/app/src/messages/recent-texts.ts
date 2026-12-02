// spec/app/messages/index.md, "The agent reads only the recent texts the owner asked about, and changes nothing"
import type { MessageRow, ThreadRow } from "@elizaos/os-bridges";
import { textShared } from "../../gen/app__messages.ts";
import { localMidnight, localMinute, sameNumber } from "../comms/index.vibe";

/** The span of texts the agent's read asked for. */
type TextWindow = "today" | "week" | "all";

/** One text as the agent's read shares it: its direction, the phone's local time, whether it is unread, and its bounded words. */
interface SharedText {
  readonly direction: "in" | "out";
  readonly at: string;
  readonly unread: boolean;
  readonly body: string;
}

/** The texts one conversation shares, oldest first, and whether the asked span holds more of them. */
interface SharedTexts {
  readonly texts: ReadonlyArray<SharedText>;
  readonly more: boolean;
  readonly bytes: number;
}

type WholeThread = Exclude<ThreadRow, { readonly incomplete: unknown }>;

/** The most conversations one read shares. */
const maxSharedConversations = 12;
const maxSharedTexts = 20;
const maxSharedBody = 500;
const maxParticipant = 128;
const week = 7 * 24 * 60 * 60 * 1000;
const wire = new TextEncoder();
const unsafe = /[\p{Cc}\u202a-\u202e\u2066-\u2069]/gu;

/** When the asked span starts on this phone's own clock: local midnight, seven days back, or no start at all. @throws {never} */
export function windowStart(window: TextWindow, now: number): number | undefined {
  return window === "all" ? undefined : window === "week" ? now - week : localMidnight(now);
}

/** Whether a conversation is with exactly the one `number`. @throws {never} */
export function soleNumber(addresses: ReadonlyArray<string>, number: string): boolean {
  const [only] = addresses;
  return addresses.length === 1 && only !== undefined && sameNumber(only, number);
}

function shared(text: string, limit: number, keepBreaks: boolean): string {
  const safe = text.toWellFormed().replace(unsafe, (found) => (keepBreaks && /[\t\n\r]/.test(found) ? found : " "));
  return safe.slice(0, limit).replace(/[\uD800-\uDBFF]$/u, "");
}

/** A conversation's name as the read shares it: bounded, on one line, and never empty. @throws {never} */
export function sharedParticipant(title: string): string {
  return shared(title, maxParticipant, false).trim() || "Unknown sender";
}

/** The conversations of the first page that fall in the asked span, newest first, and whether more exist than one read shares. @throws {never} */
export function askedThreads(rows: ReadonlyArray<ThreadRow>, further: boolean, since: number | undefined, unreadOnly: boolean, sole: ((addresses: ReadonlyArray<string>) => boolean) | undefined): { readonly threads: ReadonlyArray<WholeThread>; readonly more: boolean } {
  const whole = rows.flatMap((row) => ("incomplete" in row ? [] : [row]));
  const asked = whole
    .filter((row) => (since === undefined || row.date >= since) && (!unreadOnly || row.unread) && (sole === undefined || sole(row.addresses)))
    .sort((one, other) => other.date - one.date);
  const oldest = whole.at(-1);
  const beyond = further && (since === undefined || oldest === undefined || oldest.date >= since);
  return { threads: asked.slice(0, maxSharedConversations), more: asked.length > maxSharedConversations || whole.length !== rows.length || beyond };
}

/** The newest texts of one conversation's first page that fall in the asked span, oldest first, within `budget` bytes. @throws {never} */
export function askedTexts(rows: ReadonlyArray<MessageRow>, further: boolean, since: number | undefined, unreadOnly: boolean, budget: number): SharedTexts {
  const whole = rows.flatMap((row) => ("incomplete" in row ? [] : [row])).sort((one, other) => other.date - one.date);
  const asked = whole.filter((row) => textShared(since === undefined || row.date >= since, row.direction === "incoming", row.read, unreadOnly));
  const oldest = whole.at(-1);
  let more = asked.length > maxSharedTexts || whole.length !== rows.length || (further && (since === undefined || oldest === undefined || oldest.date >= since));
  let bytes = 0;
  const texts: SharedText[] = [];
  for (const row of asked.slice(0, maxSharedTexts)) {
    const body = shared(row.body, maxSharedBody, true);
    const text: SharedText = { direction: row.direction === "incoming" ? "in" : "out", at: localMinute(row.date), unread: row.direction === "incoming" && !row.read, body };
    const size = wire.encode(JSON.stringify(text)).byteLength + 1;
    if (bytes + size > budget) {
      more = true;
      break;
    }
    bytes += size;
    more ||= body.length !== row.body.length;
    texts.push(text);
  }
  return { texts: texts.reverse(), more, bytes };
}

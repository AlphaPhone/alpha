import { readTurnContext } from "@elizaos/agent";
import type { Exchange } from "../forward.ts";

/** One frame of a reply stream, as eliza's agent writes it (`.eliza/packages/agent/src/client/reply-frame.schema.vibe`), read loosely: the lever reports what it sees. */
type Frame = Readonly<Record<string, unknown>>;

/** What one turn's reply stream said: its text, the actions it ran with what each handed back, the tools it named on the way, and how it failed if it did. */
export interface Turn {
  readonly reply: string;
  readonly actions: readonly { readonly action: string; readonly data: unknown }[];
  readonly tools: readonly string[];
  readonly failureKind?: string;
  readonly error?: string;
  readonly ended: boolean;
}

const isRecord = (value: unknown): value is Record<string, unknown> => typeof value === "object" && value !== null && !Array.isArray(value);

/** The frames of a server-sent reply stream's text, skipping what is not one. */
function frames(text: string): Frame[] {
  return text.split("\n").flatMap((line) => {
    if (!line.startsWith("data:")) return [];
    try {
      const parsed: unknown = JSON.parse(line.slice(5).trim());
      return isRecord(parsed) ? [parsed] : [];
    } catch {
      return [];
    }
  });
}

/** The turn the exchange `stream` carried, from its frames; a refused post has no frames, and its status and body are the error. */
export function turnOf(stream: Exchange): Turn {
  const read = frames(stream.answered);
  const done = read.findLast((frame) => frame.type === "done");
  const ready = read.findLast((frame) => frame.type === "reply_ready");
  const failed = read.findLast((frame) => frame.type === "error");
  const last = done ?? ready ?? read.findLast((frame) => typeof frame.fullText === "string");
  const results = Array.isArray((done ?? ready)?.actionResults) ? (done ?? ready)?.actionResults as unknown[] : [];
  const refused = stream.status >= 400 ? `the agent refused the message: ${stream.status} ${stream.answered.slice(0, 300)}` : undefined;
  const error = failed === undefined ? refused : `${String(failed.code)}: ${String(failed.message)}`;
  return {
    reply: typeof last?.fullText === "string" ? last.fullText : "",
    actions: results.flatMap((result) => isRecord(result) && typeof result.action === "string" ? [{ action: result.action, data: result.data }] : []),
    tools: read.flatMap((frame) => frame.type === "tool" && typeof frame.name === "string" ? [frame.name] : []),
    ...(typeof done?.failureKind === "string" ? { failureKind: done.failureKind } : {}),
    ...(error === undefined ? {} : { error }),
    ended: done !== undefined || failed !== undefined || stream.ended,
  };
}

/** The type of every device operation found anywhere in `value`: an object under an `operation` key that names its `type`. */
export function operationTypes(value: unknown, found: string[] = [], depth = 0): string[] {
  if (depth > 12 || typeof value !== "object" || value === null) return found;
  if (Array.isArray(value)) {
    for (const one of value) operationTypes(one, found, depth + 1);
    return found;
  }
  for (const [key, held] of Object.entries(value)) {
    if (key === "operation" && isRecord(held) && typeof held.type === "string") found.push(held.type);
    operationTypes(held, found, depth + 1);
  }
  return found;
}

function jsonOr(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}

/** The body of `exchange` as JSON, or undefined where it is not. */
export const answeredJson = (exchange: Exchange): unknown => jsonOr(exchange.answered);

/** The screen the agent could read from the posted turn. */
export function postedScreen(exchange: Exchange) {
  const body = jsonOr(exchange.asked);
  return readTurnContext({ content: { metadata: isRecord(body) ? body.metadata : undefined } }).screen;
}

/** A device operation's receipt as the phone handed it back, with the type of the operation it answers. */
export interface Receipt { readonly operation: string; readonly outcome: string; readonly status?: string; readonly code?: string }

const receiptPath = /^\/api\/client-devices\/proposals\/[^/]+\/receipt$/u;

/** The receipt of every device operation the phone handed back over `exchanges`: its outcome, the status its result names, and the operation's type from the proposal the agent answered with. */
export function receiptsOf(exchanges: readonly Exchange[]): Receipt[] {
  return exchanges.flatMap((exchange) => {
    if (exchange.method !== "POST" || !receiptPath.test(exchange.path)) return [];
    const asked = jsonOr(exchange.asked);
    const receipt = isRecord(asked) && isRecord(asked.receipt) ? asked.receipt : undefined;
    const operation = operationTypes(answeredJson(exchange))[0] ?? "unknown";
    if (receipt === undefined) return [{ operation, outcome: "unreadable" }];
    const result = isRecord(receipt.result) ? receipt.result : {};
    return [{
      operation, outcome: String(receipt.outcome),
      ...(typeof result.status === "string" ? { status: result.status } : {}), ...(typeof receipt.code === "string" ? { code: receipt.code } : {}),
    }];
  });
}

/** Device operations of proposals named by the reply or acted on during the case. */
export function proposalOperationTypes(exchanges: readonly Exchange[], replyProposals: ReadonlyMap<string, unknown>): string[] {
  const path = "/api/client-devices/proposals";
  return exchanges.flatMap((exchange) => {
    if (!exchange.ended || exchange.status < 200 || exchange.status >= 300) return [];
    if (exchange.method === "POST" && exchange.path.startsWith(path + "/")) return operationTypes(answeredJson(exchange));
    if (exchange.method !== "GET" || exchange.path !== path) return [];
    const body = answeredJson(exchange);
    if (!isRecord(body) || !Array.isArray(body.proposals)) return [];
    return operationTypes(body.proposals.filter((proposal: unknown) =>
      isRecord(proposal) && typeof proposal.id === "string" && replyProposals.has(proposal.id)));
  });
}

const cut = 400;

/**
 * `value` as plain data a record can keep and compare: maps and sets as lists, long text cut short, and what is not
 * data left out. A journey's world holds functions, promises and embedded pictures the record has no use for.
 */
export function plainOf(value: unknown, depth = 0): unknown {
  if (value === null || typeof value === "boolean" || typeof value === "number") return value;
  if (typeof value === "string") return value.length > cut ? `${value.slice(0, cut)}… (${value.length} characters)` : value;
  if (typeof value !== "object" || depth > 7) return undefined;
  if (value instanceof Map) return plainOf([...value.entries()], depth + 1);
  if (value instanceof Set) return plainOf([...value.values()], depth + 1);
  if (Array.isArray(value)) return value.slice(0, 300).map((one) => plainOf(one, depth + 1) ?? null);
  if (value instanceof Promise || value instanceof Date || ArrayBuffer.isView(value) || value instanceof ArrayBuffer) return undefined;
  const kept: Record<string, unknown> = {};
  for (const [key, held] of Object.entries(value)) {
    const plain = plainOf(held, depth + 1);
    if (plain !== undefined) kept[key] = plain;
  }
  return kept;
}

/** One place where two records differ: the path to it, and what it held before and after. */
export interface Change { readonly path: string; readonly before?: unknown; readonly after?: unknown }

/** Where `after` differs from `before`, deepest first, a list compared item by item, at most `limit` places. */
export function changes(before: unknown, after: unknown, path = "", found: Change[] = [], limit = 150): Change[] {
  if (found.length >= limit || JSON.stringify(before) === JSON.stringify(after)) return found;
  const both = (check: (value: unknown) => boolean) => check(before) && check(after);
  if (both(Array.isArray)) {
    const [was, is] = [before as unknown[], after as unknown[]];
    for (let at = 0; at < Math.max(was.length, is.length); at += 1) changes(was[at], is[at], `${path}[${at}]`, found, limit);
    return found;
  }
  if (both(isRecord)) {
    const [was, is] = [before as Record<string, unknown>, after as Record<string, unknown>];
    for (const key of new Set([...Object.keys(was), ...Object.keys(is)])) changes(was[key], is[key], path === "" ? key : `${path}.${key}`, found, limit);
    return found;
  }
  found.push({ path, ...(before === undefined ? {} : { before }), ...(after === undefined ? {} : { after }) });
  return found;
}

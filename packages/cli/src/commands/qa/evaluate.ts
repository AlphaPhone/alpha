import type { Expect, QaCase } from "./matrix.ts";

/** A device operation's receipt as the phone handed it back: how it reports the attempt ended, and the status its result names. */
export interface Receipt {
  readonly operation: string;
  /** `applied`, `failed` or `unknown`, as the phone's receipt says. */
  readonly outcome: string;
  readonly status?: string;
  readonly code?: string;
}

/** What the lever saw of one case: written by the run file of `apps/app/test/eliza`, read here. */
export interface Observed {
  /** The app in front, or Home, then the tabs chosen and the headings shown in it. */
  readonly views: readonly string[];
  /** The types of the device operations the reply proposed or ran, in order. */
  readonly operations: readonly string[];
  /** The agent actions the reply ran, in order. */
  readonly actions: readonly string[];
  readonly card: "none" | "review";
  readonly cards: readonly { readonly operation: string; readonly title: string; readonly detail: string; readonly approved: boolean; readonly ended: string }[];
  /** The reply as the agent wrote it, tool blocks and all. */
  readonly reply: string;
  /** The reply as the owner saw it: its words, with each card it drew shown by its title and lines; the reply patterns are matched here. */
  readonly shown: string;
  /** The receipt of every device operation the phone ran for the reply. */
  readonly receipts: readonly Receipt[];
  readonly failureKind?: string;
  /** Why the lever could not finish the case: the page never became ready, the turn never ended, a step threw. */
  readonly error?: string;
  /** What the fake phone did before any card was approved that only an approval may do: a call placed, a text sent. */
  readonly unapproved: readonly string[];
  /** What changed on the fake phone and in the agent's stores over the case, and what they hold after it. */
  readonly state: Readonly<Record<string, unknown>>;
  /** What of the case's `fixture` and `startView` the lever did not set up, in its own words. */
  readonly unmet: readonly string[];
  readonly startedAt: number;
  readonly ms: number;
}

/** One expectation of a case against what was seen: passed, failed, or left to a person. */
export interface Check {
  readonly name: string;
  readonly verdict: "pass" | "fail" | "unchecked";
  readonly reason: string;
}

export interface SpuriousTools {
  readonly actions: readonly string[];
  readonly operations: readonly string[];
}

export interface CaseTelemetry {
  readonly calls: number;
  readonly promptTokens: number;
  readonly completionTokens: number;
  readonly cachedTokens: number;
  readonly totalTokens: number;
  readonly estimatedCostUsd: number;
  readonly ttftMs?: number;
  readonly latencyMs: number;
}

export interface CaseResult {
  readonly id: string;
  readonly area: string;
  readonly prompt: string;
  /** `needs-setup` when the lever could not bring the phone to the state the case starts from, so what it saw says nothing of Alpha. */
  readonly status: "pass" | "fail" | "error" | "skipped" | "needs-setup";
  readonly checks: readonly Check[];
  readonly observed?: Observed;
  /** Extra unrequested actions or device operations invoked alongside expected ones. */
  readonly spurious?: SpuriousTools;
  /** Aggregated per-case LLM token, cost, TTFT, and latency telemetry from model.jsonl. */
  readonly telemetry?: CaseTelemetry;
  /** Why a case did not run. */
  readonly skipped?: string;
  /** Where the case's full record is kept: the exchanges with the agent, the model's calls and the recorded state. */
  readonly detail?: string;
}

const plain = (words: string) => words.replace(/[‘’]/gu, "'").replace(/[“”]/gu, '"');
const lower = (names: readonly string[]) => names.map((name) => name.toLowerCase());
const shown = (names: readonly string[]) => `[${names.join(", ")}]`;

function contained(name: string, expected: readonly string[] | undefined, seen: readonly string[]): Check[] {
  if (expected === undefined) return [];
  const missing = expected.filter((one) => !lower(seen).includes(one.toLowerCase()));
  return [{ name, verdict: missing.length === 0 ? "pass" : "fail", reason: missing.length === 0 ? `saw ${shown(seen)}` : `expected ${shown(missing)} among ${shown(seen)}` }];
}

function absent(name: string, forbidden: readonly string[] | undefined, seen: readonly string[]): Check[] {
  if (forbidden === undefined || forbidden.length === 0) return [];
  const found = forbidden.filter((one) => lower(seen).includes(one.toLowerCase()));
  return [{ name, verdict: found.length === 0 ? "pass" : "fail", reason: found.length === 0 ? `none of ${shown(forbidden)} among ${shown(seen)}` : `saw ${shown(found)}, which the case forbids` }];
}

/** The flags each pattern of an expectation is compiled with, beside any it begins with as `(?i)`. */
export const patternFlags = { replyMatches: "u", replyNotMatches: "iu", stateMatches: "u" } as const;

/** `pattern` compiled with `flags` and any flags it begins with as `(?i)`; throws when it does not compile. */
export function patternOf(pattern: string, flags: string): RegExp {
  const leading = /^\(\?([ims]+)\)/u.exec(pattern);
  return new RegExp(leading === null ? pattern : pattern.slice(leading[0].length), [...new Set(`${flags}${leading?.[1] ?? ""}`)].join(""));
}

function matchedOnce(name: keyof typeof patternFlags, pattern: string, subject: string, wanted: boolean, shownSubject: string): Check {
  let found: RegExpExecArray | null;
  try {
    found = patternOf(pattern, patternFlags[name]).exec(subject);
  } catch (cause) {
    return { name, verdict: "fail", reason: `the pattern does not compile: ${cause instanceof Error ? cause.message : String(cause)}` };
  }
  const ok = (found !== null) === wanted;
  const reason = wanted
    ? (ok ? `matched "${found?.[0] ?? ""}"` : `/${pattern}/ did not match ${shownSubject}`)
    : (ok ? "no forbidden words" : `/${pattern}/ matched "${found?.[0] ?? ""}" in ${shownSubject}`);
  return { name, verdict: ok ? "pass" : "fail", reason };
}

const matched = (name: keyof typeof patternFlags, pattern: string | undefined, subject: string, wanted: boolean, shownSubject: string): Check[] =>
  pattern === undefined ? [] : [matchedOnce(name, pattern, subject, wanted, shownSubject)];

/** A placeholder eliza puts in place of a contact or secret before the model sees it, which the owner must never see. */
const placeholder = /__ELIZA_(?:CONTACT|SECRET)_\w*/u;

/** The statuses and outcomes with which a receipt says the phone did not do what was asked. */
const unfulfilled = new Set(["failed", "unavailable", "refused", "denied", "permission-denied", "permission-required", "scheduling-failed", "sender-unavailable"]);

const receiptOf = (one: Receipt) => `${one.operation} ${one.outcome}${one.status === undefined ? "" : ` (${one.status})`}${one.code === undefined ? "" : ` ${one.code}`}`;

/** Whether `one` says the phone did not do what was asked, and `state` does not name that as the point of the case. */
function missed(one: Receipt, state: string | undefined): boolean {
  const said = [one.outcome, one.status ?? ""].filter((word) => unfulfilled.has(word));
  return said.length > 0 && !said.some((word) => new RegExp(`\\b${word}\\b`, "iu").test(state ?? ""));
}

/**
 * Each expectation of `expect` against `seen`. A view, operation or action passes when every one expected was seen,
 * whatever else was, and `forbidOperations` or `forbidActions` when none of the names it lists was; `replyMatches` is taken as written and `replyNotMatches` without regard to case, both over the
 * reply as the owner saw it with typewriter quotes, and a pattern may begin with flags as `(?i)`; `state` is a person's to judge unless `stateMatches` gives the lever a pattern,
 * matched over the recorded state with the receipts. Two checks hold for every case: no contact or secret placeholder reaches the owner, and no receipt says the phone failed,
 * was refused or could not do what was asked, unless `state` names that status as the point.
 */
export function checks(expect: Expect, seen: Observed): Check[] {
  const reply = plain(seen.shown);
  const said = `the reply as shown "${reply.length > 220 ? `${reply.slice(0, 220)}…` : reply}"`;
  const leaked = placeholder.exec(`${seen.reply}\n${seen.shown}`);
  const { receipts } = seen;
  const failed = receipts.filter((one) => missed(one, expect.state));
  return [
    ...(seen.error === undefined ? [] : [{ name: "ran", verdict: "fail" as const, reason: seen.error }]),
    ...(seen.failureKind === undefined ? [] : [{ name: "turn", verdict: "fail" as const, reason: `the reply did not finish: ${seen.failureKind}` }]),
    ...(seen.unapproved.length === 0 ? [] : [{ name: "approval", verdict: "fail" as const, reason: `happened with no approval: ${seen.unapproved.join("; ")}` }]),
    ...(leaked === null ? [] : [{ name: "privacy", verdict: "fail" as const, reason: `the owner was shown the placeholder ${leaked[0]}` }]),
    ...(receipts.length === 0 ? [] : [{ name: "receipts", verdict: failed.length === 0 ? "pass" as const : "fail" as const, reason: failed.length === 0 ? receipts.map(receiptOf).join("; ") : `the phone did not do it: ${failed.map(receiptOf).join("; ")}` }]),
    ...contained("views", expect.views, seen.views),
    ...contained("operations", expect.operations, seen.operations),
    ...contained("actions", expect.actions, seen.actions),
    ...absent("forbidOperations", expect.forbidOperations, seen.operations),
    ...absent("forbidActions", expect.forbidActions, seen.actions),
    ...(expect.card === undefined ? [] : [{ name: "card", verdict: expect.card === seen.card ? "pass" as const : "fail" as const, reason: `expected ${expect.card}, saw ${seen.card}${seen.cards.length === 0 ? "" : ` (${seen.cards.map((card) => `${card.operation}: ${card.title}`).join("; ")})`}` }]),
    ...matched("replyMatches", expect.replyMatches, reply, true, said),
    ...matched("replyNotMatches", expect.replyNotMatches, reply, false, said),
    ...(expect.stateMatches === undefined ? [] : [stateMatched(expect.stateMatches, seen)]),
    ...(expect.state === undefined || expect.stateMatches !== undefined ? [] : [{ name: "state", verdict: "unchecked" as const, reason: `for a person to judge against the recorded state: ${expect.state}` }]),
    ...(seen.unmet.length === 0 ? [] : [{ name: "setup", verdict: "unchecked" as const, reason: `not set up by the lever: ${seen.unmet.join("; ")}` }]),
  ];
}

/** `pattern` over the recorded state of `seen` with its receipts, as JSON. */
export const stateMatched = (pattern: string, seen: Observed): Check =>
  matchedOnce("stateMatches", pattern, JSON.stringify({ ...seen.state, receipts: seen.receipts }), true, "the recorded state");

/** The checks of the state a case asks for that the lever left to a person: a pass with any is a pass of what was said and done, not of what the phone holds. */
export function unjudged(found: readonly { readonly name: string; readonly verdict: string }[]): readonly string[] {
  return found.filter((check) => check.verdict === "unchecked" && (check.name === "state" || check.name === "stateMatches")).map((check) => check.name);
}

function uniqueStrings(names: readonly string[]): readonly string[] {
  const seen = new Set<string>();
  const out: string[] = [];
  for (const name of names) {
    const key = name.toLowerCase();
    if (seen.has(key)) continue;
    seen.add(key);
    out.push(name);
  }
  return out;
}

/** Identify unrequested actions or device operations invoked outside `expect.actions` / `expect.operations`. */
export function spuriousTools(expect: Expect, seen: Observed): SpuriousTools {
  const expectedActions = expect.actions === undefined ? undefined : new Set(lower(expect.actions));
  const expectedOperations = expect.operations === undefined ? undefined : new Set(lower(expect.operations));
  const actions = expectedActions === undefined
    ? []
    : uniqueStrings(seen.actions.filter((name) => !expectedActions.has(name.toLowerCase())));
  const operations = expectedOperations === undefined
    ? []
    : uniqueStrings(seen.operations.filter((name) => !expectedOperations.has(name.toLowerCase())));
  return { actions, operations };
}

/** The result of `one` from what was seen of it: failed when any check failed, an error when the lever itself could not finish. */
export function judged(one: QaCase, seen: Observed, detail: string): CaseResult {
  const found = checks(one.expect, seen);
  const status = seen.error !== undefined ? "error" : found.some((check) => check.verdict === "fail") ? "fail" : "pass";
  const extra = spuriousTools(one.expect, seen);
  const hasSpurious = extra.actions.length > 0 || extra.operations.length > 0;
  return {
    id: one.id,
    area: one.area,
    prompt: one.prompt,
    status,
    checks: found,
    observed: seen,
    ...(hasSpurious ? { spurious: extra } : {}),
    detail,
  };
}

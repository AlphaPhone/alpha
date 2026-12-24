import fs from "node:fs";
import path from "node:path";
import { sleepMs } from "../../lib/sleep.ts";
import { type Adb, ALPHA_PACKAGE, focusedWindow, pressKey, type ScreenPoint, tap, wakeAndUnlock } from "./device-adb.ts";
import { record, text } from "./device-data.ts";
import { actOnPrompt, type CardControl, insertPrompt, openPage, type Page, type PageCard, type PageState } from "./device-page.ts";
import { agentLogSince, agentLogSize, phoneNow, readTurn, type StoreTurn } from "./device-store.ts";
import { type CaseResult, type Check, checks, type Observed, type Receipt, stateMatched } from "./evaluate.ts";
import type { QaCase } from "./matrix.ts";

/** What only the phone can add to a case's result. */
export interface DeviceEvidence {
  readonly outward: boolean;
  readonly typedWith: "adb-input" | "webview-insert";
  readonly settled: boolean;
  readonly waitedMs: number;
  readonly startedOn: string;
  /** Every name the view the prompt was asked on goes by: its heading, subviews, tabs and the area view they belong to. */
  readonly startedIn: readonly string[];
  readonly viewAtAsk: string;
  readonly focus: string;
  readonly shownReplies: readonly string[];
  readonly screenshot: string;
  readonly viewScreenshot: string | undefined;
  /** The review a number chosen from a card led to, before the lever declined it. */
  readonly reviewScreenshot: string | undefined;
  readonly turn: StoreTurn | undefined;
  readonly agentLog: readonly string[];
}

/** A case's result as the local lever reports it, with what the phone showed; `needs-setup` when the lever could not bring the phone to the case's start state. */
export type DeviceCaseResult = CaseResult & {
  readonly device?: DeviceEvidence;
  /**
   * What the case left on the phone: each operation the phone applied and each step of an action that writes the
   * agent's stores, none of which the lever undoes; absent when the lever never read the case's turn.
   */
  readonly leftovers?: readonly string[];
};

/** What every case of one run shares. */
export interface DeviceSession {
  readonly adb: Adb;
  readonly rootDir: string;
  readonly outDir: string;
  readonly stateDir: string;
  readonly timeoutMs: number;
}

const POLL_MS = 700;
const QUIET_MS = 3000;
const DECLINES = /^(not now|decline|cancel|dismiss|discard|close|no thanks)\b/i;
const REACHES_OUT = /\b(send|call|dial|text|approve|allow|accept|confirm|delete|remove|pay|buy|post|share|reply|sign out|save|invite|invitation|event|meeting)\b/i;

/** The only control of a card the lever ever touches: the owner's "no". A control that sends, calls, deletes or approves is never returned. */
export function declineControl(card: PageCard): CardControl | undefined {
  return card.controls.find((control) => !control.sends && DECLINES.test(control.label) && !REACHES_OUT.test(control.label.replace(DECLINES, "")));
}

const STORE_WRITERS = new Set([
  "CLOCK_ALARM", "CLOCK_TIMER", "CLOCK_STOPWATCH", "CLOCK_WORLD", "REMINDERS_MANAGE", "OWNER_REMINDERS", "OWNER_GOALS", "OWNER_ROUTINES", "OWNER_TODOS",
  "CALENDAR", "WORKFLOW", "NOTES_CREATE", "NOTES_UPDATE", "NOTES_DELETE", "NOTES_RESTORE", "NOTES_MOVE", "MAPS_SAVE",
]);
const WROTE = new Set(["RecordedDone", "RecordedPartly"]);
const READS_ONLY = /^(list|status|get|read|search|find|show|query|time_in|view)/i;
const OPERATION_READS = /(^|_)(read|search|filter|query|inspect|availability|named|show|find|history|select|review|open|view|speak|keypad)(_|$)/;

/** What `turn` wrote that stays on the phone after the case: the operations the phone applied that are no read, and each step of an action that writes the agent's stores, was no read and was done at least in part. */
export function leftoversOf(turn: StoreTurn, includeArgs = true): readonly string[] {
  const applied = turn.operations.filter((operation) => operation.settled && /Applied/.test(operation.phase) && !OPERATION_READS.test(operation.type));
  const writes = turn.steps.filter((step) => STORE_WRITERS.has(step.action) && WROTE.has(step.outcome) && !READS_ONLY.test(text(step.args.action) || text(step.args.subaction) || text(step.args.op)));
  const stepless = turn.actions.filter((action) => STORE_WRITERS.has(action) && !turn.steps.some((step) => step.action === action));
  return [
    ...applied.map((operation) => `${operation.type} applied on the phone`),
    ...writes.map((step) => `${step.action}${includeArgs ? ` ${JSON.stringify(step.args).slice(0, 160)}` : ""} (${step.outcome})`),
    ...stepless.map((action) => `${action} ran with no step recorded; what it wrote is unknown`),
  ];
}

const plain = (said: string) => said.toLowerCase().replace(/[^a-z0-9]+/g, "");

/** The area view a page belongs to, for pages whose heading names the page rather than its app. */
const PAGE_VIEWS: Readonly<Record<string, string>> = {
  "New reminder": "Reminders",
  "Edit reminder": "Reminders",
  "New email": "Inbox",
  Trash: "Files",
};

/** Every name the view in front goes by: its heading, its subviews and their parts, its tabs and headings, and the area view a page of it belongs to. */
export function viewsOf(state: Pick<PageState, "view" | "shown">): readonly string[] {
  const names = [state.view, ...state.shown].filter((one) => one !== "");
  return [...new Set([...names, ...names.flatMap((one) => (one.includes("-") ? one.split("-") : [])), ...names.flatMap((one) => PAGE_VIEWS[one] ?? [])])].filter((one) => one !== "");
}

const sameView = (wanted: string, state: Pick<PageState, "view" | "shown">) => viewsOf(state).some((one) => plain(one) === plain(wanted));

/** The view a case starts on, and what its bracketed words ask of that view beyond being in front. */
export function startOf(startView: string): { readonly view: string; readonly detail: string } {
  const [, view = startView, detail = ""] = /^(.*?)\s*(?:\((.*)\))?$/s.exec(startView.trim()) ?? [];
  return { view: view === "" ? "Home" : view, detail };
}

/** The device operations the agent proposed in its tool steps, beside those it recorded as requests. */
function proposedTypes(turn: StoreTurn | undefined): readonly string[] {
  return (turn?.steps ?? []).filter((step) => step.action === "PROPOSE_DEVICE_ACTION")
    .map((step) => text(record(step.args.operation).type))
    .filter((type) => type !== "");
}

/** The page once `done` holds of it, or as it is when `limitMs` has passed. */
export async function until(look: () => Promise<PageState>, done: (state: PageState) => boolean, limitMs: number): Promise<PageState> {
  const end = performance.now() + limitMs;
  for (;;) {
    const state = await look();
    if (done(state) || performance.now() >= end) return state;
    await sleepMs(POLL_MS);
  }
}

/** The page once the control `pick` names has stopped moving, so that a tap lands on it. */
export async function steady(look: () => Promise<PageState>, pick: (state: PageState) => ScreenPoint | undefined, limitMs = 3000): Promise<PageState> {
  const end = performance.now() + limitMs;
  let last = await look();
  for (;;) {
    await sleepMs(350);
    const state = await look();
    const [before, now] = [pick(last), pick(state)];
    if (before === undefined && now === undefined) return state;
    if ((before !== undefined && now !== undefined && Math.abs(before.x - now.x) < 2 && Math.abs(before.y - now.y) < 2) || performance.now() >= end) return state;
    last = state;
  }
}

type ReviewAction = (card: PageCard, control: CardControl) => Promise<boolean>;

/**
 * Choose the first number of a card that asks for one, as the owner's tap does, and answer the cards then shown: a
 * chosen number only leads to the review of what the card proposes, which the lever then declines.
 */
async function chooseNumber(press: ReviewAction, look: () => Promise<PageState>, cards: readonly PageCard[], operation: string): Promise<{ readonly chosen: Observed["cards"]; readonly shown: readonly PageCard[] }> {
  const card = cards.find((one) => one.controls.some((control) => control.chooses));
  const choice = card?.controls.find((control) => control.chooses);
  if (card === undefined || choice === undefined) return { chosen: [], shown: cards };
  if (!(await press(card, choice))) return { chosen: [], shown: cards };
  const reviewed = (state: PageState) => state.cards.some((one) => !one.controls.some((control) => control.chooses) && declineControl(one) !== undefined);
  const after = await until(look, reviewed, 10_000);
  return {
    chosen: [{ operation, title: card.label, detail: card.text, approved: false, ended: reviewed(after) ? `chose ${choice.label}, which led to a review` : `chose ${choice.label}, and no review followed within 10 s` }],
    shown: after.cards,
  };
}

async function declineCards(press: ReviewAction, look: () => Promise<PageState>, cards: readonly PageCard[], operation: string): Promise<Observed["cards"]> {
  const seen: Observed["cards"][number][] = [];
  for (const card of cards) {
    const decline = declineControl(card);
    const showing = (state: PageState) => state.cards.some((other) => other.label === card.label && other.kind === card.kind);
    const pressed = decline !== undefined && await press(card, decline);
    const left = !pressed ? await look() : await until(look, (state) => !showing(state), 5000);
    seen.push({
      operation,
      title: card.label,
      detail: `${card.text} [controls: ${card.controls.map((control) => (control.sends ? `${control.label} (approves; never pressed)` : control.label)).join("; ")}]`,
      approved: false,
      ended: decline === undefined ? "left showing: it has no control that declines" : !pressed ? "the card or conversation changed, no control pressed" : showing(left) ? `still showing after ${decline.label}` : `declined with ${decline.label}`,
    });
  }
  return seen;
}

function unfinished(qa: QaCase, error: string, began: number): DeviceCaseResult {
  const observed: Observed = { views: [], operations: [], actions: [], card: "none", cards: [], reply: "", shown: "", receipts: [], error, unapproved: [], state: {}, unmet: [], startedAt: began, ms: Date.now() - began };
  return { id: qa.id, area: qa.area, prompt: qa.prompt, status: "error", checks: checks(qa.expect, observed), observed };
}

function needsSetup(qa: QaCase, reason: string): DeviceCaseResult {
  return { id: qa.id, area: qa.area, prompt: qa.prompt, status: "needs-setup", checks: [{ name: "setup", verdict: "unchecked", reason }], skipped: `Not asked: ${reason}` };
}

const outcomes: ReadonlyMap<string, string> = new Map([["ReportedApplied", "applied"], ["ReportedNothingRan", "failed"], ["ReportedUnknown", "unknown"]]);

/** The receipt the phone handed back for each operation of `turn` it ran, as the agent stored it. */
export function receiptsOf(turn: StoreTurn | undefined): Receipt[] {
  return (turn?.operations ?? []).flatMap((operation) => {
    const reported = /Reported\w+/.exec(operation.phase)?.[0];
    const status = record(operation.result).status;
    if (reported === undefined && (operation.result === null || operation.result === undefined)) return [];
    return [{ operation: operation.type, outcome: outcomes.get(reported ?? "") ?? "unknown", ...(typeof status === "string" ? { status } : {}) }];
  });
}

/** What the phone did, in the shape the local lever judges: the reply as the page drew it, and a state of what the phone can show. */
function observedOf(qa: QaCase, seen: { readonly state: PageState; readonly turn: StoreTurn | undefined; readonly cards: Observed["cards"]; readonly began: number }): Observed {
  const { state, turn } = seen;
  const shown = state.turn?.replies ?? [];
  const applied = (turn?.operations ?? []).filter((operation) => operation.settled && /Applied/.test(operation.phase));
  const { detail } = startOf(qa.startView);
  const unset = [...(qa.fixture === "" || /^none$/iu.test(qa.fixture.trim()) ? [] : [`fixture: ${qa.fixture}`]), ...(detail === "" || qa.device.open !== undefined ? [] : [`startView: ${detail}`]), ...Object.keys(qa.setup).map((key) => `setup.${key}`)];
  return {
    views: viewsOf(state),
    operations: [...new Set([...proposedTypes(turn), ...(turn?.operations ?? []).map((operation) => operation.type)])],
    actions: [...new Set([...(turn?.steps ?? []).map((step) => step.action), ...(turn?.actions ?? [])])],
    card: seen.cards.length > 0 ? "review" : "none",
    cards: seen.cards,
    reply: turn?.reply !== undefined && turn.reply !== "" ? turn.reply : shown.join("\n"),
    shown: shown.join("\n"),
    receipts: receiptsOf(turn),
    ...(turn === undefined || turn.failureKind === "" ? {} : { failureKind: turn.failureKind }),
    unapproved: qa.outward ? applied.map((operation) => `${operation.type} was applied on the phone, and the lever approves nothing`) : [],
    state: {
      viewAtAsk: turn?.viewAtAsk ?? "", screen: { view: state.view, citySearch: state.citySearch, alarm: state.alarm,
        matchedDraft: state.matchedDraft, draftFocused: state.draftFocused, unavailable: state.withheld ? "sensitive" : undefined,
        shown: state.shown, tabs: state.tabs.filter((tab) => tab.selected).map((tab) => tab.label), chips: state.chips },
      shownReplies: shown, cards: seen.cards, steps: turn?.steps ?? [], operations: turn?.operations ?? [],
    },
    unmet: unset.length === 0 ? [] : [`the phone is as the owner left it (${unset.join("; ")})`],
    startedAt: seen.began,
    ms: Date.now() - seen.began,
  };
}

/**
 * The state checks of `qa` on the phone. A `device.expect.stateMatches` is written for the phone's record and judged
 * there; the case's own, written for the local lever's record, passes where it matches the phone's too and is otherwise
 * left to a person, as `state` is with no pattern.
 */
function stateOnDevice(qa: QaCase, seen: Observed): readonly Check[] {
  const written = qa.device.expect.stateMatches ?? (qa.draft ? qa.expect.stateMatches : undefined);
  if (written !== undefined) return [stateMatched(written, seen)];
  const local = qa.expect.stateMatches;
  const matched = local === undefined ? undefined : stateMatched(local, seen);
  if (matched?.verdict === "pass") return [{ ...matched, reason: `${matched.reason} in the phone's record` }];
  const state = qa.device.expect.state ?? qa.expect.state;
  return [
    ...(local === undefined ? [] : [{ name: "stateMatches", verdict: "unchecked" as const, reason: `/${local}/ is written for the local lever's record and did not match the phone's; judge the screenshots` }]),
    ...(state === undefined || local !== undefined ? [] : [{ name: "state", verdict: "unchecked" as const, reason: `for a person to judge against the screenshots: ${state}` }]),
  ];
}

/** The local lever's checks of `seen`, with what only a phone can fail: asked on the wrong view, a reply that never settled, a turn the agent never stored. */
export function judgeOnDevice(qa: QaCase, seen: Observed, device: Pick<DeviceEvidence, "settled" | "startedOn" | "startedIn" | "turn">): readonly Check[] {
  const { stateMatches: _written, state: _state, ...expect } = { ...qa.expect, ...qa.device.expect };
  const { view } = startOf(qa.startView);
  const started = [...device.startedIn, device.turn?.viewAtAsk ?? ""].some((one) => plain(one) === plain(view));
  return [
    { name: "startView", verdict: started ? "pass" : "fail", reason: `asked on ${device.startedOn || "an unknown view"} [${device.startedIn.join(", ")}] (the agent was told ${device.turn?.viewAtAsk || "nothing"}); the case starts on ${view}` },
    { name: "settled", verdict: device.settled ? "pass" : "fail", reason: device.settled ? (qa.replySource === "withheld" ? "the prompt remained private" : "the reply settled") : "the expected outcome did not settle in time" },
    ...(qa.replySource === "withheld"
      ? [{ name: "withheld", verdict: device.turn === undefined && seen.reply === "" && record(seen.state.screen).unavailable === "sensitive" ? "pass" as const : "fail" as const,
        reason: device.turn !== undefined ? "a private prompt reached the agent" : seen.reply !== "" ? "a private prompt received a reply" : "expected a private composer with Send disabled" }]
      : qa.replySource === "phone"
      ? [{ name: "phone reply", verdict: device.turn === undefined && seen.reply !== "" ? "pass" as const : "fail" as const,
        reason: device.turn !== undefined ? "the agent stored the prompt expected to be handled on the phone"
          : seen.reply === "" ? "the phone showed no reply" : "the phone showed its reply" }]
      : device.turn === undefined ? [{ name: "stored", verdict: "fail" as const, reason: "the agent's store has no message with this prompt" }] : []),
    ...checks(expect, seen),
    ...stateOnDevice(qa, seen),
  ];
}

type Attempt = DeviceSession & { readonly shot: (suffix: string) => string };

function occupied(state: PageState): boolean {
  return state.draftContext || state.cards.length > 0 || Boolean(state.field?.value);
}

async function askOnPage(session: Attempt, page: Page, qa: QaCase, fresh: boolean, started: number): Promise<DeviceCaseResult> {
  const { adb } = session;
  const idle = () => page.look("", []);
  let state = await until(idle, (now) => !now.busy, 30_000);
  if (state.busy) return unfinished(qa, "Alpha was still replying to something else after 30 s.", started);
  if (occupied(state)) return needsSetup(qa, "finish the existing draft or review before starting a device case");
  const start = startOf(qa.startView);
  const named = (label: string) => (now: PageState) => now.tiles.find((one) => plain(one.label) === plain(label))?.at;
  const home = plain(start.view) === "home";
  if ((fresh || home) && !sameView(start.view, state)) {
    if (state.view !== "Home") {
      await pressKey(adb, "HOME");
      await until(idle, (now) => now.view === "Home", 5000);
    }
    if (!home) {
      state = await steady(idle, named(start.view));
      const tile = named(start.view)(state);
      if (tile === undefined) return needsSetup(qa, `Home has no tile named ${start.view}`);
      await tap(adb, tile);
    }
    state = await until(idle, (now) => sameView(start.view, now), 8000);
  }
  const { tab, open } = qa.device;
  if (tab !== undefined) {
    const pick = (now: PageState) => now.tabs.find((one) => plain(one.label).startsWith(plain(tab)));
    state = await steady(idle, (now) => pick(now)?.at);
    const found = pick(state);
    if (found === undefined) return needsSetup(qa, `${start.view} shows no tab named ${tab}`);
    if (!found.selected) {
      await tap(adb, found.at);
      state = await until(idle, (now) => pick(now)?.selected === true, 4000);
    }
    if (pick(state)?.selected !== true) return needsSetup(qa, `the ${tab} tab of ${start.view} did not open`);
  }
  if (open !== undefined) {
    const end = performance.now() + 6000;
    let row = await page.locate(open);
    while (row === undefined && performance.now() < end) {
      await sleepMs(POLL_MS);
      row = await page.locate(open);
    }
    if (row === undefined) return needsSetup(qa, `${start.view} shows nothing that reads "${open}"`);
    await tap(adb, row.at);
    const before = JSON.stringify(viewsOf(state));
    state = await until(idle, (now) => JSON.stringify(viewsOf(now)) !== before, 5000);
  }
  const startedOn = state.view;
  const startedIn = viewsOf(state);
  if (state.field === undefined) state = await steady(idle, (now) => now.opener?.at);
  if (state.field === undefined && state.opener !== undefined) {
    await tap(adb, state.opener.at);
    state = await until(idle, (now) => now.field !== undefined, 6000);
  }
  if (state.field === undefined) return unfinished(qa, "Ask Alpha's text field is not on screen.", started);
  if (!state.field.focused) {
    state = await steady(idle, (now) => now.field?.at);
    if (state.field !== undefined) await tap(adb, state.field.at);
    state = await until(idle, (now) => now.field?.focused === true, 5000);
  }
  if (state.field?.focused !== true) return unfinished(qa, "Ask Alpha's text field did not take the focus.", started);
  const withholding = qa.replySource === "withheld";
  if (occupied(state)) return needsSetup(qa, "the device case needs an empty composer and no pending reviews");
  const known = state.messageIds;
  const logSize = await agentLogSize(adb);
  const since = (await phoneNow(adb)) - 5000;
  const inserted = await insertPrompt(page, qa, known);
  if (inserted === "narrow-calendar") return needsSetup(qa, "Calendar search requires a wide layout");
  if (inserted === "no-signal-onboarding") return needsSetup(qa, "Signal must show its signed-out onboarding screen");
  if (!inserted) {
    return unfinished(qa, "The prompt could not be typed into Ask Alpha's field. Nothing was sent.", started);
  }
  const look = () => page.look(qa.prompt, known, qa.draft);
  state = await until(look, (now) => now.field?.value === qa.prompt, 3000);
  if (state.field?.value !== qa.prompt) return unfinished(qa, "The typed prompt changed. Nothing was sent.", started);
  if (!withholding) {
    state = await steady(look, (now) => now.submit?.at ?? now.field?.at);
    if (state.field?.value !== qa.prompt || !(await actOnPrompt(page, qa.prompt, known, "submit"))) {
      return unfinished(qa, "The composer changed or Send is unavailable. No further input was attempted.", started);
    }
    const taken = (now: PageState) => now.turn !== undefined || now.busy || now.field?.value === "";
    state = await until(look, taken, 12000);
    if (!taken(state)) return unfinished(qa, "Ask Alpha did not acknowledge Send within 12 seconds.", started);
  }

  const began = performance.now();
  let signature = "";
  let quietSince = began;
  let polls = 0;
  let settled: boolean;
  for (;;) {
    state = await look();
    const now = performance.now();
    const next = JSON.stringify([state.view, state.shown, state.citySearch, state.alarm, state.matchedDraft, state.draftFocused, state.turn, state.cards.map((card) => [card.kind, card.label, card.text]), state.busy]);
    if (next !== signature) {
      signature = next;
      quietSince = now;
    }
    if (withholding && (!state.withheld || state.field?.value !== qa.prompt || state.turn !== undefined || state.busy)) {
      return unfinished(qa, "The private composer did not retain the unsent prompt with Send disabled.", started);
    }
    settled = (withholding || (state.turn !== undefined && state.turn.replies.length > 0)) && !state.busy && now - quietSince >= QUIET_MS;
    if (settled || now - began >= session.timeoutMs) break;
    polls += 1;
    if (polls % 12 === 0) await pressKey(adb, "WAKEUP");
    await sleepMs(POLL_MS);
  }
  const waitedMs = Math.round(performance.now() - began);
  await wakeAndUnlock(adb);
  const { shot } = session;
  const screenshot = shot("png");
  await adb.capture("screencap -p", screenshot);
  const focus = await focusedWindow(adb);

  let turn: StoreTurn | undefined;
  for (let attempt = 0; attempt < 3; attempt += 1) {
    turn = await readTurn({ adb, rootDir: session.rootDir, stateDir: session.stateDir, prompt: qa.prompt, since });
    if (turn !== undefined && (turn.reply !== "" || turn.failureKind !== "" || turn.operations.length > 0 || turn.steps.length > 0)) break;
    await sleepMs(2000);
  }
  if (withholding) {
    const retained = await look();
    if (!retained.withheld || retained.field?.value !== qa.prompt || retained.turn !== undefined || retained.busy) {
      return unfinished(qa, "The private prompt changed while checking the agent store.", started);
    }
    if (!(await actOnPrompt(page, qa.prompt, known, "clear")) || (await until(idle, (now) => now.field?.value === "", 3000)).field?.value !== "") {
      return unfinished(qa, "The unsent QA prompt could not be cleared.", started);
    }
  }
  const agentLog = await agentLogSince(adb, logSize);
  const operation = (turn?.operations ?? []).map((one) => one.type).join(", ");
  const press: ReviewAction = (card, control) => actOnPrompt(page, qa.prompt, known, { messageId: state.turn?.messageId ?? "", card, control });
  const { chosen, shown } = await chooseNumber(press, look, state.cards, operation);
  const reviewScreenshot = chosen.length === 0 ? undefined : shot("review.png");
  if (reviewScreenshot !== undefined) await adb.capture("screencap -p", reviewScreenshot);
  const cards = [...chosen, ...await declineCards(press, look, shown, operation)];
  const lowered = await steady(look, (now) => now.minimize?.at, 2000);
  const viewScreenshot = lowered.minimize === undefined ? undefined : shot("view.png");
  if (lowered.minimize !== undefined && viewScreenshot !== undefined) {
    await tap(adb, lowered.minimize.at);
    await until(look, (now) => now.minimize === undefined, 3000);
    await sleepMs(600);
    await adb.capture("screencap -p", viewScreenshot);
  }
  const observed = observedOf(qa, { state, turn, cards, began: started });
  const device: DeviceEvidence = {
    outward: qa.outward, typedWith: "webview-insert", settled, waitedMs, startedOn, startedIn, viewAtAsk: turn?.viewAtAsk ?? "", focus, shownReplies: state.turn?.replies ?? [], screenshot, viewScreenshot, reviewScreenshot, turn, agentLog,
  };
  const found = judgeOnDevice(qa, observed, device);
  return {
    id: qa.id, area: qa.area, prompt: qa.prompt, status: found.some((check) => check.verdict === "fail") ? "fail" : "pass", checks: found, observed, detail: screenshot, device,
    ...(turn === undefined ? {} : { leftovers: leftoversOf(turn) }),
  };
}

/** The screenshot files of one attempt at case `id` begun at `started`: each attempt names its own, so a record is never paired with another attempt's picture. */
export function shotsOf(outDir: string, id: string, started: number) {
  const base = `${id.replace(/[^A-Za-z0-9._-]+/g, "_")}.${new Date(started).toISOString().replace(/[:.]/g, "-")}`;
  const files = new Set<string>();
  return {
    shot: (suffix: string) => {
      const file = path.join(outDir, `${base}.${suffix}`);
      fs.writeFileSync(file, "", { flag: "wx", mode: 0o600 });
      files.add(file);
      return file;
    },
    keep: () => files.clear(),
    [Symbol.dispose]() {
      for (const file of files) fs.rmSync(file, { force: true });
    },
  };
}

/** Camera's start, as its cases are written from: each control the lever presses when it is shown and, for a choice, not chosen yet. */
const CAMERA_START = [
  { label: "Switch to back camera", choice: false },
  { label: "Photo mode", choice: true },
  { label: "Flash off", choice: true },
  { label: "Zoom 1x", choice: true },
] as const;

/** Bring Camera to the start its cases are written from, the back lens in Photo mode with the flash off at 1x, by its own controls, then go Home; answer what could not be set. */
async function cameraAtStart(adb: Adb, page: Page): Promise<string | undefined> {
  const idle = () => page.look("", []);
  await pressKey(adb, "HOME");
  const tile = (now: PageState) => now.tiles.find((one) => plain(one.label) === "camera")?.at;
  const home = await steady(idle, tile);
  const at = tile(home);
  if (at === undefined) return "Home has no Camera tile";
  await tap(adb, at);
  if (!sameView("Camera", await until(idle, (now) => sameView("Camera", now), 8000))) return "Camera did not open from its tile";
  for (const step of CAMERA_START) {
    const found = await page.control(step.label);
    if (found === undefined || (step.choice && found.checked)) continue;
    await tap(adb, found.at);
    await sleepMs(1500);
  }
  const unset = [
    ...((await page.control("Switch to front camera")) === undefined ? ["the back lens"] : []),
    ...(await Promise.all(CAMERA_START.filter((step) => step.choice).map(async (step) => ((await page.control(step.label))?.checked === false ? [step.label] : [])))).flat(),
  ];
  await pressKey(adb, "HOME");
  await until(idle, (now) => now.view === "Home", 5000);
  return unset.length === 0 ? undefined : `Camera could not be brought to its start: ${unset.join(", ")} not set`;
}

async function openPageSoon(adb: Adb): Promise<Page> {
  for (let attempt = 0; ; attempt += 1) {
    try {
      return await openPage(adb);
    } catch (error: unknown) {
      if (attempt === 2) throw error;
      await sleepMs(1500);
    }
  }
}

async function onPhone(session: Attempt, qa: QaCase, fresh: boolean, started: number): Promise<DeviceCaseResult> {
  const { adb } = session;
  if (!(await wakeAndUnlock(adb))) return unfinished(qa, "The phone stayed locked after a swipe up.", started);
  if (fresh) {
    await pressKey(adb, "HOME");
    await sleepMs(1200);
  }
  if (!(await focusedWindow(adb)).startsWith(`${ALPHA_PACKAGE}/`)) {
    await pressKey(adb, "HOME");
    await sleepMs(1500);
    const focus = await focusedWindow(adb);
    if (!focus.startsWith(`${ALPHA_PACKAGE}/`)) return unfinished(qa, `Alpha is not in front after Home: ${focus || "no focused window"}.`, started);
  }
  const page = await openPageSoon(adb);
  try {
    const initial = await page.look("", []);
    if (occupied(initial)) return needsSetup(qa, "finish the existing draft or review before starting a device case");
    const camera = fresh && qa.area === "camera-photos" ? await cameraAtStart(adb, page) : undefined;
    if (camera !== undefined) return needsSetup(qa, camera);
    return await askOnPage(session, page, qa, fresh, started);
  } finally {
    await page.close();
  }
}

/** Says one case to Ask Alpha on the phone and records what the phone did. A `fresh` case starts from Home; any other continues where the one before it left the phone. */
export async function runDeviceCase(session: DeviceSession, qa: QaCase, fresh: boolean): Promise<DeviceCaseResult> {
  const started = Date.now();
  using shots = shotsOf(session.outDir, qa.id, started);
  try {
    const result = await onPhone({ ...session, shot: shots.shot }, qa, fresh, started);
    if (result.device) shots.keep();
    return result;
  } catch (error: unknown) {
    return unfinished(qa, error instanceof Error ? error.message : String(error), started);
  }
}

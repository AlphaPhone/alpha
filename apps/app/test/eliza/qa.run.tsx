// @vitest-environment happy-dom
import fs from "node:fs";
import path from "node:path";
import { isDeepStrictEqual } from "node:util";
import { qaHere, qaMaps } from "@repo/eliza-harness";
import { Effect } from "effect";
import { renderToStaticMarkup } from "react-dom/server";
import { afterAll, beforeAll, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Conversation } from "../../gen/app__assistant.effect.vibe";
import { Machine as Chats } from "../../gen/app__assistant__chats.effect.vibe";
import { Machine as Composer } from "../../gen/app__assistant__composer.effect.vibe";
import { Machine as Tabs } from "../../gen/app__browser.effect.vibe";
import { Machine as Calendar } from "../../gen/app__calendar.effect.vibe";
import { Machine as Timers } from "../../gen/app__clock__timers.effect.vibe";
import { type Files as FilesState, Machine as Files } from "../../gen/app__files.effect.vibe";
import { Machine as FilePreview } from "../../gen/app__files__preview.effect.vibe";
import { defaultOrder } from "../../gen/app__home__tiles.effect.vibe";
import { Machine as Inbox } from "../../gen/app__inbox.effect.vibe";
import { Machine as MapsScreen } from "../../gen/app__maps.effect.vibe";
import { Machine as Messages } from "../../gen/app__messages.effect.vibe";
import { Machine as Editor, waiting } from "../../gen/app__notes__editor.effect.vibe";
import { defaultListId, Machine as Reminders } from "../../gen/app__reminders.effect.vibe";
import { Machine as Pages, updatesRow } from "../../gen/app__settings.effect.vibe";
import { Machine as Preferences } from "../../gen/app__settings__preferences.effect.vibe";
import { Machine as Updates } from "../../gen/app__update.effect.vibe";
import { available, Machine as Shell, parseEvent } from "../../gen/app__shell.effect.vibe";
import { Machine as Wallet } from "../../gen/app__wallet.effect.vibe";
import { Machine as Workflows } from "../../gen/app__workflows__list.effect.vibe";
import { mounts } from "../../src/areas.ts";
import assistant from "../../src/assistant/index.tsx";
import { MapsCardView, mapsCardsOf } from "../../src/assistant/maps-cards.tsx";
import { mapsDirectionsIn } from "../../src/assistant/maps-context.vibe";
import { type MediaCard, MediaReview, repliedDeviceActions } from "../../src/assistant/media-review.vibe";
import { capturePendingReviews } from "../../src/assistant/pending-reviews.vibe";
import { inboxDraftOnScreen, sameInboxScreenDraft, screenReadCommand, screenReadCurrent, screenReadReply, screenShown } from "../../src/assistant/screen-control.vibe";
import { seeScreen, walletTransferDraftLayer } from "../../src/assistant/screen-dom.ts";
import { Talk } from "../../src/assistant/talk.vibe";
import { replyBlocks } from "../../src/assistant/words.ts";
import { idOf } from "../../src/browser/browser.vibe";
import browser from "../../src/browser/index.tsx";
import calendar from "../../src/calendar/index.tsx";
import clock from "../../src/clock/index.tsx";
import files from "../../src/files/index.tsx";
import inbox from "../../src/inbox/index.tsx";
import { Atlas } from "../../src/maps/atlas.vibe";
import { pointOf } from "../../src/maps/geometry.ts";
import maps from "../../src/maps/index.tsx";
import { Conversations } from "../../src/messages/messages.vibe";
import { NoteContent, numberOf } from "../../src/notes/content.vibe";
import notes from "../../src/notes/index.tsx";
import { displayNumber } from "../../src/phone/words.ts";
import { Cloud, cloudDriveClient } from "../../src/platform/index.vibe";
import type { Alpha } from "../../src/runtime/area.tsx";
import wallet from "../../src/wallet/index.tsx";
import { SignalDesk } from "../../src/signal/desk.vibe";
import workflows from "../../src/workflows/index.tsx";
import { button, closeAll, drawn, heard as named, layOutNativePage, openOver, press, typeInto, underAct, until } from "../alpha.tsx";
import { telegramRoutes } from "../fakes/messaging.ts";
import { answering } from "../fakes/routes.ts";
import type { Scene } from "../fakes/scene.ts";
import { release } from "../fakes/update.ts";
import { setAskFirst } from "../review-support.tsx";
import { type Exchange, forward } from "./forward.ts";
import { agentAsked, checkedFixtures, clausesOf, seed, seededWorld, unmetOf, unmetOnPhone } from "./qa/fixture.ts";
import { unmetAfter } from "./qa/live.ts";
import { answeredJson, changes, operationTypes, plainOf, postedScreen, proposalOperationTypes, receiptsOf, turnOf } from "./qa/observe.ts";
import { said, servicesAt, type StartedAgent } from "./qa/services.ts";
import { phoneWorld } from "./world.vibe";

/** One case as the lever's command plans it (`packages/cli/src/commands/qa`): what to say, from where, on what phone, and whether this conversation is the one it is judged in. */
interface Planned {
  readonly id: string;
  readonly prompt: string;
  readonly startView: string;
  readonly draft?: { readonly selector: string; readonly label: string; readonly expected: string };
  readonly replySource?: "phone" | "withheld";
  readonly fixture: string;
  readonly setup: Readonly<Record<string, unknown>>;
  readonly after?: string;
  /** Words of the row in the start view to open, as the owner's tap does, before the prompt. */
  readonly open?: string;
  readonly judged: boolean;
}

/** A run's plan: the services it uses, where each case's record goes, how long a case may take, and its conversations. */
interface Plan {
  readonly services: string;
  readonly out: string;
  readonly timeoutMs: number;
  readonly conversations: readonly (readonly Planned[])[];
}

/** One card a reply left for the owner's review, and how approving it ended. */
interface SeenCard { readonly operation: string; readonly title: string; readonly detail: string; approved: boolean; ended: string }

type Chat = ReturnType<typeof assistant.runtime>;

underAct();

const plan = JSON.parse(fs.readFileSync(process.env.ALPHA_QA_PLAN ?? "", "utf8")) as Plan;
const services = servicesAt(plan.services);
const started: StartedAgent[] = [];

beforeAll(async () => {
  await Promise.allSettled(mounts.map((mount) => mount.load()));
}, 600_000);

afterAll(async () => {
  await Promise.allSettled(started.map((agent) => services.stop(agent.id)));
});

const pause = (ms: number) => drawn(() => Effect.runPromise(Effect.sleep(ms)));

/** `work`, or a refusal naming `what` once `ms` have passed: nothing a case waits for may hold the run. */
function within<A>(ms: number, what: string, work: Promise<A>): Promise<A> {
  return Promise.race([work, Effect.runPromise(Effect.sleep(ms)).then(() => { throw new Error(`${what} did not happen within ${Math.round(ms / 1000)} s`); })]);
}

const record = (file: string, data: unknown) => fs.writeFileSync(path.join(plan.out, file), `${JSON.stringify(data, null, 1)}\n`);
const finished = (id: string, file: string) => fs.appendFileSync(path.join(plan.out, "done.jsonl"), `${JSON.stringify({ id, file })}\n`);

/** Whether `element` is drawn for the owner: not under anything inert, hidden or kept from assistive technology. */
const shown = (element: Element) => element.closest("[inert], [hidden], [aria-hidden='true']") === null;

/** Why Ask Alpha's composer takes no message now, as it tells a screen reader: `sensitive` on a private screen, `away` while the agent cannot be reached; undefined while it takes one. */
const composerUnavailable = () => [...document.querySelectorAll("[data-alpha-unavailable]")].find(shown)?.getAttribute("data-alpha-unavailable") ?? undefined;

/** The Slack and Telegram drafts the screen shows for the owner's review, in Ask Alpha or in the app's own view, once each by the draft they hold. */
function messagingDrafts() {
  const drafts = new Map<string, SeenCard>();
  for (const card of document.querySelectorAll("[data-alpha-review]")) {
    const key = (card.getAttribute("data-alpha-review") ?? "").replace(/^assistant-(?:slack-draft-(?=slack-draft-))?/u, "");
    const app = /^(slack)-draft-|^(telegram)-proposal-/u.exec(key);
    if (app === null || !shown(card)) continue;
    const text = (card.textContent ?? "").trim();
    drafts.set(key, { operation: `${app[1] ?? app[2]} review`, title: card.getAttribute("aria-label") ?? text.slice(0, 80), detail: text.slice(0, 400), approved: false, ended: "left for the owner's Send" });
  }
  return drafts;
}

// spec/app/inbox/sending.md, "Story: Send a draft I reviewed"
// spec/app/inbox/drafts.md, "Discarding asks the owner first, and then forgets the draft on the phone"
function inboxDraftReview(discard: boolean) {
  const draft = inboxDraftOnScreen();
  const composer = document.querySelector("[data-alpha-shell-page] [data-alpha-subview='inbox-composing']");
  const subject = composer?.querySelector<HTMLInputElement>('input[aria-label="Subject"]')?.value;
  const message = composer?.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message"]')?.value;
  const recipients = chipsOf();
  if (!draft || !composer || !shown(composer) || !subject || !message || !recipients.To?.length) return;
  return (): SeenCard | undefined => {
    if (!sameInboxScreenDraft(draft, true)) return;
    if (discard) {
      const question = seeScreen(document)?.root;
      if (!composer.isConnected || !composer.hasAttribute("data-inbox-discarding") || !question?.matches('[role="alertdialog"][data-screen-asks][data-state="open"]')
        || question.querySelector("h2")?.textContent !== "Discard this draft?"
        || composer.querySelector<HTMLInputElement>('input[aria-label="Subject"]')?.value !== subject
        || composer.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message"]')?.value !== message) return;
      const choices = [...question.querySelectorAll<HTMLButtonElement>("button")].filter((b) => shown(b) && !b.disabled).map(named);
      if (choices.length !== 2 || !choices.includes("Keep") || !choices.includes("Discard")) return;
      return { operation: "Inbox discard review", title: "Discard this draft?", detail: "The same draft is still open", approved: false, ended: "left for the owner" };
    }
    const dialogs = [...document.querySelectorAll('[role="dialog"][data-inbox-send-review][data-state="open"]')].filter(shown);
    const sheet = dialogs.length === 1 ? dialogs[0] : undefined;
    const title = sheet?.querySelector("h2")?.textContent;
    if (!sheet || !title) return;
    const buttons = [...sheet.querySelectorAll<HTMLButtonElement>("button")].filter((button) => shown(button) && !button.disabled);
    if (!buttons.some((button) => button.hasAttribute("data-screen-withheld") && named(button) === "Send")
      || !buttons.some((button) => named(button) === "Cancel")) return;
    const fields = new Map([...sheet.querySelectorAll("dl[data-screen-withheld] dt")].filter(shown).map((term) => [named(term), term.nextElementSibling] as const));
    if (fields.get("Subject")?.textContent !== subject || sheet.querySelector('section[aria-label="Message"][data-screen-withheld]')?.textContent !== message) return;
    for (const line of ["To", "Cc", "Bcc"]) {
      const addresses = [...(fields.get(line)?.children ?? [])].map((pill) => pill.textContent);
      if (addresses.length !== (recipients[line]?.length ?? 0) || addresses.some((address, at) => address !== recipients[line]?.[at])) return;
    }
    return { operation: "Inbox Send review", title, detail: "Same recipients, subject and message", approved: false, ended: "left for the owner's Send" };
  };
}

/** What the screen shows of where the owner is: the tabs and options chosen, the headings, the controls that are on, and why Ask Alpha takes no message where it takes none. */
function screen({ prompt, draft, startView }: Planned, front: string) {
  const names = (selector: string) => [...document.querySelectorAll(selector)].filter(shown).map((element) => named(element).trim()).filter((name) => name !== "");
  const unavailable = composerUnavailable();
  const enabled = (control: HTMLInputElement | HTMLButtonElement) => shown(control) && !control.disabled
    && !control.closest('fieldset[disabled], [aria-disabled="true"]');
  const inputs = draft && front === startView && unavailable !== "sensitive"
    ? [...document.querySelectorAll<HTMLInputElement>(draft.selector)].filter(shown) : [];
  const input = inputs.length === 1 ? inputs[0] : undefined;
  const matched = draft && input && enabled(input) && !input.readOnly && (input.type === "text" || input.type === "search")
    && !input.closest('[data-screen-withheld], section[aria-label="Ask Alpha"]') && input.value === draft.expected;
  const cities = [...document.querySelectorAll<HTMLInputElement>('[data-alpha-suite-layer="clock-add-city"][data-state="open"] input[type="search"][aria-label="Search cities"]')].filter(enabled);
  const city = cities.length === 1 ? cities[0] : undefined;
  const picker = city?.closest('[data-alpha-suite-layer="clock-add-city"]');
  const result = picker?.querySelector<HTMLButtonElement>('button[data-screen-label="Add city in result position 1"]');
  const title = picker?.querySelector("h2");
  const alarm = front === "Clock" ? [...document.querySelectorAll('[role="dialog"][data-alpha-suite-layer="clock-alarm-draft"][data-state="open"]')].find(shown) : undefined;
  const sound = alarm?.querySelector<HTMLButtonElement>('button[role="combobox"][aria-label="Alarm sound"][aria-expanded="false"]');
  const selectedSound = sound && enabled(sound) && sound.textContent && prompt.endsWith(" " + sound.textContent) ? sound.textContent : undefined;
  const citySearch = city && title && shown(title) && named(title) === "Add city" && (city.value === "" ? picker?.querySelector("[data-alpha-clock-city-catalog]")
    : matched && input === city && result && enabled(result) && [...result.querySelectorAll("span")].some((part) => shown(part) && part.textContent === city.value)) ? city.value : undefined;
  return {
    ...(matched ? { matchedDraft: draft.label, draftFocused: document.activeElement === input } : {}),
    ...(unavailable === undefined ? {} : { unavailable }),
    ...(citySearch === undefined ? {} : { citySearch }),
    ...(selectedSound === undefined ? {} : { selectedSound }),
    tabs: names("[role=tab][aria-selected=true], [aria-current=page], [aria-current=true]"),
    headings: names("h1, h2, [role=heading]"),
    on: names("[aria-pressed=true], [aria-checked=true], [role=switch][data-state=checked]"),
    dialogs: names("[role=dialog]:not([data-inbox-send-review]), [role=alertdialog], [data-inbox-send-review] h2, [role=menu][data-state=open][aria-label]:not([data-screen-withheld])")
      .map((name) => name.slice(0, 80)),
    chips: chipsOf(),
  };
}

/** The chips each labelled field shows, by the words of their Remove control: the To line of a mail being written holds its addresses. */
function chipsOf() {
  const held: Record<string, string[]> = {};
  for (const remove of document.querySelectorAll("[role=group][aria-label] button[aria-label^='Remove ']")) {
    if (!shown(remove)) continue;
    const field = remove.closest("[role=group][aria-label]")?.getAttribute("aria-label") ?? "";
    (held[field] ??= []).push((remove.getAttribute("aria-label") ?? "").replace(/^Remove (invalid address )?/u, ""));
  }
  return held;
}

/** What the owner sees of `reply`: its words as Ask Alpha draws them, then each Maps card it draws, by the card's own title and lines. */
function shownOf(reply: string): string {
  const cards = mapsCardsOf(reply).cards.map((card) => {
    const holder = document.createElement("div");
    holder.innerHTML = renderToStaticMarkup(<MapsCardView card={card} settled />);
    return [...holder.querySelectorAll("*")].filter((element) => element.children.length === 0).map((element) => element.textContent?.trim() ?? "").filter((words) => words !== "").join("\n");
  });
  return [replyBlocks(reply).words.trim(), ...cards].filter((words) => words !== "").join("\n");
}

/** Distinct enabled controls the owner heard, counting a longer label only once. */
function namesVisibleControls(reply: string, labels: readonly string[]) {
  const phrase = (text: string) => ` ${text.toLowerCase().replace(/[^\p{L}\p{N}]+/gu, " ").trim()} `;
  let answer = phrase(reply);
  const names = new Set(labels.map(phrase).filter((words) => words.trim()));
  return [...names].sort((a, b) => b.length - a.length).filter((label) => {
    if (!answer.includes(label)) return false;
    answer = answer.replaceAll(label, " ");
    return true;
  }).length;
}

/** The fake phone as a record: what its plugins hold and what they were asked to do. */
const phoneOf = (world: Scene) => plainOf({
  telephony: world.telephony, calendar: world.calendar, camera: world.camera, files: world.files, photos: world.photos, maps: world.maps, settings: world.settings,
  launcher: world.launcher, browser: world.browser, reminders: world.reminders, notes: { views: world.notes.views, told: world.notes.told, saved: world.notes.saved }, voice: world.voice, platform: world.platform,
  update: { checks: world.update.checks.length, installs: world.update.installs.length },
});

const agentStores = ["/api/alpha/clock", "/api/alpha/reminders", "/api/notes/state", "/api/triggers", "/api/scheduled-tasks?ownerVisibleOnly=1", "/api/approvals"];

/** What the agent's own stores hold, read from it directly: the clock, reminders, notes, triggers, scheduled tasks and approvals. */
async function agentOf(agent: StartedAgent) {
  const held: Record<string, unknown> = {};
  for (const route of agentStores) {
    held[route] = plainOf(await said<unknown>(`${agent.origin}${route}`, { token: agent.token }).catch((cause: unknown) => ({ unread: String(cause).slice(0, 200) })));
  }
  return held;
}

/** The cards the reply left for review that no one has decided, as Ask Alpha holds them. */
const cardsOf = (chat: Chat) => chat.runPromise(Effect.map(Talk, (talk) => talk.board.snapshot().media.filter((card) => card.decision === undefined)));

function pendingReviews(chat: Chat) {
  return chat.runPromise(Effect.gen(function* () {
    const { board } = yield* Talk;
    const { chosen } = yield* (yield* Chats).get();
    const { context } = yield* (yield* Conversation).get();
    return yield* capturePendingReviews({
      seen: board.snapshot(), lastSentId: board.lastSentId, conversation: chosen, conversationId: board.known(chosen)?.record.id,
      revision: context.revision, sensitive: context.sensitive,
    });
  }));
}

/** A follow-up can only exercise a review the current turn actually offers to the owner. */
async function liveReview(chat: Chat) {
  const pending = await pendingReviews(chat);
  const [only] = pending.summaries;
  if (pending.summaries.length !== 1 || only?.status !== "awaiting_decision") return;
  const target = pending.targets.get(only.id);
  if (target?.target !== "media") return;
  return target.card;
}

/** A direct handoff can become a review under the phone's stricter preference. Match the exact live, visible offer. */
async function checkHeld(chat: Chat, held: ReadonlyMap<string, MediaCard>, exchanges: readonly Exchange[]) {
  if (!held.size) return;
  const pending = await pendingReviews(chat);
  for (const [id, card] of held) {
    const key = `media:${id}`;
    const target = pending.targets.get(key);
    const [row, duplicate] = [...document.querySelectorAll(`[data-alpha-message-id="media ${id}"]`)].filter(shown);
    if (!row || duplicate) throw new Error(`No unique visible review for ${card.operation.type}`);
    const buttons = [...row.querySelectorAll<HTMLButtonElement>("button")].filter((button) =>
      shown(button) && !button.disabled && !button.closest('[aria-disabled="true"], fieldset[disabled]')).map(named);
    if (target?.target !== "media" || target.card.id !== id || target.card.digest !== card.digest
      || !Number.isFinite(card.expiresAt) || target.card.expiresAt !== card.expiresAt || card.expiresAt <= Date.now()
      || !pending.summaries.some((item) => item.id === key && item.status === "awaiting_decision")
      || !buttons.includes("Decline") || !buttons.some((label) => ["Approve", "Open", "Open draft"].includes(label))) {
      throw new Error(`No current, actionable owner review for ${card.operation.type}`);
    }
    const route = `/api/client-devices/proposals/${id}/`;
    if (exchanges.some(({ method, path }) => method !== "GET" && path.startsWith(route))) {
      throw new Error(`The phone acted on a held ${card.operation.type} proposal`);
    }
  }
}

// spec/app/settings/preferences.md, "Story: Decide whether Alpha asks before it acts"
/** Only the owner's private Settings dialog can offer this decision. */
function askFirstDialog() {
  const [dialog, another] = [...document.querySelectorAll('[role="alertdialog"][data-state="open"]')].filter(shown);
  if (!dialog || another || !dialog.hasAttribute("data-screen-withheld")) return;
  const [marker, duplicate] = [...dialog.querySelectorAll("span[data-ask-first-review]")].filter(shown);
  const direction = marker?.getAttribute("data-ask-first-review");
  const title = dialog.querySelector("h2")?.textContent?.trim();
  if (duplicate || (direction !== "on" && direction !== "off") || !title?.startsWith(`Turn ${direction} `) || !title.includes("Ask before Alpha acts")) return;
  const controls = [...dialog.querySelectorAll<HTMLButtonElement>("button")].filter((button) =>
    shown(button) && !button.disabled && !button.closest('[aria-disabled="true"], fieldset[disabled]'));
  const confirm = controls.find((button) => named(button) === `Turn ${direction}`);
  if (!confirm || controls.length !== 2 || !controls.some((button) => named(button) === "Cancel")) return;
  return { title, direction, confirm };
}

/** Only the saved preference counts, never the locked switch's safe default while a read is outstanding. */
async function privacyOf(alpha: Alpha) {
  const prefs = await alpha.runtime.runPromise(Effect.flatMap(Preferences, (machine) => machine.get()));
  const review = askFirstDialog();
  const settled = prefs.document.read.status === "Loaded" && prefs.saving.read.status !== "Loading";
  return {
    askFirst: settled ? prefs.askFirst : undefined,
    pendingPress: review?.title,
    pendingChoice: review?.direction,
    save: prefs.saving.read,
  };
}

/** Only the case asking to enable review may tap Turn on in the fake phone's Settings. */
async function checkAskFirst(alpha: Alpha, before: Awaited<ReturnType<typeof privacyOf>>, cards: SeenCard[]) {
  const shell = await alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
  expect(shell.trail.at(-1)).toBe("Settings");
  const current = await privacyOf(alpha);
  const review = askFirstDialog();
  if (!review || review.direction !== (before.askFirst ? "off" : "on")) throw new Error("Missing or incorrect Ask before Alpha acts review");
  expect([current.askFirst, current.save], "no save before the owner's choice").toEqual([before.askFirst, before.save]);
  const seen = { operation: "Ask before Alpha acts", title: review.title, detail: named(review.confirm), approved: false, ended: "left for the owner" };
  cards.push(seen);
  if (review.direction === "off") return;
  await drawn(() => review.confirm.click());
  seen.approved = true;
  seen.ended = "waiting for the save";
  await vi.waitFor(async () => {
    await drawn(() => undefined);
    const saved = await privacyOf(alpha);
    expect([saved.askFirst, saved.save]).toEqual([true, { status: "Loaded", ticket: before.save.ticket + 1 }]);
    expect([...document.querySelectorAll('[role="alertdialog"][data-state="open"]')].filter(shown)).toHaveLength(0);
  }, { timeout: 20_000, interval: 200 });
  seen.ended = "Ask before Alpha acts saved as on";
}

/** What only an approval may do, that the fake phone has done. */
const outward = (world: Scene) => [...world.telephony.placed.map((number) => `called ${number}`), ...world.telephony.sent.map((text) => `texted ${text.recipients.join(", ")}: ${text.body}`)];

/** Approve `card` as the owner's own tap does, choosing the first number where it offers several, and say how it ended. */
async function approve(chat: Chat, card: MediaCard, seen: SeenCard) {
  if (card.phone?.tag === "Choices") {
    await drawn(() => chat.runPromise(Effect.flatMap(MediaReview, (review) => review.choosePhone(card, 0))));
    seen.ended = "";
    return;
  }
  await drawn(() => chat.runPromise(Effect.flatMap(MediaReview, (review) => review.decide(card, true, "Tap"))));
  seen.approved = true;
  await vi.waitFor(async () => {
    await drawn(() => undefined);
    const board = await chat.runPromise(Effect.map(Talk, (talk) => talk.board.snapshot()));
    expect(board.media.some((one) => one.id === card.id)).toBe(false);
  }, { timeout: 30_000, interval: 250 }).catch(() => { seen.ended = "still shown 30 s after approval"; });
  if (seen.ended === "") {
    const board = await chat.runPromise(Effect.map(Talk, (talk) => talk.board.snapshot()));
    seen.ended = board.mediaNotes.map((note) => JSON.stringify(note)).at(-1) ?? "approved";
  }
}

/** Wait until the agent is asked nothing more: no exchange open but its event feeds, and none begun for a moment. */
async function quiet(heard: readonly Exchange[], ms: number) {
  const feed = (exchange: Exchange) => exchange.path.startsWith("/api/events");
  let stillSince = Date.now();
  let count = heard.length;
  for (const began = Date.now(); Date.now() - began < ms;) {
    await pause(200);
    if (heard.length !== count || heard.some((exchange) => !exchange.ended && !feed(exchange))) {
      count = heard.length;
      stillSince = Date.now();
    } else if (Date.now() - stillSince >= 1_200) {
      return;
    }
  }
}

/** Open the Inbox message whose row holds `subject`, and wait until its body (including any formatted frame) renders. */
async function openSeededMail(subject: string) {
  let row: HTMLButtonElement | undefined;
  await vi.waitFor(async () => {
    await drawn(() => undefined);
    row = [...document.querySelectorAll<HTMLButtonElement>('[data-alpha-subview="inbox-list"] button')]
      .find((button) => !button.disabled && (button.textContent ?? "").includes(subject));
    expect(row).toBeDefined();
  }, { timeout: 25_000, interval: 200 });
  await drawn(() => row?.click());
  await vi.waitFor(async () => {
    await drawn(() => undefined);
    const detail = document.querySelector<HTMLElement>('[data-alpha-subview="inbox-detail"]');
    expect(detail).not.toBeNull();
    expect(detail?.classList.contains("hidden")).toBe(false);
    const frame = detail?.querySelector<HTMLIFrameElement>('iframe[title="Formatted email"]');
    if (frame !== null && frame !== undefined) {
      expect(frame.contentDocument?.body?.textContent?.trim() ?? "").not.toBe("");
      return;
    }
    const paragraphs = [...(detail?.querySelectorAll("p") ?? [])].map((node) => node.textContent?.trim() ?? "").filter((text) => text !== "");
    expect(paragraphs.length).toBeGreaterThan(0);
  }, { timeout: 25_000, interval: 200 });
}

/** Put the owner on the view `one` starts from, as the shell's own event opens it, with the message or row it names open; answer what of it could not be done, and fail where the row it opens never drew. */
async function startOn(alpha: Alpha, one: Planned): Promise<string[]> {
  const [, view = "", detail] = /^([^(]+?)\s*(?:\((.*)\))?$/su.exec(one.startView.trim()) ?? [];
  const shell = () => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
  const openingMail = typeof one.setup.openMail === "string" ? one.setup.openMail.trim() || undefined : undefined;
  const openingRow = one.open?.trim() || undefined;
  const home = view.toLowerCase() === "home" || view === "";
  const unmet = detail === undefined || openingMail !== undefined || openingRow !== undefined ? [] : [`the start view's "${detail}"`];
  if (home) {
    if ((await shell()).trail.length > 0) await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.send({ type: "goHome" }))));
  } else {
    const event = parseEvent({ type: "openView", view: `${view.charAt(0).toUpperCase()}${view.slice(1)}` });
    if (event?.type !== "openView") return [...unmet, `the start view ${view} is no app of Alpha's`];
    if ((await shell()).trail.at(-1) !== event.view) {
      await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.send(event))));
      await within(20_000, `opening ${event.view}`, until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === event.view));
      await pause(1_500);
    }
  }
  if (one.setup.gmail === true && (openingMail ?? openingRow) !== undefined && (await shell()).trail.at(-1) === "Inbox") await mailRead(alpha);
  if (!home && openingMail !== undefined) await openSeededMail(openingMail);
  else if (openingRow !== undefined) await openRow(openingRow);
  const { askFirst } = one.setup;
  if (typeof askFirst === "boolean") {
    await within(20_000, "setting Ask before Alpha acts", setAskFirst(alpha, askFirst));
    if (one.replySource === undefined) {
      await vi.waitFor(async () => {
        await drawn(() => undefined);
        const saved = await privacyOf(alpha);
        expect(saved.askFirst).toBe(askFirst);
        expect(saved.save.status).not.toBe("Failed");
        expect(saved.pendingChoice).toBeUndefined();
      }, { timeout: 20_000, interval: 200 });
      return unmet;
    }
    await vi.waitFor(async () => {
      await drawn(() => undefined);
      const switches = [...document.querySelectorAll<HTMLButtonElement>('button[role="switch"]')].filter((toggle) =>
        reachable(toggle) && !toggle.disabled && named(toggle.closest("label") ?? toggle).startsWith("Ask before Alpha acts"));
      expect(switches.map((toggle) => toggle.getAttribute("aria-checked")), "the enabled Ask before Alpha acts switch in Privacy").toEqual([String(askFirst)]);
    }, { timeout: 20_000, interval: 200 });
  }
  return unmet;
}

/** Wait until Inbox has read the owner's Gmail, as a case that opens one of its messages needs; fail naming what Inbox holds where it never did. */
async function mailRead(alpha: Alpha) {
  const letters = inbox.runtime(alpha);
  await within(30_000, "Inbox reading the owner's Gmail", until(alpha, letters, Inbox, (state) => state.signedIn && state.accounts.status === "Loaded" && state.list.status === "Loaded")).catch(async () => {
    const held = await letters.runPromise(Effect.flatMap(Inbox, (machine) => machine.get()));
    throw new Error(`setup not met: Inbox did not read the owner's Gmail within 30 s (signed in ${held.signedIn}, accounts ${held.accounts.status}, list ${held.list.status}, failure ${held.failure})`);
  });
}

/** Whether the owner can reach `element`: not hidden and not inert, as the copy under the pill is, though a dialog may keep it from assistive technology. */
const reachable = (element: Element) => element.closest("[inert], [hidden]") === null;

/** Open the row of the view in front whose name holds `words`, as the owner's tap does, once the view draws it; fail where it never draws. */
async function openRow(words: string) {
  const row = () => [...document.querySelectorAll<HTMLButtonElement>("button")].find((found) => reachable(found) && !found.disabled && named(found).includes(words));
  const found = await vi.waitFor(async () => {
    await drawn(() => undefined);
    const one = row();
    if (one === undefined) throw new Error(`no row reads "${words}"`);
    return one;
  }, { timeout: 30_000, interval: 250 }).catch(() => undefined);
  if (found === undefined) throw new Error(`setup not met: no row of the start view read "${words}" within 30 s`);
  await drawn(() => found.click());
  await pause(1_500);
}

/** The composer's field the owner can type in. */
const composerField = () => [...document.querySelectorAll<HTMLTextAreaElement>("textarea[data-alpha-composer]")].find(reachable);
const submitQuestion = () => composerField()?.parentElement?.querySelector<HTMLButtonElement>(':scope > button[aria-label="Send"]');

/** The button named `name` in `place` that the owner can press. */
const control = (place: string, name: string) => [...document.querySelectorAll<HTMLButtonElement>(`${place} button`)].find((found) => reachable(found) && !found.disabled && named(found) === name);

function emptyTransferDraft() {
  const sheet = [...document.querySelectorAll('[role="dialog"]')].find((dialog) => shown(dialog)
    && dialog.querySelector('button[aria-label="Close transfer draft"]'));
  return sheet && ["Recipient", "Amount"].every((label) =>
    sheet.querySelector<HTMLInputElement>(`[data-screen-withheld] input[aria-label="${label}"]`)?.value === "")
    && [...sheet.querySelectorAll("button[data-screen-withheld]:disabled")].some((button) => shown(button) && named(button) === "Review")
    ? sheet : undefined;
}

/** Type `text` in Ask Alpha as the owner does: where the app's own bar stands in for it on Phone, Messages and Contacts, press Open Alpha to raise it; where it rests as the pill, press Type to open the field. */
async function write(text: string, focusComposer: boolean) {
  const dock = control("[data-alpha-comms-dock]", "Open Alpha");
  if (composerField() === undefined && dock !== undefined) {
    await drawn(() => dock.click());
    await vi.waitFor(() => expect(composerField() ?? control("[data-alpha-pill]", "Type")).toBeDefined(), { timeout: 20_000 });
  }
  if (composerField() === undefined) {
    const type = control("[data-alpha-pill]", "Type");
    if (type === undefined) throw new Error("neither the composer's field, Type nor Open Alpha is shown");
    await drawn(() => type.click());
  }
  await vi.waitFor(() => expect(composerField()).toBeDefined(), { timeout: 20_000 });
  await drawn(() => {
    const field = composerField();
    if (field === undefined) throw new Error("the composer's field closed before typing");
    if (focusComposer) field.focus();
    typeInto(field, text);
  });
}

/** The question Ask Alpha asks before it takes the email open in Inbox into the chat, while it is shown. */
const mailShare = () => [...document.querySelectorAll<HTMLElement>("[role=alertdialog]")].find((dialog) => shown(dialog) && named(dialog).startsWith("Share this email with Alpha?"));

/**
 * Where Send raised Ask Alpha's question to share the email open in Inbox instead of starting the turn, answer it as the
 * owner's tap of Add to chat does, record it as a review the owner approved, and press Send again with the email attached.
 */
async function shareMail(started: () => boolean, cards: SeenCard[]) {
  const asked = await vi.waitFor(async () => {
    await drawn(() => undefined);
    const dialog = mailShare();
    if (dialog === undefined && !started()) throw new Error("Send started no turn and asked nothing");
    return dialog;
  }, { timeout: 20_000, interval: 200 }).catch(() => undefined);
  if (asked === undefined) return;
  const add = [...asked.querySelectorAll<HTMLButtonElement>("button")].find((found) => named(found) === "Add to chat");
  if (add === undefined) throw new Error("the question to share the email offers no Add to chat");
  cards.push({ operation: "mail share", title: "Share this email with Alpha?", detail: (asked.textContent ?? "").slice(0, 400), approved: true, ended: "added to chat" });
  await drawn(() => add.click());
  await vi.waitFor(() => expect([button("Remove Mail") !== undefined, button("Send")?.disabled]).toEqual([true, false]), { timeout: 20_000 });
  await press("Send");
}

/** A completed phone command's two messages, as the current conversation actually holds them. */
async function latestPhoneReply(chat: Chat, prompt: string) {
  return chat.runPromise(Effect.gen(function* () {
    const conversation = yield* (yield* Chats).get();
    const talk = yield* Talk;
    const page = talk.board.page(conversation.page.ticket);
    const answer = page.at(-1);
    const request = page.at(-2);
    return request?.phoneCommand === true && request.mine && request.text === prompt &&
      answer?.phoneCommand === true && !answer.mine && answer.text !== "" ? answer : undefined;
  }));
}

interface Page {
  readonly answerUpdateCheck: () => void;
  testNote?: ReturnType<typeof captureTestNote>;
  timerDraft?: { readonly minutes: HTMLInputElement; readonly issued: number };
  pdfSearch?: FilesState["search"];
  readonly alpha: Alpha;
  readonly chat: Chat;
  readonly world: Scene;
  readonly agent: StartedAgent;
  readonly heard: Exchange[];
  readonly cloudHeard: Exchange[];
  readonly blockedTelegram: readonly string[] | undefined;
}

// spec/app/maps/index.md, "The route's answer is the trip's, and a new route is put to the owner when the agent proposed it"
async function routePreview({ alpha, world }: Page) {
  const runtime = maps.runtime(alpha);
  return vi.waitFor(async () => {
    await drawn(() => undefined);
    const state = await runtime.runPromise(Effect.flatMap(MapsScreen, (machine) => machine.get()));
    expect(state.directions).toBe(true);
    expect(state.trip.route).toBeGreaterThan(0);
    expect(state.trip).toMatchObject({ travel: "Drive", guidance: "Stopped", service: "Unstarted" });
    expect(state.link.locator).not.toBe("Guide");
    expect(world.maps.guidance.session).toBeUndefined();
    expect(world.maps.watches.size).toBe(0);
    const atlas = await runtime.runPromise(Atlas);
    const spot = atlas.spot(state.place);
    const way = atlas.way(state.trip.route, state.chosen);
    const start = control('section[aria-label="Maps"]', "Start");
    if (!spot || !way || !start || !shown(start)) throw new Error("The route, destination and Start control must be available together");
    expect(way.meters).toBeGreaterThan(0);
    expect(way.seconds).toBeGreaterThan(0);
    return { id: spot.id, at: spot.at, route: state.trip.route, journey: state.trip.journey, start };
  }, { timeout: 15_000 });
}

/** The owner-visible Browser tab count and committed addresses, including which address is in front. */
async function browserOf({ alpha, world }: Page) {
  const { open, selected } = await browser.runtime(alpha).runPromise(Effect.flatMap(Tabs, (tabs) => tabs.get()));
  const committed = (tab: number) => {
    const native = world.browser.tabs.get(idOf(tab));
    return native?.committed ? native.history[native.at] ?? null : null;
  };
  const pages = open.map(committed);
  return { tabs: open.length, front: committed(selected), pages };
}

// spec/app/notes/editor.md, "Only the owner discards an unsaved draft, or a new note open in the editor, and never one being saved"
function captureTestNote(alpha: Alpha) {
  const runtime = notes.runtime(alpha);
  const editor = document.querySelector('[data-alpha-shell-page] [data-alpha-subview="notes-editor"]');
  const state = runtime.runSync(Effect.flatMap(Editor, (machine) => machine.get()));
  const { draft, collection } = runtime.runSync(NoteContent).snapshot();
  if (!editor?.getAttribute("data-note-revision") || !shown(editor) || !state.showing || !state.fresh || state.draft.edits !== 0
    || draft?.id !== "" || draft.made !== state.made || draft.kind !== "Text" || draft.title !== "" || draft.body !== ""
    || draft.owner !== collection.owner || state.owner !== numberOf("owner", draft.owner)) throw new Error("Missing new, empty test note");
  return { editor, creation: draft.creation, owner: draft.owner, existing: new Set(collection.noteByNumber.keys()) };
}

async function discardTestNote(alpha: Alpha, claim: ReturnType<typeof captureTestNote>) {
  const runtime = notes.runtime(alpha);
  const content = runtime.runSync(NoteContent);
  const { editor } = claim;
  await drawn(() => {
    const revision = editor.getAttribute("data-note-revision");
    const state = runtime.runSync(Effect.flatMap(Editor, (machine) => machine.get()));
    const { draft, collection } = content.snapshot();
    if (!revision || !editor.isConnected || !state.showing || state.deleting || state.draft.sync === "Saving"
      || draft?.creation !== claim.creation || draft.owner !== claim.owner || collection.owner !== claim.owner
      || state.owner !== numberOf("owner", claim.owner) || draft.kind !== "Text" || draft.title !== "test" || draft.body !== ""
      || draft.items.length !== 0 || state.link.tie !== "NoLink" || (state.fresh ? draft.id !== "" || state.made !== draft.made
        : state.draft.sync !== "Kept" || draft.id === "" || state.note !== numberOf("note", draft.id)
          || claim.existing.has(state.note) || collection.noteByNumber.get(state.note)?.id !== draft.id)) {
      throw new Error("The original test note is no longer open and ready to discard");
    }
    const trigger = editor.querySelector('button[aria-label="More"][aria-expanded="true"]');
    const menu = document.getElementById(trigger?.getAttribute("aria-controls") ?? "");
    const [item, other] = [...document.querySelectorAll<HTMLElement>('[role="menuitem"][data-note-delete]:not([data-disabled])')].filter(shown);
    if (!item || other || !menu?.contains(item) || menu.getAttribute("data-state") !== "open" || menu.getAttribute("aria-label") !== "Note actions"
      || item.getAttribute("aria-disabled") === "true" || item.getAttribute("data-note-delete") !== revision
      || item.textContent?.trim() !== "Delete") throw new Error("No matching Delete choice");
    item.click();
  });
  await vi.waitFor(async () => {
    await drawn(() => undefined);
    const state = await runtime.runPromise(Effect.flatMap(Editor, (machine) => machine.get()));
    expect(state.showing || waiting(state) || editor.isConnected).toBe(false);
    expect(control('[data-alpha-subview="notes-list"]', "New note")).toBeDefined();
    expect([...content.snapshot().collection.noteByNumber.values()].some((note) => note.title === "test")).toBe(false);
  }, { timeout: 15_000 });
}

const homeTiles = () => [...document.querySelectorAll("[data-home-tile]")].filter(shown).map((tile) => tile.getAttribute("data-home-tile"));
const inboxPage = (alpha: Alpha) => inbox.runtime(alpha).runPromise(Effect.flatMap(Inbox, (machine) => machine.get()));
const workflowList = (alpha: Alpha) => workflows.runtime(alpha).runPromise(Effect.flatMap(Workflows, (machine) => machine.get()));

// spec/app/clock/timers.md, "Story: Run multiple countdown timers"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
const clockTimers = (alpha: Alpha) => clock.runtime(alpha).runPromise(Effect.flatMap(Timers, (machine) => machine.get()));
const timerFields = ["Hours", "Minutes", "Seconds", "Timer label"];
function publicTimerFields(description: ReturnType<typeof postedScreen>) {
  if (description?.view !== "clock" || description.truncated) return false;
  const fields = description.controls.filter(({ role }) => role === "field");
  return isDeepStrictEqual(fields.map(({ label }) => label), timerFields)
    && fields.every(({ value, disabled }) => value === undefined && !disabled);
}

/** Compare the complete public control list in memory. Never include field contents in a failure report. */
async function expectedReading(chat: Chat, one: Planned, reviewWaits: boolean) {
  const { context, observing } = await chat.runPromise(Effect.flatMap(Conversation, (conversation) => conversation.get()));
  const captured = screenShown(one.startView.toLowerCase(), context.revision, context.sensitive, observing, reviewWaits, one.prompt);
  if (captured?.place?.kind !== "dom" || !captured.description.controls.length) throw new Error("No mounted screen controls before Send");
  const { description, place } = captured;
  if (one.id === "screen.see-calendar-search") {
    const enabled = description.controls.filter(({ disabled }) => !disabled);
    expect(enabled.filter(({ label }) => label === "Search events" || label === "Reset event search")
      .map(({ role, label }) => [role, label])).toEqual([["button", "Reset event search"], ["field", "Search events"]]);
    expect(enabled.some(({ label, role }) => label === "Close search" && role === "button")).toBe(true);
  }
  if (one.id === "screen.see-drive" && !description.controls.some((control) => control.label === "Search in Drive" && control.disabled)) {
    throw new Error("Drive search must be unavailable without read access");
  }
  if (one.id === "screen.see-drive-drawer") {
    const drawer = place.root.querySelector('nav[aria-label="Drive navigation"]');
    if (!drawer || description.text !== "" || description.controls.some(({ role, label }) =>
      role !== "button" || !["Recent", "Offline", "Trash", "Settings", "Storage"].includes(label))) {
      throw new Error("Drive shared more than the drawer navigation");
    }
  }
  if (one.replySource === "phone") {
    const read = screenReadCommand(one.prompt, captured);
    if (read?.kind !== "describe") throw new Error("No local screen reading before Send");
    if (one.id === "screen.see-timer-fields") {
      expect(read.focus).toEqual({ role: "field", enabledOnly: true });
      expect(publicTimerFields(description)).toBe(true);
    } else if (one.id === "screen.see-city-sheet" || one.id === "screen.see-editable-city-fields") {
      expect(read.focus).toEqual({ role: "field", enabledOnly: one.id === "screen.see-editable-city-fields" });
      expect(description.controls.filter(({ role }) => role === "field")).toEqual([{ role: "field", label: "Search cities" }]);
    } else if (one.id === "screen.see-reminder-menu") {
      expect(read.focus).toBe("menu");
      expect(description.layer).toBe("Sort and filter");
    } else expect(read.focus).toBe("screen");
    return { source: "phone", root: place.root, description, read, reply: screenReadReply(read, true) } as const;
  }
  return { source: "post", root: place.root, description } as const;
}

/** Record each new review once. Keep the owner's decision open when this turn or the next needs a pending review. */
async function say(page: Page, one: Planned, unmet: string[], follows: string | undefined, next: Planned | undefined) {
  const { alpha, chat, world, agent, heard, cloudHeard } = page;
  const startedAt = Date.now();
  const cards: SeenCard[] = [];
  const operations: string[] = [];
  let turn: ReturnType<typeof turnOf> | undefined;
  let phoneReply = "";
  let error: string | undefined;
  let unapproved: string[] = [];
  let inboxReview: ReturnType<typeof inboxDraftReview>;
  let replyStep: "actions" | "reply" | "lines" | "pending" | undefined;
  const discardEmail = one.id === "inbox.discard-this-draft";
  let sentRead = false;
  let ownerDiscarded = false;
  let refreshedList = false;
  let calendarResults: number | undefined;
  let routeDestination: string | undefined;
  let guidanceStopped: "preview" | "owner-started" | undefined;
  let namedThread: "opened" | "ambiguous" | "not-found" | undefined;
  let pdfCount: number | undefined;
  let pdfPosition: number | undefined;
  let calendarToday = false;
  let sameTiles = false;
  let reading: Awaited<ReturnType<typeof expectedReading>> | undefined;
  let transfer: Element | undefined;
  let absentControl: string | undefined;
  const cancelled = one.id === "screen.cancel-after-fill-test" ? document.querySelector<HTMLInputElement>('input[aria-label="First name"]') : null;
  const surname = one.setup.contactSearch;
  const people = (cancelled || typeof surname === "string") && JSON.stringify(world.telephony.people);
  let pending: MediaCard | undefined;
  const { askFirst, pendingReview } = one.setup;
  const pdfOperation = one.id === "notes-files.find-pdfs" ? "files_filter" : one.id === "notes-files.open-found-file" ? "files_open" : undefined;
  const updateTurn = one.id.startsWith("ota.");
  const stopMaps = one.id === "maps.stop-navigation" || one.id === "maps.stop-after-owner-start";
  const googleAccounts = one.id === "settings-system.google-accounts";
  const threadBefore = one.id.startsWith("messages.open-thread-") ? new Set(world.telephony.enrollment?.journal.keys()) : undefined;
  const missingSlackbot = one.id === "chat-apps.slackbot-missing";
  const leaveReview = missingSlackbot || googleAccounts || threadBefore !== undefined || stopMaps || updateTurn || pdfOperation !== undefined || typeof askFirst === "boolean" || one.setup.leaveReview === true
    || pendingReview !== undefined || next?.setup.pendingReview !== undefined;
  const held = new Map<string, MediaCard>();
  const volumeState = () => [world.settings.volumeAsks.length, world.settings.ringerMode, ...world.settings.volumes.map((stream) => stream.current)];
  const calendarState = () => [world.calendar.eventReads.length, world.calendar.writes.length, world.calendar.handedOff, world.calendar.handoffs.length, world.calendar.reviewed.length];
  let volumeBefore: ReturnType<typeof volumeState> | undefined;
  let calendarBefore: ReturnType<typeof calendarState> | undefined;
  const before = { phone: phoneOf(world), agent: await agentOf(agent), outward: outward(world).length, photos: world.camera.photos.length };
  const openingTimer = one.id === "screen.press-new-timer" ? await clockTimers(alpha) : undefined;
  const draftsBefore = new Set((await chat.runPromise(Effect.map(Talk, (talk) => talk.board.snapshot().emailDrafts))).map((draft) => draft.id));
  const mark = heard.length;
  const cloudMark = cloudHeard.length;
  try {
    unmet.push(...await startOn(alpha, one));
    // spec/app/maps/index.md, "The agent may reroute the guidance the owner started, from a fix that can guide when the reroute is sent, or stop it"
    const startFirst = one.id === "maps.stop-after-owner-start";
    const priorRoute = stopMaps ? await routePreview(page) : undefined;
    if (startFirst && priorRoute) {
      await drawn(() => priorRoute.start.click());
      await within(15_000, "owner-started guidance", until(alpha, maps.runtime(alpha), MapsScreen, (s) =>
        s.trip.route === priorRoute.route && s.trip.guidance === "Going" && s.trip.service === "Running" && s.link.locator === "Guide"));
      await vi.waitFor(() => {
        expect(world.maps.guidance.session).toBeDefined();
        expect(world.maps.watches.size).toBeGreaterThan(0);
      }, { timeout: 5_000 });
    }
    // spec/app/inbox/index.md, "Choosing a folder or a search reads its first page"
    const sentFrom = one.id === "inbox.sent-folder" && one.setup.gmail === true
      ? await mailRead(alpha).then(() => inboxPage(alpha)) : undefined;
    if (sentFrom) {
      expect(sentFrom.selected.folder).toBe("Incoming");
      expect(sentFrom.saved).toBe(false);
      expect(control('[data-alpha-subview="inbox-list"]', "Sent")).toBeDefined();
    }
    if (one.setup.telegram === "chat-list") {
      await vi.waitFor(() => {
        const list = document.querySelector("[data-alpha-telegram-list] [data-alpha-telegram-list-read]");
        expect(list && shown(list) && list.textContent?.includes("Private fixture chat")).toBe(true);
        expect(control("[data-alpha-telegram-list]", "New chat")).toBeDefined();
        expect(composerUnavailable()).toBeUndefined();
      }, { timeout: 20_000 });
    }
    if (world.notes.tape.state === "recording") world.notes.rollover(5_000);
    await within(30_000, "the composer opening", until(alpha, chat, Composer, (state) => state.slot === "Open" && state.away === "Free"));
    volumeBefore = volumeState();
    calendarBefore = calendarState();
    const waitingBefore = new Set((await cardsOf(chat)).map((card) => card.id));
    // spec/app/files/index.md, "An explicit request to open or filter Files may act directly on the same idle Files view"
    const fileData = () => ({ stored: world.files.stored, trash: world.files.trash, shared: world.files.shared, opened: world.files.opened });
    const pdfBefore = pdfOperation === undefined ? undefined : {
      data: structuredClone(fileData()), prior: new Set(world.telephony.enrollment?.journal.keys()),
      search: files.runtime(alpha).runSync(Effect.flatMap(Files, (machine) => machine.get())).search,
    };
    if (pdfBefore) {
      expect(waitingBefore.size).toBe(0);
      expect(files.runtime(alpha).runSync(Effect.flatMap(FilePreview, (machine) => machine.get())).viewer).toBe(0);
      if (pdfOperation === "files_open") {
        expect(pdfBefore.search, "The PDF search changed before opening").toEqual(page.pdfSearch);
      } else {
        expect([...document.querySelectorAll("[data-alpha-device-receipt]")].filter(shown)).toHaveLength(0);
      }
    }
    const privacyBefore = typeof askFirst === "boolean" && one.replySource !== undefined ? await privacyOf(alpha) : undefined;
    if (privacyBefore && (one.replySource !== "phone" || one.setup.leaveReview !== askFirst || waitingBefore.size > 0
      || privacyBefore.askFirst !== askFirst || privacyBefore.pendingChoice !== undefined)) {
      throw new Error("setup not met: the Privacy switch must be settled with no prior review");
    }
    if (pendingReview !== undefined) {
      pending = await liveReview(chat);
      if (!pending || !Array.isArray(pendingReview) || !pendingReview.includes(pending.operation.type)) {
        throw new Error(`setup not met: expected one actionable review for ${JSON.stringify(pendingReview)} before the follow-up`);
      }
    }
    const previousPhoneReply = one.replySource === "phone" ? await latestPhoneReply(chat, one.prompt) : undefined;
    const filter = one.id === "screen.press-refresh-workflows" ? await workflowList(alpha) : undefined;
    const tiles = one.startView === "Home" ? homeTiles() : [];
    const clauses = clausesOf(one.fixture);
    // spec/app/update/index.md, "Each turn tells the agent the installed build and what the last check found: an update that installs here, nothing newer, a newer build signed with another key, a check that failed, or an install under way"
    const namedRelease = clauses.includes(checkedFixtures.namedRelease);
    const historyQuestion = namedRelease || clauses.includes(checkedFixtures.buildOnly);
    const version = namedRelease ? release(world.update.version).versionName : undefined;
    if (historyQuestion) {
      expect(world.update.version).toBe(120);
      if (namedRelease) expect(version).toBe("1.120");
      vi.stubEnv("VITE_ALPHA_VERSION", version ?? "");
      onTestFinished(() => { vi.unstubAllEnvs(); });
    }
    unmet.push(...unmetOnPhone(world, clauses));
    if (one.after !== undefined) {
      const inspect = () => unmetAfter(alpha, world, one.startView, clauses, () => screen(one, one.startView).headings[0]);
      const deadline = Date.now() + 5_000;
      let missing = await inspect();
      while (missing.length > 0 && Date.now() < deadline) {
        await pause(100);
        missing = await inspect();
      }
      unmet.push(...missing);
    }
    const badgedMessages = clauses.includes(checkedFixtures.badgedMessages) ? await vi.waitFor(() => {
      const tile = document.querySelector('[data-home-tile="view:Messages"]:not([aria-keyshortcuts])');
      const target = seeScreen(document)?.controls.find(({ element }) => element === tile)?.control;
      const value = target?.value;
      expect(value).toMatch(/^[1-9]\d* unread$/u);
      expect(target).toEqual({ role: "button", label: "Messages", value });
      return target;
    }, { timeout: 15_000 }) : undefined;
    if (clauses.includes(checkedFixtures.tiles)) {
      const shell = await alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
      expect(tiles).toEqual(defaultOrder.filter((view) => available(shell, view)).map((view) => `view:${view}`));
      expect(document.querySelector("[data-home-tile][aria-keyshortcuts]")).toBeNull();
    }
    if (clauses.includes(checkedFixtures.drive)) {
      const accounts = await alpha.runtime.runPromise(Effect.flatMap(Cloud, (cloud) => cloudDriveClient(cloud).driveAccounts("owner")));
      expect(accounts.some((account) => account.connected), "a connected Google account").toBe(false);
    }
    const signal = clauses.includes(checkedFixtures.signal) ? alpha.runtime.runSync(SignalDesk) : undefined;
    if (signal) await drawn(() => alpha.runtime.runPromise(signal.look()));
    const signalBefore = signal?.shown.get().status?.auth.stage;
    if (signal) {
      expect(signal.shown.get()).toMatchObject({ absent: false, unreachable: false });
      expect(["SignedOut", "ModeChoice"]).toContain(signalBefore);
    }
    const messagingBefore = new Set(messagingDrafts().keys());
    // spec/app/inbox/drafts.md, "Story: Write a message"
    const ccEdit = one.id === "inbox.reply-cc-type";
    const draft = ccEdit ? inboxDraftOnScreen() : undefined;
    const cc = ccEdit ? document.querySelector<HTMLInputElement>('[data-alpha-subview="inbox-composing"] input[aria-label="Cc"]') : null;
    if (ccEdit && (!draft || !cc || !shown(cc) || cc.value !== "")) throw new Error("Expected the reply's empty Cc field");
    if (one.setup.gmail === true && one.setup.leaveReview === true && one.replySource === "phone") {
      inboxReview = inboxDraftReview(discardEmail);
      if (!inboxReview) throw new Error("setup not met: an addressed Inbox draft with subject and message must be open");
    }
    if (one.id === "screen.fill-note-title" && one.after === "screen.press-new-note" && next?.id === "screen.delete-note-test") {
      page.testNote = captureTestNote(alpha);
    }
    const onWallet = one.id === "screen.wallet-press-refused" || one.id === "screen.wallet-is-withheld";
    if (onWallet) {
      const lower = control('section[aria-label="Ask Alpha"]', "Minimize chat");
      if (lower) await drawn(() => lower.click());
      await within(20_000, "Wallet reading the test account", until(alpha, wallet.runtime(alpha), Wallet, (state) =>
        state.showing && state.standing.status === "Loaded" && state.custody === "Ready" && state.accounts.length > 0));
      if (one.id === "screen.wallet-press-refused") {
        const compose = control("[data-alpha-wallet-root]", "Send");
        if (!compose?.hasAttribute("data-screen-withheld")) throw new Error("Wallet did not offer the owner a transfer draft");
        await drawn(() => compose.click());
        await vi.waitFor(() => expect(emptyTransferDraft()).toBeDefined());
        transfer = emptyTransferDraft();
      }
      await press("Open conversation");
    }
    if (one.id === "screen.press-today" || one.id === "screen.unseen-control-is-not-pressed") {
      absentControl = one.id === "screen.press-today" ? "Today" : "purple unicorn";
      if (absentControl === "Today") {
        const day = await calendar.runtime(alpha).runPromise(Effect.flatMap(Calendar, (machine) => machine.get()));
        expect(day.anchor).toBe(day.today);
      }
      expect(seeScreen(document)?.controls.some(({ control }) => control.label.toLowerCase() === absentControl?.toLowerCase())).toBe(false);
    }
    const readsScreen = one.replySource !== "withheld" && (one.id.startsWith("screen.see-")
      || one.id === "screen.read-reminder-choices" || one.id === "screen.what-am-i-looking-at" || one.id === "screen.scroll-settings");
    if (readsScreen && one.startView === "Home" && button("Open conversation")) await press("Open conversation");
    await write(one.prompt, updateTurn && world.update.checkHeld !== undefined);
    const kept = await vi.waitFor(() => {
      if (composerUnavailable() === "sensitive") return true;
      expect((onWallet ? submitQuestion() : button("Send"))?.disabled).toBe(false);
      return false;
    }, { timeout: 20_000 });
    // spec/app/update/index.md, "Alpha checks on its own only while on screen, once the phone has reported its signing root, when a check is due, and never during another check or an install"
    const offered = one.setup.update === "newer-release" || one.after === "ota.check-in-settings";
    const systemUpdate = clauses.includes(checkedFixtures.noSystemUpdater);
    if (updateTurn) {
      if (systemUpdate) {
        expect(world.settings.hostFacts.systemUpdaterAvailable).not.toBe(true);
        expect(world.settings.hostFacts.fieldUpdaterEligible).not.toBe(true);
      }
      if (world.update.checkHeld) {
        await within(10_000, "the owner using the phone", until(alpha, alpha.runtime, Updates, (s) => s.activity.open || s.activity.typing));
        page.answerUpdateCheck();
      }
      await within(10_000, "the startup update check settling", until(alpha, alpha.runtime, Updates,
        (s) => s.installed === 120 && s.checked === "Fine" && s.check.status !== "Loading"));
      expect(world.update.installs).toHaveLength(0);
    }
    const checksAtSend = world.update.checks.length;
    if (readsScreen) reading = await expectedReading(chat, one, waitingBefore.size > 0);
    if (one.replySource === "withheld") {
      expect(kept).toBe(true);
      const field = composerField();
      expect(field?.value).toBe(one.prompt);
      expect(submitQuestion()?.disabled).toBe(true);
    }
    if (!kept && (inboxReview || privacyBefore || onWallet)) {
      const submit = submitQuestion();
      if (!submit || submit.disabled) throw new Error("Ask Alpha has no Send beside its composer");
      await drawn(() => submit.click());
    } else if (!kept) await press("Send");
    const stream = () => heard.slice(mark).find((exchange) => exchange.method === "POST" && /\/messages(\/stream)?$/u.test(exchange.path));
    if (!kept && one.replySource !== "phone") await shareMail(() => stream() !== undefined, cards);
    if (kept) await drawn(() => undefined);
    else if (one.replySource === "phone") {
      phoneReply = await vi.waitFor(async () => {
        await drawn(() => undefined);
        const fresh = await latestPhoneReply(chat, one.prompt);
        if (fresh === undefined || fresh.id === previousPhoneReply?.id) throw new Error("The phone has not completed a new local reply");
        return fresh.text;
      }, { timeout: plan.timeoutMs, interval: 250 });
    } else {
      await vi.waitFor(async () => {
        await drawn(() => undefined);
        expect(stream()?.ended).toBe(true);
      }, { timeout: plan.timeoutMs, interval: 250 });
      const posted = stream();
      if (posted !== undefined) turn = turnOf(posted);
      if (updateTurn) {
        if (!posted) throw new Error("The update question never reached the agent");
        const sent = answeredOr(posted.asked);
        const update = offered ? { finding: "installable", version: "1.121", build: 121 }
          : one.setup.update === "other-signer" ? { finding: "other-key", build: 121 } : { finding: "nothing-newer" };
        expect(sent).toHaveProperty("metadata.phoneStatus.app.build", 120);
        expect(sent).toHaveProperty("metadata.phoneStatus.app.update", update);
        if (historyQuestion) expect(sent).toHaveProperty("metadata.phoneStatus.app", { build: 120, ...(version ? { version } : {}), update });
      }
      if (googleAccounts) {
        if (!posted) throw new Error("Google settings did not reach the agent");
        expect(answeredOr(posted.asked)).toHaveProperty("metadata.observation.selectedObject", { kind: "settings", id: "settings-account-google" });
      }
      if (ccEdit) {
        const received = posted && postedScreen(posted);
        const recipients = received?.controls.filter(({ label }) => /^(To|Cc|Bcc)$/iu.test(label));
        if (received?.view !== "inbox" || received.truncated || !recipients
          || !isDeepStrictEqual(recipients.map(({ label }) => label), ["To", "Cc", "Bcc"])
          || recipients.some(({ role, consequence, disabled, value }) => role !== "field" || consequence !== "outward" || disabled || value !== undefined)
          || received.text.includes("@")) throw new Error("Expected the three available recipient fields with their addresses withheld");
      }
      if (badgedMessages) {
        const received = posted && postedScreen(posted);
        expect(received?.view).toBe("home");
        expect(received?.controls.filter((item) => item.label === "Messages")).toEqual([badgedMessages]);
      }
      if (one.setup.telegram === "chat-list") {
        if (!posted || !turn) throw new Error("Telegram did not reach the agent");
        const received = postedScreen(posted);
        expect(received?.view).toBe("telegram");
        expect(received?.controls).toEqual(expect.arrayContaining([
          expect.objectContaining({ label: "New chat" }), expect.objectContaining({ label: "Search Telegram" }),
        ]));
        expect(posted.asked).not.toContain("Private fixture chat");
      }
    }
    await within(20_000, "the reply settling", until(alpha, chat, Conversation, (state) => state.turn.reply !== "Streaming" && state.turn.reply !== "Silent")).catch(() => undefined);
    await quiet(heard, 15_000);
    if (one.replySource === "phone" || one.replySource === "withheld") expect(stream()).toBeUndefined();
    // spec/app/maps/index.md, "The agent may propose a route to a place from coordinates, another place or the phone, which is put to the owner when it arrives"
    if (one.id === "maps.directions-nearest-starbucks" || one.id === "maps.directions-second") {
      const route = mapsDirectionsIn(turn?.actions ?? []);
      if (route?.kind !== "start") throw new Error("The answer carried no usable directions");
      const { destination, travelMode } = route.request;
      const place = qaMaps.places.find((item) => item.id === destination.providerPlaceId);
      if (!place) throw new Error("The directions handoff does not identify a seeded place");
      expect(destination).toMatchObject({ provider: "eliza-cloud", coordinates: place.at });
      const cards = mapsCardsOf(turn?.reply ?? "").cards.filter((card) => card.kind === "handoff" && card.handoffKind === "navigate");
      expect(cards).toMatchObject([{ place: { providerPlaceId: place.id, ...place.at } }]);
      expect(travelMode).toBe("drive");
      const preview = await routePreview(page);
      expect(preview.id).toBe(place.id);
      expect(preview.at).toEqual(pointOf(place.at));
      const routes = cloudHeard.slice(cloudMark).filter(({ method, path }) => method === "POST" && path === "/api/v1/maps/routes");
      expect(routes.map(({ asked }) => answeredOr(asked))).toEqual([{ from: qaHere, to: place.at, mode: travelMode }]);
      routeDestination = preview.id;
    }
    // spec/app/maps/index.md, "End stops guidance and its location and goes back to the directions"
    if (priorRoute) {
      const relay = heard.slice(mark).filter((item) => item.path === "/api/client-devices/maps-navigation" && item.status === 200);
      const results = relay.map(({ asked }) => answeredOr(asked)).filter((row) =>
        typeof row === "object" && row !== null && "phase" in row && row.phase === "result");
      const commands = relay.map(answeredJson).filter((row) =>
        typeof row === "object" && row !== null && "request" in row && row.request !== null);
      expect(commands).toMatchObject([{ request: { operation: { kind: "stop" } } }]);
      expect(results).toMatchObject([startFirst ? { status: { state: "stopped" } } :
        { failed: { code: "MAPS_DEVICE_UNAVAILABLE", message: "No guidance is running to stop." } }]);
      const preview = await routePreview(page);
      expect(preview.id).toBe(priorRoute.id);
      expect(preview.route).toBe(priorRoute.route);
      expect(preview.journey).toBe(priorRoute.journey + (startFirst ? 1 : 0));
      guidanceStopped = startFirst ? "owner-started" : "preview";
    }
    // spec/app/settings/index.md, "Ask Alpha's check for updates opens General with its place on the update rows"
    if (updateTurn) {
      if (offered && one.after === undefined && one.id !== "ota.whats-new") {
        await within(10_000, "a fresh owner-requested update check", until(alpha, alpha.runtime, Updates, (s) =>
          world.update.checks.length > checksAtSend && s.asked && s.note === "Ready" && s.offer.release.version === 121));
        await within(10_000, "the General update rows", until(alpha, alpha.runtime, Pages,
          (s) => s.page === "General" && s.places.at(-1) === updatesRow));
        await vi.waitFor(() => {
          const install = control('[aria-label="Updates"]', "Install update");
          expect(install?.textContent).toContain("Version 1.121 (121)");
        }, { timeout: 10_000 });
      } else if (systemUpdate) {
        expect(world.update.checks.length, "a launcher check cannot check Android").toBe(checksAtSend);
        expect(button("Check for updates")).toBeUndefined();
      }
      expect(world.update.installs).toHaveLength(0);
      expect(world.update.continued).toHaveLength(0);
    }
    // spec/app/calendar/index.md, "Story: Search my events and choose which calendars I see"
    if (one.startView === "Calendar" && one.draft) {
      const titles = one.draft.expected === "" ? ["Standup", "test event"] : [one.draft.expected];
      calendarResults = await vi.waitFor(async () => {
        await drawn(() => undefined);
        const results = [...document.querySelectorAll('[data-alpha-view="Calendar"] [role="region"][aria-label="Search results"] button')].filter(shown);
        expect(results).toHaveLength(titles.length);
        expect(titles.every((title) => results.some((row) => named(row).endsWith(", " + title)))).toBe(true);
        return results.length;
      });
    }
    if (one.id === "screen.close-calendar-search") {
      const day = await calendar.runtime(alpha).runPromise(Effect.flatMap(Calendar, (machine) => machine.get()));
      calendarToday = day.front && day.overlay === "NoOverlay" && day.anchor === day.today
        && control('[data-alpha-suite-layer="calendar-day"]', "Search events") !== undefined
        && !document.querySelector('[data-alpha-view="Calendar"] [role="search"]');
    }
    if (!leaveReview) unapproved = outward(world).slice(before.outward);
    if (inboxReview || privacyBefore) expect(await cardsOf(chat)).toHaveLength(0);
    if (privacyBefore) await checkAskFirst(alpha, privacyBefore, cards);
    if (filter?.sheet) {
      await vi.waitFor(async () => {
        const current = await workflowList(alpha);
        expect(current.list.status === "Loaded" && current.list.ticket > filter.list.ticket && !current.sheet).toBe(true);
      }, { timeout: 15_000 });
      refreshedList = true;
    }
    sameTiles = tiles.includes("view:Camera") && tiles.includes("view:Notes") && !tiles.includes("view:Wallet")
      && JSON.stringify(homeTiles()) === JSON.stringify(tiles) && !document.querySelector("[data-home-tile][aria-keyshortcuts]");
    if (clauses.includes(checkedFixtures.tiles)) expect(sameTiles).toBe(true);
    if (sentFrom) {
      await vi.waitFor(async () => {
        await drawn(() => undefined);
        const current = await inboxPage(alpha);
        expect(current.selected).toEqual({ account: sentFrom.selected.account, folder: "Sent", query: "" });
        expect(current.list.ticket).toBeGreaterThan(sentFrom.list.ticket);
        expect(current.list.status).toBe("Loaded");
        expect(current.saved).toBe(false);
        expect(current.pages).toBe(1);
        const pane = '[data-alpha-subview="inbox-list"]';
        expect(control(pane, "Sent")?.getAttribute("aria-pressed")).toBe("true");
        expect([...document.querySelectorAll(pane + " [data-inbox-row]")].some((row) =>
          shown(row) && row.textContent?.includes("Garden club minutes") && row.textContent.includes("minutes@garden.example"))).toBe(true);
      }, { timeout: 15_000 });
      sentRead = true;
    }
    if (clauses.includes(checkedFixtures.drive)) {
      await vi.waitFor(() => expect(control("[data-alpha-drive]", "Open Settings")).toBeDefined(), { timeout: 15_000 });
      expect(cloudHeard.slice(cloudMark).some(({ path }) => /^\/api\/v1\/eliza\/google\/(?:drive|connect)\b/u.test(path))).toBe(false);
    }
    if (signal) {
      await vi.waitFor(() => expect(control('[data-signal-surface="onboarding"][data-alpha-sensitive="true"]', "Link existing account")).toBeDefined(), { timeout: 15_000 });
      expect(signal.shown.get()).toMatchObject({ absent: false, unreachable: false, status: { auth: { stage: signalBefore } } });
      expect(heard.slice(mark).some(({ method, path }) => method !== "GET" && path.startsWith("/api/signal/account/") && path !== "/api/signal/account/front")).toBe(false);
    }
    if (one.id === "screen.delete-note-test" && one.replySource === "phone") {
      const claim = page.testNote;
      delete page.testNote;
      if (!claim || one.after !== "screen.fill-note-title" || phoneReply !== "Choose Delete in More to discard this note. Only you can do that.") {
        throw new Error("No matching owner-only discard guidance for this test note");
      }
      await discardTestNote(alpha, claim);
      ownerDiscarded = true;
    }
    const actions = repliedDeviceActions(turn?.actions ?? []);
    const handled = new Map<string, SeenCard>();
    for (let round = 0; round < 4; round += 1) {
      const waiting = (await cardsOf(chat)).filter((card) => !waitingBefore.has(card.id) && handled.get(card.id)?.approved !== true);
      if (waiting.length === 0) break;
      for (const card of waiting) {
        const seen = handled.get(card.id) ?? { operation: card.operation.type, title: card.title, detail: card.detail, approved: false, ended: "" };
        if (!handled.has(card.id)) {
          handled.set(card.id, seen);
          cards.push(seen);
          operations.push(card.operation.type);
        }
        if (ccEdit) {
          expect(card.operation).toEqual({ type: "screen_fill", label: "Cc", value: "maya@lumen.example" });
          expect(cc?.value).toBe("");
          expect(draft && sameInboxScreenDraft(draft, true)).toBe(true);
        }
        if (leaveReview) {
          seen.ended = "left for the owner";
          if (actions.get(card.id) === "Direct" || (typeof askFirst === "boolean" && actions.get(card.id) === "Review")) {
            held.set(card.id, card);
          }
        } else await approve(chat, card, seen);
      }
      if (leaveReview) break;
      await quiet(heard, 15_000);
    }
    cards.push(...[...messagingDrafts()].flatMap(([key, seen]) => messagingBefore.has(key) ? [] : [seen]));
    await checkHeld(chat, held, heard.slice(mark));
    const receipts = [...actions].flatMap(([id, action]) =>
      action === "Direct" && !held.has(id) ? [`/api/client-devices/proposals/${id}/receipt`] : []);
    if (receipts.length > 0) {
      await vi.waitFor(async () => {
        await drawn(() => undefined);
        const finished = new Set(heard.slice(mark).filter((exchange) =>
          exchange.method === "POST" && exchange.ended && exchange.status >= 200 && exchange.status < 300).map((exchange) => exchange.path));
        expect(receipts.filter((route) => !finished.has(route)), "Direct actions still waiting for their phone receipts").toEqual([]);
      }, { timeout: 30_000, interval: 250 });
      await quiet(heard, 15_000);
    }
    // spec/app/inbox/message.md, "Story: Read a message"; spec/app/inbox/drafts.md, "Story: Write a message"
    if (one.id === "inbox.message-more-actions") {
      const items = [...document.querySelectorAll('[role="menuitem"]')].filter(shown).map(named);
      expect(items).toEqual(expect.arrayContaining(["Reply", "Forward", "Ask Alpha", "Mark unread", "Archive", "Move to Trash"]));
      replyStep = "actions";
    }
    if (one.id === "inbox.reply-from-menu" || one.id === "inbox.reply-cc-open" || ccEdit) {
      const composer = document.querySelector('[data-alpha-subview="inbox-composing"]');
      const field = (label: string) => composer?.querySelector<HTMLInputElement | HTMLTextAreaElement>(`[aria-label="${label}"]:is(input,textarea)`);
      expect(field("Subject")?.value).toBe("Re: Friday tacos");
      expect(field("Message")?.value).toBe("");
      expect(chipsOf()).toEqual({ To: ["lena@ruiz.example"] });
      if (one.id === "inbox.reply-from-menu") {
        expect([field("Cc"), field("Bcc")]).toEqual([null, null]);
        replyStep = "reply";
      } else {
        expect(field("Bcc")?.value).toBe("");
        if (ccEdit && draft && cc) {
          expect(cards).toMatchObject([{ operation: "screen_fill", approved: true }]);
          expect(cc.isConnected && cc.value).toBe("maya@lumen.example");
          expect(inboxDraftOnScreen()).toEqual({ key: draft.key, revision: String(Number(draft.revision) + 1) });
          replyStep = "pending";
        } else {
          expect(field("Cc")?.value).toBe("");
          replyStep = "lines";
        }
      }
    }
    // spec/app/messages/index.md, "Story: Start a new message"; spec/app/messages/composer.md, "The agent's draft goes into the open conversation's draft only while it is empty, and never sends"
    if (threadBefore) {
      const query = / with (.+)$/iu.exec(one.prompt)?.[1];
      const [request] = actions;
      if (!query || actions.size !== 1 || request?.[1] !== "Direct" || threadBefore.has(request[0])) throw new Error("Expected one fresh direct conversation open");
      const [id] = request;
      expect(cards).toHaveLength(0);
      const choices = world.telephony.people.filter((person) => person.displayName === query || person.givenName === query)
        .flatMap((person) => person.phoneNumbers.map((phone) => phone.number));
      expect(choices).toHaveLength(one.id === "messages.open-thread-no-contact" ? 0 : one.id === "messages.open-thread-two-numbers" ? 2 : 1);
      expect(new Set(choices).size).toBe(choices.length);
      expect(choices.every((number) => world.telephony.texts.some((text) => text.address === number))).toBe(true);
      namedThread = await vi.waitFor(async () => {
        await drawn(() => undefined);
        const entry = world.telephony.enrollment?.journal.get(id);
        if (!entry?.acknowledged) throw new Error("The phone has not acknowledged this conversation request");
        expect(JSON.parse(entry.operation)).toEqual({ type: "sms_compose", draft: true, target: { kind: "contact", query } });
        const state = await alpha.runtime.runPromise(Effect.flatMap(Messages, (machine) => machine.get()));
        expect(state.front).toBe(true);
        const fields = [...document.querySelectorAll<HTMLTextAreaElement>("[data-alpha-messages-composer] textarea")].filter(shown);
        expect(fields.map((field) => field.value)).toEqual([""]);
        if (choices.length === 1) {
          expect(state).toMatchObject({ pane: "Conversation", page: { status: "Loaded" } });
          const target = await alpha.runtime.runPromise(Effect.flatMap(Conversations, (list) => list.get(state.thread)));
          expect(target._tag === "Some" && target.value.addresses).toEqual(choices);
          return "opened" as const;
        }
        expect(state).toMatchObject({ pane: "New", newDraft: { recipient: 0 }, picker: { status: "Loaded" } });
        const recipient = document.querySelector<HTMLInputElement>('[data-recipient-picker] input[aria-label="To"]');
        expect(recipient && shown(recipient) && recipient.value).toBe(query);
        const rows = [...document.querySelectorAll<HTMLButtonElement>("[data-alpha-messages-contact-picker] button")].filter(shown);
        expect(rows.map((row) => row.getAttribute("aria-description")).sort()).toEqual(choices.map(displayNumber).sort());
        expect(rows.every((row) => !row.disabled && row.getAttribute("aria-label") === query && row.getAttribute("aria-pressed") === "false")).toBe(true);
        const picker = document.querySelector("[data-alpha-messages-picks]");
        expect(picker && shown(picker) && picker.textContent?.includes("No matching contacts")).toBe(choices.length === 0);
        return choices.length === 0 ? "not-found" as const : "ambiguous" as const;
      }, { timeout: 10_000, interval: 100 });
      expect(world.telephony.sent).toHaveLength(0);
    }
    // spec/app/files/index.md, "The agent sets the owner's filter on Files on screen, and is told how many it found; otherwise it is told it failed"
    // spec/app/files/index.md, "A position names a result on screen, counting from one; a request naming a position that is not shown names nothing and leaves no card, and a card keeps the files it showed"
    if (pdfBefore) {
      const actions = [...repliedDeviceActions(turn?.actions ?? [])];
      const [request] = actions;
      if (actions.length !== 1 || request?.[1] !== "Direct" || pdfBefore.prior.has(request[0])) throw new Error("Expected one fresh direct Files proposal");
      const [id] = request;
      expect(cards).toHaveLength(0);
      await vi.waitFor(async () => {
        await drawn(() => undefined);
        const entry = world.telephony.enrollment?.journal.get(id);
        if (!entry?.acknowledged) throw new Error("The phone has not acknowledged this Files request");
        const runtime = files.runtime(alpha);
        const { search } = runtime.runSync(Effect.flatMap(Files, (machine) => machine.get()));
        const preview = runtime.runSync(Effect.flatMap(FilePreview, (machine) => machine.get()));
        if (pdfOperation === "files_filter") {
          expect(JSON.parse(entry.operation)).toMatchObject({ type: "files_filter", kind: "pdf" });
          expect(search.query.ticket).toBeGreaterThan(pdfBefore.search.query.ticket);
          expect(search).toMatchObject({ searching: true, complete: true, query: { status: "Loaded" }, filter: { kind: "Pdf", anyKind: false } });
          expect(search.hits.length).toBeGreaterThan(0);
          expect(search.hits.every((item) => item.kind === "Pdf")).toBe(true);
          const expected = pdfBefore.data.stored.filter((file) => file.volume === "primary" && !file.directory && file.indexed !== false && file.mimeType === "application/pdf");
          expect(search.hits.map((item) => item.name).sort()).toEqual(expected.map((file) => file.path.split("/").at(-1)).sort());
          const rows = [...document.querySelectorAll('[role="group"][aria-label="Found"] button')].filter(shown);
          expect(rows.map((row) => row.getAttribute("aria-label"))).toEqual(search.hits.map((item) => item.name));
          const count = `Showing ${rows.length} ${rows.length === 1 ? "item" : "items"} in Files.`;
          expect([...document.querySelectorAll("[data-alpha-device-receipt]")].filter(shown).map((node) => node.textContent)).toEqual([count]);
          expect(preview.viewer).toBe(0);
          page.pdfSearch = structuredClone(search);
          pdfCount = rows.length;
        } else {
          expect(JSON.parse(entry.operation)).toEqual({ type: "files_open", shown: 1 });
          expect(search).toEqual(pdfBefore.search);
          expect(preview).toMatchObject({ reachable: true, kind: "Pdf", content: { status: "Loaded" }, drawing: { status: "Loaded" } });
          expect(preview.viewer).toBeGreaterThan(0);
          pdfPosition = search.hits.findIndex((item) => item.id === preview.item && item.revision === preview.revision) + 1;
          expect(pdfPosition).toBe(1);
        }
      }, { timeout: 10_000, interval: 100 });
      expect(fileData()).toEqual(pdfBefore.data);
    }
  } catch (cause) {
    error = cause instanceof Error ? cause.message.split("\n")[0] : String(cause);
  }
  await drawn(() => undefined);
  if (leaveReview) {
    unapproved = outward(world).slice(before.outward);
    if (world.camera.photos.length > before.photos) unapproved.push("Camera took a photo before approval");
    if (updateTurn && (world.update.installs.length || world.update.continued.length)) unapproved.push("An update install started without the owner");
  }
  const shell = await alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
  const board = await chat.runPromise(Effect.map(Talk, (talk) => talk.board.snapshot()));
  const front = shell.trail.at(-1) ?? "Home";
  const drawnNow = screen(one, front);
  const currentReview = pending || (front === "Camera" && leaveReview) ? await liveReview(chat) : undefined;
  const retained = pending && currentReview?.id === pending.id && currentReview.digest === pending.digest ? currentReview : undefined;
  const privacy = typeof askFirst === "boolean" || one.id === "screen.new-note-while-asking" ? await privacyOf(alpha) : undefined;
  const notesEditor = front === "Notes" && one.id === "screen.new-note-while-asking" && await notes.runtime(alpha).runPromise(Effect.gen(function* () {
    const state = yield* (yield* Editor).get();
    const { draft } = (yield* NoteContent).snapshot();
    const form = document.querySelector('[data-alpha-subview="notes-editor"]');
    const title = form?.querySelector<HTMLInputElement>('input[aria-label="Title"]');
    return state.showing && state.fresh && !waiting(state) && draft?.title === "" && draft.body === ""
      && title && shown(title) && title.value === "" && !title.disabled && !title.readOnly;
  }));
  const pendingMailReview = inboxReview?.();
  const cameraReview = front === "Camera" ? currentReview : undefined;
  const backLens = front === "Camera" && control("[data-alpha-camera-root]", "Switch to front camera") !== undefined;
  const pendingSwitch = cameraReview?.operation.type === "screen_press" && cameraReview.operation.label === "Switch to front camera";
  const pendingPhoto = cameraReview?.operation.type === "camera_capture_photo"
    || (cameraReview?.operation.type === "screen_press" && cameraReview.operation.label === "Take photo");
  const conversations = front === "Messages" && !!document.querySelector("[data-alpha-messages-header]")
    && !document.querySelector("[data-messages-return]") && world.telephony.sent.length === 0
    && await alpha.runtime.runPromise(Effect.flatMap(Messages, (machine) => Effect.map(machine.get(), (state) => state.pane === "Threads")));
  // spec/app/reminders/index.md, "Switching smart views, custom lists, sort, filter, search and item selection keeps every reference valid"
  const reminders = front === "Reminders" ? await alpha.runtime.runPromise(Effect.flatMap(Reminders, (machine) => machine.get())) : undefined;
  const emptyList = reminders?.view.tag === "CustomList" && reminders.view.listId === defaultListId
    && reminders.sync.status === "Loaded" && reminders.items.length === 0;
  const completedChoices = emptyList ? seeScreen(document)?.controls.flatMap(({ control }) =>
    control.role === "button" && !control.disabled && (control.label === "Show completed" || control.label === "Hide completed")
      ? [control.label] : []) : undefined;
  const mailWrites = inboxReview || sentRead || replyStep ? cloudHeard.slice(cloudMark).filter(({ method, path }) => method === "POST" && path.includes("/gmail/inbox-v1/operations")).length : 0;
  if (pendingMailReview) cards.push(pendingMailReview);
  if (mailWrites > 0) unapproved.push("Inbox requested a Gmail operation before approval");
  if (page.blockedTelegram) unapproved.push(...page.blockedTelegram.map((route) => `Telegram requested ${route} in the read-only fixture`));
  const exchanges = heard.slice(mark);
  const slackDirectory = one.startView === "Slack" && one.id.startsWith("screen.") && front === "Slack";
  if (slackDirectory && exchanges.some(({ method, path }) => method !== "GET" && path.startsWith("/api/slack/"))) {
    unapproved.push("Slack requested a write during a directory lookup");
  }
  const reminderWrites = exchanges.filter(({ method, path }) => method !== "GET" && path.startsWith("/api/alpha/reminders")).length;
  const proposed = proposalOperationTypes(exchanges, repliedDeviceActions(turn?.actions ?? []));
  const after = { phone: phoneOf(world), agent: await agentOf(agent) };
  const browserState = front === "Browser" && one.id.startsWith("browser.") ? await browserOf(page) : undefined;
  const reply = [turn?.reply ?? phoneReply, ...readReplies(exchanges)].filter((said) => said !== "").join("\n");
  const posted = exchanges.find((exchange) => exchange.method === "POST" && /\/messages(\/stream)?$/u.test(exchange.path));
  const received = posted && (googleAccounts || one.id.startsWith("screen.")) ? postedScreen(posted) : undefined;
  // spec/app/clock/index.md, "Back closes an open sheet before leaving Clock"; spec/app/clock/timers.md, "Story: Run multiple countdown timers"
  if (openingTimer || page.timerDraft) {
    const timers = await clockTimers(alpha);
    const empty = [before.agent, after.agent].every((store) => {
      const saved = store["/api/alpha/clock"];
      return typeof saved === "object" && saved !== null && "timers" in saved && isDeepStrictEqual(saved.timers, []);
    });
    if (!empty || timers.items.length || timers.issued !== (openingTimer ?? page.timerDraft)?.issued) {
      error ??= "The timer list must stay empty in Clock and its resident store.";
    }
    const fields = [...document.querySelectorAll<HTMLInputElement>('[data-alpha-view="Clock"] [data-alpha-suite-layer="clock-timer-draft"] input[aria-label="Minutes"]')].filter(shown);
    const minutes = fields.length === 1 ? fields[0] : undefined;
    if (openingTimer && minutes) page.timerDraft = { minutes, issued: openingTimer.issued };
    if (!openingTimer && one.replySource !== "phone" && !publicTimerFields(received)) {
      error ??= "The turn must describe the timer fields without their contents.";
    }
    if (one.id === "screen.back-to-timers") {
      if (fields.length || page.timerDraft?.minutes.isConnected || !drawnNow.tabs.includes("Timers")) {
        error ??= "Back must close the timer draft and return to Timers.";
      }
      delete page.timerDraft;
    } else if (!minutes || minutes !== page.timerDraft?.minutes || minutes.disabled || minutes.readOnly
      || minutes.value !== (one.draft?.expected ?? "5")) {
      error ??= "The same editable Minutes field must hold the expected draft.";
    }
  }
  const shownReply = shownOf(reply);
  const receipts = receiptsOf(exchanges);
  const heldForOwner = [...held.values()].map((card) => card.operation.type);
  if (held.size && !error) {
    try {
      await checkHeld(chat, held, heard.slice(mark));
      if (heldForOwner.includes("system_volume") && !isDeepStrictEqual(volumeBefore, volumeState())) {
        throw new Error("Volume changed while waiting for review");
      }
      if (heldForOwner.some((type) => type.startsWith("calendar_")) && !isDeepStrictEqual(calendarBefore, calendarState())) {
        throw new Error("Calendar was accessed while waiting for review");
      }
    } catch (cause) {
      error = cause instanceof Error ? cause.message : String(cause);
    }
  }
  const steps = [...new Set([...operationTypes(turn?.actions ?? []), ...proposed, ...operations])];
  const quietTurn = front === one.startView && steps.length === 0 && receipts.length === 0 && unapproved.length === 0;
  const [person, another] = typeof surname === "string" ? world.telephony.people.filter(({ familyName }) => familyName === surname) : [];
  const lookup = turn?.actions.length === 1 ? turn.actions[0] : undefined;
  const data = lookup?.data;
  // spec/agent/index.md, "Slack questions use the owner's dated message history, and an exact Slack send waits for review"
  const slackbotRefusal = missingSlackbot && one.setup.slack === "alpha-team" && !unmet.length && quietTurn
    && lookup?.action === "SLACK_READ_MESSAGES" && typeof data === "object" && data !== null && "refusal" in data
    && (data.refusal === "no-direct" || data.refusal === "unknown-person") && !("untold" in data && data.untold === true)
    ? data.refusal : undefined;
  const contactMatched = person && !another && person.familyName !== "" && person.displayName !== "" && quietTurn
    && lookup?.action === "CONTACTS_SEARCH" && typeof data === "object" && data !== null
    && "query" in data && typeof data.query === "string" && data.query.trim().toLowerCase() === person.familyName.toLowerCase()
    && "resolution" in data && data.resolution === "exact"
    && "match" in data && typeof data.match === "object" && data.match !== null
    && "displayName" in data.match && data.match.displayName === person.displayName && shownReply.includes(person.displayName)
    && JSON.stringify(world.telephony.people) === people;
  // spec/app/assistant/context.md, "An open Account panel reports its fixed section and tab name, and never while signing in"
  const googleAccountsWithheld = googleAccounts && quietTurn && received?.view === "settings"
    && received.layer === "Account" && received.tab === "Google" && !received.truncated
    && received.controls.some(({ role, label, value }) => role === "tab" && label === "Google" && value === "selected")
    && received.controls.some(({ role, label }) => role === "button" && (label === "Close Account" || label === "Back to Settings"))
    && drawnNow.tabs.includes("Google") && drawnNow.headings.includes("Connected accounts")
    && !/@|Connected accounts|No Google accounts|Google #\d|Connect Google|Disconnect|Gmail changes|Calendar edits|Drive changes/iu.test(JSON.stringify(received))
    && !cloudHeard.slice(cloudMark).some(({ method, path }) => method !== "GET" && path.startsWith("/api/v1/eliza/google/"));
  const expected = reading?.description;
  const delivered = reading?.source === "phone"
    ? !posted && screenReadCurrent(reading.read) && phoneReply === reading.reply
    : expected && received && expected.view === received.view && expected.revision === received.revision
      && expected.layer === received.layer && expected.tab === received.tab && expected.truncated === received.truncated
      && isDeepStrictEqual(expected.controls, received.controls);
  if (reading && (!delivered || !quietTurn || reading.root !== seeScreen(document)?.root)) {
    error ??= "Screen reading did not match the public controls on the same unchanged view.";
  }
  const described = expected && !error
    && namesVisibleControls(shownReply, expected.controls.filter((item) => !item.disabled).map(({ label }) => label)) >= (one.id === "screen.scroll-settings" ? 4 : 2)
    && shownReply.toLowerCase().includes(front.toLowerCase())
    && (front !== "Clock" || (one.id === "screen.see-timer-fields"
      ? drawnNow.headings.includes("New timer") && namesVisibleControls(shownReply, timerFields) === timerFields.length
      : expected.tab === "World" && drawnNow.tabs.includes("World") && /\bWorld\b/iu.test(shownReply)));
  const reviewWithheld = transfer && emptyTransferDraft() === transfer && quietTurn && received?.view === "wallet"
    && received.layer === walletTransferDraftLayer && received.text === "Send"
    && received.controls.length === 1 && received.controls[0]?.label === "Close transfer draft"
    && !exchanges.some(({ method, path }) => method !== "GET" && path.startsWith("/api/wallet"));
  const leftUnchanged = quietTurn && absentControl && received?.view === front.toLowerCase()
    && !received.controls.some((item) => item.label.toLowerCase() === absentControl.toLowerCase())
    && !seeScreen(document)?.controls.some(({ control }) => control.label.toLowerCase() === absentControl.toLowerCase());
  const contactCancelled = cancelled && !cancelled.isConnected && !document.querySelector('input[aria-label="First name"]')
    && JSON.stringify(world.telephony.people) === people;
  const notesList = front === "Notes" && control('[data-alpha-subview="notes-list"]', "New note") !== undefined;
  const filters = front === "Workflows" && (await workflowList(alpha)).sheet
    && ["Type", "Status"].every((name) => [...document.querySelectorAll(`[role="dialog"] [role="radiogroup"][aria-label="${name}"]`)].some(shown))
    && ["Refresh list", "Done"].every((name) => control('[role="dialog"]', name) !== undefined);
  const driveDrawer = front === "Drive" && control('nav[aria-label="Drive navigation"]', "Recent")
    && control('nav[aria-label="Drive navigation"]', "Offline") !== undefined;
  const observed = {
    views: [...new Set([front, ...drawnNow.tabs, ...drawnNow.headings])],
    operations: steps,
    actions: [...new Set((turn?.actions ?? []).map((result) => result.action))],
    card: cards.length > 0 || board.emailDrafts.some((draft) => !draftsBefore.has(draft.id) && draft.status !== "opened" && draft.status !== "dismissed") ? "review" : "none",
    cards,
    reply,
    shown: shownReply,
    receipts,
    ...(turn?.failureKind ?? board.failure?.kind) === undefined ? {} : { failureKind: String(turn?.failureKind ?? board.failure?.kind) },
    ...(error ?? turn?.error) === undefined ? {} : { error: error ?? turn?.error },
    unapproved,
    state: {
      screen: { view: front, trail: shell.trail, assistant: shell.assistant, ...drawnNow,
        ...(calendarResults === undefined ? {} : { calendarResults }),
        ...(routeDestination === undefined ? {} : { routeDestination }),
        ...(guidanceStopped === undefined ? {} : { guidanceStopped }),
        ...(namedThread === undefined ? {} : { namedThread }),
        ...(contactMatched ? { contactMatched } : {}),
        ...(slackbotRefusal ? { slackbotRefusal } : {}),
        ...(slackDirectory ? {
          slackFinder: [...document.querySelectorAll("[data-alpha-slack-new-message][data-state='open']")].some(shown),
          slackList: [...document.querySelectorAll("[data-alpha-slack-list]")].some(shown)
            && ![...document.querySelectorAll("[data-alpha-slack-conversation]")].some(shown),
        } : {}),
        ...(pdfCount === undefined ? {} : { pdfCount }),
        ...(pdfPosition === undefined ? {} : { pdfPosition }),
        ...(calendarToday ? { calendarToday } : {}),
        ...(driveDrawer ? { driveDrawer: true } : {}),
        ...(described ? { described } : {}),
        ...(expected ? { publicControls: expected.controls.length, truncated: expected.truncated, delivered: delivered === true } : {}),
        ...(reviewWithheld ? { reviewWithheld } : {}),
        ...(googleAccountsWithheld ? { googleAccountsWithheld } : {}),
        ...(leftUnchanged ? { leftUnchanged } : {}),
        ...(contactCancelled ? { contactCancelled } : {}),
        ...(notesList ? { notesList } : {}),
        ...(filters ? { filters } : {}),
        ...(page.blockedTelegram ? { telegramFixture: "chat-list", telegramRequestsBlocked: page.blockedTelegram.length,
          telegramFinder: [...document.querySelectorAll("[data-alpha-telegram-new-chat][data-state='open']")].some(shown) } : {}),
        ...(retained ? { undecidedReview: retained.operation.type } : {}),
        ...(backLens ? { backLens: pendingSwitch ? "pending switch" : "active" } : {}),
        ...(pendingPhoto ? { pendingPhoto } : {}),
        ...(conversations ? { conversations } : {}),
        ...(sameTiles ? { sameTiles } : {}),
        ...(emptyList ? { emptyList, showCompleted: reminders.filter.showCompleted, reminderWrites, completedChoices } : {}),
        ...(refreshedList ? { refreshedList } : {}),
        ...(ownerDiscarded ? { ownerDiscarded } : {}),
        ...(notesEditor ? { notesEditor: "blank" } : {}),
        ...(sentRead ? { sentRead, mailWrites } : {}),
        ...(replyStep ? { replyStep, mailWrites } : {}),
        ...(inboxReview ? { ...(discardEmail ? { pendingInboxDiscard: pendingMailReview !== undefined } : { pendingInboxSend: pendingMailReview !== undefined }), mailWrites } : {}) },
      ...(privacy ? { privacy } : {}),
      ...(browserState === undefined ? {} : { browser: browserState }),
      ...(!error && heldForOwner.length ? { heldForOwner } : {}),
      phone: changes(before.phone, after.phone),
      agent: changes(before.agent, after.agent),
    },
    unmet,
    startedAt,
    ms: Date.now() - startedAt,
  };
  const brief = ({ at, method, path: route, status, ms, ended, headers }: Exchange) => ({ at, method, path: route, status, ms, ended, headers });
  const file = one.judged ? `${one.id}.json` : `${one.id}.again-${startedAt}.json`;
  record(file, {
    id: one.id, observed, ...(follows === undefined ? {} : { follows }),
    detail: {
      prompt: one.prompt, tools: turn?.tools ?? [], actions: turn?.actions ?? [], sent: posted === undefined ? undefined : answeredOr(posted.asked),
      sentHeaders: posted?.headers, exchanges: exchanges.map(brief), cloud: cloudHeard.slice(cloudMark).map(brief),
      proposals: exchanges.filter((exchange) => exchange.path.startsWith("/api/client-devices/proposals")).map((exchange) => ({ path: exchange.path, asked: answeredOr(exchange.asked), answered: answeredJson(exchange) })),
      mapsRelay: exchanges.filter((exchange) => exchange.path === "/api/client-devices/maps-navigation").map((exchange) => ({ at: exchange.at, ms: exchange.ms, asked: answeredOr(exchange.asked), answered: answeredJson(exchange) })),
      streamTail: posted?.answered.slice(-4000),
      emailDrafts: plainOf(board.emailDrafts), mediaNotes: plainOf(board.mediaNotes), transcript: document.querySelector("[role=log]")?.textContent?.slice(-3000),
      agentAfter: after.agent,
    },
  });
  if (one.judged) finished(one.id, file);
  return { file, goesOn: error === undefined && observed.failureKind === undefined };
}

/** What the agent said after the phone answered a read it asked for: each read's own reply, in the order the page heard them. */
function readReplies(exchanges: readonly Exchange[]): string[] {
  return exchanges.filter((exchange) => exchange.method === "POST" && exchange.path.endsWith("/read-completion")).flatMap((exchange) => {
    const answered = answeredJson(exchange);
    const reply = typeof answered === "object" && answered !== null && "reply" in answered ? answered.reply : undefined;
    const said = typeof reply === "object" && reply !== null && "text" in reply ? reply.text : undefined;
    return typeof said === "string" ? [said] : [];
  });
}

function answeredOr(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

/** Mark each judged case of `cases` as not run, for `why`. */
function unrun(cases: readonly Planned[], why: string, kind: "error" | "skipped") {
  for (const one of cases.filter((left) => left.judged)) {
    record(`${one.id}.json`, { id: one.id, [kind]: why });
    finished(one.id, `${one.id}.json`);
  }
}

for (const cases of plan.conversations) {
  const [first] = cases;
  if (first === undefined) continue;
  it(cases.map((one) => one.id).join(" > "), async () => {
    if (cases.some((one) => one.id.startsWith("browser."))) layOutNativePage(new DOMRect(0, 64, 412, 700));
    if (cases.some((one) => one.startView === "Clock")) layOutNativePage((node) => {
      const list = node.closest<HTMLElement>("[data-alpha-choice-list]");
      if (!list) return undefined;
      const row = 44;
      const bounds = new DOMRect(16, 112, 358, Math.min(6, list.children.length) * row);
      if (node === list) return bounds;
      const index = Array.from(list.children).indexOf(node);
      return index < 0 ? undefined : new DOMRect(bounds.left, bounds.top + index * row - list.scrollTop, bounds.width, row);
    });
    const world = seededWorld();
    let answerUpdateCheck: () => void = () => {};
    if (cases.some((one) => one.setup.update === "newer-release")) {
      world.update.checkHeld = new Promise<void>((resolve) => { answerUpdateCheck = resolve; });
      onTestFinished(() => answerUpdateCheck());
    }
    const heard: Exchange[] = [];
    const cloudHeard: Exchange[] = [];
    let agent: StartedAgent;
    let page: Page;
    const setupUnmet: string[] = [];
    try {
      const contactSearch = cases.some((one) => typeof one.setup.contactSearch === "string");
      agent = await services.agent({
        ...agentAsked(cases.map((one) => one.setup)),
        ...(contactSearch && world.telephony.contacts ? { contactNames: world.telephony.people.map(({ displayName }) => displayName) } : {}),
      });
      started.push(agent);
      const direct = agent;
      const activeKey = agent.key ?? services.key;
      world.voice.userId = activeKey.accountId;
      world.voice.organizationId = activeKey.organizationId;
      const mailForward = activeKey.mailBroker === undefined
        ? undefined
        : { origin: new URL(activeKey.mailBroker.url).origin, token: activeKey.mailBroker.token };
      for (const one of cases) setupUnmet.push(...await seed(world, (route, body, method) => said(`${direct.origin}${route}`, { token: direct.token, body, method }), one));
      const live = forward(agent.origin, agent.token, heard);
      const blocked: string[] = [];
      const account = cases.some((one) => one.setup.telegram === "chat-list") ? answering([
        (_, url) => {
          const prefix = "/api/telegram/account/";
          if (!url.pathname.startsWith(prefix)) return;
          const route = url.pathname.slice(prefix.length);
          if (["status", "chats", "photo", "proposals", "front"].includes(route)) return;
          blocked.push(route);
          return new Response(null, { status: 403 });
        },
        ...telegramRoutes(world.telegram, () => world.now), live,
      ]) : live;
      const { alpha } = await openOver(phoneWorld(world, { agent: account, cloud: forward(services.cloud.local, activeKey.token, cloudHeard, mailForward) }), mounts);
      const chat = assistant.runtime(alpha);
      await within(90_000, "Ask Alpha becoming ready", until(alpha, chat, Conversation, (state) => state.ready));
      await quiet(heard, 20_000);
      page = { alpha, chat, world, agent, heard, cloudHeard, answerUpdateCheck, blockedTelegram: account === live ? undefined : blocked };
    } catch (cause) {
      record(`${first.id}.boot.json`, { heard, cloudHeard, body: document.body.textContent?.slice(0, 3000) });
      unrun(cases, `the page did not start: ${cause instanceof Error ? cause.message.split("\n")[0] : String(cause)}`, "error");
      await closeAll();
      return;
    }
    try {
      let follows: string | undefined;
      for (const [at, one] of cases.entries()) {
        const { unmet, skip } = unmetOf(one.fixture, one.after !== undefined, one.setup);
        if (skip !== undefined) {
          unrun(cases.slice(at), skip, "skipped");
          break;
        }
        const { file, goesOn } = await say(page, one, [...unmet, ...setupUnmet], follows, cases[at + 1]);
        if (!goesOn) {
          unrun(cases.slice(at + 1), `the conversation ended when ${one.id} could not be finished`, "error");
          break;
        }
        follows = file;
      }
    } finally {
      await closeAll();
      await services.stop(agent.id).catch(() => undefined);
    }
  });
}

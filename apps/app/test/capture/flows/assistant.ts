import fs from "node:fs";
import path from "node:path";
import { systemNoticeText } from "@elizaos/core";
import type { Locator, Page } from "playwright";
import { untoldStep } from "../../fakes/ask.ts";
import { agentRequest } from "../../fakes/calendar.ts";
import { prepared } from "../../fakes/notes.ts";
import type { Scene } from "../../fakes/scene.ts";
import { alsoPending, textReview } from "../../fakes/text-review.ts";
import type { AreaFlows, Capture, Json, PhoneWorld } from "../flow.ts";
import { awayAndBack } from "../steps.ts";

/** The first visible control of `role` named `name`. */
export const control = (page: Page, name: string | RegExp, role: "button" | "textbox" | "menuitem" | "switch" | "tab" | "link" | "searchbox" = "button"): Locator =>
  page.getByRole(role, { name, exact: typeof name === "string" }).filter({ visible: true }).last();

/** The composer Ask Alpha shows now: the bar's field, the sheet's, or the full screen's. */
export const field = (page: Page) => control(page, "Message Alpha", "textbox");

/** `text` written in the composer, as the owner types it. */
export async function write(page: Page, text: string) {
  await field(page).click();
  await field(page).fill(text);
}

/** `text` written and sent. */
export async function send(page: Page, text: string) {
  await write(page, text);
  await control(page, "Send").click();
}

/** Until `text` shows. */
export const shows = (page: Page, text: string | RegExp, timeout = 20_000) => page.getByText(text).filter({ visible: true }).first().waitFor({ timeout });

/** Ask Alpha raised from the bar to its sheet by a tap of Alpha's mark. */
export async function openChat(page: Page) {
  await control(page, "Open conversation").click();
  await field(page).waitFor();
}

/** A deferred answer the fake agent waits on, released by the flow. */
export function gate() {
  let release = () => undefined as void;
  const held = new Promise<void>((resolve) => { release = resolve; });
  return { held, release };
}

/** Every turn the fake agent is holding, let go. */
export function releaseTurns(world: Scene) {
  for (const release of [...world.ask.turns.values()]) release();
}

/** A message's own actions opened by a tap on its words. */
export async function actionsOf(page: Page, text: string) {
  await page.locator("[role=log] article").getByText(text, { exact: true }).last().click();
}

async function forkMessage(capture: Capture, words: string, showActions = false) {
  const { page } = capture;
  await actionsOf(page, words);
  const more = control(page, "More message actions", "menuitem");
  await more.waitFor();
  if (showActions) await capture.shot("my message's actions include More message actions");
  await more.click();
  const fork = control(page, "New chat from here", "menuitem");
  await fork.waitFor();
  if (showActions) await capture.shot("More message actions offers New chat from here");
  await fork.click();
}

/** The app named `view` opened from its tile on Home, whatever its badge adds to the tile's name. */
export async function tile(page: Page, view: string) {
  await page.locator(`[data-alpha-home-layer]:not([inert]) [data-home-tile='view:${view}']`).first().click();
}

/** Settings at About, then Agent activity with its conversations listed. */
export async function agentActivity(capture: Capture) {
  const { page } = capture;
  await capture.press("home");
  await capture.open("Settings");
  await control(page, "About").click();
  await control(page, /Agent activity/).click();
  await control(page, /^Load(ing)? conversations$/).click();
}

export async function sendLost(capture: Capture) {
  await capture.onPhone((phone) => {
    phone.telephony.hold = Promise.reject(Object.assign(new Error("The answer was lost"), { code: "reply-lost" }));
    phone.telephony.hold.catch(() => undefined);
  });
  await control(capture.page, "Send this text").click();
}

const place = (name: string, latitude: number, longitude: number, formattedAddress: string) =>
  ({ name, latitude, longitude, provider: "osm", providerPlaceId: `osm-${name}`, formattedAddress, categories: ["cafe"] });
const card = (body: unknown) => `[MAPSCARD]\n${JSON.stringify(body)}\n[/MAPSCARD]`;
const blueBottle = place("Blue Bottle Coffee", 37.776, -122.423, "315 Linden St, San Francisco, CA 94102");
const ritual = place("Ritual Coffee Roasters", 37.756, -122.421, "1026 Valencia St, San Francisco, CA 94110");
const sightglass = place("Sightglass Coffee", 37.777, -122.408, "270 7th St, San Francisco, CA 94103");
const attribution = "© OpenStreetMap contributors";

const longReply = [
  "Here is the plan for Saturday, written out in full so nothing gets lost:",
  "",
  "1. **Morning** — coffee at Blue Bottle at 9:00, then the farmers market at the Ferry Building until about 11:30.",
  "2. *Lunch* — Tartine Manufactory; the wait is usually 20–30 minutes on weekends, so put your name down early.",
  "3. Afternoon — a walk through Golden Gate Park: the Japanese Tea Garden, the de Young, and the Conservatory of Flowers.",
  "4. Dinner at 7:30 PM — Nopa has a table for two; they hold it for fifteen minutes.",
  "",
  "> Tip: the 5 Fulton bus runs every 8 minutes from Market Street.",
  "",
  "---",
  "",
  "Details: https://www.sfrecpark.org/770/Golden-Gate-Park and <b>bring a jacket</b>, it gets windy after 4.",
  "",
  "```",
  "09:00  Blue Bottle",
  "11:30  Ferry Building",
  "[MAPSCARD]",
  "```",
  "",
  "Averyveryveryveryveryveryverylongwordwithoutanyspacesthatmightoverflowthebubbleonasmallphonescreen.",
].join("\n");

const longAsk = "Can you plan my whole Saturday in San Francisco? I want coffee somewhere good in the morning, something outdoors, a long lunch, maybe a museum if it rains, and dinner somewhere we have not been before. My sister is visiting and she does not like crowds, so please avoid anything that will be packed, and keep the walking reasonable because she twisted her ankle last month.";

/** The Maps selection a turn's context named: its kind, handle and revision, wherever the context carries it. */
function mapsSelection(value: unknown): { kind: string; id: string; revision: string } | undefined {
  if (typeof value === "string") return value.startsWith("{") ? mapsSelection(JSON.parse(value)) : undefined;
  if (typeof value !== "object" || value === null) return undefined;
  const { kind, id, revision } = value as Record<string, unknown>;
  if (typeof kind === "string" && typeof id === "string" && id.startsWith("maps_") && typeof revision === "string") return { kind, id, revision };
  for (const inner of Object.values(value)) {
    const found = mapsSelection(inner);
    if (found !== undefined) return found;
  }
  return undefined;
}

/** Alpha restarted: the page reloaded, and Home pressed wherever Alpha reopens. */
async function restarted(capture: Capture) {
  const { page } = capture;
  await page.reload();
  await page.locator("[data-alpha-home-layer]:not([inert]), [data-alpha-view]:not([inert])").filter({ visible: true }).first().waitFor({ timeout: 60_000 });
  await capture.press("home");
  await page.locator("[data-alpha-home-layer]:not([inert])").waitFor();
}

/** Back in a browser, which has no Back button: a swipe in from the left edge. */
async function edgeBack(page: Page) {
  const session = await page.context().newCDPSession(page);
  await session.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: [{ x: 4, y: 400 }] });
  for (const x of [30, 70, 120]) await session.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: [{ x, y: 400 }] });
  await session.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
  await session.detach();
  await page.waitForTimeout(600);
}

/** Home in a browser: Back from the edge until Home is in front. */
async function browserHome(page: Page) {
  const home = page.locator("[data-alpha-home-layer]:not([inert])");
  for (let step = 0; step < 5 && (await home.count()) === 0; step += 1) await edgeBack(page);
  await home.first().waitFor();
}

/** Notes' Design sync recording asked about in Ask Alpha, and the reply's summary opened for review. */
async function summaryToReview(capture: Capture) {
  const { page, world } = capture;
  await askAboutTranscript(capture, 1000);
  world.ask.nextReplyChunks = ["Lock screen first: notifications stay as icons until unlock, and voice answers stay vague while locked."];
  await control(page, "Send").click();
  await control(page, /^Review summary note/).click();
  await page.waitForTimeout(1000);
}

/** Where a message is posted as a stream, and where it is posted again whole once its stream dropped. */
const streamOf = /\/agent\/api\/conversations\/[^/]+\/messages\/stream$/;
const wholeOf = /\/agent\/api\/conversations\/[^/]+\/messages$/;

/** The agent's connection lost for `body` of the next turn: its stream ends there, and the message posted again gets no answer. */
async function dropped(page: Page, frames: readonly Record<string, unknown>[] | undefined) {
  await page.route(wholeOf, (route) => route.request().method() === "POST" ? route.abort("connectionreset") : route.fallback());
  await page.route(streamOf, (route) => frames === undefined ? route.abort("connectionreset") : route.fulfill({
    headers: { "content-type": "text/event-stream" },
    body: frames.map((one) => `data: ${JSON.stringify(one)}\n\n`).join(""),
  }), { times: 1 });
  return () => page.unroute(wholeOf);
}

/** What a turn carried to the agent: its words, its files and its context. */
interface Carried {
  readonly text: string;
  readonly images?: readonly { readonly name: string; readonly mimeType: string; readonly data: string }[];
  readonly metadata?: Readonly<Record<string, unknown>>;
}

/** The next turn answered from what it carried, so the reply shows what the phone sent with the words. */
async function answersFrom({ page, world }: Capture, reply: (carried: Carried) => string) {
  await page.route(streamOf, (route) => {
    world.ask.nextReplyChunks = [reply(route.request().postDataJSON() as Carried)];
    return route.fallback();
  }, { times: 1 });
}

/** The agent's answer about the text file its turn carried, if it carried one. */
const aboutFile = ({ images = [] }: Carried) => {
  const text = images.find(({ mimeType }) => mimeType === "text/plain");
  return text === undefined ? "No file came with your message, so I can't see what is open."
    : `${text.name} came with your message. It reads: “${Buffer.from(text.data, "base64").toString("utf8")}”`;
};

/** Whether the turn being asked shows as Sending. */
const sending = (page: Page) => page.getByRole("status", { name: "Sending" }).filter({ visible: true });

/** Delay a real owner check before dispatch or just after the agent finishes. Owner HTTP replies can already be cached. */
async function holdTurnProof(page: Page, phase: "sending" | "receipt") {
  const held = await page.evaluateHandle((when) => {
    const native = (globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } }).Capacitor;
    const ask = native.nativePromise;
    const waiting: (() => void)[] = [];
    const proceed = () => { for (const resume of waiting.splice(0)) resume(); };
    native.nativePromise = async (plugin, method, options) => {
      if (plugin === "ElizaAgent" && method === "getStatus") await new Promise<void>((resolve) => { waiting.push(resolve); });
      return ask.call(native, plugin, method, options);
    };
    return {
      ready: () => {
        if (!waiting.length) return false;
        if (when === "receipt" || document.querySelector('[role="status"][aria-label="Sending"]')) return true;
        proceed();
        return false;
      },
      resume: () => { native.nativePromise = ask; proceed(); },
    };
  }, phase);
  return {
    waiting: () => page.waitForFunction((proof) => proof.ready(), held),
    resume: () => held.evaluate((proof) => proof.resume()),
  };
}

/** A later assistant message is not a receipt, even if it immediately follows the owner's question. */
async function checkUnmatched({ page, world }: Capture) {
  const reads = world.ask.pageReads;
  await control(page, "Check for reply").click();
  for (let tries = 0; world.ask.pageReads === reads && tries < 100; tries++) await page.waitForTimeout(100);
  if (world.ask.pageReads === reads) throw new Error("Check for reply did not read the conversation");
  await page.getByRole("img", { name: "Cannot tell yet" }).waitFor();
  await control(page, "Check for reply").waitFor();
  if (await page.getByRole("img", { name: "Finished anyway" }).isVisible()) throw new Error("An unrelated message settled the turn");
}

/** Stop races a completed agent turn. The terminal receipt reaches Alpha, but the first history read lacks the named reply. */
async function checkCompleted(capture: Capture) {
  const { page, world } = capture;
  const done = gate();
  const answer = "The dentist confirmed Tuesday at nine.";
  world.ask.nextReplyChunks = [answer];
  world.ask.holdDoneAfterReady = done.held;
  await send(page, "Check the appointment again");
  await shows(page, answer);
  const proof = await holdTurnProof(page, "receipt");
  done.release();
  await proof.waiting();
  const kept = [...world.ask.kept.values()].find((row) => row.messages.at(-1)?.text === answer);
  const recorded = kept?.messages.pop();
  if (!kept || recorded?.role !== "assistant") throw new Error("The agent did not store the named reply");
  await control(page, "Stop reply").click();
  await page.getByRole("status", { name: "Checking" }).waitFor();
  await proof.resume();
  await page.getByRole("img", { name: "Cannot tell yet" }).waitFor();
  kept.messages.push(recorded);
  const reads = world.ask.pageReads;
  await control(page, "Check for reply").click();
  await page.getByRole("img", { name: "Finished anyway" }).waitFor();
  for (let tries = 0; world.ask.pageReads < reads + 2 && tries < 100; tries++) await page.waitForTimeout(100);
  await shows(page, answer);
  if (world.ask.pageReads < reads + 2) throw new Error("The matched turn was not read back into the conversation");
  await capture.shot("Check for reply found the reply finished anyway, read again into the conversation");
}

/** Alpha hidden behind another app and shown again, as Android tells its page. */
export const away = (page: Page) => awayAndBack(page, 1500);

/** Alpha's page hidden, as when the screen goes off, or shown again, as Android tells its page. */
async function seenAs(page: Page, state: "hidden" | "visible") {
  await page.evaluate((shown) => {
    Object.defineProperty(document, "visibilityState", { configurable: true, get: () => shown });
    document.dispatchEvent(new Event("visibilitychange"));
  }, state);
  await page.waitForTimeout(500);
}

/** The phone's next write of the composer's draft held until `draftLetGo`. */
export async function draftHeld(capture: Capture) {
  await capture.onPhone((phone) => {
    const held = globalThis as unknown as { keepDraft?: () => void };
    const scene = (phone as unknown as { ask: { beforeDraftExchange?: () => Promise<void> } }).ask;
    scene.beforeDraftExchange = () => new Promise((resolve) => { held.keepDraft = () => { scene.beforeDraftExchange = undefined; resolve(); }; });
  });
}

/** The draft write `draftHeld` holds, let through. */
export async function draftLetGo(page: Page) {
  await page.evaluate(() => {
    const { keepDraft } = globalThis as unknown as { keepDraft?: () => void };
    if (keepDraft === undefined) throw new Error("no draft write was held");
    keepDraft();
  });
}

/** The row `name` of the Settings page in front, opened. */
async function settingsRow(page: Page, name: string) {
  await page.locator("section[aria-label='Settings'] [data-settings-page]:not([inert]):not([aria-hidden='true'])").last()
    .getByRole("button", { name: new RegExp(`^${name}`) }).first().click();
  await page.waitForTimeout(900);
}

/** Maya's conversation in Messages with its own Ask Alpha raised: where her question is written, and its Send. */
async function askAboutMaya(capture: Capture) {
  const { page } = capture;
  await tile(page, "Messages");
  await control(page, "Maya Chen").click();
  await page.getByRole("log", { name: "Messages" }).getByRole("button").first().waitFor();
  await control(page, "Open Alpha").click();
  return { subject: page.getByRole("textbox", { name: "Ask Alpha" }), asks: page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }) };
}

async function returnToMaya(page: Page, subject: Locator, asks: Locator) {
  await control(page, "Maya Chen").click();
  await page.getByRole("log", { name: "Messages" }).getByRole("button").first().waitFor();
  const reopen = control(page, "Open Alpha");
  if (await reopen.isVisible()) await reopen.click();
  await asks.waitFor();
  if (await subject.inputValue() !== "What did Maya ask me?") throw new Error("Maya's unsent question was not kept with her conversation");
}

/** The phone's draft slots kept through a restart, as Android keeps them. */
const keptDrafts = (world: PhoneWorld) => {
  const key = "capture-drafts";
  const drafts = world.ask.drafts;
  for (const [slot, raw] of JSON.parse(sessionStorage.getItem(key) ?? "[]") as [string, string][]) drafts.set(slot, raw);
  const save = () => { sessionStorage.setItem(key, JSON.stringify([...drafts])); };
  const set = drafts.set.bind(drafts);
  const remove = drafts.delete.bind(drafts);
  Object.assign(drafts, {
    set: (slot: string, raw: string) => { set(slot, raw); save(); return drafts; },
    delete: (slot: string) => { const had = remove(slot); save(); return had; },
  });
};

/** Alpha restarted to Home, the first launch's walkthrough passed again where it shows. */
async function restartedHome(capture: Capture) {
  await capture.page.reload();
  await capture.home();
  await capture.page.waitForTimeout(1500);
}

/** A finger down at `from`, held `hold` ms, then along `points`; lifted unless the flow still holds it. */
async function finger(page: Page, from: readonly [number, number], hold: number, points: readonly (readonly [number, number])[], during?: () => Promise<void>) {
  const session = await page.context().newCDPSession(page);
  await session.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: [{ x: from[0], y: from[1] }] });
  await page.waitForTimeout(hold);
  if (points.length === 0) await during?.();
  for (const [x, y] of points) {
    await session.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: [{ x, y }] });
    await page.waitForTimeout(60);
  }
  if (points.length > 0) await during?.();
  await session.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
  await session.detach();
}

/** Where the words `text` of a message stand on the screen, a little in from their start and from their end. */
async function wordsAt(page: Page, text: string): Promise<{ readonly start: readonly [number, number]; readonly end: readonly [number, number] }> {
  const box = await page.locator("[role=log] [data-alpha-message-text]").getByText(text, { exact: true }).last().boundingBox();
  if (box === null) throw new Error(`no message reads ${text}`);
  const y = box.y + box.height / 2;
  return { start: [box.x + 30, y], end: [box.x + box.width - 24, y] };
}

const picture = (name: string) => `data:image/webp;base64,${fs.readFileSync(path.resolve(import.meta.dirname, "../../fakes/img", name)).toString("base64")}`;

/** The phone's library given real pictures, as `argument` carries them. */
export function pictured(world: PhoneWorld, argument: Json) {
  const images = argument as string[];
  const named = ["Harbour at dusk", "Keys on the desk", "Nopa dinner", "Park picnic", "Lease page one", "Whiteboard", "Ana at the park", "Boarding pass"];
  const names = [...named, ...Array.from({ length: 22 }, (_, at) => `Holiday ${String(at + 1)}`)];
  world.photos.rows.splice(0, world.photos.rows.length, ...names.map((name, at) => ({
    id: `m:external_primary:i:${String(40 - at)}`, name: `${name}.webp`, owned: false, kind: "image" as const, image: images[at % images.length] ?? "",
    date: Date.now() - at * 60_000, width: 1200, height: 800, size: 240_000, revision: `rev-image-${String(40 - at)}`, mutationRevision: `rev-image-${String(40 - at)}`,
  })));
  world.photos.changed();
}
export const pictures = [picture("news.webp"), picture("enclave.webp"), picture("nopa.webp")];

/** Close the owner's private picker and verify that the composer returns without adding a file. */
async function cancelPicker(capture: Capture) {
  const { page } = capture;
  const close = control(page, "Close attachments");
  await close.click();
  await close.waitFor({ state: "detached" });
  await field(page).waitFor();
  if (await control(page, /^Remove /).isVisible()) throw new Error("Cancelling the picker attached a file");
  await capture.shot("the private picker closed and the composer is back");
}

/** The attachment picker opened from Ask Alpha's Chat actions. */
async function openPicker({ page }: Capture) {
  await control(page, "Chat actions").click();
  await control(page, "Attach media", "menuitem").click();
  const picker = page.getByRole("dialog").filter({ hasText: "Attach" });
  await picker.waitFor();
  await page.waitForTimeout(1500);
  return picker;
}

/** The text file in Documents chosen in the picker and attached to the draft. */
async function attachNotes(capture: Capture) {
  const { page } = capture;
  await openPicker(capture);
  await control(page, "Files").click();
  await page.waitForTimeout(1200);
  await control(page, "Internal storage").click({ timeout: 3000 }).catch(() => undefined);
  await control(page, "Documents").click();
  await page.waitForTimeout(800);
  await control(page, "brief.txt").click();
  await control(page, "Attach selected files").click();
  await control(page, "Close attachments").waitFor({ state: "detached" });
  await page.waitForTimeout(800);
}

/** The agent's proposal for this phone, `others` beside it, which the resident lists for review. */
function proposedTo(world: Scene, id: string, operation: Parameters<typeof textReview>[2]) {
  const review = textReview(world.notes.owner, id, operation);
  review.proposal.expiresAt = new Date(Date.now() + 3_600_000).toISOString();
  world.telephony.textReview = review;
  return review;
}

/** The storage the phone lets Alpha's page fill used up, as when the phone is full: every further write to it is refused. */
async function storageFull(page: Page) {
  const device = await page.context().newCDPSession(page);
  const origin = new URL(page.url()).origin;
  await device.send("Storage.overrideQuotaForOrigin", { origin, quotaSize: 1 });
}

/** The photos or the files of the attachment picker searched for `words`. */
async function pickerSearch(page: Page, tab: "photos" | "files", words: string) {
  await control(page, `Search ${tab}`, "searchbox").fill(words);
  await page.waitForTimeout(1500);
}

/** The text file brief.txt of Documents, kept on the phone. */
const withBrief = (world: PhoneWorld) => {
  const brief = "Bring the tripod and two batteries.";
  world.files.stored.push({ volume: "primary", path: "Documents/brief.txt", directory: false, mimeType: "text/plain", size: brief.length, modified: world.files.now });
  world.files.texts["Documents/brief.txt"] = brief;
};

/** brief.txt opened in Files and handed to Ask Alpha from its actions. */
async function handBrief(capture: Capture) {
  const { page } = capture;
  await capture.press("home");
  await capture.open("Files");
  await page.waitForTimeout(800);
  const preview = page.getByRole("dialog", { name: "Preview" });
  if (!(await preview.isVisible())) {
    const listed = (name: string) => page.getByLabel("Listed").getByRole("button", { name, exact: true }).first();
    await page.getByRole("button", { name: "Internal storage", exact: true }).first().click();
    await listed("Documents").click();
    await listed("brief.txt").click();
    await preview.waitFor();
  }
  await page.waitForTimeout(1000);
  await control(page, "File actions").click();
  await control(page, "Ask Alpha", "menuitem").click();
  await page.waitForTimeout(1500);
}

/** Four photos attached to the draft, the most a message takes. */
export async function fourWaiting(capture: Capture) {
  const { page } = capture;
  await openPicker(capture);
  for (const name of ["Harbour at dusk.webp", "Keys on the desk.webp", "Nopa dinner.webp", "Park picnic.webp"]) await control(page, name).click();
  await control(page, "Attach selected files").click();
  await control(page, "Close attachments").waitFor({ state: "detached" });
  await page.waitForTimeout(800);
}

/** The conversation `id` of this world, its messages as the agent stored them, opened from Agent activity at its end. */
async function storedConversation(capture: Capture, title: string) {
  const { page } = capture;
  await agentActivity(capture);
  await control(page, `Restore conversation: ${title}`).click();
  await page.waitForTimeout(2500);
  const expand = control(page, "Expand chat");
  if (await expand.isVisible()) await expand.click();
  await page.waitForTimeout(800);
}

/** All the reply says of a step kept for review: eliza's own copy (agent-host `device-actions/proposal/action.vibe`), with no prose of the model's. */
const reviewed = "Review this request on your phone before it can run.";

/** In Ask Alpha at full screen, the agent proposes `id` for review. */
async function proposes({ page, world }: Capture, asked: string, id: string) {
  const replies = page.locator("[role=log] article").getByText(reviewed, { exact: true });
  const earlier = await replies.count();
  world.ask.nextReplyChunks = [reviewed];
  world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
  await send(page, asked);
  await replies.nth(earlier).waitFor();
  await page.waitForTimeout(1500);
}

const lateText = { type: "sms_send", recipients: ["+14155550100"], body: "Running ten minutes late, save me a seat!", subscriptionId: 1 } as const;

async function askAboutTranscript(capture: Capture, settle = 1200) {
  const { page } = capture;
  await capture.open("Notes");
  await control(page, "Open Design sync").click();
  await page.waitForTimeout(1500);
  await control(page, "Ask Alpha about this transcript").click();
  await page.waitForTimeout(settle);
}

async function previewBrief(capture: Capture, settle: number) {
  const { page } = capture;
  const listed = (name: string) => page.getByLabel("Listed").getByRole("button", { name, exact: true }).first();
  await capture.open("Files");
  await page.getByRole("button", { name: "Internal storage", exact: true }).first().click();
  await listed("Documents").click();
  await listed("brief.txt").click();
  await page.getByRole("dialog", { name: "Preview" }).waitFor();
  await page.waitForTimeout(settle);
}

function seedBigSur(world: Scene) {
  world.ask.kept.set("c1", { roomId: "r1", title: "Weekend in Big Sur", messages: [
    { id: "w1", role: "user", text: "Find us a cabin near Big Sur for the weekend" },
    { id: "w2", role: "assistant", text: "Two cabins are free: Deetjen's and Glen Oaks." },
  ] });
}

const photosDenied = (world: PhoneWorld) => {
  world.photos.access = { scope: "denied", images: "denied", videos: "denied" };
};

const selectedPhotos = (world: PhoneWorld) => {
  world.photos.access = { scope: "selected", images: "selected", videos: "denied" };
};

const fullPhotos = (world: PhoneWorld) => {
  world.photos.access = { scope: "full", images: "full", videos: "denied" };
};

const seedFiles = (capture: Capture, files: readonly { path: string; mimeType: string; size: number; modified: number }[]) =>
  capture.onPhone((world, entries) => {
    for (const file of entries as { path: string; mimeType: string; size: number; modified: number }[]) {
      world.files.stored.push({ volume: "primary", directory: false, ...file });
    }
  }, files);

async function restoreConversation(capture: Capture, title: string) {
  await agentActivity(capture);
  await control(capture.page, `Restore conversation: ${title}`).click();
  await capture.page.waitForTimeout(1500);
}

const sendingDraft = (world: PhoneWorld) => {
  world.ask.drafts.set(JSON.stringify([world.notes.ownerIdentity, world.notes.owner, null, null]), JSON.stringify({ revision: 1, text: "Book the table at Nopa for eight", sending: true }));
};

/** A draft card appears in the conversation after Alpha's one, five and thirty second retries. */
async function draftCard(page: Page, title: string) {
  await page.getByRole("log").getByText(title, { exact: true }).waitFor({ timeout: 60_000 });
}

/** Wait for both the phone's own slot and the visible editor. Sending marks must be settled. */
async function savedDraft(page: Page, text: string, conversation: string | null = null, room: string | null = null) {
  await page.waitForFunction((expected) => {
    const { world } = (globalThis as unknown as { alphaCapture: { world: PhoneWorld } }).alphaCapture;
    const slot = JSON.stringify([world.notes.ownerIdentity, world.notes.owner, expected.conversation, expected.room]);
    const row = JSON.parse(world.ask.drafts.get(slot) ?? "{}") as { text?: string; sending?: boolean };
    const fields = document.querySelectorAll<HTMLTextAreaElement>('textarea[aria-label="Message Alpha"]');
    return row.text === expected.text && row.sending === false && Array.from(fields).some((input) => input.value === expected.text && input.getClientRects().length > 0);
  }, { text, conversation, room });
  if (await field(page).inputValue() !== text) throw new Error("The visible editor differs from the saved draft");
}

/** Restart mid-send with the real slot mark and send key, either side of the agent's durable write. */
async function interruptedDraft(capture: Capture, text: string, hold: "unheard" | "unanswered") {
  const { page, world } = capture;
  const posts = hold === "unheard" ? world.ask.unheard : world.ask.said;
  world.ask.holdPosts = hold;
  try {
    await write(page, text);
    await savedDraft(page, text, "c1", "r1");
    await control(page, "Send").click();
    for (let poll = 0; poll < 200 && !posts.includes(text); poll++) await page.waitForTimeout(100);
    if (!posts.includes(text)) throw new Error("The agent never reached the interrupted send");
    await capture.onPhone((phone, words) => {
      const slot = JSON.stringify([phone.notes.ownerIdentity, phone.notes.owner, "c1", "r1"]);
      const row = JSON.parse(phone.ask.drafts.get(slot) ?? "{}") as { text?: string; sending?: boolean };
      if (!row.sending || row.text !== words) throw new Error("The interrupted message was not marked in its conversation");
    }, text);
    await capture.shot(hold === "unheard" ? "Interrupted before storage" : "Recorded before the reply reached the phone");
  } finally {
    delete world.ask.holdPosts;
  }
  if (hold === "unanswered") await restarted(capture);
  else await page.reload();
}

/** A competing write into the new chat's own slot, leaving every other conversation untouched. */
async function competingDraft(capture: Capture, revision: number, text: string) {
  await capture.onPhone((phone, saved) => {
    delete phone.ask.beforeDraftExchange;
    const slot = JSON.stringify([phone.notes.ownerIdentity, phone.notes.owner, null, null]);
    if (!phone.ask.drafts.has(slot)) throw new Error("No current draft to compete with");
    phone.ask.drafts.set(slot, JSON.stringify(saved));
  }, { revision, text, sending: false });
}

async function openMailAskAlpha(page: Page) {
  const direct = page.getByRole("toolbar", { name: "Message" }).getByRole("button", { name: "Ask Alpha" });
  if ((await direct.count()) > 0) await direct.click();
  else {
    await control(page, "More actions").click();
    await page.getByRole("menuitem", { name: "Ask Alpha", exact: true }).click();
  }
}

async function attachDinnerMail(page: Page) {
  await tile(page, "Inbox");
  await page.getByRole("button").filter({ hasText: "Dinner Friday?" }).first().click();
  await page.waitForTimeout(1500);
  await openMailAskAlpha(page);
  await page.getByRole("dialog").or(page.getByRole("alertdialog")).last().getByRole("button", { name: "Add to chat", exact: true }).click();
  await page.waitForTimeout(1000);
}

async function askAndMinimize(capture: Capture, words: string, label: string) {
  const { page } = capture;
  await write(page, words);
  await control(page, "Send").click();
  await page.waitForTimeout(3000);
  await capture.shot(label);
  await control(page, "Minimize chat").click();
  await page.waitForTimeout(800);
}

const mapsReadWorld = (world: Scene) => {
  const review = proposedTo(world, "settled-note", { type: "create_note", title: "Lease", body: "Ask Priya about the lease" });
  review.proposal.state = "done";
  review.extraCapabilities.push("maps.selected-read.v1");
};

async function searchMaps(capture: Capture, query: string) {
  const { page } = capture;
  await capture.open("Maps");
  await page.getByRole("region", { name: "Maps" }).waitFor();
  await page.waitForTimeout(1500);
  const search = page.locator('input[aria-label="Search Maps"]');
  await search.click();
  await search.fill(query);
  await search.press("Enter");
}

function proposeMapsRead(world: Scene) {
  world.ask.nextReplyChunks = [reviewed];
  const review = world.telephony.textReview;
  world.ask.nextActions = (metadata) => {
    const target = mapsSelection(metadata);
    if (review !== undefined && target !== undefined) alsoPending(review, "maps-read", { type: "maps_read_selected", target } as unknown as Parameters<typeof alsoPending>[2]);
    return [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: "maps-read", state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
  };
  return review;
}

async function askOffMaps(capture: Capture, wait: number) {
  const { page } = capture;
  await control(page, "Minimize chat").click();
  await capture.press("home");
  await openChat(page);
  await answersFrom(capture, ({ metadata }) => mapsSelection(metadata) === undefined ? "No place came with your message." : "A place came with it.");
  await send(page, "And now?");
  await page.waitForTimeout(wait);
}

async function openWithMessagingTiles(capture: Capture, app: string) {
  const { page } = capture;
  const tiles = JSON.stringify({ version: 1, tiles: ["Inbox", "Calendar", "Browser", "Camera", "Photos", "Maps", "Notes", "Files", "Workflows", "Settings", "Telegram", "Slack"].map((view) => ({ tag: "Own", view })) });
  await page.evaluate((saved) => { localStorage.setItem("alpha.home.tiles", saved); }, tiles);
  await page.reload({ waitUntil: "domcontentloaded" });
  await capture.home();
  await capture.open(app);
}

export const assistant: AreaFlows = {
  area: "assistant",
  flows: [
    {
      id: "inference-disclosure",
      title: "Send and draft a follow-up without a provider caption",
      device: "phone",
      stories: ['spec/app/assistant/context.md, "Story: Know when my words leave the phone"'],
      async run(capture) {
        const { page } = capture;
        const provider = page.getByRole("region", { name: "Ask Alpha", exact: true }).getByText("Alpha Cloud", { exact: true });
        await openChat(page);
        if (await provider.isVisible()) throw new Error("The empty chat shows a provider caption");
        await capture.shot("Empty chat ready for a message");
        await send(page, "Plan my week");
        await shows(page, "You said: Plan my week");
        await field(page).fill("What about Friday?");
        if (await provider.isVisible()) throw new Error("The draft shows a provider caption");
        await capture.shot("Reply and unsent follow-up");
      },
    },
    {
      id: "first-message",
      title: "Ask Alpha from Home: empty chat, typing, sending, the reply",
      stories: [
        'spec/app/assistant/index.md, "Story: Ask Alpha something"',
        'spec/app/assistant/composer.md, "Story: Send what I wrote"',
        'spec/app/assistant/dock.md, "Story: Type without losing the composer"',
        'spec/app/assistant/index.md, "Story: Tell the agent what I am looking at"',
        'spec/agent/index.md, "Story: Run Alpha\'s agent on the phone"',
      ],
      async run(capture) {
        const { page } = capture;
        await capture.shot("Home with Ask Alpha resting on its bar");
        await openChat(page);
        await capture.shot("an empty conversation in the sheet");
        await control(page, "Minimize chat").click();
        await field(page).click();
        await capture.shot("Ask Alpha focused on the Home bar in the browser");
        await field(page).fill("What's on my calendar this afternoon?");
        await capture.shot("a question written on the bar");
        await control(page, "Send").click();
        await shows(page, "You said: What's on my calendar this afternoon?");
        await capture.shot("the sheet opened with the question and Alpha's reply");
        await send(page, "And where is the design review?");
        await shows(page, "You said: And where is the design review?");
        await capture.shot("a second turn in the same conversation");
        await control(page, "Expand chat").click();
        await capture.shot("the conversation at full screen");
      },
    },
    {
      id: "reply-states",
      title: "A reply being written: label, acknowledgment, dots, streaming, broken off",
      stories: [
        'spec/app/assistant/reply.md, "Story: Hear a brief acknowledgment and still get the whole answer"',
        'spec/app/assistant/index.md, "Story: Ask Alpha something"',
      ],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        world.ask.acknowledgment = "Let me check your calendar.";
        world.ask.holdAfterTools = true;
        await send(page, "What's on today?");
        await shows(page, "Let me check your calendar.");
        await capture.shot("the acknowledgment stays the label while Calendar runs");
        releaseTurns(world);
        await shows(page, "You said: What's on today?");
        await capture.shot("the whole answer after the acknowledgment");
        world.ask.acknowledgment = undefined;

        const ready = gate();
        const done = gate();
        world.ask.noStatus = true;
        world.ask.nextReplyChunks = ["I can't open the Camera", " for you."];
        world.ask.nextReplyProvisional = true;
        world.ask.holdReady = ready.held;
        world.ask.holdDoneAfterReady = done.held;
        await send(page, "Open the camera");
        await page.getByRole("status").filter({ hasText: "Sure." }).waitFor();
        if (await page.getByText("I can't open the Camera for you.").isVisible()) throw new Error("The provisional reply became visible");
        await capture.shot("the phone acknowledges the request while the reply can still be taken back");
        ready.release();
        await shows(page, "I can't open the Camera for you.");
        await capture.shot("the settled reply shows while the turn still finishes");
        done.release();
        world.ask.noStatus = false;

        world.ask.stalled = true;
        world.ask.nextReplyChunks = ["Here is the first part of a long answer about your week: Monday is the planning review, Tuesday "];
        await send(page, "Walk me through my week");
        await shows(page, "Here is the first part");
        await capture.shot("a reply streaming in, with Stop reply offered");
        await page.locator("[role=log] [data-alpha-message-id='reply'] [data-alpha-message-text]").click();
        await page.waitForTimeout(600);
        await capture.shot("a tap on a reply still being written opens no actions");
        releaseTurns(world);
        world.ask.stalled = false;
        await page.waitForTimeout(1500);
        await capture.shot("a dropped stream asked again: the stored reply in place of the streamed words");
      },
    },
    {
      id: "stop-reply",
      title: "Stop a reply, and learn how it ended",
      stories: [
        'spec/app/assistant/index.md, "Story: Stop a reply"',
        'spec/app/assistant/context.md, "Story: Be offered only what this phone can do"',
      ],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        world.ask.stalled = true;
        world.ask.noStatus = true;
        world.ask.nextReplyChunks = [];
        await send(page, "Remind me at noon to call the bank");
        await control(page, "Stop reply").click();
        await page.waitForTimeout(1500);
        await capture.shot("stopped after it left and before a word came back: Cannot tell yet, Check for reply");
        world.ask.noStatus = false;

        world.ask.nextReplyChunks = ["I can't open", " the Camera"];
        world.ask.nextReplyProvisional = true;
        await send(page, "Open the camera");
        await control(page, "Stop reply").waitFor();
        await capture.shot("Stop reply while nothing has settled");
        await control(page, "Stop reply").click();
        await page.getByRole("img", { name: "Stopped" }).waitFor();
        await capture.shot("stopped for sure on the agent's word: no bubble is left, a hollow stop mark");

        world.ask.nextReplyChunks = ["I can't open", " the Camera from here, but I can open Photos."];
        world.ask.nextReplyProvisional = true;
        world.ask.nextReplySettled = true;
        await send(page, "Open the camera now");
        await shows(page, "the Camera from here");
        await control(page, "Stop reply").click();
        await page.waitForTimeout(1500);
        await capture.shot("stopped after text settled: the text stays");

        world.ask.nextReplyChunks = ["Let me look for it"];
        await send(page, "Find my passport");
        await shows(page, "Let me look for it");
        for (const kept of world.ask.kept.values()) {
          const at = kept.messages.findIndex((message) => message.text === "Find my passport");
          if (at >= 0) kept.messages.splice(at);
        }
        await control(page, "Stop reply").click();
        await page.getByRole("img", { name: "Not sent" }).waitFor();
        await capture.shot("the agent never recorded the message: a red Not sent mark");

        world.ask.nextReplyChunks = ["Thinking about it"];
        world.ask.afterStop = [{ id: "scheduled-reminder", role: "assistant", text: "Your review starts now." }];
        await send(page, "Take your time");
        await shows(page, "Thinking about it");
        await control(page, "Stop reply").click();
        await page.getByRole("img", { name: "Cannot tell yet" }).waitFor();
        await capture.shot("a stop the read could not settle says to look later");
        await checkUnmatched(capture);
        await capture.shot("Check for reply read again: still cannot tell");
        world.ask.stalled = false;

        world.ask.refusal = { failureKind: "timeout" };
        await send(page, "Book the dentist for Tuesday");
        await shows(page, "Reply timed out");
        await capture.shot("the agent reported a timeout");
        world.ask.refusal = undefined;
        world.ask.nextLost = true;
        const request = "Did Tuesday at nine work?";
        await send(page, request);
        await control(page, "Check for reply").waitFor();
        await capture.shot("a lost connection leaves the result unknown");
        const current = [...world.ask.kept.values()].find((row) => row.messages.at(-1)?.text === request);
        if (!current) throw new Error("The agent never received the question");
        current.messages.push({ id: "scheduled-dentist", role: "assistant", text: "Reminder: confirm the dentist." });
        await checkUnmatched(capture);
        await capture.shot("a later reminder without the receipt cannot settle the lost question");
        await checkCompleted(capture);
        await agentActivity(capture);
        await control(page, "New conversation").click();
        await page.waitForTimeout(1500);
        await capture.shot("another conversation shown: the last turn's mark stays behind with its own");
      },
    },
    {
      id: "stop-withdrawn",
      title: "Stop a message that has not left: taken back, its words in the composer again; and the check under way",
      stories: [
        'spec/app/assistant/index.md, "Story: Stop a reply"',
        'spec/app/assistant/index.md, "Story: Ask Alpha something"',
      ],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        const message = "Remind me at noon to call the bank";
        await write(page, message);
        const proof = await holdTurnProof(page, "sending");
        await control(page, "Send").click();
        await proof.waiting();
        await sending(page).waitFor();
        await control(page, "Stop reply").waitFor();
        if (world.ask.said.length) throw new Error("The message left before the owner check completed");
        await capture.shot("Sending: the message has not left the phone yet, Stop reply offered");
        await control(page, "Chat actions").click();
        await page.waitForTimeout(500);
        if (await control(page, "Attach media", "menuitem").isVisible()) throw new Error("An in-flight message could still be changed");
        await capture.shot("while a message is in hand nothing can be attached: Chat actions without Attach media");
        await page.keyboard.press("Escape");
        await page.waitForTimeout(500);
        await control(page, "Stop reply").click();
        await page.getByRole("status", { name: "Stopping" }).filter({ visible: true }).waitFor();
        await capture.shot("Stopping: the withdrawal waits on the bridge");
        await proof.resume();
        await control(page, "Send").waitFor();
        if (world.ask.said.length || await field(page).inputValue() !== message) throw new Error("The withdrawn turn was not restored safely");
        await capture.shot("taken back: it never left, its bubble gone and its words in the composer again");
        await field(page).fill("");
        world.ask.stalled = true;
        world.ask.nextReplyChunks = ["Let me look at"];
        await send(page, "Find my passport scan");
        await shows(page, "Let me look at");
        world.ask.holdPages = true;
        await control(page, "Stop reply").click();
        await page.getByRole("status", { name: "Checking" }).filter({ visible: true }).waitFor();
        await capture.shot("Checking: the stopped reply is being read once");
        world.ask.holdPages = false;
        for (const release of world.ask.heldPages.splice(0)) release();
        await page.getByRole("img", { name: "Stopped" }).waitFor();
        await capture.shot("the read settled it: stopped for sure");
      },
    },
    {
      id: "stop-history",
      title: "A reply I stopped, read again from history: settled words kept, unsettled ones never shown",
      stories: [
        'spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"',
        'spec/app/assistant/index.md, "Story: Stop a reply"',
      ],
      world(world) {
        world.ask.kept.set("c1", { roomId: "r1", title: "Weekend in Big Sur", messages: [{ id: "w1", role: "assistant", text: "Two cabins are free." }] });
        world.ask.opened = 1;
      },
      async run(capture) {
        const { page, world } = capture;
        const stored = (said: string, id: string, words: string) => {
          for (const kept of world.ask.kept.values()) {
            const at = kept.messages.findIndex((message) => message.text === said);
            if (at >= 0) kept.messages.splice(at + 1, 0, { id, role: "assistant", text: words, failureKind: "aborted", abortCause: "client_left" });
          }
        };
        await agentActivity(capture);
        await control(page, "New conversation").click();
        await page.waitForTimeout(1500);
        await send(page, "Hello there");
        await shows(page, "You said: Hello there");
        world.ask.stalled = true;
        world.ask.nextReplyChunks = ["I can open Photos", " for you."];
        world.ask.nextReplyProvisional = true;
        world.ask.nextReplySettled = true;
        await send(page, "Open my photos");
        await shows(page, "I can open Photos for you.");
        await control(page, "Stop reply").click();
        await page.waitForTimeout(2000);
        stored("Open my photos", "stopped-settled", "I can open Photos for you.");
        world.ask.nextReplyChunks = ["I can't open", " the Camera"];
        world.ask.nextReplyProvisional = true;
        world.ask.nextReplySettled = undefined;
        await send(page, "Open the camera");
        await control(page, "Stop reply").waitFor();
        await page.waitForTimeout(1000);
        await control(page, "Stop reply").click();
        await page.waitForTimeout(2000);
        stored("Open the camera", "stopped-unsettled", "I can't open the Camera");
        await capture.shot("two replies stopped: one after its words settled, one before");
        await agentActivity(capture);
        await control(page, "Restore conversation: Weekend in Big Sur").click();
        await page.waitForTimeout(1500);
        await agentActivity(capture);
        await control(page, "Restore conversation: Ask Alpha").click();
        await shows(page, "Open the camera");
        await page.waitForTimeout(1500);
        await capture.shot("read again: the settled words stay with the notice, the unsettled reply keeps no bubble");
      },
    },
    {
      id: "stop-restart",
      title: "Alpha restarts while a reply is being written: the conversation ends on my message",
      stories: [
        'spec/app/assistant/index.md, "Story: Stop a reply"',
        'spec/app/assistant/index.md, "Story: Ask Alpha something"',
        'spec/app/assistant/composer.md, "Story: Keep what I am writing"',
      ],
      phone: keptDrafts,
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        world.ask.stalled = true;
        world.ask.nextReplyChunks = ["Here is the plan for"];
        await send(page, "Plan Saturday with Ana");
        await shows(page, "Here is the plan for");
        await capture.shot("a reply being written when Alpha restarts");
        await restartedHome(capture);
        await capture.shot("Alpha started again: Home");
        await openChat(page);
        await page.waitForTimeout(2500);
        await capture.shot("after the restart: how the turn is told to have ended");
        const offered = control(page, "Check for reply");
        if (await offered.isVisible()) {
          await offered.click();
          await page.waitForTimeout(2500);
          await capture.shot("Check for reply after the restart: what it says");
        }
        world.ask.stalled = false;
        const question = "Ask Ana what time suits her";
        await interruptedDraft(capture, question, "unheard");
        await draftCard(page, "This may already have been sent");
        await capture.shot("after a restart the interrupted send waits for my decision");
        await control(page, "Put back in the field").click();
        await savedDraft(page, question, "c1", "r1");
        if (world.ask.unheard.length !== 1 || world.ask.said.includes(question)) throw new Error("A restart posted a message again");
        await capture.shot("the message restored for review without sending again");
      },
    },
    {
      id: "send-outcomes",
      title: "How a message left: sending, refused before it left, perhaps arrived, broken off, the agent lost mid-reply",
      stories: ['spec/app/assistant/index.md, "Story: Ask Alpha something"'],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        const held = gate();
        await page.route(streamOf, async (route) => {
          await held.held;
          await route.fallback();
        }, { times: 1 });
        await send(page, "Are you there?");
        await sending(page).waitFor();
        await capture.shot("Sending: nothing heard of the message yet");
        held.release();
        await shows(page, "You said: Are you there?");
        await page.route(streamOf, (route) => route.fulfill({ status: 429, json: { error: "ROOM_BUSY" } }), { times: 1 });
        await send(page, "Book the 7:30 at Nopa");
        await page.waitForTimeout(3000);
        await capture.shot("refused before it left: the bubble gone, the message back in the composer");
        await field(page).fill("");
        let restored = await dropped(page, undefined);
        await send(page, "Remind me to water the plants");
        await page.getByRole("img", { name: "May not have arrived" }).waitFor();
        await capture.shot("no word came back: it may or may not have arrived, Check for reply offered");
        await restored();
        await control(page, "Check for reply").click();
        await page.getByRole("img", { name: "Not sent" }).waitFor();
        await capture.shot("the read finds no such message: never recorded");
        restored = await dropped(page, [
          { type: "status", activity: "thinking" },
          { type: "token", text: "The plants need water on Monday and" },
        ]);
        await send(page, "When do the plants need water?");
        await page.getByRole("img", { name: "Reply cut off" }).waitFor();
        await capture.shot("the connection lost mid-reply: cut off, what it had said kept");
        await restored();
        world.ask.stalled = true;
        world.ask.nextReplyChunks = ["Looking through your notes for the plant list"];
        await send(page, "Find my plant list");
        await shows(page, "Looking through your notes");
        await capture.shot("a reply being written");
        world.residentAvailable = false;
        await away(page);
        await page.waitForTimeout(2000);
        await capture.shot("the agent lost mid-reply: how the turn ends, and what the composer still offers");
      },
    },
    {
      id: "attachments-stored",
      title: "A message's attachments stored before it leaves: stored, stopped, and a store that cannot be verified",
      stories: [
        'spec/app/assistant/index.md, "Story: Ask Alpha something"',
        'spec/app/assistant/index.md, "Story: Stop a reply"',
      ],
      phone: withBrief,
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await send(page, "Hello there");
        await shows(page, "You said: Hello there");
        await attachNotes(capture);
        await capture.shot("a file waiting in the draft");
        const store = await page.evaluateHandle(() => {
          const gate: { release?: () => void } = {};
          const original: unknown = Object.getOwnPropertyDescriptor(IDBObjectStore.prototype, "put")?.value;
          if (typeof original !== "function") throw new Error("No IndexedDB write method");
          const put = original as IDBObjectStore["put"];
          IDBObjectStore.prototype.put = function (this: IDBObjectStore, ...args: Parameters<typeof put>) {
            const pending = put.apply(this, args);
            const transaction = this.transaction;
            if (transaction.db.name !== "alpha-assistant-attachments" || this.name !== "files") return pending;
            if (!gate.release) {
              const complete = transaction.oncomplete;
              if (!complete) throw new Error("No attachment store completion handler");
              transaction.oncomplete = (event) => { gate.release = () => { complete.call(transaction, event); }; };
            } else {
              IDBObjectStore.prototype.put = put;
              transaction.abort();
            }
            return pending;
          };
          return gate;
        });
        const question = "What is in this file?";
        const posts = () => capture.world.ask.said.filter((said) => said.includes(question)).length;
        await send(page, question);
        await page.waitForFunction((pending) => !!pending.release, store);
        await sending(page).waitFor();
        if (posts()) throw new Error("The message left before its attachment was stored");
        await capture.shot("Sending: its attachment is being stored, nothing posted yet");
        await control(page, "Stop reply").click();
        await control(page, "Send").waitFor();
        await control(page, "Remove brief.txt").waitFor();
        if (await field(page).inputValue() !== question) throw new Error("Stopping lost the question");
        await capture.shot("stopped while its attachment was being stored: the message and its file are back");
        await store.evaluate((pending) => pending.release?.());
        await control(page, "Send").click();
        await shows(page, "Could not save the attachments. Try again.");
        await control(page, "Remove brief.txt").waitFor();
        if (posts() || await field(page).inputValue() !== question) throw new Error("A failed write sent or lost the question");
        await capture.shot("the attachment could not be stored: nothing left, the message and its file back with why");
        await control(page, "Send").click();
        await shows(page, "You said: What is in this file?");
        if (posts() !== 1) throw new Error("The retry did not post the question exactly once");
        await capture.shot("sent again: posted once, with its attachment");
      },
    },
    {
      id: "attachments-full",
      title: "The phone's storage full: a message's files that could not be staged",
      stories: ['spec/app/assistant/index.md, "Story: Ask Alpha something"'],
      phone: withBrief,
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await send(page, "Hello there");
        await shows(page, "You said: Hello there");
        await attachNotes(capture);
        await write(page, "What is in this file?");
        await storageFull(page);
        await control(page, "Send").click();
        await shows(page, "Could not save the attachments. Try again.");
        await page.waitForTimeout(1500);
        await capture.shot("the phone could not stage the file: nothing left, the message and its file back");
      },
    },
    {
      id: "attachments-unkept",
      title: "A message's files sent, and the phone full by the time their copy is kept",
      stories: ['spec/app/assistant/index.md, "Story: Ask Alpha something"'],
      phone: withBrief,
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        await send(page, "Hello there");
        await shows(page, "You said: Hello there");
        await attachNotes(capture);
        const done = gate();
        world.ask.nextReplyChunks = ["It asks you to bring the tripod and two batteries."];
        world.ask.holdDoneAfterReady = done.held;
        await send(page, "What is in this file?");
        await shows(page, "It asks you to bring");
        await storageFull(page);
        await page.waitForTimeout(45_000);
        done.release();
        await shows(page, "Could not keep the sent attachments on this phone.");
        await page.waitForTimeout(800);
        await capture.shot("sent and answered, its copy not kept: Could not keep the sent attachments on this phone");
      },
    },
    {
      id: "failures",
      title: "Why a reply did not finish: each failure and its fix",
      stories: ['spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"'],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        await control(page, "Expand chat").click();
        const refuse = async (said: string, refusal: Record<string, unknown>, label: string) => {
          Object.assign(world.ask, { refusal });
          await send(page, said);
          await page.waitForTimeout(1500);
          await capture.shot(label);
          world.ask.refusal = undefined;
        };
        await refuse("Plan my week", { failureKind: "insufficient_credits", cloudCode: "allowance_exhausted", planAction: "funding" }, "out of funds offers only Manage plan");
        await refuse("Plan my week again", { failureKind: "insufficient_credits", planAction: "funding" }, "spent credits keep their own words");
        await refuse("Try once more", { failureKind: "limit_reached", retryAfterMs: 45_000 }, "a limit reached with its live wait, and no Try again");
        await page.waitForTimeout(6000);
        await capture.shot("six seconds on: the wait still reads 45 s");
        world.ask.refusal = { failureKind: "provider_issue", planAction: "retry" };
        await send(page, "Read me the headlines");
        await control(page, "Try again").click();
        world.ask.refusal = undefined;
        await page.waitForTimeout(800);
        if (await field(page).inputValue() !== "Read me the headlines") throw new Error("Try again did not restore the request");
        await capture.shot("Try again puts the message back in the composer");
        await field(page).fill("");
        await refuse("Who is my provider?", { failureKind: "credential_invalid", planAction: "sign-in" }, "a refused key offers Sign in");
        await refuse("Summarize my inbox", { failureKind: "provider_issue", planAction: "retry" }, "the provider had a problem, Try again offered");
        await refuse("Still there?", { failureKind: "timeout" }, "the reply timed out");
        world.ask.nextReplyChunks = ["I asked Nopa for a table."];
        world.ask.nextActions = () => [{ action: "CALENDAR", data: { actionName: "CALENDAR" } }, untoldStep("BOOK_TABLE")];
        await send(page, "Book a table at Nopa");
        await shows(page, "Book table did not complete");
        await capture.shot("a step the agent marked untold draws its notice");
        await refuse("Move my dentist appointment", { failureKind: "timeout" }, "cut off after its action took effect, as the phone hears it: only The reply timed out");
        const streamed = async (said: string, frames: readonly Record<string, unknown>[], label: string) => {
          await page.route(/\/agent\/api\/conversations\/[^/]+\/messages\/stream$/, (route) => route.fulfill({
            headers: { "content-type": "text/event-stream" },
            body: frames.map((one) => `data: ${JSON.stringify(one)}\n\n`).join(""),
          }), { times: 1 });
          await send(page, said);
          await page.waitForTimeout(2000);
          await capture.shot(label);
        };
        const ended = (turn: string) => ({ messageId: `${turn}a`, userMessageId: `${turn}u`, agentName: "Alpha", actionResults: [] });
        await streamed("Compare the three flights", [
          { type: "status", activity: "thinking" },
          { type: "token", text: "The 7:05 is cheapest at $212, the 9:40 is direct, and the" },
          { type: "done", fullText: "The 7:05 is cheapest at $212, the 9:40 is direct, and the", ...ended("x1"), failureKind: "timeout" },
        ], "a failure after streamed text: the text stays, the failure beneath it");
        await streamed("Look up the concert times", [
          { type: "status", activity: "thinking" },
          { type: "token", text: "The doors open at" },
          { type: "done", fullText: "The doors open at", ...ended("x6"), failureKind: "provider_issue", planAction: "retry" },
        ], "a failure refused before any output: the streamed text gone, the failure in its place");
        await streamed("Invite Priya to the offsite", [
          { type: "status", activity: "thinking" },
          { type: "done", fullText: "", ...ended("x7"), actionResults: [untoldStep("SEND_INVITE")] },
        ], "a reply with no text that marks a step: only the step's notice");
        world.ask.nextDropsWith = { text: "Booked for noon.", untold: ["SEND_INVITE"] };
        await send(page, "Book it and invite her");
        await shows(page, "Booked for noon.");
        await page.waitForTimeout(1500);
        await capture.shot("a dropped reply answered again, with its step's notice from history");
        proposedTo(world, "late-text", lateText);
        await streamed("Text +14155550100 that I'm late", [
          { type: "status", activity: "thinking" },
          { type: "done", fullText: "", ...ended("x5"), failureKind: "timeout" },
        ], "cut off when all it did was ask for approval, its proposal waiting: only The reply timed out");
        world.telephony.textReview = undefined;
        let historyDown = false;
        await page.route(/\/agent\/api\/conversations\/[^/]+\/messages(\?.*)?$/, (route) => historyDown && route.request().method() === "GET"
          ? route.fulfill({ status: 503, json: { error: "starting" } }) : route.fallback());
        world.ask.nextDropsWith = { text: "", untold: ["SEND_INVITE"] };
        historyDown = true;
        await send(page, "Invite Sam too");
        await page.waitForTimeout(5000);
        await capture.shot("a resent reply with no words, its history read failing twice: declined, no bubble, no failure");
        historyDown = false;
        await refuse("Are you stuck?", { failureKind: "aborted" }, "a reply the agent itself ended, stored aborted: The reply did not finish");
        await refuse("Try a long wait", { failureKind: "limit_reached", retryAfterMs: 300_000 }, "a limit reached with a wait of minutes");
        await refuse("Try a longer one", { failureKind: "limit_reached", retryAfterMs: 7_200_000 }, "a limit reached with a wait of two hours");
        await refuse("A limit with no wait", { failureKind: "limit_reached" }, "a limit reached and no wait told");
      },
    },
    {
      id: "history-notices",
      title: "Failures and notices read again from history",
      stories: [
        'spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"',
        'spec/app/assistant/chats.md, "Story: Find my conversations"',
      ],
      world(world) {
        world.ask.kept.set("c1", { roomId: "r1", title: "Lunch on Friday", messages: [
          { id: "m1", role: "user", text: "Lunch on Friday?" },
          { id: "m2", role: "assistant", text: "Friday at noon works." },
          { id: "m3", role: "user", text: "Book it" },
          { id: "m4", role: "assistant", text: "", failureKind: "limit_reached" },
          { id: "m5", role: "user", text: "Try again please" },
          { id: "m6", role: "assistant", text: "", failureKind: "insufficient_credits", cloudCode: "allowance_exhausted" },
          { id: "m7", role: "user", text: "And now?" },
          { id: "m8", role: "assistant", text: "Booked for noon.", untold: ["SEND_INVITE"] },
          { id: "m9", role: "user", text: "Ping" },
          { id: "m10", role: "assistant", text: systemNoticeText("runtime-error") },
          { id: "m11", role: "user", text: "Plan the offsite agenda" },
          { id: "m12", role: "assistant", text: "Day one opens with", failureKind: "aborted", abortCause: "client_left" },
          { id: "m13", role: "user", text: "Summarize the board notes" },
          { id: "m14", role: "assistant", text: "The board approved the budget and", failureKind: "aborted", abortCause: "stop" },
        ] });
        world.ask.opened = 1;
      },
      async run(capture) {
        const { page } = capture;
        await agentActivity(capture);
        await capture.shot("Agent activity lists the saved conversation");
        await control(page, "Restore conversation: Lunch on Friday").click();
        await shows(page, "Friday at noon works.");
        await capture.shot("at its end: a dropped and a stopped reply, read again, say only that they did not finish");
        await page.mouse.move(195, 500);
        await page.mouse.wheel(0, -4000);
        await page.waitForTimeout(800);
        await capture.shot("at its start: the limit read again says to wait a moment");
      },
    },
    {
      id: "history-system",
      title: "System notices the agent stored (eliza's agent-host process.vibe writes them when an error is reported): each kind, a newer one in place of another, and one a reply followed",
      stories: ['spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"'],
      world(world) {
        const kinds = ["runtime-error", "model-unavailable", "model-and-runtime-error"] as const;
        const [error, model, both] = kinds.map((kind) => systemNoticeText(kind));
        const talk = [{ id: "a1", role: "user" as const, text: "Lunch on Friday?" }, { id: "a2", role: "assistant" as const, text: "Friday at noon works." }];
        const kept = (id: string, title: string, after: readonly (readonly ["user" | "assistant", string])[]) =>
          world.ask.kept.set(id, { roomId: `r-${id}`, title, messages: [...talk, ...after.map(([role, text], at) => ({ id: `b${String(at)}`, role, text }))] });
        kept("c1", "Answered me", [["user", "Book it"], ["assistant", error ?? ""]]);
        kept("c2", "By itself", [["assistant", error ?? ""]]);
        kept("c3", "No model", [["user", "Book it"], ["assistant", model ?? ""]]);
        kept("c4", "Both at once", [["user", "Book it"], ["assistant", both ?? ""]]);
        kept("c5", "A newer notice", [["user", "Book it"], ["assistant", error ?? ""], ["assistant", model ?? ""]]);
        kept("c6", "A reply after", [["user", "Book it"], ["assistant", error ?? ""], ["user", "Try again please"], ["assistant", "Booked for noon."]]);
        world.ask.opened = 6;
      },
      async run(capture) {
        for (const [title, label] of [
          ["Answered me", "after my message: Agent error, Send again"],
          ["By itself", "by itself: Agent degraded"],
          ["No model", "no model: No AI provider, Open Settings"],
          ["Both at once", "both at once: No AI provider, Open Settings over Agent degraded"],
          ["A newer notice", "a newer notice in place of the earlier one"],
          ["A reply after", "a real reply followed: the notice gone"],
        ] as const) {
          await storedConversation(capture, title);
          await capture.shot(label);
        }
      },
    },
    {
      id: "history-failures",
      title: "Every kind of failure eliza stores, read again from history: a refused key, a provider's problem, a timeout",
      stories: ['spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"'],
      world(world) {
        const asked = [["Who is my provider?", "credential_invalid"], ["Summarize my inbox", "provider_issue"], ["Plan my week", "timeout"], ["Plan my month", "insufficient_credits"]] as const;
        world.ask.kept.set("c1", { roomId: "r1", title: "What went wrong", messages: asked.flatMap(([text, failureKind], at) => [
          { id: `u${String(at)}`, role: "user" as const, text }, { id: `a${String(at)}`, role: "assistant" as const, text: "", failureKind },
        ]) });
        world.ask.opened = 1;
      },
      async run(capture) {
        await storedConversation(capture, "What went wrong");
        await capture.shot("read again: a refused key, a provider's problem, a timeout and spent credits, and the fixes they keep");
      },
    },
    {
      id: "resent-unread",
      title: "A dropped reply answered again whose step cannot be read twice over: shown without its notice",
      stories: ['spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"'],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        await send(page, "Hello there");
        await shows(page, "You said: Hello there");
        let failed = 0;
        await page.route(/\/agent\/api\/conversations\/[^/]+\/messages\?.*around=/, (route) => {
          failed += 1;
          return route.fulfill({ status: 503, json: { error: "starting" } });
        });
        world.ask.nextDropsWith = { text: "Booked for noon.", untold: ["SEND_INVITE"] };
        await send(page, "Book it and invite her");
        await shows(page, "Booked for noon.");
        await page.waitForTimeout(2500);
        if (failed < 2) throw new Error(`the step was read ${String(failed)} times, not twice`);
        await capture.shot("its step read twice and failed twice: the reply without its notice");
      },
    },
    {
      id: "cards",
      title: "Cards in a reply: Maps places, a route, a share question, a Calendar change",
      stories: [
        'spec/app/assistant/reply.md, "Story: Read a reply with its cards"',
        'spec/app/assistant/reply.md, "Story: Know what my agent changed"',
      ],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        await control(page, "Expand chat").click();
        world.ask.nextReplyChunks = [`Blue Bottle is the closest good coffee.\n${card({ kind: "place", place: blueBottle, attribution })}\nIt opens at 7.`];
        await send(page, "Where can I get coffee nearby?");
        await shows(page, "It opens at 7.");
        await capture.shot("a place card between the reply's words");
        world.ask.nextReplyChunks = [`Three cafés near you:\n${card({ kind: "places", query: "coffee", places: [blueBottle, ritual, sightglass], nextCursor: null, attribution })}\nWant directions to one?`];
        await send(page, "Show me a few more");
        await shows(page, "Want directions to one?");
        await capture.shot("a list of places");
        world.ask.nextReplyChunks = [`It is a short walk.\n${card({ kind: "route", origin: sightglass, destination: blueBottle, travelMode: "walk", distanceMeters: 1450, durationSeconds: 1080, warnings: ["Steep hill on Hayes St"], attribution })}\n[CHOICE:maps-share id=maps-share-1]\nYes, share the location of Blue Bottle.=Share location\nNo, do not share it.=Don't share\n[/CHOICE]`];
        await send(page, "How do I walk to Blue Bottle?");
        await shows(page, "It is a short walk.");
        await capture.shot("a route card and a share question");
        world.ask.nextReplyChunks = ["Here is the raw output:\n```\n[MAPSCARD]\n{\"kind\":\"place\"}\n[/MAPSCARD]\n```\nOpen Maps <tool_call>\n<function=phone_use() {}</function>\n</tool_call> when you are ready."];
        await send(page, "Show me the raw card");
        await shows(page, "Here is the raw output:");
        await capture.shot("inside a code fence a card stays code, and a written tool call is hidden");

        const start = new Date(Date.now() + 86_400_000).toISOString();
        const end = new Date(Date.now() + 86_400_000 + 1_800_000).toISOString();
        world.ask.nextReplyChunks = ["I've proposed camera setup for tomorrow. It's waiting for your approval."];
        world.ask.nextActions = () => {
          world.calendar.approvals.push(agentRequest("approval-1", {
            action: "schedule_event", account: "owner", source: { calendarId: "eliza-calendar/primary" }, recurrence: null,
            fields: { title: "Camera setup", description: "", location: "Studio B", startAt: start, endAt: end, isAllDay: false, timeZone: "UTC" },
          }));
          return [{ action: "CALENDAR", data: { subaction: "create_event", approvalRequestId: "approval-1" } }];
        };
        await send(page, "Put a 30 minute camera setup on tomorrow");
        await control(page, "Approve").waitFor();
        await capture.shot("a Calendar change card waiting for Approve");
        await control(page, "Approve").click();
        await page.waitForTimeout(2000);
        await capture.shot("the Calendar change made, with its result");
      },
    },
    {
      id: "receipts",
      title: "What my agent changed: a phone step's result under its reply, and one not yet synced with the agent",
      stories: ['spec/app/assistant/reply.md, "Story: Know what my agent changed"'],
      world(world) {
        world.telephony.textReview = textReview(world.notes.owner, "text-maya", lateText);
      },
      async run(capture) {
        const { page, world } = capture;
        const propose = async (asked: string) => {
          world.ask.nextReplyChunks = [reviewed];
          world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: "text-maya", state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
          await send(page, asked);
          await control(page, "Send this text").waitFor();
          await page.waitForTimeout(1000);
        };
        await openChat(page);
        await control(page, "Expand chat").click();
        await page.route(/\/receipt$/, (route) => route.abort("connectionreset"), { times: 1 });
        await propose("Text +14155550100: Running ten minutes late, save me a seat!");
        await capture.shot("the step to approve under the reply");
        await control(page, "Send this text").click();
        await page.locator("[data-alpha-device-receipt]").waitFor();
        await page.waitForTimeout(2500);
        await capture.shot("done on the phone, its receipt not yet with the agent: receipt pending");
        await agentActivity(capture);
        await page.waitForTimeout(3000);
        await capture.shot("Agent activity after the later sweep: the receipt uploaded, the text sent once");
        await capture.press("home");
        await openChat(page);
        await page.waitForTimeout(2000);
        await capture.shot("back in the chat: what the chip says once the receipt was uploaded");
      },
    },
    {
      id: "receipts-titles",
      title: "What each result says under its reply: done, unknown, nothing changed, declined, and a success that stays",
      stories: ['spec/app/assistant/reply.md, "Story: Know what my agent changed"'],
      world(world) {
        proposedTo(world, "text-done", lateText);
      },
      async run(capture) {
        const { page, world } = capture;
        const review = world.telephony.textReview;
        if (review === undefined) throw new Error("no proposal in this world");
        const next = (id: string, body: string) => { Object.assign(review.proposal, { id, state: "pending", digest: id.length.toString(16).padStart(64, "d"), payload: { ...review.proposal.payload, operation: { ...lateText, body } } }); };
        await openChat(page);
        await control(page, "Expand chat").click();
        await proposes(capture, "Text +14155550100: Running ten minutes late, save me a seat!", "text-done");
        await control(page, "Send this text").click();
        await shows(page, "Android accepted the text request.");
        await page.waitForTimeout(1500);
        await capture.shot("a success the agent has the receipt of: the chip, with no Completed");
        await page.locator("[data-alpha-device-receipt]").first().click();
        await page.waitForTimeout(1500);
        await capture.shot("the result tapped: it opens no view of its own");
        next("text-unsure", "I'm parked.");
        await proposes(capture, "Text +14155550100: I'm parked.", "text-unsure");
        await sendLost(capture);
        await shows(page, /could not be confirmed/);
        await page.waitForTimeout(1500);
        await capture.shot("a result nobody can prove: the chip, with no Not confirmed; the first success stays");
        next("text-refused-now", "I'm at the door.");
        await capture.onPhone((phone) => { phone.telephony.hold = undefined; });
        await proposes(capture, "Text +14155550100: I'm at the door.", "text-refused-now");
        await capture.onPhone((phone) => {
          Object.assign(globalThis, { lines: phone.telephony.subscriptions });
          phone.telephony.subscriptions = [];
        });
        await control(page, "Send this text").click();
        await shows(page, "Nothing changed.");
        await page.waitForTimeout(1500);
        await capture.shot("a failure: the chip, with no Not completed; the success above is not replaced");
        next("text-declined-after", "See you inside.");
        await capture.onPhone((phone) => { phone.telephony.subscriptions = (globalThis as unknown as { lines: typeof phone.telephony.subscriptions }).lines; });
        await proposes(capture, "Text +14155550100: See you inside.", "text-declined-after");
        await page.getByRole("button", { name: /^Decline/ }).filter({ visible: true }).last().click();
        await page.waitForTimeout(2500);
        await capture.shot("declined: the chip says so under its own reply");
      },
    },
    {
      id: "phone-clock",
      title: "On the phone's clock: a phone set to Tokyo, and a change read in its time",
      stories: ['spec/app/assistant/context.md, "Story: Keep my agent on my clock"'],
      async run(capture) {
        const { page, world } = capture;
        const device = await page.context().newCDPSession(page);
        await device.send("Emulation.setTimezoneOverride", { timezoneId: "Asia/Tokyo" });
        await page.reload();
        await capture.home();
        await page.waitForTimeout(1500);
        await capture.shot("Home on a phone set to Tokyo time");
        await openChat(page);
        await control(page, "Expand chat").click();
        const tokyoNine = new Date(Date.now() + 86_400_000);
        tokyoNine.setUTCHours(0, 0, 0, 0);
        world.ask.nextReplyChunks = ["I've proposed the stand-up for 9 tomorrow, your time. It's waiting for your approval."];
        world.ask.nextActions = () => {
          world.calendar.approvals.push(agentRequest("approval-tokyo", {
            action: "schedule_event", account: "owner", source: { calendarId: "eliza-calendar/primary" }, recurrence: null,
            fields: { title: "Stand-up", description: "", location: "", startAt: tokyoNine.toISOString(), endAt: new Date(tokyoNine.getTime() + 900_000).toISOString(), isAllDay: false, timeZone: "Asia/Tokyo" },
          }));
          return [{ action: "CALENDAR", data: { subaction: "create_event", approvalRequestId: "approval-tokyo" } }];
        };
        await send(page, "Put a stand-up at nine tomorrow");
        await control(page, "Approve").waitFor();
        await capture.shot("at nine means nine in Tokyo: the change reads 9:00 AM");
      },
    },
    {
      id: "written-as-is",
      title: "Long messages and replies printed as written",
      stories: [
        'spec/app/assistant/reply.md, "Story: Read a reply as it was written"',
        'spec/app/assistant/composer.md, "Story: Send what I wrote"',
      ],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        await control(page, "Expand chat").click();
        world.ask.nextReplyChunks = [longReply];
        await send(page, longAsk);
        await shows(page, "Averyveryvery");
        await capture.shot("a long reply at its end, marks printed as written");
        await page.locator("[role=log]").first().hover();
        await page.mouse.wheel(0, -900);
        await capture.shot("the long reply scrolled up");
        await page.mouse.wheel(0, -2000);
        await capture.shot("the long question the owner sent");
        await page.mouse.wheel(0, 8000);
        world.ask.nextReplyChunks = ["[answer] Paris."];
        await send(page, "Capital of France? [answer]");
        await shows(page, "Paris.");
        await page.mouse.wheel(0, 8000);
        await page.waitForTimeout(800);
        await capture.shot("the turn tag is dropped from Alpha's words, kept in the owner's");
        await actionsOf(page, "Paris.");
        await control(page, "Reply", "menuitem").click();
        await capture.shot("quoting the reply takes its words without the turn tag");
        await capture.press("back");
        await page.locator("[role=log] article").getByText("Averyveryvery", { exact: false }).last().scrollIntoViewIfNeeded();
        await page.locator("[role=log] article").getByText("Averyveryvery", { exact: false }).last().click();
        await control(page, "Reply", "menuitem").click();
        await capture.shot("quoting the long reply: plain words, no marks");
        await capture.press("back");
        await page.mouse.wheel(0, 6000);
        await write(page, `${longAsk} `.repeat(200));
        await page.waitForTimeout(1000);
        await capture.shot("a draft too long to send keeps Send disabled");
      },
    },
    {
      id: "message-actions",
      title: "A message's actions: copy, reply with a quote, edit and resend, read aloud, use in email",
      stories: [
        'spec/app/assistant/chats.md, "Story: Reuse words from a message"',
        'spec/app/assistant/chats.md, "Story: Hear a message"',
        'spec/app/assistant/composer.md, "Story: Attach, quote and edit again"',
        'spec/app/assistant/index.md, "Story: Close what Ask Alpha opened before leaving it"',
      ],
      phone: (world) => {
        world.voice.playbackHold = () => new Promise<void>(() => undefined);
        world.settings.timeoutScalePercent = 400;
      },
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await send(page, "Draft a thank-you note to Maya");
        await shows(page, "You said: Draft a thank-you note to Maya");
        await actionsOf(page, "You said: Draft a thank-you note to Maya");
        await capture.shot("Alpha's message with its actions");
        await control(page, "Read aloud", "menuitem").click();
        await control(page, "Stop reading", "menuitem").waitFor();
        await capture.shot("reading the message aloud: its control is a stop square, Stop reading");
        await control(page, "Stop reading", "menuitem").click();
        await control(page, "Read aloud", "menuitem").waitFor();
        await capture.shot("reading stopped: Read aloud again");
        await control(page, "Copy", "menuitem").click();
        await shows(page, "Copied");
        await capture.shot("Copied, said over the screen");
        await capture.onPhone((phone) => { phone.settings.refusesCopy = true; });
        await actionsOf(page, "You said: Draft a thank-you note to Maya");
        await control(page, "Copy", "menuitem").click();
        await shows(page, "Could not copy message");
        await capture.shot("the phone refused the copy: Could not copy message");
        await page.getByText("Could not copy message").waitFor({ state: "detached" });
        await actionsOf(page, "You said: Draft a thank-you note to Maya");
        await control(page, "Reply", "menuitem").click();
        await capture.shot("a quote waiting above the composer");
        await capture.press("back");
        await capture.shot("Back removed the quote first");
        await actionsOf(page, "You said: Draft a thank-you note to Maya");
        await control(page, "Reply", "menuitem").click();
        await send(page, "Make it shorter");
        await shows(page, "You said: Make it shorter");
        await capture.shot("the reply sent with its quote");
        await actionsOf(page, "Make it shorter");
        await capture.shot("the owner's own message with its actions");
        await control(page, "Edit and resend", "menuitem").click();
        await capture.shot("editing a sent message to send again");
        await capture.press("back");
        await capture.shot("Back leaves the edit as an ordinary draft");
        await actionsOf(page, "Make it shorter");
        await page.waitForTimeout(500);
        await capture.shot("with words already in the composer, Edit is not among the message's actions");
        if (await control(page, "Edit and resend", "menuitem").isVisible()) throw new Error("Edit offered over a draft");
        await field(page).click();
        await field(page).fill("");
        await actionsOf(page, "You said: Make it shorter");
        await control(page, "Use in email", "menuitem").click();
        await page.waitForTimeout(1500);
        await capture.shot("Alpha's answer offered to Inbox for a draft");
      },
    },
    {
      id: "message-actions-no-mail",
      title: "Alpha's message with no mail Inbox can read: its actions without Use in email",
      stories: ['spec/app/assistant/chats.md, "Story: Reuse words from a message"'],
      world(world) {
        world.inbox.google = undefined;
      },
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await send(page, "Draft a thank-you note to Maya");
        await shows(page, "You said: Draft a thank-you note to Maya");
        await actionsOf(page, "You said: Draft a thank-you note to Maya");
        await page.waitForTimeout(800);
        if (await control(page, "Use in email", "menuitem").count() > 0) throw new Error("Use in email is offered with no mail");
        await capture.shot("no Gmail connected: Alpha's message's actions, none to email it");
        await control(page, "Reply", "menuitem").hover();
        await page.mouse.wheel(400, 0);
        await page.waitForTimeout(600);
        await capture.shot("the actions scrolled to their end: still none to email it");
      },
    },
    {
      id: "select-words",
      title: "Select words: a drag across messages, a half-second hold, a finger that moves, the keyboard, a link",
      stories: ['spec/app/assistant/chats.md, "Story: Reuse words from a message"'],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        await control(page, "Expand chat").click();
        const say = async (asked: string, answer: string) => {
          world.ask.nextReplyChunks = [answer];
          await send(page, asked);
          await shows(page, answer);
        };
        await say("What should I bring Ana?", "Flowers, and the book she lent you.");
        await say("Which flowers?", "Ranunculus, they last the week.");
        const from = await wordsAt(page, "Flowers, and the book she lent you.");
        const to = await wordsAt(page, "Ranunculus, they last the week.");
        await page.mouse.move(...from.start);
        await page.mouse.down();
        await page.mouse.move(...to.end, { steps: 12 });
        await page.mouse.up();
        await capture.shot("a drag selects words across consecutive messages, no actions opened");
        await page.mouse.click(195, 700);
        await finger(page, from.start, 200, [], async () => {
          await capture.shot("a finger down for a moment: not yet a hold");
        });
        await page.keyboard.press("Escape");
        await page.mouse.click(195, 700);
        await finger(page, to.start, 900, [], async () => {
          await capture.shot("held half a second: the message's actions open under the finger");
        });
        await page.waitForTimeout(600);
        await capture.shot("the finger lifted: the actions stay");
        await page.mouse.click(195, 700);
        await page.waitForTimeout(400);
        await finger(page, from.start, 900, [[from.start[0] + 20, from.start[1] + 20], [to.end[0] - 40, to.end[1]], [to.end[0], to.end[1]]], async () => {
          await capture.shot("moved after the hold: the actions close and the selection runs on from the held word");
        });
        await page.mouse.click(195, 700);
        await page.keyboard.press("Escape");
        for (let at = 1; at <= 8; at += 1) await say(`Idea ${String(at)}?`, `Idea ${String(at)}: a walk by the water, then coffee.`);
        await capture.shot("a long conversation at its end");
        await finger(page, [120, 400], 60, [[120, 440], [120, 500], [120, 560], [120, 620]]);
        await page.waitForTimeout(800);
        await capture.shot("moved before the hold: the conversation scrolls, no actions and no selection");
        await page.locator("[role=log] article button[aria-haspopup=menu]").last().focus();
        await page.keyboard.press("Enter");
        await page.waitForTimeout(400);
        await capture.shot("the keyboard opens the same actions, the first in focus");
        await page.keyboard.press("Escape");
        await page.waitForTimeout(400);
        await capture.shot("Escape closes them, focus back on the message");
        await say("Where is the park?", "Details: https://www.sfrecpark.org/770/Golden-Gate-Park");
        await page.getByRole("link", { name: /sfrecpark/ }).last().click();
        await page.waitForTimeout(3000);
        await capture.shot("a link in a message keeps its own action: it opened, no message actions");
      },
    },
    {
      id: "conversations",
      title: "Find my conversations: list, restore, earlier and later, a new one",
      stories: [
        'spec/app/assistant/chats.md, "Story: Find my conversations"',
        'spec/app/assistant/chats.md, "Story: Start a conversation, or fork one"',
      ],
      world(world) {
        seedBigSur(world);
        world.ask.kept.set("c2", { roomId: "r2", title: "A conversation with a very long title about the quarterly planning offsite agenda", messages: Array.from({ length: 205 }, (_, at) => ({
          id: `h-${String(at + 1)}`, role: at % 2 === 0 ? "user" as const : "assistant" as const, text: `History message ${String(at + 1)}`,
        })) });
        world.ask.opened = 2;
      },
      async run(capture) {
        const { page } = capture;
        await agentActivity(capture);
        await capture.shot("the saved conversations listed in Agent activity");
        await control(page, /^Restore conversation: A conversation with a very long title/).click();
        await shows(page, "History message 205");
        await capture.shot("a long conversation opens at its newest message");
        await control(page, "Earlier").click();
        await shows(page, "History message 1");
        await capture.shot("Earlier read the older messages");
        await control(page, "Later").click();
        await shows(page, "History message 205");
        await capture.shot("Later reads the newer messages around where I was");
        await agentActivity(capture);
        await control(page, "New conversation").click();
        await page.waitForTimeout(1500);
        await capture.shot("a new conversation, empty");
      },
    },
    {
      id: "conversations-failed",
      title: "Conversations that cannot be read, and none at all",
      stories: ['spec/app/assistant/chats.md, "Story: Find my conversations"'],
      world(world) {
        world.ask.kept.set("c1", { roomId: "r1", title: "Weekend in Big Sur", messages: [{ id: "w1", role: "user", text: "Find us a cabin" }] });
        world.ask.opened = 1;
        world.ask.pagesDown = true;
      },
      async run(capture) {
        const { page, world } = capture;
        await agentActivity(capture);
        await control(page, "Restore conversation: Weekend in Big Sur").click();
        await shows(page, "Messages did not load");
        await capture.shot("a conversation whose messages did not load, with Try again");
        world.ask.pagesDown = false;
        await control(page, "Try again").click();
        await shows(page, "Find us a cabin");
        await capture.shot("Try again read it");
        world.ask.kept.clear();
        await agentActivity(capture);
        await page.waitForTimeout(1500);
        await capture.shot("no conversations listed");
      },
    },
    {
      id: "conversations-restart",
      title: "The list that did not load, the conversation I was in after a restart, and one the agent lost",
      stories: ['spec/app/assistant/chats.md, "Story: Find my conversations"'],
      world(world) {
        seedBigSur(world);
        world.ask.kept.set("c2", { roomId: "r2", title: "Dinner with Priya", messages: [
          { id: "d1", role: "user", text: "Where should Priya and I eat on Thursday?" },
          { id: "d2", role: "assistant", text: "Nopa has a table at 7:30." },
        ] });
        world.ask.opened = 2;
      },
      async run(capture) {
        const { page, world } = capture;
        const list = "**/agent/api/conversations";
        await page.route(list, (route) => route.request().method() === "GET" ? route.fulfill({ status: 503, json: { error: "starting" } }) : route.fallback());
        await agentActivity(capture);
        await shows(page, "Chats did not load");
        await capture.shot("the list of conversations did not load, with Retry");
        await page.unroute(list);
        await control(page, "Retry saved conversation").click();
        await control(page, "Restore conversation: Weekend in Big Sur").waitFor();
        await capture.shot("Retry listed them");
        await control(page, "Restore conversation: Weekend in Big Sur").click();
        await shows(page, "Two cabins are free");
        await capture.shot("the conversation I chose");
        await restarted(capture);
        await openChat(page);
        await page.waitForTimeout(2000);
        await capture.shot("after a restart, the conversation I was in");
        world.ask.kept.delete("c1");
        await restarted(capture);
        await openChat(page);
        await page.waitForTimeout(2500);
        await capture.shot("that conversation gone from the agent: the newest one in its place");
      },
    },
    {
      id: "fork",
      title: "Fork a conversation from a message, and go back to the original",
      stories: ['spec/app/assistant/chats.md, "Story: Start a conversation, or fork one"'],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        await send(page, "Plan a dinner party for six");
        await shows(page, "You said: Plan a dinner party for six");
        await send(page, "Make it vegetarian");
        await shows(page, "You said: Make it vegetarian");
        await forkMessage(capture, "Make it vegetarian", true);
        await control(page, "Original chat").waitFor();
        await shows(page, "You said: Plan a dinner party for six");
        await page.waitForTimeout(1500);
        await capture.shot("the fork, with the way back to the original");
        await send(page, "Make it a picnic instead");
        await shows(page, "You said: Make it a picnic instead");
        await capture.shot("the fork taken in another direction");
        await control(page, "Original chat").click();
        await shows(page, "You said: Make it vegetarian");
        await capture.shot("back in the original conversation");
        world.ask.down = true;
        await agentActivity(capture);
        await control(page, "New conversation").click();
        await page.waitForTimeout(2500);
        await capture.shot("New conversation refused by the agent: the conversation I was in, and nothing said of the refusal");
        world.ask.down = false;
      },
    },
    {
      id: "fork-restart",
      title: "A fork shown again after a restart, and a fork from the very first message, which copies nothing (eliza's fork.vibe copies only what came before)",
      stories: ['spec/app/assistant/chats.md, "Story: Start a conversation, or fork one"', 'spec/app/assistant/chats.md, "Story: Find my conversations"'],
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        for (const said of ["Plan a dinner party for six", "Make it vegetarian"]) {
          await send(page, said);
          await shows(page, `You said: ${said}`);
        }
        const forkFrom = async (words: string) => {
          await forkMessage(capture, words);
          await control(page, "Original chat").waitFor();
          await page.waitForTimeout(2000);
        };
        await forkFrom("Make it vegetarian");
        await send(page, "Make it a picnic instead");
        await shows(page, "You said: Make it a picnic instead");
        await page.waitForTimeout(1500);
        await capture.shot("in the fork, before the restart");
        await restartedHome(capture);
        await openChat(page);
        await shows(page, "You said: Make it a picnic instead");
        await page.waitForTimeout(2000);
        await capture.shot("after the restart: the fork, Original chat still offered");
        await control(page, "Original chat").click();
        await shows(page, "You said: Make it vegetarian");
        await page.waitForTimeout(1000);
        await capture.shot("Original chat after the restart: the conversation it came from");
        await forkFrom("Plan a dinner party for six");
        await capture.shot("a fork from the first message: an empty chat with only the way back");
      },
    },
    {
      id: "fork-refused",
      title: "A conversation or a fork the agent would not make, or nobody knows it made, and one still being read",
      stories: ['spec/app/assistant/chats.md, "Story: Start a conversation, or fork one"'],
      async run(capture) {
        const { page, world } = capture;
        const forkFrom = async (words: string) => {
          await forkMessage(capture, words);
          await page.waitForTimeout(2500);
        };
        const making = gate();
        await page.route("**/agent/api/conversations", async (route) => {
          if (route.request().method() === "POST") await making.held;
          await route.fallback();
        });
        await openChat(page);
        world.ask.down = true;
        await send(page, "Plan a dinner party for six");
        await page.waitForTimeout(1500);
        await capture.shot("a conversation being made for my first message");
        making.release();
        await page.unroute("**/agent/api/conversations");
        await page.waitForTimeout(2500);
        await capture.shot("the first message of a new chat, whose conversation the agent would not make: not sent, my words kept");
        world.ask.down = false;
        world.ask.holdPages = true;
        await control(page, "Send").click();
        await page.waitForTimeout(4000);
        await capture.shot("the conversation made: its first turn while its page is still being read");
        world.ask.holdPages = false;
        for (const release of world.ask.heldPages.splice(0)) release();
        await page.waitForTimeout(2500);
        await capture.shot("its page read: what the conversation shows");
        await restartedHome(capture);
        await openChat(page);
        await shows(page, "You said: Plan a dinner party for six");
        await send(page, "Make it vegetarian");
        await shows(page, "You said: Make it vegetarian");
        const fork = "**/agent/api/conversations/*/fork";
        await page.route(fork, (route) => route.fulfill({ status: 409, json: { error: "message_changed" } }), { times: 1 });
        await forkFrom("Make it vegetarian");
        await capture.shot("a fork the agent refused: the conversation stays, nothing said");
        await page.route(fork, (route) => route.abort("connectionreset"), { times: 1 });
        await forkFrom("Make it vegetarian");
        await capture.shot("a fork whose answer was lost: nobody knows, the conversation stays, nothing said");
        world.ask.holdPages = true;
        await forkFrom("Make it vegetarian");
        await control(page, "Original chat").waitFor();
        await capture.shot("a fork being read: loading rows, the way back to the original");
        world.ask.holdPages = false;
        for (const release of world.ask.heldPages.splice(0)) release();
        await page.waitForTimeout(1500);
        await shows(page, "You said: Plan a dinner party for six");
        await capture.shot("the fork read: what it took along");
        await control(page, "Original chat").click();
        await shows(page, "You said: Make it vegetarian");
        await capture.shot("Original chat leaves the fork for the conversation it came from");
      },
    },
    {
      id: "search",
      title: "Search every conversation and open a hit where it was said",
      stories: [
        'spec/app/assistant/search.md, "Story: Search my conversations"',
        'spec/app/assistant/chats.md, "Story: Open a message that search found"',
      ],
      world(world) {
        world.ask.kept.set("c7", { roomId: "r7", title: "Lunch", messages: [
          { id: "m1", role: "user", text: "Lunch on Friday?" },
          { id: "m2", role: "assistant", text: "Friday at noon works." },
          { id: "m3", role: "assistant", text: "<promise> Friday is free." },
          { id: "m4", role: "user", text: "Friday [answer] again?" },
        ] });
        world.ask.kept.set("c8", { roomId: "r8", title: "Trip planning", messages: Array.from({ length: 26 }, (_, at) => ({
          id: `t-${String(at + 1)}`, role: at % 2 === 0 ? "user" as const : "assistant" as const, text: `Trip plan idea ${String(at + 1)}: a stop on the coast`,
        })) });
        world.ask.opened = 8;
      },
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        await control(page, "Chat actions").click();
        await capture.shot("the chat actions menu");
        await control(page, "Search chat", "menuitem").click();
        await capture.shot("search opens empty at full screen");
        await control(page, "Search chats", "searchbox").fill("friday");
        await shows(page, "Friday at noon works.");
        await capture.shot("hits for friday");
        await control(page, "Search chats", "searchbox").fill("trip plan");
        await shows(page, /Trip plan idea/);
        await capture.shot("a first page of twenty hits");
        await control(page, /^More/).click().catch(() => undefined);
        await page.waitForTimeout(1000);
        await capture.shot("more hits after the first page");
        await control(page, "Search chats", "searchbox").fill("friday");
        await page.getByText("Friday at noon works.").filter({ visible: true }).first().click();
        await shows(page, "Lunch on Friday?");
        await capture.shot("the hit opened in its conversation");
        await control(page, "Chat actions").click();
        await control(page, "Search chat", "menuitem").click();
        await control(page, "Search chats", "searchbox").fill("zebra");
        await page.waitForTimeout(1500);
        await capture.shot("nothing found");
        world.ask.searchDown = true;
        await control(page, "Search chats", "searchbox").fill("noon");
        await shows(page, "Search did not finish");
        await capture.shot("a search that failed");
        await capture.press("back");
        await capture.shot("Back closed search and kept the full screen");
        world.ask.searchDown = false;
        await capture.press("home");
        await tile(page, "Phone");
        await control(page, "Contacts", "tab").click();
        await control(page, "Ana Torres").click();
        await page.getByRole("group", { name: "Contact details" }).waitFor();
        await capture.shot("a contact's card, Ask Alpha closed on its dock");
        await control(page, "Chat actions").click();
        await control(page, "Search chat", "menuitem").click();
        await control(page, "Search chats", "searchbox").fill("friday");
        await shows(page, "Friday at noon works.");
        await capture.shot("search from the contact's dock covers the card");
        await capture.press("back");
        await page.getByRole("group", { name: "Contact details" }).waitFor();
        await capture.shot("dismissed: the same card and its dock again");
      },
    },
    {
      id: "back-steps",
      title: "Back closes what I opened in Ask Alpha, one thing at a time, then lowers it",
      stories: ['spec/app/assistant/index.md, "Story: Close what Ask Alpha opened before leaving it"'],
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await send(page, "Suggest a gift for Priya");
        await shows(page, "You said: Suggest a gift for Priya");
        await actionsOf(page, "You said: Suggest a gift for Priya");
        await control(page, "Reply", "menuitem").click();
        await control(page, "Chat actions").click();
        await control(page, "Search chat", "menuitem").click();
        await capture.shot("a quote waiting and search open over it");
        await capture.press("back");
        await capture.shot("Back closed search; the quote stays");
        await control(page, "Chat actions").click();
        await control(page, "Attach media", "menuitem").click();
        await page.getByRole("dialog").filter({ hasText: "Attach" }).waitFor();
        await page.waitForTimeout(1000);
        await capture.shot("the attachment picker open as well as the quote");
        await capture.press("back");
        await page.waitForTimeout(600);
        await capture.shot("Back closed the picker first; the quote stays");
        await capture.press("back");
        await page.waitForTimeout(600);
        await capture.shot("Back then took the quote away");
        await capture.press("back");
        await page.waitForTimeout(800);
        await capture.shot("with nothing open, Back lowers Ask Alpha");
      },
    },
    {
      id: "attachments",
      title: "Attach photos and files, and see what I sent",
      stories: [
        'spec/app/assistant/attachments.md, "Story: Choose files to attach"',
        'spec/app/assistant/attachments.md, "Story: See what I sent"',
        'spec/app/assistant/composer.md, "Story: Attach, quote and edit again"',
      ],
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await openPicker(capture);
        await capture.shot("the picker opens on photos");
        const dialog = page.getByRole("dialog").filter({ hasText: "Attach" });
        await dialog.locator("button[aria-label]").filter({ has: page.locator("img") }).nth(1).click();
        await capture.shot("a photo chosen");
        await control(page, "Files").click();
        await page.waitForTimeout(1500);
        await capture.shot("the files tab, the photo still chosen");
        await control(page, "Internal storage").click().catch(() => undefined);
        await control(page, "Documents").click();
        await page.waitForTimeout(1000);
        await capture.shot("a folder of documents");
        await control(page, "notes.txt").click();
        await capture.shot("a photo and a document chosen across both tabs");
        await control(page, "Attach selected files").click();
        await page.waitForTimeout(2000);
        await capture.shot("a file that could not go is named");
        const close = control(page, "Close attachments");
        if (await close.isVisible()) await close.click();
        await page.waitForTimeout(1000);
        await capture.shot("what was attached waits in the composer");
        await page.locator("[aria-label^='Preview ']").filter({ visible: true }).first().click();
        await page.waitForTimeout(1000);
        await capture.shot("a waiting attachment opened from its chip before sending");
        await capture.press("back");
        await page.waitForTimeout(600);
        await send(page, "What is in these?");
        await page.waitForTimeout(2500);
        await capture.shot("the message sent with its attachments");
        await page.locator("[role=log] [aria-label^='Preview ']").first().click();
        await page.waitForTimeout(1000);
        await capture.shot("an attachment opened in place over the conversation");
        await capture.press("back");
        await capture.shot("closed back to the conversation");
      },
    },
    {
      id: "attachments-denied",
      title: "Attach with no access to photos",
      stories: ['spec/app/assistant/attachments.md, "Story: Choose files to attach"'],
      phone: photosDenied,
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await openPicker(capture);
        await capture.shot("the picker asks for access to photos");
        await control(page, "Allow photos access").click();
        await page.waitForTimeout(1500);
        await capture.shot("access allowed: the photos");
        await control(page, "Close attachments").click();
        await capture.onPhone((world) => {
          world.photos.access = { scope: "denied", images: "denied", videos: "denied" };
        });
        await openPicker(capture);
        await capture.shot("access taken away after it was asked: Settings offered");
        await cancelPicker(capture);
      },
    },
    {
      id: "attachments-pages",
      title: "Attach from a limited library, a page at a time, a search, a folder that fails, and the room filled",
      stories: [
        'spec/app/assistant/attachments.md, "Story: Choose files to attach"',
        'spec/app/assistant/composer.md, "Story: Attach, quote and edit again"',
      ],
      phone: selectedPhotos,
      async run(capture) {
        const { page } = capture;
        await seedFiles(capture, ["plan.txt", "letter.txt", "budget.txt", "itinerary.txt"].map((name) => ({ path: `Documents/${name}`, mimeType: "text/plain", size: 10, modified: 3 })));
        await capture.onPhone(pictured, pictures);
        await openChat(page);
        await openPicker(capture);
        await capture.shot("limited access: the photos allowed, Choose more photos offered");
        await page.getByRole("dialog").filter({ hasText: "Attach" }).getByRole("button", { name: "More photos", exact: true }).click();
        await page.waitForTimeout(1500);
        await control(page, "Holiday 22.webp").scrollIntoViewIfNeeded();
        await page.waitForTimeout(600);
        await capture.shot("More photos read the next page: six more after the first twenty-four");
        await control(page, "Search photos", "searchbox").fill("park");
        await page.waitForTimeout(1500);
        await capture.shot("photos found by a search for park");
        await control(page, "Search photos", "searchbox").fill("zebra");
        await page.waitForTimeout(1500);
        await capture.shot("a search that finds no photo");
        await control(page, "Search photos", "searchbox").fill("");
        await capture.onPhone((world) => {
          world.files.gate = new Promise(() => undefined);
        });
        await control(page, "Files").click();
        await page.waitForTimeout(1500);
        await capture.shot("a folder still being read");
        await capture.onPhone((world) => {
          const unreadable = Promise.reject(new Error("The folder could not be read"));
          unreadable.catch(() => undefined);
          world.files.gate = unreadable;
        });
        await control(page, "Close attachments").click();
        await openPicker(capture);
        await control(page, "Files").click().catch(() => undefined);
        await page.waitForTimeout(1500);
        await capture.shot("a folder that could not be read, with Try again");
        await capture.onPhone((world) => {
          world.files.gate = Promise.resolve();
          world.files.access = "denied";
        });
        await control(page, "Try again").click().catch(() => undefined);
        await page.waitForTimeout(1500);
        await capture.shot("a folder Alpha may not read asks for access");
        await capture.onPhone((world) => {
          world.files.access = "granted";
        });
        await control(page, /^Allow files access|^Open files settings/).click().catch(() => undefined);
        await control(page, "Try again").click().catch(() => undefined);
        await page.waitForTimeout(1500);
        await control(page, "Internal storage").click().catch(() => undefined);
        await control(page, "Documents").click();
        await page.waitForTimeout(1000);
        for (const name of ["notes.txt", "plan.txt", "letter.txt", "budget.txt", "itinerary.txt"]) await control(page, name).click().catch(() => undefined);
        await page.waitForTimeout(600);
        await capture.shot("the room filled: no more files can be chosen");
        await cancelPicker(capture);
      },
    },
    {
      id: "attachments-more",
      title: "The picker's other states: photos loading and failed; the system's own choosers; files read; Cancel",
      stories: ['spec/app/assistant/attachments.md, "Story: Choose files to attach"'],
      phone: selectedPhotos,
      async run(capture) {
        const { page } = capture;
        await seedFiles(capture, [
          { path: "Documents/minutes.txt", mimeType: "text/plain", size: 40, modified: 3 },
          { path: "Documents/interview.mp3", mimeType: "audio/mpeg", size: 4_000_000, modified: 4 },
          { path: "Documents/scan.pdf", mimeType: "application/pdf", size: 40_000_000, modified: 5 },
        ]);
        const letGo = () => capture.onPhone(() => { (globalThis as { listed?: () => void }).listed?.(); });
        await capture.onPhone((world) => { world.photos.listPermittedGate = () => new Promise<void>((resolve) => { (globalThis as { listed?: () => void }).listed = resolve; }); });
        await openChat(page);
        await openPicker(capture);
        await capture.shot("photos being read: placeholders");
        await capture.onPhone(pictured, pictures);
        await capture.onPhone((world) => { world.photos.listPermittedGate = undefined; });
        await letGo();
        await page.waitForTimeout(1500);
        await capture.shot("photos read");
        await control(page, "Close attachments").click();
        await capture.onPhone((world) => { world.photos.listPermittedGate = () => Promise.reject(new Error("The library could not be read")); });
        await openPicker(capture);
        await capture.shot("photos that could not be read, with Try again");
        await capture.onPhone((world) => { world.photos.listPermittedGate = undefined; });
        await control(page, "Try again").click();
        await page.waitForTimeout(1500);
        await capture.shot("Try again read them");
        const chooser = page.waitForEvent("filechooser");
        await control(page, "Choose photos").click();
        await (await chooser).setFiles({ name: "Receipt.webp", mimeType: "image/webp", buffer: Buffer.from(pictures[2]?.split(",")[1] ?? "", "base64") });
        await page.waitForTimeout(1500);
        await capture.shot("a photo the system's own chooser gave, chosen beside those listed");
        await control(page, "Clear").click();
        await control(page, "Choose more photos").click();
        await page.waitForTimeout(1500);
        await capture.shot("Choose more photos: Android's own chooser answered, the whole library allowed");
        await control(page, "Files").click();
        await page.waitForTimeout(1200);
        await capture.shot("the files tab at its top: the volumes");
        await control(page, "Internal storage").click({ timeout: 3000 }).catch(() => undefined);
        await control(page, "Documents").click();
        await page.waitForTimeout(1000);
        await capture.shot("a folder: a recording and a file too big to go cannot be chosen");
        await control(page, "Search files", "searchbox").fill("min");
        await page.waitForTimeout(1200);
        await capture.shot("files found by a search in this folder");
        await control(page, "Parent folder").click();
        await page.waitForTimeout(1200);
        await capture.shot("Parent folder goes up, the search reset");
        await capture.onPhone((world) => { world.files.selectedByPicker = "Documents/minutes.txt"; });
        await control(page, "Choose files").click();
        await page.waitForTimeout(1500);
        await capture.shot("a file the system's own chooser gave, staged");
        await capture.onPhone((world) => { world.files.access = "denied"; });
        await away(page);
        await page.waitForTimeout(1000);
        await capture.shot("file access taken away: the listing dropped, what was chosen kept");
        await control(page, "Clear").click();
        await page.waitForTimeout(600);
        await capture.shot("Clear: nothing chosen");
        await control(page, "Close attachments").click();
        await page.waitForTimeout(800);
        await capture.shot("Cancel closed the picker: nothing attached");
      },
    },
    {
      id: "attachments-refused",
      title: "Files that cannot go are named, files still being read when I cancel are not attached, and the room left",
      stories: ['spec/app/assistant/attachments.md, "Story: Choose files to attach"'],
      phone: fullPhotos,
      async run(capture) {
        const { page } = capture;
        await seedFiles(capture, ["plan.txt", "letter.txt", "budget.txt"].map((name) => ({ path: `Documents/${name}`, mimeType: "text/plain", size: 10, modified: 3 })));
        await capture.onPhone(pictured, pictures);
        await openChat(page);
        await openPicker(capture);
        await control(page, "Harbour at dusk.webp").click();
        await capture.onPhone((world) => { world.photos.rows.splice(0, 1); });
        await control(page, "Attach selected files").click();
        await page.waitForTimeout(2500);
        await capture.shot("a chosen photo gone from the phone: named, and not attached");
        await control(page, "Close attachments").click({ timeout: 4000 }).catch(() => undefined);
        await capture.onPhone(pictured, pictures);
        await openPicker(capture);
        await control(page, "Keys on the desk.webp").click();
        const photo = await page.evaluateHandle(() => {
          const gate: { release?: () => void } = {};
          const native = (globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } }).Capacitor;
          const ask = native.nativePromise;
          native.nativePromise = async (plugin, method, options) => {
            const answer = ask.call(native, plugin, method, options);
            if (plugin === "AlphaPhotos" && method === "readPermitted") {
              native.nativePromise = ask;
              await new Promise<void>((resolve) => { gate.release = resolve; });
            }
            return answer;
          };
          return gate;
        });
        await control(page, "Attach selected files").click();
        await page.waitForFunction((pending) => !!pending.release, photo);
        await capture.shot("the chosen files being read: the picker waits, Cancel stays");
        await control(page, "Close attachments").click();
        await control(page, "Close attachments").waitFor({ state: "detached" });
        await photo.evaluate((pending) => pending.release?.());
        await page.waitForTimeout(1500);
        if (await control(page, "Remove Keys on the desk.webp").isVisible()) throw new Error("A cancelled read attached its photo");
        await capture.shot("cancelled while they were read: nothing attached");
        await openPicker(capture);
        for (const name of ["Harbour at dusk.webp", "Keys on the desk.webp"]) await control(page, name).click();
        await control(page, "Attach selected files").click();
        await control(page, "Close attachments").waitFor({ state: "detached" });
        await page.waitForTimeout(800);
        await capture.shot("every file went: the picker closed, two photos waiting in the draft");
        await openPicker(capture);
        for (const name of ["Nopa dinner.webp", "Park picnic.webp", "Lease page one.webp"]) await control(page, name).click({ timeout: 3000 }).catch(() => undefined);
        await page.waitForTimeout(800);
        await capture.shot("two already in the draft: room for two more, a third cannot be chosen");
        await control(page, "Attach selected files").click();
        await page.waitForTimeout(2500);
        await capture.shot("four files in the draft, the most a message takes");
        await control(page, "Chat actions").click();
        await page.waitForTimeout(600);
        await capture.shot("with four files Attach media is not offered");
      },
    },
    {
      id: "attachments-system",
      title: "Photos the system's chooser gave with the library denied: a type made to fit, a video refused",
      stories: ['spec/app/assistant/attachments.md, "Story: Choose files to attach"'],
      phone: photosDenied,
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await openPicker(capture);
        await capture.shot("the library denied: Allow photos access, and Choose photos without it");
        const chooser = page.waitForEvent("filechooser");
        await control(page, "Choose photos").click();
        await (await chooser).setFiles([
          { name: "Floor plan.svg", mimeType: "image/svg+xml", buffer: Buffer.from("<svg xmlns='http://www.w3.org/2000/svg' width='600' height='400'><rect width='600' height='400' fill='#cde'/><rect x='80' y='60' width='200' height='140' fill='#fff'/></svg>") },
          { name: "Clip.mp4", mimeType: "video/mp4", buffer: Buffer.from("not a photo") },
        ]);
        await page.waitForTimeout(1500);
        await capture.shot("staged without access to the library: what the system gave");
        await control(page, "Attach selected files").click();
        await page.waitForTimeout(2500);
        await capture.shot("attached: the video named as one that cannot go");
        const close = control(page, "Close attachments");
        if (await close.isVisible()) await close.click();
        await page.waitForTimeout(1000);
        await capture.shot("in the draft: the drawing made a JPEG that fits");
      },
    },
    {
      id: "attachments-next-page",
      title: "More photos: the next page being read, one that could not be read, and what stays of those listed and chosen",
      stories: ['spec/app/assistant/attachments.md, "Story: Choose files to attach"'],
      async run(capture) {
        const { page } = capture;
        const more = page.getByRole("dialog").filter({ hasText: "Attach" }).getByRole("button", { name: "More photos", exact: true });
        await capture.onPhone(pictured, pictures);
        await openChat(page);
        await openPicker(capture);
        await control(page, "Keys on the desk.webp").click();
        await more.scrollIntoViewIfNeeded();
        await page.waitForTimeout(800);
        await capture.shot("a photo chosen, and More photos at the end of the first page");
        await capture.onPhone((world) => { world.photos.listPermittedGate = () => new Promise<void>((_, refuse) => { (globalThis as { unread?: () => void }).unread = () => { refuse(new Error("The library could not be read")); }; }); });
        await more.click();
        await page.waitForTimeout(1500);
        await capture.shot("the next page being read: what shows of the photos already listed");
        await capture.onPhone(() => { (globalThis as { unread?: () => void }).unread?.(); });
        await page.waitForTimeout(1500);
        await capture.shot("the next page could not be read: Could not load photos, what was listed and chosen");
        await capture.onPhone((world) => { world.photos.listPermittedGate = undefined; });
        await control(page, "Try again").click();
        await page.waitForTimeout(1500);
        await capture.shot("Try again read: where the list stands, what was chosen");
        await cancelPicker(capture);
      },
    },
    {
      id: "attachments-empty",
      title: "Nothing to attach: no photos, an empty folder, a search that finds nothing, and a listing cut short at Android's 500",
      stories: ['spec/app/assistant/attachments.md, "Story: Choose files to attach"'],
      phone: (world) => {
        world.photos.rows.splice(0);
        world.files.stored.push({ volume: "primary", path: "Documents/Receipts", directory: true, mimeType: "", size: 0, modified: world.files.now });
        for (let at = 1; at <= 620; at += 1) world.files.stored.push({ volume: "primary", path: `Documents/scan ${String(at)}.txt`, directory: false, mimeType: "text/plain", size: 10, modified: at });
      },
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await openPicker(capture);
        await shows(page, "No photos");
        await capture.shot("a phone with no photos: No photos");
        await capture.onPhone(pictured, pictures);
        await page.waitForTimeout(1500);
        await pickerSearch(page, "photos", "zebra");
        await shows(page, "No matches");
        await capture.shot("a search that finds no photo, with full access: No matches");
        await pickerSearch(page, "photos", "");
        await control(page, "Files").click();
        await control(page, "Documents").click();
        await pickerSearch(page, "files", "zebra");
        await shows(page, "No matches");
        await capture.shot("a search that finds no file: No matches");
        await pickerSearch(page, "files", "scan");
        await page.getByText("Showing partial list", { exact: true }).scrollIntoViewIfNeeded();
        if (await page.getByRole("button", { name: /^scan \d+\.txt$/ }).count() !== 500) throw new Error("Unexpected truncated search size");
        await capture.shot("a search that found more than 500: Showing partial list");
        await pickerSearch(page, "files", "");
        await control(page, "Receipts").click();
        await shows(page, "Empty folder");
        await capture.shot("an empty folder: Empty folder");
        await cancelPicker(capture);
      },
    },
    {
      id: "attachments-changed",
      title: "A file that changed as it was tapped, more photos than there is room for, and an owner that cannot be verified",
      stories: ['spec/app/assistant/attachments.md, "Story: Choose files to attach"'],
      phone: selectedPhotos,
      async run(capture) {
        const { page } = capture;
        await seedFiles(capture, [{ path: "Documents/minutes.txt", mimeType: "text/plain", size: 40, modified: 3 }]);
        await openChat(page);
        await openPicker(capture);
        const chooser = page.waitForEvent("filechooser");
        await control(page, "Choose photos").click();
        const bytes = Buffer.from(pictures[2]?.split(",")[1] ?? "", "base64");
        await (await chooser).setFiles(["One", "Two", "Three", "Four", "Five", "Six"].map((name) => ({ name: `${name}.webp`, mimeType: "image/webp", buffer: bytes })));
        await page.waitForTimeout(1500);
        await capture.shot("six chosen in the system's own chooser: Choose up to 4 files, the first four staged");
        await control(page, "Clear").click();
        await control(page, "Files").click();
        await page.waitForTimeout(1200);
        await control(page, "Documents").click();
        await page.waitForTimeout(1200);
        await capture.onPhone((world) => {
          const file = world.files.stored.find(({ path: at }) => at === "Documents/minutes.txt");
          if (file !== undefined) Object.assign(file, { modified: 99, size: 41 });
        });
        await control(page, "minutes.txt").click();
        await page.waitForTimeout(1500);
        await capture.shot("a file that changed as it was tapped: This file changed. Select it again");
        await control(page, "Close attachments").click();
        await page.waitForTimeout(800);
        await seenAs(page, "hidden");
        await page.route("**/agent/api/auth/me", (route) => route.fulfill({ status: 503, json: { error: "starting" } }));
        await seenAs(page, "visible");
        await control(page, "Chat actions").click();
        await control(page, "Attach media", "menuitem").click();
        await shows(page, "Couldn’t verify owner");
        if (await control(page, "Close attachments").isVisible()) throw new Error("The picker opened without an owner");
        await capture.shot("the owner cannot be verified: the picker does not open, Couldn’t verify owner");
      },
    },
    {
      id: "attachments-contact",
      title: "Files reviewed for a Contact: the picker over the card, the Contact's own draft, leaving the card",
      stories: ['spec/app/assistant/attachments.md, "Story: Choose files to attach"'],
      phone: (world) => {
        world.photos.access = { scope: "full", images: "full", videos: "denied" };
      },
      async run(capture) {
        const { page, world } = capture;
        await capture.onPhone(pictured, pictures);
        await tile(page, "Phone");
        await control(page, "Contacts", "tab").click();
        const anasCard = async () => {
          await control(page, "Ana Torres").click();
          await page.getByRole("group", { name: "Contact details" }).waitFor();
          await page.waitForTimeout(800);
        };
        await anasCard();
        await openPicker(capture);
        await capture.shot("the picker over Ana's card");
        await control(page, "Close attachments").click();
        await page.waitForTimeout(800);
        await capture.shot("cancelled: the same card");
        await openPicker(capture);
        await control(page, "Harbour at dusk.webp").click();
        await control(page, "Attach selected files").click();
        await control(page, "Close attachments").waitFor({ state: "detached" });
        await page.waitForTimeout(1200);
        await capture.shot("accepted: the conversation raised over Ana's card, the photo in her own draft");
        await control(page, "Minimize chat").click();
        await capture.press("back");
        await page.waitForTimeout(800);
        await anasCard();
        await page.waitForTimeout(600);
        await control(page, "Open Alpha").click({ timeout: 5000 }).catch(() => undefined);
        await page.waitForTimeout(1000);
        await capture.shot("the card left and opened again: the reviewed photo retired");
        await control(page, "Minimize chat").click({ timeout: 3000 }).catch(() => undefined);
        await openPicker(capture);
        await control(page, "Keys on the desk.webp").click();
        await control(page, "Attach selected files").click();
        await control(page, "Close attachments").waitFor({ state: "detached" });
        await page.waitForTimeout(1200);
        await page.getByRole("textbox", { name: "Ask Alpha" }).filter({ visible: true }).fill("Are these the keys Ana means?");
        world.ask.nextReplyChunks = ["Yes, those are the keys on Ana's desk."];
        await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
        await shows(page, "those are the keys on Ana's desk.");
        await capture.shot("sent with the Contact's photo and answered");
      },
    },
    {
      id: "drafts",
      title: "Retry a failed save and keep both copies when another window has written meanwhile",
      stories: [
        'spec/app/assistant/composer.md, "Story: Keep what I am writing"',
        'spec/app/assistant/composer.md, "Story: Keep both my text and the saved copy"',
        'spec/app/assistant/composer.md, "Story: Write in the conversation showing"',
      ],
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        const first = "Remind me to call the landlord about the";
        await write(page, first);
        await savedDraft(page, first);
        await capture.shot("a draft being written");
        await capture.onPhone((world) => {
          world.ask.beforeDraftExchange = () => Promise.reject(new Error("storage full"));
        });
        const edited = first + " heating";
        await write(page, edited);
        await draftCard(page, "Alpha cannot keep your draft");
        if (await field(page).inputValue() !== edited) throw new Error("A failed write lost the edit");
        await capture.shot("The unsaved edit remains in the field while the conversation offers Try again");
        await competingDraft(capture, 99, "A copy saved on another screen");
        await control(page, "Try again").click();
        const both = "A copy saved on another screen\n" + edited;
        await savedDraft(page, both);
        await capture.shot("Retry keeps the other copy above my words without asking me to pick one");
        await competingDraft(capture, 120, "Yet another copy");
        await write(page, both + " and mine");
        const joined = "Yet another copy\n" + both + " and mine";
        await savedDraft(page, joined);
        if (capture.world.ask.said.length) throw new Error("Conflict resolution sent the draft");
        await capture.shot("A second conflict keeps all the words in the composer until I send");
        await control(page, "Send").click();
        await shows(page, "You said: Yet another copy");
        const asked = [...capture.world.ask.said];
        if (asked.length !== 1 || asked[0] !== joined) throw new Error("The joined draft did not go exactly once");
        await capture.shot("My Send asks once with the joined draft");
      },
    },
    {
      id: "draft-damaged",
      title: "A damaged draft recovered on my word",
      stories: ['spec/app/assistant/composer.md, "Story: Keep what I am writing"'],
      phone: (world) => {
        world.ask.drafts.set(JSON.stringify([world.notes.ownerIdentity, world.notes.owner, null, null]), "{ not a draft");
      },
      async run(capture) {
        const { page } = capture;
        await draftCard(page, "Your saved draft is damaged");
        await capture.shot("The damaged slot raises the conversation with a Discard choice");
        await control(page, "Discard").click();
        await control(page, "Discard").waitFor({ state: "hidden" });
        if (await field(page).inputValue() !== "") throw new Error("The recovered composer is not empty");
        await capture.onPhone((phone) => {
          if (phone.ask.drafts.has(JSON.stringify([phone.notes.ownerIdentity, phone.notes.owner, null, null]))) throw new Error("The damaged bytes survived Discard");
        });
        await capture.shot("Discard leaves an empty composer");
      },
    },
    {
      id: "draft-unreadable",
      title: "A draft the phone cannot read, read again",
      stories: ['spec/app/assistant/composer.md, "Story: Keep what I am writing"'],
      phone: (world) => {
        const drafts = world.ask.drafts;
        drafts.set(JSON.stringify([world.notes.ownerIdentity, world.notes.owner, null, null]), JSON.stringify({ revision: 3, text: "Ask Priya about the lease", sending: false }));
        world.ask.draftReadsFail = true;
      },
      async run(capture) {
        const { page } = capture;
        await draftCard(page, "Alpha cannot open your draft");
        await capture.shot("After repeated read failures the conversation offers Try again");
        await capture.onPhone((world) => {
          world.ask.draftReadsFail = false;
        });
        await control(page, "Try again").click();
        await savedDraft(page, "Ask Priya about the lease");
        await capture.shot("The original saved text is back in the field");
      },
    },
    {
      id: "draft-earlier",
      title: "A draft the earlier Alpha kept, taken over once",
      stories: ['spec/app/assistant/composer.md, "Story: Keep what I am writing"'],
      phone: (world) => {
        const binding = JSON.stringify(["https://device.alpha.invalid", "agent-owner", "agent-owner", null]);
        world.platform.earlier.set("assistant-draft:v1:039dd221f50d21fa406e39f3ab8c7de4be43a629d408fda760076a237af670b4", JSON.stringify({ version: 1, binding, revision: "r1", text: "Half a thought from before the update" }));
      },
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await page.waitForTimeout(1500);
        await capture.shot("the earlier Alpha's draft, taken into the composer");
      },
    },
    {
      id: "drafts-per-conversation",
      title: "Each conversation keeps its own draft, and a lost conversation's draft moves to a new chat",
      stories: ['spec/app/assistant/composer.md, "Story: Write in the conversation showing"'],
      world(world) {
        world.ask.kept.set("c1", { roomId: "r1", title: "Weekend in Big Sur", messages: [{ id: "w1", role: "assistant", text: "Two cabins are free: Deetjen's and Glen Oaks." }] });
        world.ask.kept.set("c2", { roomId: "r2", title: "Dinner with Priya", messages: [{ id: "d1", role: "assistant", text: "Nopa has a table at 7:30." }] });
        world.ask.opened = 2;
      },
      phone: keptDrafts,
      async run(capture) {
        const { page, world } = capture;
        const restore = (title: string) => restoreConversation(capture, title);
        await restore("Weekend in Big Sur");
        const bigSur = "Book Glen Oaks for Friday and";
        const dinner = "Move it to 8";
        await write(page, bigSur);
        await savedDraft(page, bigSur, "c1", "r1");
        await capture.shot("a draft in the Big Sur conversation");
        await restore("Dinner with Priya");
        await capture.shot("the Priya conversation: its own empty composer");
        if (await field(page).inputValue() !== "") throw new Error("Priya inherited the Big Sur draft");
        await write(page, dinner);
        await savedDraft(page, dinner, "c2", "r2");
        await restore("Weekend in Big Sur");
        await savedDraft(page, bigSur, "c1", "r1");
        await capture.shot("back in Big Sur: its draft as I left it");
        world.ask.kept.delete("c1");
        await agentActivity(capture);
        await control(page, "Restore conversation: Dinner with Priya").waitFor();
        await page.waitForTimeout(1500);
        await capture.shot("the list no longer has Big Sur");
        await capture.press("home");
        await openChat(page);
        await savedDraft(page, bigSur);
        await capture.shot("The vanished conversation leaves its text in a new chat");
        await restore("Dinner with Priya");
        const restoredDinner = await field(page).inputValue();
        await capture.shot("Priya's existing conversation after another chat vanished");
        if (restoredDinner !== dinner) throw new Error("The draft from the vanished conversation crossed into Priya’s existing conversation");
        await savedDraft(page, dinner, "c2", "r2");
        await restarted(capture);
        await openChat(page);
        await savedDraft(page, dinner, "c2", "r2");
        await capture.shot("Priya's conversation keeps its own draft through a restart");
        await agentActivity(capture);
        await control(page, "New conversation").click();
        await page.waitForTimeout(1500);
        await capture.shot("New conversation: an empty composer, Priya's draft left with hers");
        await write(page, "What's the weather this weekend?");
        await control(page, "Send").click();
        await page.waitForTimeout(3000);
        await capture.shot("a message written in a new chat lands in the conversation made for it");
        const owner = async (agent: string, identity: string) => {
          Object.assign(world.notes, { owner: agent, ownerIdentity: identity });
          await capture.onPhone((phone, named) => {
            const [one, who] = named as [string, string];
            Object.assign(phone.notes, { owner: one, ownerIdentity: who });
          }, [agent, identity]);
          await away(page);
          await page.waitForTimeout(2500);
        };
        await owner("agent-ana", "cloud-ana");
        if (await field(page).inputValue() !== "") throw new Error("A draft was visible to a different owner");
        await capture.shot("another owner's session: nothing I wrote is shown");
        await owner("agent-owner", "cloud-owner");
        await capture.shot("my own session again: the new chat's draft in its slot as I left it");
        await restore("Dinner with Priya");
        await savedDraft(page, dinner, "c2", "r2");
        await capture.shot("Priya's own draft after returning to the original owner");
      },
    },
    {
      id: "draft-restart",
      title: "A draft kept through a restart",
      device: "browser",
      stories: ['spec/app/assistant/composer.md, "Story: Keep what I am writing"'],
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await write(page, "Remind me to call the landlord about the heating");
        await page.waitForTimeout(2000);
        await capture.shot("a draft being written");
        await page.reload();
        await capture.home();
        await page.waitForTimeout(1500);
        await capture.shot("after a restart: Home");
        await openChat(page);
        await page.waitForTimeout(1000);
        await capture.shot("the draft is back as I left it");
      },
    },
    {
      id: "draft-may-have-gone",
      title: "A message that may already have been sent waits for review",
      stories: [
        'spec/app/assistant/composer.md, "Story: Keep both my text and the saved copy"',
        'spec/app/assistant/composer.md, "Story: Keep what I am writing"',
      ],
      phone: sendingDraft,
      async run(capture) {
        const { page } = capture;
        await draftCard(page, "This may already have been sent");
        await capture.shot("a message that may have been sent, offered for review");
        await control(page, "Check again").click();
        await draftCard(page, "This may already have been sent");
        await capture.shot("Checking again cannot resolve a send without a receipt");
        await control(page, "Put back in the field").click({ timeout: 60_000 });
        await savedDraft(page, "Book the table at Nopa for eight");
        if (capture.world.ask.said.length) throw new Error("Putting the message back sent it");
        await capture.shot("The message is back in the field, unsent and unmarked");
      },
    },
    {
      id: "draft-may-have-gone-keep",
      title: "A message that may already have been sent, and my own text kept over it",
      stories: ['spec/app/assistant/composer.md, "Story: Keep both my text and the saved copy"'],
      phone: sendingDraft,
      async run(capture) {
        const { page } = capture;
        await draftCard(page, "This may already have been sent");
        const current = "Never mind the table, ask about Friday";
        await write(page, current);
        await capture.shot("my own text beside the message under review");
        await control(page, "It was sent").click();
        await savedDraft(page, current);
        if (capture.world.ask.said.length) throw new Error("Settling the message sent it again");
        await capture.shot("Confirming it was sent keeps only my new text");
      },
    },
    {
      id: "draft-settled",
      title: "A restart settles a recorded message by its send key and keeps an uncertain message for review",
      stories: ['spec/app/assistant/composer.md, "Story: Keep both my text and the saved copy"'],
      phone: keptDrafts,
      world(world) {
        world.ask.kept.set("c1", { roomId: "r1", title: "Dinner with Priya", messages: [{ id: "d1", role: "assistant", text: "Nopa has a table at 7:30." }] });
        world.ask.kept.set("c2", { roomId: "r2", title: "Weekend in Big Sur", messages: [{ id: "w1", role: "assistant", text: "Two cabins are free." }] });
        world.ask.opened = 2;
      },
      async run(capture) {
        const { page, world } = capture;
        const recorded = "Book the 7:30 at Nopa";
        const missing = "And a quiet corner";
        await restoreConversation(capture, "Dinner with Priya");
        await interruptedDraft(capture, recorded, "unanswered");
        await openChat(page);
        await savedDraft(page, "", "c1", "r1");
        await shows(page, recorded);
        await capture.shot("History matched the send key and cleared the mark");
        await interruptedDraft(capture, missing, "unheard");
        await draftCard(page, "This may already have been sent");
        await capture.shot("Missing from history, the second message waits for my decision");
        await control(page, "Put back in the field").click();
        await savedDraft(page, missing, "c1", "r1");
        if (world.ask.said.length !== 1 || world.ask.said[0] !== recorded || world.ask.unheard.length !== 1) throw new Error("A restart posted a message again");
        await capture.shot("I put the second message back without sending it");
      },
    },
    {
      id: "dock",
      title: "Drag Ask Alpha: the sheet at a height, full screen, the bar, the pill",
      stories: [
        'spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it"',
        'spec/app/assistant/dock.md, "Story: Keep the app\'s screen while Ask Alpha rests"',
        'spec/app/assistant/dock.md, "Story: Type without losing the composer"',
      ],
      async run(capture) {
        const { page } = capture;
        const drag = async (from: { x: number; y: number }, to: number) => {
          await page.mouse.move(from.x, from.y);
          await page.mouse.down();
          for (let step = 1; step <= 12; step += 1) await page.mouse.move(from.x, from.y + ((to - from.y) * step) / 12);
          await page.waitForTimeout(120);
          await page.mouse.up();
          await page.waitForTimeout(800);
        };
        const mark = async () => {
          const box = await control(page, "Open conversation").boundingBox();
          if (box === null) throw new Error("Ask Alpha shows no mark");
          return { x: box.x + box.width / 2, y: box.y + box.height / 2 };
        };
        const header = async () => {
          const box = await control(page, "Minimize chat").boundingBox();
          if (box === null) throw new Error("the sheet shows no header");
          return { x: 195, y: box.y + box.height / 2 };
        };
        await drag(await mark(), 420);
        await capture.shot("the sheet dragged up to a height between the zones");
        await drag(await header(), 30);
        await capture.shot("dragged to the top: the full screen");
        await control(page, "Shrink chat").click();
        await page.waitForTimeout(800);
        await capture.shot("Shrink returns to the height the sheet was left at");
        await drag(await header(), 835);
        await capture.shot("dragged to the floor: back on the bar");
        const bar = await control(page, "Open conversation").boundingBox();
        if (bar !== null) await drag({ x: 300, y: bar.y + bar.height / 2 }, bar.y + 90);
        await control(page, "Show Ask Alpha").waitFor();
        await capture.shot("the bar pulled down tucks into the pill");
        await tile(page, "Calendar");
        await page.locator('[data-alpha-view="Calendar"]').waitFor();
        await capture.shot("inside Calendar Ask Alpha stays stowed");
        await control(page, "Show Ask Alpha").click();
        await control(page, "Type").waitFor();
        await capture.shot("a tap brings back Calendar's compact controls");
        await control(page, "Type").click();
        await capture.shot("Type raises the whole bar to type in");
        await field(page).fill("Move my 3 PM to tomorrow");
        await capture.shot("typing over Calendar");
        await page.setViewportSize({ width: 390, height: 520 });
        await page.waitForTimeout(800);
        await capture.shot("Calendar and the composer in a browser viewport resized to 390 × 520");
        await page.setViewportSize({ width: 390, height: 844 });
        await page.waitForTimeout(800);
        const again = control(page, "Type");
        if (await again.isVisible()) await again.click();
        await drag(await mark(), 400);
        await control(page, "Minimize chat").waitFor();
        await capture.shot("swiped up from typing: the sheet opens");
        await field(page).fill("");
        await control(page, "Minimize chat").click();
        await control(page, "Type").waitFor();
        await capture.shot("minimizing the sheet rests Ask Alpha over Calendar again");
        await capture.press("home");
        await tile(page, "Browser");
        await page.waitForTimeout(1500);
        await capture.shot("Browser with its own bar and Ask Alpha");
        const browserMark = await mark();
        await drag(browserMark, browserMark.y + 90);
        await control(page, "Show Ask Alpha").waitFor();
        await capture.shot("Browser's bar swiped down tucks Ask Alpha into the pill");
      },
    },
    {
      id: "sensitive-screen",
      title: "A sensitive screen sends nothing",
      stories: [
        'spec/app/assistant/context.md, "Story: Tell my agent what my screen shows, and nothing more"',
        'spec/app/assistant/index.md, "Story: Tell the agent what I am looking at"',
      ],
      async run(capture) {
        const { page } = capture;
        await capture.open("Settings");
        await control(page, "General").click();
        await control(page, /Carrier/).click();
        await page.waitForTimeout(1500);
        await capture.shot("Carrier and SIM, a sensitive screen");
        await control(page, "Type").click();
        await field(page).fill("my SIM PIN is 1234");
        await capture.shot("Send stays disabled over a sensitive screen");
        await control(page, "Open conversation").click().catch(() => undefined);
        await page.waitForTimeout(1000);
        await capture.shot("the sheet marks the screen private");
      },
    },
    {
      id: "app-context",
      title: "Asking about what an app shows: Browser, Maps, Inbox, Files",
      stories: [
        'spec/app/assistant/context.md, "Story: Let my agent read the page I have open in Browser"',
        'spec/app/assistant/context.md, "Story: Let my agent see what Maps shows when I ask about it"',
        'spec/app/assistant/context.md, "Story: Keep reviewed email and voice-note context out of my request words"',
        'spec/app/assistant/index.md, "Story: Tell the agent what I am looking at"',
      ],
      async run(capture) {
        const { page } = capture;
        const askHere = async (text: string, label: string) => {
          const type = control(page, "Type");
          if (await type.isVisible()) await type.click();
          await field(page).click();
          await field(page).fill(text);
          await control(page, "Send").click();
          await shows(page, `You said: ${text}`);
          await capture.shot(label);
          await control(page, "Minimize chat").click();
          await capture.press("home");
        };
        await capture.open("Browser");
        await page.getByRole("button", { name: /^Edit address|^Search or type address/ }).first().click();
        await page.getByLabel("Address", { exact: true }).fill("https://www.nopa.com/");
        await page.getByLabel("Address", { exact: true }).press("Enter");
        await page.waitForTimeout(2500);
        await capture.shot("Browser with a page open");
        await askHere("Summarize this page", "asked about the page in Browser");
        await capture.open("Maps");
        await page.waitForTimeout(2500);
        await capture.shot("Maps showing where I am");
        await askHere("What is near me?", "asked about what Maps shows");
        await tile(page, "Inbox");
        await page.getByRole("button").filter({ hasText: "Dinner Friday?" }).first().click();
        await page.waitForTimeout(1500);
        await capture.shot("a mail open in Inbox");
        await openMailAskAlpha(page);
        await page.waitForTimeout(1000);
        await capture.shot("asked first whether to share the email with Alpha");
        await page.getByRole("dialog").or(page.getByRole("alertdialog")).last().getByRole("button", { name: "Add to chat", exact: true }).click();
        await field(page).waitFor();
        await capture.shot("the reviewed email attached beside a suggested question");
        await field(page).fill("Should I bring anything on Friday?");
        await control(page, "Send").click();
        await shows(page, "You said: Should I bring anything on Friday?");
        await capture.shot("only my words in my message, the email beside them");
      },
    },
    {
      id: "browser-context",
      title: "Asking about the Browser page: an ordinary tab, a private tab, and with the page share off",
      stories: ['spec/app/assistant/context.md, "Story: Let my agent read the page I have open in Browser"'],
      async run(capture) {
        const { page, world } = capture;
        const go = async (address: string) => {
          await page.getByRole("button", { name: /^Edit address|^Search or type address/ }).first().click();
          await page.getByLabel("Address", { exact: true }).fill(address);
          await page.getByLabel("Address", { exact: true }).press("Enter");
          await page.waitForTimeout(2500);
        };
        const ask = async (text: string, reply: string, label: string) => {
          world.ask.nextReplyChunks = [reply];
          const type = control(page, "Type");
          if (await type.isVisible()) await type.click();
          await write(page, text);
          await control(page, "Send").click();
          await shows(page, reply);
          await capture.shot(label);
          await control(page, "Minimize chat").click();
        };
        await capture.open("Browser");
        await go("https://www.nopa.com/");
        await ask("Summarize this page", "Nopa is a restaurant on Divisadero; the page lists its hours and a reservations link.", "an ordinary tab: the agent answers from the page");
        await page.getByRole("button", { name: "Menu", exact: true }).click();
        await page.getByRole("button", { name: "New private tab", exact: true }).click();
        await page.getByLabel("Address", { exact: true }).fill("enclave.example/keys-in-hardware");
        await page.getByLabel("Address", { exact: true }).press("Enter");
        await page.waitForTimeout(2500);
        await capture.shot("a private tab open in Browser");
        await ask("Summarize this page", "No page came with your message, so I can't see what is open.", "a private tab: no page goes with the question");
        await capture.press("home");
        await capture.open("Settings");
        await page.getByRole("button", { name: /Privacy/i }).click();
        const share = page.getByRole("switch", { name: /^Browser page for Alpha/ }).first();
        await share.scrollIntoViewIfNeeded();
        await share.click();
        await page.waitForTimeout(800);
        await capture.shot("Browser page for Alpha turned off in Privacy");
        await capture.press("home");
        await capture.open("Browser");
        await page.getByRole("button", { name: /^Tabs\b/ }).first().click();
        await page.getByRole("button", { name: /Nopa|nopa/ }).first().click().catch(() => undefined);
        await page.waitForTimeout(1500);
        await ask("What are their hours?", "No page came with your message, so I can't see what is open.", "with the page share off, an ordinary tab sends no page either");
      },
    },
    {
      id: "location",
      title: "Location for Alpha: on, a question about what is near, then off",
      stories: ['spec/app/assistant/context.md, "Story: Let my agent know where I am when I allow it"'],
      async run(capture) {
        const { page, world } = capture;
        const privacy = async () => {
          await capture.open("Settings");
          await page.getByRole("button", { name: /Privacy/i }).click();
          const location = page.getByRole("switch", { name: /^Location for Alpha/ }).first();
          await location.scrollIntoViewIfNeeded();
          return location;
        };
        const location = await privacy();
        if ((await location.getAttribute("aria-checked")) !== "true") await location.click();
        await page.waitForTimeout(800);
        await capture.shot("Location for Alpha on");
        await capture.press("home");
        await openChat(page);
        world.ask.nextReplyChunks = [`Blue Bottle is the closest good coffee, a short walk away.\n${card({ kind: "place", place: blueBottle, attribution })}`];
        await send(page, "Where can I get coffee near me?");
        await shows(page, "a short walk away");
        await capture.shot("near me, with my location told: a place close by");
        await control(page, "Minimize chat").click();
        await capture.press("home");
        const off = await privacy();
        await off.click();
        await page.waitForTimeout(800);
        await capture.shot("Location for Alpha off");
        await capture.press("home");
        await openChat(page);
        world.ask.nextReplyChunks = ["I don't know where you are right now. Which neighborhood should I look in?"];
        await send(page, "Where can I get coffee near me?");
        await shows(page, "I don't know where you are");
        await capture.shot("near me, with location off: the agent asks where");
      },
    },
    {
      id: "offers",
      title: "What an app hands Ask Alpha: a readable file it shows, a photo, and an offer dropped when the screen changes",
      stories: [
        'spec/app/assistant/context.md, "Story: Tell my agent what my screen shows, and nothing more"',
        'spec/app/assistant/composer.md, "Story: Attach, quote and edit again"',
      ],
      phone: withBrief,
      async run(capture) {
        const { page } = capture;
        await previewBrief(capture, 1000);
        await capture.shot("a readable text file open in Files");
        await control(page, "Type").click();
        await answersFrom(capture, aboutFile);
        await write(page, "What does this say?");
        await control(page, "Send").click();
        await shows(page, "came with your message");
        await page.waitForTimeout(1500);
        await capture.shot("asked while Files shows it: the file went with the turn, the reply quotes its words");
        await answersFrom(capture, aboutFile);
        await write(page, "And the second line?");
        await control(page, "Send").click();
        await page.waitForTimeout(2500);
        await capture.shot("each turn takes the file again; it never enters the typed draft");
        await control(page, "Minimize chat").click().catch(() => undefined);
        await capture.press("home");
        await capture.open("Photos");
        await control(page, "Camera.jpg").click();
        await page.waitForTimeout(1000);
        await openChat(page);
        await page.waitForTimeout(1500);
        await capture.shot("Ask Alpha raised over a photo open in Photos: no photo is offered");
        await control(page, "Minimize chat").click();
        await capture.press("home");
        await capture.open("Calendar");
        await page.waitForTimeout(1000);
        await openChat(page);
        await page.waitForTimeout(800);
        await capture.shot("Calendar after Photos: nothing offered either");
      },
    },
    {
      id: "offers-photo",
      title: "Photos' own Ask Alpha puts the photo in the draft, a second one takes its place",
      stories: ['spec/app/assistant/composer.md, "Story: Attach, quote and edit again"'],
      async run(capture) {
        const { page } = capture;
        const handOver = async (name: string) => {
          await capture.open("Photos");
          await page.waitForTimeout(1500);
          await control(page, name).click();
          await page.waitForTimeout(1200);
          await control(page, "Photo actions").click();
          await control(page, "Ask Alpha", "menuitem").click();
          await page.waitForTimeout(1500);
        };
        await capture.onPhone(pictured, pictures);
        await handOver("Harbour at dusk.webp");
        await capture.shot("the photo handed to Ask Alpha waits as a chip in the draft");
        await field(page).fill("Where was this taken?");
        await page.waitForTimeout(800);
        await control(page, "Minimize chat").click();
        await capture.press("home");
        await openChat(page);
        await page.waitForTimeout(800);
        await capture.shot("on Home: the photo's chip still waits wherever the draft can be sent");
        await control(page, "Minimize chat").click();
        await handOver("Keys on the desk.webp");
        await capture.shot("a second photo took the first one's place, my words as they were");
        await control(page, "Minimize chat").click();
        await capture.press("home");
        await openChat(page);
        await page.locator("button[aria-label^='Remove ']").filter({ visible: true }).last().click();
        await page.waitForTimeout(600);
        await capture.shot("the photo removed from the draft");
      },
    },
    {
      id: "offers-capture",
      title: "A photo Alpha asked to take and I confirmed fills the draft's photo slot, waiting for my Send",
      stories: ['spec/app/assistant/composer.md, "Story: Attach, quote and edit again"'],
      world(world) {
        proposedTo(world, "take-photo", { type: "camera_capture_photo", lens: "back" }).cameraLibraryId = true;
      },
      phone: (world) => {
        world.camera.galleryVolume = "external_primary";
        world.photos.access = { scope: "full", images: "full", videos: "denied" };
        const taken = world.photos.rows.find((one) => one.id === "m:external_primary:i:1");
        const pass = world.photos.rows.find((one) => one.name === "Camera.jpg");
        if (taken !== undefined) Object.assign(taken, { owned: true, name: "Agent capture.jpg", revision: "agent-capture", image: pass?.image });
      },
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await proposes(capture, "Take a photo of my boarding pass", "take-photo");
        await capture.shot("the photo Alpha asks to take, to approve");
        await control(page, "Approve").click();
        await page.waitForTimeout(3000);
        await page.getByRole("region", { name: "Camera request" }).getByRole("button", { name: "Take photo", exact: true }).click();
        await page.waitForTimeout(4000);
        await control(page, "Open conversation").click({ timeout: 5000 }).catch(() => undefined);
        await page.waitForTimeout(1500);
        await capture.shot("taken: the photo in the draft's slot, or what the draft holds");
      },
    },
    {
      id: "offers-dropped",
      title: "What a view offered leaves when another view shows: a mail's question, a recording's transcript",
      stories: ['spec/app/assistant/composer.md, "Story: Attach, quote and edit again"'],
      async run(capture) {
        const { page } = capture;
        await attachDinnerMail(page);
        await capture.shot("the mail open in Inbox offered in the draft");
        await control(page, "Minimize chat").click();
        await capture.press("home");
        await page.waitForTimeout(800);
        await openChat(page);
        await page.waitForTimeout(800);
        await capture.shot("another view shows before Send: the mail's chip is gone, my words stay");
        await field(page).fill("");
        await control(page, "Minimize chat").click();
        await askAboutTranscript(capture);
        await capture.shot("the recording's transcript offered in the draft");
        await control(page, "Minimize chat").click().catch(() => undefined);
        await capture.press("home");
        await page.waitForTimeout(800);
        await openChat(page);
        await page.waitForTimeout(800);
        await capture.shot("another view shows before Send: the transcript's chip is gone");
      },
    },
    {
      id: "offers-once",
      title: "What a view offered and I removed or sent is not offered again by the same view",
      stories: ['spec/app/assistant/composer.md, "Story: Attach, quote and edit again"'],
      async run(capture) {
        const { page, world } = capture;
        await askAboutTranscript(capture);
        await page.locator("button[aria-label^='Remove ']").filter({ visible: true }).last().click();
        await page.waitForTimeout(800);
        await capture.shot("the transcript's chip removed");
        await field(page).fill("");
        await page.waitForTimeout(1200);
        await control(page, "Minimize chat").click();
        await page.waitForTimeout(800);
        await control(page, "Ask Alpha about this transcript").click();
        await page.waitForTimeout(2000);
        await capture.shot("asked about it again in the same view: not offered again, and nothing said");
        await capture.press("home");
        await capture.open("Notes");
        await control(page, "Open Design sync").click({ timeout: 4000 }).catch(() => undefined);
        await page.waitForTimeout(1500);
        await control(page, "Ask Alpha about this transcript").click();
        await page.waitForTimeout(1500);
        await capture.shot("the note opened again, another view: the transcript offered once more");
        world.ask.nextReplyChunks = ["Lock screen first."];
        await control(page, "Send").click();
        await shows(page, "Lock screen first.");
        await page.waitForTimeout(1500);
        await control(page, "Minimize chat").click();
        await page.waitForTimeout(800);
        await control(page, "Ask Alpha about this transcript").click();
        await page.waitForTimeout(2000);
        await capture.shot("sent, then asked about it again in the same view: whether it is offered again");
      },
    },
    {
      id: "shared-result",
      title: "A file shared with Ask Alpha while I have words of my own",
      stories: ['spec/app/assistant/composer.md, "Story: Attach, quote and edit again"'],
      phone: withBrief,
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await write(page, "Ask Priya whether Thursday still works");
        await page.waitForTimeout(1000);
        await capture.shot("my own words in the composer");
        await control(page, "Minimize chat").click();
        await handBrief(capture);
        await capture.shot("a file shared from Files: its chip beside my words, the words as I wrote them");
      },
    },
    {
      id: "shared-refused",
      title: "A shared file refused: four files already wait, a send is in hand, or a sent message is being edited",
      stories: ['spec/app/assistant/composer.md, "Story: Attach, quote and edit again"'],
      phone: withBrief,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone(pictured, pictures);
        await openChat(page);
        await send(page, "Plan a dinner party for six");
        await shows(page, "You said: Plan a dinner party for six");
        await fourWaiting(capture);
        await control(page, "Minimize chat").click();
        await handBrief(capture);
        await capture.shot("four files already wait: Alpha could not attach this file");
        await capture.press("home");
        await openChat(page);
        for (let left = 4; left > 0; left -= 1) await page.locator("button[aria-label^='Remove ']").filter({ visible: true }).last().click();
        await page.waitForTimeout(800);
        await write(page, "Make it vegetarian");
        await page.waitForTimeout(1500);
        await draftHeld(capture);
        await control(page, "Send").click();
        await page.waitForTimeout(800);
        await control(page, "Minimize chat").click();
        await handBrief(capture);
        await capture.shot("a send in hand: Alpha could not attach this file");
        await draftLetGo(page);
        await capture.press("home");
        await openChat(page);
        await page.waitForTimeout(3000);
        if (await control(page, "Send").isVisible()) await control(page, "Send").click();
        await shows(page, "You said: Make it vegetarian");
        await page.waitForTimeout(1500);
        await actionsOf(page, "Make it vegetarian");
        await control(page, "Edit and resend", "menuitem").click();
        await page.waitForTimeout(800);
        await capture.shot("a sent message being edited");
        await control(page, "Minimize chat").click();
        await handBrief(capture);
        await capture.shot("a sent message being edited: what becomes of a file shared then");
      },
    },
    {
      id: "shared-run-refused",
      title: "A workflow's run shared with Ask Alpha while four files already wait",
      stories: ['spec/app/assistant/composer.md, "Story: Attach, quote and edit again"'],
      world(world) {
        world.workflows.run = true;
      },
      async run(capture) {
        const { page } = capture;
        await capture.onPhone(pictured, pictures);
        await openChat(page);
        await fourWaiting(capture);
        await control(page, "Minimize chat").click();
        await capture.open("Workflows");
        await page.getByRole("list", { name: "Workflows" }).getByRole("button", { name: /^Monthly statement/ }).click();
        await page.getByRole("button", { name: "Finished execution" }).click();
        const details = page.getByRole("region", { name: "Run details" });
        await details.waitFor();
        await page.waitForTimeout(800);
        await page.getByRole("button", { name: "Ask Alpha", exact: true }).filter({ visible: true }).last().click();
        await page.waitForTimeout(1500);
        await capture.shot("four files already wait: Alpha couldn't add this run to the chat");
      },
    },
    {
      id: "transcript-beside-words",
      title: "A recording's transcript handed over while the composer holds my words",
      stories: ['spec/app/assistant/composer.md, "Story: Attach, quote and edit again"'],
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await write(page, "Ask Priya whether Thursday still works");
        await page.waitForTimeout(1000);
        await control(page, "Minimize chat").click();
        await askAboutTranscript(capture, 2000);
        await capture.shot("the transcript handed over beside my words: what the composer holds");
      },
    },
    {
      id: "context-file-withheld",
      title: "What Files shows that never goes with a question: a photo, a secret text, a file that changed; and an older agent",
      stories: ['spec/app/assistant/context.md, "Story: Tell my agent what my screen shows, and nothing more"'],
      world(world) {
        proposedTo(world, "older-agent", { type: "files_filter", kind: "pdf" });
      },
      phone: (world) => {
        world.files.stored.push({ volume: "primary", path: "Documents/code.txt", directory: false, mimeType: "text/plain", size: 32, modified: world.files.now });
        world.files.texts["Documents/code.txt"] = "Your verification code is 482913";
        world.files.stored.push({ volume: "primary", path: "Documents/brief.txt", directory: false, mimeType: "text/plain", size: 35, modified: world.files.now });
        world.files.texts["Documents/brief.txt"] = "Bring the tripod and two batteries.";
        world.files.stored.push({ volume: "primary", path: "Documents/beach.jpg", directory: false, mimeType: "image/jpeg", size: 900, modified: world.files.now });
      },
      async run(capture) {
        const { page, world } = capture;
        const listed = (name: string) => page.getByLabel("Listed").getByRole("button", { name, exact: true }).first();
        const ask = async (label: string, before?: () => Promise<void>) => {
          await page.getByRole("dialog", { name: "Preview" }).waitFor();
          await page.waitForTimeout(1200);
          await before?.();
          const type = control(page, "Type");
          if (await type.isVisible()) await type.click();
          await answersFrom(capture, aboutFile);
          await askAndMinimize(capture, "What does this say?", label);
        };
        await capture.onPhone((phone, bytes) => {
          const image = phone.files.stored.find((one) => one.path === "Documents/beach.jpg");
          phone.files.texts["Documents/beach.jpg"] = atob(bytes as string);
          if (image !== undefined) Object.assign(image, { size: phone.files.texts["Documents/beach.jpg"]?.length });
        }, pictures[2]?.split(",")[1] ?? "");
        await capture.open("Files");
        await page.getByRole("button", { name: "Internal storage", exact: true }).first().click();
        await listed("Documents").click();
        await listed("beach.jpg").click();
        await ask("a photo shown in Files: no file goes with the question");
        await capture.press("back");
        await listed("code.txt").click();
        await ask("a text holding a verification code: no file goes with the question");
        await capture.press("back");
        await listed("brief.txt").click();
        await ask("a file that changed under its preview: no file goes with the question", () => capture.onPhone((phone) => {
          const brief = phone.files.stored.find((one) => one.path === "Documents/brief.txt");
          if (brief !== undefined) Object.assign(brief, { modified: 99, size: 37 });
          phone.files.texts["Documents/brief.txt"] = "Bring the tripod and three batteries.";
        }));
        await capture.press("home");
        world.ask.knowsNoActionMode = true;
        await openChat(page);
        await send(page, "Anything on today?");
        await shows(page, "You said: Anything on today?");
        await page.waitForTimeout(1500);
        await capture.shot("a new message and its reply in a sheet opened again: whether the newest is in view");
        await control(page, "Expand chat").click();
        await page.locator("[role=log]").first().hover();
        await page.mouse.wheel(0, 4000);
        await page.waitForTimeout(800);
        await capture.shot("an agent older than the mode a turn states: the turn sent once more without it and answered");
      },
    },
    {
      id: "context-older",
      title: "An agent that takes no screen gets only my words, and still answers",
      stories: ['spec/app/assistant/context.md, "Story: Tell my agent what my screen shows, and nothing more"'],
      world(world) {
        world.ask.noOptionalFields = true;
      },
      async run(capture) {
        const { page } = capture;
        await capture.open("Calendar");
        await page.waitForTimeout(1500);
        await control(page, "Type").click();
        await answersFrom(capture, ({ text, metadata }) => metadata === undefined || !("observation" in metadata)
          ? `Only your words came: “${text}”` : "Your screen came with your words.");
        await write(page, "What is on this day?");
        await control(page, "Send").click();
        await page.waitForTimeout(3000);
        await capture.shot("an older agent: no screen, no day and no optional field goes, only the words");
      },
    },
    {
      id: "context-older-attached",
      title: "An agent whose status cannot be read, asked about a reviewed email and a recording: refused, nothing put into my words",
      stories: ['spec/app/assistant/index.md, "Story: Ask Alpha something"'],
      world(world) {
        world.ask.failStatus = true;
      },
      async run(capture) {
        const { page, world } = capture;
        await attachDinnerMail(page);
        const checkRefusal = async () => {
          const message = await field(page).inputValue();
          const probe = page.waitForResponse((response) => new URL(response.url()).pathname.endsWith("/api/status") && response.status() === 503);
          await control(page, "Send").click();
          await probe;
          await control(page, "Send").waitFor();
          await page.locator("button[aria-label^='Remove ']").filter({ visible: true }).last().waitFor();
          if (world.ask.said.length !== 0 || await field(page).inputValue() !== message) throw new Error("The agent must be checked again and receive no turn");
        };
        await field(page).fill("Should I bring anything on Friday?");
        await control(page, "Remove Mail").waitFor();
        await capture.shot("a reviewed email beside my words while the agent status is unavailable");
        await checkRefusal();
        await capture.shot("refused: the words and the email's chip back in the composer, nothing posted");
        await field(page).fill("");
        await page.locator("button[aria-label^='Remove ']").filter({ visible: true }).last().click();
        await control(page, "Minimize chat").click();
        await capture.press("home");
        await askAboutTranscript(capture);
        await checkRefusal();
        await capture.shot("a recording’s transcript refused with the words and chip retained");
      },
    },
    {
      id: "context-screen",
      title: "An agent that takes the screen is told the view, the day and the height of the chat",
      stories: ['spec/app/assistant/context.md, "Story: Tell my agent what my screen shows, and nothing more"'],
      async run(capture) {
        const { page } = capture;
        await capture.open("Calendar");
        await page.waitForTimeout(1500);
        await control(page, "Type").click();
        await answersFrom(capture, ({ metadata }) => {
          const seen = metadata?.observation as { view?: string; chatHeight?: string; calendarDay?: { date?: string } } | undefined;
          return `You were on ${seen?.view ?? "no screen"}, at ${seen?.calendarDay?.date ?? "no day"}, the chat at ${seen?.chatHeight ?? "no height"}.`;
        });
        await write(page, "What is on this day?");
        await control(page, "Send").click();
        await page.waitForTimeout(3000);
        await capture.shot("the view, the day shown and the chat's height went with the words");
      },
    },
    {
      id: "context-spoken",
      title: "A spoken question about the file Files shows carries it as a typed one does",
      stories: ['spec/app/assistant/context.md, "Story: Tell my agent what my screen shows, and nothing more"'],
      phone: withBrief,
      async run(capture) {
        const { page } = capture;
        const heard = (event: Json) => capture.onPhone((phone, said) => {
          const voice = phone.voice as unknown as { activeMicSession?: string; emitCloud?: (event: unknown) => void };
          voice.emitCloud?.({ ...(said as object), sessionId: voice.activeMicSession });
        }, event);
        await previewBrief(capture, 1200);
        const talk = control(page, "Talk");
        if (!(await talk.isVisible())) await control(page, "Type").click();
        await control(page, "Talk").click();
        await control(page, "Stop voice conversation").waitFor();
        await page.waitForTimeout(1500);
        await capture.shot("Talk listening over the file");
        await answersFrom(capture, aboutFile);
        await heard({ type: "speech-start" });
        await heard({ type: "speech-end", text: "What does this say?" });
        await page.waitForTimeout(6000);
        await capture.shot("the spoken turn answered from the file it carried");
        await control(page, "Stop voice conversation").click().catch(() => undefined);
        await page.waitForTimeout(1500);
        await capture.shot("the spoken turn recorded in the conversation");
      },
    },
    {
      id: "maps-selected",
      title: "Asking about the place Maps shows: the agent asks to read exactly that one",
      stories: ['spec/app/assistant/context.md, "Story: Let my agent see what Maps shows when I ask about it"'],
      world: mapsReadWorld,
      async run(capture) {
        const { page, world } = capture;
        await searchMaps(capture, "harbour");
        await page.getByText("Harbour Gallery", { exact: true }).first().waitFor();
        const named = async (words: string, label: string) => {
          await answersFrom(capture, ({ metadata }) => {
            const found = mapsSelection(metadata);
            return found === undefined ? "Nothing Maps shows came with your message." : `Maps named what it shows as ${found.kind === "map-route" ? "a route" : "a place"}, by its handle only.`;
          });
          const type = control(page, "Type");
          if (await type.isVisible()) await type.click();
          else await openChat(page);
          await askAndMinimize(capture, words, label);
        };
        await named("Which of these is closest?", "asked over a search's results: whether the search is named");
        await page.getByText("Harbour Gallery", { exact: true }).first().click();
        await page.getByRole("heading", { name: "Harbour Gallery" }).waitFor();
        await capture.shot("Harbour Gallery selected in Maps");
        await control(page, "Directions").click();
        await page.waitForTimeout(3500);
        await capture.shot("directions to the gallery in Maps");
        await named("How long is this?", "asked over a route: the route named by its handle");
        await capture.press("back");
        await page.getByRole("heading", { name: "Harbour Gallery" }).waitFor();
        proposeMapsRead(world);
        await control(page, "Type").click();
        await write(page, "Is this place open now?");
        await control(page, "Send").click();
        await page.getByText(reviewed).first().waitFor();
        await page.waitForTimeout(4000);
        await capture.shot("the agent proposed to read exactly that place: the card to approve it that Alpha draws, or none");
        await control(page, "Minimize chat").click();
        await answersFrom(capture, ({ metadata }) => mapsSelection(metadata) === undefined ? "No place came with your message." : "A place is named by its handle only: I can't see which without your leave.");
        await page.waitForTimeout(800);
        await control(page, "Type").click();
        await write(page, "Which place is this?");
        await control(page, "Send").click();
        await page.waitForTimeout(2500);
        await capture.shot("the turn names the place by a handle, nothing of the place itself");
        await askOffMaps(capture, 2500);
        await capture.shot("off Maps no place is named");
        await control(page, "Minimize chat").click();
        await capture.press("home");
        await capture.open("Settings");
        await control(page, "About").click();
        await control(page, /Agent activity/).click();
        await page.waitForTimeout(2500);
        await capture.shot("Agent activity: the read waiting for approval, Decline its only control");
      },
    },
    {
      id: "telegram-context",
      title: "Asking about the Telegram chat I have open, never its sign-in, and not once sharing is off",
      device: "browser",
      stories: [
        'spec/app/assistant/context.md, "Story: Let my agent see the Telegram or Slack chat I have open"',
        'spec/app/assistant/context.md, "Story: Tell my agent what my screen shows, and nothing more"',
      ],
      async run(capture) {
        const { page } = capture;
        const now = Math.floor(Date.now() / 1000);
        const maya = { _type: "user", id: 2001, first_name: "Maya", last_name: "Chen", username: "maya", online: true };
        const me = { _type: "user", id: 1001, first_name: "Owner", username: "owner", self: true, online: true };
        const said = (id: number, from: number, text: string, minutesAgo: number) => ({ _type: "message", id, peer_id: { _type: "peerUser", user_id: 2001 }, peer_key: "user:2001", from_id: from, date: now - minutesAgo * 60, message: text, out: from === 1001, reactions: [], mentioned: false });
        const thread = [
          said(11, 2001, "Are we still on for the sprint review at 2pm?", 32),
          said(12, 1001, "Yes, I'll bring the latency numbers.", 30),
          said(13, 2001, "Perfect. Can you share the design doc before then?", 12),
        ];
        const dialog = { peer: { _type: "peerUser", user_id: 2001 }, peer_key: "user:2001", top_message: 13, read_inbox_max_id: 0, read_outbox_max_id: 0, unread_count: 1, unread_mentions_count: 0, pinned: false, archived: false, folder_id: 0, can_post: true, notify_settings: { mute_until: 0 }, top_date: now - 720 };
        await page.route(/\/telegram\/rpc\/messages\.(getDialogs|getHistory)$/, (route) => route.request().url().endsWith("getDialogs")
          ? route.fulfill({ json: { ok: true, dialogs: [dialog], chats: [], users: [me, maya], messages: [thread[2]], folders: [], next_cursor: "", has_more: false, pts: 10 } })
          : route.fulfill({ json: { ok: true, messages: thread, count: 3, next_cursor: "", has_more: false, pts: 10 } }));
        await openWithMessagingTiles(capture, "Telegram");
        await control(page, "Continue").click();
        await page.getByRole("textbox", { name: "Phone number" }).fill("+15550109999");
        await control(page, "Send code").click();
        await page.getByRole("textbox", { name: "Verification code" }).waitFor();
        await control(page, "Type").click();
        await field(page).fill("what is my code?");
        await capture.shot("Telegram's code screen is private: Send stays off");
        await field(page).fill("");
        await page.keyboard.press("Escape");
        await page.getByRole("textbox", { name: "Verification code" }).fill("12345");
        await control(page, "Verify code").click();
        await page.getByRole("list", { name: "Telegram chats" }).getByRole("button", { name: /Maya/ }).first().click();
        await shows(page, "Perfect. Can you share the design doc before then?");
        await capture.shot("Maya's chat open in Telegram");
        await control(page, "Type").click();
        const aboutChat = ({ metadata }: Carried) => {
          const chat = metadata?.messagingContext as { conversation?: { title?: string }; recentMessages?: readonly { text?: string }[] } | undefined;
          return chat === undefined ? "No chat came with your message, so I can't see which one is open."
            : `${chat.conversation?.title ?? "This chat"}, ${String(chat.recentMessages?.length ?? 0)} recent messages came with yours. The last: “${chat.recentMessages?.at(-1)?.text ?? ""}”`;
        };
        await answersFrom(capture, aboutChat);
        await field(page).fill("Summarize this chat");
        await control(page, "Send").click();
        await shows(page, "recent messages came with yours");
        await capture.shot("asked about the chat that is open: its bounded messages went with the question");
        await control(page, "Minimize chat").click();
        await browserHome(page);
        await capture.open("Settings");
        await page.getByRole("button", { name: /Privacy/i }).click();
        await page.getByText("Telegram screen").click();
        await page.waitForTimeout(800);
        await capture.shot("Telegram screen sharing turned off in Privacy");
        await browserHome(page);
        await capture.open("Telegram");
        await page.waitForTimeout(1500);
        const chats = page.getByRole("list", { name: "Telegram chats" });
        if (await chats.isVisible()) await chats.getByRole("button", { name: /Maya/ }).first().click();
        await shows(page, "Perfect. Can you share the design doc before then?");
        await page.waitForTimeout(800);
        await control(page, "Type").click();
        await answersFrom(capture, aboutChat);
        await field(page).fill("Summarize this chat");
        await control(page, "Send").click();
        await shows(page, "No chat came with your message");
        await capture.shot("Maya's chat open with sharing off: the question goes without the chat");
        await control(page, "Minimize chat").click();
        await browserHome(page);
        await openChat(page);
        await answersFrom(capture, aboutChat);
        await send(page, "And the chat I had open?");
        await page.waitForTimeout(2500);
        await page.locator("[role=log]").first().hover();
        await page.mouse.wheel(0, 4000);
        await page.waitForTimeout(800);
        await capture.shot("another app in front: nothing of the chat goes");
      },
    },
    {
      id: "slack-context",
      title: "Slack: its sign-in is private, its share turned off, and no workspace that can connect",
      device: "browser",
      stories: ['spec/app/assistant/context.md, "Story: Let my agent see the Telegram or Slack chat I have open"'],
      async run(capture) {
        const { page } = capture;
        await openWithMessagingTiles(capture, "Slack");
        await page.getByText("Connect Slack").waitFor();
        await control(page, "Connect workspace").click();
        await page.getByText("Review Slack user scopes").waitFor();
        await control(page, "Type").click();
        await field(page).fill("What's new in #design?");
        await capture.shot("Slack's consent screen is private: Send stays off");
        await field(page).fill("");
        await page.mouse.click(195, 660);
        await page.waitForTimeout(800);
        await control(page, "Approve & connect").click();
        await page.getByText("Continue in Slack").waitFor();
        await page.waitForTimeout(1500);
        await capture.shot("approved: Slack waits for a sign-in that nothing opens");
        await browserHome(page);
        await capture.open("Settings");
        await page.getByRole("button", { name: /Privacy/i }).click();
        const share = page.getByRole("switch", { name: /^Slack screen/ }).first();
        await share.scrollIntoViewIfNeeded();
        await capture.shot("Slack screen for Alpha, on");
        await share.click();
        await page.waitForTimeout(800);
        await capture.shot("Slack screen sharing turned off in Privacy");
      },
    },
    {
      id: "summary-card",
      title: "Keep a summary of a recording: reviewed and saved to Notes",
      stories: ['spec/app/assistant/cards.md, "Story: Keep a summary"'],
      async run(capture) {
        const { page } = capture;
        await summaryToReview(capture);
        await capture.shot("the summary to review before saving");
        await page.getByRole("textbox", { name: "Action items" }).fill("Check icon contrast\nWrite the locked-voice copy");
        const { notes } = capture.world;
        const revision = notes.revision;
        notes.updateRequests = [];
        await control(page, "Save recording summary").click();
        await page.getByRole("status").filter({ hasText: /^Saved to Notes$/ }).waitFor();
        if (notes.revision !== revision + 1 || notes.updateRequests.length !== 1 || notes.updateRequests[0] !== "sync") throw new Error("The reviewed recording was not updated exactly once");
        await capture.shot("saved to Notes once, and said so");
      },
    },
    {
      id: "summary-card-refused",
      title: "A summary save Notes refused",
      stories: ['spec/app/assistant/cards.md, "Story: Keep a summary"'],
      async run(capture) {
        const { page, world } = capture;
        await summaryToReview(capture);
        world.notes.refusing = true;
        await control(page, "Save recording summary").click();
        await page.waitForTimeout(2500);
        await capture.shot("Notes answered the write with a 503: the card says the save is unconfirmed, check Notes first");
      },
    },
    {
      id: "summary-card-changed",
      title: "A summary whose recording changed: not saved and offered again, withdrawn, or no review at all",
      stories: ['spec/app/assistant/cards.md, "Story: Keep a summary"'],
      async run(capture) {
        const { page, world } = capture;
        await summaryToReview(capture);
        await capture.shot("the review open, the recording about to change");
        world.notes.revision += 1;
        await control(page, "Save recording summary").click();
        await page.waitForTimeout(2500);
        await capture.shot("the recording changed first: nothing saved, the card says so and what it offers");
        await page.keyboard.press("Escape");
        await page.waitForTimeout(800);
        await capture.shot("the card after a save that was refused");
        world.notes.revision -= 1;
        await control(page, /^Review summary note/).click({ timeout: 5000 }).catch(() => undefined);
        await page.waitForTimeout(1200);
        await capture.shot("the review opened again to try the save once more");
        await control(page, "Save recording summary").click({ timeout: 5000 }).catch(() => undefined);
        await page.waitForTimeout(2500);
        await capture.shot("tried again under its own number: saved");
      },
    },
    {
      id: "summary-card-withdrawn",
      title: "A summary whose recording is gone when I open its review, one I cancel, and a reply with no review",
      stories: ['spec/app/assistant/cards.md, "Story: Keep a summary"'],
      async run(capture) {
        const { page, world } = capture;
        await summaryToReview(capture);
        await control(page, "Cancel").click();
        await page.waitForTimeout(800);
        await capture.shot("the review cancelled: nothing written, the card still offers it");
        world.notes.revision += 1;
        await control(page, /^Review summary note/).click();
        await page.waitForTimeout(1500);
        await capture.shot("the recording changed before its review: withdrawn, offering nothing");
      },
    },
    {
      id: "summary-card-plain",
      title: "A summary card that fails its checks arrives as the reply's plain text",
      stories: ['spec/app/assistant/cards.md, "Story: Keep a summary"'],
      async run(capture) {
        const { page, world } = capture;
        await askAboutTranscript(capture, 1000);
        world.ask.holdAfterTools = true;
        world.ask.nextReplyChunks = ["Voice answers stay vague while the phone is locked."];
        await control(page, "Send").click();
        await page.waitForTimeout(2000);
        world.notes.revision += 1;
        releaseTurns(world);
        await shows(page, "Voice answers stay vague");
        await page.waitForTimeout(1500);
        await capture.shot("a card that fails its checks: the reply as plain text, no review offered");
      },
    },
    {
      id: "summary-card-unknown",
      title: "A summary save whose answer never came: perhaps saved",
      stories: ['spec/app/assistant/cards.md, "Story: Keep a summary"'],
      async run(capture) {
        const { page } = capture;
        await summaryToReview(capture);
        await page.route(/\/agent\/api\/notes\/interact$/, (route) => route.abort("connectionreset"), { times: 1 });
        await control(page, "Save recording summary").click();
        await page.waitForTimeout(2500);
        await capture.shot("the save's answer was lost: perhaps saved");
      },
    },
    {
      id: "summary-card-saving",
      title: "A summary's save on its way to Notes",
      stories: ['spec/app/assistant/cards.md, "Story: Keep a summary"'],
      async run(capture) {
        const { page } = capture;
        await summaryToReview(capture);
        const held = gate();
        await page.route(/\/agent\/api\/notes\/interact$/, async (route) => {
          await held.held;
          await route.fallback();
        }, { times: 1 });
        await control(page, "Save recording summary").click();
        await page.getByRole("status").filter({ hasText: /^Saving…$/ }).waitFor();
        await capture.shot("Save pressed: Saving recording summary");
        held.release();
        await page.getByRole("status").filter({ hasText: /^Saved to Notes$/ }).waitFor();
        await capture.shot("then saved");
      },
    },
    {
      id: "summary-card-checked",
      title: "A summary that may not be saved as it stands: an empty one, too many action items, one too long",
      stories: ['spec/app/assistant/cards.md, "Story: Keep a summary"'],
      async run(capture) {
        const { page } = capture;
        await summaryToReview(capture);
        const summary = page.getByRole("textbox", { name: "Summary", exact: true });
        const actions = page.getByRole("textbox", { name: "Action items" });
        const words = await summary.inputValue();
        const told = async (label: string) => {
          await control(page, "Save recording summary").click();
          await page.waitForTimeout(1500);
          await capture.shot(label);
        };
        await summary.fill("   ");
        await told("an empty summary: how it is told, nothing saved");
        await summary.fill(words);
        await actions.fill(Array.from({ length: 21 }, (_, at) => `Action ${String(at + 1)}`).join("\n"));
        await told("twenty-one action items: told the limit, nothing saved");
        await actions.fill("Write the locked-voice copy and check it against every state of the lock screen. ".repeat(7));
        await told("an action item past five hundred characters: told the limit, nothing saved");
        const review = page.getByRole("dialog", { name: "Review recording summary" });
        await review.getByRole("button", { name: "Cancel", exact: true }).click();
        await review.waitFor({ state: "detached" });
        await control(page, /^Review summary note/).waitFor();
        await capture.shot("cancelled review returns to the unsaved summary card");
      },
    },
    {
      id: "open-view",
      title: "Alpha opens what it is talking about: an app, Home, a saved note, and never a screen I left",
      stories: [
        'spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"',
        'spec/agent/index.md, "Story: Run Alpha\'s agent on the phone"',
      ],
      world(world) {
        world.notes.target = "groceries";
      },
      async run(capture) {
        const { page, world } = capture;
        const client = (metadata: unknown) => typeof metadata === "object" && metadata !== null && "viewClientId" in metadata && typeof metadata.viewClientId === "string" ? metadata.viewClientId : "";
        const opens = (viewId: string) => (metadata: unknown) => [prepared(client(metadata), viewId, viewId === "notes")];
        const typeHere = async (text: string) => {
          const type = control(page, "Type");
          if (await type.isVisible()) await type.click();
          await write(page, text);
          await control(page, "Send").click();
        };
        await openChat(page);
        world.ask.nextReplyChunks = ["Opening Calendar."];
        world.ask.nextActions = opens("calendar");
        await send(page, "Open my calendar");
        await page.waitForTimeout(3000);
        await capture.shot("the reply opened Calendar");
        await control(page, "Open conversation").click().catch(() => undefined);
        world.ask.nextReplyChunks = ["Taking you Home."];
        world.ask.nextActions = opens("home");
        await send(page, "Go home");
        await page.waitForTimeout(3000);
        await capture.shot("the reply took the owner Home");
        await control(page, "Minimize chat").click().catch(() => undefined);
        await capture.open("Notes");
        await page.waitForTimeout(1500);
        world.ask.nextReplyChunks = ["Here is your grocery list."];
        world.ask.nextActions = opens("notes");
        await typeHere("Open my grocery list");
        await page.waitForTimeout(3000);
        await capture.shot("a saved note opened inside Notes, the sheet still over it");
        await capture.press("back");
        await capture.press("back");
        await page.waitForTimeout(1000);
        await openChat(page).catch(() => undefined);
        await control(page, "Expand chat").click();
        world.ask.nextReplyChunks = ["Here it is again."];
        world.ask.nextActions = opens("notes");
        await send(page, "Show me the grocery list again");
        await page.waitForTimeout(3000);
        await capture.shot("from the full screen: Ask Alpha lowers so the note shows");
        await capture.press("home");
        await capture.open("Calendar");
        await page.waitForTimeout(1000);
        world.ask.holdAfterTools = true;
        world.ask.acknowledgment = "Opening Maps.";
        world.ask.nextReplyChunks = ["Opening Maps."];
        world.ask.nextActions = opens("maps");
        await typeHere("Show me where the offsite is");
        await shows(page, "Opening Maps.");
        await capture.shot("asked from Calendar, the reply still on its way");
        await control(page, "Minimize chat").click().catch(() => undefined);
        await capture.press("home");
        await capture.open("Files");
        world.ask.acknowledgment = undefined;
        releaseTurns(world);
        await page.waitForTimeout(3000);
        await capture.shot("the screen it was asked from has gone: Maps is not opened over Files");
      },
    },
    {
      id: "open-view-sensitive",
      title: "A reply cannot open a view over a sensitive screen",
      stories: ['spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"'],
      async run(capture) {
        const { page, world } = capture;
        const client = (metadata: unknown) => typeof metadata === "object" && metadata !== null && "viewClientId" in metadata && typeof metadata.viewClientId === "string" ? metadata.viewClientId : "";
        await capture.open("Settings");
        await control(page, "General").click();
        await page.waitForTimeout(800);
        await control(page, "Type").click();
        world.ask.holdAfterTools = true;
        world.ask.acknowledgment = "Opening Calendar.";
        world.ask.nextReplyChunks = ["Opening Calendar."];
        world.ask.nextActions = (metadata) => [prepared(client(metadata), "calendar", false)];
        await write(page, "Open my calendar");
        await Promise.all([page.waitForResponse(streamOf), control(page, "Send").click()]);
        await control(page, "Stop reply").waitFor();
        if (world.ask.turns.size !== 1) throw new Error("The Calendar reply was not held");
        await capture.shot("asked from Settings, the reply that opens Calendar on its way");
        await control(page, "Minimize chat").click();
        await settingsRow(page, "Carrier & SIM setup");
        const sensitive = page.locator('[data-alpha-unavailable="sensitive"]');
        await sensitive.waitFor({ state: "attached" });
        world.ask.acknowledgment = undefined;
        releaseTurns(world);
        await page.waitForTimeout(3500);
        await sensitive.waitFor({ state: "attached" });
        await page.locator('[data-alpha-view="Settings"]').waitFor();
        await capture.shot("Carrier and SIM, a sensitive screen, when the reply came: Calendar not opened over it");
        await control(page, "Type").click();
        await control(page, "Stop reply").waitFor({ state: "hidden" });
        await capture.shot("Ask Alpha over the sensitive screen: the turn stopped, nothing offered");
      },
    },
    {
      id: "open-view-files",
      title: "An explicit Files request from another app opens Files once, with Ask Alpha where it was",
      stories: ['spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"'],
      world(world) {
        proposedTo(world, "filter-away", { type: "files_filter", kind: "pdf" });
      },
      async run(capture) {
        const { page, world } = capture;
        const direct = (id: string) => {
          world.ask.nextReplyChunks = ["Showing your PDFs in Files."];
          world.ask.nextActions = () => {
            const review = world.telephony.textReview;
            if (review !== undefined) Object.assign(review.proposal.payload, { requestMessageId: `m${String(world.ask.said.length)}u` });
            return [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: id, state: "pending", executed: false, approvalRequired: false, awaitingDeviceExecution: true, directRequest: true } }];
          };
        };
        await capture.open("Calendar");
        await page.waitForTimeout(1500);
        await control(page, "Type").click();
        direct("filter-away");
        await write(page, "Show me my PDFs in Files");
        await control(page, "Send").click();
        await page.getByText(/Showing \d+ item/).first().waitFor({ timeout: 30_000 });
        await page.waitForTimeout(1500);
        await capture.shot("asked from Calendar: Files opened once, filtered, the sheet kept where it was");
        await control(page, "Minimize chat").click();
        await page.waitForTimeout(800);
        await capture.shot("Files as the request left it: the PDFs");
        const review = world.telephony.textReview;
        if (review !== undefined) Object.assign(review.proposal, { id: "open-left", state: "pending" });
        await capture.press("home");
        await capture.open("Calendar");
        await page.waitForTimeout(1000);
        world.ask.holdDoneAfterReady = page.waitForTimeout(5000);
        direct("open-left");
        await control(page, "Type").click();
        await write(page, "Show me my PDFs in Files again");
        await control(page, "Send").click();
        await shows(page, "Showing your PDFs in Files.");
        await control(page, "Minimize chat").click();
        await page.waitForTimeout(7000);
        await capture.shot("Ask Alpha lowered before the turn finished, not the panel it was asked from: Files stays closed");
      },
    },
    {
      id: "open-view-missing",
      title: "A browser preview has no Messages: a request for it opens nothing",
      device: "browser",
      stories: ['spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"'],
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await answersFrom(capture, ({ metadata }) => {
          const views = JSON.stringify(metadata ?? {}).includes('"messages"');
          return views ? "Opening Messages." : "Messages can't open on this screen. It lives on your Alpha phone.";
        });
        await send(page, "Open my messages");
        await shows(page, "Messages can't open on this screen");
        await page.waitForTimeout(2000);
        await capture.shot("the turn named no Messages view: the agent says so and nothing opens");
      },
    },
    {
      id: "agent-away",
      title: "The agent cannot be reached: what I typed and what a card asked stay mine, then it comes back",
      stories: [
        'spec/app/assistant/index.md, "Story: Ask Alpha something"',
        'spec/agent/index.md, "Story: Run Alpha\'s agent on the phone"',
      ],
      async run(capture) {
        const { page, world } = capture;
        world.residentAvailable = false;
        await away(page);
        await page.locator('[data-alpha-unavailable="away"]').waitFor({ state: "attached" });
        await capture.shot("Home while the agent cannot be reached");
        await openChat(page);
        await write(page, "Are you there?");
        await capture.shot("the sheet while the agent cannot be reached: Send dimmed");
        if (await control(page, "Send").isEnabled()) throw new Error("Send offered without the agent");
        await field(page).press("Enter");
        if (await field(page).inputValue() !== "Are you there?") throw new Error("The unsent draft was lost");
        await capture.shot("Send pressed while it cannot be reached: not offered, my words stay");
        await field(page).fill("");
        await control(page, "Minimize chat").click();
        const { subject, asks } = await askAboutMaya(capture);
        await subject.fill("What did Maya ask me?");
        if (await asks.isEnabled()) throw new Error("Maya's question could be sent without the agent");
        await subject.press("Enter");
        if (await subject.inputValue() !== "What did Maya ask me?") throw new Error("Maya's question was lost");
        await capture.shot("Maya's Ask Alpha while the agent is away: Send dimmed, the question stays with her");
        world.residentAvailable = true;
        await page.waitForTimeout(6000);
        await capture.shot("the agent is reachable again, before returning to the app");
        await away(page);
        await page.waitForTimeout(2500);
        await capture.shot("Alpha shown again: Messages is back at its list, Ask Alpha over no one");
        await returnToMaya(page, subject, asks);
        if (world.ask.said.length > 0) throw new Error("The question was sent without asking again");
        await capture.shot("Maya's conversation again: the agent within reach, Send offered for her question");
        world.ask.nextReplyChunks = ["Maya asked whether you are still on for 3 and offered to bring the prototype."];
        await asks.click();
        await shows(page, "Maya asked whether you are still on for 3");
        if (world.ask.said.length !== 1 || !world.ask.said[0]?.includes("What did Maya ask me?")) throw new Error("The agent did not receive Maya's question exactly once");
        await capture.shot("Maya's question asked once and answered");
      },
    },
    {
      id: "reply-prompt-away",
      title: "A reply's own question answered while the agent cannot be reached",
      stories: ['spec/app/assistant/index.md, "Story: Ask Alpha something"'],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        world.ask.nextReplyChunks = [`It is a short walk.\n${card({ kind: "route", origin: sightglass, destination: blueBottle, travelMode: "walk", distanceMeters: 1450, durationSeconds: 1080, warnings: [], attribution })}\n[CHOICE:maps-share id=maps-share-1]\nYes, share the location of Blue Bottle.=Share location\nNo, do not share it.=Don't share\n[/CHOICE]`];
        await send(page, "How do I walk to Blue Bottle?");
        await control(page, "Don't share").waitFor();
        await capture.shot("a reply that asks whether to share a place");
        world.residentAvailable = false;
        await away(page);
        await page.waitForTimeout(1500);
        await capture.shot("the agent out of reach: what is left of the reply and its question");
        const offered = control(page, "Don't share");
        if (await offered.isVisible()) {
          await offered.click();
          await page.waitForTimeout(2000);
          await capture.shot("an answer pressed while the agent cannot be reached: where it went");
        }
        world.residentAvailable = true;
        await away(page);
        await page.waitForTimeout(2500);
        await capture.shot("the agent back: the conversation read again");
      },
    },
    {
      id: "prompt-beside-draft",
      title: "A card's question asked while the composer holds a draft of its own",
      stories: ['spec/app/assistant/index.md, "Story: Ask Alpha something"'],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        const draft = "Remind me to call the landlord about the heating";
        await write(page, draft);
        await page.waitForTimeout(1500);
        await capture.shot("a draft in the composer, not sent");
        await control(page, "Minimize chat").click();
        const { subject, asks } = await askAboutMaya(capture);
        await subject.fill("What did Maya ask me?");
        await capture.shot("Maya's own question, the composer's draft not among it");
        world.ask.nextReplyChunks = ["Maya asked whether you are still on for 3 and offered to bring the prototype."];
        await asks.click();
        await shows(page, "Maya asked whether you are still on for 3");
        await capture.shot("Maya's question asked and answered");
        await capture.press("home");
        await page.locator("[data-alpha-home-layer]:not([inert])").first().waitFor({ state: "attached" });
        await control(page, "Minimize chat").waitFor();
        await shows(page, "Maya asked whether you are still on for 3");
        if (await field(page).inputValue() !== draft || world.ask.said.some((words) => words.includes(draft))) throw new Error("The draft did not stay separate from Maya's question");
        await capture.shot("the conversation from Home: asked once, answered, and the draft still in the composer");
        if (world.ask.said.filter((said) => said.includes("What did Maya ask me?")).length !== 1) throw new Error("Maya's question was not asked once");
      },
    },
    {
      id: "turned-away",
      title: "Send was offered, then a sensitive screen showed before the message was asked: turned away, the words given back",
      stories: ['spec/app/assistant/index.md, "Story: Ask Alpha something"'],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        await send(page, "Hello there");
        await shows(page, "You said: Hello there");
        await control(page, "Minimize chat").click();
        await capture.open("Settings");
        await settingsRow(page, "General");
        await openChat(page);
        await write(page, "Book the table at Nopa for eight");
        await page.waitForTimeout(1500);
        await capture.shot("a message written over Settings, Send offered");
        await draftHeld(capture);
        await control(page, "Send").click();
        await page.waitForTimeout(800);
        await capture.shot("Send pressed: the phone is still marking it, nothing asked yet");
        await control(page, "Minimize chat").click();
        await settingsRow(page, "Carrier & SIM setup");
        await capture.shot("Carrier & SIM setup, a sensitive page, opened before it was asked");
        await draftLetGo(page);
        await page.waitForTimeout(2500);
        await capture.press("home");
        await openChat(page);
        await page.waitForTimeout(1500);
        if (world.ask.said.some((said) => said.includes("Nopa"))) throw new Error("a message turned away was posted");
        await capture.shot("turned away: nothing was posted, the words are back in the composer");
      },
    },
    {
      id: "asked-hidden",
      title: "The screen goes off before the message is asked",
      stories: ['spec/app/assistant/index.md, "Story: Ask Alpha something"'],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        await send(page, "Hello there");
        await shows(page, "You said: Hello there");
        await write(page, "Book the table at Nopa for eight");
        await page.waitForTimeout(1500);
        await draftHeld(capture);
        await control(page, "Send").click();
        await page.waitForTimeout(800);
        await capture.shot("Send pressed: the phone is still marking it, nothing asked yet");
        await seenAs(page, "hidden");
        await draftLetGo(page);
        await page.waitForTimeout(2500);
        const posted = world.ask.said.some((said) => said.includes("Nopa"));
        await seenAs(page, "visible");
        await page.waitForTimeout(2000);
        await capture.shot(posted ? "the screen on again: it was posted while the page was hidden" : "the screen on again: nothing was posted while the page was hidden");
      },
    },
    {
      id: "prompt-turned-away",
      title: "A card's question turned away after Send was offered: it stays with its card",
      stories: ['spec/app/assistant/index.md, "Story: Ask Alpha something"'],
      async run(capture) {
        const { page, world } = capture;
        const { subject, asks } = await askAboutMaya(capture);
        await subject.fill("What did Maya ask me?");
        await page.waitForTimeout(800);
        const held = gate();
        await page.route("**/agent/api/conversations", async (route) => {
          if (route.request().method() === "POST") await held.held;
          await route.fallback();
        });
        await asks.click();
        await page.waitForTimeout(1000);
        await capture.shot("Send pressed for Maya's question: its conversation is still being made");
        await seenAs(page, "hidden");
        held.release();
        await page.waitForTimeout(2000);
        await seenAs(page, "visible");
        await page.waitForTimeout(2500);
        await capture.shot("the screen on again, as Alpha shows itself");
        await returnToMaya(page, subject, asks);
        if (world.ask.said.length > 0) throw new Error("a question turned away was posted");
        await capture.shot("Maya's Ask Alpha: where the question is");
      },
    },
    {
      id: "maps-place",
      title: "Asking about the place Maps shows, the conversation read to its end",
      stories: ['spec/app/assistant/context.md, "Story: Let my agent see what Maps shows when I ask about it"'],
      world: mapsReadWorld,
      async run(capture) {
        const { page, world } = capture;
        const toEnd = async () => {
          const log = await page.locator("[role=log]").filter({ visible: true }).last().boundingBox();
          if (log === null) throw new Error("no conversation shows");
          await page.mouse.move(log.x + log.width / 2, log.y + log.height / 2);
          await page.mouse.wheel(0, 4000);
          await page.waitForTimeout(800);
        };
        await searchMaps(capture, "harbour");
        await page.getByText("Harbour Gallery", { exact: true }).first().click();
        await page.getByRole("heading", { name: "Harbour Gallery" }).waitFor();
        await page.waitForTimeout(1500);
        const raised = async () => {
          const type = control(page, "Type");
          if (await type.isVisible()) await type.click();
          else await openChat(page);
        };
        await answersFrom(capture, ({ metadata }) => mapsSelection(metadata) === undefined ? "No place came with your message." : "A place is named by its handle only: I can't see which without your leave.");
        await raised();
        await write(page, "Which place is this?");
        await control(page, "Send").click();
        await shows(page, /came with your message|named by its handle/);
        await page.waitForTimeout(2500);
        await toEnd();
        await capture.shot("over Harbour Gallery: the turn names the place by its handle, nothing of the place itself");
        await control(page, "Minimize chat").click();
        await page.waitForTimeout(800);
        const review = proposeMapsRead(world);
        await raised();
        await write(page, "Is this place open now?");
        await control(page, "Send").click();
        await page.getByText(reviewed).first().waitFor();
        await page.waitForTimeout(5000);
        await capture.shot("the agent proposed to read that place: as the conversation stands by itself");
        await toEnd();
        if ((review?.others.length ?? 0) === 0) throw new Error("no read of the place was proposed");
        await capture.shot("the conversation's end: the card to approve that read, or none");
        await askOffMaps(capture, 3500);
        await capture.shot("asked from Home: as the conversation stands by itself");
        await toEnd();
        await capture.shot("off Maps: the conversation's end, no place named");
      },
    },
  ],
  unreachable: [
    {
      story: 'spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"',
      why: "the page never reacts to an invocation: apps/app/src/startup/index.tsx:13 re-exports summonAssistant (apps/app/src/startup/boot.vibe:281) and nothing in apps/app/src calls it, so the chat opening, voice starting and the tile waiting for unlock are never drawn",
    },
  ],
};

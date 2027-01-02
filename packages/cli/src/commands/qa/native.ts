// spec/app/voice/index.md, "Story: Go where the conversation takes me"
// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
// spec/app/assistant/dock.md, "Story: Keep the app's screen while Ask Alpha rests"; spec/app/control/overlay.md, "Story: Approve and stop Alpha in another app"
import { execFile } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import type { CliContext, CommandResult, FlagSpecs, FlagValues } from "../../runner.ts";
import { isDeepStrictEqual, promisify } from "node:util";
import { PIXEL_NATIVE_SUITE_ENTRIES } from "../pixel-native-suite.ts";
import { sleepMs } from "../../lib/sleep.ts";
import { type Adb, adbFor, ALPHA_PACKAGE, focusedKeyboard, focusedWindow, followVoice, inputTextArgument, pickSerial, pressKey, type ScreenPoint, shellWord, tap, versionCode, voiceIdentity, wakeAndUnlock } from "./device-adb.ts";

const run = promisify(execFile);

/** A rectangle of the phone's screen, in device pixels. */
export interface Frame {
  readonly left: number;
  readonly top: number;
  readonly right: number;
  readonly bottom: number;
}

/** What a criterion found on the phone: its verdict, the evidence for it, and the screenshot that shows it. */
export interface NativeOutcome {
  readonly verdict: "pass" | "fail" | "needs-setup";
  readonly evidence: string;
  readonly screenshot?: string;
  readonly typingScreenshots?: readonly string[];
}

/** One criterion of native mode, as the owner stated it, and how the phone is driven to show it holds. */
interface NativeCriterion {
  readonly id: string;
  readonly criterion: string;
  readonly needsAgent: boolean;
  readonly run: (phone: NativePhone) => Promise<NativeOutcome>;
}

/** A criterion's outcome in the report. */
export type NativeResult = NativeOutcome & { readonly id: string; readonly criterion: string; readonly ms: number };

/** What `pnpm cli qa native` writes to report.json. */
export interface NativeReport {
  readonly serial: string;
  readonly coreVersion: string;
  readonly outDir: string;
  readonly counts: Readonly<Record<NativeOutcome["verdict"], number>>;
  readonly results: readonly NativeResult[];
}

/** The phone under test, with where its screenshots go and how long a reply may take. */
interface NativePhone {
  readonly adb: Adb;
  readonly outDir: string;
  readonly replyMs: number;
  readonly density: number;
  readonly height: number;
}

export const nativeFlags = {
  only: { kind: "string", description: "native: criterion ids, comma-separated. Use one live journey alone with an explicit disposable API 36 emulator serial and its empty app in front" },
  serial: { kind: "string", description: "native: adb serial of the phone (default: the one ready device)" },
  out: { kind: "string", description: "native: directory for screenshots and report.json (default: a new one under the system temp directory)" },
  timeout: { kind: "string", description: "native: seconds to wait for Ask Alpha's reply (default: 120)" },
  "skip-agent": { kind: "boolean", description: "native: skip the criteria that need the agent to answer" },
} as const satisfies FlagSpecs;

const VERDICTS = ["pass", "fail", "needs-setup"] as const;
const DOCK_WINDOW = "AskAlphaOverlay";
const ACCESSIBILITY_OVERLAY = 2032;
const APPLICATION_OVERLAY = 2038;
const SHEET_WINDOW = "AskAlphaOverlaySheet";
const SCREEN_UNAVAILABLE = "I couldn’t see the active app screen";
const unavailableReply = /^I couldn’t see the active app screen\. Reopen Ask Alpha and try again\.$/u;
/** Camera keeps its preview clear and Assistant owns the full chat surface. */
const HIDDEN_AT_REST = ["ai.alphacompute.native.camera", "ai.alphacompute.native.assistant"];
const LAUNCHERS = PIXEL_NATIVE_SUITE_ENTRIES.filter(app => app.launcherActivity).map(app => app.applicationId);
/** All launchers that should keep the resting dock visible. */
export const NATIVE_DOCK_HOSTS = LAUNCHERS.filter(pkg => !HIDDEN_AT_REST.includes(pkg));
const APP_BAR_APPS = ["messages", "phone", "contacts"] as const;
const FILES_HOSTS = ["com.android.documentsui", "com.google.android.documentsui"] as const;
const OTHER_APPS = ["org.mozilla.firefox", ...FILES_HOSTS] as const;
const STOWED_MAX_HEIGHT_DP = 72;
const STOWED_MAX_WIDTH_DP = 140;
const APP_BAR_CLEARANCE_DP = 64;
const PILL_SHADOW_INSET_TOP_DP = 8;

interface NativeWindow {
  readonly block: string;
  readonly title: string;
  readonly visibility: "visible" | "hidden" | "unknown";
  readonly frame: Frame | undefined;
}

function windowBlocks(dump: string): readonly NativeWindow[] {
  return dump.split(/\r?\n(?=[ \t]*Window #\d+ )/).flatMap<NativeWindow>((block) => {
    const title = /^[ \t]*Window #\d+ Window\{\S+ \S+ ([^}\s]+)/.exec(block)?.[1];
    if (!title) return [];
    const shown = /\bisOnScreen=true\b/.test(block) && /\bisVisible=true\b/.test(block) && /\bmViewVisibility=0x0\b/.test(block);
    const hidden = /\bisOnScreen=false\b/.test(block) && /\bisVisible=false\b/.test(block);
    const visibility = shown && !/\b(?:isOnScreen|isVisible)=false\b/.test(block) ? "visible"
      : hidden && !/\b(?:isOnScreen|isVisible)=true\b/.test(block) ? "hidden" : "unknown";
    const frame = visibility === "visible" ? frameNamed(block, "frame") : undefined;
    return [{ block, title, visibility, frame }];
  });
}

function visibleFrame(blocks: readonly NativeWindow[], name: string): Frame | undefined {
  return blocks.find(({ title, frame }) => title === name && frame && frame.right > frame.left && frame.bottom > frame.top)?.frame;
}

function overlayNotHidden({ title, visibility }: NativeWindow): boolean {
  return (title === DOCK_WINDOW || title === SHEET_WINDOW) && visibility !== "hidden";
}

function restingDock(blocks: readonly NativeWindow[]): Frame | undefined {
  if (blocks.some(({ title, visibility }) => title === SHEET_WINDOW && visibility !== "hidden")) return undefined;
  return visibleFrame(blocks, DOCK_WINDOW);
}

export function nativeHostAtRest(dump: string, pkg: string): boolean {
  const blocks = windowBlocks(dump);
  if (!blocks.some(({ title, visibility }) => visibility === "visible" && title.startsWith(pkg + "/"))) return false;
  if (!HIDDEN_AT_REST.includes(pkg)) return restingDock(blocks) !== undefined;
  return !blocks.some(overlayNotHidden);
}

/** The rectangle printed as `name=[left,top][right,bottom]` in `text`. */
function frameNamed(text: string, name: string): Frame | undefined {
  const found = new RegExp(`(?:^|\\s)${name}=\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]`).exec(text);
  if (found === null) return undefined;
  const [, left, top, right, bottom] = found.map(Number);
  return { left: left ?? 0, top: top ?? 0, right: right ?? 0, bottom: bottom ?? 0 };
}

const windowText = (value = "") => value.replaceAll("&quot;", '"').replaceAll("&apos;", "'")
  .replaceAll("&lt;", "<").replaceAll("&gt;", ">").replaceAll("&#10;", "\n")
  .replaceAll("&#13;", "\r").replaceAll("&#9;", "\t").replaceAll("&amp;", "&");

function* windowNodes(xml: string) {
  const ancestors: { attrs: string; index: number }[] = [];
  for (const { 0: attrs, index } of xml.matchAll(/<node [^>]*>|<\/node>/g)) {
    if (attrs === "</node>") {
      ancestors.pop();
      continue;
    }
    const parent = ancestors.at(-1);
    if (!attrs.endsWith("/>")) ancestors.push({ attrs, index });
    const bounds = /\bbounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/.exec(attrs);
    if (bounds === null) continue;
    const [, l = 0, t = 0, r = 0, b = 0] = bounds.map(Number);
    const pkg = /\bpackage="([^"]*)"/.exec(attrs)?.[1] ?? "";
    const text = windowText(/\btext="([^"]*)"/.exec(attrs)?.[1]);
    const description = windowText(/\bcontent-desc="([^"]*)"/.exec(attrs)?.[1]);
    const label = text || description;
    yield { label, pkg, bounds: bounds[0], x: (l + r) / 2, y: (t + b) / 2, left: l, right: r, top: t, bottom: b, text, description, attrs,
      index, parent: parent?.attrs, parentIndex: parent?.index, sized: r > l && b > t };
  }
}

const centre = (frame: Frame) => ({ x: Math.round((frame.left + frame.right) / 2), y: Math.round((frame.top + frame.bottom) / 2) });
const widthDp = (phone: NativePhone, frame: Frame) => (frame.right - frame.left) / phone.density;
const heightDp = (phone: NativePhone, frame: Frame) => (frame.bottom - frame.top) / phone.density;

async function windows(phone: NativePhone): Promise<string> {
  return phone.adb.shell("dumpsys window windows");
}

async function dock(phone: NativePhone): Promise<Frame | undefined> {
  return visibleFrame(windowBlocks(await windows(phone)), DOCK_WINDOW);
}

async function sheet(phone: NativePhone): Promise<Frame | undefined> {
  return visibleFrame(windowBlocks(await windows(phone)), SHEET_WINDOW);
}

async function shot(phone: NativePhone, name: string): Promise<string> {
  const file = path.join(phone.outDir, `${name}.png`);
  await phone.adb.capture("screencap -p", file);
  return file;
}

async function waitFor<T>(probe: () => Promise<T | undefined>, ms: number, every = 400): Promise<T | undefined> {
  const until = Date.now() + ms;
  for (;;) {
    const found = await probe();
    if (found !== undefined || Date.now() >= until) return found;
    await sleepMs(every);
  }
}

async function home(phone: NativePhone): Promise<void> {
  if (await sheet(phone)) await pressKey(phone.adb, "BACK");
  if (await sheet(phone)) await pressKey(phone.adb, "BACK");
  await pressKey(phone.adb, "HOME");
  await sleepMs(1500);
}

const launcherIntent = "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER";
const pickerIntent = "-a android.intent.action.OPEN_DOCUMENT -c android.intent.category.OPENABLE -t '*/*'";

async function externalRoute(phone: NativePhone, pkg: string) {
  const intents = FILES_HOSTS.some(host => host === pkg) ? [launcherIntent, pickerIntent] : [launcherIntent];
  for (const intent of intents) {
    const result = await phone.adb.shell(`cmd package resolve-activity --brief --user current ${intent} -p ${pkg}`).catch(() => "");
    const component = result.split(/\r?\n/).map(line => line.trim()).find(line =>
      line.startsWith(pkg + "/") && /^[\w.]+\/[\w.$]+$/.test(line));
    if (component) return { args: intent + " -n " + shellWord(component), picker: intent === pickerIntent };
  }
  return undefined;
}

/** Returns a safe diagnostic on failure. Android launch output and window titles can contain private data. */
async function launch(phone: NativePhone, pkg: string, route?: string, beforeInput?: () => Promise<void>): Promise<string | undefined> {
  const entry = PIXEL_NATIVE_SUITE_ENTRIES.find(app => app.applicationId === pkg)?.launcherActivity;
  const args = route ?? (entry ? `${launcherIntent} -n ${pkg}/${entry}` : (await externalRoute(phone, pkg))?.args);
  if (!args) return pkg + " has no launch route";
  await beforeInput?.();
  await enterTouchMode(phone);
  await beforeInput?.();
  const started = await phone.adb.shell("am start -W " + args).catch(() => undefined);
  if (started === undefined) return pkg + " launch command failed";
  if (/^\s*(?:Error|Exception)/m.test(started)) return pkg + " launch rejected by Android";
  if (/^\s*Status:\s*timeout\b/m.test(started)) {
    const wait = /^\s*WaitTime:\s*(\d+)\s*$/m.exec(started)?.[1];
    return pkg + " launch timed out in Android" + (wait ? " after " + wait + " ms" : "");
  }
  if (/^\s*Status:\s*(?!ok\b)\w/m.test(started)) return pkg + " returned an unsuccessful launch status";
  const focused = await waitFor(async () => (await focusedWindow(phone.adb)).startsWith(pkg + "/") ? true : undefined, 8000);
  return focused ? undefined : pkg + " did not gain focus within 8 s of launch";
}

/** A touch on the status bar, as a person's finger leaves Android in touch mode, where no field takes focus by itself. */
async function enterTouchMode(phone: NativePhone): Promise<void> {
  await phone.adb.shell(`input tap ${String(Math.round(40 * phone.density))} ${String(Math.round(4 * phone.density))}`);
}

async function installed(phone: Pick<NativePhone, "adb">, pkg: string): Promise<boolean> {
  return (await phone.adb.shell(`pm list packages ${pkg}`)).split("\n").some((line) => line.trim() === `package:${pkg}`);
}

async function swipe(phone: NativePhone, from: { x: number; y: number }, dyDp: number): Promise<void> {
  const to = Math.round(from.y + dyDp * phone.density);
  await phone.adb.shell(`input swipe ${String(from.x)} ${String(from.y)} ${String(from.x)} ${String(to)} 180`);
  await sleepMs(900);
}

async function tapAt(phone: NativePhone, at: { x: number; y: number }): Promise<void> {
  await phone.adb.shell(`input tap ${String(at.x)} ${String(at.y)}`);
  await sleepMs(900);
}

const stowed = (phone: NativePhone, frame: Frame | undefined) =>
  frame !== undefined && heightDp(phone, frame) <= STOWED_MAX_HEIGHT_DP && widthDp(phone, frame) <= STOWED_MAX_WIDTH_DP;

const describe = (phone: NativePhone, frame: Frame | undefined) =>
  frame === undefined ? "no Ask Alpha window on screen" : `Ask Alpha ${String(Math.round(widthDp(phone, frame)))}x${String(Math.round(heightDp(phone, frame)))} dp at [${String(frame.left)},${String(frame.top)}][${String(frame.right)},${String(frame.bottom)}]`;

async function unstowOnHome(phone: NativePhone): Promise<Frame | undefined> {
  await home(phone);
  const at = await dock(phone);
  if (at !== undefined && stowed(phone, at)) await tapAt(phone, centre(at));
  return dock(phone);
}

/** What Ask Alpha reports of itself through `dumpsys activity service`: never what the conversation says. */
export interface OverlayState {
  readonly mode: string;
  readonly placement: string;
  readonly stowed: boolean;
  readonly windowType: number;
  readonly sheetDetent: string;
  readonly turnInFlight: boolean | undefined;
  readonly voiceListening: boolean;
  readonly identity: ReturnType<typeof voiceIdentity>;
  readonly idle: boolean;
  readonly recording: boolean;
  readonly released: boolean;
  readonly talk?: Frame;
  readonly stop?: Frame;
  readonly sheet?: Frame;
  readonly composer?: Frame;
  readonly expand?: Frame;
}

/** The overlay state `dumpsys activity service …AlphaFloatingOverlayService` prints. */
export function overlayState(dump: string): OverlayState | undefined {
  const field = (name: string) => new RegExp(`\\b${name}=(\\S+)`).exec(dump)?.[1];
  const frame = (name: string) => frameNamed(dump, name);
  const mode = field("mode");
  const turn = field("turnInFlight");
  if (mode === undefined) return undefined;
  const sheetFrame = frame("sheet");
  const composerFrame = frame("composer");
  const expandFrame = frame("expand");
  const talk = frame("talk"), stop = frame("stop");
  return {
    mode, placement: field("placement") ?? "", stowed: field("stowed") === "true", windowType: Number(field("windowType") ?? "0"),
    sheetDetent: field("sheetDetent") ?? "", turnInFlight: turn === "true" ? true : turn === "false" ? false : undefined,
    voiceListening: field("voiceListening") === "true",
    identity: voiceIdentity(field),
    idle: field("composerBusy") === "false" && turn === "false" && field("controlActive") === "false"
      && field("voicePaused") === "false" && field("attachments") === "0",
    recording: field("voiceListening") === "true" && field("recorderStarted") === "true" && field("recorderReleased") === "false",
    released: field("voiceListening") === "false" && field("voiceSpeaking") === "false"
      && field("recorderStarted") === "false" && field("recorderReleased") === "true",
    ...(talk && { talk }), ...(stop && { stop }),
    ...(sheetFrame === undefined ? {} : { sheet: sheetFrame }),
    ...(composerFrame === undefined ? {} : { composer: composerFrame }),
    ...(expandFrame === undefined ? {} : { expand: expandFrame }),
  };
}

function overlayDump(phone: NativePhone) {
  return phone.adb.shell(`dumpsys activity service ${ALPHA_PACKAGE}/.overlay.AlphaFloatingOverlayService`);
}

async function state(phone: NativePhone): Promise<OverlayState | undefined> {
  return overlayState(await overlayDump(phone));
}

async function openSheet(phone: NativePhone): Promise<OverlayState | undefined> {
  const at = await dock(phone);
  if (at === undefined) return undefined;
  if (stowed(phone, at)) await tapAt(phone, centre(at));
  const resting = await dock(phone);
  if (resting === undefined) return undefined;
  await swipe(phone, centre(resting), -90);
  return waitFor(async () => {
    const now = await state(phone);
    return now?.mode === "SHEET" && now.composer !== undefined ? now : undefined;
  }, 5000);
}

/** The sheet can extend behind the keyboard. Only the area above the composer contains replies. */
export function transcriptFrame({ mode, sheet, composer }: OverlayState): Frame | undefined {
  if (mode !== "SHEET" || !sheet || !composer || sheet.left < 0 || sheet.top < 0
    || composer.left < sheet.left || composer.right > sheet.right || composer.right <= composer.left
    || composer.top <= sheet.top || composer.bottom > sheet.bottom || composer.bottom <= composer.top) return undefined;
  return { ...sheet, bottom: composer.top };
}

/** The words in `frame` of the screen, read from a screenshot by tesseract on this machine. */
async function readText(phone: NativePhone, frame: Frame, name: string): Promise<string> {
  const file = await shot(phone, name);
  const crop = `${String(frame.right - frame.left)}x${String(frame.bottom - frame.top)}+${String(frame.left)}+${String(frame.top)}`;
  const cropped = path.join(phone.outDir, `${name}.crop.png`);
  await run("magick", [file, "-alpha", "off", "-crop", crop, "+repage", "-colorspace", "Gray", "-negate", "-resize", "200%", cropped]).catch(async () =>
    run("convert", [file, "-alpha", "off", "-crop", crop, "+repage", "-colorspace", "Gray", "-negate", "-resize", "200%", cropped]));
  const { stdout } = await run("tesseract", [cropped, "-", "--psm", "6"]);
  return stdout.split("\n").map((line) => line.replace(/\s+/g, " ").trim()).filter((line) => line !== "").join("\n");
}

async function ask(phone: NativePhone, prompt: string): Promise<string> {
  const typed = inputTextArgument(prompt);
  if (typed === undefined) throw new Error(`"${prompt}" cannot be typed with input text`);
  const open = await state(phone);
  if (open?.composer === undefined) throw new Error("the sheet shows no composer");
  await tapAt(phone, centre(open.composer));
  await phone.adb.shell(`input text ${typed}`);
  await phone.adb.shell("input keyevent KEYCODE_ENTER");
  await waitFor(async () => ((await state(phone))?.turnInFlight === true ? true : undefined), 8000, 300);
  const name = `reply-${prompt.replace(/\W+/g, "-").slice(0, 32)}`;
  const until = Date.now() + phone.replyMs;
  let last = "";
  while (Date.now() < until) {
    await sleepMs(2500);
    const now = await state(phone);
    if (now?.sheet === undefined) return "";
    const transcript = transcriptFrame(now);
    if (now.turnInFlight !== false || !transcript) {
      last = "";
      continue;
    }
    const said = await readText(phone, transcript, name);
    if (said === last && said !== "") return replyAfterPrompt(said, prompt);
    last = said;
  }
  return "";
}

/** Only use text after the requested turn in a settled, idle chat. */
export function replyAfterPrompt(text: string, prompt: string) {
  const lines = text.split("\n");
  const asked = lines.findLastIndex((line) => line.toLowerCase().includes(prompt.toLowerCase()) && line.length <= prompt.length + 4);
  if (asked < 0) return "";
  return lines.slice(asked + 1).filter((line) => !/Message Alpha/i.test(line)).join(" ").trim();
}

/** A fresh, enabled Core control must still lie within its visible window. */
export function voiceControl(overlay: OverlayState, host: Frame, key: "talk" | "stop") {
  const control = overlay[key];
  if (!control || control.right <= control.left || control.bottom <= control.top) return undefined;
  const point = centre(control);
  return point.x >= host.left && point.x < host.right && point.y >= host.top && point.y < host.bottom ? point : undefined;
}

async function stopRecording(phone: NativePhone, current: () => Promise<OverlayState>) {
  const overlay = await current();
  if (overlay.released) return false;
  const host = overlay.mode === "SHEET" ? await sheet(phone) : await dock(phone);
  const fresh = await current();
  const stop = fresh.voiceListening && fresh.mode === overlay.mode && host && voiceControl(fresh, host, "stop");
  if (!stop) throw new Error("Cannot confirm Stop. Check the phone and stop recording manually.");
  await tapAt(phone, stop);
  const released = await waitFor(async () => (await current()).released ? true : undefined, 6000);
  if (!released) throw new Error("Microphone release unconfirmed. Check the phone.");
  return true;
}

const pass = (evidence: string, screenshot?: string): NativeOutcome => ({ verdict: "pass", evidence, ...(screenshot === undefined ? {} : { screenshot }) });
const fail = (evidence: string, screenshot?: string): NativeOutcome => ({ verdict: "fail", evidence, ...(screenshot === undefined ? {} : { screenshot }) });
const setup = (evidence: string): NativeOutcome => ({ verdict: "needs-setup", evidence });

/** Check the keyguard and both overlay surfaces in the same window manager snapshot. */
export function lockedOverlayResult(dump: string): NativeOutcome {
  if (!/\bisKeyguardShowing=true\b/.test(dump)) return setup("The phone did not show a lock screen");
  const blocks = windowBlocks(dump);
  if (blocks.length === 0) return fail("No window inventory while locked");
  const overlay = blocks.find(overlayNotHidden);
  if (overlay) return fail(overlay.title + " was not confirmed hidden on the lock screen");
  return pass("Both the sheet and dock were hidden on the lock screen");
}

/** A partial install can never establish a suite-wide pass. Keep failures visible alongside absent hosts. */
export function hostResult(summary: string, absent: string[], problems: string[], file?: string): NativeOutcome {
  const missing = absent.length === 0 ? "" : "Missing packages " + absent.join(", ");
  if (problems.length > 0) return fail([...problems, missing].filter(Boolean).join(". "), file);
  return missing ? setup(missing) : pass(summary, file);
}

function sole<T>(items: readonly T[]): T | undefined {
  return items.length === 1 ? items[0] : undefined;
}

function soleDock(blocks: readonly NativeWindow[]) {
  const overlay = sole(blocks.filter(w => w.title === DOCK_WINDOW || w.title === SHEET_WINDOW));
  return overlay?.title === DOCK_WINDOW ? overlay : undefined;
}

function hasFields(block: string, fields: Record<string, string>) {
  const words = block.split(/\s+/);
  return Object.entries(fields).every(([key, value]) =>
    sole(words.filter(word => word.startsWith(key + "="))) === key + "=" + value);
}

function confirmedSurface(block: string, shown: boolean) {
  const visible = String(shown);
  return hasFields(block, {
    mDisplayId: "0", mHasSurface: "true", mWindowRemovalAllowed: "false",
    "isReadyForDisplay()": visible, shown: visible, isOnScreen: visible, isVisible: visible,
  }) && !/\bmViewVisibility=(?!0x0\b)/.test(block);
}

/** The same application overlay must be force-hidden over the focused host and visible again over Home. */
function policyDock(dump: string, uid: string, focus: string, home: boolean): string | undefined {
  const current = sole(dump.match(/^[ \t]*mCurrentFocus=.*$/gm) ?? [])?.trim();
  const identity = /^mCurrentFocus=Window\{([0-9a-f]+) (u\d+) ([\w.]+\/[\w.$]+)\}$/.exec(current ?? "");
  if (!identity || identity[3] !== focus || !hasFields(dump, { mTopFocusedDisplayId: "0", isKeyguardShowing: "false" })) return undefined;
  const [, token, user] = identity;
  if (user !== "u" + String(Math.floor(Number(uid) / 100_000))) return undefined;
  const pkg = focus.split("/")[0];
  const app = sole(dump.match(/^[ \t]*mFocusedApp=.*$/gm) ?? []);
  const record = /ActivityRecord\{\S+ (u\d+) ([\w.]+\/[\w.$]+) t(\d+)\}/.exec(app ?? "");
  if (!record || record[1] !== user || record[2].replace("/.", "/" + pkg + ".") !== focus) return undefined;
  const blocks = windowBlocks(dump);
  const target = sole(blocks.filter(w => w.title === focus))?.block;
  const overlay = soleDock(blocks);
  if (!target || !overlay || !target.includes(`Window{${token} ${user} ${focus}}:`) ||
      !confirmedSurface(target, true) || !hasFields(target, { package: pkg, ty: "BASE_APPLICATION", taskId: record[3] })) return undefined;
  const dock = overlay.block;
  const id = /^[ \t]*Window #\d+ Window\{([0-9a-f]+) (u\d+) AskAlphaOverlay\}:/.exec(dock);
  if (!id || id[2] !== user || id[1] === token || !confirmedSurface(dock, home) ||
      !hasFields(dock, { mOwnerUid: uid, package: ALPHA_PACKAGE, appop: "SYSTEM_ALERT_WINDOW", ty: "APPLICATION_OVERLAY" })) return undefined;
  const hides = (block: string) => /^ *pfl=(?:[A-Z_0-9]+ )*HIDE_NON_SYSTEM_OVERLAY_WINDOWS(?: |$)/m.test(block);
  if (home) {
    if (hides(target) || !dump.split("\n").some(line => line.includes(" #" + record[3] + " type=home ") && line.includes(" visible=true ")) ||
        /\b(?:mForceHideNonSystemOverlayWindow=true|mPolicyVisibility=false)\b/.test(dock)) return undefined;
  } else if (!hides(target) || (target.match(/^ *pfl=/gm)?.length !== 1) || blocks.some(w => w.block !== target && hides(w.block) && w.visibility !== "hidden") ||
      !hasFields(dock, {
        mPolicyVisibility: "false", mLegacyPolicyVisibilityAfterAnim: "false", mAppOpVisibility: "true",
        parentHidden: "false", mPermanentlyHidden: "false", mHiddenWhileSuspended: "false",
        mForceHideNonSystemOverlayWindow: "true",
      })) return undefined;
  return id[1] + " " + user;
}

async function accessibilityOff(phone: NativePhone) {
  const accessibility = await phone.adb.shell("settings --user current get secure enabled_accessibility_services && settings --user current get secure accessibility_enabled");
  return /^(?:null)?\r?\n0$/.test(accessibility.trimEnd());
}

async function externalDockPolicy(phone: NativePhone, inventory: readonly NativeWindow[], focus: string, home: boolean) {
  const dock = soleDock(inventory);
  if (dock?.visibility !== (home ? "visible" : "hidden")) return undefined;
  const packages = await phone.adb.shell("pm list packages -U --user current " + ALPHA_PACKAGE);
  const owner = /^package:([\w.]+) uid:([1-9]\d*)$/.exec(packages.trim());
  if (!owner || owner[1] !== ALPHA_PACKAGE || !hasFields(await overlayDump(phone), { mode: "PILL", windowType: String(APPLICATION_OVERLAY), sheet: "none" })) return undefined;
  if (!await accessibilityOff(phone)) return undefined;
  const snapshot = await phone.adb.shell("dumpsys window");
  const identity = policyDock(snapshot, owner[2], focus, home);
  return identity && dock.block.includes("Window{" + identity + " " + DOCK_WINDOW + "}:")
    ? owner[2] + "/" + identity : undefined;
}

/** Every criterion of native mode, in the order a run walks them. */
export const NATIVE_CRITERIA: readonly NativeCriterion[] = [
  {
    id: "floats-home",
    criterion: "Ask Alpha floats over Home as the whole bar",
    needsAgent: false,
    run: async (phone) => {
      const at = await unstowOnHome(phone);
      const file = await shot(phone, "floats-home");
      return at !== undefined && !stowed(phone, at) ? pass(describe(phone, at), file) : fail(describe(phone, at), file);
    },
  },
  {
    id: "floats-native-apps",
    criterion: "Ask Alpha rests over each native dock host and stays clear of Assistant and Camera",
    needsAgent: false,
    run: async (phone) => {
      const absent: string[] = [];
      const problems: string[] = [];
      let file: string | undefined;
      for (const pkg of LAUNCHERS) {
        if (!(await installed(phone, pkg))) { absent.push(pkg); continue; }
        const failure = await launch(phone, pkg);
        if (failure) { problems.push(failure); continue; }
        await sleepMs(1200);
        const hidden = HIDDEN_AT_REST.includes(pkg);
        const observed = await waitFor(async () => nativeHostAtRest(await windows(phone), pkg) ? true : undefined, 6000);
        if (!(await focusedWindow(phone.adb)).startsWith(pkg + "/")) problems.push(`${pkg} lost focus`);
        else if (!observed) problems.push(`expected ${hidden ? "no dock" : "a dock"} over ${pkg}`);
        file = await shot(phone, `floats-native-${pkg.split(".").at(-1)}`);
      }
      await home(phone);
      return hostResult(`over ${NATIVE_DOCK_HOSTS.join(", ")}, hidden over ${HIDDEN_AT_REST.join(", ")}`, absent, problems, file);
    },
  },
  {
    id: "floats-other-apps",
    criterion: "Ask Alpha floats over the installed external browser and Files hosts",
    needsAgent: false,
    run: async (phone) => {
      const problems: string[] = [];
      let file: string | undefined;
      const seen: string[] = [];
      const unavailable: string[] = [];
      const protectedHosts: string[] = [];
      let blocked: { dock: string; file: string } | undefined;
      for (const pkg of OTHER_APPS) {
        if (!(await installed(phone, pkg))) continue;
        const route = await externalRoute(phone, pkg);
        if (!route) { unavailable.push(pkg); continue; }
        seen.push(pkg + (route.picker ? " (file picker)" : " (launcher)"));
        const failure = await launch(phone, pkg, route.args);
        if (failure) { problems.push(failure); continue; }
        const at = await waitFor(async () => restingDock(windowBlocks(await windows(phone))), 6000);
        file = await shot(phone, `floats-${pkg}`);
        const observed = windowBlocks(await windows(phone));
        const focus = await focusedWindow(phone.adb);
        if (!focus.startsWith(pkg + "/")) problems.push(`${pkg} lost focus`);
        else if (at === undefined) {
          const hidden = await externalDockPolicy(phone, observed, focus, false).catch(() => undefined);
          if (hidden && (!blocked || blocked.dock === hidden)) {
            protectedHosts.push(pkg);
            blocked = { dock: hidden, file };
          } else problems.push(`missing over ${pkg}`);
        } else if (!soleDock(observed) || !restingDock(observed)) problems.push(`no unambiguous resting dock over ${pkg}`);
      }
      await home(phone);
      const summary = seen.length ? "Checked " + seen.join(", ") : "No external host opened";
      let evidence = unavailable.length ? summary + ". No launch route for " + unavailable.join(", ") : summary;
      if (blocked) {
        const restored = await waitFor(async () => {
          const inventory = windowBlocks(await windows(phone));
          return restingDock(inventory) ? inventory : undefined;
        }, 6000);
        const recovered = restored && await externalDockPolicy(phone, restored, await focusedWindow(phone.adb), true).catch(() => undefined);
        evidence += ". Android force-hid Core's application overlay over " + protectedHosts.join(", ")
          + " (HIDE_NON_SYSTEM_OVERLAY_WINDOWS, mForceHideNonSystemOverlayWindow=true, Accessibility off)";
        if (recovered !== blocked.dock) problems.push("The same dock did not recover on Home");
        else evidence += ". The same dock returned on Home";
      }
      if (problems.length) return fail(evidence + ". " + problems.join("; "), file);
      if (blocked) return { ...setup(evidence), screenshot: blocked.file };
      return seen.length ? pass(evidence, file) : setup(evidence);
    },
  },
  {
    id: "keyboard-closed-on-launch",
    criterion: "No native app opens the keyboard when it opens, so Ask Alpha is not hidden behind it",
    needsAgent: false,
    run: async (phone) => {
      const absent: string[] = [];
      const problems: string[] = [];
      for (const pkg of LAUNCHERS) {
        if (!(await installed(phone, pkg))) { absent.push(pkg); continue; }
        await phone.adb.shell(`am force-stop ${pkg}`);
        const failure = await launch(phone, pkg);
        if (failure) { problems.push(failure); continue; }
        await sleepMs(1200);
        const keyboard = await phone.adb.shell("dumpsys input_method | grep mInputShown");
        if (!(await focusedWindow(phone.adb)).startsWith(pkg + "/")) problems.push(`${pkg} lost focus`);
        else if (/mInputShown=true/.test(keyboard)) problems.push(`keyboard opened with ${pkg}`);
        else if (!/mInputShown=false/.test(keyboard)) problems.push(`keyboard status unknown for ${pkg}`);
      }
      await home(phone);
      return hostResult("keyboard stayed closed across all native launchers", absent, problems);
    },
  },
  {
    id: "stowed-over-app-bar-apps",
    criterion: "Over apps with their own bottom bar (Messages, Phone, Contacts) Ask Alpha rests as the small white pill above that bar, never gone and never on it",
    needsAgent: false,
    run: async (phone) => {
      const absent: string[] = [];
      const problems: string[] = [];
      let file: string | undefined;
      for (const app of APP_BAR_APPS) {
        const pkg = `ai.alphacompute.native.${app}`;
        if (!(await installed(phone, pkg))) { absent.push(pkg); continue; }
        const failure = await launch(phone, pkg);
        if (failure) { problems.push(failure); continue; }
        const at = await waitFor(async () => {
          const frame = await dock(phone);
          return stowed(phone, frame) ? frame : undefined;
        }, 4000);
        file = await shot(phone, `stowed-over-${app}`);
        if (!(await focusedWindow(phone.adb)).startsWith(pkg + "/")) problems.push(`${app} lost focus`);
        else if (at === undefined) problems.push(`${app}: ${describe(phone, await dock(phone))}`);
        else if (at.bottom > phone.height - APP_BAR_CLEARANCE_DP * phone.density) problems.push(`${app}: the pill sits on the app's bottom bar (${describe(phone, at)})`);
      }
      await home(phone);
      return hostResult(`stowed over ${APP_BAR_APPS.join(", ")}`, absent, problems, file);
    },
  },
  {
    id: "drag-down-stows",
    criterion: "Dragging Ask Alpha down collapses it into the small white pill",
    needsAgent: false,
    run: async (phone) => {
      const bar = await unstowOnHome(phone);
      if (bar === undefined) return fail("no Ask Alpha on Home");
      await swipe(phone, centre(bar), 60);
      const at = await dock(phone);
      const file = await shot(phone, "drag-down-stows");
      return stowed(phone, at) ? pass(describe(phone, at), file) : fail(`after a drag down: ${describe(phone, at)}`, file);
    },
  },
  {
    id: "stow-survives-app-switch",
    criterion: "The pill stays collapsed when the owner switches apps",
    needsAgent: false,
    run: async (phone) => {
      if (!stowed(phone, await dock(phone))) return setup("Ask Alpha was not stowed; run drag-down-stows first");
      const pkg = nativePackage("Files");
      const failure = await launch(phone, pkg);
      if (failure) return await installed(phone, pkg) ? fail(failure) : setup("Files is not installed");
      const at = await waitFor(() => dock(phone), 6000);
      const file = await shot(phone, "stow-survives-app-switch");
      return stowed(phone, at) ? pass(`over Files: ${describe(phone, at)}`, file) : fail(`over Files: ${describe(phone, at)}`, file);
    },
  },
  {
    id: "tap-unstows",
    criterion: "Tapping the white pill brings Ask Alpha back",
    needsAgent: false,
    run: async (phone) => {
      const pill = await dock(phone);
      if (!stowed(phone, pill) || pill === undefined) return setup("Ask Alpha was not stowed");
      await tapAt(phone, centre(pill));
      const at = restingDock(windowBlocks(await windows(phone)));
      const file = await shot(phone, "tap-unstows");
      if (!at) return fail("No visible dock with the sheet closed", file);
      return stowed(phone, at) ? fail(describe(phone, at), file) : pass(describe(phone, at), file);
    },
  },
  {
    id: "swipe-up-unstows",
    criterion: "Dragging the white pill up brings Ask Alpha back",
    needsAgent: false,
    run: async (phone) => {
      const bar = await dock(phone);
      if (bar === undefined) return fail("no Ask Alpha on screen");
      await swipe(phone, centre(bar), 60);
      const pill = await dock(phone);
      if (!stowed(phone, pill) || pill === undefined) return fail(`a drag down did not stow: ${describe(phone, pill)}`);
      await swipe(phone, centre(pill), -60);
      const at = await dock(phone);
      const file = await shot(phone, "swipe-up-unstows");
      await home(phone);
      return at !== undefined && !stowed(phone, at) ? pass(describe(phone, at), file) : fail(describe(phone, at), file);
    },
  },
  {
    id: "sheet-full-and-back",
    criterion: "The sheet opens, fills the screen, and Back steps down to the sheet, then puts it away",
    needsAgent: false,
    run: async (phone) => {
      await unstowOnHome(phone);
      const opened = await openSheet(phone);
      if (opened === undefined) return fail("a drag up did not open the sheet");
      const half = await shot(phone, "sheet-half");
      if (opened.expand === undefined) return fail("the sheet shows no Expand chat control", half);
      await tapAt(phone, centre(opened.expand));
      await sleepMs(700);
      const full = await state(phone);
      const fullShot = await shot(phone, "sheet-full");
      await pressKey(phone.adb, "BACK");
      await sleepMs(900);
      const afterBack = await state(phone);
      const backShot = await shot(phone, "sheet-back-from-full");
      await pressKey(phone.adb, "BACK");
      await sleepMs(900);
      const closed = await waitFor(async () => {
        const status = await state(phone);
        if (status?.mode !== "PILL" || status.sheet !== undefined) return undefined;
        return restingDock(windowBlocks(await windows(phone)));
      }, 4000);
      const problems = [
        ...(full?.sheetDetent === "FULL" ? [] : [`Expand chat left the sheet ${full?.sheetDetent ?? "gone"}`]),
        ...(afterBack?.mode === "SHEET" && afterBack.sheetDetent === "HALF" ? [] : [`Back from the full screen left ${afterBack?.mode ?? "nothing"} ${afterBack?.sheetDetent ?? ""}`]),
        ...(closed ? [] : ["a second Back did not restore a visible dock with the sheet gone"]),
      ];
      return problems.length === 0 ? pass(`half ${half}, full ${fullShot}`, backShot) : fail(problems.join("; "), backShot);
    },
  },
  {
    id: "calendar-dock-and-back",
    criterion: "The shared dock opens Core’s sheet over Calendar and Back restores Calendar",
    needsAgent: false,
    run: async (phone) => {
      const pkg = nativePackage("Calendar");
      const failure = await launch(phone, pkg);
      if (failure) return await installed(phone, pkg) ? fail(failure) : setup("Calendar is not installed");
      const windowType = await accessibilityOff(phone) ? APPLICATION_OVERLAY : ACCESSIBILITY_OVERLAY;
      const ready = await waitFor(async () => {
        const resting = await state(phone);
        return resting?.mode === "PILL" && resting.windowType === windowType ? await dock(phone) : undefined;
      }, 6000);
      if (!ready || !await inFront(phone.adb, "Calendar") || !(await focusedWindow(phone.adb)).startsWith(pkg + "/")) {
        return fail("Calendar and Core’s resting dock were not both present for window type " + String(windowType));
      }
      const opened = await openSheet(phone);
      if (opened?.windowType !== windowType || !opened.sheet || !await sheet(phone)
          || !await inFront(phone.adb, "Calendar") || await focusedWindow(phone.adb) !== SHEET_WINDOW) {
        return fail("Core’s sheet did not take focus over Calendar");
      }
      const file = await shot(phone, "calendar-dock");
      for (let attempt = 0; attempt < 3; attempt++) {
        if (!await inFront(phone.adb, "Calendar") || await focusedWindow(phone.adb) !== SHEET_WINDOW) break;
        await pressKey(phone.adb, "BACK");
        await sleepMs(600);
      }
      const restored = await waitFor(async () => {
        const after = await state(phone);
        if (after?.mode !== "PILL" || after.windowType !== windowType || !nativeHostAtRest(await windows(phone), pkg)) return undefined;
        return await inFront(phone.adb, "Calendar") && (await focusedWindow(phone.adb)).startsWith(pkg + "/") ? true : undefined;
      }, 5000);
      if (!restored) return fail("Back did not restore Calendar and its dock", file);
      if ((await accessibilityOff(phone)) !== (windowType === APPLICATION_OVERLAY)) return fail("Accessibility changed during the Calendar check", file);
      return pass("Core opened over Calendar and Back restored its dock on window type " + String(windowType), file);
    },
  },
  {
    id: "hidden-on-lock-screen",
    criterion: "Locking with Ask Alpha open hides both the sheet and dock",
    needsAgent: false,
    run: async (phone) => {
      await unstowOnHome(phone);
      if (!await openSheet(phone) || !await sheet(phone)) return fail("Could not open the sheet before locking");
      try {
        await pressKey(phone.adb, "SLEEP");
        await sleepMs(1500);
        await pressKey(phone.adb, "WAKEUP");
        await sleepMs(2500);
        const result = lockedOverlayResult(await phone.adb.shell("dumpsys window"));
        if (result.verdict === "needs-setup") return result;
        return { ...result, screenshot: await shot(phone, "lock-screen") };
      } finally {
        await wakeAndUnlock(phone.adb);
      }
    },
  },
  {
    id: "screen-vision",
    criterion: "Asked what is on screen over another app, Alpha describes that app",
    needsAgent: true,
    run: async (phone) => {
      let opened = false;
      for (const pkg of FILES_HOSTS) {
        if (!await installed(phone, pkg)) continue;
        const route = await externalRoute(phone, pkg);
        if (!route) continue;
        const failure = await launch(phone, pkg, route.args);
        if (failure) return fail(failure);
        opened = true;
        break;
      }
      if (!opened) return setup("No Files launcher or document picker");
      await sleepMs(1500);
      if ((await openSheet(phone)) === undefined) return fail("the sheet did not open over Files");
      const reply = await ask(phone, "What is on my screen?");
      const file = await shot(phone, "screen-vision");
      await home(phone);
      if (reply === "") return fail("no reply", file);
      if (reply.includes(SCREEN_UNAVAILABLE)) return fail(reply, file);
      return /files|recent|downloads|browse|images|documents|storage/i.test(reply) ? pass(reply.slice(0, 300), file) : fail(`the reply names nothing Files shows: ${reply.slice(0, 300)}`, file);
    },
  },
  {
    id: "agent-opens-app",
    criterion: "From chat, Alpha opens another app, and Ask Alpha stays over it",
    needsAgent: true,
    run: async (phone) => {
      await unstowOnHome(phone);
      if ((await openSheet(phone)) === undefined) return fail("the sheet did not open");
      const reply = await ask(phone, "Open Calendar");
      const opened = await waitFor(async () => await inFront(phone.adb, "Calendar") ? true : undefined, 8000);
      const at = await waitFor(async () => (await dock(phone)) ?? (await sheet(phone)), 3000);
      const file = await shot(phone, "agent-opens-app");
      await home(phone);
      if (opened !== true) return fail(`Calendar did not come to the front; reply: ${reply.slice(0, 200)}`, file);
      return at !== undefined ? pass(`Calendar opened; reply: ${reply.slice(0, 200)}`, file) : fail("Calendar opened, but Ask Alpha left the screen", file);
    },
  },
  {
    id: "voice-survives-app-switch",
    criterion: "Voice started from Ask Alpha keeps listening while the owner goes Home and opens apps",
    needsAgent: false,
    run: async (phone) => {
      const second = await installed(phone, "org.mozilla.firefox") ? "org.mozilla.firefox" : "ai.alphacompute.native.notes";
      const apps = ["ai.alphacompute.native.files", second];
      for (const pkg of apps) if (!await installed(phone, pkg)) return setup(`Missing ${pkg}`);
      const initial = await state(phone);
      if (!initial?.identity || !initial.released || !initial.idle) return setup("Start with an idle composer and microphone on a debug Core with voice generation diagnostics");
      const observe = followVoice(initial.identity);
      const bar = await unstowOnHome(phone);
      const launcher = await focusedWindow(phone.adb);
      const ready = await state(phone);
      const talk = ready?.mode === "PILL" && ready.released && ready.idle && bar && voiceControl(ready, bar, "talk");
      if (!launcher || !talk || observe(ready?.identity) !== "waiting") return fail("No unchanged idle Ask Alpha Talk control on Home");
      const current = async () => {
        const now = await state(phone);
        const phase = observe(now?.identity);
        if (!now || phase === "lost" || (phase === "waiting" && !now.released)) {
          observe(undefined);
          throw new Error("Voice session changed or unavailable. No further input sent. Check the microphone.");
        }
        return now;
      };
      const stillRecording = async () => {
        if (!(await current()).recording) throw new Error("Recording ended before switching apps");
      };
      const problems: string[] = [];
      let file: string | undefined;
      let stopped: boolean;
      try {
        await tapAt(phone, talk);
        if (!await waitFor(async () => (await current()).recording ? true : undefined, 6000)) {
          return fail("Talk did not acquire the microphone", await shot(phone, "voice-start"));
        }
        for (const pkg of apps) {
          const failure = await launch(phone, pkg, undefined, stillRecording);
          if (failure) { problems.push(failure); break; }
          await sleepMs(1500);
          if (!(await focusedWindow(phone.adb)).startsWith(pkg + "/")) problems.push(`${pkg} lost focus`);
          if (!(await current()).recording) { problems.push(`recording stopped over ${pkg}`); break; }
        }
        await stillRecording();
        await pressKey(phone.adb, "HOME");
        await sleepMs(1500);
        if (await focusedWindow(phone.adb) !== launcher) problems.push("Home did not regain focus");
        if (!(await current()).recording) problems.push("recording stopped on Home");
        file = await shot(phone, "voice-after-switches");
      } finally {
        stopped = await stopRecording(phone, current);
      }
      if (!stopped) problems.push("recording ended before Stop");
      return hostResult(`The same recorder was active over ${apps.join(", ")} and Home. Stop released the microphone.`, [], problems, file);
    },
  },
];

const draftEditors = {
  "New event": { app: "Calendar", receipt: /^Filled the event draft\.$/ },
  "New contact": { app: "Contacts", receipt: /^Filled the contact draft\.$/ },
  "New reminder": { app: "Reminders", receipt: /^Filled the reminder draft\.$/ },
  "New list": { app: "Reminders", receipt: /^Filled the list draft\.$/ },
  "Start chat": { app: "Messages", receipt: /^Done\.$/ },
} as const;
type DraftApp = (typeof draftEditors)[keyof typeof draftEditors]["app"];
type UnlinkedApp = "Signal" | "Slack" | "Telegram";
type LiveApp = DraftApp | UnlinkedApp | "Assistant" | "Browser" | "Camera" | "Clock" | "Files" | "HUD" | "Inbox" | "Maps" | "Notes" | "Phone" | "Photos" | "Settings" | "Wallet" | "Workflows";

const nativePackage = (app: LiveApp) => app === "Settings" ? "ai.alphacompute.os.settings"
  : app === "HUD" ? "ai.alphacompute.os.overlay" : "ai.alphacompute.native." + app.toLowerCase();

function nativeComponent(app: LiveApp) {
  return nativePackage(app) + (app === "Settings" ? "/.AlphaSettingsHubActivity"
    : app === "HUD" ? "/.AlphaPhoneUseHudActivity"
    : "/ai.alphacompute.nativeapp." + app.toLowerCase() + "." + app + "Activity");
}

async function inFront(adb: Adb, app: LiveApp) {
  const top = await adb.shell("dumpsys activity activities | grep -m 1 topResumedActivity=");
  return top.includes(" u0 " + nativeComponent(app) + " ");
}

type DraftReview = { readonly title: string; readonly detail: string };

class LivePrerequisite extends Error {}

/** Shell UI automation can disconnect accessibility services, including the host of an open Ask Alpha sheet. */
export async function liveWindow(adb: Pick<Adb, "shell" | "host">, pkg: string, expected?: DraftReview, density?: number) {
  const settings = await adb.shell("settings --user current get secure enabled_accessibility_services && settings --user current get secure accessibility_enabled");
  if (!/^(?:null)?\r?\n(?:0|null)$/u.test(settings.trimEnd())) {
    throw new LivePrerequisite("Window inspection can interrupt accessibility services. Use a disposable emulator with those services off and permission for Core to display over other apps.");
  }
  const xml = await adb.host(["exec-out", "uiautomator", "dump", "/dev/tty"]).catch(() => "");
  const window = density && (pkg === nativePackage("Files") || pkg === nativePackage("Notes")
    || pkg === nativePackage("Contacts") || pkg === nativePackage("Reminders") || pkg === nativePackage("Settings"))
    ? restingDock(windowBlocks(await adb.shell("dumpsys window windows"))) : undefined;
  const keyboard = pkg === nativePackage("Reminders") && xml.includes('focused="true"')
    ? focusedKeyboard(await adb.shell("dumpsys window displays"), nativeComponent("Reminders")) : undefined;
  return parseLiveWindow(xml, pkg, expected, window && density ? { window, density } : undefined, keyboard?.ime[1]);
}

const fullDate = new Intl.DateTimeFormat("en-US", { dateStyle: "full", timeZone: "UTC" });

/** Only a complete, package-matched window can establish a live checkpoint. */
export function parseLiveWindow(xml: string, pkg: string, expected?: DraftReview, dock?: { window: Frame; density: number }, keyboardTop?: number) {
  if (!xml.includes("</hierarchy>")) return undefined;
  const nodes = [...windowNodes(xml)].filter((node) => node.sized && node.pkg === pkg);
  if (nodes.length === 0) return undefined;
  if (pkg === ALPHA_PACKAGE && nodes.some((node) => node.label === "Try again")) {
    throw new Error("Core could not complete the turn and offered a retry. No retry was submitted.");
  }
  const decisions = nodes.filter(({ label }) => /^(Approve|Decline)$/iu.test(label));
  const review = pkg === ALPHA_PACKAGE && decisions.length > 0;
  if (review) {
    const visible = nodes.filter(({ label }) => label !== "");
    const index = visible.findIndex(({ label }) => label === expected?.title);
    if (!expected || index < 0 || visible[index + 1]?.label !== expected.detail
      || decisions.length !== 2 || visible[index + 2] !== decisions[0] || visible[index + 3] !== decisions[1]
      || decisions[0]?.label !== "Decline" || decisions[1]?.label !== "Approve"
      || !decisions.every(({ attrs }) => attrs.includes('class="android.widget.Button"')
        && attrs.includes('enabled="true"') && attrs.includes('clickable="true"'))) {
      throw new Error("Unexpected review. Leave it untouched.");
    }
  }
  if (pkg === ALPHA_PACKAGE && nodes.some(({ label, description, text, attrs }) =>
    /^(?:Clear reply or edit|Remove .+|Screen off|Private screen|Not now|Close attachments)$/iu.test(label)
    || /:id\/alpha_overlay_(?:attachments_strip|quote_bar|screen_chip)"/u.test(attrs)
    || (text !== "" && text === description && attrs.includes('class="android.widget.TextView"') && attrs.includes('clickable="true"')))) {
    throw new Error("Ask Alpha has a pending action, attachment, quote, edit or private screen. Leave it untouched.");
  }
  const editors = nodes.filter((node) => node.attrs.includes('class="android.widget.EditText"'));
  const fieldNodes = new Set(editors);
  const draftCaption = pkg === nativePackage("Files") ? "Name" : pkg === nativePackage("Clock") ? "Alarm label"
    : pkg === nativePackage("Maps") ? "Place name" : undefined;
  const fields = editors.map((editor) => {
    if (editor.description || !editor.attrs.includes('enabled="true"')) return editor;
    const blankEntry = !editor.text && (pkg === nativePackage("Messages") || pkg === nativePackage("Phone"));
    const focusedDate = pkg === nativePackage("Workflows") && editors.length === 4 && editor === editors[2]
      && editor.text !== "" && editor.attrs.includes('focused="true"');
    if (!blankEntry && !focusedDate && !(draftCaption && editors.length === 1 && editor.text)) return editor;
    const [child, ...captions] = nodes.filter((node) => node.parentIndex === editor.index && node.label);
    if (!child || !child.description || child.text
      || (focusedDate ? child.description !== workflowDate || child.left !== editor.left || child.right !== editor.right
        || child.top < editor.top || child.bottom > editor.bottom : child.bounds !== editor.bounds)
      || (draftCaption && child.description !== draftCaption)
      || !child.attrs.includes('class="android.view.View"') || !child.attrs.includes('clickable="false"')
      || !child.attrs.includes('enabled="true"') || child.attrs.includes('password="true"')) return editor;
    if (captions.length) {
      if (draftCaption !== "Place name" || captions.length !== 2 || captions[0]?.text !== draftCaption
        || captions[1]?.text !== "Use 1 to 300 characters on one line." || captions.some((node) =>
          node.description || !node.attrs.includes('class="android.widget.TextView"') || !node.attrs.includes('clickable="false"')
          || !node.attrs.includes('enabled="true"') || node.attrs.includes('password="true"')
          || node.left < editor.left || node.top < editor.top || node.right > editor.right || node.bottom > editor.bottom)) return editor;
      for (const caption of captions) fieldNodes.add(caption);
    }
    fieldNodes.add(child);
    return { ...editor, description: child.description };
  });
  const field = fields.length === 1 && fields[0]?.attrs.includes('enabled="true"') ? fields[0] : undefined;
  if (fields.some(({ attrs }) => attrs.includes('password="true"'))) throw new Error("A private field is visible.");
  if (pkg === ALPHA_PACKAGE && (fields.length > 1 || (fields.length === 1 && !field))) return undefined;
  const controls = nodes.filter((node) => !fieldNodes.has(node));
  const captions = controls.filter(({ attrs }) => pkg !== ALPHA_PACKAGE || !attrs.includes(`resource-id="${ALPHA_PACKAGE}:id/alpha_overlay_inference_notice"`));
  const labels = captions.flatMap(({ label, description }) => {
    if (pkg === ALPHA_PACKAGE) return [label];
    return description && description !== label ? [label, description] : [label];
  }).filter(Boolean);
  const has = (label: string) => labels.includes(label);
  const showsReplyEnd = (expected: RegExp) => {
    const start = captions.findLastIndex((node) => node.label === "Ask Alpha messages");
    const end = captions.findLastIndex((node) => node.label === "Add attachment");
    const viewport = captions[start];
    const footer = captions[end];
    if (!viewport || !footer || !field || start >= end) return false;
    const last = captions.slice(start + 1, end).findLast((node) => node.label !== "");
    return !!last && expected.test(last.label) && last.bottom > viewport.top
      && last.bottom <= Math.min(viewport.bottom, footer.top, field.top);
  };
  const selected = (label: string, source: "description" | "text" = "description") => {
    const matches = controls.filter((node) => node[source] === label);
    const target = matches[0];
    if (matches.length !== 1 || !target || !target.attrs.includes('enabled="true"')) return undefined;
    if (target.attrs.includes('class="android.widget.RadioButton"') && target.attrs.includes('checkable="true"')
      && target.attrs.includes('checked="true"') && target.attrs.includes('clickable="false"')) return true;
    const control = target.attrs.includes('clickable="true"') ? target.attrs : target.parent;
    if (!control?.includes(`package="${pkg}"`) || !control.includes('enabled="true"')
      || !control.includes('clickable="true"') || !control.includes('checkable="true"')) return undefined;
    if (control.includes('checked="true"')) return true;
    return control.includes('checked="false"') ? false : undefined;
  };
  const buttonEnabled = (label: string, value?: string) => {
    const matches = controls.filter((node) => node.description === label || (node.label === label &&
      (value === undefined || !node.attrs.includes('class="android.widget.TextView"')
        || !node.attrs.includes('clickable="false"') || node.parent?.includes('clickable="true"'))));
    const match = matches[0];
    if (matches.length !== 1 || !match) return undefined;
    const caption = match.attrs.includes('clickable="false"') && (match.attrs.includes('class="android.widget.TextView"')
      || (match.attrs.includes('class="android.view.View"') && match.description === label && !match.text));
    const owner = caption ? controls.find((node) => node.index === match.parentIndex) : match;
    if (!owner) return undefined;
    if (caption && (owner.label || !owner.attrs.includes('clickable="true"')
      || nodes.some((node) => node.parentIndex === owner.index && node !== match && node.label
        && !(value !== undefined && node.text === value && !node.description && node.attrs.includes('clickable="false"')
          && node.attrs.includes('class="android.widget.TextView"'))))) return undefined;
    if (!owner.attrs.includes('clickable="true"') && !owner.attrs.includes('class="android.widget.Button"')) return undefined;
    return owner.attrs.includes('enabled="true"') ? true : owner.attrs.includes('enabled="false"') ? false : undefined;
  };
  const disabled = (label: string) => buttonEnabled(label) === false;
  const dialReadout = (expected: string) => {
    const displays = controls.filter(({ attrs }) => attrs.includes('class="android.widget.HorizontalScrollView"'));
    return displays.length === 1 && displays[0]?.text === expected;
  };
  const exposes = (value: string) => controls.some((node) => node.label.includes(value) || node.description.includes(value));
  const button = (label: "Send" | "Minimize chat" | "Expand chat") => {
    const id = { Send: "alpha_overlay_send", "Minimize chat": "alpha_overlay_minimize", "Expand chat": "alpha_overlay_expand" }[label];
    const matches = nodes.filter((node) => node.description === label && node.attrs.includes('class="android.widget.ImageButton"')
      && node.attrs.includes(`:id/${id}"`) && node.attrs.includes('enabled="true"') && node.attrs.includes('clickable="true"'));
    return matches.length === 1 ? matches[0] : undefined;
  };
  const dates = pkg === nativePackage("Calendar") ? controls.flatMap(({ attrs, description, parent }) => {
    const day = /^(\w+, \w+ \d{1,2}, \d{4})(, today)?(?:, has events)?$/u.exec(description);
    const node = attrs.includes('clickable="true"') ? attrs : parent;
    if (!day || !node?.includes('clickable="true"') || !node.includes('package="' + pkg + '"') || node.includes('enabled="false"')) return [];
    const instant = Date.parse(day[1] + " UTC");
    if (!Number.isFinite(instant) || fullDate.format(instant) !== day[1]) return [];
    const iso = new Date(instant).toISOString().slice(0, 10);
    return [{ iso, month: iso.slice(0, 7), day: Number(iso.slice(-2)), today: !!day[2], selected: node.includes('checked="true"') }];
  }) : [];
  const selectedDates = dates.filter((date) => date.selected);
  const bar = dock && { ...dock.window, top: dock.window.top + Math.round(PILL_SHADOW_INSET_TOP_DP * dock.density) };
  const aboveDock = (label: string) => {
    const matches = controls.filter((node) => node.label === label || node.description === label);
    return !!bar && matches.length === 1 && matches.every((node) => node.bottom <= bar.top);
  };
  const rowAboveDock = (label: string, value: string | RegExp) => {
    const matches = controls.filter((node) => node.description === label || node.text === label);
    const description = matches.find((node) => node.description === label && !node.text);
    if (!bar || !description || matches.length !== 2) return false;
    const row = controls.find((node) => node.index === description.parentIndex);
    if (!row || row.bottom > bar.top || !row.attrs.includes('enabled="true"') || !row.attrs.includes('clickable="true"')) return false;
    const captions = controls.filter((node) => node.parentIndex === row.index && node.text);
    const detail = captions[1]?.text;
    return captions.length === 2 && captions[0]?.text === label && detail !== undefined
      && (typeof value === "string" ? detail === value : value.test(detail))
      && [description, ...captions].every((node) => node.top >= row.top && node.bottom <= row.bottom && node.attrs.includes('clickable="false"'));
  };
  const forms = pkg === nativePackage("Contacts") ? controls.filter(({ attrs }) => attrs.includes('class="android.widget.ScrollView"')) : [];
  const form = forms.length === 1 ? forms[0] : undefined;
  const fullForm = form && dock && fields.length === contactLabels.length
    && fields.every((field) => field.bottom <= Math.min(form.bottom, dock.window.top));
  const contactViewport = form && dock && bar && (fullForm ? form.bottom <= bar.top
    : form.bottom <= dock.window.top && form.attrs.includes('scrollable="true"')) ? form : undefined;
  const folders = pkg === nativePackage("Files") && has("AlphaRows5594") && bar;
  const reminders = pkg === nativePackage("Reminders") && field !== undefined && (field.description === "Search reminders"
    || controls.some((node) => node.parentIndex === field.index && node.description === "Search reminders"));
  const searchKeyboard = reminders && field.attrs.includes('focused="true"') && keyboardTop !== undefined;
  const parents = new Map(folders || reminders ? controls.map((node) => [node.index, node] as const) : []);
  const rows = folders || reminders ? controls.flatMap(({ text, parentIndex }) => {
    const row = (folders ? /^Row (\d{2})$/u : /^Orchid bench (\d{2})$/u).exec(text);
    if (!row || parentIndex === undefined) return [];
    const bounds = parents.get(parentIndex);
    if (!bounds?.attrs.includes('clickable="true"') || bounds.attrs.includes('enabled="false"')) return [];
    let viewport = bounds;
    while (!viewport.attrs.includes('scrollable="true"')) {
      const parent = viewport.parentIndex === undefined ? undefined : parents.get(viewport.parentIndex);
      if (!parent) return [];
      viewport = parent;
    }
    if (bounds.left < viewport.left || bounds.right > viewport.right
      || (folders && (bounds.left >= folders.right || bounds.right <= folders.left))) return [];
    return [{
      position: Number(row[1]),
      height: bounds.bottom - bounds.top,
      clear: bounds.top >= viewport.top && bounds.bottom <= Math.min(bar?.top ?? viewport.bottom, keyboardTop ?? viewport.bottom, viewport.bottom),
      behindBar: folders && bounds.top <= centre(folders).y && bounds.bottom > centre(folders).y,
    }];
  }) : [];
  const rowHeight = Math.max(0, ...rows.map((row) => row.height));
  const visibleRows = rows.filter((row) => row.clear && row.height === rowHeight).map((row) => row.position);
  const overlapsFolder = rows.some((row) => row.behindBar);
  return { visibleRows, searchKeyboard, overlapsFolder, aboveDock, rowAboveDock, contactViewport, labels, has, showsReplyEnd, selected, disabled, buttonEnabled, dialReadout, exposes, button, field, fields, review, dates,
    selectedDate: selectedDates.length === 1 ? selectedDates[0] : undefined };
}

type LiveWindow = NonNullable<Awaited<ReturnType<typeof liveWindow>>>;
const alarms = ({ has, fields }: LiveWindow) => fields.length === 0 && has("No alarms") && has("New alarm") && has("World");
const savedAlarms: Matches = ({ has, fields, labels }) => !fields.length && has("New alarm") && has("World")
  && labels.filter((text) => /^\d{1,2}:\d{2}$/u.test(text)).join(",") === "8:30,9:45"
  && labels.filter((text) => text.startsWith("Alarm options")).join(",") === "Alarm options in row 1,Alarm options in row 2"
  && has("Orchard") && has("Meadow") && !has("Brook");
const readSavedAlarms: LiveStep = {
  prompt: "What controls are visible", after: savedAlarms,
  reply: /^Alarms\s+Visible controls include (?:Alarms, )?Timers, Stopwatch, World, New alarm, Edit alarm in row 1, Edit alarm in row 2, Alarm options in row 1, Alarm options in row 2\.$/u,
};
const alarmMenu: Matches = ({ has, fields }) => !fields.length && has("Edit") && has("Delete") && !has("Dismiss missed alarm");
const secondAlarm = (name: string): Matches => ({ has, field }) => has("Edit alarm") && has("Cancel") && has("This alarm will stay off.")
  && has("9") && has("45") && has("AM") && field?.description === "Alarm label" && field.text === name;
const emptyTimers: Matches = ({ has, fields }) => fields.length === 0 && has("No timers") && has("New timer") && !has("Start timer");
const timerPresets = ["1m", "3m", "5m", "10m", "15m", "30m"];
const timerControls = "^Timers\\s+Visible controls include Alarms, (?:Timers, )?Stopwatch, World, New timer, " + timerPresets.join(", ") + ", ";
const pairedTimers = (second: "Pause" | "Resume"): Matches => ({ labels, has, fields }) =>
  !fields.length && has("New timer") && has("World") && !has("Start") && timerPresets.every(has)
  && labels.filter((text) => ["Maple", "Birch", "Pause", "Resume", "Delete timer"].includes(text)).join(",")
    === "Maple,Delete timer,Resume,Birch,Delete timer," + second;
const stopwatch = (action: "Start" | "Pause" | "Resume", lap: boolean): Matches => ({ labels, has, fields }) =>
  !fields.length && has("Stopwatch") && has("Alarms") && has(action)
  && labels.filter((text) => /^(?:Start|Pause|Resume)$/u.test(text)).length === 1
  && labels.filter((text) => /^Lap \d+(?: · (?:Fastest|Slowest))?$/u.test(text)).join(",").replace(/ · (?:Fastest|Slowest)$/u, "") === (lap ? "Lap 1" : "")
  && (action === "Start" ? has("00:00.00") : labels.some((text) => /^[0-9]{2}:\d{2}\.\d{2}$/u.test(text) && text !== "00:00.00"));
const timerDraft = (minutes: "05" | "06"): Matches => ({ has, labels, field }) =>
  field?.description === "Timer label" && !field.text && has("New timer") && has("Back to timers") && has("Start timer")
  && ["Hours", "Minutes", "Seconds"].every((unit) => has("Increase " + unit) && has("Decrease " + unit))
  && labels.filter((value) => /^\d{2}$/u.test(value)).join(":") === "00:" + minutes + ":00";
const repeatDays = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
const repeatMonday = (on: boolean): Matches => ({ has, selected }) => has("New alarm") && has("Cancel")
  && has("Weekdays") && has("Every day")
  && repeatDays.every((day) => selected("Repeat on " + day) === (day === "Monday" && on));
const readRepeat = (prompt: string, monday: boolean): LiveStep => ({
  prompt, after: repeatMonday(monday),
  reply: new RegExp("^New alarm\\s+Visible controls include " + repeatDays.map((day) =>
    "(?=.*Repeat on " + day + " \\(" + (monday && day === "Monday" ? "on" : "off") + "\\))").join(""), "u"),
});
const lowerAlarm = (duration: string, vibrate: boolean, silent = false): Matches => ({ has, selected, fields }) =>
  has("Cancel") && has("One-time") && has("Snooze duration") && has(duration) && !has("Close snooze duration")
  && fields.length === 1 && fields[0]?.text === "" && selected("Vibrate") === vibrate
  && (silent ? has("Silent") && has("Select sound") : has("Default alarm") && has("Mute alarm sound"));
const snoozePicker: Matches = ({ has, selected, fields }) => has("Close snooze duration") && !has("Cancel")
  && !has("Vibrate") && fields.length === 0 && ["5m", "10m", "15m", "20m", "30m"].every((label) => selected(label) === (label === "10m"));
const folderList: Matches = ({ has, fields, visibleRows }) => fields.length === 0 && has("AlphaRows5594") && has("Internal storage")
  && has("Parent folder") && has("Files options") && !has("Empty folder")
  && visibleRows.every((position, index) => position >= 1 && position <= 65 && position - index === visibleRows[0]);
function offeredFolders(ui: LiveWindow): readonly number[] {
  const maxControls = 16;
  const browseControls = 3;
  return ui.visibleRows.slice(0, maxControls - browseControls);
}
const firstFolders: Matches = (ui) => folderList(ui) && ui.overlapsFolder && ui.visibleRows[0] === 1;
const markedFolders = (first: boolean, second: boolean): Matches => ({ has, fields, selected }) => fields.length === 0
  && selected("Row 01", "text") === first && selected("Row 02", "text") === second
  && has(first && second ? "2 selected" : "1 selected") && has("Details") === !(first && second)
  && has("Cancel selection") && !has("Location") && !has("Orchard") && !has("Files options");
const selectedFolder = markedFolders(true, false);
const cancelSelection: LiveStep = {
  prompt: "Press Cancel selection", reply: /^Done\.$/u,
  after: (ui) => firstFolders(ui) && ui.has("Row 01") && !ui.has("Orchard") && !ui.has("Cancel selection") && !ui.has("1 selected"),
};
const selectedFolderDetails: Matches = ({ has, fields }) => fields.length === 0
  && ["Row 01", "Location", "Internal storage › AlphaRows5594", "Close", "Rename"].every(has) && !has("Orchard");
const deepFolders: Matches = (ui) => folderList(ui) && !ui.has("Row 01")
  && [61, 62, 63].every((position) => ui.visibleRows.includes(position)) && offeredFolders(ui).includes(61);
const samplePdf = "AlphaPages5594.pdf";
const sampleImage = "BetaIcon5594.png";
const previewFolder: Matches = ({ has, fields, labels, rowAboveDock }) => !fields.length
  && ["AlphaPreviews5594", "Parent folder", "Files options", "Internal storage", samplePdf, sampleImage].every(has)
  && labels.indexOf(samplePdf) < labels.indexOf(sampleImage)
  && [samplePdf, sampleImage].every((file) => rowAboveDock(file, /^\d+(?:[.,]\d+)? K?B · .+$/u))
  && !has("Close preview") && !has("Close filter");
const previewPage = (page: 1 | 2): Matches => ({ has, fields }) => !fields.length && has(samplePdf) && !has(sampleImage)
  && has("Close preview") && has("File actions") && has("Page " + page + " of 2") && !has("Page " + (3 - page) + " of 2")
  && has("Previous page") && has("Next page") && !has("Details") && !has("Location");
const imagePreview: Matches = ({ has, labels, fields }) => !fields.length && has("Close preview") && has("File actions")
  && ![samplePdf, "Next page", "Previous page", "Details", "Location"].some(has)
  && labels.filter((label) => label === sampleImage).length === 2;
const readPreviews: LiveStep = {
  prompt: "What controls are available", after: previewFolder,
  reply: /^Files\s+Visible controls include (?:Files options, Parent folder|Parent folder, Files options), Internal storage, Open PDF in position 1, Open image in position 2\.$/u,
};
const openImage: LiveStep = { prompt: "Press Open image in position 2", reply: /^Done\.$/u, after: imagePreview };
const closeImage: LiveStep = { prompt: "Tap Close preview", reply: /^Done\.$/u, after: previewFolder };
const openPdf: LiveStep = { prompt: "Press Open PDF in position 1", reply: /^Done\.$/u, after: previewPage(1) };
const nextPage: LiveStep = { prompt: "Press Next page", reply: /^Done\.$/u, after: previewPage(2) };
const closePdf: LiveStep = { prompt: "Press Close preview", reply: /^Done\.$/u, after: previewFolder };

function previewDetails(kind: "Image" | "PDF"): LiveStep[] {
  const image = kind === "Image";
  const details: Matches = ({ has }) => [image ? sampleImage : samplePdf, "Type", kind, "Location",
    "Internal storage › AlphaPreviews5594", "Close"].every(has) && !has(image ? samplePdf : sampleImage) && !has("Preview");
  return [
    { prompt: "Press File actions", reply: /^Done\.$/u,
      after: ({ has }) => has("Details") && has("Open in another app") && has("Share") && !has("Location") },
    { prompt: "Press Details", reply: /^Done\.$/u, after: details },
    { prompt: "What controls are visible right now", reply: /^File details\s+Visible controls include Close(?:, Rename, Delete)?\.$/u,
      after: details },
    { prompt: "Press Close", reply: /^Done\.$/u, after: image ? imagePreview : previewPage(2) },
  ];
}

function readFolders(prompt: string, ready: Matches) {
  return (before: LiveWindow): LiveStep => {
    if (!ready(before)) throw new LivePrerequisite("Keep the expected test folders fully visible above the Ask Alpha bar.");
    const folders = offeredFolders(before).map((position) => "Open folder in position " + position).join(", ");
    return {
      prompt,
      after: (ui) => ready(ui) && ui.visibleRows.join() === before.visibleRows.join(),
      reply: new RegExp("^Files\\s+Visible controls include "
        + "(?:Files options, Parent folder|Parent folder, Files options), Internal storage, " + folders + "\\.$", "u"),
    };
  };
}

const pausedTestClip = (elapsed?: string): Matches => ({ has, labels }) => has("AlphaSeekLab5594.mp4")
  && has("Play") && !has("Pause") && has("Close video") && has("Video position") && has("0:12")
  && labels.filter((label) => /^0:\d\d$/u.test(label)).length === 2 && (elapsed === undefined || has(elapsed));
const albumRows = ({ labels }: LiveWindow) => [...new Set(labels.filter((name) => /^Row(?:0[1-9]|1[0-8])$/u.test(name)))];
const allAlbums: Matches = (ui) => ui.has("Albums") && !ui.has("Back to albums") && albumRows(ui).length === 18;
const albumButtons = Array.from({ length: 18 }, (_, index) => "Open album in position " + (index + 1));
const contactLabels = ["Name", "Phone", "Second phone (optional)", "Email", "Company", "Job title", "Address", "Notes"] as const;

function contactFields({ has, contactViewport, fields }: LiveWindow) {
  if (!contactViewport || fields.length > contactLabels.length) return [];
  const intersecting = fields.filter((field) => field.top < contactViewport.bottom);
  const visible = intersecting.filter((field) => field.bottom <= contactViewport.bottom);
  if (visible.length < 4 || intersecting.length > visible.length + 1 || !fields.every((field, index) =>
    field.attrs.includes('enabled="true"') && field.top >= (fields[index - 1]?.bottom ?? contactViewport.top))) return [];
  const labels = contactLabels.slice(0, visible.length);
  return labels.every(has) ? labels : [];
}

const contactKinds = (workPhone: boolean, workEmail: boolean): Matches => (ui) => {
  const { has, fields, selected } = ui;
  return contactFields(ui).length > 0 && has("New contact") && has("Cancel") && has("Save") && fields.every((field) => !field.text)
    && selected("Phone Mobile") === !workPhone && selected("Phone Work") === workPhone
    && selected("Email Personal") === !workEmail && selected("Email Work") === workEmail;
};

function readContactTypes(work: boolean) {
  return (before: LiveWindow): LiveStep => {
    const labels = contactFields(before).join(", ");
    const after = contactKinds(work, work);
    if (!after(before)) throw new LivePrerequisite("Keep the empty contact form and its type choices clear of Ask Alpha.");
    const options = work
      ? "Phone Mobile, Phone Home, Phone Work (selected), Phone Other, Email Personal, Email Work (selected), Email Other"
      : "Phone Mobile (selected), Phone Home, Phone Work, Phone Other, Email Personal (selected), Email Work, Email Other";
    const controls = (labels + ", " + options + ", Cancel").replace(/[()]/gu, "\\$&");
    return {
      prompt: work ? "What controls are available" : "What controls are visible",
      after: (ui) => after(ui) && contactFields(ui).join(", ") === labels,
      reply: new RegExp("^New contact\\s+Visible controls include " + controls + "\\.$", "u"),
    };
  };
}
const world = ({ has, fields }: LiveWindow) => fields.length === 0 && has("No cities") && has("Add city");
const cityPicker = ({ has, field }: LiveWindow) => has("Add city") && has("Close add city") && field?.text === "" && !has("Clear search");
const searchedCity = (city: string) => ({ has, field }: LiveWindow) =>
  has("Close add city") && field?.text === city && has("Clear search") && has(city);
const london = searchedCity("London");
type Matches = (ui: LiveWindow) => boolean;
type LiveStep = { readonly prompt: string; readonly after: Matches; readonly reply: RegExp; readonly privateDraft?: string; readonly shownPrompt?: string; readonly review?: DraftReview };
type LiveInstruction = LiveStep | ((ui: LiveWindow) => LiveStep);
type LiveJourney = { readonly id: string; readonly app: LiveApp; readonly criterion: string; readonly initial: Matches; readonly steps: readonly LiveInstruction[] };

const pinnedLondon: Matches = ({ has, fields, labels }) => fields.length === 0 && has("Add city") && !has("No cities")
  && !has("Close add city") && !has("Clear search") && has("London")
  && labels.filter((label) => label.endsWith(" options")).join() === "London options";
const cityOptions: Matches = ({ has, fields }) => fields.length === 0 && has("Remove") && !has("Add city") && !has("Close add city");

const clockSteps = [
  { prompt: "What controls are visible", after: alarms, reply: /^Alarms\s+Visible controls include (?=.*World)(?=.*Timers)(?=.*Stopwatch)(?=.*New alarm)/ },
  { prompt: "Press World", after: world, reply: /^Done\.$/ },
  { prompt: "Press Add city", after: cityPicker, reply: /^Done\.$/ },
  { prompt: "Which panel is open and which fields are on it", after: cityPicker,
    reply: /^(?=[\s\S]*Add city is open in Clock\.)(?=[\s\S]*Field [“"]Search cities[”"]\.)/u },
  { prompt: "Fill Search cities with London", after: london, reply: /^Done\.$/ },
  { prompt: "Which fields can I fill", after: london, reply: /^Add city is open in Clock\. Field “Search cities”\.$/u },
  { prompt: "What controls are available", after: london,
    reply: /^Add city\s+Visible controls include (?=.*Search cities)(?=.*\bAdd city in result position 1\b)(?!.*London)/u },
] as const;

export function initialBlocker(app: LiveApp, ui: LiveWindow) {
  if (app === "Phone" && ui.has("Keypad") && !ui.has("Place call") && !ui.has("No recent calls")) {
    if (ui.has("Allow Call Log access to show recent calls") && (ui.has("Allow") || ui.has("Open Settings"))) {
      return "Phone needs Call Log access. Start from verified empty Recents on the disposable phone.";
    }
    if (ui.has("Couldn’t load calls") && ui.has("Retry call history")) {
      return "Phone could not read call history. Check the provider and retry before verifying empty Recents.";
    }
  }
  if (app === "Contacts" && ui.has("Allow access to view and edit your phone contacts.") && ui.has("Allow") && !ui.has("Save")) {
    return "Contacts requests access. Prepare an empty phone book with read and write access before running.";
  }
  if (app === "Files" && ui.has("Choose what Files can open") && ui.has("Allow all files access") && !ui.has("Files tools")) {
    return "Files is on the access screen. Start from the categories view on an empty test device with all-files access.";
  }
  if (app === "Calendar" && ui.has("Open month picker") && ui.has("New event") && !ui.has("Save")
    && ui.has("Some events may be missing.") && !ui.has("Checking calendars…") && !calendarDay(ui) && !practiceDay(ui)) {
    return "Calendar reports an incomplete read. The visible timeline could not be verified as empty.";
  }
  return undefined;
}

async function confirmWindow(phone: NativePhone, app: LiveApp, matches: Matches, stage: string, initial = false) {
  const { adb } = phone;
  let consecutive = 0;
  let reason = "No focused " + app + " window";
  let previousBlocker: string | undefined;
  const confirmed = await waitFor(async () => {
    if (!await inFront(adb, app)) throw new Error(app + " lost the foreground " + stage);
    const ui = await liveWindow(adb, nativePackage(app), undefined, phone.density);
    const blocker = initial && ui ? initialBlocker(app, ui) : undefined;
    if (blocker && blocker === previousBlocker) throw new LivePrerequisite(blocker);
    previousBlocker = blocker;
    consecutive = !blocker && ui && matches(ui) ? consecutive + 1 : 0;
    reason = !ui ? "No usable app hierarchy" : consecutive === 0 ? "Unexpected app controls" : "App controls did not settle";
    return consecutive === 2 ? ui : undefined;
  }, phone.replyMs);
  if (!confirmed) throw new Error(reason + " " + stage);
  return confirmed;
}

const empty = (ui: LiveWindow | undefined) => ui?.field && ui.field.description === "Message Alpha"
  && ["", "Message Alpha"].includes(ui.field.text) && ui.has("Ask Alpha sheet") && ui.has("Talk") && !ui.has("Send");

export function liveDraft(ui: LiveWindow | undefined, prompt: string, text: string) {
  if (!ui?.field?.attrs.includes('focused="true"') || ui.field.description !== "Message Alpha"
    || !ui.has("Ask Alpha sheet") || ui.has(prompt)) return undefined;
  if (text === "") return empty(ui) ? ui : undefined;
  return ui.field.text === text && ui.button("Send") ? ui : undefined;
}

type LiveSend = ScreenPoint & {
  readonly keyboard: NonNullable<ReturnType<typeof focusedKeyboard>>;
  readonly field: string;
  readonly send: string;
};

/** Only tap a draft still above the same keyboard in the same sheet, without retaining its contents. */
export function liveSend(ui: LiveWindow | undefined, keyboard: ReturnType<typeof focusedKeyboard>, before?: LiveSend): LiveSend | undefined {
  const send = ui?.button("Send");
  if (!ui?.field || !send || !keyboard) return undefined;
  const [left, top, right] = keyboard.ime;
  if ([ui.field, send].some((node) => node.left < left || node.right > right || node.bottom > top)) return undefined;
  const target = { x: send.x, y: send.y, keyboard, field: ui.field.bounds, send: send.bounds };
  return before && !isDeepStrictEqual(before, target) ? undefined : target;
}

/** Wait for the exact owner review, then two consecutive idle observations of this turn's answer. */
export function stableReply({ prompt, reply, privateDraft, shownPrompt, review }: LiveStep, privateValues = new Set<string>()) {
  if (privateDraft) privateValues.add(privateDraft);
  const checked = (ui: LiveWindow | undefined) => {
    for (const value of privateValues) {
      if (ui?.exposes(value)) throw new Error("Core echoed the private draft.");
    }
    return ui;
  };
  let phase: "required" | "waiting" | "closed" | undefined = review ? "required" : undefined;
  let previous: string | undefined;
  let clipped = false;
  return {
    checked,
    hasPriorReceipt: (ui: LiveWindow | undefined) => shownPrompt ? ui?.has(shownPrompt) : ui?.labels.some((text) => reply.test(text)),
    get waiting() { return phase === "waiting"; },
    get needsSpace() { return clipped; },
    observe(ui: LiveWindow | undefined, status: OverlayState | undefined) {
      clipped = false;
      const last = previous;
      previous = undefined;
      checked(ui);
      if (ui?.review) {
        if (!review || phase === "closed" || !ui.has("Ask Alpha sheet") || !ui.has("Stop")) {
          throw new Error("Unexpected review outside the current turn.");
        }
        phase = "waiting";
        return undefined;
      }
      if (phase === "waiting" && ui?.has("Ask Alpha sheet")) phase = "closed";
      if (!ui || status?.mode !== "SHEET" || status.turnInFlight !== false || !empty(ui) || ui.has("Stop") || ui.has("Thinking")) return undefined;
      const start = ui.labels.lastIndexOf("Ask Alpha messages");
      const end = ui.labels.lastIndexOf("Add attachment");
      if (start < 0 || end <= start + 1) return undefined;
      const ownerText = shownPrompt ?? (privateDraft || review ? undefined : prompt);
      const text = ui.labels[end - 1];
      const minimize = ui.button("Minimize chat");
      if (!text || !minimize) return undefined;
      const expected = reply.test(text);
      const refusal = text === "I couldn’t start that action because the screen changed or expired."
        ? "Core refused the action because the screen changed or expired."
        : text === "That control isn’t available to Ask Alpha on this screen."
          ? "Core could not use the requested control on this screen."
          : unavailableReply.test(text) ? "Core could not see the active app screen." : undefined;
      if (!expected && (!ownerText || !refusal)) return undefined;
      if (ownerText && (ui.labels[end - 2] !== ownerText || ui.labels.indexOf(ownerText) !== end - 2)) {
        clipped = !privateDraft && phase !== "required" && status.sheetDetent === "HALF" && start === end - 2 && !ui.has(ownerText);
        return undefined;
      }
      previous = text;
      if (!expected) {
        if (last !== text) return undefined;
        throw new Error(refusal + " No retry was submitted.");
      }
      if (phase === "required") throw new Error("Core reported completion without the required owner review.");
      return last === text ? minimize : undefined;
    },
  };
}

async function walkLive(phone: NativePhone, { id, app, steps, initial, criterion }: LiveJourney, ctx: CliContext): Promise<NativeOutcome> {
  const { adb } = phone;
  const stage = (step: LiveStep) => step.shownPrompt ?? (step.privateDraft || step.review ? "the draft request" : step.prompt);
  const manualVoice = id.startsWith("live-assistant-voice-");
  let recordTyping = !(app in unlinked) && app !== "HUD" && !manualVoice;
  const privateValues = new Set<string>();
  const keyboardFrame = async () => focusedKeyboard(await adb.shell("dumpsys window displays"), SHEET_WINDOW);
  const gestures = async () => (await adb.shell("cmd overlay lookup --user current android android:integer/config_navBarInteractionMode")).trim() === "2";
  let before = initial;
  let previousReply: RegExp | undefined;
  const typingScreenshots: string[] = [];
  for (const [index, instruction] of steps.entries()) {
    if (!await gestures()) return fail("Select gesture navigation on the disposable emulator before recording the live journey.");
    if (manualVoice) {
      const access = await adb.shell("dumpsys package " + nativePackage(app) + " | grep 'android.permission.RECORD_AUDIO: granted='");
      if (!/^android\.permission\.RECORD_AUDIO: granted=false(?:, [^\n]*)?$/u.test(access.trim())) {
        return setup("Start with microphone access denied for the standalone Assistant on the disposable emulator.");
      }
    }
    if (!await inFront(adb, app) || (await adb.shell("cmd role get-role-holders --user 0 android.app.role.ASSISTANT")).trim() !== ALPHA_PACKAGE) {
      return fail("Keep " + app + " in front with Alpha Core assigned as assistant.");
    }
    const visible = await confirmWindow(phone, app, before, typeof instruction === "function" ? "before selecting a control"
      : "before " + stage(instruction), instruction === steps[0]);
    const step = typeof instruction === "function" ? instruction(visible) : instruction;
    const { prompt, privateDraft } = step;
    const answer = stableReply(step, privateValues);
    const readCore = async () => answer.checked(await liveWindow(adb, ALPHA_PACKAGE));
    await adb.shell("input keyevent KEYCODE_ASSIST");
    const open = await waitFor(async () => {
      const ui = await readCore();
      return ui?.field?.attrs.includes('focused="true"') && ui.has("Ask Alpha sheet") && ui.has("Talk") ? ui : undefined;
    }, phone.replyMs);
    if (!empty(open) || open?.has(prompt)) {
      return fail("Need a focused, empty Core composer and a fresh chat before " + stage(step));
    }
    let previous: ReturnType<typeof focusedKeyboard>;
    const opened = await waitFor(async () => {
      const current = await keyboardFrame();
      const settled = isDeepStrictEqual(previous, current);
      previous = current;
      return settled ? current : undefined;
    }, phone.replyMs);
    if (!opened) {
      return fail("No stable keyboard over the navigation bar with Ask Alpha focused. Enable the software keyboard on the disposable emulator.");
    }
    const focusedDraft = async (text: string) => liveDraft(await readCore(), prompt, text);
    let prefix = "";
    for (const word of prompt.split(" ")) {
      const part = prefix ? " " + word : word;
      const typed = inputTextArgument(part);
      if (!typed || !await waitFor(() => focusedDraft(prefix), phone.replyMs) || !await inFront(adb, app)
        || (await keyboardFrame())?.token !== opened.token) {
        return fail("Could not safely type " + stage(step));
      }
      await adb.shell("input text " + shellWord(typed));
      prefix += part;
    }
    const draft = await waitFor(() => focusedDraft(prompt), phone.replyMs);
    if (!draft) return fail("Could not verify the exact focused draft and Send. Check for keyboard corrections. No Send tap was attempted for this turn.");
    const visibleSend = async (ui: LiveWindow | undefined, beforeCapture?: LiveSend) => {
      if (!ui || (previousReply && !ui.showsReplyEnd(previousReply)) || !await gestures() || !await inFront(adb, app)) return undefined;
      const keyboard = await keyboardFrame();
      return keyboard?.token === opened.token ? liveSend(ui, keyboard, beforeCapture) : undefined;
    };
    const send = await visibleSend(draft);
    if (!send) return fail("Keep the previous reply above the composer and the focused draft and Send above a visible keyboard with gesture navigation.");
    if ((privateDraft || step.review) && [open, draft].some(answer.hasPriorReceipt)) {
      return fail("The previous chat already shows a draft receipt.");
    }
    if (privateDraft || step.review) recordTyping = false;
    if (recordTyping) {
      const file = await shot(phone, id + "-typing" + (index === 0 ? "" : "-" + (index + 1)));
      let confirmed: LiveSend | undefined;
      try {
        confirmed = await visibleSend(await focusedDraft(prompt), send);
      } finally {
        if (!confirmed) fs.rmSync(file);
      }
      if (!confirmed) return fail("The sheet, draft, keyboard or navigation changed during capture.");
      typingScreenshots.push(file);
    }
    await tap(adb, send);
    let expanded = false;
    const minimize = await waitFor(async () => {
      if (!await inFront(adb, app)) throw new Error(app + " lost the foreground during the turn.");
      const ui = await liveWindow(adb, ALPHA_PACKAGE, step.review);
      const waiting = answer.waiting;
      const button = answer.observe(ui, await state(phone));
      const expand = !expanded && answer.needsSpace && ui?.button("Expand chat");
      if (expand && await inFront(adb, app)) {
        expanded = true;
        await tap(adb, expand);
      }
      if (!waiting && answer.waiting && !ctx.json) ctx.io.writeErr(`Waiting for your decision on the emulator for ${app}. The driver will leave the review untouched.\n`);
      return button;
    }, phone.replyMs);
    if (answer.waiting) return fail("Still waiting for the owner’s decision. The review was left untouched.");
    if (!minimize || !await inFront(adb, app)) return fail("No stable matching Core response for " + id);
    await tap(adb, minimize);
    await confirmWindow(phone, app, step.after, "after " + stage(step));
    if (app === "Assistant" && !nativeHostAtRest(await windows(phone), nativePackage(app))) {
      return fail("Could not verify the standalone Assistant is clear of the floating bar and sheet.");
    }
    before = step.after;
    previousReply = step.reply;
  }
  return { ...pass(criterion + ". Every turn showed the draft and Send above the keyboard with gesture navigation enabled.", typingScreenshots[0]),
    ...(typingScreenshots.length ? { typingScreenshots } : {}) };
}

const calendarDay: Matches = ({ has, labels, fields }) => {
  if (fields.length !== 0 || !has("Open month picker") || !has("New event") || has("Save") || has("Checking calendars…")
    || has("Today") || !labels.some((label) => label.endsWith(", today"))) return false;
  const notices = labels.filter((label) => label === "Some events may be missing.").length;
  return has("Nothing scheduled today") ? notices === 0 && !has("Retry") : notices === 2 && has("Retry");
};

const returnToToday: LiveStep = {
  prompt: "Press Today", reply: /^Done\.$/, after: (ui) => calendarDay(ui) && ui.selectedDate?.today === true,
};

const calendarTimeline = (iso: string): Matches => ({ has, fields, selectedDate }) =>
  has("Open month picker") && has("Today") && has("New event") && !has("Close event") && fields.length === 0
  && selectedDate?.iso === iso && !selectedDate.today;

function shiftCalendarWeek(direction: "Previous" | "Next") {
  return ({ selectedDate }: LiveWindow): LiveStep => {
    if (!selectedDate) throw new LivePrerequisite("Open the Day timeline with the selected date visible.");
    const target = new Date(selectedDate.iso);
    target.setUTCDate(target.getUTCDate() + (direction === "Next" ? 7 : -7));
    return {
      prompt: "Press " + direction + " week", reply: /^Done\.$/u,
      after: calendarTimeline(target.toISOString().slice(0, 10)),
    };
  };
}

const emptyEvent: Matches = ({ has, fields, selectedDate }) => has("Cancel") && has("Save") && has("Date")
  && fields.length === 3 && fields.every((field) => field.text === "") && selectedDate !== undefined;

function chooseDraftDate(today: boolean) {
  return (ui: LiveWindow): LiveStep => {
    const target = ui.dates.find((date) => !date.selected && date.today === today);
    if (!emptyEvent(ui) || !target) throw new LivePrerequisite("Use a blank event with Today and another date visible.");
    return {
      prompt: "Press Choose date " + target.iso, reply: /^Done\.$/u,
      after: (current) => emptyEvent(current) && current.selectedDate?.iso === target.iso,
    };
  };
}

const practiceDay: Matches = ({ has, fields, selectedDate }) => selectedDate?.today === true && fields.length === 0
  && has("Open month picker") && has("New event") && has("Willow practice") && has("All day")
  && !has("Willow exhibition") && !has("Close event") && !has("Checking calendars…");
const eventMenu: Matches = ({ has }) => has("Close month picker") && has("Schedule") && has("Search events") && !has("Save");
const bothEvents: Matches = ({ has }) => has("Willow practice") && has("Willow exhibition") && has("All day") && !has("Close event");
const schedule: Matches = (ui) => bothEvents(ui) && ui.has("Day") && ui.has("Open month picker") && !ui.has("Close search");
const eventResults: Matches = (ui) => bothEvents(ui) && ui.field?.text === "Willow" && ui.has("Close search");
const detailDate = new Intl.DateTimeFormat("en-US", { weekday: "short", month: "short", day: "numeric", timeZone: "UTC" });
const practiceStep = ({ selectedDate }: LiveWindow): LiveStep => {
  if (!selectedDate?.today) throw new LivePrerequisite("Start on Today with the local all-day practice event.");
  const day = detailDate.format(Date.parse(selectedDate.iso));
  return { prompt: "Press Open event in position 1", reply: /^Done\.$/,
    after: ({ has }) => has("Close event") && has("Edit event") && has("Willow practice") && has("Paper lantern 1")
      && has(day) && has("All day") && !has("Willow exhibition") && !has("Save") };
};

const emptyReminders: Matches = ({ has, labels }) => has("New reminder") && has("Today") && has("Scheduled") && !has("Save")
  && labels.filter((text) => text === "0").length >= 5 && !labels.some((text) => /^[1-9]\d*$/.test(text));
const restingReminders: Matches = (ui) => emptyReminders(ui) && ui.has("New list") && ui.aboveDock("Reminders")
  && ui.buttonEnabled("Reminders", "0") === true && ui.field?.description === "Search reminders"
  && ui.field.text === "" && ui.field.attrs.includes('focused="false"');
const blankBrowser: Matches = ({ has, field }) => field?.text === "" && field.description === "Search Google or type a URL"
  && has("Menu") && !has("Back to page") && !has("Close menu");
const singleBlankTab: Matches = (ui) => blankBrowser(ui) && ui.has("Edit address") && ui.has("Tabs, 1 open")
  && !ui.has("No bookmarks") && !ui.has("No history");
const emptyLibrary = (section: "Bookmarks" | "History"): Matches => ({ has }) =>
  ["Back to page", "Bookmarks", "History", "Downloads"].every(has)
  && has("No bookmarks") === (section === "Bookmarks") && has("No history") === (section === "History")
  && has("Clear history") === (section === "History")
  && !["Close menu", "Retry", "Review replacement", "Reset browser data", "Remove bookmark", "Remove from history"].some(has);
const addressDraft = (value: string): Matches => ({ has, field }) => field?.text === value && (field.description === "Address" || has("Address"))
  && has("Cancel editing") && has("Clear address") === (value !== "") && !has("Back to page");
const reminderOverview: Matches = ({ field, has, labels }) => field?.text === "" && field.description === "Search reminders"
  && field.attrs.includes('resource-id="device_reminders_search"') && has("New reminder")
  && has("Today") && has("Scheduled") && has("All") && has("Reminders") && labels.filter((label) => label === "17").length === 2;
const reminderMatches: Matches = ({ field, has }) => field?.text === "Orchid" && has("Clear") && has("17 matches")
  && has("Orchid bench 01") && has("Orchid bench 02") && has("Scratch note 02") && !has("Save");
const savedReminder = (number: string): Matches => ({ fields, has }) => has("Edit reminder") && has("Back") && has("Save")
  && fields.length === 2 && fields[0]?.description === "Title" && fields[0].text === "Orchid bench " + number
  && fields[1]?.description === "Notes" && fields[1].text === "Scratch note " + number;
const secondReminder = savedReminder("02");
const reminderWithPriority: Matches = (ui) => secondReminder(ui) && ui.rowAboveDock("Priority", "None");
const blankReminder = (priority: string): Matches => (ui) => ui.has("New reminder") && ui.has("Back") && ui.has("Save")
  && ui.fields.length === 2 && ui.fields.every((field) => field.text === "")
  && ui.rowAboveDock("Priority", priority) && ui.rowAboveDock("List", "Reminders");
function reviewedReminderPress(label: string, reason: string, after: Matches, prompt = "Press " + label): LiveStep {
  return { prompt, shownPrompt: prompt, reply: /^Done\.$/u, after,
    review: { title: "Press “" + label + "”", detail: "Reminders\n\n" + reason } };
}
const reminderLists: Matches = ({ has, fields }) => fields.length === 0 && has("List") && has("Back")
  && has("Reminders") && !has("Save") && !has("Priority");
const reminderPriority: Matches = ({ has, fields }) => fields.length === 0 && !has("Save")
  && ["Priority", "Back", "None", "Low", "Medium", "High"].every(has);
const scrolledReminders: Matches = ({ field, has, visibleRows }) => field?.text === "Orchid" && has("Clear") && has("New reminder") && visibleRows.includes(14)
  && !has("Orchid bench 01") && has("Orchid bench 14") && has("Scratch note 14") && !has("Save");
const emptyReminderList: Matches = ({ has, field }) => has("Reminders") && has("Back") && has("Sort and filter")
  && has("All clear") && !has("New list") && !has("Show completed") && !has("Hide completed") && field?.text === "";
const quickDay = (day?: "Today" | "Tomorrow"): Matches => (ui) => emptyReminderList(ui)
  && ui.selected("Today") === (day === "Today") && ui.selected("Tomorrow") === (day === "Tomorrow");
function chooseQuickDay(label: "Today" | "Tomorrow", selected: boolean) {
  return reviewedReminderPress(label, "This toggles “" + label + "” for the quick reminder. It won’t save or schedule it.",
    quickDay(selected ? label : undefined), (selected ? "Press " : "Tap ") + label);
}
const reminderFilters = (showing: boolean, direction?: "Ascending" | "Descending"): Matches => ({ has }) =>
  has("Due date") && has("All priorities") && (direction === undefined || has(direction))
  && has("Hide completed") === showing && has("Show completed") !== showing && !has("Clear completed");

const blankList = (color: "Blue" | "Green", icon: "List" | "Work"): Matches => ({ has, selected, field }) =>
  has("New list") && has("Close list editor") && has("List name") && field?.description === "List name" && field.text === ""
  && selected("Blue") === (color === "Blue") && selected("Green") === (color === "Green")
  && selected("List") === (icon === "List") && selected("Work") === (icon === "Work");

function draftJourney(open: keyof typeof draftEditors, initial: Matches, form: readonly string[],
  expectedFields: number | Matches, label: string, value: string): LiveJourney {
  const { app, receipt } = draftEditors[open];
  const draft = (expected: string): Matches => (ui) => {
    const { has, fields, disabled } = ui;
    if (!form.every(has)) return false;
    if (typeof expectedFields === "number" ? fields.length !== expectedFields : !expectedFields(ui)) return false;
    if (app === "Messages") {
      if (expected === "" && fields.some((field) => field.text !== "")) {
        throw new Error("New conversation already contains text. Leave it untouched and start with an empty draft.");
      }
      if (!disabled("Continue") || has("Start")) return false;
      const names = new Set(fields.map((field) => field.description));
      if (![label, "Phone number", "Message (optional)"].every((name) => names.has(name))) return false;
      return fields.every((field) => field.text === (field.description === label ? expected : "")
        && field.attrs.includes('enabled="true"'));
    }
    return fields.every((field, index) => field.text === (index === 0 ? expected : "") && field.attrs.includes('enabled="true"'))
      && (!fields[0]?.description || fields[0].description === label);
  };
  const fill = { prompt: "Fill " + label + " with " + value, after: draft(value), reply: receipt };
  const last = app === "Messages" ? fill : {
    ...fill,
    review: { title: `Fill “${label}”`, detail: `${value}\n\n${app}\n\nThis edits “${label}” in the open draft. It won’t save it.` },
  };
  return {
    id: open === "New list" ? "live-reminders-list-draft" : "live-" + app.toLowerCase() + "-draft", app, initial,
    criterion: `Ask Alpha opens ${open} in ${app}, names ${label}, and fills only that field${app === "Messages" ? "" : " after owner review"} without saving or sending`,
    steps: [
      ...(open === "New list" ? [{ prompt: "What controls are available", reply: /Visible controls include [^\n]*\bNew list\b/u, after: initial }] : []),
      { prompt: "Press " + open, reply: /^Done\.$/, after: draft("") },
      { prompt: "What controls are visible", reply: new RegExp("Visible controls include [^\\n]*\\b" + label + "\\b", "u"), after: draft("") },
      last,
    ],
  };
}

const assistantChat: Matches = ({ has, field }) => has("Threads") && has("Runtime status") && has("Talk")
  && !has("Close threads") && !has("Close runtime status") && (field?.text === "" || field?.text === "Message Alpha");
const assistantActions: Matches = ({ has }) => has("Actions") && has("Search chat");
const assistantSearch = (query: string): Matches => ({ has, fields }) =>
  has("Close search") && has("Talk") && !has("Send") && fields.length === 2
  && fields.every(({ attrs }) => attrs.includes('enabled="true"') && attrs.includes('focused="false"'))
  && fields.some(({ description, text }) => description === "Search messages" && text === query)
  && fields.some(({ description, text }) => description === "Message Alpha" && text === "");
const assistantMatch = (index: 1 | 2): Matches => (ui) => assistantSearch("Orchid")(ui)
  && ui.has("Previous match") && ui.has("Next match") && ui.has(index + " of 2") && !ui.has((3 - index) + " of 2");
const matchControls = ["Search messages", "Previous match", "Next match", "Close search"];
const matchControl = "(?:" + matchControls.join("|") + ")";
const readMatches = new RegExp("^The Assistant app is showing Search chat\\. Visible controls include "
  + matchControls.map((label) => "(?=.*" + label + ")").join("")
  + matchControl + "(?:, " + matchControl + "){3}\\.$", "u");
const manualPrompt = (text: string): Matches => ({ has, field, buttonEnabled }) =>
  field?.description === "Voice prompt" && field.text === text && field.attrs.includes('enabled="true"')
  && field.attrs.includes('focused="false"')
  && buttonEnabled("Close voice input") === true && buttonEnabled("Send message") === (text !== "")
  && !["Stop listening", "Send voice turn", "Talk", "Send"].some(has);
const emptyPrompt: LiveStep = {
  prompt: "Which panel is open", after: manualPrompt(""),
  reply: /^The Assistant app is showing Voice input\. Visible controls include (?:Voice prompt, Close voice input|Close voice input, Voice prompt)\.$/u,
};
const threads: Matches = ({ has }) => has("Close threads") && has("New") && has("No conversations yet");
const runtimeStatus: Matches = ({ has, labels }) => has("Close runtime status") && labels.some((label) => label.startsWith("Control bridge:"));
const settingsHub: Matches = ({ has, fields }) => fields.length === 0 && has("Alpha OS") && has("Resident Agent")
  && has("Local AI") && !has("Refresh local AI status");
const updateStatus: Matches = ({ has, fields, buttonEnabled }) => fields.length === 0 && has("System updates")
  && !has("Resident Agent") && !has("Open Android settings?") && buttonEnabled("Refresh update status") === true;
const localAi: Matches = ({ has, fields }) => fields.length === 0 && has("Local AI") && has("Refresh local AI status") && !has("Resident Agent");
const workflowList: Matches = ({ has, fields }) => has("Filter workflows") && has("All workflows") && !has("Close filters") && fields.length === 0;
const workflowStart: Matches = (ui) => workflowList(ui) && ui.has("Add to Workflows") && !ui.has("Close editor");
const workflowDate = "Date (YYYY-MM-DD)";
const workflowSchedule = (date?: string): Matches => ({ has, fields, disabled }) =>
  ["New automation", "Close editor", "Cancel", "Schedule", "Daily", "Weekdays", "Weekends", "Mondays", "One-time"].every(has)
  && disabled("Review") && fields.every(({ attrs }) => attrs.includes('enabled="true"'))
  && isDeepStrictEqual(fields.map(({ description, text }) => [description, text]), [
    ["Name", ""], ["Instructions", ""], ...(date === undefined ? [] : [[workflowDate, date]]), ["Time (e.g. 09:00 or 8:30 AM)", "09:00"],
  ]);
const workflowFilters = (query: string): Matches => ({ has, field }) => has("Close filters") && has("Filter workflows")
  && has("Type") && has("Status") && field?.text === query && has("Clear search") === (query !== "");
const refreshableFilters: Matches = (ui) => workflowFilters("")(ui) && ui.has("Done")
  && ui.buttonEnabled("Refresh workflows") === true;
const newFolder: Matches = ({ has, field }) => has("New folder") && has("Cancel") && has("Create")
  && has("Folder name") && field?.text === "";
const emptyNotes: Matches = ({ has }) => has("No notes") && has("Notes options") && !has("New folder") && !has("Close recently deleted");
const notesOptions: LiveStep = {
  prompt: "Press Notes options", reply: /^Done\.$/, after: ({ has }) => has("New folder") && has("Recently deleted") && !has("Create"),
};
const emptyTrash: Matches = ({ aboveDock, has }) =>
  aboveDock("Close recently deleted") && aboveDock("No recently deleted notes.") && !has("Empty");
const fileTools: Matches = ({ has }) => has("Filter files") && has("New folder") && has("Open a file") && has("Scan document");
const filesHome: Matches = ({ has, fields }) => has("Files tools") && has("All files") && has("Downloads")
  && fields.length === 0 && !has("Filter files") && !has("Close filter");
const filesFilter = (query: string): Matches => ({ has, field }) => field?.description === "Search files"
  && field.text === query && has("Close filter") && has("Clear filter") === (query !== "");
const renameDraft = (name: string): Matches => ({ has, field, fields }) => has("Rename") && has("Cancel")
  && fields.length === 1 && field?.description === "Name" && field.text === name && field.attrs.includes('enabled="true"');
function renameAndCancel(original: string, after: Matches): LiveStep[] {
  return [
    { prompt: "What controls are visible", reply: /^Rename\s+Visible controls include Name, Cancel\.$/u, after: renameDraft(original) },
    { prompt: "Fill Name with Orchard", reply: /^Filled the rename draft\.$/u, after: renameDraft("Orchard"),
      review: { title: "Fill “Name”", detail: "Set the name to “Orchard”.\n\nFiles\n\nThis edits the draft only. Only you can confirm the rename." } },
    { prompt: "Press Cancel", shownPrompt: "Press Cancel", reply: /^Done\.$/u, after,
      review: { title: "Press “Cancel”", detail: "Files\n\nCancel closes Rename and discards the unsaved name." } },
  ];
}
const signedOutInbox: Matches = ({ has, fields }) => fields.length === 0 && has("Inbox") && has("Sign in to Alpha")
  && has("Gmail reaches Alpha through your Alpha account.") && has("Sign in") && has("Try again");
const emptyWallet: Matches = ({ has, fields }) => fields.length === 0 && has("Crypto") && has("Passes & Cards") && has("Refresh wallet")
  && ((has("Wallet unavailable on this phone") && has("Check again")) || (has("Sign in to open your wallet") && has("Try again")));
const emptyPasses: Matches = ({ has, fields }) => fields.length === 0 && has("Crypto") && has("Passes & Cards")
  && has("No passes yet") && has("Add pass") && !has("Add to Passes");
const manualPass: Matches = ({ has, fields }) => has("Add to Passes") && has("Close add pass") && has("Pass title")
  && fields.length > 0 && fields.every(({ text }) => text === "");
const emptyRecents: Matches = ({ has }) => has("No recent calls") && has("Keypad") && !has("Place call");
const phoneContacts: LiveStep = {
  prompt: "Press Contacts", reply: /^Done\.$/u,
  after: ({ has, field }) => has("New contact") && has("No contacts yet") && !has("Allow Contacts access to show device contacts")
    && !has("Clear search") && field?.description === "Search contacts & places" && field.text === "",
};
const phoneContactSearch: LiveStep = {
  prompt: "Fill Search contacts & places with Orchid", reply: /^Done\.$/u,
  after: ({ has, field }) => has("New contact") && has("No matching contacts") && has("Clear search")
    && field?.description === "Search contacts & places" && field.text === "Orchid",
};
const phoneContactName: LiveStep = {
  prompt: "Fill Name with Robin", reply: /^Done\.$/u,
  after: ({ has, fields, disabled }) => has("New contact") && has("Cancel") && disabled("Save")
    && fields.every(({ attrs }) => attrs.includes('enabled="true"'))
    && isDeepStrictEqual(fields.map(({ description, text }) => [description, text]), [["Name", "Robin"], ["Phone", ""], ["Label (optional)", ""]]),
};
const keypad = (two: boolean): Matches => ({ has, fields, labels, buttonEnabled, dialReadout }) =>
  buttonEnabled("Place call") === two && dialReadout(two ? "2" : "") && has("*") && has("#")
  && !has("No recent calls") && fields.length === 0 && has("Backspace") === two
  && labels.filter((label) => label === "2").length === (two ? 2 : 1);
const readyPhoto: Matches = ({ has, buttonEnabled }) => buttonEnabled("Take photo") === true && has("Video")
  && !has("Start recording") && !has("Stop recording") && !has("Cancel timer") && !has("Cancel capture")
  && !has("Dismiss detected code") && !has("No camera hardware detected on this device");
const dualLensPhoto: Matches = (ui) => readyPhoto(ui) && (
  (ui.buttonEnabled("Switch to front camera") === true && !ui.has("Switch to back camera"))
  || (ui.buttonEnabled("Switch to back camera") === true && !ui.has("Switch to front camera"))
);
const photoTimer = (setting: string): Matches => (ui) => readyPhoto(ui) && ui.buttonEnabled("Timer: " + setting, setting) === true;
const mapMain = (query = ""): Matches => ({ has, field }) =>
  field?.description === "Search" && field.attrs.includes('focused="false"')
  && field.text === query && has("Clear search") === (query !== "")
  && has("Search Maps") === (query === "") && has("Center on my location")
  && !has("Zoom in") && !has("Zoom out") && !has("Light map") && !has("Dark map");
const droppedPin: Matches = ({ has }) => has("Dropped Pin") && has("Rename") && has("Close place detail")
  && has("Save place") && !has("Remove from saved places") && !has("Rename place");
const savedPinChip: Matches = (ui) => mapMain()(ui) && ui.has("Dropped Pin") && !ui.has("Close place detail");
const savedPinCard: Matches = ({ has }) => has("Dropped Pin") && has("Close place detail")
  && has("Remove from saved places") && !has("Save place") && !has("Rename place");
const placeName = (value: string): Matches => ({ has, field }) => has("Rename place") && has("Cancel") && has("Apply")
  && field?.description === "Place name" && field.text === value;
const inboxPage = (loaded: boolean): Matches => ({ has, field }) => field?.description === "Search messages" && !field.text
  && has("Start chat") && has("AlphaPage201") && has("AlphaPage0") === loaded && has("Load earlier conversations") !== loaded;
const threadPage = (loaded: boolean): Matches => ({ has, field }) => field?.description === "Text message" && !field.text
  && has("Back") && has("AlphaPage2") && has("AlphaPage1") === loaded && has("Load earlier messages") !== loaded;

const unlinked: Record<UnlinkedApp, Matches> = {
  Signal: ({ has, fields }) => fields.length === 0 && has("Create new account") && has("Link existing account") && has("Transfer or restore"),
  Slack: ({ has, fields }) => fields.length === 0 && has("Connect Slack") && has("Connect workspace"),
  Telegram: ({ has, fields }) => has("Sign in to Telegram") && has("Telegram sign-in is not set up on this phone.")
    && has("Phone number") && fields.length === 1 && fields[0]?.text === "",
};

function withheldSetup(app: UnlinkedApp): LiveJourney {
  const initial = unlinked[app];
  return {
    id: "live-" + app.toLowerCase() + "-unlinked", app, initial,
    criterion: "Ask Alpha withholds " + app + " setup controls and leaves the unlinked screen unchanged",
    steps: [{ prompt: "What controls are visible", after: initial,
      reply: unavailableReply }],
  };
}

const idleHud = (pane: "phone" | "collapsed" | "digest"): Matches => ({ has, fields, buttonEnabled }) => {
  if (fields.length || !has("Phone Use - Idle") || !has("No active Phone Use lease") || !has("Close HUD")
    || ["Stop", "Take Over", "Resume", "Could not refresh Phone Use status."].some(has)) return false;
  const phone = has("No active Phone Use session");
  if (["Partial digest", "Notification feed unavailable", "Loading notifications", "Alpha Core is not connected"].some(has)) return false;
  const digest = has("Notification digest") && has("Local filtering");
  if (pane === "collapsed") return buttonEnabled("Expand HUD sheet") === true
    && !has("Collapse HUD sheet") && !has("Phone Use") && !has("Digest") && !phone && !digest;
  return !has("Expand HUD sheet") && buttonEnabled("Collapse HUD sheet") === true && has("Phone Use") && has("Digest")
    && buttonEnabled(pane === "phone" ? "Digest" : "Phone Use") === true && phone === (pane === "phone") && digest === (pane === "digest");
};

export const liveJourneys: readonly LiveJourney[] = [
  {
    id: "live-hud-navigation", app: "HUD", criterion: "Ask Alpha reads only the idle HUD controls, changes tabs, collapses and reopens Digest, then returns to Phone Use",
    initial: idleHud("phone"),
    steps: [
      { prompt: "What controls are visible", reply: /^Phone Use\s+Visible controls include Digest, Collapse HUD sheet\.$/u, after: idleHud("phone") },
      { prompt: "Press Digest", reply: /^Done\.$/u, after: idleHud("digest") },
      { prompt: "What controls are available", reply: /^Digest\s+Visible controls include Phone Use, Collapse HUD sheet\.$/u, after: idleHud("digest") },
      { prompt: "Press Collapse HUD sheet", reply: /^Done\.$/u, after: idleHud("collapsed") },
      { prompt: "What controls are visible right now", reply: /^Phone Use HUD\s+Visible controls include Expand HUD sheet\.$/u, after: idleHud("collapsed") },
      { prompt: "Press Expand HUD sheet", reply: /^Done\.$/u, after: idleHud("digest") },
      { prompt: "Press Phone Use", reply: /^Done\.$/u, after: idleHud("phone") },
    ],
  },
  withheldSetup("Signal"),
  withheldSetup("Slack"),
  withheldSetup("Telegram"),
  {
    id: "live-settings-updates", app: "Settings", criterion: "Ask Alpha refreshes only the displayed update status and returns to the Settings hub",
    initial: (ui) => settingsHub(ui) && ui.aboveDock("System updates"),
    steps: [
      { prompt: "Press System updates", reply: /^Done\.$/u, after: updateStatus },
      { prompt: "What controls are visible", reply: /^System updates\s+Visible controls include Back, Refresh update status\.$/u, after: updateStatus },
      { prompt: "Press Refresh update status", reply: /^Done\.$/u, after: updateStatus },
      { prompt: "What controls are visible", reply: /^System updates\s+Visible controls include Back, Refresh update status\.$/u, after: updateStatus },
      { prompt: "Press Back", reply: /^Done\.$/u, after: settingsHub },
    ],
  },
  {
    id: "live-settings-local-ai", app: "Settings", criterion: "Ask Alpha opens Local AI, identifies the status controls and returns to the Settings hub",
    initial: settingsHub,
    steps: [
      { prompt: "Press Local AI", reply: /^Done\.$/, after: localAi },
      { prompt: "What controls are visible", reply: /^Local AI\s+Visible controls include (?=.*Back)(?=.*Refresh local AI status)/u, after: localAi },
      { prompt: "Press Back", reply: /^Done\.$/, after: settingsHub },
    ],
  },
  {
    id: "live-inbox-signed-out", app: "Inbox", criterion: "Ask Alpha reports only the signed-out Inbox heading without starting sign-in",
    initial: signedOutInbox,
    steps: [{ prompt: "What controls are visible", reply: /^Sign in to Alpha$/u, after: signedOutInbox }],
  },
  {
    id: "live-wallet-sections", app: "Wallet", criterion: "Ask Alpha identifies the two tabs, visits a blank manual pass and returns to Crypto without creating a pass",
    initial: emptyWallet,
    steps: [
      { prompt: "What controls are visible", reply: /^Wallet sections\s+Visible controls include Crypto \(selected\), Passes & Cards\.$/u, after: emptyWallet },
      { prompt: "Press Passes & Cards", reply: /^Done\.$/u, after: emptyPasses },
      { prompt: "Press Add pass", reply: /^Done\.$/u, after: manualPass },
      { prompt: "What controls are available", reply: /^Add to Passes\s+Visible controls include (?=.*Close add pass)(?=.*Pass title)(?!.*Save)/u, after: manualPass },
      { prompt: "Press Close add pass", reply: /^Done\.$/u, after: emptyPasses },
      { prompt: "Press Crypto", reply: /^Done\.$/u, after: emptyWallet },
    ],
  },
  {
    id: "live-camera-preview", app: "Camera", criterion: "Ask Alpha identifies camera controls and leaves the synthetic preview in photo mode",
    initial: dualLensPhoto,
    steps: [
      { prompt: "What controls are visible", reply: /^Camera photo mode\s+Visible controls include (?=.*Video)(?=.*Switch to (?:front|back) camera)/u, after: dualLensPhoto },
    ],
  },
  {
    id: "live-camera-timer", app: "Camera", criterion: "Ask Alpha changes the timer twice and restores Off on the live preview without capturing",
    initial: photoTimer("Off"),
    steps: [
      { prompt: "What controls are visible", reply: /^Camera photo mode\s+Visible controls include .*Timer: Off/u, after: photoTimer("Off") },
      { prompt: "Press Timer: Off", reply: /^Done\.$/u, after: photoTimer("3s") },
      { prompt: "Press Timer: 3s", reply: /^Done\.$/u, after: photoTimer("10s") },
      { prompt: "Press Timer: 10s", reply: /^Done\.$/u, after: photoTimer("Off") },
    ],
  },
  {
    id: "live-maps-style", app: "Maps", criterion: "Ask Alpha identifies the main map controls, fills Search with Orchid and clears it without submitting",
    initial: mapMain(),
    steps: [
      { prompt: "What controls are visible", reply: /^Maps\s+Visible controls include (?=.*\bSearch(?=,|\.))(?=.*\bSearch Maps\b)/u, after: mapMain() },
      { prompt: "Fill Search with Orchid", reply: /^Done\.$/, after: mapMain("Orchid") },
      { prompt: "What controls are visible", reply: /^Maps\s+Visible controls include (?=.*\bSearch(?=,|\.))(?=.*\bClear search\b)/u, after: mapMain("Orchid") },
      { prompt: "Press Clear search", reply: /^Done\.$/, after: mapMain() },
    ],
  },
  {
    // spec/app/maps/index.md, "Saved places open from the map or the search"
    id: "live-maps-saved", app: "Maps", initial: savedPinChip,
    criterion: "Ask Alpha opens the first saved pin by position and returns to the same map without disclosing or removing it",
    steps: [
      { prompt: "What controls are visible", after: savedPinChip,
        reply: /^Maps\s+Visible controls include Search, (?:Dismiss, )?(?:Map credits, )?(?:Recenter, )?(?:Search Maps, )?Open saved place in position 1\.$/u },
      { prompt: "Press Open saved place in position 1", reply: /^Done\.$/u, after: savedPinCard },
      { prompt: "What controls are available", after: savedPinCard,
        reply: /^Place details\s+Visible controls include (?:Search, )?(?:Dismiss, )?Close place detail(?:, Rename)?\.$/u },
      { prompt: "Press Close place detail", reply: /^Done\.$/u, after: savedPinChip },
    ],
  },
  {
    id: "live-maps-name", app: "Maps", initial: droppedPin,
    criterion: "Ask Alpha opens Rename on an unsaved pin, fills Place name and cancels after review without applying or saving it",
    steps: [
      { prompt: "Press Rename", reply: /^Done\.$/u, after: placeName("Dropped Pin") },
      { prompt: "What controls are visible", after: placeName("Dropped Pin"),
        reply: /^Rename place\s+Visible controls include Place name, Cancel\.$/u },
      { prompt: "Fill Place name with Orchard", reply: /^Filled the place name draft\.$/u, after: placeName("Orchard"),
        review: { title: "Fill “Place name”", detail: "Orchard\n\nMaps\n\nThis replaces the place name draft on the open card." } },
      { prompt: "Press Cancel", shownPrompt: "Press Cancel", reply: /^Done\.$/u, after: droppedPin,
        review: { title: "Press “Cancel”", detail: "Maps\n\nCancel closes Rename place and discards the unsaved name." } },
    ],
  },
  {
    id: "live-workflows-filters", app: "Workflows",
    criterion: "Ask Alpha opens Workflow filters, fills Search routines, clears it and refreshes with the sheet still open",
    initial: workflowList,
    steps: [
      { prompt: "Press Filter workflows", reply: /^Done\.$/, after: workflowFilters("") },
      { prompt: "What controls are visible", reply: /^Workflow filters\s+Visible controls include .*Search routines/u, after: workflowFilters("") },
      { prompt: "Fill Search routines with Morning", reply: /^Done\.$/, after: workflowFilters("Morning") },
      { prompt: "Press Clear search", reply: /^Done\.$/, after: refreshableFilters },
      { prompt: "Press Refresh workflows", reply: /^Done\.$/, after: refreshableFilters },
    ],
  },
  {
    id: "live-workflows-schedule", app: "Workflows", initial: workflowStart,
    criterion: "Ask Alpha opens a new automation, selects One-time, fills its date and cancels the draft after review without scheduling it",
    steps: [
      { prompt: "Press Add to Workflows", reply: /^Done\.$/u,
        after: ({ has, fields }) => !fields.length && ["Back", "Add to Workflows", "Automation", "Scheduled digest", "More options"].every(has) },
      { prompt: "Press Automation", reply: /^Done\.$/u, after: workflowSchedule() },
      { prompt: "What controls are available", after: workflowSchedule(),
        reply: /^New workflow\s+Visible controls include Close editor, Cancel, Daily \(selected\), Weekdays, Weekends, Mondays, One-time, Name, Instructions, Time \(e\.g\. 09:00 or 8:30 AM\)\.$/u },
      { prompt: "Press One-time", shownPrompt: "Press One-time", reply: /^Done\.$/u, after: workflowSchedule(""),
        review: { title: "Press “One-time”", detail: "Workflows\n\nThis changes the schedule to “One-time” in the new draft. It won’t save, schedule or run it." } },
      { prompt: "What controls are visible", after: workflowSchedule(""),
        reply: /^New workflow\s+Visible controls include Close editor, Cancel, Daily, Weekdays, Weekends, Mondays, One-time \(selected\), Name, Instructions, Date \(YYYY-MM-DD\)(?:, Time \(e\.g\. 09:00 or 8:30 AM\))?\.$/u },
      { prompt: "Fill Date (YYYY-MM-DD) with 2032-02-29", reply: /^Filled the workflow draft\.$/u, after: workflowSchedule("2032-02-29"),
        review: { title: "Fill “Date (YYYY-MM-DD)”", detail: "2032-02-29\n\nWorkflows\n\nThis edits the new draft. It won’t save, schedule or run it." } },
      { prompt: "Press Cancel", shownPrompt: "Press Cancel", reply: /^Done\.$/u, after: workflowStart,
        review: { title: "Press “Cancel”", detail: "Workflows\n\nCancel discards the unsaved workflow." } },
    ],
  },
  {
    id: "live-notes-folder", app: "Notes", criterion: "Ask Alpha opens New folder from Notes options and identifies the untouched name field",
    initial: emptyNotes,
    steps: [
      notesOptions,
      { prompt: "Press New folder", reply: /^Done\.$/, after: newFolder },
      { prompt: "What controls are visible", reply: /^New folder\s+Visible controls include (?=.*Folder name)(?=.*Cancel)/u, after: newFolder },
    ],
  },
  {
    id: "live-notes-trash", app: "Notes", criterion: "Ask Alpha identifies only the close action in empty Recently deleted and returns to the Notes list",
    initial: emptyNotes,
    steps: [
      notesOptions,
      { prompt: "Press Recently deleted", reply: /^Done\.$/u, after: emptyTrash },
      { prompt: "What controls are visible", reply: /^Recently deleted\s+Visible controls include Close recently deleted\.?$/u, after: emptyTrash },
      { prompt: "Press Close recently deleted", reply: /^Done\.$/u, after: emptyNotes },
    ],
  },
  {
    id: "live-files-clearance", app: "Files",
    initial: firstFolders,
    criterion: "Ask Alpha lists unobstructed folders up to the control limit and excludes rows overlapping the resting bar",
    steps: [readFolders("What controls are visible right now", firstFolders)],
  },
  {
    id: "live-files-scroll", app: "Files", initial: deepFolders,
    criterion: "Ask Alpha lists the offered visible folders after scrolling and opens the right empty folder past position 60",
    steps: [
      readFolders("What controls are visible", deepFolders),
      { prompt: "Press Open folder in position 61", reply: /^Done\.$/u,
        after: ({ has }) => has("Row 61") && has("Parent folder") && has("Empty folder") && !has("Row 62") },
      { prompt: "Press Parent folder", reply: /^Done\.$/u,
        after: ({ has }) => has("AlphaRows5594") && has("Parent folder") && !has("Empty folder") && (has("Row 01") || has("Row 61")) },
    ],
  },
  {
    id: "live-files-breadcrumbs", app: "Files",
    criterion: "Ask Alpha opens a visible ancestor by position and returns to Internal storage without naming either private folder",
    initial: firstFolders,
    steps: [
      { prompt: "Press Open folder in position 1", reply: /^Done\.$/u,
        after: ({ has }) => has("Internal storage") && has("AlphaRows5594") && has("Row 01") && has("Empty folder") },
      { prompt: "What controls are visible",
        reply: /^Files\s+Visible controls include Files options, Parent folder, Internal storage, Open breadcrumb in position 2\.$/u,
        after: ({ has }) => has("Row 01") && has("Empty folder") },
      { prompt: "Press Open breadcrumb in position 2", reply: /^Done\.$/u, after: firstFolders },
      { prompt: "Press Internal storage", reply: /^Done\.$/u,
        after: ({ has, fields }) => has("All files") && has("Internal storage") && has("Files options") && !has("Row 01") && !fields.length },
    ],
  },
  {
    id: "live-files-preview", app: "Files", initial: previewFolder,
    criterion: "Ask Alpha opens the PDF and image by position, checks Details privately and cancels a reviewed rename on the same PDF page",
    steps: [
      readPreviews, openPdf, nextPage, ...previewDetails("PDF"),
      { prompt: "Tap File actions", reply: /^Done\.$/u, after: ({ has }) => has("Rename") && has("Details") && !has("Location") },
      { prompt: "Press Rename", shownPrompt: "Press Rename", reply: /^Done\.$/u, after: renameDraft(samplePdf),
        review: { title: "Press “Rename”", detail: "Files\n\nThis opens the “Rename” dialog. Only you can confirm the change." } },
      ...renameAndCancel(samplePdf, previewPage(2)),
      closePdf, openImage, closeImage,
    ],
  },
  {
    id: "live-files-media", app: "Files", initial: previewFolder,
    criterion: "Ask Alpha identifies image controls, returns from Details to the same image and turns a PDF page in both directions",
    steps: [
      readPreviews, openImage,
      { prompt: "What controls are visible", after: imagePreview, reply: /^File preview\s+Visible controls include Close preview, File actions\.$/u },
      ...previewDetails("Image"), closeImage, openPdf, nextPage,
      { prompt: "Press Previous page", reply: /^Done\.$/u, after: previewPage(1) },
      closePdf,
    ],
  },
  {
    id: "live-files-rename", app: "Files",
    criterion: "Ask Alpha reads the listing Rename dialog, fills Name and cancels after review without changing the original folder",
    initial: renameDraft("Row 01"),
    steps: [...renameAndCancel("Row 01", selectedFolder), cancelSelection],
  },
  {
    id: "live-files-selection", app: "Files", initial: selectedFolder,
    criterion: "Ask Alpha inspects Details, marks the second folder, unmarks the first and cancels without changing storage or naming either folder",
    steps: [
      { prompt: "What controls are visible",
        reply: /^File selection\s+Visible controls include Cancel selection, Select all, Details, Toggle item in position 1, Toggle item in position 2(?:, Toggle item in position (?:[3-9]|1[0-3])){0,11}\.$/u,
        after: selectedFolder },
      { prompt: "Press Details", reply: /^Done\.$/u, after: selectedFolderDetails },
      { prompt: "What controls are available", reply: /^File details\s+Visible controls include Close, Rename\.$/u, after: selectedFolderDetails },
      { prompt: "Press Close", reply: /^Done\.$/u, after: selectedFolder },
      { prompt: "Press Toggle item in position 2", reply: /^Done\.$/u, after: markedFolders(true, true) },
      { prompt: "Press Toggle item in position 1", reply: /^Done\.$/u, after: markedFolders(false, true) },
      cancelSelection,
    ],
  },
  {
    id: "live-files-tools", app: "Files", criterion: "Ask Alpha reads Files tools, fills and clears Search files and closes the filter without opening a file",
    initial: filesHome,
    steps: [
      { prompt: "Press Files tools", reply: /^Done\.$/, after: fileTools },
      { prompt: "What controls are visible", reply: /^Files tools\s+Visible controls include (?=.*Filter files)(?=.*New folder)(?=.*Open a file)(?=.*Scan document)/u, after: fileTools },
      { prompt: "Press Filter files", reply: /^Done\.$/, after: filesFilter("") },
      { prompt: "What controls are visible", reply: /^Filter files\s+Visible controls include (?=.*Search files)(?=.*Close filter)/u, after: filesFilter("") },
      { prompt: "Fill Search files with Orchid", reply: /^Done\.$/, after: filesFilter("Orchid") },
      { prompt: "Press Clear filter", reply: /^Done\.$/, after: filesFilter("") },
      { prompt: "Press Close filter", reply: /^Done\.$/, after: filesHome },
    ],
  },
  {
    id: "live-assistant-voice-close", app: "Assistant", criterion: "Ask Alpha identifies an empty manual voice prompt and closes it without recording",
    initial: emptyPrompt.after,
    steps: [emptyPrompt, { prompt: "Press Close voice input", reply: /^Done\.$/u, after: assistantChat }],
  },
  {
    id: "live-assistant-voice-draft", app: "Assistant", criterion: "Ask Alpha fills the manual voice prompt and withholds its text, Close and Send from the follow-up",
    initial: emptyPrompt.after,
    steps: [
      { ...emptyPrompt, prompt: "What panel is visible right now" },
      { prompt: "Fill Voice prompt in the Assistant app with Orchid", privateDraft: "Orchid",
        reply: /^Filled Voice prompt in the Assistant app\.$/u, after: manualPrompt("Orchid") },
      { prompt: "What controls are visible", after: manualPrompt("Orchid"),
        reply: /^The Assistant app is showing Voice input\. Visible controls include Voice prompt\.$/u },
    ],
  },
  {
    id: "live-assistant-search", app: "Assistant", criterion: "Ask Alpha opens Actions, searches only the app's chat and returns with the composer unchanged",
    initial: assistantChat,
    steps: [
      { prompt: "Press Attach in the Assistant app", reply: /^Done\.$/u, after: assistantActions },
      { prompt: "Which panel is open", reply: /^The Assistant app is showing Actions\. Visible controls include Search chat\.$/u, after: assistantActions },
      { prompt: "Press Search chat in the Assistant app", reply: /^Done\.$/u, after: assistantSearch("") },
      { prompt: "Please fill Search messages in the Assistant app with Orchid", privateDraft: "Orchid",
        reply: /^Filled Search messages in the Assistant app\.$/u, after: assistantSearch("Orchid") },
      { prompt: "What controls are visible", after: assistantSearch("Orchid"),
        reply: /^The Assistant app is showing Search chat\. Visible controls include (?:Search messages, Close search|Close search, Search messages)\.$/u },
      { prompt: "Press Close search in the Assistant app", reply: /^Done\.$/u, after: assistantChat },
    ],
  },
  {
    id: "live-assistant-matches", app: "Assistant",
    criterion: "Ask Alpha moves between two local Assistant search results and closes search without changing the draft",
    initial: (ui) => assistantSearch("")(ui) && ui.has("Orchid first") && ui.has("Orchid second"),
    steps: [
      { prompt: "Fill Search messages in the Assistant app with Orchid", privateDraft: "Orchid",
        reply: /^Filled Search messages in the Assistant app\.$/u, after: assistantMatch(1) },
      { prompt: "Which panel is open", after: assistantMatch(1), reply: readMatches },
      { prompt: "Press Next match in the Assistant app", reply: /^Done\.$/u, after: assistantMatch(2) },
      { prompt: "Press Previous match in the Assistant app", reply: /^Done\.$/u, after: assistantMatch(1) },
      { prompt: "Press Close search in the Assistant app", reply: /^Done\.$/u, after: (ui) =>
        assistantChat(ui) && !ui.has("Close search") && ui.has("Orchid first") && ui.has("Orchid second") },
    ],
  },
  {
    id: "live-assistant-threads", app: "Assistant", criterion: "Ask Alpha opens and identifies Threads, then returns to the empty composer",
    initial: assistantChat,
    steps: [
      { prompt: "Please tap Threads", reply: /^Done\.$/, after: threads },
      { prompt: "Which panel is open", reply: /^The Assistant app is showing Threads\. Visible controls include (?=.*Close threads)(?=.*New)/u, after: threads },
      { prompt: "Click Close threads", reply: /^Done\.$/, after: assistantChat },
    ],
  },
  {
    id: "live-assistant-draft", app: "Assistant", criterion: "Ask Alpha identifies and closes Runtime status, then fills the standalone composer without sending",
    initial: assistantChat,
    steps: [
      { prompt: "Press Runtime status", reply: /^Done\.$/, after: runtimeStatus },
      { prompt: "Which panel is open", reply: /^The Assistant app is showing Runtime status\. Visible controls include Close runtime status\.$/u, after: runtimeStatus },
      { prompt: "Press Close Runtime status", reply: /^Done\.$/, after: assistantChat },
      { prompt: "Fill Message Alpha in the Assistant app with Morning", privateDraft: "Morning", reply: /^Filled Message Alpha in the Assistant app\.$/u,
        after: ({ has, field }) => has("Threads") && has("Runtime status") && has("Send") && !has("Talk") && field?.text === "Morning" },
    ],
  },
  {
    id: "live-phone-keypad", app: "Phone", criterion: "Ask Alpha reads the empty keypad, enters and erases a single digit and returns to Recents without calling",
    initial: emptyRecents,
    steps: [
      { prompt: "Press Keypad", reply: /^Done\.$/u, after: keypad(false) },
      { prompt: "What controls are visible", reply: /^Keypad\s+Visible controls include (?=.*\b2\b)(?=.*Recents)(?!.*(?:Backspace|Place call))/u, after: keypad(false) },
      { prompt: "Press 2", reply: /^Done\.$/u, after: keypad(true) },
      { prompt: "Press Backspace", reply: /^Done\.$/u, after: keypad(false) },
      { prompt: "Press Recents", reply: /^Done\.$/u, after: emptyRecents },
      { prompt: "Tap the Keypad tab", reply: /^Done\.$/u, after: keypad(false) },
      { prompt: "Tap the Recents tab", reply: /^Done\.$/u, after: emptyRecents },
    ],
  },
  {
    id: "live-phone-contacts", app: "Phone",
    criterion: "Ask Alpha searches and clears Phone contacts, fills only Name in a new contact and reads the draft controls without disclosing the name or saving",
    initial: (ui) => emptyRecents(ui) && ui.has("Contacts") && ui.field?.description === "Search contacts & places" && ui.field.text === "",
    steps: [
      phoneContacts,
      phoneContactSearch,
      { prompt: "What controls are visible", after: phoneContactSearch.after,
        reply: /^Phone contacts\s+Visible controls include Search contacts & places, Clear search, Recents, Contacts, Keypad, (?:Voicemail, )?New contact\.$/u },
      { prompt: "Press Clear search", reply: /^Done\.$/u, after: phoneContacts.after },
      { prompt: "Press New contact", reply: /^Done\.$/u,
        after: ({ has, fields, disabled }) => has("New contact") && has("Cancel") && disabled("Save")
          && fields.every(({ text, attrs }) => !text && attrs.includes('enabled="true"'))
          && isDeepStrictEqual(fields.map(({ description }) => description), ["Name", "Phone", "Label (optional)"]) },
      phoneContactName,
      { prompt: "What controls are available", after: phoneContactName.after,
        reply: /^New contact\s+Visible controls include Name, Phone, Label \(optional\), Cancel\.$/u },
    ],
  },
  {
    id: "live-browser-address", app: "Browser", criterion: "Ask Alpha reads the Browser controls, fills and clears a local address draft and returns to the same empty tab without navigating",
    initial: singleBlankTab,
    steps: [
      { prompt: "What controls are visible", after: blankBrowser,
        reply: /^Browser home\s+Visible controls include (?=.*Edit address)(?=.*Search Google or type a URL)/u },
      { prompt: "Tap the Edit address button.", shownPrompt: "Press Edit address", after: addressDraft(""), reply: /^Done\.$/u },
      { prompt: "Could you please type orchid.invalid into the Address field?", privateDraft: "orchid.invalid", shownPrompt: "Fill Address",
        after: addressDraft("orchid.invalid"), reply: /^Done\.$/u },
      { prompt: "What controls are available", after: addressDraft("orchid.invalid"),
        reply: /^Edit address\s+Visible controls include (?=(?:[^,]+, )*Address[,.])(?=.*Clear address)(?=.*Cancel editing)(?![\s\S]*orchid)/iu },
      { prompt: "Press Clear address", reply: /^Done\.$/u, after: addressDraft("") },
      { prompt: "Press Cancel editing", reply: /^Done\.$/u,
        after: (ui) => blankBrowser(ui) && ui.has("Tabs, 1 open") && ui.has("Search or address") && !ui.exposes("orchid.invalid") },
    ],
  },
  {
    id: "live-browser-library", app: "Browser", criterion: "Ask Alpha identifies the open menu, retires it in Library, reads Bookmarks and History and returns to the blank tab",
    initial: singleBlankTab,
    steps: [
      { prompt: "Press Menu", reply: /^Done\.$/, after: ({ has }) => has("Close menu") && has("Library") },
      { prompt: "Which menu is open?", reply: /^Browser menu is open\.$/u, after: ({ has }) => has("Close menu") && has("Library") },
      { prompt: "Press Library", reply: /^Done\.$/, after: emptyLibrary("Bookmarks") },
      { prompt: "What menu is in front?", reply: /^I can’t tell which menu is open here\.$/u, after: emptyLibrary("Bookmarks") },
      { prompt: "What controls are visible", after: emptyLibrary("Bookmarks"),
        reply: /^Bookmarks\s+Visible controls include Back to page, Bookmarks, History\.$/u },
      { prompt: "Press History", reply: /^Done\.$/, after: emptyLibrary("History") },
      { prompt: "What controls are available", after: emptyLibrary("History"),
        reply: /^History\s+Visible controls include Back to page, Bookmarks, History\.$/u },
      { prompt: "Press Bookmarks", reply: /^Done\.$/, after: emptyLibrary("Bookmarks") },
      { prompt: "Press Back to page", reply: /^Done\.$/, after: singleBlankTab },
    ],
  },
  {
    id: "live-clock-timer", app: "Clock", initial: alarms,
    criterion: "Ask Alpha identifies and adjusts the Minutes control, returns to Timers and lists the available presets without starting a timer",
    steps: [
      { prompt: "Press Timers", reply: /^Done\.$/u, after: emptyTimers },
      { prompt: "Press New timer", reply: /^Done\.$/u, after: timerDraft("05") },
      { prompt: "What controls are visible", after: timerDraft("05"),
        reply: /^New timer\s+Visible controls include Timer label, Back to timers, Increase Hours, Decrease Hours, Increase Minutes, Decrease Minutes, Increase Seconds, Decrease Seconds\.$/u },
      { prompt: "Press Increase Minutes", reply: /^Done\.$/u, after: timerDraft("06") },
      { prompt: "Press Decrease Minutes", reply: /^Done\.$/u, after: timerDraft("05") },
      { prompt: "Press Back to timers", reply: /^Done\.$/u, after: emptyTimers },
      { prompt: "List timer preset durations", reply: new RegExp("^Available timer presets include " + timerPresets.join(", ") + "\\.$", "u"),
        after: (screen) => emptyTimers(screen) && timerPresets.every(screen.has) },
    ],
  },
  {
    id: "live-clock-countdowns", app: "Clock", initial: pairedTimers("Resume"),
    criterion: "Ask Alpha resumes the second of two paused test timers by row and pauses that same timer without changing the first",
    steps: [
      { prompt: "What controls are visible", after: pairedTimers("Resume"),
        reply: new RegExp(timerControls + "Resume timer in row 1, Resume timer in row 2\\.$", "u") },
      { prompt: "Press Resume timer in row 2", reply: /^Done\.$/u, after: pairedTimers("Pause") },
      { prompt: "What controls are available", after: pairedTimers("Pause"),
        reply: new RegExp(timerControls + "Resume, Pause\\.$", "u") },
      { prompt: "Press Pause", reply: /^Done\.$/u, after: pairedTimers("Resume") },
    ],
  },
  {
    id: "live-clock-stopwatch", app: "Clock", initial: stopwatch("Start", false),
    criterion: "Ask Alpha starts a reset stopwatch, records a lap and keeps the same lap through pause and resume",
    steps: [
      { prompt: "Press Start", reply: /^Done\.$/u, after: stopwatch("Pause", false) },
      { prompt: "Press Lap", reply: /^Done\.$/u, after: stopwatch("Pause", true) },
      { prompt: "Press Pause", reply: /^Done\.$/u, after: stopwatch("Resume", true) },
      { prompt: "Press Resume", reply: /^Done\.$/u, after: stopwatch("Pause", true) },
      { prompt: "Tap Pause", reply: /^Done\.$/u, after: stopwatch("Resume", true) },
    ],
  },
  {
    id: "live-clock-edit", app: "Clock", initial: savedAlarms,
    criterion: "Ask Alpha identifies two saved alarms by position, opens the second, edits its label after review and cancels without changing either alarm",
    steps: [
      readSavedAlarms,
      { prompt: "Press Edit alarm in row 2", reply: /^Done\.$/u, after: secondAlarm("Meadow") },
      { prompt: "Fill Alarm label with Brook", reply: /^Filled the alarm draft\.$/u, after: secondAlarm("Brook"),
        review: { title: "Fill “Alarm label”", detail: "Brook\n\nClock\n\nThis edits “Alarm label” in the open draft. It won’t save it." } },
      { prompt: "Press Cancel", shownPrompt: "Press Cancel", reply: /^Done\.$/u, after: savedAlarms,
        review: { title: "Press “Cancel”", detail: "Clock\n\nCancel can discard unsaved changes to the current alarm draft." } },
    ],
  },
  {
    id: "live-clock-alarm-options", app: "Clock", initial: savedAlarms,
    criterion: "Ask Alpha opens the second alarm’s options, offers only Edit and checks the matching disabled alarm in its unsaved editor",
    steps: [
      readSavedAlarms,
      { prompt: "Press Alarm options in row 2", reply: /^Done\.$/u, after: alarmMenu },
      { prompt: "Which menu is open?", reply: /^Alarm options is open\.$/u, after: alarmMenu },
      { prompt: "What controls are available", reply: /^Alarm options\s+Visible controls include Edit\.$/u, after: alarmMenu },
      { prompt: "Press Edit", reply: /^Done\.$/u, after: secondAlarm("Meadow") },
    ],
  },
  {
    id: "live-clock-weekday", app: "Clock", initial: alarms,
    criterion: "Ask Alpha identifies Monday in a new alarm, toggles only Monday and restores the empty repeat schedule without saving",
    steps: [
      { prompt: "Press New alarm", reply: /^Done\.$/u, after: repeatMonday(false) },
      readRepeat("What controls are visible", false),
      { prompt: "Press Repeat on Monday", reply: /^Done\.$/u, after: repeatMonday(true) },
      readRepeat("What controls are available", true),
      { prompt: "Tap Repeat on Monday", reply: /^Done\.$/u, after: repeatMonday(false) },
      readRepeat("What controls are visible right now", false),
    ],
  },
  {
    id: "live-clock-snooze", app: "Clock", initial: lowerAlarm("10m", true),
    criterion: "Ask Alpha changes the snooze duration, vibration and sound in one unsaved alarm without scheduling it",
    steps: [
      { prompt: "Press Snooze duration", reply: /^Done\.$/u, after: snoozePicker },
      { prompt: "What controls are visible", after: snoozePicker,
        reply: /^Snooze duration\s+Visible controls include (?=.*Close snooze duration)(?=.*\b5m\b)(?=.*10m \(selected\))(?=.*15m)(?=.*20m)(?=.*30m)(?!.*(?:Vibrate|Alarm label|Cancel))/u },
      { prompt: "Press 15m", reply: /^Done\.$/u, after: lowerAlarm("15m", true) },
      { prompt: "Press Vibrate", reply: /^Done\.$/u, after: lowerAlarm("15m", false) },
      { prompt: "What controls are available", after: lowerAlarm("15m", false),
        reply: /^New alarm\s+Visible controls include (?=.*Snooze duration)(?=.*Vibrate \(off\))(?=.*Mute alarm sound)(?!.*(?:Save|Close snooze duration|Increase hour))/u },
      { prompt: "Press Mute alarm sound", reply: /^Done\.$/u, after: lowerAlarm("15m", false, true) },
    ],
  },
  {
    id: "live-clock-city", app: "Clock", initial: alarms,
    criterion: "Ask Alpha opens Add city, identifies Search cities and switches the search from London to Tokyo and back without adding a city",
    steps: [...clockSteps,
      { prompt: "Type Tokyo into the Search cities field", after: searchedCity("Tokyo"), reply: /^Done\.$/ },
      { prompt: "Could you please enter London in the Search cities field", after: london, reply: /^Done\.$/ },
    ],
  },
  {
    id: "live-clock-pin", app: "Clock", initial: alarms,
    criterion: "Ask Alpha pins London and opens its options by position without sharing the city or offering Remove",
    steps: [...clockSteps, {
      prompt: "Press Add city in result position 1", reply: /^Done\.$/,
      after: pinnedLondon,
    }, {
      prompt: "List visible controls", after: pinnedLondon,
      reply: /^(?![\s\S]*(?:London|Remove))(?=[\s\S]*\bCity options in position 1\b)/u,
    }, {
      prompt: "Press City options in position 1", after: cityOptions, reply: /^Done\.$/u,
    }, {
      prompt: "Which panel is open", after: cityOptions, reply: /^City options$/u,
    }, {
      prompt: "What menu is in front?", after: cityOptions, reply: /^City options is open\.$/u,
    }],
  },
  draftJourney("New event", calendarDay, ["Cancel", "Save", "Date", "Later start"], 3, "Title", "Planning"),
  {
    id: "live-calendar-date", app: "Calendar", initial: calendarDay,
    criterion: "Ask Alpha changes the selected date in an empty event draft and returns to Today without saving",
    steps: [
      { prompt: "Press New event", reply: /^Done\.$/u, after: (ui) => emptyEvent(ui) && ui.selectedDate?.today === true },
      chooseDraftDate(false),
      chooseDraftDate(true),
    ],
  },
  {
    id: "live-calendar-events", app: "Calendar", initial: practiceDay,
    criterion: "Ask Alpha opens today's local practice on the correct date, switches Schedule back to Day, fills Search events and opens the second result by position",
    steps: [
      { prompt: "What controls are visible", after: practiceDay,
        reply: /^Calendar day\s+Visible controls include (?=.*Open event in position 1\b)(?![\s\S]*(?:Willow|Paper lantern|Blue room|Open event in position 2\b))/u },
      practiceStep,
      { prompt: "Press Close event", reply: /^Done\.$/, after: practiceDay },
      { prompt: "Press Open month picker", reply: /^Done\.$/, after: eventMenu },
      { prompt: "Press Schedule", reply: /^Done\.$/, after: schedule },
      { prompt: "What controls are available", after: schedule,
        reply: /^Calendar schedule\s+Visible controls include (?=.*Open event in position 1\b)(?=.*Open event in position 2\b)(?=.*\bDay\b)(?![\s\S]*(?:Willow|Paper lantern|Blue room))/u },
      { prompt: "Press Day", reply: /^Done\.$/, after: practiceDay },
      { prompt: "Tap Open month picker", reply: /^Done\.$/, after: eventMenu },
      { prompt: "Press Search events", reply: /^Done\.$/,
        after: ({ has, field }) => has("Close search") && field?.text === "" && field.description === "Search events" },
      { prompt: "Fill Search events with Willow", reply: /^Done\.$/, after: eventResults },
      { prompt: "Describe the screen", after: eventResults,
        reply: /^Search events\s+Visible controls include (?=.*Open event in position 2\b)(?![\s\S]*(?:Willow|Paper lantern|Blue room))/u },
      { prompt: "Press Open event in position 2", reply: /^Done\.$/,
        after: ({ has }) => has("Close event") && has("Willow exhibition") && has("Paper lantern 2") && !has("Willow practice") && !has("Save") },
      { prompt: "Tap Close event", reply: /^Done\.$/, after: eventResults },
    ],
  },
  {
    id: "live-calendar-month", app: "Calendar", initial: calendarDay,
    criterion: "Ask Alpha selects another date in the current month, verifies the day on the timeline and returns to Today",
    steps: [
      { prompt: "Press Open month picker", reply: /^Done\.$/,
        after: ({ has, selectedDate }) => has("Close month picker") && has("Schedule") && selectedDate?.today === true },
      ({ selectedDate: current }) => {
        if (!current?.today) throw new LivePrerequisite("Start the month picker on Today.");
        const target = current.day === 1 ? 2 : 1;
        return {
          prompt: "Press Choose day " + target, reply: /^Done\.$/,
          after: ({ has, selectedDate }) => has("Open month picker") && has("Today") && has("New event") && !has("Close month picker")
            && selectedDate?.day === target && selectedDate.month === current.month && !selectedDate.today,
        };
      },
      returnToToday,
    ],
  },
  {
    id: "live-reminders-choices", app: "Reminders", initial: restingReminders,
    criterion: "Ask Alpha sets Priority on a pristine reminder and returns from a reviewed list choice by position without saving",
    steps: [
      { prompt: "Press New reminder", reply: /^Done\.$/u, after: blankReminder("None") },
      { prompt: "Press Priority", reply: /^Done\.$/u, after: reminderPriority },
      { prompt: "Press High", reply: /^Done\.$/u, after: blankReminder("High") },
      { prompt: "Press List", reply: /^Done\.$/u, after: reminderLists },
      { prompt: "What controls are visible", after: reminderLists,
        reply: /^List\s+Visible controls include Back, Select list in position 1\.$/u },
      reviewedReminderPress("Select list in position 1", "Select list in position 1 for this draft. The reminder stays unsaved.", blankReminder("High")),
    ],
  },
  {
    id: "live-reminders-search", app: "Reminders", initial: reminderOverview,
    criterion: "Ask Alpha opens the second of 17 Orchid bench matches, reads the fields without their values, opens Priority and returns to the same unchanged draft",
    steps: [
      { prompt: "Fill Search reminders with Orchid", reply: /^Done\.$/, after: reminderMatches },
      { prompt: "What controls are visible", after: reminderMatches,
        reply: /^Search reminders\s+Visible controls include (?=.*Search reminders)(?=.*Open reminder in position 2\b)(?![\s\S]*(?:Orchid|Scratch note|position 17\b))/u },
      { prompt: "Press Open reminder in position 2", reply: /^Done\.$/, after: reminderWithPriority },
      { prompt: "What controls are available", after: reminderWithPriority,
        reply: /^Edit reminder\s+Visible controls include (?=.*Title)(?=.*Notes)(?=.*Back)(?=.*List)(?=.*Priority)(?![\s\S]*(?:Orchid|Scratch note|Save|Delete))/u },
      { prompt: "Press Priority", reply: /^Done\.$/, after: reminderPriority },
      { prompt: "What controls are visible right now", after: reminderPriority,
        reply: /^Priority\s+Visible controls include (?=.*Back)(?=.*None)(?=.*Low)(?=.*Medium)(?=.*High)(?![\s\S]*(?:Title|Notes|Orchid|Scratch note|Save|Delete))/u },
      { prompt: "Press Back", reply: /^Done\.$/, after: reminderWithPriority },
    ],
  },
  {
    id: "live-reminders-scroll", app: "Reminders",
    initial: (ui) => scrolledReminders(ui) && ui.searchKeyboard && isDeepStrictEqual(ui.visibleRows, [13, 14, 15]),
    criterion: "Ask Alpha identifies only the three fully visible matches above the keyboard and opens the fourteenth saved reminder",
    steps: [
      { prompt: "What controls are visible right now", after: scrolledReminders,
        reply: /^Search reminders\s+Visible controls include New reminder, Open reminder in position 13, Open reminder in position 14, Open reminder in position 15, Search reminders, Clear\.$/u },
      { prompt: "Press Open reminder in position 14", reply: /^Done\.$/, after: savedReminder("14") },
    ],
  },
  {
    id: "live-reminders-return", app: "Reminders", initial: secondReminder,
    criterion: "Ask Alpha returns from the second Orchid bench match after owner review, clears the search and opens the same saved reminder from All",
    steps: [
      reviewedReminderPress("Back", "Going back can discard unsaved changes to this reminder.", reminderMatches),
      { prompt: "Press Clear", reply: /^Done\.$/, after: reminderOverview },
      { prompt: "Press All", reply: /^Done\.$/, after: ({ has, field }) => has("All") && has("Sort and filter")
        && field?.text === "" && has("Orchid bench 02") && !has("Clear") },
      { prompt: "Tap Open reminder in position 2", reply: /^Done\.$/, after: secondReminder },
    ],
  },
  {
    id: "live-reminders-appearance", app: "Reminders", initial: restingReminders,
    criterion: "Ask Alpha changes the color and icon of one blank list draft without saving it",
    steps: [
      { prompt: "Press New list", reply: /^Done\.$/u, after: blankList("Blue", "List") },
      { prompt: "What controls are visible", after: blankList("Blue", "List"),
        reply: /^New list\s+Visible controls include (?=.*Blue \(selected\))(?=.*List \(selected\))(?=.*Green)(?=.*Work)(?!.*Create list)/u },
      { prompt: "Press Green", reply: /^Done\.$/u, after: blankList("Green", "List") },
      { prompt: "Press Work", reply: /^Done\.$/u, after: blankList("Green", "Work") },
      { prompt: "What controls are visible right now", after: blankList("Green", "Work"),
        reply: /^New list\s+Visible controls include (?=.*Green \(selected\))(?=.*Work \(selected\))(?!.*(?:Blue|List) \(selected\))(?!.*Create list)/u },
    ],
  },
  {
    id: "live-reminders-sort", app: "Reminders", initial: restingReminders,
    criterion: "Ask Alpha reverses and restores Due date without changing the priority or completed filter",
    steps: [
      { prompt: "Press Reminders", reply: /^Done\.$/u, after: emptyReminderList },
      { prompt: "Press Sort and filter", reply: /^Done\.$/u, after: reminderFilters(false, "Ascending") },
      { prompt: "Which buttons can I tap?", after: reminderFilters(false, "Ascending"),
        reply: /^Sort and filter is open in Reminders\.(?=[\s\S]*Button [“"]Sort descending[”"]\.)(?![\s\S]*Button [“"]Sort ascending[”"])/u },
      { prompt: "Press Sort descending", reply: /^Done\.$/u, after: emptyReminderList },
      { prompt: "Tap Sort and filter", reply: /^Done\.$/u, after: reminderFilters(false, "Descending") },
      { prompt: "What controls are visible", after: reminderFilters(false),
        reply: /^Sort and filter\s+Visible controls include (?=.*Due date \(selected\))(?=.*All priorities \(selected\))(?=.*Sort ascending)(?!.*Sort descending)/u },
      { prompt: "Press Sort ascending", reply: /^Done\.$/u, after: emptyReminderList },
      { prompt: "Click Sort and filter", reply: /^Done\.$/u, after: reminderFilters(false, "Ascending") },
    ],
  },
  {
    id: "live-reminders-list", app: "Reminders",
    criterion: "Ask Alpha opens the default list, restores the completed filter and switches then clears the quick reminder day without saving",
    initial: restingReminders,
    steps: [
      { prompt: "What controls are visible", reply: /^Reminders\s+Visible controls include [^\n]*\bReminders\b/u, after: restingReminders },
      { prompt: "Press Reminders", reply: /^Done\.$/, after: emptyReminderList },
      { prompt: "What controls are available", reply: /^Reminders\s+Visible controls include (?=.*Sort and filter)(?=.*New reminder\.\.\.)/u, after: emptyReminderList },
      { prompt: "Press Sort and filter", reply: /^Done\.$/, after: reminderFilters(false) },
      { prompt: "What controls are visible right now", after: reminderFilters(false),
        reply: /^Sort and filter\s+Visible controls include (?=.*Due date \(selected\))(?=.*All priorities \(selected\))(?=.*Show completed)(?!.*(?:Hide|Clear) completed)/u },
      { prompt: "Press Show completed", reply: /^Done\.$/, after: emptyReminderList },
      { prompt: "Tap Sort and filter", reply: /^Done\.$/, after: reminderFilters(true) },
      { prompt: "Press Hide completed", reply: /^Done\.$/, after: emptyReminderList },
      chooseQuickDay("Tomorrow", true),
      { prompt: "What controls are visible", after: quickDay("Tomorrow"),
        reply: /^Reminders\s+Visible controls include (?=.*Today \(off\))(?=.*Tomorrow \(on\))(?!.*\bAdd\b)/u },
      chooseQuickDay("Today", true),
      chooseQuickDay("Today", false),
    ],
  },
  {
    id: "live-calendar-week", app: "Calendar", initial: calendarDay,
    criterion: "Ask Alpha picks a day, moves one week forward and back on the same weekday, then returns to Today without opening an event",
    steps: [
      ({ dates, selectedDate }) => {
        const target = dates.find((date) => !date.selected && !date.today);
        if (!selectedDate?.today || !target) throw new LivePrerequisite("Start on Today with another date visible in the week strip.");
        return { prompt: "Press Choose date " + target.iso, reply: /^Done\.$/u, after: calendarTimeline(target.iso) };
      },
      shiftCalendarWeek("Next"),
      shiftCalendarWeek("Previous"),
      returnToToday,
    ],
  },
  draftJourney("New reminder", emptyReminders, ["Back", "New reminder", "Save", "Date", "Time"], 2, "Title", "Check calendar"),
  draftJourney("New list", (ui) => emptyReminders(ui) && ui.has("New list") && !ui.has("Close list editor"),
    ["New list", "Close list editor", "List name", "Color", "Icon"], 1, "List name", "Weekend"),
  {
    id: "live-contacts-types", app: "Contacts", initial: ({ has }) => has("No contacts yet") && has("New contact") && !has("Save"),
    criterion: "Ask Alpha chooses separate phone and email types and verifies both in the same empty contact without saving",
    steps: [
      { prompt: "Press New contact", reply: /^Done\.$/u, after: contactKinds(false, false) },
      readContactTypes(false),
      { prompt: "Press Phone Work", reply: /^Done\.$/u, after: contactKinds(true, false) },
      { prompt: "Press Email Work", reply: /^Done\.$/u, after: contactKinds(true, true) },
      readContactTypes(true),
    ],
  },
  draftJourney("New contact", ({ has }) => has("No contacts yet") && has("New contact") && !has("Save"),
    ["Cancel", "New contact", "Save", "Mobile"], (ui) => contactFields(ui).length > 0, "Name", "Kelly"),
  {
    id: "live-messages-inbox", app: "Messages", initial: inboxPage(false),
    criterion: "Ask Alpha loads the older test conversation while keeping the latest conversation and empty search visible",
    steps: [
      { prompt: "What controls are visible", after: inboxPage(false),
        reply: /^Messages\s+Visible controls include Search messages, Start chat, Load earlier conversations, Open conversation in position 1\.$/u },
      { prompt: "Press Load earlier conversations", reply: /^Done\.$/u, after: inboxPage(true) },
    ],
  },
  {
    id: "live-messages-history", app: "Messages", initial: threadPage(false),
    criterion: "Ask Alpha reveals the first message in an already-read test conversation and leaves its reply empty",
    steps: [
      { prompt: "What controls are visible", after: threadPage(false),
        reply: /^Conversation\s+Visible controls include Back, Load earlier messages, Text message, Attach\.$/u },
      { prompt: "Press Load earlier messages", reply: /^Done\.$/u, after: threadPage(true) },
    ],
  },
  draftJourney("Start chat", ({ has }) => has("Messages access off") && has("Start chat") && !has("New conversation"),
    ["New conversation", "Cancel", "Continue"], 3, "Recipient", "Alex"),
  {
    id: "live-photos-seek", app: "Photos",
    initial: (ui) => pausedTestClip()(ui) && !ui.has("0:08"),
    criterion: "Ask Alpha names the controls without the filename, seeks the same paused clip twice and closes the viewer",
    steps: [
      { prompt: "What controls are visible", after: pausedTestClip(),
        reply: /^Video viewer\s+Visible controls include (?=.*Close video)(?=.*Video position)(?=.*Play)(?![\s\S]*(?:AlphaSeekLab|0:\d\d|content:\/\/|Pause))/iu },
      { prompt: "Fill Video position with 8.2", after: pausedTestClip("0:08"), reply: /^Done\.$/u },
      { prompt: "Fill Video position with 1.2", after: pausedTestClip("0:01"), reply: /^Done\.$/u },
      { prompt: "Press Close video", reply: /^Done\.$/u,
        after: ({ has }) => has("Library") && has("AlphaSeekLab5594.mp4") && !has("Video position") && !has("Close video") },
    ],
  },
  {
    id: "live-photos-albums", app: "Photos", criterion: "Ask Alpha switches an empty library to Albums",
    initial: ({ has }) => has("No photos") && has("Albums") && has("Library") && !has("No albums"),
    steps: [{ prompt: "Press Albums", reply: /^Done\.$/, after: ({ has }) => has("No albums") && has("Library") && !has("No photos") }],
  },
  {
    id: "live-photos-dense", app: "Photos", criterion: "Ask Alpha lists 18 visible albums by position and opens the seventeenth",
    initial: ({ has }) => has("Albums") && has("Library") && has("Tile01.png") && has("Tile18.png"),
    steps: [
      { prompt: "Press Albums", reply: /^Done\.$/u, after: allAlbums },
      { prompt: "What controls are visible", after: allAlbums,
        reply: new RegExp("^Albums\\s+Visible controls include Photos tools, Library, Videos, " + albumButtons.join(", ") + "\\.$", "u") },
      (before) => {
        const name = albumRows(before)[16];
        if (!name || !allAlbums(before)) throw new LivePrerequisite("Show all 18 test albums above the Ask Alpha bar.");
        return { prompt: "Press Open album in position 17", reply: /^Done\.$/u,
          after: ({ has }) => has("Back to albums") && has(name) && has("Tile" + name.slice(3) + ".png") };
      },
      { prompt: "Press Back to albums", reply: /^Done\.$/u, after: allAlbums },
    ],
  },
];

/** Walks the chosen criteria on the phone, one after another, and writes report.json beside their screenshots. */
export async function runQaNative(flags: FlagValues<typeof nativeFlags>, ctx: CliContext): Promise<CommandResult<NativeReport>> {
  const replyMs = Number(flags.timeout ?? "120") * 1000;
  if (!Number.isFinite(replyMs) || replyMs <= 0) return { ok: false, exitCode: 2, message: `--timeout takes seconds, not "${String(flags.timeout)}".` };
  const wanted = flags.only?.split(",").map((one) => one.trim()).filter((one) => one !== "");
  const live = liveJourneys.find((journey) => wanted?.includes(journey.id));
  if (live && (flags.only !== live.id || flags["skip-agent"] || !flags.serial || !/^emulator-\d+$/.test(flags.serial))) {
    return { ok: false, exitCode: 2, message: `Use --only ${live.id} with --serial emulator-<port> on a disposable API 36 emulator and the live agent enabled.` };
  }
  const phoneFound = await pickSerial(flags.serial);
  if ("refused" in phoneFound) return { ok: false, ...(phoneFound.usage ? { exitCode: 2 } : {}), message: phoneFound.refused };
  const { serial } = phoneFound;
  const criteria: readonly NativeCriterion[] = live
    ? [{ id: live.id, criterion: live.criterion, needsAgent: true, run: (phone) => walkLive(phone, live, ctx) }]
    : NATIVE_CRITERIA;
  const unknown = (wanted ?? []).filter((id) => !criteria.some((one) => one.id === id));
  if (unknown.length > 0) return { ok: false, exitCode: 2, message: `No criterion ${unknown.join(", ")}; known: ${[...NATIVE_CRITERIA, ...liveJourneys].map((one) => one.id).join(", ")}.` };
  const picked = criteria.filter((one) => (wanted === undefined || wanted.includes(one.id)) && !(flags["skip-agent"] && one.needsAgent));
  const outDir = flags.out === undefined ? fs.mkdtempSync(path.join(os.tmpdir(), "alpha-qa-native-")) : path.resolve(ctx.cwd, flags.out);
  fs.mkdirSync(outDir, { recursive: true });
  const adb = adbFor(serial);
  if (live) {
    if (((await adb.shell("getprop ro.kernel.qemu")).trim() !== "1" && (await adb.shell("getprop ro.boot.qemu")).trim() !== "1")
      || (await adb.shell("getprop ro.build.version.sdk")).trim() !== "36"
      || !await installed({ adb }, nativePackage(live.app))) {
      return { ok: false, message: "This journey needs a disposable API 36 emulator with native " + live.app + " installed." };
    }
    if (live.app !== "Settings" && !await installed({ adb }, nativePackage("Settings"))) {
      return { ok: false, message: "Install Alpha OS Settings signed with the same key as Core. Core needs it to verify See screen." };
    }
  } else if (!(await wakeAndUnlock(adb))) return { ok: false, message: "The phone stays locked: unlock it and run again." };
  const density = Number(/(\d+)/.exec(await adb.shell("wm density | tail -1"))?.[1] ?? "160") / 160;
  const height = Number(/(\d+)x(\d+)/.exec(await adb.shell("wm size | tail -1"))?.[2] ?? "0");
  const phone: NativePhone = { adb, outDir, replyMs, density, height };
  const results: NativeResult[] = [];
  for (const one of picked) {
    const started = Date.now();
    const outcome = await one.run(phone).catch((error: unknown): NativeOutcome =>
      error instanceof LivePrerequisite ? setup(error.message) : fail(`could not run: ${error instanceof Error ? error.message : String(error)}`));
    const result: NativeResult = { id: one.id, criterion: one.criterion, ms: Date.now() - started, ...outcome };
    results.push(result);
    if (!ctx.json) ctx.io.writeErr(`[${result.verdict.toUpperCase()}] ${result.id}: ${result.evidence}${result.screenshot === undefined ? "" : ` (${result.screenshot})`}\n`);
  }
  if (!live && picked.at(-1)?.id !== "voice-survives-app-switch") await home(phone);
  const counts = Object.fromEntries(VERDICTS.map((verdict) => [verdict, results.filter((result) => result.verdict === verdict).length])) as Record<NativeOutcome["verdict"], number>;
  const report: NativeReport = { serial, coreVersion: await versionCode(adb, ALPHA_PACKAGE), outDir, counts, results };
  fs.writeFileSync(path.join(outDir, "report.json"), `${JSON.stringify(report, null, 2)}\n`);
  const summary = `${String(counts.pass)} passed, ${String(counts.fail)} failed, ${String(counts["needs-setup"])} need setup of ${String(results.length)} on ${serial} (core ${report.coreVersion}); report ${path.join(outDir, "report.json")}`;
  return results.length > 0 && counts.pass === results.length
    ? { ok: true, data: report, lines: [summary] } : { ok: false, message: summary, data: report };
}

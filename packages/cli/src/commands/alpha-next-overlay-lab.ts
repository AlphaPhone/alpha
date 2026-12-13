// spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
// spec/app/voice/index.md, "Story: Go where the conversation takes me"
import { execFileSync } from "node:child_process";
import path from "node:path";
import { sleepMs } from "../lib/sleep.ts";
import type { CommandResult } from "../runner.ts";
import { agentIpcIssue } from "./alpha-next-ipc.ts";
import { resolveAndroidSdkRoot } from "./alpha-next-validate.ts";
import { PIXEL_NATIVE_SUITE_ENTRIES } from "./pixel-native-suite.ts";
import { ALPHA_PACKAGE as CORE, followVoice, visibleKeyboardFrame, voiceIdentity } from "./qa/device-adb.ts";

const SETTINGS = "ai.alphacompute.os.settings";
const ASSISTANT = "ai.alphacompute.native.assistant";
const NOTES = "ai.alphacompute.native.notes";
const CLOCK = "com.android.deskclock";
const SHEET = "AskAlphaOverlaySheet";
const GOOGLE_ACCOUNT_SETUP = new Set([
  "com.google.android.gms/com.google.android.gms.auth.uiflows.addaccount.AccountIntroActivity",
  "com.google.android.gms/com.google.android.gms.auth.uiflows.addaccount.PreAddAccountActivity",
  "com.google.android.gms/com.google.android.gms.auth.uiflows.addaccount.WrapperControlledActivity",
  "com.google.android.gms/com.google.android.gms.auth.uiflows.minutemaid.MinuteMaidActivity",
]);
const STEPS = ["preflight", "rapid-back-restore", "screen-denied", "screen-handoff", "restore-consent", "voice-cross-app"] as const;

type Stage = typeof STEPS[number];
type Evidence = { stage: Stage; status: "passed" | "blocked" | "failed"; detail: string };
type Readout = Readonly<Record<string, string>>;
type OverlayKey = "attach" | "capture" | "remove" | "stop";
type Adb = (...args: string[]) => string;
interface Flags { dryRun: boolean; avd?: string; serial?: string; target?: string }
interface HostEvidence { packageName: string; openMs: number[]; restored: number; failure?: string }

class LabFailure extends Error {}
class MissingPrerequisite extends LabFailure {}
class OwnerChanged extends LabFailure {}

function requireEvidence(ok: boolean, message: string): void {
  if (!ok) throw new LabFailure(message);
}

function checkSurface(component: string) {
  const full = component.replace(/^([\w.]+)\/\./, "$1/$1.");
  if (GOOGLE_ACCOUNT_SETUP.has(full)) {
    throw new MissingPrerequisite("Google Play Services account setup is active. No input was sent to it");
  }
  return full;
}

function center(bounds: string): [number, number] {
  const rect = /^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$/.exec(bounds);
  if (rect === null) throw new LabFailure("Missing control bounds");
  const [left, top, right, bottom] = rect.slice(1).map(Number);
  requireEvidence(left < right && top < bottom, "Empty control bounds");
  return [Math.floor((left + right) / 2), Math.floor((top + bottom) / 2)];
}

function fields(raw: string): Readout {
  const state = Object.fromEntries(Array.from(raw.matchAll(/(?:^|\s)(\w+)=(\S+)/g), match => [match[1], match[2]]));
  if (!["true", "false"].includes(state.seeScreen) || !state.mode || !state.composerBusy) {
    throw new MissingPrerequisite("Install the debug Core overlay and verify its foreground service");
  }
  if (!/^[1-9]\d*$/.test(state.pid) || ![state.interactionGeneration, state.servingEpoch, state.composerRevision].every(value => /^\d+$/.test(value))) {
    throw new MissingPrerequisite("Update debug Core to verify the resident and draft before changing screen consent");
  }
  return state;
}

function findControl(xml: string, pkg: string, name: string) {
  const nodes = Array.from(xml.matchAll(/<node\s+[^>]*>/g), ([tag]) =>
    Object.fromEntries(Array.from(tag.matchAll(/([\w-]+)="([^"]*)"/g), match => [match[1], match[2]])),
  ).filter(node => node.package === pkg && node.enabled === "true");
  const labels = nodes.filter(node => node["content-desc"] === name || node.text?.split(/&#10;|\n/)[0] === name);
  if (labels.length !== 1) throw new LabFailure("Missing or ambiguous " + name);
  const [x, y] = center(labels[0].bounds);
  const targets = nodes.filter(node => {
    if (node.clickable !== "true" || (name === "See screen" && node.checkable !== "true")) return false;
    const rect = node.bounds?.match(/\d+/g)?.map(Number);
    return rect?.length === 4 && x >= rect[0] && x < rect[2] && y >= rect[1] && y < rect[3];
  });
  if (targets.length !== 1) throw new LabFailure("Missing or ambiguous action for " + name);
  return targets[0];
}

async function waitFor<T>(read: () => T, accept: (value: T) => boolean, failure: string | (() => string), timeoutMs = 5500): Promise<T> {
  const deadline = Date.now() + timeoutMs;
  do {
    const value = read();
    if (accept(value)) return value;
    await sleepMs(100);
  } while (Date.now() < deadline);
  throw new LabFailure(typeof failure === "string" ? failure : failure());
}

function recording(state: Readout) {
  return state.voiceListening === "true" && state.recorderStarted === "true" && state.recorderReleased === "false";
}

function labHosts(all: boolean, launchers = "") {
  const installed = new Set(launchers.split(/\r?\n/).map(row => row.trim().split("/")[0]));
  const host = (stock: string, google: string) => !installed.has(stock) && installed.has(google) ? google : stock;
  const clock = host(CLOCK, "com.google.android.deskclock");
  const hosts = new Set([clock, NOTES]);
  if (all) {
    for (const app of PIXEL_NATIVE_SUITE_ENTRIES) {
      if (app.launcherActivity) hosts.add(app.applicationId);
    }
    hosts.add(host("com.android.calendar", "com.google.android.calendar"));
    hosts.add(host("com.android.gallery3d", "com.google.android.apps.photos"));
  }
  return { clock, hosts };
}

function verifyEmulator(adb: Adb, shell: Adb, avd: string) {
  requireEvidence(shell("getprop", "ro.kernel.qemu") === "1" || shell("getprop", "ro.boot.qemu") === "1",
    "Target is not an emulator");
  const property = shell("getprop", "ro.boot.qemu.avd_name");
  const remote = process.env.ADB_SERVER_SOCKET || process.env.ANDROID_ADB_SERVER_ADDRESS || process.env.ANDROID_ADB_SERVER_PORT;
  const name = property || (remote ? "" : adb("emu", "avd", "name").trim().split(/\r?\n/)[0]);
  requireEvidence(name === avd, "Missing or mismatched AVD identity");
  requireEvidence(shell("am", "get-current-user") === "0", "Primary Android user required");
  const holders = shell("cmd", "role", "get-role-holders", "--user", "0", "android.app.role.ASSISTANT");
  if (!holders.split(/\r?\n/).includes(CORE)) throw new MissingPrerequisite("Select Core as the Android assistant");
}

function findLaunchers(dump: string, hosts: Set<string>, components: Map<string, string>) {
  for (const row of dump.split(/\r?\n/)) {
    const component = row.trim();
    const pkg = /^([\w.]+)\/[\w.]+$/.exec(component)?.[1];
    if (!pkg || !(hosts.has(pkg) || pkg === SETTINGS || pkg === ASSISTANT)) continue;
    const declared = PIXEL_NATIVE_SUITE_ENTRIES.find(app => app.applicationId === pkg)?.launcherActivity;
    const name = component.slice(pkg.length + 1);
    if (declared && (name.startsWith(".") ? pkg + name : name) !== declared) continue;
    requireEvidence(!components.has(pkg) || components.get(pkg) === component, "Ambiguous launcher for " + pkg);
    components.set(pkg, component);
  }
}

function labDevice(adb: Adb, avd: string) {
  const shell = (...args: string[]) => adb("shell", ...args).trim();
  const key = (code: string) => shell("input", "keyevent", "KEYCODE_" + code);
  const verifyDevice = () => verifyEmulator(adb, shell, avd);
  const displays = () => shell("dumpsys", "window", "displays");
  const focusedWindow = (dump = displays()) => dump.match(/mCurrentFocus=Window\{\S+ u0 ([^}]+)\}/);
  const focus = () => checkSurface(focusedWindow()?.[1] ?? "");
  let owner: string | OwnerChanged | undefined;
  const live = () => {
    if (owner instanceof OwnerChanged) throw owner;
    let state: Readout;
    try {
      state = fields(shell("dumpsys", "activity", "service", CORE + "/.overlay.AlphaFloatingOverlayService"));
    } catch (error) {
      if (owner !== undefined) owner = new OwnerChanged("Lost the Core identity. No further controls will be pressed");
      throw error;
    }
    const current = [state.pid, state.interactionGeneration, state.servingEpoch].join("/");
    owner ??= current;
    if (owner !== current) {
      owner = new OwnerChanged("Core or the resident changed. No further controls will be pressed");
      throw owner;
    }
    return state;
  };
  const on = (window: string, host: string) => host === SHEET ? window === SHEET : window.startsWith(host + "/");
  async function focused(host: string) {
    let last = "";
    try {
      return await waitFor(focus, window => {
        last = window;
        return on(window, host);
      }, "Focus timeout", 10_000);
    } catch (error) {
      if (!(error instanceof LabFailure) || error instanceof MissingPrerequisite) throw error;
      const known = [...components.keys(), SETTINGS, ASSISTANT, SHEET, "ai.alphacompute.os.overlay"].find(pkg => on(last, pkg));
      const observed = known ?? (last.includes("VoiceInteractionSession") ? "system voice session"
        : last.includes("permissioncontroller") ? "permission prompt" : last ? "another window" : "no focused window");
      throw new LabFailure("Focus did not reach " + host + ". Last focused surface was " + observed);
    }
  }
  const launcher = ["-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER"];
  const components = new Map<string, string>();
  async function launch(host: string, phoneUse = false) {
    const component = components.get(host);
    if (!component) throw new MissingPrerequisite("Missing launcher for " + host);
    const route = phoneUse ? ["--es", SETTINGS + ".EXTRA_ROUTE", "phone-use"] : [];
    shell("am", "start", "-W", "-n", component, ...launcher, ...route);
    await sleepMs(400);
    return focused(host);
  }
  function tapTarget(host: string, bounds: string, expectedWindow?: string) {
    const [x, y] = center(bounds);
    const dump = displays();
    const window = focusedWindow(dump);
    if (!window || !on(window[1], host) || (expectedWindow && window[0] !== expectedWindow)) {
      throw new LabFailure("Window changed before tap");
    }
    const ime = visibleKeyboardFrame(dump);
    const covered = !!ime && x >= ime[0] && x < ime[2] && y >= ime[1] && y < ime[3];
    return { x, y, window: window[0], covered };
  }
  async function settleOverlay(key: OverlayKey, host: string, read: () => Readout, expectedWindow?: string) {
    let previous = "";
    let since = 0;
    let windowId = expectedWindow;
    let revision: string | undefined;
    let covered = false;
    const settled = await waitFor(read, state => {
      const bounds = state[key];
      if (key !== "stop") {
        revision ??= state.composerRevision;
        requireEvidence(state.mode === "SHEET" && state.composerRevision === revision && state.turnInFlight === "false"
          && (key !== "attach" || (state.composerBusy === "false" && state.attachments === "0")),
          "Sheet or draft changed before " + key);
      }
      if (!bounds?.startsWith("[") || bounds.endsWith("[0,0]")) {
        covered = false;
        previous = "";
        return false;
      }
      if (key !== "stop") {
        const target = tapTarget(host, bounds, windowId);
        windowId ??= target.window;
        covered = target.covered;
        if (covered) {
          previous = "";
          return false;
        }
      }
      if (previous !== bounds) {
        since = Date.now();
        previous = bounds;
      }
      return Date.now() - since >= 650;
    }, () => covered ? "The keyboard covers the " + key + " control. No tap was sent"
      : "Overlay control did not settle (" + key + ")");
    return { settled, windowId };
  }
  function tap(host: string, bounds: string, expectedWindow?: string, beforeInput?: () => void) {
    const { x, y, window, covered } = tapTarget(host, bounds, expectedWindow);
    if (covered) {
      const label = host === SETTINGS ? "See screen" : host === SHEET ? "sheet" : "voice";
      throw new LabFailure("The keyboard covers the " + label + " control. No tap was sent");
    }
    beforeInput?.();
    shell("input", "tap", String(x), String(y));
    return window;
  }
  function control(host: string, label: string) {
    const xml = shell('f=$(mktemp /data/local/tmp/alpha-overlay.XXXXXX) || exit 1; trap \'rm -f "$f"\' EXIT; uiautomator dump "$f" >/dev/null && cat "$f"');
    return findControl(xml, host, label);
  }
  async function consentControl(enabled: boolean) {
    const windowId = focusedWindow()?.[0];
    if (!windowId) throw new LabFailure("Missing Settings window");
    const row = control(SETTINGS, "See screen");
    requireEvidence(["true", "false"].includes(row.checked), "See screen must expose its checked state");
    const target = () => tapTarget(SETTINGS, row.bounds, windowId);
    if (target().covered && row.checked !== String(enabled)) {
      await waitFor(target, current => !current.covered, "The keyboard covers the See screen control. No tap was sent");
      verifyDevice();
      live();
      const fresh = control(SETTINGS, "See screen");
      requireEvidence(fresh.checked === row.checked && fresh.bounds === row.bounds, "See screen changed while the keyboard closed");
    }
    return { row, windowId };
  }
  function assist(activity: string) {
    live();
    const top = shell("dumpsys", "activity", "activities").match(/^\s*topResumedActivity=ActivityRecord\{\S+ u0 ([\w.$]+\/[\w.$]+) /m)?.[1] ?? "";
    const resumed = checkSurface(top);
    requireEvidence(focus() === activity && resumed === activity, "The activity changed before Assist");
    const start = Date.now();
    key("ASSIST");
    return start;
  }
  async function open(host: string) {
    const activity = await launch(host);
    await sleepMs(1700);
    assist(activity);
    await focused(SHEET);
  }
  async function closeIdleSheet() {
    for (let attempt = 0; attempt < 3 && on(focus(), SHEET); attempt++) {
      const sheet = live();
      if (sheet.mode !== "SHEET") break;
      if (sheet.composerBusy !== "false" || sheet.turnInFlight !== "false" || sheet.attachments !== "0") {
        throw new MissingPrerequisite("A previous draft, active turn or voice session is still present");
      }
      if (!on(focus(), SHEET)) break;
      key("BACK");
      await sleepMs(400);
    }
    await waitFor(focus, current => !on(current, SHEET), "Assistant sheet stayed open after Back");
  }
  async function dismiss(host: string) {
    requireEvidence(on(focus(), SHEET), "Sheet lost focus before Back");
    await closeIdleSheet();
    await focused(host);
    await waitFor(live, state => state.mode !== "SHEET" && state.sheet === "none", "Sheet remained mounted after Back");
  }
  async function capture(settled: Readout, clock: string, expectedWindow: string | undefined) {
    verifyScreenshotAction(settled, settled);
    const window = tap(SHEET, settled.capture, expectedWindow, () => verifyScreenshotAction(live(), settled));
    const next = await waitFor(live, state => state.attachments !== "0" || state.screenshotChoice?.startsWith("["),
      "Explicit screenshot or screenshot choice missing");
    if (next.attachments === "0") {
      const choice = next.screenshotChoice;
      verifyScreenshotAction(next, settled, choice);
      await sleepMs(650);
      verifyDevice();
      verifyScreenshotAction(live(), settled, choice);
      const top = shell("dumpsys", "activity", "activities").match(/topResumedActivity=[^\n]* u0 ([\w.]+)\//)?.[1];
      requireEvidence(top === clock, "Clock changed before choosing screenshot");
      tap(SHEET, choice, window, () => verifyScreenshotAction(live(), settled, choice));
    }
    return window;
  }
  return { shell, assist, verifyDevice, focus, live, on, focused, launcher, components, launch, settleOverlay, tap, control, consentControl, open, closeIdleSheet, dismiss, capture };
}

function verifyScreenshotAction(state: Readout, original: Readout, choice?: string): void {
  if (state.residentServing !== "true" || !/^[1-9]\d*$/.test(state.servingEpoch)) {
    throw new MissingPrerequisite("A serving resident agent is required to attach a screenshot");
  }
  const current = choice === undefined ? state.capture === original.capture : state.screenshotChoice === choice;
  requireEvidence(current && state.mode === "SHEET" && state.seeScreen === "true"
    && state.screenCurrent === "true" && state.screenOwned === "false" && state.captureEnabled === "true"
    && state.composerBusy === "false" && state.attachments === "0" && state.composerRevision === original.composerRevision
    && state.turnInFlight === "false" && state.voiceListening === "false" && state.voiceSpeaking === "false"
    && state.controlActive === "false" && state.voicePaused === "false", "Screenshot action or screen changed");
}

export async function runOverlayLab(flags: Flags, execute?: Adb): Promise<CommandResult> {
  const { serial, avd } = flags;
  if (!serial || !/^emulator-\d{4,5}$/.test(serial) || !avd || !/^[\w.-]+$/.test(avd)) {
    return { ok: false, exitCode: 2, message: "Supply the disposable --avd name and exact --serial emulator-PORT" };
  }
  if (flags.target !== undefined && flags.target !== "all") {
    return { ok: false, exitCode: 2, message: "Use --target all or omit --target for Clock and Notes" };
  }
  let { clock, hosts } = labHosts(flags.target === "all");
  const plan = { serial, avd, subcommand: "emulator-e2e", overlayLab: true, hosts: [...hosts] };
  if (flags.dryRun) return { ok: true, data: { ...plan, stages: STEPS }, lines: STEPS.map(step => "[planned] " + step) };

  const adb = execute ?? ((...args) => execFileSync(path.join(resolveAndroidSdkRoot(), "platform-tools/adb"),
    ["-s", serial, ...args], { encoding: "utf8", timeout: 20_000, maxBuffer: 4_194_304, stdio: ["ignore", "pipe", "pipe"] }));
  const {
    shell, assist, verifyDevice, focus, live, on, focused, launcher, components, launch, settleOverlay, tap, control, consentControl, open, closeIdleSheet, dismiss, capture,
  } = labDevice(adb, avd);
  let staged: { window: string; revision: string } | undefined;
  async function tapOverlay(key: OverlayKey, host = SHEET, read = live) {
    if (key === "capture" || key === "remove") verifyDevice();
    const { settled, windowId } = await settleOverlay(key, host, read, key === "remove" ? staged?.window : undefined);
    if (key === "stop") requireEvidence(settled.voiceListening === "true", "Microphone ended before Stop");
    if (key === "capture" || key === "remove") {
      const top = shell("dumpsys", "activity", "activities").match(/topResumedActivity=[^\n]* u0 ([\w.]+)\//)?.[1];
      requireEvidence(top === clock && settled.mode === "SHEET" && settled.turnInFlight === "false"
        && settled.voiceListening === "false" && settled.voiceSpeaking === "false", "Clock or the idle sheet changed");
    }
    if (key === "capture") {
      const window = await capture(settled, clock, windowId);
      staged = { window, revision: String(BigInt(settled.composerRevision) + 1n) };
    } else if (key === "remove") {
      if (!staged || settled.attachments !== "1" || settled.composerRevision !== staged.revision) {
        throw new LabFailure("The staged screenshot changed. The current draft was left untouched");
      }
      tap(host, settled.remove, staged.window);
    } else if (key === "stop") {
      tap(host, settled.stop, undefined, () => {
        const latest = read();
        requireEvidence(latest.voiceListening === "true" && latest.stop === settled.stop, "Microphone or Stop control changed");
      });
    } else tap(host, settled[key], windowId);
  }
  async function removeScreenshot() {
    await tapOverlay("remove");
    await waitFor(live, state => state.attachments === "0" && state.composerBusy === "false", "Attachment remained after removal");
    staged = undefined;
  }
  const steps: Evidence[] = [];
  async function check(stage: Stage, run: () => string | Promise<string>) {
    try {
      steps.push({ stage, status: "passed", detail: await run() });
      return true;
    } catch (error) {
      steps.push({
        stage,
        status: error instanceof MissingPrerequisite ? "blocked" : "failed",
        detail: error instanceof LabFailure ? error.message : "ADB command failed or timed out",
      });
      return false;
    }
  }

  const preflight = await check("preflight", async () => {
    verifyDevice();
    live();
    const dump = shell("cmd", "package", "query-activities", "--brief", ...launcher);
    ({ clock, hosts } = labHosts(flags.target === "all", dump));
    plan.hosts = [...hosts];
    findLaunchers(dump, hosts, components);
    await closeIdleSheet();
    return "Verified named emulator, primary user and assistant role";
  });

  let original: boolean | undefined;
  const entries: HostEvidence[] = [];
  const ready = preflight && await check("rapid-back-restore", async () => {
    for (const host of hosts) {
      const entry: HostEvidence = { packageName: host, openMs: [], restored: 0 };
      entries.push(entry);
      try {
        const activity = await launch(host);
        const cycles = host === clock || host === NOTES ? 2 : 1;
        for (let cycle = 0; cycle < cycles; cycle++) {
          const start = assist(activity);
          await focused(SHEET);
          entry.openMs.push(Date.now() - start);
          const state = live();
          requireEvidence(state.mode === "SHEET" && state.composerBusy === "false", "Busy or unexpected assistant state");
          original ??= state.seeScreen === "true";
          await dismiss(host);
          requireEvidence(focus() === activity, "Back did not return to the original activity");
          entry.restored++;
        }
      } catch (error) {
        entry.failure = error instanceof LabFailure ? error.message : "ADB command failed or timed out";
        if (error instanceof MissingPrerequisite || error instanceof OwnerChanged || on(focus(), SHEET)) throw error;
      }
    }
    const failed = entries.filter(entry => entry.failure !== undefined);
    requireEvidence(failed.length === 0, "Failed hosts " + failed.map(entry => entry.packageName).join(", "));
    const restored = entries.reduce((count, entry) => count + entry.restored, 0);
    return String(entries.length) + " host activities restored across " + String(restored) + " assistant entries";
  });

  let changed = false;
  async function consent(enabled: boolean) {
    verifyDevice();
    live();
    await launch(SETTINGS, true);
    const { row, windowId } = await consentControl(enabled);
    if (!changed) requireEvidence(row.checked === String(original), "Settings and the overlay disagree on initial consent");
    if (row.checked !== String(enabled)) {
      live();
      tap(SETTINGS, row.bounds, windowId, () => { changed = true; });
      await sleepMs(250);
      requireEvidence(control(SETTINGS, "See screen").checked === String(enabled), "See screen did not change");
    }
  }
  async function verifyScreen(host: string, enabled: boolean) {
    await open(host);
    const sheet = await waitFor(live, state => state.seeScreen === String(enabled) && state.attach !== "none", "Screen consent did not reach the sheet");
    requireEvidence(sheet.composerBusy === "false" && sheet.attachments === "0", "Unexpected existing draft");
    if (enabled && sheet.accessibility !== "true") throw new MissingPrerequisite("Enable Core accessibility in the lab");
    if (enabled) {
      await waitFor(live, state => state.screenCurrent === "true" && state.screenOwned === String(host === NOTES), "Underlying app window did not match the live screen over " + host);
    } else {
      requireEvidence(sheet.screenReady === "false" && sheet.screenCurrent === "false", "Screen retained after consent was disabled");
    }
    await tapOverlay("attach");
    const tray = await waitFor(live, state => state.capture !== "none", "Screen tile unavailable");
    requireEvidence(tray.captureEnabled === String(enabled), "Screen tile disagrees with consent");
    if (enabled && host === clock) {
      await tapOverlay("capture");
      const attachment = await waitFor(live, state => state.attachments === "1" && state.remove !== "none", "Explicit screenshot missing");
      requireEvidence(attachment.turnInFlight === "false", "Attachment started an unexpected turn");
      await removeScreenshot();
    } else {
      await tapOverlay("attach");
    }
    await dismiss(host);
  }

  if (ready && original !== undefined) {
    try {
      const denied = await check("screen-denied", async () => {
        await consent(false);
        await verifyScreen(clock, false);
        return "Disabled consent blocked screen context and the Screen tile";
      });
      if (denied) await check("screen-handoff", async () => {
        await consent(true);
        await verifyScreen(NOTES, true);
        await verifyScreen(clock, true);
        return "Owned and external windows matched, explicit attachment staged and removed without sending";
      });
    } finally {
      const restore = original;
      await check("restore-consent", async () => {
        verifyDevice();
        const sheet = live();
        if (staged && sheet.attachments !== "0") await removeScreenshot();
        await closeIdleSheet();
        if (changed) await consent(restore);
        return "Original See screen choice restored";
      });
    }
    if (steps.every(step => step.status === "passed")) await check("voice-cross-app", async () => {
      if (live().residentServing !== "true") throw new MissingPrerequisite("Resident agent is not serving");
      for (const pkg of [ASSISTANT, CORE]) {
        const problem = agentIpcIssue(pkg, shell("dumpsys", "package", pkg), { requireMicrophone: true });
        if (problem) throw new MissingPrerequisite(problem);
      }
      await launch(ASSISTANT);
      const talk = control(ASSISTANT, "Talk");
      const ready = await waitFor(live, state => state.accessibility === "true", "Core accessibility did not reconnect after inspection");
      const identify = (state: Readout) => voiceIdentity(name => state[name]);
      const initial = identify(ready);
      if (!initial) throw new MissingPrerequisite("Update debug Core to verify the microphone session");
      const observe = followVoice(initial);
      const read = () => {
        const state = live();
        const phase = observe(identify(state));
        if (phase === "lost" || (phase === "waiting" && state.voiceListening === "true")) {
          observe(undefined);
          throw new OwnerChanged("Microphone session changed. No further controls will be pressed");
        }
        return state;
      };
      let stopped = false;
      let attempted = false;
      try {
        tap(ASSISTANT, talk.bounds, undefined, () => {
          const state = live();
          if (observe(identify(state)) !== "waiting" || state.accessibility !== "true" || state.residentServing !== "true"
              || state.composerBusy !== "false" || state.turnInFlight !== "false" || state.controlActive !== "false"
              || state.voicePaused !== "false" || state.voiceListening !== "false" || state.voiceSpeaking !== "false"
              || state.recorderStarted !== "false" || state.recorderReleased !== "true" || state.attachments !== "0") {
            throw new MissingPrerequisite("Start with the same idle resident, microphone and composer");
          }
          attempted = true;
        });
        await sleepMs(300);
        read();
        await launch(clock);
        await waitFor(read, recording, "Core did not confirm microphone acquisition");
        await waitFor(read, state => recording(state) && state.handoffConfirmed === "true",
          "The previous recognizer did not confirm the handoff", 20_500);
        await launch(NOTES);
        await sleepMs(300);
        const active = read();
        requireEvidence(recording(active) && active.handoffConfirmed === "true",
          "Microphone did not survive the second activity switch");
      } finally {
        if (attempted && read().voiceListening === "true") {
          const window = focus();
          const host = [SHEET, NOTES, clock, ASSISTANT].find(pkg => on(window, pkg)) ?? "";
          requireEvidence(!!host, "Window changed before Stop. Check the microphone");
          await tapOverlay("stop", host, read);
          await waitFor(read, value => value.voiceListening === "false" && value.voiceSpeaking === "false"
            && value.recorderStarted === "false" && value.recorderReleased === "true", "Stop did not release microphone");
          stopped = true;
        }
      }
      requireEvidence(stopped, "Microphone ended before Stop");
      return "Core acknowledged the prior recognizer, kept the same recorder over Clock and Notes, and confirmed release on Stop. Speech content was not checked.";
    });
  }
  for (const stage of STEPS) {
    if (!steps.some(step => step.stage === stage)) steps.push({ stage, status: "blocked", detail: "Previous prerequisite failed" });
  }
  const data = { ...plan, entries, stages: steps };
  if (steps.some(step => step.status !== "passed")) return { ok: false, data, message: steps.filter(step => step.status !== "passed").map(step => step.stage + " " + step.status + " (" + step.detail + ")").join(", ") };
  return { ok: true, data, lines: steps.map(step => "[passed] " + step.stage + " " + step.detail) };
}

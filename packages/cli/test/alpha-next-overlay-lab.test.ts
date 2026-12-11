// spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
// spec/app/voice/index.md, "Story: Go where the conversation takes me"
import { expect, test, vi } from "vitest";
import { PIXEL_NATIVE_SUITE_ENTRIES } from "../src/commands/pixel-native-suite.ts";
import { runOverlayLab } from "../src/commands/alpha-next-overlay-lab.ts";

const flags = { serial: "emulator-5630", avd: "alpha_disposable_36", dryRun: false };
const core = "ai.alphacompute.alphaphone";
const settings = "ai.alphacompute.os.settings";
const assistant = "ai.alphacompute.native.assistant";
const clock = "com.android.deskclock";
const notes = "ai.alphacompute.native.notes";
const sheet = "AskAlphaOverlaySheet";

test("a preview or non-emulator target never sends an ADB command", async () => {
  const adb = vi.fn(() => "");
  expect((await runOverlayLab({ ...flags, dryRun: true }, adb)).ok).toBe(true);
  for (const serial of ["", "usb-pixel", "emulator-5630;id", "127.0.0.1:5555"]) {
    expect((await runOverlayLab({ ...flags, serial }, adb)).ok).toBe(false);
  }
  expect((await runOverlayLab({ ...flags, avd: "" }, adb)).ok).toBe(false);
  expect(adb).not.toHaveBeenCalled();
});

test("a different AVD or missing assistant role blocks input and emits no raw device data", async () => {
  for (const name of [flags.avd, "other_private_avd"]) {
    const adb = vi.fn((...args: string[]) => {
      if (args[2] === "ro.boot.qemu.avd_name") return name;
      if (args[1] === "getprop") return "1";
      if (args[1] === "am") return "0";
      return "private_other_assistant";
    });
    const result = await runOverlayLab(flags, adb);
    expect(result.ok).toBe(false);
    expect(JSON.stringify(result)).not.toContain("private");
    expect(adb.mock.calls.some(args => args[1] === "input" || args[2] === "start")).toBe(false);
  }
});

test("a remote ADB server must supply the AVD name without consulting the local emulator console", async () => {
  vi.stubEnv("ADB_SERVER_SOCKET", "tcp:localhost:5631");
  try {
    for (const name of ["", "another_avd"]) {
      const adb = vi.fn((...args: string[]) => args[2] === "ro.boot.qemu.avd_name" ? name : "1");
      expect((await runOverlayLab(flags, adb)).ok).toBe(false);
      expect(adb.mock.calls.every(args => args[0] === "shell" && args[1] === "getprop")).toBe(true);
    }
  } finally {
    vi.unstubAllEnvs();
  }
});

async function exercise(fixture: ReturnType<typeof lab>, target?: string) {
  vi.useFakeTimers();
  try {
    const running = runOverlayLab({ ...flags, target }, fixture.adb);
    await vi.runAllTimersAsync();
    return await running;
  } finally {
    vi.useRealTimers();
  }
}

function lab(original: boolean, resident: boolean, brokenConsent = false, backPresses = 1, recorder = "live") {
  let backs = 0;
  let consent = original;
  let host = clock;
  let expanded = false;
  let tray = false;
  let attachment = false;
  let listening = false;
  let recordingChecks = 0;
  const actions: string[] = [];
  const bounds = (x: number) => "[" + String(x - 5) + ",10][" + String(x + 5) + ",20]";
  const adb = (...args: string[]) => {
    const command = args.join(" ");
    if (command === "shell getprop ro.boot.qemu.avd_name") return flags.avd;
    if (command === "shell getprop ro.kernel.qemu") return "1";
    if (command === "shell am get-current-user") return "0";
    if (command.startsWith("shell cmd role")) return core;
    if (command.startsWith("shell cmd package query-activities")) {
      return [...PIXEL_NATIVE_SUITE_ENTRIES.map(app => app.applicationId), clock, "com.android.gallery3d", "com.android.calendar"]
        .map(pkg => "  " + pkg + "/.Activity").join("\n");
    }
    if (command.startsWith("shell am start")) {
      if (!args.includes("-n") || args.includes("-p")) throw new Error("Requires an explicit component");
      host = args[args.indexOf("-n") + 1].split("/")[0];
      return "Status: ok";
    }
    if (command === "shell dumpsys window displays") return "mCurrentFocus=Window{42 u0 " + (expanded ? sheet : host + "/.Activity") + "}";
    if (command.startsWith("shell dumpsys package")) return "android.permission.RECORD_AUDIO: granted=true";
    if (command.startsWith("shell dumpsys activity service")) {
      if (recorder === "ended" && host === notes && listening && recordingChecks++ > 0) listening = false;
      return [
        "mode=" + (expanded ? "SHEET" : "PILL"), "sheet=" + (expanded ? bounds(12) : "none"),
        "composerBusy=" + String(attachment || listening), "voiceListening=" + String(listening), "voiceSpeaking=false",
        "recorderStarted=" + String(listening && recorder !== "missing"),
        "recorderReleased=" + String(!listening && recorder !== "stuck"),
        "handoffConfirmed=" + String(listening && recorder !== "unverified"),
        "seeScreen=" + String(consent), "screenReady=" + String(consent || brokenConsent), "screenCurrent=" + String(consent),
        "screenOwned=" + String(host === notes), "accessibility=true", "residentServing=" + String(resident),
        "turnInFlight=false", "attach=" + bounds(20), "capture=" + (tray ? bounds(30) : "none"),
        "captureEnabled=" + String(consent), "attachments=" + (attachment ? "1" : "0"), "remove=" + bounds(40),
        "stop=" + bounds(60),
      ].join(" ");
    }
    if (command.startsWith("shell f=$(mktemp ") && command.includes("uiautomator dump")) {
      if (host === assistant) return '<node package="' + assistant + '" content-desc="Talk" enabled="true" clickable="true" bounds="' + bounds(50) + '"/>';
      return '<node package="' + settings + '" checked="' + String(consent) + '" checkable="true" enabled="true" clickable="true" bounds="' +
        bounds(10) + '"><node text="See screen" enabled="true" package="' + settings + '" bounds="' + bounds(10) + '"/></node>';
    }
    if (args[1] !== "input") throw new Error("Unexpected command");
    actions.push(args[3]);
    switch (args[3]) {
      case "KEYCODE_ASSIST": expanded = true; backs = 0; break;
      case "KEYCODE_BACK":
        if (!expanded) throw new Error("Back reached the underlying app");
        expanded = ++backs < (consent ? 1 : backPresses);
        break;
      case "10": consent = !consent; break;
      case "20": tray = !tray; break;
      case "30": attachment = true; tray = false; break;
      case "40": attachment = false; break;
      case "50": listening = true; break;
      case "60": listening = false; break;
      default: throw new Error("Unexpected input");
    }
    return "";
  };
  return { adb, actions, restored: () => original === consent && !attachment && !listening && !expanded };
}

test("the lab restores both initial consent states after explicit capture, activity switches and voice Stop", async () => {
  for (const initial of [true, false]) {
    const fixture = lab(initial, true);
    const result = await exercise(fixture);
    expect(result.ok, JSON.stringify(result)).toBe(true);
    expect(fixture.actions.filter(action => action === "KEYCODE_ASSIST")).toHaveLength(7);
    expect(fixture.actions.filter(action => action === "30")).toHaveLength(1);
    expect(fixture.actions.slice(-2)).toEqual(["50", "60"]);
    expect(fixture.restored()).toBe(true);
  }
});

test("Back dismisses the keyboard, full-height sheet and detent without sending Back into the underlying app", async () => {
  const fixture = lab(true, true, false, 3);
  const result = await exercise(fixture);
  expect(result.ok, JSON.stringify(result)).toBe(true);
  expect(fixture.actions.filter(action => action === "KEYCODE_BACK")).toHaveLength(9);
  expect(fixture.restored()).toBe(true);
});

test("a failed screen assertion survives a separate failure to clean up the sheet", async () => {
  const fixture = lab(true, true, true, 4);
  const result = await exercise(fixture);
  expect(result.ok).toBe(false);
  const { stages } = result.data as { stages: unknown[] };
  expect(stages).toContainEqual(expect.objectContaining({
    stage: "screen-denied", status: "failed", detail: "Screen retained after consent was disabled",
  }));
  expect(stages).toContainEqual(expect.objectContaining({
    stage: "restore-consent", status: "failed", detail: "Assistant sheet stayed open after Back",
  }));
  expect(fixture.actions).not.toContain("50");
});

test("all hosts cover every native launcher plus three Android activities with repeat opens", async () => {
  const fixture = lab(true, true);
  const result = await exercise(fixture, "all");
  expect(result.ok, JSON.stringify(result)).toBe(true);
  const { hosts, entries } = result.data as { hosts: string[]; entries: Array<{ restored: number }> };
  expect(hosts).toHaveLength(23);
  expect(hosts).toContain("com.android.gallery3d");
  expect(hosts).toContain("com.android.calendar");
  expect(hosts).toContain("ai.alphacompute.native.signal");
  expect(hosts).not.toContain("ai.alphacompute.os.overlay");
  expect(entries.map(entry => entry.restored)).toEqual([2, 2, ...Array<number>(21).fill(1)]);
  expect(fixture.restored()).toBe(true);
});

test("consent violations restore the original preference and cannot continue to voice", async () => {
  const fixture = lab(true, true, true, 3);
  const result = await exercise(fixture);
  expect(result.ok).toBe(false);
  const { stages } = result.data as { stages: unknown[] };
  expect(stages).toContainEqual(expect.objectContaining({ stage: "screen-denied", status: "failed" }));
  expect(stages).toContainEqual(expect.objectContaining({ stage: "restore-consent", status: "passed" }));
  expect(fixture.actions).not.toContain("50");
  expect(fixture.restored()).toBe(true);
});

test("a listening indicator cannot substitute for microphone acquisition or confirmed release", async () => {
  for (const recorder of ["missing", "stuck"]) {
    const fixture = lab(false, true, false, 1, recorder);
    const result = await exercise(fixture);
    expect(result.ok).toBe(false);
    const { stages } = result.data as { stages: unknown[] };
    expect(stages).toContainEqual(expect.objectContaining({
      stage: "voice-cross-app", status: "failed",
      detail: recorder === "missing" ? "Core did not confirm microphone acquisition" : "Stop did not release microphone",
    }));
    expect(fixture.actions.slice(-2)).toEqual(["50", "60"]);
  }
});

test("a fresh Core recorder cannot substitute for a missing final recognition callback", async () => {
  const fixture = lab(false, true, false, 1, "unverified");
  const result = await exercise(fixture);
  expect(result.ok).toBe(false);
  const { stages } = result.data as { stages: unknown[] };
  expect(stages).toContainEqual(expect.objectContaining({
    stage: "voice-cross-app", status: "failed", detail: "The previous recognizer did not confirm the handoff",
  }));
  expect(fixture.actions.slice(-2)).toEqual(["50", "60"]);
  expect(fixture.restored()).toBe(true);
});

test("a spontaneous end between the second activity switch and Stop fails the deliberate Stop check", async () => {
  const fixture = lab(false, true, false, 1, "ended");
  const result = await exercise(fixture);
  expect(result.ok).toBe(false);
  const { stages } = result.data as { stages: unknown[] };
  expect(stages).toContainEqual(expect.objectContaining({
    stage: "voice-cross-app", status: "failed", detail: "Microphone ended before Stop",
  }));
  expect(fixture.actions).not.toContain("60");
});

test("an unconfigured resident blocks microphone input and prevents a false acceptance report", async () => {
  const fixture = lab(false, false);
  const result = await exercise(fixture);
  expect(result.ok).toBe(false);
  const { stages } = result.data as { stages: unknown[] };
  expect(stages).toContainEqual(expect.objectContaining({ stage: "voice-cross-app", status: "blocked" }));
  expect(fixture.actions).not.toContain("50");
  expect(fixture.restored()).toBe(true);
});

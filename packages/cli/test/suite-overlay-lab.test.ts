// spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
// spec/app/voice/index.md, "Story: Go where the conversation takes me"
import { expect, test, vi } from "vitest";
import { PIXEL_NATIVE_SUITE_ENTRIES } from "../src/commands/pixel-native-suite.ts";
import { focusedKeyboard, isSerial } from "../src/commands/qa/device-adb.ts";
import { hostResult, initialBlocker, liveDraft, liveJourneys, liveSend, liveWindow, lockedOverlayResult, nativeHostAtRest, NATIVE_CRITERIA, NATIVE_DOCK_HOSTS, overlayState, parseLiveWindow, replyAfterPrompt, stableReply, transcriptFrame, voiceControl } from "../src/commands/qa/native.ts";
import { runOverlayLab } from "../src/commands/suite-overlay-lab.ts";

const flags = { serial: "emulator-5630", avd: "alpha_disposable_36", dryRun: false };
const core = "ai.alphacompute.alphaphone";
const settings = "ai.alphacompute.os.settings";
const assistant = "ai.alphacompute.native.assistant";
const clock = "com.android.deskclock";
const stock = { clock, gallery: "com.android.gallery3d", calendar: "com.android.calendar" };
const notes = "ai.alphacompute.native.notes";
const sheet = "AskAlphaOverlaySheet";

function packageDump(pkg: string, granted = true) {
  return [
    "Packages:",
    `  Package [${pkg}] (abc):`,
    "    requested permissions:",
    "      android.permission.RECORD_AUDIO",
    "      ai.alphacompute.permission.AGENT_IPC",
    "    install permissions:",
    ...(granted ? ["      ai.alphacompute.permission.AGENT_IPC: granted=true, flags=[ SYSTEM_FIXED ]"] : []),
    "    User 0: ceDataInode=42 deDataInode=43 installed=true hidden=false",
    "      runtime permissions:",
    "        android.permission.RECORD_AUDIO: granted=true, flags=[ USER_SENSITIVE_WHEN_GRANTED ]",
    "    User 10: installed=true",
    "      runtime permissions:",
    "        android.permission.RECORD_AUDIO: granted=false",
  ].join("\n");
}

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
  let choice = false;
  let attachment = false;
  let revision = 0;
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
      return [...PIXEL_NATIVE_SUITE_ENTRIES.map(app => app.applicationId), clock, stock.gallery, stock.calendar]
        .map(pkg => "  " + pkg + "/" + (PIXEL_NATIVE_SUITE_ENTRIES.find(app => app.applicationId === pkg)?.launcherActivity ?? ".Activity"))
        .concat("  ai.alphacompute.native.files/ai.alphacompute.nativeapp.files.drive.DriveActivity").join("\n");
    }
    if (command.startsWith("shell am start")) {
      if (!args.includes("-n") || args.includes("-p")) throw new Error("Requires an explicit component");
      const component = args[args.indexOf("-n") + 1];
      if (component.endsWith("DriveActivity")) throw new Error("Wrong Files launcher");
      host = component.split("/")[0];
      return "Status: ok";
    }
    if (command === "shell dumpsys window displays") return "mCurrentFocus=Window{42 u0 " + (expanded ? sheet : host + "/.Activity") + "}";
    if (command === "shell dumpsys activity activities") return "topResumedActivity=ActivityRecord{42 u0 " + host + "/.Activity t1}";
    if (command.startsWith("shell dumpsys package")) return packageDump(args[3]);
    if (command.startsWith("shell dumpsys activity service")) {
      if (recorder === "ended" && host === notes && listening && recordingChecks++ > 0) listening = false;
      return [
        "SERVICE " + core + "/.overlay.AlphaFloatingOverlayService a1 pid=314\n  interactionGeneration=0 servingEpoch=7 composerRevision=" + String(revision),
        "voicePaused=false controlActive=false voiceGeneration=" + (actions.includes("50") ? "1" : "0"),
        "mode=" + (expanded ? "SHEET" : "PILL"), "sheet=" + (expanded ? bounds(12) : "none"),
        "composerBusy=" + String(attachment || listening), "voiceListening=" + String(listening), "voiceSpeaking=false",
        "recorderStarted=" + String(listening && recorder !== "missing"),
        "recorderReleased=" + String(!listening && (recorder !== "stuck" || !actions.includes("50"))),
        "handoffConfirmed=" + String(listening && recorder !== "unverified"),
        "seeScreen=" + String(consent), "screenReady=" + String(consent || brokenConsent), "screenCurrent=" + String(consent),
        "screenOwned=" + String(host === notes), "accessibility=true", "residentServing=" + String(resident),
        "turnInFlight=false", "attach=" + bounds(20), "capture=" + (tray ? bounds(30) : "none"),
        "captureEnabled=" + String(consent), "attachments=" + (attachment ? "1" : "0"), "remove=" + bounds(40),
        "screenshotChoice=" + (choice ? bounds(35) : "none"),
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
      case "30":
        if (recorder === "choice") { choice = true; break; }
        attachment = true; tray = false; revision++; break;
      case "35":
        if (!choice) throw new Error("No screenshot choice");
        choice = false; attachment = true; tray = false; revision++; break;
      case "40": attachment = false; revision++; break;
      case "50": listening = true; break;
      case "60": listening = false; break;
      default: throw new Error("Unexpected input");
    }
    return "";
  };
  return { adb, actions, restored: () => original === consent && !attachment && !listening && !expanded };
}

async function rejectedRun(fixture: ReturnType<typeof lab>) {
  const result = await exercise(fixture);
  expect(result.ok).toBe(false);
  const { stages } = result.data as { stages: unknown[] };
  return stages;
}

async function rejectedScreen(fixture: ReturnType<typeof lab>) {
  const stages = await rejectedRun(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "restore-consent", status: "passed" }));
  expect(fixture.actions).not.toContain("50");
  expect(fixture.restored()).toBe(true);
  return stages;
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

test.each(["settled", "stuck", "reopened", "window", "moved", "toggled", "resident"])(
  "See screen waits for the same uncovered control before changing consent (%s)",
  async scenario => {
    const fixture = lab(true, true);
    const read = fixture.adb;
    let reads = 0;
    let checks = 0;
    let inspected = 0;
    fixture.adb = (...args) => {
      if (args.join(" ") === "shell input tap 10 15" && !inspected) inspected = reads;
      const reply = read(...args);
      if (fixture.actions.includes("10")) return reply;
      if (reply.includes('text="See screen"') && ++reads === 2) {
        if (scenario === "moved") return reply.replaceAll("[5,10][15,20]", "[15,10][25,20]");
        if (scenario === "toggled") return reply.replace('checked="true"', 'checked="false"');
      }
      if (reads > 0 && scenario === "resident" && checks >= 3) return reply.replace("servingEpoch=7", "servingEpoch=8");
      if (reads === 0 || !reply.includes("mCurrentFocus=") || !reply.includes(settings)) return reply;
      if (++checks <= 2 || scenario === "stuck" || (scenario === "reopened" && reads > 1)) {
        return reply + "\nDisplay: mDisplayId=0\nWindowInsetsStateController\n"
          + "InsetsSource id=1 type=ime frame=[0,1][100,100] visible=true\nControl map:";
      }
      return scenario === "window" ? reply.replace("Window{42", "Window{43") : reply;
    };
    const result = await exercise(fixture);
    expect(result.ok, JSON.stringify(result)).toBe(scenario === "settled");
    expect(inspected).toBe(scenario === "settled" ? 2 : 0);
    expect(fixture.actions.filter(action => action === "10")).toHaveLength(scenario === "settled" ? 2 : 0);
    if (scenario === "stuck" || scenario === "reopened") expect(JSON.stringify(result)).toContain("keyboard covers the See screen control");
    expect(fixture.restored()).toBe(true);
  },
);

test.each(["settled", "changed window", "changed draft"])(
  'the attachment control must clear the keyboard in the same sheet and draft with %s (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")',
  async scenario => {
    const fixture = lab(true, true);
    const read = fixture.adb;
    let waiting = false;
    let observations = 0;
    let clearSince = 0;
    let firstTap = 0;
    fixture.adb = (...args) => {
      if (args.join(" ") === "shell input tap 20 15" && !firstTap) firstTap = Date.now();
      const reply = read(...args);
      if (fixture.actions.includes("20")) return reply;
      if (reply.includes("mode=SHEET") && reply.includes("seeScreen=false")) {
        waiting = true;
        if (scenario === "changed draft" && observations > 0) return reply.replace("composerRevision=0", "composerRevision=1");
      }
      if (!waiting || !reply.includes("mCurrentFocus=") || !reply.includes(sheet)) return reply;
      if (++observations <= 2) return reply + "\nDisplay: mDisplayId=0\nWindowInsetsStateController\n"
        + "InsetsSource id=1 type=ime frame=[0,1][100,100] visible=true\nControl map:";
      clearSince ||= Date.now();
      return scenario === "changed window" ? reply.replace("Window{42", "Window{43") : reply;
    };
    const result = await exercise(fixture);
    expect(result.ok, JSON.stringify(result)).toBe(scenario === "settled");
    if (scenario === "settled") {
      expect(clearSince).toBeGreaterThan(0);
      expect(firstTap - clearSince).toBeGreaterThanOrEqual(650);
      expect(fixture.actions.filter(action => action === "20")).toHaveLength(5);
    } else {
      expect(firstTap).toBe(0);
    }
    expect(fixture.restored()).toBe(true);
  },
);

test("an intervening keyboard prevents an attachment tap from typing in the composer", async () => {
  const fixture = lab(true, true);
  const read = fixture.adb;
  fixture.adb = (...args) => {
    const dump = read(...args);
    if (!dump.includes("mCurrentFocus=") || !dump.includes(sheet)) return dump;
    return dump + "\nDisplay: mDisplayId=0\nWindowInsetsStateController\n"
      + "InsetsSource id=1 type=ime frame=[0,1][100,100] visible=true\nControl map:";
  };
  const result = await exercise(fixture);
  expect(result.ok).toBe(false);
  expect(JSON.stringify(result)).toContain("keyboard covers the attach control");
  expect(fixture.actions).not.toContain("20");
  expect(fixture.restored()).toBe(true);
});

test("Back dismisses the keyboard, full-height sheet and detent without sending Back into the underlying app", async () => {
  const fixture = lab(true, true, false, 3);
  const result = await exercise(fixture);
  expect(result.ok, JSON.stringify(result)).toBe(true);
  expect(fixture.actions.filter(action => action === "KEYCODE_BACK")).toHaveLength(9);
  expect(fixture.restored()).toBe(true);
});

test("a retired sheet can keep window focus briefly without another Back reaching the host", async () => {
  const fixture = lab(true, true);
  const read = fixture.adb;
  let lingering = 0;
  fixture.adb = (...args) => {
    const result = read(...args);
    if (args[3] === "KEYCODE_BACK") lingering = 3;
    if (args.join(" ") === "shell dumpsys window displays" && lingering > 0) {
      lingering--;
      return "mCurrentFocus=Window{42 u0 " + sheet + "}";
    }
    return result;
  };
  const result = await exercise(fixture);
  expect(result.ok, JSON.stringify(result)).toBe(true);
  expect(fixture.actions.filter(action => action === "KEYCODE_BACK")).toHaveLength(7);
  expect(fixture.restored()).toBe(true);
});

test("a failed screen assertion survives a separate failure to clean up the sheet", async () => {
  const fixture = lab(true, true, true, 4);
  const stages = await rejectedRun(fixture);
  expect(stages).toContainEqual(expect.objectContaining({
    stage: "screen-denied", status: "failed", detail: "Screen retained after consent was disabled",
  }));
  expect(stages).toContainEqual(expect.objectContaining({
    stage: "restore-consent", status: "failed", detail: "Assistant sheet stayed open after Back",
  }));
  expect(fixture.actions).not.toContain("50");
});

test.each([
  { title: "all hosts cover every native launcher plus three Android activities with repeat opens", ...stock },
  {
    title: "Google API emulators exercise the installed external apps and keep both Clock repetitions",
    clock: "com.google.android.deskclock",
    gallery: "com.google.android.apps.photos",
    calendar: "com.google.android.calendar",
  },
])("$title", async installed => {
  const fixture = lab(true, true);
  const read = fixture.adb;
  fixture.adb = (...args) => {
    const reply = read(...args);
    return args.join(" ").startsWith("shell cmd package query-activities")
      ? reply.replace(clock, installed.clock).replace(stock.calendar, installed.calendar).replace(stock.gallery, installed.gallery)
      : reply;
  };
  const result = await exercise(fixture, "all");
  expect(result.ok, JSON.stringify(result)).toBe(true);
  const { hosts, entries } = result.data as { hosts: string[]; entries: Array<{ restored: number }> };
  expect(hosts).toHaveLength(23);
  expect(hosts).toContain(installed.calendar);
  expect(hosts).toContain(installed.gallery);
  expect(hosts).toContain("ai.alphacompute.native.signal");
  expect(hosts).not.toContain("ai.alphacompute.os.overlay");
  expect(hosts[0]).toBe(installed.clock);
  expect(entries[0].restored).toBe(2);
  expect(entries.map(entry => entry.restored)).toEqual([2, 2, ...Array<number>(21).fill(1)]);
  expect(fixture.restored()).toBe(true);
});

test.each([
  ["launch", "com.google.android.gms/com.google.android.gms.auth.uiflows.minutemaid.MinuteMaidActivity"],
  ["wrapper", "com.google.android.gms/.auth.uiflows.addaccount.WrapperControlledActivity"],
  ["resumed", "com.google.android.gms/.auth.uiflows.addaccount.AccountIntroActivity"],
  ["before Assist", "com.google.android.gms/.auth.uiflows.addaccount.PreAddAccountActivity"],
  ["warm Calendar", ""],
])("Google Calendar reports live account setup and preserves the rapid check on %s", async (when, setup) => {
  const fixture = lab(true, true);
  const read = fixture.adb;
  const calendar = "com.google.android.calendar";
  let start = -1;
  let windows = 0;
  let launches = 0;
  fixture.adb = (...args) => {
    const command = args.join(" ");
    if (command.startsWith("shell am start")) {
      if (args.includes(calendar + "/.Activity")) start = fixture.actions.length;
      if (start >= 0) launches++;
    }
    const result = read(...args);
    if (command.startsWith("shell cmd package query-activities")) return result.replace(stock.calendar, calendar);
    if (!result.includes(calendar + "/.Activity")) return result;
    if (command === "shell dumpsys activity activities") {
      return result.replace(calendar + "/.Activity", when === "resumed" ? setup : calendar + "/.allinone.AllInOneCalendarActivity");
    }
    if (command !== "shell dumpsys window displays") return result;
    windows++;
    const current = when === "launch" || when === "wrapper" || (when === "before Assist" && windows === 2)
      ? setup : calendar + "/" + calendar + ".allinone.AllInOneCalendarActivity";
    return result.replace(calendar + "/.Activity", current)
      + "\nmLastFocus=Window{43 u0 com.google.android.gms/.auth.uiflows.addaccount.AccountIntroActivity}";
  };
  const result = await exercise(fixture, "all");
  expect(start).toBeGreaterThan(0);
  const { entries, stages } = result.data as { entries: { packageName: string }[]; stages: { stage: string; status: string }[] };
  if (!setup) {
    expect(result.ok, JSON.stringify(result)).toBe(true);
    expect(entries).toContainEqual(expect.objectContaining({ packageName: calendar, restored: 1 }));
    return;
  }
  expect(result.ok).toBe(false);
  expect(entries.at(-1)).toMatchObject({ packageName: calendar, restored: 0, openMs: [], failure: "Google Play Services account setup is active. No input was sent to it" });
  expect(stages.slice(1).map(step => step.status)).toEqual(["blocked", "blocked", "blocked", "blocked", "blocked"]);
  expect(launches).toBe(1);
  expect(fixture.actions.slice(start)).toEqual([]);
  expect(JSON.stringify(result)).not.toContain("auth.uiflows");
});

test("consent violations restore the original preference and cannot continue to voice", async () => {
  const fixture = lab(true, true, true, 3);
  const stages = await rejectedScreen(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "screen-denied", status: "failed" }));
});

test.each([
  { reason: "no serving resident", serving: false, epoch: "7" },
  { reason: "a zero serving epoch", serving: true, epoch: "0" },
  { reason: "a disconnected Core", serving: false, epoch: "0" },
])("an enabled Screen tile with $reason blocks before screenshot input", async ({ serving, epoch }) => {
  const fixture = lab(false, serving);
  const read = fixture.adb;
  fixture.adb = (...args) => read(...args).replace("servingEpoch=7", "servingEpoch=" + epoch);
  const stages = await rejectedScreen(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "screen-denied", status: "passed" }));
  expect(stages).toContainEqual(expect.objectContaining({
    stage: "screen-handoff", status: "blocked", detail: "A serving resident agent is required to attach a screenshot",
  }));
  expect(fixture.actions.filter(action => action === "20")).toHaveLength(5);
  expect(fixture.actions).not.toContain("30");
  expect(fixture.actions).not.toContain("35");
});

test("a Screen tap must attach directly without choosing an option or granting access", async () => {
  const fixture = lab(false, true, false, 1, "choice");
  const stages = await rejectedRun(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "screen-handoff", status: "failed" }));
  expect(fixture.actions.filter(action => action === "30")).toHaveLength(1);
  expect(fixture.actions).not.toContain("35");
  expect(fixture.actions).not.toContain("40");
});

test("one Screen tap stages one screenshot and removal is the next input", async () => {
  const fixture = lab(false, true);
  const result = await exercise(fixture);
  expect(result.ok, JSON.stringify(result)).toBe(true);
  const start = fixture.actions.indexOf("30");
  expect(fixture.actions.slice(start, start + 2)).toEqual(["30", "40"]);
  expect(fixture.actions).not.toContain("35");
  expect(fixture.restored()).toBe(true);
});

test.each([
  ["lost resident", "residentServing=true", "residentServing=false", "blocked"],
  ["lost tile", "capture=[25,10][35,20]", "capture=none", "failed"],
  ["another window", "Window{42", "Window{43", "failed"],
  ["changed draft", "composerRevision=0", "composerRevision=1", "failed"],
  ["lost source", "screenCurrent=true", "screenCurrent=false", "failed"],
  ["control lease", "controlActive=false", "controlActive=true", "failed"],
  ["other foreground", clock + "/.Activity", notes + "/.Activity", "failed"],
])("the single screenshot tap stops before input on %s", async (_scenario, before, after, status) => {
  const fixture = lab(false, true);
  const read = fixture.adb;
  let ready = false;
  let settled = false;
  fixture.adb = (...args) => {
    const result = read(...args);
    if (result.includes("capture=[") && result.includes("screenOwned=false") && result.includes("captureEnabled=true")) ready = true;
    if (ready && result.includes("topResumedActivity=")) settled = true;
    return settled ? result.replace(before, after) : result;
  };
  const stages = status === "blocked" ? await rejectedScreen(fixture) : await rejectedRun(fixture);
  expect(settled).toBe(true);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "screen-handoff", status }));
  expect(fixture.actions).not.toContain("30");
  expect(fixture.actions).not.toContain("35");
  expect(fixture.actions).not.toContain("40");
});

test.each([
  ["same screenshot", "", ""],
  ["new owner", "servingEpoch=7", "servingEpoch=8"],
  ["new interaction", "interactionGeneration=0", "interactionGeneration=1"],
  ["new process", "pid=314", "pid=315"],
  ["replaced attachment", "composerRevision=1", "composerRevision=3"],
  ["added attachment", "attachments=1", "attachments=2"],
  ["another window", "Window{42", "Window{43"],
  ["different host", clock + "/.Activity", notes + "/.Activity"],
])("a lost Remove tap retries only the lab's own screenshot with %s (spec/app/assistant/context.md, \"Story: Let my agent see the screen in front and work its controls\")", async (scenario, before, after) => {
  const fixture = lab(false, true);
  const read = fixture.adb;
  let interrupted = false;
  fixture.adb = (...args) => {
    if (!interrupted && args.join(" ") === "shell input tap 40 15") {
      interrupted = true;
      throw new Error("Lost the first tap");
    }
    const result = read(...args);
    return interrupted && before ? result.replace(before, after) : result;
  };
  const stages = await rejectedRun(fixture);
  const safe = scenario === "same screenshot";
  expect(interrupted).toBe(true);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "screen-handoff", status: "failed" }));
  expect(stages).toContainEqual(expect.objectContaining({ stage: "restore-consent", status: safe ? "passed" : "failed" }));
  expect(fixture.restored()).toBe(safe);
  expect(fixture.actions.slice(fixture.actions.indexOf("30") + 1)).toEqual(safe ? ["40", "KEYCODE_BACK", "10"] : []);
});

test('observing another resident once ends the lab (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const fixture = lab(false, true);
  const read = fixture.adb;
  let switched = false;
  fixture.adb = (...args) => {
    const result = read(...args);
    if (!switched && result.includes("attachments=1")) {
      switched = true;
      return result.replace("servingEpoch=7", "servingEpoch=8");
    }
    return result;
  };
  const stages = await rejectedRun(fixture);
  expect(switched).toBe(true);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "restore-consent", status: "failed" }));
  expect(fixture.actions.at(-1)).toBe("30");
});

test('old debug builds block before changing consent (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const fixture = lab(false, true);
  const read = fixture.adb;
  fixture.adb = (...args) => read(...args).replace("composerRevision=0", "");
  const stages = await rejectedRun(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "preflight", status: "blocked" }));
  expect(fixture.actions).toEqual([]);
});

test.each([
  ["missing", "Core did not confirm microphone acquisition"],
  ["stuck", "Stop did not release microphone"],
  ["unverified", "The previous recognizer did not confirm the handoff"],
  ["ended", "Microphone ended before Stop"],
])("rejects incomplete cross-app voice evidence for %s", async (recorder, detail) => {
  const fixture = lab(false, true, false, 1, recorder);
  const stages = await rejectedRun(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "voice-cross-app", status: "failed", detail }));
  if (recorder === "ended") expect(fixture.actions).not.toContain("60");
  else expect(fixture.actions.slice(-2)).toEqual(["50", "60"]);
  if (recorder === "unverified") expect(fixture.restored()).toBe(true);
});

test.each([
  ["an unreadable package dump", "", "Cannot verify ai.alphacompute.permission.AGENT_IPC request for "],
  ["an undeclared permission", packageDump(assistant).replace("      ai.alphacompute.permission.AGENT_IPC\n", ""), "Cannot verify ai.alphacompute.permission.AGENT_IPC request for "],
  ["a grant only in a hidden copy", [
    packageDump(assistant, false),
    "        ai.alphacompute.permission.AGENT_IPC: granted=true",
    packageDump(assistant).replace("Packages:", "Hidden system packages:"),
  ].join("\n"), "Missing ai.alphacompute.permission.AGENT_IPC install grant for "],
])("voice is blocked before Talk when Assistant has %s", async (_, dump, reason) => {
  const fixture = lab(true, true);
  const read = fixture.adb;
  fixture.adb = (...args) => args.join(" ") === `shell dumpsys package ${assistant}` ? dump : read(...args);
  expect(await rejectedRun(fixture)).toContainEqual(expect.objectContaining({
    stage: "voice-cross-app", status: "blocked", detail: reason + assistant,
  }));
  expect(fixture.actions).not.toContain("50");
  expect(fixture.restored()).toBe(true);
});

const deniedAudio = packageDump(assistant).replace("RECORD_AUDIO: granted=true", "RECORD_AUDIO: granted=false");

test.each([
  ["no grant", deniedAudio],
  ["only a secondary user's grant", deniedAudio.replace(/RECORD_AUDIO: granted=false$/, "RECORD_AUDIO: granted=true")],
  ["only a hidden system grant", deniedAudio + "\n" + packageDump(assistant).replace("Packages:", "Hidden system packages:")],
  ["a stale grant after uninstall", packageDump(assistant).replace("installed=true", "installed=false")],
  ["a grant for a hidden app", packageDump(assistant).replace("hidden=false", "hidden=true")],
  ["an undeclared microphone", packageDump(assistant).replace("      android.permission.RECORD_AUDIO\n", "")],
  ["a grant outside runtime permissions", packageDump(assistant).replace("runtime permissions:", "other permissions:")],
])("voice is blocked before Talk with %s", async (_, dump) => {
  for (const pkg of [assistant, core]) {
    const fixture = lab(true, true);
    const read = fixture.adb;
    fixture.adb = (...args) => args.join(" ") === `shell dumpsys package ${pkg}` ? dump.replaceAll(assistant, pkg) : read(...args);
    expect(await rejectedRun(fixture)).toContainEqual(expect.objectContaining({
      stage: "voice-cross-app", status: "blocked", detail: "Microphone permission required for " + pkg,
    }));
    expect(fixture.actions).not.toContain("50");
    expect(fixture.restored()).toBe(true);
  }
});

test("a blocked screen stage precludes Talk even when cleanup succeeds", async () => {
  const fixture = lab(false, true);
  const read = fixture.adb;
  fixture.adb = (...args) => read(...args).replace("accessibility=true", "accessibility=false");
  const stages = await rejectedScreen(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "screen-handoff", status: "blocked" }));
});

test.each([
  ["busy composer", "composerBusy=false", "composerBusy=true"],
  ["paused voice", "voicePaused=false", "voicePaused=true"],
  ["missing capture generation", "voiceGeneration=0", ""],
])("a %s after Assistant opens blocks Talk", async (_, before, after) => {
  const fixture = lab(true, true);
  const read = fixture.adb;
  let opened = false;
  fixture.adb = (...args) => {
    const dump = read(...args);
    if (dump.includes('content-desc="Talk"')) opened = true;
    return opened ? dump.replace(before, after) : dump;
  };
  const stages = await rejectedRun(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "voice-cross-app", status: "blocked" }));
  expect(fixture.actions).not.toContain("50");
});

test("a lost Talk acknowledgement still releases the lab recorder", async () => {
  const fixture = lab(true, true);
  const read = fixture.adb;
  fixture.adb = (...args) => {
    const reply = read(...args);
    if (args.join(" ") === "shell input tap 50 15") throw new Error("Lost reply");
    return reply;
  };
  const stages = await rejectedRun(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "voice-cross-app", status: "failed" }));
  expect(fixture.actions.slice(-2)).toEqual(["50", "60"]);
  expect(fixture.restored()).toBe(true);
});

test.each([
  ["a replacement recorder", "voiceGeneration=1", "voiceGeneration=2"],
  ["an unavailable process", "pid=314", ""],
  ["an unidentified session", "voiceGeneration=1", ""],
])("no Stop is sent after seeing %s even if the old reading returns", async (_, before, after) => {
  const fixture = lab(true, true);
  const read = fixture.adb;
  let changed = false;
  fixture.adb = (...args) => {
    const reply = read(...args);
    if (changed || !reply.includes("voiceGeneration=1")) return reply;
    changed = true;
    return reply.replace(before, after);
  };
  const stages = await rejectedRun(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "voice-cross-app", status: "failed" }));
  expect(fixture.actions.at(-1)).toBe("50");
});

test("an unconfigured resident blocks microphone input and prevents a false acceptance report", async () => {
  const fixture = lab(false, true);
  const read = fixture.adb;
  fixture.adb = (...args) => {
    const result = read(...args);
    return fixture.actions.includes("40") ? result.replace("residentServing=true", "residentServing=false") : result;
  };
  const stages = await rejectedRun(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "screen-handoff", status: "passed" }));
  expect(stages).toContainEqual(expect.objectContaining({ stage: "voice-cross-app", status: "blocked" }));
  expect(fixture.actions).not.toContain("50");
  expect(fixture.restored()).toBe(true);
});

function liveNode(text: string, attrs = "", kind = "TextView") {
  return `<node class="android.widget.${kind}" bounds="[2,4][12,16]" text="${text.replaceAll('"', "&quot;")}" ${attrs}/>`;
}

function liveUi(pkg: string, nodes: string, review?: { title: string; detail: string }, dock?: Parameters<typeof parseLiveWindow>[3], keyboardTop?: number) {
  const xml = "<hierarchy>" + nodes.replaceAll("<node ", `<node package="${pkg}" `) + "</hierarchy>";
  const parsed = parseLiveWindow(xml, pkg, review, dock, keyboardTop);
  if (!parsed) throw new Error("Expected a usable window");
  return parsed;
}

function liveStep(id: string, index = -1, ui?: ReturnType<typeof liveUi>) {
  const step = liveJourneys.find((entry) => entry.id === "live-" + id)?.steps.at(index);
  if (!step) throw new Error("Missing live step");
  if (typeof step !== "function") return step;
  if (!ui) throw new Error("Missing current app window");
  return step(ui);
}

const liveField = (label: string, text = "") => liveNode(text, `content-desc="${label}" enabled="true"`, "EditText");
const fieldCaption = (name: string) => `<node class="android.view.View" bounds="[2,4][12,16]" text="" content-desc="${name}" enabled="true" clickable="false"/>`;
const nestedField = (content: string, value = "") => liveField("", value).replace("/>", ">" + content + "</node>");
const liveAnswer = (messages: string) => liveUi(core, liveNode("Ask Alpha sheet") + liveNode("Talk")
  + liveNode("Ask Alpha messages") + messages + liveNode("Add attachment") + liveField("Message Alpha")
  + liveNode("", `content-desc="Minimize chat" enabled="true" clickable="true" resource-id="${core}:id/alpha_overlay_minimize"`, "ImageButton"));
const idleSheet = overlayState("mode=SHEET turnInFlight=false");

test('dock coverage reports every launchable host and never passes a partial install (spec/app/assistant/dock.md, "Story: Keep the app\'s screen while Ask Alpha rests")', () => {
  const surface = "ai.alphacompute.native.assistant";
  const entries = PIXEL_NATIVE_SUITE_ENTRIES.filter(app => app.launcherActivity).map(app => app.applicationId);
  expect([...NATIVE_DOCK_HOSTS, surface, "ai.alphacompute.native.camera"].sort()).toEqual(entries.sort());
  expect(new Set(NATIVE_DOCK_HOSTS).size).toEqual(NATIVE_DOCK_HOSTS.length);
  expect(NATIVE_DOCK_HOSTS).toContain("ai.alphacompute.native.contacts");
  expect(NATIVE_DOCK_HOSTS).toContain(settings);
  const camera = "ai.alphacompute.native.camera";
  const preview = windowBlock(camera + "/.CameraActivity");
  const hidden = windowBlock("AskAlphaOverlay", "isOnScreen=false isVisible=false");
  const noFrame = "isOnScreen=true isVisible=true mViewVisibility=0x0";
  expect(nativeHostAtRest(preview + hidden, camera)).toBe(true);
  expect(nativeHostAtRest(preview + hidden + windowBlock("AskAlphaOverlay", noFrame), camera)).toBe(false);
  expect(nativeHostAtRest(preview, surface)).toBe(false);
  const resting = windowBlock(settings + "/.AlphaSettingsHubActivity") + hidden + windowBlock("AskAlphaOverlay");
  expect(nativeHostAtRest(resting, settings)).toBe(true);
  expect(nativeHostAtRest(resting + windowBlock(sheet, noFrame), settings)).toBe(false);
  expect(hostResult("ok", [], []).verdict).toBe("pass");
  expect(hostResult("ok", ["missing"], []).verdict).toBe("needs-setup");
  const failed = hostResult("ok", ["missing"], ["lost focus"]);
  expect(failed.verdict).toBe("fail");
  expect(failed.evidence).toMatch(/lost focus.*missing/);
});

test('voice requires a current recorder and a visible stop control (spec/app/voice/index.md, "Story: Go where the conversation takes me")', () => {
  const host = { left: 10, top: 20, right: 200, bottom: 100 };
  const active = overlayState("mode=VOICE_ACTIVE voiceListening=true recorderStarted=true recorderReleased=false stop=[22,33][42,53]");
  if (!active) throw new Error("missing voice state");
  expect(active.recording).toBe(true);
  expect(active.released).toBe(false);
  expect(voiceControl(active, host, "stop")).toEqual({ x: 32, y: 43 });
  expect(voiceControl(active, { ...host, top: 45 }, "stop")).toBeUndefined();
  expect(voiceControl(active, host, "talk")).toBeUndefined();
  expect(overlayState("mode=PILL voiceListening=true recorderReleased=false")?.recording).toBe(false);
  expect(overlayState("mode=PILL voiceListening=false")?.released).toBe(false);
  expect(overlayState("mode=PILL voiceListening=false voiceSpeaking=false recorderStarted=false recorderReleased=true")?.released).toBe(true);
});

test('screen replies exclude old messages and unreadable prompts (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
  const state = overlayState("mode=SHEET sheet=[0,729][1080,2993] composer=[163,1369][896,1454]");
  if (!state) throw new Error("missing sheet");
  expect(transcriptFrame(state)).toEqual({ left: 0, top: 729, right: 1080, bottom: 1369 });
  for (const dump of ["", "composer=[163,729][896,800]", "composer=[0,2600][1090,2700]", "composer=[0,3000][990,3085]"]) {
    const unstable = overlayState("mode=SHEET sheet=[0,729][1080,2993] " + dump);
    if (!unstable) throw new Error("missing sheet");
    expect(transcriptFrame(unstable)).toBeUndefined();
  }
  const prompt = "What is on my screen?";
  expect(replyAfterPrompt("Files\nMessage Alpha", prompt)).toBe("");
  expect(replyAfterPrompt([prompt, "Files", prompt, "Clock", "Message Alpha"].join("\n"), prompt)).toBe("Clock");
});

const visible = "isOnScreen=true isVisible=true mViewVisibility=0x0 frame=[70,1100][820,1260]";
const windowBlock = (title: string, state = visible) => "\n  Window #1 Window{a1 u0 " + title + "}:\n    " + state + "\n";

async function nativeRun(id: string, answer: (command: string) => string) {
  const journey = NATIVE_CRITERIA.find(entry => entry.id === id);
  const { serial } = flags;
  if (!journey || !isSerial(serial)) throw new Error("Missing criterion or serial");
  const shell = (command: string) => Promise.resolve().then(() => answer(command));
  const unsupported = () => Promise.reject(new Error("Unexpected device input"));
  const adb = { serial, shell, capture: async () => {}, host: unsupported, root: unsupported };
  vi.useFakeTimers();
  try {
    const [result] = await Promise.all([
      journey.run({ adb, outDir: ".", replyMs: 300, density: 1, height: 1400 }),
      vi.runAllTimersAsync(),
    ]);
    return result;
  } finally {
    vi.useRealTimers();
  }
}

// spec/app/assistant/dock.md, "Story: Keep the app's screen while Ask Alpha rests"
test("cold launch failures keep their cause separate from the keyboard verdict", async () => {
  const prefix = "ai.alphacompute.native.";
  const checks: string[] = [];
  const starts: string[] = [];
  let app = "";
  const result = await nativeRun("keyboard-closed-on-launch", command => {
    if (command.startsWith("pm list packages ")) return "package:" + command.split(" ").at(-1);
    if (command.startsWith("am force-stop ")) { app = command.split(" ").at(-1) ?? ""; return ""; }
    if (command.startsWith("am start -W ")) {
      starts.push(app);
      if (app === prefix + "camera") return "Status: timeout\nWaitTime: 10010\nComplete";
      if (app === prefix + "reminders") return "Error: private details";
      if (app === prefix + "messages") throw new Error("private shell output");
      return "Status: ok";
    }
    if (command.includes("mCurrentFocus")) return "mCurrentFocus=Window{aa u0 " +
      (app === prefix + "files" ? "private.other" : app) + "/.Activity}";
    if (command.includes("mInputShown")) {
      checks.push(app);
      return "mInputShown=" + String(app === prefix + "calendar");
    }
    if (command === "input tap 40 4" || command === "input keyevent KEYCODE_HOME" || command === "dumpsys window windows") return "";
    throw new Error("Unexpected command " + command);
  });
  expect(result.verdict).toBe("fail");
  expect(result.evidence).toContain("camera launch timed out in Android after 10010 ms");
  expect(result.evidence).toContain("reminders launch rejected by Android");
  expect(result.evidence).toContain("messages launch command failed");
  expect(result.evidence).toContain("files did not gain focus");
  expect(result.evidence).toContain("keyboard opened with " + prefix + "calendar");
  expect(result.evidence).not.toContain("private");
  expect(starts).toEqual(PIXEL_NATIVE_SUITE_ENTRIES.filter(entry => entry.launcherActivity).map(entry => entry.applicationId));
  const failed = ["camera", "reminders", "messages", "files"].map(name => prefix + name);
  expect(checks).toEqual(starts.filter(pkg => !failed.includes(pkg)));
});

test("a failed Calendar launch is a setup issue only when the package is absent", async () => {
  const calendar = "ai.alphacompute.native.calendar";
  for (const present of [true, false]) {
    const result = await nativeRun("calendar-dock-and-back", command => {
      if (command === "input tap 40 4") return "";
      if (command.startsWith("am start -W ")) return present ? "Status: timeout" : "Error: missing package";
      if (command === "pm list packages " + calendar) return present ? "package:" + calendar : "";
      throw new Error("Unexpected command " + command);
    });
    expect(result.verdict).toBe(present ? "fail" : "needs-setup");
    expect(result.evidence).toContain(present ? "launch timed out" : "not installed");
  }
});

test("a Files provider without a launcher opens its own picker and a wrong foreground still fails", async () => {
  const google = "com.google.android.documentsui";
  for (const replacement of [false, true]) {
    const launched: string[] = [];
    let foreground = "";
    const result = await nativeRun("floats-other-apps", command => {
      if (command.startsWith("pm list packages ")) return "package:" + command.split(" ").at(-1);
      if (command.startsWith("cmd package resolve-activity ")) {
        const pkg = command.split(" ").at(-1);
        if (pkg === google) return command.includes("OPEN_DOCUMENT") ? google + "/.picker.PickActivity" : "No activity found";
        if (pkg === "org.mozilla.firefox") return pkg + "/.Browser";
        throw new Error("No provider");
      }
      if (command.startsWith("am start -W ")) {
        launched.push(command);
        foreground = command.includes(google) && !replacement ? google : "org.mozilla.firefox";
        return "Status: ok";
      }
      if (command === "input tap 40 4" || command === "input keyevent KEYCODE_HOME") return "";
      if (command.includes("mCurrentFocus")) return "mCurrentFocus=Window{42 u0 " + foreground + "/.Activity}";
      if (command === "dumpsys window windows") return windowBlock("AskAlphaOverlay");
      throw new Error("Unexpected command " + command);
    });
    expect(launched).toHaveLength(2);
    expect(launched[1]).toContain("android.intent.action.OPEN_DOCUMENT");
    expect(launched[1]).toContain(google + "/.picker.PickActivity");
    expect(result.evidence).toContain("org.mozilla.firefox");
    expect(result.evidence).toContain(google + " (file picker)");
    expect(result.verdict).toBe(replacement ? "fail" : "pass");
  }
});

// spec/app/assistant/dock.md, "Story: Keep the app's screen while Ask Alpha rests"
async function externalPolicyCase(change = "") {
  const files = "com.google.android.documentsui";
  const launcher = "com.android.launcher";
  let foreground = files;
  return nativeRun("floats-other-apps", command => {
    const home = foreground === launcher;
    const activity = foreground + "/com.android.Activity";
    const focus = "mCurrentFocus=Window{bc u0 " + activity + "}";
    const id = home && change === "replaced" ? "dd" : "aa";
    const window = "  Window #7 Window{" + id + " u0 AskAlphaOverlay}:\n";
    const hidden = "isVisible=false isOnScreen=false";
    if (command.startsWith("pm list packages -U ")) return "package:" + core + " uid:" + (change === "uid" ? "10009" : "10237");
    if (command.startsWith("pm list packages ")) {
      const pkg = command.split(" ").at(-1);
      return pkg === files || (change === "other failure" && pkg === "org.mozilla.firefox") ? "package:" + pkg : "";
    }
    if (command.startsWith("cmd package resolve-activity ")) return command.split(" ").at(-1) + "/com.android.Activity";
    if (command.startsWith("am start -W ")) return command.includes(files) ? "Status: ok" : "Error";
    if (command === "input keyevent KEYCODE_HOME") { foreground = launcher; return ""; }
    if (command === "input tap 40 4") return "";
    if (command.includes("mCurrentFocus")) return focus;
    if (command.startsWith("settings --user current get secure ")) return change === "accessibility" ? "null\n1" : "null\n0";
    if (command.startsWith("dumpsys activity service ")) return change === "service" ? "" : "mode=PILL windowType=2038 sheet=none";
    if (command === "dumpsys window windows") return window + (home && change !== "no recovery" ? visible : hidden);
    if (command !== "dumpsys window") throw new Error("Unexpected command " + command);
    const surface = "mDisplayId=0 mHasSurface=true mWindowRemovalAllowed=false ";
    const shown = "isReadyForDisplay()=true Surface: shown=true isVisible=true isOnScreen=true";
    const dump = [
      focus, "mFocusedApp=ActivityRecord{ee u0 " + activity + " t29}",
      "isKeyguardShowing=false mTopFocusedDisplayId=0",
      home ? "* Task{fe #29 type=home U=0 visible=true visibleRequested=true}" : "",
      window + "  mOwnerUid=10237 package=" + core + " appop=SYSTEM_ALERT_WINDOW ty=APPLICATION_OVERLAY",
      surface + (home ? shown : "isReadyForDisplay()=false Surface: shown=false " + hidden),
      home ? "" : "mPolicyVisibility=false mLegacyPolicyVisibilityAfterAnim=false mAppOpVisibility=true parentHidden=false "
        + "mPermanentlyHidden=false mHiddenWhileSuspended=false mForceHideNonSystemOverlayWindow=true",
      "  Window #9 Window{bc u0 " + activity + "}:",
      "    package=" + foreground + " taskId=29 ty=BASE_APPLICATION",
      "      pfl=NO_MOVE_ANIMATION " + (home ? "" : "HIDE_NON_SYSTEM_OVERLAY_WINDOWS ") + "FIT_INSETS_CONTROLLED",
      surface + shown,
    ].join("\n");
    if (home) return change === "not Home" ? dump.replace("type=home", "type=standard") : dump;
    if (change === "mixed") return dump + windowBlock(sheet);
    if (change === "duplicate") return dump + windowBlock("AskAlphaOverlay", hidden);
    if (change === "conflict") return dump + "\nmCurrentFocus=null";
    if (change === "another host") return dump.replace("HIDE_NON_SYSTEM_OVERLAY_WINDOWS", "")
      + windowBlock("other/.Host", "pfl=HIDE_NON_SYSTEM_OVERLAY_WINDOWS\n" + shown);
    return change.includes("=") ? dump.replace(change, "") : dump;
  });
}

test("only explicit Android policy with the same Core dock back on Home needs setup", async () => {
  const result = await externalPolicyCase();
  expect(result.verdict).toBe("needs-setup");
  expect(result.screenshot).toContain("floats-com.google.android.documentsui");
  expect(result.evidence).toContain("HIDE_NON_SYSTEM_OVERLAY_WINDOWS");
  expect(result.evidence).toContain("same dock returned on Home");
});

test.each([
  "uid", "service", "accessibility", "replaced", "not Home", "no recovery", "mixed", "duplicate", "conflict",
  "another host", "other failure", "ty=APPLICATION_OVERLAY", "package=" + core, "mHasSurface=true", "shown=false",
  "isOnScreen=false", "isVisible=false", "isVisible=true", "mAppOpVisibility=true", "mPolicyVisibility=false",
  "mForceHideNonSystemOverlayWindow=true", "pfl=NO_MOVE_ANIMATION HIDE_NON_SYSTEM_OVERLAY_WINDOWS",
])("missing or contradictory overlay policy evidence fails for %s", async change => {
  expect((await externalPolicyCase(change)).verdict).toBe("fail");
});

test("the second Back requires both a live Core pill and a visible dock", async () => {
  for (const variant of ["restored", "no service", "no dock", "sheet still visible", "unmeasured sheet"]) {
    let detent = "";
    let closed = false;
    const result = await nativeRun("sheet-full-and-back", command => {
      if (command === "dumpsys window windows") {
        if (closed && variant === "no dock") return "";
        if (closed && variant === "unmeasured sheet") return windowBlock("AskAlphaOverlay") + windowBlock(sheet, "isOnScreen=true isVisible=true");
        if (detent || (closed && variant === "sheet still visible")) return windowBlock(sheet);
        return windowBlock("AskAlphaOverlay");
      }
      if (command.startsWith("dumpsys activity service")) {
        if (!detent) return closed && variant === "no service" ? "" : "mode=PILL sheet=none";
        return "mode=SHEET sheetDetent=" + detent + " composer=[40,800][600,900] expand=[10,20][40,50]";
      }
      if (command === "input keyevent KEYCODE_HOME") return "";
      if (command.startsWith("input swipe ")) detent = "HALF";
      else if (command === "input tap 25 35") detent = "FULL";
      else if (command === "input keyevent KEYCODE_BACK") {
        closed = detent === "HALF";
        detent = closed ? "" : "HALF";
      } else throw new Error("Unexpected command " + command);
      return "";
    });
    expect(result.verdict, result.evidence).toBe(variant === "restored" ? "pass" : "fail");
  }
});

test.each([
  ["offline Core", "", ""],
  ["new resident", "servingEpoch=0", "servingEpoch=1"],
  ["replacement process", "pid=17", "pid=18"],
  ["changed interaction", "interactionGeneration=5", "interactionGeneration=6"],
  ["another recording", "voiceGeneration=9", "voiceGeneration=10"],
  ["missing evidence", "voiceGeneration=9", ""],
])("cross-app recording checks its session before Stop with %s", async (_, before, after) => {
  const input: string[] = [];
  let active = false;
  let started = false;
  let host = "launcher";
  let replacement = false;
  const result = await nativeRun("voice-survives-app-switch", command => {
    if (command.startsWith("pm list packages ")) return command.includes("firefox") ? "" : "package:" + command.split(" ").at(-1);
    if (command.includes("mCurrentFocus")) return "mCurrentFocus=Window{42 u0 " + host + "/.Activity}";
    if (command === "dumpsys window windows") return windowBlock("AskAlphaOverlay");
    if (command.startsWith("dumpsys activity service")) {
      const dump = "pid=17 interactionGeneration=5 servingEpoch=0 voiceGeneration=" + (started ? "9" : "8")
        + " controlActive=false voicePaused=false turnInFlight=false attachments=0 voiceSpeaking=false "
        + (active ? "mode=VOICE_ACTIVE composerBusy=true voiceListening=true recorderStarted=true recorderReleased=false stop=[190,1120][210,1140]"
          : "mode=PILL composerBusy=false voiceListening=false recorderStarted=false recorderReleased=true talk=[90,1120][110,1140]");
      if (active && host === notes && before && !replacement) {
        replacement = true;
        return dump.replace(before, after);
      }
      return dump;
    }
    if (replacement) input.push(command);
    if (command === "input keyevent KEYCODE_HOME") host = "launcher";
    else if (command === "input tap 100 1130") active = started = true;
    else if (command === "input tap 200 1130") active = false;
    else if (command.startsWith("am start -W ")) host = command.split(" -n ")[1].split("/")[0];
    else if (command !== "input tap 40 4") throw new Error("Unexpected command " + command);
    return "";
  }).catch((error: unknown) => {
    if (!replacement || !(error instanceof Error) || !error.message.startsWith("Voice session changed or unavailable.")) throw error;
    return { verdict: "fail", evidence: error.message };
  });
  expect(started).toBe(true);
  expect(replacement).toBe(Boolean(before));
  expect(input).toEqual([]);
  expect(result.verdict, result.evidence).toBe(before ? "fail" : "pass");
  expect(active).toBe(Boolean(before));
});

test('the dock opens over Calendar and Back must restore its activity (spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone")', async () => {
  const activity = "ai.alphacompute.native.calendar/ai.alphacompute.nativeapp.calendar.CalendarActivity";
  for (const variant of ["restored", "fallback", "wrong host", "other sheet", "did not close", "sheet without frame",
    "wrong type", "sheet changed", "dock changed", "service changed", "ambiguous service"]) {
    let opened = false;
    let backed = false;
    const result = await nativeRun("calendar-dock-and-back", command => {
      if (command.startsWith("settings --user current get secure ")) {
        if (variant === "ambiguous service") return "null\n0\n1";
        if (variant === "fallback" || (backed && variant === "service changed")) return "null\n0";
        return core + "/ai.alphacompute.control.AlphaAccessibilityService\n1";
      }
      if (command === "input tap 40 4" || command.startsWith("am start -W ")) return "";
      if (command.startsWith("input swipe ")) opened = true;
      else if (command === "input keyevent KEYCODE_BACK" && opened) {
        backed = true;
        opened = variant === "did not close";
      } else if (command === "dumpsys window windows") {
        const remaining = backed && variant === "sheet without frame" ? windowBlock(sheet, "isOnScreen=true isVisible=true mViewVisibility=0x0") : "";
        return windowBlock(activity) + windowBlock(opened ? sheet : "AskAlphaOverlay") + remaining;
      } else if (command.includes("mCurrentFocus")) {
        const focus = variant === "other sheet" ? "ai.alphacompute.os.overlay/.SheetActivity" : sheet;
        return "mCurrentFocus=Window{42 u0 " + (opened ? focus : activity) + "}";
      } else if (command.includes("topResumedActivity=")) {
        return "topResumedActivity=ActivityRecord{42 u0 " + (opened && variant === "wrong host" ? notes : activity) + " t1}";
      } else if (command.startsWith("dumpsys activity service")) {
        const fallback = ["fallback", "wrong type", "ambiguous service"].includes(variant)
          || (opened && variant === "sheet changed") || (backed && variant === "dock changed");
        return (fallback ? "windowType=2038 " : "windowType=2032 ")
          + (opened ? "mode=SHEET sheet=[0,300][800,1200] composer=[30,600][620,670]" : "mode=PILL");
      } else throw new Error("Unexpected command " + command);
      return "";
    });
    expect(result.verdict, variant + ": " + result.evidence).toBe(variant === "restored" || variant === "fallback" ? "pass" : "fail");
  }
});

test('the lock screen must conceal both Core windows (spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone")', () => {
  const locked = "isKeyguardShowing=true" + windowBlock("NotificationShade");
  expect(lockedOverlayResult("isKeyguardShowing=true").verdict).toBe("fail");
  expect(lockedOverlayResult(windowBlock("NotificationShade")).verdict).toBe("needs-setup");
  expect(lockedOverlayResult(locked).verdict).toBe("pass");
  for (const title of [sheet, "AskAlphaOverlay"]) {
    const hidden = locked + windowBlock(title, "isOnScreen=false isVisible=false mViewVisibility=0x8");
    expect(lockedOverlayResult(hidden).verdict).toBe("pass");
    expect(lockedOverlayResult(hidden + windowBlock(title)).verdict).toBe("fail");
    expect(lockedOverlayResult(hidden + " isVisible=true").verdict).toBe("fail");
    expect(lockedOverlayResult(locked + windowBlock(title, "")).verdict).toBe("fail");
  }
});

test('live inspection stops before it can disconnect an accessibility service (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const pkg = "ai.alphacompute.native.clock";
  const dump = vi.fn(() => Promise.resolve(`<hierarchy><node package="${pkg}" text="World" bounds="[0,0][40,40]"/></hierarchy>`));
  let services = "null\r\n0\r\n";
  const adb = { shell: () => Promise.resolve(services), host: dump };
  expect((await liveWindow(adb, pkg))?.has("World")).toBe(true);
  for (const state of [`${core}/ai.alphacompute.control.AlphaAccessibilityService\n1\n`, "other/.Reader\n0\n", "null\n1\n", ""]) {
    services = state;
    await expect(liveWindow(adb, core)).rejects.toThrow(/accessibility services/);
    await expect(liveWindow(adb, pkg)).rejects.toThrow(/accessibility services/);
  }
  expect(dump).toHaveBeenCalledTimes(1);
  services = "\n0\n";
  expect((await liveWindow(adb, pkg))?.has("World")).toBe(true);
});

test('live drafts require the exact host controls and an inert Continue (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
  const messages = liveStep("messages-draft");
  const dialog = (choice: string, { recipient = "Alex", number = "", body = "" } = {}) => liveUi("ai.alphacompute.native.messages",
    liveNode("New conversation") + liveNode("Cancel") + choice + liveField("Recipient", recipient)
    + liveField("Phone number", number) + liveField("Message (optional)", body));
  const disabled = liveNode("Continue", 'enabled="false"', "Button");
  expect(messages.review).toBeUndefined();
  expect(messages.after(dialog(disabled))).toBe(true);
  const caption = liveNode("Continue", 'enabled="true" clickable="false"', "TextView");
  const container = (enabled: boolean, content: string) =>
    `<node class="android.view.View" bounds="[1,2][19,20]" clickable="true" enabled="${enabled}">${content}</node>`;
  const compose = container(false, caption + liveNode("", 'enabled="true" clickable="false"', "Button"));
  for (const index of [0, 1]) {
    const beforeFill = liveStep("messages-draft", index);
    expect(beforeFill.after(dialog(compose, { recipient: "" }))).toBe(true);
    for (const saved of [dialog(compose), dialog(compose, { recipient: "", number: "12345" }), dialog(compose, { recipient: "", body: "Private draft" })]) {
      expect(() => beforeFill.after(saved)).toThrow(/^(?!.*(?:Alex|12345|Private draft)).+$/s);
    }
  }
  expect(messages.after(dialog(compose))).toBe(true);
  const compact = (number: string, recipient: string, firstLabel = "Phone number") => liveUi("ai.alphacompute.native.messages",
    liveNode("New conversation") + liveNode("", 'content-desc="Cancel"') + compose
    + liveField(firstLabel, number) + liveField("Recipient", recipient) + liveField("Message (optional)"));
  const before = liveStep("messages-draft", 0);
  expect(before.after(compact("", ""))).toBe(true);
  const child = fieldCaption;
  const editor = nestedField;
  const newConversation = (recipient: string) => liveUi("ai.alphacompute.native.messages",
    liveNode("New conversation") + liveNode("Cancel") + compose + editor(child("Phone number"))
      + recipient + editor(child("Message (optional)")));
  const name = child("Recipient");
  expect(before.after(newConversation(editor(name)))).toBe(true);
  expect(messages.after(newConversation(liveField("Recipient", "Alex")))).toBe(true);
  expect(messages.after(newConversation(editor(name, "Alex")))).toBe(false);
  for (const unrelated of [
    editor("") + name, editor(container(false, name)), editor(name + name), editor(name + child("Phone number")),
    editor(name.replace("[2,4][12,16]", "[3,4][11,16]")), editor(name.replace('clickable="false"', 'clickable="true"')),
    editor(name.replace('enabled="true"', 'enabled="false"')), editor(name.replace('enabled="true"', 'enabled="true" password="true"')),
    editor(liveNode("Recipient")), editor(liveNode("", 'content-desc="Recipient" clickable="false"')),
  ]) expect(before.after(newConversation(unrelated))).toBe(false);
  expect(() => before.after(compact("", "Saved"))).toThrow(/already contains text/);
  expect(messages.after(compact("", "Alex"))).toBe(true);
  expect(messages.after(compact("Alex", ""))).toBe(false);
  expect(messages.after(compact("", "Alex", "Recipient"))).toBe(false);
  expect(messages.after(compact("", "Alex", ""))).toBe(false);
  expect(messages.after(liveUi("ai.alphacompute.native.messages",
    liveNode("New conversation") + liveNode("Cancel") + compose + liveField("", "Alex") + liveField("") + liveField("")))).toBe(false);
  expect(messages.after(dialog(container(true, caption)))).toBe(false);
  expect(messages.after(dialog(container(false, "") + caption))).toBe(false);
  expect(messages.after(dialog(container(false, container(true, caption))))).toBe(false);
  expect(messages.after(dialog(compose + caption))).toBe(false);
  for (const choice of [liveNode("Start"), liveNode("Continue"), liveNode("Continue", 'enabled="true"', "Button"), disabled + disabled]) {
    expect(messages.after(dialog(choice))).toBe(false);
  }
  expect(messages.after(dialog(disabled, { number: "12345" }))).toBe(false);
  const phone = "ai.alphacompute.native.phone";
  const directory = liveNode("New contact") + liveNode("No contacts yet") + liveField("Search contacts &amp; places");
  const matches = liveNode("New contact") + liveNode("No matching contacts") + liveNode("Clear search");
  const searchContacts = liveStep("phone-contacts", 1);
  expect(searchContacts.after(liveUi(phone, matches + liveField("Search contacts &amp; places", "Orchid")))).toBe(true);
  expect(searchContacts.after(liveUi(phone, matches + liveField("Search contacts", "Orchid")))).toBe(false);
  expect(liveStep("phone-contacts", 3).after(liveUi(phone, directory))).toBe(true);
  expect(liveStep("phone-contacts", 0).after(liveUi(phone, directory + liveNode("Allow Contacts access to show device contacts")))).toBe(false);
  const contactHeader = liveNode("New contact") + liveNode("Cancel") + liveNode("Save", 'enabled="false"', "Button");
  const untouched = editor(child("Phone")) + editor(child("Label (optional)"));
  const filledName = contactHeader + liveField("Name", "Robin") + untouched;
  const openDraft = liveStep("phone-contacts", 4);
  expect(openDraft.after(liveUi(phone, contactHeader + editor(child("Name")) + untouched))).toBe(true);
  expect(openDraft.after(liveUi(phone, filledName))).toBe(false);
  const readDraft = liveStep("phone-contacts");
  expect(readDraft.after(liveUi(phone, filledName))).toBe(true);
  expect(readDraft.after(liveUi(phone, filledName.replace('enabled="false"', 'enabled="true"')))).toBe(false);
  expect(readDraft.after(liveUi(phone, contactHeader + liveField("Name") + liveField("Phone", "Robin") + liveField("Label (optional)")))).toBe(false);
  expect(readDraft.after(liveUi(phone, contactHeader + liveField("Name", "Robin") + liveField("Phone", "2") + liveField("Label (optional)")))).toBe(false);
  const listed = "New contact\nVisible controls include Name, Phone, Label (optional), Cancel.";
  expect(readDraft.reply.test(listed)).toBe(true);
  expect(readDraft.reply.test(listed + " Robin")).toBe(false);
  const calendar = "ai.alphacompute.native.calendar";
  const header = liveNode("December", 'content-desc="Open month picker"') + liveNode("New event");
  const partial = liveUi(calendar, header + liveNode("Some events may be missing."));
  expect(partial.has("Open month picker")).toBe(true);
  expect(initialBlocker("Calendar", partial)).toContain("incomplete");
  const day = liveJourneys.find((journey) => journey.id === "live-calendar-draft");
  const today = header + liveNode("12", 'content-desc="Saturday, December 12, 2026, today"');
  const warning = liveNode("Some events may be missing.");
  const emptyTimeline = liveUi(calendar, today + warning + liveNode("Retry") + warning);
  expect(day?.initial(emptyTimeline)).toBe(true);
  const selected = (date: string) => '<node bounds="[1,2][20,34]" clickable="true" checked="true">'
    + liveNode("", 'content-desc="' + date + '"') + "</node>";
  const picker = liveUi(calendar, liveNode("Close month picker") + liveNode("Schedule") + selected("Tuesday, December 1, 2026, today"));
  expect(liveUi("ai.alphacompute.native.clock", selected("Tuesday, December 1, 2026, today")).selectedDate).toBeUndefined();
  expect(liveStep("calendar-month", 0).after(picker)).toBe(true);
  const pick = liveStep("calendar-month", 1, picker);
  expect(pick.prompt).toBe("Press Choose day 2");
  const timeline = (date: string) => liveUi(calendar, header + liveNode("Today") + selected(date));
  expect(pick.after(timeline("Wednesday, December 2, 2026"))).toBe(true);
  expect(pick.after(timeline("Wednesday, December 2, 2026, has events"))).toBe(true);
  expect(pick.after(timeline("Wednesday, December 2, 2026, today, has events"))).toBe(false);
  expect(pick.after(timeline("Wednesday, December 2, 2026, Meeting"))).toBe(false);
  expect(pick.after(timeline("Tuesday, December 2, 2025, has events"))).toBe(false);
  expect(pick.after(timeline("Tuesday, December 1, 2026, today"))).toBe(false);
  expect(pick.after(timeline("Monday, November 2, 2026"))).toBe(false);
  expect(pick.after(picker)).toBe(false);
  const strip = liveUi(calendar, header + selected("Tuesday, December 1, 2026, today")
    + liveNode("", 'clickable="true" content-desc="Wednesday, December 2, 2026"'));
  const choose = liveStep("calendar-week", 0, strip);
  expect(choose.prompt).toBe("Press Choose date 2026-12-02");
  expect(choose.after(timeline("Wednesday, December 2, 2026"))).toBe(true);
  expect(choose.after(timeline("Thursday, December 3, 2026"))).toBe(false);
  expect(choose.after(timeline("Wednesday, December 2, 2026, has events"))).toBe(true);
  expect(choose.after(timeline("Wednesday, December 2, 2026, Meeting"))).toBe(false);
  const yearEnd = timeline("Thursday, December 31, 2026");
  const followingWeek = timeline("Thursday, January 7, 2027");
  const advance = liveStep("calendar-week", 1, yearEnd);
  expect(advance.prompt).toBe("Press Next week");
  expect(advance.after(followingWeek)).toBe(true);
  expect(advance.after(yearEnd)).toBe(false);
  expect(advance.after(timeline("Friday, January 8, 2027"))).toBe(false);
  const retreat = liveStep("calendar-week", 2, followingWeek);
  expect(retreat.prompt).toBe("Press Previous week");
  expect(retreat.after(yearEnd)).toBe(true);
  expect(retreat.after(followingWeek)).toBe(false);
  expect(retreat.after(picker)).toBe(false);
  const emptyDraft = [liveNode("Cancel"), liveNode("Save"), liveNode("Date"), liveField("Title"), liveField("Location"), liveField("Notes")].join("");
  const draftDate = liveStep("calendar-date", 1, liveUi(calendar, emptyDraft + selected("Tuesday, December 1, 2026, today")
    + liveNode("", 'clickable="true" content-desc="Wednesday, December 2, 2026"')));
  expect(draftDate.prompt).toBe("Press Choose date 2026-12-02");
  expect(draftDate.after(timeline("Wednesday, December 2, 2026"))).toBe(false);
  expect(draftDate.after(liveUi(calendar, emptyDraft + selected("Wednesday, December 2, 2026")))).toBe(true);
  expect(draftDate.after(liveUi(calendar, emptyDraft + selected("Thursday, December 3, 2026")))).toBe(false);
  const cameraButton = (label: string, enabled = true) => liveNode("",
    'content-desc="' + label + '" enabled="' + String(enabled) + '" clickable="true"', "Button");
  const shutter = cameraButton("Take photo");
  const video = '<node class="android.view.View" content-desc="Video" clickable="true" enabled="true" bounds="[4,4][64,42]">'
    + liveNode("Video", 'enabled="true" clickable="false"') + "</node>";
  const cameraView = (controls: string) => liveUi("ai.alphacompute.native.camera", controls);
  const photoScene = (setting: string, dual = true) => cameraView(shutter + video + (dual ? cameraButton("Switch to front camera") : "")
    + (setting === "Off" ? cameraButton("Timer: Off")
      : '<node class="android.widget.Button" content-desc="Timer: ' + setting + '" enabled="true" clickable="true" bounds="[1,2][80,34]">'
        + liveNode(setting, 'enabled="true" clickable="false"') + "</node>"));
  const timerCaption = (value: string) => '<node class="android.view.View" enabled="true" clickable="true" bounds="[1,2][80,34]">'
    + '<node class="android.view.View" content-desc="Timer: 3s" enabled="true" clickable="false" bounds="[2,4][78,32]"/>'
    + liveNode(value, 'enabled="true" clickable="false"') + liveNode("", 'enabled="true" clickable="false"', "Button") + "</node>";
  const status = liveNode("Timer: 3s", 'enabled="true" clickable="false"');
  const afterPress = (controls: string) => liveStep("camera-timer", 1).after(cameraView(shutter + video + controls));
  expect(afterPress(timerCaption("3s") + status)).toBe(true);
  expect(afterPress(timerCaption("3s"))).toBe(true);
  expect(afterPress(timerCaption("10s") + status)).toBe(false);
  expect(afterPress(status)).toBe(false);
  expect(afterPress(timerCaption("3s") + cameraButton("Timer: 3s"))).toBe(false);
  expect(liveStep("camera-timer", 1).after(photoScene("3s"))).toBe(true);
  expect(liveStep("camera-timer", 1).after(photoScene("Off"))).toBe(false);
  expect(liveStep("camera-timer", 3).after(photoScene("Off"))).toBe(true);
  const preview = liveJourneys.find((entry) => entry.id === "live-camera-preview");
  const timer = liveJourneys.find((entry) => entry.id === "live-camera-timer");
  expect(preview?.initial(photoScene("Off"))).toBe(true);
  expect(preview?.initial(photoScene("Off", false))).toBe(false);
  const lens = (buttons: string) => preview?.initial(cameraView(shutter + video + buttons));
  expect(lens(cameraButton("Switch to back camera"))).toBe(true);
  expect(lens(cameraButton("Switch to front camera", false))).toBe(false);
  expect(lens(cameraButton("Switch to back camera") + cameraButton("Switch to front camera"))).toBe(false);
  expect(lens(cameraButton("Switch camera"))).toBe(false);
  const lensReply = liveStep("camera-preview").reply;
  expect(lensReply.test("Camera photo mode\nVisible controls include Video, Switch to front camera.")).toBe(true);
  expect(lensReply.test("Camera photo mode\nVisible controls include Video, Switch camera.")).toBe(false);
  expect(liveStep("camera-preview").reply.test("Camera photo mode\nVisible controls include Video, Timer: Off.")).toBe(false);
  expect(liveStep("camera-preview").after(photoScene("Off", false))).toBe(false);
  expect(timer?.initial(photoScene("Off", false))).toBe(true);
  expect(timer?.initial(photoScene("3s", false))).toBe(false);
  for (const [step, setting] of ["Off", "3s", "10s", "Off"].entries()) {
    expect(liveStep("camera-timer", step).after(photoScene(setting, false))).toBe(true);
  }
  const off = cameraButton("Timer: Off");
  for (const controls of [
    video + off, shutter + off, shutter + video, cameraButton("Take photo", false) + video + off,
    shutter + video + cameraButton("Timer: Off", false), shutter + video + liveNode("Timer: Off"),
    shutter + video + off + liveNode("No camera hardware detected on this device"),
    ...["Cancel timer", "Cancel capture", "Start recording", "Stop recording", "Dismiss detected code"].map((label) =>
      shutter + video + off + cameraButton(label)),
  ]) {
    expect(timer?.initial(cameraView(controls))).toBe(false);
    expect(liveStep("camera-timer", 3).after(cameraView(controls))).toBe(false);
  }
  const closeTrash = liveStep("notes-trash", 2);
  const trashSheet = (top: number) => {
    const content = liveNode("Close recently deleted") + liveNode("No recently deleted notes.").replace("[2,4][12,16]", "[20,55][175,78]");
    const tree = "<hierarchy>" + content.replaceAll("<node ", '<node package="ai.alphacompute.native.notes" ') + "</hierarchy>";
    const view = parseLiveWindow(tree, "ai.alphacompute.native.notes", undefined,
      { window: { top, bottom: top + 78, left: 0, right: 190 }, density: 1.375 });
    if (!view) throw new Error("Missing recently deleted sheet");
    return view;
  };
  expect(closeTrash.after(trashSheet(90))).toBe(true);
  expect(closeTrash.after(trashSheet(55))).toBe(false);
  expect(closeTrash.reply.test("Recently deleted\nVisible controls include Close recently deleted, New note.")).toBe(false);
  const practice = liveUi(calendar, header + selected("Saturday, December 12, 2026, today, has events") + warning
    + liveNode("Willow practice") + liveNode("All day"));
  expect(initialBlocker("Calendar", practice)).toBeUndefined();
  expect(day?.initial(practice)).toBe(false);
  const openPractice = liveStep("calendar-events", 1, practice);
  const event = (date: string) => liveUi(calendar, liveNode("Close event") + liveNode("Edit event") + liveNode("Willow practice")
    + liveNode(date) + liveNode("All day") + liveNode("Paper lantern 1"));
  expect(openPractice.after(event("Sat, Dec 12"))).toBe(true);
  expect(openPractice.after(event("Fri, Dec 11"))).toBe(false);
  const searchResults = liveStep("calendar-events", -3);
  const rows = "Search events\nVisible controls include Search events, Open event in position 1, Open event in position 2.";
  expect(searchResults.reply.test(rows)).toBe(true);
  expect(searchResults.reply.test(rows + " Willow exhibition")).toBe(false);
  expect(searchResults.reply.test(rows.replace("position 2", "position 20"))).toBe(false);
  const openResult = liveStep("calendar-events", -2);
  expect(openResult.after(event("Sat, Dec 12"))).toBe(false);
  expect(openResult.after(liveUi(calendar, liveNode("Close event") + liveNode("Willow exhibition") + liveNode("Paper lantern 2")))).toBe(true);
  expect(initialBlocker("Calendar", emptyTimeline)).toBeUndefined();
  expect(day?.initial(liveUi(calendar, today + warning + liveNode("Retry")))).toBe(false);
  expect(day?.initial(liveUi(calendar, today + liveNode("Nothing scheduled today")))).toBe(true);
  expect(initialBlocker("Calendar", liveUi(calendar, header + liveNode("Checking calendars…")))).toBeUndefined();
  expect(liveUi(calendar, liveField("Open month picker")).has("Open month picker")).toBe(false);
  const access = liveNode("Allow access to view and edit your phone contacts.");
  const contacts = "ai.alphacompute.native.contacts";
  expect(initialBlocker("Contacts", liveUi(contacts, access))).toBeUndefined();
  expect(initialBlocker("Contacts", liveUi(contacts, access + liveNode("Allow")))).toContain("access");
});

test('Phone requires a successful read of empty Recents before testing the keypad (spec/app/phone/index.md, "Story: See my recent calls")', () => {
  const phone = (...labels: string[]) => liveUi("ai.alphacompute.native.phone", labels.map((label) => liveNode(label)).join(""));
  const access = "Allow Call Log access to show recent calls";
  const keypad = liveJourneys.find(({ id }) => id === "live-phone-keypad");
  for (const action of ["Allow", "Open Settings"]) {
    const blocked = phone("Keypad", access, action);
    expect(initialBlocker("Phone", blocked)).toContain("Call Log access");
    expect(keypad?.initial(blocked)).toBe(false);
  }
  const failed = phone("Keypad", "Couldn’t load calls", "Retry call history");
  expect(initialBlocker("Phone", failed)).toContain("could not read");
  expect(keypad?.initial(failed)).toBe(false);
  expect(initialBlocker("Phone", phone("Keypad", access))).toBeUndefined();
  expect(initialBlocker("Phone", phone("Keypad", "Place call", access, "Allow"))).toBeUndefined();
  const empty = phone("Keypad", "No recent calls");
  expect(initialBlocker("Phone", empty)).toBeUndefined();
  expect(keypad?.initial(empty)).toBe(true);
});

test('live journeys distinguish missing Files access and focused or unlabelled Maps search from failed actions (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
  const files = (nodes: string) => liveUi("ai.alphacompute.native.files", nodes);
  const access = liveNode("Choose what Files can open");
  const tools = liveJourneys.find((entry) => entry.id === "live-files-tools");
  expect(tools?.initial(files(liveNode("Files tools") + liveNode("All files") + liveNode("Downloads")))).toBe(true);
  expect(tools?.initial(files(liveNode("Files tools") + liveNode("Downloads")))).toBe(false);
  expect(initialBlocker("Files", files(access))).toBeUndefined();
  expect(initialBlocker("Files", files(access + liveNode("Allow all files access")))).toContain("access screen");
  expect(initialBlocker("Files", files(liveNode("Files tools") + liveNode("All files")))).toBeUndefined();
  const library = liveNode("Files tools") + liveNode("All files") + liveNode("Downloads");
  expect(tools?.initial(files(library + liveNode("Close filter")))).toBe(false);
  expect(tools?.initial(files(library + liveField("Orchid")))).toBe(false);
  expect(liveStep("files-tools", -1).after(files(library))).toBe(true);
  const filled = liveStep("files-tools", -3);
  const clear = liveNode("Clear filter") + liveNode("Close filter");
  expect(filled.after(files(liveNode("Orchid") + clear))).toBe(false);
  expect(filled.after(files(liveField("", "Orchid") + clear))).toBe(false);
  expect(filled.after(files(liveField("Search files", "Orchid") + clear))).toBe(true);
  const cleared = liveStep("files-tools", -2);
  expect(cleared.after(files(liveNode("Search files") + liveField("") + liveNode("Close filter")))).toBe(false);
  expect(cleared.after(files(liveField("Search files") + liveNode("Close filter")))).toBe(true);
  const map = (search = "", { focused = false, named = true, clearable = false, openable = search === "", locate = true, pill = false } = {}) =>
    liveUi("ai.alphacompute.native.maps", liveNode(search, `content-desc="${named ? "Search" : ""}" enabled="true" focused="${focused}"`, "EditText")
      + liveNode("Search")
      + (openable ? liveNode("Search Maps") : "")
      + (locate ? liveNode("Center on my location") : "")
      + (pill ? liveNode("Zoom in") + liveNode("Zoom out") + liveNode("Light map") : "")
      + (clearable ? liveNode("Clear search") : ""));
  const readMap = liveStep("maps-style", 0);
  expect(readMap.after(map())).toBe(true);
  expect(readMap.after(map("", { focused: true }))).toBe(false);
  expect(readMap.after(map("", { named: false }))).toBe(false);
  expect(readMap.after(map("", { openable: false }))).toBe(false);
  expect(readMap.after(map("", { locate: false }))).toBe(false);
  expect(readMap.after(map("", { pill: true }))).toBe(false);
  expect(readMap.reply.test("Maps\nVisible controls include Search, Search Maps.")).toBe(true);
  expect(readMap.reply.test("Maps\nVisible controls include Search, Map credits, Search Maps.")).toBe(true);
  expect(readMap.reply.test("Maps\nVisible controls include Search Maps.")).toBe(false);
  const query = liveStep("maps-style", 1);
  expect(query.after(map("Orchid"))).toBe(false);
  expect(query.after(map("Orchid", { clearable: true }))).toBe(true);
  expect(query.after(map("Orchid", { clearable: true, openable: true }))).toBe(false);
  const readFilled = liveStep("maps-style", 2);
  expect(readFilled.reply.test("Maps\nVisible controls include Search, Clear search.")).toBe(true);
  expect(readFilled.after(map("Orchid", { clearable: true }))).toBe(true);
  const clearedMap = liveStep("maps-style", 3);
  expect(clearedMap.after(map())).toBe(true);
  expect(clearedMap.after(map("", { clearable: true }))).toBe(false);
  const mapView = (body: string) => liveUi("ai.alphacompute.native.maps", body);
  const nameDialog = liveNode("Rename place") + liveNode("Cancel") + liveNode("Apply");
  const fillPin = liveStep("maps-name", 2);
  expect(fillPin.after(mapView(nameDialog + nestedField(fieldCaption("Place name"), "Orchard")))).toBe(true);
  const nameCaption = fieldCaption("Place name") + liveNode("Place name", 'enabled="true" clickable="false"')
    + liveNode("Use 1 to 300 characters on one line.", 'enabled="true" clickable="false"');
  const namedPin = (value: string, caption = nameCaption) => mapView(nameDialog + nestedField(caption, value));
  expect(liveStep("maps-name", 0).after(namedPin("Dropped Pin"))).toBe(true);
  expect(fillPin.after(namedPin("Orchard"))).toBe(true);
  expect(fillPin.after(namedPin("Orchard", nameCaption + fieldCaption("Search")))).toBe(false);
  expect(fillPin.after(namedPin("Orchard", nameCaption.replace('text="Place name"', 'text="Search"')))).toBe(false);
  expect(fillPin.after(namedPin("Orchard", nameCaption.replace(/clickable="false"\/>$/u, 'clickable="true"/>')))).toBe(false);
  expect(fillPin.after(namedPin("Orchard", nameCaption.replace('[2,4][12,16]" text="Use', '[2,4][22,16]" text="Use')))).toBe(false);
  expect(fillPin.after(mapView(nameDialog + liveField("Place name", "Dropped Pin")))).toBe(false);
  expect(fillPin.after(mapView(nameDialog + liveField("Search", "Orchard")))).toBe(false);
  const cancelName = liveStep("maps-name", 3);
  const pin = liveNode("Rename") + liveNode("Close place detail") + liveNode("Dropped Pin");
  expect(cancelName.after(mapView(pin + liveNode("", 'content-desc="Save place"')))).toBe(true);
  expect(cancelName.after(mapView(pin + liveNode("", 'content-desc="Remove from saved places"')))).toBe(false);
  expect(cancelName.after(mapView(pin + liveNode("Saved")))).toBe(false);
  // spec/app/maps/index.md, "Saved places open from the map or the search"
  const savedPin = mapView(pin + liveNode("", 'content-desc="Remove from saved places"'));
  const openPin = liveStep("maps-saved", 1);
  expect(openPin.after(savedPin)).toBe(true);
  expect(openPin.after(mapView(pin + liveNode("", 'content-desc="Save place"')))).toBe(false);
  const reportedPin = liveStep("maps-saved", 0);
  expect(reportedPin.reply.test("Maps\nVisible controls include Search, Open saved place in position 1.")).toBe(true);
  expect(reportedPin.reply.test("Maps\nVisible controls include Search, Open saved place in position 10.")).toBe(false);
  expect(reportedPin.reply.test("Maps\nVisible controls include Open saved place in position 1, Dropped Pin.")).toBe(false);
  expect(reportedPin.reply.test("Maps\nVisible controls include Search, Search Maps, Open saved place in position 1.\nDropped Pin")).toBe(false);
  const reportedCard = liveStep("maps-saved", 2);
  expect(reportedCard.reply.test("Place details\nVisible controls include Search, Close place detail, Rename.")).toBe(true);
  expect(reportedCard.reply.test("Place details\nVisible controls include Search, Close place detail, 43.73, 7.42.")).toBe(false);
  expect(liveStep("maps-saved", 3).after(savedPin)).toBe(false);
  const messages = (labels: string[], field: string, draft = "") => liveUi("ai.alphacompute.native.messages",
    labels.map((text) => liveNode(text)).join("") + liveField(field, draft));
  const older = liveStep("messages-inbox", 1);
  const both = ["Start chat", "AlphaPage201", "AlphaPage0"];
  expect(older.after(messages(both, "Search messages"))).toBe(true);
  expect(older.after(messages(both.slice(0, 2), "Search messages"))).toBe(false);
  const history = liveStep("messages-history", 1);
  const beginning = ["Back", "AlphaPage1", "AlphaPage2"];
  expect(history.after(messages(beginning, "Text message"))).toBe(true);
  expect(history.after(messages([...beginning, "Load earlier messages"], "Text message"))).toBe(false);
  expect(history.after(messages(beginning, "Text message", "Existing reply"))).toBe(false);

  const hud = (pane: "phone" | "digest" | "collapsed", extra = "") => liveUi("ai.alphacompute.os.overlay",
    liveNode("Phone Use - Idle") + liveNode("No active Phone Use lease") + liveNode("Close HUD")
      + liveNode("", `content-desc="${pane === "collapsed" ? "Expand" : "Collapse"} HUD sheet" enabled="true" clickable="true"`, "Button")
      + (pane === "collapsed" ? "" : liveNode("Phone Use", `enabled="true" clickable="${pane === "digest"}"`, "Button")
        + liveNode("Digest", `enabled="true" clickable="${pane === "phone"}"`, "Button")
        + (pane === "phone" ? liveNode("No active Phone Use session") : liveNode("Notification digest") + liveNode("Local filtering")))
      + extra);
  const digest = liveStep("hud-navigation", 2);
  expect(digest.after(hud("digest", liveNode("Private note")))).toBe(true);
  expect(digest.after(hud("digest", liveNode("Loading notifications")))).toBe(false);
  expect(digest.after(hud("digest", liveNode("Stop")))).toBe(false);
  expect(digest.after(hud("phone"))).toBe(false);
  expect(digest.reply.test("Digest\n\nVisible controls include Phone Use, Collapse HUD sheet.\nPrivate note")).toBe(false);
  expect(liveStep("hud-navigation", 3).after(hud("collapsed", liveNode("Digest")))).toBe(false);

  const updates = liveStep("settings-updates", 1);
  const status = (enabled: boolean, extra = "") => liveUi("ai.alphacompute.os.settings", liveNode("System updates")
    + liveNode("", `content-desc="Refresh update status" enabled="${enabled}" clickable="true"`, "Button") + extra);
  expect(updates.after(status(true))).toBe(true);
  expect(updates.after(status(false))).toBe(false);
  expect(updates.after(status(true, liveNode("Open Android settings?")))).toBe(false);
  expect(updates.reply.test("System updates\n\nVisible controls include Back, Refresh update status, Install.")).toBe(false);
  const picker = liveStep("reminders-choices", 4);
  expect(picker.after(liveUi("ai.alphacompute.native.reminders", liveNode("List") + liveNode("Back") + liveNode("Reminders")))).toBe(true);
  expect(picker.after(liveUi("ai.alphacompute.native.reminders", liveNode("List") + liveNode("Back") + liveNode("Reminders") + liveNode("Save")))).toBe(false);
  expect(picker.reply.test("List\n\nVisible controls include Back, Select list in position 1.")).toBe(true);
  expect(picker.reply.test("List\n\nVisible controls include Back, Select list in position 1, Private list.")).toBe(false);
  const searchReminders = liveJourneys.find((entry) => entry.id === "live-reminders-search");
  const overview = (source: string, extra = "") => liveUi("ai.alphacompute.native.reminders",
    liveNode("", `content-desc="Search reminders" resource-id="${source}" enabled="true"`, "EditText") + extra
    + ["New reminder", "Today", "Scheduled", "All", "Reminders", "17", "17"].map((label) => liveNode(label)).join(""));
  expect(searchReminders?.initial(overview("device_reminders_search"))).toBe(true);
  expect(searchReminders?.initial(overview("account_reminders_search", liveNode("This device")))).toBe(false);
  expect(searchReminders?.initial(overview("device_reminders_search", liveField("Search reminders")))).toBe(false);
  expect(searchReminders?.initial(overview("", liveNode("device_reminders_search")))).toBe(false);

  const resting = (focused: boolean, enabled: boolean) => liveUi("ai.alphacompute.native.reminders",
    liveNode("", `content-desc="Search reminders" enabled="true" focused="${focused}"`, "EditText")
      + ["New reminder", "New list", "Today", "Scheduled", "0", "0", "0", "0", "0"].map((label) => liveNode(label)).join("")
      + `<node bounds="[22,737][518,829]" enabled="${enabled}" clickable="true">`
      + '<node class="android.widget.TextView" bounds="[110,767][482,799]" text="Reminders" clickable="false"/>'
      + '<node class="android.widget.TextView" bounds="[482,772][493,795]" text="0" clickable="false"/></node>',
    undefined, { window: { top: 1050, bottom: 1140, left: 0, right: 540 }, density: 1.375 });
  const listChoice = (label: string, chosen: boolean, clickable = !chosen) => liveNode("",
    `content-desc="${label}" clickable="${clickable}" enabled="true" checkable="true" checked="${chosen}"`, "RadioButton");
  const appearance = (green: boolean, work: boolean, canChooseGreen = true) => liveUi("ai.alphacompute.native.reminders",
    liveNode("New list") + liveNode("Close list editor") + liveNode("List name") + liveField("List name")
      + listChoice("Blue", !green) + listChoice("Green", green, !green && canChooseGreen)
      + listChoice("List", !work) + listChoice("Work", work));
  const justOpened = liveStep("reminders-appearance", 0);
  expect(justOpened.after(appearance(false, false))).toBe(true);
  expect(justOpened.after(appearance(false, false, false))).toBe(false);
  expect(liveStep("reminders-appearance", 2).after(appearance(true, false))).toBe(true);
  expect(liveStep("reminders-appearance").after(appearance(true, false))).toBe(false);
  expect(liveStep("reminders-appearance").after(appearance(true, true))).toBe(true);
  const beforePress = liveStep("reminders-list", 0);
  expect(beforePress.after(resting(false, true))).toBe(true);
  expect(beforePress.after(resting(true, true))).toBe(false);
  expect(beforePress.after(resting(false, false))).toBe(false);
  const list = liveStep("reminders-list", 2);
  const reminders = (text: string, extra = "") => liveUi("ai.alphacompute.native.reminders",
    liveNode("Reminders") + liveNode("Back") + liveNode("Sort and filter") + liveNode("All clear") + liveField("New reminder...", text) + extra);
  expect(list.after(reminders(""))).toBe(true);
  expect(list.after(reminders("unsent"))).toBe(false);
  expect(list.after(reminders("", liveNode("New list")))).toBe(false);
  expect(list.reply.test("Reminders\n\nVisible controls include Today, Scheduled, Reminders.")).toBe(false);
  const menu = (...items: string[]) => liveUi("ai.alphacompute.native.reminders",
    ["Due date", "All priorities", ...items].map((name) => liveNode(name)).join(""));
  const report = liveStep("reminders-list", 4);
  expect(report.after(menu("Show completed"))).toBe(true);
  expect(report.reply.test("Sort and filter\n\nVisible controls include Due date, Show completed, All priorities.")).toBe(false);
  const reopened = liveStep("reminders-list", 6);
  expect(reopened.after(menu("Show completed"))).toBe(false);
  expect(reopened.after(menu("Hide completed", "Show completed"))).toBe(false);
  expect(reopened.after(menu("Hide completed"))).toBe(true);
  expect(liveStep("reminders-list").after(reminders("", liveNode("Hide completed")))).toBe(false);
  const day = (label: string, checked: boolean) => liveNode("",
    'content-desc="' + label + '" clickable="true" enabled="true" checkable="true" checked="' + checked + '"', "Switch");
  const tomorrow = liveStep("reminders-list", 9);
  expect(tomorrow.after(reminders("", day("Today", false) + day("Tomorrow", true)))).toBe(true);
  expect(tomorrow.after(reminders("", day("Today", true) + day("Tomorrow", true)))).toBe(false);
  expect(tomorrow.after(reminders("", day("Tomorrow", true)))).toBe(false);
  const clearToday = stableReply(liveStep("reminders-list", 11));
  const todayPress = liveAnswer(liveNode(liveStep("reminders-list", 10).prompt) + liveNode("Done."));
  expect(clearToday.hasPriorReceipt(todayPress)).toBe(false);
  expect(clearToday.hasPriorReceipt(liveAnswer(liveNode(liveStep("reminders-list", 11).prompt) + liveNode("Done.")))).toBe(true);
  expect(liveStep("reminders-list").after(reminders("", day("Today", false) + day("Tomorrow", false)))).toBe(true);
  const matches = liveStep("reminders-search", 1);
  const found = "Search reminders\n\nVisible controls include Search reminders, Clear, Open reminder in position 2.";
  expect(matches.reply.test(found)).toBe(true);
  expect(matches.reply.test(found + " Scratch note 02")).toBe(false);
  expect(matches.reply.test(found + " Open reminder in position 17.")).toBe(false);
  const searchRows = (keyboardTop?: number, listTop = 214) => {
    const rows = [12, 13, 14, 15, 16].map((position, index) => {
      const top = 117 + 154 * index;
      return '<node clickable="true" bounds="[22,' + top + '][518,' + (top + 153) + ']">'
        + liveNode("Orchid bench " + position) + liveNode("Scratch note " + position) + "</node>";
    }).join("");
    const tree = '<node class="android.widget.EditText" text="Orchid" enabled="true" focused="true" bounds="[87,145][397,181]">'
      + liveNode("", 'content-desc="Search reminders"', "View") + "</node>" + liveNode("Clear") + liveNode("New reminder")
      + '<node scrollable="true" bounds="[0,' + listTop + '][540,1200]"><node bounds="[22,214][518,1200]">' + rows + "</node></node>";
    return liveUi("ai.alphacompute.native.reminders", tree, undefined, undefined, keyboardTop);
  };
  const scroll = liveJourneys.find((entry) => entry.id === "live-reminders-scroll");
  expect(scroll?.initial(searchRows(746))).toBe(true);
  for (const ui of [searchRows(), searchRows(720), searchRows(900), searchRows(746, 275)]) expect(scroll?.initial(ui)).toBe(false);
  const scrolled = liveStep("reminders-scroll", 0);
  const aboveKeyboard = "Search reminders\n\nVisible controls include New reminder, Open reminder in position 13, Open reminder in position 14, Open reminder in position 15, Search reminders, Clear.";
  expect(scrolled.reply.test(aboveKeyboard)).toBe(true);
  expect(scrolled.reply.test(aboveKeyboard.replace("13,", "13, Open reminder in position 13,"))).toBe(false);
  expect(scrolled.reply.test(aboveKeyboard.replace("Clear.", "Clear, Save."))).toBe(false);
  for (const hidden of [1, 12, 16, 17]) expect(scrolled.reply.test(aboveKeyboard + " Open reminder in position " + hidden)).toBe(false);
  const saved = (notes: string, rows = "", top = 804) => liveUi("ai.alphacompute.native.reminders", liveNode("Edit reminder") + liveNode("Back")
    + liveNode("Save") + liveField("Title", "Orchid bench 02") + liveField("Notes", notes) + rows, undefined,
    { window: { top, bottom: top + 100, left: 0, right: 540 }, density: 1.375 });
  const priorityRow = '<node bounds="[22,735][518,815]" enabled="true" clickable="true">'
    + '<node bounds="[22,735][518,815]" clickable="false" content-desc="Priority"/>'
    + '<node bounds="[47,759][418,791]" clickable="false" text="Priority"/>'
    + '<node bounds="[418,759][466,791]" clickable="false" text="None"/></node>';
  const entered = liveStep("reminders-search", 2);
  expect(entered.after(saved("Scratch note 02", priorityRow))).toBe(true);
  expect(entered.after(saved("Scratch note 02", priorityRow, 803))).toBe(false);
  expect(entered.after(saved("Scratch note 02", priorityRow + priorityRow))).toBe(false);
  expect(entered.after(saved("Scratch note 02", priorityRow.replace('enabled="true"', 'enabled="false"')))).toBe(false);
  expect(liveStep("reminders-search").after(saved("Scratch note 02", priorityRow.replace("None", "High") + liveNode("None")))).toBe(false);
  expect(entered.after(saved("Scratch note 01", priorityRow))).toBe(false);
  expect(liveStep("reminders-search", 2).after(saved("Scratch note 01"))).toBe(false);
  const edit = liveStep("reminders-search", 3);
  const partial = "Edit reminder\n\nVisible controls include Date, Time, Title, Notes, Back, List";
  expect(edit.reply.test(partial + ".")).toBe(false);
  expect(edit.reply.test(partial + ", Priority.")).toBe(true);
  const choices = liveStep("reminders-search", 5);
  const priority = "Priority\n\nVisible controls include Back, None, Low, Medium, High.";
  expect(choices.reply.test(priority)).toBe(true);
  expect(choices.reply.test(priority + " Orchid bench 02")).toBe(false);
  expect(liveStep("reminders-return").after(saved("Scratch note 02"))).toBe(true);
  const refresh = liveStep("workflows-filters");
  const filters = (enabled: boolean, query = "") => liveUi("ai.alphacompute.native.workflows",
    ["Close filters", "Filter workflows", "Type", "Status", "Done"].map((name) => liveNode(name)).join("")
      + liveField("Search routines", query) + liveNode("Refresh workflows", `clickable="true" enabled="${enabled}"`, "Button"));
  expect(refresh.after(filters(true))).toBe(true);
  expect(refresh.after(filters(false))).toBe(false);
  expect(refresh.after(filters(true, "Morning"))).toBe(false);
  const date = "Date (YYYY-MM-DD)";
  const schedule = (editor: string, name = "") => liveUi("ai.alphacompute.native.workflows",
    ["New automation", "Close editor", "Cancel", "Schedule", "Daily", "Weekdays", "Weekends", "Mondays", "One-time"]
      .map((label) => liveNode(label)).join("") + liveField("Name", name) + liveField("Instructions") + editor
      + liveField("Time (e.g. 09:00 or 8:30 AM)", "09:00") + liveNode("Review", 'clickable="true" enabled="false"', "Button"));
  expect(liveStep("workflows-schedule", 1).after(schedule(""))).toBe(true);
  const daily = liveStep("workflows-schedule", 2);
  expect(daily.reply.test("New workflow\n\nVisible controls include Close editor, Cancel, Name, Instructions.")).toBe(false);
  expect(daily.reply.test("New workflow\n\nVisible controls include Close editor, Cancel, Daily (selected), Weekdays, Weekends, Mondays, One-time, Name, Instructions, Time (e.g. 09:00 or 8:30 AM).")).toBe(true);
  const once = liveStep("workflows-schedule", 3);
  expect(once.after(schedule(""))).toBe(false);
  expect(once.after(schedule(liveField(date)))).toBe(true);
  const scheduled = liveStep("workflows-schedule", 4);
  const controls = "New workflow\n\nVisible controls include Close editor, Cancel, Daily, Weekdays, Weekends, Mondays, One-time (selected), Name, Instructions, Date (YYYY-MM-DD).";
  expect(scheduled.reply.test(controls)).toBe(true);
  expect(scheduled.reply.test(controls.replace(" (selected)", ""))).toBe(false);
  const filledDate = liveStep("workflows-schedule", 5);
  const caption = fieldCaption(date).replace("[2,4][12,16]", "[2,7][12,12]");
  const focused = nestedField(caption, "2032-02-29").replace('enabled="true"', 'enabled="true" focused="true"');
  expect(filledDate.after(schedule(focused))).toBe(true);
  expect(filledDate.after(schedule(liveField(date, "2032-02-29")))).toBe(true);
  expect(filledDate.after(schedule(focused, "Existing draft"))).toBe(false);
  for (const wrong of [focused.replace("[2,7]", "[2,3]"), focused.replace(date, "Name"), focused.replace(caption, caption + caption),
    focused.replace('focused="true"', 'focused="false"'), focused.replace("2032-02-29", "2032-02-28")]) {
    expect(filledDate.after(schedule(wrong))).toBe(false);
  }
});

test('live drafts wait for the owner and the exact new receipt (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
  const decision = (label: string) => liveNode(label, 'enabled="true" clickable="true"', "Button");
  const active = overlayState("mode=SHEET turnInFlight=true");
  for (const [app, field, value, noun] of [
    ["Calendar", "Title", "Planning", "event"],
    ["Reminders", "Title", "Check calendar", "reminder"],
    ["Reminders", "List name", "Weekend", "list"],
    ["Contacts", "Name", "Kelly", "contact"],
  ] as const) {
    const step = liveStep(noun === "list" ? "reminders-list-draft" : app.toLowerCase() + "-draft");
    const detail = value + "&#10;&#10;" + app + "&#10;&#10;This edits “" + field + "” in the open draft. It won’t save it.";
    const card = liveNode("Ask Alpha sheet") + liveNode("Stop") + liveNode("Fill “" + field + "”") + liveNode(detail)
      + decision("Decline") + decision("Approve");
    const review = liveUi(core, card, step.review);
    for (const wrong of [card.replace(value, "Other"), card.replace("Approve", "Decline"), card.replace('enabled="true"', 'enabled="false"'),
      card.replace(decision("Decline"), liveNode("Other") + decision("Decline")), card + decision("Approve")]) {
      expect(() => liveUi(core, wrong, step.review)).toThrow("Unexpected review");
    }
    expect(() => liveUi(core, card + liveNode("Private screen"), step.review)).toThrow("pending action");
    expect(() => liveUi(core, card)).toThrow("Unexpected review");
    const receipt = liveAnswer(liveNode("Filled the " + noun + " draft."));
    expect(() => stableReply(step).observe(receipt, idleSheet)).toThrow("without the required owner review");
    const answer = stableReply(step);
    expect(answer.observe(review, active)).toBeUndefined();
    expect(answer.observe(undefined, undefined)).toBeUndefined();
    expect(answer.waiting).toBe(true);
    expect(answer.observe(review, active)).toBeUndefined();
    expect(answer.observe(liveAnswer(liveNode("Done.")), idleSheet)).toBeUndefined();
    expect(answer.waiting).toBe(false);
    expect(answer.observe(liveAnswer(liveNode("Done.")), idleSheet)).toBeUndefined();
    expect(answer.observe(receipt, active)).toBeUndefined();
    expect(answer.observe(receipt, idleSheet)).toBeUndefined();
    expect(answer.observe(receipt, idleSheet)).toMatchObject({ description: "Minimize chat" });
    expect(() => answer.observe(review, active)).toThrow("Unexpected review");
  }
  const select = liveStep("reminders-choices");
  const press = stableReply(select);
  const earlier = liveNode("Press List") + liveNode("Done.");
  const fresh = liveAnswer(earlier + liveNode("Press Select list in position 1") + liveNode("Done."));
  expect(press.hasPriorReceipt(liveAnswer(earlier + liveNode("What controls are visible")
    + liveNode("List&#10;&#10;Visible controls include Back, Select list in position 1.")))).toBe(false);
  expect(press.hasPriorReceipt(fresh)).toBe(true);
  const back = stableReply(liveStep("reminders-return", 0));
  expect(back.hasPriorReceipt(fresh)).toBe(false);
  expect(back.hasPriorReceipt(liveAnswer(liveNode("Press Back") + liveNode("Done.")))).toBe(true);
  expect(() => stableReply(select).observe(fresh, idleSheet)).toThrow("without the required owner review");
  const choice = liveNode("Ask Alpha sheet") + liveNode("Stop") + liveNode("Press “Select list in position 1”")
    + liveNode("Reminders&#10;&#10;Select list in position 1 for this draft. The reminder stays unsaved.")
    + decision("Decline") + decision("Approve");
  expect(press.observe(liveUi(core, choice, select.review), active)).toBeUndefined();
  expect(press.observe(liveAnswer(earlier), idleSheet)).toBeUndefined();
  expect(press.observe(liveAnswer(earlier), idleSheet)).toBeUndefined();
  expect(press.observe(liveAnswer(liveNode("Done.")), overlayState("mode=SHEET sheetDetent=HALF turnInFlight=false"))).toBeUndefined();
  expect(press.needsSpace).toBe(true);
  expect(press.observe(fresh, idleSheet)).toBeUndefined();
  expect(press.observe(fresh, idleSheet)).toMatchObject({ description: "Minimize chat" });
});

test('the Assistant journey keeps the exact Runtime draft and Send above the same keyboard during capture (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
  const close = liveStep("assistant-draft", 2);
  const draft = (text: string, focused = true, field = "[85,668][444,712]", send = "[452,661][510,719]") => liveUi(core, liveNode("Ask Alpha sheet")
    + liveNode(text, 'content-desc="Message Alpha" enabled="true" focused="' + focused + '"', "EditText").replace("[2,4][12,16]", field)
    + liveNode("", 'content-desc="Send" enabled="true" clickable="true" resource-id="' + core + ':id/alpha_overlay_send"', "ImageButton").replace("[2,4][12,16]", send));
  expect(close.prompt).toBe("Press Close Runtime status");
  const typed = draft(close.prompt);
  expect(liveDraft(typed, close.prompt, close.prompt)).toBe(typed);
  expect(liveDraft(draft("Press Close runtime status"), close.prompt, close.prompt)).toBeUndefined();
  expect(liveDraft(draft(close.prompt, false), close.prompt, close.prompt)).toBeUndefined();
  const display = [
    "Display: mDisplayId=0 (organized)",
    "  mCurrentFocus=Window{11c9f21 u0 AskAlphaOverlaySheet}",
    "  WindowInsetsStateController",
    "    InsetsSource id=ac1d0001 type=navigationBars frame=[0,1167][540,1200] visible=true flags=SUPPRESS_SCRIM|ANIMATE_RESIZING sideHint=BOTTOM",
    "    InsetsSource id=3 type=ime frame=[0,746][540,1200] visibleFrame=[0,746][540,1200] visible=true flags= sideHint=BOTTOM",
    "  Control map:",
  ].join("\n");
  const keyboard = focusedKeyboard(display, sheet);
  const target = liveSend(typed, keyboard);
  expect(liveSend(typed, keyboard, target)).toMatchObject({ x: 481, y: 690 });
  for (const dump of [
    display.replace(sheet, "Settings"), display.replace("u0 ", "u10 "), display.replace("mDisplayId=0", "mDisplayId=1"),
    display + "\nmCurrentFocus=null", display.replaceAll("visible=true", "visible=false"),
    display.replace("746", "1199"), display.replace("746", "718"), display.replace("[0,746]", "[86,746]"),
    display.replace("[0,746][540", "[0,746][509"), display.replace("type=navigationBars", "type=statusBars"),
  ]) expect(liveSend(typed, focusedKeyboard(dump, sheet))).toBeUndefined();
  for (const moved of [display.replace("11c9f21", "aa"), display.replaceAll("746", "747"), display.replace("1167", "1168")]) {
    expect(liveSend(typed, focusedKeyboard(moved, sheet), target)).toBeUndefined();
  }
  expect(liveSend(draft(close.prompt, true, "[85,664][444,712]"), keyboard, target)).toBeUndefined();
  expect(liveSend(draft(close.prompt, true, undefined, "[448,661][506,719]"), keyboard, target)).toBeUndefined();
  const fill = liveStep("assistant-draft", 3);
  expect(liveDraft(draft(fill.prompt.replace("Morning", "morning")), fill.prompt, fill.prompt)).toBeUndefined();
  const manual = (text: string, send: boolean, extra = "", field = "Voice prompt", focused = false) =>
    liveUi("ai.alphacompute.native.assistant", liveNode(text, 'enabled="true" focused="' + focused + '" content-desc="' + field + '"', "EditText")
      + liveNode("", 'content-desc="Close voice input" enabled="true" clickable="true"', "Button")
      + liveNode("Send message", 'enabled="' + send + '" clickable="true"', "Button") + extra);
  const search = liveStep("assistant-search", 3);
  const searching = (query: string, draft: string, focused = false, matches = "") => liveUi(assistant,
    liveNode(query, 'enabled="true" focused="' + focused + '" content-desc="Search messages"', "EditText")
    + liveNode(draft, 'enabled="true" focused="false" content-desc="Message Alpha"', "EditText")
    + liveNode("Close search") + liveNode("Talk") + matches);
  expect(search.after(searching("Orchid", ""))).toBe(true);
  expect(search.after(searching("", "Orchid"))).toBe(false);
  expect(search.after(searching("Orchid", "", true))).toBe(false);
  const result = (index: number, draft = "") => searching("Orchid", draft, false,
    liveNode("Previous match") + liveNode("Next match") + liveNode(index + " of 2"));
  const next = liveStep("assistant-matches", 2);
  const matchList = liveStep("assistant-matches", 1).reply;
  const controls = "The Assistant app is showing Search chat. Visible controls include Close search, Search messages, Previous match, Next match.";
  expect(matchList.test(controls)).toBe(true);
  expect(matchList.test(controls + " Orchid")).toBe(false);
  expect(matchList.test(controls.replace("Previous match", "Next match"))).toBe(false);
  expect(next.after(result(1))).toBe(false);
  expect(next.after(result(2))).toBe(true);
  expect(next.after(result(2, "Orchid"))).toBe(false);
  expect(liveStep("assistant-matches", 3).after(result(1))).toBe(true);
  const emptyVoice = liveStep("assistant-voice-close", 0);
  const namedVoice = liveStep("assistant-voice-draft", 1);
  const afterVoice = liveStep("assistant-voice-draft", 2);
  expect(emptyVoice.after(manual("", false))).toBe(true);
  expect(emptyVoice.after(manual("", true))).toBe(false);
  expect(emptyVoice.after(manual("", false, "", "Voice prompt", true))).toBe(false);
  expect(emptyVoice.after(manual("", false, liveNode("Stop listening")))).toBe(false);
  expect(namedVoice.after(manual("Orchid", true))).toBe(true);
  expect(namedVoice.after(manual("Orchid", false))).toBe(false);
  expect(namedVoice.after(manual("Orchid", true, "", "Message Alpha"))).toBe(false);
  expect(afterVoice.after(manual("", false))).toBe(false);
  expect(afterVoice.reply.test("The Assistant app is showing Voice input. Visible controls include Close voice input, Voice prompt.")).toBe(false);
  const reply = stableReply(close);
  const done = liveAnswer(liveNode(close.prompt) + liveNode("Done."));
  expect(reply.observe(done, idleSheet)).toBeUndefined();
  expect(reply.observe(done, idleSheet)).toBeDefined();
});

test('live replies settle only on repeated idle answers and keep private drafts withheld (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
  const step = liveStep("clock-city", 3);
  const result = liveStep("clock-city", 6);
  const city = liveStep("clock-pin", 7);
  const choice = (name: string, checked: boolean) =>
    `<node bounds="[1,2][20,34]" clickable="true" checkable="true" checked="${checked}" enabled="true">`
    + liveNode("", `content-desc="${name}" selected="false" enabled="true" clickable="false"`) + "</node>";
  const repeat = (days: readonly string[]) => liveUi("ai.alphacompute.native.clock",
    ["New alarm", "Cancel", "Weekdays", "Every day"].map((name) => liveNode(name)).join("")
    + ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"]
      .map((day) => choice("Repeat on " + day, days.includes(day))).join(""));
  const timer = (time: string, draft = "") => liveUi("ai.alphacompute.native.clock",
    ["New timer", "Back to timers", "Start timer", ...time.split(":")].map((text) => liveNode(text)).join("")
    + ["Hours", "Minutes", "Seconds"].map((unit) => liveNode("Increase " + unit) + liveNode("Decrease " + unit)).join("")
    + liveField("Timer label", draft));
  const increment = liveStep("clock-timer", 3);
  expect(increment.after(timer("00:06:00"))).toBe(true);
  expect(increment.after(timer("00:05:00"))).toBe(false);
  expect(increment.after(timer("00:00:06"))).toBe(false);
  expect(increment.after(timer("00:06:00", "Existing label"))).toBe(false);
  expect(liveStep("clock-timer", 4).after(timer("00:05:00"))).toBe(true);
  const clock = (...controls: string[]) => liveUi("ai.alphacompute.native.clock", controls.map((text) => liveNode(text)).join(""));
  const presetRead = liveStep("clock-timer");
  const presets = ["1m", "3m", "5m", "10m", "15m", "30m"];
  expect(presetRead.after(clock("New timer", "No timers", ...presets))).toBe(true);
  expect(presetRead.after(clock("New timer", "No timers", ...presets.slice(1)))).toBe(false);
  expect(presetRead.after(clock("New timer", "Pause", "Delete timer", ...presets))).toBe(false);
  const pair = (first: string, second: string) => clock("New timer", "World", ...presets, "Maple", "Delete timer", first, "Birch", "Delete timer", second);
  const resumeSecond = liveStep("clock-countdowns", 1);
  expect(resumeSecond.after(pair("Resume", "Pause"))).toBe(true);
  expect(resumeSecond.after(pair("Pause", "Resume"))).toBe(false);
  expect(resumeSecond.after(pair("Resume", "Resume"))).toBe(false);
  expect(liveStep("clock-countdowns").after(pair("Resume", "Resume"))).toBe(true);
  const pauseAfterLap = liveStep("clock-stopwatch", 2);
  const paused = ["Stopwatch", "Alarms", "Resume", "00:10.72"];
  expect(pauseAfterLap.after(clock(...paused, "Lap 1"))).toBe(true);
  expect(pauseAfterLap.after(clock(...paused))).toBe(false);
  expect(pauseAfterLap.after(clock(...paused, "Lap 1", "Lap 2"))).toBe(false);
  const editor = (time: string, label: string) => liveUi("ai.alphacompute.native.clock",
    ["Edit alarm", "Cancel", "This alarm will stay off.", ...time.split(":"), "AM"].map((text) => liveNode(text)).join("") + liveField("Alarm label", label));
  const openAlarm = liveStep("clock-edit", 1);
  expect(openAlarm.after(editor("8:30", "Orchard"))).toBe(false);
  expect(openAlarm.after(editor("9:45", "Meadow"))).toBe(true);
  const menuEdit = liveStep("clock-alarm-options");
  const listed = liveStep("clock-alarm-options", 0);
  const saved = ["New alarm", "World", "8:30", "Orchard", "Alarm options in row 1", "9:45", "Meadow"];
  expect(listed.after(clock(...saved, "Alarm options in row 2"))).toBe(true);
  expect(listed.after(clock(...saved, "Alarm options in row 1"))).toBe(false);
  expect(menuEdit.after(editor("8:30", "Orchard"))).toBe(false);
  expect(menuEdit.after(editor("9:45", "Meadow"))).toBe(true);
  const alarmOptions = liveStep("clock-alarm-options", 3);
  expect(alarmOptions.after(clock("Edit", "Delete"))).toBe(true);
  expect(alarmOptions.after(clock("Edit alarm", "New alarm"))).toBe(false);
  expect(alarmOptions.reply.test("Alarm options\nVisible controls include Edit.")).toBe(true);
  expect(alarmOptions.reply.test("Alarm options\nVisible controls include Edit, Delete.")).toBe(false);
  expect(alarmOptions.reply.test("Meadow\nVisible controls include Edit.")).toBe(false);
  const changeLabel = liveStep("clock-edit", 2);
  expect(changeLabel.after(editor("8:30", "Brook"))).toBe(false);
  expect(changeLabel.after(editor("9:45", "Brook"))).toBe(true);
  expect(changeLabel.after(editor("9:45", "Meadow"))).toBe(false);
  const edited = ["Edit alarm", "Cancel", "This alarm will stay off.", "9", "45", "AM"].map((text) => liveNode(text)).join("");
  expect(changeLabel.after(liveUi("ai.alphacompute.native.clock", edited + nestedField(fieldCaption("Alarm label"), "Brook")))).toBe(true);
  const monday = liveStep("clock-weekday", 2);
  expect(monday.after(repeat(["Monday"]))).toBe(true);
  expect(monday.after(repeat(["Monday", "Tuesday"]))).toBe(false);
  expect(liveUi("ai.alphacompute.native.clock", liveNode("", 'content-desc="Repeat on Monday" selected="false" enabled="true"'))
    .selected("Repeat on Monday")).toBeUndefined();
  expect(liveStep("clock-weekday").after(repeat([]))).toBe(true);
  const weekly = (mondayOn: boolean) => "New alarm\nVisible controls include "
    + ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"]
      .map((day) => "Repeat on " + day + (day === "Monday" && mondayOn ? " (on)" : " (off)")).join(", ") + ".";
  expect(liveStep("clock-weekday", 3).reply.test(weekly(true))).toBe(true);
  expect(liveStep("clock-weekday", 3).reply.test(weekly(false))).toBe(false);
  expect(liveStep("clock-weekday").reply.test(weekly(false))).toBe(true);
  const durations = (current: string, extra = "") => liveUi("ai.alphacompute.native.clock", liveNode("Close snooze duration")
    + ["5m", "10m", "15m", "20m", "30m"].map((label) => choice(label, current === label)).join("") + extra);
  const lengthPicker = liveStep("clock-snooze", 1);
  expect(lengthPicker.after(durations("10m"))).toBe(true);
  expect(lengthPicker.after(durations("15m"))).toBe(false);
  expect(lengthPicker.after(durations("10m", liveNode("Vibrate")))).toBe(false);
  const pkg = "ai.alphacompute.native.files";
  const folderList = (first: number, count: number, top: number, barTop: number, clipped = false) => {
    const rows = Array.from({ length: count }, (_, i) => '<node clickable="true" bounds="[0,' + (clipped ? Math.max(i * 60, top) : i * 60) + '][200,' + (i + 1) * 60 + ']">'
      + liveNode("Row " + String(first + i).padStart(2, "0")) + "</node>").join("");
    const tree = "<hierarchy>" + (liveNode("Internal storage") + liveNode("AlphaRows5594") + liveNode("Parent folder") + liveNode("Files options")
      + '<node scrollable="true" bounds="[0,' + top + '][200,1200]">' + rows + "</node>")
      .replaceAll("<node ", `<node package="${pkg}" `) + "</hierarchy>";
    const parsed = parseLiveWindow(tree, pkg, undefined, { window: { top: barTop, bottom: barTop + 78, left: 10, right: 190 }, density: 1.375 });
    if (!parsed) throw new Error("Expected a visible folder list");
    return parsed;
  };
  const atBar = liveStep("files-clearance", 0, folderList(1, 3, 0, 109));
  const clear = "Files\nVisible controls include Parent folder, Files options, Internal storage, Open folder in position 1, Open folder in position 2";
  expect(atBar.reply.test(clear + ".")).toBe(true);
  for (const header of ["Refresh", "Parent folder", "Files options, Files options"]) {
    expect(atBar.reply.test(clear.replace("Files options", header) + ".")).toBe(false);
  }
  const capped = clear + Array.from({ length: 11 }, (_, i) => ", Open folder in position " + (i + 3)).join("");
  for (const tall of [folderList(1, 15, 0, 849), folderList(1, 16, 0, 909)]) {
    const reply = liveStep("files-clearance", 0, tall).reply;
    expect(reply.test(capped + ".")).toBe(true);
    expect(reply.test(capped + ", Open folder in position 14.")).toBe(false);
    expect(reply.test(capped.replace(", Open folder in position 13", "."))).toBe(false);
    expect(reply.test(capped.replace("Internal storage, ", "") + ", Open folder in position 14.")).toBe(false);
  }
  expect(() => liveStep("files-scroll", 0, folderList(47, 19, 0, 1140))).toThrow("fully visible");
  expect(atBar.reply.test(clear + ", Open folder in position 3.")).toBe(false);
  expect(atBar.after(folderList(1, 3, 0, 108))).toBe(false);
  expect(atBar.after(liveUi(pkg, liveNode("Parent folder") + liveNode("Row 01")))).toBe(false);
  const folders = liveStep("files-scroll", 0, folderList(60, 5, 20, 250));
  const shown = "Files\nVisible controls include Files options, Parent folder, Internal storage, Open folder in position 61, Open folder in position 62, Open folder in position 63.";
  expect(folders.reply.test(shown)).toBe(true);
  expect(folders.after(folderList(60, 5, 20, 250, true))).toBe(true);
  expect(() => liveStep("files-scroll", 0, folderList(61, 4, 20, 250, true))).toThrow("fully visible");
  expect(folders.reply.test(shown + " Row 61")).toBe(false);
  expect(folders.reply.test(shown + " Open folder in position 1.")).toBe(false);
  for (const stale of [59, 60, 64]) {
    expect(folders.reply.test(shown.replace("Parent folder,", "Parent folder, Open folder in position " + stale + ","))).toBe(false);
  }
  expect(folders.reply.test(shown.replace(", Open folder in position 62", ""))).toBe(false);
  const child = (label: string) => liveUi("ai.alphacompute.native.files", liveNode(label) + liveNode("Parent folder") + liveNode("Empty folder"));
  expect(liveStep("files-scroll", 1).after(child("Row 61"))).toBe(true);
  expect(liveStep("files-scroll", 1).after(child("Row 62"))).toBe(false);
  const trail = liveStep("files-breadcrumbs", 1);
  const path = "Files\nVisible controls include Files options, Parent folder, Internal storage, Open breadcrumb in position 2.";
  expect(trail.reply.test(path)).toBe(true);
  for (const label of ["Row 01", "AlphaRows5594", "Open breadcrumb in position 3", "Open folder in position 2"]) {
    expect(trail.reply.test(path.replace("Open breadcrumb in position 2", label))).toBe(false);
  }
  const root = liveStep("files-breadcrumbs");
  const preview = liveStep("files-preview", 0);
  const sampleRow = (name: string, y: number) => `<node bounds="[0,${y}][540,${y + 90}]" enabled="true" clickable="true">`
    + `<node bounds="[20,${y}][80,${y + 60}]" content-desc="${name}" clickable="false"/>`
    + `<node bounds="[100,${y}][500,${y + 30}]" text="${name}" clickable="false"/>`
    + `<node bounds="[100,${y + 30}][500,${y + 60}]" text="868 B · Dec 7, 2026" clickable="false"/></node>`;
  const samples = (first: string, second: string, top: number) => liveUi(pkg,
    ["Parent folder", "Files options", "AlphaPreviews5594", "Internal storage"].map((name) => liveNode(name)).join("")
      + sampleRow(first, 280) + sampleRow(second, 370), undefined,
    { window: { top, bottom: top + 100, left: 0, right: 540 }, density: 1.375 });
  expect(preview.after(samples("AlphaPages5594.pdf", "BetaIcon5594.png", 500))).toBe(true);
  expect(preview.after(samples("BetaIcon5594.png", "AlphaPages5594.pdf", 500))).toBe(false);
  expect(preview.after(samples("AlphaPages5594.pdf", "BetaIcon5594.png", 395))).toBe(false);
  const previewList = "Files\nVisible controls include Files options, Parent folder, Internal storage, Open PDF in position 1, Open image in position 2.";
  expect(preview.reply.test(previewList)).toBe(true);
  expect(preview.reply.test(previewList.replace("PDF", "AlphaPages5594.pdf"))).toBe(false);
  const filePage = (page: number, file = "AlphaPages5594.pdf") => liveUi(pkg,
    ["Close preview", "File actions", file, "Previous page", "Next page", "Page " + page + " of 2"].map((label) => liveNode(label)).join(""));
  expect(liveStep("files-preview", 1).after(filePage(1))).toBe(true);
  expect(liveStep("files-preview", 2).after(filePage(1))).toBe(false);
  expect(liveStep("files-preview", 2).after(filePage(2))).toBe(true);
  expect(liveStep("files-preview", 6).after(filePage(2, "Other.pdf"))).toBe(false);
  expect(liveStep("files-preview", 6).after(filePage(1))).toBe(false);
  const info = liveStep("files-preview", 5);
  expect(info.reply.test("File details\nVisible controls include Close, Rename, Delete.")).toBe(true);
  expect(info.reply.test("File details\nVisible controls include Close, AlphaPages5594.pdf.")).toBe(false);
  const media = (labels: string[]) => liveUi(pkg, labels.map((label) => liveNode(label)).join(""));
  const icon = "BetaIcon5594.png";
  const loading = ["Close preview", "File actions", icon];
  const image = liveStep("files-media", 2);
  expect(image.after(media(loading))).toBe(false);
  expect(image.after(media([...loading, icon]))).toBe(true);
  expect(image.reply.test("File preview\nVisible controls include Close preview, File actions, " + icon + ".")).toBe(false);
  const imageDetails = liveStep("files-media", 5);
  const metadata = [icon, "Location", "Internal storage › AlphaPreviews5594", "Close", "Type"];
  expect(imageDetails.after(media([...metadata, "Image"]))).toBe(true);
  expect(imageDetails.after(media([...metadata, "PDF"]))).toBe(false);
  expect(liveStep("files-media", 6).after(media([...loading, icon, "Details"]))).toBe(false);
  const previousPage = liveStep("files-media", 10);
  expect(previousPage.after(filePage(2))).toBe(false);
  expect(previousPage.after(filePage(1))).toBe(true);
  expect(root.after(folderList(1, 3, 0, 108))).toBe(false);
  expect(root.after(liveUi(pkg, liveNode("All files") + liveNode("Internal storage") + liveNode("Files options")))).toBe(true);
  const rename = (text: string, label = "Name") => liveUi(pkg, liveNode("Rename") + liveNode("Cancel")
    + liveNode(text, `content-desc="${label}" enabled="true"`, "EditText"));
  const readRename = liveStep("files-rename", 0);
  const pdfName = liveStep("files-preview", 8);
  expect(pdfName.after(rename("AlphaPages5594.pdf"))).toBe(true);
  expect(pdfName.after(rename("Other.pdf"))).toBe(false);
  const resumePdf = liveStep("files-preview", 11);
  expect(resumePdf.after(filePage(2))).toBe(true);
  expect(resumePdf.after(filePage(1))).toBe(false);
  expect(readRename.reply.test("Rename\nVisible controls include Name, Cancel.")).toBe(true);
  expect(readRename.reply.test("Rename\nVisible controls include Name, Cancel, Rename.")).toBe(false);
  expect(readRename.after(rename("Row 01"))).toBe(true);
  const changeName = liveStep("files-rename", 1);
  expect(changeName.after(rename("Row 01"))).toBe(false);
  expect(changeName.after(rename("Orchard", "Folder name"))).toBe(false);
  expect(changeName.after(rename("Orchard"))).toBe(true);
  const name = fieldCaption("Name");
  const dialogWith = (field: string) => liveUi(pkg, liveNode("Rename") + liveNode("Cancel") + field);
  expect(readRename.after(dialogWith(nestedField(name, "Row 01")))).toBe(true);
  expect(changeName.after(dialogWith(nestedField(name, "Orchard")))).toBe(true);
  for (const field of [nestedField(name + name, "Orchard"), nestedField(fieldCaption("Folder name"), "Orchard"),
    liveField("", "Orchard") + name, nestedField(name.replace("12,16", "11,16"), "Orchard")]) {
    expect(changeName.after(dialogWith(field))).toBe(false);
  }
  const selection = (...marked: string[]) => liveUi(pkg, liveNode(`${marked.length} selected`) + (marked.length === 1 ? liveNode("Details") : "") + liveNode("Cancel selection")
    + ["Row 01", "Row 02"].map((row) => `<node clickable="true" checkable="true" checked="${marked.includes(row)}" enabled="true">`
      + liveNode(row, 'enabled="true" clickable="false"') + "</node>").join(""));
  const selected = selection("Row 01");
  const restored = liveStep("files-rename", 2);
  expect(restored.after(selected)).toBe(true);
  expect(restored.after(selection("Row 02"))).toBe(false);
  expect(restored.after(rename("Orchard"))).toBe(false);
  expect(restored.after(folderList(1, 3, 0, 109))).toBe(false);
  expect(liveStep("files-rename").after(selected)).toBe(false);
  expect(liveStep("files-rename").after(folderList(1, 3, 0, 109))).toBe(true);
  const details = (row: string) => liveUi(pkg, [row, "Location", "Internal storage › AlphaRows5594", "Close", "Rename"].map((label) => liveNode(label)).join(""));
  const readDetails = liveStep("files-selection", 2);
  expect(readDetails.after(details("Row 01"))).toBe(true);
  expect(readDetails.after(details("Row 02"))).toBe(false);
  expect(readDetails.reply.test("File details\nVisible controls include Close, Rename, Row 01.")).toBe(false);
  expect(liveStep("files-selection", 3).after(selected)).toBe(true);
  const opening = liveStep("files-selection", 0);
  const selectionSummary = "File selection\nVisible controls include Cancel selection, Select all, Details, Toggle item in position 1, Toggle item in position 2";
  expect(opening.reply.test(selectionSummary + ".")).toBe(true);
  expect(opening.reply.test(selectionSummary + ", Row 01.")).toBe(false);
  const bothFolders = selection("Row 01", "Row 02");
  const markSecond = liveStep("files-selection", 4);
  expect(markSecond.after(selected)).toBe(false);
  expect(markSecond.after(bothFolders)).toBe(true);
  const unmarkFirst = liveStep("files-selection", 5);
  expect(unmarkFirst.after(selected)).toBe(false);
  expect(unmarkFirst.after(bothFolders)).toBe(false);
  expect(unmarkFirst.after(selection("Row 02"))).toBe(true);
  expect(liveStep("files-selection").after(folderList(1, 3, 0, 109))).toBe(true);
  const callIcon = '<node class="android.view.View" bounds="[2,4][12,16]" content-desc="Place call" enabled="true" clickable="false"/>';
  const call = (enabled: string, caption = callIcon) =>
    `<node class="android.view.View" bounds="[1,2][19,20]" clickable="true" ${enabled}>`
    + caption + liveNode("", 'enabled="true" clickable="false"', "Button") + "</node>";
  const off = call('enabled="false"');
  const on = call('enabled="true"');
  const dial = (readout: string, control: string, extra = "") => liveUi("ai.alphacompute.native.phone",
    ["*", "#", "2"].map((label) => liveNode(label)).join("") + control
    + liveNode(readout, 'enabled="true" clickable="false"', "HorizontalScrollView") + extra);
  const erase = liveNode("", 'content-desc="Backspace" enabled="true" clickable="true"', "Button");
  const dialed = liveStep("phone-keypad", 2);
  const cleared = liveStep("phone-keypad", 3);
  expect(dialed.after(dial("2", on, erase))).toBe(true);
  expect(cleared.after(dial("", off))).toBe(true);
  expect(dialed.after(dial("", on, erase + liveNode("2")))).toBe(false);
  expect(dialed.after(dial("2", off, erase))).toBe(false);
  expect(dialed.after(dial("2", on))).toBe(false);
  expect(cleared.after(dial("9", off))).toBe(false);
  for (const unknown of [call(""), callIcon, on + off, call('enabled="false"', callIcon + liveNode("Other"))]) {
    expect(cleared.after(dial("", unknown))).toBe(false);
    expect(dialed.after(dial("2", unknown, erase))).toBe(false);
  }
  expect(cleared.after(dial("", on))).toBe(false);
  const pass = (title: string) => liveUi("ai.alphacompute.native.wallet", liveNode("Add to Passes") + liveNode("Close add pass")
    + liveNode("Pass title") + liveField("", title));
  expect(liveStep("wallet-sections", 3).after(pass("Existing title"))).toBe(false);
  expect(liveStep("wallet-sections", 3).after(pass(""))).toBe(true);
  const passes = liveStep("wallet-sections", 1);
  expect(liveUi(core, liveField("Message Alpha", "Press Passes &amp; Cards")).field?.text).toBe(passes.prompt);
  expect(liveUi(core, liveField("Message Alpha", "&amp;#10;")).field?.text).toBe("&#10;");
  expect(passes.after(liveUi("ai.alphacompute.native.wallet", liveNode("Crypto")
    + liveNode("", 'content-desc="Passes &amp; Cards"') + liveNode("Add pass") + liveNode("No passes yet")))).toBe(true);
  const contact = (phone: boolean, email: boolean, bottom = 993, last = "", dock = 993, below?: string, scrollable = true) => liveUi("ai.alphacompute.native.contacts",
    liveNode("New contact") + liveNode("Cancel") + liveNode("Save") + liveNode("Mobile")
    + liveNode("", `scrollable="${scrollable}"`, "ScrollView").replace("[2,4][12,16]", `[0,225][540,${bottom}]`)
    + ["Name", "Phone", "Second phone (optional)", "Email", "Company", "Job title", "Address", "Notes"].map((label, index) => {
      const base = [335, 440, 628, 733, 921, 1026, 1131, 1250][index] ?? 0;
      if (base - 88 >= bottom) return below === undefined ? "" : liveField("", below).replace("[2,4][12,16]", `[28,${base - 88}][512,${base}]`);
      return liveNode(label) + liveField("", label === "Job title" ? last : "").replace("[2,4][12,16]", `[28,${base - 88}][512,${base}]`);
    }).join("")
    + choice("Phone Mobile", !phone) + choice("Phone Work", phone)
    + choice("Email Personal", !email) + choice("Email Work", email), undefined,
    { window: { left: 192, top: dock, right: 347, bottom: dock + 86 }, density: 1.375 });
  expect(liveStep("contacts-types", 0).after(contact(false, false, 1167))).toBe(false);
  expect(liveStep("contacts-draft", 0).after(contact(false, false, 994))).toBe(false);
  expect(liveStep("contacts-draft", 0).after(contact(false, false))).toBe(true);
  const newContact = liveStep("contacts-draft", 0);
  expect(newContact.after(contact(false, false, 1275, "", 1275, undefined, false))).toBe(true);
  expect(newContact.after(contact(false, false, 1275, "", 1250, undefined, false))).toBe(false);
  expect(newContact.after(contact(false, false, 993, "", 993, undefined, false))).toBe(false);
  expect(newContact.after(contact(false, false, 1265, "", 1255))).toBe(true);
  expect(newContact.after(contact(false, false, 1259, "", 1249))).toBe(false);
  expect(liveStep("contacts-types", 2).after(contact(true, false))).toBe(true);
  expect(liveStep("contacts-types", 2).after(contact(false, true))).toBe(false);
  const typed = liveStep("contacts-types", -1, contact(true, true));
  expect(typed.after(contact(true, true))).toBe(true);
  expect(typed.after(contact(true, true, 993, "Existing title"))).toBe(false);
  const listing = "New contact\nVisible controls include Name, Phone, Second phone (optional), Email, Company, Phone Mobile, Phone Home, Phone Work (selected), Phone Other, Email Personal, Email Work (selected), Email Other, Cancel.";
  expect(typed.reply.test(listing)).toBe(true);
  expect(typed.reply.test(listing.replace("Company,", "Company, Job title,"))).toBe(false);
  expect(typed.reply.test(listing.replace("Company, ", ""))).toBe(false);
  const clipped = liveStep("contacts-types", -1, contact(true, true, 1100, "", 1100, ""));
  expect(clipped.reply.test(listing.replace("Company,", "Company, Job title,"))).toBe(true);
  expect(clipped.reply.test(listing.replace("Company,", "Company, Job title, Address,"))).toBe(false);
  expect(clipped.after(contact(true, true, 1100, "", 1100, "Private notes"))).toBe(false);
  const tall = liveStep("contacts-types", -1, contact(true, true, 1275, "", 1275));
  expect(tall.reply.test(listing.replace("Company,", "Company, Job title, Address, Notes,"))).toBe(true);
  expect(tall.reply.test(listing)).toBe(false);
  const clip = (time: string, playing = false) => liveUi("ai.alphacompute.native.photos",
    ["AlphaSeekLab5594.mp4", "Close video", "Video position", playing ? "Pause" : "Play", time, "0:12"]
      .map((name) => liveNode(name)).join(""));
  const position = liveStep("photos-seek", 1);
  expect(position.after(clip("0:08"))).toBe(true);
  expect(position.after(clip("0:08", true))).toBe(false);
  expect(position.after(clip("0:01"))).toBe(false);
  expect(liveStep("photos-seek", 2).after(clip("0:01"))).toBe(true);
  const viewer = liveStep("photos-seek", 0).reply;
  expect(viewer.test("Video viewer\nVisible controls include Close video, Play, Video position.")).toBe(true);
  expect(viewer.test("Photo viewer\nVisible controls include Close photo, Play, Video position.")).toBe(false);
  expect(viewer.test("Video viewer\nVisible controls include Close video, Play, Video position, AlphaSeekLab5594.mp4.")).toBe(false);
  const gallery = (...names: string[]) => liveUi("ai.alphacompute.native.photos", names.map((name) => liveNode(name)).join(""));
  const albums = Array.from({ length: 18 }, (_, index) => "Row" + String(18 - index).padStart(2, "0"));
  const albumList = "Albums\nVisible controls include Photos tools, Library, Videos, "
    + albums.map((_, i) => "Open album in position " + (i + 1)).join(", ") + ".";
  const readAlbums = liveStep("photos-dense", 1);
  expect(readAlbums.reply.test(albumList)).toBe(true);
  expect(readAlbums.reply.test(albumList.replace("Open album in position 17, ", ""))).toBe(false);
  expect(readAlbums.reply.test(albumList.replace("position 17", "position 17 Row02"))).toBe(false);
  const openAlbum = liveStep("photos-dense", 2, gallery("Albums", ...albums));
  expect(openAlbum.after(gallery("Back to albums", "Row02", "Tile02.png"))).toBe(true);
  expect(openAlbum.after(gallery("Back to albums", "Row17", "Tile17.png"))).toBe(false);
  expect(openAlbum.after(gallery("Back to albums", "Row02", "Tile17.png"))).toBe(false);
  const current = (nodes: string) => liveUi("ai.alphacompute.native.clock", liveNode("Add city") + liveNode("London") + nodes);
  const picker = current(liveField("Search cities", "London") + liveNode("Close add city") + liveNode("Clear search"));
  const fields = liveStep("clock-city", 5);
  expect(fields.after(picker)).toBe(true);
  expect(fields.reply.test("Add city is open in Clock. Field “Search cities”.")).toBe(true);
  expect(fields.reply.test("Add city is open in Clock. Field “Search cities”. London")).toBe(false);
  expect(result.after(picker)).toBe(true);
  const tokyo = liveStep("clock-city", 7);
  const changed = liveUi("ai.alphacompute.native.clock", liveNode("Add city") + liveNode("Tokyo")
    + liveField("Search cities", "Tokyo") + liveNode("Close add city") + liveNode("Clear search"));
  expect([tokyo.after(picker), tokyo.after(changed)]).toEqual([false, true]);
  const london = liveStep("clock-city");
  expect([london.after(changed), london.after(picker)]).toEqual([false, true]);
  expect(result.reply.test("Add city\n\nVisible controls include Search cities, Add city in result position 10.")).toBe(false);
  expect(result.reply.test("Add city\n\nVisible controls include Search cities, Add city in result position 1.")).toBe(true);
  expect(city.after(picker)).toBe(false);
  expect(city.after(current(liveNode("Paris options")))).toBe(false);
  expect(city.after(current(liveNode("London options")))).toBe(true);
  const pinned = liveStep("clock-pin", 8);
  expect(pinned.reply.test("World Clock\nVisible controls include Add city, City options in position 1.")).toBe(true);
  expect(pinned.reply.test("Visible controls include City options in position 10.")).toBe(false);
  expect(pinned.reply.test("Visible controls include City options in position 1, London options.")).toBe(false);
  const opened = liveUi("ai.alphacompute.native.clock", liveNode("Remove"));
  const openOptions = liveStep("clock-pin", 9);
  expect(openOptions.after(current(liveNode("London options")))).toBe(false);
  expect(openOptions.after(opened)).toBe(true);
  const heading = liveStep("clock-pin", 10);
  expect(heading.after(opened)).toBe(true);
  expect(heading.reply.test("City options")).toBe(true);
  expect(heading.reply.test("City options\nVisible controls include Remove.")).toBe(false);
  const cityMenu = liveStep("clock-pin");
  expect(cityMenu.after(opened)).toBe(true);
  expect(cityMenu.after(current(liveNode("London options")))).toBe(false);
  expect(cityMenu.reply.test("City options is open.")).toBe(true);
  expect(cityMenu.reply.test("London options is open.")).toBe(false);
  const clockReply = stableReply(step);
  const options = liveStep("notes-trash", 0);
  const change = stableReply(options);
  const expired = (prompt: string) => liveAnswer(liveNode(prompt) + liveNode("I couldn’t start that action because the screen changed or expired."));
  expect(change.observe(expired("Press New note"), idleSheet)).toBeUndefined();
  expect(change.observe(expired(options.prompt), idleSheet)).toBeUndefined();
  expect(change.observe(expired(options.prompt), overlayState("mode=SHEET turnInFlight=true"))).toBeUndefined();
  expect(change.observe(expired(options.prompt), idleSheet)).toBeUndefined();
  expect(() => change.observe(expired(options.prompt), idleSheet)).toThrow("No retry");
  const unavailable = (prompt: string) => liveAnswer(liveNode(prompt) + liveNode("I couldn’t see the active app screen. Reopen Ask Alpha and try again."));
  const resume = liveStep("clock-countdowns", 1);
  const action = stableReply(resume);
  expect(action.observe(unavailable(resume.prompt), idleSheet)).toBeUndefined();
  expect(action.observe(unavailable("Press Alarms"), idleSheet)).toBeUndefined();
  expect(action.observe(unavailable(resume.prompt), idleSheet)).toBeUndefined();
  expect(action.observe(expired(resume.prompt), idleSheet)).toBeUndefined();
  expect(action.observe(unavailable(resume.prompt), idleSheet)).toBeUndefined();
  expect(() => action.observe(unavailable(resume.prompt), idleSheet)).toThrow("Core could not see the active app screen. No retry");
  const preset = liveStep("workflows-schedule", 3);
  const selectPreset = stableReply(preset);
  const missing = liveAnswer(liveNode(preset.prompt) + liveNode("That control isn’t available to Ask Alpha on this screen."));
  expect(selectPreset.observe(missing, idleSheet)).toBeUndefined();
  expect(() => selectPreset.observe(missing, idleSheet)).toThrow("Core could not use the requested control on this screen. No retry");
  const unlinked = liveStep("telegram-unlinked", 0);
  const withheld = stableReply(unlinked);
  expect(withheld.observe(unavailable(unlinked.prompt), idleSheet)).toBeUndefined();
  expect(withheld.observe(unavailable(unlinked.prompt), idleSheet)).toBeDefined();
  const day = liveStep("calendar-events", 0);
  const reading = stableReply(day);
  const half = overlayState("mode=SHEET sheetDetent=HALF turnInFlight=false");
  const controls = liveNode("Calendar day\n\nVisible controls include Open month picker, New event, Open event in position 1.");
  expect(reading.observe(liveAnswer(controls), half)).toBeUndefined();
  expect(reading.needsSpace).toBe(true);
  expect(reading.observe(liveAnswer(liveNode("Another question") + controls), half)).toBeUndefined();
  expect(reading.needsSpace).toBe(false);
  const whole = liveAnswer(liveNode(day.prompt) + controls);
  expect(reading.observe(whole, idleSheet)).toBeUndefined();
  expect(reading.observe(whole, idleSheet)).toBeDefined();
  const answer = (suffix: string) => liveAnswer(liveNode(step.prompt) + liveNode("Add city is open in Clock. " + suffix));
  const exact = answer("Field “Search cities”.");
  const reopened = (bottom: number, later = "") => liveUi(core,
    liveNode("Ask Alpha messages", "", "ScrollView").replace("[2,4][12,16]", "[22,419][518,841]")
    + liveNode("Done.").replace("[2,4][12,16]", `[64,${bottom - 28}][485,${bottom}]`) + later
    + liveNode("Add attachment").replace("[2,4][12,16]", "[30,663][85,718]")
    + liveField("Message Alpha", "Press Email Work").replace("[2,4][12,16]", "[85,668][444,712]"));
  const previous = liveStep("contacts-types", 2).reply;
  expect(reopened(802).showsReplyEnd(previous)).toBe(false);
  expect(reopened(639).showsReplyEnd(previous)).toBe(true);
  expect(reopened(639, liveNode("Stopped.")).showsReplyEnd(previous)).toBe(false);
  for (const dump of ["mode=SHEET turnInFlight=true", "mode=SHEET", "mode=SHEET turnInFlight=unknown", "mode=PILL turnInFlight=false"]) {
    expect(clockReply.observe(exact, idleSheet)).toBeUndefined();
    expect(clockReply.observe(exact, overlayState(dump))).toBeUndefined();
  }
  const superseded = liveAnswer(liveNode(step.prompt) + liveNode("Add city is open in Clock. Field “Search cities”.") + liveNode("Stopped."));
  expect(clockReply.observe(superseded, idleSheet)).toBeUndefined();
  expect(clockReply.observe(superseded, idleSheet)).toBeUndefined();
  expect(clockReply.observe(answer("Field"), idleSheet)).toBeUndefined();
  expect(clockReply.observe(answer('Field "Search cities".'), idleSheet)).toBeUndefined();
  expect(clockReply.observe(exact, idleSheet)).toBeUndefined();
  expect(clockReply.observe(exact, idleSheet)).toMatchObject({ description: "Minimize chat" });
  const privateReply = stableReply(liveStep("assistant-draft"));
  expect(() => privateReply.observe(liveAnswer(liveNode("Other", 'content-desc="Morning"')), overlayState("mode=SHEET turnInFlight=true"))).toThrow("echoed");
  const disclosure = liveNode("Alpha Cloud", `resource-id="${core}:id/alpha_overlay_inference_notice"`);
  const receipt = liveAnswer(liveNode("Filled Message Alpha in the Assistant app.") + disclosure);
  expect(privateReply.observe(receipt, idleSheet)).toBeUndefined();
  expect(privateReply.observe(receipt, idleSheet)).toBeDefined();
  const address = liveStep("browser-address", 2);
  const privateValues = new Set<string>();
  const filled = stableReply(address, privateValues);
  const done = (prompt: string) => liveAnswer(liveNode(prompt) + liveNode("Done."));
  expect(() => filled.observe(done(address.prompt), idleSheet)).toThrow("echoed");
  expect(filled.observe(done("Press Edit address"), idleSheet)).toBeUndefined();
  expect(filled.observe(done("Press Edit address"), idleSheet)).toBeUndefined();
  expect(filled.observe(done("Fill Address"), idleSheet)).toBeUndefined();
  expect(filled.observe(done("Fill Address"), idleSheet)).toBeDefined();
  const browser = (value: string) => liveUi("ai.alphacompute.native.browser", liveNode("Address")
    + liveField("", value) + liveNode("Cancel editing") + liveNode("Clear address"));
  expect(address.after(browser("orchid.invalid"))).toBe(true);
  expect(address.after(browser("other.invalid"))).toBe(false);
  const followUp = liveStep("browser-address", 3);
  const readAddress = followUp.reply;
  const readingAgain = stableReply(followUp, privateValues);
  const summary = liveNode(followUp.prompt) + liveNode("Edit address&#10;Visible controls include Clear address, Cancel editing, Address.");
  const leaked = liveAnswer(liveNode("Prior reply", 'content-desc="Found orchid.invalid"') + summary);
  expect(() => readingAgain.checked(leaked)).toThrow("echoed");
  expect(() => readingAgain.observe(leaked, idleSheet)).toThrow("echoed");
  expect(readingAgain.observe(liveAnswer(summary), idleSheet)).toBeUndefined();
  expect(readingAgain.observe(liveAnswer(summary), idleSheet)).toBeDefined();
  expect(readAddress.test("Edit address\nVisible controls include Clear address, Cancel editing, Address.")).toBe(true);
  expect(readAddress.test("Edit address\nVisible controls include Clear address, Cancel editing.")).toBe(false);
  expect(readAddress.test("Edit address\nVisible controls include Address, Clear address, Cancel editing. orchid.invalid")).toBe(false);
  const library = (...visible: string[]) => liveUi("ai.alphacompute.native.browser",
    ["Back to page", "Bookmarks", "History", "Downloads", ...visible].map((text) => liveNode(text)).join(""));
  const openMenu = liveStep("browser-library", 1);
  const closedMenu = liveStep("browser-library", 3);
  const bookmarks = liveStep("browser-library", 4);
  const history = liveStep("browser-library", 6);
  const menuWindow = liveUi("ai.alphacompute.native.browser", liveNode("Close menu") + liveNode("Library"));
  const afterMenu = liveUi(core, liveNode("Ask Alpha sheet") + liveNode(openMenu.prompt) + liveNode("Browser menu is open.")
    + liveNode("Talk") + liveNode("", 'content-desc="Message Alpha" enabled="true" focused="true"', "EditText"));
  expect(liveDraft(afterMenu, openMenu.prompt, "")).toBeUndefined();
  expect(liveDraft(afterMenu, closedMenu.prompt, "")).toBe(afterMenu);
  expect(openMenu.after(menuWindow)).toBe(true);
  expect(openMenu.after(library("No bookmarks"))).toBe(false);
  expect(closedMenu.after(menuWindow)).toBe(false);
  expect(closedMenu.after(library("No bookmarks"))).toBe(true);
  expect(openMenu.reply.test("Browser menu is open.")).toBe(true);
  expect(closedMenu.reply.test("Browser menu is open.")).toBe(false);
  expect(bookmarks.after(library("No bookmarks"))).toBe(true);
  expect(history.after(library("No bookmarks"))).toBe(false);
  expect(history.after(library("No history", "Clear history"))).toBe(true);
  for (const other of ["No bookmarks", "Retry", "Reset browser data", "Remove from history", "Remove bookmark"]) {
    const covered = library("No history", "Clear history", other);
    expect(bookmarks.after(covered)).toBe(false);
    expect(history.after(covered)).toBe(false);
  }
  expect(history.reply.test("History\nVisible controls include Back to page, Bookmarks, History, Clear history.")).toBe(false);
  expect(history.reply.test("Bookmarks\nVisible controls include Back to page, Bookmarks, History.")).toBe(false);
});

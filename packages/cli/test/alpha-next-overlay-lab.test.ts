// spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
// spec/app/voice/index.md, "Story: Go where the conversation takes me"
import { expect, test, vi } from "vitest";
import { PIXEL_NATIVE_SUITE_ENTRIES } from "../src/commands/pixel-native-suite.ts";
import { initialBlocker, liveJourneys, overlayState, parseLiveWindow, stableReply } from "../src/commands/qa/native.ts";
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

async function rejectedRun(fixture: ReturnType<typeof lab>) {
  const result = await exercise(fixture);
  expect(result.ok).toBe(false);
  const { stages } = result.data as { stages: unknown[] };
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

test("Back dismisses the keyboard, full-height sheet and detent without sending Back into the underlying app", async () => {
  const fixture = lab(true, true, false, 3);
  const result = await exercise(fixture);
  expect(result.ok, JSON.stringify(result)).toBe(true);
  expect(fixture.actions.filter(action => action === "KEYCODE_BACK")).toHaveLength(9);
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
  const stages = await rejectedRun(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "screen-denied", status: "failed" }));
  expect(stages).toContainEqual(expect.objectContaining({ stage: "restore-consent", status: "passed" }));
  expect(fixture.actions).not.toContain("50");
  expect(fixture.restored()).toBe(true);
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

test("an unconfigured resident blocks microphone input and prevents a false acceptance report", async () => {
  const fixture = lab(false, false);
  const stages = await rejectedRun(fixture);
  expect(stages).toContainEqual(expect.objectContaining({ stage: "voice-cross-app", status: "blocked" }));
  expect(fixture.actions).not.toContain("50");
  expect(fixture.restored()).toBe(true);
});

function liveNode(text: string, attrs = "", kind = "TextView") {
  return `<node class="android.widget.${kind}" bounds="[2,4][12,16]" text="${text.replaceAll('"', "&quot;")}" ${attrs}/>`;
}

function liveUi(pkg: string, nodes: string, review?: { title: string; detail: string }) {
  const xml = "<hierarchy>" + nodes.replaceAll("<node ", `<node package="${pkg}" `) + "</hierarchy>";
  const parsed = parseLiveWindow(xml, pkg, review);
  if (!parsed) throw new Error("Expected a usable window");
  return parsed;
}

function liveStep(id: string, index = -1) {
  const step = liveJourneys.find((entry) => entry.id === "live-" + id)?.steps.at(index);
  if (!step) throw new Error("Missing live step");
  return step;
}

const liveField = (label: string, text = "") => liveNode(text, `content-desc="${label}" enabled="true"`, "EditText");
const liveAnswer = (messages: string) => liveUi(core, liveNode("Ask Alpha sheet") + liveNode("Talk")
  + liveNode("Ask Alpha messages") + messages + liveNode("Add attachment") + liveField("Message Alpha")
  + liveNode("", `content-desc="Minimize chat" enabled="true" clickable="true" resource-id="${core}:id/alpha_overlay_minimize"`, "ImageButton"));
const idleSheet = overlayState("mode=SHEET turnInFlight=false");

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
      expect(() => beforeFill.after(saved)).toThrow(expect.objectContaining({
        message: expect.not.stringMatching(/Alex|12345|Private draft/),
      }));
    }
  }
  expect(messages.after(dialog(compose))).toBe(true);
  expect(messages.after(dialog(container(true, caption)))).toBe(false);
  expect(messages.after(dialog(container(false, "") + caption))).toBe(false);
  expect(messages.after(dialog(container(false, container(true, caption))))).toBe(false);
  expect(messages.after(dialog(compose + caption))).toBe(false);
  for (const choice of [liveNode("Start"), liveNode("Continue"), liveNode("Continue", 'enabled="true"', "Button"), disabled + disabled]) {
    expect(messages.after(dialog(choice))).toBe(false);
  }
  expect(messages.after(dialog(disabled, { number: "12345" }))).toBe(false);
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

test('live journeys distinguish missing Files access and the opposite map style from failed actions (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
  const files = (nodes: string) => liveUi("ai.alphacompute.native.files", nodes);
  const access = liveNode("Choose what Files can open");
  expect(initialBlocker("Files", files(access))).toBeUndefined();
  expect(initialBlocker("Files", files(access + liveNode("Allow all files access")))).toContain("access screen");
  expect(initialBlocker("Files", files(liveNode("Files tools") + liveNode("Internal storage")))).toBeUndefined();
  const map = (next: string, search = "") => liveUi("ai.alphacompute.native.maps",
    liveField("Search", search) + liveNode("Zoom in") + liveNode("Zoom out") + liveNode(next));
  expect(initialBlocker("Maps", map("Dark map"))).toContain("light style");
  expect(initialBlocker("Maps", map("Dark map", "Paris"))).toBeUndefined();
  expect(initialBlocker("Maps", map("Light map"))).toBeUndefined();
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
});

test('live replies settle only on repeated idle answers and keep private drafts withheld (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
  const step = liveStep("clock-city", 3);
  const clockReply = stableReply(step);
  const answer = (suffix: string) => liveAnswer(liveNode(step.prompt) + liveNode("Add city is open in Clock. " + suffix));
  const exact = answer("Field “Search cities”.");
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
  const disclosure = liveNode("Using Alpha Cloud", `resource-id="${core}:id/alpha_overlay_inference_notice"`);
  const receipt = liveAnswer(liveNode("Filled Message Alpha in the Assistant app.") + disclosure);
  expect(privateReply.observe(receipt, idleSheet)).toBeUndefined();
  expect(privateReply.observe(receipt, idleSheet)).toBeDefined();
});

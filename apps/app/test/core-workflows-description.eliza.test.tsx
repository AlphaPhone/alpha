// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { elizaOwner, mountCoreScreen, onScreen } from "./eliza/conversation.ts";

const workflowResident = elizaOwner("core-workflows-description");

it('Fills the description and reads public choices without exposing private fields (spec/app/workflows/generate.md, "Story: Close the prompt"; spec/app/workflows/clock.md, "Repeat days are offered only on a phone that carries them to Clock"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = workflowResident();
  const label = "What should it do?";
  const privatePrompt = "Only the owner sees this prompt";
  const value = "Keep the supplied text in the draft";
  const text = `Fill ${label} with ${value}`;
  let lease: string = crypto.randomUUID();
  let draft = privatePrompt;
  const toggle = (label: string, value: "on" | "off") => ({ role: "toggle", label, value });
  const selected = (label: string) => ({ role: "option", label, value: "selected" });
  const screens = [
    {
      view: "reminders", layer: "reminders-list", question: "Which day is on for the quick reminder?", answer: "Tomorrow is on.",
      shown: [toggle("Today", "off"), toggle("Tomorrow", "on")],
      redacted: [{ role: "field", label: "New reminder...", value: "Private reminder" }, toggle("Later", "on")],
    },
    {
      view: "workflows", layer: "workflows-clock-alarms", question: "Which days repeat in this Clock draft?", answer: "Monday is selected.",
      shown: [toggle("Repeat on Mon", "on"), toggle("Repeat on Tue", "off")],
      redacted: [{ role: "field", label: "Alarm time", value: "08:25" }, { role: "field", label: "Alarm label", value: "Private Clock text" },
        toggle("Repeat on Someday", "on")],
    },
    {
      view: "clock", layer: "clock-new-alarm", question: "Is vibration on for the new alarm?", answer: "Vibration is off.",
      shown: [toggle("Repeat on Monday", "on"), toggle("Vibrate", "off")],
      redacted: [toggle("Repeat on Mon", "on"), selected("10m"), { role: "field", label: "Alarm label", value: "Private Clock text" }],
    },
    {
      view: "clock", layer: "clock-edit-alarm", question: "Does this alarm repeat on Sunday?", answer: "Sunday is off.",
      shown: [toggle("Repeat on Sunday", "off"), toggle("Vibrate", "on")],
      redacted: [toggle("Repeat on Someday", "on"), { role: "toggle", label: "Repeat on Friday", value: "selected" }],
    },
    {
      view: "clock", layer: "clock-snooze", question: "How long is the snooze?", answer: "Ten minutes.",
      shown: [selected("10m")], redacted: [selected("25m"), toggle("Vibrate", "on"), { role: "field", label: "5m", value: "selected" }],
    },
    {
      view: "contacts", layer: "contacts-new", question: "Which phone and email types are selected?", answer: "Mobile and work.",
      shown: [selected("Phone Mobile"), selected("Email Work")],
      redacted: [selected("Email Mobile"), { role: "field", label: "Name", value: "Private contact name" }],
    },
    {
      view: "phone", layer: "phone-recents", question: "Which calls am I viewing?", answer: "Missed calls.",
      shown: [selected("Missed")],
      redacted: [selected("Phone Mobile"), { role: "option", label: "All calls", value: "on" }],
    },
  ];
  let reading: typeof screens[number] | undefined;
  let revision = 1;
  const host = await mountCoreScreen(mine, {
    askFirst: false,
    isCurrent: (asked) => asked === lease && (reading !== undefined || draft === privatePrompt),
    getNativeScreen: () => reading ? {
      view: reading.view, layer: reading.layer, revision, lease, controls: [...reading.shown, ...reading.redacted],
      actionable: reading.shown.flatMap(({ role }, index) => role === "toggle" ? [index] : []),
    } : {
      view: "workflows", layer: "workflows-describe-draft", revision: 1, lease, actionable: [0],
      controls: [{ role: "field", label }],
    },
    performNativeScreenAction: (asked) => {
      if (reading || asked.lease !== lease || asked.role !== "field" || asked.label !== label || asked.value === undefined) return { applied: false };
      draft = asked.value;
      return { applied: true };
    },
  });
  try {
    await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "screen_fill", label, value } } }, text);
    await mine.script({ kind: "text", parts: ["[answer] I can do that."] }, text);
    host.turn("workflow-description", text);
    await onScreen(() => expect(host.replies.find(({ kind }) => kind === "finished")?.text).toBe("Done."), 60_000);
    expect(draft).toBe(value);
    const turn = host.exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(text));
    expect(turn?.asked).toContain("workflows-describe-draft");
    expect(turn?.asked).not.toContain(privatePrompt);
    expect(host.exchanges.filter(({ path, status }) => path.endsWith("/receipt") && status === 200)).toHaveLength(1);

    for (const screen of screens) {
      reading = screen;
      revision++;
      lease = crypto.randomUUID();
      const { view, layer, question, answer, shown, redacted } = screen;
      await mine.script({ kind: "text", parts: [`[answer] ${answer}`] }, question);
      host.turn(layer, question);
      await onScreen(() => expect(host.replies.find(({ id, kind }) => id === layer && kind === "finished")?.text)
        .toContain(answer), 60_000);
      const request = host.exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(question));
      const sent: unknown = JSON.parse(request?.asked ?? "{}");
      expect(sent).toMatchObject({ metadata: { screen: { view, layer, revision } } });
      expect(sent).toHaveProperty("metadata.screen.controls", [...shown, ...redacted.map(({ role, label }) => ({ role, label }))]);
      expect(request?.asked).not.toMatch(/08:25|Private Clock text|Private contact name|Private reminder/u);
      expect(request?.asked).not.toContain(lease);
    }
    expect(draft).toBe(value);
    expect(host.exchanges.filter(({ path }) => path.endsWith("/receipt"))).toHaveLength(1);
  } finally {
    host.unplug();
  }
}, 120_000);

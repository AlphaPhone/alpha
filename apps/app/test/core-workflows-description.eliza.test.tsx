// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { elizaOwner, mountCoreScreen, onScreen } from "./eliza/conversation.ts";

const workflowResident = elizaOwner("core-workflows-description");

it('Fills the description and reads the Clock draft without exposing private fields (spec/app/workflows/generate.md, "Story: Close the prompt"; spec/app/workflows/clock.md, "Repeat days are offered only on a phone that carries them to Clock")', async () => {
  const mine = workflowResident();
  const label = "What should it do?";
  const privatePrompt = "Only the owner sees this prompt";
  const value = "Keep the supplied text in the draft";
  const text = `Fill ${label} with ${value}`;
  let lease: string = crypto.randomUUID();
  let draft = privatePrompt;
  let clock = false;
  const clockControls = [
    { role: "toggle", label: "Repeat on Mon", value: "on" },
    { role: "toggle", label: "Repeat on Tue", value: "off" },
    { role: "field", label: "Alarm time", value: "08:25" },
    { role: "field", label: "Alarm label", value: "Private Clock text" },
    { role: "toggle", label: "Repeat on Someday", value: "on" },
  ];
  const host = await mountCoreScreen(mine, {
    askFirst: false,
    isCurrent: (asked) => asked === lease && (clock || draft === privatePrompt),
    getNativeScreen: () => clock ? {
      view: "workflows", layer: "workflows-clock-alarms", revision: 2, lease, actionable: [0, 1], controls: clockControls,
    } : {
      view: "workflows", layer: "workflows-describe-draft", revision: 1, lease, actionable: [0],
      controls: [{ role: "field", label }],
    },
    performNativeScreenAction: (asked) => {
      if (clock || asked.lease !== lease || asked.role !== "field" || asked.label !== label || asked.value === undefined) return { applied: false };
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

    clock = true;
    lease = crypto.randomUUID();
    const describeClock = "Which days repeat in this Clock draft?";
    await mine.script({ kind: "text", parts: ["[answer] Monday is selected."] }, describeClock);
    host.turn("describe-clock", describeClock);
    await onScreen(() => expect(host.replies.find(({ id, kind }) => id === "describe-clock" && kind === "finished")?.text)
      .toContain("Monday is selected."), 60_000);
    const clockTurn = host.exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(describeClock));
    const clockRequest: unknown = JSON.parse(clockTurn?.asked ?? "{}");
    expect(clockRequest).toMatchObject({ metadata: { screen: { view: "workflows", layer: "workflows-clock-alarms", controls: [
      { role: "toggle", label: "Repeat on Mon", value: "on" },
      { role: "toggle", label: "Repeat on Tue", value: "off" },
      { role: "field", label: "Alarm time" },
      { role: "field", label: "Alarm label" },
      { role: "toggle", label: "Repeat on Someday" },
    ] } } });
    expect(clockTurn?.asked).not.toMatch(/08:25|Private Clock text|"Repeat on Someday","value"/u);
    expect(draft).toBe(value);
    expect(host.exchanges.filter(({ path }) => path.endsWith("/receipt"))).toHaveLength(1);
  } finally {
    host.unplug();
  }
}, 120_000);

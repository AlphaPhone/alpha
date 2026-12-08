// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { elizaOwner, mountCoreScreen, onScreen } from "./eliza/conversation.ts";

const workflowResident = elizaOwner("core-workflows-description");

it('Fills the current description without exposing its draft (spec/app/workflows/generate.md, "Story: Close the prompt")', async () => {
  const mine = workflowResident();
  const label = "What should it do?";
  const privatePrompt = "Only the owner sees this prompt";
  const value = "Keep the supplied text in the draft";
  const text = `Fill ${label} with ${value}`;
  const lease = crypto.randomUUID();
  let draft = privatePrompt;
  const host = await mountCoreScreen(mine, {
    askFirst: false,
    isCurrent: (asked) => asked === lease && draft === privatePrompt,
    getNativeScreen: () => ({
      view: "workflows", layer: "workflows-describe-draft", revision: 1, lease, actionable: [0],
      controls: [{ role: "field", label }],
    }),
    performNativeScreenAction: (asked) => {
      if (asked.lease !== lease || asked.role !== "field" || asked.label !== label || asked.value === undefined) return { applied: false };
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
  } finally {
    host.unplug();
  }
}, 120_000);

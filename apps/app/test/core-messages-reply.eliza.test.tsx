// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { elizaOwner, expectCoreReview, mountCoreScreen, onScreen } from "./eliza/conversation.ts";

const resident = elizaOwner("core-messages-reply");

// spec/app/messages/index.md, "Story: Start a new message"
it('Reviews standalone Messages drafts (spec/app/messages/composer.md, "Story: Keep my draft")', async () => {
  const mine = resident();
  let lease = "";
  let layer: "messages-conversation" | "messages-new" = "messages-conversation";
  const actions: unknown[] = [];
  let revision = 1;
  const host = await mountCoreScreen(mine, {
    askFirst: false,
    isCurrent: (shown) => shown === lease,
    getNativeScreen: () => ({
      view: "messages", layer, revision, lease,
      actionable: layer === "messages-new" ? [0, 1, 2] : [0, 1], requiresOwnerReview: [layer === "messages-new" ? 2 : 1],
      controls: [{ role: "button", label: "Back" }, ...(layer === "messages-new" ? [{ role: "field", label: "To" }] : []),
        { role: "field", label: "Message", consequence: "destructive" }],
    }),
    performNativeScreenAction: (asked) => {
      if (asked.lease !== lease || asked.role !== "field" || asked.label !== "Message" || asked.value === undefined) return { applied: false };
      actions.push(asked);
      lease = "";
      return { applied: true };
    },
  });
  try {
    const propose = async (id: string, value: string) => {
      lease = crypto.randomUUID();
      revision = host.replies.length + 1;
      const priorCount = actions.length;
      const text = `Fill the Message with ${value}`;
      await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "screen_fill", label: "Message", value } } }, text);
      await mine.script({ kind: "text", parts: ["[answer] The reply is ready for review."] }, text);
      host.turn(id, text);
      const exact = { lease, role: "field", label: "Message", value };
      await expectCoreReview(host, id);
      expect(host.card()).toMatchObject({ id, title: "Fill “Message”", action: exact });
      expect(actions).toHaveLength(priorCount);
      const turn = host.exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(text));
      expect(turn?.asked).toContain(layer);
      expect(turn?.asked).not.toContain(lease);
      return exact;
    };
    await propose("declined", "Leave this reply empty");
    host.decide(false);
    await onScreen(() => expect(host.replies.find(({ id, kind }) => id === "declined" && kind === "finished")?.text).toBe("Declined."), 60_000);
    const exact = await propose("approved", "Keep the exact reply on my phone");
    host.decide(true);
    await onScreen(() => expect(host.replies.find(({ id, kind }) => id === "approved" && kind === "finished")?.text).toBe("Filled the message draft."), 60_000);
    layer = "messages-new";
    const unaddressed = await propose("new-approved", "Keep this unaddressed draft");
    host.decide(true);
    await onScreen(() => expect(host.replies.find(({ id, kind }) => id === "new-approved" && kind === "finished")?.text).toBe("Filled the message draft."), 60_000);
    expect(actions).toEqual([exact, unaddressed]);
    expect(host.exchanges.filter(({ path, status }) => path.endsWith("/receipt") && status === 200)).toHaveLength(2);
  } finally {
    host.unplug();
  }
}, 120_000);

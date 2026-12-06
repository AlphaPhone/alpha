// @vitest-environment happy-dom
import { ConversationRecord } from "@elizaos/agent";
import { Schema } from "effect";
import { expect, it } from "vitest";
import { attachCoreScreen } from "../src/assistant/core-screen.vibe";
import { fresh } from "../src/platform/preferenceDocuments.vibe";
import { elizaOwner, enrolledPhone, onScreen } from "./eliza/conversation.ts";
import { type Exchange, forward } from "./eliza/forward.ts";
import { plugIn } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";

const resident = elizaOwner("core-messages-reply");

// spec/app/messages/index.md, "Story: Start a new message"
it('Reviews standalone Messages drafts (spec/app/messages/composer.md, "Story: Keep my draft")', async () => {
  const mine = resident();
  const { world } = enrolledPhone();
  const exchanges: Exchange[] = [];
  const agent = forward(mine.agent.origin, mine.agent.token, exchanges);
  const created = await agent(new Request("http://agent.phone/api/conversations", {
    method: "POST", headers: { "content-type": "application/json" }, body: "{}",
  }));
  const { conversation } = Schema.decodeUnknownSync(Schema.Struct({ conversation: ConversationRecord }))(await created.json());
  let sendEvent: ((name: string, value: unknown) => void) | undefined;
  let lease = "";
  let layer: "messages-conversation" | "messages-new" = "messages-conversation";
  let card: { id: string; title: string; detail: string; action?: unknown } | undefined;
  let decide: ((result: { approved: boolean }) => void) | undefined;
  const actions: unknown[] = [];
  const replies: { id: string; kind: string; text?: string }[] = [];
  const unplug = plugIn({
    ...plugins(world, { agent, cloud: forward(mine.cloud.local, mine.key.token) }),
    AlphaPreferences: () => ({ get: async () => ({ found: true, value: JSON.stringify({ ...fresh, askFirst: false }) }) }),
    AlphaCoreScreen: (emit) => {
      sendEvent = emit;
      return {
        ready: async () => undefined,
        current: async ({ lease: shown }: { lease: string }) => ({ current: shown === lease }),
        review: (asked: NonNullable<typeof card>) => new Promise((resolve) => { card = asked; decide = resolve; }),
        reply: async (reply: { id: string; kind: string; text?: string }) => { replies.push(reply); },
      };
    },
    AlphaOverlayHost: () => ({
      getNativeScreen: async () => ({ screen: {
        view: "messages", layer, revision: replies.length + 1, lease,
        actionable: layer === "messages-new" ? [0, 1, 2] : [0, 1], requiresOwnerReview: [layer === "messages-new" ? 2 : 1],
        controls: [{ role: "button", label: "Back" }, ...(layer === "messages-new" ? [{ role: "field", label: "To" }] : []),
          { role: "field", label: "Message", consequence: "destructive" }],
      } }),
      performNativeScreenAction: async (asked: { lease: string; role: string; label: string; value?: string }) => {
        if (asked.lease !== lease || asked.role !== "field" || asked.label !== "Message" || asked.value === undefined) return { applied: false };
        actions.push(asked);
        lease = "";
        return { applied: true };
      },
    }),
  });
  try {
    await attachCoreScreen();
    const propose = async (id: string, value: string) => {
      lease = crypto.randomUUID();
      const priorCount = actions.length;
      const text = `Fill the Message with ${value}`;
      await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "screen_fill", label: "Message", value } } }, text);
      await mine.script({ kind: "text", parts: ["[answer] The reply is ready for review."] }, text);
      sendEvent?.("turn", { id, text, conversation });
      const exact = { lease, role: "field", label: "Message", value };
      await onScreen(() => expect(card).toMatchObject({ id, title: "Fill “Message”", action: exact }), 60_000);
      expect(actions).toHaveLength(priorCount);
      const turn = exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(text));
      expect(turn?.asked).toContain(layer);
      expect(turn?.asked).not.toContain(lease);
      return exact;
    };
    await propose("declined", "Leave this reply empty");
    decide?.({ approved: false });
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "declined" && kind === "finished")?.text).toBe("Declined."), 60_000);
    const exact = await propose("approved", "Keep the exact reply on my phone");
    decide?.({ approved: true });
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "approved" && kind === "finished")?.text).toBe("Filled the message draft."), 60_000);
    layer = "messages-new";
    const unaddressed = await propose("new-approved", "Keep this unaddressed draft");
    decide?.({ approved: true });
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "new-approved" && kind === "finished")?.text).toBe("Filled the message draft."), 60_000);
    expect(actions).toEqual([exact, unaddressed]);
    expect(exchanges.filter(({ path, status }) => path.endsWith("/receipt") && status === 200)).toHaveLength(2);
  } finally {
    unplug();
  }
}, 120_000);

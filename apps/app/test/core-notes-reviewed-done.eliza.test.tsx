// @vitest-environment happy-dom
import { ConversationRecord } from "@elizaos/agent";
import { Schema } from "effect";
import { expect, it } from "vitest";
import { attachCoreScreen } from "../src/assistant/core-screen.vibe";
import { fresh } from "../src/platform/preferenceDocuments.vibe";
import { elizaOwner, enrolledPhone, onScreen } from "./eliza/conversation.ts";
import { forward } from "./eliza/forward.ts";
import { plugIn } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";

const resident = elizaOwner("core-notes-reviewed-done");

it('Approves the current saved checklist Done press (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = resident();
  const { world } = enrolledPhone();
  const agent = forward(mine.agent.origin, mine.agent.token);
  const created = await agent(new Request("http://agent.phone/api/conversations", {
    method: "POST", headers: { "content-type": "application/json" }, body: "{}",
  }));
  const { conversation } = Schema.decodeUnknownSync(Schema.Struct({ conversation: ConversationRecord }))(await created.json());
  let sendEvent: ((name: string, value: unknown) => void) | undefined;
  let approve: ((value: { approved: boolean }) => void) | undefined;
  let card: { id: string; title: string; action?: unknown } | undefined;
  let lease = "";
  let open = true;
  const actions: unknown[] = [];
  const replies: { id: string; kind: string; text?: string }[] = [];
  const unplug = plugIn({
    ...plugins(world, { agent, cloud: forward(mine.cloud.local, mine.key.token) }),
    AlphaPreferences: () => ({ get: async () => ({ found: true, value: JSON.stringify({ ...fresh, askFirst: false }) }) }),
    AlphaCoreScreen: (emit) => {
      sendEvent = emit;
      return {
        ready: async () => undefined,
        current: async (asked: { lease: string }) => ({ current: open && asked.lease === lease }),
        review: (review: NonNullable<typeof card>) => new Promise((resolve) => { card = review; approve = resolve; }),
        reply: async (reply: (typeof replies)[number]) => { replies.push(reply); },
      };
    },
    AlphaOverlayHost: () => ({
      getNativeScreen: async () => ({ screen: open ? {
        view: "notes", layer: "notes-checklist-draft", revision: 1, lease, actionable: [0], requiresOwnerReview: [0],
        controls: [{ role: "button", label: "Done", consequence: "destructive" }],
      } : { view: "notes", layer: "notes-list", revision: 2, lease, controls: [] } }),
      performNativeScreenAction: async (asked: { lease: string; role: string; label: string; value?: string }) => {
        if (!open || asked.lease !== lease || asked.role !== "button" || asked.label !== "Done" || asked.value !== undefined) return { applied: false };
        actions.push(asked);
        open = false;
        lease = "";
        return { applied: true };
      },
    }),
  });
  try {
    await attachCoreScreen();
    for (const approved of [false, true]) {
      const id = approved ? "finish-checklist" : "decline-done";
      const text = approved ? "Press Done in Notes" : "Please press Done in Notes";
      lease = crypto.randomUUID();
      const exact = { lease, role: "button", label: "Done" };
      await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "screen_press", label: "Done" } } }, text);
      await mine.script({ kind: "text", parts: ["[answer] I can close the checklist."] }, text);
      sendEvent?.("turn", { id, text, conversation });
      await onScreen(() => expect(card).toMatchObject({ id, title: "Press “Done”", action: exact }), 60_000);
      expect([open, actions]).toEqual([true, []]);
      approve?.({ approved });
      await onScreen(() => expect(replies.find((reply) => reply.id === id && reply.kind === "finished")).toBeDefined(), 60_000);
      expect([open, actions]).toEqual(approved ? [false, [exact]] : [true, []]);
    }
  } finally {
    unplug();
  }
}, 180_000);

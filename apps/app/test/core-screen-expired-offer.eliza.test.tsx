// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { ConversationRecord } from "@elizaos/agent";
import { Schema } from "effect";
import { attachCoreScreen } from "../src/assistant/core-screen.vibe";
import { elizaOwner, enrolledPhone, onScreen } from "./eliza/conversation.ts";
import { type Exchange, forward } from "./eliza/forward.ts";
import { plugIn } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";

const resident = elizaOwner("core-screen-expired-offer");

async function createConversation(agent: ReturnType<typeof forward>) {
  const created = await agent(new Request("http://agent.phone/api/conversations", {
    method: "POST", headers: { "content-type": "application/json" }, body: "{}",
  }));
  return Schema.decodeUnknownSync(Schema.Struct({ conversation: ConversationRecord }))(await created.json()).conversation;
}

it('Reports expired screen actions and reviews Core cannot show (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = resident();
  const { world } = enrolledPhone();
  const exchanges: Exchange[] = [];
  const route = forward(mine.agent.origin, mine.agent.token, exchanges);
  let lease = crypto.randomUUID();
  let current = true;
  let blocked: "proposal" | "preparation" | "presentation" | undefined;
  const agent: typeof route = async (request) => {
    const response = await route(request);
    if (response.ok && new URL(request.url).pathname === "/api/client-devices/proposals") {
      if (blocked === undefined) current = false;
      if (blocked === "proposal") {
        await response.text();
        return Response.json({ proposals: [] });
      }
    }
    return response;
  };
  const conversation = await createConversation(agent);
  let sendEvent: ((name: string, value: unknown) => void) | undefined;
  let layout = "Grid view";
  const actions: unknown[] = [];
  const preparations: { id: string; lease: string; label: string }[] = [];
  const cards: unknown[] = [];
  const replies: { id: string; kind: string; text?: string }[] = [];
  const unplug = plugIn({
    ...plugins(world, { agent, cloud: forward(mine.cloud.local, mine.key.token) }),
    AlphaCoreScreen: (emit) => {
      sendEvent = emit;
      return {
        ready: () => Promise.resolve(),
        current: ({ lease: requested }: { lease: string }) => Promise.resolve({ current: requested === lease && current }),
        prepare: (requested: (typeof preparations)[number]) => { preparations.push(requested); return Promise.resolve({}); },
        review: (card: unknown) => {
          if (blocked === "presentation") return Promise.reject(new Error("SCREEN_REVIEW_UNAVAILABLE"));
          cards.push(card);
          return Promise.resolve({ approved: false });
        },
        commit: (action: unknown) => { actions.push(action); return Promise.resolve({ applied: false }); },
        reply: (reply: (typeof replies)[number]) => { replies.push(reply); return Promise.resolve(); },
      };
    },
    AlphaOverlayHost: () => ({
      getNativeScreen: () => Promise.resolve({ screen: blocked === undefined ? {
        view: "notes", layer: "notes-list", revision: 1, lease, actionable: [0], controls: [{ role: "button", label: layout }],
      } : blocked === "presentation" ? {
        view: "calendar", layer: "calendar-new-event", revision: 3, lease, actionable: [0], requiresOwnerReview: [0],
        controls: [{ role: "button", label: "Cancel", consequence: "destructive" }],
      } : {
        view: "reminders", layer: "reminders-list-draft", revision: 2, lease, actionable: [], reviewable: [0],
        controls: [{ role: "button", label: "Create list", consequence: "outward" }],
      } }),
      performNativeScreenAction: (action: unknown) => {
        actions.push(action);
        layout = "Single column view";
        return Promise.resolve({ applied: true });
      },
    }),
  });
  try {
    await attachCoreScreen();
    const ask = async (id: string, text: string, label: string, words: string) => {
      await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "screen_press", label } } }, text);
      await mine.script({ kind: "text", parts: [`[answer] ${words}`] }, text);
      sendEvent?.("turn", { id, text, conversation });
      const reply = () => replies.find((reply) => reply.id === id && reply.kind !== "preview");
      await onScreen(() => expect(reply()).toBeDefined(), 60_000);
      return reply();
    };
    const expired = await ask("expired-visit", "Press Grid view", "Grid view", "The layout is ready to change.");
    expect(exchanges.some(({ path, status }) => path === "/api/client-devices/proposals" && status === 200)).toBe(true);
    expect(expired).toMatchObject({ kind: "finished", text: "I couldn’t start that action because the screen changed or expired." });
    expect([layout, actions]).toEqual(["Grid view", []]);

    for (const [issue, text] of [["proposal", "Press Create list"], ["preparation", "Tap Create list"]] as const) {
      blocked = issue;
      current = true;
      lease = crypto.randomUUID();
      const reply = await ask(issue, text, "Create list", "Review pressing “Create list” on your phone.");
      expect(exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(text))?.answered)
        .toMatch(/"awaitingUserInput"\s*:\s*true/u);
      expect(reply).toMatchObject({ kind: "finished", text: "I couldn’t show the approval card, so the screen action didn’t run." });
      expect({ preparations, cards, actions }).toEqual({
        preparations: issue === "preparation" ? [{ id: issue, lease, label: "Create list" }] : [],
        cards: [], actions: [],
      });
    }
    blocked = "presentation";
    current = true;
    lease = crypto.randomUUID();
    const missing = await ask("missing-card", "Press Cancel", "Cancel", "Review pressing Cancel on your phone.");
    expect(missing).toMatchObject({ kind: "finished", text: "I couldn’t show the approval card, so the screen action didn’t run." });
    expect({ actions, cards }).toEqual({ actions: [], cards: [] });
  } finally {
    unplug();
  }
}, 90_000);

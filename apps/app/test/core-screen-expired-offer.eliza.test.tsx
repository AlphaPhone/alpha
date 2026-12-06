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

const resident = elizaOwner("core-screen-expired-offer");

async function createConversation(agent: ReturnType<typeof forward>) {
  const created = await agent(new Request("http://agent.phone/api/conversations", {
    method: "POST", headers: { "content-type": "application/json" }, body: "{}",
  }));
  return Schema.decodeUnknownSync(Schema.Struct({ conversation: ConversationRecord }))(await created.json()).conversation;
}

it('Reports an action whose original screen expired before dispatch (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = resident();
  const { world } = enrolledPhone();
  const exchanges: Exchange[] = [];
  const route = forward(mine.agent.origin, mine.agent.token, exchanges);
  const lease = crypto.randomUUID();
  let current = true;
  const agent: typeof route = async (request) => {
    const response = await route(request);
    if (response.ok && new URL(request.url).pathname === "/api/client-devices/proposals") current = false;
    return response;
  };
  const conversation = await createConversation(agent);
  let sendEvent: ((name: string, value: unknown) => void) | undefined;
  let layout = "Grid view";
  const actions: unknown[] = [];
  const replies: { kind: string; text?: string }[] = [];
  const unplug = plugIn({
    ...plugins(world, { agent, cloud: forward(mine.cloud.local, mine.key.token) }),
    AlphaCoreScreen: (emit) => {
      sendEvent = emit;
      return {
        ready: () => Promise.resolve(),
        current: ({ lease: requested }: { lease: string }) => Promise.resolve({ current: requested === lease && current }),
        reply: (reply: { kind: string; text?: string }) => { replies.push(reply); return Promise.resolve(); },
      };
    },
    AlphaOverlayHost: () => ({
      getNativeScreen: () => Promise.resolve({ screen: {
        view: "notes", layer: "notes-list", revision: 1, lease, actionable: [0], controls: [{ role: "button", label: layout }],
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
    const text = "Press Grid view";
    await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "screen_press", label: "Grid view" } } }, text);
    await mine.script({ kind: "text", parts: ["[answer] The layout is ready to change."] }, text);
    sendEvent?.("turn", { id: "expired-visit", text, conversation });
    const reply = () => replies.find(({ kind }) => kind !== "preview");
    await onScreen(() => expect(reply()).toBeDefined(), 60_000);
    expect(exchanges.some(({ path, status }) => path === "/api/client-devices/proposals" && status === 200)).toBe(true);
    expect(reply()).toMatchObject({ kind: "finished", text: "I couldn’t start that action because the screen changed or expired." });
    expect([layout, actions]).toEqual(["Grid view", []]);
  } finally {
    unplug();
  }
}, 90_000);

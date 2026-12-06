// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { elizaOwner, mountCoreScreen, onScreen } from "./eliza/conversation.ts";

const resident = elizaOwner("core-screen-expired-offer");

it('Reports an action whose original screen expired before dispatch (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = resident();
  const lease = crypto.randomUUID();
  let current = true;
  let layout = "Grid view";
  const actions: unknown[] = [];
  const host = await mountCoreScreen(mine, {
    wrapAgent: (route) => async (request) => {
      const response = await route(request);
      if (response.ok && new URL(request.url).pathname === "/api/client-devices/proposals") current = false;
      return response;
    },
    isCurrent: (requested) => requested === lease && current,
    getNativeScreen: () => ({
      view: "notes", layer: "notes-list", revision: 1, lease, actionable: [0], controls: [{ role: "button", label: layout }],
    }),
    performNativeScreenAction: (action) => {
      actions.push(action);
      layout = "Single column view";
      return { applied: true };
    },
  });
  try {
    const text = "Press Grid view";
    await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "screen_press", label: "Grid view" } } }, text);
    await mine.script({ kind: "text", parts: ["[answer] The layout is ready to change."] }, text);
    host.turn("expired-visit", text);
    const reply = () => host.replies.find(({ kind }) => kind !== "preview");
    await onScreen(() => expect(reply()).toBeDefined(), 60_000);
    expect(host.exchanges.some(({ path, status }) => path === "/api/client-devices/proposals" && status === 200)).toBe(true);
    expect(reply()).toMatchObject({ kind: "finished", text: "I couldn’t start that action because the screen changed or expired." });
    expect([layout, actions]).toEqual(["Grid view", []]);
  } finally {
    host.unplug();
  }
}, 90_000);

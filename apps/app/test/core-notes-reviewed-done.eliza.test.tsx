// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { elizaOwner, expectCoreReview, mountCoreScreen, onScreen } from "./eliza/conversation.ts";

const resident = elizaOwner("core-notes-reviewed-done");

it('Approves the current saved checklist Done press (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = resident();
  let lease = "";
  let open = true;
  const actions: unknown[] = [];
  const host = await mountCoreScreen(mine, {
    askFirst: false,
    isCurrent: (asked) => open && asked === lease,
    getNativeScreen: () => open ? {
      view: "notes", layer: "notes-checklist-draft", revision: 1, lease, actionable: [0, 1, 2], requiresOwnerReview: [0, 1, 2],
      controls: [
        { role: "button", label: "Done", consequence: "destructive" },
        { role: "field", label: "Title", consequence: "outward" },
        { role: "field", label: "Item", consequence: "outward" },
      ],
    } : { view: "notes", layer: "notes-list", revision: 2, lease, controls: [] },
    performNativeScreenAction: (asked) => {
      actions.push(asked);
      if (!open || asked.lease !== lease || asked.role !== "button" || asked.label !== "Done" || asked.value !== undefined) return { applied: false };
      open = false;
      lease = "";
      return { applied: true };
    },
  });
  try {
    for (const [id, text, operation] of [
      ["wrong-press", "Fill Title with Tokyo", { type: "screen_press", label: "Done" }],
      ["wrong-field", "Please fill the Title with Kyoto", { type: "screen_fill", label: "Item", value: "Kyoto" }],
      ["wrong-value", "Fill title with Spring  in Osaka", { type: "screen_fill", label: "Title", value: "spring in Osaka" }],
    ] as const) {
      const start = host.exchanges.length;
      lease = crypto.randomUUID();
      await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, text);
      await mine.script({ kind: "text", parts: ["[answer] I can do that."] }, text);
      host.turn(id, text);
      const terminal = () => host.replies.find((reply) => reply.id === id && reply.kind !== "preview");
      await onScreen(() => expect(terminal() ?? host.card()).toBeDefined(), 60_000);
      const listed = host.exchanges.slice(start).find(({ path, status }) => path === "/api/client-devices/proposals" && status === 200);
      const response: unknown = JSON.parse(listed?.answered ?? "{}");
      expect(response).toMatchObject({ proposals: expect.arrayContaining([expect.objectContaining({
        state: "pending", payload: expect.objectContaining({ operation }) as unknown,
      }) as unknown]) as unknown });
      expect(host.card()).toBeUndefined();
      expect(terminal()).toMatchObject({ kind: "finished", text: "That control isn’t available to Ask Alpha on this screen." });
      expect([open, actions]).toEqual([true, []]);
      expect(host.exchanges.some(({ path }) => path.endsWith("/receipt"))).toBe(false);
    }
    for (const approved of [false, true]) {
      const id = approved ? "finish-checklist" : "decline-done";
      const text = approved ? "Press Done in Notes" : "Please press Done in Notes";
      lease = crypto.randomUUID();
      const exact = { lease, role: "button", label: "Done" };
      await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "screen_press", label: "Done" } } }, text);
      await mine.script({ kind: "text", parts: ["[answer] I can close the checklist."] }, text);
      host.turn(id, text);
      await expectCoreReview(host, id);
      expect(host.card()).toMatchObject({ id, title: "Press “Done”", action: exact });
      expect([open, actions]).toEqual([true, []]);
      host.decide(approved);
      await onScreen(() => expect(host.replies.find((reply) => reply.id === id && reply.kind === "finished")).toBeDefined(), 60_000);
      expect([open, actions]).toEqual(approved ? [false, [exact]] : [true, []]);
    }
  } finally {
    host.unplug();
  }
}, 180_000);

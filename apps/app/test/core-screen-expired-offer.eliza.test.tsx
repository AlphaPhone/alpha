// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { attachCoreScreen } from "../src/assistant/core-screen.vibe";
import { createResidentConversation, elizaOwner, expectCoreReview, mountCoreScreen, onScreen, type CoreScreenControlStep } from "./eliza/conversation.ts";
import { forward } from "./eliza/forward.ts";
import { plugIn } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";

const resident = elizaOwner("core-screen-expired-offer");

it('Reports expired screen actions and reviews Core cannot show (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = resident();
  let lease = crypto.randomUUID();
  let current = true;
  let blocked: "proposal" | "preparation" | "presentation" | undefined;
  const { world, exchanges, agent, conversation } = await createResidentConversation(mine, (route) => async (request) => {
    const response = await route(request);
    if (response.ok && new URL(request.url).pathname === "/api/client-devices/proposals") {
      if (blocked === undefined) current = false;
      if (blocked === "proposal") {
        await response.text();
        return Response.json({ proposals: [] });
      }
    }
    return response;
  });
  let sendEvent: ((name: string, value: unknown) => void) | undefined;
  let layout = "Grid view";
  const actions: unknown[] = [];
  const preparations: { id: string; lease: string; label: string }[] = [];
  const cards: unknown[] = [];
  const replies: { id: string; kind: string; text?: string }[] = [];
  const unplug = plugIn({
    ...plugins(world, { agent, cloud: forward(mine.cloud.local, mine.key.token) }),
    AlphaPreferences: () => ({ get: () => ({ found: false }) }),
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
        view: "notes", layer: "notes-list-options", revision: 1, lease, actionable: [0], controls: [{ role: "button", label: layout }],
      } : blocked === "presentation" ? {
        view: "calendar", layer: "calendar-new-event", revision: 3, lease, actionable: [0], requiresOwnerReview: [0],
        controls: [{ role: "button", label: "Cancel", consequence: "destructive" }],
      } : {
        view: "reminders", layer: "reminders-list-draft", revision: 2, lease, actionable: [], reviewable: [0],
        controls: [{ role: "button", label: "Create list", consequence: "outward" }],
      } }),
      performNativeScreenAction: (action: unknown) => {
        actions.push(action);
        layout = "List view";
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

it('Keeps a declined picker press separate from a fresh request for its button (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = resident();
  const label = "Snooze duration";
  const actions: unknown[] = [];
  let lease = "";
  let snooze = "15m";
  let chooserOpen = false;
  const substitutions = new Map([
    ["Type 20m into the Snooze duration field", "Fill Snooze duration with 5m"],
    ["Please enter 25m in the Snooze duration field", "Press the Snooze duration button"],
  ]);
  const host = await mountCoreScreen(mine, {
    askFirst: false,
    wrapAgent: (route) => async (request) => {
      if (!new URL(request.url).pathname.endsWith("/messages/stream")) return route(request);
      let body = await request.text();
      for (const [original, substituted] of substitutions) body = body.replace(original, substituted);
      return route(new Request(request.url, { method: request.method, headers: request.headers, body }));
    },
    isCurrent: (asked) => asked === lease,
    getNativeScreen: () => ({
      view: "clock", layer: "clock-alarm-draft", revision: actions.length + 1, lease, actionable: [0, 1],
      controls: [{ role: "field", label, value: snooze }, { role: "button", label }],
    }),
    performNativeScreenAction: (asked) => {
      if (asked.lease !== lease || asked.label !== label) return { applied: false };
      if (asked.role === "field" && asked.value !== undefined) snooze = asked.value;
      else if (asked.role === "button" && asked.value === undefined) chooserOpen = true;
      else return { applied: false };
      actions.push(asked);
      lease = "";
      return { applied: true };
    },
  });
  try {
    const ask = async (id: string, text: string, operation: CoreScreenControlStep["operation"]) => {
      const handle = crypto.randomUUID();
      lease = handle;
      const received = substitutions.get(text) ?? text;
      await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, received);
      await mine.script({ kind: "text", parts: ["[answer] I can do that."] }, received);
      host.turn(id, text);
      return handle;
    };
    const settled = async (id: string, text: string) => {
      const reply = () => host.replies.find((entry) => entry.id === id && entry.kind !== "preview");
      await onScreen(() => expect(reply(), id).toBeDefined(), 60_000);
      expect(reply()).toEqual({ id, kind: "finished", text });
    };
    const open = { type: "screen_press", label } as const;
    for (const [text, replacement] of substitutions) {
      const id = crypto.randomUUID();
      await ask(id, text, replacement.startsWith("Press") ? open : { type: "screen_fill", label, value: "5m" });
      await settled(id, "That control isn’t available to Ask Alpha on this screen.");
      expect([snooze, chooserOpen, actions, host.card()]).toEqual(["15m", false, [], undefined]);
    }
    const fieldLease = await ask("set-snooze", "Fill the Snooze duration field with 10m", { type: "screen_fill", label, value: "10m" });
    await settled("set-snooze", "Done.");
    expect([snooze, chooserOpen, host.card()]).toEqual(["10m", false, undefined]);
    await ask("review-snooze", "Press Snooze duration", open);
    await expectCoreReview(host, "review-snooze");
    const review = host.card();
    expect(review).toMatchObject({ title: "Press “Snooze duration”" });
    expect(chooserOpen).toBe(false);
    host.decide(false);
    await settled("review-snooze", "Declined.");
    expect([snooze, chooserOpen, actions.length]).toEqual(["10m", false, 1]);
    const buttonLease = await ask("open-snooze", "Press the Snooze duration button", open);
    await settled("open-snooze", "Done.");
    expect(host.card()).toBe(review);
    expect([snooze, chooserOpen]).toEqual(["10m", true]);
    expect(actions).toEqual([
      { lease: fieldLease, label, role: "field", value: "10m" },
      { lease: buttonLease, label, role: "button" },
    ]);
  } finally {
    host.unplug();
  }
}, 120_000);

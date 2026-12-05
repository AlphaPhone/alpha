// @vitest-environment happy-dom
import { ConversationRecord, type DeviceOperation } from "@elizaos/agent";
import { Effect, Schema } from "effect";
import { expect, it } from "vitest";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { attachCoreScreen } from "../src/assistant/core-screen.vibe";
import { fresh } from "../src/platform/preferenceDocuments.vibe";
import { button, hardware, press, until } from "./alpha.tsx";
import { askOnPhone, elizaOwner, enrolledPhone, finishTurn, onScreen, raiseConversation } from "./eliza/conversation.ts";
import { type Exchange, forward } from "./eliza/forward.ts";
import { plugIn } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";

const owner = elizaOwner("phone");

it('Fills the current native contact draft through Core (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = owner();
  const { world } = enrolledPhone();
  const exchanges: Exchange[] = [];
  const agent = forward(mine.agent.origin, mine.agent.token, exchanges);
  const created = await agent(new Request("http://agent.phone/api/conversations", {
    method: "POST", headers: { "content-type": "application/json" }, body: "{}",
  }));
  const { conversation } = Schema.decodeUnknownSync(Schema.Struct({ conversation: ConversationRecord }))(await created.json());
  const lease = crypto.randomUUID();
  const label = "Label (optional)";
  const previousLabel = "Existing contact label kept on the phone";
  const value = "After hours";
  const prompt = `Fill ${label} with ${value}`;
  const operation = { type: "screen_fill", label, value } satisfies DeviceOperation;
  let draftLabel = previousLabel;
  let sendEvent: ((name: string, value: unknown) => void) | undefined;
  const actions: unknown[] = [];
  const replies: { id: string; kind: string; text?: string }[] = [];
  const unplug = plugIn({
    ...plugins(world, { agent, cloud: forward(mine.cloud.local, mine.key.token) }),
    AlphaPreferences: () => ({ get: async () => ({ found: true, value: JSON.stringify({ ...fresh, askFirst: false }) }) }),
    AlphaCoreScreen: (emit) => {
      sendEvent = emit;
      return {
        ready: async () => undefined,
        current: async (asked: { lease: string }) => ({ current: asked.lease === lease }),
        review: async () => ({ approved: false }),
        reply: async (reply: { id: string; kind: string; text?: string }) => { replies.push(reply); },
      };
    },
    AlphaOverlayHost: () => ({
      getNativeScreen: async () => ({ screen: {
        view: "phone", layer: "phone-new-contact", revision: 1, lease, actionable: [0],
        controls: [{ role: "field", label }],
      } }),
      performNativeScreenAction: async (asked: { lease: string; role: string; label: string; value?: string }) => {
        actions.push(asked);
        if (asked.lease !== lease || asked.role !== "field" || asked.label !== label || asked.value === undefined) return { applied: false };
        draftLabel = asked.value;
        return { applied: true };
      },
    }),
  });
  try {
    await attachCoreScreen();
    await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, prompt);
    await mine.script({ kind: "text", parts: ["[answer] I can fill the label."] }, prompt);
    sendEvent?.("turn", { id: "contact-label", text: prompt, conversation });
    const result = () => replies.find(({ id, kind }) => id === "contact-label" && kind !== "preview");
    await onScreen(() => expect(result()).toBeDefined(), 60_000);
    expect(result()).toEqual({ id: "contact-label", kind: "finished", text: "Done." });
    expect(actions).toEqual([{ lease, role: "field", label, value }]);
    expect(draftLabel).toBe(value);
    const turn = exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(prompt));
    expect(turn?.asked).toContain("phone-new-contact");
    expect(turn?.asked).not.toContain(previousLabel);
  } finally {
    unplug();
  }
}, 300_000);

it('Open Phone, Contacts and the empty dial pad through Ask Alpha (spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"; spec/app/shell/index.md, "Agent navigation shows an admitted app or Home, lowering Ask Alpha only where it would hide it"; spec/app/phone/index.md, "Story: Type a number")', async () => {
  const mine = owner();
  const { alpha, runtime, world, journal, send } = await askOnPhone(mine);
  for (const { prompt, view } of [{ prompt: "Open phone", view: "Phone" }, { prompt: "Open Contacts", view: "Contacts" }] as const) {
    await raiseConversation(alpha, runtime);
    await mine.script({ kind: "tool", name: "VIEWS", input: { view } }, prompt);
    await mine.script({ kind: "text", parts: ["[answer] Opening it."] }, prompt);
    const turn = await send(prompt);
    await onScreen(async () => {
      const where = await alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
      expect(where.trail.at(-1)).toBe(view);
      expect(document.querySelector(`section[aria-label="${view}"]`)).not.toBeNull();
    });
    await finishTurn(alpha, runtime, turn);
    await hardware("home");
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.length === 0 && state.assistant === "Bar");
  }

  await raiseConversation(alpha, runtime);
  const prompt = "Open dial pad";
  await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "phone_keypad" } } }, prompt);
  await mine.script({ kind: "text", parts: ["[answer] Opening the keypad."] }, prompt);
  const keypadTurn = await send(prompt);
  await onScreen(() => expect(document.querySelector<HTMLInputElement>("[data-alpha-phone-number]")?.value).toBe(""));
  await onScreen(() => expect([...journal.values()].some((entry) => entry.acknowledged)).toBe(true));
  await finishTurn(alpha, runtime, keypadTurn);
  expect([world.telephony.placed, world.telephony.dialed]).toEqual([[], []]);
}, 300_000);

it('Call by short name, full name and a written number from Ask Alpha (spec/app/contacts/agent.md, "The owner picks the exact number or the one contact, and that one is shown"; spec/app/contacts/agent.md, "Nothing is done but what the owner approved, as it was shown, once")', async () => {
  const mine = owner();
  const { alpha, runtime, world, journal, send } = await askOnPhone(mine);
  const contactNumber = "+14155550142";
  world.telephony.people.push({ id: "42", displayName: "Shaw Walters", givenName: "Shaw", familyName: "Walters", phoneNumbers: [{ number: contactNumber, type: "mobile" }], emailAddresses: [], revision: 1 });
  const calls = [
    { prompt: "Call Shaw", target: { kind: "contact", query: "Shaw" }, number: contactNumber },
    { prompt: "Call Shaw Walters", target: { kind: "contact", query: "Shaw Walters" }, number: contactNumber },
    { prompt: "Call 4155550143", target: { kind: "number", number: "4155550143" }, number: "4155550143" },
  ] as const;
  await raiseConversation(alpha, runtime);
  const placed: string[] = [];
  for (const { prompt, target, number } of calls) {
    const operation = { type: "phone_call", target } satisfies DeviceOperation;
    await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, prompt);
    await mine.script({ kind: "text", parts: ["[answer] Review this call on your phone."] }, prompt);
    const turn = await send(prompt);
    await onScreen(() => expect(button("Approve")?.disabled).toBe(false));
    if (target.kind === "contact") {
      expect(document.querySelector('[aria-label="Choose a phone number"]')).toBeNull();
      expect(document.body.textContent).toContain("Shaw Walters");
    }
    expect(world.telephony.placed).toEqual(placed);
    await press("Approve");
    placed.push(number);
    await onScreen(() => expect(world.telephony.placed).toEqual(placed));
    await onScreen(() => expect([...journal.values()].filter((entry) => entry.acknowledged)).toHaveLength(placed.length));
    await finishTurn(alpha, runtime, turn);
  }
  expect(world.telephony.dialed).toEqual([]);
}, 300_000);

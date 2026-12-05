// @vitest-environment happy-dom
import type { DeviceOperation } from "@elizaos/agent";
import { Effect } from "effect";
import { expect, it } from "vitest";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { button, hardware, press, until } from "./alpha.tsx";
import { askOnPhone, elizaOwner, finishTurn, onScreen, raiseConversation } from "./eliza/conversation.ts";

const owner = elizaOwner("phone");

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

// @vitest-environment happy-dom
import { it } from "vitest";
import { elizaOwner, mountCoreScreen, verifyCoreScreenControlSteps, type CoreScreenControlStep } from "./eliza/conversation.ts";

const searchOwner = elizaOwner("core-native-clear-search");

it('Clears native Notes, Phone Recents and Contacts, and Messages search (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = searchOwner();
  const steps = [
    { view: "notes", layer: "notes-list", operation: { type: "screen_press", label: "Clear search" } },
    { view: "phone", layer: "phone-recents", operation: { type: "screen_press", label: "Clear search" } },
    { view: "phone", layer: "phone-contacts", operation: { type: "screen_press", label: "Clear search" } },
    { view: "messages", layer: "messages-list", operation: { type: "screen_press", label: "Clear search" } },
  ] satisfies readonly CoreScreenControlStep[];
  let index = 0;
  let lease = "";
  const host = await mountCoreScreen(mine, {
    askFirst: false,
    isCurrent: (asked) => asked === lease,
    getNativeScreen: () => {
      const step = steps[index];
      return step === undefined ? undefined : {
        view: step.view, layer: step.layer, revision: index + 1, lease, actionable: [0],
        controls: [{ role: "button", label: step.operation.label }],
      };
    },
    performNativeScreenAction: (asked) => {
      if (asked.lease !== lease || asked.role !== "button" || asked.value !== undefined
        || asked.label !== steps[index]?.operation.label) return { applied: false };
      index += 1;
      lease = "";
      return { applied: true };
    },
  });
  try {
    await verifyCoreScreenControlSteps({ mine, host, steps, setLease: (value) => { lease = value; }, dispatched: () => index,
      privateValues: ["Current installed-app search"] });
  } finally {
    host.unplug();
  }
}, 120_000);

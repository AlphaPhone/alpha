// @vitest-environment happy-dom
import { describe, expect, it } from "vitest";
import { elizaOwner, mountCoreScreen, onScreen, verifyCoreScreenControlSteps, type CoreScreenControlStep } from "./eliza/conversation.ts";

async function exerciseNativeControls(mine: Parameters<typeof mountCoreScreen>[0], steps: readonly CoreScreenControlStep[]) {
  let index = 0;
  let lease: string = crypto.randomUUID();
  let unknownLayer = true;
  let unavailable: "camera" | "reminders" | undefined = "camera";
  let current = true;
  const initialSearch = "Current installed-app search";
  let drawerSearch = initialSearch;
  const host = await mountCoreScreen(mine, {
    askFirst: false,
    isCurrent: (asked) => current && asked === lease,
    getNativeScreen: () => {
      if (unavailable === "camera") return { view: "camera", layer: "camera-mode", revision: 1, lease, actionable: [0],
        controls: [{ role: "button", label: "Flash on" }] };
      if (unavailable === "reminders") return { view: "reminders", layer: "reminders-overview", text: "Reminders", revision: 2,
        lease, actionable: [0, 1], controls: [{ role: "button", label: "New reminder" }, { role: "field", label: "Search reminders" }] };
      const step = steps[index];
      if (step === undefined) return undefined;
      const { view, layer, operation } = step;
      if (view === "reminders") return { view, layer, text: "Reminders", revision: index + 1, lease, actionable: [0, 1, 2],
        controls: [{ role: "button", label: "New reminder" }, { role: "field", label: "Search reminders" }, { role: "button", label: "Reminders" }] };
      const controls = [operation.type === "screen_fill"
        ? { role: "field", label: operation.label, value: drawerSearch }
        : { role: "button", label: operation.label }];
      return { view, layer: unknownLayer ? "launcher-unpublished" : layer, revision: index + 1, lease, actionable: [0], controls };
    },
    performNativeScreenAction: (asked) => {
      const operation = steps[index]?.operation;
      if (operation === undefined || asked.lease !== lease || asked.label !== operation.label) return { applied: false };
      if (operation.type === "screen_fill") {
        if (asked.role !== "field" || asked.value !== operation.value) return { applied: false };
        drawerSearch = asked.value;
      } else if (asked.role !== "button" || asked.value !== undefined) return { applied: false };
      index += 1;
      lease = "";
      return { applied: true };
    },
  });
  try {
    host.turn("camera-without-alternate", "Press Switch to front camera");
    await onScreen(() => expect(host.replies.find(({ id }) => id === "camera-without-alternate")).toMatchObject({
      kind: "finished", text: "That control isn’t available to Ask Alpha on this screen.",
    }));
    expect(index).toBe(0);
    expect(host.exchanges.some(({ path }) => path.endsWith("/messages/stream"))).toBe(false);
    unavailable = "reminders";
    lease = crypto.randomUUID();
    host.turn("covered-list", "Press Reminders");
    await onScreen(() => expect(host.replies.find(({ id }) => id === "covered-list")).toMatchObject({
      kind: "finished", text: "That control isn’t available to Ask Alpha on this screen.",
    }));
    current = false;
    host.turn("stale-list", "Please tap reminders.");
    await onScreen(() => expect(host.replies.find(({ id }) => id === "stale-list")).toMatchObject({
      kind: "finished", text: "I couldn’t start that action because the screen changed or expired.",
    }));
    expect(host.card()).toBeUndefined();
    expect(index).toBe(0);
    expect(host.exchanges.some(({ path }) => path.endsWith("/messages/stream"))).toBe(false);
    current = true;
    unavailable = undefined;
    host.turn("unknown-launcher-layer", "Press Apps list");
    await onScreen(() => expect(host.replies.find(({ id }) => id === "unknown-launcher-layer")).toMatchObject({ kind: "unavailable" }));
    expect(host.exchanges.some(({ path }) => path.endsWith("/messages/stream"))).toBe(false);
    unknownLayer = false;

    await verifyCoreScreenControlSteps({ mine, host, steps, setLease: (value) => { lease = value; }, dispatched: () => index,
      privateValues: [initialSearch] });
    return drawerSearch;
  } finally {
    host.unplug();
  }
}

describe("Native screen controls", () => {
  const nativeOwner = elizaOwner("core-native-surfaces");

  it('Works the native Launcher, Phone Use HUD, Camera, Reminders and Notes controls (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const search = await exerciseNativeControls(nativeOwner(), [
      { view: "launcher", layer: "launcher-home-menu", operation: { type: "screen_press", label: "Apps list" } },
      { view: "launcher", layer: "launcher-apps", operation: { type: "screen_fill", label: "Search apps", value: "Alpha Fixture" } },
      { view: "phone-use-hud", layer: "phone-use-hud-collapsed", operation: { type: "screen_press", label: "Expand HUD sheet" } },
      { view: "phone-use-hud", layer: "phone-use-hud-phone", operation: { type: "screen_press", label: "Digest" } },
      { view: "phone-use-hud", layer: "phone-use-hud-digest", operation: { type: "screen_press", label: "Phone Use" } },
      { view: "phone-use-hud", layer: "phone-use-hud-phone", operation: { type: "screen_press", label: "Collapse HUD sheet" } },
      { view: "camera", layer: "camera-mode", operation: { type: "screen_press", label: "Switch to front camera" } },
      { view: "reminders", layer: "reminders-overview", operation: { type: "screen_press", label: "Reminders" } },
      { view: "notes", layer: "notes-list", operation: { type: "screen_press", label: "Open note in position 2" } },
      { view: "notes", layer: "notes-editor", operation: { type: "screen_press", label: "More options" } },
      { view: "notes", layer: "notes-editor-options", operation: { type: "screen_press", label: "Close note options" } },
      { view: "notes", layer: "notes-editor-analysis", operation: { type: "screen_press", label: "Close note analysis" } },
    ]);
    expect(search).toBe("Alpha Fixture");
  }, 120_000);
});

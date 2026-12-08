// @vitest-environment happy-dom
import { describe, expect, it } from "vitest";
import type { ScreenOperation } from "../src/assistant/screen-control.vibe";
import { elizaOwner, mountCoreScreen, onScreen } from "./eliza/conversation.ts";

type NativeControlStep = { readonly view: string; readonly layer: string; readonly operation: ScreenOperation };

async function exerciseNativeControls(mine: Parameters<typeof mountCoreScreen>[0], steps: readonly NativeControlStep[], checkUnavailable = false) {
  let index = 0;
  let lease: string = crypto.randomUUID();
  let unknownLayer = checkUnavailable;
  let singleLens = checkUnavailable;
  let drawerSearch = "Current installed-app search";
  const host = await mountCoreScreen(mine, {
    askFirst: false,
    isCurrent: (asked) => asked === lease,
    getNativeScreen: () => {
      if (singleLens) return { view: "camera", layer: "camera-mode", revision: 1, lease, actionable: [0],
        controls: [{ role: "button", label: "Flash on" }] };
      const step = steps[index];
      if (step === undefined) return undefined;
      const { view, layer, operation } = step;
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
    if (checkUnavailable) {
      host.turn("camera-without-alternate", "Press Switch to front camera");
      await onScreen(() => expect(host.replies.find(({ id }) => id === "camera-without-alternate")).toMatchObject({
        kind: "finished", text: "That control isn’t available to Ask Alpha on this screen.",
      }));
      expect(index).toBe(0);
      expect(host.exchanges.some(({ path }) => path.endsWith("/messages/stream"))).toBe(false);
      singleLens = false;
      host.turn("unknown-launcher-layer", "Press Apps list");
      await onScreen(() => expect(host.replies.find(({ id }) => id === "unknown-launcher-layer")).toMatchObject({ kind: "unavailable" }));
      expect(host.exchanges.some(({ path }) => path.endsWith("/messages/stream"))).toBe(false);
      unknownLayer = false;
    }

    for (const [position, { view, layer, operation }] of steps.entries()) {
      const id = `native-${position}`;
      const text = operation.type === "screen_fill" ? `Fill ${operation.label} with ${operation.value}` : `Press ${operation.label}`;
      const handle = crypto.randomUUID();
      lease = handle;
      await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, text);
      await mine.script({ kind: "text", parts: ["[answer] I can do that."] }, text);
      host.turn(id, text);
      const terminal = () => host.replies.find((reply) => reply.id === id && reply.kind !== "preview");
      await onScreen(() => expect(terminal() ?? host.card()).toBeDefined(), 60_000);
      expect(host.card()).toBeUndefined();
      const turn = host.exchanges.findLast(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(text));
      expect(turn).toMatchObject({ status: 200 });
      for (const visible of [view, layer, operation.label]) expect(turn?.asked).toContain(visible);
      for (const privateValue of [handle, "Current installed-app search"]) expect(turn?.asked).not.toContain(privateValue);
      expect(terminal()).toEqual({ id, kind: "finished", text: "Done." });
      expect(index).toBe(position + 1);
      expect(host.exchanges.filter(({ path, status }) => path.endsWith("/receipt") && status === 200)).toHaveLength(position + 1);
    }
    return drawerSearch;
  } finally {
    host.unplug();
  }
}

describe("Native screen controls", () => {
  const nativeOwner = elizaOwner("core-native-surfaces");

  it('Works the native Launcher, Phone Use HUD, Camera and Notes controls (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const search = await exerciseNativeControls(nativeOwner(), [
      { view: "launcher", layer: "launcher-home-menu", operation: { type: "screen_press", label: "Apps list" } },
      { view: "launcher", layer: "launcher-apps", operation: { type: "screen_fill", label: "Search apps", value: "Alpha Fixture" } },
      { view: "phone-use-hud", layer: "phone-use-hud-collapsed", operation: { type: "screen_press", label: "Expand HUD sheet" } },
      { view: "phone-use-hud", layer: "phone-use-hud-phone", operation: { type: "screen_press", label: "Digest" } },
      { view: "phone-use-hud", layer: "phone-use-hud-digest", operation: { type: "screen_press", label: "Phone Use" } },
      { view: "phone-use-hud", layer: "phone-use-hud-phone", operation: { type: "screen_press", label: "Collapse HUD sheet" } },
      { view: "camera", layer: "camera-mode", operation: { type: "screen_press", label: "Switch to front camera" } },
      { view: "notes", layer: "notes-list", operation: { type: "screen_press", label: "Open note in position 2" } },
      { view: "notes", layer: "notes-editor", operation: { type: "screen_press", label: "More options" } },
      { view: "notes", layer: "notes-editor-options", operation: { type: "screen_press", label: "Close note options" } },
      { view: "notes", layer: "notes-editor-analysis", operation: { type: "screen_press", label: "Close note analysis" } },
    ], true);
    expect(search).toBe("Alpha Fixture");
  }, 120_000);
});

describe("Native Clear search", () => {
  const searchOwner = elizaOwner("core-native-clear-search");

  it('Clears native Notes, Phone Recents and Contacts, and Messages search (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    await exerciseNativeControls(searchOwner(), [
      { view: "notes", layer: "notes-list", operation: { type: "screen_press", label: "Clear search" } },
      { view: "phone", layer: "phone-recents", operation: { type: "screen_press", label: "Clear search" } },
      { view: "phone", layer: "phone-contacts", operation: { type: "screen_press", label: "Clear search" } },
      { view: "messages", layer: "messages-list", operation: { type: "screen_press", label: "Clear search" } },
    ]);
  }, 120_000);
});

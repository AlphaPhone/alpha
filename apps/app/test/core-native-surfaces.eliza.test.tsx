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
        controls: [{ role: "button", label: "New reminder" }, { role: "field", label: "Search reminders" }, { role: "button", label: operation.label }] };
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

  it('Keeps the selected note, event or map item bound to the current visit (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const mine = nativeOwner();
    const note = { view: "notes", layer: "notes-editor", controls: [{ role: "button", label: "More options" }] };
    const savedNote = { ...note, selectedObject: { kind: "saved-note", id: "note-42", revision: "1700000000" } };
    const event = { view: "calendar", layer: "calendar-event-detail", controls: [{ role: "button", label: "Close event" }], selectedObject: {
      kind: "calendar-event", id: "event-7", revision: 'W/"rev7"', accountId: "cal-1", sourceRevision: "r1", occurrenceId: "occ-2",
    } };
    const place = { kind: "map-place", id: "maps_9bb48a58-01de-4920-8a28-c6a5d71eb536", revision: "12" };
    const route = { ...place, kind: "map-route" };
    const map = { view: "maps", layer: "maps-place-detail", controls: [{ role: "button", label: "Close place detail" }], selectedObject: place };
    const directions = { ...map, layer: "maps-directions", controls: [{ role: "button", label: "Close directions" }] };
    const question = "What am I looking at?";
    let lease = "";
    let offer: unknown;
    const actions: unknown[] = [];
    const host = await mountCoreScreen(mine, {
      askFirst: false,
      isCurrent: (asked) => asked === lease,
      getNativeScreen: () => offer,
      performNativeScreenAction: (asked) => { actions.push(asked); return { applied: false }; },
    });
    try {
      const revision = 4;
      const screens = [savedNote, note, event, map, directions, { ...directions, selectedObject: route }];
      for (const screen of screens) {
        lease = crypto.randomUUID();
        offer = { lease, revision, ...screen };
        const start = host.exchanges.length;
        await mine.script({ kind: "text", parts: ["[answer] I see the current view."] }, question);
        host.turn(lease, question);
        await onScreen(() => expect(host.replies.find(({ id, kind }) => id === lease && kind === "finished")).toBeDefined(), 60_000);
        const body = host.exchanges.slice(start).find(({ path }) => path.endsWith("/messages/stream"))?.asked;
        const request: unknown = JSON.parse(body ?? "{}");
        expect(request).toHaveProperty("metadata.observation", {
          view: screen.view, revision, sensitive: false,
          ...("selectedObject" in screen ? { selectedObject: screen.selectedObject } : {}),
        });
        expect(request).toHaveProperty("metadata.screen.layer", screen.layer);
        expect(request).not.toHaveProperty("metadata.screen.selectedObject");
        expect(body).not.toContain(lease);
      }
      const retired = lease;
      for (const invalid of [
        { ...savedNote, layer: "notes-list" },
        { ...savedNote, selectedObject: { kind: "calendar-event", id: "event-7" } },
        { ...savedNote, selectedObject: { ...savedNote.selectedObject, id: "private text" } },
        { ...savedNote, selectedObject: { ...savedNote.selectedObject, title: "Existing draft kept on the phone" } },
        { ...map, selectedObject: route },
        { ...directions, selectedObject: { ...place, id: "not-a-map-handle" } },
        { ...directions, selectedObject: route, lease: retired },
      ]) {
        lease = crypto.randomUUID();
        offer = { lease, revision, ...invalid };
        host.turn(lease, question);
        await onScreen(() => expect(host.replies.find(({ id }) => id === lease)).toMatchObject({ kind: "unavailable" }));
      }
      expect(host.exchanges.filter(({ path }) => path.endsWith("/messages/stream"))).toHaveLength(screens.length);
      expect(host.exchanges.some(({ path }) => path.endsWith("/receipt"))).toBe(false);
      expect(host.card()).toBeUndefined();
      expect(actions).toEqual([]);
    } finally {
      host.unplug();
    }
  }, 120_000);

  it('Works the native Launcher, Phone Use HUD, Camera, Reminders, Maps and Notes controls (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const search = await exerciseNativeControls(nativeOwner(), [
      { view: "launcher", layer: "launcher-home-menu", operation: { type: "screen_press", label: "Apps list" } },
      { view: "launcher", layer: "launcher-apps", operation: { type: "screen_fill", label: "Search apps", value: "Alpha Fixture" } },
      { view: "phone-use-hud", layer: "phone-use-hud-collapsed", operation: { type: "screen_press", label: "Expand HUD sheet" } },
      { view: "phone-use-hud", layer: "phone-use-hud-phone", operation: { type: "screen_press", label: "Digest" } },
      { view: "phone-use-hud", layer: "phone-use-hud-digest", operation: { type: "screen_press", label: "Phone Use" } },
      { view: "phone-use-hud", layer: "phone-use-hud-phone", operation: { type: "screen_press", label: "Collapse HUD sheet" } },
      { view: "camera", layer: "camera-mode", operation: { type: "screen_press", label: "Switch to front camera" } },
      { view: "reminders", layer: "reminders-overview", operation: { type: "screen_press", label: "Reminders" } },
      { view: "reminders", layer: "reminders-overview", operation: { type: "screen_press", label: "Open list in position 2" } },
      { view: "maps", layer: "maps-credits", operation: { type: "screen_press", label: "Close map credits" } },
      { view: "notes", layer: "notes-list", operation: { type: "screen_press", label: "Open note in position 2" } },
      { view: "notes", layer: "notes-editor", operation: { type: "screen_press", label: "More options" } },
      { view: "notes", layer: "notes-editor-options", operation: { type: "screen_press", label: "Close note options" } },
      { view: "notes", layer: "notes-editor-analysis", operation: { type: "screen_press", label: "Close note analysis" } },
    ]);
    expect(search).toBe("Alpha Fixture");
  }, 120_000);

  it('Works native Camera photo flash and lens controls with public selection state (069-072) (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const mine = nativeOwner();
    let lease: string = crypto.randomUUID();
    let lens: "back" | "front" = "back";
    let flash: "Flash off" | "Flash auto" | "Flash on" = "Flash auto";
    let revision = 1;
    const pressed: string[] = [];

    const host = await mountCoreScreen(mine, {
      askFirst: false,
      isCurrent: (asked) => asked === lease,
      getNativeScreen: () => {
        const controls: Array<{ role: "button" | "option"; label: string; value?: string; consequence?: "outward" }> = [
          { role: "button", label: "Video", consequence: "outward" },
          { role: "button", label: lens === "back" ? "Switch to front camera" : "Switch to back camera" },
        ];
        const actionable = [0, 1];
        if (lens === "back") {
          for (const option of ["Flash off", "Flash auto", "Flash on"] as const) {
            const index = controls.length;
            controls.push(option === flash ? { role: "option", label: option, value: "selected" } : { role: "option", label: option });
            if (option !== flash) actionable.push(index);
          }
        }
        return { view: "camera", layer: "camera-photo", revision, lease, actionable, requiresOwnerReview: [0], controls };
      },
      performNativeScreenAction: (asked) => {
        if (asked.lease !== lease || asked.role !== "button" || asked.value !== undefined) return { applied: false };
        if (asked.label === "Flash on" && lens === "back" && flash !== "Flash on") flash = "Flash on";
        else if (asked.label === "Flash off" && lens === "back" && flash !== "Flash off") flash = "Flash off";
        else if (asked.label === "Switch to front camera" && lens === "back") lens = "front";
        else if (asked.label === "Switch to back camera" && lens === "front") lens = "back";
        else return { applied: false };
        pressed.push(asked.label);
        revision += 1;
        lease = "";
        return { applied: true };
      },
    });
    try {
      host.turn("camera-photo-wrong-lens", "Press Switch to back camera");
      await onScreen(() => expect(host.replies.find(({ id }) => id === "camera-photo-wrong-lens")).toMatchObject({
        kind: "finished", text: "That control isn’t available to Ask Alpha on this screen.",
      }));
      expect(host.exchanges.some(({ path }) => path.endsWith("/messages/stream"))).toBe(false);

      const sequence = [
        { id: "cam-069", text: "Turn on the flash", label: "Flash on", expectedSelected: '"label":"Flash auto","value":"selected"' },
        { id: "cam-070", text: "Turn off the flash", label: "Flash off", expectedSelected: '"label":"Flash on","value":"selected"' },
        { id: "cam-071", text: "Swap the camera to front view", label: "Switch to front camera", expectedSelected: '"label":"Flash off","value":"selected"' },
        { id: "cam-072", text: "Swap the camera to back view", label: "Switch to back camera", expectedSelected: undefined },
      ] as const;

      for (const [idx, step] of sequence.entries()) {
        lease = crypto.randomUUID();
        await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "screen_press", label: step.label } } }, step.text);
        await mine.script({ kind: "text", parts: ["[answer] Done."] }, step.text);
        host.turn(step.id, step.text);
        const terminal = () => host.replies.find((reply) => reply.id === step.id && reply.kind !== "preview");
        await onScreen(() => expect(terminal() ?? host.card()).toBeDefined(), 60_000);
        expect(host.card()).toBeUndefined();
        expect(terminal()).toEqual({ id: step.id, kind: "finished", text: "Done." });
        const stream = host.exchanges.findLast(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(step.text));
        expect(stream).toMatchObject({ status: 200 });
        if (step.expectedSelected !== undefined) expect(stream?.asked).toContain(step.expectedSelected);
        expect(host.exchanges.filter(({ path, status }) => path.endsWith("/receipt") && status === 200)).toHaveLength(idx + 1);
      }

      expect(pressed).toEqual(["Flash on", "Flash off", "Switch to front camera", "Switch to back camera"]);
      expect(lens).toBe("back");
      expect(flash).toBe("Flash off");
    } finally {
      host.unplug();
    }
  }, 120_000);
});

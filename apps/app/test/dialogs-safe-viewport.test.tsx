// @vitest-environment happy-dom
import { Effect } from "effect";
import { act, type ReactElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as List } from "../gen/app__notes.effect.vibe";
import { Machine as Trash } from "../gen/app__notes__trash.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { type Event as FilterEvent, initial as initialListing } from "../gen/app__workflows__list.ts";
import { scanPanel } from "../src/files/scan-dialog.ts";
import notes from "../src/notes/index.tsx";
import { Filters } from "../src/workflows/Filters.tsx";
import { closeAll, drawn, only, open, press, underAct, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";

underAct();

const mounted: { root: Root; host: HTMLElement }[] = [];

function mount(element: ReactElement) {
  const host = document.createElement("div");
  document.body.append(host);
  const root = createRoot(host);
  act(() => { root.render(element); });
  mounted.push({ root, host });
}

function expectSafeViewportClamp(classes: string) {
  expect(classes).toContain("var(--alpha-viewport-height,100dvh)");
  expect(classes).toContain("var(--alpha-safe-top,0px)");
  expect(classes).not.toContain("calc(100dvh-");
  expect(classes).not.toContain("100dvh_-_24px");
}

afterEach(async () => {
  for (const item of mounted.splice(0)) {
    act(() => { item.root.unmount(); });
    item.host.remove();
  }
  await closeAll();
});

describe("app dialogs and sheets safe viewport clamps", () => {
  // spec/app/workflows/list.md, "Story: Find a workflow"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
  it("clamps the Workflows filter sheet to the safe viewport with a scoped title and header close button", () => {
    const sent: FilterEvent[] = [];
    mount(
      <Filters
        listing={{ ...initialListing, sheet: true }}
        can={() => true}
        send={(event) => { sent.push(event); }}
        refresh={vi.fn()}
        restoreFocus={vi.fn()}
      />,
    );

    const dialog = document.querySelector<HTMLElement>('[role="dialog"]');
    expect(dialog).not.toBeNull();
    expectSafeViewportClamp(dialog?.className ?? "");
    expect(dialog?.className).toContain("[&>div:first-child>h2]:");
    expect(dialog?.className).not.toContain("[&_h2]:");

    const closeBtn = [...(dialog?.querySelectorAll<HTMLButtonElement>('button[aria-label="Close filters"]') ?? [])];
    expect(closeBtn).toHaveLength(1);
    expect(dialog?.firstElementChild?.contains(closeBtn[0] ?? null)).toBe(true);
    act(() => { closeBtn[0]?.click(); });
    expect(sent).toEqual([{ type: "dismissFilters" }]);
  });

  // spec/app/files/scan.md, "Story: Arrange the pages"; spec/app/notes/trash.md, "Story: Delete a note and get it back"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
  it("clamps scanPanel and Notes RecentlyDeleted sheets against the safe viewport height", async () => {
    expectSafeViewportClamp(scanPanel);

    const fixture = scene();
    fixture.now = Date.now();
    const deletedNote = fixture.notes.notes.splice(-1, 1)[0];
    if (!deletedNote) throw new Error("Fixture needs a note");
    fixture.notes.trash.push({ note: deletedNote, deletedAt: new Date(fixture.now - 10_000).toISOString() });

    const opened = await open(fixture, only("view:Notes"));
    await drawn(() => opened.alpha.runtime.runPromise(Effect.flatMap(Shell, (s) => s.send({ type: "openView", view: "Notes" }))));
    const runtime = notes.runtime(opened.alpha);
    await until(opened.alpha, runtime, List, (s) => s.read.status === "Loaded");
    await drawn(() => runtime.runPromise(Effect.flatMap(Trash, (t) => t.send({ type: "show", covered: false }, "Owner"))));
    await until(opened.alpha, runtime, Trash, (s) => s.showing && s.entries.length === 1);

    await press(deletedNote.title);
    await until(opened.alpha, runtime, Trash, (s) => s.opened !== 0);

    const sheet = document.querySelector<HTMLElement>("[data-alpha-notes-trash-sheet]");
    expect(sheet).not.toBeNull();
    expectSafeViewportClamp(sheet?.className ?? "");
    expect(sheet?.className).toContain("[&>div:first-child>h2]:pt-0");
    expect(sheet?.className).not.toContain("[&_h2]:pt-0");
  });
});

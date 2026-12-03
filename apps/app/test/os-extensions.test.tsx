// @vitest-environment happy-dom
// spec/app/playStore/index.md, "Story: Install Sandboxed Google Play in strict verified order"; spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically"
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import home from "../src/home/index.tsx";
import { button, closeAll, drawn, hardware, only, open as openAlpha, press, underAct, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(closeAll);

describe("Settings OS extensions wiring", () => {
  it("opens Appearance (Theme packs & Navigation) and Sandboxed Google Play from Settings and closes cleanly via Back", async () => {
    const { alpha } = await openAlpha(
      { ...scene(), phone: true },
      only("home", "view:Settings", "settings/os-extensions", "overlay"),
    );
    await until(alpha, home.runtime(alpha), Home, (state) => state.tiles.load.status === "Loaded");
    await vi.waitFor(() => expect(button("Settings")).toBeDefined(), { timeout: 15_000 });
    await press("Settings");
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Settings");

    const appearanceRow = await vi.waitFor(() => {
      const row = document.querySelector<HTMLButtonElement>('[data-settings-row="appearance"]');
      expect(row).not.toBeNull();
      return row!;
    });
    await drawn(() => { appearanceRow.click(); });
    await vi.waitFor(() => {
      const panel = document.querySelector('[data-settings-extension="appearance"]');
      expect(panel?.textContent).toContain("Theme packs");
      expect(panel?.textContent).toContain("Navigation");
      expect(panel?.textContent).toContain("Tokyo Night");
    });

    await hardware("back");
    await vi.waitFor(() => {
      expect(document.querySelector('[data-settings-extension="appearance"]')).toBeNull();
    });

    const playRow = document.querySelector<HTMLButtonElement>('[data-settings-row="play-store"]');
    expect(playRow).not.toBeNull();
    await drawn(() => { playRow?.click(); });
    await vi.waitFor(() => {
      const panel = document.querySelector('[data-settings-extension="play-store"]');
      expect(panel?.textContent).toContain("Sandboxed Google Play");
      expect(panel?.textContent).toContain("Google Services Framework");
      expect(panel?.textContent).toContain("0 grants");
    });

    await press("Back to Settings");
    await vi.waitFor(() => {
      expect(document.querySelector('[data-settings-extension="play-store"]')).toBeNull();
    });
  });
});

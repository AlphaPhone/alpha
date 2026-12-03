// @vitest-environment happy-dom
// spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically"; spec/app/themes/index.md, "Story: Enforce atomic rollback and single-flight theme and navigation switching"
import { afterEach, describe, expect, it, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { Layer, ManagedRuntime } from "effect";
import * as Stream from "effect/Stream";
import * as KeyValueStore from "effect/persistence/KeyValueStore";
import type { NavMode, ThemePackId as SpecThemePackId } from "../gen/app__themes.ts";
import {
  AppearancePage,
  ID_TO_SPEC_NAV,
  ID_TO_SPEC_PACK,
  SPEC_NAV_TO_ID,
  SPEC_PACK_TO_ID,
  ThemeBridge,
  ThemePackPicker,
  applyThemePackToDocument,
  browserThemeBridgePort,
  createLiveThemeBridgePort,
  liveThemeBridge,
  themeBridgeLayer,
  themes,
  type ThemeBridgePort,
} from "../src/themes/index.tsx";
import { install, timeOver, whole } from "../src/runtime/index.vibe";
import { underAct } from "./alpha.tsx";

underAct();

let mountedRoot: Root | undefined;
let mountedRuntime: { dispose(): Promise<void> } | undefined;

afterEach(async () => {
  if (mountedRoot) {
    const root = mountedRoot;
    mountedRoot = undefined;
    await act(async () => {
      root.unmount();
      await Promise.resolve();
    });
  }
  if (mountedRuntime) {
    const rt = mountedRuntime;
    mountedRuntime = undefined;
    await rt.dispose();
  }
  document.body.innerHTML = "";
  delete document.documentElement.dataset.alphaTheme;
  document.documentElement.classList.remove("dark", "light");
});

function createThemesRuntime(port: ThemeBridgePort) {
  const kv = KeyValueStore.layerMemory;
  const env = Layer.mergeAll(
    kv,
    Layer.provide(install, kv),
    Layer.provide(timeOver(Stream.empty), kv),
    themeBridgeLayer(port),
  );
  const runtime = ManagedRuntime.make(Layer.provide(whole(themes), env));
  mountedRuntime = runtime;
  return runtime;
}

async function renderAppearance(port: ThemeBridgePort) {
  const runtime = createThemesRuntime(port);
  const container = document.createElement("div");
  document.body.appendChild(container);
  mountedRoot = createRoot(container);
  await act(async () => {
    mountedRoot?.render(<AppearancePage runtime={runtime} />);
    await Promise.resolve();
  });
  return { container, runtime };
}

describe("Appearance UI, live DOM theme application, atomic rollback, and nav policy toggle", () => {
  it('switches theme packs live, updates DOM dataset/polarity, toggles nav mode, and resets cleanly (spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically")', async () => {
    let activePack: SpecThemePackId = "InkDark";
    let activeNav: NavMode = "StockRecents";
    const appliedPacks: SpecThemePackId[] = [];
    const appliedNavs: NavMode[] = [];

    const { container } = await renderAppearance({
      getStatus: () => Promise.resolve({ pack: activePack, mode: activeNav, osOverlaysAvailable: true }),
      applyTheme: (pack) => {
        appliedPacks.push(pack);
        activePack = pack;
        return Promise.resolve(true);
      },
      setNavigationMode: (mode) => {
        appliedNavs.push(mode);
        activeNav = mode;
        return Promise.resolve(true);
      },
    });

    await vi.waitFor(() => {
      expect(container.querySelector('[data-theme-pack-option="tokyo-night"]')).not.toBeNull();
    });
    expect(container.textContent).toContain("SystemUI, Launcher3, Settings, and framework-res");

    const tokyoBtn = container.querySelector<HTMLButtonElement>('[data-theme-pack-option="tokyo-night"]');
    if (!tokyoBtn) throw new Error("missing tokyo-night button");
    await act(async () => {
      tokyoBtn.click();
      await Promise.resolve();
    });

    await vi.waitFor(() => {
      expect(document.documentElement.dataset.alphaTheme).toBe("tokyo-night");
      expect(document.documentElement.classList.contains("dark")).toBe(true);
    });

    const crispBtn = container.querySelector<HTMLButtonElement>('[data-theme-pack-option="crisp-light"]');
    if (!crispBtn) throw new Error("missing crisp-light button");
    await act(async () => {
      crispBtn.click();
      await Promise.resolve();
    });

    await vi.waitFor(() => {
      expect(document.documentElement.dataset.alphaTheme).toBe("crisp-light");
      expect(document.documentElement.classList.contains("light")).toBe(true);
    });

    const focusedNavBtn = container.querySelector<HTMLButtonElement>('[data-nav-mode-option="focused-home-back"]');
    if (!focusedNavBtn) throw new Error("missing focused-home-back option");
    await act(async () => {
      focusedNavBtn.click();
      await Promise.resolve();
    });

    await vi.waitFor(() => {
      expect(appliedNavs).toEqual(["FocusedHomeBack"]);
    });

    const resetBtn = container.querySelector<HTMLButtonElement>("[data-theme-reset]");
    if (!resetBtn) throw new Error("missing reset button");
    await act(async () => {
      resetBtn.click();
      await Promise.resolve();
    });

    await vi.waitFor(() => {
      expect(document.documentElement.dataset.alphaTheme).toBe("ink-dark");
      expect(appliedNavs).toEqual(["FocusedHomeBack", "StockRecents"]);
    });
    expect(appliedPacks).toEqual(["TokyoNight", "CrispLight", "InkDark"]);
  });

  it('preserves active theme pack and shows warning banner on atomic overlay rollback (spec/app/themes/index.md, "Every failed theme or navigation switch preserves the prior active selection")', async () => {
    const { container } = await renderAppearance({
      getStatus: () => Promise.resolve({ pack: "InkDark", mode: "StockRecents", osOverlaysAvailable: true }),
      applyTheme: () => Promise.resolve(false),
      setNavigationMode: () => Promise.resolve(false),
    });

    await vi.waitFor(() => {
      expect(container.querySelector('[data-theme-pack-option="gruvbox"]')).not.toBeNull();
    });

    const gruvboxBtn = container.querySelector<HTMLButtonElement>('[data-theme-pack-option="gruvbox"]');
    if (!gruvboxBtn) throw new Error("missing gruvbox button");
    await act(async () => {
      gruvboxBtn.click();
      await Promise.resolve();
    });

    await vi.waitFor(() => {
      expect(container.querySelector("[data-theme-error]")).not.toBeNull();
    });
    expect(document.documentElement.dataset.alphaTheme).toBe("ink-dark");

    const focusedBtn = container.querySelector<HTMLButtonElement>('[data-nav-mode-option="focused-home-back"]');
    if (!focusedBtn) throw new Error("missing nav toggle");
    await act(async () => {
      focusedBtn.click();
      await Promise.resolve();
    });

    await vi.waitFor(() => {
      expect(container.querySelector("[data-nav-error]")).not.toBeNull();
    });
  });

  it('exercises browser fallback port, ThemePackPicker props, and bidirectional spec ID mappers (spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically")', async () => {
    expect(ThemeBridge).toBeDefined();
    expect(liveThemeBridge).toBeDefined();
    expect(ThemePackPicker).toBeDefined();
    expect(SPEC_PACK_TO_ID[ID_TO_SPEC_PACK.everforest]).toBe("everforest");
    expect(SPEC_NAV_TO_ID[ID_TO_SPEC_NAV["focused-home-back"]]).toBe("focused-home-back");

    const browserPort = browserThemeBridgePort();
    expect(await browserPort.applyTheme("Catppuccin")).toBe(true);
    expect(await browserPort.setNavigationMode("FocusedHomeBack")).toBe(true);
    const saved = await createLiveThemeBridgePort().getStatus();
    expect(saved.pack).toBe("Catppuccin");
    expect(saved.mode).toBe("FocusedHomeBack");
    expect(saved.osOverlaysAvailable).toBe(false);

    applyThemePackToDocument("Everforest");
    expect(document.documentElement.dataset.alphaTheme).toBe("everforest");
  });
});

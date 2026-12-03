// spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically"
import { readFileSync } from "node:fs";
import path from "node:path";
import {
  DEFAULT_NAV_MODE_ID,
  DEFAULT_THEME_PACK_ID,
  NAV_MODES,
  NAV_MODE_IDS,
  NAV_MODE_OVERLAY_CATEGORY,
  THEME_CSS_VAR_KEYS,
  THEME_OVERLAY_CATEGORIES,
  THEME_PACKS,
  THEME_PACK_IDS,
  THEME_RRO_PRIORITY,
  THEME_RRO_TARGETS,
  THEME_RRO_TARGET_PACKAGES,
  contrastRatio,
  evaluateThemeContrast,
  generateAospThemeRroFiles,
  getNavMode,
  getThemePack,
  hexToSrgb,
  isNavModeId,
  isThemePackId,
  oklchToHex,
  oklchToSrgb,
  relativeLuminance,
  renderThemePacksCss,
  resolveThemeCssVariables,
  resolveThemeHexPalette,
} from "@repo/design-system";
import { describe, expect, it } from "vitest";

const REPO_ROOT = path.resolve(import.meta.dirname, "../../..");

describe("Curated OKLCH theme packs, WCAG contrast, and deterministic AOSP RRO output", () => {
  it('preserves 100% backwards compatibility of Ink Dark and Crisp Light with packages/design-system/tokens.json (spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically")', () => {
    const rawTokens = JSON.parse(
      readFileSync(path.join(REPO_ROOT, "packages/design-system/tokens.json"), "utf8"),
    ) as { color: { light: Record<string, string>; dark: Record<string, string> } };

    expect(THEME_PACK_IDS).toEqual(["ink-dark", "crisp-light", "tokyo-night", "gruvbox", "catppuccin", "everforest"]);
    expect(DEFAULT_THEME_PACK_ID).toBe("ink-dark");
    expect(DEFAULT_NAV_MODE_ID).toBe("stock-recents");
    expect(NAV_MODE_IDS).toEqual(["stock-recents", "focused-home-back"]);
    expect(NAV_MODE_OVERLAY_CATEGORY).toBe("ai.alphacompute.alpha.navmode");
    expect(THEME_RRO_PRIORITY).toBe(1010);
    expect(THEME_RRO_TARGETS).toEqual(["framework", "systemui", "launcher3", "settings"]);
    expect(THEME_RRO_TARGET_PACKAGES.framework).toBe("android");
    expect(THEME_OVERLAY_CATEGORIES.systemui).toBe("ai.alphacompute.alpha.theme.systemui");
    expect(Object.keys(THEME_CSS_VAR_KEYS).length).toBeGreaterThan(20);
    expect(isThemePackId("tokyo-night")).toBe(true);
    expect(isThemePackId("invalid-pack")).toBe(false);
    expect(isNavModeId("focused-home-back")).toBe(true);
    expect(isNavModeId("three-buttons")).toBe(false);
    expect(getNavMode("stock-recents").homeBackOnly).toBe(false);
    expect(getNavMode("focused-home-back").homeBackOnly).toBe(true);

    const inkDark = getThemePack("ink-dark");
    const crispLight = getThemePack("crisp-light");
    expect(inkDark.isDefault).toBe(true);
    expect(inkDark.palette.background).toBe(rawTokens.color.dark.background);
    expect(inkDark.palette.foreground).toBe(rawTokens.color.dark.foreground);
    expect(inkDark.palette.card).toBe(rawTokens.color.dark.card);
    expect(inkDark.palette.primary).toBe(rawTokens.color.dark.primary);
    expect(inkDark.palette.mutedForeground).toBe(rawTokens.color.dark["muted-foreground"]);

    expect(crispLight.palette.background).toBe(rawTokens.color.light.background);
    expect(crispLight.palette.foreground).toBe(rawTokens.color.light.foreground);
    expect(crispLight.palette.card).toBe(rawTokens.color.light.card);
    expect(crispLight.palette.primary).toBe(rawTokens.color.light.primary);
    expect(crispLight.palette.mutedForeground).toBe(rawTokens.color.light["muted-foreground"]);

    expect(oklchToHex(crispLight.palette.primary)).toBe("#0000FF");
    expect(oklchToSrgb(inkDark.palette.background)).toEqual({ r: 0, g: 0, b: 0 });
    expect(hexToSrgb("#FFFFFF")).toEqual({ r: 1, g: 1, b: 1 });
    expect(relativeLuminance("#FFFFFF")).toBeCloseTo(1, 5);
    expect(contrastRatio("#FFFFFF", "#000000")).toBeCloseTo(21, 5);
  });

  it('passes WCAG 2.1 AA/AAA contrast checks for all six curated OKLCH theme packs (spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically")', () => {
    for (const pack of THEME_PACKS) {
      const checks = evaluateThemeContrast(pack);
      expect(checks.length).toBeGreaterThanOrEqual(9);
      for (const check of checks) {
        expect(check.pass, `${pack.id} ${check.pair}: ${String(check.ratio)} < ${String(check.minimum)}`).toBe(true);
      }
      const hex = resolveThemeHexPalette(pack);
      const cssVars = resolveThemeCssVariables(pack);
      expect(hex.background).toMatch(/^#[0-9A-F]{6}$/);
      expect(cssVars["--primary"]).toBe(pack.palette.primary);
    }
  });

  it('matches committed AOSP RRO theme packs, packs.css, and toggleable nav-mode overlays byte-for-byte (spec/app/themes/index.md, "Reading device theme status loads the persisted pack, navigation mode, and whether full-OS RRO overlays are available")', () => {
    const generated = generateAospThemeRroFiles(THEME_PACKS);
    expect(generated.length).toBe(57);
    for (const file of generated) {
      const committed = readFileSync(path.join(REPO_ROOT, "apps/app/aosp/themes", file.relativePath), "utf8");
      expect(committed).toBe(file.content);
    }
    const committedCss = readFileSync(path.join(REPO_ROOT, "packages/design-system/themes/packs.css"), "utf8");
    expect(committedCss).toBe(renderThemePacksCss(THEME_PACKS));
    for (const pack of THEME_PACKS) {
      expect(committedCss).toContain(`[data-alpha-theme="${pack.id}"],`);
      expect(committedCss).toContain(`:root[data-alpha-theme="${pack.id}"],`);
      expect(committedCss).toContain(`:root:not(.light)[data-alpha-theme="${pack.id}"] {`);
    }

    const navPolicy = JSON.parse(
      readFileSync(path.join(REPO_ROOT, "apps/app/aosp/branding/nav-mode/nav-mode-policy.json"), "utf8"),
    ) as { category: string; defaultMode: string; modes: Array<{ id: string; overlayPackage: string; homeBackOnly: boolean }> };
    expect(navPolicy.category).toBe(NAV_MODE_OVERLAY_CATEGORY);
    expect(navPolicy.defaultMode).toBe("stock-recents");
    expect(navPolicy.modes.map((m) => m.id)).toEqual(NAV_MODES.map((m) => m.id));
    expect(navPolicy.modes[0]?.homeBackOnly).toBe(false);
    expect(navPolicy.modes[1]?.homeBackOnly).toBe(true);
  });
});

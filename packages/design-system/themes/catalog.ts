import { contrastRatio, oklchToHex, type OklchColor, type ThemeHexColor } from "./color.ts";

/** Canonical identifier for each curated Alpha full-OS theme pack. */
export const THEME_PACK_IDS = [
  "ink-dark",
  "crisp-light",
  "tokyo-night",
  "gruvbox",
  "catppuccin",
  "everforest",
] as const;

/** Union of the six curated Alpha full-OS theme pack IDs. */
export type ThemePackId = (typeof THEME_PACK_IDS)[number];

/** Default boot and fallback full-OS theme pack. */
export const DEFAULT_THEME_PACK_ID: ThemePackId = "ink-dark";

/** Color scheme polarity of a curated theme pack. */
export type ThemeColorScheme = "dark" | "light";

/** Target AOSP packages covered by every curated full-OS theme pack RRO bundle. */
export const THEME_RRO_TARGETS = [
  "framework",
  "systemui",
  "launcher3",
  "settings",
] as const;

/** One AOSP RRO target key inside a full-OS theme pack. */
export type ThemeRroTarget = (typeof THEME_RRO_TARGETS)[number];

/** Canonical navigation policy modes toggled via mutable Launcher3 RROs. */
export const NAV_MODE_IDS = ["stock-recents", "focused-home-back"] as const;

/** Union of supported AOSP navigation policy modes. */
export type NavModeId = (typeof NAV_MODE_IDS)[number];

/** Default navigation mode preserving stock Android Recents gestures. */
export const DEFAULT_NAV_MODE_ID: NavModeId = "stock-recents";

/** Exclusive OverlayManager category for Alpha toggleable navigation mode overlays. */
export const NAV_MODE_OVERLAY_CATEGORY = "ai.alphacompute.alpha.navmode";

/** Metadata describing one toggleable AOSP navigation policy mode. */
export interface NavModeSpec {
  readonly id: NavModeId;
  readonly name: string;
  readonly summary: string;
  readonly overlayModuleName: string;
  readonly overlayPackage: string;
  readonly homeBackOnly: boolean;
  readonly isDefault: boolean;
}

/** Semantic OKLCH palette keys shared across Alpha web/app CSS tokens and AOSP RROs. */
export interface ThemePalette {
  readonly background: OklchColor;
  readonly foreground: OklchColor;
  readonly card: OklchColor;
  readonly cardForeground: OklchColor;
  readonly popover: OklchColor;
  readonly popoverForeground: OklchColor;
  readonly primary: OklchColor;
  readonly primaryForeground: OklchColor;
  readonly secondary: OklchColor;
  readonly secondaryForeground: OklchColor;
  readonly muted: OklchColor;
  readonly mutedForeground: OklchColor;
  readonly accent: OklchColor;
  readonly accentForeground: OklchColor;
  readonly destructive: OklchColor;
  readonly destructiveForeground: OklchColor;
  readonly border: OklchColor;
  readonly input: OklchColor;
  readonly ring: OklchColor;
  readonly ok: OklchColor;
  readonly warn: OklchColor;
  readonly statusOk: OklchColor;
  readonly statusWarn: OklchColor;
  readonly statusError: OklchColor;
  readonly info: OklchColor;
  readonly alpha: OklchColor;
  readonly alphaForeground: OklchColor;
}

/** Hexadecimal sRGB counterpart of {@link ThemePalette} derived deterministically from OKLCH. */
export type ThemeHexPalette = {
  readonly [K in keyof ThemePalette]: ThemeHexColor;
};

/** RRO package metadata per AOSP target for one curated theme pack. */
export interface ThemeOverlayBundle {
  readonly framework: string;
  readonly systemui: string;
  readonly launcher3: string;
  readonly settings: string;
}

/** Complete single-source-of-truth definition of one curated Alpha full-OS theme pack. */
export interface ThemePack {
  readonly id: ThemePackId;
  readonly slug: string;
  readonly modulePrefix: string;
  readonly name: string;
  readonly description: string;
  readonly scheme: ThemeColorScheme;
  readonly isDefault: boolean;
  readonly overlays: ThemeOverlayBundle;
  readonly palette: ThemePalette;
}

/** One WCAG 2.1 contrast check evaluated for a theme pack. */
export interface ThemeContrastCheck {
  readonly pair: string;
  readonly ratio: number;
  readonly minimum: number;
  readonly pass: boolean;
}

/** Mapping from camelCase palette keys to CSS custom property names in `@repo/design-system`. */
export const THEME_CSS_VAR_KEYS: Readonly<Record<keyof ThemePalette, `--${string}`>> = {
  background: "--background",
  foreground: "--foreground",
  card: "--card",
  cardForeground: "--card-foreground",
  popover: "--popover",
  popoverForeground: "--popover-foreground",
  primary: "--primary",
  primaryForeground: "--primary-foreground",
  secondary: "--secondary",
  secondaryForeground: "--secondary-foreground",
  muted: "--muted",
  mutedForeground: "--muted-foreground",
  accent: "--accent",
  accentForeground: "--accent-foreground",
  destructive: "--destructive",
  destructiveForeground: "--destructive-foreground",
  border: "--border",
  input: "--input",
  ring: "--ring",
  ok: "--ok",
  warn: "--warn",
  statusOk: "--status-ok",
  statusWarn: "--status-warn",
  statusError: "--status-error",
  info: "--info",
  alpha: "--alpha",
  alphaForeground: "--alpha-foreground",
};

/** Exclusive OverlayManager category per AOSP RRO target. */
export const THEME_OVERLAY_CATEGORIES: Readonly<Record<ThemeRroTarget, string>> = {
  framework: "ai.alphacompute.alpha.theme.framework",
  systemui: "ai.alphacompute.alpha.theme.systemui",
  launcher3: "ai.alphacompute.alpha.theme.launcher3",
  settings: "ai.alphacompute.alpha.theme.settings",
};

/** Target Android package name per AOSP RRO target. */
export const THEME_RRO_TARGET_PACKAGES: Readonly<Record<ThemeRroTarget, string>> = {
  framework: "android",
  systemui: "com.android.systemui",
  launcher3: "com.android.launcher3",
  settings: "com.android.settings",
};

function overlayBundleFor(slug: string): ThemeOverlayBundle {
  return {
    framework: `ai.alphacompute.alpha.theme.${slug}.framework`,
    systemui: `ai.alphacompute.alpha.theme.${slug}.systemui`,
    launcher3: `ai.alphacompute.alpha.theme.${slug}.launcher3`,
    settings: `ai.alphacompute.alpha.theme.${slug}.settings`,
  };
}

/** Curated Alpha full-OS theme packs in presentation order. */
export const THEME_PACKS: readonly ThemePack[] = [
  {
    id: "ink-dark",
    slug: "inkdark",
    modulePrefix: "AlphaThemeInkDark",
    name: "Ink Dark",
    description: "True OLED black with crisp white type and Alpha cobalt accents.",
    scheme: "dark",
    isDefault: true,
    overlays: overlayBundleFor("inkdark"),
    palette: {
      background: "oklch(0 0 0)",
      foreground: "oklch(1 0 0)",
      card: "oklch(0.14957712 0 0)",
      cardForeground: "oklch(1 0 0)",
      popover: "oklch(0.14957712 0 0)",
      popoverForeground: "oklch(1 0 0)",
      primary: "oklch(0.70366126 0.15682550 277.95756294)",
      primaryForeground: "oklch(0 0 0)",
      secondary: "oklch(0.19573496 0 0)",
      secondaryForeground: "oklch(1 0 0)",
      muted: "oklch(0.19573496 0 0)",
      mutedForeground: "oklch(0.65004127 0 0)",
      accent: "oklch(0.26861828 0 0)",
      accentForeground: "oklch(1 0 0)",
      destructive: "oklch(0.71 0.183 27)",
      destructiveForeground: "oklch(0 0 0)",
      border: "oklch(0.26861828 0 0)",
      input: "oklch(0.528 0 0)",
      ring: "oklch(0.704 0.157 278)",
      ok: "oklch(0.727 0.208 148.3)",
      warn: "oklch(0.761 0.159 77.7)",
      statusOk: "oklch(0.5685 0.1522 147.98)",
      statusWarn: "oklch(0.7605 0.1587 77.67)",
      statusError: "oklch(0.5785 0.2063 29.01)",
      info: "oklch(0.704 0.157 278)",
      alpha: "oklch(0.70366126 0.15682550 277.95756294)",
      alphaForeground: "oklch(0 0 0)",
    },
  },
  {
    id: "crisp-light",
    slug: "crisplight",
    modulePrefix: "AlphaThemeCrispLight",
    name: "Crisp Light",
    description: "High-contrast paper white with pure ink black and electric cobalt.",
    scheme: "light",
    isDefault: false,
    overlays: overlayBundleFor("crisplight"),
    palette: {
      background: "oklch(1 0 0)",
      foreground: "oklch(0 0 0)",
      card: "oklch(0.98510365 0 0)",
      cardForeground: "oklch(0 0 0)",
      popover: "oklch(1 0 0)",
      popoverForeground: "oklch(0 0 0)",
      primary: "oklch(0.45201372 0.31321437 264.05202064)",
      primaryForeground: "oklch(1 0 0)",
      secondary: "oklch(0.96415350 0 0)",
      secondaryForeground: "oklch(0 0 0)",
      muted: "oklch(0.96415350 0 0)",
      mutedForeground: "oklch(0.51027835 0 0)",
      accent: "oklch(0.92493954 0 0)",
      accentForeground: "oklch(0 0 0)",
      destructive: "oklch(0.532 0.198 27.9)",
      destructiveForeground: "oklch(1 0 0)",
      border: "oklch(0.91583147 0 0)",
      input: "oklch(0.64 0 0)",
      ring: "oklch(0.45201372 0.31321437 264.05202064)",
      ok: "oklch(0.509 0.134 149.4)",
      warn: "oklch(0.514 0.111 70.3)",
      statusOk: "oklch(0.5685 0.1522 147.98)",
      statusWarn: "oklch(0.7605 0.1587 77.67)",
      statusError: "oklch(0.5785 0.2063 29.01)",
      info: "oklch(0.354 0.245 264.1)",
      alpha: "oklch(0.45201372 0.31321437 264.05202064)",
      alphaForeground: "oklch(1 0 0)",
    },
  },
  {
    id: "tokyo-night",
    slug: "tokyonight",
    modulePrefix: "AlphaThemeTokyoNight",
    name: "Tokyo Night",
    description: "Deep midnight indigo surfaces with luminous moonlight blue accents.",
    scheme: "dark",
    isDefault: false,
    overlays: overlayBundleFor("tokyonight"),
    palette: {
      background: "oklch(0.215 0.025 273)",
      foreground: "oklch(0.865 0.048 271)",
      card: "oklch(0.258 0.032 272)",
      cardForeground: "oklch(0.865 0.048 271)",
      popover: "oklch(0.258 0.032 272)",
      popoverForeground: "oklch(0.865 0.048 271)",
      primary: "oklch(0.735 0.135 262)",
      primaryForeground: "oklch(0.18 0.024 273)",
      secondary: "oklch(0.305 0.036 272)",
      secondaryForeground: "oklch(0.865 0.048 271)",
      muted: "oklch(0.305 0.036 272)",
      mutedForeground: "oklch(0.72 0.035 270)",
      accent: "oklch(0.345 0.042 270)",
      accentForeground: "oklch(0.91 0.032 270)",
      destructive: "oklch(0.72 0.165 15)",
      destructiveForeground: "oklch(0.18 0.024 273)",
      border: "oklch(0.365 0.042 272)",
      input: "oklch(0.54 0.04 271)",
      ring: "oklch(0.735 0.135 262)",
      ok: "oklch(0.79 0.125 135)",
      warn: "oklch(0.8 0.115 76)",
      statusOk: "oklch(0.79 0.125 135)",
      statusWarn: "oklch(0.8 0.115 76)",
      statusError: "oklch(0.72 0.165 15)",
      info: "oklch(0.81 0.105 224)",
      alpha: "oklch(0.735 0.135 262)",
      alphaForeground: "oklch(0.18 0.024 273)",
    },
  },
  {
    id: "gruvbox",
    slug: "gruvbox",
    modulePrefix: "AlphaThemeGruvbox",
    name: "Gruvbox",
    description: "Warm charcoal and cream parchment paired with retro amber gold.",
    scheme: "dark",
    isDefault: false,
    overlays: overlayBundleFor("gruvbox"),
    palette: {
      background: "oklch(0.245 0.008 70)",
      foreground: "oklch(0.895 0.042 84)",
      card: "oklch(0.285 0.009 70)",
      cardForeground: "oklch(0.895 0.042 84)",
      popover: "oklch(0.285 0.009 70)",
      popoverForeground: "oklch(0.895 0.042 84)",
      primary: "oklch(0.82 0.145 83)",
      primaryForeground: "oklch(0.21 0.008 70)",
      secondary: "oklch(0.335 0.011 66)",
      secondaryForeground: "oklch(0.895 0.042 84)",
      muted: "oklch(0.335 0.011 66)",
      mutedForeground: "oklch(0.755 0.028 76)",
      accent: "oklch(0.39 0.014 66)",
      accentForeground: "oklch(0.92 0.036 84)",
      destructive: "oklch(0.72 0.175 29)",
      destructiveForeground: "oklch(0.21 0.008 70)",
      border: "oklch(0.41 0.015 66)",
      input: "oklch(0.56 0.02 70)",
      ring: "oklch(0.82 0.145 83)",
      ok: "oklch(0.77 0.14 114)",
      warn: "oklch(0.75 0.155 56)",
      statusOk: "oklch(0.77 0.14 114)",
      statusWarn: "oklch(0.75 0.155 56)",
      statusError: "oklch(0.72 0.175 29)",
      info: "oklch(0.73 0.068 190)",
      alpha: "oklch(0.82 0.145 83)",
      alphaForeground: "oklch(0.21 0.008 70)",
    },
  },
  {
    id: "catppuccin",
    slug: "catppuccin",
    modulePrefix: "AlphaThemeCatppuccin",
    name: "Catppuccin",
    description: "Velvety Mocha slate with soft lavender type and pastel mauve accents.",
    scheme: "dark",
    isDefault: false,
    overlays: overlayBundleFor("catppuccin"),
    palette: {
      background: "oklch(0.235 0.024 282)",
      foreground: "oklch(0.88 0.036 271)",
      card: "oklch(0.278 0.026 280)",
      cardForeground: "oklch(0.88 0.036 271)",
      popover: "oklch(0.278 0.026 280)",
      popoverForeground: "oklch(0.88 0.036 271)",
      primary: "oklch(0.79 0.125 304)",
      primaryForeground: "oklch(0.19 0.022 282)",
      secondary: "oklch(0.325 0.028 279)",
      secondaryForeground: "oklch(0.88 0.036 271)",
      muted: "oklch(0.325 0.028 279)",
      mutedForeground: "oklch(0.755 0.028 275)",
      accent: "oklch(0.38 0.03 278)",
      accentForeground: "oklch(0.91 0.03 271)",
      destructive: "oklch(0.74 0.145 8)",
      destructiveForeground: "oklch(0.19 0.022 282)",
      border: "oklch(0.41 0.03 278)",
      input: "oklch(0.57 0.03 277)",
      ring: "oklch(0.79 0.125 304)",
      ok: "oklch(0.84 0.11 144)",
      warn: "oklch(0.84 0.115 62)",
      statusOk: "oklch(0.84 0.11 144)",
      statusWarn: "oklch(0.84 0.115 62)",
      statusError: "oklch(0.74 0.145 8)",
      info: "oklch(0.8 0.095 245)",
      alpha: "oklch(0.79 0.125 304)",
      alphaForeground: "oklch(0.19 0.022 282)",
    },
  },
  {
    id: "everforest",
    slug: "everforest",
    modulePrefix: "AlphaThemeEverforest",
    name: "Everforest",
    description: "Calm pine slate and warm ivory text with soft sage-moss highlights.",
    scheme: "dark",
    isDefault: false,
    overlays: overlayBundleFor("everforest"),
    palette: {
      background: "oklch(0.255 0.015 215)",
      foreground: "oklch(0.86 0.032 90)",
      card: "oklch(0.295 0.017 210)",
      cardForeground: "oklch(0.86 0.032 90)",
      popover: "oklch(0.295 0.017 210)",
      popoverForeground: "oklch(0.86 0.032 90)",
      primary: "oklch(0.79 0.092 130)",
      primaryForeground: "oklch(0.21 0.015 215)",
      secondary: "oklch(0.345 0.019 205)",
      secondaryForeground: "oklch(0.86 0.032 90)",
      muted: "oklch(0.345 0.019 205)",
      mutedForeground: "oklch(0.755 0.022 120)",
      accent: "oklch(0.395 0.02 200)",
      accentForeground: "oklch(0.9 0.03 90)",
      destructive: "oklch(0.735 0.125 18)",
      destructiveForeground: "oklch(0.21 0.015 215)",
      border: "oklch(0.425 0.02 195)",
      input: "oklch(0.58 0.02 145)",
      ring: "oklch(0.79 0.092 130)",
      ok: "oklch(0.79 0.092 130)",
      warn: "oklch(0.81 0.09 88)",
      statusOk: "oklch(0.79 0.092 130)",
      statusWarn: "oklch(0.81 0.09 88)",
      statusError: "oklch(0.735 0.125 18)",
      info: "oklch(0.77 0.06 180)",
      alpha: "oklch(0.79 0.092 130)",
      alphaForeground: "oklch(0.21 0.015 215)",
    },
  },
];

/** Canonical toggleable AOSP navigation policy specifications. */
export const NAV_MODES: readonly NavModeSpec[] = [
  {
    id: "stock-recents",
    name: "Stock Android gestures",
    summary: "Home, Back, Recents overview, and quick app switching.",
    overlayModuleName: "AlphaNavModeStockRecentsOverlay",
    overlayPackage: "ai.alphacompute.alpha.navmode.stockrecents",
    homeBackOnly: false,
    isDefault: true,
  },
  {
    id: "focused-home-back",
    name: "Focused Home & Back",
    summary: "Direct Home and Back gestures with Recents overview disabled.",
    overlayModuleName: "AlphaNavModeFocusedHomeBackOverlay",
    overlayPackage: "ai.alphacompute.alpha.navmode.focusedhomeback",
    homeBackOnly: true,
    isDefault: false,
  },
];

const THEME_PACK_MAP: ReadonlyMap<ThemePackId, ThemePack> = new Map(
  THEME_PACKS.map((pack) => [pack.id, pack]),
);

const NAV_MODE_MAP: ReadonlyMap<NavModeId, NavModeSpec> = new Map(
  NAV_MODES.map((mode) => [mode.id, mode]),
);

/** Type guard verifying that a string is a supported {@link ThemePackId}. */
export function isThemePackId(value: string): value is ThemePackId {
  return THEME_PACK_MAP.has(value as ThemePackId);
}

/** Look up one curated theme pack by ID, throwing if unknown. */
export function getThemePack(id: ThemePackId): ThemePack {
  const pack = THEME_PACK_MAP.get(id);
  if (!pack) {
    throw new Error(`Unknown theme pack: ${String(id)}`);
  }
  return pack;
}

/** Type guard verifying that a string is a supported {@link NavModeId}. */
export function isNavModeId(value: string): value is NavModeId {
  return NAV_MODE_MAP.has(value as NavModeId);
}

/** Look up one navigation mode specification by ID, throwing if unknown. */
export function getNavMode(id: NavModeId): NavModeSpec {
  const mode = NAV_MODE_MAP.get(id);
  if (!mode) {
    throw new Error(`Unknown navigation mode: ${String(id)}`);
  }
  return mode;
}

/** Resolve every OKLCH color token in a theme pack into deterministic `#RRGGBB` sRGB hex. */
export function resolveThemeHexPalette(pack: ThemePack): ThemeHexPalette {
  const entries = (Object.keys(pack.palette) as (keyof ThemePalette)[]).map(
    (key) => [key, oklchToHex(pack.palette[key])] as const,
  );
  return Object.fromEntries(entries) as unknown as ThemeHexPalette;
}

/** Resolve CSS custom property assignments (`--background`, `--primary`, ...) for a theme pack. */
export function resolveThemeCssVariables(pack: ThemePack): Readonly<Record<`--${string}`, OklchColor>> {
  const entries = (Object.keys(THEME_CSS_VAR_KEYS) as (keyof ThemePalette)[]).map(
    (key) => [THEME_CSS_VAR_KEYS[key], pack.palette[key]] as const,
  );
  return Object.fromEntries(entries) as Record<`--${string}`, OklchColor>;
}

/** Evaluate mandatory WCAG 2.1 AA/AAA contrast pairs for a theme pack. */
export function evaluateThemeContrast(pack: ThemePack): readonly ThemeContrastCheck[] {
  const hex = resolveThemeHexPalette(pack);
  const pairs: readonly (readonly [string, ThemeHexColor, ThemeHexColor, number])[] = [
    ["foreground/background", hex.foreground, hex.background, 7.0],
    ["cardForeground/card", hex.cardForeground, hex.card, 7.0],
    ["mutedForeground/background", hex.mutedForeground, hex.background, 4.5],
    ["mutedForeground/card", hex.mutedForeground, hex.card, 4.5],
    ["primaryForeground/primary", hex.primaryForeground, hex.primary, 4.5],
    ["primary/background", hex.primary, hex.background, 4.5],
    ["destructiveForeground/destructive", hex.destructiveForeground, hex.destructive, 4.5],
    ["accentForeground/accent", hex.accentForeground, hex.accent, 4.5],
    ["alphaForeground/alpha", hex.alphaForeground, hex.alpha, 4.5],
  ];
  return pairs.map(([pair, fg, bg, minimum]) => {
    const ratio = Math.round(contrastRatio(fg, bg) * 100) / 100;
    return { pair, ratio, minimum, pass: ratio >= minimum };
  });
}

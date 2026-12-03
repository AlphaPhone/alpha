/** Validated uppercase `#RRGGBB` sRGB hexadecimal color string. */
export type ThemeHexColor = `#${string}`;

/** Validated CSS `oklch(L C H)` color string. */
export type OklchColor = `oklch(${string})`;

/** Parsed linear sRGB color components in the unit interval `[0, 1]`. */
export interface SrgbChannels {
  readonly r: number;
  readonly g: number;
  readonly b: number;
}

const OKLCH_REGEX = /^oklch\(\s*([0-9]*\.?[0-9]+)\s+([0-9]*\.?[0-9]+)\s+([0-9]*\.?[0-9]+)\s*\)$/;
const HEX_REGEX = /^#[0-9A-F]{6}$/;

function clampUnit(value: number): number {
  if (value <= 0) return 0;
  if (value >= 1) return 1;
  return value;
}

function linearToSrgbChannel(channel: number): number {
  const clamped = clampUnit(channel);
  return clamped <= 0.0031308
    ? 12.92 * clamped
    : 1.055 * (clamped ** (1 / 2.4)) - 0.055;
}

function srgbToLinearChannel(channel: number): number {
  const clamped = clampUnit(channel);
  return clamped <= 0.04045
    ? clamped / 12.92
    : ((clamped + 0.055) / 1.055) ** 2.4;
}

function byteHex(channel: number): string {
  return Math.round(clampUnit(channel) * 255).toString(16).toUpperCase().padStart(2, "0");
}

/** Parse an opaque CSS `oklch(L C H)` string into clamped sRGB channels in `[0, 1]`. */
export function oklchToSrgb(input: string): SrgbChannels {
  const match = OKLCH_REGEX.exec(input.trim());
  if (!match) {
    throw new Error(`Invalid oklch color: "${input}"`);
  }
  const lightness = Number(match[1]);
  const chroma = Number(match[2]);
  const hue = Number(match[3]);
  if (
    !Number.isFinite(lightness) || lightness < 0 || lightness > 1
    || !Number.isFinite(chroma) || chroma < 0
    || !Number.isFinite(hue) || hue < 0 || hue > 360
  ) {
    throw new Error(`Out-of-range oklch color: "${input}"`);
  }
  const radians = (hue * Math.PI) / 180;
  const a = chroma * Math.cos(radians);
  const b = chroma * Math.sin(radians);
  const l = (lightness + 0.3963377774 * a + 0.2158037573 * b) ** 3;
  const m = (lightness - 0.1055613458 * a - 0.0638541728 * b) ** 3;
  const s = (lightness - 0.0894841775 * a - 1.291485548 * b) ** 3;
  return {
    r: linearToSrgbChannel(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s),
    g: linearToSrgbChannel(-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s),
    b: linearToSrgbChannel(-0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s),
  };
}

/** Convert an opaque CSS `oklch(L C H)` string into an uppercase `#RRGGBB` sRGB hex color. */
export function oklchToHex(input: string): ThemeHexColor {
  const { r, g, b } = oklchToSrgb(input);
  const hex = `#${byteHex(r)}${byteHex(g)}${byteHex(b)}`;
  if (!HEX_REGEX.test(hex)) {
    throw new Error(`Failed to format hex color for "${input}"`);
  }
  return hex as ThemeHexColor;
}

/** Parse an uppercase or lowercase `#RRGGBB` string into sRGB channels in `[0, 1]`. */
export function hexToSrgb(hex: string): SrgbChannels {
  const normalized = hex.trim().toUpperCase();
  if (!HEX_REGEX.test(normalized)) {
    throw new Error(`Invalid hex color: "${hex}"`);
  }
  return {
    r: Number.parseInt(normalized.slice(1, 3), 16) / 255,
    g: Number.parseInt(normalized.slice(3, 5), 16) / 255,
    b: Number.parseInt(normalized.slice(5, 7), 16) / 255,
  };
}

/** Compute WCAG 2.1 relative luminance for a `#RRGGBB` or `oklch(...)` color. */
export function relativeLuminance(color: string): number {
  const channels = color.trim().startsWith("#") ? hexToSrgb(color) : oklchToSrgb(color);
  const r = srgbToLinearChannel(channels.r);
  const g = srgbToLinearChannel(channels.g);
  const b = srgbToLinearChannel(channels.b);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

/** Compute the WCAG 2.1 contrast ratio between two `#RRGGBB` or `oklch(...)` colors. */
export function contrastRatio(foreground: string, background: string): number {
  const l1 = relativeLuminance(foreground);
  const l2 = relativeLuminance(background);
  const lighter = Math.max(l1, l2);
  const darker = Math.min(l1, l2);
  return (lighter + 0.05) / (darker + 0.05);
}

import {
  THEME_CSS_VAR_KEYS,
  THEME_OVERLAY_CATEGORIES,
  THEME_PACKS,
  THEME_RRO_TARGET_PACKAGES,
  THEME_RRO_TARGETS,
  evaluateThemeContrast,
  resolveThemeHexPalette,
  type ThemeHexPalette,
  type ThemePack,
  type ThemePalette,
  type ThemeRroTarget,
} from "./catalog.ts";

/** Priority assigned to mutable user-selectable full-OS theme RROs (above base branding 999 and Launcher3 1000). */
export const THEME_RRO_PRIORITY = 1010;

/** One deterministic generated file relative to `apps/app/aosp/themes/`. */
export interface GeneratedThemeRroFile {
  readonly relativePath: string;
  readonly content: string;
}

/** Serialized manifest entry describing one curated theme pack for build validation. */
export interface ThemePackManifestEntry {
  readonly id: ThemePack["id"];
  readonly name: string;
  readonly scheme: ThemePack["scheme"];
  readonly isDefault: boolean;
  readonly overlays: ThemePack["overlays"];
  readonly seedHex: string;
  readonly hexPalette: ThemeHexPalette;
  readonly minContrastPass: boolean;
}

const TARGET_MODULE_SUFFIX: Readonly<Record<ThemeRroTarget, string>> = {
  framework: "Framework",
  systemui: "SystemUI",
  launcher3: "Launcher3",
  settings: "Settings",
};

function escapeXml(value: string): string {
  return value
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
}

function renderColorsXml(entries: readonly (readonly [string, string])[], packId: string, target: ThemeRroTarget): string {
  const sorted = [...entries].sort((a, b) => a[0].localeCompare(b[0]));
  return [
    '<?xml version="1.0" encoding="utf-8"?>',
    `<!-- Generated from packages/design-system/themes (${packId} -> ${target}) -->`,
    "<resources>",
    ...sorted.map(([name, value]) => `  <color name="${escapeXml(name)}">${escapeXml(value)}</color>`),
    "</resources>",
    "",
  ].join("\n");
}

function renderOverlayManifest(packageName: string, targetPackage: string, category: string): string {
  return [
    '<?xml version="1.0" encoding="utf-8"?>',
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android"',
    `    package="${escapeXml(packageName)}">`,
    '    <application android:hasCode="false" />',
    "    <overlay",
    `        android:category="${escapeXml(category)}"`,
    '        android:isStatic="false"',
    `        android:priority="${String(THEME_RRO_PRIORITY)}"`,
    `        android:targetPackage="${escapeXml(targetPackage)}" />`,
    "</manifest>",
    "",
  ].join("\n");
}

function buildFrameworkColorEntries(pack: ThemePack, hex: ThemeHexPalette): readonly (readonly [string, string])[] {
  const base: (readonly [string, string])[] = [
    ["accent_device_default_dark", hex.primary],
    ["accent_device_default_light", hex.primary],
    ["background_device_default_dark", hex.background],
    ["background_device_default_light", hex.background],
    ["config_defaultNotificationColor", `#FF${hex.primary.slice(1)}`],
    ["primary_dark_device_default_settings", hex.background],
    ["primary_device_default_dark", hex.background],
    ["primary_device_default_light", hex.background],
    ["primary_device_default_settings", hex.background],
    ["surface_dark", hex.card],
    ["surface_header_dark", hex.secondary],
    ["surface_variant_dark", hex.accent],
  ];
  if (pack.scheme === "light") {
    return [
      ...base,
      ["system_on_primary_container_light", hex.foreground],
      ["system_on_primary_light", hex.primaryForeground],
      ["system_on_surface_light", hex.foreground],
      ["system_on_surface_variant_light", hex.mutedForeground],
      ["system_outline_light", hex.input],
      ["system_outline_variant_light", hex.border],
      ["system_primary_container_light", hex.accent],
      ["system_primary_light", hex.primary],
      ["system_surface_container_high_light", hex.secondary],
      ["system_surface_container_highest_light", hex.accent],
      ["system_surface_container_light", hex.card],
      ["system_surface_container_low_light", hex.card],
      ["system_surface_container_lowest_light", hex.background],
      ["system_surface_light", hex.background],
      ["system_surface_tint_light", hex.primary],
      ["system_surface_variant_light", hex.muted],
    ];
  }
  return [
    ...base,
    ["system_on_primary_container_dark", hex.primaryForeground],
    ["system_on_primary_dark", hex.primaryForeground],
    ["system_on_surface_dark", hex.foreground],
    ["system_on_surface_variant_dark", hex.mutedForeground],
    ["system_outline_dark", hex.input],
    ["system_outline_variant_dark", hex.border],
    ["system_primary_container_dark", hex.primary],
    ["system_primary_dark", hex.primary],
    ["system_primary_dim_dark", hex.ring],
    ["system_surface_bright_dark", hex.accent],
    ["system_surface_container_dark", hex.card],
    ["system_surface_container_high_dark", hex.secondary],
    ["system_surface_container_highest_dark", hex.accent],
    ["system_surface_container_low_dark", hex.card],
    ["system_surface_container_lowest_dark", hex.background],
    ["system_surface_dark", hex.background],
    ["system_surface_dim_dark", hex.background],
    ["system_surface_tint_dark", hex.primary],
    ["system_surface_variant_dark", hex.accent],
    ["system_under_surface_dark", hex.background],
  ];
}

function buildSystemUiColorEntries(hex: ThemeHexPalette): readonly (readonly [string, string])[] {
  return [
    ["alpha_theme_accent", hex.accent],
    ["alpha_theme_background", hex.background],
    ["alpha_theme_border", hex.border],
    ["alpha_theme_card", hex.card],
    ["alpha_theme_destructive", hex.destructive],
    ["alpha_theme_foreground", hex.foreground],
    ["alpha_theme_muted", hex.muted],
    ["alpha_theme_muted_foreground", hex.mutedForeground],
    ["alpha_theme_ok", hex.ok],
    ["alpha_theme_primary", hex.primary],
    ["alpha_theme_primary_foreground", hex.primaryForeground],
    ["alpha_theme_warn", hex.warn],
    ["biometric_dialog_accent", hex.primary],
    ["material_dynamic_primary80", hex.primary],
    ["notification_shade_background_color", hex.background],
    ["qs_tile_icon_active", hex.primaryForeground],
    ["shade_scrim_background_dark", hex.background],
  ];
}

function buildLauncher3ColorEntries(hex: ThemeHexPalette): readonly (readonly [string, string])[] {
  return [
    ["all_apps_bg_hand_off", hex.background],
    ["all_apps_label_text", hex.foreground],
    ["all_apps_tabs_background", hex.secondary],
    ["alpha_color_accent", hex.accent],
    ["alpha_color_accent_foreground", hex.accentForeground],
    ["alpha_color_background", hex.background],
    ["alpha_color_border", hex.border],
    ["alpha_color_card", hex.card],
    ["alpha_color_card_foreground", hex.cardForeground],
    ["alpha_color_destructive", hex.destructive],
    ["alpha_color_destructive_foreground", hex.destructiveForeground],
    ["alpha_color_foreground", hex.foreground],
    ["alpha_color_info", hex.info],
    ["alpha_color_input", hex.input],
    ["alpha_color_muted", hex.muted],
    ["alpha_color_muted_foreground", hex.mutedForeground],
    ["alpha_color_ok", hex.ok],
    ["alpha_color_popover", hex.popover],
    ["alpha_color_popover_foreground", hex.popoverForeground],
    ["alpha_color_primary", hex.primary],
    ["alpha_color_primary_foreground", hex.primaryForeground],
    ["alpha_color_ring", hex.ring],
    ["alpha_color_secondary", hex.secondary],
    ["alpha_color_secondary_foreground", hex.secondaryForeground],
    ["alpha_color_status_error", hex.statusError],
    ["alpha_color_status_ok", hex.statusOk],
    ["alpha_color_status_warn", hex.statusWarn],
    ["alpha_color_warn", hex.warn],
    ["folder_background_dark", hex.card],
    ["folder_background_light", hex.card],
    ["folder_dot_color", hex.primary],
    ["launcher_accent_color", hex.primary],
    ["material_color_primary", hex.primary],
    ["notification_dot_color", hex.primary],
    ["popup_color_background", hex.popover],
    ["popup_color_primary_dark", hex.card],
    ["popup_color_primary_light", hex.card],
    ["popup_color_secondary_dark", hex.secondary],
    ["popup_color_secondary_light", hex.secondary],
    ["popup_color_tertiary_dark", hex.accent],
    ["popup_color_tertiary_light", hex.muted],
    ["surface", hex.background],
    ["widget_picker_surface", hex.secondary],
    ["workspace_text_color", hex.foreground],
  ];
}

function buildSettingsColorEntries(hex: ThemeHexPalette): readonly (readonly [string, string])[] {
  return [
    ["alpha_color_accent", hex.accent],
    ["alpha_color_background", hex.background],
    ["alpha_color_border", hex.border],
    ["alpha_color_card", hex.card],
    ["alpha_color_foreground", hex.foreground],
    ["alpha_color_muted_foreground", hex.mutedForeground],
    ["alpha_color_primary", hex.primary],
    ["alpha_color_primary_foreground", hex.primaryForeground],
    ["settingslib_accent_primary_variant", hex.primary],
    ["settingslib_background_surface", hex.background],
    ["settingslib_surface_dark", hex.card],
    ["settingslib_surface_light", hex.card],
    ["settingslib_text_color_primary_device_default", hex.foreground],
    ["settingslib_text_color_secondary_device_default", hex.mutedForeground],
    ["switchbar_background_color", hex.secondary],
  ];
}

function colorEntriesFor(pack: ThemePack, target: ThemeRroTarget, hex: ThemeHexPalette): readonly (readonly [string, string])[] {
  if (target === "framework") return buildFrameworkColorEntries(pack, hex);
  if (target === "systemui") return buildSystemUiColorEntries(hex);
  if (target === "launcher3") return buildLauncher3ColorEntries(hex);
  return buildSettingsColorEntries(hex);
}

function formatCssNumber(value: number, maxDecimals: number): string {
  const factor = 10 ** maxDecimals;
  const rounded = Math.round(value * factor) / factor;
  return String(Object.is(rounded, -0) ? 0 : rounded);
}

function formatCssOklch(input: string): string {
  const match = /^oklch\(\s*([0-9]*\.?[0-9]+)\s+([0-9]*\.?[0-9]+)\s+([0-9]*\.?[0-9]+)\s*\)$/.exec(input.trim());
  if (!match) {
    throw new Error(`Invalid oklch color for CSS output: "${input}"`);
  }
  const lightnessPct = formatCssNumber(Number(match[1]) * 100, 4);
  const chroma = formatCssNumber(Number(match[2]), 4);
  const hue = formatCssNumber(Number(match[3]), 4);
  return `oklch(${lightnessPct}% ${chroma} ${hue}deg)`;
}

/** Generate CSS `[data-alpha-theme="<id>"]` custom property blocks for all curated theme packs. */
export function renderThemePacksCss(packs: readonly ThemePack[] = THEME_PACKS): string {
  const blocks = packs.map((pack) => {
    const declarations = (Object.keys(THEME_CSS_VAR_KEYS) as (keyof ThemePalette)[]).map(
      (key) => `  ${THEME_CSS_VAR_KEYS[key]}: ${formatCssOklch(pack.palette[key])};`,
    );
    return [
      `[data-alpha-theme="${pack.id}"],`,
      `:root[data-alpha-theme="${pack.id}"],`,
      `:root:not(.light)[data-alpha-theme="${pack.id}"] {`,
      `  color-scheme: ${pack.scheme};`,
      "",
      ...declarations,
      "}",
    ].join("\n");
  });
  return [
    "/* Generated from packages/design-system/themes/catalog.ts */",
    "",
    ...blocks.flatMap((block, index) => (index === 0 ? [block] : ["", block])),
    "",
  ].join("\n");
}

/** Generate all deterministic AOSP RRO files (`Android.bp`, `themes.mk`, manifests, `colors.xml`, and manifest JSON). */
export function generateAospThemeRroFiles(packs: readonly ThemePack[] = THEME_PACKS): readonly GeneratedThemeRroFile[] {
  const files: GeneratedThemeRroFile[] = [];
  const bpBlocks: string[] = [
    "package {",
    '    default_applicable_licenses: ["Android-Apache-2.0"],',
    "}",
  ];
  const moduleNames: string[] = [];
  const manifestEntries: ThemePackManifestEntry[] = [];

  for (const pack of packs) {
    const hex = resolveThemeHexPalette(pack);
    const contrastChecks = evaluateThemeContrast(pack);
    manifestEntries.push({
      id: pack.id,
      name: pack.name,
      scheme: pack.scheme,
      isDefault: pack.isDefault,
      overlays: pack.overlays,
      seedHex: hex.primary,
      hexPalette: hex,
      minContrastPass: contrastChecks.every((check) => check.pass),
    });

    for (const target of THEME_RRO_TARGETS) {
      const moduleName = `${pack.modulePrefix}${TARGET_MODULE_SUFFIX[target]}`;
      const baseDir = `packs/${pack.id}/${target}`;
      const manifestPath = `${baseDir}/AndroidManifest.xml`;
      const resDir = `${baseDir}/res`;
      const colorsXml = renderColorsXml(colorEntriesFor(pack, target, hex), pack.id, target);

      moduleNames.push(moduleName);
      bpBlocks.push(
        [
          "",
          "runtime_resource_overlay {",
          `    name: "${moduleName}",`,
          `    manifest: "${manifestPath}",`,
          `    resource_dirs: ["${resDir}"],`,
          "    product_specific: true,",
          '    certificate: "platform",',
          '    sdk_version: "current",',
          "}",
        ].join("\n"),
      );

      files.push({
        relativePath: manifestPath,
        content: renderOverlayManifest(
          pack.overlays[target],
          THEME_RRO_TARGET_PACKAGES[target],
          THEME_OVERLAY_CATEGORIES[target],
        ),
      });
      files.push({
        relativePath: `${resDir}/values/colors.xml`,
        content: colorsXml,
      });
      if (target === "launcher3") {
        files.push({
          relativePath: `${resDir}/values-night/colors.xml`,
          content: colorsXml,
        });
      }
    }
  }

  files.push({
    relativePath: "Android.bp",
    content: `${bpBlocks.join("\n")}\n`,
  });

  files.push({
    relativePath: "themes.mk",
    content: [
      "# Generated from packages/design-system/themes - curated Alpha full-OS RRO theme packs.",
      "PRODUCT_PACKAGES += \\",
      ...moduleNames.map((name, idx) => `    ${name}${idx === moduleNames.length - 1 ? "" : " \\"}`),
      "",
    ].join("\n"),
  });

  files.push({
    relativePath: "theme-packs.manifest.json",
    content: `${JSON.stringify({
      schemaVersion: 1,
      priority: THEME_RRO_PRIORITY,
      categories: THEME_OVERLAY_CATEGORIES,
      targets: THEME_RRO_TARGET_PACKAGES,
      packs: manifestEntries,
    }, null, 2)}\n`,
  });

  return [...files].sort((a, b) => a.relativePath.localeCompare(b.relativePath));
}

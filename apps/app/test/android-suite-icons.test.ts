import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { basename, dirname, join } from "node:path";
import { pathToFileURL } from "node:url";
import { describe, expect, it } from "vitest";
import { buildSuiteOutputs, loadSuiteRegistry } from "../android/suite/generate-suite.ts";

const ANDROID_DIR = join(import.meta.dirname, "../android");
const REGISTRY_PATH = join(ANDROID_DIR, "suite/apps.json");
const requireFromTest = createRequire(import.meta.url);

const FORBIDDEN_LEGACY_HEXES = [
  "#0A0A0E",
  "#1F2438",
  "#1B2336",
  "#0F1426",
  "#1A365D",
  "#0B57D0",
  "#1A73E8",
  "#E3A008",
  "#7AA2F7",
  "#7DCFFF",
  "#BB9AF7",
  "#C099FF",
  "#F7768E",
  "#E0AF68",
  "#9ECE6A",
  "#2AC3DE",
  "#73DACA",
  "#FF9E64",
  "#F4F7FF",
];

const ALLOWED_COOL_ACCENTS = new Set([
  "#8A93FF",
  "#22C55E",
  "#38BDF8",
  "#6366F1",
  "#A78BFA",
  "#2DD4BF",
  "#F59E0B",
  "#FB7185",
]);

interface LucideAppBinding {
  readonly id: string;
  readonly lucide: string;
  readonly accent: string;
  readonly nativeDir: string;
  readonly prefix: string;
  readonly inThinSuite: boolean;
}

const LUCIDE_APP_BINDINGS: readonly LucideAppBinding[] = [
  { id: "phone", lucide: "phone-call", accent: "#22C55E", nativeDir: "alpha-apps/phone", prefix: "ic_launcher", inThinSuite: true },
  { id: "messages", lucide: "message-square-text", accent: "#8A93FF", nativeDir: "alpha-apps/messages", prefix: "ic_launcher", inThinSuite: true },
  { id: "notes", lucide: "sticky-note", accent: "#F59E0B", nativeDir: "alpha-apps/notes", prefix: "ic_launcher", inThinSuite: true },
  { id: "camera", lucide: "camera", accent: "#F59E0B", nativeDir: "alpha-apps/camera", prefix: "ic_launcher", inThinSuite: true },
  { id: "photos", lucide: "image", accent: "#FB7185", nativeDir: "alpha-apps/photos", prefix: "ic_launcher", inThinSuite: true },
  { id: "files", lucide: "folder-closed", accent: "#8A93FF", nativeDir: "alpha-apps/files", prefix: "ic_launcher", inThinSuite: true },
  { id: "reminders", lucide: "list-checks", accent: "#F59E0B", nativeDir: "alpha-apps/reminders", prefix: "ic_launcher", inThinSuite: true },
  { id: "inbox", lucide: "mail", accent: "#8A93FF", nativeDir: "alpha-apps/inbox", prefix: "ic_launcher", inThinSuite: true },
  { id: "workflows", lucide: "workflow", accent: "#A78BFA", nativeDir: "alpha-apps/workflows", prefix: "ic_launcher", inThinSuite: true },
  { id: "contacts", lucide: "user-round", accent: "#38BDF8", nativeDir: "alpha-apps/contacts", prefix: "ic_launcher", inThinSuite: true },
  { id: "calendar", lucide: "calendar", accent: "#FB7185", nativeDir: "alpha-apps/calendar", prefix: "ic_launcher", inThinSuite: true },
  { id: "clock", lucide: "clock", accent: "#8A93FF", nativeDir: "alpha-apps/clock", prefix: "ic_launcher", inThinSuite: true },
  { id: "telegram", lucide: "send", accent: "#38BDF8", nativeDir: "alpha-apps/telegram", prefix: "ic_launcher", inThinSuite: true },
  { id: "slack", lucide: "hash", accent: "#A78BFA", nativeDir: "alpha-apps/slack", prefix: "ic_launcher", inThinSuite: true },
  { id: "signal", lucide: "message-circle-dashed-check", accent: "#6366F1", nativeDir: "alpha-apps/signal", prefix: "ic_launcher", inThinSuite: false },
  { id: "browser", lucide: "globe", accent: "#6366F1", nativeDir: "alpha-apps/browser", prefix: "ic_launcher", inThinSuite: true },
  { id: "maps", lucide: "map-pin", accent: "#22C55E", nativeDir: "alpha-apps/maps", prefix: "ic_launcher", inThinSuite: true },
  { id: "wallet", lucide: "wallet", accent: "#2DD4BF", nativeDir: "alpha-apps/wallet", prefix: "ic_launcher", inThinSuite: true },
  { id: "settings", lucide: "settings", accent: "#8A93FF", nativeDir: "alpha-os-settings", prefix: "ic_alpha_adaptive", inThinSuite: true },
];

type LucideNodeTuple = readonly [string, Readonly<Record<string, string | number>>];

function fmtCoord(value: number): string {
  return Number(value.toFixed(4)).toString();
}

function normalizeSvgArcFlags(d: string): string {
  const numRe = /^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?/;
  let index = 0;
  let result = "";

  const skipWs = () => {
    while (index < d.length && /[\s,]/.test(d[index] ?? "")) index += 1;
  };
  const readNum = () => {
    skipWs();
    const match = numRe.exec(d.slice(index));
    expect(match?.[0], `numeric token at ${index} in ${d}`).toBeDefined();
    const token = match?.[0] ?? "";
    index += token.length;
    return token;
  };
  const readFlag = () => {
    skipWs();
    const flag = d[index] ?? "";
    expect(["0", "1"]).toContain(flag);
    index += 1;
    return flag;
  };

  while (index < d.length) {
    skipWs();
    if (index >= d.length) break;
    const ch = d[index] ?? "";
    if (/[A-Za-z]/.test(ch)) {
      index += 1;
      if (ch === "a" || ch === "A") {
        let first = true;
        while (true) {
          skipWs();
          if (index >= d.length || /[A-Za-z]/.test(d[index] ?? "")) break;
          const rx = readNum();
          const ry = readNum();
          const rot = readNum();
          const la = readFlag();
          const sw = readFlag();
          const x = readNum();
          const y = readNum();
          result += `${first ? ch : " "}${rx} ${ry} ${rot} ${la} ${sw} ${x} ${y}`;
          first = false;
        }
      } else {
        result += ch;
        while (index < d.length && !/[A-Za-z]/.test(d[index] ?? "")) {
          result += d[index] ?? "";
          index += 1;
        }
      }
    } else {
      result += ch;
      index += 1;
    }
  }
  return result.trim();
}

function lucideNodeToPathData(tag: string, attrs: Readonly<Record<string, string | number>>): string {
  if (tag === "path") return normalizeSvgArcFlags(String(attrs.d ?? ""));
  if (tag === "circle") {
    const cx = Number(attrs.cx);
    const cy = Number(attrs.cy);
    const r = Number(attrs.r);
    return `M${fmtCoord(cx)},${fmtCoord(cy - r)} A${fmtCoord(r)},${fmtCoord(r)} 0 1,1 ${fmtCoord(cx)},${fmtCoord(cy + r)} A${fmtCoord(r)},${fmtCoord(r)} 0 1,1 ${fmtCoord(cx)},${fmtCoord(cy - r)} Z`;
  }
  if (tag === "rect") {
    const x = Number(attrs.x ?? 0);
    const y = Number(attrs.y ?? 0);
    const w = Number(attrs.width);
    const h = Number(attrs.height);
    const rx = Number(attrs.rx ?? attrs.ry ?? 0);
    const ry = Number(attrs.ry ?? attrs.rx ?? 0);
    if (rx === 0 && ry === 0) {
      return `M${fmtCoord(x)},${fmtCoord(y)} H${fmtCoord(x + w)} V${fmtCoord(y + h)} H${fmtCoord(x)} Z`;
    }
    return `M${fmtCoord(x + rx)},${fmtCoord(y)} H${fmtCoord(x + w - rx)} A${fmtCoord(rx)},${fmtCoord(ry)} 0 0 1 ${fmtCoord(x + w)},${fmtCoord(y + ry)} V${fmtCoord(y + h - ry)} A${fmtCoord(rx)},${fmtCoord(ry)} 0 0 1 ${fmtCoord(x + w - rx)},${fmtCoord(y + h)} H${fmtCoord(x + rx)} A${fmtCoord(rx)},${fmtCoord(ry)} 0 0 1 ${fmtCoord(x)},${fmtCoord(y + h - ry)} V${fmtCoord(y + ry)} A${fmtCoord(rx)},${fmtCoord(ry)} 0 0 1 ${fmtCoord(x + rx)},${fmtCoord(y)} Z`;
  }
  if (tag === "line") {
    return `M${fmtCoord(Number(attrs.x1))},${fmtCoord(Number(attrs.y1))} L${fmtCoord(Number(attrs.x2))},${fmtCoord(Number(attrs.y2))}`;
  }
  throw new Error(`Unsupported Lucide SVG element: ${tag}`);
}

async function loadOfficialLucidePaths(iconName: string): Promise<string[]> {
  const pkgDir = dirname(requireFromTest.resolve("lucide-react/package.json"));
  const iconUrl = pathToFileURL(join(pkgDir, "dist/esm/icons", `${iconName}.mjs`)).href;
  const mod = (await import(iconUrl)) as { readonly __iconData?: { readonly node?: readonly LucideNodeTuple[] } };
  const nodes = mod.__iconData?.node ?? [];
  expect(nodes.length, `lucide-react icon ${iconName} must have SVG nodes`).toBeGreaterThan(0);
  return nodes.map(([tag, attrs]) => lucideNodeToPathData(tag, attrs));
}

function extractXmlPathData(xml: string): string[] {
  return [...xml.matchAll(/android:pathData="([^"]+)"/g)].map((match) => match[1] ?? "");
}

function extractCanonicalStarburstPath(): string {
  const xml = readFileSync(join(ANDROID_DIR, "app/src/main/res/drawable-v26/app_icon_foreground.xml"), "utf8");
  const match = /android:pathData="(M0 9\.59625[^"]+)"/.exec(xml);
  expect(match?.[1], "canonical Alpha Compute starburst path").toBeDefined();
  return match?.[1] ?? "";
}

describe('Alpha suite cohesive adaptive icons (spec/app/image/index.md, "Story: Stage Alpha into an image")', () => {
  it("generates full-bleed 108dp Alpha Obsidian adaptive icons with dedicated monochrome layers and no inner square box for every thin app", () => {
    const registryRaw = readFileSync(REGISTRY_PATH, "utf8");
    const registry = loadSuiteRegistry(REGISTRY_PATH);
    const outputs = buildSuiteOutputs(registry, registryRaw);
    const byPath = new Map(outputs.map((entry) => [entry.relativePath, entry.content]));

    const thinApps = registry.apps.filter((app) => app.surface === "app");
    expect(thinApps.length).toBe(18);

    const thinAllowedAccents = new Set(["#8A93FF", "#22C55E", "#F59E0B"]);

    for (const app of thinApps) {
      for (const mipmap of ["ic_launcher.xml", "ic_launcher_round.xml"]) {
        const xml = byPath.get(`flavors/${app.id}/res/mipmap-anydpi-v26/${mipmap}`);
        expect(xml, `missing ${app.id} ${mipmap}`).toBeDefined();
        expect(xml).toContain("<adaptive-icon");
        expect(xml).toContain('android:drawable="@drawable/ic_launcher_background"');
        expect(xml).toContain('android:drawable="@drawable/ic_launcher_foreground"');
        expect(xml).toContain('android:drawable="@drawable/ic_launcher_monochrome"');
      }

      const bg = byPath.get(`flavors/${app.id}/res/drawable/ic_launcher_background.xml`) ?? "";
      expect(bg).toContain('android:width="108dp"');
      expect(bg).toContain('android:height="108dp"');
      expect(bg).toContain('android:viewportWidth="108"');
      expect(bg).toContain('android:viewportHeight="108"');
      expect(bg).toContain('android:pathData="M0,0 H108 V108 H0 Z"');
      expect(bg).toContain('android:type="radial"');
      expect(bg).toContain('android:startColor="#151519"');
      expect(bg).toContain('android:endColor="#09090B"');
      expect(bg).not.toContain("M24,24");
      expect(bg).not.toContain("strokeColor");
      for (const forbidden of FORBIDDEN_LEGACY_HEXES) {
        expect(bg, `${app.id} background must not contain ${forbidden}`).not.toContain(forbidden);
      }

      const fg = byPath.get(`flavors/${app.id}/res/drawable/ic_launcher_foreground.xml`) ?? "";
      expect(fg).toContain('android:width="108dp"');
      expect(fg).toContain('android:height="108dp"');
      expect(fg).toContain('android:translateX="30" android:translateY="30" android:scaleX="2.0" android:scaleY="2.0"');
      expect(fg).toContain('android:strokeColor="#FFFFFF"');
      expect(fg).not.toContain("M0,0");
      expect(fg).not.toContain("M24,24");
      for (const forbidden of FORBIDDEN_LEGACY_HEXES) {
        expect(fg, `${app.id} foreground must not contain ${forbidden}`).not.toContain(forbidden);
      }
      const accentMatches = [...fg.matchAll(/(?:fillColor|strokeColor)="(#[0-9A-Fa-f]{6})"/g)]
        .map((match) => match[1])
        .filter((color): color is string => color !== undefined && color !== "#FFFFFF");
      expect(accentMatches.length, `${app.id} foreground accent`).toBeGreaterThan(0);
      for (const accent of accentMatches) {
        expect(thinAllowedAccents.has(accent), `${app.id} unexpected accent ${accent}`).toBe(true);
      }

      const mono = byPath.get(`flavors/${app.id}/res/drawable/ic_launcher_monochrome.xml`) ?? "";
      expect(mono).toContain('android:width="108dp"');
      expect(mono).toContain('android:height="108dp"');
      expect(mono).toContain('android:translateX="30" android:translateY="30" android:scaleX="2.0" android:scaleY="2.0"');
      const monoColors = [...mono.matchAll(/(?:fillColor|strokeColor)="(#[0-9A-Fa-f]{6,8})"/g)].map((match) => match[1]);
      expect(monoColors.length).toBeGreaterThan(0);
      for (const color of monoColors) {
        expect(["#00000000", "#FFFFFFFF"]).toContain(color);
      }
    }
  });

  it("verifies all checked-in core and pure-native Android adaptive icons conform to Alpha Obsidian and monochrome specs", () => {
    const sharedBackground = "alpha-native/native-ui/src/main/res/drawable/ic_alpha_adaptive_background.xml";
    const sharedForeground = "alpha-native/native-ui/src/main/res/drawable/ic_alpha_adaptive_foreground.xml";
    const nativeTargets = [
      {
        name: "core",
        adaptive: "app/src/main/res/drawable-v26/app_icon.xml",
        layers: ["app/src/main/res/drawable-v26/app_icon_foreground.xml"],
        monochrome: undefined,
      },
      {
        name: "native_ui",
        adaptive: "alpha-native/native-ui/src/main/res/drawable/ic_alpha_adaptive_icon.xml",
        layers: [sharedBackground, sharedForeground],
        monochrome: sharedForeground,
      },
      {
        name: "os_overlay",
        adaptive: "alpha-native/alpha-overlay/src/main/res/mipmap-anydpi/ic_launcher.xml",
        layers: [sharedBackground, "alpha-native/alpha-overlay/src/main/res/drawable/ic_launcher_foreground.xml", sharedForeground],
        monochrome: sharedForeground,
      },
      {
        name: "native_assistant",
        adaptive: "alpha-native/alpha-apps/assistant/src/main/res/mipmap-anydpi/ic_launcher.xml",
        layers: ["alpha-native/alpha-apps/assistant/src/main/res/drawable/ic_launcher_background.xml", sharedForeground],
        monochrome: sharedForeground,
      },
      ...LUCIDE_APP_BINDINGS.map((binding) => ({
        name: binding.id === "settings" ? "os_settings" : `native_${binding.id}`,
        adaptive: binding.id === "settings"
          ? "alpha-native/alpha-os-settings/src/main/res/drawable/ic_alpha_adaptive_icon.xml"
          : `alpha-native/${binding.nativeDir}/src/main/res/mipmap-anydpi/ic_launcher.xml`,
        layers: [
          `alpha-native/${binding.nativeDir}/src/main/res/drawable/${binding.prefix}_background.xml`,
          `alpha-native/${binding.nativeDir}/src/main/res/drawable/${binding.prefix}_foreground.xml`,
          `alpha-native/${binding.nativeDir}/src/main/res/drawable/${binding.prefix}_monochrome.xml`,
        ],
        monochrome: `alpha-native/${binding.nativeDir}/src/main/res/drawable/${binding.prefix}_monochrome.xml`,
      })),
    ];

    for (const target of nativeTargets) {
      const adaptivePath = join(ANDROID_DIR, target.adaptive);
      const adaptiveXml = readFileSync(adaptivePath, "utf8");
      if (target.adaptive.endsWith("/mipmap-anydpi/ic_launcher.xml")) {
        const manifest = readFileSync(join(dirname(adaptivePath), "../../AndroidManifest.xml"), "utf8");
        expect(manifest, target.name).toContain('android:icon="@mipmap/ic_launcher"');
        expect(manifest, target.name).toContain('android:roundIcon="@mipmap/ic_launcher"');
      }
      expect(adaptiveXml, `${target.name} adaptive-icon`).toContain("<adaptive-icon");
      expect(adaptiveXml, `${target.name} background`).toContain("<background");
      expect(adaptiveXml, `${target.name} foreground`).toContain("<foreground");
      expect(adaptiveXml, `${target.name} monochrome`).toContain("<monochrome");
      for (const layerPath of target.layers) {
        const layerXml = readFileSync(join(ANDROID_DIR, layerPath), "utf8");
        expect(layerXml, `${target.name} ${layerPath}`).toContain('android:width="108dp"');
        expect(layerXml, `${target.name} ${layerPath}`).toContain('android:height="108dp"');
        expect(layerXml, `${target.name} ${layerPath}`).not.toContain("M24,24");
        for (const forbidden of FORBIDDEN_LEGACY_HEXES) {
          expect(layerXml, `${target.name} ${layerPath} must not contain ${forbidden}`).not.toContain(forbidden);
        }
      }
      if (target.monochrome) {
        const [background, foreground] = target.layers;
        for (const [role, layer] of Object.entries({ background, foreground, monochrome: target.monochrome })) {
          const resource = basename(layer ?? "", ".xml");
          expect(adaptiveXml, `${target.name} ${role}`).toContain(`<${role} android:drawable="@drawable/${resource}"`);
        }
        const monoXml = readFileSync(join(ANDROID_DIR, target.monochrome), "utf8");
        const monoColors = [...monoXml.matchAll(/(?:fillColor|strokeColor)="(#[0-9A-Fa-f]{6,8})"/g)].map((m) => m[1]);
        expect(monoColors.length, `${target.name} monochrome colors`).toBeGreaterThan(0);
        for (const color of monoColors) {
          expect(["#00000000", "#FFFFFFFF"]).toContain(color);
        }
      }
    }
  });

  it("matches official lucide-react icon paths verbatim across all 19 non-starburst pure-native apps with cool obsidian colorways", async () => {
    for (const binding of LUCIDE_APP_BINDINGS) {
      expect(ALLOWED_COOL_ACCENTS.has(binding.accent), `${binding.id} accent in cool palette`).toBe(true);
      const officialSorted = (await loadOfficialLucidePaths(binding.lucide)).toSorted();
      const bgPath = join(ANDROID_DIR, `alpha-native/${binding.nativeDir}/src/main/res/drawable/${binding.prefix}_background.xml`);
      const fgPath = join(ANDROID_DIR, `alpha-native/${binding.nativeDir}/src/main/res/drawable/${binding.prefix}_foreground.xml`);
      const monoPath = join(ANDROID_DIR, `alpha-native/${binding.nativeDir}/src/main/res/drawable/${binding.prefix}_monochrome.xml`);

      const bgXml = readFileSync(bgPath, "utf8");
      expect(bgXml, `${binding.id} obsidian radial start`).toContain('android:startColor="#151519"');
      expect(bgXml, `${binding.id} obsidian radial end`).toContain('android:endColor="#09090B"');
      expect(bgXml, `${binding.id} radial gradient`).toContain('android:type="radial"');

      const fgXml = readFileSync(fgPath, "utf8");
      expect(fgXml, `${binding.id} safe-zone transform`).toContain('android:translateX="30" android:translateY="30" android:scaleX="2.0" android:scaleY="2.0"');
      expect(fgXml, `${binding.id} primary stroke`).toContain('android:strokeColor="#FFFFFF"');
      expect(fgXml, `${binding.id} colorway accent`).toContain(`android:strokeColor="${binding.accent}"`);
      expect(extractXmlPathData(fgXml).toSorted(), `${binding.id} native foreground vs lucide ${binding.lucide}`).toEqual(officialSorted);

      const monoXml = readFileSync(monoPath, "utf8");
      expect(extractXmlPathData(monoXml).toSorted(), `${binding.id} native monochrome vs lucide ${binding.lucide}`).toEqual(officialSorted);
    }
  });

  it("uses the canonical Alpha Compute starburst emblem on splash, assistant, overlay, quick settings, and native settings marks", () => {
    const starburstPath = extractCanonicalStarburstPath();
    const shared = readFileSync(join(ANDROID_DIR, "alpha-native/native-ui/src/main/res/values/alpha_starburst.xml"), "utf8");
    expect(shared).toContain(`<string name="alpha_native_starburst_path" translatable="false">${starburstPath}</string>`);
    const starburstDrawables = [
      "alpha-native/alpha-apps/assistant/src/main/res/drawable/ic_alpha_starburst_mark.xml",
      "alpha-native/alpha-overlay/src/main/res/drawable/ic_launcher_foreground.xml",
      "alpha-native/native-ui/src/main/res/drawable/ic_alpha_splash_starburst.xml",
      "alpha-native/native-ui/src/main/res/drawable/ic_alpha_adaptive_foreground.xml",
      "alpha-native/native-ui/src/main/res/drawable/ic_alpha_settings.xml",
    ];

    for (const relPath of starburstDrawables) {
      const xml = readFileSync(join(ANDROID_DIR, relPath), "utf8");
      expect(extractXmlPathData(xml), relPath).toContain("@string/alpha_native_starburst_path");
      expect(xml, `${relPath} must use evenOdd fillType`).toContain('android:fillType="evenOdd"');
    }

    const overlay = readFileSync(join(ANDROID_DIR, "alpha-native/alpha-overlay/src/main/AndroidManifest.xml"), "utf8");
    expect(overlay).toMatch(/<service[^>]*android:name="\.AlphaQuickSettingsTileService"[^>]*android:icon="@drawable\/ic_alpha_settings"/);
    const launchMark = readFileSync(
      join(ANDROID_DIR, "alpha-app-runtime/src/main/res/drawable/alpha_launch_mark.xml"),
      "utf8",
    );
    expect(extractXmlPathData(launchMark)).toContain(starburstPath);
    expect(launchMark).toContain('android:fillType="evenOdd"');
    expect(launchMark).toContain('android:fillColor="@color/alpha_foreground"');
    expect(launchMark).not.toContain("#0000FF");

    const assistantBg = readFileSync(
      join(ANDROID_DIR, "alpha-native/alpha-apps/assistant/src/main/res/drawable/ic_launcher_background.xml"),
      "utf8",
    );
    expect(assistantBg).toContain('android:startColor="#0000FF"');
    expect(assistantBg).toContain('android:endColor="#0000C8"');
  });
});

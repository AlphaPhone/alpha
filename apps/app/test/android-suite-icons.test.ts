import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { buildSuiteOutputs, loadSuiteRegistry } from "../android/suite/generate-suite.ts";

const ANDROID_DIR = join(import.meta.dirname, "../android");
const REGISTRY_PATH = join(ANDROID_DIR, "suite/apps.json");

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

    const allowedAccents = new Set(["#8A93FF", "#22C55E", "#F59E0B"]);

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
        expect(allowedAccents.has(accent), `${app.id} unexpected accent ${accent}`).toBe(true);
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

  it("verifies all checked-in core and native Android adaptive icons conform to Alpha Obsidian and monochrome specs", () => {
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
        layers: [
          "alpha-native/native-ui/src/main/res/drawable/ic_alpha_adaptive_background.xml",
          "alpha-native/native-ui/src/main/res/drawable/ic_alpha_adaptive_foreground.xml",
        ],
        monochrome: "alpha-native/native-ui/src/main/res/drawable/ic_alpha_adaptive_foreground.xml",
      },
      {
        name: "os_settings",
        adaptive: "alpha-native/alpha-os-settings/src/main/res/drawable/ic_alpha_adaptive_icon.xml",
        layers: [
          "alpha-native/alpha-os-settings/src/main/res/drawable/ic_alpha_adaptive_background.xml",
          "alpha-native/alpha-os-settings/src/main/res/drawable/ic_alpha_adaptive_foreground.xml",
          "alpha-native/alpha-os-settings/src/main/res/drawable/ic_alpha_adaptive_monochrome.xml",
        ],
        monochrome: "alpha-native/alpha-os-settings/src/main/res/drawable/ic_alpha_adaptive_monochrome.xml",
      },
      {
        name: "os_overlay",
        adaptive: "alpha-native/alpha-overlay/src/main/res/mipmap-anydpi-v26/ic_launcher.xml",
        layers: [
          "alpha-native/alpha-overlay/src/main/res/drawable/ic_launcher_background.xml",
          "alpha-native/alpha-overlay/src/main/res/drawable/ic_launcher_foreground.xml",
          "alpha-native/alpha-overlay/src/main/res/drawable/ic_launcher_monochrome.xml",
        ],
        monochrome: "alpha-native/alpha-overlay/src/main/res/drawable/ic_launcher_monochrome.xml",
      },
      {
        name: "native_assistant",
        adaptive: "alpha-native/alpha-apps/assistant/src/main/res/mipmap-anydpi-v26/ic_launcher.xml",
        layers: [
          "alpha-native/alpha-apps/assistant/src/main/res/drawable/ic_launcher_background.xml",
          "alpha-native/alpha-apps/assistant/src/main/res/drawable/ic_launcher_foreground.xml",
          "alpha-native/alpha-apps/assistant/src/main/res/drawable/ic_launcher_monochrome.xml",
        ],
        monochrome: "alpha-native/alpha-apps/assistant/src/main/res/drawable/ic_launcher_monochrome.xml",
      },
      {
        name: "native_phone",
        adaptive: "alpha-native/alpha-apps/phone/src/main/res/mipmap-anydpi-v26/ic_launcher.xml",
        layers: [
          "alpha-native/alpha-apps/phone/src/main/res/drawable/ic_launcher_background.xml",
          "alpha-native/alpha-apps/phone/src/main/res/drawable/ic_launcher_foreground.xml",
          "alpha-native/alpha-apps/phone/src/main/res/drawable/ic_launcher_monochrome.xml",
        ],
        monochrome: "alpha-native/alpha-apps/phone/src/main/res/drawable/ic_launcher_monochrome.xml",
      },
      {
        name: "native_messages",
        adaptive: "alpha-native/alpha-apps/messages/src/main/res/mipmap-anydpi-v26/ic_launcher.xml",
        layers: [
          "alpha-native/alpha-apps/messages/src/main/res/drawable/ic_launcher_background.xml",
          "alpha-native/alpha-apps/messages/src/main/res/drawable/ic_launcher_foreground.xml",
          "alpha-native/alpha-apps/messages/src/main/res/drawable/ic_launcher_monochrome.xml",
        ],
        monochrome: "alpha-native/alpha-apps/messages/src/main/res/drawable/ic_launcher_monochrome.xml",
      },
      {
        name: "native_notes",
        adaptive: "alpha-native/alpha-apps/notes/src/main/res/mipmap-anydpi-v26/ic_launcher.xml",
        layers: [
          "alpha-native/alpha-apps/notes/src/main/res/drawable/ic_launcher_background.xml",
          "alpha-native/alpha-apps/notes/src/main/res/drawable/ic_launcher_foreground.xml",
          "alpha-native/alpha-apps/notes/src/main/res/drawable/ic_launcher_monochrome.xml",
        ],
        monochrome: "alpha-native/alpha-apps/notes/src/main/res/drawable/ic_launcher_monochrome.xml",
      },
    ];

    for (const target of nativeTargets) {
      const adaptiveXml = readFileSync(join(ANDROID_DIR, target.adaptive), "utf8");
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
        const monoXml = readFileSync(join(ANDROID_DIR, target.monochrome), "utf8");
        const monoColors = [...monoXml.matchAll(/(?:fillColor|strokeColor)="(#[0-9A-Fa-f]{6,8})"/g)].map((m) => m[1]);
        expect(monoColors.length, `${target.name} monochrome colors`).toBeGreaterThan(0);
        for (const color of monoColors) {
          expect(["#00000000", "#FFFFFFFF"]).toContain(color);
        }
      }
    }
  });

  it("uses the canonical Alpha Compute starburst emblem on splash, assistant, overlay, quick settings, and native settings marks", () => {
    const starburstPath = extractCanonicalStarburstPath();
    const starburstDrawables = [
      "alpha-app-runtime/src/main/res/drawable/alpha_launch_mark.xml",
      "alpha-native/alpha-apps/assistant/src/main/res/drawable/ic_launcher_foreground.xml",
      "alpha-native/alpha-apps/assistant/src/main/res/drawable/ic_launcher_monochrome.xml",
      "alpha-native/alpha-overlay/src/main/res/drawable/ic_launcher_foreground.xml",
      "alpha-native/alpha-overlay/src/main/res/drawable/ic_launcher_monochrome.xml",
      "alpha-native/alpha-overlay/src/main/res/drawable/ic_qs_ask_alpha.xml",
      "alpha-native/native-ui/src/main/res/drawable/ic_alpha_adaptive_foreground.xml",
      "alpha-native/native-ui/src/main/res/drawable/ic_alpha_settings.xml",
    ];

    for (const relPath of starburstDrawables) {
      const xml = readFileSync(join(ANDROID_DIR, relPath), "utf8");
      expect(xml, `${relPath} must use canonical starburst`).toContain(starburstPath);
      expect(xml, `${relPath} must use evenOdd fillType`).toContain('android:fillType="evenOdd"');
    }

    const launchMark = readFileSync(
      join(ANDROID_DIR, "alpha-app-runtime/src/main/res/drawable/alpha_launch_mark.xml"),
      "utf8",
    );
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

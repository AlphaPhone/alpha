// spec/app/image/index.md, "Story: Stage Alpha into an image"
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { production, signInCallbackPath, updateManifestUrl } from "../capacitor.config.ts";
import { environment, hostProfile, telegramRegistrationProblem, telegramRegistrationWarning } from "../scripts/android.ts";

const appDir = join(import.meta.dirname, "..");

/** Placeholder names referenced in Android manifests other than Gradle's built-in applicationId. */
function manifestPlaceholderRefs(file: string): string[] {
  const xml = readFileSync(join(appDir, file), "utf8");
  return [...new Set([...xml.matchAll(/\$\{([A-Za-z_][A-Za-z0-9_]*)\}/g)].map((m) => m[1] ?? ""))]
    .filter((name) => name !== "" && name !== "applicationId")
    .toSorted();
}

describe("Android host profile manifest placeholders and flavors (spec/app/image/index.md, \"Story: Stage Alpha into an image\")", () => {
  it("supplies every manifest placeholder required by main, launcher, and core Android manifests, deduplicates BuildConfig fields, and configures headless core flavor", () => {
    const profile = hostProfile();
    const placeholders = profile.manifestPlaceholders as Record<string, string>;
    const required = [
      ...manifestPlaceholderRefs("android/app/manifests/main/AndroidManifest.xml"),
      ...manifestPlaceholderRefs("android/app/manifests/launcher/AndroidManifest.xml"),
      ...manifestPlaceholderRefs("android/app/manifests/core/AndroidManifest.xml"),
    ];
    for (const name of required) {
      expect(typeof placeholders[name], `missing manifest placeholder ${name}`).toBe("string");
      expect(placeholders[name]?.length ?? 0, `empty manifest placeholder ${name}`).toBeGreaterThan(0);
    }

    const expectedManifestDigest = `sha256:${createHash("sha256").update(updateManifestUrl).digest("hex")}`;
    expect(placeholders).toMatchObject({
      appOrientation: "unspecified",
      appLinkHost: production.appLinkHost,
      signInCallbackPath,
      alphaUpdateChannel: "public",
      alphaUpdateManifestSha256: expectedManifestDigest,
    });

    const fields = profile.buildConfigFields as readonly { readonly name: string; readonly type: string; readonly value: unknown }[];
    const updateUrlFields = fields.filter((field) => field.name === "ALPHA_UPDATE_MANIFEST_URL");
    expect(updateManifestUrl).toBe("https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-update-stable.json");
    expect(updateUrlFields).toEqual([{ name: "ALPHA_UPDATE_MANIFEST_URL", type: "String", value: updateManifestUrl }]);
    expect(fields.filter((field) => field.name === "CLOUD_API_ORIGIN")).toEqual([{ name: "CLOUD_API_ORIGIN", type: "String", value: production.cloud }]);
    expect(fields.filter((field) => field.name === "CLOUD_APP_LINK_HOST")).toEqual([{ name: "CLOUD_APP_LINK_HOST", type: "String", value: production.appLinkHost }]);

    const flavors = (profile as Record<string, unknown>).flavors as readonly {
      readonly name: string;
      readonly buildConfigFields?: readonly { readonly name: string; readonly type: string; readonly value: unknown }[];
    }[];
    const launcherFlavor = flavors.find((flavor) => flavor.name === "launcher");
    const coreFlavor = flavors.find((flavor) => flavor.name === "core");
    expect(launcherFlavor?.buildConfigFields).toContainEqual({ name: "ALPHA_CORE_HEADLESS", type: "boolean", value: false });
    expect(coreFlavor?.buildConfigFields).toContainEqual({ name: "ALPHA_CORE_HEADLESS", type: "boolean", value: true });

    const mainManifest = readFileSync(join(appDir, "android/app/manifests/main/AndroidManifest.xml"), "utf8");
    const mainAppSection = mainManifest.slice(mainManifest.indexOf("<application"));
    const launcherManifest = readFileSync(join(appDir, "android/app/manifests/launcher/AndroidManifest.xml"), "utf8");
    const coreManifest = readFileSync(join(appDir, "android/app/manifests/core/AndroidManifest.xml"), "utf8");
    expect(mainAppSection).not.toContain("android.intent.category.LAUNCHER");
    expect(launcherManifest).toContain("android.intent.category.LAUNCHER");
    expect(launcherManifest).toContain("android.intent.category.HOME");
    expect(coreManifest).not.toContain("android.intent.category.LAUNCHER");
    expect(coreManifest).not.toContain("android.intent.category.HOME");
    expect(coreManifest).toContain("android.permission.FOREGROUND_SERVICE_SPECIAL_USE");
    expect(coreManifest).toContain(".overlay.AlphaFloatingOverlayService");
    // spec/app/image/index.md, "On an image the launcher holds exactly three privileged permissions: its phone's own identifiers, the install of its own updates and the secure settings it switches on for itself": both flavors ask for the secure settings and switch accessibility on from their boot receiver; drawing over apps comes with the assistant role.
    for (const shared of ["android.permission.SYSTEM_ALERT_WINDOW", "android.permission.WRITE_SECURE_SETTINGS", "android.permission.USE_EXACT_ALARM", ".overlay.AlphaBootReceiver"]) {
      expect([mainManifest.includes(shared), coreManifest.includes(shared), launcherManifest.includes(shared)]).toEqual([true, false, false]);
    }
    expect(mainManifest).toContain('<uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" android:maxSdkVersion="32" />');
    for (const nativePkg of [
      "ai.alphacompute.native.assistant",
      "ai.alphacompute.native.phone",
      "ai.alphacompute.native.messages",
      "ai.alphacompute.native.notes",
      "ai.alphacompute.os.overlay",
      "ai.alphacompute.os.settings",
    ]) {
      expect(mainManifest, `core manifest missing <queries> for ${nativePkg}`).toContain(`<package android:name="${nativePkg}" />`);
    }
    for (const manifestRel of [
      "android/alpha-native/alpha-os-settings/src/main/AndroidManifest.xml",
      "android/alpha-native/alpha-overlay/src/main/AndroidManifest.xml",
      "android/alpha-native/alpha-apps/assistant/src/main/AndroidManifest.xml",
      "android/alpha-native/alpha-apps/phone/src/main/AndroidManifest.xml",
      "android/alpha-native/alpha-apps/messages/src/main/AndroidManifest.xml",
      "android/alpha-native/alpha-apps/notes/src/main/AndroidManifest.xml",
    ]) {
      const xml = readFileSync(join(appDir, manifestRel), "utf8");
      expect(xml, `${manifestRel} missing AGENT_IPC permission`).toContain('<uses-permission android:name="ai.alphacompute.permission.AGENT_IPC" />');
    }
    const overlayManifest = readFileSync(join(appDir, "android/alpha-native/alpha-overlay/src/main/AndroidManifest.xml"), "utf8");
    expect(overlayManifest).toMatch(/<activity-alias[^>]*android:name="\.AlphaAssistEntryAlias"[^>]*android:enabled="false"/s);
    const nativeSettingsManifest = readFileSync(join(appDir, "android/alpha-native/alpha-os-settings/src/main/AndroidManifest.xml"), "utf8");
    expect(nativeSettingsManifest).toMatch(/<activity-alias[^>]*android:name="\.AlphaSharedSettingsAlias"[^>]*android:enabled="false"/s);

    const cleanEnv = environment({
      ELIZA_DEV_ALLOW_TEST_MOCKS: "1",
      ALPHA_FAKES: "phone",
      ALPHA_PHONE: "1",
      SPEC_TESTS: "1",
      VITE_ALPHA_SURFACE: "overlay",
      VITE_ALPHA_VIEW: "Slack",
    });
    expect([
      cleanEnv.ELIZA_DEV_ALLOW_TEST_MOCKS,
      cleanEnv.ALPHA_FAKES,
      cleanEnv.ALPHA_PHONE,
      cleanEnv.SPEC_TESTS,
      cleanEnv.VITE_ALPHA_SURFACE,
      cleanEnv.VITE_ALPHA_VIEW,
    ]).toEqual([undefined, undefined, undefined, undefined, undefined, undefined]);
  });

  it("rejects half-configured or malformed Telegram registration variables and warns loudly when both are unset", () => {
    const validHash = "0123456789abcdef0123456789abcdef";
    expect(telegramRegistrationProblem({ TELEGRAM_API_ID: "123456", TELEGRAM_API_HASH: validHash })).toBeUndefined();
    expect(telegramRegistrationWarning({ TELEGRAM_API_ID: "123456", TELEGRAM_API_HASH: validHash })).toBeUndefined();

    const idOnly = telegramRegistrationProblem({ TELEGRAM_API_ID: "123456" });
    expect(idOnly?.input).toBe("Telegram registration");
    expect(idOnly?.problem).toContain("TELEGRAM_API_HASH");

    const hashOnly = telegramRegistrationProblem({ TELEGRAM_API_HASH: validHash });
    expect(hashOnly?.input).toBe("Telegram registration");
    expect(hashOnly?.problem).toContain("TELEGRAM_API_ID");

    expect(telegramRegistrationProblem({ TELEGRAM_API_ID: "0", TELEGRAM_API_HASH: validHash })?.input).toBe("Telegram registration");
    expect(telegramRegistrationProblem({ TELEGRAM_API_ID: "123456", TELEGRAM_API_HASH: "not-a-32-hex-hash" })?.input).toBe("Telegram registration");

    expect(telegramRegistrationProblem({})).toBeUndefined();
    const warning = telegramRegistrationWarning({});
    expect(warning).toContain("TELEGRAM_API_ID");
    expect(warning).toContain("TELEGRAM_API_HASH");
    expect(warning).toContain("Telegram sign-in disabled");
  });
});

// spec/app/image/index.md, "Story: Stage Alpha into an image"
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { delimiter, join } from "node:path";
import { describe, expect, it } from "vitest";
import { buildSuiteOutputs, loadSuiteRegistry } from "../android/suite/generate-suite.ts";
import { coreUpdateManifestUrl, production, signInCallbackPath, updateManifestUrl } from "../capacitor.config.ts";
import { buildReleaseOnlyConsumer, carriesTelegramRegistration, environment, hostProfile, parseBuildOptions, releaseOnlyGradleArgs, requiredClasses, retirePreviousRuntimes, runtimeArchiveFetch, telegramRegistrationProblem, telegramRegistrationWarning } from "../scripts/android.ts";

const appDir = join(import.meta.dirname, "..");

/** Placeholder names referenced in Android manifests other than Gradle's built-in applicationId. */
function manifestPlaceholderRefs(file: string): string[] {
  const xml = readFileSync(join(appDir, file), "utf8");
  return [...new Set([...xml.matchAll(/\$\{([A-Za-z_][A-Za-z0-9_]*)\}/g)].map((m) => m[1] ?? ""))]
    .filter((name) => name !== "" && name !== "applicationId")
    .toSorted();
}

describe("Android host profile manifest placeholders and flavors (spec/app/image/index.md, \"Story: Stage Alpha into an image\")", () => {
  it("uses the SDK's pinned CMake and Ninja for native speech without relying on a shell profile", () => {
    const sdk = join(tmpdir(), "SDK with spaces");
    const bin = join(sdk, "cmake", "3.22.1", "bin");
    const inherited = ["node-bin", "system-bin"].join(delimiter);
    const base = { ANDROID_SDK_ROOT: sdk, PATH: inherited };
    const build = environment(base);
    expect(build.PATH?.split(delimiter)).toEqual([bin, "node-bin", "system-bin"]);
    expect(environment(build).PATH).toBe(build.PATH);
    expect(environment({ ...base, PATH: "" }).PATH).toBe(bin);
    expect(base.PATH).toBe(inherited);
  });

  it("keeps the last usable Android runtime until its replacement is complete", () => {
    const dir = mkdtempSync(join(tmpdir(), "alpha-runtime-"));
    try {
      const prior = "0123456789abcdef";
      const current = "0123456789abcde0";
      const active = join(dir, current);
      const assets = join(active, "android/app/src/main/assets/agent");
      mkdirSync(assets, { recursive: true });
      mkdirSync(join(dir, prior));
      mkdirSync(join(dir, "keep"));
      retirePreviousRuntimes(dir, active);
      expect(readdirSync(dir).sort()).toEqual([current, prior, "keep"]);
      writeFileSync(join(assets, "inventory.json"), "{}");
      retirePreviousRuntimes(dir, active);
      expect(readdirSync(dir).sort()).toEqual([current, "keep"]);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });

  it("reuses only the pinned runtime archive and replaces corrupt bytes on a successful retry", async () => {
    const dir = mkdtempSync(join(tmpdir(), "alpha-runtime-"));
    const url = new URL("https://downloads.example.test/arm64.zip");
    const archiveSha256 = createHash("sha256").update("locked").digest("hex");
    const pins = [{ url: url.href, archiveSha256 }];
    const requests: Parameters<typeof fetch>[] = [];
    let reply = "locked";
    let status = 200;
    const download: typeof fetch = (...args) => {
      requests.push(args);
      return Promise.resolve(new Response(reply, { status }));
    };
    const fetchArchive = runtimeArchiveFetch(pins, dir, download);
    const get = async () => (await fetchArchive(url, { method: "GET" })).text();
    try {
      status = 503;
      expect((await fetchArchive(url, { method: "GET" })).status).toBe(503);
      expect(readdirSync(dir)).toEqual([]);
      status = 200;
      reply = "wrong";
      expect(await get()).toBe("wrong");
      expect(readdirSync(dir)).toEqual([]);
      reply = "locked";
      expect(await get()).toBe("locked");
      expect(readdirSync(dir)).toEqual([archiveSha256]);
      expect(await get()).toBe("locked");
      expect(requests).toEqual(Array(3).fill([url, { method: "GET" }]));
      const signal = AbortSignal.abort();
      await expect(fetchArchive(url, { method: "GET", signal })).rejects.toThrow();
      writeFileSync(join(dir, archiveSha256), "damaged");
      expect(await get()).toBe("locked");
      expect(readFileSync(join(dir, archiveSha256), "utf8")).toBe("locked");
      expect(requests).toHaveLength(4);
      reply = "new";
      expect(await (await fetchArchive(url, { method: "POST" })).text()).toBe("new");
      expect(await (await fetchArchive(new URL("other", url), { method: "GET" })).text()).toBe("new");
      const next = [{ url: url.href, archiveSha256: createHash("sha256").update("new").digest("hex") }];
      expect(await (await runtimeArchiveFetch(next, dir, download)(url, { method: "GET" })).text()).toBe("new");
      expect(requests).toHaveLength(7);
      expect(await get()).toBe("locked");
      expect(requests).toHaveLength(7);
      expect(await (await fetchArchive(url.href, { method: "GET" })).text()).toBe("locked");
      const request = new Request(url, { headers: { Range: "bytes=1-2" } });
      expect(await (await fetchArchive(request, { method: "GET" })).text()).toBe("new");
      expect(requests).toHaveLength(8);
      expect(requests.at(-1)?.[0]).toBe(request);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });

  it("pins Core to a separate public URL in both BuildConfig and Android metadata", () => {
    expect(coreUpdateManifestUrl).toBe("https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute-core/alpha-update-stable.json");
    const core = hostProfile("core");
    expect(core.buildConfigFields.filter(field => (field as { name?: string }).name === "ALPHA_UPDATE_MANIFEST_URL")).toEqual([
      { name: "ALPHA_UPDATE_MANIFEST_URL", type: "String", value: coreUpdateManifestUrl },
    ]);
    expect(core.manifestPlaceholders.alphaUpdateManifestSha256).toBe(`sha256:${createHash("sha256").update(coreUpdateManifestUrl).digest("hex")}`);
    expect(hostProfile("launcher")).toEqual(hostProfile());
    expect(() => hostProfile("other")).toThrow("Unsupported Android flavor");
  });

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

    const bootReceiver = mainManifest.match(/<receiver\b[^>]*android:name="\.overlay\.AlphaBootReceiver"[^>]*>[\s\S]*?<\/receiver>/)?.[0];
    expect(bootReceiver).toContain('android:exported="false"');
    expect(bootReceiver).not.toContain('android:directBootAware="true"');
    expect(bootReceiver).not.toContain("android.intent.action.LOCKED_BOOT_COMPLETED");
    for (const action of ["BOOT_COMPLETED", "USER_UNLOCKED", "MY_PACKAGE_REPLACED"]) {
      expect(bootReceiver).toContain('android:name="android.intent.action.' + action + '"');
    }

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

  it('Packages the read-only call-state reader with the standalone keypad (spec/app/phone/index.md, "Story: Type a number")', () => {
    const registryPath = join(appDir, "android/suite/apps.json");
    const outputs = buildSuiteOutputs(loadSuiteRegistry(registryPath), readFileSync(registryPath, "utf8"));
    const registration = "activity.registerSuitePlugin(ai.alphacompute.alphaphone.AlphaCallStatePlugin.class)";
    const registered = outputs.filter(({ relativePath, content }) =>
      relativePath.endsWith("/FlavorPlugins.java") && content.includes(registration));
    expect(registered.map(({ relativePath }) => relativePath.split("/")[1])).toEqual(["phone"]);
  });

  it('Offers a suite app only for the intents it carries out, and gives a handed number to the dial pad (spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials")', () => {
    const registryPath = join(appDir, "android/suite/apps.json");
    const outputs = buildSuiteOutputs(loadSuiteRegistry(registryPath), readFileSync(registryPath, "utf8"));
    const offered = outputs.flatMap(({ relativePath, content }) => relativePath.endsWith("/AndroidManifest.xml")
      ? [...content.matchAll(/<activity\s+android:name="[\w.]+\.(\w+)"[^>]*>([\s\S]*?)<\/activity>/g)].flatMap(([, activity, body = ""]) =>
        [...body.matchAll(/<intent-filter>([\s\S]*?)<\/intent-filter>/g)].map(([, filter = ""]) =>
          [relativePath.split("/")[1], activity, /action android:name="([^"]+)"/.exec(filter)?.[1], /android:scheme="([^"]+)"/.exec(filter)?.[1]].filter(Boolean).join(" ")))
      : []).filter((row) => !/ android\.intent\.action\.MAIN$| ai\.alphacompute\.action\.AGENT_OPEN alpha$/.test(row));
    expect(offered).toEqual([
      "phone SuiteAppActivity android.intent.action.DIAL",
      "phone SuiteDialPadActivity android.intent.action.DIAL tel",
      ...["sms", "smsto", "mms", "mmsto"].map((scheme) => `messages SuiteAppActivity android.intent.action.SENDTO ${scheme}`),
      "browser SuiteAppActivity android.intent.action.VIEW http",
      "browser SuiteAppActivity android.intent.action.VIEW https",
      "browser SuiteAppActivity android.intent.action.WEB_SEARCH",
      "slack AlphaSlackCallbackActivity android.intent.action.VIEW alphaphone",
      "clock SuiteAppActivity android.intent.action.SHOW_ALARMS",
      "camera SuiteAppActivity android.media.action.STILL_IMAGE_CAMERA",
      "camera SuiteAppActivity android.media.action.STILL_IMAGE_CAMERA_SECURE",
      "notes SuiteAppActivity android.intent.action.CREATE_NOTE",
      "settings SuiteAppActivity ai.alphacompute.action.SETTINGS",
    ]);
  });

  it("rejects half-configured or malformed Telegram registration variables, refuses a phone build without them, and warns loudly when both are unset", () => {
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
    expect(telegramRegistrationProblem({}, true)?.problem).toContain("Telegram sign-in disabled");
    expect(telegramRegistrationProblem({ TELEGRAM_API_ID: "123456", TELEGRAM_API_HASH: validHash }, true)).toBeUndefined();
    const held = (id: string, hash: string) => `const held = [[\n\t"TELEGRAM_API_ID",\n\t"${id}",\n\tfalse\n], [\n\t"TELEGRAM_API_HASH",\n\t"${hash}",\n\ttrue\n]];`;
    expect([held("33397299", validHash), held("", validHash), 'const id = setting(runtime, "TELEGRAM_API_ID");'].map(carriesTelegramRegistration)).toEqual([true, false, false]);
    const warning = telegramRegistrationWarning({});
    expect(warning).toContain("TELEGRAM_API_ID");
    expect(warning).toContain("TELEGRAM_API_HASH");
    expect(warning).toContain("Telegram sign-in disabled");
  });

  it("verifies flavor-specific DEX classes for launcher and headless core APKs", () => {
    const launcherClasses = requiredClasses("launcher");
    const coreClasses = requiredClasses("core");
    expect(launcherClasses).toContain("Lai/alphacompute/alphaphone/AlphaSlackReturnActivity;");
    expect(launcherClasses).not.toContain("Lai/alphacompute/alphaphone/AlphaHeadlessNoticeActivity;");
    expect(coreClasses).toContain("Lai/alphacompute/alphaphone/AlphaHeadlessNoticeActivity;");
    expect(coreClasses).not.toContain("Lai/alphacompute/alphaphone/AlphaSlackReturnActivity;");
    expect(coreClasses).toContain("Lai/alphacompute/alphaphone/AlphaAgentService;");
  });

  it("supports --release-only build mode targeting arm64-v8a release APK without debug, androidTest, or lintVital while preserving staging and verification", () => {
    expect(parseBuildOptions([])).toEqual({ release: false, releaseOnly: false, mode: "integrated", withoutTelegram: false });
    expect(parseBuildOptions(["--release"])).toEqual({ release: true, releaseOnly: false, mode: "integrated", withoutTelegram: false });
    expect(parseBuildOptions(["--release", "--release-only"])).toEqual({ release: true, releaseOnly: true, mode: "integrated", withoutTelegram: false });
    expect(parseBuildOptions(["--release-only"])).toEqual({ release: true, releaseOnly: true, mode: "integrated", withoutTelegram: false });
    expect(parseBuildOptions(["--release-only", "--flavor", "core", "--without-telegram", "--view-tasks"])).toEqual({
      release: true, releaseOnly: true, flavor: "core", mode: "tasks", withoutTelegram: true,
    });
    expect(() => parseBuildOptions(["--unknown-flag"])).toThrow("Usage:");

    expect(releaseOnlyGradleArgs("launcher")).toEqual([
      "--no-daemon",
      "-PelizaSpeechBridgeCapacitor=true",
      "-PelizaParadeeAbis=arm64-v8a",
      ":app:assembleLauncherRelease",
      "-x",
      ":app:lintVitalLauncherRelease",
    ]);
    expect(releaseOnlyGradleArgs("core")).toEqual([
      "--no-daemon",
      "-PelizaSpeechBridgeCapacitor=true",
      "-PelizaParadeeAbis=arm64-v8a",
      ":app:assembleCoreRelease",
      "-x",
      ":app:lintVitalCoreRelease",
    ]);
    expect(() => releaseOnlyGradleArgs("other")).toThrow("Unsupported Android flavor");

    const dir = mkdtempSync(join(tmpdir(), "alpha-release-only-"));
    try {
      const outputDir = join(dir, "artifacts");
      const releaseOut = join(dir, "android/app/build/outputs/apk/launcher/release");
      const mappingOut = join(dir, "android/app/build/outputs/mapping/launcherRelease");
      mkdirSync(join(outputDir, "instrumentation"), { recursive: true });
      writeFileSync(join(outputDir, "launcher-debug.apk"), "stale-debug");
      writeFileSync(join(outputDir, "launcher-release.apk"), "stale-signed");
      writeFileSync(join(outputDir, "instrumentation/launcher-androidTest.apk"), "stale-test");
      writeFileSync(join(outputDir, "apk-manifest.json"), "stale-manifest");

      const calls: { command: string; args: readonly string[]; cwd?: string }[] = [];
      let prepareRan = false;
      const runFake = (command: string, args: readonly string[], options: { cwd?: string }) => {
        calls.push({ command, args, cwd: options.cwd });
        if (command === "./gradlew") {
          expect(existsSync(join(outputDir, "launcher-debug.apk"))).toBe(false);
          expect(existsSync(join(outputDir, "instrumentation"))).toBe(false);
          expect(existsSync(join(outputDir, "apk-manifest.json"))).toBe(false);
          mkdirSync(releaseOut, { recursive: true });
          mkdirSync(mappingOut, { recursive: true });
          writeFileSync(join(releaseOut, "app-launcher-release-unsigned.apk"), "fresh-unsigned-apk");
          writeFileSync(join(mappingOut, "mapping.txt"), "r8-mapping");
        } else if (command === "verify-bin") {
          writeFileSync(join(outputDir, "apk-manifest.json"), JSON.stringify({ results: [{ mode: "release" }] }));
        }
      };

      const built = buildReleaseOnlyConsumer({
        root: dir,
        project: "android",
        output: "artifacts",
        variant: "launcher",
        environment: {},
        metadata: { release: true, releaseOnly: true, variant: "launcher" },
        prepareSteps: [
          { command: "cap-bin", args: ["copy", "android"] },
          () => { prepareRan = true; },
        ],
        verifyCommand: { command: "verify-bin", args: ["verify", "--flavor", "launcher", "--release-only"] },
        runCommand: runFake,
      });

      expect(prepareRan).toBe(true);
      expect(calls).toEqual([
        { command: "cap-bin", args: ["copy", "android"], cwd: dir },
        { command: "./gradlew", args: releaseOnlyGradleArgs("launcher"), cwd: join(dir, "android") },
        { command: "verify-bin", args: ["verify", "--flavor", "launcher", "--release-only"], cwd: dir },
      ]);
      expect(built.files).toEqual([join(outputDir, "launcher-release-unsigned.apk")]);
      expect(readFileSync(join(outputDir, "launcher-release-unsigned.apk"), "utf8")).toBe("fresh-unsigned-apk");
      expect(existsSync(join(outputDir, "launcher-release.apk"))).toBe(false);
      expect(existsSync(join(outputDir, "launcher-debug.apk"))).toBe(false);
      expect(readFileSync(join(outputDir, "mapping/launcher-release-mapping.txt"), "utf8")).toBe("r8-mapping");
      expect(JSON.parse(readFileSync(join(outputDir, "build-config.json"), "utf8"))).toEqual({
        release: true, releaseOnly: true, variant: "launcher",
      });

      expect(() => buildReleaseOnlyConsumer({
        root: dir,
        project: "android",
        output: "artifacts",
        variant: "launcher",
        environment: {
          ELIZAOS_KEYSTORE_PATH: "/tmp/k.jks",
          ELIZAOS_KEYSTORE_PASSWORD: "p",
          ELIZAOS_KEY_ALIAS: "a",
          ELIZAOS_KEY_PASSWORD: "p",
        },
        metadata: { release: true, releaseOnly: true },
        prepareSteps: [],
        verifyCommand: { command: "verify-bin", args: [] },
        runCommand: runFake,
      })).toThrow("produced an unsigned launcher release");

      expect(() => buildReleaseOnlyConsumer({
        root: dir,
        project: "android",
        output: "artifacts",
        variant: "launcher",
        environment: {},
        metadata: { release: true, releaseOnly: true },
        prepareSteps: [],
        verifyCommand: { command: "noop-verify", args: [] },
        runCommand: (command) => {
          if (command === "./gradlew") {
            mkdirSync(releaseOut, { recursive: true });
            writeFileSync(join(releaseOut, "app-launcher-release-unsigned.apk"), "apk");
          }
        },
      })).toThrow("Android verification manifest is missing");
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
});

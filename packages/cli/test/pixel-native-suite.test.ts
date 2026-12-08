import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { afterEach, describe, expect, it } from "vitest";
import {
  HEADLESS_CORE_APK_NAME,
  PIXEL_NATIVE_SUITE_ENTRIES,
  applyVerifiedSourcePatch,
  parseSuiteChecksums,
  rewritePartnerLayoutForNative,
  stagePixelNativeSuite,
} from "../src/commands/pixel-native-suite.ts";
import { pixelReleaseCommand } from "../src/commands/pixel-release.ts";
import { runCli } from "../src/runner.ts";

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../../..");
const releaseSigner = (JSON.parse(
  readFileSync(path.join(repoRoot, "apps/app/aosp/signing/release-signer.json"), "utf8"),
) as { readonly signerSha256: string }).signerSha256.toLowerCase();
const registryApps = (JSON.parse(
  readFileSync(path.join(repoRoot, "apps/app/android/suite/apps.json"), "utf8"),
) as { readonly apps: readonly { readonly id: string }[] }).apps;
const replacedThinIds = new Set(["phone", "messages", "notes", "settings"]);
const activeThinIds = registryApps.map((entry) => entry.id).filter((id) => id !== "core" && !replacedThinIds.has(id));

const scratchDirs: string[] = [];

afterEach(() => {
  while (scratchDirs.length > 0) {
    const dir = scratchDirs.pop();
    if (dir !== undefined) rmSync(dir, { recursive: true, force: true });
  }
});

function makeTemp(prefix: string): string {
  const dir = mkdtempSync(path.join(tmpdir(), prefix));
  scratchDirs.push(dir);
  return dir;
}

function makeZipApk(targetPath: string, entries: Readonly<Record<string, string>>): string {
  const stage = makeTemp("alpha-apk-zip-");
  for (const [relative, body] of Object.entries(entries)) {
    const file = path.join(stage, relative);
    mkdirSync(path.dirname(file), { recursive: true });
    writeFileSync(file, body);
  }
  execFileSync("zip", ["-q", "-0", "-r", targetPath, "."], { cwd: stage, stdio: ["ignore", "pipe", "pipe"] });
  return createHash("sha256").update(readFileSync(targetPath)).digest("hex");
}

function writeExecutableScript(dir: string, name: string, script: string): string {
  const target = path.join(dir, name);
  writeFileSync(target, script, "utf8");
  chmodSync(target, 0o755);
  return target;
}

function makeFakeTools(binDir: string, options: { readonly signer?: string; readonly includeHome?: boolean } = {}) {
  const signer = options.signer ?? releaseSigner;
  const apksigner = writeExecutableScript(
    binDir,
    "apksigner",
    `#!/bin/sh\necho "Signer #1 certificate SHA-256 digest: ${signer}"\n`,
  );
  const homeLine = options.includeHome === true ? '          A: android:name="android.intent.category.HOME"' : "";
  const aapt = writeExecutableScript(
    binDir,
    "aapt",
    [
      "#!/bin/sh",
      'cat <<\'EOF\'',
      'N: android=http://schemas.android.com/apk/res/android',
      '  E: manifest',
      '    A: package="ai.alphacompute.alphaphone"',
      '    E: application',
      '      E: service',
      '        A: android:permission="android.permission.BIND_AUTOFILL_SERVICE"',
      homeLine,
      "EOF",
      "",
    ].join("\n"),
  );
  return { apksigner, aapt };
}

function makeBasePixelStage(stagedDir: string): void {
  mkdirSync(path.join(stagedDir, "provisioning/preferred-apps"), { recursive: true });
  mkdirSync(path.join(stagedDir, "provisioning/overlay/frameworks/base/core/res/res/values"), { recursive: true });
  mkdirSync(path.join(stagedDir, "native-arm64"), { recursive: true });
  writeFileSync(path.join(stagedDir, "Launcher.apk"), "monolith-apk");
  writeFileSync(path.join(stagedDir, "native-arm64/libold.so"), "old-so");
  writeFileSync(
    path.join(stagedDir, "Android.bp"),
    [
      "android_app_import {",
      '    name: "AlphaPhone",',
      '    apk: "Launcher.apk",',
      "    presigned: true,",
      "    preprocessed: true,",
      "    privileged: true,",
      "    product_specific: true,",
      '    required: ["AlphaPhone_native_0"],',
      "    dex_preopt: { enabled: false },",
      "}",
      "",
      "prebuilt_priv_app_native {",
      '    name: "AlphaPhone_native_0",',
      '    src: "native-arm64/libold.so",',
      '    filename: "libold.so",',
      '    relative_install_path: "AlphaPhone/lib/arm64",',
      "    product_specific: true,",
      "}",
      "",
    ].join("\n"),
  );
  writeFileSync(
    path.join(stagedDir, "product.mk"),
    [
      "PRODUCT_PACKAGES += AlphaPhone",
      "PRODUCT_PACKAGE_OVERLAYS += $(launcher_provisioning_dir)/overlay",
      "PRODUCT_COPY_FILES += $(launcher_provisioning_dir)/preferred-apps/launcher-home.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/preferred-apps/launcher-home.xml",
      "",
    ].join("\n"),
  );
  writeFileSync(path.join(stagedDir, "provisioning/preferred-apps/launcher-home.xml"), "<preferred-activities />");
  writeFileSync(
    path.join(stagedDir, "provisioning/overlay/frameworks/base/core/res/res/values/config.xml"),
    '<resources><string name="config_defaultAssistant">ai.alphacompute.alphaphone</string></resources>\n',
  );
  writeFileSync(path.join(stagedDir, "alpha_stallion_phone.mk"), "$(call inherit-product, vendor/alphaphone/product.mk)\n");
  writeFileSync(
    path.join(stagedDir, "physical-product.json"),
    `${JSON.stringify({
      schema: 1,
      lunch: "alpha_stallion_phone-cp2a-user",
      sourceLock: "a".repeat(64),
      launcher: { moduleName: "AlphaPhone", packageName: "ai.alphacompute.alphaphone", apkSha256: "b".repeat(64) },
      systemUpdater: { enabled: false },
    }, null, 2)}\n`,
  );
}

function makeSignedSuiteDir(suiteDir: string): ReadonlyMap<string, string> {
  const checksumLines: string[] = [];
  const digests = new Map<string, string>();
  const coreSha = makeZipApk(path.join(suiteDir, HEADLESS_CORE_APK_NAME), {
    "AndroidManifest.xml": "headless-core",
    "lib/arm64-v8a/libeliza_node.so": "node-runtime-binary",
  });
  digests.set(HEADLESS_CORE_APK_NAME, coreSha);
  checksumLines.push(`${coreSha}  ${HEADLESS_CORE_APK_NAME}`);

  for (const entry of PIXEL_NATIVE_SUITE_ENTRIES) {
    const sha = makeZipApk(path.join(suiteDir, entry.signedAsset), { "AndroidManifest.xml": entry.applicationId });
    digests.set(entry.signedAsset, sha);
    checksumLines.push(`${sha}  ${entry.signedAsset}`);
  }
  for (const id of activeThinIds) {
    const name = `alpha-thin-${id}-release.apk`;
    const sha = makeZipApk(path.join(suiteDir, name), { "AndroidManifest.xml": `thin-${id}` });
    digests.set(name, sha);
    checksumLines.push(`${sha}  ${name}`);
  }
  writeFileSync(path.join(suiteDir, "SHA256SUMS.txt"), `${checksumLines.sort().join("\n")}\n`);
  return digests;
}

function prepareStageFixture(
  prefix: string,
  toolOptions: { readonly signer?: string; readonly includeHome?: boolean } = {},
) {
  const root = makeTemp(prefix);
  const stagedDir = path.join(root, "vendor-alphaphone");
  const suiteDir = path.join(root, "suite-apks");
  const binDir = path.join(root, "bin");
  mkdirSync(stagedDir, { recursive: true });
  mkdirSync(suiteDir, { recursive: true });
  mkdirSync(binDir, { recursive: true });
  makeBasePixelStage(stagedDir);
  const digests = makeSignedSuiteDir(suiteDir);
  const tools = makeFakeTools(binDir, toolOptions);
  return { stagedDir, suiteDir, digests, tools };
}

async function runPixelReleaseCli(argv: readonly string[]): Promise<{ readonly code: number; readonly output: string }> {
  const outputs: string[] = [];
  const code = await runCli({
    argv,
    commands: [pixelReleaseCommand],
    rootDir: repoRoot,
    cwd: repoRoot,
    io: { writeOut: (s) => outputs.push(s), writeErr: (s) => outputs.push(s) },
  });
  return { code, output: outputs.join("\n") };
}

describe("pixel-native-suite", () => {
  it("stages verified Headless Core, Launcher3, 6 pure-native APKs, and 14 thin APKs onto Pixel 10a", () => {
    const { stagedDir, suiteDir, digests, tools } = prepareStageFixture("alpha-native-stage-");

    const result = stagePixelNativeSuite({
      repoRoot,
      stagedDir,
      suiteApksDir: suiteDir,
      aapt: tools.aapt,
      apksigner: tools.apksigner,
    });

    expect(result.headlessCoreSha256).toBe(digests.get(HEADLESS_CORE_APK_NAME));
    expect(result.nativeApkCount).toBe(6);
    expect(result.thinApkCount).toBe(activeThinIds.length);
    expect(result.screenshotActionPatch).toBe("skipped");
    expect([...result.skippedThinIds].sort()).toEqual(["messages", "notes", "phone", "settings"]);
    expect(existsSync(path.join(stagedDir, "provisioning/preferred-apps/launcher-home.xml"))).toBe(false);
    expect(readFileSync(path.join(stagedDir, "product.mk"), "utf8")).not.toContain("launcher-home.xml");
    expect(existsSync(path.join(stagedDir, "launcher-features/core-provisioning/overlay/frameworks/base/core/res/res/values/config.xml"))).toBe(true);
    expect(existsSync(path.join(stagedDir, "native-arm64/libeliza_node.so"))).toBe(true);
    expect(existsSync(path.join(stagedDir, "native-arm64/libold.so"))).toBe(false);
    expect(readFileSync(path.join(stagedDir, "config.fs"), "utf8")).toContain("mode: 0755");

    const updatedProduct = JSON.parse(readFileSync(path.join(stagedDir, "physical-product.json"), "utf8")) as {
      readonly launcher: { readonly apkSha256: string };
    };
    expect(updatedProduct.launcher.apkSha256).toBe(result.headlessCoreSha256);

    const stallionMk = readFileSync(path.join(stagedDir, "alpha_stallion_phone.mk"), "utf8");
    expect(stallionMk).toContain("$(call inherit-product, vendor/alphaphone/alpha-next-suite/alpha-suite.mk)");

    const suiteMk = readFileSync(path.join(stagedDir, "alpha-next-suite/alpha-suite.mk"), "utf8");
    expect(suiteMk).toContain("Launcher3QuickStep");
    expect(suiteMk).toContain("branding/branding.mk");
    expect(suiteMk).toContain("native-suite/native-suite.mk");
    expect(suiteMk).toContain("launcher3/launcher3.mk");
    expect(suiteMk).not.toContain("overlay/config/config.xml");
    expect(existsSync(path.join(stagedDir, "alpha-next-suite/overlay-config/config.xml"))).toBe(false);

    const layout = readFileSync(path.join(stagedDir, "alpha-next-suite/launcher3/partner/res/xml/partner_default_layout.xml"), "utf8");
    expect(layout).toContain("ai.alphacompute.native.assistant");
    expect(layout).toContain("ai.alphacompute.native.phone");
    expect(layout).toContain("ai.alphacompute.native.messages");
    expect(layout).toContain("ai.alphacompute.native.notes");
    expect(layout).toContain("ai.alphacompute.os.settings");
    expect(layout).not.toContain('packageName="ai.alphacompute.phone"');
  });

  it("refuses a Headless Core APK that declares CATEGORY_HOME", () => {
    const { stagedDir, suiteDir, tools } = prepareStageFixture("alpha-native-home-", { includeHome: true });
    expect(() => stagePixelNativeSuite({ repoRoot, stagedDir, suiteApksDir: suiteDir, ...tools })).toThrow(/CATEGORY_HOME/);
  });

  it("refuses a suite APK signed by a mismatched certificate", () => {
    const { stagedDir, suiteDir, tools } = prepareStageFixture("alpha-native-signer-", { signer: "f".repeat(64) });
    expect(() => stagePixelNativeSuite({ repoRoot, stagedDir, suiteApksDir: suiteDir, ...tools })).toThrow(
      /does not match release-signer\.json/,
    );
  });

  it("rejects tampered SHA256SUMS.txt entries and unsafe paths", () => {
    expect(() => parseSuiteChecksums(`${"a".repeat(64)}  ../escape.apk\n`)).toThrow(/Invalid suite checksum entry/);
    expect(() => parseSuiteChecksums("")).toThrow(/empty/);
  });

  it("rewrites partner_default_layout.xml cleanly and validates pixel-release --native-ui flags", async () => {
    const rewritten = rewritePartnerLayoutForNative(
      readFileSync(path.join(repoRoot, "apps/app/aosp/launcher3/partner/res/xml/partner_default_layout.xml"), "utf8"),
    );
    expect(rewritten).toContain('packageName="ai.alphacompute.native.assistant"');

    const missingSuite = await runPixelReleaseCli([
      "pixel-release", "build", "--delivery", "input.json", "--commit", "a".repeat(40), "--run", "1", "--attempt", "1", "--native-ui",
    ]);
    expect(missingSuite.code).toBe(1);
    expect(missingSuite.output).toContain("--suite-apks");

    const missingToggle = await runPixelReleaseCli([
      "pixel-release", "build", "--delivery", "input.json", "--commit", "a".repeat(40), "--run", "1", "--attempt", "1", "--suite-apks", "/tmp/suite",
    ]);
    expect(missingToggle.code).toBe(1);
    expect(missingToggle.output).toContain("--native-ui");

    const onSign = await runPixelReleaseCli([
      "pixel-release", "sign", "--build", "build.json", "--build-sha256", "a".repeat(64),
      "--launcher-sha256", "b".repeat(64), "--commit", "c".repeat(40), "--run", "1", "--attempt", "1", "--native-ui",
    ]);
    expect(onSign.code).toBe(1);
    expect(onSign.output).toContain("belong to pixel-release build");
  });

  it("verifies and applies digest-pinned branding patches idempotently", () => {
    const screenshotManifest = JSON.parse(
      readFileSync(path.join(repoRoot, "apps/app/aosp/branding/screenshot-action/manifest.json"), "utf8"),
    ) as { readonly patch: string; readonly patchSha256: string };
    const actualPatchSha = createHash("sha256")
      .update(readFileSync(path.join(repoRoot, "apps/app/aosp/branding/screenshot-action", screenshotManifest.patch)))
      .digest("hex");
    expect(actualPatchSha).toBe(screenshotManifest.patchSha256);

    const root = makeTemp("alpha-patch-apply-");
    const fakeRepo = path.join(root, "repo");
    const fakeAosp = path.join(root, "aosp");
    const projectDir = path.join(fakeAosp, "frameworks/base");
    mkdirSync(path.join(fakeRepo, "patches"), { recursive: true });
    mkdirSync(projectDir, { recursive: true });
    const before = "line-one\nline-two\n";
    const after = "line-one\nline-two-patched\n";
    writeFileSync(path.join(projectDir, "hello.txt"), before);
    execFileSync("git", ["init", "-q"], { cwd: projectDir });
    const patchBody = [
      "diff --git a/hello.txt b/hello.txt",
      "--- a/hello.txt",
      "+++ b/hello.txt",
      "@@ -1,2 +1,2 @@",
      " line-one",
      "-line-two",
      "+line-two-patched",
      "",
    ].join("\n");
    const patchPath = path.join(fakeRepo, "patches/sample.patch");
    writeFileSync(patchPath, patchBody);
    const manifestRel = "patches/manifest.json";
    writeFileSync(
      path.join(fakeRepo, manifestRel),
      JSON.stringify({
        schema: 1,
        project: "frameworks/base",
        patch: "sample.patch",
        patchSha256: createHash("sha256").update(patchBody).digest("hex"),
        files: [
          {
            path: "hello.txt",
            beforeSha256: createHash("sha256").update(before).digest("hex"),
            afterSha256: createHash("sha256").update(after).digest("hex"),
          },
        ],
      }),
    );

    expect(applyVerifiedSourcePatch(fakeRepo, fakeAosp, manifestRel)).toBe("applied");
    expect(readFileSync(path.join(projectDir, "hello.txt"), "utf8")).toBe(after);
    expect(applyVerifiedSourcePatch(fakeRepo, fakeAosp, manifestRel)).toBe("already-applied");

    writeFileSync(path.join(projectDir, "hello.txt"), "unexpected-content\n");
    expect(() => applyVerifiedSourcePatch(fakeRepo, fakeAosp, manifestRel)).toThrow(/reviewed preimage/);
  });

  it("forwards --native-ui in transport.sh build only when PIXEL_NATIVE_UI=true", () => {
    const root = makeTemp("alpha-transport-native-");
    const binDir = path.join(root, "bin");
    mkdirSync(binDir, { recursive: true });
    writeExecutableScript(
      binDir,
      "ssh",
      [
        "#!/usr/bin/env python3",
        "import os, sys",
        "from pathlib import Path",
        'Path(os.environ["RUNNER_TEMP"], "ssh-cmd").write_text(sys.argv[-1])',
        "",
      ].join("\n"),
    );
    const vm = path.join(repoRoot, ".github/actions/pixel-vm/transport.sh");
    const commit = "a".repeat(40);
    const runBuild = (nativeUi: string | undefined) => {
      const runnerTemp = makeTemp("alpha-transport-run-");
      mkdirSync(path.join(runnerTemp, "pixel-build"), { recursive: true });
      writeFileSync(path.join(runnerTemp, "pixel-build/user"), "operator\n");
      writeFileSync(path.join(runnerTemp, "pixel-build/claim"), `1-${"0".repeat(32)}\n`);
      execFileSync("bash", [vm, "build"], {
        cwd: repoRoot,
        env: {
          ...process.env,
          PATH: `${binDir}:${process.env.PATH ?? ""}`,
          RUNNER_TEMP: runnerTemp,
          PIXEL_ROLE: "build",
          PIXEL_SOURCE: commit,
          PIXEL_ATTEMPT: "1",
          GITHUB_RUN_ID: "99",
          GITHUB_RUN_ATTEMPT: "1",
          GITHUB_SHA: commit,
          ...(nativeUi === undefined ? {} : { PIXEL_NATIVE_UI: nativeUi }),
        },
      });
      return readFileSync(path.join(runnerTemp, "ssh-cmd"), "utf8");
    };

    const defaultCmd = runBuild(undefined);
    expect(defaultCmd).not.toContain("--native-ui");
    expect(defaultCmd).not.toContain("--suite-apks");

    const nativeCmd = runBuild("true");
    expect(nativeCmd).toContain(`guest.sh build ${commit} 99 1 release --native-ui --suite-apks /srv/alpha-release/suite-apks`);
  });
});

import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { chmodSync, cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { afterEach, describe, expect, it } from "vitest";
import {
  ALPHA_NEXT_WALLPAPER_SOURCE,
  FRAMEWORK_DEFAULT_WALLPAPER_REL,
  HEADLESS_CORE_APK_NAME,
  NATIVE_CAMERA_PACKAGE,
  PIXEL_NATIVE_PLATFORM_MODULES,
  PIXEL_NATIVE_SUITE_ENTRIES,
  SYSTEMUI_SECURE_CAMERA_OVERLAY_REL,
  applyLauncherForegroundPatch,
  applyNativeSuitePatches,
  applyVerifiedSourcePatch,
  checkPlatformModule,
  parseSuiteChecksums,
  rewritePartnerLayoutForNative,
  renderNativeSecureCameraOverlay,
  stageDefaultWallpaper,
  stagePixelNativeSuite,
  verifyPixelBootAnimation,
  verifyPixelNativeApks,
} from "../src/commands/pixel-native-suite.ts";
import { pixelReleaseCommand } from "../src/commands/pixel-release.ts";
import { libraryBytes, runtimeEntries } from "./fakes/headless-runtime.ts";
import { runCli } from "../src/runner.ts";

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../../..");
const releaseSigner = (JSON.parse(
  readFileSync(path.join(repoRoot, "apps/app/aosp/signing/release-signer.json"), "utf8"),
) as { readonly signerSha256: string }).signerSha256.toLowerCase();
const registryApps = (JSON.parse(
  readFileSync(path.join(repoRoot, "apps/app/android/suite/apps.json"), "utf8"),
) as { readonly apps: readonly { readonly id: string }[] }).apps;
const replacedThinIds = new Set(registryApps.map((entry) => entry.id).filter((id) => id !== "core"));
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

function makeZipApk(targetPath: string, entries: Readonly<Record<string, string | Buffer>>): string {
  const stage = makeTemp("alpha-apk-zip-");
  for (const [relative, body] of Object.entries(entries)) {
    const file = path.join(stage, relative);
    mkdirSync(path.dirname(file), { recursive: true });
    writeFileSync(file, body);
  }
  execFileSync("zip", ["-q", "-0", "-r", targetPath, "."], { cwd: stage, stdio: ["ignore", "pipe", "pipe"] });
  return createHash("sha256").update(readFileSync(targetPath)).digest("hex");
}

const coreEntries = Object.fromEntries(runtimeEntries("arm64-v8a").map((entry) => [entry, libraryBytes(entry)]));

describe('presigned split apps in Pixel target files (spec/app/image/index.md, "Story: Stage Alpha into an image")', () => {
  const sha = (text: string) => createHash("sha256").update(text).digest("hex");
  const coreFile = path.join(makeTemp("alpha-core-"), HEADLESS_CORE_APK_NAME);
  const core = makeZipApk(coreFile, coreEntries);
  const admission = [`${core}  ${HEADLESS_CORE_APK_NAME}`];
  const launcher = "SYSTEM_EXT/priv-app/Launcher3QuickStep/Launcher3QuickStep.apk";
  const partner = "PRODUCT/app/AlphaPartnerCustomization/AlphaPartnerCustomization.apk";
  const overlay = "PRODUCT/overlay/AlphaLauncher3Overlay.apk";
  const framework = "PRODUCT/overlay/AlphaFrameworkOverlay.apk";
  const layout = "res/xml/partner_default_layout.xml";
  const wallpaper = "res/drawable-nodpi-v4/default_wallpaper.png";
  function compiled(kind: "xml" | "table", ...values: string[]) {
    const header = Buffer.alloc(kind === "xml" ? 8 : 12);
    header.writeUInt16LE(kind === "xml" ? 3 : 2);
    header.writeUInt16LE(header.length, 2);
    const result = Buffer.concat([header, ...values.flatMap(value => [
      Buffer.from([value.length, kind === "xml" ? 0 : value.length]),
      Buffer.from(value + "\0", kind === "xml" ? "utf16le" : "utf8"),
    ])]);
    result.writeUInt32LE(result.length, 4);
    return result;
  }
  function homeApk(files: Record<string, Buffer>) {
    const file = path.join(makeTemp("alpha-home-"), "app.apk");
    makeZipApk(file, files);
    return readFileSync(file);
  }
  const homeWidgets = ["Day", "Comms", "Mail", "Clock"].map(name => `ai.alphacompute.alphaphone.widget.Alpha${name}WidgetProvider`);
  const favorites = {
    "AndroidManifest.xml": compiled("xml", "ai.alphacompute.alpha.launcher3.partner", "com.android.launcher3.action.PARTNER_CUSTOMIZATION"),
    "resources.arsc": compiled("table", "grid_num_rows", "grid_num_columns", layout),
    [layout]: compiled("xml", "favorites", ...homeWidgets, "ai.alphacompute.native.clock"),
  };
  const themeNames = ["Alpha Home", "hotseat_qsb_space_default", "filtered_components", "com.android.documentsui/com.android.documentsui.LauncherActivity"];
  const launcherTheme = {
    "AndroidManifest.xml": compiled("xml", "ai.alphacompute.alpha.overlay.launcher3", "com.android.launcher3"),
    "resources.arsc": compiled("table", ...themeNames, "derived_app_name"),
  };
  const systemTheme = {
    "AndroidManifest.xml": compiled("xml", "ai.alphacompute.alpha.overlay.framework", "android"),
    "resources.arsc": compiled("table", wallpaper),
    [wallpaper]: readFileSync(path.join(repoRoot, ALPHA_NEXT_WALLPAPER_SOURCE)),
  };
  const controlApk = (mode: string) => execFileSync("python3", [
    path.join(repoRoot, "packages/cli/test/fakes/launcher_controls_apk.py"), mode,
  ]);
  const base = "PRODUCT/priv-app/AlphaPhone/";
  const entries: Record<string, string | Buffer> = {
    [base + "AlphaPhone.apk"]: readFileSync(coreFile),
    [partner]: homeApk(favorites), [overlay]: homeApk(launcherTheme), [framework]: homeApk(systemTheme),
  };
  for (const [name, data] of Object.entries(coreEntries)) entries[base + "lib/arm64/" + path.basename(name)] = data;
  for (const { moduleName, signedAsset } of PIXEL_NATIVE_SUITE_ENTRIES) {
    admission.push(`${sha(moduleName)}  ${signedAsset}`);
    const dir = ["AlphaOsSettings", "AlphaOverlay"].includes(moduleName) ? "SYSTEM_EXT/priv-app" : "PRODUCT/app";
    entries[`${dir}/${moduleName}/${moduleName}.apk`] = moduleName;
  }
  function verify(files: Record<string, string | Buffer>, sums = admission.join("\n"), home: Buffer | null = controlApk("multidex")) {
    const archive = path.join(makeTemp("alpha-target-files-"), "target-files.zip");
    makeZipApk(archive, home == null ? files : { ...files, [launcher]: home });
    verifyPixelNativeApks(repoRoot, archive, sums, core, { PATH: process.env.PATH });
  }

  it("checks both product boot themes and rejects ambiguous files and competing sources", () => {
    const light = "PRODUCT/media/bootanimation.zip";
    const dark = "PRODUCT/media/bootanimation-dark.zip";
    const images = { [light]: "staged", [dark]: "staged" };
    function check(files: Record<string, string>, duplicate = false) {
      const archive = path.join(makeTemp("alpha-boot-"), "target-files.zip");
      makeZipApk(archive, files);
      if (duplicate) execFileSync("python3", ["-I", "-B", "-c", [
        "import sys, zipfile",
        "with zipfile.ZipFile(sys.argv[1], 'a') as z: z.writestr(sys.argv[2], b'staged')",
      ].join("\n"), archive, dark], { stdio: "pipe" });
      verifyPixelBootAnimation(repoRoot, archive, sha("staged"), { PATH: process.env.PATH });
    }
    check({ ...images, "PRODUCT/etc/build.prop": "ro.product.bootanim.file=bootanimation-dark.zip\n" });
    expect(() => check({ [light]: "staged" })).toThrow(/Missing boot animation/);
    expect(() => check({ [dark]: "staged" })).toThrow(/Missing boot animation/);
    for (const file of [light, dark]) {
      expect(() => check({ ...images, [file]: "stock" })).toThrow(/Boot animation digest mismatch/);
    }
    expect(() => check(images, true)).toThrow(/Duplicate or invalid boot animation/);
    expect(() => check({ ...images, "VENDOR/build.prop": "ro.product.bootanim.file=other.zip" })).toThrow(/Unexpected boot/);
    for (const path of ["lib.apex", "lib.capex", "lib/etc/bootanimation.zip"]) {
      expect(() => check({ ...images, ["SYSTEM/apex/" + path.replace("lib", "com.android.bootanimation")]: "" })).toThrow(/Unverified boot/);
    }
  });

  it("checks Headless Core and every presigned app at its installed path", () => {
    verify({ ...entries, "META/misc_info.txt": "unrelated", "SYSTEM/priv-app/DocumentsUI/DocumentsUI.apk": "picker",
      "PRODUCT/app/webview/webview.apk": "engine" });
    for (const stock of ["Calendar", "Camera2", "DeskClock", "Contacts", "Dialer", "messaging", "Gallery2", "QuickSearchBox", "Browser2"]) {
      const directory = stock === "Dialer" || stock === "Contacts" ? "priv-app" : "app";
      expect(() => verify({ ...entries, [`PRODUCT/${directory}/${stock}/${stock}.apk`]: stock })).toThrow(/Replaced stock APK/);
    }
    expect(() => verify(entries, admission.slice(0, -1).join("\n"))).toThrow(/Missing or ambiguous/);
    expect(() => verify(entries, admission.join("\n").replace(core, sha("different")))).toThrow(/Headless Core/);
  });

  it("checks installed runtime bytes independently of the admitted archive digest", () => {
    const library = base + "lib/arm64/libparadeevoicejni.so";
    const missing = { ...entries };
    delete missing[library];
    expect(() => verify(missing)).toThrow(/Installed arm64/);
    expect(() => verify({ ...entries, [library]: "replaced" })).toThrow(/Installed arm64/);
    expect(() => verify({ ...missing, [base + "lib/x86_64/libparadeevoicejni.so"]: entries[library] })).toThrow(/Installed arm64/);
    expect(() => verify({ ...entries, [base + "lib/arm64/libextra.so"]: "unadmitted" })).toThrow(/Installed arm64/);
  });

  it("rejects a relabelled ELF even when the APK and staged file hashes agree", () => {
    const wrong = libraryBytes("lib/x86_64/libeliza_node.so");
    const file = path.join(makeTemp("wrong-abi-"), HEADLESS_CORE_APK_NAME);
    const digest = makeZipApk(file, { ...coreEntries, "lib/arm64-v8a/libeliza_node.so": wrong });
    const archive = path.join(makeTemp("wrong-target-"), "signed-target_files.zip");
    makeZipApk(archive, { ...entries, [base + "AlphaPhone.apk"]: readFileSync(file),
      [base + "lib/arm64/libeliza_node.so"]: wrong, [launcher]: controlApk("multidex") });
    expect(() => verifyPixelNativeApks(repoRoot, archive, admission.join("\n").replace(core, digest), digest, { PATH: process.env.PATH }))
      .toThrow(/Invalid arm64-v8a ELF/);
  });

  it("rejects a changed, missing, duplicated or misplaced APK even when Core still matches", () => {
    const name = "PRODUCT/app/AlphaMessages/AlphaMessages.apk";
    const other = "SYSTEM/app/AlphaMessages/AlphaMessages.apk";
    const missing = { ...entries };
    delete missing[name];
    expect(() => verify(missing)).toThrow(/Missing suite APKs/);
    expect(() => verify({ ...entries, [name]: "different" })).toThrow(/digest mismatch/);
    expect(() => verify({ ...entries, [other]: "AlphaMessages" })).toThrow(/misplaced/);
    expect(() => verify({ ...missing, [other]: "AlphaMessages" })).toThrow(/misplaced/);
  });

  it("requires one native launcher with defined callbacks and both signed control surfaces across DEX files", () => {
    const misplaced = "PRODUCT/priv-app/Launcher3QuickStep/Launcher3QuickStep.apk";
    const good = controlApk("multidex");
    const sums = admission.join("\n");
    expect(() => verify(entries, sums, null)).toThrow(/Missing suite APKs/);
    expect(() => verify({ ...entries, [misplaced]: good }, sums, good)).toThrow(/misplaced/);
  });

  it("refuses a working Quickstep without the Alpha Home layout, theme and wallpaper in the system image", () => {
    for (const name of [partner, overlay, framework]) {
      const missing = { ...entries };
      delete missing[name];
      expect(() => verify(missing)).toThrow(/Missing suite APKs/);
      expect(() => verify({ ...entries, [name.replace("PRODUCT/", "SYSTEM/")]: "duplicate" })).toThrow(/misplaced/);
    }
    for (const [name, broken] of [
      [partner, { ...favorites, [layout]: compiled("xml", "favorites", homeWidgets[0]!, homeWidgets[3]!, "ai.alphacompute.native.clock") }],
      [overlay, { ...launcherTheme, "resources.arsc": compiled("table", ...themeNames) }],
      [partner, { ...favorites, "AndroidManifest.xml": compiled("xml", "ai.alphacompute.alpha.launcher3.partner") }],
      [overlay, { ...launcherTheme, "resources.arsc": Buffer.alloc(0) }],
      [overlay, { ...launcherTheme, "AndroidManifest.xml": systemTheme["AndroidManifest.xml"] }],
      [overlay, { ...launcherTheme, "AndroidManifest.xml": compiled("xml", "ai.alphacompute.alpha.overlay.launcher3", "other.com.android.launcher3") }],
      [framework, { ...systemTheme, [wallpaper]: Buffer.from("stock") }],
    ] as const) expect(() => verify({ ...entries, [name]: homeApk(broken) })).toThrow(/Alpha Home/);
  });

  it.each([
    ["references-only", /foreground controls/],
    ["duplicate", /foreground controls/],
    ["missing-label", /foreground controls/],
    ["wrong-signature", /direct-action callbacks/],
    ["non-public", /direct-action implementation/],
    ["corrupt", /DEX checksum/],
  ] as const)("rejects %s launcher DEX", (mode, error) => {
    expect(() => verify(entries, admission.join("\n"), controlApk(mode))).toThrow(error);
  });
});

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
      'if [ "$1 $2" = "dump badging" ]; then exec unzip -p "$3" AndroidManifest.xml; fi',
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
  mkdirSync(path.join(stagedDir, "brand/image-features/telephony-defaults/overlay/frameworks/base/core/res/res/values"), { recursive: true });
  mkdirSync(path.join(stagedDir, "native-arm64"), { recursive: true });
  writeFileSync(path.join(stagedDir, "Launcher.apk"), "monolith-apk");
  writeFileSync(path.join(stagedDir, "native-arm64/libold.so"), "old-so");
  writeFileSync(
    path.join(stagedDir, "brand/image-features/product.mk"),
    [
      "PRODUCT_PACKAGES += AlphaImageCapabilityOverlay",
      "include vendor/alphaphone/brand/image-features/require-system-updater.mk",
      "alpha_telephony_defaults_dir := $(patsubst %/,%,$(dir $(lastword $(filter %/product.mk,$(MAKEFILE_LIST)))))/telephony-defaults",
      "PRODUCT_PACKAGE_OVERLAYS += $(alpha_telephony_defaults_dir)/overlay",
      "",
    ].join("\n"),
  );
  writeFileSync(
    path.join(stagedDir, "brand/image-features/telephony-defaults/overlay/frameworks/base/core/res/res/values/config.xml"),
    [
      '<?xml version="1.0" encoding="utf-8"?>',
      "<resources>",
      '    <string name="config_defaultDialer" translatable="false">ai.alphacompute.alphaphone</string>',
      '    <string name="config_defaultSms" translatable="false">ai.alphacompute.alphaphone</string>',
      "</resources>",
      "",
    ].join("\n"),
  );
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
  const sha = (value: string) => createHash("sha256").update(value).digest("hex");
  const vendor = "vendor/alphaphone/";
  const before = ["product.mk", "brand/image-features/product.mk", "system-updater/product.mk"]
    .map((file) => `$(call inherit-product, ${vendor}${file})\n`).join("");
  const after = before + "\n$(call inherit-product, vendor/alphaphone/system-update-enrollment/enrollment.mk)\n";
  mkdirSync(path.join(stagedDir, "system-updater"));
  writeFileSync(path.join(stagedDir, "system-updater/product.mk"), "PRODUCT_PACKAGES += ElizaSystemUpdater\n");
  cpSync(path.join(repoRoot, "apps/app/aosp/branding/require-system-updater.mk"),
    path.join(stagedDir, "brand/image-features/require-system-updater.mk"));
  writeFileSync(path.join(stagedDir, "alpha_stallion_phone.mk"), after);
  const files: Record<string, string> = {};
  for (const name of ["enrollment.mk", "releasekey.x509.pem", "overlay/vendor/alphaphone/system-updater/res/values/config.xml"]) {
    const relative = "system-update-enrollment/" + name;
    const file = path.join(stagedDir, relative);
    mkdirSync(path.dirname(file), { recursive: true });
    writeFileSync(file, name);
    files[vendor + relative] = sha(name);
  }
  writeFileSync(path.join(stagedDir, "enrollment.json"), JSON.stringify({
    schema: 1, outcome: "EnrollmentWritten", product: "alpha_stallion_phone", device: "stallion", files,
    productMakefile: vendor + "alpha_stallion_phone.mk", productMakefileBefore: sha(before), productMakefileAfter: sha(after),
  }));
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

const coreId = "ai.alphacompute.alphaphone";
const badging = (id: string, code: number) => `package: name='${id}' versionCode='${code}' versionName='1.0'\n`;

function makeSignedSuiteDir(
  suiteDir: string,
  manifest = (id: string) => badging(id, id === coreId ? 121 : 1),
): ReadonlyMap<string, string> {
  const checksumLines: string[] = [];
  const digests = new Map<string, string>();
  const coreSha = makeZipApk(path.join(suiteDir, HEADLESS_CORE_APK_NAME), {
    "AndroidManifest.xml": manifest(coreId),
    ...coreEntries,
  });
  digests.set(HEADLESS_CORE_APK_NAME, coreSha);
  checksumLines.push(`${coreSha}  ${HEADLESS_CORE_APK_NAME}`);

  for (const entry of PIXEL_NATIVE_SUITE_ENTRIES) {
    const sha = makeZipApk(path.join(suiteDir, entry.signedAsset), { "AndroidManifest.xml": manifest(entry.applicationId) });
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
  toolOptions: { readonly signer?: string; readonly includeHome?: boolean; readonly manifest?: (id: string) => string } = {},
) {
  const root = makeTemp(prefix);
  const stagedDir = path.join(root, "vendor-alphaphone");
  const suiteDir = path.join(root, "suite-apks");
  const binDir = path.join(root, "bin");
  mkdirSync(stagedDir, { recursive: true });
  mkdirSync(suiteDir, { recursive: true });
  mkdirSync(binDir, { recursive: true });
  makeBasePixelStage(stagedDir);
  const digests = makeSignedSuiteDir(suiteDir, toolOptions.manifest);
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

describe("Launcher3 foreground action staging", () => {
  const assets = "apps/app/aosp/launcher3/patches";
  const project = "packages/apps/Launcher3";
  const sha = (text: string) => createHash("sha256").update(text).digest("hex");

  function fixture(withHomePriority = false) {
    const repo = makeTemp("alpha-foreground-repo-");
    const aosp = makeTemp("alpha-foreground-source-");
    const source = path.join(aosp, project);
    const target = path.join(source, "quickstep/AndroidManifest-launcher.xml");
    const created = path.join(source, "AlphaForegroundActions.java");
    for (const file of [`${assets}/apply.py`, "apps/app/aosp/branding/system-entry/portable_tools.py"]) {
      cpSync(path.join(repoRoot, file), path.join(repo, file));
    }
    mkdirSync(path.dirname(target), { recursive: true });
    const git = (...args: string[]) => execFileSync("git", args, { cwd: source, encoding: "utf8" }).trim();
    git("init", "--quiet");
    git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "-c", "core.hooksPath=/dev/null",
      "commit", "--quiet", "--allow-empty", "--no-gpg-sign", "-m", "Launcher3 fixture");
    const stock = "<manifest>\n  <application>\n    <intent-filter />\n  </application>\n</manifest>\n";
    const priority = stock.replace("<intent-filter />", '<intent-filter android:priority="-1" />');
    const patched = (input: string) => input.replace("<manifest>\n", "<manifest>\n  <queries />\n");
    const before = withHomePriority ? priority : stock;
    const after = patched(before);
    const added = "class AlphaForegroundActions {}\n";
    writeFileSync(target, before);
    const patch = [
      "diff --git a/quickstep/AndroidManifest-launcher.xml b/quickstep/AndroidManifest-launcher.xml",
      "--- a/quickstep/AndroidManifest-launcher.xml", "+++ b/quickstep/AndroidManifest-launcher.xml", "@@ -1,2 +1,3 @@",
      " <manifest>", "+  <queries />", "   <application>",
      "diff --git a/AlphaForegroundActions.java b/AlphaForegroundActions.java",
      "new file mode 100644", "--- /dev/null", "+++ b/AlphaForegroundActions.java", "@@ -0,0 +1 @@",
      "+class AlphaForegroundActions {}", "",
    ].join("\n");
    const manifest = {
      schema: 1, project, revision: git("rev-parse", "HEAD"), patch: "actions.patch", patchSha256: sha(patch),
      files: [
        {
          path: "quickstep/AndroidManifest-launcher.xml", beforeSha256: sha(stock), afterSha256: sha(patched(stock)),
          withHomePriority: { beforeSha256: sha(priority), afterSha256: sha(patched(priority)) },
        },
        { path: path.basename(created), beforeSha256: null, afterSha256: sha(added) },
      ],
    };
    const save = () => writeFileSync(path.join(repo, assets, "manifest.json"), JSON.stringify(manifest));
    save();
    writeFileSync(path.join(repo, assets, manifest.patch), patch);
    return { repo, aosp, target, created, before, after, added, manifest, save };
  }

  it("pins both the new source and the three patched Android 17 launcher files", () => {
    const dir = path.join(repoRoot, assets);
    const manifest = JSON.parse(readFileSync(path.join(dir, "manifest.json"), "utf8")) as {
      project: string; patch: string; patchSha256: string; revision: string;
      files: {
        path: string; beforeSha256: string | null; afterSha256: string;
        withHomePriority?: { beforeSha256: string; afterSha256: string };
      }[];
    };
    expect(manifest.project).toBe(project);
    expect(manifest.revision).toBe("c612e6ece389f21c40f8cb9cd9a4b44239f00009");
    const patch = readFileSync(path.join(dir, manifest.patch), "utf8");
    expect(sha(patch)).toBe(manifest.patchSha256);
    const files = manifest.files.map((file) => file.path).sort();
    expect(files).toEqual([
      "quickstep/AndroidManifest-launcher.xml",
      "quickstep/src/com/android/launcher3/uioverrides/AlphaForegroundActions.java",
      "quickstep/src/com/android/launcher3/uioverrides/QuickstepLauncher.java",
      "src/com/android/launcher3/popup/PopupContainer.kt",
    ]);
    expect([...patch.matchAll(/^\+\+\+ b\/(.+)$/gm)].map((match) => match[1]).sort()).toEqual(files);
    expect(manifest.files.filter((file) => file.beforeSha256 === null).map((file) => file.path)).toEqual([files[1]]);
    const home = JSON.parse(readFileSync(path.join(repoRoot, "apps/app/aosp/branding/launcher-home-priority/manifest.json"), "utf8")) as {
      revision: string; files: [{ path: string; beforeSha256: string; afterSha256: string }];
    };
    expect(home.revision).toBe(manifest.revision);
    const [{ path: homePath, beforeSha256, afterSha256 }] = home.files;
    const launcher = manifest.files.find((file) => file.path === homePath);
    expect(launcher?.beforeSha256).toBe(beforeSha256);
    expect(launcher?.withHomePriority?.beforeSha256).toBe(afterSha256);
    expect(launcher?.withHomePriority?.afterSha256).toMatch(/^[0-9a-f]{64}$/);
    for (const file of manifest.files) expect(file.afterSha256).toMatch(/^[0-9a-f]{64}$/);
  });

  it.each([false, true])("preserves the exact preimage variant on repeat staging with home priority %s", (priority) => {
    const { repo, aosp, target, created, after, added } = fixture(priority);
    expect(existsSync(created)).toBe(false);
    expect(applyLauncherForegroundPatch(repo, aosp)).toBe("applied");
    expect(readFileSync(target, "utf8")).toBe(after);
    expect(readFileSync(created, "utf8")).toBe(added);
    expect(applyLauncherForegroundPatch(repo, aosp)).toBe("already-applied");
    rmSync(created);
    expect(() => applyLauncherForegroundPatch(repo, aosp)).toThrow(/Partial application/);
    expect(existsSync(created)).toBe(false);
    expect(readFileSync(target, "utf8")).toBe(after);
  });

  it("refuses an unreviewed source, symlink, digest, target set or revision before native staging", () => {
    const { repo, aosp, target, created, before, manifest, save } = fixture();
    const apply = () => applyNativeSuitePatches(repo, aosp);
    writeFileSync(created, "unreviewed");
    expect(apply).toThrow(/Unreviewed source drift/);
    rmSync(created);
    symlinkSync(target, created);
    expect(apply).toThrow(/Symlink in patch target/);
    rmSync(created);
    const digest = manifest.patchSha256;
    manifest.patchSha256 = "0".repeat(64);
    save();
    expect(apply).toThrow(/Patch digest drift/);
    manifest.patchSha256 = digest;
    manifest.files.pop();
    save();
    expect(apply).toThrow(/Unexpected patch target path/);
    manifest.revision = "0".repeat(40);
    save();
    expect(apply).toThrow(/Unexpected packages\/apps\/Launcher3 revision/);
    expect(readFileSync(target, "utf8")).toBe(before);
    expect(existsSync(created)).toBe(false);
  });
});

describe("pixel-native-suite", () => {
  it("requires the updater, enrollment receipt, enrolled makefile and build guard before any native mutation", () => {
    const { stagedDir, suiteDir, tools } = prepareStageFixture("alpha-native-updater-");
    const stage = () => stagePixelNativeSuite({ repoRoot, stagedDir, suiteApksDir: suiteDir, ...tools });
    for (const name of ["enrollment.json", "system-updater/product.mk", "brand/image-features/require-system-updater.mk",
      "brand/image-features/product.mk", "system-update-enrollment/enrollment.mk", "system-update-enrollment/releasekey.x509.pem",
      "system-update-enrollment/overlay/vendor/alphaphone/system-updater/res/values/config.xml", "alpha_stallion_phone.mk"]) {
      const file = path.join(stagedDir, name);
      const original = readFileSync(file);
      if (name === "enrollment.json" || name === "system-updater/product.mk") rmSync(file);
      else writeFileSync(file, "stale");
      expect(stage, name).toThrow(/updater/);
      expect(readFileSync(path.join(stagedDir, "Launcher.apk"), "utf8")).toBe("monolith-apk");
      writeFileSync(file, original);
    }
  });

  it("rejects a signed core containing only a different ABI for voice before replacing the launcher", () => {
    const { stagedDir, suiteDir, digests, tools } = prepareStageFixture("alpha-voice-abi-");
    const file = path.join(suiteDir, HEADLESS_CORE_APK_NAME);
    const wrong = { ...coreEntries };
    delete wrong["lib/arm64-v8a/libelizainference.so"];
    wrong["lib/x86_64/libelizainference.so"] = libraryBytes("lib/x86_64/libelizainference.so");
    rmSync(file);
    const hash = makeZipApk(file, { "AndroidManifest.xml": badging(coreId, 121), ...wrong });
    const sums = path.join(suiteDir, "SHA256SUMS.txt");
    writeFileSync(sums, readFileSync(sums, "utf8").replace(digests.get(HEADLESS_CORE_APK_NAME)!, hash));
    expect(() => stagePixelNativeSuite({ repoRoot, stagedDir, suiteApksDir: suiteDir, ...tools })).toThrow(/libelizainference.so/);
    expect(readFileSync(path.join(stagedDir, "Launcher.apk"), "utf8")).toBe("monolith-apk");
  });

  it("stages verified Headless Core, Launcher3, and all 21 pure-native APKs with zero thin APKs onto Pixel 10a", () => {
    const { stagedDir, suiteDir, digests, tools } = prepareStageFixture("alpha-native-stage-");
    writeFileSync(path.join(suiteDir, "build-manifest.json"), JSON.stringify({ requestedVersionCode: "", resolvedVersion: "42" }));
    const enrolledProduct = readFileSync(path.join(stagedDir, "alpha_stallion_phone.mk"), "utf8");

    const result = stagePixelNativeSuite({
      repoRoot,
      stagedDir,
      suiteApksDir: suiteDir,
      aapt: tools.aapt,
      apksigner: tools.apksigner,
    });

    expect(result.headlessCoreSha256).toBe(digests.get(HEADLESS_CORE_APK_NAME));
    expect(result.nativeApkCount).toBe(21);
    expect(result.thinApkCount).toBe(0);
    expect(result.screenshotActionPatch).toBe("skipped");
    expect(result.launcherForegroundPatch).toBe("skipped");
    expect(result.launcherNoBouncePatch).toBe("skipped");
    expect(result.launcherHotseatPatch).toBe("skipped");
    expect(result.firstKeyboardPatch).toBe("skipped");
    expect(result.nativeAppOpsPatch).toBe("skipped");
    expect(result.provisionOobePatch).toBe("skipped");
    expect(result.provisionPrivappPatch).toBe("skipped");
    expect([...result.skippedThinIds].sort()).toEqual([...replacedThinIds].sort());
    expect(existsSync(path.join(stagedDir, "provisioning/preferred-apps/launcher-home.xml"))).toBe(false);
    expect(readFileSync(path.join(stagedDir, "product.mk"), "utf8")).not.toContain("launcher-home.xml");
    expect(existsSync(path.join(stagedDir, "brand/image-features/telephony-defaults"))).toBe(false);
    const imageFeaturesMk = readFileSync(path.join(stagedDir, "brand/image-features/product.mk"), "utf8");
    expect(imageFeaturesMk).toContain("PRODUCT_PACKAGES += AlphaImageCapabilityOverlay");
    expect(imageFeaturesMk).not.toContain("alpha_telephony_defaults_dir");
    expect(existsSync(path.join(stagedDir, "launcher-features/core-provisioning/overlay/frameworks/base/core/res/res/values/config.xml"))).toBe(true);
    expect(existsSync(path.join(stagedDir, "native-arm64/libeliza_node.so"))).toBe(true);
    expect(existsSync(path.join(stagedDir, "native-arm64/libold.so"))).toBe(false);
    expect(readFileSync(path.join(stagedDir, "config.fs"), "utf8")).toContain("mode: 0755");

    const updatedProduct = JSON.parse(readFileSync(path.join(stagedDir, "physical-product.json"), "utf8")) as {
      readonly launcher: { readonly apkSha256: string };
    };
    expect(updatedProduct.launcher.apkSha256).toBe(result.headlessCoreSha256);

    const stallionMk = readFileSync(path.join(stagedDir, "alpha_stallion_phone.mk"), "utf8");
    expect(stallionMk).toBe(enrolledProduct);
    expect(imageFeaturesMk).toContain("include vendor/alphaphone/brand/image-features/require-system-updater.mk");
    expect(imageFeaturesMk).toContain("$(call inherit-product, vendor/alphaphone/alpha-next-suite/alpha-suite.mk)");

    const suiteMk = readFileSync(path.join(stagedDir, "alpha-next-suite/alpha-suite.mk"), "utf8");
    expect(suiteMk).toContain("Launcher3QuickStep");
    expect(suiteMk).toContain("branding/branding.mk");
    expect(suiteMk).toContain("native-suite/native-suite.mk");
    expect(suiteMk).toContain("launcher3/launcher3.mk");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_next_suite_dir)/control-bridge/control-bridge.mk)");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_next_suite_dir)/sandboxed-play/sandboxed-play.mk)");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_next_suite_dir)/themes/themes.mk)");
    expect(suiteMk).not.toContain("heliboard.mk");
    expect(existsSync(path.join(stagedDir, "alpha-next-suite/heliboard"))).toBe(false);
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_next_suite_dir)/seedvault/seedvault.mk)");
    expect(suiteMk).not.toContain("overlay/config/config.xml");
    expect(existsSync(path.join(stagedDir, "alpha-next-suite/overlay-config/config.xml"))).toBe(false);
    for (const platformModule of PIXEL_NATIVE_PLATFORM_MODULES) {
      expect(existsSync(path.join(stagedDir, "alpha-next-suite", platformModule, "Android.bp"))).toBe(true);
      expect(existsSync(path.join(stagedDir, "alpha-next-suite", platformModule, `${platformModule}.mk`))).toBe(true);
    }
    const stagedSecureCamera = readFileSync(path.join(stagedDir, "alpha-next-suite", SYSTEMUI_SECURE_CAMERA_OVERLAY_REL), "utf8");
    expect(stagedSecureCamera).toContain(`<string name="config_cameraGesturePackage" translatable="false">${NATIVE_CAMERA_PACKAGE}</string>`);
    expect(stagedSecureCamera).not.toContain(">ai.alphacompute.camera<");

    const rolesConfig = readFileSync(path.join(stagedDir, "alpha-next-suite/roles/res/values/config.xml"), "utf8");
    for (const [roleKey, rolePkg] of [
      ["config_defaultBrowser", "ai.alphacompute.native.browser"],
      ["config_defaultNotes", "ai.alphacompute.native.notes"],
      ["config_defaultDialer", "ai.alphacompute.native.phone"],
      ["config_defaultSms", "ai.alphacompute.native.messages"],
      ["config_systemGallery", "ai.alphacompute.native.photos"],
    ] as const) {
      expect(rolesConfig).toContain(`<string name="${roleKey}" translatable="false">${rolePkg}</string>`);
    }
    expect(rolesConfig).toContain('<bool name="config_enableDefaultNotes">true</bool>');
    const stagedQs = readFileSync(
      path.join(stagedDir, "alpha-next-suite/branding/overlay/frameworks/base/packages/SystemUI/res/values/alpha-quick-settings.xml"),
      "utf8",
    );
    expect(stagedQs).toContain("custom(ai.alphacompute.os.overlay/.AlphaQuickSettingsTileService)");
    expect(stagedQs).not.toContain(",cast,");
    expect(stagedQs).not.toContain(",wallet,");
    expect(stagedQs).not.toContain(",controls,");

    const layout = readFileSync(path.join(stagedDir, "alpha-next-suite/launcher3/partner/res/xml/partner_default_layout.xml"), "utf8");
    expect(layout).not.toContain("ai.alphacompute.native.assistant");
    expect(layout).not.toContain("ai.alphacompute.os.overlay");
    expect(layout).toContain("ai.alphacompute.native.phone");
    expect(layout).toContain("ai.alphacompute.native.messages");
    expect(layout).toContain("ai.alphacompute.native.notes");
    expect(layout).toContain("ai.alphacompute.native.signal");
    expect(layout).toContain("ai.alphacompute.native.browser");
    expect(layout).toContain("ai.alphacompute.os.settings");
    expect(layout).not.toContain('packageName="ai.alphacompute.phone"');
    expect(layout).not.toContain("ThinAppActivity");
    expect((layout.match(/container="-101"/g) ?? []).length).toBe(5);
    expect((layout.match(/<appwidget\b/g) ?? []).length).toBe(4);
    expect(layout).not.toContain("AlphaSearchWidgetProvider");

    const sourceWallpaper = readFileSync(path.join(repoRoot, ALPHA_NEXT_WALLPAPER_SOURCE));
    const stagedWallpaper = readFileSync(path.join(stagedDir, "alpha-next-suite", FRAMEWORK_DEFAULT_WALLPAPER_REL));
    const repoOverlayWallpaper = readFileSync(path.join(repoRoot, "apps/app/aosp", FRAMEWORK_DEFAULT_WALLPAPER_REL));
    const expectedWallpaperSha = createHash("sha256").update(sourceWallpaper).digest("hex");
    expect(stagedWallpaper.equals(sourceWallpaper)).toBe(true);
    expect(repoOverlayWallpaper.equals(sourceWallpaper)).toBe(true);
    expect(result.wallpaperSha256).toBe(expectedWallpaperSha);

    const branding = path.join(stagedDir, "alpha-next-suite/branding");
    const boot = path.join(branding, "generated/bootanimation.zip");
    const make = readFileSync(path.join(branding, "branding.mk"), "utf8");
    const order = execFileSync("make", ["-s", "-f", "-"], {
      cwd: path.dirname(branding), encoding: "utf8",
      input: [
        "TARGET_COPY_OUT_PRODUCT := product",
        "PRODUCT_COPY_FILES := stock:product/media/bootanimation.zip unrelated:product/media/other",
        "include branding/branding.mk",
        "$(info $(PRODUCT_COPY_FILES))",
        "all: ; @:",
      ].join("\n") + "\n",
    });
    expect(order.trim().split(/\s+/).slice(0, 4)).toEqual([
      "branding/generated/bootanimation.zip:product/media/bootanimation.zip",
      "branding/generated/bootanimation.zip:product/media/bootanimation-dark.zip",
      "stock:product/media/bootanimation.zip", "unrelated:product/media/other",
    ]);
    for (const name of ["bootanimation.zip", "bootanimation-dark.zip"]) {
      expect(make).toContain(`generated/bootanimation.zip:$(TARGET_COPY_OUT_PRODUCT)/media/${name}`);
    }
    execFileSync("python3", ["-I", "-B", "-c", [
      "import sys, struct, zipfile",
      "with zipfile.ZipFile(sys.argv[1]) as archive:",
      "    assert all(item.compress_type == zipfile.ZIP_STORED for item in archive.infolist())",
      "    assert archive.read('desc.txt').decode().splitlines() == ['1080 2424 30', 'p 1 0 part0 #0000FF', 'p 0 29 part1 #0000FF']",
      "    for part, count in [('part0', 24), ('part1', 1)]:",
      "        frames = [f'{part}/{i:04d}.png' for i in range(count)]",
      "        assert frames == [name for name in archive.namelist() if name.startswith(part + '/') and name.endswith('.png')]",
      "        assert archive.read(part + '/trim.txt').decode().splitlines() == ['800x480+140+972'] * count",
      "        assert all(struct.unpack('>II', archive.read(name)[16:24]) == (800, 480) for name in frames)",
      "    assert archive.read('part0/0000.png') != archive.read('part0/0023.png') == archive.read('part1/0000.png')",
    ].join("\n"), boot]);

    const stagedDefaultPerms = readFileSync(
      path.join(stagedDir, "alpha-next-suite/native-suite/default-permissions-alpha-native-suite.xml"),
      "utf8",
    );
    expect(stagedDefaultPerms).toContain('<exception package="ai.alphacompute.native.files">');
    expect(stagedDefaultPerms).toContain('<exception package="ai.alphacompute.os.overlay">');
    expect(stagedDefaultPerms).toContain('<exception package="ai.alphacompute.os.settings">');
    expect(stagedDefaultPerms).not.toContain('fixed="true"');
    expect(stagedDefaultPerms).not.toContain("REQUEST_INSTALL_PACKAGES");

    const suiteManifest = JSON.parse(readFileSync(result.suiteManifestFile, "utf8")) as {
      readonly launcherForegroundPatch: string;
      readonly launcherNoBouncePatch: string;
      readonly launcherHotseatPatch: string;
      readonly launcherHiddenHandlePatch: string;
      readonly firstKeyboardPatch: string;
      readonly nativeAppOpsPatch: string;
      readonly provisionOobePatch: string;
      readonly provisionPrivappPatch: string;
      readonly cameraGesturePackage: string;
      readonly platformModules: readonly string[];
      readonly bootAnimationSha256: string;
      readonly wallpaper: {
        readonly source: string;
        readonly overlayDrawable: string;
        readonly sha256: string;
        readonly width: number;
        readonly height: number;
      };
    };
    expect(suiteManifest.launcherNoBouncePatch).toBe("skipped");
    expect(suiteManifest.launcherForegroundPatch).toBe("skipped");
    expect(suiteManifest.launcherHotseatPatch).toBe("skipped");
    expect(suiteManifest.launcherHiddenHandlePatch).toBe("skipped");
    expect(suiteManifest.firstKeyboardPatch).toBe("skipped");
    expect(suiteManifest.nativeAppOpsPatch).toBe("skipped");
    expect(suiteManifest.provisionOobePatch).toBe("skipped");
    expect(suiteManifest.provisionPrivappPatch).toBe("skipped");
    expect(suiteManifest.cameraGesturePackage).toBe(NATIVE_CAMERA_PACKAGE);
    expect(suiteManifest.platformModules).toEqual([...PIXEL_NATIVE_PLATFORM_MODULES]);
    expect(result.bootAnimationSha256).toBe(suiteManifest.bootAnimationSha256);
    expect(suiteManifest.bootAnimationSha256).toBe(createHash("sha256").update(readFileSync(boot)).digest("hex"));
    expect(suiteManifest.wallpaper).toMatchObject({
      source: ALPHA_NEXT_WALLPAPER_SOURCE,
      overlayDrawable: FRAMEWORK_DEFAULT_WALLPAPER_REL,
      sha256: expectedWallpaperSha,
      width: 1080,
      height: 2424,
    });
  });

  it("rewrites SystemUI secure-camera gesture package to native Alpha Camera and rejects missing keys", () => {
    const baseXml = '<?xml version="1.0" encoding="utf-8"?>\n<resources><string name="config_cameraGesturePackage" translatable="false">ai.alphacompute.camera</string></resources>\n';
    const rewritten = renderNativeSecureCameraOverlay(baseXml);
    expect(rewritten).toContain(`<string name="config_cameraGesturePackage" translatable="false">${NATIVE_CAMERA_PACKAGE}</string>`);
    expect(rewritten).not.toContain(">ai.alphacompute.camera<");
    expect(() => renderNativeSecureCameraOverlay("<resources />")).toThrow(/config_cameraGesturePackage/);
  });

  it("refuses a control-bridge that requests INTERNET or a sandboxed-play holding a binary before staging", () => {
    const root = makeTemp("alpha-platform-modules-");
    const signerSha256 = (JSON.parse(readFileSync(path.join(repoRoot, "apps/app/aosp/signing/release-signer.json"), "utf8")) as { readonly signerSha256: string }).signerSha256;
    const controlBridge = path.join(root, "control-bridge");
    const sandboxedPlay = path.join(root, "sandboxed-play");
    cpSync(path.join(repoRoot, "apps/app/aosp/control-bridge"), controlBridge, { recursive: true });
    cpSync(path.join(repoRoot, "apps/app/aosp/sandboxed-play"), sandboxedPlay, { recursive: true });
    expect(checkPlatformModule("control-bridge", controlBridge, signerSha256).problems).toEqual([]);
    expect(checkPlatformModule("sandboxed-play", sandboxedPlay, signerSha256).problems).toEqual([]);
    const manifest = path.join(controlBridge, "AndroidManifest.xml");
    writeFileSync(manifest, readFileSync(manifest, "utf8").replace("</manifest>", '<uses-permission android:name="android.permission.INTERNET" /></manifest>'));
    writeFileSync(path.join(sandboxedPlay, "GmsCore.apk"), "");
    expect(checkPlatformModule("control-bridge", controlBridge, signerSha256).problems).toEqual(["control-bridge manifest must not request INTERNET"]);
    expect(checkPlatformModule("sandboxed-play", sandboxedPlay, signerSha256).problems)
      .toEqual([`sandboxed-play must not contain binary artifact ${path.join(sandboxedPlay, "GmsCore.apk")}`]);

    const heliboard = path.join(root, "heliboard");
    const seedvault = path.join(root, "seedvault");
    cpSync(path.join(repoRoot, "apps/app/aosp/heliboard"), heliboard, { recursive: true });
    cpSync(path.join(repoRoot, "apps/app/aosp/seedvault"), seedvault, { recursive: true });
    expect(checkPlatformModule("heliboard", heliboard, signerSha256).problems).toEqual([]);
    expect(checkPlatformModule("seedvault", seedvault, signerSha256).problems).toEqual([]);
    writeFileSync(path.join(heliboard, "HeliBoard.apk"), "");
    expect(checkPlatformModule("heliboard", heliboard, signerSha256).problems)
      .toEqual([`heliboard must not contain binary artifact ${path.join(heliboard, "HeliBoard.apk")}`]);
    writeFileSync(path.join(seedvault, "Seedvault.apk"), "");
    expect(checkPlatformModule("seedvault", seedvault, signerSha256).problems)
      .toEqual([`seedvault must not contain binary artifact ${path.join(seedvault, "Seedvault.apk")}`]);
  });

  it("curates the 5-column Launcher3 hotseat, pre-placed native widgets, top-down page 0 layout, disabled discovery bounce, and Ink Dark framework defaults", () => {
    const partnerGridConfig = readFileSync(
      path.join(repoRoot, "apps/app/aosp/launcher3/partner/res/values/config.xml"),
      "utf8",
    );
    expect(partnerGridConfig).toContain('<integer name="grid_num_rows">5</integer>');
    expect(partnerGridConfig).toContain('<integer name="grid_num_columns">5</integer>');

    const baseXml = readFileSync(path.join(repoRoot, "apps/app/aosp/launcher3/partner/res/xml/partner_default_layout.xml"), "utf8");
    expect(() => rewritePartnerLayoutForNative("<favorites/>")).toThrow(/Alpha Home/);
    expect(() => rewritePartnerLayoutForNative(baseXml.replace("nativeapp.phone.PhoneActivity", "Launcher"))).toThrow(/native.phone/);
    const rewritten = rewritePartnerLayoutForNative(baseXml);
    const parseAttrs = (tag: string): Readonly<Record<string, string>> => {
      const attrs: Record<string, string> = {};
      for (const match of tag.matchAll(/(\w+)="([^"]*)"/g)) {
        const key = match[1];
        const value = match[2];
        if (key !== undefined && value !== undefined) attrs[key] = value;
      }
      return attrs;
    };
    const favorites = [...rewritten.matchAll(/<favorite\b[^>]*\/>/g)].map((m) => parseAttrs(m[0]));
    const widgets = [...rewritten.matchAll(/<appwidget\b[^>]*\/>/g)].map((m) => parseAttrs(m[0]));

    expect(favorites).toHaveLength(19);
    expect(widgets).toHaveLength(4);

    const hotseat = favorites
      .filter((entry) => entry.container === "-101")
      .sort((a, b) => Number(a.screen) - Number(b.screen));
    expect(hotseat.map((entry) => [entry.screen, entry.x, entry.y, entry.packageName])).toEqual([
      ["0", "0", "0", "ai.alphacompute.native.phone"],
      ["1", "1", "0", "ai.alphacompute.native.messages"],
      ["2", "2", "0", "ai.alphacompute.native.browser"],
      ["3", "3", "0", "ai.alphacompute.native.signal"],
      ["4", "4", "0", "ai.alphacompute.native.camera"],
    ]);

    expect(widgets.map((entry) => [entry.screen, entry.x, entry.y, entry.spanX, entry.spanY, entry.className])).toEqual([
      ["0", "0", "0", "5", "1", "ai.alphacompute.alphaphone.widget.AlphaDayWidgetProvider"],
      ["0", "0", "1", "5", "1", "ai.alphacompute.alphaphone.widget.AlphaCommsWidgetProvider"],
      ["0", "0", "2", "5", "1", "ai.alphacompute.alphaphone.widget.AlphaMailWidgetProvider"],
      ["1", "0", "0", "5", "1", "ai.alphacompute.alphaphone.widget.AlphaClockWidgetProvider"],
    ]);

    const occupied = new Set<string>();
    for (const widget of widgets) {
      const s = Number(widget.screen);
      const x0 = Number(widget.x);
      const y0 = Number(widget.y);
      const sx = Number(widget.spanX);
      const sy = Number(widget.spanY);
      expect(x0 + sx).toBeLessThanOrEqual(5);
      expect(y0 + sy).toBeLessThanOrEqual(5);
      for (let dx = 0; dx < sx; dx += 1) {
        for (let dy = 0; dy < sy; dy += 1) {
          const cell = `${s}:${x0 + dx}:${y0 + dy}`;
          expect(occupied.has(cell)).toBe(false);
          occupied.add(cell);
        }
      }
    }
    for (const fav of favorites.filter((entry) => entry.container !== "-101")) {
      const cell = `${fav.screen}:${fav.x}:${fav.y}`;
      expect(occupied.has(cell)).toBe(false);
      occupied.add(cell);
    }
    for (let col = 0; col < 5; col += 1) {
      for (let row = 0; row < 5; row += 1) {
        expect(occupied.has(`0:${col}:${row}`)).toBe(row !== 4 || col !== 4);
        expect(occupied.has(`1:${col}:${row}`)).toBe(row < 2);
      }
    }

    const page0Apps = favorites
      .filter((entry) => entry.container !== "-101" && entry.screen === "0")
      .map((entry) => [entry.y, entry.x, entry.packageName]);
    expect(page0Apps).toEqual([
      ["3", "0", "ai.alphacompute.native.notes"],
      ["3", "1", "ai.alphacompute.native.calendar"],
      ["3", "2", "ai.alphacompute.native.inbox"],
      ["3", "3", "ai.alphacompute.native.maps"],
      ["3", "4", "ai.alphacompute.native.photos"],
      ["4", "0", "ai.alphacompute.native.telegram"],
      ["4", "1", "ai.alphacompute.native.slack"],
      ["4", "2", "ai.alphacompute.native.clock"],
      ["4", "3", "ai.alphacompute.os.settings"],
    ]);

    const page1Apps = favorites
      .filter((entry) => entry.container !== "-101" && entry.screen === "1")
      .map((entry) => [entry.y, entry.x, entry.packageName]);
    expect(page1Apps).toEqual([
      ["1", "0", "ai.alphacompute.native.reminders"],
      ["1", "1", "ai.alphacompute.native.files"],
      ["1", "2", "ai.alphacompute.native.workflows"],
      ["1", "3", "ai.alphacompute.native.wallet"],
      ["1", "4", "ai.alphacompute.native.contacts"],
    ]);

    const page2Apps = favorites
      .filter((entry) => entry.container !== "-101" && entry.screen === "2")
      .map((entry) => [entry.y, entry.x, entry.packageName]);
    expect(page2Apps).toEqual([]);

    const launcherOverlayConfig = readFileSync(
      path.join(repoRoot, "apps/app/aosp/launcher3/overlay/res/values/config.xml"),
      "utf8",
    );
    expect(launcherOverlayConfig).toContain('<bool name="config_alpha_qsb_ask_bar">false</bool>');

    const launcherHotseatDimens = readFileSync(
      path.join(repoRoot, "apps/app/aosp/launcher3/overlay/res/values/alpha_hotseat_dimens.xml"),
      "utf8",
    );
    expect(launcherHotseatDimens).toContain('<item name="hotseat_qsb_space_default" type="dimen" format="float">24</item>');
    expect(launcherHotseatDimens).not.toMatch(/hotseat_qsb_space_default[^>]*>[^<]*dp</);

    const frameworkConfig = readFileSync(
      path.join(repoRoot, "apps/app/aosp/branding/overlay/frameworks/base/core/res/res/values/config.xml"),
      "utf8",
    );
    expect(frameworkConfig).toContain('<string name="default_wallpaper_component" translatable="false">@null</string>');

    const frameworkColors = readFileSync(
      path.join(repoRoot, "apps/app/aosp/branding/overlay/frameworks/base/core/res/res/values/colors.xml"),
      "utf8",
    );
    expect(frameworkColors).toContain('<color name="background_device_default_dark">#000000</color>');
    expect(frameworkColors).toContain('<color name="surface_dark">#0B0B0B</color>');
    expect(frameworkColors).toContain('<color name="surface_header_dark">#151515</color>');
    expect(frameworkColors).toContain('<color name="surface_variant_dark">#262626</color>');
    expect(frameworkColors).toContain('<color name="accent_device_default_dark">#8A93FF</color>');
    expect(frameworkColors).not.toContain("#121218");
    expect(frameworkColors).not.toContain("#16161E");
    expect(frameworkColors).not.toContain("#24242E");
  });

  it("refuses missing or corrupted default wallpaper PNGs when staging", () => {
    const missingRoot = makeTemp("alpha-wallpaper-missing-");
    const outDir = makeTemp("alpha-wallpaper-out-");
    expect(() => stageDefaultWallpaper(missingRoot, outDir)).toThrow(/Missing Alpha NEXT default wallpaper PNG/);

    const corruptRoot = makeTemp("alpha-wallpaper-corrupt-");
    const corruptFile = path.join(corruptRoot, ALPHA_NEXT_WALLPAPER_SOURCE);
    mkdirSync(path.dirname(corruptFile), { recursive: true });
    writeFileSync(corruptFile, "not-a-valid-png");
    expect(() => stageDefaultWallpaper(corruptRoot, outDir)).toThrow(/Invalid PNG header/);
  });

  // spec/app/image/index.md, "Story: Stage Alpha into an image"
  it.each([
    ["ai.alphacompute.native.browser", "ai.alphacompute.native.clock", 42, /package/i],
    ["ai.alphacompute.native.browser", "ai.alphacompute.native.browser", 41, /versionCode/],
    [coreId, "ai.alphacompute.native.clock", 42, /package/i],
    [coreId, coreId, 41, /versionCode/],
  ] as const)("refuses a signed %s slot carrying %s v%i before changing the stage", (slot, actual, code, reason) => {
    const { stagedDir, suiteDir, tools } = prepareStageFixture("alpha-native-identity-", {
      manifest: (id) => id === slot ? badging(actual, code) : badging(id, 42),
    });
    writeFileSync(path.join(suiteDir, "build-manifest.json"), JSON.stringify({ requestedVersionCode: "42" }));
    expect(() => stagePixelNativeSuite({ repoRoot, stagedDir, suiteApksDir: suiteDir, ...tools })).toThrow(reason);
    expect(readFileSync(path.join(stagedDir, "Launcher.apk"), "utf8")).toBe("monolith-apk");
    expect(existsSync(path.join(stagedDir, "alpha-next-suite"))).toBe(false);
  });

  // spec/app/image/index.md, "The native Pixel build keeps each admitted app intact through signing"
  it.each([coreId, "ai.alphacompute.native.browser"])("rejects an old %s when the release used the default version", (slot) => {
    const { stagedDir, suiteDir, tools } = prepareStageFixture("alpha-native-default-version-", {
      manifest: (id) => badging(id, id === slot ? 41 : 42),
    });
    writeFileSync(path.join(suiteDir, "build-manifest.json"), JSON.stringify({ requestedVersionCode: "", resolvedVersion: "42" }));
    expect(() => stagePixelNativeSuite({ repoRoot, stagedDir, suiteApksDir: suiteDir, purpose: "release", ...tools })).toThrow(/versionCode 41/);
    expect(readFileSync(path.join(stagedDir, "Launcher.apk"), "utf8")).toBe("monolith-apk");
    expect(existsSync(path.join(stagedDir, "alpha-next-suite"))).toBe(false);
  });

  // spec/app/image/index.md, "The native Pixel build keeps each admitted app intact through signing"
  it("requires a valid resolved suite version for release before replacing the launcher", () => {
    const { stagedDir, suiteDir, tools } = prepareStageFixture("alpha-native-signed-version-", {
      manifest: (id) => badging(id, 42),
    });
    const manifest = path.join(suiteDir, "build-manifest.json");
    const stage = () => stagePixelNativeSuite({ repoRoot, stagedDir, suiteApksDir: suiteDir, purpose: "release", ...tools });
    expect(stage).toThrow(/Missing suite build manifest/);
    for (const resolvedVersion of [undefined, "", "042", "2100000001", 42]) {
      writeFileSync(manifest, JSON.stringify({ requestedVersionCode: "", resolvedVersion }));
      expect(stage).toThrow(/Invalid resolvedVersion/);
    }
    for (const requestedVersionCode of [undefined, null, "41"]) {
      writeFileSync(manifest, JSON.stringify({ requestedVersionCode, resolvedVersion: "42" }));
      expect(stage).toThrow(/versions disagree/);
    }
    expect(readFileSync(path.join(stagedDir, "Launcher.apk"), "utf8")).toBe("monolith-apk");
    expect(existsSync(path.join(stagedDir, "alpha-next-suite"))).toBe(false);
    writeFileSync(manifest, JSON.stringify({ requestedVersionCode: "", resolvedVersion: "42" }));
    expect(stage().nativeApkCount).toBe(21);
  });

  // spec/app/image/index.md, "Story: Stage Alpha into an image"
  it("validates the requested version on the resolved native filename and keeps the original digest", () => {
    const { stagedDir, suiteDir, tools, digests } = prepareStageFixture("alpha-native-version-", {
      manifest: (id) => badging(id, 42),
    });
    const source = "alpha-native-browser-release.apk";
    const alias = "AlphaBrowser.apk";
    renameSync(path.join(suiteDir, source), path.join(suiteDir, alias));
    const sums = path.join(suiteDir, "SHA256SUMS.txt");
    writeFileSync(sums, readFileSync(sums, "utf8").replace(source, alias));
    const manifest = path.join(suiteDir, "build-manifest.json");
    const stage = () => stagePixelNativeSuite({ repoRoot, stagedDir, suiteApksDir: suiteDir, ...tools });
    for (const requestedVersionCode of ["0", "2100000001"]) {
      writeFileSync(manifest, JSON.stringify({ requestedVersionCode }));
      expect(stage).toThrow(/Invalid requestedVersionCode/);
    }
    writeFileSync(manifest, JSON.stringify({ requestedVersionCode: "42" }));
    expect(stage().suiteChecksums).toContain(`${digests.get(source)}  ${alias}`);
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

  // spec/app/image/index.md, "Story: Stage Alpha into an image"
  it.each(["ai.alphacompute.native.assistant", "ai.alphacompute.os.overlay"])("rejects a stale %s launcher before staging", slot => {
    const { stagedDir, suiteDir, tools } = prepareStageFixture("alpha-native-icon-", {
      manifest: id => badging(id, 42) + (id === slot ? "launchable-activity: name='OldLauncher'\n" : ""),
    });
    expect(() => stagePixelNativeSuite({ repoRoot, stagedDir, suiteApksDir: suiteDir, ...tools })).toThrow(/launcher icon/);
    expect(existsSync(path.join(stagedDir, "alpha-next-suite"))).toBe(false);
  });

  it("rejects tampered SHA256SUMS.txt entries and unsafe paths", () => {
    expect(() => parseSuiteChecksums(`${"a".repeat(64)}  ../escape.apk\n`)).toThrow(/Invalid suite checksum entry/);
    expect(() => parseSuiteChecksums("")).toThrow(/empty/);
  });

  it("rewrites partner_default_layout.xml cleanly and validates pixel-release --native-ui flags", async () => {
    const rewritten = rewritePartnerLayoutForNative(
      readFileSync(path.join(repoRoot, "apps/app/aosp/launcher3/partner/res/xml/partner_default_layout.xml"), "utf8"),
    );
    expect(rewritten).not.toContain('packageName="ai.alphacompute.native.assistant"');
    expect(rewritten).not.toContain('packageName="ai.alphacompute.os.overlay"');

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

    const historical = ["pixel-release", "historical", "--signer-provenance", "protected.json", "--commit", "c".repeat(40), "--run", "1", "--attempt", "1"];
    for (const freshInput of [["--native-ui"], ["--purpose", "qualification"], ["--build", "build.json"], ["--delivery", "launcher.json"]]) {
      const result = await runPixelReleaseCli([...historical, ...freshInput]);
      expect(result.code).toBe(1);
      expect(result.output).toContain("requires only protected signer provenance");
    }
  });

  it("verifies and applies digest-pinned branding patches idempotently", () => {
    const screenshotManifest = JSON.parse(
      readFileSync(path.join(repoRoot, "apps/app/aosp/branding/screenshot-action/manifest.json"), "utf8"),
    ) as { readonly patch: string; readonly patchSha256: string };
    const actualPatchSha = createHash("sha256")
      .update(readFileSync(path.join(repoRoot, "apps/app/aosp/branding/screenshot-action", screenshotManifest.patch)))
      .digest("hex");
    expect(actualPatchSha).toBe(screenshotManifest.patchSha256);

    for (const [patchDir, target] of [
      ["disable-discovery-bounce", "src/com/android/launcher3/allapps/DiscoveryBounce.java"],
      ["partner-hotseat-columns", "src/com/android/launcher3/InvariantDeviceProfile.java"],
    ] as const) {
      const launcherPatchDir = path.join(repoRoot, "apps/app/aosp/launcher3/patches", patchDir);
      const launcherManifest = JSON.parse(readFileSync(path.join(launcherPatchDir, "manifest.json"), "utf8")) as {
        readonly project: string;
        readonly patch: string;
        readonly patchSha256: string;
        readonly files: readonly { readonly path: string }[];
      };
      expect(launcherManifest.project).toBe("packages/apps/Launcher3");
      expect(launcherManifest.files.map((row) => row.path)).toEqual([target]);
      expect(createHash("sha256").update(readFileSync(path.join(launcherPatchDir, launcherManifest.patch))).digest("hex"))
        .toBe(launcherManifest.patchSha256);
    }

    const keyboardDir = path.join(repoRoot, "apps/app/aosp/heliboard/patches/first-boot");
    const keyboard = JSON.parse(readFileSync(path.join(keyboardDir, "manifest.json"), "utf8")) as {
      project: string; patch: string; patchSha256: string; files: { path: string }[];
    };
    expect(keyboard.project).toBe("frameworks/base");
    expect(keyboard.files.map((file) => file.path)).toEqual([
      "services/core/java/com/android/server/inputmethod/InputMethodManagerService.java",
    ]);
    expect(createHash("sha256").update(readFileSync(path.join(keyboardDir, keyboard.patch))).digest("hex"))
      .toBe(keyboard.patchSha256);

    const nativeAppOpsDir = path.join(repoRoot, "apps/app/aosp/native-suite/patches/native-appops");
    const nativeAppOpsManifest = JSON.parse(readFileSync(path.join(nativeAppOpsDir, "manifest.json"), "utf8")) as {
      readonly project: string;
      readonly patch: string;
      readonly patchSha256: string;
      readonly files: readonly { readonly path: string }[];
    };
    expect(nativeAppOpsManifest.project).toBe("frameworks/base");
    expect(nativeAppOpsManifest.files.map((row) => row.path)).toEqual([
      "services/core/java/com/android/server/pm/permission/AlphaNativeAppOpsPolicy.java",
      "services/core/java/com/android/server/pm/permission/DefaultPermissionGrantPolicy.java",
    ]);
    expect(createHash("sha256").update(readFileSync(path.join(nativeAppOpsDir, nativeAppOpsManifest.patch))).digest("hex"))
      .toBe(nativeAppOpsManifest.patchSha256);

    const provisionOobeDir = path.join(repoRoot, "apps/app/aosp/native-suite/patches/provision-oobe");
    const provisionOobeManifest = JSON.parse(readFileSync(path.join(provisionOobeDir, "manifest.json"), "utf8")) as {
      readonly project: string;
      readonly patch: string;
      readonly patchSha256: string;
      readonly files: readonly { readonly path: string }[];
    };
    expect(provisionOobeManifest.project).toBe("packages/apps/Provision");
    expect(provisionOobeManifest.files.map((row) => row.path)).toEqual([
      "AndroidManifest.xml",
      "src/com/android/provision/AlphaProvisionOobePolicy.java",
      "src/com/android/provision/DefaultActivity.java",
    ]);
    expect(createHash("sha256").update(readFileSync(path.join(provisionOobeDir, provisionOobeManifest.patch))).digest("hex"))
      .toBe(provisionOobeManifest.patchSha256);

    const provisionPrivappDir = path.join(repoRoot, "apps/app/aosp/native-suite/patches/provision-privapp");
    const provisionPrivappManifest = JSON.parse(readFileSync(path.join(provisionPrivappDir, "manifest.json"), "utf8")) as {
      readonly project: string;
      readonly patch: string;
      readonly patchSha256: string;
      readonly files: readonly { readonly path: string }[];
    };
    expect(provisionPrivappManifest.project).toBe("frameworks/base");
    expect(provisionPrivappManifest.files.map((row) => row.path)).toEqual([
      "data/etc/com.android.provision.xml",
    ]);
    expect(createHash("sha256").update(readFileSync(path.join(provisionPrivappDir, provisionPrivappManifest.patch))).digest("hex"))
      .toBe(provisionPrivappManifest.patchSha256);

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

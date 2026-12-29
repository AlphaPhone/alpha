import bridgePolicy from "../aosp/pixel10a-bridge-sources.json" with { type: "json" };
import { execFileSync, spawn, spawnSync } from "node:child_process";
import { X509Certificate, createPrivateKey, createHash, createPublicKey } from "node:crypto";
import { closeSync, constants, copyFileSync, cpSync, existsSync, mkdirSync, mkdtempSync, openSync, readFileSync, readdirSync as readdir, realpathSync, rmSync, statSync, symlinkSync, truncateSync, writeFileSync } from "node:fs";
import http from "node:http";
import https from "node:https";
import { tmpdir } from "node:os";
import { basename, dirname, join, resolve } from "node:path";
import * as NodeServices from "@effect/platform-node/NodeServices";
import { enrollUpdater, verifyDeviceSource } from "@elizaos/os";
import { Cause, Clock, Effect, Exit, Fiber, Schema } from "effect";
import { TestClock } from "effect/testing";
import { afterEach, describe, expect, it, vi } from "vitest";
import { alphaPrivileged, firstBootGrants, launcherAccess, signerRecordAdmitted } from "../gen/app__image.ts";
import * as Channel from "../gen/release.ts";
import { aosp, otaArguments, place, reviewedFieldUpdater, reviewedPixelEnrollment, reviewedPixelQualification, stageCameraSource, stageKeyboardAndNavigationDefaults, stageStallionVerifiedBoot, writeProductionImageProvisioning, writeTelephonyDefaults } from "../scripts/aosp.ts";
import { inventory, licences } from "../scripts/licences.ts";
import { NATIVE_SUITE_APKS } from "../scripts/native-suite-apks.ts";
import { pixelImagePatches, pixelSourceRequest } from "../scripts/pixel-source.ts";
import {
  type Adb, type ChannelPort, type Observed, type Offer, type OsManifestWire, type ToolsPin, ReleaseRefused, admitPixelTargetFiles, apkUrl, avbMetadata, checkOsChannelStatus, compareUrl, compared, createGithubChannel, custodyProof, kept, launcherLedger, ledger, manifestUrl, osArchiveUrl, osBuildOf,
  osKept, osManifestFacts, osManifestUrl, osPlanOf, osSignedOf, pilotUpdate, pixelSigningRequest, pixelSigningSecrets, prepareRetainedPackager, publishOsRelease, publishRelease, reconcilePublication, readBack, release, withPixelSigningKeys,
} from "../scripts/release.ts";
import * as Os from "../gen/release__os.ts";

const scratches: string[] = [];
afterEach(() => { for (const directory of scratches.splice(0)) rmSync(directory, { recursive: true, force: true }); });
const scratch = () => { const directory = mkdtempSync(join(tmpdir(), "alpha-release-")); scratches.push(directory); return directory; };
const write = (directory: string, name: string, value: unknown) => { const file = join(directory, name); writeFileSync(file, `${JSON.stringify(value, null, 2)}\n`); return file; };
const digest = (seed: string) => createHash("sha256").update(seed).digest("hex");
const digestOf = (bytes: Uint8Array | undefined) => createHash("sha256").update(bytes ?? new Uint8Array()).digest("hex");

/** What a `pnpm aosp` command answered: its result, or the tag and words of the failure it ended with. */
async function run(...argv: string[]) {
  const exit = await Effect.runPromiseExit(aosp(argv));
  if (Exit.isSuccess(exit)) return { ok: true as const, value: exit.value as Record<string, unknown> };
  const failure = Cause.squash(exit.cause) as { _tag?: string; message?: string; reason?: string; problems?: readonly string[] };
  return { ok: false as const, tag: failure._tag, said: failure.reason ?? failure.message ?? "", problems: failure.problems };
}

it('checks the protected stable release record against the previous Pixel build (spec/release/os.md, "Story: Publish a signed OS update")', async () => {
  const directory = scratch();
  const rows = [["vbmeta", 0], ["vbmeta_system", 1], ["boot", 2], ["vbmeta_vendor", 3], ["init_boot", 4]] as const;
  const candidate = (build: number, patch: string, bootFloor: number) => {
    const fingerprint = "Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/alpha." + build + ".1:user/release-keys";
    const dateUtc = String(1800000000 + build);
    return {
      schema: 1, kind: "aosp-release-compatibility", product: Os.pinned.product, device: Os.pinned.device, channel: "stable",
      build: { fingerprint, dateUtc, securityPatch: patch, vendorSecurityPatch: "2026-10-05" },
      certificates: { releasekey: Os.pinned.certificate },
      artifacts: { signedTargetFiles: { file: "target.zip", sha256: digest("targets" + build) },
        ota: { file: "ota.zip", type: "full", sizeBytes: 42, sha256: digest("ota" + build), incrementalFrom: null } },
      verifiedBoot: { algorithm: "SHA256_RSA4096", publicKeySha256: Os.pinned.avb, chainedPartitions: rows.slice(1).map(([name]) => name),
        images: Object.fromEntries(rows.map(([name]) => [name, digest(name)])),
        rollbackIndexes: rows.map(([partition, location]) => ({ partition, location, index: String(location === 2 ? bootFloor : 1791158400) })) },
      payload: { metadata: { "post-build": fingerprint, "post-timestamp": dateUtc, "post-security-patch-level": patch } },
      problems: [], imageBooted: false, signedUpdateApplied: false, releaseQualified: false, deviceAcceptanceVerified: false,
    };
  };
  const installed = candidate(1, "2026-06-05", 1791158450);
  const prior = write(directory, "installed.json", installed);
  const check = (record: ReturnType<typeof candidate>, ...args: string[]) =>
    run("publication-check", "--candidate", write(directory, "candidate.json", record), ...args);
  expect(await check(installed)).toMatchObject({ ok: true });
  expect(await check(candidate(1, "2026-02-31", 1791158450))).toMatchObject({ ok: false });
  expect(await check(candidate(2, "2026-06-05", 1791158450), "--prior", prior)).toMatchObject({ ok: true });
  expect(await check(candidate(3, "2026-06-05", 1791158449), "--prior", prior)).toMatchObject({ ok: false, said: "A rollback index decreased or disappeared" });
  expect(await check(candidate(4, "2026-05-05", 1791158451), "--prior", prior)).toMatchObject({ ok: false });
  const partial = candidate(5, "2026-06-05", 1791158451);
  partial.verifiedBoot.rollbackIndexes.pop();
  expect(await check(partial)).toMatchObject({ ok: false });
});

const descriptor = (overrides: Record<string, unknown>) => ({
  schemaVersion: 1, brand: "alpha", moduleName: "AlphaPhone", packageName: "ai.alphacompute.alphaphone",
  apkSha256: digest("launcher"), certificateSha256: digest("signer"), ...overrides,
});

const commit = (root: string) => {
  const git = (...args: string[]) => execFileSync("git", ["-c", "user.name=Alpha", "-c", "user.email=alpha@example.invalid", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "-C", root, ...args], { encoding: "utf8" }).trim();
  git("init", "--quiet");
  git("add", ".");
  git("commit", "--quiet", "-m", "Pin source fixture");
  return git("rev-parse", "HEAD");
};

describe("Stage Alpha into an image (spec/app/image/index.md, \"Story: Stage Alpha into an image\")", () => {
  const stage = (...argv: string[]) => run("stage", "--apk", "launcher.apk", "--aosp-source", "aosp", "--output", "staged", ...argv);

  it('verifies the selected Pixel inventory, factory and board/vendor API through the SDK (spec/app/image/index.md, "Story: Stage Alpha into an image")', async () => {
    const directory = scratch();
    const sourceRoot = join(directory, "aosp");
    const put = (root: string, name: string, bytes: string) => {
      const path = join(root, name);
      mkdirSync(dirname(path), { recursive: true });
      writeFileSync(path, bytes);
      return { path: name, sizeBytes: Buffer.byteLength(bytes), sha256: digest(bytes) };
    };
    const board = "build/release/flag_values/cp2a/RELEASE_BOARD_API_LEVEL.textproto";
    const vendor = "vendor/google_devices/stallion/vintf/vendor/manifest.xml";
    const module = "frameworks/base";
    const cameraFile = put(sourceRoot, `${module}/core/Camera.java`, "reviewed camera");
    const audioPath = "services/core/java/com/android/server/audio/AudioService.java";
    const stockAudio = put(sourceRoot, `${module}/${audioPath}`, "stock alarm volume\n");
    const rulesFile = `${module}/tools/aapt2/Android.bp`;
    const addition = `${module}/tools/aapt2/Package.proto`;
    put(sourceRoot, rulesFile, "original");
    const revision = commit(join(sourceRoot, module));
    const overrides = [put(sourceRoot, rulesFile, "approved"), put(sourceRoot, addition, "new file")];
    const contract = write(directory, "camera.json", { schemaVersion: 1, modules: [
      { path: module, commit: revision, files: { "core/Camera.java": cameraFile.sha256 } },
    ] });
    put(sourceRoot, ".repo/manifests/default.xml", "<manifest/>");
    put(sourceRoot, board, 'name: "RELEASE_BOARD_API_LEVEL"\nvalue: { string_value: "202604" }\n');
    const manifest = { commit: commit(join(sourceRoot, ".repo/manifests")), tag: "android-17", tagObject: "1".repeat(40),
      configuration: [put(sourceRoot, ".repo/manifest.xml", "<manifest/>"), put(sourceRoot, ".repo/project.list", `build/release\n${module}\n`)] };
    const device = { codename: "stallion", androidRelease: "17" };
    const vendorFile = put(sourceRoot, vendor, "<manifest><sepolicy><version>202604</version></sepolicy></manifest>");
    const factory = put(directory, "factory.zip", "fixture factory");
    const inventory = write(directory, "inventory.json", { schema: 1, target: "pixel10a", device, manifest,
      factory: { filename: factory.path, ...factory }, projects: [{ path: "build/release", commit: commit(join(sourceRoot, "build/release")) }, { path: module, commit: revision }],
      developmentOnly: false, releaseQualified: false, overrides, ignoredInputs: [], generated: { root: "vendor/google_devices/stallion", files: [vendorFile] } });
    const inventorySha256 = digestOf(readFileSync(inventory));
    const catalog = write(directory, "aosp.lock.json", { schemaVersion: 1, profiles: { pixel10a: { kind: "physical", manifest, targets: ["pixel10a"],
      sourceInventory: { path: "inventory.json", sha256: inventorySha256 }, device: { ...device, sourceTarget: "pixel10a", vendorApiLevel: "202604" } } } });
    const review = { catalog, catalogSha256: digestOf(readFileSync(catalog)), inventorySha256, releaseConfig: "cp2a", codename: "stallion" };
    const patchedAudio = put(sourceRoot, stockAudio.path, "reviewed alarm volume\n");
    const patch = execFileSync("git", ["-C", join(sourceRoot, module), "diff", "--", audioPath]);
    const patchFile = join(directory, "alarm.patch");
    writeFileSync(patchFile, patch);
    const manifestFile = write(directory, "alarm.json", { schema: 1, project: module, revision,
      baselineLockSha256: inventorySha256, patch: "alarm.patch", patchSha256: digestOf(patch),
      files: [{ path: audioPath, beforeSha256: stockAudio.sha256, afterSha256: patchedAudio.sha256 }] });
    const policyPath = "services/core/java/com/android/server/pm/permission/AlphaSharedStoragePolicy.java";
    const addedPolicy = put(sourceRoot, `${module}/${policyPath}`, "final class AlphaSharedStoragePolicy {}\n");
    const policyPatch = Buffer.from(`--- /dev/null\n+++ b/${policyPath}\n@@ -0,0 +1 @@\n+final class AlphaSharedStoragePolicy {}\n`, "utf8");
    const policyPatchFile = join(directory, "shared-storage.patch");
    writeFileSync(policyPatchFile, policyPatch);
    const policyManifestFile = write(directory, "shared-storage.json", { schema: 1, project: module, revision,
      baselineLockSha256: inventorySha256, patch: "shared-storage.patch", patchSha256: digestOf(policyPatch),
      files: [{ path: policyPath, beforeSha256: null, afterSha256: addedPolicy.sha256 }] });
    const inputs = { sourceRoot, factory: join(directory, factory.path),
      patches: [
        { name: "alarm", manifestFile, manifestSha256: digestOf(readFileSync(manifestFile)), patchFile },
        { name: "shared-storage", manifestFile: policyManifestFile, manifestSha256: digestOf(readFileSync(policyManifestFile)), patchFile: policyPatchFile },
      ] };
    const request = pixelSourceRequest(inputs, review);
    const checked = await Effect.runPromise(verifyDeviceSource(request));
    expect([checked.reference.sha256, checked.state.lock.digest, checked.state.verdict, checked.problems]).toEqual([review.catalogSha256, inventorySha256, "Match", []]);
    const camera = (file = inventory) => Effect.runPromise(stageCameraSource(request, { inventory: file, contract }).pipe(Effect.provide(NodeServices.layer)));
    const admittedCamera = await camera();
    expect(admittedCamera.source.tag).toBe("CameraSourceVerified");
    expect(admittedCamera.reviewedOverrides).toContainEqual(patchedAudio);
    expect(admittedCamera.reviewedOverrides).toContainEqual(addedPolicy);
    const protectedContract = write(directory, "camera-with-pinned-audio.json", { schemaVersion: 1, modules: [
      { path: module, commit: revision, files: { "core/Camera.java": cameraFile.sha256, [audioPath]: stockAudio.sha256 } },
    ] });
    await expect(Effect.runPromise(stageCameraSource(request, { inventory, contract: protectedContract }).pipe(Effect.provide(NodeServices.layer))))
      .rejects.toThrow(/source bytes .* differ/);
    put(sourceRoot, addedPolicy.path, "tampered policy\n");
    await expect(camera()).rejects.toThrow(/image source differs/);
    put(sourceRoot, addedPolicy.path, "final class AlphaSharedStoragePolicy {}\n");
    put(sourceRoot, stockAudio.path, "unreviewed alarm volume\n");
    await expect(camera()).rejects.toThrow(/image source differs/);
    put(sourceRoot, stockAudio.path, "reviewed alarm volume\n");
    await expect(camera(write(directory, "unreviewed.json", { overrides }))).rejects.toThrow(/override inventory differs/);
    put(sourceRoot, rulesFile, "tampered");
    await expect(camera()).rejects.toThrow(/image source differs/);
    put(sourceRoot, rulesFile, "approved");
    const stray = put(sourceRoot, `${module}/tools/aapt2/stray.cpp`, "extra");
    await expect(camera()).rejects.toThrow(/image source differs/);
    rmSync(join(sourceRoot, stray.path));
    expect(() => pixelSourceRequest(inputs, { ...review, inventorySha256: review.catalogSha256 })).toThrow("inventory");
    expect(() => pixelSourceRequest(inputs, { ...review, catalog: inventory })).toThrow("catalog");
    put(sourceRoot, board, 'name: "RELEASE_BOARD_API_LEVEL"\nvalue: { string_value: "202504" }\n');
    put(sourceRoot, vendor, "<manifest><sepolicy><version>202504</version></sepolicy></manifest>");
    expect((await Effect.runPromise(verifyDeviceSource(request))).problems).toEqual(expect.arrayContaining(["BoardApiDiffers", "VintfApiDiffers"]));
    const production = await run("source-request", "--aosp-source", sourceRoot, "--factory-image", inputs.factory);
    expect(production).toMatchObject({ ok: true, value: { profile: { name: "pixel10a", file: place("@elizaos/os/aosp/aosp.lock.json") },
      boardConfiguration: board, vendorManifest: vendor,
      patches: [{ name: "soong-app-native" }, { name: "recovery-postinstall-snapshots" },
        { name: "alpha-alarm-volume" }, { name: "alpha-shared-storage" },
        { name: "alpha-usb-debugging" }, { name: "alpha-stallion-verified-boot" }, { name: "alpha-launcher3-home-priority" },
        { name: "alpha-launcher3-home-back-only" },
        { name: "alpha-latinime-default-theme" }, { name: "alpha-gesture-navigation" },
        { name: "alpha-screenshot-action" }] } });
  });

  it('pins alpha-shared-storage cleanly for Pixel images without overlapping secure camera or other reviewed patches (spec/app/image/index.md, "A stage puts the launcher into the Cuttlefish phone or the Pixel 10a, as a development or a production build, with the listener and source patches it names")', () => {
    const patches = pixelImagePatches();
    const shared = patches.find((entry) => entry.name === "alpha-shared-storage");
    expect(shared).toBeDefined();
    if (shared === undefined) return;
    const releasePin = JSON.parse(readFileSync(place("aosp/pixel10a-release.json"), "utf8")) as { sourceLock: { sha256: string } };
    const cameraContract = JSON.parse(readFileSync(place("@elizaos/os/aosp/sources/secure-camera.json"), "utf8")) as {
      modules: { path: string; files: Record<string, string> }[];
    };
    const protectedCameraFiles = new Set(cameraContract.modules.flatMap((entry) => Object.keys(entry.files).map((file) => `${entry.path}/${file}`)));
    const seenPaths = new Set<string>();
    for (const entry of patches) {
      const manifestBytes = readFileSync(entry.manifestFile);
      expect(digestOf(manifestBytes)).toBe(entry.manifestSha256);
      const manifest = JSON.parse(manifestBytes.toString("utf8")) as {
        project: string; baselineLockSha256: string; patch: string; patchSha256: string;
        files: { path: string; beforeSha256: string | null; afterSha256: string }[];
      };
      expect(basename(entry.patchFile)).toBe(manifest.patch);
      expect(digestOf(readFileSync(entry.patchFile))).toBe(manifest.patchSha256);
      for (const file of manifest.files) {
        const scoped = `${manifest.project}/${file.path}`;
        expect(seenPaths.has(scoped)).toBe(false);
        expect(protectedCameraFiles.has(scoped)).toBe(false);
        seenPaths.add(scoped);
      }
    }
    const manifest = JSON.parse(readFileSync(shared.manifestFile, "utf8")) as {
      project: string; revision: string; baselineLockSha256: string;
      files: { path: string; beforeSha256: string | null; afterSha256: string }[];
    };
    expect(manifest.project).toBe("frameworks/base");
    expect(manifest.baselineLockSha256).toBe(releasePin.sourceLock.sha256);
    expect(manifest.files.map((row) => ({ path: row.path, isNew: row.beforeSha256 === null }))).toEqual([
      { path: "services/core/java/com/android/server/pm/permission/AlphaSharedStoragePolicy.java", isNew: true },
      { path: "services/core/java/com/android/server/pm/permission/DefaultPermissionGrantPolicy.java", isNew: false },
    ]);
    const patchText = readFileSync(shared.patchFile, "utf8");
    expect(patchText).toContain('static final String PACKAGE = "ai.alphacompute.alphaphone";');
    expect(patchText).toContain('static final String GRANTED_SETTING = "alpha_shared_storage_default_granted";');
    expect(patchText).toContain("AppOpsManager.OPSTR_MANAGE_EXTERNAL_STORAGE");
    expect(patchText).toContain("AppOpsManager.MODE_ALLOWED");
    expect(patchText).toContain("mode != android.app.AppOpsManager.MODE_DEFAULT");
    expect(patchText).toContain("policy.getDeviceOwnerComponentOnAnyUser() != null");
    expect(patchText).toContain("policy.isOrganizationOwnedDeviceWithManagedProfile()");
    expect(patchText).toContain("Intent.ACTION_BOOT_COMPLETED");
    expect(patchText).not.toContain("MANAGE_APP_OPS_MODES");
    const provisionScript = readFileSync(resolve(place("."), "../../infra/pixel-release/image/provision.sh"), "utf8");
    expect(provisionScript).toContain("row[key] === null ? !existsSync(file)");
  });

  it('stages Alpha\'s dark keyboard overlay and gesture navigation default into every image, with the LatinIME default-theme patch for Pixel images (spec/app/image/index.md, "A stage puts the launcher into the Cuttlefish phone or the Pixel 10a, as a development or a production build, with the listener and source patches it names")', () => {
    const latinIme = pixelImagePatches().find((entry) => entry.name === "alpha-latinime-default-theme");
    expect(latinIme).toBeDefined();
    if (latinIme !== undefined) {
      const releasePin = JSON.parse(readFileSync(place("aosp/pixel10a-release.json"), "utf8")) as { sourceLock: { sha256: string } };
      const kbManifest = JSON.parse(readFileSync(latinIme.manifestFile, "utf8")) as {
        project: string; revision: string; baselineLockSha256: string;
        files: { path: string; beforeSha256: string | null; afterSha256: string }[];
      };
      expect(kbManifest.project).toBe("packages/inputmethods/LatinIME");
      expect(kbManifest.baselineLockSha256).toBe(releasePin.sourceLock.sha256);
      expect(kbManifest.files.map((row) => row.path)).toEqual([
        "java/res/values/config.xml",
        "java/src/com/android/inputmethod/keyboard/KeyboardTheme.java",
        "java/src/com/android/inputmethod/keyboard/AlphaKeyboardTheme.java",
        "java/src/com/android/inputmethod/latin/utils/ImportantNoticeUtils.java",
        "java/src/com/android/inputmethod/latin/LatinIME.java",
      ]);
      const kbPatchText = readFileSync(latinIme.patchFile, "utf8");
      expect(kbPatchText).toContain("config_default_keyboard_theme");
      expect(kbPatchText).toContain("!prefs.contains(LXX_KEYBOARD_THEME_KEY) && !prefs.contains(KLP_KEYBOARD_THEME_KEY)");
    }
    const kbFeatures = scratch();
    writeFileSync(join(kbFeatures, "product.mk"), "");
    stageKeyboardAndNavigationDefaults(kbFeatures);
    const kbMk = readFileSync(join(kbFeatures, "product.mk"), "utf8");
    expect(kbMk).toContain("PRODUCT_PACKAGE_OVERLAYS += $(alpha_keyboard_overlay_dir)");
    expect(kbMk).toContain("PRODUCT_ENFORCE_RRO_EXCLUDED_OVERLAYS += $(alpha_keyboard_overlay_dir)");
    expect(kbMk).toContain("PRODUCT_PRODUCT_PROPERTIES += ro.boot.vendor.overlay.theme?=com.android.internal.systemui.navbar.gestural");
    const kbXml = readFileSync(join(kbFeatures, "keyboard-overlay/packages/inputmethods/LatinIME/java/res/values/alpha-keyboard.xml"), "utf8");
    expect(kbXml).toContain('<integer name="config_default_keyboard_theme">4</integer>');
    expect(kbXml).toContain('<string name="important_notice_suggest_contact_names" translatable="false"></string>');
    expect(kbXml).toContain('<color name="key_background_lxx_dark">#101010</color>');
    expect(existsSync(join(kbFeatures, "keyboard-overlay/packages/inputmethods/LatinIME/java/res/drawable/btn_keyboard_spacebar_lxx_dark.xml"))).toBe(true);
    expect(kbMk).toContain("PRODUCT_PACKAGE_OVERLAYS += $(alpha_navigation_overlay_dir)");
    expect(kbMk).toContain("PRODUCT_ENFORCE_RRO_EXCLUDED_OVERLAYS += $(alpha_navigation_overlay_dir)");
    const navL3Xml = readFileSync(join(kbFeatures, "navigation-overlay/packages/apps/Launcher3/res/values/alpha-home-back-only.xml"), "utf8");
    expect(navL3Xml).toContain('<bool name="config_alpha_home_back_only">true</bool>');
    const navSysUiXml = readFileSync(join(kbFeatures, "navigation-overlay/frameworks/base/packages/SystemUI/res/values/alpha-navigation.xml"), "utf8");
    expect(navSysUiXml).toContain('<color name="navigation_bar_home_handle_dark_color">#00000000</color>');
    expect(navSysUiXml).toContain('<color name="navigation_bar_home_handle_light_color">#00000000</color>');
    expect(navSysUiXml).toContain('<bool name="config_alpha_screenshot_action_enabled">true</bool>');
    const screenshotAction = pixelImagePatches().find((entry) => entry.name === "alpha-screenshot-action");
    expect(screenshotAction).toBeDefined();
    if (screenshotAction !== undefined) {
      const releasePin = JSON.parse(readFileSync(place("aosp/pixel10a-release.json"), "utf8")) as { sourceLock: { sha256: string } };
      const ssManifest = JSON.parse(readFileSync(screenshotAction.manifestFile, "utf8")) as {
        project: string; revision: string; baselineLockSha256: string;
        files: { path: string; beforeSha256: string | null; afterSha256: string }[];
      };
      expect(ssManifest.project).toBe("frameworks/base");
      expect(ssManifest.baselineLockSha256).toBe(releasePin.sourceLock.sha256);
      expect(ssManifest.files.map((row) => row.path)).toContain("packages/SystemUI/src/com/android/systemui/screenshot/ScreenshotActionsProvider.kt");
      expect(readFileSync(screenshotAction.patchFile, "utf8")).toContain("config_alpha_screenshot_action_enabled");
    }
    const homeBack = pixelImagePatches().find((entry) => entry.name === "alpha-launcher3-home-back-only");
    expect(homeBack).toBeDefined();
    if (homeBack !== undefined) {
      const releasePin = JSON.parse(readFileSync(place("aosp/pixel10a-release.json"), "utf8")) as { sourceLock: { sha256: string } };
      const hbManifest = JSON.parse(readFileSync(homeBack.manifestFile, "utf8")) as {
        project: string; revision: string; baselineLockSha256: string;
        files: { path: string; beforeSha256: string | null; afterSha256: string }[];
      };
      expect(hbManifest.project).toBe("packages/apps/Launcher3");
      expect(hbManifest.baselineLockSha256).toBe(releasePin.sourceLock.sha256);
      expect(hbManifest.files.map((row) => row.path)).toEqual([
        "res/values/config.xml",
        "quickstep/src/com/android/quickstep/RecentsAnimationDeviceState.java",
        "quickstep/src/com/android/quickstep/AbsSwipeUpHandler.java",
        "quickstep/src/com/android/quickstep/InputConsumerUtils.kt",
        "quickstep/src/com/android/quickstep/inputconsumers/OtherActivityInputConsumer.java",
        "quickstep/src/com/android/quickstep/interaction/GestureSandboxActivity.java",
        "quickstep/src/com/android/quickstep/interaction/MenuFragment.java",
      ]);
      const hbPatchText = readFileSync(homeBack.patchFile, "utf8");
      expect(hbPatchText).toContain("config_alpha_home_back_only");
      expect(hbPatchText).toContain("return mCanSlowSwipeGoHome ? getHomeTarget() : LAST_TASK;");
    }
  });

  it('stages the Pixel first-stage and recovery mounts and the stock boot chains (spec/app/image/index.md, "A stage puts the launcher into the Cuttlefish phone or the Pixel 10a, as a development or a production build, with the listener and source patches it names")', () => {
    const directory = scratch();
    const vendor = "vendor/google_devices/stallion/proprietary";
    const contribution = "vendor/alphaphone/brand/image-features";
    const tables = ["vendor/etc/fstab.zuma", "vendor/etc/fstab.zumapro", "vendor_ramdisk/system/etc/fstab.zuma",
      "vendor_ramdisk/system/etc/fstab.zumapro", "recovery/system/etc/recovery.fstab"];
    const mounts = [
      ["system", "vbmeta_system"], ["system_dlkm", "vbmeta_system"], ["system_ext", "vbmeta_system"], ["product", "vbmeta_system"],
      ["vendor", "vbmeta_vendor"], ["vendor_dlkm", "vbmeta"], ["/dev/block/by-name/boot", "boot"], ["/dev/block/by-name/init_boot", "init_boot"],
    ] as const;
    const original = (table: string, stock: boolean) => [
      `# ${table}`, "# /dev/block/by-name/pvmfw /pvmfw emmc defaults slotselect,avb=vbmeta",
      ...mounts.map(([part, owner]) => `${part} /${basename(part)} auto ro wait,avb=${stock ? owner : "vbmeta"},first_stage_mount`),
      "/dev/block/by-name/userdata /data f2fs rw wait,formattable", "",
    ].join("\n");
    for (const table of tables) {
      const file = join(directory, vendor, table);
      mkdirSync(dirname(file), { recursive: true });
      writeFileSync(file, original(table, false));
    }
    stageStallionVerifiedBoot(directory, join(directory, contribution));
    for (const table of tables) {
      expect(readFileSync(join(directory, contribution, "verified-boot", table), "utf8")).toBe(original(table, true));
      expect(readFileSync(join(directory, vendor, table), "utf8")).toBe(original(table, false));
    }
    const sources = tables.slice(0, 4).map((table, index) => `${vendor}/${table}:destination${index}`);
    const files = ["untouched:original", ...sources];
    const clauses = [
      `PRODUCT_COPY_FILES := ${files.join(" ")}`, "AB_OTA_PARTITIONS := boot init_boot vbmeta",
      `include ${contribution}/verified-boot/BoardConfig.mk`,
      "PARTS := VBMETA_SYSTEM BOOT VBMETA_VENDOR INIT_BOOT",
      "all:", "\t@echo $(PRODUCT_COPY_FILES)", "\t@echo $(TARGET_RECOVERY_FSTAB)", "\t@echo $(AB_OTA_PARTITIONS)",
      "\t@echo $(BOARD_AVB_VBMETA_SYSTEM) / $(BOARD_AVB_VBMETA_VENDOR)",
      "\t@echo $(BOARD_AVB_ROLLBACK_INDEX) $(foreach p,$(PARTS),$(BOARD_AVB_$(p)_ROLLBACK_INDEX_LOCATION):$(BOARD_AVB_$(p)_ROLLBACK_INDEX))",
      "\t@echo $(BOARD_AVB_MAKE_VBMETA_IMAGE_ARGS)", "",
    ];
    const makefile = join(directory, "Makefile");
    writeFileSync(makefile, clauses.join("\n"));
    for (const [spl, floor] of [[1780617600, 1791158400], [1796083200, 1796083200]]) {
      const values = execFileSync("make", ["--no-print-directory", `PLATFORM_SECURITY_PATCH_TIMESTAMP=${spl}`], { cwd: directory, encoding: "utf8" }).trim().split("\n");
      expect(values).toEqual([
        files.map((entry) => entry.replace(vendor, `${contribution}/verified-boot`)).join(" "),
        `${contribution}/verified-boot/recovery/system/etc/recovery.fstab`, "boot init_boot vbmeta vbmeta_system vbmeta_vendor",
        "pvmfw product system system_dlkm system_ext / vendor", `${floor} 1:${floor} 2:${floor} 3:${floor} 4:${floor}`,
        `--include_descriptors_from_image ${contribution}/verified-boot/alpha-stallion-stock-firmware.avbmeta`,
      ]);
    }
  });

  it("refuses an unreviewed or half-configured stage, naming every problem, before it reads any APK or source", async () => {
    // spec/app/image/index.md, "A production stage, and every listener image, needs a reviewed launcher descriptor and a product with no field unset": the Cuttlefish product's platform certificate is still UNSET.
    expect(await stage("--target", "cuttlefish")).toMatchObject({ ok: false, tag: "StageRefused", problems: ["NoReviewedDescriptor", "ProductIncomplete"] });
    // spec/app/image/index.md, "A listener image is a Pixel 10a stage with the listener, its qualification record and the chip, ops, protected power and Sense policy patches"
    expect(await stage("--target", "pixel10a", "--factory-image", "factory.zip", "--development", "--listener-apk", "sense.apk", "--listener-qualification", "q.json", "--patch", "chip"))
      .toMatchObject({ ok: false, problems: ["NoReviewedDescriptor", "ListenerImageIncomplete"] });
    // spec/app/image/index.md, "The Sense policy patch belongs only to a listener image, and the protected power and generic assist patches never come together"
    expect(await stage("--target", "pixel10a", "--factory-image", "factory.zip", "--development", "--patch", "protected-power", "--patch", "assist", "--patch", "sense-policy"))
      .toMatchObject({ ok: false, problems: ["SensePolicyWithoutAListenerImage", "PowerAndAssistTogether"] });
    expect(await stage("--target", "pixel10a", "--development")).toMatchObject({ ok: false, tag: "UsageError", said: "--target pixel10a needs --factory-image" });
  });

  it("stages Alpha's launcher only with Alpha's first-boot grants and its three privileged permissions, never none", async () => {
    const directory = scratch();
    const grants = firstBootGrants;
    const stageWith = (overrides: Record<string, unknown>) => run("stage", "--target", "cuttlefish", "--development", "--apk", "launcher.apk", "--aosp-source", "aosp", "--output", "staged",
      "--descriptor", write(directory, `${Object.keys(overrides).join("-")}.json`, descriptor(overrides)));
    // spec/app/image/index.md, "The launcher holds at first boot every runtime permission it asks for, each revocable": messages, calls and call history are granted too, and nothing beyond what the launcher asks for
    expect(grants).toEqual(expect.arrayContaining(["android.permission.READ_SMS", "android.permission.SEND_SMS", "android.permission.CALL_PHONE", "android.permission.READ_CALL_LOG"]));
    expect(await stageWith({ defaultPermissions: [...grants, "android.permission.BODY_SENSORS"], privilegedPermissions: alphaPrivileged }))
      .toMatchObject({ ok: false, tag: "StageRefused", problems: [expect.stringContaining("first-boot grants")] });
    // spec/app/image/index.md, "On an image the launcher holds exactly three privileged permissions: its phone's own identifiers, the install of its own updates and the secure settings it switches on for itself": fewer, or none, leaves the launcher outside priv-app or asking
    expect(alphaPrivileged).toEqual(["android.permission.READ_PRIVILEGED_PHONE_STATE", "android.permission.INSTALL_SELF_UPDATES", "android.permission.WRITE_SECURE_SETTINGS"]);
    expect(await stageWith({ defaultPermissions: grants, privilegedPermissions: alphaPrivileged.slice(0, 2) }))
      .toMatchObject({ ok: false, tag: "StageRefused", problems: [expect.stringContaining("privileged permissions")] });
    expect(await stageWith({ defaultPermissions: grants }))
      .toMatchObject({ ok: false, tag: "StageRefused", problems: [expect.stringContaining("privileged permissions")] });
    const admittedDescriptor = await stageWith({ defaultPermissions: grants, privilegedPermissions: alphaPrivileged });
    expect(admittedDescriptor.said).toMatch(/Cuttlefish needs a qualified system update feed/);
    expect(admittedDescriptor.tag).not.toBe("StageRefused");
    expect(admittedDescriptor.tag).not.toBe("InvalidDescriptor");
    expect(admittedDescriptor.said).not.toContain("INSTALL_SELF_UPDATES");
    expect(await stageWith({ packageName: "com.example.launcher", defaultPermissions: grants, privilegedPermissions: alphaPrivileged }))
      .toMatchObject({ ok: false, tag: "StageRefused", problems: [expect.stringContaining("not Alpha's launcher")] });
    const production = join(directory, "production.json");
    expect(await run("descriptor", "--apk-sha256", digest("launcher"), "--certificate-sha256", digest("signer"), "--output", production)).toMatchObject({ ok: true });
    expect(JSON.parse(readFileSync(production, "utf8"))).toEqual(descriptor({ defaultPermissions: grants, privilegedPermissions: alphaPrivileged }));
  });
});

describe("Keep the phone and messages on Alpha's phone (spec/app/image/index.md, \"Story: Keep the phone and messages on Alpha's phone\")", () => {
  it('names Alpha the default dialer and SMS app of every image (spec/app/image/index.md, "The image assigns Home and communication roles to the installed handlers and gives Core its service defaults")', () => {
    const output = scratch();
    writeFileSync(join(output, "product.mk"), "PRODUCT_PACKAGES += AlphaPhone\n");
    const config = writeTelephonyDefaults(output, "ai.alphacompute.alphaphone");
    const defaults = [...readFileSync(join(output, config), "utf8").matchAll(/<string name="(\w+)" translatable="false">([^<]+)<\/string>/g)].map(([, name, value]) => [name, value]);
    expect(defaults).toEqual([["config_defaultDialer", "ai.alphacompute.alphaphone"], ["config_defaultSms", "ai.alphacompute.alphaphone"]]);
    expect(config).toBe("telephony-defaults/overlay/frameworks/base/core/res/res/values/config.xml");
    const productMk = readFileSync(join(output, "product.mk"), "utf8");
    expect(productMk).toContain("PRODUCT_PACKAGE_OVERLAYS += $(alpha_telephony_defaults_dir)/overlay\n");
    expect(productMk).toContain("PRODUCT_PACKAGES += AlphaTelecomOverlay\n");
    const telecomBp = readFileSync(join(output, "telephony-defaults/telecom-overlay/Android.bp"), "utf8");
    const telecomManifest = readFileSync(join(output, "telephony-defaults/telecom-overlay/AndroidManifest.xml"), "utf8");
    const telecomConfig = readFileSync(join(output, "telephony-defaults/telecom-overlay/res/values/config.xml"), "utf8");
    expect(telecomBp).toContain('name: "AlphaTelecomOverlay"');
    expect(telecomManifest).toContain('package="ai.alphacompute.alpha.overlay.telecom"');
    expect(telecomManifest).toContain('android:targetPackage="com.android.server.telecom.resources"');
    expect(telecomManifest).toContain('android:isStatic="true"');
    expect(telecomManifest).toContain('android:priority="1000"');
    expect(telecomConfig).toContain('<string name="incall_default_class" translatable="false">com.android.incallui.InCallServiceImpl</string>');
    expect(telecomConfig).toContain('<string name="dialer_default_class" translatable="false">ai.alphacompute.alphaphone.AlphaDialPadActivity</string>');
    for (const flavor of ["launcher", "core"]) {
      const manifestXml = readFileSync(join(import.meta.dirname, `../android/app/manifests/${flavor}/AndroidManifest.xml`), "utf8");
      const inCallMatches = [...manifestXml.matchAll(/<service\b[^>]*>[\s\S]*?<action android:name="android\.telecom\.InCallService"\s*\/>[\s\S]*?<\/service>/g)];
      expect(inCallMatches).toHaveLength(1);
      expect(inCallMatches[0]?.[0]).toContain('android:name="com.android.incallui.InCallServiceImpl"');
      expect(inCallMatches[0]?.[0]).toContain('android:enabled="false"');
    }
    expect(() => writeTelephonyDefaults(output, "ai.alphacompute.alphaphone")).toThrow("EEXIST");
  });
});

const ALPHA = "ai.alphacompute.alphaphone";
const sdkTools = (() => {
  const sdk = [process.env.ANDROID_HOME, process.env.ANDROID_SDK_ROOT, join(process.env.HOME ?? "", "Android", "Sdk")].find((candidate) => candidate !== undefined && candidate !== "" && existsSync(candidate));
  const tools = sdk === undefined ? undefined : {
    aapt: join(sdk, "build-tools/36.0.0/aapt"), aapt2: join(sdk, "build-tools/36.0.0/aapt2"), apksigner: join(sdk, "build-tools/36.0.0/apksigner"),
    zipalign: join(sdk, "build-tools/36.0.0/zipalign"), androidJar: join(sdk, "platforms/android-36/android.jar"),
    keytool: process.env.JAVA_HOME ? join(process.env.JAVA_HOME, "bin/keytool") : "keytool",
  };
  return tools !== undefined && [tools.aapt, tools.aapt2, tools.apksigner, tools.zipalign, tools.androidJar].every((file) => existsSync(file)) ? tools : undefined;
})();
const levels: Readonly<Record<string, string>> = {
  ...Object.fromEntries(firstBootGrants.map((name) => [name, "dangerous"])),
  "android.permission.READ_PRIVILEGED_PHONE_STATE": "signature|privileged|role", "android.permission.INSTALL_SELF_UPDATES": "signature|privileged",
  "android.permission.WRITE_SECURE_SETTINGS": "signature|privileged|development", "android.permission.MANAGE_EXTERNAL_STORAGE": "signature|appop|preinstalled",
  "android.permission.SYSTEM_ALERT_WINDOW": "signature|setup|appop|installer|pre23|development", "android.permission.SCHEDULE_EXACT_ALARM": "signature|privileged|appop",
  "android.permission.USE_EXACT_ALARM": "normal", "android.permission.INTERNET": "normal|instant", "android.permission.ACCESS_NOTIFICATION_POLICY": "normal",
  "android.permission.BODY_SENSORS": "dangerous", "android.permission.MANAGE_MEDIA": "signature|appop|preinstalled", "android.permission.REQUEST_INSTALL_PACKAGES": "signature|appop",
};
/** An AOSP source holding only the frameworks manifest, which classes each permission the launcher asks for. */
const frameworksSource = (directory: string) => {
  const source = join(directory, "aosp");
  mkdirSync(join(source, "frameworks/base/core/res"), { recursive: true });
  writeFileSync(join(source, "frameworks/base/core/res/AndroidManifest.xml"), `<manifest xmlns:android="http://schemas.android.com/apk/res/android">\n<!-- <permission android:name="android.permission.INTERNET" android:protectionLevel="dangerous" /> -->\n${
    Object.entries(levels).map(([name, level]) => `    <permission android:name="${name}"\n        android:label="@string/x" android:protectionLevel="${level}" />`).join("\n")}\n</manifest>\n`);
  return source;
};
const launcherRequests = [...firstBootGrants, ...alphaPrivileged, "android.permission.MANAGE_EXTERNAL_STORAGE", "android.permission.SYSTEM_ALERT_WINDOW", "android.permission.ACCESS_NOTIFICATION_POLICY", "android.permission.USE_EXACT_ALARM", "android.permission.INTERNET"];

describe("Start a fresh phone with nothing to allow (spec/app/image/index.md, \"Story: Start a fresh phone with nothing to allow\")", () => {
  /** A staged launcher as both staging commands leave it, with an `aapt` that reads its requests from beside the APK. */
  const staged = (directory: string, change: { readonly requests?: readonly string[]; readonly privileged?: boolean; readonly allowList?: readonly string[]; readonly listener?: boolean } = {}) => {
    const root = join(directory, "staged");
    const apk = join(root, "Launcher.apk");
    const aapt = join(directory, "aapt");
    writeFileSync(aapt, `#!${process.execPath}\nprocess.stdout.write(require("node:fs").readFileSync(process.argv.at(-1) + ".badging", "utf8"))\n`, { mode: 0o755 });
    const file = (name: string, text: string) => { mkdirSync(dirname(join(root, name)), { recursive: true }); writeFileSync(join(root, name), text); };
    const strings = (entries: Readonly<Record<string, string>>) => `<?xml version="1.0" encoding="utf-8"?>\n<resources>\n${Object.entries(entries).map(([key, value]) => `    <string name="${key}" translatable="false">${value}</string>\n`).join("")}</resources>\n`;
    file("Launcher.apk", "launcher");
    file("Launcher.apk.badging", [`package: name='${ALPHA}' versionCode='1'`, ...(change.requests ?? launcherRequests).map((name) => `uses-permission: name='${name}'`),
      "uses-permission: name='android.permission.SCHEDULE_EXACT_ALARM' maxSdkVersion='32'"].join("\n"));
    file("Android.bp", `android_app_import {\n    name: "AlphaPhone",\n    apk: "Launcher.apk",\n    presigned: true,\n    preprocessed: true,\n${change.privileged === false ? "" : "    privileged: true,\n"}    product_specific: true,\n    dex_preopt: { enabled: false },\n}\n`);
    file("privapp-permissions.xml", `<?xml version="1.0" encoding="utf-8"?>\n<permissions>\n    <privapp-permissions package="${ALPHA}">\n${(change.allowList ?? alphaPrivileged).map((name) => `        <permission name="${name}"/>\n`).join("")}    </privapp-permissions>\n</permissions>\n`);
    file("default-permissions.xml", `<?xml version="1.0" encoding="utf-8"?>\n<exceptions>\n    <exception package="${ALPHA}">\n${firstBootGrants.map((name) => `        <permission name="${name}" fixed="false"/>\n`).join("")}    </exception>\n</exceptions>\n`);
    file("provisioning/preferred-apps/launcher-home.xml", `<?xml version="1.0" encoding="utf-8"?>\n<preferred-activities>\n    <item name="${ALPHA}/${ALPHA}.MainActivity" match="100000" set="1">\n        <set name="${ALPHA}/${ALPHA}.MainActivity" />\n        <filter>\n            <action name="android.intent.action.MAIN" />\n            <cat name="android.intent.category.HOME" />\n            <cat name="android.intent.category.DEFAULT" />\n        </filter>\n    </item>\n</preferred-activities>\n`);
    file("provisioning/overlay/frameworks/base/core/res/res/values/config.xml", strings({ config_defaultAssistant: ALPHA, config_defaultAutofillService: `${ALPHA}/ai.eliza.plugins.passwords.ElizaPasswordAutofillService` }));
    file("features/telephony-defaults/overlay/frameworks/base/core/res/res/values/config.xml", strings({ config_defaultDialer: ALPHA, config_defaultSms: ALPHA }));
    file("features/launcher-access/overlay/frameworks/base/core/res/res/values/config.xml", strings({ ...(change.listener === false ? {} : { config_defaultListenerAccessPackages: ALPHA }), config_defaultDndAccessPackages: `com.android.camera2:${ALPHA}` }));
    file(`features/launcher-access/sysconfig/launcher-access-${ALPHA}.xml`, `<?xml version="1.0" encoding="utf-8"?>\n<config>\n    <allow-in-power-save package="${ALPHA}" />\n</config>\n`);
    file(`features/image-capability/${ALPHA}.aosp_image.xml`, `<?xml version="1.0" encoding="utf-8"?>\n<permissions>\n    <feature name="${ALPHA}.aosp_image" version="1" />\n</permissions>\n`);
    return { root, apk, aapt, source: frameworksSource(directory) };
  };
  const check = (tree: ReturnType<typeof staged>, ...more: string[]) => run("launcher-check", "--staged", tree.root, "--apk", tree.apk, "--aosp-source", tree.source, "--aapt", tree.aapt, ...more);

  it('admits a staged launcher only when it is a product priv-app holding every permission and access it asks for (spec/app/image/index.md, "Both staging commands stage the same launcher policy, and refuse a launcher that is not a product priv-app or misses a grant")', async () => {
    const held = staged(scratch());
    const admitted = await check(held);
    expect(admitted).toMatchObject({ ok: true, value: { productPrivApp: true, allowList: alphaPrivileged, grants: firstBootGrants, access: launcherAccess, problems: [] } });
    const mechanisms = Object.fromEntries((admitted.ok ? admitted.value.requested as { name: string; way: string }[] : []).map(({ name, way }) => [name, way]));
    // spec/app/image/index.md, "Every access the startup walkthrough offers is one the image grants": all-files access is the preinstalled grant, drawing over apps comes with the assistant role, and messages and calls are first-boot grants
    expect(mechanisms).toMatchObject({
      "android.permission.MANAGE_EXTERNAL_STORAGE": "ByPreinstall", "android.permission.SYSTEM_ALERT_WINDOW": "ByAssistantRole", "android.permission.READ_SMS": "FirstBootGrant",
      "android.permission.WRITE_SECURE_SETTINGS": "PrivappAllowList", "android.permission.USE_EXACT_ALARM": "InstallTime",
    });
    expect(mechanisms).not.toHaveProperty("android.permission.SCHEDULE_EXACT_ALARM");

    const refused = async (change: Parameters<typeof staged>[1]) => {
      const answer = await check(staged(scratch(), change));
      return answer.ok ? [] : answer.problems;
    };
    expect(await refused({ privileged: false })).toEqual(["NotAProductPrivApp"]);
    expect(await refused({ allowList: [] })).toEqual(["PrivilegeUnlisted", "AllowListNotAlphas"]);
    expect(await refused({ requests: [...launcherRequests, "android.permission.SCHEDULE_EXACT_ALARM"] })).toEqual(["PrivilegeUnlisted"]);
    expect(await refused({ requests: [...launcherRequests, "android.permission.BODY_SENSORS"] })).toEqual(["DangerousNotGranted"]);
    expect(await refused({ requests: launcherRequests.filter((name) => name !== "android.permission.CALL_PHONE") })).toEqual(["GrantNotRequested"]);
    expect(await refused({ requests: [...launcherRequests, "android.permission.MANAGE_MEDIA"] })).toEqual(["AppOpWithoutAWay"]);
    expect(await refused({ listener: false })).toEqual(["AccessMissing"]);

    // spec/app/image/index.md, "On an image the launcher holds exactly three privileged permissions: its phone's own identifiers, the install of its own updates and the secure settings it switches on for itself": a built product without the staged launcher in /product/priv-app, as the Nov 14 Pixel image was, is refused
    const built = await check(held, "--out", join(scratch(), "out"));
    expect(built.ok ? [] : built.problems).toContain("the built product has not the staged launcher at /product/priv-app/AlphaPhone");
  });

  it.skipIf(sdkTools === undefined)('reads a built product\'s role and access defaults after every overlay, so a product that builds Alpha\'s overlays into its own runtime overlay passes and a device overlay that takes one back is refused (spec/app/image/index.md, "Both staging commands stage the same launcher policy, and refuse a launcher that is not a product priv-app or misses a grant"; spec/app/image/index.md, "The image assigns Home and communication roles to the installed handlers and gives Core its service defaults"; spec/app/image/index.md, "Once setup is done, a built image\'s Home falls to its Home app alone: Alpha\'s core, or Launcher3 beside a headless core")', async () => {
    const tools = sdkTools;
    if (tools === undefined) return;
    const directory = scratch();
    const held = staged(directory);
    const out = join(directory, "out");
    const resourceApk = (to: string, manifest: string, values: Readonly<Record<string, string>>, versionCode?: number) => {
      const work = mkdtempSync(join(directory, "resources-"));
      mkdirSync(join(work, "res/values"), { recursive: true });
      writeFileSync(join(work, "AndroidManifest.xml"), manifest);
      const entries = Object.entries(values).map(([key, value]) => {
        const [type, name] = key.includes("/") ? key.split("/") : ["string", key];
        return `    <${type} name="${name}">${value}</${type}>`;
      });
      writeFileSync(join(work, "res/values/values.xml"), ["<resources>", ...entries, "</resources>"].join("\n"));
      execFileSync(tools.aapt2, ["compile", "--dir", join(work, "res"), "-o", join(work, "res.zip")], { stdio: "pipe" });
      mkdirSync(dirname(join(out, to)), { recursive: true });
      const version = versionCode === undefined ? [] : ["--version-code", String(versionCode)];
      execFileSync(tools.aapt2, ["link", ...version, "--manifest", join(work, "AndroidManifest.xml"), "-I", tools.androidJar, "-o", join(out, to), join(work, "res.zip")], { stdio: "pipe" });
    };
    const overlay = (name: string, target: string, priority: number) => `<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="example.${name}">\n    <overlay android:targetPackage="${target}" android:isStatic="true" android:priority="${priority}" />\n</manifest>\n`;
    const alpha = { config_defaultAssistant: ALPHA, config_defaultDialer: ALPHA, config_defaultSms: ALPHA, config_defaultAutofillService: `${ALPHA}/ai.eliza.plugins.passwords.ElizaPasswordAutofillService`, config_defaultListenerAccessPackages: ALPHA, config_defaultDndAccessPackages: `com.android.camera2:${ALPHA}` };
    resourceApk("system/framework/framework-res.apk", `<manifest package="example.framework" />\n`, { config_defaultAssistant: "", config_defaultDialer: "com.android.dialer", config_defaultSms: "com.android.messaging", config_defaultAutofillService: "", config_defaultListenerAccessPackages: "", config_defaultDndAccessPackages: "com.android.camera2" });
    resourceApk("system/priv-app/SettingsProvider/SettingsProvider.apk", `<manifest package="example.settings" />\n`, { "integer/def_location_mode": "0" });
    resourceApk("product/overlay/framework-res__stallion__auto_generated_rro_product.apk", overlay("framework", "android", 1), alpha);
    resourceApk("product/overlay/SettingsProvider__stallion__auto_generated_rro_product.apk", overlay("settings", "com.android.providers.settings", 1), { "integer/def_location_mode": "3" });
    const productProp = join(out, "product/etc/build.prop");
    const writeProductProp = (body: string) => {
      mkdirSync(dirname(productProp), { recursive: true });
      writeFileSync(productProp, body);
    };
    const gestureApk = "product/overlay/NavigationBarModeGestural/NavigationBarModeGesturalOverlay.apk";
    const gestureMode = (mode: string) => resourceApk(gestureApk,
      '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.android.internal.systemui.navbar.gestural"><overlay android:targetPackage="android" android:category="com.android.internal.navigation_bar_mode" /></manifest>',
      { "integer/config_navBarInteractionMode": mode });
    gestureMode("2");
    const keyboardApk = "product/app/LatinIME/LatinIME.apk";
    const systemUiApk = "system_ext/priv-app/SystemUI/SystemUI.apk";
    const writeLatinIme = (theme: string, darkBg: string, contactsNotice = "", showNotice = "false") =>
      resourceApk(keyboardApk, '<manifest package="com.android.inputmethod.latin"><application /></manifest>', {
        "integer/config_default_keyboard_theme": theme,
        "color/key_background_lxx_dark": darkBg,
        "important_notice_suggest_contact_names": contactsNotice,
        "bool/config_show_suggest_contacts_notice": showNotice,
      });
    writeProductProp("ro.boot.vendor.overlay.theme=com.android.internal.systemui.navbar.gestural\n");
    writeLatinIme("4", "#101010");
    resourceApk(systemUiApk, '<manifest package="com.android.systemui"><application /></manifest>', {
      "color/navigation_bar_home_handle_dark_color": "#00000000",
      "color/navigation_bar_home_handle_light_color": "#00000000",
      "bool/config_alpha_screenshot_action_enabled": "true",
    });
    const dex = mkdtempSync(join(directory, "dex-"));
    writeFileSync(join(dex, "Input.java"), [
      'class Old { static String key() { return "old"; } }',
      'class LegacyKeyboard { static String key() { return "alpha_keyboard_theme_v1"; } }',
      'class BuildKeyboard { static String key() { return "alpha_keyboard_theme_build"; } }',
      'class Keyboard { static String key(boolean legacy) { return legacy ? "alpha_keyboard_theme_v1" : "alpha_keyboard_theme_build"; } }',
      'class LegacyNavigation { static String key() { return "alpha_gesture_navigation_v1"; } }',
      'class Navigation { static String key() { return "alpha_gesture_navigation_build"; } }',
      'class Screenshot { static String action(boolean source) { return source ? "ai.alphacompute.extra.SCREENSHOT_SOURCE_PACKAGE" : "ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT"; } }',
      'class Editor { static String extra(boolean time) { return time ? "ai.alphacompute.extra.SCREENSHOT_AT" : "ai.alphacompute.extra.SCREENSHOT_CLAIM"; } }',
    ].join("\n"));
    execFileSync(join(dirname(tools.keytool), "javac"), ["--release", "8", "Input.java"], { cwd: dex });
    execFileSync(join(dirname(tools.aapt2), "d8"), [
      "--min-api", "30", "--file-per-class", "Old.class", "Keyboard.class",
      "LegacyKeyboard.class", "BuildKeyboard.class", "LegacyNavigation.class", "Navigation.class", "Screenshot.class", "Editor.class",
    ], { cwd: dex });
    const includeDex = (apk: string, source: string, entry = "classes.dex") => {
      mkdirSync(dirname(join(dex, entry)), { recursive: true });
      copyFileSync(join(dex, source), join(dex, entry));
      execFileSync("zip", ["-q", join(out, apk), entry], { cwd: dex });
    };
    includeDex(keyboardApk, "Keyboard.dex");
    includeDex(keyboardApk, "Keyboard.dex", "assets/classes.dex");
    const includeSystemUiDex = () => {
      includeDex(systemUiApk, "LegacyNavigation.dex");
      includeDex(systemUiApk, "Navigation.dex", "classes2.dex");
      includeDex(systemUiApk, "Screenshot.dex", "classes3.dex");
      includeDex(systemUiApk, "Editor.dex", "classes4.dex");
    };
    includeSystemUiDex();
    const pilot = JSON.parse(readFileSync(place("aosp/pilot-system-update-enrollment.json"), "utf8")) as { product: string; device: string; manifestUrl: string; hosts: string[]; otaCertificateSha256: string };
    const updaterManifest = readFileSync(new URL(import.meta.resolve("@elizaos/os/aosp/system-updater/AndroidManifest.xml")), "utf8");
    const pilotUpdater = (enabled: boolean, versionCode = 219148658) => resourceApk("product/priv-app/ElizaSystemUpdater/ElizaSystemUpdater.apk",
      updaterManifest, {
        os_update_name: "Updater", "bool/os_update_enabled": String(enabled), os_update_product: pilot.product, os_update_device: pilot.device,
        os_update_manifest: pilot.manifestUrl, os_update_ota_certificate: pilot.otaCertificateSha256,
        os_update_owner_certificate: new X509Certificate(readFileSync(place("aosp/signing/public/releasekey.x509.pem"))).raw.toString("base64"),
        "string-array/os_update_hosts": pilot.hosts.map(host => "<item>" + host + "</item>").join(""),
      }, versionCode);
    pilotUpdater(true);
    const pilotTargets = join(directory, "pilot-target-files.zip");
    const checkPilot = async () => {
      execFileSync("python3", ["-c", [
        "from pathlib import Path",
        "from zipfile import ZipFile",
        "import sys",
        "out, dest = map(Path, sys.argv[1:])",
        "with ZipFile(dest, 'w') as archive:",
        " archive.writestr('SYSTEM/build.prop', 'ro.build.date.utc=1796985458\\n')",
        " for partition in ('product', 'system_ext'):",
        "  for file in (out/partition).rglob('*'):",
        "   if file.is_file(): archive.write(file, partition.upper() + '/' + file.relative_to(out/partition).as_posix())",
      ].join("\n"), out, pilotTargets]);
      return run("pilot-input-check", "--target-files", pilotTargets, "--aapt2", tools.aapt2);
    };
    const keyboardOverride = "product/overlay/LightKeyboard.apk";
    resourceApk(keyboardOverride, overlay("light", "com.android.inputmethod.latin", 99), { "integer/config_default_keyboard_theme": "3" });
    const lightTheme = { ok: false, problems: [expect.stringContaining("config_default_keyboard_theme is 3")] };
    const overriddenPilot = await checkPilot();
    rmSync(join(out, keyboardOverride));
    expect(await run("sign-input-check", "--target-files", pilotTargets)).toMatchObject(lightTheme);
    expect(overriddenPilot).toMatchObject(lightTheme);
    gestureMode("0");
    const threeButtons = { ok: false, problems: [expect.stringContaining("must select Android navigation mode 2")] };
    expect(await checkPilot()).toMatchObject(threeButtons);
    expect(await run("sign-input-check", "--target-files", pilotTargets)).toMatchObject(threeButtons);
    gestureMode("2");
    includeDex(keyboardApk, "Old.dex");
    const staleKeyboard = { ok: false, problems: [expect.stringContaining("LatinIME is missing its settings migration")] };
    expect(await checkPilot()).toMatchObject(staleKeyboard);
    expect(await run("sign-input-check", "--target-files", pilotTargets)).toMatchObject(staleKeyboard);
    const request = write(directory, "request.json", {
      targetFiles: pilotTargets, targetFilesSha256: digestOf(readFileSync(pilotTargets)),
      out: join(directory, "signed"), keysDir: join(directory, "keys"), releasetools: join(directory, "tools"),
      source: { profile: { name: "pixel10a", file: join(directory, "source.json"), sha256: digest("source") }, sourceRoot: directory },
      keyMap: {},
    });
    expect(await run("sign", "--request", request, "--dry-run")).toMatchObject(staleKeyboard);
    for (const [file, missing] of [["LegacyKeyboard.dex", "alpha_keyboard_theme_build"], ["BuildKeyboard.dex", "alpha_keyboard_theme_v1"]] as const) {
      includeDex(keyboardApk, file);
      const incomplete = { ok: false, problems: [expect.stringContaining(`LatinIME is missing its settings migration (${missing})`)] };
      expect(await checkPilot()).toMatchObject(incomplete);
      expect(await run("sign-input-check", "--target-files", pilotTargets)).toMatchObject(incomplete);
    }
    includeDex(keyboardApk, "Keyboard.dex");
    const staleNavigation = { ok: false, problems: [expect.stringContaining("SystemUI is missing its settings migration (alpha_gesture_navigation_build)")] };
    includeDex(systemUiApk, "Old.dex");
    const incompatibleNavigation = { ok: false, problems: [expect.stringContaining("SystemUI is missing its settings migration (alpha_gesture_navigation_v1)")] };
    expect(await checkPilot()).toMatchObject(incompatibleNavigation);
    expect(await run("sign-input-check", "--target-files", pilotTargets)).toMatchObject(incompatibleNavigation);
    includeDex(systemUiApk, "Keyboard.dex", "classes2.dex");
    expect(await checkPilot()).toMatchObject(staleNavigation);
    includeDex(systemUiApk, "LegacyNavigation.dex", "classes2.dex");
    expect(await checkPilot()).toMatchObject(staleNavigation);
    expect(await run("sign-input-check", "--target-files", pilotTargets)).toMatchObject(staleNavigation);
    includeSystemUiDex();
    // spec/app/assistant/context.md, "The Android overlay attaches a picture of an Alpha app only when the owner chooses Screen and the same app stays clear"
    includeDex(systemUiApk, "Old.dex", "classes4.dex");
    includeDex(systemUiApk, "Editor.dex", "assets/classes.dex");
    const noClaim = { ok: false, problems: [expect.stringContaining("SystemUI is missing its screenshot handoff (ai.alphacompute.extra.SCREENSHOT_CLAIM)")] };
    expect(await checkPilot()).toMatchObject(noClaim);
    expect(await run("sign-input-check", "--target-files", pilotTargets)).toMatchObject(noClaim);
    includeDex(systemUiApk, "Editor.dex", "classes4.dex");
    const admittedPilot = await checkPilot();
    expect(admittedPilot, admittedPilot.ok ? undefined : admittedPilot.said).toMatchObject({ ok: true, value: { verified: true } });
    pilotUpdater(true, 37);
    const mismatchedPilot = await checkPilot();
    expect(mismatchedPilot.ok).toBe(false);
    expect(mismatchedPilot.ok ? undefined : mismatchedPilot.said).toContain("package version differs");
    pilotUpdater(false);
    const disabledPilot = await checkPilot();
    expect(disabledPilot.ok ? undefined : disabledPilot.said).toContain("must be enabled");
    pilotUpdater(true);
    writeLatinIme("3", "#101010");
    includeDex(keyboardApk, "Keyboard.dex");
    expect(await checkPilot()).toMatchObject({ ok: false, problems: [expect.stringContaining("config_default_keyboard_theme")] });
    writeLatinIme("4", "#101010");
    const declares = (to: string, pkg: string, activities: string, appAttributes = "", resources: Record<string, string> = {}) =>
      resourceApk(to, `<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="${pkg}">${pkg === ALPHA ? launcherRequests.map((name) => `<uses-permission android:name="${name}" />`).join("") : ""}<application ${appAttributes}>${activities}</application></manifest>`, resources);
    const filter = (action: string, categories: string[], priority = 0, data = "") =>
      `<intent-filter android:priority="${priority}"><action android:name="${action}" />${categories.map((name) => `<category android:name="android.intent.category.${name}" />`).join("")}${data}</intent-filter>`;
    const activity = (name: string, filters: string, attributes = 'android:exported="true"') =>
      `<activity android:name="${name}" ${attributes}>${filters}</activity>`;
    const home = (priority = 0) => filter("android.intent.action.MAIN", ["HOME", "DEFAULT"], priority);
    const quickstep = "system_ext/priv-app/Launcher3QuickStep/Launcher3QuickStep.apk";
    const alphaApk = "product/priv-app/AlphaPhone/AlphaPhone.apk";
    const provision = "system_ext/priv-app/Provision/Provision.apk";
    const stock = (filters: string, homeBackOnly = "true") => declares(quickstep, "com.android.launcher3", activity(".Home", filters), "", { "bool/config_alpha_home_back_only": homeBackOnly });
    const core = (activities: string, attributes = "") => {
      declares(alphaApk, ALPHA, activities, attributes);
      copyFileSync(join(out, alphaApk), held.apk);
    };
    const setup = (priority: number) => declares(provision, "com.android.provision",
      activity("DefaultActivity", filter("android.intent.action.MAIN", ["HOME", "DEFAULT", "SETUP_WIZARD"], priority)));
    core(activity(".Home", home() + home()));
    setup(1);
    declares("system_ext/priv-app/Settings/Settings.apk", "example.actualsettings",
      activity(".Settings", filter("android.settings.SETTINGS", ["DEFAULT"])) + activity(".FallbackHome", home(5)));
    const decoy = "system/apex/example.home.module/app/OtherHome/OtherHome.apk";
    declares(decoy, "com.android.settings", activity(".Home", filter("android.intent.action.MAIN", ["HOME", "DEFAULT"], 10, '<data android:scheme="https" />')));
    stock(home(-1));
    const built = (aapt = held.aapt) => check({ ...held, aapt }, "--out", out, "--aapt2", tools.aapt2);
    const refused = async (problem: string, aapt = held.aapt) => {
      const result = await built(aapt);
      expect(result.ok).toBe(false);
      expect(result.ok ? [] : result.problems).toContainEqual(expect.stringContaining(problem));
    };
    const initial = await built();
    expect(initial, initial.ok ? undefined : JSON.stringify(initial)).toMatchObject({ ok: true, value: { built: true, problems: [] } });
    const product = write(held.root, "physical-product.json", {});
    await refused("LatinIME is missing its settings migration");
    includeDex(keyboardApk, "Keyboard.dex");
    expect(await built()).toMatchObject({ ok: true, value: { built: true, problems: [] } });
    stock(home(-1), "false");
    await refused("config_alpha_home_back_only is false");
    stock(home(-1), "true");
    resourceApk(systemUiApk, '<manifest package="com.android.systemui"><application /></manifest>', {
      "color/navigation_bar_home_handle_dark_color": "#99000000",
      "color/navigation_bar_home_handle_light_color": "#ebffffff",
      "bool/config_alpha_screenshot_action_enabled": "true",
    });
    includeSystemUiDex();
    await refused("navigation_bar_home_handle_dark_color");
    resourceApk(systemUiApk, '<manifest package="com.android.systemui"><application /></manifest>', {
      "color/navigation_bar_home_handle_dark_color": "#00000000",
      "color/navigation_bar_home_handle_light_color": "#00000000",
      "bool/config_alpha_screenshot_action_enabled": "false",
    });
    includeSystemUiDex();
    await refused("config_alpha_screenshot_action_enabled is false");
    resourceApk(systemUiApk, '<manifest package="com.android.systemui"><application /></manifest>', {
      "color/navigation_bar_home_handle_dark_color": "#00000000",
      "color/navigation_bar_home_handle_light_color": "#00000000",
      "bool/config_alpha_screenshot_action_enabled": "true",
    });
    includeSystemUiDex();
    expect(await built()).toMatchObject({ ok: true, value: { built: true, problems: [] } });
    includeDex(systemUiApk, "Old.dex", "classes3.dex");
    await refused("SystemUI is missing its screenshot handoff (ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT)");
    rmSync(product);
    expect(await built()).toMatchObject({ ok: true, value: { built: true, problems: [] } });
    const provider = join(held.source, "frameworks/base/packages/SystemUI/src/com/android/systemui/screenshot/ScreenshotActionsProvider.kt");
    mkdirSync(dirname(provider), { recursive: true });
    writeFileSync(provider, "resources.getBoolean(R.bool.config_alpha_screenshot_action_enabled)");
    await refused("SystemUI is missing its screenshot handoff");
    includeDex(systemUiApk, "Screenshot.dex", "classes3.dex");
    const duplicateUi = join(out, "product/priv-app/SystemUI/SystemUI.apk");
    mkdirSync(dirname(duplicateUi), { recursive: true });
    copyFileSync(join(out, systemUiApk), duplicateUi);
    await refused("screenshot handoff needs exactly one SystemUI");
    rmSync(duplicateUi);
    expect(await built()).toMatchObject({ ok: true, value: { built: true, problems: [] } });
    rmSync(provider);
    const features = join(held.root, "brand/image-features");
    mkdirSync(features, { recursive: true });
    writeFileSync(join(features, "product.mk"), "");
    await Effect.runPromise(writeProductionImageProvisioning(features, ALPHA, readFileSync(place("android/app/src/main/res/values/aosp-capabilities.xml"), "utf8")).pipe(Effect.provide(NodeServices.layer)));
    const marker = `${ALPHA}.image_provisioning.xml`;
    const stagedMarker = join(features, "image-capabilities", marker);
    const installedMarker = join(out, "product/etc/permissions", marker);
    expect(readFileSync(join(features, "product.mk"), "utf8")).toContain(`$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/${marker}`);
    const policyMismatch = { ok: false, problems: ["the built product's image provisioning feature differs from the staged policy"] };
    expect(await built()).toMatchObject(policyMismatch);
    mkdirSync(dirname(installedMarker), { recursive: true });
    copyFileSync(stagedMarker, installedMarker);
    expect(await built()).toMatchObject(policyMismatch);
    const provisionApk = "product/overlay/AlphaImageCapabilityOverlay.apk";
    resourceApk(provisionApk, readFileSync(join(features, "image-capabilities/AndroidManifest.xml"), "utf8"), {});
    expect(await built()).toMatchObject({ ok: true, value: { built: true, problems: [] } });
    rmSync(stagedMarker);
    expect(await built()).toMatchObject(policyMismatch);
    rmSync(installedMarker);
    expect(await built()).toMatchObject(policyMismatch);
    rmSync(join(out, provisionApk));
    rmSync(features, { recursive: true });
    stock(home());
    await refused("after setup");
    stock(home(-1));
    setup(0);
    await refused("before setup");
    setup(1);
    core(activity(".Home", home()) + activity(".Other", home()));
    await refused("after setup");
    core(activity(".Home", home()), 'android:enabled="false"');
    await refused("after setup");
    core(activity(".Home", home(), 'android:exported="false"'));
    await refused("after setup");
    core(activity(".Home", home()));
    declares(decoy, "com.android.settings", activity(".Home", filter("android.intent.action.MAIN", ["HOME", "DEFAULT", "SETUP_WIZARD"], 5)));
    await refused("after setup");
    declares(decoy, "com.android.settings", activity(".Home", home(5), 'android:enabled="false" android:exported="true"'));
    const headlessConfig = join(held.root, "launcher-features/core-provisioning/overlay/frameworks/base/core/res/res/values/config.xml");
    mkdirSync(dirname(headlessConfig), { recursive: true });
    writeFileSync(headlessConfig, "<resources />");
    core("");
    expect(await built(tools.aapt)).toMatchObject({ ok: true, value: { built: true, problems: [] } });
    core(activity(".Home", filter("android.intent.action.MAIN", ["HOME"])));
    await refused("after setup the built product's Home would not fall to CoreHome alone", tools.aapt);
    core("");
    stock("");
    await refused("after setup the built product's Home would not fall to StockLauncher3 alone", tools.aapt);
    stock(home(-1));
    const nativeMarker = join(held.root, "alpha-suite/native-suite/native-suite.mk");
    const nativeRolesXml = join(held.root, "alpha-suite/roles/res/values/config.xml");
    const telephonyDefaultsConfig = join(held.root, "features/telephony-defaults/overlay/frameworks/base/core/res/res/values/config.xml");
    const telephonyDefaultsBackup = readFileSync(telephonyDefaultsConfig, "utf8");
    rmSync(telephonyDefaultsConfig);
    mkdirSync(dirname(nativeMarker), { recursive: true });
    writeFileSync(nativeMarker, "# native suite\n");
    mkdirSync(dirname(nativeRolesXml), { recursive: true });
    writeFileSync(nativeRolesXml, [
      '<?xml version="1.0" encoding="utf-8"?>',
      "<resources>",
      '    <string name="config_defaultDialer" translatable="false">ai.alphacompute.native.phone</string>',
      '    <string name="config_defaultSms" translatable="false">ai.alphacompute.native.messages</string>',
      "</resources>",
      "",
    ].join("\n"));
    const nativeRolesApk = "product/overlay/AlphaRolesOverlay.apk";
    resourceApk(nativeRolesApk, overlay("roles", "android", 1000), { config_defaultDialer: "ai.alphacompute.native.phone", config_defaultSms: "ai.alphacompute.native.messages" });
    expect(await built(tools.aapt)).toMatchObject({ ok: true, value: { built: true, problems: [] } });
    resourceApk(nativeRolesApk, overlay("roles", "android", 1000), { config_defaultDialer: ALPHA, config_defaultSms: "ai.alphacompute.native.messages" });
    await refused(`the built product's string/config_defaultDialer is "${ALPHA}" from /product/overlay/AlphaRolesOverlay.apk, not ai.alphacompute.native.phone`, tools.aapt);
    rmSync(join(out, nativeRolesApk));
    rmSync(join(held.root, "alpha-suite"), { recursive: true });
    writeFileSync(telephonyDefaultsConfig, telephonyDefaultsBackup);
    rmSync(headlessConfig);
    core(activity(".Home", home()));
    stock(home(-1));
    writeProductProp("ro.boot.vendor.overlay.theme=com.android.internal.systemui.navbar.threebutton\n");
    await refused("ro.boot.vendor.overlay.theme");
    writeProductProp("ro.boot.vendor.overlay.theme=com.android.internal.systemui.navbar.gestural\nro.boot.vendor.overlay.theme=com.android.internal.systemui.navbar.gestural\n");
    await refused("ro.boot.vendor.overlay.theme");
    writeProductProp("ro.boot.vendor.overlay.theme=com.android.internal.systemui.navbar.gestural\n");
    rmSync(join(out, gestureApk));
    await refused("the gestural navigation overlay APK is missing");
    gestureMode("0");
    await refused("the product's gestural overlay must select Android navigation mode 2");
    gestureMode("2");
    writeLatinIme("-1", "#101010");
    expect(await built()).toMatchObject({ ok: true, value: { built: true, problems: [] } });
    const keyboardTheme = join(held.source, "packages/inputmethods/LatinIME/java/src/com/android/inputmethod/keyboard/KeyboardTheme.java");
    mkdirSync(dirname(keyboardTheme), { recursive: true });
    writeFileSync(keyboardTheme, "context.getResources().getInteger(R.integer.config_default_keyboard_theme)\n");
    await refused("LatinIME integer/config_default_keyboard_theme is -1, not 4 (Alpha dark)");
    writeLatinIme("4", "#101010", "", "true");
    await refused("LatinIME must disable the contact-name banner for every locale");
    writeLatinIme("4", "#263238");
    await refused("LatinIME color/key_background_lxx_dark is #ff263238, not #ff101010 (Alpha minimalist dark keyboard)");
    writeLatinIme("4", "#101010", "Suggest contact names? Touch for info.");
    await refused('LatinIME string/important_notice_suggest_contact_names is "Suggest contact names? Touch for info.", not "" (suppressed first-boot banner)');
    writeLatinIme("4", "#101010");
    resourceApk("product/overlay/PixelConfigOverlayCommon.apk", overlay("pixel", "android", 8), { config_defaultDialer: "com.google.android.dialer" });
    expect(await built()).toMatchObject({ ok: false, problems: [`the built product's string/config_defaultDialer is "com.google.android.dialer" from /product/overlay/PixelConfigOverlayCommon.apk, not Alpha`] });
  });
});

describe("Update an Alpha Pixel by cable, and get back (spec/app/image/index.md, \"Story: Update an Alpha Pixel by cable, and get back\"; spec/release/os.md, \"Story: Update an image by hand\")", () => {
  const channel = JSON.parse(readFileSync(place("aosp/pixel10a-ota-channel.json"), "utf8")) as { otaCertificateSha256: string; avbPublicKeySha256: string };
  const fingerprint = (build: number) => `Alpha/alpha_stallion_phone/stallion:17/CP2A.${build}/${build}:user/release-keys`;
  const partitionsByLocation = ["vbmeta", "vbmeta_system", "boot", "vbmeta_vendor", "init_boot"];
  const release = (build: number, rollbackIndex: number) => ({
    schema: 1, kind: "aosp-release-compatibility", product: "alpha_stallion_phone", device: "stallion", channel: "stable",
    build: { fingerprint: fingerprint(build), securityPatch: `2026-${String(build).padStart(2, "0")}-05`, dateUtc: String(1790000000 + build) },
    artifacts: { signedTargetFiles: { file: `signed-target_files-${build}.zip`, sha256: digest(`target files ${build}`) }, ota: { file: `ota-${build}.zip`, sha256: digest(`ota ${build}`), type: "full", incrementalFrom: null } },
    verifiedBoot: {
      publicKeySha256: channel.avbPublicKeySha256, algorithm: "SHA256_RSA4096", chainedPartitions: partitionsByLocation.slice(1),
      images: Object.fromEntries(partitionsByLocation.map(partition => [partition, digest(partition + build)])),
      rollbackIndexes: partitionsByLocation.map((partition, location) => ({ partition, location, index: String(rollbackIndex) })),
    },
    payload: { metadata: { "post-build": fingerprint(build), "post-timestamp": String(1790000000 + build) } },
    certificates: { releasekey: channel.otaCertificateSha256 },
    problems: [], imageBooted: false, signedUpdateApplied: false, releaseQualified: false, deviceAcceptanceVerified: false,
  });

  it("admits a newer signed release of Alpha's one channel and refuses one that would lower the rollback index", async () => {
    const directory = scratch();
    const previous = release(9, 3);
    const installed = write(directory, "installed.json", previous);
    const historical = write(directory, "historical.json", {
      ...previous, verifiedBoot: { publicKeySha256: channel.avbPublicKeySha256, rollbackIndexes: previous.verifiedBoot.rollbackIndexes.slice(0, 1) },
    });
    const current = release(10, 3);
    const candidate = write(directory, "candidate.json", current);
    expect(await run("ota", "check", "--from", historical, "--to", candidate))
      .toMatchObject({ ok: true, value: { admitted: true, executed: false } });
    expect(await run("ota", "check", "--from", installed, "--to", historical))
      .toMatchObject({ ok: false, tag: "SigningRefused", said: "The release has a different verified-boot algorithm or chain" });
    // spec/app/image/index.md, "Alpha has one update channel, stable, for alpha_stallion_phone on stallion, and refuses downgrades": the check reads Alpha's channel without being told to.
    expect(await run("ota", "check", "--from", installed, "--to", candidate))
      .toMatchObject({ ok: true, value: { admitted: true, executed: false } });
    const lower = { ...current, verifiedBoot: { ...current.verifiedBoot, rollbackIndexes: current.verifiedBoot.rollbackIndexes.map(
      point => point.partition === "init_boot" ? { ...point, index: "2" } : point,
    ) } };
    expect(await run("ota", "check", "--from", installed, "--to", write(directory, "lower.json", lower)))
      .toMatchObject({ ok: false, tag: "OtaRefused", said: "A rollback index decreased or disappeared" });
    expect(await run("ota", "check", "--from", installed, "--to", write(directory, "foreign.json", { ...release(10, 3), product: "alpha_cf_x86_64_phone" })))
      .toMatchObject({ ok: false, tag: "SigningRefused", said: "The release belongs to another channel, product, or device" });
  });

  it("gives each operator command Alpha's channel and stock source lock only where it reads them", () => {
    // spec/app/image/index.md, "Each operator command reads Alpha's channel and the stallion stock source lock where it reads one and the operator named none"
    const named = (argv: string[]) => [argv.includes("--channel"), argv.includes("--source-lock")];
    expect(["check", "apply", "status", "fallback", "stock-archive", "verify-stock", "retain-known-good"].map((command) => named(otaArguments([command]))))
      .toEqual([[true, false], [true, false], [false, false], [false, false], [true, true], [false, true], [true, false]]);
    expect(otaArguments(["check", "--channel", "other.json"])).toEqual(["check", "--channel", "other.json"]);
  });

  it('hashes the last byte of a stock archive larger than 2 GiB before refusing the wrong image (spec/release/os.md, "Story: Recover an image")', async () => {
    // spec/release/os.md, "A phone falls back, when steady or interrupted, to the pinned stock factory image or to the known-good release"
    const directory = scratch();
    const file = join(directory, "os.json");
    const archive = join(directory, "factory.zip");
    const os = (...argv: string[]) => run("os", "--ledger", file, ...argv);
    expect(await os("stage")).toMatchObject({ ok: true });
    const before = readFileSync(file, "utf8");
    const fallback = () => os("fallback", "--to", "stock", "--image", archive);
    expect(await fallback()).toMatchObject({ ok: false, tag: "InputUnreadable" });

    writeFileSync(archive, "");
    truncateSync(archive, 2 ** 31);
    writeFileSync(archive, "x", { flag: "a" });
    const refused = await fallback();
    expect(refused).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    expect(refused.ok ? "" : refused.said).toContain("4ec7c05249cde176c7277af25f400dc66e87fabf7158179a191562d4338c42d3");
    expect(readFileSync(file, "utf8")).toBe(before);
  }, 120_000);

  it("keeps the image's updater off until every gate passed, and records a drill only once it was run (spec/release/os.md, \"Story: Enrol the image's updater\"; spec/release/os.md, \"Story: Run the drills\")", async () => {
    const directory = scratch();
    const os = (...argv: string[]) => run("os", "--ledger", join(directory, "os.json"), ...argv);
    // spec/release/os.md, "A drill's result is recorded by the release owner only once that drill has been run, and a failed drill takes back physical recovery and turns the updater off"
    expect(await os("drill", "--drill", "signed-update", "--passed")).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    // spec/release/os.md, "Enrolment is staged only with exactly the pinned profile, and staged disabled"
    expect(await os("stage")).toMatchObject({ ok: true, value: { staged: true, enabled: false } });
    // spec/release/os.md, "The updater is enabled only when every gate has passed"
    expect(await os("enable")).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    // spec/release/os.md, "Two release records are compatible only from the installed build to a newer one of the pinned product, device and keys that wipes nothing"
    expect(await os("check", "--from", "stock", "--to", write(directory, "wiping.json", { ...release(10, 3), payload: { metadata: { "ota-wipe": "yes" } } }))).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    expect(await os("check", "--from", "stock", "--to", write(directory, "candidate.json", release(10, 3)))).toMatchObject({ ok: true, value: { apply: "Checked" } });
    // spec/release/os.md, "A checked update is applied with a journal, can be interrupted, and resumes from the journal"
    for (const step of ["start", "interrupt", "resume", "finish"]) expect((await os(step)).ok).toBe(true);
    expect(await os("drill", "--drill", "interrupted-update", "--passed")).toMatchObject({ ok: true, value: { drills: { signedUpdate: "NotRun", interruptedUpdate: "Passed" } } });
    // spec/release/os.md, "A gate passes once, and physical recovery only after all four drills passed"
    expect(await os("pass", "--gate", "physical-recovery")).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    // spec/release/os.md, "A phone falls back, when steady or interrupted, to the pinned stock factory image or to the known-good release": only the pinned factory archive is flashed.
    writeFileSync(join(directory, "factory.zip"), "another archive");
    expect(await os("fallback", "--to", "stock", "--image", join(directory, "factory.zip"))).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    expect(await os("retain-known-good")).toMatchObject({ ok: true, value: { knownGood: 1790000010 } });
    expect(await os("fallback", "--to", "known-good")).toMatchObject({ ok: true, value: { seen: { rollbackRan: true } } });
  });
});

describe("Ship what Alpha is built from, with its licences (spec/app/image/licences.md, \"Story: Ship what Alpha is built from, with its licences\")", () => {
  it("lists every shipped part with its licence and flags, and writes the same inventory as a bill of materials", () => {
    const found = inventory();
    const entry = (name: string) => found.notices.find((notice) => notice.name === name);
    // spec/app/image/licences.md, "An open-source licence never blocks a release; a bundled font blocks it only when its check could not run, or, on the owner's word, when it has no licence recorded"
    expect(found.fontCheck).toBe("FontResolved");
    expect(entry("Denton typeface")).toMatchObject({ license: "LicenseRef-Commercial-Font", flags: ["proprietary-licence-held-outside-repo"] });
    expect(entry("Public Sans")).toMatchObject({ license: "OFL-1.1", flags: [] });
    expect(entry("react")).toMatchObject({ license: "MIT", flags: [] });
    expect(entry("rolldown")).toMatchObject({ license: "MIT" });
    expect(entry("fsevents")).toBeUndefined();
    expect(entry("elizaOS (@elizaos/agent, @elizaos/os, @elizaos/cloud)")).toMatchObject({ license: "MIT" });
    expect(found.notices.some((notice) => notice.name.startsWith("@elizaos/") || notice.name.startsWith("@repo/"))).toBe(false);
    // spec/app/image/licences.md, "A licence identifier belongs to one family, and each family has its flags": what the Android classpath cannot name is flagged unknown, never dropped.
    expect(entry("com.google.android.gms:play-services-auth")).toMatchObject({ license: "UNKNOWN", flags: ["unknown-licence"] });
    const directory = scratch();
    const sbom = join(directory, "sbom.json");
    licences(["--into", directory, "--sbom", sbom]);
    const bill = JSON.parse(readFileSync(sbom, "utf8")) as { bomFormat: string; components: { name: string; properties: unknown[] }[] };
    expect([bill.bomFormat, bill.components.length]).toEqual(["CycloneDX", found.notices.length]);
    expect(bill.components.find((component) => component.name === "Denton typeface")?.properties).toEqual([{ name: "alpha:licence-flag", value: "proprietary-licence-held-outside-repo" }]);
  }, 300_000);
});

const channelBase = manifestUrl().slice(0, manifestUrl().lastIndexOf("/") + 1);
const enrolledSigner = JSON.parse(readFileSync(place("aosp/signing/release-signer.json"), "utf8")) as { signerSha256: string };
// spec/app/image/index.md, "Story: Sign Alpha's releases with one key"
it("Refuses any rotation alongside the enrolled signer", () => {
  expect(enrolledSigner.signerSha256).toMatch(/^[a-f0-9]{64}$/i);
  expect(signerRecordAdmitted({ rotation: Object.hasOwn(enrolledSigner, "apkSigningRotation") })).toBe(true);
  for (const apkSigningRotation of [null, {}, { lineage: "old" }]) {
    const record = { ...enrolledSigner, apkSigningRotation };
    expect(signerRecordAdmitted({ rotation: Object.hasOwn(record, "apkSigningRotation") })).toBe(false);
  }
});

const testSignerRecord = (directory: string, versionCode: number | null = null) => write(directory, "release-signer.json", {
  ...enrolledSigner, lastRelease: { versionCode, versionName: null, recordedAt: null },
});

/**
 * Alpha's channel on GitHub as a journey keeps it: the stable release's assets by name, and what anyone downloads
 * from their addresses. An upload under a kept name fails unless it clobbers, as `gh release upload` does.
 */
function channelAt(
  assets: Record<string, Uint8Array> = {},
  recordFile = testSignerRecord(scratch()),
  base = channelBase,
  redirectsFor?: (url: string) => number,
) {
  const uploads: string[] = [];
  const reads: string[] = [];
  const port: ChannelPort = {
    assets: Effect.sync(() => new Map(Object.entries(assets).map(([name, bytes]) => [name, digestOf(bytes)]))),
    upload: (file, name, clobber) => Effect.suspend(() => {
      if (Object.hasOwn(assets, name) && !clobber) return Effect.fail(new ReleaseRefused({ message: `${name} already exists` }));
      assets[name] = readFileSync(file);
      uploads.push(name);
      return Effect.void;
    }),
    read: (url, bound) => Effect.suspend(() => {
      reads.push(url);
      const key = url.startsWith(base) ? url.slice(base.length) : (base === channelBase ? url : undefined);
      const bytes = key === undefined ? undefined : assets[key];
      if (bytes === undefined) return Effect.fail(new ReleaseRefused({ message: `${url} answered 404`, httpStatus: 404 }));
      if (bytes.length > bound) return Effect.fail(new ReleaseRefused({ message: `${url} exceeds the bound` }));
      const redirects = redirectsFor?.(url);
      return Effect.succeed({ size: bytes.length, sha256: digestOf(bytes), bytes, ...(redirects === undefined ? {} : { redirects }) });
    }),
    recordFile,
  };
  return { assets, uploads, reads, port };
}
const json = (value: unknown) => new TextEncoder().encode(JSON.stringify(value));

/** What a `pnpm release` command answered over `port`: its result, or the tag and words of the failure it ended with. */
const releasedOver = (port: ChannelPort) => async (...argv: string[]) => {
  const exit = await Effect.runPromiseExit(release(argv, port));
  if (Exit.isSuccess(exit)) return { ok: true as const, value: exit.value as Record<string, unknown> };
  const failure = Cause.squash(exit.cause) as { _tag?: string; message?: string };
  return { ok: false as const, tag: failure._tag, said: failure.message ?? "" };
};
const released = (...argv: string[]) => releasedOver(channelAt().port)(...argv);

// spec/release/index.md, "Story: Publish a release"
describe("Publish a release", () => {
  // spec/release/index.md, "Phones read the launcher channel from the stable release of Alpha's repository, AlphaPhone/alpha, known by its permanent id; APKs kept under alternate repository slugs stay valid"
  it("names the one launcher channel, and keeps the APKs of alternate repository slugs", async () => {
    expect(await released("channel")).toEqual({ ok: true, value: {
      repository: "AlphaPhone/alpha", repositoryId: 1396333361, tag: "app-stable-alphacompute",
      manifestUrl: "https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-update-stable.json",
    } });
    expect([
      kept("https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-phone-120.apk", 120),
      kept("https://github.com/eliza-research/alpha/releases/download/app-stable-alphacompute/alpha-phone-114.apk", 114),
      kept("https://github.com/alphacompute/alpha/releases/download/app-stable/alpha-phone-80.apk", 80),
      kept("https://github.com/someone/alpha/releases/download/app-stable-alphacompute/alpha-phone-80.apk", 80),
      kept("https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-phone-80.apk", 81),
    ]).toEqual([true, true, true, false, false]);
    const checkProducer = execFileSync("python3", ["-c", [
      "import sys; sys.path.insert(0, 'scripts/ci'); import app_update_producer as p",
      "commit = 'a' * 40; sha = 'b' * 64",
      "plan = {'producerKind': p.CANDIDATE, 'producerRunId': '100', 'artifactId': '200', 'producerRunAttempt': 1, 'versionCode': 125, 'alphaCommit': commit, 'sdkCommit': commit, 'candidateReceiptSHA256': sha, 'archiveBytes': 1024, 'archiveSHA256': sha, 'updateChannel': {'kind': 'public'}, 'privateStorage': {'bucket': p.PRIVATE_APK_BUCKET}}",
      "def api(full_name, repo_id=1396333361):",
      "  def call(ep):",
      "    if '/attempts/' in ep: return {'id': 100, 'run_attempt': 1, 'run_number': 125, 'event': 'push', 'head_branch': 'main', 'head_sha': commit, 'workflow_id': p.WORKFLOW_ID, 'path': p.WORKFLOW, 'status': 'completed', 'conclusion': 'success', 'repository': {'id': repo_id, 'full_name': full_name}, 'head_repository': {'id': repo_id, 'full_name': full_name}}",
      "    return {'id': 200, 'expired': False, 'name': f'app-native-candidate-125-{commit}-100-1', 'size_in_bytes': 1024, 'digest': 'sha256:' + sha, 'workflow_run': {'id': 100, 'head_sha': commit, 'head_branch': 'main', 'repository_id': repo_id, 'head_repository_id': repo_id}}",
      "  return call",
      "p.verify_github_candidate(plan, api('AlphaPhone/alpha'))",
      "p.verify_github_candidate(plan, api('eliza-research/alpha'))",
      "bad = False",
      "try: p.verify_github_candidate(plan, api('other/alpha'))",
      "except ValueError: bad = True",
      "assert bad",
      "import json, subprocess",
      "from unittest.mock import patch",
      "source = {'pushRun': '100', 'pushAttempt': '2', 'sourceSha': commit, 'version': 1125}",
      "def github(args, **options):",
      "  run_id, *rest = args[-1].split('/runs/')[1].split('/')",
      "  row = api('AlphaPhone/alpha')('/attempts/fixture')",
      "  row.update(id=int(run_id), run_attempt=int(rest[-1]) if rest else 1, event='push' if run_id == '100' else 'workflow_dispatch', path='.github/workflows/release.yml')",
      "  return subprocess.CompletedProcess(args, 0, stdout=json.dumps(row).encode())",
      "unsigned = {**source, 'prepareRun': '101', 'prepareAttempt': '3', 'bucket': p.PRIVATE_APK_BUCKET, 'object': p.launcher_object(source, '101', '3'), 'generation': '12', 'bytes': 100, 'sha256': sha, 'planSha256': sha}",
      "with patch('subprocess.run', side_effect=github):",
      "  assert p.delivery_source({'candidateRunId': 100}) == commit",
      "  assert p.delivery_source({'candidateRunId': 101, 'number': 1125, 'unsignedCandidate': unsigned}) == commit",
      "  try: p.delivery_source({'candidateRunId': 101})",
      "  except ValueError: pass",
      "  else: raise AssertionError('a prepare run was admitted as a legacy source push')",
    ].join("\n")], { cwd: place("../.."), encoding: "utf8" });
    expect(checkProducer).toBe("");
  });

  // spec/release/index.md, "A build is a candidate only when its verification recorded it distributable: no test mocks, the production bundle audit passed, Alpha's one signer, the runtime packaged with its notices, an on-device voice slot, and for an image its platform certificate"
  it("refuses a build its verification recorded with test mocks, and one with no row at all", async () => {
    const directory = scratch();
    const mocked = await released("blockers", "--apk-manifest", write(directory, "mocked.json", { results: [{ variant: "launcher", mode: "release", testMocks: true }] }));
    const empty = await released("blockers", "--apk-manifest", write(directory, "empty.json", { results: [] }));
    expect([mocked.ok, mocked.ok ? "" : mocked.said.includes("\"mocks\":true"), empty.ok]).toEqual([false, true, false]);
  });

  it("uploads the admitted APK once, moves the manifest only after anyone downloads exactly its bytes, reads it back and records it (spec/release/index.md, \"The manifest is moved only after the download was verified, with the APK still in the channel's final inventory, the channel unchanged since publishing began, and the version above the floor and the published version as they are then\")", async () => {
    const directory = scratch();
    const recordFile = testSignerRecord(directory);
    const channel = channelAt({ "alpha-update-stable.json": json({ versionCode: 121 }), "alpha-phone-121.apk": json("alpha 121") }, recordFile);
    const now = Math.floor(Date.now() / 3_600_000);
    const delivered = (number: number, age = 0) => {
      const file = join(directory, `run-${number}.json`);
      const run = ledger<Channel.Channel, Channel.Event>(Channel, file);
      run.take({ type: "build", number, attempt: 1, blockers: Channel.clear });
      run.take({ type: "mirror", existing: false, sameBytes: false });
      run.take({ type: "makePlan", attempt: 1 });
      run.take({ type: "review" });
      run.take({ type: "sign", guarded: true, signers: 1, rotation: false });
      run.take({ type: "deliver", now: now - age });
      const apk = join(directory, `alpha-phone-${number}.apk`);
      writeFileSync(apk, `alpha ${number} signed`);
      const bytes = readFileSync(apk);
      const manifestFile = write(directory, `manifest-${number}.json`, {
        schema: "alpha-update/v1", variant: "launcher", versionCode: number, versionName: "0.1.0", signerSha256: enrolledSigner.signerSha256,
        apkUrl: apkUrl(number), sha256: digestOf(bytes), sizeBytes: bytes.length,
      });
      const read = { sha256: digestOf(bytes), apk: { launcher: true, signer: true, version: number, debuggable: false, bytes: bytes.length, entries: true } };
      return { run, file, apk, manifestFile, read };
    };
    const published = async (release: ReturnType<typeof delivered>, port: ChannelPort = channel.port, delays: readonly number[] = []) => {
      const exit = await Effect.runPromiseExit(publishRelease({ ...release, port }, delays));
      return Exit.isSuccess(exit) ? { ok: true as const, state: exit.value } : { ok: false as const, said: String(Cause.squash(exit.cause)) };
    };
    // spec/release/index.md, "The anonymous download must return the exact size and digest before anything else moves"; spec/release/index.md, "Reading the manifest back settles it: naming this release confirms it, naming an older one sends the same candidate back to repair it, and naming a newer one means another release overtook this one"
    const first = delivered(122);
    const original = JSON.parse(readFileSync(first.file, "utf8")) as { state: Channel.Channel; taken: unknown[] };
    const historical = { ...original, state: { ...original.state, qualifiedAt: 0 } };
    const archive = write(directory, "historical-delivery.json", historical);
    for (const extra of [{ qualifiedAt: 1 }, { stage: "Planned" }, { unexpected: true }]) {
      const invalid = write(directory, "invalid-delivery.json", { ...historical, state: { ...historical.state, ...extra } });
      expect(() => launcherLedger(invalid)).toThrow("holds no state the spec allows");
    }
    copyFileSync(archive, first.file);
    first.run = launcherLedger(first.file);
    expect(readFileSync(first.file)).toEqual(readFileSync(archive));
    expect(await published(first)).toMatchObject({ ok: true, state: { stage: "Published", pointer: 122, pointerRead: true, reused: false } });
    expect(channel.uploads).toEqual(["alpha-phone-122.apk", "alpha-update-stable.json"]);
    expect(JSON.parse(readFileSync(archive, "utf8"))).toEqual(historical);
    // spec/release/index.md, "Recording the release raises the floor to its version, only once the manifest was read back naming it"
    expect(await releasedOver(channel.port)("record", "--run", first.file, "--manifest", first.manifestFile)).toMatchObject({ ok: true, value: { lastRelease: { versionCode: 122 }, state: { stage: "Recorded", floor: 122 } } });
    expect((JSON.parse(readFileSync(recordFile, "utf8")) as { lastRelease: { versionCode: number } }).lastRelease.versionCode).toBe(122);
    // spec/release/index.md, "The delivered APK is uploaded while the receipt is valid, above the floor and the published version; one already on the channel is never overwritten, only reused": a damaged APK left by a delivery that failed half way is reused, never verifies, and nothing moves.
    channel.assets["alpha-phone-123.apk"] = json("half an upload");
    const damaged = delivered(123);
    const damagedResult = await published(damaged);
    expect(damagedResult.ok).toBe(false);
    expect(damagedResult.ok ? "" : damagedResult.said).toContain("not the admitted APK");
    expect([channel.uploads.length, damaged.run.state.stage, damaged.run.state.reused, JSON.parse(new TextDecoder().decode(channel.assets["alpha-update-stable.json"]))]).toEqual([2, "Uploaded", true, {
      schema: "alpha-update/v1", variant: "launcher", versionCode: 122, versionName: "0.1.0", signerSha256: enrolledSigner.signerSha256,
      apkUrl: apkUrl(122), sha256: first.read.sha256, sizeBytes: first.read.apk.bytes,
    }]);
    // spec/release/index.md, "The upload happens before the receipt expires"
    const stale = delivered(124, 30);
    const staleResult = await published(stale);
    expect(staleResult.ok).toBe(false);
    expect(staleResult.ok ? "" : staleResult.said).toContain("refuses the upload");
    // spec/release/index.md, "The channel's retained APKs raise the floor: a candidate is numbered, and a release published, only above every APK any writer keeps there"
    channel.assets["alpha-phone-130.apk"] = json("alpha 130");
    const floorResult = await published(delivered(125));
    expect(floorResult.ok).toBe(false);
    expect(floorResult.ok ? "" : floorResult.said).toContain("refuses the upload");
    delete channel.assets["alpha-phone-130.apk"];
    // spec/release/index.md, "A manifest that did not take can be repaired by the same candidate": a manifest that still names the older release sends the candidate back, and moving it again settles it.
    const stuck = { ...channel.port, upload: (file: string, name: string, clobber: boolean) => name === "alpha-update-stable.json" ? Effect.void : channel.port.upload(file, name, clobber) };
    const repaired = delivered(126);
    expect(await published(repaired, stuck)).toMatchObject({ ok: false });
    expect(repaired.run.state).toMatchObject({ stage: "Verified", pointer: 122 });
    expect(await published(repaired)).toMatchObject({ ok: true, state: { stage: "Published", pointer: 126, pointerRead: true } });
    // spec/release/index.md, "Another release can overtake this one"
    const overtaking = { ...channel.port, upload: (file: string, name: string, clobber: boolean) => name === "alpha-update-stable.json" ? Effect.sync(() => { channel.assets[name] = json({ versionCode: 140 }); }) : channel.port.upload(file, name, clobber) };
    const overtaken = delivered(127);
    expect(await published(overtaken, overtaking)).toMatchObject({ ok: false });
    expect(overtaken.run.state).toMatchObject({ stage: "Abandoned", pointer: 140, floor: 140 });
    // spec/release/index.md, "A previously moved launcher manifest can be confirmed without writing it again once the exact public manifest and retained APK are read back"
    execFileSync("python3", ["-c", String.raw`
import subprocess, sys
from unittest.mock import patch
sys.path.insert(0, "scripts/ci")
import app_update_producer as producer
stamp = "2026-12-01T10:55:18.3495408Z "
digest = "sha256:" + "a" * 64
delivery = stamp + f"- release-delivery-42-2 (ID: 70, Size: 1647, Expected Digest: {digest})"
measured = stamp + "SHA256 digest of downloaded artifact is " + "a" * 64
downloaded = delivery + "\r\n" + measured
ledger = stamp + "Artifact release-ledger.zip successfully finalized. Artifact ID 71"
def step(number, action, outcome):
    return {"number": number, "name": f"Run actions/{action}-artifact@v5", "status": "completed", "conclusion": outcome}
job = {"id": 85, "steps": [step(4, "upload", "skipped"), step(6, "download", "success"), step(11, "upload", "success")]}
prefix = "repos/AlphaPhone/alpha/actions/jobs/85/steps/"
logs = {prefix + "6/logs": downloaded, prefix + "11/logs": ledger}
def github(args, **options):
    return subprocess.CompletedProcess(args, 0, stdout=logs[args[-1]].encode("utf-8-sig"))
with patch("subprocess.run", side_effect=github):
    assert producer.published_artifact_record(job, "download", producer.RELEASE_DELIVERY_ARTIFACT) == ("42", "2", "70", digest)
    assert producer.published_artifact_record(job, "upload", producer.RELEASE_LEDGER_ARTIFACT) == ("71",)
    for bad_upload in (delivery, ledger + "\r\n" + ledger):
        logs[prefix + "11/logs"] = bad_upload
        try: producer.published_artifact_record(job, "upload", producer.RELEASE_LEDGER_ARTIFACT)
        except ValueError: pass
        else: raise AssertionError("Invalid original publication ledger admitted")
    for bad_download in (delivery, downloaded[:-1] + "b", downloaded + "\r\n" + measured):
        logs[prefix + "6/logs"] = bad_download
        try: producer.published_artifact_record(job, "download", producer.RELEASE_DELIVERY_ARTIFACT)
        except ValueError: pass
        else: raise AssertionError("Unverified original publication delivery admitted")
    siblings = {**job, "steps": [*job["steps"], step(15, "download", "success")]}
    for first, second in ((delivery, measured), (delivery, downloaded), (downloaded, downloaded)):
        logs[prefix + "6/logs"] = first
        logs[prefix + "15/logs"] = second
        try: producer.published_artifact_record(siblings, "download", producer.RELEASE_DELIVERY_ARTIFACT)
        except ValueError: pass
        else: raise AssertionError("Split or competing download evidence admitted")
    logs[prefix + "6/logs"] = downloaded
    logs[prefix + "15/logs"] = stamp + "- unrelated (ID: 72, Size: 1)" + "\r\n" + measured[:-1] + "b"
    assert producer.published_artifact_record(siblings, "download", producer.RELEASE_DELIVERY_ARTIFACT) == ("42", "2", "70", digest)
`], { cwd: place("../..") });
    const delayed = delivered(141);
    const previous = channel.assets["alpha-update-stable.json"];
    const lagging = { ...channel.port, read: (url: string, bound: number) => Effect.gen(function* () {
      if (url === manifestUrl() && channel.assets["alpha-update-stable.json"] !== previous && (yield* Clock.currentTimeMillis) < 180_000) {
        return { size: previous.length, sha256: digestOf(previous), bytes: previous };
      }
      return yield* channel.port.read(url, bound);
    }) };
    const writes = channel.uploads.length;
    const settled = await Effect.runPromise(Effect.gen(function* () {
      const publishing = yield* Effect.forkChild(publishRelease({ ...delayed, port: lagging }));
      yield* TestClock.adjust("4 minutes");
      return yield* Fiber.join(publishing);
    }).pipe(Effect.provide(TestClock.layer())));
    expect(settled).toMatchObject({ stage: "Published", pointer: 141, pointerRead: true });
    expect(channel.uploads.slice(writes)).toEqual(["alpha-phone-141.apk", "alpha-update-stable.json"]);
    const archived = delivered(142);
    const staleChannel = { ...channel.port, read: (url: string, bound: number) =>
      url === manifestUrl() && channel.assets["alpha-phone-142.apk"] && archived.run.state.stage === "Published"
        ? Effect.succeed({ size: previous.length, sha256: digestOf(previous), bytes: previous }) : channel.port.read(url, bound) };
    expect(await published(archived, staleChannel)).toMatchObject({ ok: false });
    expect(archived.run.state).toMatchObject({ stage: "Verified", pointerRead: false });
    const writesAfterPublication = [...channel.uploads];
    const exactManifest = channel.assets["alpha-update-stable.json"];
    const exactApk = channel.assets["alpha-phone-142.apk"];
    const reconcile = () => Effect.runPromiseExit(reconcilePublication({ ...archived, port: channel.port }));
    channel.assets["alpha-update-stable.json"] = json({ versionCode: 142 });
    expect(Exit.isFailure(await reconcile())).toBe(true);
    channel.assets["alpha-update-stable.json"] = exactManifest;
    channel.assets["alpha-phone-142.apk"] = json("different bytes");
    expect(Exit.isFailure(await reconcile())).toBe(true);
    channel.assets["alpha-phone-142.apk"] = exactApk;
    const replacedAtOrigin = { ...channel.port, assets: Effect.map(channel.port.assets, (assets) =>
      new Map(assets).set("alpha-phone-142.apk", digest("replaced origin APK"))) };
    expect(Exit.isFailure(await Effect.runPromiseExit(reconcilePublication({ ...archived, port: replacedAtOrigin })))).toBe(true);
    channel.assets["alpha-phone-1000000000.apk"] = json("next candidate");
    expect(Exit.isFailure(await reconcile())).toBe(true);
    delete channel.assets["alpha-phone-1000000000.apk"];
    const resumed = await reconcile();
    expect(Exit.isSuccess(resumed) && resumed.value).toMatchObject({ stage: "Published", pointer: 142, pointerRead: true });
    expect(Exit.isSuccess(await reconcile())).toBe(true);
    expect(channel.uploads).toEqual(writesAfterPublication);
    const untouched = delivered(144);
    expect(Exit.isFailure(await Effect.runPromiseExit(reconcilePublication({ ...untouched, port: channel.port })))).toBe(true);
    const ambiguous = delivered(145);
    const lostResponse = { ...channel.port, upload: (file: string, name: string, clobber: boolean) => Effect.gen(function* () {
      yield* channel.port.upload(file, name, clobber);
      if (name === "alpha-update-stable.json") return yield* new ReleaseRefused({ message: "upload response disconnected" });
    }) };
    expect(await published(ambiguous, lostResponse)).toMatchObject({ ok: false });
    expect(ambiguous.run.history.at(-1)).toMatchObject({ type: "beginPointerMove" });
    const recoveredIntent = await Effect.runPromiseExit(reconcilePublication({ ...ambiguous, port: channel.port }));
    expect(Exit.isSuccess(recoveredIntent) && recoveredIntent.value).toMatchObject({ stage: "Published", pointer: 145, pointerRead: true });
    const recordIntent = () => releasedOver(channel.port)("record", "--run", ambiguous.file, "--manifest", ambiguous.manifestFile);
    const savedSigner = readFileSync(recordFile, "utf8");
    write(directory, "release-signer.json", { ...JSON.parse(savedSigner) as object, lastRelease: { versionCode: 146 } });
    expect(await recordIntent()).toMatchObject({ ok: false });
    writeFileSync(recordFile, savedSigner);
    const sealedManifest = readFileSync(ambiguous.manifestFile);
    const validOffer = JSON.parse(sealedManifest.toString("utf8")) as Record<string, unknown>;
    for (const change of [{ signerSha256: digest("different signer") }, { variant: "companion" }, { schema: "other" }, { sizeBytes: 0 }]) {
      const invalid = json({ ...validOffer, ...change });
      writeFileSync(ambiguous.manifestFile, invalid);
      channel.assets["alpha-update-stable.json"] = invalid;
      expect(await recordIntent()).toMatchObject({ ok: false });
    }
    writeFileSync(ambiguous.manifestFile, sealedManifest);
    channel.assets["alpha-update-stable.json"] = sealedManifest;
    const apkResponses = [404, 429, 503, 200];
    const returnedApkResponses: number[] = [];
    const recordingChannel: ChannelPort = {
      ...channel.port,
      read: (url, bound) => Effect.gen(function* () {
        if (url === apkUrl(145)) {
          const status = apkResponses.shift() ?? 200;
          returnedApkResponses.push(status);
          if (status !== 200) return yield* new ReleaseRefused({ message: `APK answered ${status}`, httpStatus: status });
        }
        if (url === manifestUrl() && (yield* Clock.currentTimeMillis) < 30_000) {
          return { size: exactManifest.length, sha256: digestOf(exactManifest), bytes: exactManifest };
        }
        return yield* channel.port.read(url, bound);
      }),
      assets: Effect.gen(function* () {
        const assets = yield* channel.port.assets;
        return (yield* Clock.currentTimeMillis) < 60_000 ? new Map(assets).set("alpha-update-stable.json", digestOf(exactManifest)) : assets;
      }),
    };
    const writesBeforeRecord = [...channel.uploads];
    const beforeRecord = readFileSync(ambiguous.file, "utf8");
    for (const outcome of ["denied", "wrong bytes"] as const) {
      const failedRead = { ...channel.port, read: (url: string, bound: number) => url !== apkUrl(145) ? channel.port.read(url, bound)
        : outcome === "denied" ? Effect.fail(new ReleaseRefused({ message: "APK answered 403", httpStatus: 403 }))
          : Effect.succeed({ bytes: json(outcome), sha256: digest(outcome), size: json(outcome).length }) };
      const refused = await releasedOver(failedRead)("record", "--run", ambiguous.file, "--manifest", ambiguous.manifestFile);
      expect(refused.ok ? "" : refused.said).toContain(outcome === "denied" ? "APK answered 403" : "does not match");
      expect(readFileSync(ambiguous.file, "utf8")).toBe(beforeRecord);
      expect(readFileSync(recordFile, "utf8")).toBe(savedSigner);
    }
    const overtakenDuringDownload = { ...channel.port, read: (url: string, bound: number) => Effect.gen(function* () {
      const served = yield* channel.port.read(url, bound);
      if (url === apkUrl(145)) channel.assets["alpha-phone-146.apk"] = json("higher release");
      return served;
    }) };
    const refusedAdvance = await releasedOver(overtakenDuringDownload)("record", "--run", ambiguous.file, "--manifest", ambiguous.manifestFile);
    expect(refusedAdvance.ok ? "" : refusedAdvance.said).toContain("newer APK 146");
    delete channel.assets["alpha-phone-146.apk"];
    const missingPointer = { ...channel.port, read: (url: string, bound: number) => url === manifestUrl()
      ? Effect.fail(new ReleaseRefused({ message: "stable manifest returned HTTP 404", httpStatus: 404 })) : channel.port.read(url, bound) };
    const expired = await Effect.runPromise(Effect.gen(function* () {
      const recording = yield* Effect.forkChild(Effect.exit(release(["record", "--run", ambiguous.file, "--manifest", ambiguous.manifestFile], missingPointer)));
      yield* TestClock.adjust("11 minutes");
      return yield* Fiber.join(recording);
    }).pipe(Effect.provide(TestClock.layer())));
    expect(Exit.isFailure(expired) && String(Cause.squash(expired.cause))).toContain("cannot record launcher 145");
    expect(readFileSync(ambiguous.file, "utf8")).toBe(beforeRecord);
    expect(readFileSync(recordFile, "utf8")).toBe(savedSigner);
    const recordedAfterLag = await Effect.runPromise(Effect.gen(function* () {
      const recording = yield* Effect.forkChild(release(["record", "--run", ambiguous.file, "--manifest", ambiguous.manifestFile], recordingChannel));
      yield* TestClock.adjust("40 seconds");
      expect(readFileSync(recordFile, "utf8")).toBe(savedSigner);
      yield* TestClock.adjust("1 minute");
      return yield* Fiber.join(recording);
    }).pipe(Effect.provide(TestClock.layer())));
    expect(recordedAfterLag).toMatchObject({ lastRelease: { versionCode: 145, versionName: "0.1.0" }, state: { stage: "Recorded" } });
    expect(returnedApkResponses).toEqual([404, 429, 503, 200]);
    expect(channel.uploads).toEqual(writesBeforeRecord);
    writeFileSync(recordFile, savedSigner);
    expect(await recordIntent()).toMatchObject({ ok: true, value: { lastRelease: { versionCode: 145 }, state: { stage: "Recorded" } } });
    expect((JSON.parse(readFileSync(ambiguous.file, "utf8")) as { taken: Channel.Event[] }).taken.filter((event) => event.type === "record")).toHaveLength(1);
  });

  // spec/release/index.md, "A manifest names the release by a version name of 1 to 64 characters with no control character, and by notes of at most 500, as phones show them"
  it("refuses a manifest whose name or notes a phone would not show", async () => {
    const directory = scratch();
    const long = await released("manifest", "--apk", join(directory, "alpha-phone-122.apk"), "--version", "122", "--notes", "x".repeat(501), "--out", join(directory, "m.json"));
    expect(long).toMatchObject({ ok: false, tag: "UsageError" });
    expect(long.ok ? "" : long.said).toContain("notes of at most 500");
  });

  // spec/app/image/index.md, "Story: Sign Alpha's releases with one key"
  it("reports the channel healthy only for a launcher of Alpha's one key that meets the version floors, kept and served exactly (spec/release/index.md, \"The channel is healthy only while its manifest names a launcher of Alpha's one key, above the minimum release code and at least the last recorded release, at an address it keeps, served with exactly its size and digest\")", async () => {
    const apk = json("alpha 122");
    const offer = { schema: "alpha-update/v1", variant: "launcher", versionCode: 122, signerSha256: enrolledSigner.signerSha256, apkUrl: apkUrl(122), sha256: digestOf(apk), sizeBytes: apk.length };
    const status = (manifest: unknown, recordFile?: string) => releasedOver(channelAt({ "alpha-update-stable.json": json(manifest), "alpha-phone-122.apk": apk }, recordFile).port)("status");
    expect(await status(offer)).toMatchObject({ ok: true, value: { versionCode: 122, kept: true, exact: true } });
    expect(await status(offer, testSignerRecord(scratch(), 122))).toMatchObject({ ok: true, value: { versionCode: 122 } });
    expect(await status(offer, testSignerRecord(scratch(), 123))).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    expect(await status({ ...offer, sizeBytes: apk.length - 1 })).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    for (const unhealthy of [{ signerSha256: digest("another key") }, { variant: "companion" }, { sha256: digest("other bytes") }]) {
      const checked = await status({ ...offer, ...unhealthy });
      expect(checked.ok).toBe(false);
      expect(checked.ok ? "" : checked.said).toContain("not healthy");
    }
    for (const change of [
      { apkUrl: apkUrl(123) }, { versionCode: "122" }, { signerSha256: digest("other signer") },
      { schema: "other" }, { variant: "companion" }, { sizeBytes: 0 }, { sizeBytes: 2 ** 31 + 1 },
    ]) {
      const channel = channelAt({ "alpha-update-stable.json": json({ ...offer, ...change }) });
      const run = releasedOver(channel.port);
      const record = join(scratch(), "before.json");
      expect(await run("status")).toMatchObject({ ok: false, tag: "ReleaseRefused" });
      expect(await run("readback", "--serial", "offline", "--unattended", "--record", record)).toMatchObject({ ok: false, tag: "ReleaseRefused" });
      expect(channel.reads).toEqual([manifestUrl(), manifestUrl()]);
      expect(existsSync(record)).toBe(false);
    }
    const previousUrl = apkUrl(122, "eliza-research/alpha", "app-stable");
    const retained = channelAt({ "alpha-update-stable.json": json({ ...offer, apkUrl: previousUrl }), [previousUrl]: apk });
    expect(await releasedOver(retained.port)("status")).toMatchObject({ ok: true, value: { versionCode: 122, kept: true, exact: true } });
    expect(retained.reads).toEqual([manifestUrl(), previousUrl]);
    // spec/release/index.md, "Phones read the launcher channel from the stable release of Alpha's repository, AlphaPhone/alpha, known by its permanent id; APKs kept under alternate repository slugs stay valid": the Android build reads the manifest from the very address the release publishes.
    const host = JSON.parse(readFileSync(place("android/host.json"), "utf8")) as { buildConfigFields: { name: string; value: unknown }[]; osModules: { module: string }[] };
    expect(host.buildConfigFields.find((field) => field.name === "ALPHA_UPDATE_MANIFEST_URL")?.value).toBe(manifestUrl());
    expect(host.osModules.some((entry) => entry.module === "reminders")).toBe(true);
    expect(readFileSync(place("android/app/src/main/java/ai/alphacompute/alphaphone/MainActivity.java"), "utf8")).toContain("registerPlugin(AlphaRemindersPlugin.class)");
    expect(readFileSync(place("android/app/manifests/main/AndroidManifest.xml"), "utf8")).toContain('android:name=".AlphaReminderReceiver"');
  });

  // spec/release/index.md, "The anonymous download must return the exact size and digest before anything else moves"
  it("stages renamed GitHub release uploads under the exact asset filename without a #label and always cleans up", async () => {
    const directory = scratch();
    const apk = join(directory, "launcher-release.apk");
    writeFileSync(apk, "signed-apk-bytes");
    const manifest = join(directory, "alpha-update-stable.json");
    writeFileSync(manifest, "{\"versionCode\":1174}\n");

    const calls: string[][] = [];
    let observedUploadPath = "";
    let observedTarget = "";
    let observedContent = "";
    let failUpload = false;
    const assetPage = Array.from({ length: 100 }, (_, index) => JSON.stringify([`retained-${index}.zip`, null]));

    const channel = createGithubChannel((...args) => Effect.suspend(() => {
      calls.push(args);
      if (args[0] === "release" && args[1] === "view" && args[2] === "app-stable-alphacompute") return Effect.succeed("12345\n");
      if (args[1] === "repos/AlphaPhone/alpha/releases/12345/assets?per_page=100") {
        const more = args.includes("--paginate") ? [JSON.stringify(["alpha-phone-1435.apk", `sha256:${digest("signed APK")}`])] : [];
        return Effect.succeed([...assetPage, ...more].join("\n"));
      }
      if (args[0] === "api") return Effect.succeed("1396333361\n");
      if (args[0] === "release" && args[1] === "upload") {
        observedUploadPath = args[args.length - 1] ?? "";
        observedTarget = realpathSync(observedUploadPath);
        observedContent = readFileSync(observedUploadPath, "utf8");
        if (failUpload) return Effect.fail(new ReleaseRefused({ message: "upload boom" }));
        return Effect.succeed("");
      }
      return Effect.fail(new ReleaseRefused({ message: `unexpected gh call: ${args.join(" ")}` }));
    }));

    const inventory = await Effect.runPromise(channel.assets);
    expect(inventory.size).toBe(101);
    expect(inventory.get("alpha-phone-1435.apk")).toBe(digest("signed APK"));
    calls.length = 0;
    const stagedExit = await Effect.runPromiseExit(channel.upload(apk, "alpha-phone-1174.apk", false));
    expect(Exit.isSuccess(stagedExit)).toBe(true);
    expect(calls[1]).toEqual([
      "release", "upload", "app-stable-alphacompute", "--repo=AlphaPhone/alpha", "--", observedUploadPath,
    ]);
    expect(observedUploadPath).not.toContain("#");
    expect(basename(observedUploadPath)).toBe("alpha-phone-1174.apk");
    expect(observedTarget).toBe(realpathSync(apk));
    expect(observedContent).toBe("signed-apk-bytes");
    expect(existsSync(dirname(observedUploadPath))).toBe(false);
    expect(existsSync(apk)).toBe(true);

    calls.length = 0;
    const directExit = await Effect.runPromiseExit(channel.upload(manifest, "alpha-update-stable.json", true));
    expect(Exit.isSuccess(directExit)).toBe(true);
    expect(calls[1]).toEqual([
      "release", "upload", "app-stable-alphacompute", "--clobber", "--repo=AlphaPhone/alpha", "--", resolve(manifest),
    ]);
    expect(existsSync(manifest)).toBe(true);

    calls.length = 0;
    failUpload = true;
    const failedExit = await Effect.runPromiseExit(channel.upload(apk, "alpha-phone-1174.apk", false));
    expect(Exit.isFailure(failedExit)).toBe(true);
    expect(basename(observedUploadPath)).toBe("alpha-phone-1174.apk");
    expect(existsSync(dirname(observedUploadPath))).toBe(false);
    expect(existsSync(apk)).toBe(true);

    calls.length = 0;
    failUpload = false;
    for (const bad of ["", ".", "..", "../evil.apk", "sub/evil.apk", "sub\\evil.apk", "alpha-phone-1174.apk#label", "bad\nname.apk"]) {
      const badExit = await Effect.runPromiseExit(channel.upload(apk, bad, false));
      expect(Exit.isFailure(badExit)).toBe(true);
    }
    expect(calls).toEqual([]);
  });

  // spec/release/index.md, "An APK is admitted to the channel only as Alpha's launcher, first signed by Alpha's one key, at the candidate's version, not debuggable, of at most 2 GiB, and with only the entries a release may hold"
  it("moves nothing for an APK it cannot admit", async () => {
    const directory = scratch();
    const missing = await released("publish", "--run", join(directory, "run.json"), "--apk", join(directory, "alpha-phone-122.apk"), "--manifest", write(directory, "m.json", {}), "--execute");
    expect([missing.ok, missing.tag !== "UsageError"]).toEqual([false, true]);
    expect((await released("publish", "--apk", "x", "--manifest", "y")).tag).toBe("UsageError");
  });
});

/** A verify row of an unsigned release candidate with nothing else to block it, as eliza's verification records one. */
const candidateRow = (overrides: Record<string, unknown> = {}) => ({
  mode: "release", sha256: digest("candidate"), testMocks: false, bundleAudit: "passed", signed: false, runtime: "PACKAGED", runtimeNotices: true,
  runtimeProfile: "native", voiceHost: { packaged: true, differences: [], qualified: true }, licenceBlockers: [], distributable: false, ...overrides,
});

describe("Build a candidate and sign it (spec/release/index.md, \"Story: Build a candidate\"; spec/release/index.md, \"Story: Sign a release\")", () => {
  function releaseDraft() {
    const directory = scratch();
    const sha = "a".repeat(40);
    const repository = { id: 1396333361 };
    const run = (id: number, path: string, event: string) => ({
      id, path: `.github/workflows/${path}.yml`, event, head_sha: sha, head_branch: "main", run_attempt: 1,
      status: "completed", conclusion: "success", repository, head_repository: repository, created_at: "2026-12-01T00:00:00Z",
    });
    const path = write(directory, "github.json", {
      ci: run(20, "ci", "push"), reservation: { ...run(30, "release", "push"), run_number: 410 },
      releases: [], assets: [], dispatched: [], runs: [], tags: [], marker: "", reservationJob: "reserve-version", canReadDrafts: false,
    });
    const row = Schema.Record(Schema.String, Schema.Unknown);
    const stateOf = Schema.decodeUnknownSync(Schema.StructWithRest(Schema.Struct({
      ci: row, releases: Schema.Array(row), dispatched: Schema.Array(row), marker: Schema.String,
    }), [row]));
    const read = () => stateOf(JSON.parse(readFileSync(path, "utf8")));
    const save = (state: Record<string, unknown>) => write(directory, "github.json", state);
    writeFileSync(join(directory, "gh"), `#!/usr/bin/env -S python3 -S
import json,os,sys
file=os.environ["GH_FIXTURE"]
with open(file) as source:
    state=json.load(source)
a=sys.argv[1:]
def emit(x):
    print(json.dumps(x))
def save():
    with open(file,"w") as output:
        json.dump(state,output)
def emit_archive(path):
    with open(path,"rb") as archive:
        sys.stdout.buffer.write(archive.read())
if a[:2]==["api","graphql"]:
    assert "orderBy: {field: CREATED_AT, direction: DESC}" in a[-1]
    tag=next(field.removeprefix("tag=") for field in a if field.startswith("tag="))
    def node(release):
        return dict(databaseId=release["id"],tagName=release["tag_name"])
    release=next((node(r) for r in state["releases"] if r["tag_name"]==tag),None)
    rows=[node(r) for r in state.get("releaseIndex",state["releases"])]
    pages=[rows[:1],rows[1:]] if len(rows)>1 else [rows]
    emit([dict(data=dict(repository=dict(databaseId=1396333361,release=release,releases=dict(
        totalCount=state.get("releaseIndexTotal",len(rows)),nodes=page,pageInfo=dict(hasNextPage=i+1<len(pages))))))
        for i,page in enumerate(pages)])
elif a[:4]==["api","--method","POST","https://uploads.github.com/repos/AlphaPhone/alpha/releases/77/assets?name=alpha-release-source.json"]:
    import hashlib
    data=sys.stdin.buffer.read()
    assert a[4:]==["-H","Content-Type: application/json","-H",f"Content-Length: {len(data)}","--input","-","--silent"]
    assert any(r["id"]==77 and r["draft"] for r in state["releases"])
    state["marker"]=data.decode()
    state["assets"].append(dict(id=99,name="alpha-release-source.json",state="uploaded",size=len(data),digest="sha256:"+hashlib.sha256(data).hexdigest()))
    save()
elif a[:3]==["api","--method","POST"]:
    endpoint=next(arg.split("AlphaPhone/alpha/")[1] for arg in a[3:] if "AlphaPhone/alpha/" in arg)
    body=json.load(sys.stdin)
    if endpoint=="actions/workflows/release-pixel.yml/dispatches":
        assert body["ref"]=="main" and "X-GitHub-Api-Version: 2026-03-10" in a
        state["dispatched"].append(body["inputs"])
        state["pixelRuns"].append(state["pixel"])
        emit(dict(workflow_run_id=state["pixel"]["id"]))
    elif endpoint=="releases":
        assert body["draft"] and body["target_commitish"]==state["reservation"]["head_sha"]
        item=dict(id=77,**body);state["releases"].append(item);emit(item)
    else:
        assert endpoint=="actions/workflows/release.yml/dispatches" and body["ref"]=="main"
        state["dispatched"].append(body["inputs"])
    save()
elif a[:3]==["api","-H","Accept: application/vnd.github.raw+json"]:
    path,ref=a[3].split("/contents/")[1].split("?ref=")
    values={"apps/app/aosp/pixel10a.json":dict(releaseConfig="bd3a"), "package.json":dict(packageManager="pnpm@10.24.0"),
            "apps/app/aosp/branding/pixel-image-patches.json":["usb-debugging/alpha-usb-debugging.patch"]}
    emit(state.get("rawInputs",{}).get(ref,{}).get(path,values[path]))
elif a[:3]==["api","-H","Accept: application/octet-stream"]:
    assert a[3].endswith("/releases/assets/99")
    sys.stdout.write(state["marker"])
elif a[:3]==["api","-H","X-GitHub-Api-Version: 2026-03-10"]:
    job=a[3].split("/actions/jobs/")[1].split("/")[0]
    assert a[3].endswith("/steps/13/logs")
    print(state["uploadLogs"][job])
else:
    endpoint,_,query=a[1].split("AlphaPhone/alpha/",1)[1].partition("#")[0].partition("?")
    if endpoint.startswith("actions/runs/20/attempts/"): emit(dict(state["ci"],run_attempt=int(endpoint.split("/")[-1])))
    elif endpoint=="actions/runs/22/attempts/1": emit(dict(state["ci"],id=22))
    elif endpoint=="actions/runs/21/attempts/1": emit(state["osCI"])
    elif endpoint.startswith("compare/"):
        older,newer=endpoint.removeprefix("compare/").split("...")
        history=state["history"]
        if older in history and newer in history and history.index(older)<history.index(newer):
            emit(dict(status="ahead", merge_base_commit=dict(sha=older)))
        else: emit(dict(status="diverged",merge_base_commit=dict(sha=None)))
    elif endpoint in ("actions/runs/30","actions/runs/30/attempts/1"): emit(state["reservation"])
    elif endpoint=="actions/runs/30/attempts/1/jobs": emit(dict(total_count=1,jobs=[dict(name=state["reservationJob"],conclusion="success")]))
    elif endpoint=="actions/workflows/release.yml/runs":
        items=[state["reservation"]] if "event=push" in a[1] else state["runs"]
        emit(dict(total_count=len(items),workflow_runs=items))
    elif endpoint.startswith("git/matching-refs/"): emit(state["tags"])
    elif endpoint=="commits":
        from urllib.parse import parse_qs
        assert parse_qs(query)==dict(sha=["main"],path=["apps/app/aosp/pixel10a-enrollment.json"],per_page=["1"])
        emit(state["enrollmentHistory"])
    elif endpoint.startswith("commits/"): emit(dict(sha=state["tagSha"]))
    elif endpoint=="releases": emit([r for r in state["releases"] if not r["draft"] or state.get("canReadDrafts",True)])
    elif endpoint=="releases/77": emit(next(r for r in state["releases"] if r["id"]==77))
    elif endpoint=="releases/77/assets": emit(state["assets"])
    elif endpoint=="actions/runs/40": emit(state["publication"])
    elif endpoint=="actions/runs/40/jobs":
        jobs=state["publicationJobs"][-1:] if "filter=latest" in a[1] else state["publicationJobs"]
        emit(dict(total_count=len(jobs),jobs=jobs))
    elif endpoint=="actions/workflows/release-pixel.yml/runs": emit(dict(total_count=len(state["pixelRuns"]), workflow_runs=state["pixelRuns"]))
    elif endpoint in ("actions/runs/60","actions/runs/61"):
        assert endpoint==f"actions/runs/{state['pixel']['id']}"
        record=state["pixel"]
        if state.get("pixelReadbacks"):
            record=state["pixelReadbacks"].pop(0)
            save()
        if record is None:
            sys.stderr.write("gh: Not Found (HTTP 404)")
            sys.exit(1)
        emit(record)
    elif endpoint in ("actions/runs/60/jobs","actions/runs/61/jobs"):
        assert not state.get("pixelReadbacks"), "admission requested before the exact Pixel identity"
        emit(dict(total_count=1, jobs=[state["admission"]]))
    elif endpoint=="actions/runs/40/attempts/1": emit(state["runs"][0])
    elif endpoint=="actions/runs/40/attempts/1/jobs":
        jobs=[j for j in state["publicationJobs"] if j["run_attempt"]==1] if "publicationJobs" in state else [dict(name="candidate",conclusion="success")]
        emit(dict(total_count=len(jobs),jobs=jobs))
    elif endpoint=="actions/runs/40/artifacts": emit(dict(total_count=1,artifacts=[state["artifact"]]))
    elif endpoint=="actions/artifacts/88": emit(state["artifact"])
    elif endpoint=="actions/artifacts/88/zip":
        emit_archive(os.environ["GH_ARCHIVE"])
    elif endpoint in ("actions/artifacts/89","actions/artifacts/90"):
        assert endpoint==f"actions/artifacts/{state['publishedArtifact']['id']}"
        emit(state["publishedArtifact"])
    elif endpoint in ("actions/artifacts/89/zip","actions/artifacts/90/zip"): emit_archive(os.path.join(os.path.dirname(file),"publication.zip"))
    elif endpoint=="actions/runs/50/attempts/1": emit(state["runs"][0])
    elif endpoint=="actions/workflows/ci.yml/runs": emit(dict(total_count=len(state["ciRuns"]),workflow_runs=state["ciRuns"]))
    elif endpoint.startswith("contents/"):
        ref=query.removeprefix("ref=")
        value=state.get("pixelInputs",{}).get(ref,{}).get(endpoint.removeprefix("contents/"),dict(sha=endpoint))
        if value is None:
            sys.stderr.write("gh: Not Found (HTTP 404)")
            sys.exit(1)
        emit(value)
    elif endpoint=="actions/runs/50/attempts/1/jobs": emit(dict(total_count=1,jobs=[dict(name="deliver",conclusion="success")]))
    else: raise AssertionError(endpoint)
`, { mode: 0o700 });
    const archive = join(directory, "candidate.zip");
    const job = { buildAttempt: "1", controller: sha, signerProduct: sha };
    const python = (args: readonly string[]) => execFileSync("python3", args, {
      encoding: "utf8", stdio: ["ignore", "pipe", "pipe"], env: { ...process.env, GITHUB_SHA: job.controller, PIXEL_SOURCE: job.signerProduct, GITHUB_RUN_ID: "40", GITHUB_RUN_ATTEMPT: job.buildAttempt, NATIVE_SUITE_RUN: "85", NATIVE_SUITE_ATTEMPT: "3", GH_ARCHIVE: archive, GH_FIXTURE: path, PATH: `${directory}:${process.env.PATH}` },
    });
    const invoke = (...args: string[]) => python([place("../../scripts/ci/app_update_producer.py"), ...args]);
    const register = (run = "20", attempt = "1") => invoke("launcher-register", run, attempt).trim();
    const resume = () => invoke("launcher-resume", "30", "1");
    const manual = (): unknown => JSON.parse(invoke("launcher-admit-build", "30", "1", "", "1"));
    function prepare(state: ReturnType<typeof read>) {
      const planFile = write(directory, "plan.json", { number: 1410, attempt: 1 });
      const planDigest = digestOf(readFileSync(planFile));
      const unsignedReceipt = {
        pushRun: "30", pushAttempt: "1", sourceSha: sha, version: 1410, prepareRun: "40", prepareAttempt: "1",
        bucket: "alpha-aosp-lab-20261024-private-apks", object: "unsigned/launcher/30-1/40-1/alpha-phone-1410-unsigned.apk",
        generation: "100", bytes: 250, sha256: "e".repeat(64), planSha256: planDigest,
      };
      write(directory, "unsigned-receipt.json", unsignedReceipt);
      execFileSync("zip", ["-q", archive, "plan.json", "unsigned-receipt.json"], { cwd: directory });
      const prepared = { ...state, runs: [{ ...run(40, "release", "workflow_dispatch"), display_title: "Launcher prepare for CI 20" }], artifact: {
        id: 88, name: "release-candidate-40-1", expired: false, size_in_bytes: statSync(archive).size, digest: `sha256:${digestOf(readFileSync(archive))}`,
        workflow_run: { id: 40, repository_id: repository.id, head_repository_id: repository.id, head_branch: "main", head_sha: sha },
      } };
      return { prepared, planDigest, unsignedReceipt };
    }
    return { directory, sha, repository, run, read, save, job, python, invoke, register, resume, manual, prepare };
  }

  function pixelDelivery() {
    const { directory, sha, run, read, save, job, invoke, register, resume, prepare } = releaseDraft();
    register();
    resume();
    const { prepared, unsignedReceipt } = prepare(read());
    const handoff = (candidateRunId: number, unsignedCandidate?: typeof unsignedReceipt, ciRun = "", ciAttempt = "", purpose = "release"): unknown =>
      JSON.parse(invoke("launcher-pixel-source", write(directory, "delivery.json", { number: 1410, candidateRunId, unsignedCandidate }), purpose, ciRun, ciAttempt));
    const osSource = "b".repeat(40);
    const controller = "c".repeat(40);
    job.controller = controller;
    const osCI = { ...run(21, "ci", "push"), head_sha: osSource };
    const published = { ...prepared, history: [sha, osSource, controller], osCI };
    const unversioned = { era: "unversioned", launcher: sha, source: controller };
    return { directory, sha, save, job, invoke, unsignedReceipt, handoff, osSource, controller, osCI, published, unversioned };
  }

  it("binds unversioned and versioned Pixel signing to the admitted product and its successful main CI", () => {
    // spec/release/index.md, "The versioned release opens to downloads only for the signed launcher and production Pixel files it identifies"
    const { directory, sha, save, job, invoke, unsignedReceipt, handoff, osSource, controller, osCI, published, unversioned } = pixelDelivery();
    save({ ...published, reservationJob: "candidate" });
    expect(handoff(30)).toEqual(unversioned);
    save({ ...published, reservationJob: "queue-candidate" });
    expect(handoff(40, unsignedReceipt)).toEqual(unversioned);
    expect(() => handoff(40, unsignedReceipt, "21", "1")).toThrow(/versioned production release/);
    save(published);
    expect(handoff(40, unsignedReceipt)).toEqual({ era: "versioned", launcher: sha, source: sha });
    job.signerProduct = osSource;
    const signerDelivery = write(directory, "signer-delivery.json", { number: 1410, candidateRunId: 40, unsignedCandidate: unsignedReceipt });
    const verifySigner = (): unknown => JSON.parse(invoke("launcher-pixel-signing-source", signerDelivery, "release", "", ""));
    save({ ...published, canReadDrafts: false, ciRuns: [osCI] });
    expect(verifySigner()).toEqual({ era: "versioned", launcher: sha, source: osSource });
    job.signerProduct = controller;
    expect(verifySigner).toThrow(/admitted Pixel product and successful main CI differ/);
    job.signerProduct = osSource;
    save({ ...published, canReadDrafts: false, ciRuns: [] });
    expect(verifySigner).toThrow(/has no successful main push CI/);
  });

  const imageChecks = [
    "apps/app/scripts/aosp.ts",
    "packages/cli/src/commands/pixel-release.ts",
    "packages/cli/src/commands/pixel-image-policy.ts",
    "apps/app/aosp/pixel10a-qualification.json",
    "apps/app/aosp/branding/keyboard-overlay",
    "apps/app/aosp/branding/navigation-overlay",
    "apps/app/aosp/branding/branding.mk",
    "apps/app/aosp/branding/require-system-updater.mk",
  ];

  it("selects a successful main build with matching inputs after Pixel image or launcher changes", () => {
    // spec/release/index.md, "The versioned release opens to downloads only for the signed launcher and production Pixel files it identifies"
    const { sha, save, unsignedReceipt, handoff, osSource, osCI, published } = pixelDelivery();
    for (const input of [
      ...imageChecks,
      "apps/app/aosp/branding/pixel-image-patches.json",
      "apps/app/aosp/branding/usb-debugging/alpha-usb-debugging.patch",
      "apps/app/aosp/branding/usb-debugging/manifest.json",
      "apps/app/scripts/pixel-source.ts",
      ".nvmrc",
    ]) {
      save({ ...published, pixelInputs: { [sha]: { [input]: { sha: "earlier input" } } }, ciRuns: [osCI] });
      expect(handoff(40, unsignedReceipt)).toEqual({ era: "versioned", launcher: sha, source: osSource });
    }
    save({ ...published, rawInputs: { [sha]: { "package.json": { packageManager: "pnpm@10.23.0" } } }, ciRuns: [osCI] });
    expect(handoff(40, unsignedReceipt)).toEqual({ era: "versioned", launcher: sha, source: osSource });
  });

  it("refuses explicit Pixel sources missing the controller's image checks or migration patches", () => {
    // spec/release/index.md, "The versioned release opens to downloads only for the signed launcher and production Pixel files it identifies"
    const cwd = scratch();
    const branding = "apps/app/aosp/branding";
    const patch = "gesture-navigation/alpha-gesture-navigation.patch";
    mkdirSync(join(cwd, branding), { recursive: true });
    write(cwd, "apps/app/aosp/pixel10a.json", { releaseConfig: "bd3a" });
    write(cwd, `${branding}/pixel-image-patches.json`, [patch]);
    write(cwd, "package.json", { packageManager: "pnpm@10.23.0" });
    const check = (source: string, controller: string) => spawnSync("bash", [place("../../.github/actions/pixel-vm/source.sh")], {
      cwd, encoding: "utf8", env: { ...process.env, GITHUB_SHA: controller, PIXEL_SOURCE: source },
    });
    let source = commit(cwd);
    for (const input of [...imageChecks, `${branding}/${patch}`, `${branding}/gesture-navigation/manifest.json`]) {
      const file = input.endsWith("-overlay") ? `${input}/res/values/config.xml` : input;
      mkdirSync(dirname(join(cwd, file)), { recursive: true });
      writeFileSync(join(cwd, file), "reviewed");
      const controller = commit(cwd);
      const result = check(source, controller);
      expect([result.status, result.stdout.trim()]).toEqual([1, file]);
      source = controller;
    }
    write(cwd, "package.json", { packageManager: "pnpm@10.24.0" });
    const updated = commit(cwd);
    expect(check(source, updated).status).toBe(1);
    write(cwd, "package.json", { packageManager: "pnpm@10.24.0", version: "1.2.3" });
    const controller = commit(cwd);
    expect(check(updated, controller).status).toBe(0);
    expect(check(controller, controller).status).toBe(0);
  });

  it("checks Pixel pins, CI results and main history before handing off the OS build", () => {
    // spec/release/index.md, "The versioned release opens to downloads only for the signed launcher and production Pixel files it identifies"
    const { sha, save, unsignedReceipt, handoff, osSource, controller, osCI, published, unversioned } = pixelDelivery();
    const olderPin = { "eliza.lock.json": { sha: "older pin" }, "apps/app/aosp/pixel10a-enrollment.json": null };
    save({ ...published, pixelInputs: { [sha]: olderPin }, ciRuns: [osCI] });
    expect(handoff(40, unsignedReceipt)).toEqual({ era: "versioned", launcher: sha, source: osSource });
    save({ ...published, pixelInputs: { [sha]: olderPin, [osSource]: olderPin }, ciRuns: [osCI] });
    expect(() => handoff(40, unsignedReceipt)).toThrow(/controller's Pixel inputs/);
    expect(handoff(40, unsignedReceipt, "21", "1")).toEqual({ era: "versioned", launcher: sha, source: osSource });
    expect(handoff(40, unsignedReceipt, "", "", "qualification")).toEqual({ ...unversioned, era: "versioned" });
    expect(() => handoff(40, unsignedReceipt, "21", "1", "qualification")).toThrow(/versioned production release/);
    expect(() => handoff(40, unsignedReceipt, "21")).toThrow(/both OS CI coordinates/);
    expect(() => handoff(30)).toThrow(/Unexpected launcher receipt/);
    save({ ...published, osCI: { ...osCI, status: "in_progress", conclusion: null } });
    expect(() => handoff(40, unsignedReceipt, "21", "1")).toThrow(/has not completed/);
    save({ ...published, osCI: { ...osCI, conclusion: "failure" } });
    expect(() => handoff(40, unsignedReceipt, "21", "1")).toThrow(/did not succeed/);
    save({ ...published, history: [sha, controller, osSource] });
    expect(() => handoff(40, unsignedReceipt, "21", "1")).toThrow(/outside main history/);
  });

  it('opens one versioned draft and resumes its protected stages (spec/release/index.md, "A successful main push CI run opens or resumes the draft for its exact source and launcher version")', () => {
    const { directory, sha, repository, run, read, save, job, python, invoke, register, resume, manual, prepare } = releaseDraft();
    const initial = read();
    save({ ...initial, ci: { ...initial.ci, conclusion: "failure" } });
    expect(manual).toThrow(/draft has not been registered/);
    save({ ...initial, reservationJob: "queue-candidate" });
    expect(manual()).toMatchObject({ pushRun: "30", version: 1410, sourceSha: sha });
    save(initial);
    const registered = register();
    expect(read().dispatched).toEqual([]);
    expect(register("22")).toBe(registered);
    resume();
    expect(manual()).toMatchObject({ pushRun: "30", version: 1410, sourceSha: sha });
    const state = read();
    const proof = { schema: "alpha-release-source/v1", ciRun: "20", ciAttempt: 1, pushRun: "30", pushAttempt: 1, sourceSha: sha, version: 1410 };
    expect([JSON.parse(registered), JSON.parse(state.marker)]).toEqual([proof, proof]);
    expect(JSON.parse(invoke("launcher-verify-release-source", write(directory, "source.json", proof)))).toEqual(proof);
    expect(state.dispatched).toEqual([{ operation: "prepare", "ci-run": "20", "ci-attempt": "1", candidate: "30", attempt: "1" }]);
    save({ ...state, releaseIndexTotal: 2 });
    expect(register).toThrow(/Incomplete GitHub release index/);
    save({ ...state, releaseIndex: [] });
    expect(register).toThrow(/disagrees with its index/);
    save({ ...state, releases: [...state.releases, { ...state.releases[0], id: 78 }] });
    expect(register).toThrow(/More than one release has the versioned tag/);
    expect([read().releases.length, read().dispatched]).toEqual([2, state.dispatched]);
    const waiting = { ...state, runs: [{ ...run(40, "release", "workflow_dispatch"), status: "in_progress", conclusion: null, display_title: "Launcher prepare for CI 20" }] };
    save(waiting); resume();
    expect(read().dispatched).toHaveLength(1);
    save({ ...read(), canReadDrafts: false });
    invoke("launcher-auto-deliver", "30", "1", "20", "1", "40", "1", "d".repeat(64));
    expect(read().dispatched[1]).toEqual({ operation: "deliver", "ci-run": "20", "ci-attempt": "1", candidate: "40", attempt: "1", "plan-sha256": "d".repeat(64) });
    const { prepared, planDigest } = prepare(state);
    save(prepared);
    resume();
    expect(read().dispatched[1]).toMatchObject({ operation: "deliver", candidate: "40", "plan-sha256": planDigest });
    const delivered = read();
    job.buildAttempt = "2";
    save(waiting); invoke("launcher-auto-deliver", "30", "1", "20", "1", "40", "1", planDigest);
    expect(read().dispatched[1]).toMatchObject({ operation: "prepare", candidate: "30" });
    job.buildAttempt = "1";
    const signed = { ...delivered, runs: [{ ...run(50, "release", "workflow_dispatch"), display_title: "Launcher deliver for CI 20" }] };
    save(signed); resume();
    save({ ...signed, runs: [{ ...signed.runs[0], conclusion: "failure" }] }); resume();
    expect(read().dispatched).toHaveLength(2);
    save(signed);
    expect(register("20", "2")).toBe(registered);
    resume();
    expect([read().dispatched.length, JSON.parse(read().marker)]).toEqual([2, proof]);
    const pixel = { ...run(60, "release-pixel", "workflow_dispatch"), display_title: "Pixel 10a release for launcher publication 40.1", status: "in_progress", conclusion: null };
    const queue = () => python(["-c", "import os, sys; sys.path.insert(0, sys.argv[1]); import app_update_producer as p; p.queue_pixel(os.environ['GITHUB_RUN_ID'], identity_poll=0)", place("../../scripts/ci")]);
    const publishJob = { id: 71, name: "publish", run_attempt: 1, conclusion: "success", steps: [
      { number: 13, name: "Run actions/upload-artifact@330a01c490aca151604b8cf639adc76d48f6c5d4", status: "completed", conclusion: "success" },
    ] };
    const members = ["run.json", "alpha-update-stable.json", "private-storage-receipt.json"];
    for (const member of members) write(directory, member, { number: 1410 });
    const publicationArchive = join(directory, "publication.zip");
    execFileSync("zip", ["-q", publicationArchive, ...members], { cwd: directory });
    const archiveDigest = digestOf(readFileSync(publicationArchive));
    const uploadLog = (attempt: number, id = 89) => `2026-12-04T23:16:08.4539078Z SHA256 digest of uploaded artifact zip is ${archiveDigest}\n2026-12-04T23:16:08.8076665Z Artifact pixel-launcher-${attempt}.zip successfully finalized. Artifact ID ${id}`;
    const publishedArtifact = { ...prepared.artifact, id: 89, name: "pixel-launcher-1", size_in_bytes: statSync(publicationArchive).size, digest: `sha256:${archiveDigest}` };
    const publication = run(40, "release", "workflow_dispatch");
    const ready = { ...signed, publication, publicationJobs: [publishJob], publishedArtifact, uploadLogs: { 71: uploadLog(1) }, pixelRuns: [], pixel,
      pixelReadbacks: [null, { ...pixel, display_title: "release-pixel", head_repository: null }, { ...pixel, status: null }, pixel],
      admission: { name: "admit", conclusion: "success" } };
    save({ ...ready, enrollmentHistory: [] });
    invoke("launcher-queue-pixel");
    expect(read().dispatched).toEqual(signed.dispatched);
    save({ ...ready, enrollmentHistory: null });
    expect(queue).toThrow(/Invalid Pixel enrollment history/);
    expect(read().dispatched).toEqual(signed.dispatched);
    save({ ...ready, enrollmentHistory: [{ sha }] });
    queue();
    const retried = { ...read(), publication: { ...publication, run_attempt: 2 },
      publicationJobs: [publishJob, { ...publishJob, id: 72, run_attempt: 2 }], uploadLogs: { 71: uploadLog(1), 72: uploadLog(1) } };
    save(retried);
    queue();
    expect(read().dispatched).toEqual([...signed.dispatched, { purpose: "release", publish_run: "40", publish_attempt: "1", native_ui: false }]);
    const queued = read();
    save({ ...retried, uploadLogs: { 71: uploadLog(1), 72: uploadLog(1, 99) } });
    expect(queue).toThrow(/differs from the original launcher upload/);
    expect(read().dispatched).toEqual(queued.dispatched);
    save({ ...retried, publishedArtifact: { ...publishedArtifact, id: 90, name: "pixel-launcher-2" },
      uploadLogs: { 71: uploadLog(1), 72: uploadLog(2, 90) }, pixel: { ...pixel, id: 61, display_title: "Pixel 10a release for launcher publication 40.2" } });
    queue();
    expect(read().dispatched).toEqual([...queued.dispatched, { purpose: "release", publish_run: "40", publish_attempt: "2", native_ui: false }]);
    for (const [conflict, reason] of [
      [{ head_repository: { id: 999 } }, /different head_repository/],
      [{ repository: repository.id }, /invalid repository/],
      [{ display_title: "Pixel 10a release for launcher publication 40.2" }, /another launcher or purpose/],
      [{ display_title: "Pixel 10a qualification for launcher publication 40.1" }, /another launcher or purpose/],
      [{ status: "completed", display_title: "release-pixel" }, /did not confirm.*display_title/],
    ] as const) {
      save({ ...queued, pixel: { ...pixel, ...conflict } });
      expect(queue).toThrow(reason);
      expect(read().dispatched).toEqual(queued.dispatched);
    }
    save({ ...read(), enrollmentHistory: [], pixel: { ...pixel, status: "completed", conclusion: "failure" }, admission: { name: "admit", conclusion: "failure" } });
    expect(queue).toThrow(/ended before admitting/);
    expect(read().dispatched).toHaveLength(signed.dispatched.length + 1);
    save({ ...signed, tags: [{ ref: "refs/tags/alpha-v1410" }], tagSha: "b".repeat(40) });
    expect(register).toThrow(/another commit/);
    save({ ...signed, tags: [], ci: { ...signed.ci, conclusion: "failure" } });
    expect(register).toThrow(/did not succeed/);
    save({ ...signed, tags: [], ci: { ...signed.ci, event: "pull_request" } });
    expect(register).toThrow(/main push CI/);
    save({ ...signed, tags: [], releases: [{ ...signed.releases[0], draft: false }], runs: [] });
    expect(register()).toBe("");
    resume();
    expect([read().releases.length, read().dispatched.length]).toEqual([1, 2]);
  });

  it("numbers each candidate above the floor, mirrors it once, and signs only from the reviewed plan of its own attempt", async () => {
    const directory = scratch();
    const run = join(directory, "run.json");
    const unsigned = join(directory, "launcher-release-unsigned.apk");
    writeFileSync(unsigned, "unsigned candidate bytes");
    const debugRow = candidateRow({ mode: "debug", sha256: digest("debug"), signed: true, signerSha256: digest("debug key"), distributable: false });
    const verified = write(directory, "apk-manifest.json", { results: [debugRow, candidateRow()] });
    const lock = JSON.parse(readFileSync(place("../../eliza.lock.json"), "utf8")) as { remote: string; branch: string; commit: string };
    const upstream = join(directory, "upstream.json");
    const candidate = (number: string, apks: string, reached = upstream) => released("candidate", "--run", run, "--number", number, "--attempt", "1", "--apk-manifest", apks, "--upstream", reached);
    // spec/release/index.md, "A candidate is built only from an eliza pin that the branch its lock names reaches, by a compare made for exactly that pin"
    const comparison = `https://api.github.com/repos/elizaOS/eliza/compare/${lock.commit}...${lock.branch}`;
    const page = `${comparison}?per_page=1&page=2`;
    const ancestry = { status: "ahead", merge_base_commit: { sha: lock.commit } };
    const large = json({ ...ancestry, files: [{ patch: "x".repeat(65_537) }] });
    const seen: [string, string | undefined][] = [];
    const download = "https://release-assets.githubusercontent.com/fixture";
    let manifestRedirect = download;
    let reply: "forbidden" | "redirect" | "oversized" | "ancestry" = "forbidden";
    const server = http.createServer((request, response) => {
      const url = request.url ?? "";
      seen.push([url, request.headers.authorization]);
      if (url === page && reply === "forbidden") response.writeHead(403).end();
      else if (url === manifestUrl()) response.writeHead(302, { location: manifestRedirect }).end();
      else if (url === page && reply === "redirect") response.writeHead(302, { location: download }).end();
      else if (url === page) response.end(reply === "oversized" ? large : json(ancestry));
      else if (url === download) response.end("public bytes");
      else response.writeHead(404).end();
    });
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const address = server.address();
    if (!address || typeof address === "string") throw new Error("The HTTP fixture needs a TCP port");
    const transport = vi.spyOn(https, "request").mockImplementation((url, options, callback) =>
      http.request({ ...options, hostname: "127.0.0.1", port: address.port, path: String(url) }, callback));
    try {
      expect(compareUrl(lock)).toBe(page);
      vi.stubEnv("GH_TOKEN", "fixture");
      expect(await released("upstream", "--out", upstream)).toMatchObject({ ok: false, tag: "ReleaseRefused", said: `${page} answered 403` });
      reply = "redirect";
      expect(await released("upstream", "--out", upstream)).toMatchObject({ ok: false, tag: "ReleaseRefused" });
      expect(seen.splice(0)).toEqual([[page, "Bearer fixture"], [page, "Bearer fixture"]]);
      reply = "oversized";
      expect(await released("upstream", "--out", upstream)).toMatchObject({ ok: false, tag: "ReleaseRefused" });
      reply = "ancestry";
      expect(await released("upstream", "--out", upstream)).toMatchObject({ ok: true, value: { ...lock, status: "ahead", mergeBase: lock.commit } });
      expect(await Effect.runPromise(createGithubChannel().read(manifestUrl(), 64))).toMatchObject({ size: 12, redirects: 1 });
      vi.stubEnv("GH_TOKEN", undefined);
      expect(await released("upstream", "--out", join(directory, "local-upstream.json"))).toMatchObject({ ok: true });
      expect(seen).toEqual([[page, "Bearer fixture"], [page, "Bearer fixture"], [manifestUrl(), undefined], [download, undefined], [page, undefined]]);
      // spec/release/index.md, "Phones read the launcher channel from the stable release of Alpha's repository, AlphaPhone/alpha, known by its permanent id; APKs kept under alternate repository slugs stay valid"
      seen.length = 0;
      manifestRedirect = "https://example.invalid/fixture";
      const refusal = await Effect.runPromiseExit(release(["status"]));
      expect(Exit.isFailure(refusal)).toBe(true);
      expect(seen).toEqual([[manifestUrl(), undefined]]);
    } finally {
      transport.mockRestore();
      vi.unstubAllEnvs();
      await new Promise<void>((resolve) => server.close(() => resolve()));
    }
    expect([compared({ ...lock, status: "diverged", mergeBase: digest("older") }, lock), compared({ ...lock, commit: "0".repeat(40), status: "ahead", mergeBase: lock.commit }, lock)])
      .toEqual([{ forThePin: true, reached: false }, { forThePin: false, reached: true }]);
    const diverged = await candidate("121", verified, write(directory, "diverged.json", { ...lock, status: "diverged", mergeBase: "0".repeat(40) }));
    expect(diverged).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    expect(diverged.ok ? "" : diverged.said).toContain("\"upstream\":true");
    expect(await candidate("121", verified, write(directory, "another.json", { ...lock, branch: "main", status: "ahead", mergeBase: lock.commit }))).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    const stage = () => (JSON.parse(readFileSync(run, "utf8")) as { state: { stage: string; attempt: number; reviewed: boolean } }).state;
    // spec/release/index.md, "A build is a candidate only when its verification recorded it distributable: no test mocks, the production bundle audit passed, Alpha's one signer, the runtime packaged with its notices, an on-device voice slot, and for an image its platform certificate"
    expect(await candidate("121", write(directory, "mocked.json", { results: [debugRow, candidateRow({ testMocks: true })] }))).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    // spec/release/index.md, "A build its verification found not distributable is no candidate, and its run number is spent"
    expect(await candidate("121", verified)).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    // spec/release/index.md, "A candidate is built only when none is in flight, numbered by a run above every run before it, the floor and the published version"
    expect(await candidate("74", verified)).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    expect(await candidate("122", verified)).toMatchObject({ ok: true, value: { stage: "Built", number: 122 } });
    expect(await candidate("123", verified)).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    // spec/release/index.md, "The candidate is mirrored privately, creating the object only if it is absent, or reusing one whose bytes read back the same"
    const mirror = join(directory, "private");
    expect(await released("mirror", "--run", run, "--apk", unsigned, "--to", mirror)).toMatchObject({ ok: true, value: { mirrored: join(mirror, "alpha-phone-122-unsigned.apk") } });
    // spec/release/index.md, "A signing plan names the attempt it was made from, and is reviewed before use"
    const planned = await released("plan", "--run", run, "--apk", unsigned, "--out", join(directory, "plan.json"));
    const planSha256 = planned.ok ? String(planned.value.planSha256) : "";
    copyFileSync(join(directory, "plan.json"), join(mirror, "plan.json"));
    const stored = JSON.parse(execFileSync("python3", ["-c", `
import io, json, sys
from pathlib import Path
from unittest.mock import patch
sys.path.insert(0, 'scripts/ci')
import app_update_producer as producer
directory = Path(sys.argv[1])
source = {"pushRun": "1234", "pushAttempt": "1", "sourceSha": "a" * 40, "version": 122}
obj = producer.launcher_object(source, "5678", "1")
apk = (directory / Path(obj).name).read_bytes()
metadata = json.dumps({"bucket": producer.PRIVATE_APK_BUCKET, "name": obj, "size": str(len(apk)), "generation": "10"}).encode()
def reply(status, body):
    stream = io.BytesIO(body)
    stream.status = status
    return stream
with patch("http.client.HTTPSConnection") as connection:
    transport = connection.return_value
    transport.getresponse.side_effect = [reply(200, metadata), reply(200, apk), reply(412, b""), reply(200, metadata), reply(200, apk), reply(200, b"x" * len(apk))]
    producer.mirror_launcher(directory, source, "5678", "1")
    receipt = json.loads((directory / "unsigned-receipt.json").read_bytes())
    producer.mirror_launcher(directory, source, "5678", "1")
    try:
        producer.read_launcher(obj, receipt["generation"], len(apk), receipt["sha256"])
    except ValueError:
        print(json.dumps(receipt))
    else:
        raise AssertionError("damaged candidate was accepted")
`, mirror], { cwd: place("../.."), env: { ...process.env, TOKEN: "fixture", PYTHONDONTWRITEBYTECODE: "1" }, encoding: "utf8" })) as unknown;
    expect(stored).toMatchObject({ generation: "10", sha256: digest("unsigned candidate bytes"), planSha256, prepareRun: "5678", sourceSha: "a".repeat(40) });
    expect(await released("review", "--run", run, "--plan", join(directory, "plan.json"), "--plan-sha256", digest("another plan"))).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    expect(await released("review", "--run", run, "--plan", join(directory, "plan.json"), "--plan-sha256", planSha256)).toMatchObject({ ok: true, value: { stage: "Planned", reviewed: true, plan: 1 } });
    // spec/release/index.md, "Signing happens only in the protected environment, from the reviewed plan of the same attempt, with one signer and no key rotation": a keystore inside the working tree is not the protected one.
    const sign = (keystore: string) => released("sign", "--run", run, "--plan", join(directory, "plan.json"), "--apk", unsigned, "--out", join(directory, "signed.apk"), "--keystore", keystore, "--key-label", "alpha-release");
    const unguarded = await sign(place("aosp/signing/release-signer.json"));
    expect([unguarded.ok, unguarded.ok ? "" : unguarded.said.includes("protected keystore")]).toEqual([false, true]);
    // spec/release/index.md, "A rerun keeps its number and takes a new attempt, before signing only": the plan reviewed for the first attempt no longer signs.
    expect(await released("rerun", "--run", run)).toMatchObject({ ok: true, value: { number: 122, attempt: 2 } });
    const keystore = join(directory, "release.p12");
    writeFileSync(keystore, "keystore", { mode: 0o600 });
    process.env.ALPHA_APP_RELEASE_KEYSTORE_PASSWORD = "test";
    try {
      expect(await sign(keystore)).toMatchObject({ ok: false, said: "signing needs the reviewed plan of this attempt" });
    } finally {
      delete process.env.ALPHA_APP_RELEASE_KEYSTORE_PASSWORD;
    }
    expect([stage().stage, stage().attempt]).toEqual(["Planned", 2]);
    // spec/release/index.md, "A candidate can be abandoned before it is published": its number stays spent.
    expect(await released("abandon", "--run", run)).toMatchObject({ ok: true, value: { stage: "Abandoned" } });
    expect(await candidate("122", verified)).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    expect(await candidate("123", verified)).toMatchObject({ ok: true, value: { stage: "Built", number: 123 } });
  });
});

const PACKAGE = "ai.alphacompute.alphaphone";
const STOCK = "com.android.launcher3/.Launcher";

/** Answers one fake adb line from the first matching pattern. */
function replyFor(answers: readonly [RegExp, () => string][], line: string) {
  const answer = answers.find(([pattern]) => pattern.test(line));
  if (answer === undefined) throw new Error(`the phone does not answer adb ${line}`);
  return answer[1]();
}

/** A pilot phone at the other end of adb: Home's holder, Alpha's installed version and data, and every command it was sent. */
function pilotPhone({ install = (): void => undefined, agentLog = "1790000003.000 ElizaAgent: Detached agent health check passed" } = {}) {
  const apk = digest("alpha 122");
  const phone = { holders: [PACKAGE], activity: `${PACKAGE}/.MainActivity`, version: 121, firstInstall: "2026-11-01 10:00:00", started: false, sent: [] as string[] };
  const adb: Adb = (args) => {
    const line = args.join(" ");
    phone.sent.push(line);
    const home = /^shell cmd role add-role-holder --user 0 android\.app\.role\.HOME (\S+)$/.exec(line);
    if (home?.[1] !== undefined) { phone.holders = [home[1]]; return ""; }
    const activity = /^shell cmd package set-home-activity --user 0 (\S+)$/.exec(line);
    if (activity?.[1] !== undefined) { phone.activity = activity[1]; return ""; }
    if (line.startsWith("install -r ")) { install(); phone.version = 122; return "Success"; }
    return replyFor([
      [/^shell am get-current-user$/, () => "0"],
      [/^shell cmd role get-role-holders /, () => phone.holders.join(";")],
      [/^shell cmd package resolve-activity /, () => `priority=0 preferredOrder=0\n${phone.activity}`],
      [/^shell cmd package query-activities /, () => `${STOCK}\n${PACKAGE}/.MainActivity`],
      [/^shell dumpsys package /, () => `versionCode=${phone.version} minSdk=35\n  userId=10234\n  firstInstallTime=${phone.firstInstall}`],
      [/^shell am force-stop /, () => ""],
      [/^shell ps -A -o PID,NAME$/, () => `PID NAME\n1 init${phone.started ? `\n2 ${PACKAGE}` : ""}`],
      [/^shell run-as /, () => `${digest("notes")}  ./files/notes.db\nREADBACK_EXIT=0`],
      [/^shell content query /, () => "No content provider found"],
      [/^shell pm path --user 0 /, () => "package:/data/app/alpha/base.apk"],
      [/^shell sha256sum /, () => `${apk}  /data/app/alpha/base.apk`],
      [/^shell date \+%s$/, () => "1790000000"],
      [/^shell am start /, () => { phone.started = true; return ""; }],
      [/^shell logcat /, () => agentLog],
      [/^shell dumpsys activity services /, () => "ACTIVITY MANAGER SERVICES (dumpsys activity services)"],
    ], line);
  };
  return { phone, adb, apk: { file: "alpha-phone-122.apk", sha256: apk, versionCode: 122 } };
}

describe("Update a pilot phone by cable (spec/release/pilot.md, \"Story: Update a pilot phone by cable\")", () => {
  it("hands Home to the stock launcher, installs in place, checks Alpha's data, gives Home back and starts the agent, holding the phone throughout", () => {
    const locks = scratch();
    let second: { _tag?: string; message?: string } | undefined;
    const { phone, adb, apk } = pilotPhone({ install: () => {
      // spec/release/pilot.md, "A run claims the phone's lock, and no other run can start until it is released"
      try { pilotUpdate({ adb, serial: "pilot-1", apk, locks }); } catch (failure) { second = failure as { _tag?: string; message?: string }; }
    } });
    const update = pilotUpdate({ adb, serial: "pilot-1", apk, locks });
    expect([second?._tag, second?.message?.includes("another pilot run holds this phone")]).toEqual(["ReleaseRefused", true]);
    // spec/release/pilot.md, "A pilot update claims the phone, reads its data, installs, checks, restores Home and starts the agent, in that order"
    expect(update.state).toMatchObject({ leg: "Done", locked: false, moved: true, restoration: "Restored", before: "Inventory", verified: true, stopped: true, agent: "Running", passed: true, home: "AlphaHome" });
    expect(update.receipt).toEqual({ packageMatches: true, data: "DataPreserved", passed: true });
    const at = (prefix: string) => phone.sent.findIndex((line) => line.startsWith(prefix));
    // spec/release/pilot.md, "When Alpha is Home, Home is handed to the stock launcher first, and a handoff Android did not confirm leaves Home split"; spec/release/pilot.md, "Cleaning up records whether the agent stopped, then Home is restored if the run moved it"
    expect([at("shell cmd role add-role-holder --user 0 android.app.role.HOME com.android.launcher3") < at("shell run-as"), at("shell run-as") < at("install -r"),
      at("install -r") < at(`shell cmd role add-role-holder --user 0 android.app.role.HOME ${PACKAGE}`), at(`shell cmd role add-role-holder --user 0 android.app.role.HOME ${PACKAGE}`) < at("shell am start")])
      .toEqual([true, true, true, true]);
    expect(pilotUpdate({ adb: pilotPhone().adb, serial: "pilot-1", apk, locks }).state.leg).toBe("Done");
  });

  // spec/release/pilot.md, "A run passes only when the agent came back"
  it("fails a run whose agent never says it is running, even with Alpha's process up", () => {
    const { adb, apk } = pilotPhone({ agentLog: "" });
    const update = pilotUpdate({ adb, serial: "pilot-3", apk, locks: scratch() });
    expect([update.state.leg, update.state.agent, update.state.passed]).toEqual(["Done", "NotVerified", false]);
  });

  it("requires readable install identity before dispatch and after the installer returns", () => {
    // spec/release/pilot.md, "The install is sent only with the data read and the stock launcher still Home"; spec/release/pilot.md, "The install is verified by reading the data back, with the stock launcher still Home"
    const before = pilotPhone();
    before.phone.firstInstall = "";
    const locks = scratch();
    expect(() => pilotUpdate({ adb: before.adb, serial: "pilot-4", apk: before.apk, locks })).toThrow("install identity before");
    expect(before.phone.sent.some((line) => /^(install|shell am force-stop|shell cmd role add-role-holder)/.test(line))).toBe(false);

    const after = pilotPhone({ install: () => { after.phone.firstInstall = ""; } });
    const update = pilotUpdate({ adb: after.adb, serial: "pilot-4", apk: after.apk, locks });
    expect(update.state).toMatchObject({ leg: "Done", returned: true, verified: false, restoration: "Restored", agent: "Unstarted", passed: false });
    expect(update.failures).toEqual([expect.stringContaining("install identity after")]);
  });

  it("never takes an installer that did not return as installed, and then gives Home back without starting the agent", () => {
    const { phone, adb, apk } = pilotPhone({ install: () => { throw new Error("adb: device offline"); } });
    const update = pilotUpdate({ adb, serial: "pilot-2", apk, locks: scratch() });
    // spec/release/pilot.md, "An installer that does not return is never taken as installed"; spec/release/pilot.md, "The agent is started only after a verified install, a clean stop and Home restored or never moved"
    expect(update.state).toMatchObject({ leg: "Done", dispatched: true, returned: false, verified: false, agent: "Unstarted", passed: false, restoration: "Restored" });
    expect([update.failures, phone.sent.some((line) => line.startsWith("shell am start"))]).toEqual([["adb: device offline"], false]);
  });
});

describe("Read back a phone that updated itself (spec/release/index.md, \"Story: Read back a phone that updated itself\")", () => {
  it("passes a phone that took the offer in place with Alpha as the installer, and not one another program installed", () => {
    const offer: Offer = { versionCode: 122, sha256: digest("alpha 122"), sizeBytes: 4096, apkUrl: "https://github.com/eliza-research/alpha/releases/download/app-stable-alphacompute/alpha-phone-122.apk", signerSha256: digest("signer") };
    const phone = { version: 121, user: "0", appId: "10234", firstInstall: "2026-11-01 10:00:00", apk: digest("alpha 121"), initiator: "com.android.shell", sent: [] as string[] };
    const installer = { serial: "pilot-1", transport: "emulator-5642", boot: "9ecd09d8-737e-4898-b124-37293f0c9981", qemu: "1", now: 1000, sessions: "", signer: offer.signerSha256 };
    const adb: Adb = (args) => {
      const line = args.join(" ");
      phone.sent.push(line);
      return replyFor([
        [/^shell am get-current-user$/, () => phone.user],
        [/^get-serialno$/, () => installer.transport],
        [/^shell getprop ro.serialno$/, () => installer.serial],
        [/^shell getprop ro.kernel.qemu$/, () => installer.qemu],
        [/^shell cat \/proc\/sys\/kernel\/random\/boot_id$/, () => installer.boot],
        [/^shell settings --user \d+ get secure android_id$/, () => "1234567890abcdef"],
        [/^shell pm get-app-links /, () => `  ${PACKAGE}:\n    Signatures: [${installer.signer.toUpperCase().match(/../g)?.join(":")}]\n    Domain verification state:`],
        [/^shell date \+%s%3N$/, () => String(installer.now)],
        [/^shell dumpsys package installs$/, () => `Active install sessions:\n  \nHistorical install sessions:\n${installer.sessions}  \nLegacy install sessions:\n  {}\n`],
        [/^shell dumpsys package /, () => `versionCode=${phone.version} minSdk=35\n  appId=${phone.appId}\n  User 10: installed=true\n    firstInstallTime=2026-11-01 09:00:00\n  User 0: installed=true\n    firstInstallTime=${phone.firstInstall}\n  installerPackageName=${phone.initiator}\n  initiatingPackageName=${phone.initiator}`],
        [/^shell pm path /, () => "package:/data/app/alpha/base.apk"],
        [/^shell sha256sum /, () => `${phone.apk}  /data/app/alpha/base.apk`],
        [/^shell cmd role get-role-holders /, () => PACKAGE],
        [/^shell cmd package resolve-activity /, () => `priority=0\n${PACKAGE}/.MainActivity`],
      ], line);
    };
    const before = readBack({ adb, offer });
    expect(before.observed.identity).toEqual({ uid: "10234", firstInstall: phone.firstInstall });
    const previousOffer = { ...offer, versionCode: phone.version, sha256: phone.apk, apkUrl: apkUrl(phone.version) };
    const enrolled = readBack({ adb, offer: previousOffer, unattended: true }).observed;
    const sameOffer = readBack({ adb, offer, unattended: true }).observed;
    phone.version = 120;
    phone.apk = digest("alpha 120");
    const lagging = readBack({ adb, offer: previousOffer, unattended: true }).observed;
    Object.assign(phone, { version: 122, apk: offer.sha256, initiator: PACKAGE });
    // spec/release/index.md, "A phone updated itself only when it kept its install, runs the offered version with the offered APK's exact bytes, Alpha started the install, and Home and the offer did not change"
    expect(readBack({ adb, offer, before: before.observed })).toMatchObject({ passed: true, readback: { sameInstall: true, advanced: true, exact: true, selfInitiated: true, homeKept: true, offerKept: true } });
    phone.user = "10";
    expect(readBack({ adb, offer, before: before.observed })).toMatchObject({
      passed: false, observed: { identity: { uid: "1010234", firstInstall: "2026-11-01 09:00:00" } }, readback: { sameInstall: false },
    });
    phone.user = "0";
    phone.firstInstall = "2026-11-01 11:00:00";
    expect(readBack({ adb, offer, before: before.observed })).toMatchObject({ passed: false, readback: { sameInstall: false } });
    for (const missing of [{ firstInstall: "" }, { firstInstall: "unknown" }, { appId: "null" }]) {
      Object.assign(phone, { appId: "10234", firstInstall: before.observed.identity.firstInstall }, missing);
      const incomplete = readBack({ adb, offer });
      expect(readBack({ adb, offer, before: incomplete.observed }).readback?.sameInstall).toBe(false);
    }
    Object.assign(phone, { appId: "10234", firstInstall: before.observed.identity.firstInstall });
    phone.initiator = "com.android.shell";
    expect(readBack({ adb, offer, before: before.observed })).toMatchObject({ passed: false, readback: { selfInitiated: false } });
    // spec/release/index.md, "An unattended readback requires a fresh successful automatic installer session on the same phone with no owner confirmation"
    phone.initiator = PACKAGE;
    installer.now = 2000;
    const binding = `alpha-update://${PACKAGE}/122/${offer.sha256}/${offer.signerSha256}/8/intent`;
    const session = [
      "  Session 1017067044:",
      `    userId=0 mOriginalInstallerUid=10234 mOriginalInstallerPackageName=${PACKAGE} `,
      `    installerPackageName=${PACKAGE} installInitiatingPackageName=${PACKAGE} `,
      "    mInstallerUid=10234 createdMillis=1100 updatedMillis=1700 committedMillis=1300 ",
      `    sizeBytes=4096 referrerUri=${binding.slice(0, 9)}`,
      `    ${binding.slice(9)}/automatic requireUserAction=NOT_REQUIRED `,
      "    mCommitted=true mPermissionsManuallyAccepted=false mFinalStatus=1 ",
      `    mSessionApplied=true mSessionFailed=false mAppPackageName=${PACKAGE} `, "",
    ].join("\n");
    const result = () => readBack({ adb, offer, before: enrolled, unattended: true });
    installer.sessions = session;
    expect(result()).toMatchObject({ passed: true, readback: { offerKept: false }, unattended: { method: "Automatic", sessionId: "1017067044", confirmation: "WithoutConfirmation" } });
    expect(readBack({ adb, offer, before: sameOffer, unattended: true }).passed).toBe(true);
    expect(readBack({ adb, offer, before: lagging, unattended: true }).passed).toBe(true);
    const incompleteBaseline = JSON.parse(JSON.stringify({ ...enrolled, identity: undefined })) as Observed;
    expect(readBack({ adb, offer, before: incompleteBaseline, unattended: true }).unattended?.method).toBe("Indeterminate");
    expect(readBack({ adb, offer, before: { ...enrolled, sha256: digest("different bytes of previous version") }, unattended: true }).passed).toBe(false);
    expect(readBack({ adb, offer, before: enrolled }).passed).toBe(false);
    expect(readBack({ adb, offer, before: before.observed, unattended: true }).unattended?.method).toBe("Indeterminate");
    installer.sessions = session.replace("mPermissionsManuallyAccepted=false", "mPermissionsManuallyAccepted=true");
    expect(result()).toMatchObject({ passed: false, unattended: { method: "Manual" } });
    installer.sessions = installer.sessions.replace("/intent/automatic", "/intent").replace("NOT_REQUIRED", "UNSPECIFIED");
    expect(result().unattended?.method).toBe("Manual");
    for (const incomplete of [
      "", session.replace("mPermissionsManuallyAccepted=false ", ""), session.replace("NOT_REQUIRED", "UNSPECIFIED"),
      session.replace(offer.sha256, digest("unrelated file")), session.replace("mInstallerUid=10234", "mInstallerUid=2000"),
      session.replace("mFinalStatus=1", "mFinalStatus=0"), session.replace("createdMillis=1100", "createdMillis=999"),
      session + session.replace("1017067044", "1017067045"),
    ]) {
      installer.sessions = incomplete;
      expect(result()).toMatchObject({ passed: false, unattended: { method: "Indeterminate" } });
    }
    installer.sessions = session;
    installer.serial = "another-pilot";
    expect(result().unattended?.method).toBe("Indeterminate");
    installer.serial = "pilot-1";
    const originalBoot = installer.boot;
    installer.boot = "2356c535-01f6-45c9-8ce3-94150a5c4855";
    expect(result().unattended?.method).toBe("Indeterminate");
    installer.boot = originalBoot;
    installer.now = 1000;
    Object.assign(phone, { version: 121, apk: previousOffer.sha256 });
    const alreadyCreated = readBack({ adb, offer: previousOffer, unattended: true }).observed;
    Object.assign(phone, { version: 122, apk: offer.sha256 });
    installer.now = 2000;
    expect(readBack({ adb, offer, before: alreadyCreated, unattended: true }).unattended?.method).toBe("Indeterminate");
    installer.signer = digest("different signing key");
    expect(result().unattended?.method).toBe("Indeterminate");
    expect(phone.sent.filter((line) => line !== "shell dumpsys package installs").every((line) => !/install|role add|set-home|am start|force-stop/.test(line))).toBe(true);
  });
});

describe("Prove the protected release keys (spec/release/index.md, \"Story: Sign a release\")", () => {
  it('refuses to map a Pixel module APK to a different release identity in a signing dry run (spec/release/index.md, "Story: Sign a release")', async () => {
    const directory = scratch();
    const source = "packages/modules/AdServices/adservices/apk/com.android.adservices.api";
    const request = {
      targetFiles: join(directory, "target-files.zip"), targetFilesSha256: digest("target files"),
      out: join(directory, "signed"), keysDir: join(directory, "keys"), releasetools: join(directory, "tools"),
      source: { profile: { name: "pixel10a", file: join(directory, "source.json"), sha256: digest("source") }, sourceRoot: directory },
      keyMap: { [source]: "platform" },
    };
    const rejected = await run("sign", "--request", write(directory, "request.json", request), "--dry-run");
    expect(rejected).toMatchObject({ ok: false, tag: "UsageError" });
    expect(!rejected.ok && rejected.said).toContain("must use its enrolled adservices_api identity");
  });

  it("builds the verified-boot metadata Alpha committed from its key", () => {
    const committed = readFileSync(place("aosp/signing/public/avb_pkmd.bin"));
    const bits = committed.readUInt32BE(0);
    const n = committed.subarray(8, 8 + bits / 8).toString("base64url");
    const key = createPublicKey({ key: { kty: "RSA", n, e: "AQAB" }, format: "jwk" }).export({ type: "spki", format: "der" });
    // spec/release/index.md, "The protected keys are proven to be the enrolled ones: each of the 23 OS certificates, the two verified-boot keys and Alpha's app key pairs with its committed public identity, none is a test key, and no two are the same"
    expect(avbMetadata(key, bits).equals(committed)).toBe(true);
  });

  it("proves disposable keys that match their committed identities, and refuses when one committed identity is another key's", () => {
    const directory = scratch();
    const keys = join(directory, "keys");
    const committed = join(directory, "public");
    mkdirSync(keys);
    mkdirSync(committed);
    const openssl = (...args: string[]) => execFileSync("openssl", args, { stdio: ["ignore", "pipe", "pipe"] });
    const certificate = (name: string, bits = 2048) => {
      openssl("req", "-x509", "-newkey", `rsa:${bits}`, "-nodes", "-keyout", join(directory, `${name}.key`), "-out", join(keys, `${name}.x509.pem`), "-subj", `/CN=${name}`, "-days", "1");
      return createHash("sha256").update(openssl("x509", "-in", join(keys, `${name}.x509.pem`), "-outform", "DER")).digest("hex");
    };
    const names = ["releasekey", "platform", "shared", "media", "networkstack", "sdk_sandbox", "bluetooth", "nfc", "apex"];
    const certificates: Record<string, string> = {};
    const entries: unknown[] = [];
    for (const name of names) {
      certificates[name] = certificate(name);
      openssl("pkcs8", "-topk8", "-in", join(directory, `${name}.key`), "-outform", "DER", "-out", join(keys, `${name}.pk8.enc`), "-passout", "pass:os-secret");
      copyFileSync(join(keys, `${name}.x509.pem`), join(committed, `${name}.x509.pem`));
      entries.push({ name, kind: "x509-pk8", certificateSha256: certificates[name] });
    }
    const avb: Record<string, Buffer> = {};
    for (const name of ["apex_payload", "avb"]) {
      openssl("genrsa", "-out", join(directory, `${name}.key`), "2048");
      openssl("rsa", "-in", join(directory, `${name}.key`), "-pubout", "-out", join(keys, `${name}.pub.pem`));
      openssl("pkcs8", "-topk8", "-in", join(directory, `${name}.key`), "-out", join(keys, `${name}.pem.enc`), "-passout", "pass:os-secret");
      avb[name] = avbMetadata(openssl("pkey", "-pubin", "-in", join(keys, `${name}.pub.pem`), "-outform", "DER"), 2048);
      writeFileSync(join(keys, `${name}.avbpubkey`), avb[name] ?? "");
      entries.push({ name, kind: "avb-rsa", avbPublicKeySha256: digestOf(avb[name]) });
    }
    writeFileSync(join(keys, "avb_pkmd.bin"), avb.avb ?? "");
    writeFileSync(join(committed, "avb_pkmd.bin"), avb.avb ?? "");
    writeFileSync(join(committed, "apex_payload.avbpubkey"), avb.apex_payload ?? "");
    writeFileSync(join(keys, "fingerprints.json"), JSON.stringify({ schemaVersion: 1, testKeys: false, keys: entries }));
    const appSigner = certificate("alphaphone_app");
    copyFileSync(join(keys, "alphaphone_app.x509.pem"), join(committed, "alphaphone_app.x509.pem"));
    openssl("pkcs12", "-export", "-inkey", join(directory, "alphaphone_app.key"), "-in", join(keys, "alphaphone_app.x509.pem"), "-name", "alpha-release", "-out", join(directory, "app.p12"), "-passout", "pass:app-secret");
    rmSync(join(keys, "alphaphone_app.x509.pem"));
    execFileSync("tar", ["czf", join(directory, "keys.tgz"), "-C", keys, ...readdir(keys)], { env: { ...process.env, COPYFILE_DISABLE: "1" } });
    const archive = readFileSync(join(directory, "keys.tgz")).toString("base64");
    const half = Math.ceil(archive.length / 8) * 4;
    const modules = join(directory, "modules");
    mkdirSync(modules);
    const moduleNames = Array.from({ length: 14 }, (_, index) => `module_${index}`);
    for (const [index, name] of moduleNames.entries()) {
      certificates[name] = certificate(name, index === 0 ? 4096 : 2048);
      openssl("pkcs8", "-topk8", "-in", join(directory, `${name}.key`), "-outform", "DER", "-out", join(modules, `${name}.pk8.enc`),
        "-v2", "aes-256-cbc", "-v2prf", "hmacWithSHA256", "-iter", index === 0 ? "600000" : "2048", "-passout", "pass:module-secret");
      copyFileSync(join(keys, `${name}.x509.pem`), join(committed, `${name}.x509.pem`));
    }
    const modulePacket = () => {
      const bytes = execFileSync("tar", ["--format=ustar", "-czf", "-", "-C", modules, ...readdir(modules)], { env: { ...process.env, COPYFILE_DISABLE: "1" } });
      const split = Math.floor(bytes.length / 2);
      return { ALPHA_OS_MODULE_KEYS_PART1_B64: bytes.subarray(0, split).toString("base64"), ALPHA_OS_MODULE_KEYS_PART2_B64: bytes.subarray(split).toString("base64"),
        ALPHA_OS_MODULE_KEYS_PASSPHRASE: "module-secret" };
    };
    const secrets = {
      ...modulePacket(),
      ALPHA_OS_RELEASE_KEYS_PART1_B64: archive.slice(0, half), ALPHA_OS_RELEASE_KEYS_PART2_B64: archive.slice(half), ALPHA_OS_RELEASE_KEYS_PASSPHRASE: "os-secret",
      ALPHA_APP_RELEASE_KEYSTORE_B64: readFileSync(join(directory, "app.p12")).toString("base64"), ALPHA_APP_RELEASE_KEYSTORE_PASSWORD: "app-secret",
    };
    const bits = Object.fromEntries([...names, "apex_payload", "avb", "alphaphone_app"].map((name) => [name, 2048]));
    for (const [index, name] of moduleNames.entries()) bits[name] = index === 0 ? 4096 : 2048;
    const enrolled = { certificates, avbSha256: digestOf(avb.avb), appSigner, bits, publicDirectory: committed };
    // spec/release/index.md, "The protected keys are proven to be the enrolled ones: each of the 23 OS certificates, the two verified-boot keys and Alpha's app key pairs with its committed public identity, none is a test key, and no two are the same"
    const existing = readdir(directory).sort();
    expect(() => withPixelSigningKeys({ secrets, enrolled, scratch: directory }, (material, proof) => {
      expect(proof.custody).toEqual({ pairs: 26, matching: 26, distinct: true, testKeys: false });
      expect(statSync(material).mode & 0o777).toBe(0o700);
      expect(readdir(material).sort()).toEqual([
        ...[...names, ...moduleNames].flatMap((name) => [`${name}.pk8`, `${name}.x509.pem`]),
        ...["apex_payload", "avb"].flatMap((name) => [`${name}.avbpubkey`, `${name}.pem`, `${name}.pub.pem`]),
        "avb_pkmd.bin",
      ].sort());
      expect(readdir(material).every((name) => (statSync(join(material, name)).mode & 0o777) === 0o600)).toBe(true);
      const key = openssl("pkcs8", "-nocrypt", "-inform", "DER", "-in", join(material, "platform.pk8"));
      expect(createPublicKey(key).export({ type: "spki", format: "der" })).toEqual(
        createPublicKey(readFileSync(join(committed, "platform.x509.pem"))).export({ type: "spki", format: "der" }),
      );
      const moduleKey = createPrivateKey({ key: readFileSync(join(material, "module_0.pk8")), type: "pkcs8", format: "der" });
      expect(new X509Certificate(readFileSync(join(committed, "module_0.x509.pem"))).checkPrivateKey(moduleKey)).toBe(true);
      expect(readFileSync(join(material, "avb_pkmd.bin"))).toEqual(avb.avb);
      throw new Error("signing stopped");
    })).toThrow("signing stopped");
    expect(readdir(directory).sort()).toEqual(existing);
    writeFileSync(join(modules, "unexpected.pk8.enc"), "unexpected member");
    expect(() => custodyProof({ secrets: { ...secrets, ...modulePacket() }, enrolled, scratch: directory })).toThrow("unexpected entry");
    rmSync(join(modules, "unexpected.pk8.enc"));
    const protectedFile = join(modules, "module_1.pk8.enc");
    const encrypted = readFileSync(protectedFile);
    openssl("pkcs8", "-topk8", "-nocrypt", "-in", join(directory, "module_1.key"), "-outform", "DER", "-out", protectedFile);
    expect(() => custodyProof({ secrets: { ...secrets, ...modulePacket() }, enrolled, scratch: directory })).toThrow();
    writeFileSync(protectedFile, encrypted);
    const original = readFileSync(join(committed, "module_1.x509.pem"));
    copyFileSync(join(committed, "shared.x509.pem"), join(committed, "module_1.x509.pem"));
    expect(custodyProof({ secrets, enrolled, scratch: directory }).custody).toEqual({ pairs: 26, matching: 25, distinct: false, testKeys: false });
    writeFileSync(join(committed, "module_1.x509.pem"), original);
    copyFileSync(join(committed, "media.x509.pem"), join(committed, "platform.x509.pem"));
    expect(custodyProof({ secrets, enrolled, scratch: directory }).custody).toEqual({ pairs: 26, matching: 25, distinct: true, testKeys: false });
    expect(readdir(directory).sort()).toEqual(existing);
  }, 300_000);

  it('reads the signing key packet across EAGAIN gaps on a non-blocking stdin pipe and enforces wait and size limits (spec/release/index.md, "Story: Sign a release")', async () => {
    const directory = scratch();
    const expected = {
      ALPHA_OS_MODULE_KEYS_PART1_B64: "synthetic-module-1",
      ALPHA_OS_MODULE_KEYS_PART2_B64: "synthetic-module-2",
      ALPHA_OS_MODULE_KEYS_PASSPHRASE: "synthetic-module-pass",
      ALPHA_OS_RELEASE_KEYS_PART1_B64: "synthetic-part-1",
      ALPHA_OS_RELEASE_KEYS_PART2_B64: "synthetic-part-2",
      ALPHA_OS_RELEASE_KEYS_PASSPHRASE: "synthetic-os-pass",
      ALPHA_APP_RELEASE_KEYSTORE_B64: "synthetic-app-keystore",
      ALPHA_APP_RELEASE_KEYSTORE_PASSWORD: "synthetic-app-pass",
    };
    const releaseScript = place("scripts/release.ts");
    const readerScript = [
      'import { readSync } from "node:fs";',
      'import { pathToFileURL } from "node:url";',
      "const { pixelSigningSecrets } = await import(pathToFileURL(process.argv[2]).href);",
      "const timeoutMs = Number(process.argv[3]);",
      "process.stdin.pause();",
      'let probe = "blocking";',
      "try { readSync(0, Buffer.alloc(1), 0, 1, null); } catch (cause) { probe = cause?.code ?? String(cause); }",
      'process.stdout.write(`ready:${probe}\\n`);',
      "const secrets = pixelSigningSecrets(0, { retryMs: 10, timeoutMs });",
      'process.stdout.write(`${JSON.stringify(secrets)}\\n`);',
    ].join("\n");
    const runPipeCase = (
      timeoutMs: number,
      feed: (stdin: NodeJS.WritableStream) => Promise<void> | void,
    ) => new Promise<{ code: number | null; ready: string; body: string; stderr: string }>((resolveCase, rejectCase) => {
      const child = spawn(process.execPath, ["--input-type=module", "-e", readerScript, "pipe-reader", releaseScript, String(timeoutMs)], {
        stdio: ["pipe", "pipe", "pipe"],
      });
      child.stdin.on("error", () => { void 0; });
      let stdout = "";
      let stderr = "";
      let readyLine = "";
      let fed = false;
      child.stdout.on("data", (chunk: Buffer) => {
        stdout += chunk.toString("utf8");
        if (!fed && stdout.includes("\n")) {
          fed = true;
          const idx = stdout.indexOf("\n");
          readyLine = stdout.slice(0, idx);
          void Promise.resolve(feed(child.stdin)).catch(rejectCase);
        }
      });
      child.stderr.on("data", (chunk: Buffer) => { stderr += chunk.toString("utf8"); });
      child.on("error", rejectCase);
      child.on("close", (code) => {
        const idx = stdout.indexOf("\n");
        resolveCase({ code, ready: readyLine, body: idx >= 0 ? stdout.slice(idx + 1).trim() : "", stderr });
      });
    });

    const delay = (ms: number) => Effect.runPromise(Effect.sleep(`${ms} millis`));
    const payload = JSON.stringify(expected);
    const mid = Math.floor(payload.length / 2);
    const chunked = await runPipeCase(5_000, async (stdin) => {
      await delay(60);
      stdin.write(payload.slice(0, mid));
      await delay(60);
      stdin.end(payload.slice(mid));
    });
    expect(chunked.ready).toMatch(/^ready:(EAGAIN|EWOULDBLOCK)$/);
    expect(chunked.code).toBe(0);
    expect(JSON.parse(chunked.body)).toEqual(expected);

    const timedOut = await runPipeCase(80, () => {
      void 0;
    });
    expect(timedOut.ready).toMatch(/^ready:(EAGAIN|EWOULDBLOCK)$/);
    expect(timedOut.code).not.toBe(0);
    expect(timedOut.stderr).toContain("timed out waiting for the Pixel signing key packet");

    const oversized = await runPipeCase(5_000, (stdin) => {
      const block = Buffer.alloc(16 * 1024, 0x78);
      for (let i = 0; i < 17; i += 1) stdin.write(block);
      stdin.end();
    });
    expect(oversized.ready).toMatch(/^ready:(EAGAIN|EWOULDBLOCK)$/);
    expect(oversized.code).not.toBe(0);
    expect(oversized.stderr).toContain("the Pixel signing key packet is too large");

    const incompleteFile = write(directory, "incomplete.json", { ALPHA_OS_RELEASE_KEYS_PART1_B64: "only-one" });
    const incompleteFd = openSync(incompleteFile, constants.O_RDONLY);
    try {
      expect(() => pixelSigningSecrets(incompleteFd)).toThrow("the Pixel signing key packet is incomplete");
    } finally {
      closeSync(incompleteFd);
    }
  });
});

it('binds an owner decision to the applied build and preserves an existing signature (spec/release/os.md, "Story: Recover an image")', async () => {
  const directory = scratch();
  const challenge = place("../../.eliza/packages/os/test/fixtures/system-updater/owner-resolution-finish.txt");
  const out = join(directory, "owner.sig");
  const args = ["pixel-resolve", "--challenge", challenge, "--challenge-sha256", digestOf(readFileSync(challenge)), "--out", out];
  const applied = "b".repeat(64);
  const clock = vi.spyOn(Date, "now").mockReturnValue(1_796_000_000_000);
  try {
    for (const [action, sha] of [["recover-withdrawn", applied], ["finish-superseded", "a".repeat(64)]] as const) {
      expect(await released(...args, "--action", action, "--applied-sha256", sha)).toMatchObject({
        ok: false, tag: "ReleaseRefused", said: "the owner resolution challenge does not match the reviewed Alpha action and build",
      });
    }
    expect(existsSync(out)).toBe(false);
    writeFileSync(out, "previous signature");
    expect(await released(...args, "--action", "finish-superseded", "--applied-sha256", applied)).toMatchObject({
      ok: false, tag: "ReleaseRefused", said: "release custody: the owner resolution signature already exists",
    });
    expect(readFileSync(out, "utf8")).toBe("previous signature");
  } finally {
    clock.mockRestore();
  }
});

it(`admits production enrollment and the separate disabled-device ledger for the spare (spec/release/os.md, "The updater is enabled only when every gate has passed"; spec/release/os.md, "A production release enrols its updater only after a qualification that enabled it with every gate and drill passed, kept a known-good release of the pinned product and keys that wipes nothing, and applied a newer published release"; spec/release/os.md, "A private Pixel qualification image requires every disabled-device drill and an applied published release"; spec/release/os.md, "A private bridge qualifies only the retained v1508 to public v1532 installation")`, async () => {
  const directory = scratch();
  mkdirSync(join(directory, "aosp/release-evidence"), { recursive: true });
  const evidenceFile = (name: string, contents: unknown) => {
    const file = `aosp/release-evidence/${name}.json`;
    return { file, sha256: digestOf(readFileSync(write(directory, file, contents))) };
  };
  const { product, device, certificate, avb } = Os.pinned;
  const baseline = { build: 1, product, device, certificate, avb, wipe: false };
  const newer = { ...baseline, build: 2 };
  const gates = {
    "signed-image": "SignedImage", channel: "ChannelGate", trust: "Trust", selinux: "Selinux", engine: "Engine",
    "cache-retention": "CacheRetention", "candidate-recovery": "CandidateRecovery", "physical-recovery": "PhysicalRecovery",
  } as const;
  const drills = {
    "signed-update": "SignedUpdate", "interrupted-update": "InterruptedUpdate", "compatible-rollback": "CompatibleRollback", "stock-recovery": "StockRecovery",
  } as const;
  const world = ledger<Os.Os, Os.Event>(Os, join(directory, "aosp/release-evidence/ledger.json"));
  const events: Os.Event[] = [
    { type: "stage", profile: Os.pinned }, { type: "check", base: Os.stock, goal: baseline },
    { type: "startApply" }, { type: "finish" }, { type: "retainKnownGood" },
    { type: "check", base: baseline, goal: newer }, { type: "startApply" }, { type: "interrupt" }, { type: "resume" }, { type: "finish" },
    { type: "fallback", toStock: false, image: "" }, { type: "fallback", toStock: true, image: Os.stockFactoryImage },
    ...Object.values(drills).map((drill): Os.Event => ({ type: "recordDrill", drill, passed: true })),
    ...Object.values(gates).map((gate): Os.Event => ({ type: "pass", gate })), { type: "enable" },
  ];
  for (const event of events) world.take(event);
  const ledgerRef = { file: "aosp/release-evidence/ledger.json", sha256: digestOf(readFileSync(join(directory, "aosp/release-evidence/ledger.json"))) };
  const fingerprint = (number: number) => `Alpha/alpha_stallion_phone/stallion:17/cp2a/${number}:user/release-keys`;
  const otaSha256 = digest("baseline.zip");
  const knownGood = evidenceFile("known-good", {
    build: { fingerprint: fingerprint(1), dateUtc: 1 }, product, device, certificates: { releasekey: certificate },
    verifiedBoot: { publicKeySha256: avb }, artifacts: { ota: { sha256: otaSha256 } },
  });
  write(directory, "aosp/pixel10a-ota-channel.json", {
    product, device, otaCertificateSha256: certificate, avbPublicKeySha256: avb, downgradeAllowed: false,
    recovery: { knownGoodRelease: { buildFingerprint: fingerprint(1), otaSha256, recordFile: knownGood.file } },
    drills: { signedUpdate: "passed", interruptedUpdate: "passed", compatibleRollback: "passed", stockRecovery: "passed" },
  });
  const sourceLockSha256 = digest("aosp-source-lock");
  write(directory, "aosp/pixel10a-release.json", { sourceLock: { sha256: sourceLockSha256 } });
  const manifest = evidenceFile("published", {
    schema: 1, product, device, url: osArchiveUrl("alpha-os-v2.zip", undefined, "os-stable"), buildFingerprint: fingerprint(2),
    buildTimestamp: 2, sizeBytes: 1900, sha256: digest("update.zip"),
  });
  const report = evidenceFile("drill-report", { result: "test receipt" });
  const inputOn = (fingerprint: string, bootIdSha256: string) => ({
    schemaVersion: 1, stage: "public-launcher-ask-input", ok: true, fingerprint, bootIdSha256,
    launcher: { versionCode: 1400, activeSha256: digest(fingerprint), productSha256: digest(fingerprint) },
    home: "ai.alphacompute.alphaphone/.MainActivity", conversationSheet: true, activeIme: "com.android.inputmethod.latin/.LatinIME",
    frame: [0, 1526, 1080, 2424], densityDpi: 420, keyboardHeightDp: 898 * 160 / 420, button: [916, 1354, 1034, 1475],
    keyboard: { theme: 4, width: 1080, height: 667 }, configuredTheme: 4, contactsNotice: false,
    navigation: "2", promptSubmitted: true, buttonAboveKeyboard: true,
  });
  const signedUpdate = evidenceFile("public-update", { bootIdSha256: digest("production boot"), input: inputOn(fingerprint(2), digest("production boot")) });
  const approval = {
    schema: 1, ledger: ledgerRef, knownGood, manifest, sourceLockSha256, productMakefileSha256: digest("makefile"),
    publication: { run: "42", attempt: "1", commit: "a".repeat(40) },
    evidence: Object.fromEntries([...Object.keys(drills), ...Object.keys(gates)].map((name) => [name, name === "signed-update" ? signedUpdate : report])),
  };
  const stale = evidenceFile("stale-input", { bootIdSha256: digest("another boot"), input: inputOn(fingerprint(2), digest("production boot")) });
  write(directory, "aosp/pixel10a-enrollment.json", { ...approval, evidence: { ...approval.evidence, "signed-update": stale } });
  expect(() => reviewedPixelEnrollment(directory)).toThrow("observed production boot");
  const approvalFile = write(directory, "aosp/pixel10a-enrollment.json", approval);
  expect(reviewedPixelEnrollment(directory)).toEqual({
    qualificationSha256: digestOf(readFileSync(approvalFile)), productMakefileSha256: approval.productMakefileSha256,
    manifestFile: join(directory, manifest.file), manifestUrl: Os.pinned.manifest, hosts: ["github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"], certificateSha256: certificate,
    publishRun: "42", publishAttempt: "1", publishCommit: "a".repeat(40),
  });
  expect(reviewedFieldUpdater(directory)).toBeUndefined();
  const fieldTarget = "Alpha/alpha_stallion_phone/stallion:17/cp2a/alpha.42.1:user/release-keys";
  const updater = { packageName: "ai.eliza.systemupdater", versionCode: 123456, certificateSha256: digest("platform"),
    sha256: digest("field installer"), bytes: 102400 };
  write(directory, "aosp/pixel10a-release.json", { sourceLock: { sha256: sourceLockSha256 }, signer: { platformCertificateSha256: updater.certificateSha256 } });
  const fieldPublication = evidenceFile("field-publication", { schema: "alpha-release-bundle/v1", version: 1400, pixel: { fingerprint: fieldTarget, buildNumber: "alpha.42.1" },
    apk: { sha256: digest(fieldTarget) },
    ota: { sha256: digest("field target") }, signedRecord: { sha256: digest("signed record") }, systemUpdater: updater });
  const fieldSource = { fingerprint: "Alpha/alpha_stallion_phone/stallion:17/cp2a/alpha.41.1:user/release-keys", versionCode: 37, sha256: digest("original updater") };
  const fieldObservation = { schema: 1, source: fieldSource, previousInput: { keyboard: { theme: 3 }, navigation: "0" }, installedUpdaterSha256: updater.sha256, confirmation: "OwnerConfirmed", osInstall: "NativeUnattended",
    targetFingerprint: fieldTarget, appliedOtaSha256: digest("field target"), markerBefore: digest("marker"), markerAfter: digest("marker"),
    bootIdSha256: digest("field boot"), input: inputOn(fieldTarget, digest("field boot")) };
  const stageField = (result: typeof fieldObservation & { laterLauncher?: ReturnType<typeof evidenceFile> }) => write(directory, "aosp/pixel10a-field-update.json",
    { schema: 1, tag: "alpha-v1400", publication: fieldPublication, evidence: [evidenceFile("physical-input", result)] });
  stageField(fieldObservation);
  expect(reviewedFieldUpdater(directory)?.offer).toEqual({ schema: 1, ...updater, sources: [fieldSource] });
  const laterApk = { ...fieldObservation.input.launcher, versionCode: 1401, activeSha256: digest("later launcher") };
  const updated = { ...fieldObservation, input: { ...fieldObservation.input, launcher: laterApk } };
  stageField(updated);
  expect(() => reviewedFieldUpdater(directory)).toThrow("Field evidence");
  const offer = { schema: "alpha-update/v1", variant: "launcher", signerSha256: enrolledSigner.signerSha256,
    versionCode: laterApk.versionCode, sha256: laterApk.activeSha256, apkUrl: apkUrl(laterApk.versionCode), sizeBytes: 18000 };
  const laterLauncher = evidenceFile("later-launcher", offer);
  stageField({ ...updated, laterLauncher });
  expect(reviewedFieldUpdater(directory)?.offer.sources).toEqual([fieldSource]);
  for (const launcher of [{ ...laterApk, activeSha256: digest("other") }, { ...laterApk, productSha256: digest("other") }, { ...laterApk, versionCode: 1400 }]) {
    stageField({ ...updated, laterLauncher, input: { ...updated.input, launcher } });
    expect(() => reviewedFieldUpdater(directory)).toThrow("Field evidence");
  }
  stageField({ ...updated, laterLauncher: evidenceFile("foreign-launcher", { ...offer, signerSha256: digest("other") }) });
  expect(() => reviewedFieldUpdater(directory)).toThrow("Field evidence");
  stageField({ ...updated, laterLauncher: evidenceFile("wrong-version", { ...offer, sha256: laterApk.productSha256 }),
    input: { ...updated.input, launcher: { ...laterApk, activeSha256: laterApk.productSha256 } } });
  expect(() => reviewedFieldUpdater(directory)).toThrow("Field evidence");
  const another = { ...fieldObservation, source: { ...fieldSource, fingerprint: fieldSource.fingerprint.replace("41.1", "40.1") } };
  write(directory, "aosp/pixel10a-field-update.json", { schema: 1, tag: "alpha-v1400", publication: fieldPublication,
    evidence: [evidenceFile("physical-input", fieldObservation), evidenceFile("second-input", another)] });
  expect(() => reviewedFieldUpdater(directory)).toThrow("Field evidence");
  for (const change of [
    { bootIdSha256: digest("unrelated boot") },
    { frame: [0, 1525, 1080, 2424], keyboardHeightDp: 899 * 160 / 420 },
    { frame: [0, 1480, 1080, 2424] }, { densityDpi: 0 }, { button: [916, 1406, 1034, 1527] },
    { configuredTheme: 3 }, { contactsNotice: true }, { keyboard: { ...fieldObservation.input.keyboard, height: 0 } },
  ]) {
    stageField({ ...fieldObservation, input: { ...fieldObservation.input, ...change } });
    expect(() => reviewedFieldUpdater(directory)).toThrow();
  }
  for (const previousInput of [{ ...fieldObservation.previousInput, keyboard: { theme: 4 } }, { ...fieldObservation.previousInput, navigation: "2" }]) {
    stageField({ ...fieldObservation, previousInput });
    expect(() => reviewedFieldUpdater(directory)).toThrow();
  }
  stageField({ ...fieldObservation, input: { ...fieldObservation.input, fingerprint: fieldSource.fingerprint } });
  expect(() => reviewedFieldUpdater(directory)).toThrow("Field evidence");
  stageField({ ...fieldObservation, input: { ...fieldObservation.input, ok: false } });
  expect(() => reviewedFieldUpdater(directory)).toThrow();
  stageField({ ...fieldObservation, installedUpdaterSha256: digest("another installer") });
  expect(() => reviewedFieldUpdater(directory)).toThrow("Field evidence");
  stageField({ ...fieldObservation, markerAfter: digest("new data") });
  expect(() => reviewedFieldUpdater(directory)).toThrow("Field evidence");
  const versionedManifest = evidenceFile("published-versioned", {
    schema: 1, product, device, url: osArchiveUrl("alpha-os-v2.zip", undefined, "alpha-v1400"), buildFingerprint: fingerprint(2),
    buildTimestamp: 2, sizeBytes: 1900, sha256: digest("update.zip"),
  });
  write(directory, "aosp/pixel10a-enrollment.json", { ...approval, manifest: versionedManifest });
  expect(reviewedPixelEnrollment(directory)).toMatchObject({ manifestFile: join(directory, versionedManifest.file), manifestUrl: Os.pinned.manifest });
  write(directory, "aosp/pixel10a-enrollment.json", approval);
  const checkout = join(directory, "checkout");
  const vendor = join(checkout, "vendor/alphaphone");
  const guard = join(vendor, "brand/image-features/require-system-updater.mk");
  mkdirSync(dirname(guard), { recursive: true });
  copyFileSync(place("aosp/branding/require-system-updater.mk"), guard);
  cpSync(dirname(place("@elizaos/os/aosp/system-updater/product.mk")), join(vendor, "system-updater"), { recursive: true });
  const productFile = join(vendor, `${product}.mk`);
  writeFileSync(productFile, "$(call inherit-product, vendor/alphaphone/system-updater/product.mk)\n");
  const evaluateNativeProduct = () => spawnSync("make", ["-rRs", "-f", "-", "check-product"], {
    cwd: checkout, encoding: "utf8", input: `include ${place("aosp/native-suite/native-suite.mk")}\ncheck-product: ; @:\n`,
  });
  expect(evaluateNativeProduct().stderr).toContain("Missing vendor/alphaphone/enrollment.json");
  const receipt = join(vendor, "enrollment.json");
  const publicCertificate = place("aosp/signing/public/releasekey.x509.pem");
  const applied = await Effect.runPromise(enrollUpdater({
    checkout, descriptor: place("aosp/pixel10a.json"),
    channel: { manifestUrl: Os.pinned.manifest, hosts: reviewedPixelEnrollment(directory).hosts, product, device,
      otaCertificateSha256: digestOf(new X509Certificate(readFileSync(publicCertificate)).raw) },
    certificate: publicCertificate, productMakefileSha256: digestOf(readFileSync(productFile)), receipt, execute: true,
  }).pipe(Effect.provide(NodeServices.layer)));
  expect(applied.outcome).toBe("EnrollmentWritten");
  expect(evaluateNativeProduct().status).toBe(0);
  const enrolledProduct = readFileSync(productFile, "utf8");
  writeFileSync(productFile, enrolledProduct.replace("$(call inherit-product, vendor/alphaphone/system-update-enrollment/enrollment.mk)", ""));
  expect(evaluateNativeProduct().stderr).toContain("differ from the verified enrollment");
  writeFileSync(productFile, enrolledProduct);
  for (const input of Object.keys(applied.files)) {
    const absolute = join(checkout, input);
    const bytes = readFileSync(absolute);
    rmSync(absolute);
    expect(evaluateNativeProduct().stderr).toContain(`Missing ${input}`);
    writeFileSync(absolute, input.endsWith("config.xml") ? bytes.toString().replace(">true<", ">false<") : "");
    expect(evaluateNativeProduct().stderr).toContain("differ from the verified enrollment");
    writeFileSync(absolute, bytes);
  }
  expect(evaluateNativeProduct().status).toBe(0);
  expect(() => reviewedPixelQualification(directory)).toThrow("pixel10a-qualification.json");
  const privateLedger = evidenceFile("disabled-drills", { taken: events.filter((event) => event.type !== "pass" && event.type !== "enable") });
  const drillEvidence = Object.fromEntries(Object.keys(drills).map((drill) => [drill, evidenceFile(drill, { schema: 1, drill, result: "passed" })]));
  const manifestUrl = "https://pixel-lab.example.test/ota/alpha-os-update.json";
  expect(await run("qualification-check", "--manifest-url", manifestUrl)).toMatchObject({ ok: false, tag: "UsageError", said: "unknown argument --manifest-url" });
  expect(await run("enroll", "--purpose", "qualification", "--manifest-url", manifestUrl)).toMatchObject({ ok: false, tag: "UsageError", said: "unknown argument --manifest-url" });
  const baselineManifest = evidenceFile("published-baseline", {
    schema: 1, product, device, url: osArchiveUrl("alpha-os-v1.zip", undefined, "os-stable"), buildFingerprint: fingerprint(1),
    buildTimestamp: 1, sizeBytes: 1800, sha256: otaSha256,
  });
  const privateApproval = { ...approval, ledger: privateLedger, evidence: drillEvidence, manifest: baselineManifest, manifestUrl };
  const privateFile = write(directory, "aosp/pixel10a-qualification.json", privateApproval);
  expect(reviewedPixelQualification(directory)).toEqual({
    qualificationSha256: digestOf(readFileSync(privateFile)), productMakefileSha256: approval.productMakefileSha256,
    manifestFile: join(directory, baselineManifest.file), manifestUrl, hosts: [new URL(manifestUrl).hostname], certificateSha256: certificate,
    publishRun: "42", publishAttempt: "1", publishCommit: "a".repeat(40),
  });
  const publishedRelease = evidenceFile("applied-public-update", {
    build: { fingerprint: fingerprint(2), dateUtc: 2 }, product, device, certificates: { releasekey: certificate },
    verifiedBoot: { publicKeySha256: avb }, artifacts: { ota: { sha256: digest("update.zip") } },
  });
  write(directory, "aosp/pixel10a-qualification.json", { ...privateApproval, manifest, publishedRelease });
  expect(reviewedPixelQualification(directory)).toMatchObject({ manifestFile: join(directory, manifest.file), manifestUrl });
  const unappliedManifest = evidenceFile("unapplied-public-update", {
    schema: 1, product, device, url: osArchiveUrl("alpha-os-v3.zip", undefined, "os-stable"), buildFingerprint: fingerprint(3),
    buildTimestamp: 3, sizeBytes: 1950, sha256: digest("unapplied.zip"),
  });
  for (const [change, reason] of [
    [{ manifest }, "newer public release needs a reviewed applied release record"],
    [{ manifest, publishedRelease: knownGood }, "applied release record differs"],
    [{ manifest: unappliedManifest, publishedRelease }, "does not show four disabled-device drills and an applied public release"],
    [{ ledger: ledgerRef }, "keep the updater disabled"],
    [{ evidence: { ...drillEvidence, "interrupted-update": drillEvidence["signed-update"] } }, "does not name the interrupted-update drill"],
    [{ manifestUrl: Os.pinned.manifest }, "needs a reviewed private HTTPS JSON manifest"],
    [{ manifestUrl: "https://user:password@pixel-lab.example.test/ota/alpha-os-update.json" }, "needs a reviewed private HTTPS JSON manifest"],
    [{ manifestUrl: `${manifestUrl}?token=ignored` }, "needs a reviewed private HTTPS JSON manifest"],
  ] as const) {
    write(directory, "aosp/pixel10a-qualification.json", { ...privateApproval, ...change });
    expect(() => reviewedPixelQualification(directory)).toThrow(reason);
  }
  const reserved = evidenceFile("reserved-private-build", {
    schema: 1, product, device, url: osArchiveUrl("alpha-os-v2.zip", undefined, "os-stable"), buildFingerprint: fingerprint(2).replace("/2:", "/alpha.qual.2:"),
    buildTimestamp: 2, sizeBytes: 1900, sha256: digest("update.zip"),
  });
  write(directory, "aosp/pixel10a-qualification.json", { ...privateApproval, manifest: reserved, publishedRelease });
  expect(() => reviewedPixelQualification(directory)).toThrow("does not name a production OTA");
  const forged = evidenceFile("skipped-gates", { state: { enabled: true }, taken: events.filter((event) => event.type !== "pass") });
  write(directory, "aosp/pixel10a-enrollment.json", { ...approval, ledger: forged });
  expect(() => reviewedPixelEnrollment(directory)).toThrow("cannot be replayed");
  write(directory, "aosp/pixel10a-enrollment.json", approval);
  evidenceFile("drill-report", { result: "changed after review" });
  expect(() => reviewedPixelEnrollment(directory)).toThrow("The reviewed enrollment file changed");
  type SignedRecord = { build: { fingerprint: string; dateUtc: string }; product: string; device: string;
    certificates: { releasekey: string }; verifiedBoot: { publicKeySha256: string }; payload: { sha256: string; metadata: Record<string,string> };
    artifacts: { signedTargetFiles: { sizeBytes: number; sha256: string }; ota: { type: string; sizeBytes: number; sha256: string; incrementalFrom: null | { sha256: string } } } };
  const transport = (name: string, data: SignedRecord) => ({ data, ref: evidenceFile(name, data) });
  const original = (version: string) => {
    const bytes = readFileSync(new URL(`fixtures/pixel-release/v${version}.json`, import.meta.url));
    const file = `aosp/release-evidence/v${version}.json`;
    writeFileSync(join(directory, file), bytes);
    return { ref: { file, sha256: digestOf(bytes) }, data: JSON.parse(bytes.toString()) as SignedRecord };
  };
  const older = original("1508");
  const newerPublic = original("1532");
  const bridge = transport("incremental-package", { ...newerPublic.data, payload: { ...newerPublic.data.payload, metadata: { ...newerPublic.data.payload.metadata, "pre-build":older.data.build.fingerprint } }, artifacts: { ...newerPublic.data.artifacts,
    ota: { type: "incremental", sizeBytes: 1100, sha256: digest("unique incremental"), incrementalFrom: { sha256: older.data.artifacts.signedTargetFiles.sha256 } } } });
  const identity = (r: typeof older) => ({ fingerprint: r.data.build.fingerprint, otaSha256: r.data.artifacts.ota.sha256,
    signedTargetsSha256: r.data.artifacts.signedTargetFiles.sha256, recordSha256: r.ref.sha256, payloadSha256: r.data.payload.sha256 });
  const source = identity(older), target = identity(newerPublic), incremental = identity(bridge);
  const immutable = (object: string, sha256: string, bytes = 100) => ({ bucket: "alpha-aosp-lab-20261024-private-apks", object, generation: "100", bytes, sha256 });
  const sourceObject = (stem: string, sha: string) => immutable("pixel-builds/100/1/sign/" + stem, sha);
  const publishedPartitions = readFileSync(new URL("fixtures/pixel-release/v1508-v1532-partitions.tsv", import.meta.url), "utf8").trimEnd().split("\n");
  const partitions = publishedPartitions.map(line => {
    const [name, priorBytes, priorHash, targetBytes, targetHash] = line.split("\t");
    return { name, prior:{sizeBytes:Number(priorBytes),sha256:priorHash}, target:{sizeBytes:Number(targetBytes),sha256:targetHash},
      sourceOperations:1, extents:{hash_tree_data_extent:{start:0,blocks:1},hash_tree_extent:{start:1,blocks:1},
        fec_data_extent:{start:0,blocks:2},fec_extent:{start:2,blocks:1}} };
  });
  const verified = { schema:"alpha-pixel-bridge-verification/v1", source, target, bridge:incremental,
    avbPublicKeySha256:avb,otaCertificateSha256:certificate,minorVersion:9,blockSize:4096,partitions };
  const proof = evidenceFile("bridge-proof", verified);
  const prefix = `private/pixel-bridges/${source.signedTargetsSha256}/${target.signedTargetsSha256}/${digest("100:1").slice(0, 32)}/`;
  const owner = { run: "100", attempt: "1", signAttempt: "1", controllerCommit: "a".repeat(40) };
  const [originalSource, originalTarget] = bridgePolicy.sources;
  if (!originalSource || !originalTarget) throw new Error("Missing original signed releases");
  const signed = { schema: "alpha-pixel-historical-signing/v1", ...owner, commit: owner.controllerCommit, signerCommit: "c".repeat(40), signerImageId: "33", sdkCommit: "d".repeat(40),
    privateBridgeSelection: "original-v1508-v1532", privateBridges: [{ sourceRecord: originalSource.record, sourceTargets: originalSource.targetFiles,
      sourceOta: originalSource.ota, targetRecord: originalTarget.record, targetFiles: originalTarget.targetFiles, targetOta: originalTarget.ota,
      ota: immutable(prefix + "incremental.zip", incremental.otaSha256, 1100), record: immutable(prefix + "incremental.json", bridge.ref.sha256),
      verification: immutable(prefix + "verification.json", proof.sha256) }] };
  const signer = evidenceFile("retained-signer", signed);
  const packet = { schema: "alpha-pixel-historical-qualification/v1", signer: { ...owner, receipt: { review: signer, stored: sourceObject("receipt.json", signer.sha256) } },
    incrementalRecord: bridge.ref, verification: proof, publishedRelease: newerPublic.ref };
  const hardware = digest("one spare"), marker = digest("unique user marker");
  const boot = (fingerprint: string, slot: string) => ({ tag: "OnAndroid", device: "stallion", fingerprint, slot, selinux: "Enforcing",
    flashLocked: false, verifiedBoot: { tag: "BootRead", booted: "Orange" } });
  const observe = (at: number, fingerprint: string, slot: string) => ({ at: String(at), deviceSha256: hardware, boot: boot(fingerprint, slot), markerSha256: marker });
  const pre = observe(1000, source.fingerprint, "SlotA"), post = observe(7000, target.fingerprint, "SlotB");
  const event = (at: number, phase: string, observed?: unknown, note?: string) => ({ at: new Date(at).toISOString(), phase, observed, note });
  const eventsOnSpare = [event(2000,"AwaitingSideload",pre.boot),event(3000,"Sideloading",{tag:"InSideload"}),
    event(3500,"AwaitingSideload",undefined,"operator interrupted sideload"),event(4500,"Sideloading",{tag:"InSideload"}),
    event(5000,"Transferred"),event(6000,"Verified",post.boot)];
  const journal = { schema: 1, kind: "aosp-ota-update-journal", binding: { serial: hardware, channel: "f4b031fdf20f441ee6e953534bb4ea122da3911f69504088cf85fa422f9b1dc1", installedRecord: source.recordSha256,
    candidateRecord: incremental.recordSha256, ota: incremental.otaSha256 }, state: { phase: "Verified", start: { originalSlot: "SlotA", installedBuild: source.fingerprint, candidateBuild: target.fingerprint } },
    events: eventsOnSpare };
  const privateJournal = join(directory,"sdk-device-journal.json"), saltFile = join(directory,"private-salt"), projected = join(directory,"review-journal.json");
  writeFileSync(saltFile, Buffer.alloc(32,0x19), {mode:0o600});
  writeFileSync(privateJournal,JSON.stringify({...journal,binding:{...journal.binding,serial:"fixture-handset-serial"},
    events:[...eventsOnSpare,event(6100,"Verified",post.boot,"private operator diagnostics")]}));
  expect(await run("review-ota-journal","--journal",privateJournal,"--device-salt",saltFile,"--output",projected)).toMatchObject({ok:true});
  const projection = readFileSync(projected,"utf8");
  expect(projection).not.toContain("fixture-handset-serial");
  expect(projection).not.toContain("private operator diagnostics");
  const projectedIdentity = Schema.decodeUnknownSync(Schema.Struct({rawSha256:Schema.String,journal:Schema.Struct({binding:Schema.Struct({serial:Schema.String})})}))(JSON.parse(projection));
  expect(projectedIdentity.rawSha256).toBe(digestOf(readFileSync(privateJournal)));
  expect(projectedIdentity.journal.binding.serial).toMatch(/^[0-9a-f]{64}$/);
  const journalFile = (name: string, j: typeof journal) => evidenceFile(name, { schema: "alpha-private-ota-journal-review/v1", deviceSha256: hardware, rawSha256: digest(name + "-raw"), journal: j });
  const installed = journalFile("real-signed-journal", journal);
  const back = observe(9000,source.fingerprint,"SlotA");
  const recovered = journalFile("rollback-journal", { ...journal, state: { ...journal.state, phase: "RolledBack" }, events: [...eventsOnSpare.filter(e => e.phase !== "Verified"),
    event(7500, "FallingBack",{currentSlot:"SlotB",updatedUnconfirmed:true,originalBootable:true,snapshot:"Snapshotted"}),event(8000, "RolledBack", back.boot)] });
  const dig = (drill: string, data: object) => evidenceFile("physical-" + drill, { schema: 1, result: "passed", drill, ...data });
  const physical = { "signed-update": dig("signed-update",{ journal: installed, device: { before: pre, after: post } }),
    "interrupted-update": dig("interrupted-update",{ journal: installed, returned: observe(4000,source.fingerprint,"SlotA") }),
    "compatible-rollback": dig("compatible-rollback",{ recovery:{mechanism:"unconfirmed-slot",journal:recovered,returned:back} }),
    "stock-recovery": dig("stock-recovery",{ device:"stallion", sourceRelease:"alpha-v1508", deviceSha256: hardware, reviewedStockReceiptSha256:digest("stock raw"),
      factory:{sha256:Os.stockFactoryImage,buildId:"CP3A.261005.005"}, returnedToStock:{observedAt:new Date(1000).toISOString(), bootComplete:true,
        verifiedBootDigest:digest("stock vbmeta"), fingerprint:"google/stallion/stallion:17/CP3A.261005.005/123:user/release-keys",
        sdkObserved:boot("google/stallion/stallion:17/CP3A.261005.005/123:user/release-keys","SlotA"),sdkProblems:[]},
      sourceEvidence:{"stock-flash-test":digest("flash"),"stock-verify-test":digest("verify")} }) };
  const publishedBytes = readFileSync(new URL("fixtures/pixel-release/v1532-publication.json",import.meta.url));
  const historicalManifest = {file:"aosp/release-evidence/historical-full.json",sha256:digestOf(publishedBytes)};
  writeFileSync(join(directory,historicalManifest.file),publishedBytes);
  const publication = {run:"48788653797",attempt:"1",commit:"ec4b6ef2ebd4099dd1add969220b5e7264d752f3"};
  const historicalEvents = events.map(e => e.type === "check" ? { ...e, base: { ...e.base, build: e.base.build ? Number(older.data.build.dateUtc) : 0 },
    goal: { ...e.goal, build: Number(e.goal.build === 1 ? older.data.build.dateUtc : newerPublic.data.build.dateUtc) } } : e);
  const config = { ...privateApproval, publication, knownGood: older.ref, publishedRelease: newerPublic.ref, manifest: historicalManifest,
    ledger: evidenceFile("historical-private-ledger", { taken: historicalEvents.filter(e => e.type !== "pass" && e.type !== "enable") }),
    historicalApply: evidenceFile("historical-application", packet), evidence: physical };
  write(directory, "aosp/pixel10a-ota-channel.json", { product, device, otaCertificateSha256: certificate, avbPublicKeySha256: avb, downgradeAllowed: false,
    recovery: { knownGoodRelease: { buildFingerprint: source.fingerprint, otaSha256: source.otaSha256, recordFile: older.ref.file } },
    drills: { signedUpdate:"passed", interruptedUpdate:"passed", compatibleRollback:"passed", stockRecovery:"passed" } });
  const privateGate = () => reviewedPixelQualification(directory);
  write(directory, "aosp/pixel10a-qualification.json", config);
  expect(privateGate().historical?.objects).toHaveLength(4);
  const crossedSigner = evidenceFile("crossed-historical-target", { ...signed, privateBridges: signed.privateBridges.map(item => ({
    ...item, targetFiles: { ...item.targetFiles, generation: (BigInt(item.targetFiles.generation) + 1n).toString() },
  })) });
  const crossedPacket = evidenceFile("crossed-historical-packet", { ...packet, signer: { ...packet.signer,
    receipt: { review: crossedSigner, stored: sourceObject("receipt.json", crossedSigner.sha256) } } });
  write(directory, "aosp/pixel10a-qualification.json", { ...config, historicalApply: crossedPacket });
  expect(privateGate).toThrow(/exact private incremental/);
  write(directory, "aosp/pixel10a-qualification.json", config);
  const floors = Object.fromEntries(["0","1","2","3","4"].map(k => [k,1791158400]));
  const factoryRecovery = {mechanism:"signed-known-good-factory",before:post,restored:{at:"12000",deviceSha256:hardware,boot:pre.boot,priorMarkerAbsent:true},
    flash:{at:"8000",finishedAt:"10000",ledgerSha256:digest("wipe"),verificationLedgerSha256:digest("known good boot"),stage:"known-good",
      step:"wipe-and-install-bound-factory",factorySha256:"36a4da01c50d139dd178467906f285beebcbdbdf2a9ac0bf1251f6e25493183c",factoryBytes:1897703026,
      sourceRecordSha256:target.recordSha256,targetRecordSha256:source.recordSha256,otaCertificateSha256:certificate,avbPublicKeySha256:avb,
      sourceVbmetaSha256:"ca8c4ba2006ddce93ee6e5b466245bdb137d6ac0e41848b7a22a9d10640d1419",
      restoredVbmetaSha256:"384a0c8dfae4be390bbe8902802ef75f0b7ef3a60e641efdf453b67d8cdf0517",snapshot:"none",
      signedSource:floors,signedTarget:floors,hardwareGetvar:{0:null,1:null,2:null,3:null,4:null}}};
  const restore = (recovery: typeof factoryRecovery) => {
    write(directory,"aosp/pixel10a-qualification.json",{...config,evidence:{...physical,"compatible-rollback":evidenceFile("factory-recovery",
      {schema:1,drill:"compatible-rollback",result:"passed",recovery})}});
    return privateGate();
  };
  expect(restore(factoryRecovery).historical?.objects.map(o => o.object)).toContain("pixel-builds/48471311755/1/sign/fastboot-image.zip");
  expect(() => restore({...factoryRecovery,before:{...post,boot:pre.boot}})).toThrow("requires the verified public target boot");
  expect(() => restore({...factoryRecovery,flash:{...factoryRecovery.flash,signedTarget:{...floors,0:1791158399}}})).toThrow("lower an installed rollback floor");
  const checkBridgeProof = (
    label: string,
    nextPartitions: readonly (Omit<(typeof partitions)[number], "extents"> & { readonly extents: Record<string, { start: number; blocks: number }> })[],
  ) => {
    const nextProof = evidenceFile(label + "-proof", { ...verified, partitions: nextPartitions });
    const nextSigner = evidenceFile(label + "-signer", { ...signed, privateBridges: signed.privateBridges.map(entry =>
      ({ ...entry, verification: { ...entry.verification, sha256: nextProof.sha256 } })) });
    const nextPacket = evidenceFile(label + "-packet", { ...packet, verification: nextProof, signer: { ...packet.signer, receipt: {
      review: nextSigner, stored: { ...packet.signer.receipt.stored, sha256: nextSigner.sha256 } } } });
    write(directory, "aosp/pixel10a-qualification.json", { ...config, historicalApply: nextPacket });
    return privateGate();
  };
  expect(() => checkBridgeProof("partial-bridge", partitions.slice(1))).toThrow("partition identities differ");
  const withExtents = (extents: Record<string, { start: number; blocks: number }>) => partitions.map(p => ({ ...p, extents }));
  const vabcExtents = { hash_tree_data_extent: { start: 0, blocks: 1 }, hash_tree_extent: { start: 1, blocks: 1 } };
  expect(() => checkBridgeProof("vabc-bridge", withExtents(vabcExtents))).toThrow("bounded canonical verity");
  expect(() => checkBridgeProof("half-fec-data", withExtents({ ...vabcExtents, fec_data_extent: { start: 0, blocks: 2 } }))).toThrow("bounded canonical verity");
  expect(() => checkBridgeProof("half-fec-only", withExtents({ ...vabcExtents, fec_extent: { start: 2, blocks: 1 } }))).toThrow("bounded canonical verity");
  expect(() => checkBridgeProof("oob-fec", withExtents({ ...vabcExtents, fec_data_extent: { start: 0, blocks: 2 }, fec_extent: { start: 2, blocks: 1_000_000 } }))).toThrow("bounded canonical verity");
  expect(() => checkBridgeProof("missing-hash-tree", withExtents({ hash_tree_data_extent: { start: 0, blocks: 1 } }))).toThrow("bounded canonical verity");
  write(directory, "aosp/pixel10a-qualification.json", config);
  const substituted = journalFile("wrong-full-in-journal", { ...journal, binding: { ...journal.binding, ota: target.otaSha256 } });
  write(directory, "aosp/pixel10a-qualification.json", { ...config, evidence: { ...physical, "signed-update": dig("signed-update", { journal: substituted, device: {before:pre,after:post} }) } });
  expect(privateGate).toThrow("not bound to the verified archive");
  const signedEvidence = dig("signed-update", {journal:installed,device:{before:pre,after:post}});
  const { historicalApply: _application, ...noBridge } = config;
  write(directory, "aosp/pixel10a-qualification.json", { ...noBridge, evidence: { ...physical, "signed-update": signedEvidence } });
  expect(privateGate).toThrow("canonical v1532 full was never verified");
  write(directory, "aosp/pixel10a-enrollment.json", { ...approval, publication, knownGood: older.ref, manifest: historicalManifest, historicalApply: config.historicalApply,
    ledger: evidenceFile("historical-fleet-ledger", { taken: historicalEvents }), evidence: { ...Object.fromEntries(Object.keys(gates).map(gate => [gate, evidenceFile("history-gate-" + gate, {gate})])), ...physical, "signed-update": signedEvidence } });
  expect(() => reviewedPixelEnrollment(directory)).toThrow("separate full cable and unattended observations");
  const correctedSourceSha256 = "4446c2868409fa0f73834a9fe63cfd7d6a3308be61d3271de70fcdd231712625";
  const written = evidenceFile("scheduled-enrollment",{outcome:"EnrollmentWritten",product,device,productMakefileBefore:approval.productMakefileSha256,manifestUrl,otaCertificateSha256:certificate});
  const sdkChannel = evidenceFile("cable-channel",{product,device,otaCertificateSha256:certificate,avbPublicKeySha256:avb,downgradeAllowed:false});
  const complete = (runId: string, timestamp: string) => {
    const root = `pixel-builds/${runId}/1/`;
    const fp = fingerprint(Number(timestamp));
    const pkg = transport("full-" + runId, { ...newerPublic.data, build: { ...newerPublic.data.build, dateUtc:timestamp, fingerprint:fp },
      payload:{ sha256:digest("payload" + runId),metadata:{"ota-type":"AB","post-build":fp,"post-timestamp":timestamp} },
      artifacts:{ signedTargetFiles:{sizeBytes:1024,sha256:digest("targets"+runId)},
        ota:{type:"full",incrementalFrom:null,sizeBytes:100,sha256:digest("full"+runId)} } });
    const receipt = { ...signed, schema:"alpha-pixel-signing/v1", run:runId, buildAttempt:"1", builderImageId:"34", privateBridgeSelection:undefined, privateBridges:[], enrollment:{qualificationSha256:digest("qualification"+runId),receipt:immutable(root+"build/enrollment.json",written.sha256)}, record:immutable(root+"sign/release-record.json",pkg.ref.sha256),
      ota:immutable(`signed/os-ota/${pkg.data.artifacts.signedTargetFiles.sha256}/${digest(runId+":1").slice(0,32)}/ota.zip`,pkg.data.artifacts.ota.sha256),
      targetFiles:immutable(root+"sign/signed-target-files.zip",pkg.data.artifacts.signedTargetFiles.sha256),
      image:immutable(root+"sign/fastboot-image.zip",digest("factory"+runId)), launcherSha256:digest(fp) };
    const ref = evidenceFile("signer-"+runId,receipt);
    return { root, pkg, receipt, link:{record:pkg.ref, signer:{...owner,run:runId,receipt:{review:ref,stored:immutable(root+"sign/receipt.json",ref.sha256)}}} };
  };
  const corrected = complete("200","1800000000"), successor = complete("201","1800000100");
  const ci = identity(corrected.pkg), next = identity(successor.pkg);
  const origin = (at: number) => ({ ...observe(at,ci.fingerprint,"SlotA"), bootIdSha256: digest("source " + at) });
  const destination = (at: number) => ({ ...observe(at,next.fingerprint,"SlotB"), bootIdSha256: digest("target " + at) });
  const fullBoot = { before:origin(10000),after:destination(16000) };
  const native = { ...journal, state:{phase:"Verified",start:{installedBuild:ci.fingerprint,candidateBuild:next.fingerprint,originalSlot:"SlotA"}},
    binding:{ ...journal.binding, channel:sdkChannel.sha256, installedRecord:ci.recordSha256,candidateRecord:next.recordSha256,ota:next.otaSha256 },
    events:[event(11000,"AwaitingSideload",fullBoot.before.boot),event(12000,"Sideloading",{tag:"InSideload"}),event(13000,"Transferred"),event(15000,"Verified",fullBoot.after.boot)] };
  const f = corrected.receipt;
  const capture = <T extends {sha256:string;bytes:number}>(a:T) => ({ ...a, observedSha256:a.sha256,observedBytes:a.bytes });
  const compiler = { schema:"alpha-pixel-build/v1",commit:f.commit,sdkCommit:f.sdkCommit,run:f.run,attempt:"1",buildAttempt:"1",
    targetFiles:immutable(corrected.root+"build/target-files.zip",digest("unsigned")),
    recoveryEvidence:{symbols:immutable(corrected.root+"build/recovery/update_engine_sideload.symbols",digest("symbols")),
      postinstallSource:immutable(corrected.root+"build/recovery/postinstall_runner_action.cc",correctedSourceSha256)} };
  const builder = evidenceFile("corrected-build",compiler);
  const recovery = evidenceFile("corrected-recovery",{ qualified:true,oldEngine:false,qualificationBasis:"protected-compiler",fingerprint:ci.fingerprint,
    run:f.run,signReceiptSha256:corrected.link.signer.receipt.review.sha256,buildReceiptSha256:builder.sha256,vendorBootSha256:digest("vendor boot"),otaVendorBootSha256:digest("vendor boot"),
    patchManifestSha256:"70e9c48da2223116ea256e5fc5ec5a05e26791c9675317b107aeadf5e8f655a7",patchSha256:"4d66038bd4ffcbbea2facd7e8db632fc8970cd6582ab62cf4bba42c0f8accc17",
    compiledSourceSha256:correctedSourceSha256,sdkCommit:f.sdkCommit,alphaCommit:f.commit,engine:{elfSha256:digest("corrected"),textSha256:digest("code"),
      gnuBuildId:"d".repeat(32),sideloadMain:true,mappingDiagnostic:true},symbolsSha256:compiler.recoveryEvidence.symbols.sha256,
    codeReferences:[{symbol:"PostinstallRunnerAction::PerformAction",pc:"0x1104",instruction:"ADRP+ADD"}],
    compilerObjects:{symbols:capture(compiler.recoveryEvidence.symbols),postinstallSource:capture(compiler.recoveryEvidence.postinstallSource)},
    archives:{ factory:capture(f.image),ota:capture(f.ota),signedTargetFiles:capture(f.targetFiles),compilerTargetFiles:capture(compiler.targetFiles)} });
  const sourceInput = inputOn(ci.fingerprint, fullBoot.before.bootIdSha256);
  const input = inputOn(next.fingerprint, fullBoot.after.bootIdSha256);
  const cable = evidenceFile("cable-full",{ mechanism:"recovery-sideload-full",from:corrected.link,to:successor.link,device:fullBoot,sourceInput,input,
    journal:journalFile("corrected-sideload",native),channel:sdkChannel,recoveryAttestationSha256:recovery.sha256 });
  const scheduledBoot = { before:origin(20000),after:destination(30000) };
  const scheduled = { mechanism:"android-scheduled-update-engine-full",from:corrected.link,to:successor.link,device:scheduledBoot,
    sourceInput:inputOn(ci.fingerprint, scheduledBoot.before.bootIdSha256),input:inputOn(next.fingerprint, scheduledBoot.after.bootIdSha256),
    enrollment:written,systemJob:{component:"ai.eliza.systemupdater/.SystemUpdateJob",jobId:20851,schedulerStartedAt:"22000",engineCompletedAt:"28000",
      archiveSha256:next.otaSha256,manifestUrl,schedulerHistorySha256:digest("scheduler"),originTransferLogSha256:digest("transfer"),engineStatusEvidenceSha256:digest("engine"),
      enteredRecovery:false,manuallyRequested:false,engineStatus:"UPDATED_NEED_REBOOT"} };
  const admit = (auto: typeof scheduled) => {
    const unattended = evidenceFile("daemon-full",auto);
    const historicalApply = evidenceFile("fleet-packet",{...packet,fullDrills:{correctedRecovery:recovery,cable,unattended,
      compilerReceipt:{review:builder,stored:immutable(corrected.root+"build/receipt.json",builder.sha256)}}});
    write(directory, "aosp/pixel10a-enrollment.json", { ...approval, publication, knownGood:older.ref,manifest:historicalManifest,historicalApply,
      ledger:evidenceFile("historical-fleet-ledger",{taken:historicalEvents}),evidence:{...Object.fromEntries(Object.keys(gates).map(gate =>
        [gate,evidenceFile("gate-leg-"+gate,{gate})])),...physical,"signed-update":signedEvidence}});
    return reviewedPixelEnrollment(directory);
  };
  expect(admit(scheduled).historical?.signers.map(s => s.run)).toEqual(["100","200","201"]);
  expect(() => admit({ ...scheduled, input: { ...scheduled.input, launcher: sourceInput.launcher } })).toThrow("scheduled keyboard");
  expect(() => admit({ ...scheduled, sourceInput: { ...scheduled.sourceInput,
    launcher: { ...sourceInput.launcher, activeSha256: input.launcher.activeSha256 } } })).toThrow("scheduled keyboard");
  expect(() => admit({ ...scheduled, input: { ...scheduled.input,
    launcher: { ...input.launcher, productSha256: sourceInput.launcher.productSha256 } } })).toThrow("scheduled keyboard");
  expect(() => admit({ ...scheduled, input: { ...scheduled.input, fingerprint: ci.fingerprint } })).toThrow("scheduled keyboard");
  expect(() => admit({ ...scheduled, input })).toThrow("scheduled keyboard");
  expect(() => admit({ ...scheduled, sourceInput })).toThrow("scheduled keyboard");
  expect(() => admit({ ...scheduled, input, device: { ...scheduledBoot, after: { ...scheduledBoot.after, bootIdSha256: input.bootIdSha256 } } })).toThrow("scheduled keyboard");
  expect(() => admit({ ...scheduled, input: { ...scheduled.input, navigation: "0" } })).toThrow();
  expect(() => admit({ ...scheduled, sourceInput: { ...scheduled.sourceInput, promptSubmitted: false } })).toThrow();
  expect(() => admit({...scheduled,systemJob:{...scheduled.systemJob,manuallyRequested:true}})).toThrow();
  expect(() => admit({...scheduled,enrollment:{...written,sha256:digest("unrelated enablement")}})).toThrow("protected enrollment receipt");
  expect(() => admit({...scheduled,systemJob:{...scheduled.systemJob,archiveSha256:incremental.otaSha256}})).toThrow("separate complete full update");
});

describe("Sign a preserving OS update (spec/release/os.md, \"Story: Sign a preserving OS update\")", () => {
  const pin = JSON.parse(readFileSync(place("aosp/signing/ota-tools.json"), "utf8")) as ToolsPin & { reviewedTargets: { targetFilesSha256: string; sourceCommit: string; sdkCommit: string; targetFingerprint: string; buildTimestamp: number }[] };
  const target = pin.reviewedTargets[0];
  const stored = (prefix: string, sha256: string) => ({ bucket: "alpha-aosp-lab-20261024-private-apks", object: `unsigned/${prefix}/${sha256}.zip`, generation: "1794604543000000", bytes: 4096, sha256 });
  const plan = {
    schema: "alpha-preserving-os-ota-signing/v1", purpose: "pilot-no-platform-key-rotation", sourceCommit: target.sourceCommit, sdkCommit: target.sdkCommit,
    targetFiles: stored("os", target.targetFilesSha256), otaTools: stored("os-tools", pin.sha256), outputObject: `signed/os-ota/${target.targetFilesSha256}/${"0".repeat(32)}/ota.zip`,
    product: "alpha_stallion_phone", device: "stallion", targetFingerprint: target.targetFingerprint, buildTimestamp: target.buildTimestamp,
  };
  const text = (value: unknown) => new TextEncoder().encode(JSON.stringify(value));
  const zipped = (directory: string, name: string, entries: Record<string, string | Buffer>) => {
    const root = join(directory, `${name}-entries`);
    for (const [entry, content] of Object.entries(entries)) {
      mkdirSync(join(root, entry, ".."), { recursive: true });
      writeFileSync(join(root, entry), content);
    }
    execFileSync("zip", ["-qrX", join(directory, `${name}.zip`), "."], { cwd: root });
    return join(directory, `${name}.zip`);
  };

  it("requests device FEC once for a retained Pixel pair and refuses other invocations", () => {
    // spec/release/os.md, "The build keeps its own APK signers and verified-boot keys, replaces no data or trust-state partition, and brings no signing hook of its own"
    const work = join(realpathSync(scratch()), "space $(exit 1)");
    const root = join(work, "tools");
    const binary = join(root, "bin/ota_from_target_files");
    const record = join(work, "calls");
    mkdirSync(work, { mode: 0o700 });
    mkdirSync(root, { mode: 0o700 });
    mkdirSync(dirname(binary), { mode: 0o755 });
    const recorder = '#!/bin/sh\nset -eu\ntest -z "${INHERITED_HINT-}"\nprintf "%s\\n" "$@" >>../calls\nexit 17\n';
    writeFileSync(binary, recorder, { mode: 0o755 });
    const enrolled = JSON.parse(readFileSync(place("../../infra/pixel-release/image/inputs.json"), "utf8")) as { tools: string };
    const from = digest("retained");
    const to = digest("target");
    const source = join(work, `previous-${from}.zip`);
    const destination = zipped(work, `previous-${to}`, { "SYSTEM/build.prop": "ro.build.version.sdk=37\nro.build.version.release=17\n" });
    const older = zipped(work, "older", { "SYSTEM/build.prop": "ro.build.version.sdk=36\nro.build.version.release=16\n" });
    const install = () => prepareRetainedPackager(root, enrolled.tools, [destination]);
    expect(() => prepareRetainedPackager(root, digest("other"), [destination])).toThrow("protected signer image");
    expect(() => prepareRetainedPackager(root, enrolled.tools, [destination, older])).toThrow("Android 17");
    rmSync(binary);
    symlinkSync(destination, binary);
    expect(install).toThrow("executable");
    rmSync(binary);
    writeFileSync(binary, recorder, { mode: 0o600 });
    expect(install).toThrow("executable");
    rmSync(binary);
    writeFileSync(binary, recorder, { mode: 0o755 });
    const tool = join(install(), "ota_from_target_files");
    expect(install).toThrow("EEXIST");
    expect(statSync(tool).mode & 0o777).toBe(0o500);
    const cwd = mkdtempSync(join(work, ".retained-ota-"));
    const output = join(cwd, "package", `incremental-${from}-${to}.zip`);
    const key = "/dev/shm/alpha-os-ota-0123456789abcdef/releasekey";
    const args = ["-p", root, "-k", key, "-i", source, destination, output];
    const invoke = (argv: string[]) => spawnSync(tool, argv, { cwd, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"],
      env: { INHERITED_HINT: "must not reach the signer" } });
    for (const other of [args.slice(0, 4).concat([destination, output]), [...args, "--enable_fec_computation"],
      args.with(1, work), args.with(3, key + ".pk8"), args.with(4, "--downgrade"), args.with(5, destination),
      args.with(6, join(work, "other.zip")), args.with(7, output + ".tmp")]) {
      const refused = invoke(other);
      expect(refused.status, refused.stderr).toBe(64);
    }
    expect(existsSync(record)).toBe(false);
    const result = invoke(args);
    expect(result.status, result.stderr).toBe(17);
    expect(readFileSync(record, "utf8").trimEnd().split("\n")).toEqual(["-p", root, "-k", key, "--enable_fec_computation", "-i", source, destination, output]);
    expect(readFileSync(binary, "utf8")).toBe(recorder);
  }, 30_000);

  it("refuses Pixel archives that select an executable tool, bring a hook or target user data before signing", async () => {
    // spec/release/os.md, "The build keeps its own APK signers and verified-boot keys, replaces no data or trust-state partition, and brings no signing hook of its own"
    const directory = scratch();
    const misc = "ab_update=true\navb_avbtool=avbtool\ntool_extensions=vendor/google_devices/stallion/../common\n";
    const admitted = {
      "META/misc_info.txt": misc, "META/ab_partitions.txt": "system\nvendor\n", "META/liblz4.so": "incremental library",
      "SYSTEM/build.prop": "ro.system.build.type=user\n", "SYSTEM/bin/[": "tool", "SYSTEM/framework/arm64/boot@app.oat": "code",
    };
    const firmware = "alpha-stallion-stock-firmware.avbmeta";
    const firmwareEntry = `RADIO/${firmware}`;
    const stock = readFileSync(place(`aosp/signing/stallion/${firmware}`));
    const include = `--include_descriptors_from_image vendor/alphaphone/brand/image-features/verified-boot/${firmware}`;
    const board = { ...admitted, [firmwareEntry]: stock, "META/misc_info.txt": `${misc}avb_vbmeta_args=--rollback_index 1791158400 ${include}\n` };
    const enrolled = zipped(directory, "stock-firmware", {
      ...board, "META/apkcerts.txt": "", "PRODUCT/etc/build.prop": `ro.build.fingerprint=${target.targetFingerprint}\nro.build.date.utc=${target.buildTimestamp}\n`,
    });
    const request = { targetFiles: enrolled, targetFilesSha256: digestOf(readFileSync(enrolled)), out: join(directory, "signed") };
    const admittedRequest = pixelSigningRequest(write(directory, "request.json", request));
    expect(admittedRequest).toEqual({ ...request, apksigner: "/usr/local/bin/apksigner" });
    const { source: old, target: current } = bridgePolicy.retainedPair;
    for (const override of [
      { bridgeSourceDigests: [old, current] }, { packReviewedHistoricalPair: true },
      { bridgeSourceDigests: ["f".repeat(64)] }, { bridgeSourceDigests: [old, old] },
      { additionalIncrementalSources: [{ file: "elsewhere", sha256: old }] },
      { retainedIncremental: { source: old, signedTarget: current } }, { packReviewedHistoricalPair: "other" },
    ]) expect(() => pixelSigningRequest(write(directory, "unreviewed-bridge.json", { ...request, ...override }))).toThrow();

    expect(() => pixelSigningRequest(write(directory, "override.json", { ...request, apksigner: join(directory, "apksigner") }))).toThrow(/executable or policy overrides/);
    expect(() => pixelSigningRequest(write(directory, "source-override.json", { ...request, apkSourceCertificateSha256: {} }))).toThrow(/executable or policy overrides/);
    await Effect.runPromise(admitPixelTargetFiles(admittedRequest.targetFiles));
    expect((await osBuildOf(enrolled, plan, pin, target)).build).toMatchObject({ abUpdate: true, hooks: false });
    for (const [name, entries] of [
      ["missing-firmware", { ...admitted, "META/misc_info.txt": board["META/misc_info.txt"] }],
      ["unreferenced-firmware", { ...admitted, [firmwareEntry]: stock }],
      ["other-firmware", { ...board, [firmwareEntry]: Buffer.from(stock).fill(0, 0, 1) }],
      ["shadowed-firmware", { ...board, [`IMAGES/${firmware}`]: stock }],
      ["prebuilt-firmware", { ...board, [`PREBUILT_IMAGES/${firmware}`]: stock }],
      ["flash-firmware", { ...board, "META/fastboot-info.txt": `flash firmware ${firmware}\n` }],
      ["child-firmware", { ...board, "META/misc_info.txt": `${misc}avb_vbmeta_vendor_args=${include}\n` }],
      ["firmware-twice", { ...board, "META/misc_info.txt": `${misc}avb_vbmeta_args=${include} ${include}\n` }],
    ] as const) {
      const result = await Effect.runPromiseExit(admitPixelTargetFiles(zipped(directory, name, entries)));
      expect(Exit.isFailure(result) && Cause.squash(result.cause), name).toBeInstanceOf(ReleaseRefused);
    }
    const portable = zipped(directory, "pixel-user", admitted);
    const contents = join(directory, "pixel-user-entries");
    symlinkSync("[", join(contents, "SYSTEM/bin/sh"));
    execFileSync("zip", ["-qy", portable, "SYSTEM/bin/sh"], { cwd: contents });
    await Effect.runPromise(admitPixelTargetFiles(portable));
    symlinkSync("misc_info.txt", join(contents, "META/linked.txt"));
    execFileSync("zip", ["-qy", portable, "META/linked.txt"], { cwd: contents });
    const linked = await Effect.runPromiseExit(admitPixelTargetFiles(portable));
    expect(Exit.isFailure(linked) && Cause.squash(linked.cause)).toBeInstanceOf(ReleaseRefused);
    for (const [name, updates] of [
      ["tool", { "META/misc_info.txt": misc.replace("avb_avbtool=avbtool", "avb_avbtool=/unreviewed/avbtool") }],
      ["ext-image-tool", { "META/misc_info.txt": `${misc}ext_mkuserimg=unsupported-image-tool\n` }],
      ["unknown-footer-option", { "META/misc_info.txt": `${misc}avb_system_add_hashtree_footer_args=--unsupported 1\n` }],
      ["helper", { "META/misc_info.txt": `${misc}avb_boot_add_hash_footer_args=--signing_"helper" helper\n` }],
      ["extension", { "META/misc_info.txt": misc.replace("vendor/google_devices/stallion/../common", "other") }],
      ["hook", { "META/releasetools.pyc": "unreviewed" }],
      ["ambiguous-name", { "SYSTEM/bin/a\tb": "ambiguous" }],
      ["library", { "META/custom/liblz4.so": "unreviewed" }],
      ["incremental-library", { "META/misc_info.txt": `${misc}enable_lz4diff=true\n` }],
      ["data", { "META/ab_partitions.txt": "system\nuserdata\n" }],
      ["debug", { "SYSTEM/build.prop": "ro.build.type=userdebug\n" }],
    ] as const) {
      const exit = await Effect.runPromiseExit(admitPixelTargetFiles(zipped(directory, name, { ...admitted, ...updates })));
      expect(Exit.isFailure(exit) && Cause.squash(exit.cause)).toBeInstanceOf(ReleaseRefused);
    }
  });

  it("admits only the reviewed text of a plan that names one reviewed build, a reviewed producer and the pinned tools", async () => {
    const bytes = text(plan);
    const reviewed = createHash("sha256").update(bytes).digest("hex");
    // spec/release/os.md, "A preserving update is signed only from a plan that names exactly one reviewed build, by a reviewed producer, with the pinned tools, for Alpha's product and device"
    expect(osPlanOf(bytes, reviewed, pin).facts).toEqual({ reviewed: 1, producer: true, tools: true, product: true, output: true, inputs: false });
    expect(() => osPlanOf(bytes, digest("another plan"), pin)).toThrow("not the text that was reviewed");
    const twice = { ...pin, reviewedTargets: [target, target] };
    expect(osPlanOf(bytes, reviewed, twice).facts.reviewed).toBe(2);
    const other = text({ ...plan, sourceCommit: "f".repeat(40), outputObject: "signed/os-ota/elsewhere/ota.zip" });
    expect(osPlanOf(other, createHash("sha256").update(other).digest("hex"), pin).facts).toMatchObject({ reviewed: 0, producer: false, output: false });
    const directory = scratch();
    const file = join(directory, "plan.json");
    writeFileSync(file, bytes);
    expect(await released("os-plan", "--plan", file, "--plan-sha256", reviewed)).toMatchObject({ ok: true, value: { admitted: true, outputObject: plan.outputObject } });
    const osSign = await released("os-sign", "--plan", file, "--plan-sha256", reviewed, "--target-files", file, "--ota-tools", file, "--work", join(directory, "work"));
    expect(osSign).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    expect(osSign.ok ? "" : osSign.said).toContain("\"inputs\":false");
  });

  it("signs from a build that keeps its keys and its phone's data, and from no build that replaces data or brings a hook", async () => {
    const directory = scratch();
    const signers = 'name="Settings.apk" certificate="build/make/target/product/security/platform.x509.pem" private_key="build/make/target/product/security/platform.pk8"';
    const keptSigners = createHash("sha256").update('{"Settings.apk":{"certificate":"build/make/target/product/security/platform.x509.pem","private_key":"build/make/target/product/security/platform.pk8"}}').digest("hex");
    const keptBoot = createHash("sha256").update('{"avb_vbmeta_algorithm":"SHA256_RSA4096","avb_vbmeta_key_path":"external/avb/test/data/testkey_rsa4096.pem"}').digest("hex");
    const ours = { ...pin, apkSignerMappingsSha256: keptSigners, avbKeyConfigurationSha256: keptBoot, reviewedTargets: [{ ...target }] };
    const build = (more: Record<string, string> = {}, partitions = "system\nvendor\nboot") => zipped(directory, `build-${Object.keys(more).length}-${partitions.length}`, {
      "META/misc_info.txt": "ab_update=true\navb_vbmeta_key_path=external/avb/test/data/testkey_rsa4096.pem\navb_vbmeta_algorithm=SHA256_RSA4096\nother=1\n",
      "META/ab_partitions.txt": partitions, "META/apkcerts.txt": `${signers}\n`,
      "PRODUCT/etc/build.prop": `ro.build.fingerprint=${target.targetFingerprint}\nro.build.date.utc=${target.buildTimestamp}\n`, ...more,
    });
    const read = async (zip: string) => {
      const { build, updaterOnReviewedChannel } = await osBuildOf(zip, plan, ours, ours.reviewedTargets[0]);
      return { ...build, updaterOnReviewedChannel };
    };
    // spec/release/os.md, "The build keeps its own APK signers and verified-boot keys, replaces no data or trust-state partition, and brings no signing hook of its own"
    expect(await read(build())).toEqual({ updaterOnReviewedChannel: false, signersKept: true, bootKeysKept: true, abUpdate: true, dataPartitions: false, hooks: false, identity: true });
    expect(await read(build({}, "system\nuserdata"))).toMatchObject({ dataPartitions: true });
    expect(await read(build({ "META/releasetools.py": "print()" }))).toMatchObject({ hooks: true });
    expect((await osBuildOf(build(), plan, { ...ours, avbKeyConfigurationSha256: digest("rotated") }, ours.reviewedTargets[0])).build.bootKeysKept).toBe(false);
    const unreviewed = build({ "META/misc_info.txt": "ab_update=true\navb_vbmeta_args=--include_descriptors_from_image other.avbmeta\n" });
    await expect(read(unreviewed)).rejects.toThrow("enrolled RADIO file");
  });

  it("keeps no update its metadata says wipes or downgrades, nor one that no certificate signs whole", () => {
    const directory = scratch();
    const update = (extra: string) => zipped(directory, `ota-${extra.length}`, {
      "META-INF/com/android/metadata": `ota-type=AB\npre-device=stallion\npost-build=${target.targetFingerprint}\npost-timestamp=${target.buildTimestamp}\n${extra}`,
      "payload.bin": "payload",
    });
    // spec/release/os.md, "The signed update is kept only when one certificate, the enrolled release key's, signs it whole, for the planned build and time, with no wipe and no downgrade"
    expect(osSignedOf(update(""), plan, target.buildTimestamp, digest("enrolled"), directory)).toEqual({ enrolled: false, oneSigner: false, postBuild: true, postTime: true, wipes: false, downgrades: false });
    expect(osSignedOf(update("ota-wipe=yes\n"), plan, target.buildTimestamp, digest("enrolled"), directory)).toMatchObject({ wipes: true });
    expect(osSignedOf(update("ota-downgrade=yes\n"), plan, target.buildTimestamp + 1, digest("enrolled"), directory)).toMatchObject({ downgrades: true, postTime: false });
  });
});

// spec/release/os.md, "Story: Publish a signed OS update"
describe("Publish a signed OS update", () => {
  const osBase = osManifestUrl().slice(0, osManifestUrl().lastIndexOf("/") + 1);
  const osChannelAt = (assets: Record<string, Uint8Array> = {}, redirectsFor: (url: string) => number = () => 1) =>
    channelAt(assets, undefined, osBase, redirectsFor);

  const signWholeOtaZip = (directory: string, name: string, metadata: string, keyPath: string, certPath: string) => {
    const entriesDir = join(directory, `${name}-src`);
    mkdirSync(join(entriesDir, "META-INF/com/android"), { recursive: true });
    writeFileSync(join(entriesDir, "META-INF/com/android/metadata"), metadata);
    writeFileSync(join(entriesDir, "payload.bin"), `payload-${name}`);
    const unsignedZip = join(directory, `${name}-unsigned.zip`);
    execFileSync("zip", ["-qrX", unsignedZip, "."], { cwd: entriesDir });
    const raw = readFileSync(unsignedZip);
    const body = raw.subarray(0, raw.length - 2);
    const contentFile = join(directory, `${name}-content.bin`);
    const sigFile = join(directory, `${name}-sig.der`);
    writeFileSync(contentFile, body);
    execFileSync("openssl", ["cms", "-sign", "-binary", "-in", contentFile, "-signer", certPath, "-inkey", keyPath, "-outform", "DER", "-out", sigFile, "-noattr"], { stdio: "ignore" });
    const sig = readFileSync(sigFile);
    const commentLength = sig.length + 6;
    const header = Buffer.alloc(2);
    header.writeUInt16LE(commentLength, 0);
    const footer = Buffer.alloc(6);
    footer.writeUInt16LE(commentLength, 0);
    footer.writeUInt16LE(0xffff, 2);
    footer.writeUInt16LE(commentLength, 4);
    const signedZip = join(directory, `${name}.zip`);
    writeFileSync(signedZip, Buffer.concat([body, header, sig, footer]));
    return signedZip;
  };

  it("uploads an immutable OS archive, verifies anonymous download within three redirects, moves the manifest, and supports repair and health checks", async () => {
    const directory = scratch();
    const keyPath = join(directory, "ota-release.key");
    const certPath = join(directory, "ota-release.pem");
    execFileSync("openssl", ["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", keyPath, "-out", certPath, "-subj", "/CN=Alpha OS Test", "-days", "1"], { stdio: "ignore" });
    const certDer = execFileSync("openssl", ["x509", "-in", certPath, "-outform", "DER"]);
    const enrolledCertSha = digestOf(certDer);
    const fp1 = "Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/alpha_os_20261128_1:user/release-keys";
    const firstAsset = "alpha-os-20261128-1.zip";
    const secondAsset = "alpha-os-20261128-2.zip";
    const ota1 = signWholeOtaZip(directory, "alpha-os-20261128-1", `ota-type=AB\npre-device=stallion\npost-build=${fp1}\npost-timestamp=1796000001\n`, keyPath, certPath);
    for (const [name, fingerprint, incremental] of [
      ["lab-fingerprint", fp1.replace("alpha_os_20261128_1", "alpha.qual.123.1"), "123"],
      ["lab-incremental", fp1, "alpha.qual.123.1"],
    ] as const) {
      const archive = signWholeOtaZip(directory, name, `ota-type=AB\npre-device=stallion\npost-build=${fingerprint}\npost-build-incremental=${incremental}\npost-timestamp=1796000001\n`, keyPath, certPath);
      const result = await released("os-manifest", "--ota", archive, "--asset", firstAsset, "--out", join(directory, name + ".json"));
      expect(result).toMatchObject({ ok: false, tag: "ReleaseRefused", said: "A private Pixel qualification image cannot enter the public OS channel" });
    }
    const bytes1 = readFileSync(ota1);
    const manifest1: OsManifestWire = {
      schema: 1, product: Os.pinned.product, device: Os.pinned.device, url: osArchiveUrl(firstAsset),
      sha256: digestOf(bytes1), sizeBytes: bytes1.length,
      buildFingerprint: fp1,
      buildTimestamp: 1796000001,
    };
    const manifest1File = write(directory, "manifest1.json", manifest1);
    // spec/release/os.md, "Alpha keeps test-key pilots on os-pilot and publishes production releases on os-stable"
    expect([
      osKept(osArchiveUrl(firstAsset), firstAsset),
      osKept(osArchiveUrl(firstAsset, "eliza-research/alpha"), firstAsset),
      osKept(osArchiveUrl(firstAsset, "eliza-research/alphaphone"), firstAsset),
      osKept(osArchiveUrl(firstAsset, "someone/alpha"), firstAsset),
    ]).toEqual([true, true, true, false]);
    const enrollment = JSON.parse(readFileSync(place("aosp/pilot-system-update-enrollment.json"), "utf8")) as { manifestUrl: string };
    expect(enrollment.manifestUrl).toBe(osManifestUrl());

    const channel = osChannelAt({ "alpha-os-update.json": json({ ...manifest1, buildTimestamp: 1796000000 }) });
    const runFile = join(directory, "os-run.json");
    const run = ledger<Os.Os, Os.Event>(Os, runFile);
    const oversized = join(directory, "oversized-ota.zip");
    writeFileSync(oversized, "");
    for (const bytes of [2 ** 31, 2 ** 31 + 1]) {
      truncateSync(oversized, bytes);
      const refused = await released("os-manifest", "--ota", oversized, "--asset", firstAsset, "--out", join(directory, "oversized.json"));
      expect(refused).toMatchObject({ ok: false, said: "GitHub requires the complete preserving OTA to be smaller than 2 GiB" });
      const attempt = await Effect.runPromiseExit(publishOsRelease({
        run, port: channel.port, ota: oversized, manifestFile: manifest1File, assetName: firstAsset, manifest: manifest1,
        modelManifest: osManifestFacts(manifest1, 1, true),
      }));
      expect(Exit.isFailure(attempt)).toBe(true);
      expect(channel.uploads).toEqual([]);
    }
    rmSync(oversized);
    const published = await Effect.runPromiseExit(publishOsRelease({
      run, port: channel.port, ota: ota1, manifestFile: manifest1File, assetName: firstAsset, manifest: manifest1,
      modelManifest: osManifestFacts(manifest1, 1, true),
    }));
    expect(Exit.isSuccess(published)).toBe(true);
    if (Exit.isSuccess(published)) {
      expect(published.value.channel).toMatchObject({ stage: "OsPublished", pointerTimestamp: 1796000001, pointerRead: true, verified: true, reused: false });
    }
    expect(channel.uploads).toEqual([firstAsset, "alpha-os-update.json"]);
    // spec/release/os.md, "The OS channel is healthy only when its live manifest is valid and at least the last observed timestamp"
    const healthy = await Effect.runPromiseExit(checkOsChannelStatus({
      port: channel.port, minTimestamp: 1796000001, expectedCert: enrolledCertSha,
      expectedManifestSha256: digestOf(readFileSync(manifest1File)),
    }));
    expect(Exit.isSuccess(healthy)).toBe(true);
    if (Exit.isSuccess(healthy)) {
      expect(healthy.value).toMatchObject({ buildTimestamp: 1796000001, signer: enrolledCertSha, healthy: true });
    }
    const staleFloor = await Effect.runPromiseExit(checkOsChannelStatus({ port: channel.port, minTimestamp: 1796000002, expectedCert: enrolledCertSha }));
    expect(Exit.isFailure(staleFloor)).toBe(true);
    const wrongSigner = await Effect.runPromiseExit(checkOsChannelStatus({ port: channel.port, minTimestamp: 1796000001, expectedCert: "f".repeat(64) }));
    expect(Exit.isFailure(wrongSigner)).toBe(true);

    const changedPointer = osChannelAt({
      "alpha-os-update.json": json(manifest1),
      [firstAsset]: bytes1,
    });
    const observedUrls: string[] = [];
    const changedStatus = releasedOver({
      ...changedPointer.port,
      read: (url, bound) => {
        observedUrls.push(url);
        return changedPointer.port.read(url, bound);
      },
    });
    expect(await changedStatus("os-status", "--manifest", manifest1File)).toMatchObject({ ok: false, tag: "ReleaseRefused" });
    expect(observedUrls).toEqual([osManifestUrl()]);

    const priorManifest = json({ ...manifest1, buildTimestamp: 1796000000 });
    const freshRun = (name: string) => ledger<Os.Os, Os.Event>(Os, join(directory, `${name}.json`));
    const publish = (port: ChannelPort, candidate: ReturnType<typeof freshRun>, delays: readonly number[] = []) => Effect.runPromiseExit(publishOsRelease({
      run: candidate, port, ota: ota1, manifestFile: manifest1File, assetName: firstAsset, manifest: manifest1,
      modelManifest: osManifestFacts(manifest1, 0, true),
    }, delays));

    const empty = osChannelAt();
    const unavailable = [404, 503];
    const first = await publish({
      ...empty.port,
      read: (url, bound) => Effect.suspend(() => {
        const httpStatus = url === osManifestUrl() && empty.uploads.includes("alpha-os-update.json") ? unavailable.shift() : undefined;
        return httpStatus === undefined ? empty.port.read(url, bound)
          : Effect.fail(new ReleaseRefused({ message: "the public manifest has not propagated", httpStatus }));
      }),
      upload: (file, name, clobber) => name === "alpha-os-update.json" && clobber
        ? Effect.fail(new ReleaseRefused({ message: "the first manifest upload must be create-only" }))
        : empty.port.upload(file, name, clobber),
    }, freshRun("first-publish"), [0, 0]);
    expect(Exit.isSuccess(first)).toBe(true);
    expect(empty.uploads).toEqual([firstAsset, "alpha-os-update.json"]);
    expect(digestOf(empty.assets["alpha-os-update.json"])).toBe(digestOf(readFileSync(manifest1File)));

    const unobservable = osChannelAt({ "alpha-os-update.json": priorManifest });
    for (const code of [503, 404]) {
      const outage = {
        ...unobservable.port,
        read: () => Effect.fail(new ReleaseRefused({ message: "the live manifest is unavailable", httpStatus: code })),
      };
      expect(Exit.isFailure(await publish(outage, freshRun(`outage-${code}`)))).toBe(true);
    }
    expect(unobservable.uploads).toEqual([]);

    const malformed = osChannelAt({ "alpha-os-update.json": json({}) });
    expect(Exit.isFailure(await publish(malformed.port, freshRun("malformed")))).toBe(true);
    expect(malformed.uploads).toEqual([]);

    const changed = osChannelAt({ "alpha-os-update.json": priorManifest });
    const changeWhileVerifying = {
      ...changed.port,
      read: (url: string, bound: number) => Effect.suspend(() => {
        if (url === manifest1.url) {
          changed.assets["alpha-os-update.json"] = json({ ...manifest1, buildTimestamp: 1796000000, url: osArchiveUrl(secondAsset) });
        }
        return changed.port.read(url, bound);
      }),
    };
    expect(Exit.isFailure(await publish(changeWhileVerifying, freshRun("changed")))).toBe(true);
    expect(changed.uploads).toEqual([firstAsset]);

    const stale = osChannelAt({ "alpha-os-update.json": priorManifest });
    const staleRun = freshRun("stale");
    const staleUpload = {
      ...stale.port,
      upload: (file: string, name: string, clobber: boolean) => name === "alpha-os-update.json"
        ? Effect.void : stale.port.upload(file, name, clobber),
    };
    expect(Exit.isFailure(await publish(staleUpload, staleRun))).toBe(true);
    expect(staleRun.state.channel).toMatchObject({ stage: "OsVerified", pointerRead: false, pointerTimestamp: 1796000000 });
    stale.assets[firstAsset] = json("unexpected bytes");
    expect(Exit.isFailure(await publish(stale.port, staleRun))).toBe(true);
    expect(stale.uploads).toEqual([firstAsset]);

    const substituted = osChannelAt({ "alpha-os-update.json": priorManifest });
    const differentReadBack = {
      ...substituted.port,
      upload: (file: string, name: string, clobber: boolean) => name === "alpha-os-update.json"
        ? Effect.sync(() => { substituted.assets[name] = json(manifest1); })
        : substituted.port.upload(file, name, clobber),
    };
    const substitutedRun = freshRun("substituted");
    expect(Exit.isFailure(await publish(differentReadBack, substitutedRun))).toBe(true);
    expect(substitutedRun.state.channel).toMatchObject({ stage: "OsPublished", pointerRead: false });

    const delayed = osChannelAt({ "alpha-os-update.json": priorManifest });
    const delayedRun = freshRun("delayed-read-back");
    const unavailableAfterUpload = {
      ...delayed.port,
      read: (url: string, bound: number) => url === osManifestUrl() && delayed.uploads.includes("alpha-os-update.json")
        ? Effect.fail(new ReleaseRefused({ message: "the uploaded manifest is temporarily unavailable", httpStatus: 503 }))
        : delayed.port.read(url, bound),
    };
    expect(Exit.isFailure(await publish(unavailableAfterUpload, delayedRun))).toBe(true);
    expect(delayedRun.state.channel).toMatchObject({ stage: "OsPublished", pointerRead: false });
    expect(Exit.isSuccess(await publish(delayed.port, freshRun("delayed-read-back")))).toBe(true);
    expect(freshRun("delayed-read-back").state.channel).toMatchObject({ stage: "OsPublished", pointerRead: true });
    expect(delayed.uploads).toEqual([firstAsset, "alpha-os-update.json"]);

    const advancing = osChannelAt({ "alpha-os-update.json": priorManifest });
    const cached = osChannelAt({ "alpha-os-update.json": priorManifest });
    let servePrevious = true;
    const advanced = await publish({
      ...advancing.port,
      read: (url, bound) => Effect.suspend(() => {
        if (servePrevious && url === osManifestUrl() && advancing.uploads.includes("alpha-os-update.json")) {
          servePrevious = false;
          return cached.port.read(url, bound);
        }
        return advancing.port.read(url, bound);
      }),
    }, freshRun("cached-predecessor"), [0]);
    expect(Exit.isSuccess(advanced) && advanced.value.channel.pointerRead).toBe(true);
    expect(advancing.uploads).toEqual([firstAsset, "alpha-os-update.json"]);

    const tooManyRedirects = osChannelAt(channel.assets, () => 4);
    const redirectFail = await Effect.runPromiseExit(checkOsChannelStatus({ port: tooManyRedirects.port, minTimestamp: 1796000001, expectedCert: enrolledCertSha }));
    expect(Exit.isFailure(redirectFail)).toBe(true);

    const wipingOta = signWholeOtaZip(directory, "alpha-os-wiping", `ota-type=AB\npre-device=stallion\npost-build=${fp1}\npost-timestamp=1796000001\nota-wipe=yes\n`, keyPath, certPath);
    const wipingBytes = readFileSync(wipingOta);
    const wipingManifest: OsManifestWire = { ...manifest1, sha256: digestOf(wipingBytes), sizeBytes: wipingBytes.length };
    const wipingChannel = osChannelAt({ "alpha-os-update.json": json(wipingManifest), [firstAsset]: wipingBytes });
    expect(Exit.isFailure(await Effect.runPromiseExit(checkOsChannelStatus({ port: wipingChannel.port, minTimestamp: 1796000001, expectedCert: enrolledCertSha })))).toBe(true);

    // spec/release/os.md, "The anonymous OS download must verify exact size, digest and enrolled certificate before the manifest pointer moves, and an unverified upload can be abandoned"
    const ota2 = join(directory, secondAsset);
    writeFileSync(ota2, "signed os archive 2");
    const bytes2 = readFileSync(ota2);
    const manifest2: OsManifestWire = { ...manifest1, url: osArchiveUrl(secondAsset), sha256: digestOf(bytes2), sizeBytes: bytes2.length, buildTimestamp: 1796000002 };
    const manifest2File = write(directory, "manifest2.json", manifest2);
    channel.assets[secondAsset] = json("corrupted partial upload");
    const failedReuse = await Effect.runPromiseExit(publishOsRelease({
      run, port: channel.port, ota: ota2, manifestFile: manifest2File, assetName: secondAsset, manifest: manifest2,
      modelManifest: osManifestFacts(manifest2, 1, true),
    }));
    expect(Exit.isFailure(failedReuse)).toBe(true);
    expect(run.state.channel).toMatchObject({ stage: "OsUploaded", reused: true, verified: false, pointerTimestamp: 1796000001 });
    expect((JSON.parse(new TextDecoder().decode(channel.assets["alpha-os-update.json"])) as OsManifestWire).buildTimestamp).toBe(1796000001);
  });
});

// spec/app/image/index.md, "Story: Stage Alpha into an image"
describe("Stage Alpha Cuttlefish suite", () => {
  const elf64 = (machine: number) => {
    const buffer = Buffer.alloc(64);
    buffer.set([0x7f, 0x45, 0x4c, 0x46, 2, 1, 1], 0);
    buffer.writeUInt16LE(3, 16);
    buffer.writeUInt16LE(machine, 18);
    buffer.writeUInt32LE(1, 20);
    buffer.writeUInt16LE(64, 52);
    return buffer;
  };
  const storedApk = (directory: string, name: string, entries: Readonly<Record<string, Buffer>>) => {
    const root = join(directory, `${name}-root`);
    for (const [entry, data] of Object.entries(entries)) {
      mkdirSync(join(root, entry, ".."), { recursive: true });
      writeFileSync(join(root, entry), data);
    }
    const output = join(directory, name);
    execFileSync("zip", ["-0qrX", output, "."], { cwd: root });
    return output;
  };

  /** A signed debug launcher declaring what Alpha's provisioning, telephony handlers and launcher access need, with the Node runtime for x86_64. */
  const fixtureLauncher = (directory: string, tools: NonNullable<typeof sdkTools>) => {
    const work = join(directory, "fixture");
    mkdirSync(join(work, "lib/x86_64"), { recursive: true });
    writeFileSync(join(work, "lib/x86_64/libeliza_node.so"), elf64(0x3e));
    const component = (kind: string, name: string, attributes: string, body = "") => `    <${kind} android:name="${name}" ${attributes}>${body}</${kind}>\n`;
    const filter = (action: string, extra = "") => `<intent-filter><action android:name="${action}" />${extra}</intent-filter>`;
    const DEFAULT = '<category android:name="android.intent.category.DEFAULT" />';
    writeFileSync(join(work, "AndroidManifest.xml"), `<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="${ALPHA}" android:versionCode="1" android:versionName="1.0">
${launcherRequests.map((name) => `  <uses-permission android:name="${name}" />\n`).join("")}  <application android:label="Alpha" android:debuggable="true">
${component("activity", ".MainActivity", 'android:exported="true"', filter("android.intent.action.MAIN", `<category android:name="android.intent.category.HOME" />${DEFAULT}`))}${
  component("activity", ".AlphaAssistActivity", 'android:enabled="false" android:exported="true"', filter("android.intent.action.ASSIST", DEFAULT))}${
  component("service", "ai.eliza.plugins.passwords.ElizaPasswordAutofillService", 'android:exported="true" android:permission="android.permission.BIND_AUTOFILL_SERVICE"', filter("android.service.autofill.AutofillService"))}${
  component("service", ".AlphaNotificationListener", 'android:exported="true" android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"', filter("android.service.notification.NotificationListenerService"))}${
  component("service", ".AlphaInCallService", 'android:enabled="false" android:exported="true" android:permission="android.permission.BIND_INCALL_SERVICE"', `<meta-data android:name="android.telecom.IN_CALL_SERVICE_UI" android:value="true" />${filter("android.telecom.InCallService")}`)}${
  component("receiver", ".AlphaSmsDeliverReceiver", 'android:enabled="false" android:exported="true" android:permission="android.permission.BROADCAST_SMS"', filter("android.provider.Telephony.SMS_DELIVER"))}${
  component("receiver", ".AlphaMmsWapPushReceiver", 'android:enabled="false" android:exported="true" android:permission="android.permission.BROADCAST_WAP_PUSH"', filter("android.provider.Telephony.WAP_PUSH_DELIVER", '<data android:mimeType="application/vnd.wap.mms-message" />'))}${
  component("service", ".AlphaRespondViaMessageService", 'android:enabled="false" android:exported="true" android:permission="android.permission.SEND_RESPOND_VIA_MESSAGE"', filter("android.intent.action.RESPOND_VIA_MESSAGE", `${DEFAULT}<data android:scheme="sms" /><data android:scheme="smsto" />`))}${
  component("activity", ".AlphaSmsComposeActivity", 'android:enabled="false" android:exported="true"', filter("android.intent.action.SENDTO", `${DEFAULT}<data android:scheme="sms" /><data android:scheme="smsto" />`))}${
  component("provider", "ai.eliza.plugins.messages.MmsFileProvider", `android:authorities="${ALPHA}.mms" android:enabled="false" android:exported="false" android:grantUriPermissions="true"`)}${
  component("activity", ".AlphaDialPadActivity", 'android:enabled="false" android:exported="true"', `${filter("android.intent.action.DIAL", DEFAULT)}${filter("android.intent.action.DIAL", `${DEFAULT}<data android:scheme="tel" />`)}`)}  </application>
</manifest>
`);
    const linked = join(work, "linked.apk");
    execFileSync(tools.aapt2, ["link", "--manifest", join(work, "AndroidManifest.xml"), "-I", tools.androidJar, "--min-sdk-version", "31", "--target-sdk-version", "36", "-o", linked], { stdio: "pipe" });
    execFileSync(tools.aapt, ["add", "-0", "", linked, "lib/x86_64/libeliza_node.so"], { cwd: work, stdio: "pipe" });
    const aligned = join(work, "aligned.apk");
    execFileSync(tools.zipalign, ["-f", "-P", "16", "4", linked, aligned], { stdio: "pipe" });
    const keystore = join(work, "fixture.p12");
    execFileSync(tools.keytool, ["-genkeypair", "-keystore", keystore, "-storetype", "PKCS12", "-storepass", "fixture-only", "-keypass", "fixture-only", "-alias", "fixture", "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000", "-dname", "CN=fixture"], { stdio: "ignore" });
    const apk = join(directory, "launcher-debug.apk");
    execFileSync(tools.apksigner, ["sign", "--ks", keystore, "--ks-type", "PKCS12", "--ks-pass", "pass:fixture-only", "--ks-key-alias", "fixture", "--out", apk, aligned], { stdio: "pipe" });
    rmSync(`${apk}.idsig`, { force: true });
    return apk;
  };

  const fixtureSuiteApks = (directory: string, writeCore: (apksDir: string) => void) => {
    const apksDir = join(directory, "apks");
    mkdirSync(apksDir, { recursive: true });
    const registry = JSON.parse(readFileSync(place("android/suite/apps.json"), "utf8")) as { apps: { id: string }[] };
    for (const entry of registry.apps) {
      if (entry.id === "core") {
        writeCore(apksDir);
      } else if (entry.id === "camera") {
        storedApk(apksDir, "camera-debug.apk", {
          "lib/x86_64/libimage_processing_util_jni.so": elf64(0x3e),
        });
      } else {
        storedApk(apksDir, `${entry.id}-debug.apk`, {
          "META-INF/MANIFEST.MF": Buffer.from("Manifest-Version: 1.0\n"),
        });
      }
    }
    return { apksDir, source: frameworksSource(directory) };
  };

  const launcherSuite = (tools: NonNullable<typeof sdkTools>) => {
    const directory = scratch();
    return { directory, ...fixtureSuiteApks(directory, (dir) => fixtureLauncher(dir, tools)) };
  };

  it.skipIf(sdkTools === undefined)('stages the suite around Alpha\'s launcher, staged and checked as `pnpm aosp stage` stages it, with Launcher3 only a way back (spec/app/image/index.md, "Both staging commands stage the same launcher policy, and refuse a launcher that is not a product priv-app or misses a grant"; spec/app/image/index.md, "The image assigns Home and communication roles to the installed handlers and gives Core its service defaults")', async () => {
    const tools = sdkTools;
    if (tools === undefined) return;
    const { directory, apksDir, source } = launcherSuite(tools);
    const output = join(directory, "staged-cf");
    const result = await run("suite", "stage", "--target", "cuttlefish", "--output", output, "--apks-dir", apksDir, "--aosp-source", source,
      "--aapt", tools.aapt, "--apksigner", tools.apksigner, "--with-launcher3", "--with-control-bridge", "--with-sandboxed-play", "--with-themes");
    expect(result).toMatchObject({ ok: true, value: { launcher: { productPrivApp: true, allowList: alphaPrivileged, grants: firstBootGrants, problems: [] } } });
    // spec/app/image/index.md, "Both staging commands stage the same launcher policy, and refuse a launcher that is not a product priv-app or misses a grant": the check `pnpm cli pixel-release build` runs reads the suite's launcher as the suite stage did
    const checked = await run("launcher-check", "--staged", output, "--apk", join(apksDir, "launcher-debug.apk"), "--aosp-source", source, "--aapt", tools.aapt);
    expect(checked).toMatchObject({ ok: true, value: { problems: [] } });
    expect(checked.ok && result.ok ? checked.value.access : []).toEqual((result.value as { launcher?: { access?: unknown } } | undefined)?.launcher?.access);
    const stagedRoles = (JSON.parse(readFileSync(join(output, "suite-stage-manifest.json"), "utf8")) as { apps: { id: string; defaultRoles: string[] }[] }).apps.filter(({ defaultRoles }) => defaultRoles.length > 0);
    expect(Object.fromEntries(stagedRoles.map(({ id, defaultRoles }) => [id, defaultRoles]))).toEqual({
      core: ["ROLE_HOME", "ROLE_ASSISTANT", "ROLE_DIALER", "ROLE_SMS", "ROLE_CREDENTIAL_MANAGER"], browser: ["ROLE_BROWSER"], notes: ["ROLE_NOTES"],
    });
    const androidProducts = readFileSync(join(output, "AndroidProducts.mk"), "utf8");
    const productMk = readFileSync(join(output, "alpha_cf_x86_64_phone.mk"), "utf8");
    for (const fragment of ["alpha_cf_x86_64_phone.mk", "alpha-suite.mk"]) {
      const build = spawnSync("make", ["-f", join(output, fragment)], { cwd: directory, encoding: "utf8" });
      expect([build.status, build.stderr]).toEqual([2, expect.stringContaining("Cuttlefish needs a qualified system update feed")]);
    }
    const suiteMk = readFileSync(join(output, "alpha-suite.mk"), "utf8");
    const bp = readFileSync(join(output, "Android.bp"), "utf8");
    const configFs = readFileSync(join(output, "config.fs"), "utf8");
    const privapp = readFileSync(join(output, "permissions/privapp-permissions-alpha-suite.xml"), "utf8");
    const rolesBp = readFileSync(join(output, "roles/Android.bp"), "utf8");
    const rolesManifest = readFileSync(join(output, "roles/AndroidManifest.xml"), "utf8");
    const rolesConfig = readFileSync(join(output, "roles/res/values/config.xml"), "utf8");
    const overlayConfig = readFileSync(join(output, "overlay-config/config.xml"), "utf8");
    const partnerLayout = readFileSync(join(output, "launcher3/partner/res/xml/partner_default_layout.xml"), "utf8");
    const partnerGridConfig = readFileSync(join(output, "launcher3/partner/res/values/config.xml"), "utf8");
    const launcherOverlayConfig = readFileSync(join(output, "launcher3/overlay/res/values/config.xml"), "utf8");

    expect(androidProducts).toContain("$(LOCAL_DIR)/alpha_cf_x86_64_phone.mk");
    expect(androidProducts).toContain("alpha_cf_x86_64_phone-trunk_staging-userdebug");
    expect(androidProducts).toContain("alpha_cf_x86_64_phone-cp2a-userdebug");
    expect(productMk).toContain("$(SRC_TARGET_DIR)/product/core_64_bit_only.mk");
    expect(productMk).toContain("device/google/cuttlefish/vsoc_x86_64_only/phone/aosp_cf.mk");
    expect(productMk).toContain("PRODUCT_NAME := alpha_cf_x86_64_phone");
    expect(productMk).toContain("PRODUCT_DEVICE := vsoc_x86_64_only");
    expect(suiteMk).toContain("TARGET_FS_CONFIG_GEN += $(alpha_suite_dir)/config.fs");
    expect(suiteMk).toContain("SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(alpha_suite_dir)/branding/launcher-policy");
    expect(suiteMk).toContain("$(alpha_suite_dir)/overlay-config/config.xml:$(TARGET_COPY_OUT_PRODUCT)/overlay/config/config.xml");
    expect(suiteMk).toContain("AlphaSuitePrivappPermissions");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_suite_dir)/launcher/product.mk)");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_suite_dir)/launcher-features/product.mk)");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_suite_dir)/themes/themes.mk)");
    expect(readFileSync(join(output, "themes/themes.mk"), "utf8")).toContain("AlphaThemeInkDarkFramework");
    expect(readFileSync(join(output, "branding/overlay/frameworks/base/packages/SystemUI/res/values/alpha-secure-camera.xml"), "utf8"))
      .toContain('<string name="config_cameraGesturePackage" translatable="false">ai.alphacompute.camera</string>');
    expect(existsSync(join(output, "preferred-apps/alpha-home.xml"))).toBe(false);
    expect(existsSync(join(output, "default-permissions"))).toBe(false);
    expect(bp).not.toContain("prebuilt_priv_app_native {");
    expect(bp).toContain("prebuilt_app_native {");
    expect(readFileSync(join(output, "launcher/Android.bp"), "utf8")).toMatch(/android_app_import \{\n {4}name: "AlphaPhone",[\s\S]*privileged: true,\n {4}product_specific: true,/);
    expect((bp.match(/android_app_import \{/g) ?? []).length).toBe(18);
    expect((bp.match(/preprocessed: true,/g) ?? []).length).toBe(18);
    for (const stockModule of ["Dialer", "messaging", "Contacts", "Calendar", "DeskClock", "Camera2", "Gallery2", "Browser2"]) {
      expect(bp).toContain(`"${stockModule}",`);
    }
    expect(bp).not.toContain('"ThreadNetworkDemoApp"');
    expect(bp).toContain('relative_install_path: "AlphaCameraApp/lib/x86_64"');
    expect(configFs).toContain("[product/app/AlphaCameraApp/lib/x86_64/libimage_processing_util_jni.so]\nmode: 0644");
    expect(privapp).not.toContain(`package="${ALPHA}"`);
    expect(privapp).not.toContain("android.permission.SCHEDULE_EXACT_ALARM");
    expect(privapp).toContain('package="ai.alphacompute.phone"');
    const launcherDir = join(output, "launcher");
    expect(readFileSync(join(launcherDir, "privapp-permissions.xml"), "utf8").match(/<permission name="[^"]+"/g)).toEqual(alphaPrivileged.map((name) => `<permission name="${name}"`));
    expect(readFileSync(join(launcherDir, "default-permissions.xml"), "utf8").match(/<permission name="[^"]+"/g)).toEqual(firstBootGrants.map((name) => `<permission name="${name}"`));
    expect(readFileSync(join(launcherDir, "Launcher.apk"))).toEqual(readFileSync(join(apksDir, "launcher-debug.apk")));
    expect(readdir(join(output, "launcher-features"), { recursive: true }).map(String).filter((name) => name.endsWith(".xml")).sort()).toEqual([
      `image-capability/${ALPHA}.aosp_image.xml`,
      "launcher-access/overlay/frameworks/base/core/res/res/values/config.xml",
      `launcher-access/sysconfig/launcher-access-${ALPHA}.xml`,
      "telephony-defaults/overlay/frameworks/base/core/res/res/values/config.xml",
      "telephony-defaults/telecom-overlay/AndroidManifest.xml",
      "telephony-defaults/telecom-overlay/res/values/config.xml",
    ]);
    const policyXml = ["launcher", "launcher-features"].flatMap((dir) => readdir(join(output, dir), { recursive: true }).map(String).filter((name) => name.endsWith(".xml") && !name.endsWith("AndroidManifest.xml")).map((name) => join(output, dir, name)));
    const rootOf = (file: string) => /^(?:<\?xml[^>]*\?>\s*)?(?:<!--[\s\S]*?-->\s*)*<([\w-]+)/.exec(readFileSync(file, "utf8"))?.[1];
    const expectedRoot = (file: string) => file.includes("/default-permissions") ? "exceptions" : file.includes("/preferred-apps/") ? "preferred-activities"
      : file.includes("/sysconfig/") ? "config" : file.includes("/values/") ? "resources" : "permissions";
    expect(policyXml.map((file) => [file.slice(output.length + 1), rootOf(file)])).toEqual(policyXml.map((file) => [file.slice(output.length + 1), expectedRoot(file)]));
    if (existsSync("/usr/bin/xmllint")) execFileSync("/usr/bin/xmllint", ["--noout", ...policyXml]);
    expect(rolesBp).toContain('certificate: "platform"');
    expect(rolesBp).toContain('sdk_version: "current"');
    expect(rolesManifest).toContain('android:hasCode="false"');
    expect(rolesManifest).toContain('android:priority="1000"');
    expect(rolesConfig).not.toContain("config_defaultHomePackage");
    for (const role of ["config_defaultAssistant", "config_defaultDialer", "config_defaultSms"]) expect(rolesConfig).not.toContain(role);
    for (const rroPkg of [
      "ai.alphacompute.alpha.overlay.framework",
      "ai.alphacompute.alpha.overlay.roles",
      "ai.alphacompute.alpha.overlay.telecom",
      "ai.alphacompute.alpha.overlay.webview",
      "ai.alphacompute.alpha.overlay.launcher3",
      "ai.alphacompute.alpha.overlay.settingsprovider",
      "ai.alphacompute.alpha.overlay.settings",
      "ai.alphacompute.alpha.overlay.systemui",
    ]) {
      expect(overlayConfig).toContain(`package="${rroPkg}" mutable="false" enabled="true"`);
    }
    expect(overlayConfig).toContain('package="android.auto_generated_rro_product__" mutable="false" enabled="true"');
    expect(overlayConfig).toContain('package="ai.alphacompute.alpha.overlay.navigation" mutable="false" enabled="true"');
    expect(overlayConfig).not.toContain("ai.alphacompute.alpha.overlay.heliboard.");
    expect(overlayConfig.indexOf("android.auto_generated_rro_product__")).toBeLessThan(
      overlayConfig.indexOf("ai.alphacompute.alpha.overlay.framework"),
    );
    expect(overlayConfig.indexOf("ai.alphacompute.alpha.overlay.framework")).toBeLessThan(
      overlayConfig.indexOf("ai.alphacompute.alpha.overlay.roles"),
    );
    expect(overlayConfig).toContain('package="com.android.internal.systemui.navbar.gestural" mutable="true" enabled="true"');
    expect(overlayConfig).toContain('package="com.android.internal.systemui.navbar.threebutton" mutable="true" enabled="false"');
    expect(partnerLayout).not.toContain("xmlns:launcher");
    expect((partnerLayout.match(/container="-101"/g) ?? []).length).toBe(5);
    expect((partnerLayout.match(/<favorite\b/g) ?? []).length).toBe(20);
    expect((partnerLayout.match(/<appwidget\b/g) ?? []).length).toBe(4);
    expect(partnerLayout).toContain('className="ai.alphacompute.alphaphone.widget.AlphaDayWidgetProvider"');
    expect(partnerLayout).not.toContain("AlphaSearchWidgetProvider");
    expect(launcherOverlayConfig).toContain('<bool name="config_alpha_qsb_ask_bar">false</bool>');
    expect(existsSync(join(output, "branding/overlay/frameworks/base/core/res/res/drawable-nodpi/default_wallpaper.png"))).toBe(true);
    const brandingMk = readFileSync(join(output, "branding/branding.mk"), "utf8");
    const audioMk = readFileSync(join(output, "branding/alpha-audio.mk"), "utf8");
    expect(brandingMk).toContain("$(call inherit-product, $(alpha_branding_dir)/alpha-audio.mk)");
    expect(audioMk).toContain("$(alpha_audio_dir)/audio/Alpha_Ringtone.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/ringtones/Alpha_Ringtone.ogg");
    expect(audioMk).toContain("$(alpha_audio_dir)/audio/Alpha_Notification.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/notifications/Alpha_Notification.ogg");
    expect(audioMk).toContain("$(alpha_audio_dir)/audio/Alpha_Alarm.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/alarms/Alpha_Alarm.ogg");
    expect(audioMk).toContain("ro.config.ringtone=Alpha_Ringtone.ogg");
    expect(audioMk).toContain("ro.config.notification_sound=Alpha_Notification.ogg");
    expect(audioMk).toContain("ro.config.alarm_alert=Alpha_Alarm.ogg");
    for (const tone of ["Alpha_Ringtone.ogg", "Alpha_Notification.ogg", "Alpha_Alarm.ogg"]) {
      expect(readFileSync(join(output, "branding/audio", tone)).subarray(0, 4).toString("ascii")).toBe("OggS");
    }
    expect(partnerGridConfig).toContain('<integer name="grid_num_rows">5</integer>');
    expect(partnerGridConfig).toContain('<integer name="grid_num_columns">5</integer>');
    expect(partnerGridConfig).toContain('<dimen name="grid_icon_size_dp">48dp</dimen>');
    for (const filtered of [
      "com.android.settings/com.android.settings.Settings",
      "com.android.documentsui/com.android.documentsui.LauncherActivity",
      "com.android.inputmethod.latin/com.android.inputmethod.latin.setup.SetupActivity",
      "com.android.stk/com.android.stk.StkMain",
      "com.android.threadnetwork.demoapp/com.android.threadnetwork.demoapp.MainActivity",
    ]) {
      expect(launcherOverlayConfig).toContain(`<item>${filtered}</item>`);
    }
  });

  it.skipIf(sdkTools === undefined)('keeps Home Core as the only dialer and SMS default alongside native apps (spec/app/image/index.md, "Headless Core requires Launcher3 and delegates dialer and SMS to Phone and Messages on the native suite")', async () => {
    const tools = sdkTools;
    if (tools === undefined) return;
    const { directory, apksDir, source } = launcherSuite(tools);
    const core = join(apksDir, "launcher-debug.apk");
    const nativeDir = join(directory, "native-apks");
    mkdirSync(nativeDir);
    for (const { apkName } of NATIVE_SUITE_APKS) copyFileSync(core, join(nativeDir, apkName));
    const output = join(directory, "home-native");
    const staged = await run("suite", "stage", "--target", "cuttlefish", "--output", output,
      "--apks-dir", apksDir, "--native-apks-dir", nativeDir, "--aosp-source", source,
      "--aapt", tools.aapt, "--apksigner", tools.apksigner, "--with-native-ui");
    expect(staged).toMatchObject({ ok: true, value: {
      launcher: { headlessCore: false, problems: [] },
      apps: [{ id: "core", defaultRoles: ["ROLE_HOME", "ROLE_ASSISTANT", "ROLE_DIALER", "ROLE_SMS", "ROLE_CREDENTIAL_MANAGER"] }],
      roleOverrides: { BROWSER: "ai.alphacompute.native.browser", NOTES: "ai.alphacompute.native.notes", SYSTEM_GALLERY: "ai.alphacompute.native.photos" },
    } });
    expect(JSON.parse(readFileSync(join(output, "roles/roles-overrides.json"), "utf8"))).toEqual({
      schemaVersion: 1,
      roles: { BROWSER: "ai.alphacompute.native.browser", NOTES: "ai.alphacompute.native.notes", SYSTEM_GALLERY: "ai.alphacompute.native.photos" },
    });
    const roles = readFileSync(join(output, "roles/res/values/config.xml"), "utf8");
    expect(roles).not.toMatch(/config_default(?:Dialer|Sms)/);
    const policy = readFileSync(join(output, "launcher-features/telephony-defaults/overlay/frameworks/base/core/res/res/values/config.xml"), "utf8");
    for (const key of ["config_defaultDialer", "config_defaultSms"]) expect(policy).toContain(`<string name="${key}" translatable="false">${ALPHA}</string>`);
    expect(await run("launcher-check", "--staged", output, "--apk", core, "--aosp-source", source, "--aapt", tools.aapt))
      .toMatchObject({ ok: true, value: { problems: [] } });
  });

  const writeFakeHeadlessCoreAapt = (directory: string): string => {
    const badging = [`package: name='${ALPHA}' versionCode='1' versionName='1.0'`, ...launcherRequests.map((name) => `uses-permission: name='${name}'`)].join("\n");
    const xmltree = [
      "N: android=http://schemas.android.com/apk/res/android",
      "  E: manifest (line=1)",
      `    A: package="${ALPHA}" (Raw: "${ALPHA}")`,
      ...launcherRequests.flatMap((name) => ["    E: uses-permission (line=2)", `      A: android:name(0x01010003)="${name}" (Raw: "${name}")`]),
      "    E: queries (line=3)",
      "      E: intent (line=3)",
      "        E: category (line=3)",
      '          A: android:name(0x01010003)="android.intent.category.HOME" (Raw: "android.intent.category.HOME")',
      "    E: application (line=3)",
      "      A: android:debuggable(0x0101000f)=(type 0x12)0xffffffff",
      "      E: activity (line=4)",
      '        A: android:name(0x01010003)=".MainActivity" (Raw: ".MainActivity")',
      "        A: android:exported(0x01010010)=(type 0x12)0x0",
      "      E: service (line=5)",
      '        A: android:name(0x01010003)=".AlphaNotificationListener" (Raw: ".AlphaNotificationListener")',
      '        A: android:permission(0x01010006)="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" (Raw: "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE")',
      "        A: android:exported(0x01010010)=(type 0x12)0xffffffff",
      "        E: intent-filter (line=6)",
      "          E: action (line=7)",
      '            A: android:name(0x01010003)="android.service.notification.NotificationListenerService" (Raw: "android.service.notification.NotificationListenerService")',
      "      E: service (line=8)",
      '        A: android:name(0x01010003)=".AlphaAutofillService" (Raw: ".AlphaAutofillService")',
      '        A: android:permission(0x01010006)="android.permission.BIND_AUTOFILL_SERVICE" (Raw: "android.permission.BIND_AUTOFILL_SERVICE")',
      "        A: android:exported(0x01010010)=(type 0x12)0xffffffff",
    ].join("\n");
    const fakeAapt = join(directory, "fake-aapt");
    writeFileSync(fakeAapt, `#!${process.execPath}\nconst mode = process.argv[3];\nprocess.stdout.write(mode === "badging" ? ${JSON.stringify(`${badging}\n`)} : ${JSON.stringify(`${xmltree}\n`)});\n`, { mode: 0o755 });
    return fakeAapt;
  };

  const resident = ["libeliza_node.so"];
  const voice = ["libparadeevoicejni.so", "libelizainference.so", "libc++_shared.so"];
  const requiredRuntime = [...resident, ...voice];
  const headlessLibraries = (abi = "x86_64", names = [...requiredRuntime, "libimage_processing_util_jni.so", "libsignal_jni.so", "libsurface_util_jni.so"]) =>
    Object.fromEntries(names.map((name) => [`lib/${abi}/${name}`, elf64(abi === "x86_64" ? 0x3e : 0xb7)]));
  const headlessFixture = (directory: string, entries: Readonly<Record<string, Buffer>>) => {
    const { apksDir, source } = fixtureSuiteApks(directory, (dir) => {
      storedApk(dir, "core-debug.apk", entries);
    });
    const fakeAapt = writeFakeHeadlessCoreAapt(directory);
    const fakeApksigner = join(directory, "fake-apksigner");
    writeFileSync(fakeApksigner, `#!${process.execPath}\nprocess.stdout.write("Signer #1 certificate SHA-256 digest: ${digest("headless-core-signer")}\\n");\n`, { mode: 0o755 });
    return { apksDir, source, fakeAapt, fakeApksigner };
  };

  it.each<{ target: string; abi: string; entries: Record<string, Buffer>; missing: string[] }>([
    { target: "cuttlefish", abi: "x86_64", entries: { "assets/agent/agent.mjs": Buffer.from("agent") }, missing: requiredRuntime },
    { target: "cuttlefish", abi: "x86_64", entries: { ...headlessLibraries("arm64-v8a"), ...headlessLibraries("x86_64", voice) }, missing: resident },
    { target: "pixel10a", abi: "arm64-v8a", entries: { ...headlessLibraries(), ...headlessLibraries("arm64-v8a", resident) }, missing: voice },
  ])("refuses headless Core without $abi runtime libraries for $target ($missing)", async ({ target, abi, entries, missing }) => {
    const directory = scratch();
    const { apksDir, source, fakeAapt, fakeApksigner } = headlessFixture(directory, entries);
    const output = join(directory, "incomplete-runtime");
    const result = await run("suite", "stage", "--target", target, "--output", output, "--apks-dir", apksDir, "--aosp-source", source,
      "--aapt", fakeAapt, "--apksigner", fakeApksigner, "--with-launcher3");
    expect(result).toMatchObject({ ok: false, problems: missing.map((name) => `headless core APK missing ${name} for ${abi}`) });
    expect(existsSync(join(output, "suite-stage-manifest.json"))).toBe(false);
    expect(existsSync(join(output, "launcher/Launcher.apk"))).toBe(false);
  });

  it("refuses the wrong voice JNI ELF machine even when the APK entry name matches the image ABI", async () => {
    const directory = scratch();
    const entry = "lib/x86_64/libparadeevoicejni.so";
    const { apksDir, source, fakeAapt, fakeApksigner } = headlessFixture(directory, { ...headlessLibraries(), [entry]: elf64(0xb7) });
    const result = await run("suite", "stage", "--target", "cuttlefish", "--output", join(directory, "bad-elf"), "--apks-dir", apksDir,
      "--aosp-source", source, "--aapt", fakeAapt, "--apksigner", fakeApksigner, "--with-launcher3");
    expect(result).toMatchObject({ ok: false, problems: [`${entry}: EntryNotElfForAbi`] });
  });

  it('stages a headless core-debug.apk when Launcher3 holds Home, and refuses one without --with-launcher3 (spec/app/image/index.md, "Headless Core requires Launcher3 and delegates dialer and SMS to Phone and Messages on the native suite")', async () => {
    const directory = scratch();
    const { apksDir, source, fakeAapt, fakeApksigner } = headlessFixture(directory, { ...headlessLibraries(), ...headlessLibraries("arm64-v8a") });

    const output = join(directory, "staged-headless-cf");
    const result = await run("suite", "stage", "--target", "cuttlefish", "--output", output, "--apks-dir", apksDir, "--aosp-source", source,
      "--aapt", fakeAapt, "--apksigner", fakeApksigner, "--with-launcher3", "--with-control-bridge", "--with-sandboxed-play", "--with-themes");
    expect(result).toMatchObject({ ok: true, value: { launcher: { headlessCore: true, productPrivApp: true, allowList: alphaPrivileged, grants: firstBootGrants, problems: [] } } });
    expect(readdir(join(output, "launcher/native-x86_64")).sort()).toEqual(Object.keys(headlessLibraries()).map((entry) => basename(entry)).sort());
    expect(existsSync(join(output, "launcher/native-arm64"))).toBe(false);
    expect(existsSync(join(output, "launcher/provisioning/preferred-apps/launcher-home.xml"))).toBe(false);
    expect(existsSync(join(output, "launcher/sepolicy/eliza_agent_socket.te"))).toBe(true);
    expect(readFileSync(join(output, "launcher/Android.bp"), "utf8")).toContain("prebuilt_priv_app_native {");
    const coreDefaults = readFileSync(join(output, "launcher-features/core-provisioning/overlay/frameworks/base/core/res/res/values/config.xml"), "utf8");
    expect([coreDefaults.includes(`<string name="config_defaultAssistant" translatable="false">${ALPHA}</string>`), coreDefaults.includes(`<string name="config_defaultAutofillService" translatable="false">${ALPHA}/${ALPHA}.AlphaAutofillService</string>`)]).toEqual([true, true]);
    const telephonyDefaults = readFileSync(join(output, "launcher-features/telephony-defaults/overlay/frameworks/base/core/res/res/values/config.xml"), "utf8");
    expect([telephonyDefaults.includes(`<string name="config_defaultDialer" translatable="false">${ALPHA}</string>`), telephonyDefaults.includes(`<string name="config_defaultSms" translatable="false">${ALPHA}</string>`)]).toEqual([true, true]);
    const stagedRoles = (JSON.parse(readFileSync(join(output, "suite-stage-manifest.json"), "utf8")) as { apps: { id: string; defaultRoles: string[] }[] }).apps.filter(({ defaultRoles }) => defaultRoles.length > 0);
    expect(Object.fromEntries(stagedRoles.map(({ id, defaultRoles }) => [id, defaultRoles]))).toEqual({
      core: ["ROLE_ASSISTANT", "ROLE_DIALER", "ROLE_SMS", "ROLE_CREDENTIAL_MANAGER"], browser: ["ROLE_BROWSER"], notes: ["ROLE_NOTES"],
    });
    const checked = await run("launcher-check", "--staged", output, "--apk", join(apksDir, "core-debug.apk"), "--aosp-source", source, "--aapt", fakeAapt);
    expect(checked).toMatchObject({ ok: true, value: { problems: [] } });

    // spec/app/image/index.md, "A fresh native installation sets up the keyboard and protects private notifications"
    expect(await run("suite", "validate")).toMatchObject({ ok: true, value: { modules: { heliboard: { enabled: true } } } });
    const pixel = join(directory, "staged-headless-pixel");
    const staged = await run("suite", "stage", "--target", "pixel10a", "--output", pixel, "--apks-dir", apksDir, "--aosp-source", source,
      "--aapt", fakeAapt, "--apksigner", fakeApksigner);
    expect(staged).toMatchObject({ ok: true, value: { modules: { heliboard: { enabled: false } } } });
    expect(existsSync(join(pixel, "heliboard"))).toBe(false);

    const refusedOutput = join(directory, "staged-headless-no-launcher3");
    const refused = await run("suite", "stage", "--target", "cuttlefish", "--output", refusedOutput, "--apks-dir", apksDir, "--aosp-source", source,
      "--aapt", fakeAapt, "--apksigner", fakeApksigner, "--with-control-bridge");
    expect(refused).toMatchObject({ ok: false, problems: ["headless core APK requires --with-launcher3"] });
  });

  it("stages all 21 pure-native APKs with --with-native-ui, skips all 18 suite APKs, prevents Soong override collisions, updates roles and Launcher3 layout, and enforces Core signer match", async () => {
    const directory = scratch();
    const { apksDir, source } = fixtureSuiteApks(directory, (dir) => {
      storedApk(dir, "core-debug.apk", headlessLibraries());
    });
    const nativeDir = join(directory, "native-apks");
    mkdirSync(nativeDir, { recursive: true });
    const allNativeApkNames = [
      "AlphaOsSettings.apk",
      "AlphaOverlay.apk",
      "AlphaAssistant.apk",
      "AlphaNativePhone.apk",
      "AlphaMessages.apk",
      "AlphaNotes.apk",
      "AlphaContacts.apk",
      "AlphaBrowser.apk",
      "AlphaInbox.apk",
      "AlphaTelegram.apk",
      "AlphaSlack.apk",
      "AlphaSignal.apk",
      "AlphaCalendar.apk",
      "AlphaClock.apk",
      "AlphaReminders.apk",
      "AlphaCamera.apk",
      "AlphaPhotos.apk",
      "AlphaMaps.apk",
      "AlphaFiles.apk",
      "AlphaWorkflows.apk",
      "AlphaWallet.apk",
    ];
    for (const apkName of allNativeApkNames) {
      storedApk(nativeDir, apkName, { "META-INF/MANIFEST.MF": Buffer.from("Manifest-Version: 1.0\n") });
    }
    const allSuiteIds = [
      "phone",
      "messages",
      "contacts",
      "browser",
      "inbox",
      "telegram",
      "slack",
      "calendar",
      "clock",
      "reminders",
      "camera",
      "photos",
      "maps",
      "notes",
      "files",
      "workflows",
      "wallet",
      "settings",
    ];
    const fakeAapt = writeFakeHeadlessCoreAapt(directory);
    const sharedSigner = digest("shared-native-core-signer");
    const fakeApksigner = join(directory, "fake-apksigner");
    writeFileSync(fakeApksigner, `#!${process.execPath}\nprocess.stdout.write("Signer #1 certificate SHA-256 digest: ${sharedSigner}\\n");\n`, { mode: 0o755 });

    const validated = await run(
      "suite", "validate", "--with-launcher3", "--with-control-bridge", "--with-sandboxed-play",
      "--with-themes", "--with-heliboard", "--with-seedvault", "--with-native-ui",
    );
    expect(validated).toMatchObject({
      ok: true,
      value: {
        valid: true,
        suiteAppCount: 0,
        nativeAppCount: 21,
        skippedSuiteAppIds: allSuiteIds,
        modules: {
          heliboard: { enabled: true, present: true },
          seedvault: { enabled: true, present: true },
          nativeSuite: { enabled: true, present: true },
        },
      },
    });
    const releaseSignerSha256 = (validated.ok ? (validated.value as { signerSha256?: string }).signerSha256 : undefined) ?? "";
    expect(releaseSignerSha256).toMatch(/^[0-9a-f]{64}$/);

    const output = join(directory, "staged-native-cf");
    const wrongPixelKeyboard = await run("suite", "stage", "--target", "pixel10a", "--output", output, "--apks-dir", apksDir,
      "--aosp-source", source, "--with-native-ui", "--with-heliboard");
    expect(wrongPixelKeyboard).toMatchObject({ ok: false, tag: "UsageError" });
    expect(wrongPixelKeyboard.ok ? undefined : wrongPixelKeyboard.said).toContain("compact dark LatinIME");
    expect(existsSync(output)).toBe(false);
    const staged = await run(
      "suite", "stage", "--target", "cuttlefish", "--output", output, "--apks-dir", apksDir, "--native-apks-dir", nativeDir,
      "--aosp-source", source, "--aapt", fakeAapt, "--apksigner", fakeApksigner,
      "--with-launcher3", "--with-control-bridge", "--with-sandboxed-play", "--with-themes",
      "--with-heliboard", "--with-seedvault", "--with-native-ui",
    );
    expect(staged).toMatchObject({
      ok: true,
      value: {
        skippedSuiteAppIds: allSuiteIds,
        roleOverrides: {
          BROWSER: "ai.alphacompute.native.browser",
          NOTES: "ai.alphacompute.native.notes",
          DIALER: "ai.alphacompute.native.phone",
          SMS: "ai.alphacompute.native.messages",
        },
      },
    });

    const suiteMk = readFileSync(join(output, "alpha-suite.mk"), "utf8");
    const bp = readFileSync(join(output, "Android.bp"), "utf8");
    const nativeBp = readFileSync(join(output, "native-suite/Android.bp"), "utf8");
    const rolesConfig = readFileSync(join(output, "roles/res/values/config.xml"), "utf8");
    const partnerLayout = readFileSync(join(output, "launcher3/partner/res/xml/partner_default_layout.xml"), "utf8");
    const manifestJson = JSON.parse(readFileSync(join(output, "suite-stage-manifest.json"), "utf8")) as {
      nativeApps: { moduleName: string; matchesCoreSigner: boolean; matchesReleaseSigner: boolean; certificateSha256: string }[];
      apps: { id: string; defaultRoles: string[] }[];
    };

    expect(suiteMk).toContain("$(call inherit-product, $(alpha_suite_dir)/heliboard/heliboard.mk)");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_suite_dir)/seedvault/seedvault.mk)");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_suite_dir)/native-suite/native-suite.mk)");
    expect(existsSync(join(output, "heliboard/heliboard-pin.json"))).toBe(true);
    const overlays = readFileSync(join(output, "overlay-config/config.xml"), "utf8");
    for (const pkg of ["android.auto_generated_rro_product__", "ai.alphacompute.alpha.overlay.heliboard.ime", "ai.alphacompute.alpha.overlay.heliboard.oled"]) {
      const entry = `package="${pkg}" mutable="false" enabled="true"`;
      expect(overlays.split(entry)).toHaveLength(2);
      expect(overlays.indexOf(entry)).toBeLessThan(overlays.indexOf('mutable="true"'));
    }
    expect(existsSync(join(output, "seedvault/seedvault-pin.json"))).toBe(true);
    for (const skippedModule of ["AlphaPhoneApp", "AlphaMessagesApp", "AlphaNotesApp", "AlphaSettingsApp", "AlphaBrowserApp", "AlphaWalletApp"]) {
      expect(suiteMk).not.toContain(skippedModule);
      expect(bp).not.toContain(`name: "${skippedModule}"`);
    }
    expect((bp.match(/android_app_import \{/g) ?? []).length).toBe(0);
    for (const nativeOverride of ['"Dialer",', '"Contacts",', '"messaging",', '"QuickSearchBox",', '"Browser2",', '"Calendar",', '"DeskClock",', '"Camera2",', '"Gallery2",']) {
      expect(bp).not.toContain(nativeOverride);
    }
    expect(nativeBp).toContain('name: "AlphaNativePhone"');
    expect(nativeBp).toContain('name: "AlphaSignal"');
    expect(nativeBp).toContain('name: "AlphaWallet"');
    expect(nativeBp).toContain('name: "AlphaNativeSuiteDefaultPermissions"');
    const nativeDefaultPerms = readFileSync(join(output, "native-suite/default-permissions-alpha-native-suite.xml"), "utf8");
    expect(nativeDefaultPerms).toContain('<exception package="ai.alphacompute.native.files">');
    expect(nativeDefaultPerms).not.toContain('fixed="true"');
    expect(nativeDefaultPerms).not.toContain("REQUEST_INSTALL_PACKAGES");
    for (const [patchName, expectedProject, expectedCount] of [
      ["provision-oobe", "packages/apps/Provision", 3],
      ["provision-privapp", "frameworks/base", 1],
    ] as const) {
      const meta = JSON.parse(readFileSync(place(`aosp/native-suite/patches/${patchName}/manifest.json`), "utf8")) as {
        project: string; patch: string; patchSha256: string; files: unknown[];
      };
      expect(meta.project).toBe(expectedProject);
      expect(meta.files).toHaveLength(expectedCount);
      expect(digestOf(readFileSync(place(`aosp/native-suite/patches/${patchName}/${meta.patch}`)))).toBe(meta.patchSha256);
    }
    if (existsSync("/usr/bin/xmllint")) execFileSync("/usr/bin/xmllint", ["--noout", join(output, "native-suite/default-permissions-alpha-native-suite.xml")]);
    for (const apkName of allNativeApkNames) {
      expect(existsSync(join(output, "native-suite/apks", apkName))).toBe(true);
    }
    expect(existsSync(join(output, "permissions/privapp-permissions-alpha-suite.xml"))).toBe(false);
    expect(existsSync(join(output, "launcher-features/telephony-defaults"))).toBe(false);
    expect(rolesConfig).toContain('<string name="config_defaultBrowser" translatable="false">ai.alphacompute.native.browser</string>');
    expect(rolesConfig).toContain('<string name="config_defaultNotes" translatable="false">ai.alphacompute.native.notes</string>');
    expect(rolesConfig).toContain('<bool name="config_enableDefaultNotes">true</bool>');
    expect(rolesConfig).toContain('<string name="config_defaultDialer" translatable="false">ai.alphacompute.native.phone</string>');
    expect(rolesConfig).toContain('<string name="config_defaultSms" translatable="false">ai.alphacompute.native.messages</string>');
    const nativeTelecomBp = readFileSync(join(output, "roles/telecom/Android.bp"), "utf8");
    const nativeTelecomManifest = readFileSync(join(output, "roles/telecom/AndroidManifest.xml"), "utf8");
    const nativeTelecomConfig = readFileSync(join(output, "roles/telecom/res/values/config.xml"), "utf8");
    expect(suiteMk).toContain("AlphaTelecomOverlay");
    expect(nativeTelecomBp).toContain('name: "AlphaTelecomOverlay"');
    expect(nativeTelecomManifest).toContain('package="ai.alphacompute.alpha.overlay.telecom"');
    expect(nativeTelecomManifest).toContain('android:targetPackage="com.android.server.telecom.resources"');
    expect(nativeTelecomManifest).toContain('android:isStatic="true"');
    expect(nativeTelecomManifest).toContain('android:priority="1000"');
    expect(nativeTelecomConfig).toContain('<string name="incall_default_class" translatable="false">com.android.incallui.InCallServiceImpl</string>');
    expect(nativeTelecomConfig).toContain('<string name="dialer_default_class" translatable="false">ai.alphacompute.nativeapp.phone.PhoneActivity</string>');
    expect(overlays).toContain('package="ai.alphacompute.alpha.overlay.telecom" mutable="false" enabled="true"');
    expect(rolesConfig).toContain('<string name="config_systemGallery" translatable="false">ai.alphacompute.native.photos</string>');
    const stagedSecureCamera = readFileSync(
      join(output, "branding/overlay/frameworks/base/packages/SystemUI/res/values/alpha-secure-camera.xml"),
      "utf8",
    );
    expect(stagedSecureCamera).toContain('<string name="config_cameraGesturePackage" translatable="false">ai.alphacompute.native.camera</string>');
    expect(stagedSecureCamera).not.toContain(">ai.alphacompute.camera<");
    expect(manifestJson.nativeApps).toHaveLength(21);
    expect(manifestJson.nativeApps.every((row) => row.matchesCoreSigner && !row.matchesReleaseSigner && row.certificateSha256 === sharedSigner)).toBe(true);
    expect(manifestJson.apps).toHaveLength(1);
    expect(manifestJson.apps[0]?.defaultRoles).toEqual(["ROLE_ASSISTANT", "ROLE_CREDENTIAL_MANAGER"]);
    const nativeChecked = await run("launcher-check", "--staged", output, "--apk", join(apksDir, "core-debug.apk"), "--aosp-source", source, "--aapt", fakeAapt);
    expect(nativeChecked).toMatchObject({ ok: true, value: { problems: [] } });
    const staleTelephony = join(output, "launcher-features/telephony-defaults/overlay/frameworks/base/core/res/res/values/config.xml");
    mkdirSync(dirname(staleTelephony), { recursive: true });
    writeFileSync(staleTelephony, `<resources><string name="config_defaultDialer" translatable="false">${ALPHA}</string></resources>\n`);
    const staleChecked = await run("launcher-check", "--staged", output, "--apk", join(apksDir, "core-debug.apk"), "--aosp-source", source, "--aapt", fakeAapt);
    expect(staleChecked).toMatchObject({ ok: false });
    expect(staleChecked.ok ? [] : staleChecked.problems).toContainEqual(expect.stringContaining("config_defaultDialer"));
    rmSync(join(output, "launcher-features/telephony-defaults"), { recursive: true });

    expect((partnerLayout.match(/<favorite\b/g) ?? []).length).toBe(20);
    expect((partnerLayout.match(/container="-101"/g) ?? []).length).toBe(5);
    expect((partnerLayout.match(/<appwidget\b/g) ?? []).length).toBe(4);
    expect(partnerLayout).toMatch(/packageName="ai\.alphacompute\.native\.browser"[\s\S]*?container="-101"[\s\S]*?screen="2"[\s\S]*?x="2"[\s\S]*?y="0"/);
    expect(partnerLayout).toMatch(/packageName="ai\.alphacompute\.native\.signal"[\s\S]*?container="-101"[\s\S]*?screen="3"[\s\S]*?x="3"[\s\S]*?y="0"/);
    expect(partnerLayout).toMatch(/packageName="ai\.alphacompute\.native\.camera"[\s\S]*?container="-101"[\s\S]*?screen="4"[\s\S]*?x="4"[\s\S]*?y="0"/);
    expect(partnerLayout).toMatch(/packageName="ai\.alphacompute\.native\.assistant"[\s\S]*?screen="0"[\s\S]*?x="2"[\s\S]*?y="2"/);
    for (const nativePkg of [
      'packageName="ai.alphacompute.native.phone"',
      'packageName="ai.alphacompute.native.messages"',
      'packageName="ai.alphacompute.native.notes"',
      'packageName="ai.alphacompute.native.signal"',
      'packageName="ai.alphacompute.native.browser"',
      'packageName="ai.alphacompute.native.camera"',
      'packageName="ai.alphacompute.os.settings"',
      'packageName="ai.alphacompute.native.assistant"',
      'packageName="ai.alphacompute.native.wallet"',
      'packageName="ai.alphacompute.native.contacts"',
    ]) {
      expect(partnerLayout).toContain(nativePkg);
    }
    for (const omittedPkg of [
      'packageName="ai.alphacompute.phone"',
      'packageName="ai.alphacompute.messages"',
      'packageName="ai.alphacompute.notes"',
      'packageName="ai.alphacompute.settings"',
    ]) {
      expect(partnerLayout).not.toContain(omittedPkg);
    }
    if (existsSync("/usr/bin/xmllint")) execFileSync("/usr/bin/xmllint", ["--noout", join(output, "launcher3/partner/res/xml/partner_default_layout.xml")]);

    const mismatchedSigner = digest("wrong-native-signer");
    const mismatchApksigner = join(directory, "mismatch-apksigner");
    writeFileSync(
      mismatchApksigner,
      `#!${process.execPath}\nconst apk = process.argv.at(-1) ?? "";\nconst sha = apk.endsWith("AlphaNotes.apk") ? "${mismatchedSigner}" : "${sharedSigner}";\nprocess.stdout.write("Signer #1 certificate SHA-256 digest: " + sha + "\\n");\n`,
      { mode: 0o755 },
    );
    const refusedOutput = join(directory, "staged-native-mismatch");
    const refused = await run(
      "suite", "stage", "--target", "cuttlefish", "--output", refusedOutput, "--apks-dir", apksDir, "--native-apks-dir", nativeDir,
      "--aosp-source", source, "--aapt", fakeAapt, "--apksigner", mismatchApksigner,
      "--with-launcher3", "--with-control-bridge", "--with-sandboxed-play", "--with-themes", "--with-native-ui",
    );
    expect(refused).toMatchObject({ ok: false });
    expect(existsSync(refusedOutput)).toBe(false);

    // spec/app/image/index.md, "Story: Sign Alpha's releases with one key"
    const refusedReleaseOutput = join(directory, "staged-native-non-release");
    const refusedRelease = await run(
      "suite", "stage", "--target", "cuttlefish", "--output", refusedReleaseOutput, "--apks-dir", apksDir, "--native-apks-dir", nativeDir,
      "--aosp-source", source, "--aapt", fakeAapt, "--apksigner", fakeApksigner,
      "--with-launcher3", "--with-control-bridge", "--with-sandboxed-play", "--with-themes", "--with-native-ui", "--require-release-signer",
    );
    expect(refusedRelease).toMatchObject({ ok: false });
    expect(existsSync(refusedReleaseOutput)).toBe(false);

    const releaseApksigner = join(directory, "release-apksigner");
    writeFileSync(releaseApksigner, `#!${process.execPath}\nprocess.stdout.write("Signer #1 certificate SHA-256 digest: ${releaseSignerSha256}\\n");\n`, { mode: 0o755 });
    const releaseOutput = join(directory, "staged-native-release");
    const stagedRelease = await run(
      "suite", "stage", "--target", "cuttlefish", "--output", releaseOutput, "--apks-dir", apksDir, "--native-apks-dir", nativeDir,
      "--aosp-source", source, "--aapt", fakeAapt, "--apksigner", releaseApksigner,
      "--with-launcher3", "--with-control-bridge", "--with-sandboxed-play", "--with-themes", "--with-native-ui", "--require-release-signer",
    );
    expect(stagedRelease).toMatchObject({ ok: true });
    const releaseManifest = JSON.parse(readFileSync(join(releaseOutput, "suite-stage-manifest.json"), "utf8")) as {
      nativeApps: { matchesCoreSigner: boolean; matchesReleaseSigner: boolean; certificateSha256: string }[];
    };
    expect(releaseManifest.nativeApps).toHaveLength(21);
    expect(releaseManifest.nativeApps.every((row) => row.matchesCoreSigner && row.matchesReleaseSigner && row.certificateSha256 === releaseSignerSha256)).toBe(true);
  });

  it("resolves all 21 release-suite-apks pure-native filenames in a single shared directory without staging suite APKs", async () => {
    const directory = scratch();
    const sharedDir = join(directory, "suite-apks-signed");
    mkdirSync(sharedDir, { recursive: true });
    storedApk(sharedDir, "launcher-release.apk", headlessLibraries("x86_64", requiredRuntime));
    const releaseNativeFiles = new Map<string, string>([
      ["AlphaOsSettings.apk", "alpha-os-settings-release.apk"],
      ["AlphaOverlay.apk", "alpha-overlay-release.apk"],
      ["AlphaAssistant.apk", "alpha-native-assistant-release.apk"],
      ["AlphaNativePhone.apk", "alpha-native-phone-release.apk"],
      ["AlphaMessages.apk", "alpha-native-messages-release.apk"],
      ["AlphaNotes.apk", "alpha-native-notes-release.apk"],
      ["AlphaContacts.apk", "alpha-native-contacts-release.apk"],
      ["AlphaBrowser.apk", "alpha-native-browser-release.apk"],
      ["AlphaInbox.apk", "alpha-native-inbox-release.apk"],
      ["AlphaTelegram.apk", "alpha-native-telegram-release.apk"],
      ["AlphaSlack.apk", "alpha-native-slack-release.apk"],
      ["AlphaSignal.apk", "alpha-native-signal-release.apk"],
      ["AlphaCalendar.apk", "alpha-native-calendar-release.apk"],
      ["AlphaClock.apk", "alpha-native-clock-release.apk"],
      ["AlphaReminders.apk", "alpha-native-reminders-release.apk"],
      ["AlphaCamera.apk", "alpha-native-camera-release.apk"],
      ["AlphaPhotos.apk", "alpha-native-photos-release.apk"],
      ["AlphaMaps.apk", "alpha-native-maps-release.apk"],
      ["AlphaFiles.apk", "alpha-native-files-release.apk"],
      ["AlphaWorkflows.apk", "alpha-native-workflows-release.apk"],
      ["AlphaWallet.apk", "alpha-native-wallet-release.apk"],
    ]);
    for (const [stagedName, fileName] of releaseNativeFiles) {
      storedApk(sharedDir, fileName, { "META-INF/ORIGIN": Buffer.from(`native-${stagedName}\n`) });
    }
    const releaseSignerSha256 = (JSON.parse(readFileSync(place("aosp/signing/release-signer.json"), "utf8")) as { signerSha256: string }).signerSha256;
    const fakeAapt = writeFakeHeadlessCoreAapt(directory);
    const releaseApksigner = join(directory, "release-apksigner");
    writeFileSync(releaseApksigner, `#!${process.execPath}\nprocess.stdout.write("Signer #1 certificate SHA-256 digest: ${releaseSignerSha256}\\n");\n`, { mode: 0o755 });
    const output = join(directory, "staged-shared-release");
    const staged = await run(
      "suite", "stage", "--target", "cuttlefish", "--output", output, "--apks-dir", sharedDir,
      "--aosp-source", frameworksSource(directory), "--aapt", fakeAapt, "--apksigner", releaseApksigner,
      "--with-launcher3", "--with-control-bridge", "--with-sandboxed-play", "--with-themes", "--with-native-ui", "--require-release-signer",
    );
    expect(staged).toMatchObject({ ok: true });
    for (const [stagedName, fileName] of releaseNativeFiles) {
      expect(readFileSync(join(output, "native-suite/apks", stagedName))).toEqual(readFileSync(join(sharedDir, fileName)));
    }
    expect(existsSync(join(output, "apks/browser.apk"))).toBe(false);
    expect(existsSync(join(output, "apks/camera.apk"))).toBe(false);
    const manifest = JSON.parse(readFileSync(join(output, "suite-stage-manifest.json"), "utf8")) as {
      nativeApps: { matchesCoreSigner: boolean; matchesReleaseSigner: boolean; certificateSha256: string }[];
      apps: { id: string }[];
    };
    expect(manifest.nativeApps).toHaveLength(21);
    expect(manifest.nativeApps.every((row) => row.matchesCoreSigner && row.matchesReleaseSigner && row.certificateSha256 === releaseSignerSha256)).toBe(true);
    expect(manifest.apps).toHaveLength(1);
  });
});

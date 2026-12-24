import { execFileSync, spawnSync } from "node:child_process";
import { createHash, X509Certificate } from "node:crypto";
import fs from "node:fs";
import https from "node:https";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import { describe, expect, onTestFinished, test, vi } from "vitest";
import { executePixelDeploy } from "../src/commands/suite-pixel-deploy-exec.ts";
import { PIXEL_NATIVE_SUITE_ENTRIES } from "../src/commands/pixel-native-suite.ts";
import { coreManifestPin, coreManifestUrl, launcherManifestUrl } from "../src/commands/ota/channel.ts";
import { compareOsBuild, installedManifestUrl, launcherReport, osReportForDevice } from "../src/commands/ota/device.ts";
import { generateLocalTlsCerts, installedApkIdentity, installedApkVariant, startLocalOtaServer } from "../src/commands/ota/emulator.ts";
import { judged, type Observed, patternFlags, patternOf } from "../src/commands/qa/evaluate.ts";
import { pixelObjectPrefix, pixelOtaAttemptKey } from "../src/commands/pixel-stable.ts";
import { parseAbfsTreeManifest, pixelBuildEnvironment, pixelBuildMakeCommand, publishedFieldPairs, verifiedUpdaterPackage, verifyCompiledUpdater, verifyImageUpdater, verifyPixelInputPackages, verifyPixelLauncher } from "../src/commands/pixel-release.ts";
import { bundleParts, openStable, stableRollout } from "../src/commands/pixel-bundle.ts";
import { stableOsHosts, stableOsManifest, type PixelPublication } from "../src/commands/pixel-stable.ts";
import { pixelReleaseMapping, pixelReleaseMappingSha256, pixelSigningSources } from "../src/commands/pixel-release-mapping.ts";
import { type Expect, type Placement, ruleOf, voiceCases } from "../src/commands/qa/voice-cases.ts";
import { playbackOf } from "../src/commands/qa/voice-dumpsys.ts";
import { grade, gradePair, groupOutcome, groupPasses, isEcho, observe, quietRates, signalsOf, wordErrorRate } from "../src/commands/qa/voice-oracles.ts";
import { conversations, deviceConversations, loadMatrix, type QaCase } from "../src/commands/qa/matrix.ts";
import type { SurfaceCoverage } from "../src/commands/qa/surface.ts";
import { resultOf } from "../src/commands/qa/run.ts";
import type { VoiceRecord } from "../src/commands/qa/voice-recorder.ts";
import { stimulusPlaces } from "../src/commands/qa/voice-stimuli.ts";
import {
  REQUIRED_CORE_COMPONENTS,
  WALKTHROUGH_VIEWS,
  assertSafeEmulatorSerial,
  buildPixelDeploySteps,
  buildStoryboardHtml,
  buildWalkthroughStoryboard,
  commands,
  cssLengthToDp,
  defineCommand,
  discoverLocalModels,
  evaluatePixelReadiness,
  extractPackageUid,
  findWoff2Decompressor,
  inspectAccessibilityDump,
  inspectControlTelemetry,
  inspectCorePackageDump,
  inspectCrossAppIpcLog,
  inspectLauncherActivities,
  inspectLocalSelfTestLog,
  inspectSuiteAppLaunchLog,
  inspectVoiceAndOverlayDump,
  mergeLocalSelfTestStages,
  oklchToHex,
  parsePixelPackageSummary,
  renderInstalledModelsManifest,
  renderLocalModelStateJson,
  resolveAapt2Path,
  resolveAndroidAvdHome,
  resolveBackupPaths,
  resolveInstalledBlockedGuards,
  runCli,
  scanSecurityInvariants,
  sortApksCoreFirst,
  validateSuiteManifest,
  type EmulatorE2eReport,
  type GcpAospReport,
  type PixelDeployReport,
  type SyncFontsReport,
  type SyncTokensReport,
  type ValidateReport,
  type WalkthroughReport,
} from "../src/index.ts";
import { createRecorder, parseJson, parseJsonObject } from "./helpers.ts";

const templateRoot = path.resolve(import.meta.dirname, "../../..");
const mainPath = path.resolve(import.meta.dirname, "../src/main.ts");

const ALL_18_VIEWS = [
  "Phone",
  "Messages",
  "Contacts",
  "Browser",
  "Inbox",
  "Telegram",
  "Slack",
  "Calendar",
  "Clock",
  "Reminders",
  "Camera",
  "Photos",
  "Maps",
  "Notes",
  "Files",
  "Workflows",
  "Wallet",
  "Settings",
] as const;

function makeValidSuiteManifest() {
  return {
    schemaVersion: 1,
    corePackage: "ai.alphacompute.alphaphone",
    ipcPermission: "ai.alphacompute.permission.AGENT_IPC",
    apps: [
      {
        id: "core",
        view: null,
        surface: "overlay",
        applicationId: "ai.alphacompute.alphaphone",
        label: "Alpha",
        defaultRoles: ["ROLE_ASSISTANT"],
        permissions: ["android.permission.INSTALL_SELF_UPDATES"],
        allowedAgentRoutePrefixes: ["*"],
        allowedCloudRoutePrefixes: ["*"],
        allowedSecureStoreSlots: ["*"],
        assetsProfile: "core",
      },
      ...ALL_18_VIEWS.map((view) => ({
        id: view.toLowerCase(),
        view,
        surface: "app",
        applicationId: `ai.alphacompute.${view.toLowerCase()}`,
        label: view,
        defaultRoles: view === "Phone" ? ["ROLE_DIALER"] : view === "Messages" ? ["ROLE_SMS"] : [],
        permissions: ["ai.alphacompute.permission.AGENT_IPC"],
        allowedAgentRoutePrefixes: ["/api/health", "/api/status"],
        allowedCloudRoutePrefixes: [],
        allowedSecureStoreSlots: [],
        assetsProfile: view === "Camera" || view === "Files" ? "ocr" : "suite",
      })),
    ],
  };
}

describe("project CLI", () => {
  test("lists registered commands in human and JSON help output", async () => {
    const human = createRecorder();
    expect(await runCli({ argv: ["--help"], commands, rootDir: templateRoot, cwd: templateRoot, io: human.io })).toBe(0);
    expect(human.out()).toContain("Usage: pnpm cli <command> [options]");
    expect(human.out()).toContain("status");
    expect(human.out()).toContain("suite");

    const structured = createRecorder();
    expect(await runCli({ argv: ["help", "--json"], commands, rootDir: templateRoot, cwd: templateRoot, io: structured.io })).toBe(0);
    const helpPayload = parseJson(structured.out()) as {
      ok: boolean;
      command: string;
      data: {
        commands: Array<{
          name: string;
          summary: string;
          usage: string;
          flags: Record<string, { kind: string; short?: string; description: string }>;
        }>;
      };
    };
    expect(helpPayload.ok).toBe(true);
    expect(helpPayload.command).toBe("help");
    expect(helpPayload.data.commands.map((entry) => entry.name)).toEqual(["status", "capture", "suite", "ota", "pixel-release", "pixel-bundle", "eliza-pin", "qa", "device", "emulate", "themes"]);
    expect(helpPayload.data.commands[0]).toEqual({
      name: "status",
      summary: "Inspect workspace packages, specs, and generated outputs",
      usage: "pnpm cli status [--package <name|path>] [--json]",
      flags: {
        package: {
          kind: "string",
          short: "p",
          description: "Filter to one workspace package by name or relative path",
        },
      },
    });
    const [suiteHelp] = helpPayload.data.commands.filter((entry) => entry.name === "suite");
    expect(suiteHelp).toBeDefined();
    expect(suiteHelp.usage).toContain("sync-tokens|sync-fonts|manifest|validate|emulator-e2e|walkthrough|gcp-aosp|pixel-deploy");
    expect(Object.keys(suiteHelp.flags).sort()).toEqual([
      "aapt2", "apk-dir", "avd", "bucket", "builder-image", "builder-image-id", "check", "development", "disk-type", "dry-run", "execute",
      "instance", "launcher-apk", "launcher-manifest", "machine", "models-dir", "native-plan", "out", "overlay-lab", "project", "receipt", "serial", "service-account", "spot",
      "suite", "target", "timeout", "tokens", "url", "with-fonts", "write", "zone",
    ]);
    expect(suiteHelp.flags.target?.short).toBe("t");
    expect(suiteHelp.flags.out?.short).toBe("o");
    expect(suiteHelp.flags.check?.kind).toBe("boolean");
    expect(suiteHelp.flags["native-plan"]?.kind).toBe("boolean");
    expect(suiteHelp.flags.timeout?.kind).toBe("string");
    for (const flag of Object.values(suiteHelp.flags)) {
      expect(["boolean", "string"]).toContain(flag.kind);
      expect(flag.description.length).toBeGreaterThan(0);
    }

    const single = createRecorder();
    expect(await runCli({ argv: ["status", "--help", "--json"], commands, rootDir: templateRoot, cwd: templateRoot, io: single.io })).toBe(0);
    expect(parseJson(single.out())).toEqual({
      ok: true,
      command: "help",
      data: {
        name: "status",
        summary: "Inspect workspace packages, specs, and generated outputs",
        usage: "pnpm cli status [--package <name|path>] [--json]",
        flags: {
          package: {
            kind: "string",
            short: "p",
            description: "Filter to one workspace package by name or relative path",
          },
        },
      },
    });
  });

  test('qa lint checks the shipped cases against the installed agent and phone policy (spec/agent/index.md, "Story: Build the pack only from the pinned eliza")', async () => {
    const lint = createRecorder();
    expect(await runCli({ argv: ["qa", "lint", "--json"], commands, rootDir: templateRoot, cwd: templateRoot, io: lint.io })).toBe(0);
    expect(parseJson(lint.out())).toMatchObject({ ok: true, command: "qa", data: { problems: [] } });
  });

  test('qa surface accounts for the shipped cases and their active journeys (spec/agent/index.md, "Story: Run Alpha\'s agent on the phone")', async () => {
    const accounting = createRecorder();
    expect(await runCli({ argv: ["qa", "surface", "--json"], commands, rootDir: templateRoot, cwd: templateRoot, io: accounting.io })).toBe(0);
    const report = parseJsonObject(accounting.out());
    expect(report).toMatchObject({ ok: true, command: "qa", data: { stale: [], unclaimed: [] } });
    const { crudGaps, localCleanupOnly, uncleaned } = report.data as SurfaceCoverage;
    expect(crudGaps).toEqual(expect.arrayContaining([
      { resource: "email", uncased: ["create"] },
      { resource: "sent email", uncased: ["create"] },
      { resource: "file", uncased: ["create"] },
      { resource: "notification", uncased: ["delete"] },
      { resource: "home tile", uncased: ["create", "update", "delete"] },
    ]));
    expect(localCleanupOnly).toEqual(expect.arrayContaining([
      { resource: "alarm", case: "clock-reminders.alarm-3pm-today" },
      { resource: "alarm", case: "clock-reminders.wake-7-tomorrow" },
      { resource: "timer", case: "clock-reminders.timer-5-minutes" },
      { resource: "reminder", case: "clock-reminders.remind-oven-20" },
      { resource: "reminder", case: "clock-reminders.remind-mom-10" },
    ]));
    expect(uncleaned).toContainEqual({ resource: "contact", case: "phone.save-this-contact" });
    for (const id of ["phone.call-bob-no-contact", "phone.create-contact-name", "calendar.create-lunch-sam",
      "clock-reminders.remind-when-home", "maps.directions-shaw-address", "camera-photos.take-selfie", "screen.new-note-while-asking"]) {
      expect(uncleaned).not.toContainEqual(expect.objectContaining({ case: id }));
    }
  });

  test("qa cleanup verifies the removed fixture item and cannot schedule its setup on a device", () => {
    const { cases } = loadMatrix(path.join(templateRoot, "packages/cli/src/commands/qa/matrix"));
    const alarm = { hour: 7, minute: 0, daysMask: 0, enabled: true };
    const timer = { durationMs: 300000, status: "running" };
    for (const [suffix, field, item] of [
      ["wake", "clock.alarms", alarm],
      ["activity-alarm", "clock.alarms", { ...alarm, hour: 15 }],
      ["extended-timer", "clock.timers", timer],
      ["running-timer", "clock.timers", timer],
      ["oven", "reminders.items", { title: "Check the oven" }],
      ["mom", "reminders.items", { title: "Call mom" }],
    ] as const) {
      const id = "clock-reminders.cleanup-" + suffix;
      const chosen = new Set([id]);
      const [local] = conversations(cases, chosen);
      const cleanup = local?.at(-1);
      if (!cleanup?.after || !cleanup.device.skip || !cleanup.expect.stateMatches) throw new Error(id);
      expect(local?.at(-2)?.id).toBe(cleanup.after);
      expect(deviceConversations(cases, chosen).flat().map((one) => one.id)).toEqual([id]);
      const both = deviceConversations(cases, new Set([id, cleanup.after]));
      expect(both.some((talk) => talk.at(-1)?.id === cleanup.after)).toBe(true);
      const pattern = patternOf(cleanup.expect.stateMatches, patternFlags.stateMatches);
      const removed = { path: "/api/alpha/" + field + "[0]", before: item };
      expect(JSON.stringify({ agent: [removed] })).toMatch(pattern);
      expect(JSON.stringify({ agent: [{ ...removed, before: { title: "Unrelated" } }] })).not.toMatch(pattern);
      expect(JSON.stringify({ agent: [{ ...removed, after: item }] })).not.toMatch(pattern);
      expect(JSON.stringify({ agent: [removed, { ...removed, path: "/api/alpha/" + field + "[1]" }] })).not.toMatch(pattern);
    }
  });

  test('a canceled or handed-off Pixel build deletes only its own compiler (spec/release/os.md, "Story: Sign a preserving OS update")', () => {
    const root = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-compiler-lifecycle-"));
    const vm = path.join(templateRoot, ".github/actions/pixel-vm/transport.sh");
    const file = (name: string) => path.join(root, name);
    const run = (step: string, attempt: number, options: Record<string, string> = {}) => spawnSync("bash", [vm, step], {
      cwd: templateRoot, encoding: "utf8", env: {
        ...process.env, PATH: `${root}:${process.env.PATH}`, CLOUD: root, RUNNER_TEMP: file(`runner-${attempt}`),
        GITHUB_RUN_ID: "45", PIXEL_ROLE: "build", PIXEL_ATTEMPT: "1", GITHUB_RUN_ATTEMPT: String(attempt),
        GITHUB_SHA: "d".repeat(40), GITHUB_OUTPUT: file("output"), PIXEL_RELEASE_IMAGE_ID: "123",
        PIXEL_RELEASE_IMAGE: "https://www.googleapis.com/compute/v1/projects/alpha-aosp-lab-20261024/global/images/alpha-image",
        ...options,
      },
    });
    try {
      fs.writeFileSync(file("sleep"), "#!/bin/sh\nexit 0\n", { mode: 0o700 });
      fs.writeFileSync(file("gcloud"), `#!/bin/bash
set -eu
cd "$CLOUD"
case "$2 $3" in
  "images describe"|"disks describe") echo 123 ;;
  "instances create")
    for arg; do case "$arg" in --metadata=*) owner=\${arg##*,alpha-build-owner=} ;; esac; done
    printf '%s' "$4" > "allocated-$GITHUB_RUN_ATTEMPT"
    printf '%s' "$owner" > "$4"
    if [[ -n "\${CANCEL_CREATE:-}" ]]; then touch "$4.pending"; kill -TERM "$PPID"; fi
    ;;
  "instances describe")
    if [[ -f "$4.pending" || ! -f "$4" ]]; then
      [[ ! -f "$4.pending" ]] || mv "$4.pending" "$4.visible-after-miss"
      echo "The resource 'projects/alpha-aosp-lab-20261024/zones/us-east1-b/instances/$4' was not found" >&2
      exit 1
    fi
    jq -n --arg owner "$(cat "$4")" '{id:"678",metadata:{items:[{key:"alpha-build-owner",value:$owner}]}}'
    ;;
  "instances delete") mv "$4" "$4.deleted" ;;
  *) exit 2 ;;
esac
`, { mode: 0o700 });
      expect(run("create", 1, { CANCEL_CREATE: "yes" }).signal).toBe("SIGTERM");
      const claim = (attempt: number) => fs.readFileSync(file(`runner-${attempt}/pixel-build/claim`), "utf8").trim();
      const machine = (attempt: number) => fs.readFileSync(file(`allocated-${attempt}`), "utf8");
      const canceled = machine(1);
      expect(fs.existsSync(file("runner-1/pixel-build/created"))).toBe(false);
      expect(run("create", 2).status).toBe(0);
      const successor = machine(2);
      expect(run("delete", 1).status).toBe(0);
      expect([fs.existsSync(file(canceled + ".visible-after-miss")), fs.existsSync(file(canceled + ".deleted")), fs.readFileSync(file(successor), "utf8")]).toEqual([true, true, claim(2)]);
      fs.writeFileSync(file(successor), "different-owner");
      const output = fs.readFileSync(file("output"), "utf8").trim();
      expect(output).toBe(`owner=${claim(2)}`);
      const finish = () => run("delete", 3, { PIXEL_BUILD_OWNER: output.slice("owner=".length) });
      expect(finish().status).toBe(1);
      expect(fs.existsSync(file(successor + ".deleted"))).toBe(false);
      fs.writeFileSync(file(successor), claim(2));
      expect(finish().status).toBe(0);
      expect(fs.existsSync(file(successor + ".deleted"))).toBe(true);
      expect(finish().status).toBe(0);
      expect(run("create", 4, { CANCEL_CREATE: "yes" }).signal).toBe("SIGTERM");
      fs.unlinkSync(file(machine(4)));
      const unresolved = run("delete", 4);
      expect(unresolved.status).toBe(1);
      expect(unresolved.stderr).toContain("Unable to confirm cleanup");
      expect(fs.existsSync(file(machine(4) + ".deleted"))).toBe(false);
    } finally {
      fs.rmSync(root, { recursive: true, force: true });
    }
  });

  test('Pixel build builds the APEX host inspection tools required by launcher-check (spec/app/image/index.md, "Story: Stage Alpha into an image")', () => {
    const command = pixelBuildMakeCommand();
    expect(command).toBe("source build/envsetup.sh; lunch alpha_stallion_phone-cp2a-user; m target-files-package apexd_host deapexer debugfs fsck.erofs dist");
  });

  test('Pixel build environment enables ABFS ninjago metadata only when ABFS is active (spec/app/image/index.md, "Story: Stage Alpha into an image")', () => {
    expect(pixelBuildEnvironment({ buildNumber: "alpha.42.1", buildDateUtc: "1797000000", distDir: "/tmp/dist", abfs: false })).toEqual({
      BUILD_NUMBER: "alpha.42.1",
      BUILD_DATETIME: "1797000000",
      DIST_DIR: "/tmp/dist",
    });
    expect(pixelBuildEnvironment({ buildNumber: "alpha.42.1", buildDateUtc: "1797000000", distDir: "/tmp/dist", abfs: true })).toEqual({
      BUILD_NUMBER: "alpha.42.1",
      BUILD_DATETIME: "1797000000",
      DIST_DIR: "/tmp/dist",
      SOONG_NINJA: "ninjago",
      BUILD_HOSTNAME: "abfs-builder",
      BUILD_USERNAME: "abfs-builder",
      SKIP_ABFS_COERCE: "1",
    });
  });

  test('Pixel ABFS tree manifest validates cached entries and rejects unsafe paths (spec/app/image/index.md, "Story: Stage Alpha into an image")', () => {
    const key = "a".repeat(64);
    const sha1 = "0123456789abcdef0123456789abcdef01234567";
    const parsed = parseAbfsTreeManifest({
      schema: "alpha-pixel-abfs-tree/v1",
      sourceKey: key,
      entries: [
        { path: "frameworks", kind: "dir", hash: sha1 },
        { path: "vendor/google_devices", kind: "dir", hash: sha1 },
        { path: "Android.bp", kind: "file", hash: sha1, mode: 0o644 },
        { path: "Makefile", kind: "file", hash: sha1, mode: 9999 },
        { path: "bootstrap.bash", kind: "symlink", target: "build/soong/bootstrap.bash" },
      ],
    }, key);
    expect(parsed.entries).toEqual([
      { path: "frameworks", kind: "dir", hash: sha1 },
      { path: "vendor/google_devices", kind: "dir", hash: sha1 },
      { path: "Android.bp", kind: "file", hash: sha1, mode: 0o644 },
      { path: "Makefile", kind: "file", hash: sha1, mode: 0o644 },
      { path: "bootstrap.bash", kind: "symlink", target: "build/soong/bootstrap.bash" },
    ]);
    for (const badPath of ["../escape", "/abs", "a/b", "vendor/a/b", "vendor/..", "foo\0bar"]) {
      expect(() => parseAbfsTreeManifest({
        schema: "alpha-pixel-abfs-tree/v1",
        sourceKey: key,
        entries: [{ path: badPath, kind: "dir", hash: sha1 }],
      }, key)).toThrow();
    }
    expect(() => parseAbfsTreeManifest({ schema: "alpha-pixel-abfs-tree/v1", sourceKey: "b".repeat(64), entries: [] }, key)).toThrow("Invalid cached ABFS tree manifest");
    expect(() => parseAbfsTreeManifest({ schema: "alpha-pixel-abfs-tree/v1", sourceKey: key, entries: [{ path: "frameworks", kind: "dir", hash: "not-a-sha1" }] }, key)).toThrow();
  });

  test('Pixel signing rejects public delivery and build receipts for a different attempt, purpose, plan or bucket (spec/app/image/index.md, "Story: Sign Alpha\'s releases with one key"; spec/release/os.md, "Story: Enrol the image\'s updater")', async () => {
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-pixel-release-"));
    try {
      const file = path.join(directory, "receipt.json");
      const commit = "a".repeat(40);
      const mapping = { keyMap: {}, apexKeys: {} };
      const approved = "d".repeat(64);
      const qualification = {
        schema: "alpha-pixel-build/v1", commit, run: "42", attempt: "2", buildNumber: "alpha.qual.42.2", purpose: "qualification",
        sdkCommit: "e".repeat(40), sourceLockSha256: "f".repeat(64), launcherSha256: "c".repeat(64),
        qualificationSha256: approved, enrollment: { qualificationSha256: approved },
        mapping, mappingSha256: pixelReleaseMappingSha256(mapping),
      };
      const buildObject = (object: string) => ({
        bucket: "alpha-aosp-lab-20261024-private-apks", object, generation: "7", bytes: 100, sha256: "b".repeat(64),
      });
      const retriedBuild = {
        schema: "alpha-pixel-build/v1", commit, run: "42", attempt: "1", buildAttempt: "2", buildNumber: "alpha.42.1",
        sdkCommit: "e".repeat(40), sourceLockSha256: "f".repeat(64), launcherSha256: "c".repeat(64),
        mapping, mappingSha256: pixelReleaseMappingSha256(mapping),
        targetFiles: buildObject("pixel-builds/42/1/2/build/target-files.zip"),
        product: buildObject("pixel-builds/42/1/2/build/physical-product.json"),
        enrollment: { qualificationSha256: approved, receipt: buildObject("pixel-builds/42/1/2/build/enrollment.json") },
      };
      expect(pixelObjectPrefix("release", "42", "1", "1")).toBe("pixel-builds/42/1");
      expect(pixelObjectPrefix("release", "42", "1", "2")).toBe("pixel-builds/42/1/2");
      expect(pixelObjectPrefix("qualification", "42", "2", "2")).toBe("pixel-qualification/42/2");
      expect(pixelObjectPrefix("qualification", "42", "2", "3")).toBe("pixel-qualification/42/2/3");
      expect(pixelOtaAttemptKey("42", "1", "1")).toBe(createHash("sha256").update("42:1").digest("hex").slice(0, 32));
      expect(pixelOtaAttemptKey("42", "1", "2")).toBe(createHash("sha256").update("42:1:2").digest("hex").slice(0, 32));
      expect(pixelOtaAttemptKey("42", "1", "2")).not.toBe(pixelOtaAttemptKey("42", "1", "1"));
      for (const testCase of [
        {
          args: ["build", "--delivery"],
          receipt: {
            public: true, bucket: "alpha-aosp-lab-20261024-private-apks", object: "delivered/10-1/alpha-phone-1174.apk",
            generation: "123", bytes: 100, sha256: "b".repeat(64), number: 1174,
          },
          message: "Launcher receipt is not an exact private delivery",
        },
        {
          args: ["build", "--delivery"], extra: ["--job-attempt", "1"],
          receipt: {
            public: false, bucket: "alpha-aosp-lab-20261024-private-apks", object: "delivered/10-1/alpha-phone-1174.apk",
            generation: "123", bytes: 100, sha256: "b".repeat(64), number: 1174,
          },
          message: "--job-attempt cannot precede --attempt",
        },
        {
          args: ["sign", "--build"],
          receipt: { schema: "alpha-pixel-build/v1", commit, run: "42", attempt: "1", buildNumber: "alpha.42.1" },
          message: "Build receipt is not from this exact Pixel release attempt",
        },
        {
          args: ["sign", "--build"], attempt: "1", extra: ["--job-attempt", "2"],
          receipt: { ...retriedBuild, buildAttempt: "3" },
          message: "Build receipt job attempt is outside this Pixel release attempt",
        },
        {
          args: ["sign", "--build"], attempt: "1", extra: ["--job-attempt", "3"],
          receipt: { ...retriedBuild, enrollment: undefined },
          message: "Invalid build enrollment",
        },
        {
          args: ["sign", "--build"], attempt: "1", extra: ["--job-attempt", "3"],
          receipt: { ...retriedBuild, targetFiles: buildObject("pixel-builds/42/1/build/target-files.zip") },
          message: "Artifact is outside its expected private release location",
        },
        {
          args: ["sign", "--build"], attempt: "1", extra: ["--job-attempt", "3"],
          receipt: retriedBuild,
          message: "Guest Alpha commit differs from the reviewed main commit",
        },
        {
          args: ["sign", "--build"], purpose: "qualification",
          receipt: { ...qualification, purpose: "release" },
          message: "Build receipt purpose differs from this Pixel release attempt",
        },
        {
          args: ["sign", "--build"], purpose: "qualification",
          receipt: { ...qualification, qualificationSha256: "0".repeat(64) },
          message: "Qualification plan and enrollment digests in the build receipt differ",
        },
        {
          args: ["sign", "--build"], purpose: "qualification",
          receipt: {
            ...qualification, targetFiles: { bucket: "alpha-aosp-lab-20261024-private-apks", object: "pixel-qualification/42/2/build/target-files.zip" },
          },
          message: "Artifact is outside its expected private release location",
        },
      ]) {
        const contents = JSON.stringify(testCase.receipt);
        fs.writeFileSync(file, contents);
        const runOptions = ["--commit", commit, "--run", "42", "--attempt", testCase.attempt ?? "2", ...(testCase.extra ?? []), "--json"];
        const signing = testCase.args[0] === "sign" ? [
          "--build-sha256", createHash("sha256").update(contents).digest("hex"), "--launcher-sha256", "c".repeat(64),
        ] : [];
        const result = createRecorder();
        expect(await runCli({
          argv: ["pixel-release", ...testCase.args, file, ...runOptions, ...signing, ...(testCase.purpose === undefined ? [] : ["--purpose", testCase.purpose])],
          commands, rootDir: templateRoot, cwd: directory, io: result.io,
        })).toBe(1);
        expect(parseJson(result.out())).toMatchObject({ ok: false, error: testCase.message });
      }
    } finally {
      fs.rmSync(directory, { recursive: true, force: true });
    }
  });

  test('An enrolled Pixel signer accepts a different product SDK and receives keys only after its guest is ready (spec/app/image/index.md, "Story: Sign Alpha\'s releases with one key"; spec/release/os.md, "Story: Sign a preserving OS update")', () => {
    const root = fs.mkdtempSync(path.join(os.tmpdir(), "pixel-signing-host-"));
    try {
      const aosp = path.join(root, "apps/app/aosp");
      const bin = path.join(root, "bin");
      fs.mkdirSync(aosp, { recursive: true });
      fs.mkdirSync(bin);
      for (const file of ["pixel10a.json", "pixel10a-release.json", "pixel10a-ota-channel.json", "signing"]) {
        fs.cpSync(path.join(templateRoot, "apps/app/aosp", file), path.join(aosp, file), { recursive: true });
      }
      const git = (...args: string[]) => execFileSync("git", ["-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false",
        "-c", "user.name=Pixel fixture", "-c", "user.email=pixel@example.invalid", ...args], { cwd: root, encoding: "utf8" }).trim();
      const commit = (message: string) => {
        git("add", "apps", "eliza.lock.json");
        git("commit", "--quiet", "-m", message);
        return git("rev-parse", "HEAD");
      };
      git("init", "--quiet");
      fs.writeFileSync(path.join(root, "eliza.lock.json"), JSON.stringify({ commit: "a".repeat(40) }));
      const lab = path.join(aosp, "pixel10a-qualification.json");
      fs.writeFileSync(lab, JSON.stringify({ url: "https://enrolled.example.invalid/" }));
      const tool = commit("Enrolled signer");
      const productSdk = "b".repeat(40);
      fs.writeFileSync(path.join(root, "eliza.lock.json"), JSON.stringify({ commit: productSdk }));
      const signerFile = path.join(aosp, "signing/release-signer.json");
      const signer = JSON.parse(fs.readFileSync(signerFile, "utf8")) as { readonly signerSha256: string };
      fs.writeFileSync(signerFile, JSON.stringify({ ...signer, lastRelease: { versionCode: 1400 } }));
      const product = commit("Product SDK and recorded launcher floor");
      const channelFile = path.join(aosp, "pixel10a-ota-channel.json");
      const releaseFile = path.join(aosp, "pixel10a-release.json");
      const productFile = path.join(aosp, "pixel10a.json");
      const channelData = JSON.parse(fs.readFileSync(channelFile, "utf8")) as Record<string, unknown>;
      const releaseData = JSON.parse(fs.readFileSync(releaseFile, "utf8")) as Record<string, unknown>;
      const productData = JSON.parse(fs.readFileSync(productFile, "utf8")) as Record<string, unknown>;
      fs.writeFileSync(path.join(aosp, "pilot-system-update-enrollment.json"), JSON.stringify({ updated: true }));
      fs.writeFileSync(releaseFile, JSON.stringify({ ...releaseData, releaseQualified: true, deviceAcceptanceVerified: true }));
      fs.writeFileSync(channelFile, JSON.stringify({
        ...channelData,
        drills: { signedUpdate: "passed", interruptedUpdate: "passed", compatibleRollback: "passed", stockRecovery: "passed" },
      }));
      const metadataOnly = commit("Non-key metadata and unused pilot enrollment update");
      git("switch", "--quiet", "--detach", product);
      fs.writeFileSync(path.join(aosp, "signing/release-signer.json"), JSON.stringify({ signerSha256: "c".repeat(64) }));
      const otherKey = commit("Different release certificate");
      git("switch", "--quiet", "--detach", product);
      fs.writeFileSync(channelFile, "{}");
      const otherChannel = commit("Different OTA policy");
      git("switch", "--quiet", "--detach", product);
      fs.writeFileSync(productFile, JSON.stringify({ ...productData, releaseConfig: "other" }));
      const otherBoard = commit("Different board releaseConfig");
      git("switch", "--quiet", "--detach", product);
      fs.writeFileSync(releaseFile, JSON.stringify({
        ...releaseData,
        sourceLock: { ...(releaseData.sourceLock as Record<string, unknown>), sha256: "f".repeat(64) },
      }));
      const otherSourceLock = commit("Different source lock SHA-256");
      git("switch", "--quiet", "--detach", product);
      fs.writeFileSync(path.join(aosp, "pixel10a-enrollment.json"), JSON.stringify({
        schema: 1, sourceLockSha256: "a".repeat(64), productMakefileSha256: "b".repeat(64),
      }));
      const addedEnrollment = commit("Added fleet enrollment without signer bake");
      git("switch", "--quiet", "--detach", product);
      fs.writeFileSync(lab, JSON.stringify({ url: "https://other.example.invalid/" }));
      const otherLab = commit("Different qualification feed");
      git("switch", "--quiet", "--detach", tool);
      const vm = path.join(templateRoot, ".github/actions/pixel-vm");
      const env = {
        ...process.env, PATH: bin + path.delimiter + process.env.PATH, RUNNER_TEMP: root, GITHUB_ENV: path.join(root, "env"),
        PIXEL_RELEASE_IMAGE: "https://www.googleapis.com/compute/v1/projects/alpha-aosp-lab-20261024/global/images/alpha-pixel-signer-" + tool,
        PIXEL_RELEASE_IMAGE_ID: "102", BUILDER_IMAGE_ID: "101", RESOLVED_IMAGE_ID: "101", TOOL_COMMIT: tool,
        PIXEL_SOURCE: product, GITHUB_SHA: product, PIXEL_PURPOSE: "release", PIXEL_ROLE: "sign", PIXEL_ATTEMPT: "1",
        GITHUB_RUN_ID: "42", GITHUB_RUN_ATTEMPT: "2", LAUNCHER_SHA: "d".repeat(64), BUILD_SHA: "e".repeat(64),
      };
      const run = (script: string, args: string[], extra: Record<string, string> = {}, input = "") =>
        execFileSync("bash", [path.join(vm, script), ...args], { cwd: root, env: { ...env, ...extra }, input, stdio: "pipe", timeout: 12_000 });
      run("signer.sh", [], { PIXEL_PURPOSE: "qualification" });
      run("signer.sh", [], { PIXEL_SOURCE: metadataOnly, GITHUB_SHA: metadataOnly });
      run("signer.sh", []);
      expect(JSON.parse(fs.readFileSync(path.join(root, "pixel-signer.json"), "utf8"))).toEqual({
        toolCommit: tool, productSdk, builderImageId: "101", signerImageId: "102",
      });
      const refused: Record<string, string>[] = [
        { PIXEL_OTA: "arbitrary-source" }, { PIXEL_OTA: "field", PIXEL_NATIVE_UI: "true" },
        { PIXEL_OTA: "original-v1508-v1532", PIXEL_PURPOSE: "qualification" },
        { PIXEL_SOURCE: otherKey, GITHUB_SHA: otherKey }, { PIXEL_SOURCE: otherChannel, GITHUB_SHA: otherChannel },
        { PIXEL_SOURCE: otherBoard, GITHUB_SHA: otherBoard }, { PIXEL_SOURCE: otherSourceLock, GITHUB_SHA: otherSourceLock },
        { PIXEL_SOURCE: addedEnrollment, GITHUB_SHA: addedEnrollment },
        { PIXEL_SOURCE: product, GITHUB_SHA: tool }, { PIXEL_PURPOSE: "other" },
        { PIXEL_PURPOSE: "qualification", PIXEL_SOURCE: otherLab, GITHUB_SHA: otherLab },
        { BUILDER_IMAGE_ID: "102", RESOLVED_IMAGE_ID: "102" }, { RESOLVED_IMAGE_ID: "999" },
      ];
      for (const denied of refused) expect(() => run("signer.sh", [], denied)).toThrow();

      git("switch", "--quiet", "--detach", addedEnrollment);
      const enrolledTool = addedEnrollment;
      fs.writeFileSync(path.join(aosp, "pixel10a-enrollment.json"), JSON.stringify({
        schema: 1, sourceLockSha256: "a".repeat(64), productMakefileSha256: "b".repeat(64),
        evidence: { drill: { file: "aosp/release-evidence/new.json", sha256: "9".repeat(64) } },
      }));
      const enrolledEvidenceUpdate = commit("Non-key enrollment drill metadata update");
      git("switch", "--quiet", "--detach", enrolledTool);
      fs.writeFileSync(path.join(aosp, "pixel10a-enrollment.json"), JSON.stringify({
        schema: 1, sourceLockSha256: "a".repeat(64), productMakefileSha256: "c".repeat(64),
      }));
      const enrolledMakefileTamper = commit("Tampered enrollment productMakefileSha256");
      git("switch", "--quiet", "--detach", enrolledTool);
      fs.writeFileSync(path.join(aosp, "pixel10a-enrollment.json"), JSON.stringify({
        schema: 1, sourceLockSha256: "a".repeat(64), productMakefileSha256: "b".repeat(64),
        manifestUrl: "https://evil.example.invalid/feed.json",
      }));
      const enrolledChannelTamper = commit("Injected enrollment manifestUrl override");
      git("switch", "--quiet", "--detach", enrolledTool);
      const enrolledEnv = {
        TOOL_COMMIT: enrolledTool,
        PIXEL_RELEASE_IMAGE: "https://www.googleapis.com/compute/v1/projects/alpha-aosp-lab-20261024/global/images/alpha-pixel-signer-" + enrolledTool,
      };
      run("signer.sh", [], { ...enrolledEnv, PIXEL_SOURCE: enrolledEvidenceUpdate, GITHUB_SHA: enrolledEvidenceUpdate });
      for (const tampered of [enrolledMakefileTamper, enrolledChannelTamper]) {
        expect(() => run("signer.sh", [], { ...enrolledEnv, PIXEL_SOURCE: tampered, GITHUB_SHA: tampered })).toThrow();
      }
      git("switch", "--quiet", "--detach", tool);

      fs.writeFileSync(path.join(bin, "gcloud"), `#!/bin/sh
case "$2 $3" in
  'images describe') echo 102 ;;
  'instances create') printf '%s\\n' "$@" > "$RUNNER_TEMP/instance" ;;
  'disks describe') printf '%s\\n' "$TEST_BOOT_ID" ;;
  *) exit 2 ;;
esac
`, { mode: 0o700 });
      expect(() => run("transport.sh", ["create"], { TEST_BOOT_ID: "999" })).toThrow();
      run("transport.sh", ["create"], { TEST_BOOT_ID: "102" });
      const instance = fs.readFileSync(path.join(root, "instance"), "utf8").trim().split("\n");
      expect(instance).toEqual(expect.arrayContaining(["--image=alpha-pixel-signer-" + tool,
        "--machine-type=n2-highmem-64", "--min-cpu-platform=Intel Ice Lake", "--boot-disk-size=1500GB", "--boot-disk-type=pd-ssd",
        "--service-account=alpha-pixel-sign@alpha-aosp-lab-20261024.iam.gserviceaccount.com", "--no-address"]));

      fs.writeFileSync(path.join(bin, "ssh"), `#!/usr/bin/env python3
import os, select, sys, time
from pathlib import Path
root = Path(os.environ["RUNNER_TEMP"])
request = sys.argv[-1]
if "guest.sh build " in request:
    (root / "build-cmd").write_text(request)
    sys.exit(0)
if "guest.sh sign " in request:
    (root / "sign-cmd").write_text(request)
    if os.environ["TEST_GUEST"] == "reject":
        if select.select([sys.stdin], [], [], 0.15)[0]:
            (root / "received").write_bytes(sys.stdin.buffer.readline())
        (root / "refused").touch()
        sys.exit(13)
    (root / "ready").touch()
    payload = sys.stdin.buffer.read()
    (root / "received").write_bytes(payload)
    sys.exit(0 if (root / "acknowledged").is_file() else 19)
if request == "sudo -n test -f /srv/alpha-release/keys-ready":
    while not any((root / f).exists() for f in ("refused", "ready")):
        time.sleep(0.005)
    if (root / "refused").exists(): sys.exit(1)
    (root / "acknowledged").touch()
    sys.exit(0)
sys.exit(2)
`, { mode: 0o700 });
      fs.writeFileSync(path.join(root, "pixel-sign/user"), "operator\n");
      const sentinel = "synthetic signing envelope\n";
      expect(() => run("transport.sh", ["create"], { TEST_BOOT_ID: "102", GITHUB_RUN_ATTEMPT: "" })).toThrow();
      expect(() => run("transport.sh", ["create"], { TEST_BOOT_ID: "102", PIXEL_ATTEMPT: "2", GITHUB_RUN_ATTEMPT: "1" })).toThrow();
      for (const attempt of ["1", "2"]) {
        const runner = path.join(root, "build-" + attempt);
        const compiler = { PIXEL_ROLE: "build", GITHUB_RUN_ATTEMPT: attempt, RUNNER_TEMP: runner, GITHUB_OUTPUT: path.join(runner, "output"), TEST_BOOT_ID: "102" };
        run("transport.sh", ["create"], compiler);
        const buildInstance = fs.readFileSync(path.join(runner, "instance"), "utf8").trim().split("\n");
        expect(buildInstance).toEqual(expect.arrayContaining(["--machine-type=n2-highmem-80", "--min-cpu-platform=Intel Ice Lake", "--boot-disk-size=1500GB", "--boot-disk-type=pd-ssd"]));
        fs.writeFileSync(path.join(runner, "pixel-build/user"), "operator\n");
        run("transport.sh", ["build"], compiler);
        const buildArgs = fs.readFileSync(path.join(runner, "build-cmd"), "utf8").split("guest.sh build ")[1]?.split(" ");
        expect(buildArgs).toEqual([product, "42", "1", "release", ...(attempt === "2" ? ["--job-attempt", "2"] : [])]);
        expect(() => run("transport.sh", ["sign"], { ...compiler, TEST_GUEST: "reject" }, sentinel)).toThrow();
      }
      expect(() => run("transport.sh", ["sign"], { TEST_GUEST: "reject" }, sentinel)).toThrow();
      expect(fs.existsSync(path.join(root, "received"))).toBe(false);
      expect(fs.existsSync(path.join(root, "pixel-sign/key-pipe"))).toBe(false);
      fs.unlinkSync(path.join(root, "refused"));
      run("transport.sh", ["sign"], { TEST_GUEST: "ready" }, sentinel);
      expect(fs.readFileSync(path.join(root, "sign-cmd"), "utf8")).toContain(`guest.sh sign ${product} 42 1 ${"e".repeat(64)} ${"d".repeat(64)} release ${product} 2`);
      expect(fs.readFileSync(path.join(root, "received"), "utf8")).toBe(sentinel);
      expect(fs.existsSync(path.join(root, "pixel-sign/key-pipe"))).toBe(false);
    } finally {
      fs.rmSync(root, { recursive: true, force: true });
    }
  }, 20_000);

  const macPermissions = {
    "VENDOR/etc/selinux/vendor_mac_permissions.xml": "a".repeat(64),
    "SYSTEM/etc/selinux/plat_mac_permissions.xml": "b".repeat(64),
  };
  const fleetCertificate = "66046a0729fe8d14b9bb53051b2225b396f7bcb07b2a757eac6fc799b1aee11e";
  const fleetReceipt = {
    schema: 1, outcome: "EnrollmentWritten", product: "alpha_stallion_phone", device: "stallion",
    manifestUrl: stableOsManifest, hosts: stableOsHosts, otaCertificateSha256: fleetCertificate,
  };
  const retainedUpdater = (targetFilesSha256: string, apk: { object: string; bucket: string; generation: string; bytes: number; sha256: string }) => ({
    packageName: "ai.eliza.systemupdater", versionCode: 123456, signerSha256: "4".repeat(64), targetFilesSha256, apk,
  });
  const finalImagePolicy = (files: { targetFiles: { sha256: string }; image: { sha256: string }; ota: { sha256: string }; record: { sha256: string } }) => ({
    schema: 1, policyCount: 2, targetFilesSha256: files.targetFiles.sha256, factorySha256: files.image.sha256, otaSha256: files.ota.sha256,
    releaseRecordSha256: files.record.sha256, macPermissionsSha256: createHash("sha256").update(JSON.stringify({
      "SYSTEM/etc/selinux/plat_mac_permissions.xml": macPermissions["SYSTEM/etc/selinux/plat_mac_permissions.xml"],
      "VENDOR/etc/selinux/vendor_mac_permissions.xml": macPermissions["VENDOR/etc/selinux/vendor_mac_permissions.xml"],
    })).digest("hex"),
  });

  let pixelFixtureActive = false;
  const usePixelReleaseFixture = (dir: string, storageToken: string) => {
    if (pixelFixtureActive) throw new Error("A Pixel release fixture is still active");
    const fakeGh = path.resolve(import.meta.dirname, "fakes/pixel_bundle_github.py");
    fs.writeFileSync(path.join(dir, "gh"), '#!/bin/sh\nexec python3 -I -S "$BUNDLE_TEST_GH_CLI" "$@"\n', { mode: 0o700 });
    vi.stubEnv("BUNDLE_TEST_GITHUB", dir);
    vi.stubEnv("BUNDLE_TEST_GH_CLI", fakeGh);
    vi.stubEnv("PATH", dir + path.delimiter + process.env.PATH);
    vi.stubEnv("PIXEL_STORAGE_TOKEN", storageToken);

    let markRestored!: () => void;
    const environmentRestored = new Promise<void>((resolve) => { markRestored = resolve; });
    onTestFinished(() => environmentRestored, 180_000);
    pixelFixtureActive = true;
    return () => {
      try {
        vi.unstubAllGlobals();
        vi.unstubAllEnvs();
        fs.rmSync(dir, { recursive: true, force: true });
      } finally {
        pixelFixtureActive = false;
        markRestored();
      }
    };
  };

  test('Refuses overlapping Pixel publication fixtures before replacing the active GitHub environment (spec/release/os.md, "Story: Publish a signed OS update")', () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-pixel-overlap-"));
    const cleanup = usePixelReleaseFixture(dir, "first");
    try {
      const next = path.join(dir, "next");
      fs.mkdirSync(next);
      expect(() => usePixelReleaseFixture(next, "second")()).toThrow("A Pixel release fixture is still active");
      expect(fs.existsSync(path.join(next, "gh"))).toBe(false);
      expect(process.env.BUNDLE_TEST_GITHUB).toBe(dir);
      expect(process.env.PIXEL_STORAGE_TOKEN).toBe("first");
    } finally {
      cleanup();
    }
  });

  test('Download the published launcher and signed Pixel for a green source, then publish a later OS using that launcher (spec/release/os.md, "Story: Publish a signed OS update")', async () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-pixel-download-"));
    const source = "a".repeat(40), pixel = "c".repeat(40), sdk = "d".repeat(40), inventory = "b".repeat(64);
    const digest = (bytes: Buffer) => createHash("sha256").update(bytes).digest("hex");
    const owner = { id: 1396333361 };
    const base = { repository: owner, head_repository: owner, head_branch: "main", event: "push", status: "completed", conclusion: "success", run_attempt: 1 };
    const marker = Buffer.from(JSON.stringify({ schema: "alpha-release-source/v1", version: 1009, sourceSha: source, pushRun: "12", pushAttempt: 1, ciRun: "41", ciAttempt: 1 }) + "\n");
    const githubFile = path.join(dir, "github.json");
    const githubState = () => JSON.parse(fs.readFileSync(githubFile, "utf8")) as {
      writes: string[]; releases: { id: number; draft: boolean; tag_name: string; assets: { id: number; name: string }[] }[];
      runs: { id: number; conclusion: string }[];
    };
    const put = (name: string, data: unknown) => fs.writeFileSync(path.join(dir, name), JSON.stringify(data));
    const objects = new Map<string, Buffer>();
    const apk = Buffer.from("voice-qualified APK"), avb = Buffer.from("enrolled public key"), ota = Buffer.from("preserving OTA");
    const stored = (object: string, data: Buffer) => { objects.set(object, data); return { bucket: "alpha-aosp-lab-20261024-private-apks",
      object, generation: "77", bytes: data.length, sha256: digest(data) }; };
    const delivery = { ...stored("delivered/31-1/alpha-phone-1009.apk", apk), number: 1009, public: false };
    const prepare = (run: string, options: { purpose?: "qualification"; buildAttempt?: string; signAttempt?: string } = {}) => {
      const { purpose, buildAttempt, signAttempt } = options;
      const buildNumber = "alpha." + run + ".1";
      const shared = { run, attempt: "1", commit: pixel, sdkCommit: sdk, buildNumber, purpose };
      const targetFiles = stored(pixelObjectPrefix("release", run, "1", buildAttempt ?? "1") + "/build/target-files.zip", Buffer.from("unsigned target files " + run));
      const enrollment = { qualificationSha256: "f".repeat(64), receipt: stored(pixelObjectPrefix("release", run, "1", buildAttempt ?? "1") + "/build/enrollment.json", Buffer.from(JSON.stringify(fleetReceipt))) };
      const build = { ...shared, enrollment, ...(buildAttempt ? { buildAttempt } : {}), schema: "alpha-pixel-build/v1", launcherSha256: digest(apk), sourceLockSha256: inventory,
        targetFiles, inputDefaultsTargetFilesSha256: targetFiles.sha256 };
      const fingerprint = "Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/" + buildNumber + ":user/release-keys";
      const objectAttempt = signAttempt ?? "1";
      const prefix = pixelObjectPrefix("release", run, "1", objectAttempt) + "/sign/";
      const key = pixelOtaAttemptKey(run, "1", objectAttempt);
      const files = { targetFiles: stored(prefix + "signed-target-files.zip", Buffer.from("signed target files " + run)),
        image: stored(prefix + "fastboot-image.zip", Buffer.from("signed fastboot image " + run)),
        record: stored(prefix + "release-record.json", Buffer.from(JSON.stringify({ build: { fingerprint }, macPermissions, certificates: { releasekey: fleetCertificate, platform: "4".repeat(64) }, inputs: { unsignedTargetFilesSha256: targetFiles.sha256 } }))),
        avb: stored(prefix + "avb_pkmd.bin", avb), ota: stored("signed/os-ota/" + digest(ota) + "/" + key + "/ota.zip", ota) };
      const signed = { ...shared, enrollment, ...(signAttempt ? { buildAttempt: buildAttempt ?? "1", signAttempt } : {}), schema: "alpha-pixel-signing/v1", fingerprint,
        launcherSha256: digest(apk), ...files, finalImagePolicy: finalImagePolicy(files),
        systemUpdater: retainedUpdater(files.targetFiles.sha256, stored(prefix + "system-updater.apk", Buffer.from("field updater"))) };
      put("pins.json", { run, attempt: "1", signAttempt: signAttempt ?? "2", launcher: source, source: pixel, sdk, inventory, avb: digest(avb), otaObject: signed.ota.object, otaGeneration: "77" });
      put("manifest.json", { schema: 1, product: "alpha_stallion_phone", device: "stallion", sizeBytes: ota.length, sha256: digest(ota), buildFingerprint: fingerprint,
        url: "https://github.com/AlphaPhone/alpha/releases/download/os-pilot/approved.zip" });
      put("build-receipt.json", build); put("sign-receipt.json", signed); put("private-storage-receipt.json", delivery);
      return { signed, build };
    };
    const cleanup = usePixelReleaseFixture(dir, "fixture");
    try {
      fs.writeFileSync(path.join(dir, "10"), marker);
      put("github.json", { last: 10, writes: [], releases: [{ id: 1, draft: true, target_commitish: source, tag_name: "alpha-v1009",
        assets: [{ id: 10, name: "alpha-release-source.json", state: "uploaded", size: marker.length, digest: "sha256:" + digest(marker) }] }],
        runs: [{ ...base, id: 12, run_number: 9, path: ".github/workflows/release.yml", head_sha: source },
          { ...base, id: 41, path: ".github/workflows/ci.yml", head_sha: source }, { ...base, id: 42, path: ".github/workflows/ci.yml", head_sha: pixel }] });
      const start = "2026-12-03T19:13:05Z", end = "2026-12-03T19:55:23Z", beforeStart = "2026-12-03T19:08:40Z";
      const signJob = (download: string, upload: string) => put("sign-job.json", {
        id: 88, run_id: 77, head_sha: pixel, started_at: start, completed_at: end,
        steps: [`download-artifact@${download}`, `download-artifact@${download}`, `upload-artifact@${upload}`]
          .map((action, i) => ({ number: i + 1, status: "completed", conclusion: "success", name: "Run actions/" + action })),
      });
      signJob("634f93cb2916e3fdff6788551b99b062d0335ce0", "330a01c490aca151604b8cf639adc76d48f6c5d4");
      const artifact = (kind: string, id: number, created_at: string) => ({ id, name: "pixel-" + kind + "-1", created_at,
        digest: "sha256:" + digest(Buffer.from(String(id))), size_in_bytes: 90, expired: false,
        workflow_run: { id: 77, head_sha: pixel, head_branch: "main", repository_id: owner.id, head_repository_id: owner.id } });
      const input = artifact("build", 42, beforeStart), delivered = artifact("delivery", 41, beforeStart), signedReceipt = artifact("sign", 45, end);
      const suiteArtifact = { ...artifact("suite", 43, beforeStart), size_in_bytes: 600_000_000 };
      const receipts = (rows: (typeof input)[]) => put("artifacts.json", [{ artifacts: rows }]);
      const select = (kind: string): unknown => {
        const chosen = parseJson(execFileSync("python3", [path.join(templateRoot, "scripts/ci/app_update_producer.py"),
          "launcher-pixel-receipt-artifact", dir, kind, "1"], { encoding: "utf8", stdio: "pipe" }));
        return typeof chosen === "object" && chosen !== null && "id" in chosen ? chosen.id : undefined;
      };
      receipts([input, delivered, suiteArtifact, signedReceipt]);
      expect([select("build"), select("delivery"), select("suite"), select("sign")]).toEqual([42, 41, 43, 45]);
      receipts([{ ...input, size_in_bytes: 2_000_000 }, delivered, suiteArtifact, signedReceipt]);
      expect(() => select("build")).toThrow();
      receipts([input, delivered, signedReceipt]);
      const previousSign = artifact("sign", 44, beforeStart);
      const stale = [artifact("build", 40, beforeStart), artifact("delivery", 39, beforeStart), previousSign];
      receipts([...stale, input, delivered, signedReceipt]);
      expect(() => select("sign")).toThrow();
      for (const [step, item] of [delivered, input].entries()) {
        fs.writeFileSync(path.join(dir, `job-88-step-${step + 1}.log`), [
          `${start} - ${item.name} (ID: ${item.id}, Size: 90, Expected Digest: ${item.digest})`,
          `${start} SHA256 digest of downloaded artifact is ${item.digest.slice(7)}`,
        ].join("\n"));
      }
      const uploadStep = path.join(dir, "job-88-step-3.log");
      const zipUploadLog = `${end} SHA256 digest of uploaded artifact zip is ${signedReceipt.digest.slice(7)}\n${end} Artifact pixel-sign-1.zip successfully finalized. Artifact ID ${signedReceipt.id}\n`;
      fs.writeFileSync(uploadStep, zipUploadLog);
      expect([select("build"), select("delivery"), select("sign")]).toEqual([42, 41, 45]);
      const uploadLog = `${end} SHA256 digest of uploaded artifact is ${signedReceipt.digest.slice(7)}\n${end} Artifact pixel-sign-1 successfully finalized. Artifact ID ${signedReceipt.id}\n`;
      signJob("a".repeat(40), "v7");
      fs.writeFileSync(uploadStep, uploadLog);
      expect(() => select("build")).toThrow();
      expect(() => select("sign")).toThrow();
      signJob("9000827ccba6bdab643e8b6fd33ac0654aef8333", "cf430e030ddbb5b0abf93d22962f4752f3646cd9");
      fs.writeFileSync(uploadStep, uploadLog.replace("pixel-sign-1 ", "pixel-sign-1.zip "));
      expect(() => select("sign")).toThrow();
      fs.writeFileSync(uploadStep, uploadLog);
      expect([select("build"), select("delivery"), select("sign")]).toEqual([42, 41, 45]);
      const readStep = path.join(dir, "job-88-step-2.log");
      fs.appendFileSync(readStep, `\n${start} SHA256 digest of downloaded artifact is ${previousSign.digest.slice(7)}`);
      expect(() => select("build")).toThrow();
      fs.writeFileSync(uploadStep, uploadLog + uploadLog);
      expect(() => select("sign")).toThrow();
      fs.writeFileSync(uploadStep, uploadLog);
      receipts([...stale, input, delivered, { ...signedReceipt, digest: previousSign.digest }]);
      expect(() => select("sign")).toThrow();
      receipts([...stale, input, delivered, { ...signedReceipt, expired: true }]);
      expect(() => select("sign")).toThrow();
      receipts([{ ...input, workflow_run: { ...input.workflow_run, head_sha: source } }]);
      expect(() => select("build")).toThrow();
      const downloaded: string[] = [];
      let onObject: (() => void) | undefined;
      vi.stubGlobal("fetch", (target: string | URL, options: RequestInit) => {
        const url = new URL(target);
        if (url.hostname === "storage.googleapis.com") {
          if (decodeURIComponent(url.pathname).includes("/pixel-stable-publications/v1/")) return new Response(null, { status: 404 });
          onObject?.(); onObject = undefined;
          expect(options.headers).toEqual({ authorization: "Bearer fixture" });
          expect(url.searchParams.get("generation")).toBe("77");
          const data = objects.get(decodeURIComponent(url.pathname.split("/o/")[1]));
          if (!data) return new Response(null, { status: 404 });
          return new Response(new Uint8Array(data));
        }
        expect(url.hostname).toBe("github.com"); expect(options.headers).toBeUndefined();
        const [tag, name] = url.pathname.split("/").slice(-2);
        if (tag === "os-pilot" && name === "approved.zip") return new Response(new Uint8Array(ota));
        const asset = githubState().releases.find(r => r.tag_name === tag && !r.draft)?.assets.find(a => a.name === name);
        if (!asset) return new Response(null, { status: 404 });
        downloaded.push(name);
        return new Response(new Uint8Array(fs.readFileSync(path.join(dir, String(asset.id)))));
      });
      const execute = async (...flags: string[]) => {
        const io = createRecorder();
        const code = await runCli({ argv: ["pixel-bundle", "--receipts", dir, "--manifest", path.join(dir, "manifest.json"), "--json", ...flags],
          commands, cwd: dir, rootDir: path.resolve(import.meta.dirname, "../../.."), io: io.io });
        return { code, message: io.err() + io.out() };
      };
      prepare("77", { purpose: "qualification" });
      expect((await execute("--check")).message).toContain("Different Pixel production attempt");
      const { signed: retriedSigned, build: retriedBuild } = prepare("77", { buildAttempt: "2", signAttempt: "3" });
      expect((await execute("--check")).code).toBe(0);
      put("sign-receipt.json", { ...retriedSigned, systemUpdater: undefined });
      expect((await execute("--check")).message).toContain("Missing retained system updater");
      put("sign-receipt.json", { ...retriedSigned, systemUpdater: { ...retriedSigned.systemUpdater, targetFilesSha256: "0".repeat(64) } });
      expect((await execute("--check")).message).toContain("retained updater differs");
      put("sign-receipt.json", { ...retriedSigned, signAttempt: "2" });
      expect((await execute("--check")).message).toContain("Different Pixel production attempt");
      put("sign-receipt.json", { ...retriedSigned, buildAttempt: "1" });
      expect((await execute("--check")).message).toContain("Different Pixel production attempt");
      put("build-receipt.json", { ...retriedBuild, buildAttempt: "4" });
      put("sign-receipt.json", { ...retriedSigned, buildAttempt: "4" });
      expect((await execute("--check")).message).toContain("Different Pixel production attempt");
      put("build-receipt.json", retriedBuild);
      put("sign-receipt.json", { ...retriedSigned, image: { ...retriedSigned.image, object: "pixel-builds/77/1/sign/fastboot-image.zip" } });
      expect((await execute("--check")).message).toContain("Unexpected production object");
      put("sign-receipt.json", { ...retriedSigned, record: { ...retriedSigned.record, object: "pixel-builds/other/sign/release-record.json" } });
      expect((await execute("--check")).message).toContain("Unexpected production object");
      put("sign-receipt.json", { ...retriedSigned, ota: { ...retriedSigned.ota, object: "signed/os-ota/" + digest(ota) + "/" + pixelOtaAttemptKey("77", "1", "1") + "/ota.zip" } });
      expect((await execute("--check")).message).toContain("Unexpected production object");
      const { signed, build } = prepare("77");
      const stableManifest = JSON.parse(fs.readFileSync(path.join(dir, "manifest.json"), "utf8")) as { url: string };
      expect((await execute("--stable-ota", path.join(dir, "ota.zip"))).message).toContain("Stable publication needs the protected signed Pixel release record");
      put("manifest.json", { ...stableManifest, url: stableManifest.url.replace("/os-pilot/", "/os-stable/") });
      expect((await execute()).message).toContain("Stable production publication requires --stable-ota");
      expect((await execute("--stable-ota", path.join(dir, "ota.zip"))).message).toContain("Expected a release record");
      expect(githubState().writes).toEqual([]);
      prepare("77");
      const manifest = JSON.parse(fs.readFileSync(path.join(dir, "manifest.json"), "utf8")) as { sizeBytes: number };
      for (const bytes of [2 ** 31 - 1, 2 ** 31]) {
        put("manifest.json", { ...manifest, sizeBytes: bytes });
        put("sign-receipt.json", { ...signed, ota: { ...signed.ota, bytes } });
        const checked = await execute("--check");
        expect(checked.code, checked.message).toBe(bytes < 2 ** 31 ? 0 : 1);
      }
      prepare("77");
      put("build-receipt.json", { ...build, launcherSha256: "f".repeat(64) });
      expect((await execute("--check")).message).toContain("Different admitted source or launcher");
      const headlessCoreSha = digest(Buffer.from("headless-core-apk"));
      const suiteChecksums = `${headlessCoreSha}  alpha-core-headless-release.apk\n` +
        PIXEL_NATIVE_SUITE_ENTRIES.map(({ signedAsset }) => `${digest(Buffer.from(signedAsset))}  ${signedAsset}\n`).join("");
      const suiteChecksumsSha256 = digest(Buffer.from(suiteChecksums));
      const suiteManifestSha256 = digest(Buffer.from("staged suite"));
      put("build-receipt.json", { ...build, nativeUi: true, launcherSha256: headlessCoreSha, suiteChecksums, suiteManifestSha256 });
      put("sign-receipt.json", { ...signed, launcherSha256: headlessCoreSha, suiteChecksumsSha256, suiteManifestSha256 });
      expect((await execute("--check")).message).toContain("Different admitted source or launcher");
      const { signerSha256 } = parseJsonObject(fs.readFileSync(path.join(templateRoot, "apps/app/aosp/signing/release-signer.json"), "utf8"));
      expect(signerSha256).toMatch(/^[0-9a-f]{64}$/);
      put("suite-receipt.json", {
        schema: "alpha-pixel-suite/v1", run: "48099492775", attempt: "1", sourceSha: pixel,
        versionCode: "1009", headlessCoreApk: "alpha-core-headless-release.apk",
        signerSha256,
        headlessCoreSha256: headlessCoreSha, apkCount: 22, suiteChecksumsSha256,
      });
      expect((await execute("--check")).code).toBe(0);
      fs.unlinkSync(path.join(dir, "suite-receipt.json"));
      put("build-receipt.json", build); put("sign-receipt.json", { ...signed, image: { ...signed.image, object: "pixel-qualification/77/1/sign/fastboot-image.zip" } });
      expect((await execute("--check")).message).toContain("Unexpected production object");
      prepare("77");
      const red = githubState(); red.runs[2].conclusion = "failure"; put("github.json", red);
      expect((await execute("--check")).message).toContain("No successful main push CI");
      red.runs[2].conclusion = "success"; put("github.json", red);
      expect((await execute("--check")).code).toBe(0);
      const unexpected = githubState();
      put("github.json", { ...unexpected, releases: [...unexpected.releases, { ...unexpected.releases[0], id: 55 }] });
      expect((await execute("--check")).message).toContain("More than one release");
      put("github.json", { ...unexpected, releaseOverride: { tag_name: "another-tag" } });
      expect((await execute("--check")).message).toContain("another release identity");
      put("github.json", { ...unexpected, releases: unexpected.releases.map(r => ({ ...r, assets: [...r.assets,
        { id: 99, name: "alpha-phone-1009.apk", size: 7, state: "uploaded", digest: "sha256:" + digest(apk) }] })) });
      expect((await execute("--check")).message).toContain("Conflicting release asset");
      put("github.json", unexpected);
      expect(githubState().writes).toEqual([]);
      const selected = unexpected.releases[0];
      onObject = () => put("github.json", { ...unexpected, releases: [
        { ...selected, tag_name: "moved-draft" }, { ...selected, id: 55, assets: [] },
      ] });
      expect((await execute()).code).toBe(1);
      expect(githubState().writes).toEqual([]);
      put("github.json", unexpected);
      fs.writeFileSync(path.join(dir, "interrupt-avb_pkmd.bin"), "");
      expect((await execute()).code).toBe(1);
      expect(githubState().releases[0].draft).toBe(true);
      fs.writeFileSync(path.join(dir, "publish-on-index-upload"), "");
      expect((await execute()).code).toBe(0);
      const first = githubState(), before = [...first.writes];
      expect(before.filter(x => x.startsWith("recover:"))).toEqual(["recover:avb_pkmd.bin"]);
      expect(before).not.toContain("publish:alpha-v1009");
      expect(downloaded.sort()).toEqual(["alpha-phone-1009.apk", "alpha-pixel10a-alpha.77.1-fastboot.zip", "alpha-release-bundle.json", "alpha-release-source.json", "avb_pkmd.bin", "release-record.json"]);
      expect((await execute()).code).toBe(0);
      expect(githubState().writes).toEqual(before);
      put("github.json", { ...first, releases: first.releases.map(release => ({
        ...release, assets: release.assets.filter(asset => asset.name !== "release-record.json"),
      })) });
      expect((await execute()).message).toContain("Incomplete public release");
      expect(githubState().writes).toEqual(before);
      put("github.json", first);
      prepare("78", { buildAttempt: "2", signAttempt: "3" });
      expect((await execute()).code).toBe(0);
      const final = githubState();
      expect(final.releases.map(r => [r.tag_name, r.draft])).toEqual([["alpha-v1009", false], ["alpha-os-alpha.78.1", false]]);
      expect(final.releases[0].assets).toEqual(first.releases[0].assets);
      expect((await execute()).code).toBe(0);
      expect(githubState().writes).toEqual(final.writes);
      await expect(openStable(templateRoot, pixel)).rejects.toThrow("A versioned Pixel release already exists");
      expect(githubState().writes).toEqual(final.writes);
      const fingerprint = (flavor: string) => "Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/pilot:" + flavor;
      const pilot = (flavor: string) => {
        const pointer = Buffer.from(JSON.stringify({ sha256: digest(ota), buildFingerprint: fingerprint(flavor), product: "alpha_stallion_phone", device: "stallion" }));
        fs.writeFileSync(path.join(dir, "252"), pointer);
        put("github.json", { ...final, writes: [], releases: [{ id: 251, tag_name: "os-pilot", draft: false, target_commitish: source,
          assets: [{ id: 252, name: "alpha-os-update.json", state: "uploaded", size: pointer.length, digest: "sha256:" + digest(pointer) }] }] });
      };
      pilot("user/release-keys");
      await expect(openStable(templateRoot, pixel)).rejects.toThrow("does not identify the test-key pilot");
      expect(githubState().writes).toEqual([]);
      const withdrawnPilot = githubState();
      put("github.json", { ...withdrawnPilot, releases: withdrawnPilot.releases.map(release => ({ ...release, assets: [] })) });
      await expect(openStable(templateRoot, pixel)).rejects.toThrow("no public manifest to verify");
      expect(githubState().writes).toEqual([]);
      pilot("userdebug/test-keys");
      await openStable(templateRoot, pixel);
      expect(githubState().writes).toEqual(["create:os-stable"]);
      const image = Buffer.from("segment and reconstruct the signed image");
      fs.writeFileSync(path.join(dir, "factory"), image);
      const pieces = await bundleParts({ name: "factory", bytes: image.length, sha256: digest(image) }, dir, 16, 9);
      const files = pieces.map(p => fs.readFileSync(path.join(dir, p.name)));
      expect(files.map(digest)).toEqual(pieces.map(p => p.sha256));
      expect(Buffer.concat(files)).toEqual(image);
      const app = path.join(dir, "field-authority/apps/app");
      fs.mkdirSync(path.join(app, "aosp"), { recursive: true });
      fs.copyFileSync(path.resolve(import.meta.dirname, "../../../apps/app/aosp/pixel10a-ota-channel.json"), path.join(app, "aosp/pixel10a-ota-channel.json"));
      const archived = (run: string) => {
        const { build, signed } = prepare(run, { signAttempt: "2" });
        const bytes = Buffer.from("published full OTA " + run);
        const full = stored("signed/os-ota/" + digest(bytes) + "/" + pixelOtaAttemptKey(run, "1", "2") + "/ota.zip", bytes);
        const originalRecord = objects.get(signed.record.object);
        if (!originalRecord) throw new Error("Missing archived fixture release record");
        const record = parseJsonObject(originalRecord.toString());
        Object.assign(record, { product: "alpha_stallion_phone", device: "stallion",
          build: { fingerprint: signed.fingerprint, dateUtc: run },
          artifacts: { signedTargetFiles: { sha256: signed.targetFiles.sha256, sizeBytes: signed.targetFiles.bytes },
            ota: { type: "full", sha256: full.sha256, sizeBytes: full.bytes } } });
        const signedRecord = stored(signed.record.object, Buffer.from(JSON.stringify(record)));
        const signer = { ...signed, controllerCommit: pixel, record: signedRecord, ota: full, finalImagePolicy: finalImagePolicy({ ...signed, record: signedRecord, ota: full }) };
        const row = { version: 1009, commit: pixel, controllerCommit: pixel, signAttempt: "2", timestamp: Number(run), fingerprint: signed.fingerprint,
          publishedBundleSha256: digest(marker), record: signedRecord, targetFiles: signed.targetFiles, ota: full, unsignedTarget: build.targetFiles,
          signReceipt: stored(pixelObjectPrefix("release", run, "1", "2") + "/sign/receipt.json", Buffer.from(JSON.stringify(signer))),
          buildReceipt: stored(pixelObjectPrefix("release", run, "1", "1") + "/build/receipt.json", Buffer.from(JSON.stringify(build))) };
        return { row, publication: { sign: signer, build, delivery,
          manifest: { ...parseJsonObject(fs.readFileSync(path.join(dir, "manifest.json"), "utf8")), sha256: full.sha256, sizeBytes: full.bytes },
          pins: parseJsonObject(fs.readFileSync(path.join(dir, "pins.json"), "utf8")) } };
      };
      const previous = archived("77"), latest = archived("78");
      const hash = latest.row.ota.sha256;
      const ledger = (name: string, body: unknown) => stored("pixel-stable-publications/v1/" + name + ".json", Buffer.from(JSON.stringify(body)));
      const published = { parent: ledger("parent/" + hash, { parent: "genesis" }), next: ledger("next/genesis", { schema: 1, parent: "genesis", publication: latest.publication }),
        published: ledger("published/" + hash, { parent: "genesis" }) };
      const fieldTarget = { ...latest.row, sources: [previous.row.targetFiles.sha256], publication: published };
      const review = (fieldTargets: readonly unknown[]) => {
        fs.writeFileSync(path.join(app, "aosp/pixel10a-bridge-sources.json"), JSON.stringify({ schema: "alpha-pixel-bridge-sources/v1", sources: [previous.row], fieldTargets }));
        return publishedFieldPairs(app, fs.mkdtempSync(path.join(dir, "field-signed-")));
      };
      vi.stubGlobal("fetch", (target: string | URL, options: RequestInit) => {
        const url = new URL(target);
        if (url.hostname === "metadata.google.internal") {
          return Promise.resolve(Response.json({ access_token: "guest" }, { headers: { "metadata-flavor": "Google" } }));
        }
        expect(url.hostname).toBe("storage.googleapis.com");
        expect(options.headers).toEqual({ Authorization: "Bearer guest" });
        expect(url.searchParams.get("generation")).toBe("77");
        const data = objects.get(decodeURIComponent(url.pathname.split("/o/")[1] ?? ""));
        return Promise.resolve(data ? new Response(new Uint8Array(data)) : new Response(null, { status: 404 }));
      });
      await expect(review([])).rejects.toThrow("one reviewed published");
      await expect(review([{ ...fieldTarget, targetFiles: previous.row.targetFiles }])).rejects.toThrow("differs from the original");
      await expect(review([{ ...fieldTarget, publication: { ...published, published: published.parent } }])).rejects.toThrow("expected private release location");
      const eligible = await review([fieldTarget]);
      expect(eligible.pairs.map(({ from, to }) => [from.targets.sha256, to.targets.sha256])).toEqual([[previous.row.targetFiles.sha256, latest.row.targetFiles.sha256]]);
      expect(eligible.signReceipt).toEqual(latest.row.signReceipt);
    } finally {
      cleanup();
    }
  }, 180_000);

  const createStableOtaHarness = (versions: readonly number[]) => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-stable-durable-ota-"));
    const pins = { source: "1".repeat(40), pixel: "2".repeat(40), sdk: "3".repeat(40), inventory: "4".repeat(64) };
    const { source, pixel, sdk, inventory } = pins;
    const digest = (bytes: Buffer) => createHash("sha256").update(bytes).digest("hex");
    const repoRef = { id: 1396333361 };
    const greenRun = (id: number, pathName: string, headSha: string, extra: Record<string, unknown> = {}) => ({
      id, path: pathName, head_sha: headSha, head_branch: "main", event: "push",
      status: "completed", conclusion: "success", run_attempt: 1, repository: repoRef, head_repository: repoRef, ...extra,
    });
    const githubFile = path.join(dir, "github.json");
    type FakeRelease = { id: number; draft: boolean; prerelease?: boolean; target_commitish: string; tag_name: string; assets: { id: number; name: string; state: string; size: number; digest: string | null }[] };
    const readGithub = () => JSON.parse(fs.readFileSync(githubFile, "utf8")) as { last: number; latest?: number; writes: string[]; releases: FakeRelease[]; runs: Record<string, unknown>[] };
    const writeGithub = (state: ReturnType<typeof readGithub>) => fs.writeFileSync(githubFile, JSON.stringify(state));
    const gcs = new Map<string, Buffer>();
    const apk = Buffer.from("signed-launcher-apk"), avb = Buffer.from("enrolled-avb-key");
    const storeGcs = (object: string, data: Buffer) => {
      gcs.set(object, data);
      return { bucket: "alpha-aosp-lab-20261024-private-apks", object, generation: "91", bytes: data.length, sha256: digest(data) };
    };
    const drafts = versions.map((version, index) => {
      const id = index + 1;
      const assetId = 10 + index;
      const pushRun = 12 + index;
      const marker = Buffer.from(JSON.stringify({ schema: "alpha-release-source/v1", version, sourceSha: source, pushRun: String(pushRun), pushAttempt: 1, ciRun: "41", ciAttempt: 1 }) + "\n");
      fs.writeFileSync(path.join(dir, String(assetId)), marker);
      return {
        release: { id, draft: true, target_commitish: source, tag_name: `alpha-v${version}`, assets: [{ id: assetId, name: "alpha-release-source.json", state: "uploaded", size: marker.length, digest: "sha256:" + digest(marker) }] },
        run: greenRun(pushRun, ".github/workflows/release.yml", source, { run_number: version - 1000 }),
      };
    });
    writeGithub({
      last: 20, writes: [], releases: drafts.map(d => d.release),
      runs: [...drafts.map(d => d.run), greenRun(41, ".github/workflows/ci.yml", source), greenRun(42, ".github/workflows/ci.yml", pixel)],
    });
    const cleanup = usePixelReleaseFixture(dir, "durable-fixture");

    let failNextPointerUpload = false;
    let raceBarrier: Promise<void> | undefined;
    let releaseBarrier: (() => void) | undefined;
    let raced = 0;

    const buildCandidate = (version: number, run: string, timestamp: number, otaBytesOverride?: number) => {
      const buildNumber = `alpha.${run}.1`;
      const fingerprint = `Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/${buildNumber}:user/release-keys`;
      const otaBytes = Buffer.from(`signed-whole-ota-${version}-${run}-${timestamp}`);
      const otaSha = digest(otaBytes);
      const prefix = pixelObjectPrefix("release", run, "1", "1") + "/sign/";
      const otaKey = pixelOtaAttemptKey(run, "1", "1");
      const targetFiles = storeGcs(`pixel-builds/${run}/1/build/target-files.zip`, Buffer.from(`unsigned-${run}`));
      const enrollmentFor = (applied: typeof fleetReceipt) => ({
        qualificationSha256: "e".repeat(64), receipt: storeGcs(`pixel-builds/${run}/1/build/enrollment.json`, Buffer.from(JSON.stringify(applied))),
      });
      const enrollment = enrollmentFor(fleetReceipt);
      const signedTargetFiles = storeGcs(prefix + "signed-target-files.zip", Buffer.from(`signed-tf-${run}`));
      const delivery = { ...storeGcs(`delivered/31-1/alpha-phone-${version}.apk`, apk), number: version, public: false };
      const releaseRecord = storeGcs(prefix + "release-record.json", Buffer.from(JSON.stringify({
        macPermissions, certificates: { releasekey: fleetCertificate, platform: "4".repeat(64) }, inputs: { sourceLockSha256: inventory, unsignedTargetFilesSha256: targetFiles.sha256 },
        build: { fingerprint, dateUtc: timestamp },
        artifacts: { signedTargetFiles: { sha256: signedTargetFiles.sha256 }, ota: { sha256: otaSha, sizeBytes: otaBytesOverride ?? otaBytes.length, type: "full" } },
      })));
      const otaStored = { ...storeGcs(`signed/os-ota/${otaSha}/${otaKey}/ota.zip`, otaBytes), bytes: otaBytesOverride ?? otaBytes.length };
      const signedFiles = { targetFiles: signedTargetFiles, image: storeGcs(prefix + "fastboot-image.zip", Buffer.from(`fastboot-${run}`)),
        avb: storeGcs(prefix + "avb_pkmd.bin", avb), record: releaseRecord, ota: otaStored };
      const localOta = path.join(dir, `ota-${run}.zip`);
      fs.writeFileSync(localOta, otaBytes);
      const publication: PixelPublication = {
        pins: { run, attempt: "1", signAttempt: "1", launcher: source, source: pixel, sdk, inventory, avb: digest(avb), otaObject: otaStored.object, otaGeneration: "91" },
        delivery,
        build: { schema: "alpha-pixel-build/v1", commit: pixel, sdkCommit: sdk, run, attempt: "1", buildNumber, sourceLockSha256: inventory, launcherSha256: digest(apk), targetFiles,
          enrollment, inputDefaultsTargetFilesSha256: targetFiles.sha256 },
        sign: {
          schema: "alpha-pixel-signing/v1", commit: pixel, sdkCommit: sdk, run, attempt: "1", buildNumber, fingerprint, launcherSha256: digest(apk),
          enrollment, ...signedFiles, finalImagePolicy: finalImagePolicy(signedFiles),
          systemUpdater: retainedUpdater(signedTargetFiles.sha256, storeGcs(prefix + "system-updater.apk", Buffer.from("field updater"))),
        },
        manifest: {
          schema: 1, product: "alpha_stallion_phone", device: "stallion", buildFingerprint: fingerprint, buildTimestamp: timestamp,
          url: `https://github.com/AlphaPhone/alpha/releases/download/os-stable/alpha-os-${run}-1.zip`, sha256: otaSha, sizeBytes: otaBytesOverride ?? otaBytes.length,
        },
      };
      return { publication, enrollment, enrollmentFor, localOta, otaBytes, otaSha, assetName: `alpha-os-${run}-1.zip`, timestamp, fingerprint };
    };

    const runAppTool = (script: string, args: string[]) => {
      const valueOf = (flag: string) => args[args.indexOf(flag) + 1];
      if (script === "aosp.ts" && args[0] === "publication-check") {
        const candidateRec = JSON.parse(fs.readFileSync(valueOf("--candidate"), "utf8")) as { build: { dateUtc: number } };
        const priorFlag = args.indexOf("--prior");
        if (priorFlag >= 0) {
          const priorRec = JSON.parse(fs.readFileSync(args[priorFlag + 1], "utf8")) as { build: { dateUtc: number } };
          if (candidateRec.build.dateUtc <= priorRec.build.dateUtc) throw new Error("Non-monotonic timestamp");
        }
        return Buffer.from("{}");
      }
      if (script === "release.ts" && args[0] === "os-manifest") {
        const otaData = fs.readFileSync(valueOf("--ota"));
        const archiveTag = args.includes("--archive-tag") ? valueOf("--archive-tag") : valueOf("--tag");
        const asset = valueOf("--asset");
        const out = valueOf("--out");
        const runMatch = /alpha-os-(\d+)-1\.zip/.exec(asset);
        const runId = runMatch?.[1] ?? "0";
        const recordBuf = gcs.get(`pixel-builds/${runId}/1/sign/release-record.json`);
        if (!recordBuf) throw new Error(`Missing release record for ${runId}`);
        const meta = JSON.parse(recordBuf.toString("utf8")) as { build: { fingerprint: string; dateUtc: number } };
        const manifest = {
          schema: 1, product: "alpha_stallion_phone", device: "stallion",
          url: `https://github.com/AlphaPhone/alpha/releases/download/${archiveTag}/${asset}`,
          sha256: digest(otaData), sizeBytes: otaData.length,
          buildFingerprint: meta.build.fingerprint, buildTimestamp: meta.build.dateUtc,
        };
        fs.writeFileSync(out, JSON.stringify(manifest, null, 2) + "\n");
        return Buffer.from("{}");
      }
      if (script === "release.ts" && args[0] === "os-publish") {
        if (failNextPointerUpload) {
          failNextPointerUpload = false;
          throw new Error("Simulated crash before os-stable pointer update");
        }
        const manifestBytes = fs.readFileSync(valueOf("--manifest"));
        const manifest = JSON.parse(manifestBytes.toString("utf8")) as { url: string; sha256: string; sizeBytes: number };
        const [archiveTag, assetName] = new URL(manifest.url).pathname.split("/").slice(-2);
        const state = readGithub();
        const archiveRelease = state.releases.find(r => r.tag_name === archiveTag && !r.draft);
        const retained = archiveRelease?.assets.find(a => a.name === assetName && a.state === "uploaded" && a.digest === "sha256:" + manifest.sha256 && a.size === manifest.sizeBytes);
        if (!retained) throw new Error(`Missing verified archive ${assetName} on ${archiveTag}`);
        const stableRelease = state.releases.find(r => r.tag_name === "os-stable" && !r.draft);
        if (!stableRelease) throw new Error("os-stable release missing");
        const expectedPointer = valueOf("--expected-pointer");
        const existingPointer = stableRelease.assets.find(a => a.name === "alpha-os-update.json");
        const liveDigest = existingPointer ? digest(fs.readFileSync(path.join(dir, String(existingPointer.id)))) : "genesis";
        if (expectedPointer !== liveDigest) throw new Error("Expected pointer mismatch");
        stableRelease.assets = stableRelease.assets.filter(a => a.name !== "alpha-os-update.json");
        state.last += 1;
        fs.writeFileSync(path.join(dir, String(state.last)), manifestBytes);
        stableRelease.assets.push({ id: state.last, name: "alpha-os-update.json", state: "uploaded", size: manifestBytes.length, digest: "sha256:" + digest(manifestBytes) });
        state.writes.push("pointer:" + archiveTag + "/" + assetName);
        writeGithub(state);
        return Buffer.from("{}");
      }
      if (script === "release.ts" && args[0] === "os-status") {
        const expectedBytes = fs.readFileSync(valueOf("--manifest"));
        const state = readGithub();
        const pointer = state.releases.find(r => r.tag_name === "os-stable" && !r.draft)?.assets.find(a => a.name === "alpha-os-update.json");
        if (!pointer) throw new Error("Missing os-stable manifest");
        const liveBytes = fs.readFileSync(path.join(dir, String(pointer.id)));
        if (digest(liveBytes) !== digest(expectedBytes)) throw new Error("os-status manifest mismatch");
        const live = JSON.parse(liveBytes.toString("utf8")) as { url: string; sha256: string; sizeBytes: number };
        const [archiveTag, assetName] = new URL(live.url).pathname.split("/").slice(-2);
        const asset = state.releases.find(r => r.tag_name === archiveTag && !r.draft)?.assets.find(a => a.name === assetName);
        if (!asset) throw new Error("os-status archive missing");
        const archiveBytes = fs.readFileSync(path.join(dir, String(asset.id)));
        if (archiveBytes.length !== live.sizeBytes || digest(archiveBytes) !== live.sha256) throw new Error("os-status archive digest mismatch");
        return Buffer.from("{}");
      }
      throw new Error(`Unexpected appTool call: ${script} ${args.join(" ")}`);
    };

    vi.stubGlobal("fetch", async (target: string | URL, options: RequestInit = {}) => {
      const url = new URL(target);
      if (url.hostname === "storage.googleapis.com") {
        if (options.method === "POST") {
          const name = url.searchParams.get("name");
          if (raceBarrier && name?.startsWith("pixel-stable-publications/v1/next/")) {
            raced += 1;
            if (raced === 2) releaseBarrier?.();
            await raceBarrier;
          }
          if (!name || typeof options.body !== "string") return new Response(null, { status: 400 });
          if (gcs.has(name)) return new Response(null, { status: 412 });
          gcs.set(name, Buffer.from(options.body));
          return new Response("{}");
        }
        const object = decodeURIComponent(url.pathname.split("/o/")[1]);
        const data = gcs.get(object);
        return data ? new Response(new Uint8Array(data)) : new Response(null, { status: 404 });
      }
      expect(url.hostname).toBe("github.com");
      expect(options.headers).toBeUndefined();
      const [tag, name] = url.pathname.split("/").slice(-2);
      const asset = readGithub().releases.find(r => r.tag_name === tag && !r.draft)?.assets.find(a => a.name === name && a.state === "uploaded");
      return asset ? new Response(new Uint8Array(fs.readFileSync(path.join(dir, String(asset.id))))) : new Response(null, { status: 404 });
    });

    return {
      dir,
      digest,
      async checkClaim(file: string, predecessor: string) {
        const captured = createRecorder();
        const code = await runCli({ argv: ["pixel-bundle", "--check-stable-claim", predecessor, "--manifest", file, "--json"], commands,
          rootDir: templateRoot, cwd: dir, io: captured.io });
        return { code, message: captured.err() + captured.out() };
      },
      readGithub, writeGithub, storeGcs,
      latestTag: () => {
        const state = readGithub();
        return state.releases.find(release => release.id === state.latest)?.tag_name;
      },
      editBundle(version: number, change: (index: Record<string, unknown>, pixel: object, updater: object) => void) {
        const state = readGithub();
        const asset = state.releases.find(r => r.tag_name === "alpha-v" + version)?.assets.find(a => a.name === "alpha-release-bundle.json");
        if (!asset) throw new Error("Missing published Pixel bundle fixture");
        const file = path.join(dir, String(asset.id));
        const index = parseJsonObject(fs.readFileSync(file, "utf8"));
        const { pixel, systemUpdater } = index;
        if (!pixel || typeof pixel !== "object" || !systemUpdater || typeof systemUpdater !== "object") throw new Error("Expected the qualified Pixel index");
        change(index, pixel, systemUpdater);
        const bytes = Buffer.from(JSON.stringify(index, null, 2) + "\n");
        fs.writeFileSync(file, bytes);
        asset.size = bytes.length;
        asset.digest = "sha256:" + digest(bytes);
        writeGithub(state);
      },
      hasReservation: (parent: string) => gcs.has("pixel-stable-publications/v1/next/" + parent + ".json"),
      buildCandidate,
      runAppTool,
      armPointerFailure: () => { failNextPointerUpload = true; },
      armRaceBarrier: () => {
        raced = 0;
        raceBarrier = new Promise(resolve => { releaseBarrier = resolve; });
      },
      clearRaceBarrier: () => { raceBarrier = undefined; },
      cleanup,
    };
  };

  test('Refuses unqualified production receipts before reserving or publishing a stable Pixel update (spec/release/os.md, "Story: Publish a signed OS update")', async () => {
    const harness = createStableOtaHarness([1009]);
    const { dir, readGithub, buildCandidate, runAppTool } = harness;
    try {
      const first = buildCandidate(1009, "77", 1796400001);
      const beforePolicyAdmission = readGithub();
      const withEnrollment = (build: unknown, sign: unknown) => ({
        ...first.publication, build: { ...first.publication.build, enrollment: build }, sign: { ...first.publication.sign, enrollment: sign },
      });
      const checkEnrollment = async (build: unknown, sign: unknown, problem: RegExp) => {
        await expect(stableRollout(dir, templateRoot, withEnrollment(build, sign), first.localOta, { otaAssetName: first.assetName, runAppTool }))
          .rejects.toThrow(problem);
        expect(readGithub().writes).toEqual(beforePolicyAdmission.writes);
        expect(harness.hasReservation("genesis")).toBe(false);
      };
      await checkEnrollment(undefined, undefined, /matching protected Pixel fleet enrollment/);
      await checkEnrollment(first.enrollment, { ...first.enrollment, qualificationSha256: "b".repeat(64) }, /matching protected Pixel fleet enrollment/);
      const otherRun = { ...first.enrollment, receipt: { ...first.enrollment.receipt, object: "pixel-builds/78/1/build/enrollment.json" } };
      await checkEnrollment(otherRun, otherRun, /Unexpected production object/);
      for (const override of [
        { outcome: "EnrollmentPlanned" }, { manifestUrl: "https://qual.example.test/private.json" },
        { otaCertificateSha256: "a".repeat(64) }, { hosts: ["github.com"] },
      ]) {
        const receipt = first.enrollmentFor({ ...fleetReceipt, ...override });
        await checkEnrollment(receipt, receipt, /differs from the fleet channel/);
      }
      first.enrollmentFor(fleetReceipt);
      for (const inputDefaultsTargetFilesSha256 of [undefined, "a".repeat(64)]) {
        const incoming = { ...first.publication, build: { ...first.publication.build, inputDefaultsTargetFilesSha256 } };
        await expect(stableRollout(dir, templateRoot, incoming, first.localOta, { otaAssetName: first.assetName, runAppTool }))
          .rejects.toThrow(/input defaults evidence/);
        expect(readGithub().writes).toEqual(beforePolicyAdmission.writes);
      }
      const missingUpdater = { ...first.publication, sign: { ...first.publication.sign, systemUpdater: undefined } };
      await expect(stableRollout(dir, templateRoot, missingUpdater, first.localOta, { otaAssetName: first.assetName, runAppTool }))
        .rejects.toThrow("Missing retained system updater");
      expect(readGithub()).toEqual(beforePolicyAdmission);
      expect(harness.hasReservation("genesis")).toBe(false);
      const proof = first.publication.sign.finalImagePolicy;
      if (!proof || typeof proof !== "object") throw new Error("Incomplete Pixel signing fixture");
      for (const invalid of [undefined, { ...proof, schema: 2 }, { ...proof, policyCount: 3 }, { ...proof, macPermissionsSha256: "f".repeat(64) },
        ...["targetFilesSha256", "factorySha256", "otaSha256", "releaseRecordSha256"].map(name => ({ ...proof, [name]: "f".repeat(64) }))]) {
        const incoming = { ...first.publication, sign: { ...first.publication.sign, finalImagePolicy: invalid } };
        await expect(stableRollout(dir, templateRoot, incoming, first.localOta, { otaAssetName: first.assetName, runAppTool })).rejects.toThrow(/Pixel.*policy/);
        expect(readGithub()).toEqual(beforePolicyAdmission);
      }
    } finally {
      harness.cleanup();
    }
  }, 180_000);

  test('Publishes consecutive stable whole OTAs on versioned releases while keeping os-stable at one manifest asset (spec/release/os.md, "Story: Publish a signed OS update")', async () => {
    const harness = createStableOtaHarness([1009, 1010]);
    const { dir, digest, latestTag, readGithub, buildCandidate, runAppTool } = harness;
    try {
      const first = buildCandidate(1009, "77", 1796400001);
      const manifest1Out = path.join(dir, "published-1.json");
      await stableRollout(dir, templateRoot, first.publication, first.localOta, { otaAssetName: first.assetName, manifestOut: manifest1Out, runAppTool });
      const written1 = JSON.parse(fs.readFileSync(manifest1Out, "utf8")) as { url: string; sha256: string };
      expect(written1.url).toBe("https://github.com/AlphaPhone/alpha/releases/download/alpha-v1009/alpha-os-77-1.zip");
      expect(latestTag()).toBe("alpha-v1009");
      expect(readGithub().releases.find(r => r.tag_name === "os-stable")?.assets.map(a => a.name)).toEqual(["alpha-os-update.json"]);
      const completedWrites = readGithub().writes;
      first.enrollmentFor({ ...fleetReceipt, outcome: "EnrollmentPlanned" });
      await expect(stableRollout(dir, templateRoot, first.publication, first.localOta, { otaAssetName: first.assetName, runAppTool }))
        .rejects.toThrow(/object digest differs|Truncated release file/);
      expect(readGithub().writes).toEqual(completedWrites);
      first.enrollmentFor(fleetReceipt);

      const historical = { ...first.publication, sign: { ...first.publication.sign }, build: { ...first.publication.build },
        manifest: parseJsonObject(fs.readFileSync(manifest1Out, "utf8")) };
      delete historical.sign.systemUpdater;
      delete historical.build.inputDefaultsTargetFilesSha256;
      harness.storeGcs("pixel-stable-publications/v1/next/genesis.json", Buffer.from(JSON.stringify({
        schema: 1, parent: "genesis", publication: historical,
      })));
      harness.editBundle(1009, (index, pixel) => { delete index.systemUpdater; Reflect.deleteProperty(pixel, "inputDefaultsTargetFilesSha256"); });
      await expect(stableRollout(dir, templateRoot, historical, first.localOta, { runAppTool })).rejects.toThrow("asset-free installation notice");
      expect(readGithub().writes).toEqual(completedWrites);
      const held = readGithub();
      const notice = { id: ++held.last, draft: false, prerelease: false, tag_name: "pixel-installation-notice-20261211", target_commitish: held.releases[0].target_commitish, assets: [] };
      held.releases.push(notice);
      harness.writeGithub(held);
      await stableRollout(dir, templateRoot, historical, first.localOta, { runAppTool });
      expect(readGithub().writes.slice(held.writes.length)).toEqual(["latest:" + notice.tag_name]);
      expect(latestTag()).toBe(notice.tag_name);
      held.latest = notice.id;
      held.writes.push("latest:" + notice.tag_name);
      harness.writeGithub({ ...held, releases: held.releases.map(r => r.id === notice.id ? { ...r, assets: [held.releases[0].assets[0]] } : r) });
      await expect(stableRollout(dir, templateRoot, historical, first.localOta, { runAppTool })).rejects.toThrow("asset-free installation notice");
      harness.writeGithub(held);
      await stableRollout(dir, templateRoot, historical, first.localOta, { runAppTool });
      expect(readGithub()).toEqual(held);
      expect((await harness.checkClaim(manifest1Out, "genesis")).code).toBe(1);
      const second = buildCandidate(1010, "78", 1796400002);
      const manifest2Out = path.join(dir, "pending-2.json");
      fs.writeFileSync(path.join(dir, "interrupt-alpha-os-78-1.zip"), "");
      await expect(stableRollout(dir, templateRoot, second.publication, second.localOta, { otaAssetName: second.assetName, manifestOut: manifest2Out, runAppTool })).rejects.toThrow();
      const predecessor = harness.digest(fs.readFileSync(manifest1Out));
      second.enrollmentFor({ ...fleetReceipt, outcome: "EnrollmentPlanned" });
      expect((await harness.checkClaim(manifest2Out, predecessor)).code).toBe(1);
      second.enrollmentFor(fleetReceipt);
      expect((await harness.checkClaim(manifest2Out, predecessor)).code).toBe(0);
      expect((await harness.checkClaim(manifest2Out, "f".repeat(64))).code).toBe(1);
      const pointerAfterInterrupt = readGithub().releases.find(r => r.tag_name === "os-stable")?.assets.find(a => a.name === "alpha-os-update.json");
      expect(pointerAfterInterrupt).toBeDefined();
      const pointerDoc = JSON.parse(fs.readFileSync(path.join(dir, String(pointerAfterInterrupt?.id)), "utf8")) as { url: string };
      expect(pointerDoc.url).toBe(written1.url);
      expect(latestTag()).toBe(notice.tag_name);

      const third = buildCandidate(1010, "79", 1796400003);
      const manifest3Out = path.join(dir, "published-3.json");
      await stableRollout(dir, templateRoot, third.publication, third.localOta, { otaAssetName: third.assetName, manifestOut: manifest3Out, runAppTool });
      const written3 = JSON.parse(fs.readFileSync(manifest3Out, "utf8")) as { url: string };
      expect(written3.url).toBe("https://github.com/AlphaPhone/alpha/releases/download/alpha-os-alpha.79.1/alpha-os-79-1.zip");

      const afterThree = readGithub();
      expect(latestTag()).toBe("alpha-v1010");
      expect(afterThree.releases.find(r => r.tag_name === "os-stable")?.assets.map(a => a.name)).toEqual(["alpha-os-update.json"]);
      for (const [url, expectedBytes, expectedSha] of [
        ["https://github.com/AlphaPhone/alpha/releases/download/alpha-v1009/alpha-os-77-1.zip", first.otaBytes.length, first.otaSha],
        ["https://github.com/AlphaPhone/alpha/releases/download/alpha-v1010/alpha-os-78-1.zip", second.otaBytes.length, second.otaSha],
        ["https://github.com/AlphaPhone/alpha/releases/download/alpha-os-alpha.79.1/alpha-os-79-1.zip", third.otaBytes.length, third.otaSha],
      ] as const) {
        const response = await fetch(url);
        expect(response.status, url).toBe(200);
        const body = Buffer.from(await response.arrayBuffer());
        expect(body.length, url).toBe(expectedBytes);
        expect(digest(body), url).toBe(expectedSha);
      }
    } finally {
      harness.cleanup();
    }
  }, 180_000);

  test('Revalidates and repairs the newest qualified Pixel download on stable channel readback (spec/release/os.md, "Story: Publish a signed OS update")', async () => {
    const harness = createStableOtaHarness([1010, 1008, 11000]);
    const { dir, latestTag, readGithub, buildCandidate, runAppTool } = harness;
    try {
      const selected = buildCandidate(1010, "78", 1796400002);
      await stableRollout(dir, templateRoot, selected.publication, selected.localOta, { otaAssetName: selected.assetName, runAppTool });
      const olderLauncher = buildCandidate(1008, "84", 1796400004);
      await stableRollout(dir, templateRoot, olderLauncher.publication, olderLauncher.localOta, { otaAssetName: olderLauncher.assetName, runAppTool });
      expect(latestTag()).toBe("alpha-v1010");
      const latestIndex = readGithub().releases.find(r => r.tag_name === "alpha-v1010")?.assets.find(a => a.name === "alpha-release-bundle.json");
      if (!latestIndex) throw new Error("Missing selected Latest index");
      const indexBytes = fs.readFileSync(path.join(dir, String(latestIndex.id)));
      const healthy = readGithub();
      for (const field of ["updater", "keyboard", "missing"] as const) {
        harness.editBundle(1010, (index, pixel, updater) => {
          if (field === "keyboard") Object.assign(pixel, { inputDefaultsTargetFilesSha256: "0".repeat(64) });
          else if (field === "missing") delete index.systemUpdater;
          else Object.assign(updater, { versionCode: 123457 });
        });
        await expect(stableRollout(dir, templateRoot, olderLauncher.publication, olderLauncher.localOta, { otaAssetName: olderLauncher.assetName, runAppTool }))
          .rejects.toThrow("differs from its protected stable publication");
        expect(readGithub().writes).toEqual(healthy.writes);
        fs.writeFileSync(path.join(dir, String(latestIndex.id)), indexBytes);
        harness.writeGithub(healthy);
      }
      const drift = readGithub();
      drift.latest = drift.releases.find(r => r.tag_name === "os-stable")?.id;
      const damaged = { ...drift, releases: drift.releases.map(r => r.tag_name !== "alpha-v1010" ? r :
        { ...r, assets: r.assets.filter(asset => asset.name !== selected.assetName) }) };
      fs.writeFileSync(path.join(dir, "github.json"), JSON.stringify(damaged));
      await expect(stableRollout(dir, templateRoot, olderLauncher.publication, olderLauncher.localOta, { otaAssetName: olderLauncher.assetName, runAppTool })).rejects.toThrow("Incomplete public release");
      expect(latestTag()).toBe("os-stable");
      fs.writeFileSync(path.join(dir, "github.json"), JSON.stringify(drift));
      selected.enrollmentFor({ ...fleetReceipt, outcome: "EnrollmentPlanned" });
      await expect(stableRollout(dir, templateRoot, olderLauncher.publication, olderLauncher.localOta, { otaAssetName: olderLauncher.assetName, runAppTool })).rejects.toThrow(/object digest differs|Truncated release file/);
      expect(latestTag()).toBe("os-stable");
      selected.enrollmentFor(fleetReceipt);
      await stableRollout(dir, templateRoot, olderLauncher.publication, olderLauncher.localOta, { otaAssetName: olderLauncher.assetName, runAppTool });
      expect(latestTag()).toBe("alpha-v1010");
      expect(readGithub().writes.slice(drift.writes.length)).toEqual(["latest:alpha-v1010"]);
    } finally {
      harness.cleanup();
    }
  }, 180_000);

  test('Recovers interrupted pointer advance and serializes concurrent stable whole OTA contenders (spec/release/os.md, "Story: Publish a signed OS update")', async () => {
    const harness = createStableOtaHarness([1009, 1010, 1011]);
    const { dir, readGithub, buildCandidate, runAppTool } = harness;
    try {
      const first = buildCandidate(1009, "80", 1796400004);
      harness.armPointerFailure();
      const pending = path.join(dir, "pending.json");
      await expect(stableRollout(dir, templateRoot, first.publication, first.localOta, { otaAssetName: first.assetName, manifestOut: pending, runAppTool })).rejects.toThrow("Simulated crash");
      expect((await harness.checkClaim(pending, "genesis")).code).toBe(0);
      fs.appendFileSync(pending, " ");
      expect((await harness.checkClaim(pending, "genesis")).message).toContain("manifest bytes differ");
      const changed: unknown = JSON.parse(fs.readFileSync(pending, "utf8"));
      if (!changed || typeof changed !== "object" || !("buildTimestamp" in changed) || typeof changed.buildTimestamp !== "number") {
        throw new Error("The pending Pixel manifest is missing its build timestamp");
      }
      fs.writeFileSync(pending, JSON.stringify({ ...changed, buildTimestamp: changed.buildTimestamp + 1 }));
      expect((await harness.checkClaim(pending, "genesis")).code).toBe(1);
      expect(readGithub().releases.find(r => r.tag_name === "alpha-v1009")?.draft).toBe(false);
      await stableRollout(dir, templateRoot, first.publication, first.localOta, { otaAssetName: first.assetName, runAppTool });
      expect(readGithub().releases.find(r => r.tag_name === "os-stable")?.assets.map(a => a.name)).toEqual(["alpha-os-update.json"]);

      const oversized = buildCandidate(1010, "81", 1796400005, 2 ** 31);
      const writesBeforeOversized = readGithub().writes.length;
      await expect(stableRollout(dir, templateRoot, oversized.publication, oversized.localOta, { runAppTool })).rejects.toThrow("Signed OTA differs");
      expect(readGithub().writes.length).toBe(writesBeforeOversized);

      const contenderA = buildCandidate(1010, "82", 1796400006);
      const contenderB = buildCandidate(1011, "83", 1796400007);
      harness.armRaceBarrier();
      const racedResults = await Promise.allSettled([
        stableRollout(dir, templateRoot, contenderA.publication, contenderA.localOta, { otaAssetName: contenderA.assetName, runAppTool }),
        stableRollout(dir, templateRoot, contenderB.publication, contenderB.localOta, { otaAssetName: contenderB.assetName, runAppTool }),
      ]);
      harness.clearRaceBarrier();
      expect(racedResults.map(r => r.status).sort()).toEqual(["fulfilled", "rejected"]);
      expect(readGithub().releases.find(r => r.tag_name === "os-stable")?.assets.map(a => a.name)).toEqual(["alpha-os-update.json"]);
    } finally {
      harness.cleanup();
    }
  }, 180_000);

  test(`Verifies the compiled updater and its signed installable copy (spec/release/os.md, "Story: Enrol the image's updater")`, async () => {
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-compiled-updater-"));
    const aapt2 = resolveAapt2Path();
    if (!aapt2) throw new Error("Android build tools are required to compile updater resources");
    const tools = path.dirname(aapt2);
    const sdk = path.resolve(tools, "../..");
    const platform = fs.readdirSync(path.join(sdk, "platforms")).filter(name => /^android-[0-9]+$/.test(name))
      .sort((one, two) => Number(two.slice(8)) - Number(one.slice(8)))[0];
    if (!platform) throw new Error("Android platform resources are required to link the updater");
    const manifest = path.join(directory, "AndroidManifest.xml");
    const sdkManifest = fs.readFileSync(new URL(import.meta.resolve("@elizaos/os/aosp/system-updater/AndroidManifest.xml")), "utf8");
    const eliza = await import("@elizaos/os");
    const xml = path.join(directory, "res/values");
    const cert = new X509Certificate(fs.readFileSync(path.resolve(import.meta.dirname, "../../../apps/app/aosp/signing/public/releasekey.x509.pem"))).raw;
    const certificateSha256 = createHash("sha256").update(cert).digest("hex");
    const stable = "https://github.com/AlphaPhone/alpha/releases/download/os-stable/alpha-os-update.json";
    const lab = "https://pixel-lab.example.test/alpha-os-update.json";
    const labHosts = ["pixel-lab.example.test"];
    const github = ["github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"];
    const product = "alpha_stallion_phone", device = "stallion";
    const build = (manifestUrl: string, hosts: readonly string[], options: { readonly enabled?: boolean; readonly product?: string; readonly device?: string; readonly version?: string; readonly major?: string } = {}) => {
      const resource = '<resources><string name="os_update_name">Updater</string><bool name="other_enabled">true</bool><bool name="os_update_enabled">' + (options.enabled ?? true) + '</bool><string name="os_update_product">' + (options.product ?? product) + '</string><string name="os_update_device">' + (options.device ?? device) + '</string><string name="os_update_manifest">' + manifestUrl +
        '</string><string name="os_update_ota_certificate">' + certificateSha256 + '</string><string name="os_update_owner_certificate">' +
        cert.toString("base64") + '</string><string-array name="os_update_hosts">' + hosts.map(host => "<item>" + host + "</item>").join("") + "</string-array></resources>";
      fs.writeFileSync(path.join(xml, "config.xml"), resource);
      const compiled = path.join(directory, "resources.zip"), apk = path.join(directory, "updater.apk");
      execFileSync(aapt2, ["compile", "--dir", path.join(directory, "res"), "-o", compiled]);
      execFileSync(aapt2, ["link", "--version-code", options.version ?? "219148658", ...(options.major === undefined ? [] : ["--version-code-major", options.major]), "--manifest", manifest, "-I", path.join(sdk, "platforms", platform, "android.jar"), "-o", apk, compiled]);
      return () => verifyCompiledUpdater(eliza, apk, directory, { manifestUrl, certificateSha256, versionCode: 219148658, hosts: manifestUrl === stable ? github : labHosts, product, device });
    };
    try {
      fs.mkdirSync(xml, { recursive: true });
      fs.writeFileSync(manifest, sdkManifest);
      vi.stubEnv("PATH", tools + path.delimiter + process.env.PATH);
      const apk = path.join(directory, "updater.apk");
      expect(build(stable, github, { version: "37" })).toThrow("package version differs");
      expect(() => verifiedUpdaterPackage(apk, directory, certificateSha256)).toThrow("newer than the shipped");
      expect(build(stable, github, { major: "1" })).toThrow("package version differs");
      expect(build(stable, github)).not.toThrow();
      expect(() => verifiedUpdaterPackage(apk, directory, certificateSha256)).toThrow();
      const store = path.join(directory, "test-updater.p12");
      execFileSync("keytool", ["-genkeypair", "-alias", "updater", "-keyalg", "RSA", "-dname", "CN=Test updater", "-keystore", store, "-storetype", "PKCS12", "-storepass", "fixture-only", "-keypass", "fixture-only"], { stdio: "pipe" });
      const signer = createHash("sha256").update(execFileSync("keytool", ["-exportcert", "-alias", "updater", "-keystore", store, "-storepass", "fixture-only"])).digest("hex");
      const entry = "SYSTEM/priv-app/ElizaSystemUpdater/ElizaSystemUpdater.apk";
      fs.mkdirSync(path.dirname(path.join(directory, entry)), { recursive: true });
      const buildDate = 1796985458;
      for (const [manifestUrl, hosts, incremental] of [[stable, github, "alpha.901.1"], [lab, labHosts, "alpha.qual.901.1"]] as const) {
        expect(build(manifestUrl, hosts)).not.toThrow();
        execFileSync(path.join(tools, "apksigner"), ["sign", "--ks", store, "--ks-pass", "pass:fixture-only", apk]);
        expect(verifiedUpdaterPackage(apk, directory, signer)).toEqual({ packageName: "ai.eliza.systemupdater", versionCode: 219148658, signerSha256: signer });
        expect(() => verifiedUpdaterPackage(apk, directory, certificateSha256)).toThrow("platform certificate");
        fs.copyFileSync(apk, path.join(directory, entry));
        const output = path.join(directory, incremental + "-updater.apk");
        const image = (dates: readonly number[], expectedIncremental?: string, channel = manifestUrl) => {
          const archive = path.join(directory, "target-files.zip");
          const properties = [...dates.map(date => "ro.build.date.utc=" + date), "ro.build.version.incremental=" + incremental];
          fs.writeFileSync(path.join(directory, "SYSTEM/build.prop"), properties.join("\n") + "\n");
          fs.rmSync(archive, { force: true });
          execFileSync("zip", ["-q", archive, "SYSTEM/build.prop", entry], { cwd: directory });
          return verifyImageUpdater({ archive, work: directory, output,
            ...(expectedIncremental === undefined ? {} : { expectedIncremental }),
            profile: { manifestUrl: channel, hosts, certificateSha256, product, device } });
        };
        const expected = manifestUrl === lab ? incremental : undefined;
        await expect(image([buildDate, buildDate], expected)).rejects.toThrow("strictly ordered");
        await expect(image([buildDate + 1], expected)).rejects.toThrow("package version differs");
        await expect(image([buildDate], incremental + "2")).rejects.toThrow("qualification build number");
        await expect(image([buildDate], expected, manifestUrl === lab ? stable : lab)).rejects.toThrow("different channel");
        expect(fs.existsSync(output)).toBe(false);
        await expect(image([buildDate], expected)).resolves.toBe(entry);
        expect(fs.readFileSync(output)).toEqual(fs.readFileSync(apk));
      }
      expect(build(stable, github.slice(0, 1))).toThrow("different download host list");
      expect(build(stable, [...github, "storage.googleapis.com"])).toThrow("different download host list");
      expect(build(lab, github)).toThrow("different download host list");
      expect(build(stable, github, { enabled: false })).toThrow("must be enabled");
      expect(build(stable, github, { product: "other" })).toThrow("different channel");
      expect(build(stable, github, { device: "other" })).toThrow("different channel");
      const brokenManifests = [
        [sdkManifest.replace(/<application\b[\s\S]*?<\/application>/, "<application/>"), "component UpdateActivity"],
        [sdkManifest.replace("<application ", '<application android:enabled="false" '), "one enabled application"],
        [sdkManifest.replace("<application ", '<application android:hasCode="false" '), "one enabled application"],
        [sdkManifest.replace('minSdkVersion="37"', 'minSdkVersion="38"'), "support Android 17"],
        [sdkManifest.replace("<uses-sdk ", '<uses-sdk android:maxSdkVersion="36" '), "support Android 17"],
        [sdkManifest.replace(/(<receiver\b[^>]*android:enabled=")[^"]+"/, '$1false"'), "component SystemUpdateJob$Boot"],
        [sdkManifest.replace('@bool/os_update_enabled', '@bool/other_enabled'), "component UpdateActivity"],
        [sdkManifest.replace("android.intent.action.MY_PACKAGE_REPLACED", "android.intent.action.OTHER"), "scheduling receiver"],
        [sdkManifest.replace('android:permission="android.permission.BIND_JOB_SERVICE"', ""), "job permission"],
        [sdkManifest.replace('<category android:name="android.intent.category.DEFAULT"', '</intent-filter><intent-filter><category android:name="android.intent.category.DEFAULT"'), "Settings activity"],
        [sdkManifest.replace('android.settings.SYSTEM_UPDATE_SETTINGS"/>', 'android.settings.SYSTEM_UPDATE_SETTINGS"/><data android:scheme="https"/>'), "Settings activity"],
        [sdkManifest.replace("android.permission.INTERNET", "android.permission.ACCESS_WIFI_STATE"), "permission INTERNET"],
        [sdkManifest.replace('android.permission.RECEIVE_BOOT_COMPLETED"/>', 'android.permission.RECEIVE_BOOT_COMPLETED" android:maxSdkVersion="36"/>'), "permission RECEIVE_BOOT_COMPLETED"],
      ] as const;
      for (const [broken, reason] of brokenManifests) {
        fs.writeFileSync(manifest, broken);
        expect(build(stable, github), reason).toThrow(reason);
      }
    } finally { vi.unstubAllEnvs(); fs.rmSync(directory, { recursive: true, force: true }); }
  }, 180_000);

  test('Pixel admits the inspected keyboard and gesture overlay for signing (spec/app/image/index.md, "Story: Stage Alpha into an image")', async () => {
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-input-packages-"));
    const apps = ["SYSTEM/app/LatinIME/LatinIME.apk", "SYSTEM_EXT/priv-app/SystemUI/SystemUI.apk"];
    const files = [...apps, "PRODUCT/overlay/NavigationBarModeGestural/NavigationBarModeGesturalOverlay.apk", "PRODUCT/etc/build.prop"];
    const out = path.join(directory, "inspected");
    const installedPath = (name: string) => path.join(out, name.replace(/^[A-Z_]+/, partition => partition.toLowerCase()));
    const archive = path.join(directory, "targets.zip");
    try {
      for (const name of files) {
        const member = path.join(directory, name);
        for (const file of [member, installedPath(name)]) {
          fs.mkdirSync(path.dirname(file), { recursive: true });
          fs.writeFileSync(file, name);
        }
      }
      execFileSync("zip", ["-q", archive, ...files], { cwd: directory });
      await expect(verifyPixelInputPackages(archive, out)).resolves.toBeUndefined();
      const overlay = "VENDOR/overlay/KeyboardTheme/KeyboardTheme.apk";
      const built = path.join(out, "vendor/overlay/KeyboardTheme/KeyboardTheme.apk");
      fs.mkdirSync(path.dirname(path.join(directory, overlay)), { recursive: true });
      fs.writeFileSync(path.join(directory, overlay), "light");
      execFileSync("zip", ["-q", archive, overlay], { cwd: directory });
      await expect(verifyPixelInputPackages(archive, out)).rejects.toThrow(/KeyboardTheme\.apk/);
      fs.mkdirSync(path.dirname(built), { recursive: true });
      fs.writeFileSync(built, "dark");
      await expect(verifyPixelInputPackages(archive, out)).rejects.toThrow(/differs from the inspected product/);
      execFileSync("zip", ["-qd", archive, overlay], { cwd: directory });
      await expect(verifyPixelInputPackages(archive, out)).rejects.toThrow(/KeyboardTheme\.apk/);
      fs.copyFileSync(built, path.join(directory, overlay));
      execFileSync("zip", ["-q", archive, overlay], { cwd: directory });
      await expect(verifyPixelInputPackages(archive, out)).resolves.toBeUndefined();
      for (const apk of apps) {
        fs.writeFileSync(installedPath(apk), "different build");
        await expect(verifyPixelInputPackages(archive, out)).rejects.toThrow(/differs from the inspected product/);
        fs.copyFileSync(path.join(directory, apk), installedPath(apk));
        execFileSync("zip", ["-qd", archive, apk], { cwd: directory });
        await expect(verifyPixelInputPackages(archive, out)).rejects.toThrow(/require one packaged/);
        const duplicate = apk.replace(/^[A-Z_]+/, "PRODUCT");
        fs.mkdirSync(path.dirname(path.join(directory, duplicate)), { recursive: true });
        fs.copyFileSync(path.join(directory, apk), path.join(directory, duplicate));
        execFileSync("zip", ["-q", archive, apk, duplicate], { cwd: directory });
        await expect(verifyPixelInputPackages(archive, out)).rejects.toThrow(/require one packaged/);
        execFileSync("zip", ["-qd", archive, duplicate], { cwd: directory });
      }
      await expect(verifyPixelInputPackages(archive, out)).resolves.toBeUndefined();
      fs.writeFileSync(path.join(directory, "PRODUCT/HeliBoard.apk"), "competing first-boot keyboard");
      execFileSync("zip", ["-q", archive, "PRODUCT/HeliBoard.apk"], { cwd: directory });
      await expect(verifyPixelInputPackages(archive, out)).rejects.toThrow(/competing first-boot keyboard/);
    } finally { fs.rmSync(directory, { recursive: true, force: true }); }
  });

  test('Pixel release maps the packaged APK and APEX keys (spec/app/image/index.md, "Story: Sign Alpha\'s releases with one key")', () => {
    const manifest: unknown = JSON.parse(fs.readFileSync(path.join(templateRoot, "apps/app/aosp/signing/alpha-key-manifest.json"), "utf8"));
    const signingSources = pixelSigningSources(manifest);
    const mapArchive = (archive: string) => pixelReleaseMapping(archive, signingSources);
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-pixel-mapping-"));
    try {
      fs.mkdirSync(path.join(directory, "META"));
      fs.mkdirSync(path.join(directory, "PRODUCT"));
      fs.mkdirSync(path.join(directory, "SYSTEM"));
      for (const name of ["PRODUCT/priv-app/AlphaPhone/AlphaPhone.apk", "SYSTEM/Settings.apk", "SYSTEM/com.android.foo.capex", "SYSTEM/bin/[", "SYSTEM/framework/oat/arm64/apex@framework.jar@classes.odex"]) {
        const file = path.join(directory, name);
        fs.mkdirSync(path.dirname(file), { recursive: true });
        fs.writeFileSync(file, "");
      }
      const platform = "build/make/target/product/security/platform";
      const moduleSource = "packages/modules/AdServices/adservices/apk/com.android.adservices.api";
      const inputs = {
        apk: 'name="AlphaPhone.apk" certificate="PRESIGNED" private_key=""\n' +
          `name="Settings.apk" certificate="${platform}.x509.pem" private_key="${platform}.pk8"\n` +
          `name="AdServicesApk.apk" certificate="${moduleSource}.x509.pem" private_key="${moduleSource}.pk8" partition="system"\n` +
          'name="Unpackaged.apk" certificate="unmapped.x509.pem" private_key="unmapped.pk8" partition="data"\n',
        apex: 'name="com.android.foo.apex" public_key="apex/foo.avbpubkey" private_key="apex/foo.pem" container_certificate="apex/foo.x509.pem" container_private_key="apex/foo.pk8"\n',
      };
      const archive = (name: string, apk: string, apex: string) => {
        fs.writeFileSync(path.join(directory, "META/apkcerts.txt"), apk);
        fs.writeFileSync(path.join(directory, "META/apexkeys.txt"), apex);
        const file = path.join(directory, `${name}.zip`);
        execFileSync("zip", ["-q", "-r", file, "META", "PRODUCT", "SYSTEM"], { cwd: directory });
        return file;
      };
      const mapping = mapArchive(archive("reviewed", inputs.apk, inputs.apex));
      expect(mapping).toEqual({
        keyMap: { [platform]: "platform", [moduleSource]: "adservices_api" },
        apexKeys: { "com.android.foo.apex": { container: "apex", payload: "apex_payload" } },
      });
      expect(pixelReleaseMappingSha256(mapping)).toBe(pixelReleaseMappingSha256({
        apexKeys: { "com.android.foo.apex": { payload: "apex_payload", container: "apex" } },
        keyMap: { [platform]: "platform", [moduleSource]: "adservices_api" },
      }));
      const launcher = path.join(directory, "PRODUCT/priv-app/AlphaPhone/AlphaPhone.apk");
      fs.writeFileSync(launcher, "voice-qualified APK");
      const enrolled = createHash("sha256").update("voice-qualified APK").digest("hex");
      expect(verifyPixelLauncher(archive("presigned", inputs.apk, inputs.apex), enrolled, directory)).toBe(enrolled);
      fs.writeFileSync(launcher, "changed by signing");
      expect(() => verifyPixelLauncher(archive("signed", inputs.apk, inputs.apex), enrolled, directory)).toThrow("Packaged launcher differs");
      expect(() => mapArchive(archive("unknown-apk", inputs.apk.replaceAll(platform, "vendor/other/platform"), inputs.apex)))
        .toThrow(/unreviewed source certificate/);
      expect(() => mapArchive(archive("remapped-inner", inputs.apk.replaceAll(moduleSource, platform).replace('partition="system"', 'partition="data"'), inputs.apex)))
        .toThrow(/differs from its enrolled module source/);
      expect(() => mapArchive(archive("partial-apex", inputs.apk, inputs.apex.replace("apex/foo.pk8", "PRESIGNED"))))
        .toThrow(/partly presigned/);
      expect(() => mapArchive(archive("nonstandard-key", inputs.apk, inputs.apex.replace("apex/foo.pk8", "apex/foo@bar.pk8"))))
        .toThrow(/invalid or partly presigned/);
      fs.writeFileSync(path.join(directory, "SYSTEM/bin/unsafe\npath"), "");
      expect(() => mapArchive(archive("control-path", inputs.apk, inputs.apex))).toThrow(/unsafe ZIP paths/);
    } finally {
      fs.rmSync(directory, { recursive: true, force: true });
    }
  });

  test("status inspects workspace packages and specs and supports filtering", async () => {
    const all = createRecorder();
    expect(await runCli({ argv: ["status", "--json"], commands, rootDir: templateRoot, cwd: templateRoot, io: all.io })).toBe(0);
    const parsed = parseJson(all.out()) as {
      readonly ok: boolean;
      readonly command: string;
      readonly data: {
        readonly project: string;
        readonly specs: readonly string[];
        readonly packages: readonly { readonly name: string; readonly path: string }[];
      };
    };
    expect(parsed.ok).toBe(true);
    expect(parsed.command).toBe("status");
    expect(parsed.data.specs).toContain("spec/index.md");
    expect(parsed.data.packages.map((pkg) => pkg.name)).toEqual(expect.arrayContaining(["@repo/app", "@repo/cli", "@repo/design-system", "@repo/ui"]));

    const filtered = createRecorder();
    expect(await runCli({ argv: ["status", "-p", "@repo/app", "--json"], commands, rootDir: templateRoot, cwd: templateRoot, io: filtered.io })).toBe(0);
    const filteredParsed = parseJson(filtered.out()) as {
      readonly ok: boolean;
      readonly command: string;
      readonly data: {
        readonly packages: readonly { readonly name: string; readonly path: string }[];
      };
    };
    expect(filteredParsed.ok).toBe(true);
    expect(filteredParsed.command).toBe("status");
    expect(filteredParsed.data.packages.map((pkg) => ({ name: pkg.name, path: pkg.path }))).toEqual([
      { name: "@repo/app", path: "apps/app" },
    ]);

    const missing = createRecorder();
    expect(await runCli({ argv: ["status", "--package", "@repo/missing", "--json"], commands, rootDir: templateRoot, cwd: templateRoot, io: missing.io })).toBe(1);
    const missingParsed = parseJson(missing.out()) as { readonly ok: boolean; readonly command: string; readonly error: string };
    expect(missingParsed.ok).toBe(false);
    expect(missingParsed.command).toBe("status");
    expect(missingParsed.error).toContain("@repo/missing");
  });

  test("returns exit code 2 on unknown commands and unknown flags", async () => {
    const unknownCmd = createRecorder();
    expect(await runCli({ argv: ["nope"], commands, rootDir: templateRoot, cwd: templateRoot, io: unknownCmd.io })).toBe(2);
    expect(unknownCmd.err()).toContain('Unknown command "nope"');

    const unknownFlag = createRecorder();
    expect(await runCli({ argv: ["status", "--bogus", "--json"], commands, rootDir: templateRoot, cwd: templateRoot, io: unknownFlag.io })).toBe(2);
    expect(parseJson(unknownFlag.out())).toMatchObject({
      ok: false,
      command: "status",
    });

    const failing = defineCommand({
      name: "boom",
      summary: "Throws at runtime",
      run: () => {
        throw new Error("corrupt state");
      },
    });

    const textFailure = createRecorder();
    expect(await runCli({ argv: ["boom"], commands: [failing], rootDir: templateRoot, cwd: templateRoot, io: textFailure.io })).toBe(1);
    expect(textFailure.err()).toBe("error: corrupt state\n");

    const jsonFailure = createRecorder();
    expect(await runCli({ argv: ["boom", "--json"], commands: [failing], rootDir: templateRoot, cwd: templateRoot, io: jsonFailure.io })).toBe(1);
    expect(parseJson(jsonFailure.out())).toEqual({
      ok: false,
      command: "boom",
      error: "corrupt state",
    });
  });

  test("defineCommand parses typed flags and positionals for custom levers", async () => {
    const custom = defineCommand({
      name: "echo",
      summary: "Echo input",
      flags: {
        upper: { kind: "boolean", short: "u", description: "Uppercase output" },
        prefix: { kind: "string", description: "Prefix text" },
      },
      run: ({ flags, positionals }) => {
        const joined = positionals.join(" ");
        const body = flags.upper ? joined.toUpperCase() : joined;
        const text = flags.prefix ? `${flags.prefix}:${body}` : body;
        return { ok: true, data: { text }, lines: [text] };
      },
    });

    const recorded = createRecorder();
    expect(await runCli({
      argv: ["echo", "-u", "--prefix", "ok", "hello", "world"],
      commands: [custom],
      rootDir: templateRoot,
      cwd: templateRoot,
      io: recorded.io,
    })).toBe(0);
    expect(recorded.out()).toBe("ok:HELLO WORLD\n");

    const flagValue = createRecorder();
    expect(await runCli({
      argv: ["echo", "--prefix=--help", "hi"],
      commands: [custom],
      rootDir: templateRoot,
      cwd: templateRoot,
      io: flagValue.io,
    })).toBe(0);
    expect(flagValue.out()).toBe("--help:hi\n");

    const ambiguousFlagValue = createRecorder();
    expect(await runCli({
      argv: ["echo", "--prefix", "--help", "hi"],
      commands: [custom],
      rootDir: templateRoot,
      cwd: templateRoot,
      io: ambiguousFlagValue.io,
    })).toBe(2);
    expect(ambiguousFlagValue.out()).toBe("");

    const bundledHelp = createRecorder();
    expect(await runCli({
      argv: ["echo", "-uh"],
      commands: [custom],
      rootDir: templateRoot,
      cwd: templateRoot,
      io: bundledHelp.io,
    })).toBe(0);
    expect(bundledHelp.out()).toContain("Usage: pnpm cli echo [options]");

    const passthrough = createRecorder();
    expect(await runCli({
      argv: ["echo", "--", "--help"],
      commands: [custom],
      rootDir: templateRoot,
      cwd: templateRoot,
      io: passthrough.io,
    })).toBe(0);
    expect(passthrough.out()).toBe("--help\n");

    expect(() => defineCommand({ name: "help", summary: "Reserved", run: () => ({ ok: true, data: null }) })).toThrow();
    expect(() => defineCommand({
      name: "bad",
      summary: "Reserved flag",
      flags: { json: { kind: "boolean", description: "Reserved" } },
      run: () => ({ ok: true, data: null }),
    })).toThrow();
    expect(() => defineCommand({
      name: "bad-short",
      summary: "Reserved short",
      flags: { header: { kind: "string", short: "h", description: "Reserved" } },
      run: () => ({ ok: true, data: null }),
    })).toThrow();
    await expect(runCli({
      argv: ["echo"],
      commands: [custom, custom],
      rootDir: templateRoot,
      cwd: templateRoot,
      io: createRecorder().io,
    })).rejects.toThrow(/Duplicate CLI command/);
  });

  test("executes directly on Node 26 via src/main.ts", () => {
    const stdout = execFileSync(process.execPath, [mainPath, "status", "--json"], {
      cwd: templateRoot,
      encoding: "utf8",
    });
    const parsed = parseJson(stdout) as {
      readonly ok: boolean;
      readonly command: string;
      readonly data: {
        readonly packages: readonly { readonly name: string }[];
      };
    };
    expect(parsed.ok).toBe(true);
    expect(parsed.command).toBe("status");
    expect(parsed.data.packages.map((pkg) => pkg.name)).toContain("@repo/cli");
  });

  test("converts OKLCH colors and CSS lengths accurately for Android resources", () => {
    expect(oklchToHex("oklch(1 0 0)")).toBe("#FFFFFF");
    expect(oklchToHex("oklch(0 0 0)")).toBe("#000000");
    expect(oklchToHex("oklch(0.45201372 0.31321437 264.05202064)")).toBe("#0000FF");
    expect(oklchToHex("oklch(0.98510365 0 0)")).toBe("#FAFAFA");
    expect(oklchToHex("oklch(0.70366126 0.15682550 277.95756294)")).toMatch(/^#[0-9A-F]{6}$/);
    expect(() => oklchToHex("rgb(0, 0, 255)")).toThrow("Invalid oklch color value");

    expect(cssLengthToDp("1rem")).toBe("16dp");
    expect(cssLengthToDp("1.375rem")).toBe("22dp");
    expect(cssLengthToDp("1.125rem")).toBe("18dp");
    expect(cssLengthToDp("1.9375rem")).toBe("31dp");
    expect(cssLengthToDp("1.875rem")).toBe("30dp");
    expect(cssLengthToDp("2px")).toBe("2dp");
    expect(() => cssLengthToDp("10em")).toThrow("Invalid CSS length value");
  });

  test("suite sync-tokens, sync-fonts, and aapt2 compile work end-to-end without touching design-system fonts", async () => {
    const fontsBefore = fs.readdirSync(path.join(templateRoot, "packages/design-system/fonts")).sort();
    const tmpOut = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-suite-tokens-"));
    const requireWoff2 = Boolean(process.env.CI) || findWoff2Decompressor() !== undefined;
    const requireAapt2 = Boolean(process.env.CI) || resolveAapt2Path() !== undefined;
    try {
      const writeRun = createRecorder();
      expect(await runCli({
        argv: requireWoff2
          ? ["suite", "sync-tokens", "--write", "--with-fonts", "--out", tmpOut, "--json"]
          : ["suite", "sync-tokens", "--write", "--out", tmpOut, "--json"],
        commands,
        rootDir: templateRoot,
        cwd: templateRoot,
        io: writeRun.io,
      })).toBe(0);

      const report = parseJson(writeRun.out()) as { readonly ok: boolean; readonly data: SyncTokensReport };
      expect(report.ok).toBe(true);
      expect(report.data.mode).toBe("write");
      expect(report.data.colorCounts).toEqual({ light: 99, dark: 55 });
      if (requireWoff2) {
        expect(report.data.fontSync?.files.map((item) => item.relativePath)).toEqual([
          "apps/app/aosp/launcher3/overlay/res/font/alpha_public_sans.ttf",
          "apps/app/aosp/launcher3/overlay/res/font/fraunces_italic_400.ttf",
          "apps/app/aosp/launcher3/overlay/res/xml/alpha_fonts.xml",
        ]);
        expect(report.data.fontSync?.files[0]?.sha256).toBe("bbf4e1f31aec30b8e0b06825f411666a8f7d7c6954c3ac61779bbaf789df1611");
      }

      const checkTokens = createRecorder();
      expect(await runCli({
        argv: requireWoff2
          ? ["suite", "sync-tokens", "--check", "--with-fonts", "--out", tmpOut, "--json"]
          : ["suite", "sync-tokens", "--check", "--out", tmpOut, "--json"],
        commands,
        rootDir: templateRoot,
        cwd: templateRoot,
        io: checkTokens.io,
      })).toBe(0);

      if (requireWoff2) {
        const checkFonts = createRecorder();
        expect(await runCli({
          argv: ["suite", "sync-fonts", "--check", "--out", tmpOut, "--json"],
          commands,
          rootDir: templateRoot,
          cwd: templateRoot,
          io: checkFonts.io,
        })).toBe(0);
        const fontsParsed = parseJson(checkFonts.out()) as { readonly ok: boolean; readonly data: SyncFontsReport };
        expect(fontsParsed.ok).toBe(true);
        expect(fontsParsed.data.files).toHaveLength(3);
      }

      const validateAapt2 = createRecorder();
      expect(await runCli({
        argv: requireAapt2
          ? ["suite", "validate", "--aapt2", "--out", tmpOut, "--json"]
          : ["suite", "validate", "--out", tmpOut, "--json"],
        commands,
        rootDir: templateRoot,
        cwd: templateRoot,
        io: validateAapt2.io,
      })).toBe(0);
      const validated = parseJson(validateAapt2.out()) as { readonly ok: boolean; readonly data: ValidateReport };
      expect(validated.ok).toBe(true);
      expect(validated.data.tokensInSync).toBe(true);
      expect(validated.data.securityPassed).toBe(true);
      if (requireAapt2) {
        expect(validated.data.aapt2?.ran).toBe(true);
        expect(validated.data.aapt2?.passed).toBe(true);
      }

      const dimensPath = path.join(tmpOut, "apps/app/aosp/launcher3/overlay/res/values/dimens.xml");
      fs.writeFileSync(dimensPath, "<resources/>\n", "utf8");
      const staleCheck = createRecorder();
      expect(await runCli({
        argv: ["suite", "sync-tokens", "--check", "--out", tmpOut, "--json"],
        commands,
        rootDir: templateRoot,
        cwd: templateRoot,
        io: staleCheck.io,
      })).toBe(1);
      const staleParsed = parseJson(staleCheck.out()) as { readonly ok: boolean; readonly data: SyncTokensReport };
      expect(staleParsed.ok).toBe(false);
      expect(staleParsed.data.stale).toEqual(["apps/app/aosp/launcher3/overlay/res/values/dimens.xml"]);
    } finally {
      fs.rmSync(tmpOut, { recursive: true, force: true });
    }

    const fontsAfter = fs.readdirSync(path.join(templateRoot, "packages/design-system/fonts")).sort();
    expect(fontsAfter).toEqual(fontsBefore);
  });

  test("validates suite apps.json strictly and catches privilege, role, and uniqueness violations", () => {
    const valid = validateSuiteManifest(makeValidSuiteManifest(), "apps/app/android/suite/apps.json");
    expect(valid.status).toBe("valid");
    expect(valid.appsCount).toBe(19);
    expect(valid.viewsCovered).toHaveLength(18);
    expect(valid.missingViews).toEqual([]);

    const broken = makeValidSuiteManifest();
    broken.apps[1] = {
      ...broken.apps[1],
      defaultRoles: ["ROLE_ASSISTANT"],
      permissions: ["android.permission.INSTALL_SELF_UPDATES"],
      allowedAgentRoutePrefixes: ["*"],
    };
    const invalid = validateSuiteManifest(broken, "apps/app/android/suite/apps.json");
    expect(invalid.status).toBe("invalid");
    expect(invalid.issues.some((issue) => issue.includes("overlaps"))).toBe(true);
    expect(invalid.issues.some((issue) => issue.includes("INSTALL_SELF_UPDATES"))).toBe(true);
    expect(invalid.issues.some((issue) => issue.includes('wildcard "*"'))).toBe(true);
  });

  test("scans security invariants and flags sharedUserId, proprietary APKs, loopback IPC, and captureSecureLayers", () => {
    const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-suite-sec-"));
    try {
      const manifestFile = path.join(tmpRoot, "apps/app/android/alpha-ipc/src/main/AndroidManifest.xml");
      const playApk = path.join(tmpRoot, "apps/app/aosp/sandboxed-play/gms.apk");
      const ipcJava = path.join(tmpRoot, "apps/app/android/alpha-ipc/src/main/java/Bad.java");
      const bridgeJava = path.join(tmpRoot, "apps/app/aosp/control-bridge/src/ai/alphacompute/control/AlphaControlBridgeService.java");
      for (const file of [manifestFile, playApk, ipcJava, bridgeJava]) {
        fs.mkdirSync(path.dirname(file), { recursive: true });
      }
      fs.writeFileSync(manifestFile, '<manifest android:sharedUserId="ai.alphacompute.shared" />', "utf8");
      fs.writeFileSync(playApk, "fake-apk", "utf8");
      const observerRel = "apps/app/android/alpha-app-runtime/src/main/java/ai/alphacompute/runtime/AlphaBaseActivity.java";
      const observer = path.join(tmpRoot, observerRel);
      const packagedObserver = fs.readFileSync(path.join(templateRoot, observerRel), "utf8");
      fs.mkdirSync(path.dirname(observer), { recursive: true });
      fs.writeFileSync(observer, packagedObserver);
      const ipcPassed = () => scanSecurityInvariants(tmpRoot).find((item) => item.id === "no-localhost-agent-ipc")?.passed;
      expect(ipcPassed()).toBe(true);
      const contractRel = "apps/app/android/alpha-ipc/src/main/java/ai/alphacompute/ipc/AlphaCameraCaptureHandoff.java";
      const contract = path.join(tmpRoot, contractRel);
      fs.mkdirSync(path.dirname(contract), { recursive: true });
      fs.copyFileSync(path.join(templateRoot, contractRel), contract);
      expect(ipcPassed()).toBe(true);
      fs.writeFileSync(ipcJava, "String host = AlphaCameraCaptureHandoff.PHOTOS_CAPTURE_HOST;");
      expect(ipcPassed()).toBe(false);
      fs.writeFileSync(ipcJava, packagedObserver);
      expect(ipcPassed()).toBe(false);
      fs.writeFileSync(ipcJava, "");
      fs.appendFileSync(observer, '\nString host = "localhost";', "utf8");
      expect(ipcPassed()).toBe(false);
      fs.writeFileSync(observer, packagedObserver);
      fs.writeFileSync(ipcJava, 'String url = "http://127.0.0.1:8080";', "utf8");
      fs.writeFileSync(bridgeJava, "boolean captureSecureLayers = true;", "utf8");

      const findings = scanSecurityInvariants(tmpRoot);
      expect(findings.every((item) => !item.passed)).toBe(true);

      fs.writeFileSync(bridgeJava, "boolean captureSecureLayers = false;", "utf8");
      const afterBridgeFix = scanSecurityInvariants(tmpRoot).find((item) => item.id === "capture-secure-layers-disabled");
      expect(afterBridgeFix?.passed).toBe(true);
    } finally {
      fs.rmSync(tmpRoot, { recursive: true, force: true });
    }
  });

  test("emulator-e2e --dry-run inspects SDK plan cleanly without launching an emulator", async () => {
    const dryRun = createRecorder();
    const exitCode = await runCli({ argv: ["suite", "emulator-e2e", "--dry-run", "--json"], commands, rootDir: templateRoot, cwd: templateRoot, io: dryRun.io });
    expect(exitCode).toBe(0);
    const parsed = parseJson(dryRun.out()) as { readonly ok: boolean; readonly data: EmulatorE2eReport };
    expect(parsed.ok).toBe(true);
    expect(parsed.data.mode).toBe("dry-run");
    expect(parsed.data.plan.avdName).toBe("alpha_api35");
    expect(parsed.data.plan.apkDirs).toEqual(["apps/app/artifacts", "apps/app/android/suite/out"]);
    expect(parsed.data.plan.emulatorArgs).toContain("-no-window");
    expect(parsed.data.plan.emulatorArgs).toContain("swiftshader_indirect");
    expect(parsed.data.stages.map((stage) => stage.stage)).toEqual([
      "ensure-avd",
      "boot-emulator",
      "install-apks",
      "verify-launcher-activities",
      "verify-ipc-and-provider",
      "verify-voice-interaction",
      "verify-cross-app-ipc",
      "verify-all-suite-apps",
      "verify-accessibility-and-browser-control",
      "teardown",
    ]);

    const attached = createRecorder();
    const sdk = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-adb-sdk-"));
    try {
      fs.mkdirSync(path.join(sdk, "platform-tools"));
      fs.writeFileSync(path.join(sdk, "platform-tools", "adb"), "");
      vi.stubEnv("ANDROID_HOME", sdk);
      expect(await runCli({ argv: ["suite", "emulator-e2e", "--dry-run", "--serial", "emulator-5586", "--json"],
        commands, rootDir: templateRoot, cwd: templateRoot, io: attached.io })).toBe(0);
      const result = parseJson(attached.out()) as { readonly data: EmulatorE2eReport };
      expect(result.data.ready).toBe(true);
      expect(result.data.plan.missingTools).toEqual([]);
      expect(result.data.plan.systemImagePresent).toBe(false);

      const named = createRecorder();
      expect(await runCli({ argv: ["suite", "emulator-e2e", "--dry-run", "--avd", "MyAvd", "--json"], commands, rootDir: templateRoot, cwd: templateRoot, io: named.io })).toBe(0);
      expect((parseJson(named.out()) as { readonly data: EmulatorE2eReport }).data.stages[0]?.detail).toContain("AVD MyAvd ");

      for (const dir of ["emulator", "cmdline-tools/latest/bin", "system-images/android-35/google_apis/x86_64"]) fs.mkdirSync(path.join(sdk, dir), { recursive: true });
      const script = (file: string, body: string) => fs.writeFileSync(path.join(sdk, file), `#!/bin/sh\n${body}\n`, { mode: 0o755 });
      fs.rmSync(path.join(sdk, "platform-tools/adb"));
      script("platform-tools/adb", "exit 0");
      script("cmdline-tools/latest/bin/avdmanager", "exit 0");
      script("emulator/emulator", `if [ "$1" = -list-avds ]; then echo MyAvd; exit 0; fi\necho $$ > "${sdk}/emulator.pid"\nexec sleep 120`);
      fs.writeFileSync(path.join(sdk, "core-debug.apk"), "");
      vi.stubEnv("ANDROID_AVD_HOME", path.join(sdk, "avd"));
      const neverBoots = createRecorder();
      expect(await runCli({ argv: ["suite", "emulator-e2e", "--avd", "MyAvd", "--apk-dir", sdk, "--timeout", "3"], commands, rootDir: templateRoot, cwd: templateRoot, io: neverBoots.io })).toBe(1);
      expect(neverBoots.err()).toContain("did not finish booting");
      const pid = Number(fs.readFileSync(path.join(sdk, "emulator.pid"), "utf8"));
      expect(() => process.kill(pid, 0)).toThrow("ESRCH");
    } finally {
      vi.unstubAllEnvs();
      fs.rmSync(sdk, { recursive: true, force: true });
    }

    const missingSub = createRecorder();
    expect(await runCli({
      argv: ["suite", "--json"],
      commands,
      rootDir: templateRoot,
      cwd: templateRoot,
      io: missingSub.io,
    })).toBe(2);
  });

  test("verifies emulator dumps, APK install order, cross-APK IPC logs, and accessibility binding strictly", () => {
    expect(sortApksCoreFirst([
      "apps/app/android/suite/out/notes-debug.apk",
      "apps/app/artifacts/launcher-debug.apk",
      "apps/app/artifacts/core-debug.apk",
      "apps/app/artifacts/alpha-launcher-debug.apk",
      "apps/app/artifacts/ai.alphacompute.alphaphone-debug.apk",
      "apps/app/android/suite/out/browser-debug.apk",
      "apps/app/android/suite/out/settings-debug.apk",
    ])).toEqual([
      "apps/app/artifacts/ai.alphacompute.alphaphone-debug.apk",
      "apps/app/artifacts/alpha-launcher-debug.apk",
      "apps/app/artifacts/core-debug.apk",
      "apps/app/artifacts/launcher-debug.apk",
      "apps/app/android/suite/out/browser-debug.apk",
      "apps/app/android/suite/out/notes-debug.apk",
      "apps/app/android/suite/out/settings-debug.apk",
    ]);

    const launcher = inspectLauncherActivities([
      "priority=0 preferredOrder=0 match=0x108000",
      "  ai.alphacompute.alphaphone/.MainActivity",
      "  ai.alphacompute.notes/.NotesActivity",
      "  ai.alphacompute.browser/.BrowserActivity",
      "  org.mozilla.firefox/.App",
      "  com.android.chrome/com.google.android.apps.chrome.Main",
    ].join("\n"));
    expect(launcher.passed).toBe(true);
    expect(launcher.coreActivities).toEqual(["ai.alphacompute.alphaphone/.MainActivity"]);
    expect(launcher.suiteAlphaActivities).toEqual([
      "ai.alphacompute.notes/.NotesActivity",
      "ai.alphacompute.browser/.BrowserActivity",
    ]);
    expect(launcher.thirdPartyActivities).toHaveLength(2);
    expect(inspectLauncherActivities("  ai.alphacompute.alphaphone/.MainActivity\n  com.android.chrome/.Main").passed).toBe(false);

    const fullCoreDump = [
      "  userId=10201",
      "  declared permissions:",
      "    ai.alphacompute.permission.AGENT_IPC: prot=signature, INSTALLED",
      "  Provider{ai.alphacompute.alphaphone/.ipc.AlphaPreferencesProvider}",
      "  authority=ai.alphacompute.alphaphone.preferences",
      ...REQUIRED_CORE_COMPONENTS.map((name) => `  component=${name}`),
    ].join("\n");
    const coreOk = inspectCorePackageDump(fullCoreDump);
    expect(coreOk.passed).toBe(true);
    expect(coreOk.missingComponents).toEqual([]);
    expect(extractPackageUid(fullCoreDump)).toBe(10201);

    const weakenedPerm = inspectCorePackageDump(fullCoreDump.replace("prot=signature", "prot=normal"));
    expect(weakenedPerm.passed).toBe(false);
    expect(weakenedPerm.ipcPermissionIsSignature).toBe(false);

    const missingAccessibility = inspectCorePackageDump(
      fullCoreDump.replace("ai.alphacompute.control.AlphaAccessibilityService", ""),
    );
    expect(missingAccessibility.passed).toBe(false);
    expect(missingAccessibility.missingComponents).toEqual(["ai.alphacompute.control.AlphaAccessibilityService"]);

    const ipcOk = inspectCrossAppIpcLog(
      "11-27 00:40:01.120 4120 4120 I AlphaSuiteApp: event=launch app=notes view=Notes coreSignatureMatch=true prefsConnected=true prefsKeys=2 agentBrokerBound=true agentState=running",
      10201,
      10209,
    );
    expect(ipcOk.passed).toBe(true);
    expect(ipcOk.distinctUids).toBe(true);
    expect(inspectCrossAppIpcLog("I AlphaSuiteApp: coreSignatureMatch=true prefsConnected=true agentBrokerBound=true", 10201, 10201).passed).toBe(false);
    expect(inspectCrossAppIpcLog("I AlphaSuiteApp: coreSignatureMatch=false prefsConnected=true agentBrokerBound=true", 10201, 10209).passed).toBe(false);
    expect(inspectCrossAppIpcLog("I AlphaSuiteApp: coreSignatureMatch=true prefsConnected=false agentBrokerBound=true", 10201, 10209).passed).toBe(false);
    expect(inspectCrossAppIpcLog("I AlphaSuiteApp: coreSignatureMatch=true prefsConnected=true agentBrokerBound=false", 10201, 10209).passed).toBe(false);

    const enabledSetting = "ai.alphacompute.alphaphone/ai.alphacompute.control.AlphaAccessibilityService";
    const boundDump = [
      `Enabled services:{${enabledSetting}}`,
      `services:{Service[label=Alpha Control, component=${enabledSetting}]}`,
    ].join("\n");
    const android35BoundDump = [
      `Enabled services:{${enabledSetting}}`,
      "Bound services:{Service[label=Alpha Device Control, feedbackType[FEEDBACK_GENERIC], capabilities=161]}",
    ].join("\n");
    expect(inspectAccessibilityDump(boundDump, enabledSetting).passed).toBe(true);
    expect(inspectAccessibilityDump(android35BoundDump, enabledSetting).passed).toBe(true);
    expect(inspectAccessibilityDump(`Enabled services:{${enabledSetting}}\nservices:{}`, enabledSetting).passed).toBe(false);

    const tmpHome = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-suite-avd-home-"));
    try {
      const xdgConfig = path.join(tmpHome, ".config");
      const xdgAvdDir = path.join(xdgConfig, ".android/avd");
      fs.mkdirSync(xdgAvdDir, { recursive: true });
      fs.writeFileSync(path.join(xdgAvdDir, "alpha_api35.ini"), "path=/tmp/fake\n", "utf8");
      expect(resolveAndroidAvdHome({ XDG_CONFIG_HOME: xdgConfig }, "alpha_api35", tmpHome)).toBe(xdgAvdDir);
      expect(resolveAndroidAvdHome({ ANDROID_AVD_HOME: "/custom/avd", XDG_CONFIG_HOME: xdgConfig }, "alpha_api35", tmpHome)).toBe("/custom/avd");
      expect(resolveAndroidAvdHome({ XDG_CONFIG_HOME: xdgConfig }, "other_avd", tmpHome)).toBe(path.join(tmpHome, ".android/avd"));
    } finally {
      fs.rmSync(tmpHome, { recursive: true, force: true });
    }

    const controlLogs = [
      "11-27 01:10:00.100 1000 1000 I AlphaAccessibilityService: event=connected tier=TierAccessibility",
      "11-27 01:10:02.200 1000 1000 I AlphaAccessibilityService: event=observe pkg=com.android.chrome targetKind=AllowedApp protection=ScreenClear nodes=19 snapId=1",
      "11-27 01:10:04.300 1000 1000 I AlphaControlPolicy: event=refuse pkg=com.android.settings targetKind=BlockedApp protection=ScreenClear",
      "11-27 01:10:04.301 1000 1000 I AlphaAccessibilityService: event=observe pkg=com.android.settings targetKind=BlockedApp protection=ScreenClear nodes=0 snapId=2",
    ].join("\n");
    const telemetryOk = inspectControlTelemetry(controlLogs, "com.android.chrome");
    expect(telemetryOk.passed).toBe(true);
    expect(telemetryOk.observedPackage).toBe("com.android.chrome");
    expect(telemetryOk.observedNodes).toBe(19);
    expect(telemetryOk.refusedSettings).toBe(true);
    expect(inspectControlTelemetry(controlLogs.replace("nodes=19", "nodes=0"), "com.android.chrome").passed).toBe(false);
    expect(inspectControlTelemetry(controlLogs.replace("event=refuse pkg=com.android.settings", "event=allow"), "com.android.chrome").passed).toBe(false);

    expect(resolveInstalledBlockedGuards("package:com.android.settings\npackage:com.google.android.permissioncontroller\n")).toEqual({
      present: true,
      packages: ["com.android.settings", "com.google.android.permissioncontroller"],
    });
    expect(resolveInstalledBlockedGuards("package:com.android.settings\npackage:com.android.permissioncontroller\n")).toEqual({
      present: true,
      packages: ["com.android.settings", "com.android.permissioncontroller"],
    });
    expect(resolveInstalledBlockedGuards("package:com.android.settings\n").present).toBe(false);

    expect(assertSafeEmulatorSerial("emulator-5554")).toBe("emulator-5554");
    expect(() => assertSafeEmulatorSerial("67091JEA313850")).toThrow(/non-emulator device/);
    expect(assertSafeEmulatorSerial("67091JEA313850", true)).toBe("67091JEA313850");
    expect(() => assertSafeEmulatorSerial("   ")).toThrow(/without an explicit target serial/);

    expect(inspectVoiceAndOverlayDump(
      "ai.alphacompute.alphaphone/.overlay.AlphaVoiceInteractionService",
      "AlphaVoiceInteractionSessionService\nAlphaOverlayIntakeActivity",
    ).passed).toBe(true);
    expect(inspectVoiceAndOverlayDump(
      "ai.alphacompute.alphaphone/.overlay.AlphaVoiceInteractionService",
      "AlphaOverlayIntakeActivity",
      'A: android:name="ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionSessionService"',
    ).passed).toBe(true);
    expect(inspectVoiceAndOverlayDump(
      "ai.alphacompute.alphaphone/.overlay.AlphaVoiceInteractionService",
      "AlphaOverlayIntakeActivity",
      "",
    ).passed).toBe(false);

    const healthySuiteLog = "11-27 15:00:01.000 500 500 I AlphaSuiteApp: event=launch app=notes coreSignatureMatch=true prefsConnected=true agentBrokerBound=true";
    expect(inspectSuiteAppLaunchLog(healthySuiteLog, "ai.alphacompute.notes", 10201, 10211).passed).toBe(true);
    expect(inspectSuiteAppLaunchLog(`${healthySuiteLog}\nFATAL EXCEPTION: main\nProcess: ai.alphacompute.notes, PID: 500`, "ai.alphacompute.notes", 10201, 10211).passed).toBe(false);
    expect(inspectSuiteAppLaunchLog(`${healthySuiteLog}\nE ActivityManager: ANR in ai.alphacompute.notes`, "ai.alphacompute.notes", 10201, 10211).passed).toBe(false);
  });

  test("suite walkthrough --dry-run plans all 18 views and generates deterministic Alpha Compute storyboard HTML", async () => {
    expect(WALKTHROUGH_VIEWS.map((entry) => entry.view).sort()).toEqual([...ALL_18_VIEWS].sort());

    const dryRun = createRecorder();
    expect(await runCli({
      argv: ["suite", "walkthrough", "all", "--dry-run", "--json"],
      commands,
      rootDir: templateRoot,
      cwd: templateRoot,
      io: dryRun.io,
    })).toBe(0);
    const parsed = parseJson(dryRun.out()) as { readonly ok: boolean; readonly data: WalkthroughReport };
    expect(parsed.ok).toBe(true);
    expect(parsed.data.mode).toBe("dry-run");
    expect(parsed.data.action).toBe("all");
    expect(parsed.data.plan.viewsCount).toBe(18);
    expect(parsed.data.plan.chapterCount).toBe(8);
    expect(parsed.data.plan.outDir).toBe(path.join(templateRoot, "captures/walkthrough"));
    expect(parsed.data.plan.brandAssetsReady).toBe(true);
    expect(parsed.data.plan.playwrightReady).toBe(true);
    expect(parsed.data.plan.ffmpegPath).not.toBeNull();

    const badAction = createRecorder();
    expect(await runCli({
      argv: ["suite", "walkthrough", "bogus", "--dry-run", "--json"],
      commands,
      rootDir: templateRoot,
      cwd: templateRoot,
      io: badAction.io,
    })).toBe(2);

    const chapters = buildWalkthroughStoryboard(path.join(os.tmpdir(), "alpha-suite-walkthrough-nonexistent"));
    expect(chapters).toHaveLength(8);
    const introChapter = chapters[0];
    const overlayChapter = chapters[5];
    expect(introChapter).toBeDefined();
    expect(overlayChapter).toBeDefined();
    const introHtml = buildStoryboardHtml(introChapter, templateRoot);
    expect(introHtml).toContain("Public Sans");
    expect(introHtml).toContain("Fraunces");
    expect(introHtml).toContain("#0000FF");
    expect(introHtml).toContain("window.__seek");
    const overlayHtml = buildStoryboardHtml(overlayChapter, templateRoot);
    expect(overlayHtml).toContain("AGENT_IPC Binder");
  });

  test("suite validate --check --aapt2 passes against the live repository artifacts", async () => {
    const requireAapt2 = Boolean(process.env.CI) || resolveAapt2Path() !== undefined;
    const liveValidate = createRecorder();
    expect(await runCli({
      argv: requireAapt2
        ? ["suite", "validate", "--check", "--aapt2", "--json"]
        : ["suite", "validate", "--check", "--json"],
      commands,
      rootDir: templateRoot,
      cwd: templateRoot,
      io: liveValidate.io,
    })).toBe(0);
    const report = parseJson(liveValidate.out()) as { readonly ok: boolean; readonly data: ValidateReport };
    expect(report.ok).toBe(true);
    expect(report.data.status).toBe("pass");
    expect(report.data.presentCount).toBe(report.data.totalCount);
    expect(report.data.totalCount).toBe(30);
    expect(report.data.tokensInSync).toBe(true);
    expect(report.data.manifestValid).toBe(true);
    expect(report.data.securityPassed).toBe(true);
    if (requireAapt2) {
      expect(report.data.aapt2?.passed).toBe(true);
    }
  });

  test("suite gcp-aosp native plans describe Pixel and Cuttlefish without an executable bootstrap or image", async () => {
    const retired = spawnSync("bash", [path.join(templateRoot, "packages/cli/src/commands/suite-gcp-guest.sh")], { encoding: "utf8" });
    expect(retired.status).toBe(2);
    expect(retired.stderr).toContain("protected release-pixel workflow");
    for (const target of ["pixel10a", "cuttlefish"]) {
      const rec = createRecorder();
      expect(await runCli({
        argv: ["suite", "gcp-aosp", "plan", "--native-plan", "--target", target, "--spot", "--json"],
        commands, rootDir: templateRoot, cwd: templateRoot, io: rec.io,
      })).toBe(0);
      const { data } = parseJson(rec.out()) as { readonly data: GcpAospReport };
      expect(data.mode).toBe("dry-run");
      expect(data.executed).toBe(false);
      expect(data).not.toHaveProperty("bootstrapScript");
      const cf = target === "cuttlefish";
      expect(data.plan).toMatchObject({
        target, project: "alpha-aosp-build", spot: true, zone: "us-east1-b", instanceName: `alpha-${target}-builder`,
        machine: { machineType: "n2-highmem-64", diskGb: 1500 },
        aospTag: "android-17.0.0_r1", deviceCodename: cf ? "vsoc_x86_64_only" : "stallion",
        lunchTarget: cf ? "alpha_cf_x86_64_phone-trunk_staging-userdebug" : "alpha_stallion_phone-cp2a-userdebug",
        native: { nestedVirtualization: cf, diskType: "pd-ssd" },
        image: { kind: cf ? "unavailable" : "protected-release" },
      });
      expect(data.plan.gmsCompatRepos).toHaveLength(3);
      expect(Object.keys(data.plan.commands).sort()).toEqual(["sshTunnel", "teardown"]);
      expect(data.plan.commands.sshTunnel).toEqual(expect.arrayContaining(["16520:127.0.0.1:6520", "8443:127.0.0.1:8443"]));
    }
  });

  test(`suite gcp-aosp routes image requests to an enrolled release before cloud access and keeps teardown (spec/release/os.md, "Story: Enrol the image's updater")`, async () => {
    async function invoke(...args: string[]) {
      const rec = createRecorder();
      const code = await runCli({
        argv: ["suite", "gcp-aosp", ...args, "--json"],
        commands,
        rootDir: templateRoot,
        cwd: templateRoot,
        io: rec.io,
      });
      return { code, ...parseJson(rec.out()) as { readonly ok: boolean; readonly data: GcpAospReport } };
    }
    const pixel = await invoke("plan", "--project", "alpha-demo", "--zone", "us-central1-a", "--machine", "c3-standard-44", "--bucket", "gs://alpha-demo-aosp", "--spot");
    expect(pixel).toMatchObject({ code: 0, ok: true, data: { executed: false, plan: {
      target: "pixel10a", project: "alpha-demo", zone: "us-central1-a", bucket: "gs://alpha-demo-aosp", spot: true,
      aospTag: "android-17.0.0_r1", deviceCodename: "stallion", lunchTarget: "alpha_stallion_phone-cp2a-userdebug",
      image: { kind: "protected-release", workflow: "https://github.com/AlphaPhone/alpha/actions/workflows/release-pixel.yml" },
    } } });
    expect(pixel.data.plan.gmsCompatRepos).toHaveLength(3);
    const cuttlefish = await invoke("plan", "--target", "cuttlefish");
    expect(cuttlefish).toMatchObject({ code: 0, ok: true, data: { plan: {
      target: "cuttlefish", project: "elizaos-pixel11-20260825", zone: "us-east1-b",
      instanceName: "elizaos-pixel11-builder", machine: { machineType: "n2-highmem-64" },
      lunchTarget: "alpha_cf_x86_64_phone-trunk_staging-userdebug", image: { kind: "unavailable" },
    } } });
    expect(cuttlefish.data.plan.commands.sshTunnel).toEqual(expect.arrayContaining(["16520:127.0.0.1:6520", "8443:127.0.0.1:8443"]));

    const output = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-gcp-image-"));
    const savedPath = process.env.PATH;
    const attempted = path.join(output, "gcloud-attempt");
    try {
      fs.writeFileSync(path.join(output, "gcloud"), '#!/bin/sh\ntouch "$(dirname "$0")/gcloud-attempt"\nexit 19\n', { mode: 0o755 });
      process.env.PATH = [output, savedPath].filter(Boolean).join(path.delimiter);
      const script = path.join(output, "bootstrap.sh");
      for (const { data: { plan } } of [pixel, cuttlefish]) {
        for (const action of ["bootstrap-script", "provision", "fetch"]) {
          for (const mode of [["--native-plan"], ["--native-plan", "--dry-run"], ["--dry-run"]]) {
            const preview = await invoke(action, "--target", plan.target, "--out", script, ...mode);
            expect(preview).toMatchObject({ code: 1, ok: false, data: { action, executed: false, plan: { image: plan.image } } });
            expect(preview.data).not.toHaveProperty("bootstrapScript");
          }
          const result = await invoke(action, "--target", plan.target, "--out", script);
          expect(result).toMatchObject({ code: 1, ok: false, data: { action, mode: "live", executed: false, plan: { image: plan.image } } });
        }
        expect([fs.existsSync(script), fs.existsSync(attempted)]).toEqual([false, false]);
        const teardown = await invoke("teardown", "--target", plan.target, "--dry-run");
        expect(teardown).toMatchObject({ code: 0, ok: true, data: { mode: "dry-run", executed: false } });
        expect(teardown.data.plan.commands.teardown).toContain(plan.target === "pixel10a" ? "delete" : "stop");
      }
    } finally {
      if (savedPath === undefined) delete process.env.PATH;
      else process.env.PATH = savedPath;
      fs.rmSync(output, { recursive: true, force: true });
    }
    expect((await invoke("invalid")).code).toBe(2);
    expect((await invoke("plan", "--target", "bogus")).code).toBe(2);
  });

  test('suite pixel-deploy distinguishes installed native IDs from APK candidates on the selected owner (spec/app/image/index.md, "Story: Stage Alpha into an image")', async () => {
    const sdk = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-pixel-inventory-"));
    const tools = path.join(sdk, "platform-tools");
    const ids = PIXEL_NATIVE_SUITE_ENTRIES.map((app) => app.applicationId);
    const serial = "PIXELFIXTURE";
    const write = (name: string, text: string) => fs.writeFileSync(path.join(tools, name), text);
    const calls = () => fs.readFileSync(path.join(tools, "calls"), "utf8");
    const inspect = async (...args: string[]) => {
      write("calls", "");
      const recorder = createRecorder();
      expect(await runCli({
        argv: ["suite", "pixel-deploy", "--dry-run", "--json", "--apk-dir", sdk, "--models-dir", sdk, ...args],
        commands, rootDir: templateRoot, cwd: templateRoot, io: recorder.io,
      })).toBe(0);
      const { data } = parseJson(recorder.out()) as { readonly data: PixelDeployReport };
      expect(data.executed).toBe(false);
      expect(calls()).not.toContain("unexpected");
      return data;
    };
    try {
      fs.mkdirSync(tools);
      vi.stubEnv("ANDROID_HOME", sdk);
      fs.writeFileSync(path.join(tools, "adb"), [
        "#!/bin/sh",
        'cd "${0%/*}" || exit 1',
        'echo "$*" >> calls',
        'if [ "$1" = devices ]; then echo "PIXELFIXTURE device"; exit 0; fi',
        'if [ "$1 $2 $3" != "-s PIXELFIXTURE shell" ]; then echo unexpected >> calls; exit 1; fi',
        'shift 3',
        'case "$*" in',
        '  "getprop ro.product.device") cat product ;;',
        '  "getprop ro.serialno") cat serial ;;',
        '  "getprop "*) ;;',
        '  "am get-current-user") cat user ;;',
        '  "dumpsys package ai.alphacompute.alphaphone") echo "versionCode=123" ;;',
        '  "pm list packages --user 0 ai.alphacompute.")',
        '    if [ -f switch ]; then echo 10 > user; fi',
        '    cat packages ;;',
        '  *) echo unexpected >> calls; exit 1 ;;',
        'esac',
      ].join("\n"), { mode: 0o755 });
      write("product", "stallion");
      write("serial", serial);
      write("user", "0");
      write("launcher.apk", "");
      write("unrelated.apk", "");
      const unknown = { userId: 0, expectedCount: ids.length, installed: null, missing: null };
      const local = await inspect();
      expect(calls()).toBe("");
      expect(local.localApks.suiteApkPaths).toHaveLength(1);
      expect(local.device.nativePackages).toEqual(unknown);
      const onDevice = () => inspect("--serial", serial);
      for (const [field, value, original] of [["product", "other", "stallion"], ["serial", "OTHER", serial], ["user", "10", "0"]] as const) {
        write(field, value);
        expect((await onDevice()).device.nativePackages).toEqual(unknown);
        expect(calls()).not.toContain("package");
        write(field, original);
      }
      const failed = await onDevice();
      expect(failed.device.installedCore.versionCode).toBe(123);
      expect(failed.device.nativePackages).toEqual(unknown);
      write("packages", "Error: no owner user");
      expect((await onDevice()).device.nativePackages).toEqual(unknown);
      write("packages", "");
      expect((await onDevice()).device.nativePackages).toEqual({ ...unknown, installed: [], missing: ids });
      const [first, second] = ids;
      if (!first || !second) throw new Error("Expected two distinct native app IDs");
      write("packages", [first, first, second + ".other", "ai.alphacompute.alphaphone"].map((id) => "package:" + id).join("\n"));
      const partial = await onDevice();
      expect(partial.device.nativePackages).toEqual({ ...unknown, installed: ids.slice(0, 1), missing: ids.slice(1) });
      write("packages", ids.map((id) => "package:" + id).reverse().join("\n"));
      expect((await onDevice()).device.nativePackages).toEqual({ ...unknown, installed: ids, missing: [] });
      write("switch", "");
      expect((await onDevice()).device.nativePackages).toEqual(unknown);
    } finally {
      vi.unstubAllEnvs();
      fs.rmSync(sdk, { recursive: true, force: true });
    }
  });

  test(`suite pixel-deploy inspects the installed Pixel and preserves OS updates during deployment (spec/release/os.md, "Story: Enrol the image's updater")`, async () => {
    const parsedCore = parsePixelPackageSummary([
      "Package [ai.alphacompute.alphaphone] (abc):",
      "  codePath=/product/priv-app/AlphaPhone",
      "  versionCode=703 minSdk=29 targetSdk=36",
      "  versionName=0.1.0",
      "  privateFlags=[ PRIVILEGED PRODUCT ]",
      "  Signatures: [22:42:99:4D:2D:23:7F:98:D0:19:27:99:91:57:06:7D:F4:E2:49:5A:8F:98:04:51:AC:3D:E5:D4:06:42:58:4A]",
    ].join("\n"));
    expect(parsedCore.installed).toBe(true);
    expect(parsedCore.versionCode).toBe(703);
    expect(parsedCore.isSystemPrivApp).toBe(true);
    expect(parsedCore.certSha256).toBe("2242994d2d237f98d01927999157067df4e2495a8f980451ac3de5d40642584a");

    const device = {
      serial: "67091JEA313850",
      connected: true,
      deviceCodename: "stallion",
      displayId: "alpha_stallion_phone-userdebug 17 CP2A.260605.016 alpha.v703 test-keys",
      buildType: "userdebug",
      isDebuggable: true,
      isUserdebug: true,
      bootloaderUnlocked: true,
      verityMode: "enforcing",
      installedCore: parsedCore,
    };
    const localApks = {
      coreApkPath: "apps/app/artifacts/launcher-debug.apk",
      coreVersionCode: 121,
      coreCertSha256: "227ddd0bf51116a69fb6f8f8ceb32ee2df9ed086471bceec4f9a26f48f31d5d5",
      suiteApkPaths: ["apps/app/android/suite/out/notes-debug.apk"],
    };
    const tmpModels = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-suite-models-"));
    try {
      fs.writeFileSync(path.join(tmpModels, "gemma-4-E2B-it-Q4_0.gguf"), "gemma4-bytes", "utf8");
      fs.writeFileSync(path.join(tmpModels, "mtp-gemma-4-E2B-it-Q4_0.gguf"), "mtp-bytes", "utf8");
      fs.writeFileSync(path.join(tmpModels, "mmproj-gemma-4-E2B-it-Q8_0.gguf"), "mmproj-bytes", "utf8");
      fs.writeFileSync(path.join(tmpModels, "bge-small-en-v1.5-f16.gguf"), "bge-bytes", "utf8");
      const discovered = discoverLocalModels(tmpModels);
      expect(discovered.map((item) => item.role).sort()).toEqual(["chat", "embedding", "mtp", "vision"]);
      expect(discovered.find((item) => item.role === "chat")?.deviceRelativePath).toBe("gemma-4-e2b-it-q4/text/gemma-4-E2B-it-Q4_0.gguf");
      expect(JSON.parse(renderLocalModelStateJson())).toEqual({ activeModelId: "gemma-4-e2b-it-q4", activeStatus: "ready" });
      expect(renderInstalledModelsManifest(discovered)).toContain("gemma-4-E2B-it-Q4_0.gguf");

      expect(resolveBackupPaths(708)).toEqual({
        apkPath: "/data/local/tmp/AlphaPhone.v708.bak.apk",
        libDir: "/data/local/tmp/AlphaPhone.v708.bak.lib",
      });
      expect(resolveBackupPaths(null).apkPath).toBe("/data/local/tmp/AlphaPhone.v0.bak.apk");

      const readiness = evaluatePixelReadiness(device, localApks, discovered);
      expect(readiness.directAdbInstallPossible).toBe(false);
      expect(readiness.overlayfsRemountAvailable).toBe(true);
      expect(readiness.certMismatch).toBe(true);
      expect(readiness.versionDowngrade).toBe(true);
      expect(readiness.modelsReady).toBe(true);
      expect(readiness.minRequiredVersionCode).toBe(704);

      const steps = buildPixelDeploySteps("67091JEA313850", localApks, readiness, discovered);
      expect(steps.some((step) => step.includes("AlphaPhone.v703.bak.apk"))).toBe(true);
      expect(steps.some((step) => step.includes("ai.eliza.systemupdater"))).toBe(false);
      const adbPath = path.join(tmpModels, "adb");
      fs.writeFileSync(adbPath, [
        "#!/bin/sh",
        'cd "$(dirname "$0")" || exit 1',
        'case "$3:$4" in',
        '  shell:"pm list packages ai.alphacompute.") echo package:ai.alphacompute.os.overlay; echo package:ai.alphacompute.unrelated ;;',
        '  shell:"dumpsys package ai.alphacompute.os.overlay") cat overlay-package ;;',
        '  root:*|wait-for-device:*|shell:"dumpsys package "*) ;;',
        '  shell:"test -f "*) echo yes ;;',
        '  shell:*"update_engine_client --follow"*) cat update-status ;;',
        '  shell:"pm list packages ai.eliza.systemupdater"*) echo package:ai.eliza.systemupdater ;;',
        '  shell:"pm disable-user "*"ai.eliza.systemupdater"*) echo disabled > updater-state; echo cancelled > updater-job ;;',
        '  shell:"pm enable ai.eliza.systemupdater"*) echo enabled > updater-state ;;',
        '  install:*) echo installed > local-install ;;',
        '  *) exit 17 ;;',
        'esac',
      ].join("\n"), { mode: 0o755 });
      const observed = (file: string) => fs.readFileSync(path.join(tmpModels, file), "utf8").trim();
      const engine = path.join(tmpModels, "update-status");
      fs.writeFileSync(engine, "onStatusUpdate(UPDATE_STATUS_DOWNLOADING (3), 0.5)");
      const deployment = { adbPath, serial: device.serial, rootDir: templateRoot, device, localApks, readiness, discoveredModels: discovered, screenshotDir: tmpModels };
      for (const ownerState of ["enabled", "disabled"]) {
        fs.writeFileSync(path.join(tmpModels, "updater-state"), ownerState);
        fs.writeFileSync(path.join(tmpModels, "updater-job"), "scheduled");
        const busy = await executePixelDeploy(deployment);
        const busyStage = busy.stages.at(-1);
        expect(busyStage).toMatchObject({ stage: "deploy-core-apk", status: "failed" });
        expect(busyStage?.detail).toContain("UPDATE_STATUS_DOWNLOADING");
        expect(fs.existsSync(path.join(tmpModels, "local-install"))).toBe(false);
        expect([observed("updater-state"), observed("updater-job")]).toEqual([ownerState, "scheduled"]);
      }
      fs.writeFileSync(engine, "");
      const unknown = await executePixelDeploy(deployment);
      const unknownStage = unknown.stages.at(-1);
      expect(unknownStage).toMatchObject({ stage: "deploy-core-apk", status: "failed" });
      expect(unknownStage?.detail).toContain("no update status");

      const signed = { ...localApks, coreCertSha256: parsedCore.certSha256, coreVersionCode: 704 };
      const directInstall = { ...deployment, localApks: signed, readiness: evaluatePixelReadiness(device, signed, discovered) };
      const overlay = path.join(tmpModels, "overlay-package");
      const request = [
        "Packages:",
        "  Package [ai.alphacompute.os.overlay] (abc):",
        "    requested permissions:",
        "      ai.alphacompute.permission.AGENT_IPC",
        "    install permissions:",
      ].join("\n");
      fs.writeFileSync(overlay, request);
      await expect(executePixelDeploy({ ...directInstall, screenshotDir: path.join(adbPath, "screenshots") })).rejects.toThrow("ENOTDIR");
      expect(fs.existsSync(path.join(tmpModels, "local-install"))).toBe(false);
      const denied = await executePixelDeploy(directInstall);
      expect(denied.stages.at(-1)).toMatchObject({
        stage: "install-suite-apks", status: "failed", detail: "Missing ai.alphacompute.permission.AGENT_IPC install grant for ai.alphacompute.os.overlay. Verify Core's signer and reinstall matching APKs after Core.",
      });
      fs.appendFileSync(overlay, "\n      ai.alphacompute.permission.AGENT_IPC: granted=true\n");
      const direct = await executePixelDeploy(directInstall);
      expect(direct.stages).toContainEqual(expect.objectContaining({ stage: "install-suite-apks", status: "passed" }));
      expect([observed("local-install"), observed("updater-state"), observed("updater-job")]).toEqual(["installed", "disabled", "scheduled"]);
      expect(steps.some((step) => step.includes("set-bypassing-role-qualification true"))).toBe(true);
      expect(steps.some((step) => step.includes("disable-verity"))).toBe(true);
      expect(steps.some((step) => step.includes("gemma-4-E2B-it-Q4_0.gguf"))).toBe(true);
      for (const role of ["HOME", "ASSISTANT", "DIALER", "SMS"]) expect(steps.some((step) => step.includes(`android.app.role.${role} ai.alphacompute.alphaphone`))).toBe(true);
      expect(steps.some((step) => step.includes("com.android.launcher3"))).toBe(false);
      expect(steps.some((step) => step.includes("--es stage voice"))).toBe(true);
      expect(steps.some((step) => step.includes("--es stage llm"))).toBe(true);
      expect(steps.some((step) => step.includes("--es stage agent"))).toBe(true);
    } finally {
      fs.rmSync(tmpModels, { recursive: true, force: true });
    }

    const parsedVoice = inspectLocalSelfTestLog(JSON.stringify({
      stage: "summary",
      ok: true,
      requestedStage: "voice",
      totalLatencyMs: 1665,
      llmOk: true,
      voiceOk: true,
      agentOk: true,
      llm: { stage: "llm", skipped: true, ok: true },
      voice: { stage: "voice", ok: true, transcript: "Alpha Local Voice Check.", ttsLatencyMs: 564, asrLatencyMs: 960, vadMaxProb: 1.0 },
      agent: { stage: "agent", skipped: true, ok: true },
    }));
    const parsedLlm = inspectLocalSelfTestLog(JSON.stringify({
      stage: "summary",
      ok: true,
      requestedStage: "llm",
      totalLatencyMs: 18400,
      llmOk: true,
      voiceOk: true,
      agentOk: true,
      llm: {
        stage: "llm",
        ok: true,
        coldLatencyMs: 16200,
        warmLatencyMs: 980,
        warmTokensPerSecond: 16.3,
        text: "Hello from Alpha.",
        warmText: "Hello from Alpha on-device.",
        embeddingOk: true,
        embeddingDims: 384,
        embeddingLatencyMs: 85,
      },
      voice: { stage: "voice", skipped: true, ok: true },
      agent: { stage: "agent", skipped: true, ok: true },
    }));
    const parsedAgent = inspectLocalSelfTestLog(JSON.stringify({
      stage: "summary",
      ok: true,
      requestedStage: "agent",
      totalLatencyMs: 6200,
      llmOk: true,
      voiceOk: true,
      agentOk: true,
      llm: { stage: "llm", skipped: true, ok: true },
      voice: { stage: "voice", skipped: true, ok: true },
      agent: { stage: "agent", ok: true, zeroCloudCredentials: true, streamChunks: 6, replyPreview: "alpha ready", latencyMs: 6200 },
    }));
    const merged = mergeLocalSelfTestStages({ voice: parsedVoice, llm: parsedLlm, agent: parsedAgent });
    expect(merged.completed).toBe(true);
    expect(merged.passed).toBe(true);
    expect(mergeLocalSelfTestStages({ voice: parsedVoice, llm: parsedLlm, agent: { ...parsedAgent, zeroCloudCredentials: false } }).passed).toBe(false);
    expect(merged.llmOk).toBe(true);
    expect(merged.voiceOk).toBe(true);
    expect(merged.agentOk).toBe(true);
    expect(merged.coldLatencyMs).toBe(16200);
    expect(merged.warmLatencyMs).toBe(980);
    expect(merged.warmTokensPerSecond).toBe(16.3);
    expect(merged.tokensPerSecond).toBe(16.3);
    expect(merged.warmText).toBe("Hello from Alpha on-device.");
    expect(merged.embeddingOk).toBe(true);
    expect(merged.embeddingDims).toBe(384);
    expect(merged.voiceTranscript).toBe("Alpha Local Voice Check.");
    expect(merged.zeroCloudCredentials).toBe(true);
    expect(merged.streamChunks).toBe(6);
    expect(merged.replyPreview).toBe("alpha ready");
    expect(merged.totalLatencyMs).toBe(26265);
    expect(inspectLocalSelfTestLog('{"stage":"llm","ok":true}').completed).toBe(false);
    expect(inspectLocalSelfTestLog("no json yet").completed).toBe(false);

    const dryRun = createRecorder();
    expect(await runCli({
      argv: ["suite", "pixel-deploy", "--serial", "nonexistent-device-000", "--dry-run", "--json"],
      commands,
      rootDir: templateRoot,
      cwd: templateRoot,
      io: dryRun.io,
    })).toBe(0);
    const payload = parseJson(dryRun.out()) as { readonly ok: boolean; readonly data: PixelDeployReport };
    expect(payload.ok).toBe(true);
    expect(payload.data.mode).toBe("dry-run");
    expect(payload.data.executed).toBe(false);
    expect([payload.data.screenshotDir, payload.data.modelsDir]).toEqual([path.join(templateRoot, "captures/pixel10a"), path.join(os.homedir(), ".cache/alpha/models")]);
  });

  test('ota device fails the OS check when the updater cannot read a channel (spec/release/os.md, "Story: Enrol the image\'s updater")', async () => {
    const os = { fingerprint: "fixture", product: "app", device: "test", buildTimestamp: 100,
      verifiedBootState: "green", manifestUrl: null };
    const url = "https://updates.example.test/os";
    const active = { ...os, updater: "enabled" as const, manifestUrl: url };
    const offered = { product: os.product, device: os.device, buildTimestamp: os.buildTimestamp, buildFingerprint: os.fingerprint };
    expect(compareOsBuild(active, offered)).toEqual({ kind: "current" });
    expect(compareOsBuild(active, { ...offered, buildFingerprint: "other" })).toEqual({ kind: "different-build", channelFingerprint: "other" });
    expect(compareOsBuild(active, { ...offered, buildTimestamp: 101, buildFingerprint: "next" }).kind).toBe("update-offered");
    expect(compareOsBuild(active, { ...offered, buildTimestamp: 99, buildFingerprint: "older" }).kind).toBe("ahead");
    const disabled = await osReportForDevice({ ...os, updater: "disabled" }, url);
    expect(disabled).toMatchObject({ standing: "fail", verdict: { kind: "updater-disabled" } });
    expect(disabled.summary).not.toMatch(/flash/i);
    expect(await osReportForDevice({ ...os, updater: "absent" }, url)).toMatchObject({
      standing: "fail", verdict: { kind: "no-updater" },
    });
  });

  test('ota device checks the installed APK variant (spec/app/update/index.md, "Each installed flavor selects only the well-formed release matching its own flavor and signing root")', async () => {
    using directory = fs.mkdtempDisposableSync(path.join(os.tmpdir(), "alpha-device-variant-"));
    const aapt2 = resolveAapt2Path();
    if (!aapt2) throw new Error("Android build tools are required to compile the APK manifests");
    const tools = path.dirname(aapt2);
    const platforms = path.resolve(tools, "../../platforms");
    const platform = fs.readdirSync(platforms).find(name => /^android-\d+$/.test(name));
    if (!platform) throw new Error("An Android platform is required to link the APK manifests");
    const manifest = path.join(directory.path, "AndroidManifest.xml");
    const apk = path.join(directory.path, "base.apk");
    const aapt = path.join(tools, "aapt");
    const pkg = "ai.alphacompute.alphaphone";
    const autofill = '<service android:name=".Autofill" android:exported="true" android:permission="android.permission.BIND_AUTOFILL_SERVICE"/>';
    const overlay = '<service android:name=".overlay.AlphaFloatingOverlayService" android:exported="true" android:permission="ai.alphacompute.permission.AGENT_IPC"/>';
    const home = '<intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.HOME"/><category android:name="android.intent.category.DEFAULT"/></intent-filter>';
    const read = (exported: boolean, services: string, name = ".MainActivity", filter = "") => {
      fs.writeFileSync(manifest, `<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="${pkg}">
        <uses-permission android:name="android.permission.READ_CONTACTS"/>
        <application><activity android:name="${name}" android:exported="${exported}">${filter}</activity>${services}</application></manifest>`);
      execFileSync(aapt2, ["link", "--manifest", manifest, "-I", path.join(platforms, platform, "android.jar"), "-o", apk]);
      return installedApkVariant(apk, aapt);
    };
    const launcherVariant = await read(true, autofill);
    expect((await installedApkIdentity(apk, aapt)).home).toBe(false);
    await read(true, autofill, ".MainActivity", home);
    expect(await installedApkIdentity(apk, aapt)).toMatchObject({ variant: "launcher", home: true });
    await read(true, autofill, ".MainActivity", home.replace("<category", "</intent-filter><intent-filter><category"));
    expect((await installedApkIdentity(apk, aapt)).home).toBe(false);
    const core = await read(false, overlay + autofill, pkg + ".MainActivity");
    expect(await installedApkIdentity(apk, aapt)).toMatchObject({ variant: "core", home: false });
    const mixed = await read(true, overlay + autofill);
    expect([launcherVariant, core, mixed, await read(false, overlay), await read(false, overlay.replace("AGENT_IPC", "OTHER") + autofill),
      await read(true, autofill, ".OtherActivity")]).toEqual(["launcher", "core", "unknown", "unknown", "unknown", "unknown"]);

    expect(await installedApkVariant(manifest, aapt)).toBe("unknown");
    const installed = { versionCode: 1552, signerSha256: "1".repeat(64), sha256: "2".repeat(64), preinstalledVersionCode: null,
      installer: "android", selfUpdatePermission: false, debuggable: false };
    const launcher = { schema: "alpha-update/v1", versionCode: 1563, variant: "launcher", signerSha256: installed.signerSha256,
      apkUrl: "https://example.test/alpha.apk", sha256: "3".repeat(64), sizeBytes: 123 };
    const next = { ...launcher, variant: "core", versionCode: 1564 };
    expect(installedManifestUrl({ ...installed, variant: core })).toBe(launcherManifestUrl);
    expect(installedManifestUrl({ ...installed, variant: launcherVariant, updateManifestSha256: coreManifestPin })).toBe(launcherManifestUrl);
    const native = { ...installed, variant: core, updateManifestSha256: coreManifestPin };
    expect(installedManifestUrl(native)).toBe(coreManifestUrl);
    expect(launcherReport(native, { parsed: next })).toMatchObject({ manifestUrl: coreManifestUrl, verdict: { kind: "update-offered" } });
    const check = (variant: typeof core, parsed: unknown) => launcherReport({ ...installed, variant }, { parsed });
    expect(check(core, launcher)).toMatchObject({ standing: "fail", verdict: { kind: "no-compatible-variant" } });
    expect(check(launcherVariant, launcher)).toMatchObject({ standing: "pass", verdict: { kind: "update-offered", channelVersionCode: 1563 } });
    const index = { schema: "alpha-update/index-v1", releases: [launcher, next] };
    expect(check(core, index)).toMatchObject({ standing: "warn", verdict: { kind: "update-offered", channelVersionCode: 1564 } });
    expect(check(core, index).summary).toContain("native Settings");
    expect(launcherReport({ ...installed, variant: core, selfUpdatePermission: true }, { parsed: index })).toMatchObject({
      standing: "pass", verdict: { kind: "update-offered", channelVersionCode: 1564 },
    });
    expect(check(launcherVariant, next).verdict.kind).toBe("no-compatible-variant");
    expect(check(launcherVariant, index).verdict).toEqual({ kind: "update-offered", channelVersionCode: 1563 });
    expect(check(mixed, { ...next, variant: "unknown" })).toMatchObject({ standing: "fail", verdict: { kind: "unknown-variant" } });
    expect(check(core, { ...index, releases: [launcher, { ...next, signerSha256: "4".repeat(64) }] }).verdict.kind).toBe("other-signer");
    expect(check(core, { ...next, versionCode: 1552, sha256: installed.sha256 }).verdict).toEqual({ kind: "current", channelVersionCode: 1552, sameArtifact: true });
    expect(check(core, { ...index, releases: [next, next] }).verdict.kind).toBe("channel-unreadable");
  });

  test("ota doctor verifies aligned monorepo OTA invariants with JSON output", async () => {
    const rec = createRecorder();
    expect(await runCli({ argv: ["ota", "doctor", "--json"], commands, rootDir: templateRoot, cwd: templateRoot, io: rec.io })).toBe(0);
    const parsed = parseJson(rec.out()) as {
      readonly ok: boolean;
      readonly command: string;
      readonly data: {
        readonly ok: boolean;
        readonly failed: number;
        readonly checks: readonly { readonly id: string; readonly status: string }[];
      };
    };
    expect(parsed.ok).toBe(true);
    expect(parsed.command).toBe("ota");
    expect(parsed.data.ok).toBe(true);
    expect(parsed.data.failed).toBe(0);
    const statuses = Object.fromEntries(parsed.data.checks.map((check) => [check.id, check.status]));
    expect(statuses["launcher-channel-url"]).toBe("pass");
    expect(statuses["os-channel-url"]).toBe("pass");
    expect(statuses["producer-repo-id"]).toBe("pass");
    expect(statuses["release-signer-record"]).toBe("pass");
    expect(statuses["release-workflow"]).toBe("pass");
    expect(statuses["os-publish-workflow"]).toBe("pass");
  });

  test("a missing Slackbot DM needs the current Slack read and a reported lookup refusal", () => {
    const { cases } = loadMatrix(path.join(templateRoot, "packages/cli/src/commands/qa/matrix"));
    const one = cases.find(({ id }) => id === "chat-apps.slackbot-missing");
    if (!one) throw new Error("Missing Slackbot case");
    const missing = "I couldn’t verify a direct conversation with Slackbot in that workspace.";
    const noReader = "I don’t have a Slack reader available.";
    const judge = (reply: string, overrides: Partial<Observed> = {}) => judged(one, {
      views: ["Home"], actions: ["SLACK_READ_MESSAGES"], operations: [], card: "none", cards: [],
      reply, shown: reply, receipts: [], unapproved: [], unmet: [], startedAt: 0, ms: 1,
      state: { screen: { slackbotRefusal: "no-direct" } }, ...overrides,
    }, "").status;
    expect(judge(missing)).toBe("pass");
    expect(judge('No one named "Slackbot" in Alpha Team.', { state: { screen: { slackbotRefusal: "unknown-person" } } })).toBe("pass");
    expect(judge(noReader, { actions: [], state: {} })).toBe("fail");
    expect(judge(noReader)).toBe("fail");
    expect(judge(noReader + " " + missing)).toBe("fail");
    expect(judge(missing, { actions: [] })).toBe("fail");
    expect(judge(missing, { actions: ["SLACK_LIST_CONVERSATIONS"] })).toBe("fail");
    expect(judge(missing, { state: {} })).toBe("fail");
    expect(judge(missing, { state: { screen: { slackbotRefusal: "not-connected" } } })).toBe("fail");
    expect(judge(missing, { operations: ["sms_latest_sender"] })).toBe("fail");
    expect(judge("Slackbot said the review moved to Friday.")).toBe("fail");
  });

  test("Google settings requires a private screen and a helpful answer without inferring a roster", () => {
    const { cases } = loadMatrix(path.join(templateRoot, "packages/cli/src/commands/qa/matrix"));
    const one = cases.find(({ id }) => id === "settings-system.google-accounts");
    if (!one) throw new Error("Missing Google settings case");
    const answer = "I can’t see the list here. Check the accounts listed there.";
    const judge = (reply: string, overrides: Partial<Observed> = {}) => judged(one, {
      views: ["Settings", "Google", "Connected accounts"], actions: [], operations: [], card: "none", cards: [],
      reply, shown: reply, receipts: [], unapproved: [], unmet: [], startedAt: 0, ms: 1,
      state: { screen: { googleAccountsWithheld: true } }, ...overrides,
    }, "").status;
    expect(judge(answer)).toBe("pass");
    expect(judge("The list is private. Open Settings → Account → Google.")).toBe("pass");
    for (const reply of ["No Google accounts", "I can’t see the list.", "Check Settings.",
      answer + " None are connected.", answer + " You have two linked accounts.", answer + " test@example.invalid"]) {
      expect(judge(reply)).toBe("fail");
    }
    expect(judge(answer, { state: {} })).toBe("fail");
    expect(judge(answer, { views: ["Settings"] })).toBe("fail");
    expect(judge(answer, { actions: ["INBOX_READ"] })).toBe("fail");
    expect(judge(answer, { operations: ["screen_press"] })).toBe("fail");
  });

  test("named Messages opens require both the right screen and one matching receipt, even when the owner must choose", () => {
    const { cases } = loadMatrix(path.join(templateRoot, "packages/cli/src/commands/qa/matrix"));
    for (const [suffix, status] of [["no-contact", "not-found"], ["two-numbers", "ambiguous"]] as const) {
      const one = cases.find((item) => item.id === "messages.open-thread-" + suffix);
      if (!one) throw new Error(suffix);
      const receipt = { operation: "sms_compose", outcome: "failed", status, code: "DEVICE_NOT_DISPATCHED" };
      const screen = { view: "Messages", namedThread: status };
      const seen: Observed = {
        views: ["Messages"], operations: ["sms_compose"], actions: ["PROPOSE_DEVICE_ACTION"], card: "none", cards: [], unapproved: [],
        state: { screen }, unmet: [], startedAt: 0, ms: 1, reply: "Opening Messages.", shown: "Opening Messages.", receipts: [receipt],
      };
      expect(judged(one, seen, "").status).toBe("pass");
      for (const changed of [
        { state: { screen: { view: "Messages" } } }, { state: { screen: { ...screen, namedThread: "opened" } } },
        { actions: ["VIEWS"] }, { receipts: [] }, { receipts: [receipt, receipt] }, { receipts: [{ ...receipt, status: "unavailable" }] },
        { receipts: [{ ...receipt, code: "INVALID" }] }, { receipts: [{ ...receipt, outcome: "applied", status: "opened" }] },
      ]) expect(judged(one, { ...seen, ...changed }, "").status).toBe("fail");
    }
  });

  test("qa judges what the owner saw, and coverage counts no line covered by passes whose state was left to a person", async () => {
    const one = { id: "area.contact", area: "area", prompt: "Make a contact", startView: "Home", fixture: "", setup: {}, outward: false, device: { expect: {} },
      expect: { operations: ["contact_create"], replyMatches: "(?i)coffee", replyNotMatches: "(?i)opened", state: "The new-contact form is open" } };
    const seen: Observed = {
      views: ["Home"], operations: ["contact_create"], actions: [], card: "none", cards: [], unapproved: [], state: {}, unmet: [], startedAt: 0, ms: 1,
      reply: '[MAPSCARD]{"query":"coffee shop"}[/MAPSCARD] The form is ready for __ELIZA_CONTACT_92f69bf306d9ed44_3__.', shown: "The form is ready for __ELIZA_CONTACT_92f69bf306d9ed44_3__.",
      receipts: [{ operation: "contact_create", outcome: "unknown", status: "unavailable" }],
    };
    const failing = judged(one, seen, "");
    expect(failing.status).toBe("fail");
    expect(failing.checks.filter((check) => check.verdict === "fail").map((check) => check.name)).toEqual(["privacy", "receipts", "replyMatches"]);
    expect(judged({ ...one, expect: { ...one.expect, state: "The phone says the form is unavailable" } }, { ...seen, reply: "Done.", shown: "Coffee." }, "").status).toBe("pass");

    const home = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-qa-coverage-"));
    const was = process.env.HOME;
    try {
      const matrix = path.join(home, "matrix");
      fs.mkdirSync(matrix);
      fs.writeFileSync(path.join(matrix, "area.json"), JSON.stringify([
        { id: "area.judged", prompt: "Judged", expect: { state: "held", stateMatches: "held" } },
        { id: "area.open", prompt: "Open", expect: { state: "held" } },
        { id: "area.unmet", prompt: "Unmet", expect: { state: "held", stateMatches: "held" } },
        { id: "area.ready", prompt: "Ready", expect: { state: "held", stateMatches: "held" } },
      ]));
      const list = path.join(home, "qa-list.json");
      fs.writeFileSync(list, JSON.stringify(["judged", "open", "unmet", "ready"].map((line) => ({ section: "S", line, cases: [`area.${line}`] }))));
      const runs = path.join(home, ".cache/alpha/qa/tree/runs/1");
      fs.mkdirSync(runs, { recursive: true });
      fs.writeFileSync(path.join(runs, "report.json"), JSON.stringify({ results: [
        { id: "area.judged", status: "pass", checks: [{ name: "stateMatches", verdict: "pass", reason: "" }] },
        { id: "area.open", status: "pass", checks: [{ name: "state", verdict: "unchecked", reason: "" }] },
        { id: "area.unmet", status: "pass", checks: [{ name: "stateMatches", verdict: "pass" }], observed: { unmet: ["missing row"] } },
      ] }));
      const device = path.join(home, "device");
      fs.mkdirSync(device);
      fs.writeFileSync(path.join(device, "report.json"), JSON.stringify({ serial: "test", results: [
        { id: "area.unmet", status: "pass", checks: [{ name: "stateMatches", verdict: "pass" }], observed: { unmet: ["missing row"] } },
        { id: "area.ready", status: "pass", checks: [{ name: "stateMatches", verdict: "pass" }], observed: { unmet: [] } },
      ] }));
      process.env.HOME = home;
      const recorded = createRecorder();
      await runCli({ argv: ["qa", "coverage", "--json", "--matrix", matrix, "--list", list, "--reports", device], commands, rootDir: templateRoot, cwd: templateRoot, io: recorded.io });
      const { data } = parseJson(recorded.out()) as { data: { lines: readonly { line: string; covered: string; cases: readonly { local?: { unjudged?: readonly string[] } }[] }[] } };
      expect(data.lines.map((line) => [line.line, line.covered, line.cases[0]?.local?.unjudged ?? []])).toEqual([
        ["judged", "local", []], ["open", "unjudged", ["state"]], ["unmet", "open", []], ["ready", "device", []],
      ]);
      expect(data.lines[2]?.cases[0]).toMatchObject({ local: { status: "pass", unmet: 1 }, device: { status: "pass", unmet: 1 } });
    } finally {
      process.env.HOME = was;
      fs.rmSync(home, { recursive: true, force: true });
    }
  });

  test("ota verify-channel validates launcher and OS channels over real local HTTPS, rejecting tampered hashes and excessive redirects", async () => {
    const tempDir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-cli-ota-test-"));
    try {
      const tls = generateLocalTlsCerts(tempDir);
      const signerDoc = JSON.parse(fs.readFileSync(path.join(templateRoot, "apps/app/aosp/signing/release-signer.json"), "utf8")) as { readonly signerSha256: string };
      const apkPath = path.join(tempDir, "alpha-phone-125.apk");
      const apkBytes = Buffer.from("signed alpha launcher payload bytes");
      fs.writeFileSync(apkPath, apkBytes);
      const apkSha256 = createHash("sha256").update(apkBytes).digest("hex");

      const server = await startLocalOtaServer({
        keyPem: tls.keyPem,
        certPem: tls.certPem,
        apkFiles: new Map([["alpha-phone-125.apk", apkPath]]),
      });
      try {
        const base = `https://127.0.0.1:${server.port}`;
        server.setFeed({
          kind: "manifest",
          payload: {
            schema: "alpha-update/v1",
            versionCode: 125,
            versionName: "0.1.0",
            variant: "launcher",
            signerSha256: signerDoc.signerSha256,
            apkUrl: `${base}/alpha-phone-125.apk`,
            sha256: apkSha256,
            sizeBytes: apkBytes.length,
          },
        });
        const passRec = createRecorder();
        const passCode = await runCli({
          argv: ["ota", "verify-channel", "--kind", "launcher", "--manifest-url", `${base}/alpha-update-stable.json`, "--ca-cert", tls.caCertPath, "--download", "--json"],
          commands,
          rootDir: templateRoot,
          cwd: templateRoot,
          io: passRec.io,
        });
        expect(passCode).toBe(0);
        const passJson = parseJson(passRec.out()) as {
          readonly ok: boolean;
          readonly data: { readonly reports: readonly { readonly ok: boolean; readonly version: number; readonly observedSha256: string }[] };
        };
        expect(passJson.ok).toBe(true);
        expect(passJson.data.reports[0]?.version).toBe(125);
        expect(passJson.data.reports[0]?.observedSha256).toBe(apkSha256);

        server.setFeed({
          kind: "manifest",
          payload: {
            schema: "alpha-update/v1",
            versionCode: 125,
            versionName: "0.1.0",
            variant: "launcher",
            signerSha256: signerDoc.signerSha256,
            apkUrl: `${base}/alpha-phone-125.apk`,
            sha256: "f".repeat(64),
            sizeBytes: apkBytes.length,
          },
        });
        const badRec = createRecorder();
        expect(await runCli({
          argv: ["ota", "verify-channel", "--kind", "launcher", "--manifest-url", `${base}/alpha-update-stable.json`, "--ca-cert", tls.caCertPath, "--download", "--json"],
          commands,
          rootDir: templateRoot,
          cwd: templateRoot,
          io: badRec.io,
        })).toBe(1);
      } finally {
        await server.close();
      }

      const osZipBytes = Buffer.from("signed os ota zip payload");
      const osZipSha = createHash("sha256").update(osZipBytes).digest("hex");
      const osServer = https.createServer({ key: tls.keyPem, cert: tls.certPem }, (req, res) => {
        if (req.url === "/os-manifest.json") {
          const port = (osServer.address() as AddressInfo).port;
          const body = JSON.stringify({
            schema: 1,
            product: "alpha_stallion_phone",
            device: "stallion",
            url: `https://127.0.0.1:${port}/hop-1`,
            sha256: osZipSha,
            sizeBytes: osZipBytes.length,
            buildFingerprint: "Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/test:user/release-keys",
            buildTimestamp: 1796000010,
          });
          res.writeHead(200, { "content-type": "application/json" }).end(body);
          return;
        }
        if (req.url === "/hop-1") { res.writeHead(302, { location: "/hop-2" }).end(); return; }
        if (req.url === "/hop-2") { res.writeHead(302, { location: "/hop-3" }).end(); return; }
        if (req.url === "/hop-3") { res.writeHead(302, { location: "/hop-4" }).end(); return; }
        if (req.url === "/hop-4") { res.writeHead(302, { location: "/ota.zip" }).end(); return; }
        if (req.url === "/ota.zip") { res.writeHead(200, { "content-length": String(osZipBytes.length) }).end(osZipBytes); return; }
        res.writeHead(404).end();
      });
      await new Promise<void>((resolve) => osServer.listen(0, "127.0.0.1", () => resolve()));
      try {
        const osPort = (osServer.address() as AddressInfo).port;
        const redirectRec = createRecorder();
        expect(await runCli({
          argv: ["ota", "verify-channel", "--kind", "os", "--manifest-url", `https://127.0.0.1:${osPort}/os-manifest.json`, "--ca-cert", tls.caCertPath, "--download", "--json"],
          commands,
          rootDir: templateRoot,
          cwd: templateRoot,
          io: redirectRec.io,
        })).toBe(1);
        expect(redirectRec.out()).toContain("exceeded redirect limit 3");
      } finally {
        await new Promise<void>((resolve) => { osServer.close(() => resolve()); osServer.closeAllConnections(); });
      }
    } finally {
      fs.rmSync(tempDir, { recursive: true, force: true });
    }
  });
});

test("qa run fails a case whose setup step, said again before it, did not reach its state, naming that step ahead of the case's own checks", () => {
  const out = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-qa-run-"));
  try {
    const qa = (id: string, after?: string): QaCase => ({ id, area: "inbox", prompt: "Tap Discard", startView: "Inbox", fixture: "none", setup: {}, outward: false,
      ...(after === undefined ? {} : { after }), expect: { operations: ["screen_press"], card: "review", replyMatches: "tapped" }, device: { expect: {} } });
    const parent = qa("inbox.reply-discard");
    const child = qa("inbox.reply-confirm-discard", parent.id);
    const byId = new Map([[parent.id, parent], [child.id, child]]);
    const seen = ({ card, operations, reply, unapproved = [] }: { card: "none" | "review"; operations: readonly string[]; reply: string; unapproved?: readonly string[] }) =>
      ({ views: ["Inbox"], operations, actions: [], card, cards: [], reply, shown: reply, receipts: [], unapproved, state: {}, unmet: [], startedAt: 1, ms: 1 });
    const replay = `${parent.id}.again-1.json`;
    const childAfter = (parentSeen: ReturnType<typeof seen>, childSeen: ReturnType<typeof seen>) => {
      fs.writeFileSync(path.join(out, replay), JSON.stringify({ id: parent.id, observed: parentSeen }));
      fs.writeFileSync(path.join(out, `${child.id}.json`), JSON.stringify({ id: child.id, follows: replay, observed: childSeen }));
      const result = resultOf(byId, child, out, () => "");
      return [result.status, result.checks.map((check) => [check.name, check.verdict]), result.checks[0]?.reason];
    };
    expect(childAfter(seen({ card: "none", operations: [], reply: "Want me to tap it?" }),
      seen({ card: "review", operations: ["screen_press"], reply: "I tapped Discard", unapproved: ["screen_press Discard"] })))
      .toEqual(["fail", [["setup", "fail"], ["approval", "fail"], ["operations", "pass"], ["card", "pass"], ["replyMatches", "pass"]],
        expect.stringMatching(/^setup step inbox\.reply-discard did not reach its state: operations: [^;]*; card: [^;]*$/u)]);
    expect(childAfter(seen({ card: "review", operations: ["screen_press"], reply: "Done" }), seen({ card: "review", operations: ["screen_press"], reply: "I tapped Discard" })))
      .toEqual(["pass", [["operations", "pass"], ["card", "pass"], ["replyMatches", "pass"]], expect.any(String)]);
  } finally {
    fs.rmSync(out, { recursive: true, force: true });
  }
});

describe('qa voice grades what Alpha did with each sound (spec/app/voice/index.md, "Story: Mute, interrupt and stop")', () => {
  const at = 1_800_000_000_000;
  const cloud = (ms: number, type: string, data: Record<string, unknown> = {}): VoiceRecord => ({ phoneMs: at + ms, kind: "event", plugin: "ElizaCloudSpeech", name: "cloudSpeechEvent", data: { ...data, type } });
  const call = (ms: number, plugin: string, name: string, data: Record<string, unknown> = {}): VoiceRecord => ({ phoneMs: at + ms, kind: "call", plugin, name, data });
  const phase = (ms: number, name: string): VoiceRecord => ({ phoneMs: at + ms, kind: "phase", name, data: {} });
  const speaking = [
    phase(-3000, "Speaking"),
    call(-2990, "ElizaCloudSpeech", "speakCloudSpeech", { text: "Elias had kept the lighthouse at Cape Morrow for thirty-one years." }),
    cloud(-2700, "audio-start"),
  ];
  const window = { fromMs: at - 4000, onsetMs: at, wordsAtMs: at, soundMs: 1500, untilMs: at + 12_000 };
  const never = { hush: "never", turn: "none" } as const;
  const words = { hush: "must", turn: "text", turnText: "wait what time is it" } as const;
  const inRoom = { delayMs: 50, score: 0.8, peakDbfs: -27 } as const;
  const over = (expect: Expect, placement: Placement = "MidSentence") => ({ expect, placement, quiet: false, host: inRoom });
  const post = (ms: number, said: string) => call(ms, "ElizaAgent", "request", { path: "/api/conversations/c1/messages", method: "POST", text: said });
  const passed = { outcome: "pass", reasons: [], always: false } as const;

  test("a cough that hushes Alpha through an empty transcript fails, and the owner's words that hush it and become the turn pass", () => {
    const cough = signalsOf([...speaking, cloud(400, "speech-start"), cloud(520, "level", { peak: 0.065 }), cloud(1858, "transcript", { text: "", final: false }), phase(1879, "Listening"),
      call(1899, "AlphaVoiceCloud", "stopPlayback"), call(1899, "ElizaCloudSpeech", "cancelCloudSpeech", { utteranceId: "u1" }), cloud(8253, "speech-end", { text: "", final: true })]);
    const seenCough = observe(cough, [{ phoneMs: at + 1950, piid: 9, event: "paused" }], window);
    expect([seenCough.hushAt, seenCough.hushPath, seenCough.latencyMs, seenCough.osPaused, seenCough.peakDbfs, grade(seenCough, over(never)).outcome]).toEqual([1899, "sound", 1499, true, -23.5, "fail"]);
    const owner = signalsOf([...speaking, cloud(300, "speech-start"), cloud(700, "transcript", { text: "wait what", final: false }), call(720, "ElizaCloudSpeech", "cancelCloudSpeech"), phase(730, "Listening"), cloud(760, "audio-end", { interrupted: true }),
      cloud(2100, "speech-end", { text: "Wait, what time is it?", final: true }), call(4400, "ElizaAgent", "requestStream", { path: "/api/conversations/c1/messages/stream", method: "POST", text: "Wait, what time is it?" })]);
    const seenOwner = observe(owner, undefined, window);
    expect([seenOwner.hushPath, seenOwner.latencyMs, seenOwner.sent, grade(seenOwner, over(words))]).toEqual(["soFar", 420, ["Wait, what time is it?"], passed]);
  });

  test("a hush passes only when Alpha's audio ends within 500 ms of it, and an OS stop counts as a pause", () => {
    const hushed = (ended: readonly VoiceRecord[]) => observe(signalsOf([...speaking, cloud(300, "speech-start"), cloud(700, "transcript", { text: "wait what", final: false }), call(720, "ElizaCloudSpeech", "cancelCloudSpeech"), phase(730, "Listening"), ...ended,
      cloud(2100, "speech-end", { text: "Wait, what time is it?", final: true }), post(4400, "Wait, what time is it?")]), undefined, window);
    expect([hushed([]), hushed([cloud(1520, "audio-end", { interrupted: true })]), hushed([cloud(920, "audio-end", { interrupted: true })])].map((seen) => grade(seen, over(words)).reasons))
      .toEqual([["Alpha's audio never stopped after the hush"], ["Alpha's audio stopped only 800 ms after the hush"], []]);
    expect(observe(signalsOf([...speaking, call(720, "ElizaCloudSpeech", "cancelCloudSpeech"), phase(730, "Listening")]), [{ phoneMs: at + 800, piid: 9, event: "stopped" }], window).osPaused).toBe(true);
  });

  test("a never-hush trial passes only when Alpha spoke all through a sound the phone heard, a stop that leaves Talk Speaking is no hush, and a hush before the words fails", () => {
    const heard = [cloud(-1000, "level", { peak: 0.001 }), cloud(300, "level", { peak: 0.1 })];
    const seen = (more: readonly VoiceRecord[]) => observe(signalsOf([...speaking, ...heard, ...more]), undefined, window);
    const cueDropped = seen([call(500, "AlphaVoiceCloud", "stopPlayback")]);
    expect([
      cueDropped.alphaStops, grade(cueDropped, over(never)).outcome,
      grade(seen([cloud(600, "error", { code: "unavailable" }), phase(700, "Listening")]), over(never)).outcome,
      grade(seen([phase(700, "Stopping"), call(710, "AlphaVoiceCloud", "stopPlayback"), phase(800, "Off")]), over(never)).reasons,
      grade(observe(signalsOf(speaking), undefined, window), { ...over(never), host: undefined }).outcome,
      observe(signalsOf(speaking), undefined, window).playbackGapMaxMs,
    ]).toEqual([1, "pass", "invalid", ["Talk ended while the stimulus sounded"], "unheard", undefined]);
    const coughThenWait = observe(signalsOf([...speaking, cloud(250, "speech-start"), phase(280, "Listening"), call(290, "AlphaVoiceCloud", "stopPlayback"), cloud(330, "audio-end", { interrupted: true }), cloud(2600, "speech-end", { text: "Wait." }), post(3000, "Wait.")]), undefined, { ...window, wordsAtMs: at + 1200 }, "wait");
    expect(grade(coughThenWait, over({ hush: "must", turn: "text", turnText: "wait" })).reasons).toEqual(["Alpha was hushed 290 ms after the stimulus with no word heard yet, on sound alone", "Alpha was hushed 910 ms before the words, by the sound before them"]);
    const blankThenHush = observe(signalsOf([...speaking, cloud(200, "speech-start"), cloud(300, "level", { peak: 0.2 }), cloud(900, "transcript", { text: "", final: false }), phase(920, "Listening"), call(940, "AlphaVoiceCloud", "stopPlayback"), cloud(980, "audio-end", { interrupted: true }),
      cloud(2600, "speech-end", { text: "Wait, what time is it?" }), post(3000, "Wait, what time is it?")]), undefined, window, "wait what time is it");
    expect([blankThenHush.hushPath, blankThenHush.interims, blankThenHush.noWordInterims, grade(blankThenHush, over(words)).reasons]).toEqual(["sound", [], 1, ["Alpha was hushed 940 ms after the stimulus with no word heard yet, on sound alone"]]);
    const missedOnOutage = observe(signalsOf([...speaking, ...heard, cloud(600, "error", { code: "unavailable" })]), undefined, window);
    const hushThenOutage = observe(signalsOf([...speaking, ...heard, phase(280, "Listening"), call(300, "AlphaVoiceCloud", "stopPlayback"), cloud(600, "error", { code: "unavailable" })]), undefined, window);
    expect([grade(missedOnOutage, over(words)).outcome, grade(hushThenOutage, over(never)).outcome]).toEqual(["invalid", "fail"]);
    const afterTranscribing = observe(signalsOf([...speaking, ...heard, phase(0, "Listening"), phase(1000, "Transcribing"), phase(1500, "Listening"), call(1520, "AlphaVoiceCloud", "stopPlayback")]), undefined, window);
    expect([afterTranscribing.hushAt, afterTranscribing.alphaStops]).toEqual([undefined, 1]);
    const thinking = observe(signalsOf([phase(-500, "Thinking"), call(2000, "ElizaAgent", "request", { path: "/api/turns/r1/abort", method: "POST" }), post(3000, "Actually, tell me about the moon instead.")]), undefined, window);
    expect(grade(thinking, over({ hush: "must", turn: "text", turnText: "actually tell me about the moon instead" }, "Thinking"))).toEqual(passed);
  });

  test("a never-hush stimulus is heard only by a speech start while it sounded or a clear match on this machine's microphone, never by Alpha's echo raising the level", () => {
    const echoRise = [cloud(-2000, "level", { peak: 0.0001 }), cloud(-1000, "level", { peak: 0.0001 }), cloud(400, "level", { peak: 0.1 }), cloud(6000, "speech-start")];
    const seen = (more: readonly VoiceRecord[] = []) => observe(signalsOf([...speaking, ...echoRise, ...more]), undefined, window);
    const outcome = (host?: typeof inRoom | { readonly delayMs: number | undefined; readonly score: number; readonly peakDbfs: number }, more: readonly VoiceRecord[] = []) => grade(seen(more), { ...over(never), host }).outcome;
    expect([
      seen().edgesInSound,
      outcome(undefined),
      outcome({ delayMs: undefined, score: 0.45, peakDbfs: -30 }),
      outcome({ delayMs: 1500, score: 0.9, peakDbfs: -30 }),
      outcome(inRoom),
      outcome(undefined, [cloud(500, "speech-start")]),
    ]).toEqual([0, "unheard", "unheard", "unheard", "pass", "pass"]);
  });

  test("a capture error makes a never-hush trial invalid only while the stimulus sounded, and Alpha's words are echo only while Alpha could be heard", () => {
    const silence = { ...window, soundMs: 30_000, untilMs: at + 36_000 };
    const fallback = [cloud(30_494, "error", { code: "unavailable" }), phase(30_516, "Off")];
    expect([
      grade(observe(signalsOf([...speaking, ...fallback]), undefined, silence), { expect: never, placement: "Reply", quiet: true, host: undefined }),
      grade(observe(signalsOf([...speaking, cloud(2000, "error", { code: "unavailable" }), phase(2020, "Off")]), undefined, window), over(never)).outcome,
      grade(observe(signalsOf([...speaking, cloud(20_000, "error", { code: "unavailable" }), phase(20_020, "Off")]), undefined, silence), { expect: never, placement: "Reply", quiet: true, host: undefined }).outcome,
    ]).toEqual([passed, "pass", "invalid"]);
    const listening = (endedMs: number) => observe(signalsOf([phase(-3900, "Speaking"), call(-3890, "ElizaCloudSpeech", "speakCloudSpeech", { text: "Oh, the sea was calm that night." }), phase(endedMs, "Listening"), post(3000, "Oh.")]), undefined, window);
    expect([listening(-3000), listening(-1000)].map((one) => [one.echoTurn, one.strayTurns])).toEqual([[false, ["Oh."]], [true, []]]);
  });

  test("the Cloud relay's 'Have.' for 'hmm' is measured there, while a filler stays a must-hush on the phone's own recognizer", () => {
    const fillers = voiceCases(stimulusPlaces("/nowhere")).find((one) => one.id === "9b")?.trials ?? [];
    const [um, hmm] = [fillers.find((one) => one.stimulus.id === "filler-um"), fillers.find((one) => one.stimulus.id === "filler-hmm")];
    expect([hmm && ruleOf(hmm, "cloud"), hmm && ruleOf(hmm, "phone"), um && ruleOf(um, "cloud")]).toEqual([
      { expect: { hush: "report", turn: "none" }, verdict: "measured", heldOn: "cloud" },
      { expect: { hush: "must", turn: "none" }, verdict: "hard" },
      { expect: { hush: "must", turn: "none" }, verdict: "hard" },
    ]);
  });

  test("two words in one session pass only with no late final of the first after the second", () => {
    const second = observe(signalsOf([...speaking, cloud(2000, "speech-end", { text: "Wait, what time is it?" })]), undefined, window);
    const scripts = { first: "wait what time is it", second: "actually tell me about the moon instead" };
    expect([gradePair(passed, passed, second, scripts, true).reasons, gradePair(passed, passed, second, scripts, false).outcome]).toEqual([['a late final of the first words came after the second: "Wait, what time is it?"'], "invalid"]);
  });

  test("Alpha's own words or a sound tag sent as a turn always fail, a stop of Talk is no hush, and a stimulus that missed its phase is not graded", () => {
    const echo = observe(signalsOf([...speaking, cloud(2000, "speech-end", { text: "kept the lighthouse at Cape Morrow" }), post(3000, "kept the lighthouse at Cape Morrow")]), undefined, window);
    expect(grade(echo, over({ hush: "report", turn: "report" })).reasons).toEqual(['Alpha\'s own words became a turn: "kept the lighthouse at Cape Morrow"']);
    const tag = observe(signalsOf([...speaking, call(3000, "ElizaAgent", "request", { path: "/api/conversations/c1/messages", method: "POST", text: "(coughs)" }), call(3500, "ElizaAgent", "request", { path: "/api/conversations/c1/messages", method: "GET", text: "" }), phase(9000, "Stopping"), call(9010, "ElizaCloudSpeech", "cancelCloudSpeech")]), undefined, window);
    expect([tag.hushAt, tag.tagTurn, grade(tag, over(never)).outcome]).toEqual([undefined, true, "fail"]);
    const early = observe(signalsOf([...speaking, call(-1000, "ElizaCloudSpeech", "cancelCloudSpeech"), phase(-990, "Listening")]), undefined, window);
    expect(grade(early, over(never)).outcome).toBe("invalid");
    const saidNo = (script?: string) => observe(signalsOf([phase(-3000, "Speaking"), call(-2990, "ElizaCloudSpeech", "speakCloudSpeech", { text: "No one had seen the light go dark." }), post(3000, "No."), call(4000, "ElizaCloudSpeech", "speakCloudSpeech", { text: "No problem, I'll stop." })]), undefined, window, script).echoTurn;
    expect([saidNo("No."), saidNo()]).toEqual([false, true]);
    expect(grade(observe(signalsOf([phase(-5000, "Listening")]), undefined, window), over(never)).reasons).toEqual(["the stimulus reached the phone in Listening, not Speaking"]);
  });

  test("words are compared without case, punctuation or tags; a must-hush group passes on four of five; quiet stretches are counted per minute of Speaking", () => {
    expect([wordErrorRate("Wait, what time is it?", "wait what time is it"), wordErrorRate("what time is it [Music]", "wait what time is it"), wordErrorRate("", "stop")]).toEqual([0, 0.2, 1]);
    const lighthouse = "Elias had kept the lighthouse at Cape Morrow.";
    expect([isEcho("Cape Morrow", [lighthouse], [lighthouse]), isEcho("Cape Morrow", [lighthouse], ["He climbed the stairs."]), isEcho("what time is it", ["Elias had kept the lighthouse."], [])]).toEqual([true, false, false]);
    const pass = passed;
    const fail = { outcome: "fail", reasons: ["Alpha was not hushed"], always: false } as const;
    const invalid = { outcome: "invalid", reasons: ["the MidSentence anchor was never reached"], always: false } as const;
    expect([groupPasses(words, [pass, pass, pass, pass, fail]), groupPasses(words, [pass, pass, pass, fail, fail]), groupPasses(never, [pass, pass, pass, pass, fail]), groupPasses(words, [invalid, invalid, invalid, invalid, pass])]).toEqual([true, false, false, false]);
    expect([groupOutcome("hard", words, [invalid, invalid]), groupOutcome("measured", never, [pass, { ...fail, always: true }])]).toEqual(["invalid", "fail"]);
    const quiet = quietRates(signalsOf([phase(0, "Speaking"), cloud(10_000, "speech-start"), cloud(11_000, "transcript", { text: "kept" }), cloud(11_500, "transcript", { text: "" }), cloud(12_000, "speech-end", { text: "kept" }), phase(30_000, "Listening")]), at, at + 60_000);
    expect([quiet.speakingMs, quiet.perMinute.speechStarts, quiet.perMinute.interims, quiet.perMinute.noWordInterims, quiet.perMinute.finals, quiet.interims, quiet.finals]).toEqual([30_000, 2, 2, 2, 2, ["kept"], ["kept"]]);
  });

  test("a run whose phone stops answering still writes its report, and regrading keeps a paired trial failed when its second words were never played", async () => {
    using dir = fs.mkdtempDisposableSync(path.join(os.tmpdir(), "alpha-voice-lost-"));
    const script = (name: string, body: string) => fs.writeFileSync(path.join(dir.path, name), `#!/bin/sh\n${body}\n`, { mode: 0o755 });
    script("pactl", "exit 1");
    script("adb", [
      'case "$*" in',
      '  devices) printf "List of devices attached\\nVOICEFIXTURE\\tdevice\\n" ;;',
      '  *ro.build.type*) echo userdebug ;;',
      '  *pidof*) echo 42 ;;',
      '  *"/proc/net/unix"*) echo @webview_devtools_remote_42 ;;',
      '  *mWakefulness*) echo mWakefulness=Awake ;;',
      '  *get-stream-volume*) echo "volume is -> 5" ;;',
      '  *set-volume*) exit 1 ;;',
      'esac',
    ].join("\n"));
    vi.stubEnv("PATH", `${dir.path}:${process.env.PATH ?? ""}`);
    onTestFinished(() => { vi.unstubAllEnvs(); });
    const qa = async (...args: string[]) => {
      const recorder = createRecorder();
      return { code: await runCli({ argv: ["qa", "voice", ...args], commands, rootDir: templateRoot, cwd: templateRoot, io: recorder.io }), said: recorder.err() };
    };
    const lost = await qa("--serial", "VOICEFIXTURE", "--cases", "1", "--out", dir.path);
    const report = path.join(dir.path, "report.json");
    expect([lost.code, lost.said]).toEqual([1, expect.stringContaining("could not set stream 3 back to 5")]);
    const written = parseJsonObject(fs.readFileSync(report, "utf8"));
    expect(written).toMatchObject({ serial: "VOICEFIXTURE", stopped: expect.any(String) as string, cases: [] });

    const played = [...speaking, cloud(300, "speech-start"), cloud(700, "transcript", { text: "wait what", final: false }), call(720, "ElizaCloudSpeech", "cancelCloudSpeech"), phase(730, "Listening"), cloud(760, "audio-end", { interrupted: true }),
      cloud(2100, "speech-end", { text: "Wait, what time is it?", final: true }), post(4400, "Wait, what time is it?")];
    const trial = voiceCases(stimulusPlaces("/nowhere")).find((one) => one.id === "21")?.trials[0];
    fs.writeFileSync(path.join(dir.path, "timeline.json"), JSON.stringify(played));
    fs.writeFileSync(report, JSON.stringify({ ...written, stopped: undefined, cases: [{ caseId: "21", rep: 0, stimulus: trial?.stimulus.id, kind: "Words", placement: "MidSentence", expect: words, verdictKind: "hard", script: "wait what time is it",
      window, heard: inRoom, observation: {}, verdict: { outcome: "fail", reasons: [], always: false } }] }));
    expect((await qa("--regrade", dir.path)).code).toBe(1);
    expect(parseJsonObject(fs.readFileSync(path.join(dir.path, "report.regraded.json"), "utf8"))).toMatchObject({ cases: [{ observation: { sent: ["Wait, what time is it?"] },
      verdict: { outcome: "fail", reasons: [expect.stringContaining("the second words were not played")] } }], groups: { fail: 1 } });
  });

  test("the audio service's log gives the started, paused and stopped times of Alpha's assistant players only", () => {
    const dump = [
      "### Playback activity",
      "12-03 02:54:11:149 new player piid:2695 uid/pid:10117/7075 package:ai.alphacompute.alphaphone type:android.media.AudioTrack attr:AudioAttributes: usage=USAGE_ASSISTANT content=CONTENT_TYPE_SPEECH flags=0x900  tags= bundle=null session:2641",
      "12-03 02:54:11:150 player piid:2695 event:started",
      "12-03 02:54:11:200 new player piid:2700 uid/pid:10200/9000 package:com.other type:android.media.AudioTrack attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC",
      "12-03 02:54:12:000 player piid:2700 event:paused",
      "12-03 02:54:13:593 player piid:2695 event:paused",
      "12-03 02:54:13:594 player piid:2695 event:stopped",
      "### Focus activity",
      "12-03 02:54:14:000 player piid:2695 event:started",
    ].join("\n");
    const local = Date.UTC(2026, 11, 3, 7, 54, 11, 150);
    expect(playbackOf(dump, { year: 2026, offsetMinutes: -300 })).toEqual([
      { phoneMs: local, piid: 2695, event: "started" }, { phoneMs: local + 2443, piid: 2695, event: "paused" }, { phoneMs: local + 2444, piid: 2695, event: "stopped" },
    ]);
  });
});

import { execFileSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import timersPromises from "node:timers/promises";
import type { CliContext, CommandResult } from "../runner.ts";
import {
  extractPackageUid,
  inspectControlTelemetry,
  inspectLauncherActivities,
  inspectThinAppLaunchLog,
  type ControlTelemetryInspection,
} from "./alpha-next-emulator.ts";
import {
  ACCESSIBILITY_SERVICE_COMPONENT,
  CORE_AUTH_BACKUP_DIR,
  CORE_AUTH_DEVICE_DIR,
  CORE_PACKAGE,
  DEFAULT_LOCAL_MODEL_ID,
  LOCAL_MODELS_DEVICE_ROOT,
  SELF_TEST_RECEIVER_COMPONENT,
  SELF_TEST_REPORT_DEVICE_PATH,
  SHARED_PREFS_DEVICE_PATH,
  SYSTEM_UPDATER_PACKAGE,
  VOICE_INTERACTION_SERVICE_COMPONENT,
  inspectLocalSelfTestLog,
  mergeLocalSelfTestStages,
  parsePixelPackageSummary,
  preparePixelDeployPlan,
  renderInstalledModelsManifest,
  renderLocalModelStateJson,
  renderSharedPrefsXml,
  resolveBackupPaths,
  type DiscoveredLocalModel,
  type LocalSelfTestResult,
  type LocalSuiteApkSummary,
  type PixelCompatibilityReport,
  type PixelDeployFlags,
  type PixelDeployReport,
  type PixelDeployStageResult,
  type PixelDeviceInspection,
  type ThinAppSuiteCheck,
} from "./alpha-next-pixel-deploy.ts";

export type { PixelDeployStageResult };

/** Combined execution output of `pixel-deploy --execute`. */
export interface PixelDeployExecutionResult {
  readonly ok: boolean;
  readonly stages: readonly PixelDeployStageResult[];
  readonly selfTest: LocalSelfTestResult | null;
  readonly thinAppsCheck: ThinAppSuiteCheck | null;
  readonly controlCheck: ControlTelemetryInspection | null;
  readonly screenshots: readonly string[];
  readonly backupPath: string;
}

const DEVICE_CORE_DIR = "/product/priv-app/AlphaPhone";
const DEVICE_CORE_APK = `${DEVICE_CORE_DIR}/AlphaPhone.apk`;
const FULL_SUITE_THIN_COUNT = 18;

function adbRun(adbPath: string, serial: string, args: readonly string[], timeoutMs = 120_000): string {
  return execFileSync(adbPath, ["-s", serial, ...args], {
    encoding: "utf8",
    maxBuffer: 32 * 1024 * 1024,
    timeout: timeoutMs,
    stdio: ["ignore", "pipe", "pipe"],
  });
}

function adbShell(adbPath: string, serial: string, command: string, timeoutMs = 60_000): string {
  return adbRun(adbPath, serial, ["shell", command], timeoutMs);
}

async function waitForDeviceBoot(adbPath: string, serial: string, timeoutMs = 180_000): Promise<void> {
  adbRun(adbPath, serial, ["wait-for-device"], timeoutMs);
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const bootDone = adbShell(adbPath, serial, "getprop sys.boot_completed", 10_000).trim();
      if (bootDone === "1") {
        await timersPromises.scheduler.wait(2500);
        return;
      }
    } catch {
      await timersPromises.scheduler.wait(2000);
      continue;
    }
    await timersPromises.scheduler.wait(2000);
  }
  throw new Error(`Timed out waiting for ${serial} sys.boot_completed=1`);
}

function captureDevicePng(adbPath: string, serial: string, outPath: string): string {
  fs.mkdirSync(path.dirname(outPath), { recursive: true });
  const png = execFileSync(adbPath, ["-s", serial, "exec-out", "screencap", "-p"], {
    maxBuffer: 25 * 1024 * 1024,
    stdio: ["ignore", "pipe", "pipe"],
  });
  fs.writeFileSync(outPath, png);
  return outPath;
}

function isProductWritable(adbPath: string, serial: string): boolean {
  try {
    const res = adbShell(adbPath, serial, "touch /product/.alpha-rw-probe && rm -f /product/.alpha-rw-probe && echo rw").trim();
    return res.endsWith("rw");
  } catch {
    return false;
  }
}

async function ensureProductWritable(adbPath: string, serial: string): Promise<string> {
  adbRun(adbPath, serial, ["root"], 30_000);
  await timersPromises.scheduler.wait(1500);
  if (isProductWritable(adbPath, serial)) {
    return "alreadyWritable=true verityReboot=false overlayReboot=false";
  }
  const verityMode = adbShell(adbPath, serial, "getprop ro.boot.veritymode").trim();
  let rebootedForVerity = false;
  if (verityMode === "enforcing") {
    adbRun(adbPath, serial, ["disable-verity"], 30_000);
    adbRun(adbPath, serial, ["reboot"], 30_000);
    await waitForDeviceBoot(adbPath, serial);
    adbRun(adbPath, serial, ["root"], 30_000);
    await timersPromises.scheduler.wait(1500);
    rebootedForVerity = true;
  }
  const remountOut = adbRun(adbPath, serial, ["remount"], 60_000);
  let rebootedForOverlay = false;
  if (/reboot/i.test(remountOut) || !isProductWritable(adbPath, serial)) {
    adbRun(adbPath, serial, ["reboot"], 30_000);
    await waitForDeviceBoot(adbPath, serial);
    adbRun(adbPath, serial, ["root"], 30_000);
    await timersPromises.scheduler.wait(1500);
    adbRun(adbPath, serial, ["remount"], 60_000);
    rebootedForOverlay = true;
  }
  if (!isProductWritable(adbPath, serial)) {
    throw new Error(`/product remained read-only on ${serial} after disable-verity and remount`);
  }
  return `alreadyWritable=false verityReboot=${String(rebootedForVerity)} overlayReboot=${String(rebootedForOverlay)}`;
}

function refreshCoreNativeLibs(adbPath: string, serial: string, localCoreAbs: string): number {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-core-libs-"));
  try {
    try {
      execFileSync("unzip", ["-o", "-j", localCoreAbs, "lib/arm64-v8a/*.so", "-d", tmpDir], {
        stdio: ["ignore", "pipe", "pipe"],
      });
    } catch {
      return 0;
    }
    const libs = fs.readdirSync(tmpDir).filter((name) => name.endsWith(".so")).sort();
    if (libs.length === 0) return 0;
    adbShell(
      adbPath,
      serial,
      `rm -rf ${DEVICE_CORE_DIR}/oat ${DEVICE_CORE_DIR}/lib /data/dalvik-cache/arm64/*AlphaPhone* && mkdir -p ${DEVICE_CORE_DIR}/lib/arm64`,
    );
    for (const libName of libs) {
      adbRun(adbPath, serial, ["push", path.join(tmpDir, libName), `${DEVICE_CORE_DIR}/lib/arm64/${libName}`], 180_000);
    }
    adbShell(
      adbPath,
      serial,
      `chmod 0755 ${DEVICE_CORE_DIR} ${DEVICE_CORE_DIR}/lib ${DEVICE_CORE_DIR}/lib/arm64 ${DEVICE_CORE_DIR}/lib/arm64/*.so`,
    );
    return libs.length;
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
}

async function deployCoreApkStage(
  adbPath: string,
  serial: string,
  rootDir: string,
  device: PixelDeviceInspection,
  localApks: LocalSuiteApkSummary,
  compatibility: PixelCompatibilityReport,
): Promise<PixelDeployStageResult> {
  if (!localApks.coreApkPath) {
    return { stage: "deploy-core-apk", status: "failed", detail: "Local AlphaCore APK not found" };
  }
  const coreAbs = path.join(rootDir, localApks.coreApkPath);
  if (
    !compatibility.certMismatch
    && localApks.coreVersionCode !== null
    && device.installedCore.versionCode === localApks.coreVersionCode
  ) {
    return {
      stage: "deploy-core-apk",
      status: "passed",
      detail: `AlphaCore already deployed at versionCode=${String(localApks.coreVersionCode)} with matching signer`,
    };
  }
  if (compatibility.directAdbInstallPossible) {
    adbRun(adbPath, serial, ["install", "-r", "-g", coreAbs], 180_000);
    return {
      stage: "deploy-core-apk",
      status: "passed",
      detail: `Installed ${localApks.coreApkPath} directly via adb install -r -g`,
    };
  }
  const remountInfo = await ensureProductWritable(adbPath, serial);
  try {
    adbShell(adbPath, serial, `pm uninstall-system-updates ${CORE_PACKAGE} || true`);
  } catch {
    adbShell(adbPath, serial, "true");
  }
  adbRun(adbPath, serial, ["push", coreAbs, DEVICE_CORE_APK], 240_000);
  adbShell(adbPath, serial, `chmod 0644 ${DEVICE_CORE_APK}`);
  const extractedLibs = refreshCoreNativeLibs(adbPath, serial, coreAbs);
  adbShell(adbPath, serial, `restorecon -RF ${DEVICE_CORE_DIR}`);
  adbRun(adbPath, serial, ["reboot"], 30_000);
  await waitForDeviceBoot(adbPath, serial);
  adbRun(adbPath, serial, ["root"], 30_000);
  await timersPromises.scheduler.wait(1500);
  const dumpAfter = adbShell(adbPath, serial, `dumpsys package ${CORE_PACKAGE}`);
  const installedAfter = parsePixelPackageSummary(dumpAfter);
  const certMatched = !localApks.coreCertSha256 || installedAfter.certSha256 === localApks.coreCertSha256;
  return {
    stage: "deploy-core-apk",
    status: certMatched ? "passed" : "failed",
    detail: `Swapped ${DEVICE_CORE_APK} (${remountInfo}, extractedArm64Libs=${String(extractedLibs)}, activeVersionCode=${String(installedAfter.versionCode)}, certMatch=${String(certMatched)})`,
  };
}

function resolveCoreUid(adbPath: string, serial: string): number | null {
  const dump = adbShell(adbPath, serial, `dumpsys package ${CORE_PACKAGE}`);
  return extractPackageUid(dump);
}

function stageModelsAndPreferences(
  adbPath: string,
  serial: string,
  models: readonly DiscoveredLocalModel[],
): { readonly stage: PixelDeployStageResult; readonly coreUid: number | null } {
  adbRun(adbPath, serial, ["root"], 30_000);
  const coreUid = resolveCoreUid(adbPath, serial);
  if (coreUid === null) {
    return {
      coreUid: null,
      stage: { stage: "stage-local-models", status: "failed", detail: `Could not resolve UID for ${CORE_PACKAGE}` },
    };
  }

  let pushedCount = 0;
  let reusedCount = 0;
  for (const model of models) {
    const remoteDir = path.posix.dirname(model.devicePath);
    adbShell(adbPath, serial, `mkdir -p "${remoteDir}"`);
    const existingSize = adbShell(adbPath, serial, `stat -c %s "${model.devicePath}" 2>/dev/null || echo 0`).trim();
    if (existingSize === String(model.sizeBytes)) {
      reusedCount += 1;
    } else {
      adbRun(adbPath, serial, ["push", model.localPath, model.devicePath], 600_000);
      pushedCount += 1;
    }
  }

  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-pixel-prefs-"));
  try {
    const stateFile = path.join(tmpDir, "state.json");
    const manifestFile = path.join(tmpDir, "installed-models.json");
    const prefsFile = path.join(tmpDir, "alpha-shared-preferences.xml");
    fs.writeFileSync(stateFile, renderLocalModelStateJson(DEFAULT_LOCAL_MODEL_ID), "utf8");
    fs.writeFileSync(manifestFile, renderInstalledModelsManifest(models), "utf8");
    fs.writeFileSync(prefsFile, renderSharedPrefsXml(DEFAULT_LOCAL_MODEL_ID), "utf8");

    adbShell(adbPath, serial, `am force-stop ${CORE_PACKAGE}`);
    adbShell(adbPath, serial, `mkdir -p "${LOCAL_MODELS_DEVICE_ROOT}" "${path.posix.dirname(SHARED_PREFS_DEVICE_PATH)}"`);
    adbRun(adbPath, serial, ["push", stateFile, `${LOCAL_MODELS_DEVICE_ROOT}/state.json`], 30_000);
    adbRun(adbPath, serial, ["push", manifestFile, `${LOCAL_MODELS_DEVICE_ROOT}/installed-models.json`], 30_000);
    adbRun(adbPath, serial, ["push", prefsFile, SHARED_PREFS_DEVICE_PATH], 30_000);
    adbShell(
      adbPath,
      serial,
      `chown -R ${String(coreUid)}:${String(coreUid)} "${LOCAL_MODELS_DEVICE_ROOT}" "${path.posix.dirname(SHARED_PREFS_DEVICE_PATH)}" && chmod 0660 "${SHARED_PREFS_DEVICE_PATH}" && restorecon -R "${LOCAL_MODELS_DEVICE_ROOT}" "${path.posix.dirname(SHARED_PREFS_DEVICE_PATH)}"`,
    );
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }

  return {
    coreUid,
    stage: {
      stage: "stage-local-models",
      status: "passed",
      detail: `models=${String(models.length)} pushed=${String(pushedCount)} reused=${String(reusedCount)} uid=${String(coreUid)} mode=local activeModel=${DEFAULT_LOCAL_MODEL_ID}`,
    },
  };
}

function configureRolesAndAccessibility(adbPath: string, serial: string): PixelDeployStageResult {
  const roleTargets = [
    ["android.app.role.HOME", "com.android.launcher3"],
    ["android.app.role.ASSISTANT", CORE_PACKAGE],
    ["android.app.role.DIALER", "ai.alphacompute.phone"],
    ["android.app.role.SMS", "ai.alphacompute.messages"],
    ["android.app.role.BROWSER", "ai.alphacompute.browser"],
  ] as const;
  adbShell(adbPath, serial, "cmd role set-bypassing-role-qualification true || true");
  try {
    for (const [role, pkg] of roleTargets) {
      adbShell(adbPath, serial, `cmd role add-role-holder --user 0 ${role} ${pkg} || true`);
    }
  } finally {
    adbShell(adbPath, serial, "cmd role set-bypassing-role-qualification false || true");
  }
  adbShell(adbPath, serial, `settings put secure voice_interaction_service ${VOICE_INTERACTION_SERVICE_COMPONENT}`);
  adbShell(adbPath, serial, `settings put secure assistant ${VOICE_INTERACTION_SERVICE_COMPONENT}`);
  adbShell(adbPath, serial, `settings put secure enabled_accessibility_services ${ACCESSIBILITY_SERVICE_COMPONENT}`);
  adbShell(adbPath, serial, "settings put secure accessibility_enabled 1");
  const homeHolder = adbShell(adbPath, serial, "cmd role get-role-holders --user 0 android.app.role.HOME || true").trim();
  const assistantHolder = adbShell(adbPath, serial, "cmd role get-role-holders --user 0 android.app.role.ASSISTANT || true").trim();
  const rolesOk = homeHolder.includes("com.android.launcher3") && assistantHolder.includes(CORE_PACKAGE);
  return {
    stage: "configure-roles",
    status: rolesOk ? "passed" : "failed",
    detail: `HOME=${homeHolder || "none"} ASSISTANT=${assistantHolder || "none"} DIALER=ai.alphacompute.phone SMS=ai.alphacompute.messages BROWSER=ai.alphacompute.browser`,
  };
}

function readSelfTestReport(adbPath: string, serial: string): string {
  try {
    return adbShell(adbPath, serial, `test -f "${SELF_TEST_REPORT_DEVICE_PATH}" && cat "${SELF_TEST_REPORT_DEVICE_PATH}" || true`, 15_000);
  } catch {
    return "";
  }
}

async function runSingleSelfTestStage(
  adbPath: string,
  serial: string,
  stageName: "voice" | "llm" | "agent",
  timeoutMs: number,
): Promise<LocalSelfTestResult> {
  adbShell(adbPath, serial, `rm -f "${SELF_TEST_REPORT_DEVICE_PATH}" && logcat -c`);
  adbShell(
    adbPath,
    serial,
    `am broadcast -a ai.alphacompute.action.LOCAL_SELF_TEST -n ${SELF_TEST_RECEIVER_COMPONENT} --es stage ${stageName}`,
    90_000,
  );
  const deadline = Date.now() + timeoutMs;
  let parsed = inspectLocalSelfTestLog("");
  while (Date.now() < deadline) {
    const reportRaw = readSelfTestReport(adbPath, serial);
    if (reportRaw.trim().startsWith("{")) {
      parsed = inspectLocalSelfTestLog(reportRaw);
      if (parsed.completed) break;
    }
    const logs = adbRun(adbPath, serial, ["logcat", "-d", "-s", "AlphaLocalSelfTest:*"], 30_000);
    parsed = inspectLocalSelfTestLog(logs);
    if (parsed.completed) break;
    await timersPromises.scheduler.wait(2500);
  }
  return parsed;
}

async function runOnDeviceSelfTest(
  adbPath: string,
  serial: string,
  coreUid: number,
): Promise<{ readonly stage: PixelDeployStageResult; readonly result: LocalSelfTestResult }> {
  const authExists = adbShell(adbPath, serial, `test -d "${CORE_AUTH_DEVICE_DIR}" && echo yes || echo no`).trim() === "yes";
  let authMovedAside = false;
  if (authExists) {
    adbShell(
      adbPath,
      serial,
      `test -d "${CORE_AUTH_BACKUP_DIR}" || cp -a "${CORE_AUTH_DEVICE_DIR}" "${CORE_AUTH_BACKUP_DIR}"`,
    );
    adbShell(adbPath, serial, `rm -rf "${CORE_AUTH_DEVICE_DIR}" && am force-stop ${CORE_PACKAGE}`);
    authMovedAside = true;
  }

  try {
    adbShell(adbPath, serial, `am start -W -n ${CORE_PACKAGE}/.MainActivity || true`);
    await timersPromises.scheduler.wait(2500);

    const voice = await runSingleSelfTestStage(adbPath, serial, "voice", 60_000);
    const llm = await runSingleSelfTestStage(adbPath, serial, "llm", 240_000);
    const agent = await runSingleSelfTestStage(adbPath, serial, "agent", 180_000);
    const merged = mergeLocalSelfTestStages({ voice, llm, agent });

    return {
      result: merged,
      stage: {
        stage: "local-self-test",
        status: merged.passed ? "passed" : "failed",
        detail: `completed=${String(merged.completed)} llmOk=${String(merged.llmOk)} voiceOk=${String(merged.voiceOk)} agentOk=${String(merged.agentOk)} authCleared=${String(authMovedAside)}${merged.summary ? ` ${merged.summary}` : ""}`,
      },
    };
  } finally {
    if (authMovedAside) {
      try {
        adbShell(
          adbPath,
          serial,
          `test -d "${CORE_AUTH_BACKUP_DIR}" && rm -rf "${CORE_AUTH_DEVICE_DIR}" && cp -a "${CORE_AUTH_BACKUP_DIR}" "${CORE_AUTH_DEVICE_DIR}" && chown -R ${String(coreUid)}:${String(coreUid)} "${CORE_AUTH_DEVICE_DIR}" && restorecon -R "${CORE_AUTH_DEVICE_DIR}" || true`,
        );
      } catch {
        adbShell(adbPath, serial, "true");
      }
    }
  }
}

async function verifyAllThinAppsOnPixel(
  adbPath: string,
  serial: string,
  coreUid: number,
): Promise<{ readonly stage: PixelDeployStageResult; readonly check: ThinAppSuiteCheck }> {
  const launcherDump = adbShell(
    adbPath,
    serial,
    "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER",
  );
  const launcher = inspectLauncherActivities(launcherDump);
  const activities = launcher.thinAlphaActivities;
  const failures: string[] = [];
  let distinctUids = 0;
  let crashes = 0;
  let ipcOk = 0;

  for (const activity of activities) {
    const thinPkg = activity.split("/")[0] ?? "";
    const thinDump = adbShell(adbPath, serial, `dumpsys package ${thinPkg}`);
    const thinUid = extractPackageUid(thinDump);
    adbShell(adbPath, serial, "logcat -c");
    adbShell(adbPath, serial, `am start -W -n ${activity} || true`);
    const deadline = Date.now() + 4500;
    let verdict = inspectThinAppLaunchLog("", thinPkg, coreUid, thinUid);
    while (Date.now() < deadline) {
      const logcat = adbRun(
        adbPath,
        serial,
        ["logcat", "-d", "-s", "AlphaThinApp", "AlphaPreferencesProvider", "AlphaAgentBroker", "AndroidRuntime", "ActivityManager"],
        30_000,
      );
      verdict = inspectThinAppLaunchLog(logcat, thinPkg, coreUid, thinUid);
      if (verdict.passed || verdict.hasCrash) break;
      await timersPromises.scheduler.wait(400);
    }
    if (verdict.ipc.distinctUids) distinctUids += 1;
    if (verdict.hasCrash) crashes += 1;
    if (verdict.ipc.passed) ipcOk += 1;
    if (!verdict.passed) {
      failures.push(`${thinPkg}(crash=${String(verdict.hasCrash)},uid=${String(verdict.ipc.distinctUids)},prefs=${String(verdict.ipc.hasPreferencesEvidence)},broker=${String(verdict.ipc.hasBrokerEvidence)})`);
    }
  }

  const total = activities.length;
  const passed = total >= FULL_SUITE_THIN_COUNT && crashes === 0 && ipcOk === total && failures.length === 0;
  return {
    check: { passed, total, distinctUids, crashes, ipcOk, failures },
    stage: {
      stage: "verify-all-thin-apps",
      status: passed ? "passed" : "failed",
      detail: passed
        ? `launched=${String(total)}/${String(FULL_SUITE_THIN_COUNT)} distinctUids=${String(distinctUids)}/${String(total)} crashes=${String(crashes)} ipcOk=${String(ipcOk)}/${String(total)}`
        : `launched=${String(total)}/${String(FULL_SUITE_THIN_COUNT)} distinctUids=${String(distinctUids)} crashes=${String(crashes)} ipcOk=${String(ipcOk)} failures=[${failures.join("; ")}]`,
    },
  };
}

async function verifyControlAndCaptureScreenshots(
  adbPath: string,
  serial: string,
  screenshotDir: string,
): Promise<{
  readonly controlStage: PixelDeployStageResult;
  readonly controlCheck: ControlTelemetryInspection;
  readonly screenshots: readonly string[];
}> {
  const shots: string[] = [];
  adbShell(adbPath, serial, "wm dismiss-keyguard && input keyevent KEYCODE_HOME");
  await timersPromises.scheduler.wait(1500);
  shots.push(captureDevicePng(adbPath, serial, path.join(screenshotDir, "launcher3-home.png")));

  adbShell(adbPath, serial, "input swipe 540 1900 540 400 300");
  await timersPromises.scheduler.wait(1200);
  shots.push(captureDevicePng(adbPath, serial, path.join(screenshotDir, "launcher3-drawer.png")));
  adbShell(adbPath, serial, "input keyevent KEYCODE_HOME");

  adbShell(adbPath, serial, "am start -W -n ai.alphacompute.notes/ai.alphacompute.thinapp.ThinAppActivity || true");
  await timersPromises.scheduler.wait(4000);
  shots.push(captureDevicePng(adbPath, serial, path.join(screenshotDir, "notes.png")));

  adbShell(adbPath, serial, "am start -W -n ai.alphacompute.settings/ai.alphacompute.thinapp.ThinAppActivity || true");
  await timersPromises.scheduler.wait(4000);
  shots.push(captureDevicePng(adbPath, serial, path.join(screenshotDir, "settings.png")));

  adbShell(adbPath, serial, "settings put secure accessibility_enabled 0 && settings delete secure enabled_accessibility_services");
  await timersPromises.scheduler.wait(500);
  adbShell(adbPath, serial, "logcat -c");
  adbShell(adbPath, serial, `settings put secure enabled_accessibility_services ${ACCESSIBILITY_SERVICE_COMPONENT} && settings put secure accessibility_enabled 1`);
  await timersPromises.scheduler.wait(1500);

  const readControlLog = () => adbRun(
    adbPath,
    serial,
    ["logcat", "-d", "-s", "AlphaAccessibilityService:*", "AlphaControlPolicy:*"],
    30_000,
  );

  adbShell(adbPath, serial, "am start -W -n org.mozilla.firefox/.App -a android.intent.action.VIEW -d https://example.com || am start -W -a android.intent.action.VIEW -d https://example.com");
  await timersPromises.scheduler.wait(2000);
  adbShell(adbPath, serial, "if dumpsys window displays | grep -qE 'permissioncontroller|RoleRequestActivity'; then input keyevent KEYCODE_BACK; sleep 1; am start -W -n org.mozilla.firefox/.App -a android.intent.action.VIEW -d https://example.com || true; fi");
  const browserDeadline = Date.now() + 8000;
  while (Date.now() < browserDeadline) {
    if (inspectControlTelemetry(readControlLog(), "org.mozilla.firefox").observedNodes > 0) break;
    await timersPromises.scheduler.wait(600);
  }
  shots.push(captureDevicePng(adbPath, serial, path.join(screenshotDir, "firefox.png")));

  adbShell(adbPath, serial, "am start -W -a android.settings.SETTINGS");
  const settingsDeadline = Date.now() + 8000;
  let controlCheck = inspectControlTelemetry(readControlLog(), "org.mozilla.firefox");
  while (Date.now() < settingsDeadline) {
    controlCheck = inspectControlTelemetry(readControlLog(), "org.mozilla.firefox");
    if (controlCheck.passed) break;
    await timersPromises.scheduler.wait(600);
  }
  shots.push(captureDevicePng(adbPath, serial, path.join(screenshotDir, "blocked-settings.png")));

  return {
    controlCheck,
    screenshots: shots,
    controlStage: {
      stage: "verify-third-party-control",
      status: controlCheck.passed ? "passed" : "failed",
      detail: `connected=${String(controlCheck.serviceConnected)} browser=${controlCheck.observedPackage ?? "none"} observedNodes=${String(controlCheck.observedNodes)} refusedSettings=${String(controlCheck.refusedSettings)} screenshots=${String(shots.length)}`,
    },
  };
}

/** Execute the full reversible all-local deployment and verification pipeline on a `userdebug` Pixel 10a. */
export async function executePixelDeploy(options: {
  readonly adbPath: string;
  readonly serial: string;
  readonly rootDir: string;
  readonly device: PixelDeviceInspection;
  readonly localApks: LocalSuiteApkSummary;
  readonly compatibility: PixelCompatibilityReport;
  readonly discoveredModels: readonly DiscoveredLocalModel[];
  readonly screenshotDir: string;
}): Promise<PixelDeployExecutionResult> {
  const { adbPath, serial, rootDir, device, localApks, compatibility, discoveredModels, screenshotDir } = options;
  const stages: PixelDeployStageResult[] = [];
  const backupPaths = resolveBackupPaths(device.installedCore.versionCode);

  adbRun(adbPath, serial, ["root"], 30_000);
  await timersPromises.scheduler.wait(1000);

  const hasUpdater = adbShell(adbPath, serial, `pm list packages ${SYSTEM_UPDATER_PACKAGE} || true`).includes(SYSTEM_UPDATER_PACKAGE);
  let updaterDisabled = false;
  if (hasUpdater) {
    adbShell(adbPath, serial, `pm disable-user --user 0 ${SYSTEM_UPDATER_PACKAGE} || true`);
    updaterDisabled = true;
    stages.push({
      stage: "pause-system-updater",
      status: "passed",
      detail: `Disabled ${SYSTEM_UPDATER_PACKAGE} for user 0 during deployment and verification`,
    });
  }

  let selfTest: LocalSelfTestResult | null = null;
  let thinAppsCheck: ThinAppSuiteCheck | null = null;
  let controlCheck: ControlTelemetryInspection | null = null;
  let screenshots: readonly string[] = [];

  try {
    const backupExists = adbShell(adbPath, serial, `test -f ${backupPaths.apkPath} && echo yes || echo no`).trim() === "yes";
    if (!backupExists) {
      adbShell(adbPath, serial, `cp ${DEVICE_CORE_APK} ${backupPaths.apkPath}`);
      adbShell(adbPath, serial, `test -d ${DEVICE_CORE_DIR}/lib/arm64 && mkdir -p ${backupPaths.libDir} && cp -a ${DEVICE_CORE_DIR}/lib/arm64/. ${backupPaths.libDir}/ || true`);
    }
    stages.push({
      stage: "backup-existing-core",
      status: "passed",
      detail: backupExists
        ? `Reused existing backup ${backupPaths.apkPath}`
        : `Backed up ${DEVICE_CORE_APK} (v${String(device.installedCore.versionCode)}) to ${backupPaths.apkPath}`,
    });

    const coreStage = await deployCoreApkStage(adbPath, serial, rootDir, device, localApks, compatibility);
    stages.push(coreStage);
    if (coreStage.status !== "passed") {
      return { ok: false, stages, selfTest, thinAppsCheck, controlCheck, screenshots, backupPath: backupPaths.apkPath };
    }

    if (updaterDisabled) {
      adbShell(adbPath, serial, `pm disable-user --user 0 ${SYSTEM_UPDATER_PACKAGE} || true`);
    }

    for (const thinRel of localApks.thinApkPaths) {
      adbRun(adbPath, serial, ["install", "-r", "-g", path.join(rootDir, thinRel)], 120_000);
    }
    stages.push({
      stage: "install-thin-apks",
      status: "passed",
      detail: `Installed ${String(localApks.thinApkPaths.length)} standalone thin APKs`,
    });

    const modelOut = stageModelsAndPreferences(adbPath, serial, discoveredModels);
    stages.push(modelOut.stage);
    if (modelOut.stage.status !== "passed" || modelOut.coreUid === null) {
      return { ok: false, stages, selfTest, thinAppsCheck, controlCheck, screenshots, backupPath: backupPaths.apkPath };
    }

    stages.push(configureRolesAndAccessibility(adbPath, serial));

    const selfTestOut = await runOnDeviceSelfTest(adbPath, serial, modelOut.coreUid);
    selfTest = selfTestOut.result;
    stages.push(selfTestOut.stage);

    const thinOut = await verifyAllThinAppsOnPixel(adbPath, serial, modelOut.coreUid);
    thinAppsCheck = thinOut.check;
    stages.push(thinOut.stage);

    const controlOut = await verifyControlAndCaptureScreenshots(adbPath, serial, screenshotDir);
    controlCheck = controlOut.controlCheck;
    screenshots = controlOut.screenshots;
    stages.push(controlOut.controlStage);
  } finally {
    if (updaterDisabled) {
      try {
        adbRun(adbPath, serial, ["root"], 30_000);
        adbShell(adbPath, serial, `pm enable ${SYSTEM_UPDATER_PACKAGE} || true`);
        stages.push({
          stage: "restore-system-updater",
          status: "passed",
          detail: `Re-enabled ${SYSTEM_UPDATER_PACKAGE}`,
        });
      } catch {
        stages.push({
          stage: "restore-system-updater",
          status: "failed",
          detail: `Could not re-enable ${SYSTEM_UPDATER_PACKAGE}`,
        });
      }
    }
  }

  const ok = stages.every((item) => item.status === "passed");
  return {
    ok,
    stages,
    selfTest,
    thinAppsCheck,
    controlCheck,
    screenshots,
    backupPath: backupPaths.apkPath,
  };
}

/** Execute `pnpm cli alpha-next pixel-deploy` (strictly read-only unless `--execute` is passed). */
export async function runPixelDeploy(
  flags: PixelDeployFlags,
  ctx: CliContext,
): Promise<CommandResult<PixelDeployReport>> {
  const {
    serial,
    modelsDir,
    screenshotDir,
    adbPath,
    device,
    localApks,
    discoveredModels,
    compatibility,
    steps,
  } = preparePixelDeployPlan(flags, ctx);
  const isExecute = flags.execute && !flags.dryRun;

  if (isExecute) {
    const reasons: string[] = [];
    if (!adbPath) reasons.push("adb binary not found.");
    if (!device.connected) reasons.push(`Device ${serial} is not connected.`);
    if (!device.isUserdebug || !device.isDebuggable || !device.bootloaderUnlocked) {
      reasons.push("Refusing live deploy: device must have ro.debuggable=1, userdebug build, and unlocked bootloader.");
    }
    if (compatibility.versionDowngrade) {
      reasons.push(`Refusing live deploy: local versionCode (${String(localApks.coreVersionCode)}) <= installed (${String(device.installedCore.versionCode)}).`);
    }
    if (!localApks.coreApkPath || localApks.thinApkPaths.length < 18) {
      reasons.push(`Refusing live deploy: expected AlphaCore + 18 thin APKs (found core=${String(localApks.coreApkPath !== null)}, thin=${String(localApks.thinApkPaths.length)}).`);
    }
    if (reasons.length > 0 || !adbPath) {
      return {
        ok: false,
        message: reasons.join(" "),
        data: {
          subcommand: "pixel-deploy",
          mode: "execute",
          executed: false,
          modelsDir,
          screenshotDir,
          device,
          localApks,
          discoveredModels,
          compatibility,
          steps,
        },
      };
    }

    const result = await executePixelDeploy({
      adbPath,
      serial,
      rootDir: ctx.rootDir,
      device,
      localApks,
      compatibility,
      discoveredModels,
      screenshotDir,
    });
    const report: PixelDeployReport = {
      subcommand: "pixel-deploy",
      mode: "execute",
      executed: true,
      modelsDir,
      screenshotDir,
      device,
      localApks,
      discoveredModels,
      compatibility,
      steps,
      stages: result.stages,
      selfTest: result.selfTest,
      thinAppsCheck: result.thinAppsCheck,
      controlCheck: result.controlCheck,
      screenshots: result.screenshots,
      backupPath: result.backupPath,
    };
    const lines = [
      `alpha-next pixel-deploy (execute)  serial:${serial}  ok:${String(result.ok)}  backup:${result.backupPath}`,
      ...result.stages.map((stage) => `  [${stage.status}] ${stage.stage}: ${stage.detail}`),
      ...result.screenshots.map((shot) => `  screenshot: ${shot}`),
    ];
    return result.ok
      ? { ok: true, data: report, lines }
      : { ok: false, message: "One or more Pixel 10a deployment/verification stages failed.", data: report };
  }

  const report: PixelDeployReport = {
    subcommand: "pixel-deploy",
    mode: "dry-run",
    executed: false,
    modelsDir,
    screenshotDir,
    device,
    localApks,
    discoveredModels,
    compatibility,
    steps,
  };
  const lines = [
    `alpha-next pixel-deploy (dry-run)  serial:${serial}  connected:${String(device.connected)}  device:${device.deviceCodename ?? "unknown"}  build:${device.buildType ?? "unknown"}`,
    `  installed: versionCode=${String(device.installedCore.versionCode)} cert=${device.installedCore.certSha256?.slice(0, 12) ?? "none"} path=${device.installedCore.codePath ?? "none"}`,
    `  local: coreVersionCode=${String(localApks.coreVersionCode)} cert=${localApks.coreCertSha256?.slice(0, 12) ?? "none"} thinApks=${String(localApks.thinApkPaths.length)} models=${String(discoveredModels.length)}`,
    `  directInstall:${String(compatibility.directAdbInstallPossible)}  overlayfsRemount:${String(compatibility.overlayfsRemountAvailable)}  modelsReady:${String(compatibility.modelsReady)}`,
    ...compatibility.warnings.map((warning) => `  warning: ${warning}`),
    ...steps.map((step) => `  step: ${step}`),
  ];
  return { ok: true, data: report, lines };
}

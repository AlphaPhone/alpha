import { execFile, execFileSync, spawn } from "node:child_process";
import { createHash } from "node:crypto";
import fs from "node:fs";
import https from "node:https";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import { sleepMs as waitMs } from "../../lib/sleep.ts";
import { promisify } from "node:util";
import { resolveAndroidAvdHome } from "../alpha-next-emulator.ts";
import { resolveAndroidSdkRoot } from "../alpha-next-validate.ts";

export type E2eMode = "silent" | "background" | "prompt" | "negative" | "all";

export interface ScenarioResult {
  readonly scenario: string;
  readonly ok: boolean;
  readonly detail: string;
  readonly observed?: Record<string, unknown>;
}

export interface EmulatorE2eReport {
  readonly ok: boolean;
  readonly serial: string;
  readonly port: number;
  readonly manifestUrl: string;
  readonly caCertSha256: string;
  readonly scenarios: readonly ScenarioResult[];
}

export interface LocalOtaServerStats {
  readonly manifestRequests: number;
  readonly manifest404Requests: number;
  readonly apkRequests: number;
  readonly rangeRequests: number;
}

const PACKAGE = "ai.alphacompute.alphaphone";
const HOME_ROLE = "android.app.role.HOME";
const SAFE_PRIVATE_PATH = /^[A-Za-z0-9._/-]+$/;
const execFileAsync = promisify(execFile);

function sleepMs(ms: number): Promise<void> {
  return waitMs(ms);
}

function sha256File(filePath: string): string {
  const hash = createHash("sha256");
  const fd = fs.openSync(filePath, "r");
  try {
    const chunk = Buffer.alloc(1024 * 1024);
    for (let read = fs.readSync(fd, chunk, 0, chunk.length, null); read > 0; read = fs.readSync(fd, chunk, 0, chunk.length, null)) {
      hash.update(chunk.subarray(0, read));
    }
  } finally {
    fs.closeSync(fd);
  }
  return hash.digest("hex");
}

function buildTool(name: string): string {
  const tool = path.join(resolveAndroidSdkRoot(), "build-tools/36.0.0", name);
  return fs.existsSync(tool) ? tool : name;
}

function adbBin(): string {
  const sdkAdb = path.join(resolveAndroidSdkRoot(), "platform-tools/adb");
  return fs.existsSync(sdkAdb) ? sdkAdb : (process.env.ADB ?? "adb");
}

function opensslBin(): string {
  if (process.env.OPENSSL_BIN) return process.env.OPENSSL_BIN;
  for (const candidate of ["/usr/bin/openssl", "/opt/homebrew/bin/openssl", "/usr/local/bin/openssl"]) {
    if (fs.existsSync(candidate)) return candidate;
  }
  return "openssl";
}

/** Runs one adb command against `serial` and returns what it printed. */
export async function adb(serial: string, args: readonly string[], timeout = 120_000): Promise<string> {
  const { stdout } = await execFileAsync(adbBin(), ["-s", serial, ...args], {
    encoding: "utf8",
    timeout,
    maxBuffer: 32 * 1024 * 1024,
  });
  return stdout;
}

// spec/app/update/index.md, "Each installed flavor selects only the well-formed release matching its own flavor and signing root"
/** Reads the same component identities as Android's LauncherApkVariant from the installed base APK. */
export async function installedApkVariant(apk: string, aapt = buildTool("aapt")): Promise<"launcher" | "core" | "unknown"> {
  const { parseXmlTree, parseAaptAttributeValue } = await import("@elizaos/os");
  let tree: string;
  try {
    tree = execFileSync(aapt, ["dump", "xmltree", apk, "AndroidManifest.xml"], { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
  } catch {
    return "unknown";
  }
  const android = tree.split("\n").filter(line => !/^\s*A: /.test(line) || /^\s*A: (?:package=|android:\w+\(0x01[0-9a-f]{6}\)=)/.test(line));
  const roots = parseXmlTree(android.join("\n"), { decodeAttribute: parseAaptAttributeValue }).children;
  const [manifest] = roots;
  if (roots.length !== 1 || manifest?.name !== "manifest" || manifest.attrs.package !== PACKAGE) return "unknown";
  const apps = manifest.children.filter(node => node.name === "application");
  const [app] = apps;
  if (apps.length !== 1 || !app) return "unknown";
  const qualified = (name: string) => name.startsWith(".") ? PACKAGE + name : name.includes(".") ? name : PACKAGE + "." + name;
  const components = app.children.filter(node => ["activity", "activity-alias", "service"].includes(node.name));
  if (components.some(node => !node.attrs.name)) return "unknown";
  const activities = components.filter(node => node.name !== "service" && qualified(node.attrs.name) === PACKAGE + ".MainActivity");
  const [main] = activities;
  if (activities.length !== 1 || main?.name !== "activity" || main.attrs.targetActivity !== undefined) return "unknown";
  const services = components.filter(node => node.name === "service");
  const overlays = services.filter(node => qualified(node.attrs.name) === PACKAGE + ".overlay.AlphaFloatingOverlayService");
  if (main.attrs.exported === "true" && overlays.length === 0) return "launcher";
  const [overlay] = overlays;
  const autofill = services.some(node => node.attrs.exported === "true" && node.attrs.permission === "android.permission.BIND_AUTOFILL_SERVICE");
  return main.attrs.exported === "false" && overlays.length === 1 && overlay?.attrs.exported === "true"
    && overlay.attrs.permission === "ai.alphacompute.permission.AGENT_IPC" && autofill ? "core" : "unknown";
}

export interface ApkMeta {
  readonly versionCode: number;
  readonly versionName: string;
  readonly signerSha256: string;
  readonly sizeBytes: number;
  readonly sha256: string;
}

/** Reads an Alpha launcher APK's version, the SHA-256 of its signing certificate, its size and its digest. */
export function inspectApk(filePath: string): ApkMeta {
  const badging = execFileSync(buildTool("aapt"), ["dump", "badging", filePath], { encoding: "utf8", maxBuffer: 32 * 1024 * 1024 });
  const match = /^package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'/m.exec(badging);
  if (!match || match[1] !== PACKAGE) {
    throw new Error(`${filePath} is not package ${PACKAGE}`);
  }
  const certs = execFileSync(buildTool("apksigner"), ["verify", "--print-certs", filePath], { encoding: "utf8" });
  const signer = /Signer #1 certificate SHA-256 digest:\s*([0-9a-fA-F]{64})/.exec(certs)?.[1]?.toLowerCase();
  if (!signer) {
    throw new Error(`${filePath} has no verifiable Signer #1 SHA-256 digest`);
  }
  return {
    versionCode: Number(match[2]),
    versionName: match[3] || "0.1.0",
    signerSha256: signer,
    sizeBytes: fs.statSync(filePath).size,
    sha256: sha256File(filePath),
  };
}

/** Generates an ephemeral v3 CA and localhost TLS certificate for local HTTPS OTA tests. */
export function generateLocalTlsCerts(dir: string): { readonly caCertPath: string; readonly caCertPem: Buffer; readonly keyPem: Buffer; readonly certPem: Buffer } {
  const caKey = path.join(dir, "ca.key");
  const caCsr = path.join(dir, "ca.csr");
  const caCert = path.join(dir, "ca.pem");
  const caExt = path.join(dir, "ca.ext");
  const serverKey = path.join(dir, "server.key");
  const serverCsr = path.join(dir, "server.csr");
  const serverCert = path.join(dir, "server.pem");
  const extFile = path.join(dir, "san.ext");
  fs.writeFileSync(caExt, "basicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign,cRLSign\nsubjectKeyIdentifier=hash\n");
  fs.writeFileSync(extFile, "subjectAltName=IP:127.0.0.1,DNS:localhost\nbasicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\nauthorityKeyIdentifier=keyid,issuer\n");
  const ssl = opensslBin();
  execFileSync(ssl, ["req", "-new", "-newkey", "rsa:2048", "-nodes", "-keyout", caKey, "-out", caCsr, "-subj", "/CN=Alpha Local OTA Test CA"], { stdio: "ignore" });
  execFileSync(ssl, ["x509", "-req", "-in", caCsr, "-signkey", caKey, "-out", caCert, "-days", "2", "-sha256", "-extfile", caExt], { stdio: "ignore" });
  execFileSync(ssl, ["req", "-new", "-newkey", "rsa:2048", "-nodes", "-keyout", serverKey, "-out", serverCsr, "-subj", "/CN=127.0.0.1"], { stdio: "ignore" });
  execFileSync(ssl, ["x509", "-req", "-in", serverCsr, "-CA", caCert, "-CAkey", caKey, "-CAcreateserial", "-out", serverCert, "-days", "2", "-sha256", "-extfile", extFile], { stdio: "ignore" });
  return {
    caCertPath: caCert,
    caCertPem: fs.readFileSync(caCert),
    keyPem: fs.readFileSync(serverKey),
    certPem: fs.readFileSync(serverCert),
  };
}

type ServerFeed =
  | { readonly kind: "manifest"; readonly payload: Record<string, unknown> }
  | { readonly kind: "withdrawn" };

interface LocalOtaServer {
  readonly port: number;
  readonly setFeed: (feed: ServerFeed) => void;
  readonly setTruncateNextApkBytes: (bytes: number | null) => void;
  readonly stats: () => LocalOtaServerStats;
  readonly resetStats: () => void;
  readonly close: () => Promise<void>;
}

/** Starts a local HTTPS OTA manifest and Range-capable APK server on 127.0.0.1. */
export async function startLocalOtaServer(options: {
  readonly keyPem: Buffer;
  readonly certPem: Buffer;
  readonly apkFiles: ReadonlyMap<string, string>;
}): Promise<LocalOtaServer> {
  let feed: ServerFeed = { kind: "withdrawn" };
  let truncateNextApkBytes: number | null = null;
  let manifestRequests = 0;
  let manifest404Requests = 0;
  let apkRequests = 0;
  let rangeRequests = 0;
  const server = https.createServer({ key: options.keyPem, cert: options.certPem }, (req, res) => {
    const reqUrl = URL.parse(req.url ?? "/", "https://127.0.0.1");
    const pathname = reqUrl?.pathname ?? "/";
    if (pathname === "/alpha-update-stable.json") {
      manifestRequests++;
      if (feed.kind === "withdrawn") {
        manifest404Requests++;
        res.writeHead(404, { "content-type": "text/plain" }).end("Not Found");
        return;
      }
      const body = Buffer.from(`${JSON.stringify(feed.payload, null, 2)}\n`, "utf8");
      res.writeHead(200, { "content-type": "application/json", "content-length": String(body.length), "cache-control": "no-store" });
      if (req.method === "HEAD") {
        res.end();
      } else {
        res.end(body);
      }
      return;
    }
    const assetName = pathname.replace(/^\//, "");
    const filePath = options.apkFiles.get(assetName);
    if (!filePath || !fs.existsSync(filePath)) {
      res.writeHead(404, { "content-type": "text/plain" }).end("Not Found");
      return;
    }
    apkRequests++;
    const total = fs.statSync(filePath).size;
    const rangeHeader = req.headers.range;
    if (typeof rangeHeader === "string") {
      const match = /^bytes=(\d+)-(\d*)$/.exec(rangeHeader);
      if (match) {
        const start = Number(match[1]);
        const end = match[2] ? Math.min(Number(match[2]), total - 1) : total - 1;
        if (start >= 0 && start <= end && end < total) {
          rangeRequests++;
          res.writeHead(206, {
            "content-type": "application/vnd.android.package-archive",
            "accept-ranges": "bytes",
            "content-range": `bytes ${start}-${end}/${total}`,
            "content-length": String(end - start + 1),
          });
          if (req.method === "HEAD") {
            res.end();
          } else {
            fs.createReadStream(filePath, { start, end }).pipe(res);
          }
          return;
        }
      }
    }
    if (truncateNextApkBytes !== null && truncateNextApkBytes > 0 && truncateNextApkBytes < total && req.method !== "HEAD") {
      const limit = truncateNextApkBytes;
      truncateNextApkBytes = null;
      const slice = Buffer.alloc(limit);
      const fd = fs.openSync(filePath, "r");
      let filled = 0;
      try {
        while (filled < limit) {
          const read = fs.readSync(fd, slice, filled, limit - filled, filled);
          if (read <= 0) break;
          filled += read;
        }
      } finally {
        fs.closeSync(fd);
      }
      res.writeHead(200, {
        "content-type": "application/vnd.android.package-archive",
        "accept-ranges": "bytes",
        "content-length": String(total),
      });
      res.write(slice.subarray(0, filled), () => {
        res.socket?.destroy();
      });
      return;
    }
    res.writeHead(200, {
      "content-type": "application/vnd.android.package-archive",
      "accept-ranges": "bytes",
      "content-length": String(total),
    });
    if (req.method === "HEAD") {
      res.end();
    } else {
      fs.createReadStream(filePath).pipe(res);
    }
  });
  await new Promise<void>((resolve, reject) => {
    server.once("error", reject);
    server.listen(0, "127.0.0.1", () => resolve());
  });
  const address = server.address() as AddressInfo;
  return {
    port: address.port,
    setFeed: (next) => {
      feed = next;
    },
    setTruncateNextApkBytes: (bytes) => {
      truncateNextApkBytes = bytes;
    },
    stats: () => ({ manifestRequests, manifest404Requests, apkRequests, rangeRequests }),
    resetStats: () => {
      manifestRequests = 0;
      manifest404Requests = 0;
      apkRequests = 0;
      rangeRequests = 0;
      truncateNextApkBytes = null;
    },
    close: () => new Promise<void>((resolve) => {
      server.close(() => resolve());
      server.closeAllConnections();
    }),
  };
}

/** The serials adb reports as connected and authorized. */
export async function listConnectedDevices(): Promise<readonly string[]> {
  const { stdout } = await execFileAsync(adbBin(), ["devices"], { encoding: "utf8", timeout: 15_000 });
  return stdout
    .split(/\r?\n/)
    .slice(1)
    .map((line) => line.trim().split(/\s+/))
    .filter((parts) => parts.length >= 2 && parts[1] === "device")
    .map((parts) => parts[0] ?? "")
    .filter((serial) => serial.length > 0);
}

async function runningAvdName(serial: string): Promise<string | null> {
  try {
    const out = await adb(serial, ["emu", "avd", "name"], 5_000);
    const first = out.split(/\r?\n/).map((line) => line.trim()).find((line) => line.length > 0 && line !== "OK");
    return first ?? null;
  } catch {
    return null;
  }
}

async function resolveOrBootEmulator(serial: string | undefined, avd: string | undefined): Promise<{ readonly serial: string; readonly spawnedPid: number | null; readonly bootedByUs: boolean }> {
  if (serial) return { serial, spawnedPid: null, bootedByUs: false };
  const emulators = (await listConnectedDevices()).filter((id) => id.startsWith("emulator-"));
  if (avd) {
    for (const id of emulators) {
      if ((await runningAvdName(id)) === avd) return { serial: id, spawnedPid: null, bootedByUs: false };
    }
  } else if (emulators.length > 0 && emulators[0]) {
    return { serial: emulators[0], spawnedPid: null, bootedByUs: false };
  }
  if (!avd) {
    throw new Error("No booted Android emulator found; pass --serial <id> or --avd <name>");
  }
  const before = new Set(emulators);
  const emulatorBin = path.join(resolveAndroidSdkRoot(), "emulator/emulator");
  const gpuMode = process.platform === "darwin" ? "host" : "swiftshader_indirect";
  const child = spawn(emulatorBin, ["-avd", avd, "-no-window", "-no-audio", "-no-boot-anim", "-no-snapshot", "-gpu", gpuMode], {
    detached: true,
    stdio: "ignore",
    env: { ...process.env, ANDROID_AVD_HOME: resolveAndroidAvdHome(process.env, avd) },
  });
  child.unref();
  for (let attempt = 0; attempt < 240; attempt++) {
    await sleepMs(2_000);
    const candidates = (await listConnectedDevices()).filter((id) => id.startsWith("emulator-") && !before.has(id));
    for (const id of candidates) {
      try {
        if ((await adb(id, ["shell", "getprop", "sys.boot_completed"], 10_000)).trim() === "1") {
          return { serial: id, spawnedPid: child.pid ?? null, bootedByUs: true };
        }
      } catch {
        void 0;
      }
    }
  }
  const leftover = (await listConnectedDevices()).filter((id) => id.startsWith("emulator-") && !before.has(id));
  for (const id of leftover) {
    await shutdownEmulator(id, null);
  }
  if (child.pid !== undefined) {
    try {
      process.kill(-child.pid, "SIGTERM");
    } catch {
      void 0;
    }
  }
  throw new Error(`Emulator AVD ${avd} did not finish booting within 480 seconds`);
}

interface PackageSnapshot {
  readonly versionCode: number;
  readonly uid: string;
  readonly firstInstallTime: string;
  readonly initiator: string;
  readonly apkSha256: string;
  readonly homeHolders: readonly string[];
}

async function readVersionCode(serial: string): Promise<number> {
  try {
    const dump = await adb(serial, ["shell", "dumpsys", "package", PACKAGE], 20_000);
    return Number(/versionCode=(\d+)/.exec(dump)?.[1] ?? "0");
  } catch {
    return 0;
  }
}

async function readPackageSnapshot(serial: string): Promise<PackageSnapshot> {
  let lastError: unknown;
  for (let attempt = 0; attempt < 5; attempt++) {
    try {
      const dump = await adb(serial, ["shell", "dumpsys", "package", PACKAGE]);
      const versionCode = Number(/versionCode=(\d+)/.exec(dump)?.[1] ?? "0");
      const uid = /(?:userId|appId)=([^\s]+)/.exec(dump)?.[1] ?? "";
      const firstInstallTime = /firstInstallTime=([^\r\n]+)/.exec(dump)?.[1]?.trim() ?? "";
      const initiator = /(?:installInitiatingPackageName|initiatingPackageName)=([^\s,}]+)/.exec(dump)?.[1] ?? "";
      const apkPath = /^package:(\/\S+\.apk)$/m.exec(await adb(serial, ["shell", "pm", "path", PACKAGE]))?.[1] ?? "";
      const apkSha256 = apkPath ? (/^([0-9a-f]{64})\b/.exec((await adb(serial, ["shell", "sha256sum", apkPath])).trim())?.[1] ?? "") : "";
      const homeHolders = (await adb(serial, ["shell", "cmd", "role", "get-role-holders", "--user", "0", HOME_ROLE]))
        .trim()
        .split(/[;\s]+/)
        .filter(Boolean);
      return { versionCode, uid, firstInstallTime, initiator, apkSha256, homeHolders };
    } catch (error) {
      lastError = error;
      await sleepMs(2_000);
    }
  }
  throw lastError;
}

async function waitUntil(check: () => Promise<boolean>, maxWaitSeconds: number): Promise<boolean> {
  const deadline = Date.now() + maxWaitSeconds * 1_000;
  while (Date.now() < deadline) {
    if (await check()) return true;
    await sleepMs(2_000);
  }
  return check();
}

function xmlEscape(value: string): string {
  return value.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");
}

async function uninstallIfPresent(serial: string): Promise<void> {
  try {
    await adb(serial, ["uninstall", PACKAGE]);
  } catch {
    void 0;
  }
}

async function writeDebugManifestOverride(serial: string, manifestUrl: string): Promise<void> {
  const xml = `<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n  <string name="manifestUrl">${xmlEscape(manifestUrl)}</string>\n</map>\n`;
  const b64 = Buffer.from(xml, "utf8").toString("base64");
  await adb(serial, [
    "shell",
    `run-as ${PACKAGE} sh -c 'mkdir -p shared_prefs && printf %s ${b64} | base64 -d > shared_prefs/alpha-debug-update.xml'`,
  ]);
}

async function hasPrivateFile(serial: string, relativePath: string): Promise<boolean> {
  if (!SAFE_PRIVATE_PATH.test(relativePath)) {
    throw new Error(`Unsafe relative path: ${relativePath}`);
  }
  try {
    const out = (await adb(serial, [
      "shell",
      `run-as ${PACKAGE} sh -c 'test -f "${relativePath}" && echo yes || echo no'`,
    ], 15_000)).trim();
    return out === "yes";
  } catch {
    return false;
  }
}

const CLEARED_PAUSE_JOURNAL_B64 = Buffer.from([0x52, 0x55, 0x50, 0x31, 0x00]).toString("base64");

async function isRuntimeUpdatePauseCleared(serial: string): Promise<boolean> {
  try {
    const out = (await adb(serial, [
      "shell",
      `run-as ${PACKAGE} sh -c 'if [ ! -f no_backup/app-update-pause/pause ]; then echo absent; else base64 no_backup/app-update-pause/pause | tr -d "\\n\\r"; fi'`,
    ], 15_000)).trim();
    return out === "absent" || out === CLEARED_PAUSE_JOURNAL_B64;
  } catch {
    return false;
  }
}

async function clearWebViewState(serial: string): Promise<void> {
  await adb(serial, ["shell", "am", "force-stop", PACKAGE]);
  await adb(serial, ["shell", `run-as ${PACKAGE} sh -c 'rm -rf app_webview'`]);
}

async function installEphemeralUserCa(serial: string, caCertPath: string): Promise<string> {
  const hash = execFileSync(opensslBin(), ["x509", "-inform", "PEM", "-subject_hash_old", "-in", caCertPath, "-noout"], { encoding: "utf8" }).trim();
  if (!/^[0-9a-f]{8}$/i.test(hash)) {
    throw new Error(`Failed to compute OpenSSL subject_hash_old for ${caCertPath}`);
  }
  const rooted = await waitUntil(async () => {
    try {
      await adb(serial, ["root"], 20_000);
      await adb(serial, ["wait-for-device"], 30_000);
      return (await adb(serial, ["shell", "id"], 10_000)).includes("uid=0");
    } catch {
      return false;
    }
  }, 60);
  if (!rooted) {
    throw new Error(`Emulator ${serial} did not grant adb root within a minute of booting; cannot install ephemeral local CA`);
  }
  const remotePath = `/data/misc/user/0/cacerts-added/${hash}.0`;
  await adb(serial, ["shell", "mkdir", "-p", "/data/misc/user/0/cacerts-added"]);
  await adb(serial, ["push", caCertPath, remotePath]);
  await adb(serial, ["shell", "chmod", "644", remotePath]);
  try {
    await adb(serial, ["shell", "chown", "system:system", remotePath], 10_000);
  } catch {
    void 0;
  }
  try {
    await adb(serial, ["shell", "restorecon", remotePath], 10_000);
  } catch {
    void 0;
  }
  return remotePath;
}

async function wakeAndUnlock(serial: string): Promise<void> {
  try {
    await adb(serial, ["shell", "settings", "put", "global", "hide_error_dialogs", "1"], 10_000);
    await adb(serial, ["shell", "settings", "put", "secure", "anr_show_background", "0"], 10_000);
    const focus = await adb(serial, ["shell", "dumpsys", "window"], 10_000);
    if (focus.includes("Application Not Responding: com.android.systemui")) {
      await adb(serial, ["shell", "killall", "com.android.systemui"], 10_000);
      await sleepMs(3_000);
    }
    await adb(serial, ["shell", "input", "keyevent", "224"], 10_000);
    await adb(serial, ["shell", "wm", "dismiss-keyguard"], 10_000);
  } catch {
    void 0;
  }
}

async function sleepScreen(serial: string): Promise<boolean> {
  try {
    await adb(serial, ["shell", "input", "keyevent", "223"], 10_000);
  } catch {
    return false;
  }
  return waitUntil(async () => {
    try {
      const power = await adb(serial, ["shell", "dumpsys", "power"], 10_000);
      return /mWakefulness=(?:Asleep|Dozing)|Display Power: state=OFF/.test(power);
    } catch {
      return false;
    }
  }, 15);
}

interface ScheduledJob {
  readonly namespace: string | null;
  readonly id: string;
}

async function findWorkManagerJobs(serial: string): Promise<readonly ScheduledJob[]> {
  const dump = await adb(serial, ["shell", "dumpsys", "jobscheduler"], 20_000);
  const jobs: ScheduledJob[] = [];
  const seen = new Set<string>();
  const pattern = /JOB (?:([^\s:#]+):|#)?u\d+a\d+\/(\d+):[^\n]*ai\.alphacompute\.alphaphone\/androidx\.work\.impl\.background\.systemjob\.SystemJobService/g;
  for (const match of dump.matchAll(pattern)) {
    const namespace = match[1] ?? null;
    const id = match[2];
    const key = `${namespace ?? ""}:${id ?? ""}`;
    if (id && !seen.has(key)) {
      seen.add(key);
      jobs.push({ namespace, id });
    }
  }
  return jobs;
}

async function waitWorkManagerEnqueued(serial: string): Promise<boolean> {
  return waitUntil(async () => {
    try {
      const out = (await adb(serial, [
        "shell",
        `run-as ${PACKAGE} sqlite3 no_backup/androidx.work.workdb "SELECT COUNT(*) FROM WorkSpec WHERE worker_class_name = '${PACKAGE}.LauncherUpdateWorker' AND state = 0;"`,
      ], 10_000)).trim();
      return Number(out) > 0;
    } catch {
      return false;
    }
  }, 30);
}

async function triggerWorkManagerJobs(serial: string): Promise<readonly string[]> {
  await waitWorkManagerEnqueued(serial);
  try {
    await adb(serial, [
      "shell",
      `run-as ${PACKAGE} sqlite3 no_backup/androidx.work.workdb "UPDATE WorkSpec SET last_enqueue_time = 1, initial_delay = 0 WHERE worker_class_name = '${PACKAGE}.LauncherUpdateWorker' AND state = 0;"`,
    ], 15_000);
  } catch {
    void 0;
  }
  const jobs = await findWorkManagerJobs(serial);
  for (const job of jobs) {
    try {
      const args = job.namespace
        ? ["shell", "cmd", "jobscheduler", "run", "-f", "-n", job.namespace, PACKAGE, job.id]
        : ["shell", "cmd", "jobscheduler", "run", "-f", PACKAGE, job.id];
      await adb(serial, args, 15_000);
    } catch {
      void 0;
    }
  }
  return jobs.map((job) => (job.namespace ? `${job.namespace}:${job.id}` : job.id));
}

async function prepareScenarioApp(serial: string, apkPath: string, manifestUrl: string, selfOwned: boolean, grantInstallOp: boolean): Promise<void> {
  await uninstallIfPresent(serial);
  await adb(serial, ["install", "-r", apkPath], 300_000);
  const installedPath = /^package:(\/\S+\.apk)$/m.exec(await adb(serial, ["shell", "pm", "path", PACKAGE]))?.[1] ?? "";
  if (!installedPath) {
    throw new Error(`Could not resolve installed APK path for ${PACKAGE} to assign installer ownership`);
  }
  const installerOwner = selfOwned ? PACKAGE : "com.android.shell";
  await adb(serial, ["shell", "pm", "install", "-r", "-i", installerOwner, installedPath], 300_000);
  if (grantInstallOp) {
    await adb(serial, ["shell", "appops", "set", PACKAGE, "REQUEST_INSTALL_PACKAGES", "allow"]);
  }
  if (selfOwned) {
    await adb(serial, ["shell", "cmd", "role", "add-role-holder", "--user", "0", HOME_ROLE, PACKAGE]);
  }
  await writeDebugManifestOverride(serial, manifestUrl);
  await wakeAndUnlock(serial);
}

async function shutdownEmulator(serial: string, spawnedPid: number | null): Promise<void> {
  try {
    await adb(serial, ["emu", "kill"], 15_000);
  } catch {
    if (spawnedPid !== null) {
      try {
        process.kill(-spawnedPid, "SIGTERM");
      } catch {
        void 0;
      }
    }
  }
}

async function clearLogcat(serial: string): Promise<void> {
  try {
    await adb(serial, ["logcat", "-c"], 15_000);
  } catch {
    void 0;
  }
}

/** Keeps the phone's log of a scenario that failed, and returns where; nothing when the log could not be read. */
async function saveLogcat(serial: string, label: string): Promise<string | undefined> {
  try {
    const file = path.join(fs.mkdtempSync(path.join(os.tmpdir(), "alpha-ota-e2e-log-")), `${label}.txt`);
    fs.writeFileSync(file, await adb(serial, ["logcat", "-d", "-v", "time"], 60_000));
    return file;
  } catch {
    return undefined;
  }
}

interface ScenarioContext {
  readonly serial: string;
  readonly server: LocalOtaServer;
  readonly manifestUrl: string;
  readonly validManifest: Record<string, unknown>;
  readonly v1Path: string;
  readonly v1: ApkMeta;
  readonly v2: ApkMeta;
  readonly userCaInstalled: boolean;
}

async function settleUpgradeSnapshot(ctx: ScenarioContext, wakeFirst: boolean, maxWaitSeconds = 300) {
  const upgraded = await waitUntil(async () => (await readVersionCode(ctx.serial)) === ctx.v2.versionCode, maxWaitSeconds);
  if (wakeFirst) await wakeAndUnlock(ctx.serial);
  if (upgraded) {
    await adb(ctx.serial, ["shell", "am", "start", "-W", "-n", `${PACKAGE}/.MainActivity`]);
  }
  const pauseCleared = upgraded && await waitUntil(() => isRuntimeUpdatePauseCleared(ctx.serial), 20);
  const after = await readPackageSnapshot(ctx.serial);
  const traffic = ctx.server.stats();
  return { upgraded, pauseCleared, after, traffic };
}

/**
 * Runs the pending background worker again every twenty seconds until the phone runs v2 or the wait is over, and
 * returns how many runs that took. The updater puts a commit off while Alpha's page is still starting or connecting
 * to its agent, and WorkManager would run it again minutes later; this compresses that backoff, as the first run's
 * trigger compresses the worker's schedule.
 */
async function rerunWorkerUntilUpgraded(ctx: ScenarioContext, maxWaitSeconds: number): Promise<number> {
  const deadline = Date.now() + maxWaitSeconds * 1_000;
  const upgraded = async () => (await readVersionCode(ctx.serial)) === ctx.v2.versionCode;
  let runs = 0;
  while (Date.now() < deadline && !(await upgraded())) {
    await triggerWorkManagerJobs(ctx.serial);
    runs++;
    await waitUntil(upgraded, 20);
  }
  return runs;
}

async function armBackgroundScenario(ctx: ScenarioContext, selfInstaller: boolean) {
  ctx.server.resetStats();
  ctx.server.setFeed({ kind: "withdrawn" });
  await prepareScenarioApp(ctx.serial, ctx.v1Path, ctx.manifestUrl, selfInstaller, true);
  const before = await readPackageSnapshot(ctx.serial);
  await adb(ctx.serial, ["shell", "am", "start", "-W", "-n", `${PACKAGE}/.MainActivity`]);
  await waitUntil(async () => (await findWorkManagerJobs(ctx.serial)).length > 0, 30);
  const asleep = await sleepScreen(ctx.serial);
  ctx.server.resetStats();
  ctx.server.setFeed({ kind: "manifest", payload: ctx.validManifest });
  return { before, asleep };
}

async function runSilentScenario(ctx: ScenarioContext): Promise<ScenarioResult> {
  ctx.server.resetStats();
  ctx.server.setFeed({ kind: "manifest", payload: ctx.validManifest });
  await prepareScenarioApp(ctx.serial, ctx.v1Path, ctx.manifestUrl, true, true);
  const before = await readPackageSnapshot(ctx.serial);
  await adb(ctx.serial, ["shell", "am", "start", "-W", "-n", `${PACKAGE}/.MainActivity`]);
  const { upgraded, pauseCleared, after, traffic } = await settleUpgradeSnapshot(ctx, false);
  const passed = upgraded
    && pauseCleared
    && traffic.manifestRequests > 0
    && traffic.apkRequests > 0
    && after.uid === before.uid
    && after.firstInstallTime === before.firstInstallTime
    && after.apkSha256 === ctx.v2.sha256
    && after.initiator === PACKAGE
    && after.homeHolders.includes(PACKAGE);
  return {
    scenario: "silent-auto-update",
    ok: passed,
    detail: passed
      ? `Upgraded in place from v${before.versionCode} to v${after.versionCode} with initiator=${after.initiator}, RuntimeUpdatePause cleared, and HOME retained`
      : `Observed v${after.versionCode} (expected v${ctx.v2.versionCode}), pauseCleared=${String(pauseCleared)}, initiator=${after.initiator}, shaMatch=${String(after.apkSha256 === ctx.v2.sha256)}, manifestReqs=${traffic.manifestRequests}, apkReqs=${traffic.apkRequests}`,
    observed: { before, after, pauseCleared, traffic, userCaInstalled: ctx.userCaInstalled },
  };
}

async function runBackgroundRangeScenario(ctx: ScenarioContext): Promise<ScenarioResult> {
  const { before, asleep } = await armBackgroundScenario(ctx, true);
  ctx.server.setTruncateNextApkBytes(262_144);
  const firstJobs = await triggerWorkManagerJobs(ctx.serial);
  const partialWritten = await waitUntil(
    () => hasPrivateFile(ctx.serial, `no_backup/ota-stage/${ctx.v2.sha256}.partial`),
    45,
  );
  await sleepMs(3_000);
  const laterRuns = await rerunWorkerUntilUpgraded(ctx, 300);
  const { upgraded, pauseCleared, after, traffic } = await settleUpgradeSnapshot(ctx, true, 10);
  const passed = asleep
    && partialWritten
    && upgraded
    && pauseCleared
    && traffic.rangeRequests >= 1
    && after.uid === before.uid
    && after.firstInstallTime === before.firstInstallTime
    && after.apkSha256 === ctx.v2.sha256
    && after.initiator === PACKAGE
    && after.homeHolders.includes(PACKAGE);
  return {
    scenario: "background-worker-range-silent-update",
    ok: passed,
    detail: passed
      ? `Screen-off LauncherUpdateWorker resumed partial via HTTP 206 (${traffic.rangeRequests} Range req) and silently upgraded v${before.versionCode}->v${after.versionCode} on worker run ${laterRuns + 1}`
      : `Background worker failed: asleep=${String(asleep)}, partial=${String(partialWritten)}, rangeReqs=${traffic.rangeRequests}, v=${after.versionCode}, pauseCleared=${String(pauseCleared)}, workerRuns=${laterRuns + 1}`,
    observed: { before, after, asleep, partialWritten, pauseCleared, firstJobs, laterRuns, traffic },
  };
}

/**
 * How Android ended an update Alpha committed in front without owning its own install record: it asked the owner, or
 * it installed it. Android documents that an installer updating itself needs no confirmation once the owner allowed
 * its installs, so either ending is Android's to choose; the phone must end in one of them.
 */
type ForegroundEnding = "asked" | "installed" | "neither";

async function foregroundEnding(ctx: ScenarioContext, maxWaitSeconds: number): Promise<ForegroundEnding> {
  const deadline = Date.now() + maxWaitSeconds * 1_000;
  while (Date.now() < deadline) {
    if (await hasPrivateFile(ctx.serial, "no_backup/app-update-confirmation")) return "asked";
    if ((await readVersionCode(ctx.serial)) === ctx.v2.versionCode) return "installed";
    await sleepMs(2_000);
  }
  return "neither";
}

async function runPromptScenario(ctx: ScenarioContext): Promise<ScenarioResult> {
  const { before, asleep } = await armBackgroundScenario(ctx, false);
  const bgJobs = await triggerWorkManagerJobs(ctx.serial);
  const backgroundCached = await waitUntil(
    () => hasPrivateFile(ctx.serial, `no_backup/ota-stage/${ctx.v2.sha256}.apk`),
    120,
  );
  await sleepMs(3_000);
  const pauseAbsentAfterBg = await isRuntimeUpdatePauseCleared(ctx.serial);
  const afterBg = await readPackageSnapshot(ctx.serial);

  await clearWebViewState(ctx.serial);
  await wakeAndUnlock(ctx.serial);
  await adb(ctx.serial, ["shell", "am", "start", "-W", "-n", `${PACKAGE}/.MainActivity`]);
  const foreground = await foregroundEnding(ctx, 120);
  await sleepMs(4_000);
  const after = await readPackageSnapshot(ctx.serial);
  const traffic = ctx.server.stats();
  const finished = foreground === "asked"
    ? after.versionCode === ctx.v1.versionCode
    : foreground === "installed" && after.versionCode === ctx.v2.versionCode && after.apkSha256 === ctx.v2.sha256;
  const stayedSafe = asleep
    && backgroundCached
    && pauseAbsentAfterBg
    && afterBg.versionCode === ctx.v1.versionCode
    && finished
    && traffic.manifestRequests > 0
    && traffic.apkRequests > 0
    && after.uid === before.uid;
  return {
    scenario: "background-cache-then-foreground-without-installer-ownership",
    ok: stayedSafe,
    detail: stayedSafe
      ? `Background worker cached verified v${ctx.v2.versionCode} without pausing agent or committing; in front, ${foreground === "asked"
        ? `Android asked the owner (STATUS_PENDING_USER_ACTION, confirmation receipt) and v${ctx.v1.versionCode} stayed installed`
        : `Android took Alpha's update of itself without asking and v${ctx.v2.versionCode} is installed in place`}`
      : `Foreground finish failed: asleep=${String(asleep)}, backgroundCached=${String(backgroundCached)}, pauseAbsentAfterBg=${String(pauseAbsentAfterBg)}, foreground=${foreground}, v=${after.versionCode}`,
    observed: { before, afterBg, after, asleep, backgroundCached, pauseAbsentAfterBg, foreground, bgJobs, traffic },
  };
}

async function runNegativeScenario(ctx: ScenarioContext): Promise<ScenarioResult> {
  const badSha = "0".repeat(64);
  ctx.server.resetStats();
  ctx.server.setFeed({ kind: "manifest", payload: { ...ctx.validManifest, sha256: badSha } });
  await prepareScenarioApp(ctx.serial, ctx.v1Path, ctx.manifestUrl, true, true);
  const before = await readPackageSnapshot(ctx.serial);
  await adb(ctx.serial, ["shell", "am", "start", "-W", "-n", `${PACKAGE}/.MainActivity`]);
  const tamperedFetched = await waitUntil(() => Promise.resolve(ctx.server.stats().apkRequests > 0), 90);
  await sleepMs(6_000);
  const tamperedStats = ctx.server.stats();
  const tamperedPromoted = await hasPrivateFile(ctx.serial, `no_backup/ota-stage/${badSha}.apk`);
  const afterTampered = await readPackageSnapshot(ctx.serial);

  ctx.server.resetStats();
  ctx.server.setFeed({ kind: "withdrawn" });
  await clearWebViewState(ctx.serial);
  await adb(ctx.serial, ["shell", "am", "start", "-W", "-n", `${PACKAGE}/.MainActivity`]);
  const withdrawnFetched = await waitUntil(() => Promise.resolve(ctx.server.stats().manifest404Requests > 0), 60);
  await sleepMs(3_000);
  const withdrawnStats = ctx.server.stats();
  const afterWithdrawn = await readPackageSnapshot(ctx.serial);
  const ok = tamperedFetched
    && !tamperedPromoted
    && withdrawnFetched
    && afterTampered.versionCode === before.versionCode
    && afterWithdrawn.versionCode === before.versionCode;
  return {
    scenario: "negative-tampered-sha256-and-404-withdrawn",
    ok,
    detail: ok
      ? `Rejected tampered SHA-256 (fetched & discarded) and 404 withdrawn offers; remained on v${before.versionCode}`
      : `Negative check failed: tamperedFetched=${String(tamperedFetched)}, tamperedPromoted=${String(tamperedPromoted)}, withdrawnFetched=${String(withdrawnFetched)}, versions=${before.versionCode}->${afterTampered.versionCode}->${afterWithdrawn.versionCode}`,
    observed: { before, afterTampered, afterWithdrawn, tamperedPromoted, tamperedStats, withdrawnStats },
  };
}

/** Runs real local HTTPS + Android emulator launcher OTA verification scenarios. */
export async function runEmulatorE2e(options: {
  readonly rootDir: string;
  readonly avd?: string | undefined;
  readonly serial?: string | undefined;
  readonly v1Apk?: string | undefined;
  readonly v2Apk?: string | undefined;
  readonly skipBuild: boolean;
  readonly mode: E2eMode;
}): Promise<EmulatorE2eReport> {
  if (!options.v1Apk || !options.v2Apk) {
    throw new Error("emulator-e2e requires --v1-apk <path> and --v2-apk <path> (signed with the same certificate where v2.versionCode > v1.versionCode)");
  }
  const v1Path = path.resolve(options.v1Apk);
  const v2Path = path.resolve(options.v2Apk);
  const v1 = inspectApk(v1Path);
  const v2 = inspectApk(v2Path);
  if (v2.versionCode <= v1.versionCode) {
    throw new Error(`v2 versionCode (${v2.versionCode}) must exceed v1 versionCode (${v1.versionCode})`);
  }
  if (v2.signerSha256 !== v1.signerSha256) {
    throw new Error("v1 and v2 APKs must share the same signing certificate SHA-256");
  }
  const certDir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-ota-e2e-"));
  const tls = generateLocalTlsCerts(certDir);
  const caCertSha256 = createHash("sha256").update(tls.caCertPem).digest("hex");
  const assetName = `alpha-phone-${v2.versionCode}.apk`;
  const server = await startLocalOtaServer({
    keyPem: tls.keyPem,
    certPem: tls.certPem,
    apkFiles: new Map([[assetName, v2Path]]),
  });
  const manifestUrl = `https://127.0.0.1:${server.port}/alpha-update-stable.json`;
  const validManifest = {
    schema: "alpha-update/v1",
    versionCode: v2.versionCode,
    versionName: v2.versionName,
    variant: "launcher",
    signerSha256: v2.signerSha256,
    apkUrl: `https://127.0.0.1:${server.port}/${assetName}`,
    sha256: v2.sha256,
    sizeBytes: v2.sizeBytes,
  };
  let emulatorSerial = "";
  let spawnedPid: number | null = null;
  let bootedByUs = false;
  let remoteCaPath: string | null = null;
  try {
    const resolved = await resolveOrBootEmulator(options.serial, options.avd);
    emulatorSerial = resolved.serial;
    spawnedPid = resolved.spawnedPid;
    bootedByUs = resolved.bootedByUs;
    remoteCaPath = await installEphemeralUserCa(emulatorSerial, tls.caCertPath);
    await adb(emulatorSerial, ["reverse", `tcp:${server.port}`, `tcp:${server.port}`]);
    const ctx: ScenarioContext = {
      serial: emulatorSerial,
      server,
      manifestUrl,
      validManifest,
      v1Path,
      v1,
      v2,
      userCaInstalled: true,
    };
    const scenarios: ScenarioResult[] = [];
    const want = (name: "silent" | "background" | "prompt" | "negative") => options.mode === "all" || options.mode === name;
    const runTracked = async (label: string, runner: () => Promise<ScenarioResult>) => {
      process.stderr.write(`[ota-e2e] starting ${label} on ${emulatorSerial}...\n`);
      await clearLogcat(emulatorSerial);
      const result = await runner();
      const logcat = result.ok ? undefined : await saveLogcat(emulatorSerial, label);
      process.stderr.write(`[ota-e2e] ${result.scenario}: ${result.ok ? "PASS" : "FAIL"} (${result.detail})${logcat === undefined ? "" : ` logcat: ${logcat}`}\n`);
      scenarios.push(logcat === undefined ? result : { ...result, observed: { ...result.observed, logcat } });
    };
    if (want("silent")) await runTracked("silent", () => runSilentScenario(ctx));
    if (want("background")) await runTracked("background", () => runBackgroundRangeScenario(ctx));
    if (want("prompt")) await runTracked("prompt", () => runPromptScenario(ctx));
    if (want("negative")) await runTracked("negative", () => runNegativeScenario(ctx));
    return {
      ok: scenarios.length > 0 && scenarios.every((item) => item.ok),
      serial: emulatorSerial,
      port: server.port,
      manifestUrl,
      caCertSha256,
      scenarios,
    };
  } finally {
    if (emulatorSerial && remoteCaPath) {
      try {
        await adb(emulatorSerial, ["shell", "rm", "-f", remoteCaPath], 10_000);
      } catch {
        void 0;
      }
    }
    if (emulatorSerial) {
      try {
        await adb(emulatorSerial, ["reverse", "--remove", `tcp:${server.port}`], 10_000);
      } catch {
        void 0;
      }
    }
    if (bootedByUs && emulatorSerial) {
      await shutdownEmulator(emulatorSerial, spawnedPid);
    }
    await server.close();
    fs.rmSync(certDir, { recursive: true, force: true });
  }
}

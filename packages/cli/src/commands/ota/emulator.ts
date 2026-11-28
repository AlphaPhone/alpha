import { execFileSync, spawn } from "node:child_process";
import { createHash } from "node:crypto";
import fs from "node:fs";
import https from "node:https";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";

export type E2eMode = "silent" | "prompt" | "negative" | "all";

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

const PACKAGE = "ai.alphacompute.alphaphone";
const HOME_ROLE = "android.app.role.HOME";
const PAUSE_CELL = new Int32Array(new SharedArrayBuffer(4));

function sleepMs(ms: number): void {
  Atomics.wait(PAUSE_CELL, 0, 0, ms);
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

function androidSdkDir(): string {
  return process.env.ANDROID_HOME ?? process.env.ANDROID_SDK_ROOT ?? path.join(os.homedir(), "Library/Android/sdk");
}

function buildTool(name: string): string {
  const tool = path.join(androidSdkDir(), "build-tools/36.0.0", name);
  return fs.existsSync(tool) ? tool : name;
}

function adbBin(): string {
  const sdkAdb = path.join(androidSdkDir(), "platform-tools/adb");
  return fs.existsSync(sdkAdb) ? sdkAdb : (process.env.ADB ?? "adb");
}

function opensslBin(): string {
  if (process.env.OPENSSL_BIN) return process.env.OPENSSL_BIN;
  for (const candidate of ["/usr/bin/openssl", "/opt/homebrew/bin/openssl", "/usr/local/bin/openssl"]) {
    if (fs.existsSync(candidate)) return candidate;
  }
  return "openssl";
}

function adb(serial: string, args: readonly string[], timeout = 120_000): string {
  return execFileSync(adbBin(), ["-s", serial, ...args], { encoding: "utf8", timeout, stdio: ["ignore", "pipe", "pipe"] });
}

function inspectApk(filePath: string): { readonly versionCode: number; readonly versionName: string; readonly signerSha256: string; readonly sizeBytes: number; readonly sha256: string } {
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

/** Generates an ephemeral CA and localhost TLS certificate for local HTTPS OTA tests. */
export function generateLocalTlsCerts(dir: string): { readonly caCertPath: string; readonly caCertPem: Buffer; readonly keyPem: Buffer; readonly certPem: Buffer } {
  const caKey = path.join(dir, "ca.key");
  const caCert = path.join(dir, "ca.pem");
  const serverKey = path.join(dir, "server.key");
  const serverCsr = path.join(dir, "server.csr");
  const serverCert = path.join(dir, "server.pem");
  const extFile = path.join(dir, "san.ext");
  fs.writeFileSync(extFile, "subjectAltName=IP:127.0.0.1,DNS:localhost\nbasicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n");
  const ssl = opensslBin();
  execFileSync(ssl, ["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", caKey, "-out", caCert, "-subj", "/CN=Alpha Local OTA Test CA", "-days", "2"], { stdio: "ignore" });
  execFileSync(ssl, ["req", "-newkey", "rsa:2048", "-nodes", "-keyout", serverKey, "-out", serverCsr, "-subj", "/CN=127.0.0.1"], { stdio: "ignore" });
  execFileSync(ssl, ["x509", "-req", "-in", serverCsr, "-CA", caCert, "-CAkey", caKey, "-CAcreateserial", "-out", serverCert, "-days", "2", "-extfile", extFile], { stdio: "ignore" });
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

/** Starts a local HTTPS OTA manifest and Range-capable APK server on 127.0.0.1. */
export async function startLocalOtaServer(options: {
  readonly keyPem: Buffer;
  readonly certPem: Buffer;
  readonly apkFiles: ReadonlyMap<string, string>;
}): Promise<{
  readonly port: number;
  readonly setFeed: (feed: ServerFeed) => void;
  readonly close: () => Promise<void>;
}> {
  let feed: ServerFeed = { kind: "withdrawn" };
  const server = https.createServer({ key: options.keyPem, cert: options.certPem }, (req, res) => {
    const reqUrl = URL.parse(req.url ?? "/", "https://127.0.0.1");
    const pathname = reqUrl?.pathname ?? "/";
    if (pathname === "/alpha-update-stable.json") {
      if (feed.kind === "withdrawn") {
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
    const total = fs.statSync(filePath).size;
    const rangeHeader = req.headers.range;
    if (typeof rangeHeader === "string") {
      const match = /^bytes=(\d+)-(\d*)$/.exec(rangeHeader);
      if (match) {
        const start = Number(match[1]);
        const end = match[2] ? Math.min(Number(match[2]), total - 1) : total - 1;
        if (start >= 0 && start <= end && end < total) {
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
    close: () => new Promise<void>((resolve) => {
      server.close(() => resolve());
      server.closeAllConnections();
    }),
  };
}

function listConnectedDevices(): readonly string[] {
  const output = execFileSync(adbBin(), ["devices"], { encoding: "utf8" });
  return output
    .split(/\r?\n/)
    .slice(1)
    .map((line) => line.trim().split(/\s+/))
    .filter((parts) => parts.length >= 2 && parts[1] === "device")
    .map((parts) => parts[0] ?? "")
    .filter((serial) => serial.length > 0);
}

function resolveOrBootEmulator(serial: string | undefined, avd: string | undefined): { readonly serial: string; readonly spawnedPid: number | null } {
  if (serial) return { serial, spawnedPid: null };
  const connected = listConnectedDevices();
  if (connected.length > 0 && connected[0]) return { serial: connected[0], spawnedPid: null };
  if (!avd) {
    throw new Error("No booted Android emulator found; pass --serial <id> or --avd <name>");
  }
  const emulatorBin = path.join(androidSdkDir(), "emulator/emulator");
  const child = spawn(emulatorBin, ["-avd", avd, "-no-window", "-no-audio", "-no-boot-anim", "-gpu", "swiftshader_indirect"], {
    detached: true,
    stdio: "ignore",
  });
  child.unref();
  for (let attempt = 0; attempt < 90; attempt++) {
    sleepMs(2_000);
    const ready = listConnectedDevices().find((id) => {
      try {
        return adb(id, ["shell", "getprop", "sys.boot_completed"], 10_000).trim() === "1";
      } catch {
        return false;
      }
    });
    if (ready) return { serial: ready, spawnedPid: child.pid ?? null };
  }
  throw new Error(`Emulator AVD ${avd} did not finish booting within 180 seconds`);
}

function readPackageSnapshot(serial: string): {
  readonly versionCode: number;
  readonly uid: string;
  readonly firstInstallTime: string;
  readonly initiator: string;
  readonly apkSha256: string;
  readonly homeHolders: readonly string[];
} {
  const dump = adb(serial, ["shell", "dumpsys", "package", PACKAGE]);
  const versionCode = Number(/versionCode=(\d+)/.exec(dump)?.[1] ?? "0");
  const uid = /userId=([^\s]+)/.exec(dump)?.[1] ?? "";
  const firstInstallTime = /firstInstallTime=([^\r\n]+)/.exec(dump)?.[1]?.trim() ?? "";
  const initiator = /installInitiatingPackageName=([^\s,}]+)/.exec(dump)?.[1] ?? "";
  const apkPath = /^package:(\/\S+\.apk)$/m.exec(adb(serial, ["shell", "pm", "path", PACKAGE]))?.[1] ?? "";
  const apkSha256 = apkPath ? (/^([0-9a-f]{64})\b/.exec(adb(serial, ["shell", "sha256sum", apkPath]).trim())?.[1] ?? "") : "";
  const homeHolders = adb(serial, ["shell", "cmd", "role", "get-role-holders", "--user", "0", HOME_ROLE])
    .trim()
    .split(/[;\s]+/)
    .filter(Boolean);
  return { versionCode, uid, firstInstallTime, initiator, apkSha256, homeHolders };
}

function waitForVersion(serial: string, targetVersion: number, maxWaitSeconds: number): boolean {
  for (let elapsed = 0; elapsed < maxWaitSeconds; elapsed += 2) {
    const snap = readPackageSnapshot(serial);
    if (snap.versionCode === targetVersion) return true;
    sleepMs(2_000);
  }
  return false;
}

function xmlEscape(value: string): string {
  return value.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");
}

function uninstallIfPresent(serial: string): void {
  try {
    adb(serial, ["uninstall", PACKAGE]);
  } catch {
    void 0;
  }
}

function writeDebugManifestOverride(serial: string, manifestUrl: string): void {
  const xml = `<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n  <string name="manifestUrl">${xmlEscape(manifestUrl)}</string>\n</map>\n`;
  const b64 = Buffer.from(xml, "utf8").toString("base64");
  adb(serial, [
    "shell",
    "run-as",
    PACKAGE,
    "sh",
    "-c",
    `mkdir -p shared_prefs && printf '%s' '${b64}' | base64 -d > shared_prefs/alpha-debug-update.xml`,
  ]);
}

function installEphemeralUserCa(serial: string, caCertPath: string): string | null {
  try {
    const hash = execFileSync(opensslBin(), ["x509", "-inform", "PEM", "-subject_hash_old", "-in", caCertPath, "-noout"], { encoding: "utf8" }).trim();
    if (!/^[0-9a-f]{8}$/i.test(hash)) return null;
    adb(serial, ["root"], 20_000);
    sleepMs(1_500);
    const remotePath = `/data/misc/user/0/cacerts-added/${hash}.0`;
    adb(serial, ["shell", "mkdir", "-p", "/data/misc/user/0/cacerts-added"]);
    adb(serial, ["push", caCertPath, remotePath]);
    adb(serial, ["shell", "chmod", "644", remotePath]);
    return remotePath;
  } catch {
    return null;
  }
}

function prepareScenarioApp(serial: string, apkPath: string, manifestUrl: string, selfOwned: boolean): void {
  uninstallIfPresent(serial);
  const installArgs = selfOwned ? ["install", "-r", "-i", PACKAGE, apkPath] : ["install", "-r", apkPath];
  adb(serial, installArgs, 300_000);
  if (selfOwned) {
    adb(serial, ["shell", "appops", "set", PACKAGE, "REQUEST_INSTALL_PACKAGES", "allow"]);
    adb(serial, ["shell", "cmd", "role", "add-role-holder", "--user", "0", HOME_ROLE, PACKAGE]);
  }
  writeDebugManifestOverride(serial, manifestUrl);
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
  let remoteCaPath: string | null = null;
  try {
    const resolved = resolveOrBootEmulator(options.serial, options.avd);
    emulatorSerial = resolved.serial;
    remoteCaPath = installEphemeralUserCa(emulatorSerial, tls.caCertPath);
    adb(emulatorSerial, ["reverse", `tcp:${server.port}`, `tcp:${server.port}`]);
    const scenarios: ScenarioResult[] = [];
    const want = (name: "silent" | "prompt" | "negative") => options.mode === "all" || options.mode === name;

    if (want("silent")) {
      server.setFeed({ kind: "manifest", payload: validManifest });
      prepareScenarioApp(emulatorSerial, v1Path, manifestUrl, true);
      const before = readPackageSnapshot(emulatorSerial);
      adb(emulatorSerial, ["shell", "am", "start", "-W", "-n", `${PACKAGE}/.MainActivity`]);
      const upgraded = waitForVersion(emulatorSerial, v2.versionCode, 90);
      const after = readPackageSnapshot(emulatorSerial);
      const passed = upgraded
        && after.uid === before.uid
        && after.firstInstallTime === before.firstInstallTime
        && after.apkSha256 === v2.sha256
        && after.initiator === PACKAGE
        && after.homeHolders.includes(PACKAGE);
      scenarios.push({
        scenario: "silent-auto-update",
        ok: passed,
        detail: passed
          ? `Upgraded in place from v${before.versionCode} to v${after.versionCode} with initiator=${after.initiator} and HOME retained`
          : `Observed v${after.versionCode} (expected v${v2.versionCode}), initiator=${after.initiator}, shaMatch=${String(after.apkSha256 === v2.sha256)}`,
        observed: { before, after, userCaInstalled: remoteCaPath !== null },
      });
    }

    if (want("prompt")) {
      server.setFeed({ kind: "manifest", payload: validManifest });
      prepareScenarioApp(emulatorSerial, v1Path, manifestUrl, false);
      const before = readPackageSnapshot(emulatorSerial);
      adb(emulatorSerial, ["shell", "am", "start", "-W", "-n", `${PACKAGE}/.MainActivity`]);
      sleepMs(10_000);
      const after = readPackageSnapshot(emulatorSerial);
      const stayedSafe = after.versionCode === v1.versionCode && after.uid === before.uid;
      scenarios.push({
        scenario: "prompt-fallback-without-installer-ownership",
        ok: stayedSafe,
        detail: stayedSafe
          ? `Without self installer ownership, v${v1.versionCode} stayed installed pending explicit user confirmation`
          : `Unexpected version transition to v${after.versionCode} without installer ownership`,
        observed: { before, after },
      });
    }

    if (want("negative")) {
      server.setFeed({ kind: "manifest", payload: { ...validManifest, sha256: "0".repeat(64) } });
      prepareScenarioApp(emulatorSerial, v1Path, manifestUrl, true);
      const before = readPackageSnapshot(emulatorSerial);
      adb(emulatorSerial, ["shell", "am", "start", "-W", "-n", `${PACKAGE}/.MainActivity`]);
      sleepMs(8_000);
      const afterTampered = readPackageSnapshot(emulatorSerial);
      server.setFeed({ kind: "withdrawn" });
      adb(emulatorSerial, ["shell", "am", "force-stop", PACKAGE]);
      adb(emulatorSerial, ["shell", "am", "start", "-W", "-n", `${PACKAGE}/.MainActivity`]);
      sleepMs(5_000);
      const afterWithdrawn = readPackageSnapshot(emulatorSerial);
      const ok = afterTampered.versionCode === before.versionCode && afterWithdrawn.versionCode === before.versionCode;
      scenarios.push({
        scenario: "negative-tampered-sha256-and-404-withdrawn",
        ok,
        detail: ok
          ? `Rejected tampered SHA-256 and 404 withdrawn offers; remained on v${before.versionCode}`
          : `Version changed unexpectedly during negative scenarios (${before.versionCode} -> ${afterTampered.versionCode} -> ${afterWithdrawn.versionCode})`,
        observed: { before, afterTampered, afterWithdrawn },
      });
    }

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
        adb(emulatorSerial, ["shell", "rm", "-f", remoteCaPath], 10_000);
      } catch {
        void 0;
      }
    }
    if (emulatorSerial) {
      try {
        adb(emulatorSerial, ["reverse", "--remove", `tcp:${server.port}`], 10_000);
      } catch {
        void 0;
      }
    }
    await server.close();
    fs.rmSync(certDir, { recursive: true, force: true });
  }
}

import { execFileSync } from "node:child_process";
import { X509Certificate } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { gunzipSync } from "node:zlib";
import { elizaCloudRoutes, tableProblems } from "@repo/cloud";
import { afterAll, describe, expect, it } from "vitest";
import capacitorConfig from "../capacitor.config.ts";
import { type BackgroundEnv, backgroundAdmitted, backgroundQuarantined, maxBackgroundFailures } from "../gen/app__update.ts";
import { keepGzipAssets } from "../scripts/apk-tools.ts";

const androidApp = join(import.meta.dirname, "../android/app");
const host = join(androidApp, "src/main/java/ai/alphacompute/alphaphone");
const javaHomeCandidates = [
  process.env.JAVA_HOME,
  "/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home",
  "/opt/homebrew/opt/openjdk@21",
  "/usr/local/opt/openjdk@21",
  "/usr/lib/jvm/temurin-21-jdk-amd64",
  "/usr/lib/jvm/java-21-openjdk-amd64",
  "/usr/lib/jvm/java-21-openjdk",
].filter((candidate): candidate is string => candidate !== undefined && candidate !== "");
const javaHome = javaHomeCandidates.find((candidate) => existsSync(join(candidate, "bin/javac")) && existsSync(join(candidate, "bin/java"))) ?? "/usr/lib/jvm/java-21-openjdk";
const javac = join(javaHome, "bin/javac");
const java = join(javaHome, "bin/java");
const jdk = existsSync(javac) && existsSync(java);

const builds = new Map<string, string>();
afterAll(() => { for (const directory of builds.values()) rmSync(directory, { recursive: true, force: true }); });
function runJava(sources: readonly string[], driver: string, args: readonly string[]): string[] {
  let classes = builds.get(driver);
  if (classes === undefined) {
    classes = mkdtempSync(join(tmpdir(), "alpha-host-jvm-"));
    const main = join(classes, "Driver.java");
    writeFileSync(main, driver);
    execFileSync(javac, ["-d", classes, ...sources.map((name) => join(host, name)), main], { stdio: ["ignore", "pipe", "pipe"] });
    builds.set(driver, classes);
  }
  return execFileSync(java, ["-cp", classes, "ai.alphacompute.alphaphone.Driver", ...args], { encoding: "utf8" }).split("\n").filter((line) => line !== "");
}

const QUERY_DRIVER = `package ai.alphacompute.alphaphone;
public final class Driver {
 public static void main(String[] args) {
  NetworkLocationQuery query = new NetworkLocationQuery();
  System.out.println(query.usable() + " " + query.json());
  for (String[] row : new String[][] {{"A0:B1:C2:D3:E4:F5", "\\"Cafe\\"", "-61", "1200"}, {"a0:b1:c2:d3:e4:f5", "Cafe", "-60", "0"}, {"10:22:33:44:55:66", "Home_nomap", "-50", "0"},
    {"10:22:33:44:55:67", "home_NoMap", "-50", "0"}, {"10:22:33:44:55:68", "", "-50", "0"}, {"12:22:33:44:55:69", "Phone hotspot", "-50", "0"}, {"not-a-mac", "Cafe", "-50", "0"}})
   System.out.println("wifi " + query.addWifi(row[0], row[1], Integer.parseInt(row[2]), Long.parseLong(row[3])) + " " + query.usable());
  System.out.println("wifi " + query.addWifi("a0:b1:c2:d3:e4:f6", "Office", -70, -5) + " " + query.usable());
  System.out.println("cell " + query.addCell("lte", 310, 260, 12345, 123456789L, -95) + " " + query.addCell("nr", 310, 260, 1, 1, -90) + " " + query.addCell("lte", 310, 260, 0, 5, -90));
  System.out.println(query.json());
  NetworkLocationQuery reordered = new NetworkLocationQuery();
  reordered.addWifi("a0:b1:c2:d3:e4:f6", "Office", -40, 0); reordered.addWifi("a0:b1:c2:d3:e4:f5", "Cafe", -80, 0); reordered.addCell("lte", 310, 260, 12345, 123456789L, -80);
  System.out.println(reordered.fingerprint().equals(query.fingerprint()));
  for (String body : args) System.out.println(java.util.Arrays.toString(NetworkLocationQuery.parse(body)));
 }
}
`;

const WORKERS_DRIVER = `package ai.alphacompute.alphaphone;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
public final class Driver {
 public static void main(String[] args) throws Exception {
  AtomicInteger refused = new AtomicInteger();
  ExecutorService live = Executors.newSingleThreadExecutor();
  CountDownLatch ran = new CountDownLatch(1);
  System.out.println("live " + PluginWorkers.submit(live, ran::countDown, refused::incrementAndGet) + " " + ran.await(5, TimeUnit.SECONDS) + " " + refused.get());
  live.shutdown();
  boolean[] after = {false};
  System.out.println("stopped " + PluginWorkers.submit(live, () -> after[0] = true, refused::incrementAndGet) + " " + after[0] + " " + refused.get());
  ExecutorService now = Executors.newSingleThreadExecutor();
  now.shutdownNow();
  System.out.println("stopped now " + PluginWorkers.submit(now, () -> {}, refused::incrementAndGet) + " " + refused.get());
  CountDownLatch release = new CountDownLatch(1);
  ThreadPoolExecutor full = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1));
  boolean first = PluginWorkers.submit(full, () -> { try { release.await(); } catch (InterruptedException stop) {} }, refused::incrementAndGet);
  boolean second = PluginWorkers.submit(full, () -> {}, refused::incrementAndGet);
  boolean third = PluginWorkers.submit(full, () -> {}, refused::incrementAndGet);
  release.countDown();
  full.shutdown();
  System.out.println("full " + first + " " + second + " " + third + " " + refused.get() + " " + full.awaitTermination(5, TimeUnit.SECONDS));
 }
}
`;

const BACKGROUND_ADMISSION_DRIVER = `package ai.alphacompute.alphaphone;
public final class Driver {
 public static void main(String[] args) {
  StringBuilder bits = new StringBuilder(256);
  for (int mask = 0; mask < 256; mask++) {
   var env = new LauncherUpdatePolicy.BackgroundEnv(
    (mask & 1) != 0,
    (mask & 2) != 0,
    (mask & 4) != 0,
    (mask & 8) != 0,
    (mask & 16) != 0,
    (mask & 32) != 0,
    (mask & 64) != 0,
    (mask & 128) != 0);
   bits.append(LauncherUpdatePolicy.backgroundAdmitted(env) ? '1' : '0');
  }
  StringBuilder quarantine = new StringBuilder(6);
  for (int f = 0; f < 6; f++) {
   quarantine.append(LauncherUpdatePolicy.backgroundQuarantined(f) ? '1' : '0');
  }
  System.out.println(bits);
  System.out.println("null " + LauncherUpdatePolicy.backgroundAdmitted(null));
  System.out.println("quarantine " + LauncherUpdatePolicy.MAX_BACKGROUND_FAILURES + " " + quarantine);
 }
}
`;

const STAGING_DRIVER = `package ai.alphacompute.alphaphone;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.Arrays;
import java.util.concurrent.atomic.*;
public final class Driver {
 public static void main(String[] args) throws Exception {
  byte[] payload = new byte[196 * 1024];
  for (int i = 0; i < payload.length; i++) payload[i] = (byte) ((i * 31 + 17) & 0xff);
  String sha256 = AlphaUtil.sha256Hex(payload);
  long size = payload.length;

  AtomicReference<String> mode = new AtomicReference<>("truncate");
  AtomicInteger requests = new AtomicInteger();
  AtomicReference<String> seenRange = new AtomicReference<>("");
  HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
  server.createContext("/alpha.apk", exchange -> {
   requests.incrementAndGet();
   String range = exchange.getRequestHeaders().getFirst("Range");
   seenRange.set(range == null ? "" : range);
   String current = mode.get();
   if ("truncate".equals(current)) {
    exchange.sendResponseHeaders(200, size);
    try (OutputStream out = exchange.getResponseBody()) {
     out.write(payload, 0, 65536);
     out.flush();
    }
    return;
   }
   if ("resume206".equals(current) && range != null && range.startsWith("bytes=")) {
    int start = Integer.parseInt(range.substring("bytes=".length(), range.indexOf('-')));
    int remaining = payload.length - start;
    exchange.getResponseHeaders().add("Content-Range", "bytes " + start + "-" + (payload.length - 1) + "/" + payload.length);
    exchange.sendResponseHeaders(206, remaining);
    try (OutputStream out = exchange.getResponseBody()) {
     out.write(payload, start, remaining);
    }
    return;
   }
   if ("tampered".equals(current)) {
    byte[] bad = Arrays.copyOf(payload, payload.length);
    bad[bad.length - 1] ^= 0x55;
    exchange.sendResponseHeaders(200, bad.length);
    try (OutputStream out = exchange.getResponseBody()) {
     out.write(bad);
    }
    return;
   }
   exchange.sendResponseHeaders(200, size);
   try (OutputStream out = exchange.getResponseBody()) {
    out.write(payload);
   }
  });
  server.start();
  Path stageDir = Files.createTempDirectory("alpha-ota-stage-");
  try {
   String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/alpha.apk";
   LauncherUpdatePolicy.RangeConnectionOpener opener = (target, offset) -> {
    HttpURLConnection conn = (HttpURLConnection) URI.create(target).toURL().openConnection();
    conn.setInstanceFollowRedirects(false);
    conn.setUseCaches(false);
    if (offset > 0) conn.setRequestProperty("Range", "bytes=" + offset + "-");
    return conn;
   };
   long exactMin = 2L * size + LauncherUpdatePolicy.FREE_SPACE_HEADROOM_BYTES;
   long generous = exactMin + (64L << 20);
   System.out.println("headroom " + LauncherUpdatePolicy.hasFreeSpaceHeadroom(exactMin - 1, size) + " " + LauncherUpdatePolicy.hasFreeSpaceHeadroom(exactMin, size));

   boolean rejectedLowSpace = false;
   try {
    LauncherUpdatePolicy.ResumableStaging.stageVerified(stageDir, url, size, sha256, 0, () -> exactMin - 1, opener, null);
   } catch (LauncherUpdatePolicy.InsufficientStorageException expected) {
    rejectedLowSpace = true;
   }
   System.out.println("lowspace " + rejectedLowSpace + " " + requests.get());

   Path stale = stageDir.resolve("0000000000000000000000000000000000000000000000000000000000000000.apk");
   Files.write(stale, new byte[] {1, 2, 3});
   boolean interruptedOnce = false;
   try {
    LauncherUpdatePolicy.ResumableStaging.stageVerified(stageDir, url, size, sha256, 0, () -> generous, opener, null);
   } catch (IOException incomplete) {
    interruptedOnce = true;
   }
   Path partial = LauncherUpdatePolicy.ResumableStaging.partialApk(stageDir, sha256);
   Path finalApk = LauncherUpdatePolicy.ResumableStaging.stagedApk(stageDir, sha256);
   System.out.println("partial " + interruptedOnce + " " + Files.size(partial) + " " + Files.exists(finalApk) + " " + Files.exists(stale));

   mode.set("resume206");
   var resumed = LauncherUpdatePolicy.ResumableStaging.stageVerified(stageDir, url, size, sha256, 0, () -> generous, opener, null);
   System.out.println("resumed " + resumed.reused() + " " + seenRange.get() + " " + Files.exists(finalApk) + " " + Files.exists(partial) + " " + Arrays.equals(payload, Files.readAllBytes(finalApk)));

   int beforeReuse = requests.get();
   var cached = LauncherUpdatePolicy.ResumableStaging.stageVerified(stageDir, url, size, sha256, 0, () -> generous, opener, null);
   System.out.println("reused " + cached.reused() + " " + (requests.get() - beforeReuse));

   byte[] corrupted = Arrays.copyOf(payload, payload.length);
   corrupted[0] ^= 0x01;
   Files.write(finalApk, corrupted);
   mode.set("full200");
   var healed = LauncherUpdatePolicy.ResumableStaging.stageVerified(stageDir, url, size, sha256, 0, () -> generous, opener, null);
   System.out.println("healed " + healed.reused() + " " + Arrays.equals(payload, Files.readAllBytes(finalApk)));

   Files.deleteIfExists(finalApk);
   Files.write(partial, Arrays.copyOf(payload, 32768));
   mode.set("full200");
   var fallback200 = LauncherUpdatePolicy.ResumableStaging.stageVerified(stageDir, url, size, sha256, 0, () -> generous, opener, null);
   System.out.println("fallback200 " + fallback200.reused() + " " + seenRange.get() + " " + Arrays.equals(payload, Files.readAllBytes(finalApk)));

   Files.deleteIfExists(finalApk);
   mode.set("tampered");
   boolean rejectedTampered = false;
   try {
    LauncherUpdatePolicy.ResumableStaging.stageVerified(stageDir, url, size, sha256, 0, () -> generous, opener, null);
   } catch (LauncherUpdatePolicy.UpdateMismatch mismatch) {
    rejectedTampered = true;
   }
   System.out.println("tampered " + rejectedTampered + " " + Files.exists(partial) + " " + Files.exists(finalApk));
  } finally {
   server.stop(0);
   try (var walk = Files.walk(stageDir)) {
    walk.sorted((a, b) -> b.compareTo(a)).forEach(path -> { try { Files.deleteIfExists(path); } catch (IOException ignored) {} });
   }
  }
 }
}
`;

const QUARANTINE_DRIVER = `package ai.alphacompute.alphaphone;
import java.io.IOException;
import java.nio.file.*;
public final class Driver {
 public static void main(String[] args) throws Exception {
  Path dir = Files.createTempDirectory("alpha-ota-quarantine-");
  try {
   Path file = dir.resolve("alpha-update-failures.json");
   String shaA = "a".repeat(64);
   String shaB = "b".repeat(64);
   var q1 = new LauncherUpdatePolicy.FailureQuarantine(file);
   System.out.println("init " + q1.failureCount(122, shaA) + " " + q1.isQuarantined(122, shaA));
   int c1 = q1.recordFailure(122, shaA);
   boolean b1 = q1.isQuarantined(122, shaA);
   int c2 = q1.recordFailure(122, shaA);
   boolean b2 = q1.isQuarantined(122, shaA);
   int c3 = q1.recordFailure(122, shaA);
   boolean b3 = q1.isQuarantined(122, shaA);
   System.out.println("counts " + c1 + ":" + b1 + " " + c2 + ":" + b2 + " " + c3 + ":" + b3);
   var q2 = new LauncherUpdatePolicy.FailureQuarantine(file);
   System.out.println("persisted " + q2.failureCount(122, shaA) + " " + q2.isQuarantined(122, shaA));
   System.out.println("newer " + q2.failureCount(123, shaA) + " " + q2.isQuarantined(123, shaA));
   System.out.println("diffsha " + q2.failureCount(122, shaB) + " " + q2.isQuarantined(122, shaB));
   q2.clear();
   System.out.println("cleared " + q2.failureCount(122, shaA) + " " + q2.isQuarantined(122, shaA));
  } finally {
   try (var walk = Files.walk(dir)) {
    walk.sorted((a, b) -> b.compareTo(a)).forEach(path -> { try { Files.deleteIfExists(path); } catch (IOException ignored) {} });
   }
  }
 }
}
`;

const BARRIER_DRIVER = `package ai.alphacompute.alphaphone;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
public final class Driver {
 private record FakeBridge(String bridgeId) implements LauncherUpdatePolicy.BridgeHandle {}
 public static void main(String[] args) throws Exception {
  var emptyBarrier = new LauncherUpdatePolicy.UpdateBarrier<FakeBridge>();
  var headless = emptyBarrier.begin(null, true);
  boolean completeAtBegin = headless.preparation().ready.isDone();
  boolean readyAtBegin = headless.preparation().ready.getNow(false);
  emptyBarrier.seal(headless.preparation());
  System.out.println("empty " + headless.participants().size() + " " + completeAtBegin + " " + readyAtBegin + " " + headless.preparation().sealed);

  var raceBarrier = new LauncherUpdatePolicy.UpdateBarrier<FakeBridge>();
  var race = raceBarrier.begin(null, true);
  raceBarrier.register(new FakeBridge("late-bridge"));
  boolean raceRejected = false;
  try { raceBarrier.seal(race.preparation()); }
  catch (IOException expected) { raceRejected = true; }
  System.out.println("lateRace " + raceRejected);

  var liveBarrier = new LauncherUpdatePolicy.UpdateBarrier<FakeBridge>();
  var b1 = new FakeBridge("bridge-1");
  var b2 = new FakeBridge("bridge-2");
  liveBarrier.register(b1);
  liveBarrier.register(b2);
  var fg = liveBarrier.begin(b1, false);
  boolean doneBefore = fg.preparation().ready.isDone();
  boolean ack1 = liveBarrier.acknowledge(b1, fg.preparation().id, b1.bridgeId(), true, true);
  boolean doneAfterOne = fg.preparation().ready.isDone();
  boolean ack2 = liveBarrier.acknowledge(b2, fg.preparation().id, b2.bridgeId(), true, false);
  boolean doneAfterTwo = fg.preparation().ready.isDone();
  boolean fgReady = fg.preparation().ready.get(200, TimeUnit.MILLISECONDS);
  liveBarrier.seal(fg.preparation());
  var notified = liveBarrier.settle(fg.preparation().id, "canceled", null);
  var settled = liveBarrier.settledSnapshot();
  System.out.println("multi " + fg.participants().size() + " " + doneBefore + " " + ack1 + " " + doneAfterOne + " " + ack2 + " " + doneAfterTwo + " " + fgReady + " " + notified.size() + " " + settled.resumeBridge());

  var refuseBarrier = new LauncherUpdatePolicy.UpdateBarrier<FakeBridge>();
  var br = new FakeBridge("bridge-r");
  refuseBarrier.register(br);
  var ref = refuseBarrier.begin(br, true);
  refuseBarrier.acknowledge(br, ref.preparation().id, br.bridgeId(), false, null);
  System.out.println("refuse " + ref.preparation().ready.get(200, TimeUnit.MILLISECONDS));

  var retireBarrier = new LauncherUpdatePolicy.UpdateBarrier<FakeBridge>();
  var bt = new FakeBridge("bridge-t");
  retireBarrier.register(bt);
  var ret = retireBarrier.begin(bt, true);
  retireBarrier.retire(bt);
  System.out.println("retire " + ret.preparation().ready.get(200, TimeUnit.MILLISECONDS));
  retireBarrier.register(bt);
  var previousDocument = retireBarrier.begin(null, true).preparation();
  retireBarrier.documentChanged(bt);
  var currentDocument = retireBarrier.begin(null, true).preparation();
  System.out.println("navigation " + previousDocument.ready.get(200, TimeUnit.MILLISECONDS) + " "
   + retireBarrier.acknowledge(bt, previousDocument.id, bt.bridgeId(), true, true) + " "
   + retireBarrier.acknowledge(bt, currentDocument.id, bt.bridgeId(), true, true) + " "
   + currentDocument.ready.get(200, TimeUnit.MILLISECONDS));
  retireBarrier.documentChanged(bt);
  boolean sealAfterNavigation = false;
  try { retireBarrier.seal(currentDocument); sealAfterNavigation = true; }
  catch (IOException expected) {}
  System.out.println("sealAfterNavigation " + sealAfterNavigation);
 }
}
`;

const ENDPOINT_DRIVER = `package ai.alphacompute.alphaphone;
import java.io.IOException;
public final class Driver {
 private static boolean acceptedUri(String url) {
  try { LauncherUpdatePolicy.requireHttpsUpdateUri(url); return true; }
  catch (IOException refused) { return false; }
 }
 public static void main(String[] args) throws Exception {
  String prod = "https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-update-stable.json";
  String dbg = "https://127.0.0.1:8443/alpha-update-stable.json";
  System.out.println("releaseValid " + LauncherUpdatePolicy.resolveManifestUrl(false, prod, dbg).equals(prod));
  System.out.println("releaseInvalid " + LauncherUpdatePolicy.resolveManifestUrl(false, prod, "http://127.0.0.1/bad.json").equals(prod));
  System.out.println("debugNull " + LauncherUpdatePolicy.resolveManifestUrl(true, prod, null).equals(prod));
  System.out.println("debugBlank " + LauncherUpdatePolicy.resolveManifestUrl(true, prod, "   ").equals(prod));
  System.out.println("debugOverride " + LauncherUpdatePolicy.resolveManifestUrl(true, prod, dbg).equals(dbg));
  boolean debugRejectedHttp = false;
  try { LauncherUpdatePolicy.resolveManifestUrl(true, prod, "http://127.0.0.1:8443/bad.json"); }
  catch (IOException refused) { debugRejectedHttp = true; }
  System.out.println("debugRejectHttp " + debugRejectedHttp);
  System.out.println("uris "
   + acceptedUri(prod) + " "
   + acceptedUri("http://github.com/AlphaPhone/alpha/a.apk") + " "
   + acceptedUri("https://user:pass@github.com/AlphaPhone/alpha/a.apk") + " "
   + acceptedUri("file:///data/local/tmp/a.apk") + " "
   + acceptedUri("https:///missing-host") + " "
   + acceptedUri("") + " "
   + acceptedUri(null));
 }
}
`;

const PAUSE_AND_RECEIPT_DRIVER = `package ai.alphacompute.alphaphone;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;
public final class Driver {
 public static void main(String[] args) throws Exception {
  Path dir = Files.createTempDirectory("alpha-ota-pause-");
  try {
   String baseSha = "1".repeat(64);
   String targetSha = "2".repeat(64);
   String signerSha = "3".repeat(64);
   String id1 = UUID.randomUUID().toString();
   var pause = new RuntimeUpdatePause(dir.resolve("pause-store"));
   System.out.println("pauseInit " + (pause.read() == null));
   var rec1 = new RuntimeUpdatePause.Record(id1, 42, 7, 121, baseSha, 122, targetSha, signerSha, false);
   pause.acquire(rec1);
   boolean dupRejected = false;
   try { pause.acquire(rec1); }
   catch (IOException expected) { dupRejected = true; }
   pause.committing(id1);
   var loaded = pause.read();
   boolean liveFenced = pause.reconcile(id1, 121, baseSha, 121, baseSha, RuntimeUpdatePause.Session.ABSENT, true);
   boolean pendingFenced = pause.reconcile(id1, 121, baseSha, 121, baseSha, RuntimeUpdatePause.Session.PENDING, false);
   boolean absentCleared = pause.reconcile(id1, 121, baseSha, 121, baseSha, RuntimeUpdatePause.Session.ABSENT, false);
   System.out.println("pauseCancel " + dupRejected + " " + (loaded != null && loaded.committing) + " " + liveFenced + " " + pendingFenced + " " + absentCleared + " " + (pause.read() == null));

   String id2 = UUID.randomUUID().toString();
   var rec2 = new RuntimeUpdatePause.Record(id2, 43, 7, 121, baseSha, 122, targetSha, signerSha, false);
   pause.acquire(rec2);
   pause.committing(id2);
   boolean successorCleared = pause.reconcile(id2, 122, targetSha, 122, targetSha, RuntimeUpdatePause.Session.PENDING, false);
   System.out.println("pauseSuccessor " + successorCleared + " " + (pause.read() == null));

   Path receiptFile = dir.resolve("app-update-confirmation");
   var store = new LauncherUpdatePolicy.ConfirmationReceiptStore(receiptFile);
   String intentUri = "intent:#Intent;action=android.content.pm.action.CONFIRM_INSTALL;package=com.android.packageinstaller;i.android.content.pm.extra.SESSION_ID=43;end";
   boolean captured = store.capture(rec2, intentUri);
   String unread = store.readUnopenedUri(rec2);
   String wrongOwner = store.readUnopenedUri(rec1);
   boolean opened = store.markOpened(rec2, intentUri);
   String afterOpen = store.readUnopenedUri(rec2);
   boolean repeatRetired = !store.capture(rec2, intentUri);
   store.retire(rec2);
   boolean retiredGone = !Files.exists(receiptFile);
   Files.write(receiptFile, new byte[] {0, 0, 0, 99});
   boolean corruptRejected = false;
   try { store.readUnopenedUri(rec2); }
   catch (IOException expected) { corruptRejected = true; }
   System.out.println("receipt " + captured + " " + intentUri.equals(unread) + " " + (wrongOwner == null) + " " + opened + " " + (afterOpen == null) + " " + repeatRetired + " " + retiredGone + " " + corruptRejected);
  } finally {
   try (var walk = Files.walk(dir)) {
    walk.sorted((a, b) -> b.compareTo(a)).forEach(path -> { try { Files.deleteIfExists(path); } catch (IOException ignored) {} });
   }
  }
 }
}
`;

// spec/app/platform/index.md, "Story: Reach the phone's native capabilities"
describe("Reach the phone's native capabilities", () => {
  // spec/cloud/index.md, "Story: Reach my account's services from the app"
  it("hands ElizaCloud the verified route table with WebView debugging disabled", () => {
    expect(capacitorConfig.plugins?.ElizaCloud?.routes).toEqual(elizaCloudRoutes);
    expect(tableProblems()).toEqual([]);
    expect(capacitorConfig.android?.webContentsDebuggingEnabled).toBe(false);
  });

  // spec/cloud/index.md, "The table lists every route Alpha's screens and eliza's managed mail client send, each with the query keys they send"
  it("packages the scoped Drive list, search and preview requests in the phone's Cloud table", () => {
    const base = "/api/v1/eliza/google/drive/";
    const scope = ["side", "grantId", "expectedAccountId"];
    const page = [...scope, "pageSize", "pageToken"];
    const read = (path: string, keys: string[]) => ({
      method: "GET", path: base + path, query: keys.map((key) => ({ key, accepts: { kind: "any" } })),
    });
    const groups = elizaCloudRoutes.filter((group) => group.prefixes.includes(base.slice(0, -1)));
    expect(groups).toHaveLength(1);
    const [drive] = groups;
    const matches = new RegExp(`^(?:${drive?.id})$`);
    for (const id of ["-file", "_file", "X".repeat(256)]) expect(matches.test(id)).toBe(true);
    for (const id of ["", ".", "..", "foo/bar", "file+id", "X".repeat(257)]) expect(matches.test(id)).toBe(false);
    const shipped = elizaCloudRoutes.flatMap((group) => group.routes).filter((route) => route.path.startsWith(base));
    expect(shipped).toEqual(drive?.routes);
    expect(shipped).toHaveLength(6);
    expect(capacitorConfig.plugins?.AlphaDriveBroker?.changes).toEqual([
      { method: "POST", path: base + "files" },
      { method: "PATCH", path: base + "files/{fileId}" },
    ]);
    expect(shipped).toEqual(expect.arrayContaining([
      read("about", scope),
      read("drives", page),
      read("files", [...page, "parentId", "corpora", "driveId", "orderBy", "trashed", "excludeFolders",
        "starred", "sharedWithMe", "fullTextContains", "mimeType", "ownerEmail", "modifiedAfter", "modifiedBefore"]),
      read("files/{fileId}", scope),
      read("files/{fileId}/content", [...scope, "previewKind"]),
      read("files/{fileId}/export", [...scope, "mimeType", "sourceMimeType"]),
    ]));
  });

  it.skipIf(!jdk)("asks the network location service only for fixed, opted-in networks, falls back to the address-only answer, and reads only a usable position", () => {
    const answers = ["{\"location\": {\"lat\": 37.7764, \"lng\": -122.4258}, \"accuracy\": 42.5}", "{\"accuracy\":25000,\"fallback\":\"ipf\",\"location\":{\"lat\":37.77,\"lng\":-122.42}}",
      "{\"error\":{\"code\":404,\"message\":\"Not found\"}}", "{\"location\":{\"lat\":91,\"lng\":0},\"accuracy\":5}", "{\"location\":{\"lat\":1,\"lng\":2},\"accuracy\":0}"];
    const [empty, ...rest] = runJava(["NetworkLocationQuery.java"], QUERY_DRIVER, answers);
    expect(empty).toBe("false {\"considerIp\":true,\"fallbacks\":{\"ipf\":true,\"lacf\":true}}");
    expect(rest.slice(0, 9)).toEqual(["wifi true false", "wifi false false", "wifi false false", "wifi false false", "wifi false false", "wifi false false", "wifi false false", "wifi true true", "cell true false false"]);
    const json = rest[9] ?? "";
    expect(json).toContain("{\"macAddress\":\"a0:b1:c2:d3:e4:f5\",\"signalStrength\":-61,\"age\":1200}");
    expect(json).toContain("{\"macAddress\":\"a0:b1:c2:d3:e4:f6\",\"signalStrength\":-70,\"age\":0}");
    expect(json).toContain("{\"radioType\":\"lte\",\"mobileCountryCode\":310,\"mobileNetworkCode\":260,\"locationAreaCode\":12345,\"cellId\":123456789,\"signalStrength\":-95}");
    expect(json).not.toMatch(/Cafe|Office|ssid/);
    expect(rest.slice(10)).toEqual(["true", "[37.7764, -122.4258, 42.5]", "[37.77, -122.42, 25000.0]", "null", "null", "null"]);
  });

  it.skipIf(!jdk)("answers a plugin call its stopped or full worker refuses instead of throwing on the bridge thread", () => {
    expect(runJava(["PluginWorkers.java"], WORKERS_DRIVER, [])).toEqual(["live true true 0", "stopped false false 1", "stopped now false 2", "full true true false 3 true"]);
  });

  // spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"
  it.skipIf(!jdk)("routes AlphaAgentNoticesPlugin notification pages through the renderer gate that admits apps/agent/host/routes.jsonl /api/notifications", () => {
    const noticesPlugin = readFileSync(join(host, "AlphaAgentNoticesPlugin.java"), "utf8");
    expect(noticesPlugin).toContain("channel.request(ChannelPolicy.CallerKind.RENDERER, \"GET\", path, null)");
    expect(noticesPlugin).not.toContain("AgentService.request(\"GET\", path, null)");

    const elizaAgentJava = join(import.meta.dirname, "../../../.eliza/packages/os/android/agent-service/src/main/java/ai/eliza/os/agent");
    if (!existsSync(join(elizaAgentJava, "ChannelPolicy.java"))) return;

    const routes = readFileSync(join(import.meta.dirname, "../../agent/host/routes.jsonl"), "utf8")
      .split("\n")
      .filter((line) => line.trim() !== "");
    const rendererTable = `[${routes.join(",")}]`;
    const nativeTable = JSON.stringify([{ method: "GET", path: "/api/alpha-runtime/scope" }]);
    const classes = mkdtempSync(join(tmpdir(), "alpha-notice-route-jvm-"));
    try {
      const driver = join(classes, "NoticeRouteDriver.java");
      writeFileSync(driver, `package ai.eliza.os.agent;
import java.nio.file.*;
import java.util.*;
public final class NoticeRouteDriver {
 public static void main(String[] args) throws Exception {
  ChannelPolicy policy = new ChannelPolicy();
  boolean loadedR = policy.loadRouteTable(ChannelPolicy.CallerKind.RENDERER, Files.readString(Path.of(args[0])));
  boolean loadedN = policy.loadRouteTable(ChannelPolicy.CallerKind.NATIVE, Files.readString(Path.of(args[1])));
  policy.open(1, "tok");
  String p1 = "/api/notifications?nativeTransport=true&afterSequence=0&limit=128";
  String p2 = "/api/notifications?nativeTransport=true&afterSequence=5&nativeEpoch=00000000-0000-4000-8000-000000000001&throughSequence=10&limit=128";
  System.out.println("loaded " + loadedR + " " + loadedN);
  System.out.println("r1 " + policy.ask(ChannelPolicy.CallerKind.RENDERER, "native", "c1", "GET", p1, false, null, List.of()).out().get(0).getClass().getSimpleName());
  System.out.println("r2 " + policy.ask(ChannelPolicy.CallerKind.RENDERER, "native", "c2", "GET", p2, false, null, List.of()).out().get(0).getClass().getSimpleName());
  var n1 = (ChannelPolicy.Refused) policy.ask(ChannelPolicy.CallerKind.NATIVE, "native", "c3", "GET", p1, false, null, List.of()).out().get(0);
  System.out.println("n1 " + n1.code());
 }
}
`);
      const rFile = join(classes, "renderer.json");
      const nFile = join(classes, "native.json");
      writeFileSync(rFile, rendererTable);
      writeFileSync(nFile, nativeTable);
      execFileSync(javac, ["-d", classes, join(elizaAgentJava, "RouteGate.java"), join(elizaAgentJava, "ChannelPolicy.java"), driver], { stdio: ["ignore", "pipe", "pipe"] });
      const lines = execFileSync(java, ["-cp", classes, "ai.eliza.os.agent.NoticeRouteDriver", rFile, nFile], { encoding: "utf8" })
        .split("\n")
        .filter((line) => line !== "");
      expect(lines).toEqual(["loaded true true", "r1 Accepted", "r2 Accepted", "n1 ROUTE_REFUSED"]);
    } finally {
      rmSync(classes, { recursive: true, force: true });
    }
  });
});

// spec/app/update/index.md, "Story: Install an update"; spec/app/update/index.md, "Story: Read the update channel"; spec/app/update/index.md, "Story: Start again where Alpha left off"
describe("Native launcher OTA policy, staging, quarantine, barrier and durable pause", () => {
  const otaSources = ["AlphaUtil.java", "runtime/RuntimeUpdatePause.java", "LauncherUpdatePolicy.java"] as const;

  it.skipIf(!jdk)("matches gen/app__update.ts backgroundAdmitted across all 256 BackgroundEnv flag combinations, backgroundQuarantined across 0..5, and rejects null", () => {
    const [javaBits, nullLine, quarantineLine] = runJava(otaSources, BACKGROUND_ADMISSION_DRIVER, []);
    const specBits = Array.from({ length: 256 }, (_, mask) => {
      const env: BackgroundEnv = {
        sdk31Plus: (mask & 1) !== 0,
        booted30s: (mask & 2) !== 0,
        unlocked: (mask & 4) !== 0,
        screenOff: (mask & 8) !== 0,
        audioQuiet: (mask & 16) !== 0,
        inCall: (mask & 32) !== 0,
        capturing: (mask & 64) !== 0,
        silentEligible: (mask & 128) !== 0,
      };
      return backgroundAdmitted(env) ? "1" : "0";
    }).join("");
    const specQuarantine = Array.from({ length: 6 }, (_, failures) => (backgroundQuarantined(failures) ? "1" : "0")).join("");
    expect(javaBits).toBe(specBits);
    expect((specBits.match(/1/g) ?? []).length).toBe(1);
    expect(nullLine).toBe("null false");
    expect(quarantineLine).toBe(`quarantine ${maxBackgroundFailures} ${specQuarantine}`);
  });

  it.skipIf(!jdk)("stages updates resumably with HTTP 206 Range, verifies SHA-256, reuses cached APKs, handles HTTP 200 fallback, rejects tampered bytes and checks free-space headroom", () => {
    expect(runJava(otaSources, STAGING_DRIVER, [])).toEqual([
      "headroom false true",
      "lowspace true 0",
      "partial true 65536 false false",
      "resumed false bytes=65536- true false true",
      "reused true 0",
      "healed false true",
      "fallback200 false bytes=32768- true",
      "tampered true false false",
    ]);
  });

  it.skipIf(!jdk)("quarantines a candidate after three background failures, admits newer versions or digests, and clears on manual retry", () => {
    expect(runJava(otaSources, QUARANTINE_DRIVER, [])).toEqual([
      "init 0 false",
      "counts 1:false 2:false 3:true",
      "persisted 3 true",
      "newer 0 false",
      "diffsha 0 false",
      "cleared 0 false",
    ]);
  });

  it.skipIf(!jdk)("completes the preparation barrier immediately with zero WebViews while waiting on live WebViews and rejecting late registrations", () => {
    expect(runJava(otaSources, BARRIER_DRIVER, [])).toEqual([
      "empty 0 true true true",
      "lateRace true",
      "multi 2 false true false true true true 2 bridge-1",
      "refuse false",
      "retire false",
      "navigation false false true true",
      "sealAfterNavigation false",
    ]);
  });

  it.skipIf(!jdk)("enforces HTTPS-only update URIs and restricts manifest overrides strictly to debug builds", () => {
    expect(runJava(otaSources, ENDPOINT_DRIVER, [])).toEqual([
      "releaseValid true",
      "releaseInvalid true",
      "debugNull true",
      "debugBlank true",
      "debugOverride true",
      "debugRejectHttp true",
      "uris true false false false false false false",
    ]);
  });

  it.skipIf(!jdk)("persists RuntimeUpdatePause and UpdateConfirmationReceipt atomically across reconcile and single-use confirmation handoffs", () => {
    expect(runJava(otaSources, PAUSE_AND_RECEIPT_DRIVER, [])).toEqual([
      "pauseInit true",
      "pauseCancel true true false false true true",
      "pauseSuccessor true true",
      "receipt true true true true true true true true",
    ]);
  });

  it("wires boot/replace scheduling, system update queries, debug-only user CAs, and release endpoint lock in Android sources", () => {
    const manifest = readFileSync(join(androidApp, "manifests/main/AndroidManifest.xml"), "utf8");
    expect(manifest).toContain("android:name=\".LauncherUpdateBootReceiver\" android:exported=\"false\"");
    expect(manifest).toContain("android.intent.action.BOOT_COMPLETED");
    expect(manifest).toContain("android.intent.action.MY_PACKAGE_REPLACED");
    expect(manifest).toContain("android.settings.SYSTEM_UPDATE_SETTINGS");

    const mainNet = readFileSync(join(androidApp, "src/main/res/xml/network_security_config.xml"), "utf8");
    expect(mainNet).toContain("<certificates src=\"system\" />");
    expect(mainNet).not.toContain("src=\"user\"");

    const debugNet = readFileSync(join(androidApp, "src/debug/res/xml/network_security_config.xml"), "utf8");
    expect(debugNet).toContain("cleartextTrafficPermitted=\"false\"");
    expect(debugNet).toContain("<certificates src=\"system\" />");
    expect(debugNet).toContain("<certificates src=\"user\" />");

    const signalRoot = new X509Certificate(readFileSync(join(androidApp, "src/main/res/raw/signal_messenger.cer")));
    expect(signalRoot.ca && signalRoot.verify(signalRoot.publicKey)).toBe(true);
    expect(signalRoot.fingerprint256).toBe("DD:B0:F9:2B:B9:5C:8D:6F:D2:02:EA:6E:8C:C5:CC:D1:82:B5:44:F8:CD:69:6F:47:D5:80:65:9D:DC:9D:F6:5A");
    for (const policy of [mainNet, debugNet]) {
      const scoped = [...policy.matchAll(/<domain-config\b[^>]*>[\s\S]*?<\/domain-config>/g)]
        .map(([group]) => group).filter(group => group.includes("@raw/signal_messenger"));
      expect(scoped).toHaveLength(1);
      const config = scoped[0] ?? "";
      expect(config).toContain('cleartextTrafficPermitted="false"');
      expect(config).not.toContain('includeSubdomains="true"');
      expect([...config.matchAll(/<domain\b[^>]*>([^<]+)<\/domain>/g)].map(match => match[1]).sort())
        .toEqual(["cdn.signal.org", "cdn2.signal.org", "cdn3.signal.org", "storage.signal.org"]);
      expect(policy.replace(config, "")).not.toContain("@raw/signal_messenger");
    }

    const endpoint = readFileSync(join(host, "LauncherUpdateEndpoint.java"), "utf8");
    expect(endpoint).toContain("if (!BuildConfig.DEBUG) return BuildConfig.ALPHA_UPDATE_MANIFEST_URL;");
  });
});

// spec/app/files/scan.md, "Story: Read and correct the text on a page"
describe("Read and correct the text on a page", () => {
  it("wraps the packaged .gz text recognition data once more so the Android asset merge keeps its bytes and name", () => {
    const dir = mkdtempSync(join(tmpdir(), "alpha-keep-gzip-"));
    try {
      const ocrDir = join(dir, "ocr");
      mkdirSync(ocrDir, { recursive: true });
      writeFileSync(join(ocrDir, "eng.traineddata.gz"), "raw-gzip-bytes");
      writeFileSync(join(ocrDir, "plain.txt"), "unchanged");

      keepGzipAssets(dir);
      keepGzipAssets(dir);

      expect(readdirSync(ocrDir).sort()).toEqual(["eng.traineddata.gz.gz", "plain.txt"]);
      expect(gunzipSync(readFileSync(join(ocrDir, "eng.traineddata.gz.gz"))).toString("utf8")).toBe("raw-gzip-bytes");
      expect(readFileSync(join(ocrDir, "plain.txt"), "utf8")).toBe("unchanged");
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
});

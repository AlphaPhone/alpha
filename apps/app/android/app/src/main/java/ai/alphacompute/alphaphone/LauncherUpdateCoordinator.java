package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.LauncherUpdatePolicy.BackgroundEnv;
import ai.alphacompute.alphaphone.LauncherUpdatePolicy.BridgeHandle;
import ai.alphacompute.alphaphone.LauncherUpdatePolicy.FailureQuarantine;
import ai.alphacompute.alphaphone.LauncherUpdatePolicy.InsufficientStorageException;
import ai.alphacompute.alphaphone.LauncherUpdatePolicy.ResumableStaging;
import ai.alphacompute.alphaphone.LauncherUpdatePolicy.UpdateBarrier;
import ai.alphacompute.alphaphone.LauncherUpdatePolicy.UpdateMismatch;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.IntentSender;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.SigningInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import android.telecom.TelecomManager;
import androidx.core.content.ContextCompat;
import androidx.core.content.IntentCompat;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Process-wide launcher OTA coordinator shared by foreground Capacitor bridges and headless
 * WorkManager background updates. Owns no Activity reference.
 */
final class LauncherUpdateCoordinator {
 static final String UPDATE_STATUS = "ai.alphacompute.alphaphone.UPDATE_STATUS";
 static final String HEADLESS_BRIDGE_ID = "headless";
 private static final String STAGE_DIR_NAME = "ota-stage";
 private static final String QUARANTINE_FILE_NAME = "alpha-update-failures.json";
 private static final int UPDATE_MANIFEST_RECHECK_MILLIS = 10_000;

 enum BackgroundOutcome {
  UP_TO_DATE,
  COMMITTED,
  CACHED_NEEDS_FOREGROUND,
  SKIPPED_QUARANTINED,
  DEFERRED_RETRYABLE
 }

 /** Thin bridge callback interface implemented by AlphaDevicePlugin so the coordinator owns no Activity. */
 interface BridgeClient extends BridgeHandle {
  void notifyListeners(String event, JSObject data);
  Activity activity();
  boolean isDestroyed();
  boolean inFront();
  boolean automaticUpdateReady();
  void openInstallSourceSettings(PluginCall call, JSObject result);
  default boolean canLaunchConfirmation() {
   Activity activity = activity();
   return activity != null && !activity.isFinishing() && !activity.isDestroyed();
  }
  default boolean launchConfirmation(Intent confirm) {
   Activity activity = activity();
   if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
   activity.startActivity(confirm);
   return true;
  }
  default void runConfirmationOnMain(Runnable task) {
   Activity activity = activity();
   if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
   activity.runOnUiThread(task);
  }
 }

 private static final class UpdateOfferUnavailable extends IOException {
  final String status, manifest;
  UpdateOfferUnavailable(String status, String manifest) { this.status = status; this.manifest = manifest; }
 }

 private static final class UpdateInstallPermissionRequired extends IOException {}
 private static final class ArchiveValidationException extends IOException {
  ArchiveValidationException(String message) { super(message); }
 }

 private static final class BackgroundDeferred extends IOException {
  final BackgroundOutcome outcome;
  BackgroundDeferred(BackgroundOutcome outcome) { this.outcome = outcome; }
 }

 private record ParsedOffer(String apkUrl, String sha256, long sizeBytes, long versionCode) {}

 private static final UpdateBarrier<BridgeClient> BARRIER = new UpdateBarrier<>();
 private static final ExecutorService OFFER_READER = new ThreadPoolExecutor(
  0, 1, 15, TimeUnit.SECONDS, new SynchronousQueue<>(), work -> {
   Thread thread = new Thread(work, "AlphaUpdateOffer");
   thread.setDaemon(true);
   return thread;
  });

 private static volatile LauncherUpdateCoordinator instance;

 static LauncherUpdateCoordinator get(Context context) {
  LauncherUpdateCoordinator existing = instance;
  if (existing != null) return existing;
  synchronized (LauncherUpdateCoordinator.class) {
   if (instance == null) instance = new LauncherUpdateCoordinator(context.getApplicationContext());
   return instance;
  }
 }

 static void resetForTest() {
  synchronized (LauncherUpdateCoordinator.class) {
   if (instance != null) {
    try { instance.context.unregisterReceiver(instance.statusReceiver); }
    catch (RuntimeException ignored) {}
    instance.checkWorker.shutdownNow();
    instance.installWorker.shutdownNow();
    instance = null;
   }
   UpdatePause.journal = null;
   UpdatePause.context = null;
   UpdatePause.liveOwner = null;
   UpdatePause.heldCode = -1;
   UpdatePause.heldDigest = null;
  }
 }

 /** Configures durable RuntimeUpdatePause start admission before providers or services start. */
 static void configureOnBoot(Context base) {
  UpdatePause.configure(base);
 }

 /** Records a hard install failure against the candidate's quarantine counter. */
 static void recordHardInstallFailure(Context context, long versionCode, String sha256) {
  try {
   get(context).quarantine().recordFailure(versionCode, sha256);
  } catch (Exception ignored) {}
 }

 /** The image's INSTALL_SELF_UPDATES grant, or the owner's install-unknown-apps consent. */
 static boolean selfUpdateAdmitted(Context context) {
  return context.checkSelfPermission("android.permission.INSTALL_SELF_UPDATES") == PackageManager.PERMISSION_GRANTED
   || context.getPackageManager().canRequestPackageInstalls();
 }

 /** Self-update capability summary reported to the renderer snapshot. */
 static String automaticUpdateStatus(Context context) {
  if (Build.VERSION.SDK_INT < 31) return "unsupported";
  if (!selfUpdateAdmitted(context)) return "permission-required";
  return SystemClock.uptimeMillis() <= 30_000L ? "starting" : "supported";
 }

 /** Reads the 8-signal background admission environment, failing closed on any unavailable service. */
 private static BackgroundEnv readBackgroundEnv(Context context, int targetSdk) {
  boolean sdk31Plus = Build.VERSION.SDK_INT >= 31;
  boolean booted30s = SystemClock.uptimeMillis() > 30_000L;
  boolean unlocked = isUserUnlocked(context);
  PowerManager power = context.getSystemService(PowerManager.class);
  boolean screenOff = power != null && !power.isInteractive();
  AudioManager audio = context.getSystemService(AudioManager.class);
  boolean audioQuiet = audio != null && audio.getMode() == AudioManager.MODE_NORMAL && !audio.isMusicActive();
  boolean inCall = isCallActive(context);
  boolean capturing = AlphaNoteRecordingService.isActive() || AlphaNavigationService.activeSession() != null;
  boolean silentEligible = LauncherSelfUpdateAuthority.mayRequest(context, targetSdk);
  return new BackgroundEnv(sdk31Plus, booted30s, unlocked, screenOff, audioQuiet, inCall, capturing, silentEligible);
 }

 private static boolean isUserUnlocked(Context context) {
  try {
   UserManager users = context.getSystemService(UserManager.class);
   return users != null && users.isUserUnlocked();
  } catch (RuntimeException unavailable) {
   return false;
  }
 }

 private static boolean isCallActive(Context context) {
  if (!AlphaImageCapability.verified(context)) return false;
  try {
   TelecomManager calls = context.getSystemService(TelecomManager.class);
   if (calls == null || !AlphaCallState.canRead(context, calls)) return true;
   @android.annotation.SuppressLint("MissingPermission") boolean active = calls.isInCall();
   return active || !AlphaCallState.stillCanRead(context, calls);
  } catch (RuntimeException unknown) {
   return true;
  }
 }

 /** SHA-256 of the original certificate of Alpha's one signer. */
 static String appSigner(Context context) throws Exception {
  return signingRoot(context.getPackageManager()
   .getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES).signingInfo);
 }

 private static String signingRoot(SigningInfo signing) throws Exception {
  if (signing == null || signing.hasMultipleSigners()) return null;
  android.content.pm.Signature[] history = signing.getSigningCertificateHistory();
  return history == null || history.length == 0 || history[0] == null
   ? null : AlphaUtil.sha256Hex(history[0].toByteArray());
 }

 /** Native-only durable ownership. Android's session is still the commit fence; this record fences runtime starts. */
 static final class UpdatePause {
  static volatile RuntimeUpdatePause journal;
  static volatile Context context;
  static volatile String executingApk;
  static volatile String liveOwner;
  static volatile long heldCode = -1;
  static volatile String heldDigest;

  static void configure(Context base) {
   Context application = base.getApplicationContext();
   context = application != null ? application : base;
   executingApk = base.getApplicationInfo().sourceDir;
   RuntimeUpdatePause.configureStartAdmission(() -> {
    try { return BARRIER.currentActivation() == null && store().read() == null; }
    catch (Exception unavailable) { return false; }
   });
   try { reconcile(); }
   catch (Exception unavailable) {}
  }

  static RuntimeUpdatePause store() throws Exception {
   if (journal == null) {
    synchronized (UpdatePause.class) {
     if (journal == null) {
      journal = new RuntimeUpdatePause(new File(context.getNoBackupFilesDir(), "app-update-pause").toPath());
     }
    }
   }
   return journal;
  }

  static String digest(String path) throws Exception {
   MessageDigest digest = AlphaUtil.sha256();
   try (InputStream in = new FileInputStream(path)) {
    byte[] bytes = new byte[65536];
    for (int n; (n = in.read(bytes)) != -1; ) digest.update(bytes, 0, n);
   }
   return AlphaUtil.hex(digest.digest());
  }

  static void acquire(String id, int session, long version, String sha, int boot) throws Exception {
   store().acquire(new RuntimeUpdatePause.Record(
    id, session, boot, BuildConfig.VERSION_CODE, digest(executingApk), version, sha, appSigner(context), false));
   liveOwner = id;
  }

  static void stop(long version, String sha) throws Exception {
   heldCode = version;
   heldDigest = sha;
   try {
    ai.eliza.os.agent.UpdateHold.holdForUpdate(context, version, sha);
    if (!ai.eliza.os.agent.UpdateHold.awaitHeld(context, version, sha, 20_000)) {
     throw new IOException("Update shutdown unconfirmed");
    }
   } catch (Exception failed) {
    try {
     ai.eliza.os.agent.UpdateHold.releaseUpdate(
      context, BuildConfig.VERSION_CODE, digest(executingApk), true);
    } catch (Exception ignored) {}
    heldCode = -1;
    heldDigest = null;
    throw failed;
   }
  }

  static void committing(String id) throws Exception { store().committing(id); }

  static boolean binds(RuntimeUpdatePause.Record record, PackageInstaller.SessionInfo session) {
   String expected = "alpha-update://" + context.getPackageName() + "/" + record.targetCode
    + "/" + record.targetDigest + "/" + record.signer + "/" + record.boot + "/intent";
   return session != null && (expected.equals(String.valueOf(session.getReferrerUri()))
    || (expected + "/automatic").equals(String.valueOf(session.getReferrerUri())));
  }

  /** Returns only a proven settled owner. It never starts the runtime or retains a provider credential. */
  static synchronized RuntimeUpdatePause.Record reconcile() throws Exception {
   var record = store().read();
   if (record == null || record.id.equals(liveOwner)) return null;
   PackageInstaller installer = context.getPackageManager().getPackageInstaller();
   PackageInstaller.SessionInfo session = installer.getSessionInfo(record.session);
   var observation = RuntimeUpdatePause.Session.PENDING;
   if (session == null) observation = RuntimeUpdatePause.Session.ABSENT;
   else {
    int boot = Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT);
    boolean uncommitted = binds(record, session) && !session.isSealed()
     && (!record.committing || record.boot != boot
      || "REL".equals(Build.VERSION.CODENAME)
       && (Build.VERSION.SDK_INT <= 30 || Build.VERSION.SDK_INT >= 33 && Build.VERSION.SDK_INT <= 37)
       && session.getProgress() == 0f);
    if (uncommitted) observation = RuntimeUpdatePause.Session.PROVEN_UNCOMMITTED;
   }
   if (observation == RuntimeUpdatePause.Session.PENDING && BuildConfig.VERSION_CODE != record.targetCode) return null;
   if (heldCode >= 0 && !ai.eliza.os.agent.UpdateHold.awaitHeld(context, heldCode, heldDigest, 0)) return null;
   var installed = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
   if (!record.signer.equals(appSigner(context))) return null;
   if (!store().reconcile(record.id, installed.getLongVersionCode(), digest(context.getApplicationInfo().sourceDir),
     BuildConfig.VERSION_CODE, digest(executingApk), observation, false)) return null;
   ai.eliza.os.agent.UpdateHold.releaseUpdate(context, installed.getLongVersionCode(),
    digest(context.getApplicationInfo().sourceDir), true);
   heldCode = -1;
   heldDigest = null;
   return record;
  }
 }

 private final Context context;
 private final FailureQuarantine failureQuarantine;
 private final Handler mainHandler = new Handler(Looper.getMainLooper());
 private final BridgeClient headlessBridge;
 private final ExecutorService checkWorker = Executors.newSingleThreadExecutor();
 private final ExecutorService installWorker = Executors.newSingleThreadExecutor();
 private final AtomicBoolean updating = new AtomicBoolean();
 private final AtomicInteger updatesCommitted = new AtomicInteger();

 private final Object uiLock = new Object();
 private int updateSession;
 private Intent updateConfirm;
 private boolean updateReceiptRequired;
 private boolean updateDue;
 private boolean updateOpen;
 private boolean updateAutomatic;
 private long updateAsked;
 private BridgeClient updateOwner;

 private volatile BridgeClient activeForegroundOwner;
 private volatile Thread activeForegroundThread;
 private volatile HttpsURLConnection activeForegroundConnection;
 private volatile Thread activeBackgroundThread;
 private volatile HttpsURLConnection activeBackgroundConnection;

 private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
  @Override public void onReceive(Context ctx, Intent intent) {
   onStatusBroadcast(intent);
  }
 };

 private LauncherUpdateCoordinator(Context applicationContext) {
  this.context = applicationContext;
  this.headlessBridge = createHeadlessBridge(applicationContext);
  this.failureQuarantine = new FailureQuarantine(
   new File(applicationContext.getNoBackupFilesDir(), QUARANTINE_FILE_NAME).toPath());
  if (UpdatePause.context == null) UpdatePause.configure(applicationContext);
  ContextCompat.registerReceiver(applicationContext, statusReceiver,
   new IntentFilter(UPDATE_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED);
 }

 BridgeClient headlessBridge() {
  return headlessBridge;
 }

 private BridgeClient createHeadlessBridge(Context applicationContext) {
  return new BridgeClient() {
   @Override public String bridgeId() { return HEADLESS_BRIDGE_ID; }
   @Override public void notifyListeners(String event, JSObject data) {}
   @Override public Activity activity() { return null; }
   @Override public boolean isDestroyed() { return false; }
   @Override public boolean inFront() { return isUserUnlocked(applicationContext); }
   @Override public boolean automaticUpdateReady() {
    if (!isUserUnlocked(applicationContext)) return false;
    try {
     AudioManager audio = applicationContext.getSystemService(AudioManager.class);
     if (audio == null || audio.getMode() != AudioManager.MODE_NORMAL || audio.isMusicActive()) return false;
     if (AlphaNoteRecordingService.isActive() || AlphaNavigationService.activeSession() != null) return false;
     return !isCallActive(applicationContext);
    } catch (RuntimeException unavailable) {
     return false;
    }
   }
   @Override public void openInstallSourceSettings(PluginCall call, JSObject result) {
    try {
     AlphaDevicePlugin.openUpdatePermissionSettingsHeadless(applicationContext);
     call.resolve(result);
    } catch (RuntimeException unavailable) {
     call.reject("Update unavailable");
    }
   }
   @Override public boolean canLaunchConfirmation() {
    return isUserUnlocked(applicationContext);
   }
   @Override public boolean launchConfirmation(Intent confirm) {
    if (!isUserUnlocked(applicationContext) || confirm == null) return false;
    Intent launch = new Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    applicationContext.startActivity(launch);
    return true;
   }
   @Override public void runConfirmationOnMain(Runnable task) {
    if (task != null) mainHandler.post(task);
   }
  };
 }

 private Path stageDir() {
  return new File(context.getNoBackupFilesDir(), STAGE_DIR_NAME).toPath();
 }

 private FailureQuarantine quarantine() {
  return failureQuarantine;
 }

 private static JSObject preparationPayload(UpdateBarrier.Preparation<BridgeClient> pending, String bridgeId) {
  return new JSObject()
   .put("activationId", pending.id)
   .put("bridgeId", bridgeId)
   .put("automatic", pending.automatic)
   .put("phase", pending.sealed ? "paused" : "preparing");
 }

 void registerBridge(BridgeClient bridge) {
  UpdateBarrier.Preparation<BridgeClient> pending = BARRIER.register(bridge);
  if (pending != null) bridge.notifyListeners("alphaUpdateReady", preparationPayload(pending, bridge.bridgeId()));
  PluginWorkers.submit(installWorker, () -> {
   reconcileUpdate();
   if (updating.compareAndSet(false, true)) {
    try {
     File legacy = new File(context.getCacheDir(), "alpha-update.apk");
     if (Files.exists(legacy.toPath(), LinkOption.NOFOLLOW_LINKS)) legacy.delete();
    } finally {
     updating.set(false);
    }
   }
  }, () -> {});
 }

 void documentChanged(BridgeClient bridge) {
  BARRIER.documentChanged(bridge);
 }

 void retireBridge(BridgeClient bridge) {
  BARRIER.retire(bridge);
  if (activeForegroundOwner == bridge) {
   Thread worker = activeForegroundThread;
   if (worker != null) worker.interrupt();
   disconnectAsync(activeForegroundConnection);
   activeForegroundConnection = null;
  }
  synchronized (uiLock) {
   if (updateOwner == bridge) {
    updateOwner = null;
    updateDue = false;
    updateOpen = false;
   }
  }
 }

 void onBridgeResume(BridgeClient bridge) {
  PluginWorkers.submit(installWorker, this::reconcileUpdate, () -> {});
  boolean due, automatic;
  int session;
  Intent confirm;
  synchronized (uiLock) {
   if (updateOwner != bridge) return;
   if (updateOpen) {
    updateOpen = false;
    updateAsked = System.nanoTime();
   }
   due = updateDue;
   automatic = updateAutomatic;
   session = updateSession;
   confirm = updateConfirm;
  }
  if (due && confirm != null) {
   try {
    if (pastConfirmation(context.getPackageManager().getPackageInstaller().getSessionInfo(session), confirm)) {
     synchronized (uiLock) {
      if (updateOwner == bridge && updateSession == session && updateConfirm == confirm) updateDue = false;
     }
    }
   } catch (RuntimeException unanswered) {}
  }
  if (!automatic) confirmUpdate(bridge);
 }

 void activateUpdate(BridgeClient bridge, PluginCall call) {
  Object ready = call.getData().opt("ready");
  Object resumeEligible = call.getData().opt("resumeEligible");
  if (!(ready instanceof Boolean) || (resumeEligible != null && !(resumeEligible instanceof Boolean))) {
   call.reject("Update preparation changed");
   return;
  }
  boolean accepted = BARRIER.acknowledge(
   bridge, call.getString("activationId"), call.getString("bridgeId"), (Boolean) ready, (Boolean) resumeEligible);
  if (!accepted) {
   call.reject("Update preparation changed");
   return;
  }
  call.resolve();
 }

 void updateState(BridgeClient bridge, ExecutorService worker, PluginCall call) {
  PluginWorkers.submit(worker, () -> {
   if (BARRIER.currentActivation() == null) reconcileUpdate();
   try { call.resolve(readUpdateState(bridge)); }
   catch (Exception unavailable) { call.reject("Update status unavailable"); }
  }, () -> call.reject("Update status unavailable"));
 }

 /** Headless readback of AlphaCore's update state for brokered thin-app and overlay callers. */
 JSObject readHeadlessUpdateState() throws Exception {
  if (BARRIER.currentActivation() == null) reconcileUpdate();
  synchronized (BARRIER.lock()) {
   UpdateBarrier.Preparation<BridgeClient> pending = BARRIER.currentActivation();
   if (pending != null) return preparationPayload(pending, HEADLESS_BRIDGE_ID).put("pending", true);
   var record = UpdatePause.store().read();
   if (record != null) {
    boolean canContinue = canContinueRecord(record);
    return new JSObject()
     .put("bridgeId", HEADLESS_BRIDGE_ID)
     .put("pending", true)
     .put("activationId", record.id)
     .put("phase", "paused")
     .put("canContinue", canContinue);
   }
   if (updating.get()) {
    return new JSObject()
     .put("bridgeId", HEADLESS_BRIDGE_ID)
     .put("pending", true)
     .put("phase", "downloading")
     .put("canContinue", false);
   }
   JSObject result = new JSObject().put("bridgeId", HEADLESS_BRIDGE_ID).put("pending", false).put("idle", true);
   UpdateBarrier.Settled settled = BARRIER.settledSnapshot();
   if (settled != null) {
    result.put("activationId", settled.activationId())
     .put("outcome", settled.outcome())
     .put("resume", false);
   }
   return result;
  }
 }

 private boolean canContinueRecord(RuntimeUpdatePause.Record record) throws Exception {
  if (record == null || !record.committing || record.boot != updateBoot()) return false;
  Intent confirm;
  synchronized (uiLock) { confirm = record.session == updateSession ? updateConfirm : null; }
  var session = context.getPackageManager().getPackageInstaller().getSessionInfo(record.session);
  return confirm == null
   ? readUpdateConfirmation(record, session) != null
   : UpdatePause.binds(record, session) && !pastConfirmation(session, confirm);
 }

 /** Pure pre-validation for headless installUpdate requests; returns admitted inputs or an immediate reply/error. */
 static HeadlessInstallPreflight preflightHeadlessInstall(
   JSONObject options,
   boolean selfUpdateAdmitted,
   String automaticStatus,
   long currentVersionCode
 ) {
  JSONObject data = options == null ? new JSONObject() : options;
  Object automaticValue = data.opt("automatic");
  if (automaticValue != null && automaticValue != JSONObject.NULL && !(automaticValue instanceof Boolean)) {
   return HeadlessInstallPreflight.rejected("INVALID", "Update request is invalid");
  }
  boolean automatic = Boolean.TRUE.equals(automaticValue);
  if (automatic && !"supported".equals(automaticStatus)) {
   String status = automaticStatus == null || automaticStatus.isBlank() ? "unsupported" : automaticStatus;
   return HeadlessInstallPreflight.resolved(new JSObject().put("status", status));
  }
  if (!selfUpdateAdmitted) {
   return HeadlessInstallPreflight.permissionRequired(!automatic);
  }
  String manifestSha256 = optNullableString(data, "manifestSha256");
  if (manifestSha256 != null && !AlphaUtil.isSha256Hex(manifestSha256)) {
   return HeadlessInstallPreflight.resolved(new JSObject().put("status", "offer-unavailable"));
  }
  if (automatic && manifestSha256 == null) {
   return HeadlessInstallPreflight.resolved(new JSObject().put("status", "offer-unavailable"));
  }
  String apkUrl = optNullableString(data, "apkUrl");
  String sha256 = optNullableString(data, "sha256");
  long sizeBytes = manifestWholeNumber(data.opt("sizeBytes"));
  long versionCode = manifestWholeNumber(data.opt("versionCode"));
  if (apkUrl == null || !AlphaUtil.isSha256Hex(sha256)
    || sizeBytes <= 0 || sizeBytes > LauncherUpdatePolicy.UPDATE_MAX_BYTES || versionCode <= currentVersionCode) {
   return HeadlessInstallPreflight.rejected("INVALID", "Update request is invalid");
  }
  try {
   LauncherUpdatePolicy.requireHttpsUpdateUri(apkUrl);
  } catch (IOException invalid) {
   return HeadlessInstallPreflight.rejected("INVALID", "Update request is invalid");
  }
  return HeadlessInstallPreflight.admitted(automatic, manifestSha256, apkUrl, sha256, sizeBytes, versionCode);
 }

 record HeadlessInstallPreflight(
   boolean admitted,
   boolean needsPermissionSettings,
   JSObject immediateResult,
   String errorCode,
   String errorMessage,
   boolean automatic,
   String manifestSha256,
   String apkUrl,
   String sha256,
   long sizeBytes,
   long versionCode
 ) {
  static HeadlessInstallPreflight resolved(JSObject result) {
   return new HeadlessInstallPreflight(false, false, result, null, null, false, null, null, null, 0L, 0L);
  }
  static HeadlessInstallPreflight permissionRequired(boolean openSettings) {
   return new HeadlessInstallPreflight(false, openSettings, new JSObject().put("status", "permission-required"), null, null, false, null, null, null, 0L, 0L);
  }
  static HeadlessInstallPreflight rejected(String code, String message) {
   return new HeadlessInstallPreflight(false, false, null, code, message, false, null, null, null, 0L, 0L);
  }
  static HeadlessInstallPreflight admitted(boolean automatic, String manifestSha256, String apkUrl, String sha256, long sizeBytes, long versionCode) {
   return new HeadlessInstallPreflight(true, false, null, null, null, automatic, manifestSha256, apkUrl, sha256, sizeBytes, versionCode);
  }
 }

 private static String optNullableString(JSONObject data, String key) {
  if (data == null || key == null || !data.has(key) || data.isNull(key)) return null;
  Object value = data.opt(key);
  if (!(value instanceof String text)) return null;
  String trimmed = text.trim();
  return trimmed.isEmpty() ? null : trimmed;
 }

 /** Headless OTA installer reusing verified manifest check, resumable staging, archive checks, and PackageInstaller commit. */
 void installUpdateHeadless(JSONObject options, Consumer<JSONObject> resolve, BiConsumer<String, String> reject) {
  HeadlessInstallPreflight preflight = preflightHeadlessInstall(
   options,
   selfUpdateAdmitted(context),
   automaticUpdateStatus(context),
   BuildConfig.VERSION_CODE
  );
  if (!preflight.admitted()) {
   if (preflight.errorCode() != null) {
    reject.accept(preflight.errorCode(), preflight.errorMessage());
    return;
   }
   if (preflight.needsPermissionSettings()) {
    try {
     AlphaDevicePlugin.openUpdatePermissionSettingsHeadless(context);
    } catch (RuntimeException unavailable) {
     reject.accept("UNAVAILABLE", "Update unavailable");
     return;
    }
   }
   resolve.accept(preflight.immediateResult());
   return;
  }
  final boolean automatic = preflight.automatic();
  final String manifestSha256 = preflight.manifestSha256();
  final String apkUrl = preflight.apkUrl();
  final String sha256 = preflight.sha256();
  final long size = preflight.sizeBytes();
  final long versionCode = preflight.versionCode();
  final int seen = updatesCommitted.get();
  PluginWorkers.submit(installWorker, () -> {
   if (!updating.compareAndSet(false, true)) {
    resolve.accept(new JSObject().put("status", "in-progress"));
    return;
   }
   if (updatesCommitted.get() != seen) {
    updating.set(false);
    resolve.accept(new JSObject().put("status", "in-progress"));
    return;
   }
   activeForegroundOwner = headlessBridge;
   activeForegroundThread = Thread.currentThread();
   UpdateBarrier.Preparation<BridgeClient> preparation = null;
   boolean pauseOwned = false;
   boolean replied = false;
   try {
    try {
     reconcileUpdate();
     if (!automatic) {
      try { quarantine().clear(); }
      catch (IOException ignored) {}
     }
     PackageInstaller installer = context.getPackageManager().getPackageInstaller();
     PackageInstaller.SessionInfo pending = findPendingSession(installer);
     if (pending != null) {
      throwIfDestroyed(headlessBridge);
      if (!automatic) reopenUpdateConfirmation(headlessBridge, pending);
      resolve.accept(new JSObject().put("status", "started"));
      replied = true;
     } else {
      if (UpdatePause.store().read() != null) throw new IOException("Update outcome is pending");
      String signer = appSigner(context);
      if (signer == null) throw new IOException("Update does not match this installation");
      if (automatic && !headlessBridge.automaticUpdateReady()) throw new IOException("Automatic update deferred");
      requireCurrentUpdateOffer(manifestSha256, apkUrl, sha256, size, versionCode, signer);
      resolve.accept(new JSObject().put("status", "started"));
      replied = true;
      long deadline = System.nanoTime() + LauncherUpdatePolicy.UPDATE_DEADLINE_NANOS;
      ResumableStaging.StageResult staged = ResumableStaging.stageVerified(
       stageDir(), apkUrl, size, sha256, deadline,
       () -> stageDir().toFile().getUsableSpace(),
       (url, rangeStart) -> LauncherUpdatePolicy.openHttpsUpdateConnection(
        url, 20_000, 60_000, false, rangeStart, deadline,
        conn -> activeForegroundConnection = conn, null),
       () -> checkForegroundNotDestroyed(headlessBridge));
      validateArchive(staged.apk(), versionCode, signer);
      throwIfDestroyed(headlessBridge);
      String binding = sessionBinding(versionCode, sha256, signer, automatic);
      if (!LauncherUpdatePolicy.UPDATE_BINDING.matcher(binding).matches()) throw new IOException("Update not admitted");
      PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
      params.setAppPackageName(context.getPackageName());
      params.setSize(size);
      params.setReferrerUri(Uri.parse(binding));
      if (automatic && Build.VERSION.SDK_INT >= 31) {
       params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
      }
      int sessionId = installer.createSession(params);
      boolean commitAttempted = false;
      try (PackageInstaller.Session session = installer.openSession(sessionId)) {
       try (OutputStream out = session.openWrite("base.apk", 0, size)) {
        Files.copy(staged.apk(), out);
        session.fsync(out);
       }
       throwIfDestroyed(headlessBridge);
       if (automatic && !headlessBridge.automaticUpdateReady()) throw new IOException("Automatic update deferred");
       var started = BARRIER.begin(headlessBridge, automatic);
       preparation = started.preparation();
       for (BridgeClient participant : started.participants()) {
        participant.notifyListeners("alphaUpdateReady", preparationPayload(preparation, participant.bridgeId()));
       }
       if (!Boolean.TRUE.equals(preparation.ready.get(30, TimeUnit.SECONDS))) {
        throw new IOException("Update preparation refused");
       }
       BARRIER.seal(preparation);
       throwIfDestroyed(headlessBridge);
       UpdatePause.acquire(preparation.id, sessionId, versionCode, sha256, updateBoot());
       pauseOwned = true;
       UpdatePause.stop(versionCode, sha256);
       throwIfDestroyed(headlessBridge);
       if (automatic && !headlessBridge.automaticUpdateReady()) throw new IOException("Automatic update deferred");
       requireCurrentUpdateOffer(manifestSha256, apkUrl, sha256, size, versionCode, signer);
       throwIfDestroyed(headlessBridge);
       if (automatic) {
        if (!headlessBridge.automaticUpdateReady()) throw new IOException("Automatic update deferred");
        if (!selfUpdateAdmitted(context)) throw new UpdateInstallPermissionRequired();
       }
       UpdatePause.committing(preparation.id);
       IntentSender status = AlphaUpdateStatusReceiver.sender(context, preparation.id, sessionId);
       synchronized (uiLock) {
        updateAutomatic = automatic;
        updateOwner = Thread.currentThread().isInterrupted() || headlessBridge.isDestroyed() ? null : headlessBridge;
        updateSession = sessionId;
        updateConfirm = null;
        updateReceiptRequired = false;
        updateDue = false;
        updateOpen = false;
        updateAsked = System.nanoTime();
       }
       session.commit(status);
       commitAttempted = true;
       updatesCommitted.incrementAndGet();
      } catch (Exception failed) {
       if (!commitAttempted) {
        try { installer.abandonSession(sessionId); }
        catch (RuntimeException cleanup) { failed.addSuppressed(cleanup); }
       }
       throw failed;
      }
     }
    } finally {
     finishPreparation(preparation, pauseOwned);
     activeForegroundOwner = null;
     activeForegroundThread = null;
     activeForegroundConnection = null;
     updating.set(false);
    }
   } catch (UpdateOfferUnavailable unavailable) {
    if (!replied) {
     JSObject result = new JSObject().put("status", unavailable.status);
     if (unavailable.manifest != null) result.put("manifest", unavailable.manifest);
     resolve.accept(result);
    }
   } catch (UpdateInstallPermissionRequired revoked) {
    if (!replied) resolve.accept(new JSObject().put("status", "permission-required"));
   } catch (Exception unavailable) {
    if (!replied) reject.accept("UNAVAILABLE", "Update unavailable");
   }
  }, () -> reject.accept("UNAVAILABLE", "Update unavailable"));
 }

 /** Headless confirmation reopener for a committing PackageInstaller session owned by Headless Core. */
 void continueUpdateHeadless(JSONObject options, Consumer<JSONObject> resolve, BiConsumer<String, String> reject) {
  String activationId = optNullableString(options, "activationId");
  String rawBridgeId = optNullableString(options, "bridgeId");
  String effectiveBridgeId = rawBridgeId == null ? HEADLESS_BRIDGE_ID : rawBridgeId;
  if (activationId == null || !HEADLESS_BRIDGE_ID.equals(effectiveBridgeId)) {
   reject.accept("UNAVAILABLE", "Update confirmation unavailable");
   return;
  }
  PluginWorkers.submit(installWorker, () -> {
   if (!updating.compareAndSet(false, true)) {
    resolve.accept(new JSObject().put("status", "in-progress"));
    return;
   }
   try {
    var record = UpdatePause.store().read();
    if (record == null || !record.committing || !record.id.equals(activationId)
      || record.boot != updateBoot() || !record.signer.equals(appSigner(context))) {
     throw new IOException("Update confirmation unavailable");
    }
    var pending = context.getPackageManager().getPackageInstaller().getSessionInfo(record.session);
    if (!UpdatePause.binds(record, pending) || !headlessBridge.canLaunchConfirmation() || !canContinueRecord(record)) {
     throw new IOException("Update confirmation unavailable");
    }
    throwIfDestroyed(headlessBridge);
    reopenUpdateConfirmation(headlessBridge, pending);
    resolve.accept(new JSObject().put("status", "opened"));
   } catch (Exception unavailable) {
    reject.accept("UNAVAILABLE", "Update confirmation unavailable");
   } finally {
    updating.set(false);
   }
  }, () -> reject.accept("UNAVAILABLE", "Update confirmation unavailable"));
 }

 /** Headless verified HTTPS manifest check shared by Capacitor and brokered thin-app callers. */
 JSObject checkForUpdateHeadless() throws Exception {
  reconcileUpdate();
  String url = LauncherUpdateEndpoint.manifestUrl(context);
  HttpsURLConnection connection = LauncherUpdatePolicy.openHttpsUpdateConnection(
   url, 20_000, 60_000, true, 0, 0, null, null);
  byte[] manifest = LauncherUpdatePolicy.readUpdateManifest(connection, 0);
  return manifest == null ? new JSObject() : new JSObject()
   .put("manifest", new String(manifest, StandardCharsets.UTF_8))
   .put("manifestSha256", AlphaUtil.sha256Hex(manifest));
 }

 void checkForUpdate(PluginCall call) {
  PluginWorkers.submit(checkWorker, () -> {
   try {
    call.resolve(checkForUpdateHeadless());
   } catch (Exception unavailable) {
    call.reject("Update unavailable");
   }
  }, () -> call.reject("Update unavailable"));
 }

 void continueUpdate(BridgeClient bridge, PluginCall call) {
  PluginWorkers.submit(installWorker, () -> {
   if (!updating.compareAndSet(false, true)) { call.resolve(); return; }
   try {
    var record = UpdatePause.store().read();
    if (record == null || !record.committing || !record.id.equals(call.getString("activationId"))
      || !bridge.bridgeId().equals(call.getString("bridgeId"))
      || record.boot != updateBoot() || !record.signer.equals(appSigner(context))) {
     throw new IOException("Update confirmation unavailable");
    }
    var pending = context.getPackageManager().getPackageInstaller().getSessionInfo(record.session);
    if (!UpdatePause.binds(record, pending)) throw new IOException("Update confirmation unavailable");
    throwIfDestroyed(bridge);
    reopenUpdateConfirmation(bridge, pending);
    call.resolve();
   } catch (Exception unavailable) {
    call.reject("Update confirmation unavailable");
   } finally {
    updating.set(false);
   }
  }, () -> call.reject("Update confirmation unavailable"));
 }

 void installUpdate(BridgeClient bridge, PluginCall call) {
  Object automaticValue = call.getData().opt("automatic");
  if (automaticValue != null && !(automaticValue instanceof Boolean)) {
   call.reject("Update request is invalid");
   return;
  }
  final boolean automatic = Boolean.TRUE.equals(automaticValue);
  if (automatic) {
   String status = automaticUpdateStatus(context);
   if (!"supported".equals(status)) {
    call.resolve(new JSObject().put("status", status));
    return;
   }
  }
  if (!selfUpdateAdmitted(context)) {
   if (automatic) {
    call.resolve(new JSObject().put("status", "permission-required"));
    return;
   }
   bridge.openInstallSourceSettings(call, new JSObject().put("status", "permission-required"));
   return;
  }
  final String manifestSha256 = call.getString("manifestSha256");
  if (manifestSha256 != null && !AlphaUtil.isSha256Hex(manifestSha256)) {
   call.resolve(new JSObject().put("status", "offer-unavailable"));
   return;
  }
  if (automatic && manifestSha256 == null) {
   call.resolve(new JSObject().put("status", "offer-unavailable"));
   return;
  }
  final String apkUrl = call.getString("apkUrl");
  final String sha256 = call.getString("sha256");
  final long size = call.getData().optLong("sizeBytes");
  final long versionCode = call.getData().optLong("versionCode");
  if (apkUrl == null || !AlphaUtil.isSha256Hex(sha256)
    || size <= 0 || size > LauncherUpdatePolicy.UPDATE_MAX_BYTES || versionCode <= BuildConfig.VERSION_CODE) {
   call.reject("Update request is invalid");
   return;
  }
  try { LauncherUpdatePolicy.requireHttpsUpdateUri(apkUrl); }
  catch (IOException invalid) { call.reject("Update request is invalid"); return; }

  final int seen = updatesCommitted.get();
  PluginWorkers.submit(installWorker, () -> {
   if (!updating.compareAndSet(false, true)) { call.resolve(); return; }
   if (updatesCommitted.get() != seen) { updating.set(false); call.resolve(); return; }
   activeForegroundOwner = bridge;
   activeForegroundThread = Thread.currentThread();
   UpdateBarrier.Preparation<BridgeClient> preparation = null;
   boolean pauseOwned = false;
   try {
    try {
     reconcileUpdate();
     if (!automatic) {
      try { quarantine().clear(); }
      catch (IOException ignored) {}
     }
     PackageInstaller installer = context.getPackageManager().getPackageInstaller();
     PackageInstaller.SessionInfo pending = findPendingSession(installer);
     if (pending != null) {
      throwIfDestroyed(bridge);
      if (!automatic) reopenUpdateConfirmation(bridge, pending);
     } else {
      if (UpdatePause.store().read() != null) throw new IOException("Update outcome is pending");
      String signer = appSigner(context);
      if (signer == null) throw new IOException("Update does not match this installation");
      if (automatic && !bridge.automaticUpdateReady()) throw new IOException("Automatic update deferred");
      requireCurrentUpdateOffer(manifestSha256, apkUrl, sha256, size, versionCode, signer);
      long deadline = System.nanoTime() + LauncherUpdatePolicy.UPDATE_DEADLINE_NANOS;
      ResumableStaging.StageResult staged = ResumableStaging.stageVerified(
       stageDir(), apkUrl, size, sha256, deadline,
       () -> stageDir().toFile().getUsableSpace(),
       (url, rangeStart) -> LauncherUpdatePolicy.openHttpsUpdateConnection(
        url, 20_000, 60_000, false, rangeStart, deadline,
        conn -> activeForegroundConnection = conn, null),
       () -> checkForegroundNotDestroyed(bridge));
      validateArchive(staged.apk(), versionCode, signer);
      throwIfDestroyed(bridge);
      String binding = sessionBinding(versionCode, sha256, signer, automatic);
      if (!LauncherUpdatePolicy.UPDATE_BINDING.matcher(binding).matches()) throw new IOException("Update not admitted");
      PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
      params.setAppPackageName(context.getPackageName());
      params.setSize(size);
      params.setReferrerUri(Uri.parse(binding));
      if (automatic && Build.VERSION.SDK_INT >= 31) {
       params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
      }
      int sessionId = installer.createSession(params);
      boolean commitAttempted = false;
      try (PackageInstaller.Session session = installer.openSession(sessionId)) {
       try (OutputStream out = session.openWrite("base.apk", 0, size)) {
        Files.copy(staged.apk(), out);
        session.fsync(out);
       }
       throwIfDestroyed(bridge);
       if (automatic && !bridge.automaticUpdateReady()) throw new IOException("Automatic update deferred");
       var started = BARRIER.begin(bridge, automatic);
       preparation = started.preparation();
       for (BridgeClient participant : started.participants()) {
        participant.notifyListeners("alphaUpdateReady", preparationPayload(preparation, participant.bridgeId()));
       }
       if (!Boolean.TRUE.equals(preparation.ready.get(30, TimeUnit.SECONDS))) {
        throw new IOException("Update preparation refused");
       }
       BARRIER.seal(preparation);
       throwIfDestroyed(bridge);
       UpdatePause.acquire(preparation.id, sessionId, versionCode, sha256, updateBoot());
       pauseOwned = true;
       UpdatePause.stop(versionCode, sha256);
       throwIfDestroyed(bridge);
       if (automatic && !bridge.automaticUpdateReady()) throw new IOException("Automatic update deferred");
       requireCurrentUpdateOffer(manifestSha256, apkUrl, sha256, size, versionCode, signer);
       throwIfDestroyed(bridge);
       if (automatic) {
        if (!bridge.automaticUpdateReady()) throw new IOException("Automatic update deferred");
        if (!selfUpdateAdmitted(context)) throw new UpdateInstallPermissionRequired();
       }
       UpdatePause.committing(preparation.id);
       IntentSender status = AlphaUpdateStatusReceiver.sender(context, preparation.id, sessionId);
       synchronized (uiLock) {
        updateAutomatic = automatic;
        updateOwner = Thread.currentThread().isInterrupted() || bridge.isDestroyed() ? null : bridge;
        updateSession = sessionId;
        updateConfirm = null;
        updateReceiptRequired = false;
        updateDue = false;
        updateOpen = false;
        updateAsked = System.nanoTime();
       }
       session.commit(status);
       commitAttempted = true;
       updatesCommitted.incrementAndGet();
      } catch (Exception failed) {
       if (!commitAttempted) {
        try { installer.abandonSession(sessionId); }
        catch (RuntimeException cleanup) { failed.addSuppressed(cleanup); }
       }
       throw failed;
      }
     }
    } finally {
     finishPreparation(preparation, pauseOwned);
     activeForegroundOwner = null;
     activeForegroundThread = null;
     activeForegroundConnection = null;
     updating.set(false);
    }
    call.resolve();
   } catch (UpdateOfferUnavailable unavailable) {
    JSObject result = new JSObject().put("status", unavailable.status);
    if (unavailable.manifest != null) result.put("manifest", unavailable.manifest);
    call.resolve(result);
   } catch (UpdateInstallPermissionRequired revoked) {
    call.resolve(new JSObject().put("status", "permission-required"));
   } catch (Exception unavailable) {
    call.reject("Update unavailable");
   }
  }, () -> call.reject("Update unavailable"));
 }

 /**
  * Headless WorkManager background OTA cycle:
  * fetches manifest -> checks quarantine -> stages & verifies resumable APK with free-space headroom ->
  * verifies BackgroundEnv before touching RuntimeUpdatePause, UpdateHold or PackageInstaller ->
  * flushes any registered WebViews (completing immediately when zero WebViews exist) -> commits silently.
  */
 BackgroundOutcome runBackgroundCycle() {
  if (!isUserUnlocked(context)) return BackgroundOutcome.DEFERRED_RETRYABLE;
  if (!updating.compareAndSet(false, true)) return BackgroundOutcome.DEFERRED_RETRYABLE;
  activeBackgroundThread = Thread.currentThread();
  UpdateBarrier.Preparation<BridgeClient> preparation = null;
  boolean pauseOwned = false;
  try {
   reconcileUpdate();
   PackageInstaller installer = context.getPackageManager().getPackageInstaller();
   if (findPendingSession(installer) != null) return BackgroundOutcome.DEFERRED_RETRYABLE;
   if (UpdatePause.store().read() != null) return BackgroundOutcome.DEFERRED_RETRYABLE;

   String signer = appSigner(context);
   if (signer == null) return BackgroundOutcome.DEFERRED_RETRYABLE;

   String manifestUrl = LauncherUpdateEndpoint.manifestUrl(context);
   HttpsURLConnection connection = LauncherUpdatePolicy.openHttpsUpdateConnection(
    manifestUrl, 20_000, 60_000, true, 0, 0,
    conn -> activeBackgroundConnection = conn, null);
   byte[] manifestBytes = LauncherUpdatePolicy.readUpdateManifest(connection, 0);
   if (manifestBytes == null) return BackgroundOutcome.UP_TO_DATE;
   String manifestSha256 = AlphaUtil.sha256Hex(manifestBytes);
   ParsedOffer offer = parseOfferForPhone(manifestBytes, signer);
   if (offer == null || offer.versionCode() <= BuildConfig.VERSION_CODE) return BackgroundOutcome.UP_TO_DATE;

   FailureQuarantine quarantine = quarantine();
   if (quarantine.isQuarantined(offer.versionCode(), offer.sha256())) {
    return BackgroundOutcome.SKIPPED_QUARANTINED;
   }

   long deadline = System.nanoTime() + LauncherUpdatePolicy.UPDATE_DEADLINE_NANOS;
   final ResumableStaging.StageResult staged;
   try {
    staged = ResumableStaging.stageVerified(
     stageDir(), offer.apkUrl(), offer.sizeBytes(), offer.sha256(), deadline,
     () -> stageDir().toFile().getUsableSpace(),
     (url, rangeStart) -> LauncherUpdatePolicy.openHttpsUpdateConnection(
      url, 20_000, 60_000, false, rangeStart, deadline,
      conn -> activeBackgroundConnection = conn, null),
     null);
   } catch (InsufficientStorageException lowSpace) {
    return BackgroundOutcome.DEFERRED_RETRYABLE;
   } catch (UpdateMismatch mismatch) {
    int count = quarantine.recordFailure(offer.versionCode(), offer.sha256());
    return LauncherUpdatePolicy.backgroundQuarantined(count)
     ? BackgroundOutcome.SKIPPED_QUARANTINED : BackgroundOutcome.DEFERRED_RETRYABLE;
   }

   final int targetSdk;
   try {
    targetSdk = validateArchive(staged.apk(), offer.versionCode(), signer);
   } catch (ArchiveValidationException badArchive) {
    int count = quarantine.recordFailure(offer.versionCode(), offer.sha256());
    return LauncherUpdatePolicy.backgroundQuarantined(count)
     ? BackgroundOutcome.SKIPPED_QUARANTINED : BackgroundOutcome.DEFERRED_RETRYABLE;
   }

   BackgroundOutcome gated = gateBackgroundCommit(targetSdk);
   if (gated != null) return gated;

   String binding = sessionBinding(offer.versionCode(), offer.sha256(), signer, true);
   if (!LauncherUpdatePolicy.UPDATE_BINDING.matcher(binding).matches()) {
    return BackgroundOutcome.DEFERRED_RETRYABLE;
   }
   PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
   params.setAppPackageName(context.getPackageName());
   params.setSize(offer.sizeBytes());
   params.setReferrerUri(Uri.parse(binding));
   params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);

   int sessionId = installer.createSession(params);
   boolean commitAttempted = false;
   try (PackageInstaller.Session session = installer.openSession(sessionId)) {
    try (OutputStream out = session.openWrite("base.apk", 0, offer.sizeBytes())) {
     Files.copy(staged.apk(), out);
     session.fsync(out);
    }
    BackgroundOutcome afterCopy = gateBackgroundCommit(targetSdk);
    if (afterCopy != null) throw new BackgroundDeferred(afterCopy);

    var started = BARRIER.begin(null, true);
    preparation = started.preparation();
    for (BridgeClient participant : started.participants()) {
     participant.notifyListeners("alphaUpdateReady", preparationPayload(preparation, participant.bridgeId()));
    }
    if (!Boolean.TRUE.equals(preparation.ready.get(30, TimeUnit.SECONDS))) {
     throw new BackgroundDeferred(BackgroundOutcome.DEFERRED_RETRYABLE);
    }
    BARRIER.seal(preparation);

    BackgroundOutcome beforePause = gateBackgroundCommit(targetSdk);
    if (beforePause != null) throw new BackgroundDeferred(beforePause);
    UpdatePause.acquire(preparation.id, sessionId, offer.versionCode(), offer.sha256(), updateBoot());
    pauseOwned = true;
    BackgroundOutcome beforeStop = gateBackgroundCommit(targetSdk);
    if (beforeStop != null) throw new BackgroundDeferred(beforeStop);
    UpdatePause.stop(offer.versionCode(), offer.sha256());

    requireCurrentUpdateOffer(manifestSha256, offer.apkUrl(), offer.sha256(), offer.sizeBytes(), offer.versionCode(), signer);
    BackgroundOutcome beforeCommit = gateBackgroundCommit(targetSdk);
    if (beforeCommit != null) throw new BackgroundDeferred(beforeCommit);

    UpdatePause.committing(preparation.id);
    IntentSender status = AlphaUpdateStatusReceiver.sender(context, preparation.id, sessionId);
    synchronized (uiLock) {
     updateAutomatic = true;
     updateOwner = null;
     updateSession = sessionId;
     updateConfirm = null;
     updateReceiptRequired = false;
     updateDue = false;
     updateOpen = false;
     updateAsked = System.nanoTime();
    }
    session.commit(status);
    commitAttempted = true;
    updatesCommitted.incrementAndGet();
    return BackgroundOutcome.COMMITTED;
   } catch (BackgroundDeferred deferred) {
    if (!commitAttempted) {
     try { installer.abandonSession(sessionId); }
     catch (RuntimeException ignored) {}
    }
    return deferred.outcome;
   } catch (Exception failed) {
    if (!commitAttempted) {
     try { installer.abandonSession(sessionId); }
     catch (RuntimeException cleanup) { failed.addSuppressed(cleanup); }
    }
    throw failed;
   }
  } catch (UpdateOfferUnavailable changed) {
   return "offer-withdrawn".equals(changed.status) ? BackgroundOutcome.UP_TO_DATE : BackgroundOutcome.DEFERRED_RETRYABLE;
  } catch (Exception unavailable) {
   return BackgroundOutcome.DEFERRED_RETRYABLE;
  } finally {
   finishPreparation(preparation, pauseOwned);
   activeBackgroundThread = null;
   activeBackgroundConnection = null;
   updating.set(false);
  }
 }

 void stopBackgroundCycle() {
  Thread worker = activeBackgroundThread;
  if (worker != null) worker.interrupt();
  disconnectAsync(activeBackgroundConnection);
  activeBackgroundConnection = null;
 }

 /** Returns null when background silent commit is admitted; otherwise returns the non-commit outcome. */
 private BackgroundOutcome gateBackgroundCommit(int targetSdk) {
  BackgroundEnv env = readBackgroundEnv(context, targetSdk);
  if (LauncherUpdatePolicy.backgroundAdmitted(env)) return null;
  if (!env.silentEligible() || !env.sdk31Plus()) {
   return BackgroundOutcome.CACHED_NEEDS_FOREGROUND;
  }
  return BackgroundOutcome.DEFERRED_RETRYABLE;
 }

 private void finishPreparation(UpdateBarrier.Preparation<BridgeClient> preparation, boolean pauseOwned) {
  if (preparation == null) return;
  if (preparation.id.equals(UpdatePause.liveOwner)) UpdatePause.liveOwner = null;
  if (pauseOwned) {
   boolean settled = reconcileUpdate();
   try {
    if (!settled && UpdatePause.store().read() == null && UpdatePause.heldCode < 0) {
     settleUpdate(preparation.id, "failed");
    }
   } catch (Exception unknown) {}
  } else {
   settleUpdate(preparation.id, "failed");
  }
  BARRIER.clearActivationIf(preparation);
 }

 private int validateArchive(Path stagedApk, long versionCode, String signer) throws Exception {
  PackageInfo archive = context.getPackageManager().getPackageArchiveInfo(
   stagedApk.toString(), PackageManager.GET_PERMISSIONS | PackageManager.GET_SIGNING_CERTIFICATES);
  if (archive == null || !context.getPackageName().equals(archive.packageName)
    || archive.getLongVersionCode() != versionCode || versionCode <= BuildConfig.VERSION_CODE) {
   Files.deleteIfExists(stagedApk);
   throw new ArchiveValidationException("Update does not match its manifest");
  }
  if (archive.requestedPermissions == null
    || !Arrays.asList(archive.requestedPermissions).contains("android.permission.READ_CONTACTS")
    || !signer.equals(signingRoot(archive.signingInfo))) {
   Files.deleteIfExists(stagedApk);
   throw new ArchiveValidationException("Update does not match this installation");
  }
  return archive.applicationInfo == null ? 0 : archive.applicationInfo.targetSdkVersion;
 }

 private String sessionBinding(long versionCode, String sha256, String signer, boolean automatic) throws Exception {
  return "alpha-update://" + context.getPackageName() + "/" + versionCode + "/" + sha256
   + "/" + signer + "/" + updateBoot() + "/intent" + (automatic ? "/automatic" : "");
 }

 private PackageInstaller.SessionInfo findPendingSession(PackageInstaller installer) throws Exception {
  long installedCode = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).getLongVersionCode();
  for (PackageInstaller.SessionInfo listed : installer.getMySessions()) {
   Matcher binding = updateBinding(listed);
   if (binding != null && !listed.isSealed()
     && (!binding.group(4).equals(String.valueOf(updateBoot()))
      || binding.group(5) != null && "REL".equals(Build.VERSION.CODENAME)
       && (Build.VERSION.SDK_INT <= 30 || Build.VERSION.SDK_INT >= 33 && Build.VERSION.SDK_INT <= 37)
       && listed.getProgress() == 0f)) {
    continue;
   }
   if (binding == null || Long.parseLong(binding.group(2)) > installedCode) return listed;
  }
  return null;
 }

 private Matcher updateBinding(PackageInstaller.SessionInfo session) throws Exception {
  Matcher binding = LauncherUpdatePolicy.UPDATE_BINDING.matcher(String.valueOf(session.getReferrerUri()));
  return binding.matches() && context.getPackageName().equals(binding.group(1))
   && binding.group(3).equals(appSigner(context)) ? binding : null;
 }

 private int updateBoot() throws Settings.SettingNotFoundException {
  return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT);
 }

 private boolean reconcileUpdate() {
  try {
   var settled = UpdatePause.reconcile();
   if (settled != null) {
    try { UpdateConfirmationReceipt.retire(context, settled); }
    catch (Exception unavailable) {}
    boolean installed = BuildConfig.VERSION_CODE == settled.targetCode;
    if (installed) {
     ResumableStaging.pruneAll(stageDir());
     try { quarantine().clear(); }
     catch (IOException ignored) {}
    }
    settleUpdate(settled.id, installed ? "installed" : "canceled");
    return true;
   }
  } catch (Exception unavailable) {}
  return false;
 }

 private void settleUpdate(String id, String outcome) {
  BridgeClient confirming;
  synchronized (uiLock) { confirming = updateOwner; }
  List<BridgeClient> bridges = BARRIER.settle(id, outcome, confirming);
  if (bridges == null) return;
  for (BridgeClient bridge : bridges) {
   bridge.notifyListeners("alphaUpdateSettled", new JSObject().put("activationId", id).put("outcome", outcome));
  }
 }

 private JSObject readUpdateState(BridgeClient bridge) throws Exception {
  synchronized (BARRIER.lock()) {
   UpdateBarrier.Preparation<BridgeClient> pending = BARRIER.currentActivation();
   if (pending != null) return preparationPayload(pending, bridge.bridgeId()).put("pending", true);
   var record = UpdatePause.store().read();
   JSObject result = new JSObject().put("bridgeId", bridge.bridgeId()).put("pending", record != null);
   if (record != null) {
    Intent confirm;
    synchronized (uiLock) { confirm = record.session == updateSession ? updateConfirm : null; }
    boolean canContinue = false;
    if (record.committing && record.boot == updateBoot()) {
     var session = context.getPackageManager().getPackageInstaller().getSessionInfo(record.session);
     canContinue = confirm == null
      ? readUpdateConfirmation(record, session) != null
      : UpdatePause.binds(record, session) && !pastConfirmation(session, confirm);
    }
    result.put("activationId", record.id).put("phase", "paused").put("canContinue", canContinue);
   } else {
    result.put("idle", true);
    UpdateBarrier.Settled settled = BARRIER.settledSnapshot();
    if (settled != null) {
     result.put("activationId", settled.activationId())
      .put("outcome", settled.outcome())
      .put("resume", bridge.bridgeId().equals(settled.resumeBridge()));
    }
   }
   return result;
  }
 }

 void onStatusBroadcast(Intent intent) {
  int id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
  boolean needsOwner;
  synchronized (uiLock) { needsOwner = updateOwner == null; }
  if (needsOwner) {
   try {
    PackageInstaller.SessionInfo session = context.getPackageManager().getPackageInstaller().getSessionInfo(id);
    Matcher binding = session == null ? null : updateBinding(session);
    if (binding != null && binding.group(4).equals(String.valueOf(updateBoot()))) {
     BridgeClient candidate = pickLiveBridge();
     if (candidate != null) {
      synchronized (uiLock) {
       if (updateOwner == null) {
        updateAutomatic = binding.group(6) != null;
        updateOwner = candidate;
        updateSession = id;
       }
      }
     }
    }
   } catch (Exception unanswered) {}
  }
  boolean due = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
   == PackageInstaller.STATUS_PENDING_USER_ACTION;
  Intent confirm = due ? IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent.class) : null;
  boolean receiptRequired = due && intent.getBooleanExtra(AlphaUpdateStatusReceiver.RECEIPT_REQUIRED, false);
  BridgeClient owner;
  boolean automatic;
  synchronized (uiLock) {
   if (updateOwner == null || id != updateSession) {
    PluginWorkers.submit(installWorker, this::reconcileUpdate, () -> {});
    return;
   }
   updateDue = due;
   updateConfirm = confirm;
   updateReceiptRequired = receiptRequired;
   owner = updateOwner;
   automatic = updateAutomatic;
  }
  if (owner.inFront() && !automatic) confirmUpdate(owner);
  PluginWorkers.submit(installWorker, this::reconcileUpdate, () -> {});
 }

 private BridgeClient pickLiveBridge() {
  List<BridgeClient> live = BARRIER.liveBridges();
  for (BridgeClient bridge : live) {
   if (bridge.inFront()) return bridge;
  }
  if (!live.isEmpty()) return live.get(0);
  return BuildConfig.ALPHA_CORE_HEADLESS ? headlessBridge : null;
 }

 private static boolean pastConfirmation(PackageInstaller.SessionInfo session, Intent confirm) {
  return session == null || confirm == null || session.getProgress() > 0.8f
   || session.isActive() && !"android.content.pm.action.CONFIRM_DEVELOPER_VERIFICATION".equals(confirm.getAction());
 }

 private Intent readUpdateConfirmation(RuntimeUpdatePause.Record record, PackageInstaller.SessionInfo session) {
  if (record == null || !record.committing || session == null || session.getSessionId() != record.session
    || !session.isSealed() || !UpdatePause.binds(record, session)) return null;
  try {
   if (record.boot != updateBoot() || !record.signer.equals(appSigner(context))) return null;
   Intent received = UpdateConfirmationReceipt.readUnopened(context, record);
   return received != null && !pastConfirmation(session, received) ? received : null;
  } catch (Exception unavailable) {
   return null;
  }
 }

 private void recoverUpdateConfirmation(BridgeClient bridge, int sessionId) {
  Intent received;
  try {
   var record = UpdatePause.store().read();
   if (record == null || record.session != sessionId) return;
   var current = context.getPackageManager().getPackageInstaller().getSessionInfo(sessionId);
   received = readUpdateConfirmation(record, current);
   if (received == null) return;
  } catch (Exception unavailable) {
   return;
  }
  if (!bridge.canLaunchConfirmation()) return;
  bridge.runConfirmationOnMain(() -> {
   if (bridge.isDestroyed() || !bridge.inFront()) return;
   synchronized (uiLock) {
    if (updateConfirm != null && updateSession == sessionId) return;
    updateOwner = bridge;
    updateSession = sessionId;
    updateConfirm = received;
    updateReceiptRequired = true;
    updateAutomatic = false;
    updateOpen = false;
    updateDue = true;
   }
   confirmUpdate(bridge);
  });
 }

 private void reopenUpdateConfirmation(BridgeClient bridge, PackageInstaller.SessionInfo pending) {
  int id = pending.getSessionId();
  Intent confirm;
  BridgeClient owner;
  long asked;
  boolean open, due;
  synchronized (uiLock) {
   confirm = id == updateSession ? updateConfirm : null;
   owner = updateOwner;
   asked = updateAsked;
   open = updateOpen;
   due = updateDue;
  }
  if (confirm == null) {
   recoverUpdateConfirmation(bridge, id);
   return;
  }
  if (!pastConfirmation(pending, confirm)
    && (asked == 0 || System.nanoTime() - asked >= TimeUnit.SECONDS.toNanos(3))
    && (!open || owner == null || owner.inFront())
    && (!due || owner == null || owner == bridge)) {
   if (!bridge.canLaunchConfirmation()) return;
   bridge.runConfirmationOnMain(() -> {
    if (bridge.isDestroyed() || !bridge.inFront()) return;
    try {
     var current = context.getPackageManager().getPackageInstaller().getSessionInfo(id);
     if (pastConfirmation(current, confirm)) return;
    } catch (RuntimeException unavailable) {
     return;
    }
    synchronized (uiLock) {
     if (updateSession != id || updateConfirm != confirm || updateAsked != asked
       || updateDue && updateOwner != null && updateOwner != bridge) return;
     updateAutomatic = false;
     updateOwner = bridge;
     updateOpen = false;
     updateDue = true;
    }
    confirmUpdate(bridge);
   });
  }
 }

 private void confirmUpdate(BridgeClient bridge) {
  final Intent confirm;
  final boolean receiptRequired;
  final int session;
  synchronized (uiLock) {
   if (!updateDue || updateOpen || updateConfirm == null) return;
   confirm = updateConfirm;
   receiptRequired = updateReceiptRequired;
   session = updateSession;
  }
  if (receiptRequired) {
   try {
    var record = UpdatePause.store().read();
    if (record == null || !record.committing || record.session != session || record.boot != updateBoot()
      || !UpdateConfirmationReceipt.markOpened(context, record, confirm)) return;
   } catch (Exception unavailable) {
    return;
   }
  }
  if (!bridge.canLaunchConfirmation()) return;
  synchronized (uiLock) {
   if (!updateDue || updateOpen || updateConfirm != confirm || updateSession != session) return;
   updateDue = false;
   updateOpen = true;
   updateAsked = System.nanoTime();
  }
  try {
   if (!bridge.launchConfirmation(confirm)) {
    synchronized (uiLock) {
     if (updateOwner == bridge) updateOpen = false;
    }
   }
  } catch (RuntimeException unavailable) {
   synchronized (uiLock) {
    if (updateOwner == bridge) updateOpen = false;
   }
  }
 }

 private byte[] readFinalUpdateManifest() throws Exception {
  String url = LauncherUpdateEndpoint.manifestUrl(context);
  long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(UPDATE_MANIFEST_RECHECK_MILLIS);
  var result = new FutureTask<>(() -> {
   LauncherUpdatePolicy.checkOfferDeadline(deadline);
   return LauncherUpdatePolicy.readUpdateManifest(
    LauncherUpdatePolicy.openHttpsUpdateConnection(
     url, UPDATE_MANIFEST_RECHECK_MILLIS, UPDATE_MANIFEST_RECHECK_MILLIS, true, 0, deadline, null, null),
    deadline);
  });
  if (!PluginWorkers.submit(OFFER_READER, result, () -> result.cancel(false))) {
   throw new IOException("Update offer reader unavailable");
  }
  try {
   byte[] manifest = result.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
   LauncherUpdatePolicy.checkOfferDeadline(deadline);
   return manifest;
  } catch (InterruptedException interrupted) {
   Thread.currentThread().interrupt();
   throw interrupted;
  } finally {
   result.cancel(true);
  }
 }

 private static boolean manifestNumberEquals(Object value, long expected) {
  return value instanceof Number && ((Number) value).doubleValue() == expected;
 }

 private static long manifestWholeNumber(Object value) {
  if (!(value instanceof Number)) return -1;
  double d = ((Number) value).doubleValue();
  if (!Double.isFinite(d) || d != Math.rint(d) || d <= 0 || d > Long.MAX_VALUE) return -1;
  return (long) d;
 }

 private static JSONObject selectUpdateOffer(JSONObject document, String variant, String signer) throws Exception {
  if ("alpha-update/v1".equals(document.opt("schema"))) return document;
  JSONArray releases = document.optJSONArray("releases");
  if (!"alpha-update/index-v1".equals(document.opt("schema")) || releases == null
    || releases.length() < 1 || releases.length() > 16) return null;
  Set<String> pairs = new HashSet<>();
  JSONObject selected = null;
  for (int i = 0; i < releases.length(); i++) {
   JSONObject row = releases.getJSONObject(i);
   String flavor = row.optString("variant"), root = row.optString("signerSha256");
   if (!"alpha-update/v1".equals(row.opt("schema")) || !"launcher".equals(flavor)
     || !AlphaUtil.isSha256Hex(root) || !pairs.add(flavor + ":" + root)) return null;
   if (variant.equals(flavor) && signer.equals(root)) selected = row;
  }
  return selected;
 }

 private static ParsedOffer parseOfferForPhone(byte[] manifestBytes, String signer) throws Exception {
  String decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(manifestBytes)).toString();
  JSONTokener parser = new JSONTokener(decoded);
  Object document = parser.nextValue();
  if (!(document instanceof JSONObject) || parser.nextClean() != 0) throw new IOException("Malformed update manifest");
  JSONObject offer = selectUpdateOffer((JSONObject) document, "launcher", signer);
  if (offer == null) return null;
  if (!"launcher".equals(offer.opt("variant")) || !signer.equals(offer.opt("signerSha256"))) return null;
  String apkUrl = offer.optString("apkUrl", "");
  String sha256 = offer.optString("sha256", "");
  long sizeBytes = manifestWholeNumber(offer.opt("sizeBytes"));
  long versionCode = manifestWholeNumber(offer.opt("versionCode"));
  if (apkUrl.length() > 2048 || !AlphaUtil.isSha256Hex(sha256)
    || sizeBytes <= 0 || sizeBytes > LauncherUpdatePolicy.UPDATE_MAX_BYTES || versionCode < 1) {
   throw new IOException("Malformed update offer");
  }
  LauncherUpdatePolicy.requireHttpsUpdateUri(apkUrl);
  return new ParsedOffer(apkUrl, sha256, sizeBytes, versionCode);
 }

 private void requireCurrentUpdateOffer(String manifestSha256, String apkUrl, String sha256, long size, long versionCode, String signer) throws UpdateOfferUnavailable {
  try {
   if (signer == null) throw new UpdateOfferUnavailable("offer-unavailable", null);
   byte[] manifest = readFinalUpdateManifest();
   if (manifest == null) throw new UpdateOfferUnavailable("offer-withdrawn", null);
   if (manifestSha256 != null && !manifestSha256.equals(AlphaUtil.sha256Hex(manifest))) {
    String decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(manifest)).toString();
    throw new UpdateOfferUnavailable("offer-response-changed", decoded);
   }
   JSONTokener parser = new JSONTokener(new String(manifest, StandardCharsets.UTF_8));
   Object document = parser.nextValue();
   if (document instanceof JSONObject && parser.nextClean() == 0) {
    String variant = "launcher";
    JSONObject offer = selectUpdateOffer((JSONObject) document, variant, signer);
    if (offer != null
      && variant.equals(offer.opt("variant")) && signer.equals(offer.opt("signerSha256"))
      && apkUrl.equals(offer.opt("apkUrl")) && sha256.equals(offer.opt("sha256"))
      && manifestNumberEquals(offer.opt("sizeBytes"), size)
      && manifestNumberEquals(offer.opt("versionCode"), versionCode)) return;
   }
  } catch (UpdateOfferUnavailable changed) {
   throw changed;
  } catch (Exception unavailable) {}
  throw new UpdateOfferUnavailable("offer-unavailable", null);
 }

 private static void throwIfDestroyed(BridgeClient bridge) throws IOException {
  if (Thread.currentThread().isInterrupted() || bridge.isDestroyed()) throw new IOException("Update stopped");
 }

 private static void checkForegroundNotDestroyed(BridgeClient bridge) {
  if (bridge.isDestroyed()) Thread.currentThread().interrupt();
 }

 private static void disconnectAsync(HttpsURLConnection connection) {
  if (connection == null) return;
  Thread closer = new Thread(() -> {
   try { connection.disconnect(); }
   catch (RuntimeException ignored) {}
  }, "AlphaUpdateDisconnect");
  closer.setDaemon(true);
  closer.start();
 }
}

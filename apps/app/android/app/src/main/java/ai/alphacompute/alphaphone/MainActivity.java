// spec/app/platform/index.md, "Story: Reach the phone's native capabilities"; spec/app/platform/index.md, "A tap opens what its notice is about only when the phone showed that notice for the account signed in now"; spec/app/shell/index.md, "Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it"; spec/app/startup/instance.md, "Story: Stay one Home"
package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.getcapacitor.Bridge;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebChromeClient;
import com.getcapacitor.CapConfig;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginLoadException;
import com.getcapacitor.PluginManager;
import com.getcapacitor.WebViewListener;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

public class MainActivity extends BridgeActivity {
 private static final String BACK = "window.dispatchEvent(new Event('alpha-back'))";
 private static final String HOME = "window.dispatchEvent(new Event('launcher-home'))";
 private static final String TAG = "AlphaLauncher";
 private static final String HOME_TASK = "alpha.homeTask";
 private static final String FRONT_START = "alpha.frontStart";
 private static final String FRONT_TOKEN = UUID.randomUUID().toString();
 private static final int MAX_UNANSWERED_FRONT_STARTS = 3;
 private static final String WEBVIEW_RECOVERY_PREFS = "alpha_webview_recovery";
 private static final String WEBVIEW_RECOVERY_TOKEN = "last_bounce_token";
 private static final long WEBVIEW_RECOVERY_DELAY_MS = 150L;
 private static final String TEXT_ASK = "ai.alphacompute.alphaphone.TEXT_ASK";
 private static final String TEXT_ASK_NONCE = "alpha.textAsk";
 private static final Object TEXT_ASK_LOCK = new Object();
 private static int nextTextAsk;
 private static OfferedAsk offeringAsk;
 private static volatile WeakReference<MainActivity> livePage = new WeakReference<>(null);
 private static boolean handoffUnavailable;
 private static int unansweredFrontStarts;
 private boolean homeTask;
 private final Object screenshotHost = new Object();
 private boolean handingOff;
 private boolean webViewEnded;
 private NoWebViewScreen webViewFailure;
 private boolean telephonyAdmitted;
 private volatile boolean resumed;
 private volatile boolean windowFocused;
 private volatile boolean tornDown;
 private final AtomicLong composerVisit = new AtomicLong();
 private InsetsState insets;
 private final List<Class<? extends Plugin>> plugins = new ArrayList<>();
 private Bundle pageState;
 private ViewGroup slot;
 private ImageView still;
 private Bitmap kept;
 private boolean restarted;
 private volatile TextAsk textAsk;
 private int closedTextAsk;

 private record TextAsk(int ticket, boolean returnExternally) {}
 private record OfferedAsk(String nonce, TextAsk visit) {}

 /** The launcher's Home window, which builds and owns the one page, while it lives. */
 static MainActivity live() {
  MainActivity live = livePage.get();
  return live != null && !live.isFinishing() && !live.isDestroyed() ? live : null;
 }

 static boolean isLive() {
  MainActivity live = livePage.get();
  return live != null && !live.isFinishing() && !live.isDestroyed();
 }

 static int liveTaskId() {
  MainActivity live = livePage.get();
  return live != null && !live.isFinishing() && !live.isDestroyed() ? live.getTaskId() : -1;
 }

 static void notifyBillingReturn() {
  notifyPage("window.dispatchEvent(new Event('alpha-billing-return'))");
 }

 static void notifyCredentialRetired() {
  PendingScreenshotHandoff.clear();
  notifyPage(AlphaIpcContract.CREDENTIAL_RETIRED_SCRIPT);
 }

 static void notifyScreenshotIntake() {
  notifyPage("window.dispatchEvent(new Event('alpha-screenshot-intake'))");
 }

 private static void notifyPage(String script) {
  MainActivity target = live();
  if (target == null) return;
  target.runOnUiThread(() -> {
   if (target != live() || target.getBridge() == null) return;
   WebView page = target.getBridge().getWebView();
   if (page != null) page.evaluateJavascript(script, null);
  });
 }

 /** Launches {@link MainActivity} into a nonce-verified screenshot intake handoff. */
 static boolean openScreenshotIntake(Context source, ArrayList<String> nonces) {
  if (nonces.isEmpty() || nonces.size() > PendingScreenshotHandoff.MAX_IMAGES) return false;
  MainActivity live = AlphaPage.launcher();
  Intent target = (live != null && live.isViewTask()
    ? new Intent().setComponent(live.getComponentName()).setData(live.getIntent().getData()).addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
    : new Intent(source, MainActivity.class))
    .setAction(PendingScreenshotHandoff.ACTION_INTERNAL_INTAKE)
    .putStringArrayListExtra(PendingScreenshotHandoff.EXTRA_INTERNAL_NONCE, nonces)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
  try {
   source.startActivity(target);
   return true;
  } catch (RuntimeException unavailable) {
   return false;
  }
 }

 private boolean receiveScreenshotIntake(Intent intent) {
  if (intent == null || !PendingScreenshotHandoff.ACTION_INTERNAL_INTAKE.equals(intent.getAction())) return false;
  try {
   var nonces = intent.getStringArrayListExtra(PendingScreenshotHandoff.EXTRA_INTERNAL_NONCE);
   if (nonces == null || nonces.size() > PendingScreenshotHandoff.MAX_IMAGES) return true;
   if (!AlphaAssistActivity.unlocked(this)) nonces.forEach(PendingScreenshotHandoff::clearIfNonce);
   else {
    boolean ready = false;
    for (String nonce : nonces) ready |= PendingScreenshotHandoff.verifyNonce(nonce, screenshotHost);
    if (ready) notifyScreenshotIntake();
   }
  } catch (RuntimeException foreignExtras) {
   return true;
  }
  return true;
 }

 /** Launches {@link MainActivity} into a nonce-verified Text Ask Alpha visit. */
 public static boolean openTextAsk(Context source) {
  if (source == null) return false;
  MainActivity live = AlphaPage.launcher();
  boolean alreadyVisible = live != null && !live.isFinishing() && !live.isDestroyed()
    && live.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED);
  OfferedAsk offer;
  synchronized (TEXT_ASK_LOCK) {
   int ticket = ++nextTextAsk;
   if (ticket <= 0) return false;
   offer = new OfferedAsk(UUID.randomUUID().toString(), new TextAsk(ticket, !alreadyVisible));
   offeringAsk = offer;
  }
  Intent target = (live != null && live.isViewTask()
    ? new Intent().setComponent(live.getComponentName()).setData(live.getIntent().getData()).addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
    : new Intent(source, MainActivity.class)).setAction(TEXT_ASK)
    .putExtra(TEXT_ASK_NONCE, offer.nonce()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
  try {
   source.startActivity(target);
   return true;
  } catch (RuntimeException unavailable) {
   synchronized (TEXT_ASK_LOCK) {
    if (offeringAsk == offer) offeringAsk = null;
   }
   return false;
  }
 }

 static boolean hasPendingTextAskOffer(String nonce) {
  synchronized (TEXT_ASK_LOCK) {
   return offeringAsk != null && offeringAsk.nonce().equals(nonce);
  }
 }

 static void clearPendingTextAskOfferForTest() {
  synchronized (TEXT_ASK_LOCK) {
   offeringAsk = null;
  }
 }

 private boolean receiveTextAsk(Intent intent) {
  if (intent == null || !TEXT_ASK.equals(intent.getAction())) return false;
  OfferedAsk offered;
  try {
   String nonce = intent.getStringExtra(TEXT_ASK_NONCE);
   synchronized (TEXT_ASK_LOCK) {
    if (offeringAsk == null || !offeringAsk.nonce().equals(nonce)) return true;
    offered = offeringAsk;
    offeringAsk = null;
   }
   if (AlphaAssistActivity.unlocked(this) && textAsk == null) {
    composerVisit.incrementAndGet();
    textAsk = offered.visit();
   }
   if (textAsk != null && getBridge() != null) getBridge().triggerWindowJSEvent("alpha-text-ask");
  } catch (RuntimeException foreignExtras) { return true; }
  return true;
 }

 int textAskTicket() {
  return AlphaAssistActivity.unlocked(this) && hasWindowFocus() && !isFinishing() && !isDestroyed()
    ? assistantVisit() : 0;
 }

 boolean closeTextAsk(int ticket) {
  if (ticket <= 0) return false;
  if (textAsk == null) return ticket == closedTextAsk;
  if (ticket != textAskTicket()) return false;
  composerVisit.incrementAndGet();
  if (textAsk.returnExternally() && !moveTaskToBack(true)) return false;
  closedTextAsk = ticket;
  textAsk = null;
  wakeSmsDraft();
  return true;
 }

 private boolean receiveSmsDraft(Intent intent) {
  if (intent == null || !SmsDraftOpenRequest.ACTION.equals(intent.getAction())) return false;
  if (AlphaImageCapability.verified(this) && AlphaAssistActivity.unlocked(this)) {
   try {
    if (SmsDraftOpenRequest.bind(this, intent.getStringExtra(SmsDraftOpenRequest.TOKEN))) wakeSmsDraft();
   } catch (RuntimeException foreignExtras) { return true; }
  }
  return true;
 }

 private void wakeSmsDraft() {
  if (getBridge() == null || !AlphaDevicePlugin.shareForeground(this) || isAssistantSurface()) return;
  var handle = getBridge().getPlugin("ElizaTelephony");
  if (handle != null && handle.getInstance() instanceof AlphaTelephonyPlugin telephony) telephony.wakeSmsDraft();
 }

 private record InsetsState(int top, int bottom, boolean keyboard) {
  void publish(WebView page) {
   page.evaluateJavascript("(() => { const root = document.documentElement; if (!root) return;"
     + " const detail = { top:" + top + ", bottom:" + bottom + ", keyboard:" + keyboard + " };"
     + " root.style.setProperty('--alpha-native-inset-top', detail.top + 'px');"
     + " root.style.setProperty('--alpha-native-inset-bottom', detail.bottom + 'px');"
     + " root.dataset.alphaNativeKeyboard = String(detail.keyboard);"
     + " window.dispatchEvent(new CustomEvent('alpha-insets', { detail })); })()", null);
  }
 }

 @Override public void onCreate(Bundle state) {
  if (isViewTask()) {
   if (receiveScreenshotIntake(getIntent())) {
    setIntent(new Intent().setComponent(getComponentName()).setData(getIntent().getData()));
   }
   super.onCreate(null);
   holdPageHere();
   return;
  }
  SplashScreen.installSplashScreen(this);
  Intent incoming = getIntent();
  BillingReturn.capture(incoming);
  if (state == null) HostedDigestDelivery.capture(incoming);
  InboxNoticeDelivery.get(this).capture(incoming);
  MainActivity live = livePage.get();
  if (handoffOrRetireLive(incoming)) {
   handingOff = true;
   super.onCreate(null);
   endWebView();
   finishHandoff(live, incoming);
   return;
  }
  AlphaAgentNoticesPlugin.opened(this, incoming);
  if (receiveTextAsk(incoming) || receiveSmsDraft(incoming) || receiveScreenshotIntake(incoming)) setIntent(new Intent(this, MainActivity.class));
  homeTask = state == null ? isHomeTaskStart(getIntent()) : state.getBoolean(HOME_TASK, isHomeTaskStart(getIntent()));
  if (isHome(getIntent())) SmsNoticeOpenRequest.clear();
  captureNavigationOpen(getIntent());
  registerPlugin(AlphaAgentPlugin.class);
  registerPlugin(AlphaSignInPlugin.class);
  registerPlugin(ai.eliza.plugins.signin.ElizaCloudPlugin.class);
  registerPlugin(ai.eliza.plugins.securestore.SecureStorePlugin.class);
  registerPlugin(AlphaSystemPlugin.class);
  registerPlugin(ai.alphacompute.alphaphone.clock.AlphaClockAlertsPlugin.class);
  registerPlugin(ai.alphacompute.alphaphone.slack.AlphaSlackOAuthPlugin.class);
  registerPlugin(AlphaFilesPlugin.class);
  registerPlugin(AlphaSelectedDocumentsPlugin.class);
  registerPlugin(AlphaInboxAttachmentsPlugin.class);
  registerPlugin(AlphaInboxNoticesPlugin.class);
  registerPlugin(AlphaAgentNoticesPlugin.class);
  registerPlugin(AlphaNotesPlugin.class);
  registerPlugin(AlphaAssistantDraftPlugin.class);
  registerPlugin(AlphaNoteDocumentsPlugin.class);
  AlphaNoteRecordingService.offerFromIntent(this, getIntent());
  registerPlugin(ai.eliza.plugins.camera.CameraPlugin.class);
  registerPlugin(AlphaPhotosPlugin.class);
  registerPlugin(AlphaPhotoLibraryPlugin.class);
  registerPlugin(AlphaMediaEnrollmentPlugin.class);
  registerPlugin(AlphaScanPlugin.class);
  registerPlugin(ai.eliza.plugins.location.LocationPlugin.class);
  registerPlugin(AlphaNetworkLocationPlugin.class);
  registerPlugin(AlphaMapsTransportPlugin.class);
  registerPlugin(ai.eliza.plugins.wifi.WiFiPlugin.class);
  registerPlugin(ai.eliza.plugins.passwords.PasswordsPlugin.class);
  registerPlugin(AlphaBrowserPlugin.class);
  registerPlugin(AlphaCalendarPlugin.class);
  registerPlugin(AlphaRemindersPlugin.class);
  registerPlugin(AlphaNotificationsPlugin.class);
  registerPlugin(AlphaHostedDigestDeliveryPlugin.class);
  registerPlugin(AlphaPhotosPermissionsPlugin.class);
  registerPlugin(AlphaResetPlugin.class);
  registerPlugin(AlphaActionJournalPlugin.class);
  registerPlugin(AlphaDevicePlugin.class);
  registerPlugin(AlphaCarrierSetupPlugin.class);
  registerPlugin(AlphaCallStatePlugin.class);
  registerPlugin(AlphaLocalSpeechPlugin.class);
  registerPlugin(AlphaCloudSpeechPlugin.class);
  registerPlugin(ai.alphacompute.alphaphone.ipc.AlphaCorePreferencesPlugin.class);
  registerPlugin(ai.alphacompute.localllm.AlphaLocalLlmPlugin.class);
  registerPlugin(AlphaProviderKeysPlugin.class);
  registerPlugin(ai.alphacompute.alphaphone.overlay.AlphaOverlayHostPlugin.class);
  boolean image = AlphaImageCapability.verified(this);
  telephonyAdmitted = image;
  boolean imageHost = AlphaImageCapabilities.IMAGE.canHost(this);
  if (imageHost) {
   registerPlugin(AlphaTelephonyPlugin.class);
   registerPlugin(AlphaContactsPlugin.class);
   if (image && AlphaSenseAdmission.available(this)) registerPlugin(ai.eliza.plugins.system.SensePlugin.class);
  }
  AlphaLauncher.register(this, imageHost);
  pageState = state;
  config = AlphaDevBuild.config(this);
  bridgeBuilder.setServerPath(AlphaDevBuild.page(this));
  super.onCreate(state);
  WebView page = getBridge() == null ? null : getBridge().getWebView();
  if (page == null) {
   missingWebView();
   return;
  }
  livePage = new WeakReference<>(this);
  refreshImageAdmission(AlphaImageCapability.verified(this));
  WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);
  page.setFilterTouchesWhenObscured(true);
  page.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
  android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(page, false);
  page.setWebChromeClient(new BridgeWebChromeClient(getBridge()) {
   @Override public Bitmap getDefaultVideoPoster() {
    return Bitmap.createBitmap(new int[] { Color.BLACK }, 1, 1, Bitmap.Config.ARGB_8888);
   }
  });
  page.getSettings().setTextZoom(AlphaDevicePlugin.effectiveTextZoom(this, 100));
  getBridge().addWebViewListener(new WebViewListener() {
   @Override public void onPageStarted(WebView page) { composerVisit.incrementAndGet(); }

   @Override public void onPageLoaded(WebView page) {
    MainActivity shown = AlphaPage.launcher();
    if (shown != null) shown.publishInsets();
    signalNavigationOpen();
    if (PendingScreenshotHandoff.hasPending()) notifyScreenshotIntake();
   }
  });
  if (page.getParent() instanceof ViewGroup parent) {
   slot = parent;
   if (AlphaViewTaskActivity.enabled(this)) keepStillOver(parent);
  }
  followWindowInsets();
  followBack();
 }

 /** An app's own task holds no page: it keeps a place for the launcher's one page, and a still for while it is away. */
 private void holdPageHere() {
  WebView unused = findViewById(com.getcapacitor.android.R.id.webview);
  FrameLayout place = new FrameLayout(this);
  setContentView(place);
  if (unused != null) unused.destroy();
  slot = place;
  keepStillOver(place);
  followWindowInsets();
  followBack();
 }

 private void keepStillOver(ViewGroup place) {
  still = new ImageView(this);
  still.setScaleType(ImageView.ScaleType.FIT_XY);
  still.setVisibility(android.view.View.GONE);
  place.addView(still, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
 }

 private void followBack() {
  getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
   @Override public void handleOnBackPressed() {
    var bridge = getBridge();
    WebView view = bridge == null ? null : bridge.getWebView();
    if (view == null) {
     if (isViewTask()) openHome();
     return;
    }
    boolean staysHome = !isViewTask() && holdsHomeRole();
    String script = "(() => { if (document.documentElement?.dataset.alphaCanGoBack === 'true') { "
      + BACK + "; return true; } " + (staysHome ? HOME + "; return true;" : "return false;") + " })()";
    view.evaluateJavascript(script, handled -> {
     if (staysHome || "true".equals(handled) || isFinishing() || isDestroyed()) return;
     if (isViewTask()) AlphaPage.showFront(null);
     else moveTaskToBack(true);
    });
   }
  });
 }

 private void followWindowInsets() {
  if (slot != null) ViewCompat.setOnApplyWindowInsetsListener(slot, AlphaPageInsets::fitKeyboard);
  var decor = getWindow().getDecorView();
  ViewCompat.setOnApplyWindowInsetsListener(decor, (view, incoming) -> {
   var bars = incoming.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
   boolean keyboard = incoming.isVisible(WindowInsetsCompat.Type.ime());
   float density = getResources().getDisplayMetrics().density;
   var measured = new InsetsState(Math.round(bars.top / density), keyboard ? 0 : Math.round(bars.bottom / density), keyboard);
   if (!measured.equals(insets)) {
    insets = measured;
    if (AlphaPage.launcher() == this) publishInsets();
   }
   return ViewCompat.onApplyWindowInsets(view, incoming);
  });
  ViewCompat.requestApplyInsets(decor);
 }

 void publishInsets() {
  var bridge = getBridge();
  WebView page = bridge == null ? null : bridge.getWebView();
  if (insets != null && page != null) insets.publish(page);
 }

 /** The app this window holds the page for, or null for Home. */
 String front() { return null; }

 Bridge ownBridge() { return bridge; }

 ViewGroup pageSlot() { return slot; }

 boolean hasStill() { return kept != null; }

 /** Whether this window keeps a still of the page when the page leaves it: only on a launcher of app tasks. */
 boolean keepsStills() { return still != null; }

 void keepStill(Bitmap shown) {
  if (still == null) {
   shown.recycle();
   return;
  }
  Bitmap was = kept;
  kept = shown;
  still.setImageBitmap(shown);
  if (was != null && was != shown) was.recycle();
 }

 /** Shows the still over the page's place, or takes it away and lets its bitmap go once the page is back. */
 void showStill(boolean shown) {
  if (still == null) return;
  if (shown && kept != null) {
   still.setVisibility(android.view.View.VISIBLE);
   still.bringToFront();
   return;
  }
  still.setVisibility(android.view.View.GONE);
  if (shown) return;
  still.setImageDrawable(null);
  if (kept != null) kept.recycle();
  kept = null;
 }

 boolean restarted() {
  boolean was = restarted;
  restarted = false;
  return was;
 }

 /**
  * Brings Home's window forward with no transition and no news of a Home press: the page already shows Home. Home that
  * holds the phone's HOME role is reached as Android's Home, so the start lands on it rather than beside it.
  */
 boolean openHome() {
  MainActivity live = live();
  if (live != null && !live.homeTask && moveOwnTaskToFront(live.getTaskId())) return true;
  boolean asHome = live != null ? live.homeTask : holdsHomeRole();
  Intent home = (asHome ? new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(getPackageName()) : new Intent(this, MainActivity.class))
    .putExtra(FRONT_START, FRONT_TOKEN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
  try {
   startActivity(home, ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
   return true;
  } catch (RuntimeException unavailable) {
   Log.w(TAG, "Home could not be brought forward", unavailable);
   return false;
  }
 }

 @Override public Bridge getBridge() {
  if (bridge != null || !isViewTask()) return bridge;
  MainActivity owner = live();
  return owner == null ? null : owner.bridge;
 }

 @Override public void registerPlugin(Class<? extends Plugin> plugin) {
  plugins.add(plugin);
 }

 private boolean hostsPage() { return !handingOff && (bridge != null || isViewTask()); }

 private void quietly(Runnable lifecycle) {
  Bridge own = bridge;
  bridge = null;
  try {
   lifecycle.run();
  } finally {
   bridge = own;
  }
 }

 @Override public void onStart() {
  quietly(super::onStart);
  if (hostsPage()) AlphaPage.hostStarted(this);
 }

 @Override public void onRestart() {
  restarted = true;
  quietly(super::onRestart);
 }

 @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
  if (AlphaResults.REGISTRY.dispatchResult(requestCode, resultCode, data)) return;
  if (isViewTask()) getActivityResultRegistry().dispatchResult(requestCode, resultCode, data);
  else super.onActivityResult(requestCode, resultCode, data);
 }

 @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grants) {
  if (AlphaResults.REGISTRY.permissionsAnswered(requestCode, permissions, grants)) return;
  if (isViewTask()) getActivityResultRegistry().dispatchResult(requestCode, RESULT_OK, new Intent()
    .putExtra(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSIONS, permissions)
    .putExtra(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSION_GRANT_RESULTS, grants));
  else super.onRequestPermissionsResult(requestCode, permissions, grants);
 }

 @Override protected void load() {
  if (handingOff || isViewTask()) return;
  if (AlphaViewTaskActivity.enabled(this)) borrowablePage();
  WebView page = findViewById(com.getcapacitor.android.R.id.webview);
  if (page != null) page.setFilterTouchesWhenObscured(true);
  if (AlphaImageCapabilities.IMAGE.canHost(this)) {
   if (config == null) config = CapConfig.loadDefault(this);
   if (page != null && config.getServerUrl() == null) {
    AlphaMessagesComposerPort.install(this, page);
   }
  }
  List<Class<? extends Plugin>> all = new ArrayList<>();
  try {
   all.addAll(new PluginManager(getAssets()).loadPluginClasses());
  } catch (PluginLoadException unreadable) {
   Log.e(TAG, "The page's plugins could not be listed", unreadable);
  }
  all.addAll(plugins);
  AlphaResults.REGISTRY.restore(pageState);
  bridge = AlphaPageBridge.create(this, all, config, pageState);
  keepRunning = bridge.shouldKeepRunning();
  onNewIntent(getIntent());
 }

 /**
  * The page of a launcher that shows each app in its own task, built on a context its windows hand on as each takes it,
  * so its dialogs, pickers and popups open in the window in front.
  */
 private void borrowablePage() {
  WebView inflated = findViewById(com.getcapacitor.android.R.id.webview);
  if (inflated == null || !(inflated.getParent() instanceof ViewGroup parent)) return;
  com.getcapacitor.CapacitorWebView borrowable = new com.getcapacitor.CapacitorWebView(new android.content.MutableContextWrapper(this), null);
  borrowable.setId(inflated.getId());
  int at = parent.indexOfChild(inflated);
  ViewGroup.LayoutParams placed = inflated.getLayoutParams();
  parent.removeView(inflated);
  inflated.destroy();
  parent.addView(borrowable, at, placed);
 }

 @Override public void onSaveInstanceState(Bundle state) {
  super.onSaveInstanceState(state);
  state.putBoolean(HOME_TASK, homeTask);
  if (bridge != null) AlphaResults.REGISTRY.save(state);
 }

 void refreshImageAdmission(boolean admitted) {
  if (telephonyAdmitted == admitted) return;
  telephonyAdmitted = admitted;
  if (bridge == null || webViewEnded) return;
  com.getcapacitor.PluginHandle messages = bridge.getPlugin("ElizaTelephony");
  if (messages != null && messages.getInstance() instanceof AlphaTelephonyPlugin plugin) plugin.refreshImageAdmission(admitted);
  AlphaLauncher.refreshImageAdmission(this, admitted);
  bridge.triggerWindowJSEvent("alpha-image-provisioning");
 }

 @Override public void onConfigurationChanged(Configuration newConfig) {
  super.onConfigurationChanged(newConfig);
  if (handingOff || webViewEnded || getBridge() == null) return;
  WebView page = getBridge().getWebView();
  if (page != null) page.getSettings().setTextZoom(AlphaDevicePlugin.effectiveTextZoom(this, 100));
 }

 @Override public void onResume() {
  composerVisit.incrementAndGet();
  quietly(super::onResume);
  resumed = true;
  windowFocused = hasWindowFocus();
  if (webViewFailure != null) webViewFailure.refresh();
  HostedDigestDelivery.refreshNotices();
  InboxNoticeDelivery.get(this).changed();
  if (livePage.get() == this) unansweredFrontStarts = 0;
  if (isViewTask() && live() == null) {
   AlphaPage.wantedBy(front());
   openHome();
  }
  if (hostsPage()) AlphaPage.hostResumed(this);
 }

 @Override public void onPause() {
  resumed = false;
  composerVisit.incrementAndGet();
  quietly(super::onPause);
  if (hostsPage()) AlphaPage.hostPaused(this);
 }

 @Override public void onDestroy() {
  PendingScreenshotHandoff.release(screenshotHost);
  tearDown();
  if (hostsPage()) AlphaPage.hostDestroyed(this);
  super.onDestroy();
  if (!isViewTask()) endWebView();
 }

 @Override public void onWindowFocusChanged(boolean focused) {
  windowFocused = focused;
  composerVisit.incrementAndGet();
  super.onWindowFocusChanged(focused);
  if (webViewFailure != null) webViewFailure.refresh();
  var bridge = getBridge();
  WebView view = bridge == null ? null : bridge.getWebView();
  if (focused && bridge != null) {
   InboxNoticeDelivery.get(this).changed();
   wakeSmsDraft();
   if (PendingScreenshotHandoff.hasPending()) notifyScreenshotIntake();
   if (view != null) view.evaluateJavascript("window.dispatchEvent(new Event('focus'))", null);
  }
 }

 boolean isForegroundFocused() {
  return resumed && windowFocused && !tornDown && !isFinishing() && !isDestroyed();
 }

 boolean isResumedActive() {
  return resumed && !tornDown && !isFinishing() && !isDestroyed();
 }

 private boolean volumeShutter;

 int assistantVisit() {
  TextAsk current = textAsk;
  return current == null ? 0 : current.ticket();
 }

 boolean isAssistantSurface() { return assistantVisit() != 0; }
 long composerVisit() { return composerVisit.get(); }
 PendingScreenshotHandoff.Window screenshotWindow() {
  return new PendingScreenshotHandoff.Window(screenshotHost, composerVisit());
 }

 void setVolumeShutter(boolean enabled) { volumeShutter = enabled; }

 @Override public void onStop() {
  volumeShutter = false;
  SmsDraftOpenRequest.retire(this);
  quietly(super::onStop);
  if (hostsPage()) AlphaPage.hostStopped(this);
 }

 @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
  int key = event.getKeyCode();
  var bridge = getBridge();
  WebView view = bridge == null ? null : bridge.getWebView();
  if (volumeShutter && (key == android.view.KeyEvent.KEYCODE_VOLUME_UP || key == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) && view != null) {
   if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0)
    view.evaluateJavascript("window.dispatchEvent(new Event('alpha:volume-shutter'))", null);
   return true;
  }
  return super.dispatchKeyEvent(event);
 }

 @Override protected void onNewIntent(Intent intent) {
  if (isViewTask()) {
   if (receiveScreenshotIntake(intent)) return;
   super.onNewIntent(intent);
   receiveTextAsk(intent);
   return;
  }
  AlphaAgentNoticesPlugin.opened(this, intent);
  if (receiveTextAsk(intent) || receiveSmsDraft(intent) || receiveScreenshotIntake(intent)) {
   if (webViewFailure != null) webViewFailure.refresh();
   return;
  }
  if (BillingReturn.capture(intent) && getBridge() != null) {
   WebView billingView = getBridge().getWebView();
   if (billingView != null) billingView.evaluateJavascript("window.dispatchEvent(new Event('alpha-billing-return'))", null);
  }
  HostedDigestDelivery.capture(intent);
  InboxNoticeDelivery.get(this).capture(intent);
  if (isFrontStart(intent)) {
   if (!handingOff && livePage.get() == this) unansweredFrontStarts = 0;
   return;
  }
  boolean home = isHome(intent);
  if (home) {
   composerVisit.incrementAndGet();
   textAsk = null;
   if (webViewFailure != null) webViewFailure.refresh();
   SmsDraftOpenRequest.retire(this);
   SmsNoticeOpenRequest.clear();
  }
  boolean openMaps = captureNavigationOpen(intent);
  super.onNewIntent(intent);
  if (openMaps) signalNavigationOpen();
  var bridge = getBridge();
  WebView view = bridge == null ? null : bridge.getWebView();
  if (view != null && home) view.evaluateJavascript(HOME, null);
 }

 private static boolean isHome(Intent intent) {
  return intent != null && Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_HOME);
 }

 private boolean captureNavigationOpen(Intent intent) {
  if (isAssistantSurface() || intent == null || isFrontStart(intent)) return false;
  if (isHome(intent)) AlphaNavigationService.clearShowMaps();
  return AlphaNavigationService.offerFromIntent(intent);
 }

 private void signalNavigationOpen() {
  if (getBridge() != null && getBridge().getWebView() != null && !isAssistantSurface()) {
   getBridge().getWebView().evaluateJavascript("window.dispatchEvent(new Event('alpha:maps-open'))", null);
  }
 }

 static boolean isHomeTaskStart(Intent intent) {
  if (!isHome(intent) || intent.getData() != null || intent.getType() != null) return false;
  Set<String> categories = intent.getCategories();
  if (categories == null) return false;
  for (String category : categories) {
   if (!Intent.CATEGORY_HOME.equals(category) && !Intent.CATEGORY_DEFAULT.equals(category)) return false;
  }
  return true;
 }

 /** Whether this page is one app held in a task of its own rather than the launcher's Home. */
 boolean isViewTask() { return false; }

 private boolean holdsHomeRole() {
  try {
   RoleManager roles = getSystemService(RoleManager.class);
   return roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME) ? roles.isRoleHeld(RoleManager.ROLE_HOME) : homeTask;
  } catch (RuntimeException unavailable) {
   Log.w(TAG, "HOME role unavailable", unavailable);
   return homeTask;
  }
 }

 private static boolean isFrontStart(Intent intent) {
  if (intent == null) return false;
  try {
   return FRONT_TOKEN.equals(intent.getStringExtra(FRONT_START));
  } catch (RuntimeException foreignExtras) {
   return false;
  }
 }

 void endWebView() {
  if (webViewEnded) return;
  WebView page = getBridge() != null ? getBridge().getWebView() : null;
  if (page == null) page = findViewById(com.getcapacitor.android.R.id.webview);
  if (page == null) return;
  webViewEnded = true;
  if (bridge instanceof AlphaPageBridge ending) {
   ending.release();
   AlphaPage.pageEnded();
  }
  page.stopLoading();
  if (page.getParent() instanceof ViewGroup parent) parent.removeView(page);
  page.destroy();
 }

 private void tearDown() {
  resumed = false;
  windowFocused = false;
  tornDown = true;
  composerVisit.incrementAndGet();
  SmsDraftOpenRequest.retire(this);
  if (livePage.get() == this) livePage.clear();
 }

 void retireForTakeover() {
  tearDown();
  endWebView();
  if (!isFinishing() && !isDestroyed()) {
   if (homeTask) finish();
   else finishAndRemoveTask();
  }
 }

 // spec/app/startup/instance.md, "A start reaches the page in its task, builds the first page, or hands itself to the owner"; spec/app/startup/instance.md, "When Android refuses to bring the owner forward, a page is built in the task of the start that asked, and the starts handed to the owner go with it"; spec/app/startup/instance.md, "Trust in handing off does not come back while Alpha runs"
 boolean handoffOrRetireLive(Intent incoming) {
  MainActivity live = livePage.get();
  boolean frontStart = isFrontStart(incoming);
  if (frontStart) incoming.removeExtra(FRONT_START);
  if (live == null || live == this) return false;
  if (!live.isFinishing() && !live.isDestroyed() && tryHandoff(live, incoming, frontStart)) {
   return true;
  }
  unansweredFrontStarts = 0;
  live.retireForTakeover();
  return false;
 }

 private boolean tryHandoff(MainActivity live, Intent request, boolean frontStart) {
  if (frontStart) {
   handoffUnavailable = true;
   return false;
  }
  if (handoffUnavailable) return false;
  boolean sameTask = isSameTask(live);
  if (sameTask) {
   if (request != null) live.onNewIntent(new Intent(request));
   return true;
  }
  if (unansweredFrontStarts + 1 >= MAX_UNANSWERED_FRONT_STARTS || !bringToFront(live)) {
   handoffUnavailable = true;
   return false;
  }
  if (request != null) live.onNewIntent(new Intent(request));
  if (live.resumed) unansweredFrontStarts = 0;
  else unansweredFrontStarts++;
  return true;
 }

 boolean isSameTask(MainActivity live) {
  int currentTask = getTaskId();
  return currentTask != -1 && currentTask == live.getTaskId();
 }

 private void finishHandoff(MainActivity live, Intent request) {
  boolean sameTask = live != null && isSameTask(live);
  if (sameTask || isHome(request)) finish();
  else finishAndRemoveTask();
  overridePendingTransition(0, 0);
 }

 boolean bringToFront(MainActivity live) {
  if (!live.homeTask && moveOwnTaskToFront(live.getTaskId())) return true;
  Intent front = live.homeTask
    ? new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(getPackageName())
    : new Intent(this, MainActivity.class);
  front.putExtra(FRONT_START, FRONT_TOKEN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
  try {
   startActivity(front);
   return true;
  } catch (RuntimeException unavailable) {
   Log.w(TAG, "Live launcher task could not be started", unavailable);
   return false;
  }
 }

 private boolean moveOwnTaskToFront(int taskId) {
  try {
   ActivityManager manager = getSystemService(ActivityManager.class);
   if (manager == null || taskId == -1) return false;
   for (ActivityManager.AppTask task : manager.getAppTasks()) {
    if (task.getTaskInfo().taskId != taskId) continue;
    task.moveToFront();
    return true;
   }
  } catch (RuntimeException unavailable) {
   Log.w(TAG, "Live launcher task could not be raised", unavailable);
  }
  return false;
 }

 void missingWebView() {
  if (isFinishing() || isDestroyed() || webViewFailure != null) return;
  try {
   if (recoverStaleWebViewIfInstalled()) return;
  } catch (RuntimeException unavailable) {
   Log.w(TAG, "WebView restart unavailable");
  }
  showWebViewFailure();
 }

 void showWebViewFailure() {
  if (isFinishing() || isDestroyed() || webViewFailure != null) return;
  webViewFailure = new NoWebViewScreen(this);
  setContentView(webViewFailure);
  try {
   ai.eliza.plugins.system.crash.CrashLog.recordRenderer(this, "startup", "WebViewUnavailable");
  } catch (Exception unavailable) {
   Log.w(TAG, "WebView failure could not be recorded");
  }
 }

 /**
  * After a live PackageInstaller self-replace of the active HOME launcher, Android can relaunch
  * MainActivity before ResourcesManager refreshes shared-library asset paths for WebView, leaving
  * Capacitor on no_webview with bridge == null. When a valid WebView provider is installed, allow
  * at most one durable cold process bounce per app/WebView package-update tuple.
  */
 boolean recoverStaleWebViewIfInstalled() {
  if (isFinishing() || isDestroyed()) return false;
  PackageInfo webView = currentWebViewPackage();
  if (webView == null || webView.packageName == null || webView.packageName.isEmpty()) return false;
  String token = webViewRecoveryToken(webView);
  if (token == null) return false;
  SharedPreferences prefs = webViewRecoveryPrefs();
  if (token.equals(prefs.getString(WEBVIEW_RECOVERY_TOKEN, null))) return false;
  if (!prefs.edit().putString(WEBVIEW_RECOVERY_TOKEN, token).commit()) return false;
  Log.w(TAG, "WebView missing after startup despite installed provider " + webView.packageName + "; restarting process once");
  scheduleWebViewRecoveryRestart();
  return true;
 }

 PackageInfo currentWebViewPackage() {
  try {
   return WebView.getCurrentWebViewPackage();
  } catch (RuntimeException unavailable) {
   Log.w(TAG, "Current WebView package could not be queried", unavailable);
   return null;
  }
 }

 PackageInfo selfPackageInfo() {
  try {
   return getPackageManager().getPackageInfo(getPackageName(), 0);
  } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
   Log.w(TAG, "Launcher package info unavailable for WebView recovery", unavailable);
   return null;
  }
 }

 SharedPreferences webViewRecoveryPrefs() {
  return getSharedPreferences(WEBVIEW_RECOVERY_PREFS, Context.MODE_PRIVATE);
 }

 String webViewRecoveryToken(PackageInfo webView) {
  PackageInfo self = selfPackageInfo();
  if (self == null) return null;
  return self.getLongVersionCode() + ":" + self.lastUpdateTime
    + ":" + webView.packageName + ":" + webView.getLongVersionCode() + ":" + webView.lastUpdateTime;
 }

 void scheduleWebViewRecoveryRestart() {
  new Handler(Looper.getMainLooper()).postDelayed(() -> {
   if (isFinishing() || isDestroyed()) return;
   boolean asHome = holdsHomeRole();
   Intent relaunch = (asHome
     ? new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(getPackageName())
     : new Intent(this, MainActivity.class))
     .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
   try {
    startActivity(relaunch, ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
   } catch (RuntimeException unavailable) {
    Log.w(TAG, "WebView recovery relaunch could not be started", unavailable);
    showWebViewFailure();
    return;
   }
   Process.killProcess(Process.myPid());
  }, WEBVIEW_RECOVERY_DELAY_MS);
 }
}

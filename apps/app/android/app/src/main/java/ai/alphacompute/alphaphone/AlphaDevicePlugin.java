package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.BackgroundReading;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.plugins.system.SystemFacts;
import ai.eliza.plugins.system.SystemSettingsPages;
import ai.eliza.plugins.system.SystemShade;
import android.Manifest;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Device facts, allowlisted settings, explicit bounded text handoffs and verified app self-updates. */
@CapacitorPlugin(name = "AlphaDevice", permissions = {
 @Permission(alias = "camera", strings = {Manifest.permission.CAMERA}),
 @Permission(alias = "notifications", strings = {Manifest.permission.POST_NOTIFICATIONS})
})
public final class AlphaDevicePlugin extends Plugin {
 @PluginMethod public void imageProvisioning(PluginCall call) {
  call.resolve(new JSObject().put("admitted", AlphaImageCapability.verified(getContext())));
 }

 @PluginMethod public void takeBillingReturn(PluginCall call) {
  String session = BillingReturn.take();
  call.resolve(new JSObject().put("session", session == null ? org.json.JSONObject.NULL : session));
 }

 @PluginMethod public void hasPendingScreenshot(PluginCall call) {
  call.resolve(new JSObject().put("pending", PendingScreenshotHandoff.hasPending()));
 }

 private final ThreadPoolExecutor screenshotWorker = new ThreadPoolExecutor(
     0, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1));
 private record ScreenshotAuthority(PendingScreenshotHandoff.Visit visit, String owner, String agent) {}
 private ScreenshotAuthority verifiedScreenshotAuthority;

 private boolean verifyScreenshotAuthority(Context app, ScreenshotAuthority authority) {
  var visit = authority.visit();
  var session = AlphaAgentService.servingSession(app);
  if (session == null || session.epoch() != visit.epoch() || !session.ownerScope().equals(visit.scope())) return false;
  if (authority.equals(verifiedScreenshotAuthority)) return true;
  var pending = AlphaAgentService.requestChecked(AgentService.channel(), visit.epoch(), CallerKind.RENDERER,
      "GET", "/api/client-devices/capabilities", null, java.util.Map.of());
  try {
   var response = pending.get(3, TimeUnit.SECONDS);
   if (response.status() != 200 || response.body() == null || response.body().length > 262144) return false;
   var identity = new org.json.JSONObject(new String(response.body(), java.nio.charset.StandardCharsets.UTF_8));
   if (identity.optInt("protocol") != 1 || !authority.owner().equals(identity.opt("identityId"))
       || !authority.agent().equals(identity.opt("agentId")) || !session.equals(AlphaAgentService.servingSession(app))) return false;
   verifiedScreenshotAuthority = authority;
   return true;
  } catch (InterruptedException interrupted) {
   Thread.currentThread().interrupt();
   return false;
  } catch (Exception unavailable) {
   return false;
  } finally {
   pending.cancel(false);
  }
 }

 private boolean screenshotForeground(MainActivity activity) {
  return activity == AlphaPage.launcher() && activity.getBridge() == getBridge()
      && shareForeground(activity) && AlphaAssistActivity.unlocked(activity);
 }

 private static void screenshotReply(PluginCall call, JSObject screenshot) {
  call.resolve(new JSObject().put("screenshot", screenshot == null ? org.json.JSONObject.NULL : screenshot));
 }

 @PluginMethod public void peekPendingScreenshot(PluginCall call) {
  if (!(getActivity() instanceof MainActivity activity)) {
   screenshotReply(call, null);
   return;
  }
  activity.runOnUiThread(() -> {
   if (!screenshotForeground(activity) || !PendingScreenshotHandoff.hasPending()) {
    screenshotReply(call, null);
    return;
   }
   var visit = PendingScreenshotHandoff.Visit.current(activity);
   var input = call.getData();
   if (visit == null || visit.epoch() <= 0 || !(input.opt("epoch") instanceof Number epoch)
       || epoch.doubleValue() != visit.epoch() || !(input.opt("owner") instanceof String owner) || owner.isBlank()
       || !(input.opt("agent") instanceof String agent) || agent.isBlank()) {
    screenshotReply(call, null);
    return;
   }
   var window = activity.screenshotWindow();
   var screenshot = PendingScreenshotHandoff.peek(visit, window, call.getString("draft"));
   if (screenshot == null) {
    screenshotReply(call, null);
    return;
   }
   try {
    screenshotWorker.execute(() -> {
     JSObject payload;
     try {
      var authority = new ScreenshotAuthority(visit, owner, agent);
      payload = verifyScreenshotAuthority(activity.getApplicationContext(), authority) ? screenshot.toJson() : null;
     } catch (RuntimeException unavailable) {
      payload = null;
     }
     JSObject result = payload;
     activity.runOnUiThread(() -> screenshotReply(call,
         result != null && screenshotForeground(activity) && window.equals(activity.screenshotWindow())
         && visit.equals(PendingScreenshotHandoff.Visit.current(activity))
         && PendingScreenshotHandoff.claim(screenshot, visit, window) ? result : null));
    });
   } catch (RejectedExecutionException unavailable) {
    screenshotReply(call, null);
   }
  });
 }

 @PluginMethod public void acknowledgePendingScreenshot(PluginCall call) {
  if (!(getActivity() instanceof MainActivity activity)) {
   call.resolve(new JSObject().put("acknowledged", false));
   return;
  }
  activity.runOnUiThread(() -> {
   boolean removed = screenshotForeground(activity) && PendingScreenshotHandoff.acknowledge(
       call.getString("id"), PendingScreenshotHandoff.Visit.current(activity), activity.screenshotWindow());
   call.resolve(new JSObject().put("acknowledged", removed));
  });
 }

 @PluginMethod public void textAsk(PluginCall call) {
  if (!(getActivity() instanceof MainActivity activity)) {
   call.resolve(new JSObject().put("ticket", 0));
   return;
  }
  activity.runOnUiThread(() -> call.resolve(new JSObject().put("ticket", activity.textAskTicket())));
 }

 @PluginMethod public void closeTextAsk(PluginCall call) {
  Integer ticket = call.getInt("ticket");
  if (ticket == null || !(getActivity() instanceof MainActivity activity)) {
   call.resolve(new JSObject().put("closed", false));
   return;
  }
  activity.runOnUiThread(() -> call.resolve(new JSObject().put("closed", activity.closeTextAsk(ticket))));
 }

 /** Explicit bounded text handoff; chooser opening never claims a sent message. */
 static String boundedShareText(String text){
  if(text==null||text.isBlank()||text.indexOf('\0')>=0||text.length()>65536)throw new IllegalArgumentException();
  try{java.nio.ByteBuffer bytes=java.nio.charset.StandardCharsets.UTF_8.newEncoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(text));if(bytes.remaining()>65536)throw new IllegalArgumentException();}
  catch(java.nio.charset.CharacterCodingException malformed){throw new IllegalArgumentException();}
  return text;
 }
 static boolean shareForeground(android.app.Activity activity){
  if(activity==null||activity.isFinishing()||activity.isDestroyed())return false;
  if(activity instanceof MainActivity){
   if(!((MainActivity)activity).isForegroundFocused())return false;
  }else if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()){
   if(!activity.hasWindowFocus()||!(activity instanceof androidx.lifecycle.LifecycleOwner)||!((androidx.lifecycle.LifecycleOwner)activity).getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))return false;
  }else{
   return false;
  }
  android.app.KeyguardManager lock=activity.getSystemService(android.app.KeyguardManager.class);
  android.os.UserManager users=activity.getSystemService(android.os.UserManager.class);
  return lock!=null&&users!=null&&!lock.isDeviceLocked()&&users.isUserUnlocked();
 }
 @PluginMethod public void shareText(PluginCall call){
  final String text,title;try{text=boundedShareText(call.getString("text"));title=call.getString("title","");if(title.length()>200||title.chars().anyMatch(c->c<32||c==127))throw new IllegalArgumentException();}catch(Exception invalid){call.reject("Choose valid text of at most 64 KiB.");return;}
  android.app.Activity activity=getActivity();if(activity==null){call.reject("Open and unlock Alpha before sharing.");return;}
  activity.runOnUiThread(()->{if(!shareForeground(activity)){call.reject("Open and unlock Alpha before sharing.");return;}try{
   Intent send=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,text).putExtra(Intent.EXTRA_SUBJECT,title).putExtra(Intent.EXTRA_TITLE,title);
   activity.startActivity(Intent.createChooser(send,"Share externally"));JSObject result=new JSObject();result.put("status","opened");call.resolve(result);
  }catch(RuntimeException unavailable){call.reject("Android sharing is unavailable.");}});
 }
 @PluginMethod public void copyText(PluginCall call){
  final String text;try{text=boundedShareText(call.getString("text"));}catch(Exception invalid){call.reject("Choose valid text of at most 64 KiB.");return;}
  android.app.Activity activity=getActivity();if(activity==null){call.reject("Open and unlock Alpha before copying.");return;}
  activity.runOnUiThread(()->{if(!shareForeground(activity)){call.reject("Open and unlock Alpha before copying.");return;}try{android.content.ClipboardManager clipboard=activity.getSystemService(android.content.ClipboardManager.class);if(clipboard==null)throw new IllegalStateException();clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Alpha text",text));call.resolve();}catch(RuntimeException unavailable){call.reject("Clipboard unavailable.");}});
 }
 static int textScalePercent(Context context){int value=context.getSharedPreferences("alpha-appearance",Context.MODE_PRIVATE).getInt("text-scale-percent",100);return value>=75&&value<=150?value:100;}
 static int effectiveTextZoom(Context context,int percent){float scale=context.getResources().getConfiguration().fontScale;if(!Float.isFinite(scale)||scale<=0)scale=1;return Math.max(1,Math.round(percent*scale));}
 static void applyTextScale(MainActivity activity){
  if(activity==null||activity.getBridge()==null||activity.getBridge().getWebView()==null)return;
  activity.getBridge().getWebView().getSettings().setTextZoom(effectiveTextZoom(activity,textScalePercent(activity)));
 }
 @PluginMethod public void setTextScale(PluginCall call){
  Integer percent=call.getInt("percent");if(percent==null||percent<75||percent>150){call.reject("Text size must be 75 to 150 percent.");return;}
  android.app.Activity current=getActivity();if(!(current instanceof MainActivity)){call.reject("Alpha view is unavailable");return;}
  diagnostics(call,()->{
   if(!getContext().getSharedPreferences("alpha-appearance",Context.MODE_PRIVATE).edit().putInt("text-scale-percent",percent).commit()){call.reject("Text size could not be saved");return;}
   android.app.Activity activity=getActivity();
   if(!(activity instanceof MainActivity)||activity.isFinishing()||activity.isDestroyed()){call.reject("Alpha view is unavailable");return;}
   activity.runOnUiThread(()->{
    com.getcapacitor.Bridge bridge=getBridge();
    if(activity.isFinishing()||activity.isDestroyed()||bridge==null||bridge.getWebView()==null){call.reject("Alpha view is unavailable");return;}
    applyTextScale((MainActivity)activity);JSObject out=new JSObject();out.put("textScalePercent",textScalePercent(getContext()));out.put("effectiveTextZoom",bridge.getWebView().getSettings().getTextZoom());call.resolve(out);
   });
  });
 }
 /** Android's "Time to take action" setting applied to a renderer notice timeout; the base when unset. */
 @PluginMethod public void recommendedTimeout(PluginCall call){
  Integer base=call.getInt("baseMs");if(base==null||base<1||base>600000){call.reject("Base timeout must be 1 to 600000 ms.");return;}
  int timeout=base;
  android.view.accessibility.AccessibilityManager accessibility=getContext().getSystemService(android.view.accessibility.AccessibilityManager.class);
  if(accessibility!=null)timeout=accessibility.getRecommendedTimeoutMillis(base,android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT|android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS);
  JSObject out=new JSObject();out.put("timeoutMs",timeout);call.resolve(out);
 }
 private static final BackgroundReading<JSObject> SETTINGS = new BackgroundReading<>("host-settings");
 private static final BackgroundReading<JSObject> UPDATES = new BackgroundReading<>("update-info");

 @PluginMethod public void snapshot(PluginCall call) {
  readFacts(getContext(), "snapshot", call::resolve, call::reject);
 }

 @PluginMethod public void settingsFacts(PluginCall call) {
  readFacts(getContext(), "settingsFacts", call::resolve, call::reject);
 }

 static void readFacts(Context context, String method, Consumer<? super JSObject> resolve, BiConsumer<String, String> reject) {
  Context app = context.getApplicationContext();
  var pending = switch (method) {
   case "settingsFacts" -> SETTINGS.request(() -> settingsSnapshot(app));
   case "snapshot" -> UPDATES.request(() -> updateSnapshot(app));
   default -> throw new IllegalArgumentException("Unsupported device report");
  };
  pending.thenAccept(report -> {
   if (report == null) reject.accept("Device information is unavailable", "UNAVAILABLE");
   else resolve.accept(report);
  });
 }

 private static JSObject settingsSnapshot(Context context) {
  JSObject out=new JSObject();
  out.put("androidRelease",Build.VERSION.RELEASE);
  out.put("systemUpdaterAvailable", systemUpdaterAvailable(context));
  out.put("fieldUpdaterEligible", FieldSystemUpdate.eligible(context));
  try {
   int boot=Settings.Global.getInt(context.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
   if(boot>=0)out.put("bootCount",boot);
  } catch(RuntimeException unavailable) { out.remove("bootCount"); }
  putSettingsGrants(context,out);
  return out;
 }

 static final String ACTION_SYSTEM_UPDATE_SETTINGS = "android.settings.SYSTEM_UPDATE_SETTINGS";

 /** True only when a system package handles Android's system update screen. */
 static boolean systemUpdaterAvailable(Context context) {
  try {
   return context.getPackageManager().resolveActivity(
    new Intent(ACTION_SYSTEM_UPDATE_SETTINGS), PackageManager.MATCH_SYSTEM_ONLY) != null;
  } catch (RuntimeException unavailable) {
   return false;
  }
 }

 /** Reads or requests exactly one permission from the Access walkthrough. */
 private static String accessPermission(PluginCall call) {
  String permission = call.getString("permission", "");
  return "camera".equals(permission) || "notifications".equals(permission) ? permission : null;
 }

 private PermissionState accessPermissionState(String permission) {
  if ("notifications".equals(permission) && Build.VERSION.SDK_INT < 33) return PermissionState.GRANTED;
  return getPermissionState(permission);
 }

 @PluginMethod public void accessPermissionStatus(PluginCall call) {
  String permission = accessPermission(call);
  if (permission == null) {
   call.reject("Unknown access permission");
   return;
  }
  PermissionState state = accessPermissionState(permission);
  if (state == null) call.reject("Android permission is unavailable");
  else call.resolve(new JSObject().put("state", state.toString()));
 }

 @PluginMethod public void requestAccessPermission(PluginCall call) {
  String permission = accessPermission(call);
  android.app.Activity activity = getActivity();
  if (permission == null || activity == null) {
   call.reject("Android permission is unavailable");
   return;
  }
  activity.runOnUiThread(() -> {
   if (!shareForeground(activity)) {
    call.reject("Open and unlock Alpha before asking for access");
    return;
   }
   PermissionState state = accessPermissionState(permission);
   if (state != PermissionState.PROMPT && state != PermissionState.PROMPT_WITH_RATIONALE) {
    accessPermissionStatus(call);
    return;
   }
   LateLaunch.ask(call, () -> requestPermissionForAlias(permission, call, "accessPermissionAnswered"));
  });
 }

 @Override @PluginMethod public void requestPermissions(PluginCall call) {
  requestAccessPermission(call);
 }

 @PermissionCallback private void accessPermissionAnswered(PluginCall call) {
  accessPermissionStatus(call);
 }

 private static void putSettingsGrants(Context context,JSObject out) {
  JSObject grants=new JSObject();
  boolean fine=context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED;
  boolean coarse=context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED;
  out.put("locationAccess",fine?"precise":coarse?"approximate":"denied");
  grants.put("Microphone",context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED);
  grants.put("Location",fine||coarse);
  grants.put("Camera",context.checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED);
  grants.put("Calendar",context.checkSelfPermission(Manifest.permission.READ_CALENDAR)==PackageManager.PERMISSION_GRANTED);
  out.put("permissions",grants);
 }
 /** Alpha's own build facts, omitted when Android cannot answer. */
 private static JSObject updateSnapshot(Context context){
  JSObject out=new JSObject();
  java.util.Map<String,Object> facts=new java.util.LinkedHashMap<>();
  SystemFacts.fact(facts,"appVersionCode",()->BuildConfig.VERSION_CODE);
  SystemFacts.fact(facts,"appSigner",()->appSigner(context));
  SystemFacts.fact(facts,"appAutomaticUpdates",()->automaticUpdateStatus(context));
  for(java.util.Map.Entry<String,Object> fact:facts.entrySet())out.put(fact.getKey(),fact.getValue());
  return out;
 }
 /** As HOME, an outside screen gets its own task, as stock launchers do, so HOME does not clear it. Never for a result start. */
 public static Intent handOff(Intent intent){return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);}
 @PluginMethod public void passwordProviderStatus(PluginCall call) {
  call.resolve(PasswordProviderSupport.status(getContext()));
 }

 @PluginMethod public void openPasswordProvider(PluginCall call) {
  String action = call.getString("action", "");
  android.app.Activity activity = getActivity();
  if (activity == null) {
    call.reject("Open and unlock Alpha before choosing a password provider.");
    return;
  }
  activity.runOnUiThread(() -> {
    if (!shareForeground(activity)) {
      call.reject("Open and unlock Alpha before choosing a password provider.");
      return;
    }
   try {
    Intent target=PasswordProviderSupport.intent(getContext(),action);
    String destination=Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE.equals(target.getAction())?"provider-picker":"external";
    try { activity.startActivity(handOff(target)); }
    catch(android.content.ActivityNotFoundException missing) {
     if(!"settings".equals(action)||!Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE.equals(target.getAction()))throw missing;
     activity.startActivity(handOff(new Intent(Settings.ACTION_SETTINGS)));destination="system-settings";
    }
    if(Settings.ACTION_SETTINGS.equals(target.getAction()))destination="system-settings";
    JSObject out=new JSObject();out.put("status","opened");out.put("destination",destination);call.resolve(out);
   } catch(RuntimeException unavailable) { call.reject("Password provider setup could not be opened. No provider change is confirmed."); }
  });
 }
 /**
  * Asks Android to open its own notification shade (#416, #417), only
  * while Alpha's window has focus, so a pull or button on visible Home is the only way to reach it.
  * Resolves with {status}: opened, permission-missing, unsupported or not-in-front.
  * Any status but opened leaves the renderer's truthful fallback to show.
  */
 @PluginMethod public void openNotificationShade(PluginCall call){
  android.app.Activity activity=getActivity();
  if(activity==null){JSObject out=new JSObject();out.put("status","not-in-front");call.resolve(out);return;}
  activity.runOnUiThread(()->{
   JSObject out=new JSObject();
   if(activity.isFinishing()||activity.isDestroyed()||!activity.hasWindowFocus())out.put("status",SystemShade.NOT_IN_FRONT);
   else out.put("status",SystemShade.expand(getContext(),true));
   call.resolve(out);
  });
 }
 static String homeRecoveryAction(String route) {
  return switch (route) {
   case "Chooser" -> Settings.ACTION_HOME_SETTINGS;
   case "DefaultApps" -> Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS;
   case "AndroidSettings" -> Settings.ACTION_SETTINGS;
   default -> null;
  };
 }

 static boolean mayRecoverHome(MainActivity home) {
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false;
  try {
   RoleManager roles = home.getSystemService(RoleManager.class);
   return !home.isAssistantSurface() && shareForeground(home) && roles != null
     && roles.isRoleAvailable(RoleManager.ROLE_HOME) && roles.isRoleHeld(RoleManager.ROLE_HOME);
  } catch (RuntimeException unavailable) {
   return false;
  }
 }

 static boolean tryHomeRecovery(MainActivity home, String route) {
  String action = homeRecoveryAction(route);
  if (action == null || !mayRecoverHome(home)) return false;
  try {
   home.startActivity(handOff(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)));
   return true;
  } catch (RuntimeException unavailable) {
   return false;
  }
 }

 @PluginMethod public void openHomeRecovery(PluginCall call) {
  if (!(getActivity() instanceof MainActivity home)) {
   call.reject("Home settings unavailable");
   return;
  }
  String route = call.getString("route", "");
  home.runOnUiThread(() -> {
   if (tryHomeRecovery(home, route)) call.resolve(new JSObject().put("status", "opened"));
   else call.reject("Home settings unavailable");
  });
 }

 @PluginMethod public void openSettings(PluginCall call) {
  String page=call.getString("page","");
  // The explicit Settings-home action is separate from the shared specific-page allowlist.
  if("system".equals(page)){
   android.app.Activity activity=getActivity();
   if(activity==null){call.reject("This Android settings page is unavailable");return;}
   activity.runOnUiThread(()->{
    if(activity.isFinishing()||activity.isDestroyed()){call.reject("This Android settings page is unavailable");return;}
    try{activity.startActivity(handOff(new Intent(Settings.ACTION_SETTINGS)));}
    catch(RuntimeException unavailable){call.reject("This Android settings page is unavailable");return;}
    JSObject out=new JSObject();out.put("status","opened");out.put("page",page);out.put("specific",true);call.resolve(out);
   });
   return;
  }
  if (FieldSystemUpdate.PAGE.equals(page)) {
   android.app.Activity activity = getActivity();
   Intent install = activity == null ? null : FieldSystemUpdate.verifiedIntent(activity);
   if (install == null) { call.reject("This system update offer is unavailable"); return; }
   activity.runOnUiThread(() -> {
    if (!shareForeground(activity)) { call.reject("Open and unlock Alpha first"); return; }
    try { activity.startActivity(install); }
    catch (RuntimeException unavailable) { call.reject("Android could not open the system installer"); return; }
    call.resolve(new JSObject().put("status", "opened").put("page", page).put("specific", true));
   });
   return;
  }
  if("system-update".equals(page)){
   android.app.Activity activity=getActivity();
   if(activity==null){call.reject("This Android settings page is unavailable");return;}
   Intent intent=new Intent(ACTION_SYSTEM_UPDATE_SETTINGS);
   activity.runOnUiThread(()->{
    if(!shareForeground(activity)){call.reject("Open and unlock Alpha first");return;}
    try{
     android.content.pm.ResolveInfo target=getContext().getPackageManager().resolveActivity(intent,PackageManager.MATCH_SYSTEM_ONLY);
     if(target==null||target.activityInfo==null){call.reject("This Android settings page is unavailable");return;}
     intent.setPackage(target.activityInfo.packageName);
     activity.startActivity(handOff(intent));
    }catch(RuntimeException unavailable){call.reject("This Android settings page is unavailable");return;}
    call.resolve(new JSObject().put("status","opened").put("page",page).put("specific",true));
   });
   return;
  }
  if("screen-lock".equals(page)||"all-files".equals(page)){
   android.app.Activity activity=getActivity();
   if(activity==null){call.reject("This Android settings page is unavailable");return;}
   boolean files="all-files".equals(page);
   if(files&&Build.VERSION.SDK_INT<30){call.reject("This Android settings page is unavailable");return;}
   Intent intent=files
     ? new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, android.net.Uri.parse("package:"+getContext().getPackageName()))
     : new Intent(Settings.ACTION_SECURITY_SETTINGS);
   activity.runOnUiThread(()->{
    if(!shareForeground(activity)){call.reject("Open and unlock Alpha first");return;}
    try{activity.startActivity(handOff(intent));}
    catch(RuntimeException unavailable){call.reject("This Android settings page is unavailable");return;}
    call.resolve(new JSObject().put("status","opened").put("page",page).put("specific",files));
   });
   return;
  }
  if(SystemSettingsPages.actions(page)==null){call.reject("Unsupported settings page");return;}
  android.app.Activity activity=getActivity();
  if(activity==null){call.reject("This Android settings page is unavailable");return;}
  activity.runOnUiThread(()->{
   if(activity.isFinishing()||activity.isDestroyed()){call.reject("This Android settings page is unavailable");return;}
   // The shared allowlist (SystemSettingsPages); "specific" is false when only the broader fallback opened.
   int opened=SystemSettingsPages.open(page,getContext().getPackageName(),intent->activity.startActivity(handOff(intent)));
   if(opened<0){call.reject("This Android settings page is unavailable");return;}
   JSObject out=new JSObject();out.put("status","opened");out.put("page",page);out.put("specific",opened==0);call.resolve(out);
  });
 }

 private final java.util.concurrent.ExecutorService diagnosticsWorker=java.util.concurrent.Executors.newSingleThreadExecutor();
 /** Runs problem-log work off the bridge thread; a call that arrives after handleOnDestroy stopped the worker is rejected. */
 private void diagnostics(PluginCall call,Runnable work){
  PluginWorkers.submit(diagnosticsWorker,work,()->call.reject("Problem log is unavailable"));
 }
 /** Non-secret build identity for diagnostics: variant, pin and packaged runtime hashes. */
 @PluginMethod public void diagnosticsFacts(PluginCall call){
  diagnostics(call,()->{
   try{
    JSObject out=new JSObject();
    out.put("appVersion",BuildConfig.VERSION_NAME);out.put("versionCode",BuildConfig.VERSION_CODE);
    out.put("variant","launcher");out.put("buildType",BuildConfig.BUILD_TYPE);
    out.put("testMocks",false);out.put("sdkInt",Build.VERSION.SDK_INT);
    out.put("androidRelease",Build.VERSION.RELEASE);out.put("securityPatch",Build.VERSION.SECURITY_PATCH);
    JSObject hashes=new JSObject();
    for(String asset:new String[]{"agent/alpha-source.json","agent/inventory.json","agent/agent.mjs","agent/workflow-worker/manifest.json","agent/workflow-worker/files.sha256"}){String hash=assetSha256(asset);if(hash!=null)hashes.put(asset,hash);}
    out.put("runtimeHashes",hashes);
    try(java.io.InputStream in=getContext().getAssets().open("agent/alpha-source.json")){
     String base=new org.json.JSONObject(new String(AlphaUtil.readBounded(in,64*1024,null),java.nio.charset.StandardCharsets.UTF_8)).optString("base","");
     if(base.matches("[0-9a-f]{40}"))out.put("upstreamPin",base);
    }catch(Exception notPackaged){/* Developer APKs may omit the packaged runtime. */}
    call.resolve(out);
   }catch(Exception error){call.reject("Diagnostics are unavailable");}
  });
 }
 private String assetSha256(String asset){
  try(java.io.InputStream in=getContext().getAssets().open(asset)){return AlphaUtil.sha256Hex(in);}
  catch(Exception absent){return null;}
 }
 /** User-initiated share of already redacted diagnostics. Android's chooser decides the destination. */
 @PluginMethod public void shareDiagnostics(PluginCall call){
  String text=call.getString("text");
  if(text==null||text.length()>256*1024){call.reject("Diagnostics are too large");return;}
  try{Object parsed=new org.json.JSONTokener(text).nextValue();if(!(parsed instanceof org.json.JSONObject)||!"alpha-diagnostics/v1".equals(((org.json.JSONObject)parsed).optString("format")))throw new IllegalArgumentException();}
  catch(Exception invalid){call.reject("Diagnostics are not valid");return;}
  android.app.Activity activity=getActivity();
  if(activity==null){call.reject("Open and unlock Alpha before sharing.");return;}
  activity.runOnUiThread(()->{
   if(!shareForeground(activity)){call.reject("Open and unlock Alpha before sharing.");return;}
   try{
    Intent send=new Intent(Intent.ACTION_SEND);send.setType("text/plain");send.putExtra(Intent.EXTRA_TEXT,text);send.putExtra(Intent.EXTRA_SUBJECT,"Alpha Phone diagnostics");
    activity.startActivity(Intent.createChooser(send,"Share diagnostics"));JSObject out=new JSObject();out.put("status","opened");call.resolve(out);
   }catch(RuntimeException unavailable){call.reject("Sharing is unavailable");}
  });
 }

 static final String UPDATE_STATUS = LauncherUpdateCoordinator.UPDATE_STATUS;

 static boolean selfUpdateAdmitted(Context context) {
  return LauncherUpdateCoordinator.selfUpdateAdmitted(context);
 }

 static String automaticUpdateStatus(Context context) {
  return LauncherUpdateCoordinator.automaticUpdateStatus(context);
 }

 static String appSigner(Context context) throws Exception {
  return LauncherUpdateCoordinator.appSigner(context);
 }

 /** Headless readback of AlphaCore's update state for brokered suite-app and overlay callers. */
 static JSObject readHeadlessUpdateState(Context context) throws Exception {
  return LauncherUpdateCoordinator.get(context).readHeadlessUpdateState();
 }

 /** Headless update manifest check reusing LauncherUpdateCoordinator's verified HTTPS reader. */
 static JSObject checkForUpdateHeadless(Context context) throws Exception {
  return LauncherUpdateCoordinator.get(context).checkForUpdateHeadless();
 }

 /** Headless OTA installer reusing LauncherUpdateCoordinator's verified staging and commit pipeline. */
 static void installUpdateHeadless(
  Context context,
  org.json.JSONObject options,
  java.util.function.Consumer<org.json.JSONObject> resolve,
  java.util.function.BiConsumer<String, String> reject
 ) {
  LauncherUpdateCoordinator.get(context).installUpdateHeadless(options, resolve, reject);
 }

 /** Headless opener for Android's install-unknown-apps permission page. */
 static JSObject openUpdatePermissionSettingsHeadless(Context context) {
  if (Build.VERSION.SDK_INT < 31) return new JSObject().put("status", "unsupported");
  context.startActivity(handOff(new Intent(
   Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:" + context.getPackageName()))));
  return new JSObject().put("status", "opened");
 }

 private final String updateBridgeId = java.util.UUID.randomUUID().toString();
 private volatile boolean updateDestroyed;
 private LauncherPageReplies updatePage;
 private final LauncherUpdateCoordinator.BridgeClient updateClient = new LauncherUpdateCoordinator.BridgeClient() {
  @Override public String bridgeId() { return updateBridgeId; }
  @Override public void notifyListeners(String event, JSObject data) {
   updatePage.changed();
   getBridge().executeOnMainThread(() -> AlphaDevicePlugin.this.notifyListeners(event, data));
  }
  @Override public android.app.Activity activity() { return getActivity(); }
  @Override public boolean isDestroyed() { return updateDestroyed; }
  @Override public boolean inFront() { return AlphaDevicePlugin.this.inFront(); }
  @Override public boolean automaticUpdateReady() { return AlphaDevicePlugin.this.automaticUpdateReady(); }
  @Override public void openInstallSourceSettings(PluginCall call, JSObject result) { AlphaDevicePlugin.this.openInstallSourceSettings(call, result); }
 };

 private boolean inFront() {
  android.app.Activity activity = getActivity();
  if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
  if (activity instanceof MainActivity) return ((MainActivity) activity).isResumedActive();
  if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) return false;
  return activity instanceof androidx.lifecycle.LifecycleOwner
   && ((androidx.lifecycle.LifecycleOwner) activity).getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED);
 }

 /** A downloaded automatic update may only replace idle, unlocked Home. The image also hosts calls. */
 private boolean automaticUpdateReady() {
  android.app.Activity activity = getActivity();
  if (!(activity instanceof MainActivity) || ((MainActivity) activity).isAssistantSurface() || !shareForeground(activity)) return false;
  try {
   Context context = getContext();
   android.media.AudioManager audio = context.getSystemService(android.media.AudioManager.class);
   if (audio == null || audio.getMode() != android.media.AudioManager.MODE_NORMAL) return false;
   if (!AlphaImageCapability.verified(context)) return true;
   android.telecom.TelecomManager calls = context.getSystemService(android.telecom.TelecomManager.class);
   if (calls == null || !AlphaCallState.canRead(context, calls)) return false;
   @android.annotation.SuppressLint("MissingPermission") boolean inCall = calls.isInCall();
   return !inCall && AlphaCallState.stillCanRead(context, calls);
  } catch (RuntimeException unavailable) {
   return false;
  }
 }

 /** Opens the permission page on an explicit request. Android owns consent and a later snapshot reads it. */
 @PluginMethod public void openUpdatePermissionSettings(PluginCall call) {
  if (Build.VERSION.SDK_INT < 31) {
   call.resolve(new JSObject().put("status", "unsupported"));
   return;
  }
  openInstallSourceSettings(call, new JSObject().put("status", "opened"));
 }

 private void openInstallSourceSettings(PluginCall call, JSObject result) {
  android.app.Activity activity = getActivity();
  if (activity == null) { call.reject("Update unavailable"); return; }
  activity.runOnUiThread(() -> {
   if (activity.isFinishing() || activity.isDestroyed()) { call.reject("Update unavailable"); return; }
   try {
    activity.startActivity(handOff(new Intent(
     Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:" + getContext().getPackageName()))));
   } catch (RuntimeException unavailable) { call.reject("Update unavailable"); return; }
   call.resolve(result);
  });
 }

 @PluginMethod public void activateUpdate(PluginCall call) {
  updatePage.call(call, true, reply -> LauncherUpdateCoordinator.get(getContext()).activateUpdate(updateClient, reply));
 }

 @PluginMethod public void updateState(PluginCall call) {
  updatePage.call(call, false, reply -> LauncherUpdateCoordinator.get(getContext()).updateState(updateClient, diagnosticsWorker, reply));
 }

 @PluginMethod public void continueUpdate(PluginCall call) {
  LauncherUpdateCoordinator.get(getContext()).continueUpdate(updateClient, call);
 }

 @PluginMethod public void checkForUpdate(PluginCall call) {
  LauncherUpdateCoordinator.get(getContext()).checkForUpdate(call);
 }

 @PluginMethod public void installUpdate(PluginCall call) {
  LauncherUpdateCoordinator.get(getContext()).installUpdate(updateClient, call);
 }

 @Override public void load() {
  super.load();
  updateDestroyed = false;
  LauncherUpdateCoordinator coordinator = LauncherUpdateCoordinator.get(getContext());
  updatePage = new LauncherPageReplies(getBridge(), () -> coordinator.documentChanged(updateClient));
  getBridge().addWebViewListener(updatePage);
  coordinator.registerBridge(updateClient);
 }

 @Override protected void handleOnResume() {
  super.handleOnResume();
  LauncherUpdateCoordinator.get(getContext()).onBridgeResume(updateClient);
 }

 @Override protected void handleOnDestroy() {
  updateDestroyed = true;
  getBridge().removeWebViewListener(updatePage);
  updatePage.closed();
  LauncherUpdateCoordinator.get(getContext()).retireBridge(updateClient);
  screenshotWorker.shutdownNow();
  diagnosticsWorker.shutdown();
  super.handleOnDestroy();
 }

 /** Camera's volume-key shutter: while on, MainActivity takes the volume keys as Camera's shutter. */
 @PluginMethod public void setVolumeShutter(PluginCall call){
  Boolean enabled=call.getBoolean("enabled");if(enabled==null){call.reject("Choose on or off.");return;}
  android.app.Activity activity=getActivity();if(!(activity instanceof MainActivity)){call.reject("Alpha view is unavailable");return;}
  activity.runOnUiThread(()->{((MainActivity)activity).setVolumeShutter(enabled);call.resolve();});
 }
 /** Status and navigation icon colors follow Alpha's drawn theme, not only Android's night mode. */
 @PluginMethod public void setSystemBarAppearance(PluginCall call){
  Boolean dark=call.getBoolean("dark");if(dark==null){call.reject("Choose light or dark.");return;}
  android.app.Activity activity=getActivity();if(activity==null){call.reject("Alpha view is unavailable");return;}
  activity.runOnUiThread(()->{
   if(activity.isFinishing()||activity.isDestroyed()){call.reject("Alpha view is unavailable");return;}
   AlphaPage.barsDark(dark);
   AlphaPage.applyBars(activity);call.resolve();
  });
 }
 /** The Google consent the agent launches with from now on (AlphaAgentService), as the owner's Settings last read or saved it. */
 @PluginMethod public void setAgentGoogleConsent(PluginCall call){
  try{if(AlphaAgentService.keepGoogleChoices(getContext(),call.getData()))call.resolve();else call.reject("Agent consent could not be saved");}
  catch(IllegalArgumentException invalid){call.reject("Choose Gmail, Calendar and Drive permissions.");}
  catch(IllegalStateException unconfigured){call.reject("The agent service is not configured");}
 }
 /** Touch feedback for a renderer control (AlphaHaptics). Android skips it when the owner turned touch feedback off. */
 @PluginMethod public void haptic(PluginCall call){
  int feedback=AlphaHaptics.constant(call.getString("kind"),Build.VERSION.SDK_INT);if(feedback<0){call.reject("Unknown feedback");return;}
  android.app.Activity activity=getActivity();if(activity==null||getBridge()==null){call.reject("Alpha view is unavailable");return;}
  activity.runOnUiThread(()->{
   com.getcapacitor.Bridge bridge=getBridge();
   android.view.View view=bridge==null?null:bridge.getWebView();
   if(view==null||activity.isFinishing()||activity.isDestroyed()){call.reject("Alpha view is unavailable");return;}
   JSObject result=new JSObject();result.put("performed",view.performHapticFeedback(feedback));call.resolve(result);
  });
 }

 @PluginMethod public void openAlphaOverlay(PluginCall call){
  String entrySource=call.getString("entrySource","app");
  String initialQuery=call.getString("initialQuery");
  boolean startVoice=Boolean.TRUE.equals(call.getBoolean("startVoice",false));
  boolean opened=ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionService.showOverlay(getContext(),entrySource,initialQuery,startVoice);
  call.resolve(new JSObject().put("opened",opened));
 }

 @PluginMethod public void launchSiblingApp(PluginCall call){
  String target=call.getString("targetPackage",call.getString("view",""));
  String uri=call.getString("uri");
  String extrasJson=call.getString("extrasJson");
  boolean launched=AlphaCorePluginDispatch.launchSiblingApp(getContext(),ai.alphacompute.alphaphone.ipc.AlphaSuitePolicyLoader.load(getContext()),target,uri,extrasJson);
  call.resolve(new JSObject().put("launched",launched));
 }

 /** The page's plugin of `bridge`, which tells the page what its window holds. */
 static AlphaDevicePlugin of(com.getcapacitor.Bridge bridge){
  var handle=bridge==null?null:bridge.getPlugin("AlphaDevice");
  return handle!=null&&handle.getInstance() instanceof AlphaDevicePlugin device?device:null;
 }

 void frontChanged(String front,int ticket){
  JSObject change=new JSObject().put("ticket",ticket);
  if(front!=null)change.put("view",front);
  notifyListeners("frontChanged",change);
 }

 @PluginMethod public void showFront(PluginCall call){
  String view=call.getString("view");
  new android.os.Handler(android.os.Looper.getMainLooper()).post(()->{AlphaPage.showFront(view);call.resolve();});
 }

 @PluginMethod public void frontDrawn(PluginCall call){
  int ticket=call.getInt("ticket",0);
  new android.os.Handler(android.os.Looper.getMainLooper()).post(()->{AlphaPage.frontDrawn(ticket);call.resolve();});
 }

 @PluginMethod public void currentFront(PluginCall call){
  new android.os.Handler(android.os.Looper.getMainLooper()).post(()->AlphaPage.currentFront((view,ticket)->{
   JSObject out=new JSObject().put("ticket",ticket);
   if(view!=null)out.put("view",view);
   call.resolve(out);
  }));
 }

 @PluginMethod public void finishTask(PluginCall call){
  android.app.Activity activity=getActivity();
  if(activity!=null&&!activity.isFinishing()&&!activity.isDestroyed()){
   activity.runOnUiThread(()->activity.moveTaskToBack(true));
  }
  call.resolve();
 }
}

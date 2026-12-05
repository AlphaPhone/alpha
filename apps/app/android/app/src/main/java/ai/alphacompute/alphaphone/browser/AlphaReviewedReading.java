package ai.alphacompute.alphaphone.browser;

import ai.eliza.plugins.browsersurface.BrowserPageReading;
import ai.eliza.plugins.browsersurface.BrowserReadingWorld;
import android.webkit.WebView;
import android.widget.ScrollView;
import android.widget.TextView;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * One foreground, immutable page excerpt for Alpha's Browser: Read aloud and Ask about page. No
 * remote-page bridge: the text comes from the tab's {@link BrowserReadingWorld}. An excerpt for a
 * question, or for speech that leaves the phone, is shown in full in Alpha's review sheet before
 * the owner releases it; on-device speech is released without a review, since nothing leaves the
 * phone. Speech is bound to one route, owner and session, and a single speech request consumes it
 * once.
 *
 * <p>The sensitive-address refusal, the extraction script and the reject codes are the shared
 * {@link BrowserPageReading} policy. The heuristic is not a credential detector: a blocked page has
 * no bypass. Refusals keep the shared sentences, which Alpha's renderer words for the screen.
 */
public final class AlphaReviewedReading {
 /** Bridges the review sheet and active reading control to Alpha's React bottom sheet. */
 public interface OverlayBridge {
  boolean available();
  void showReview(String requestId, boolean question, String source, String voiceOrigin, String text, boolean truncated);
  void showSpeaking(String requestId, boolean onDevice);
  void hide(String requestId);
 }

 private final android.app.Activity activity;
 private final Consumer<String> cancelSpeech;
 private final boolean allowLoopback;
 private final OverlayBridge overlayBridge;
 private final android.os.Handler timeoutHandler = new android.os.Handler(android.os.Looper.getMainLooper());
 private Runnable pendingTimeout;
 private AlphaBottomSheet dialog;
 private PluginCall pending;
 private BooleanSupplier current;
 private String binding, token, text, requestId, tabId, overlayRequestId;
 private long generation, reviewGeneration, expires;
 private boolean approved, reviewQuestion;

 /**
  * @param cancelSpeech stops Alpha's speech request with the given id when reading is cancelled
  * @param allowLoopback development builds only: a plain-http loopback speech origin is accepted
  */
 public AlphaReviewedReading(android.app.Activity activity, Consumer<String> cancelSpeech, boolean allowLoopback) {
  this(activity, cancelSpeech, allowLoopback, null);
 }

 /**
  * @param cancelSpeech stops Alpha's speech request with the given id when reading is cancelled
  * @param allowLoopback development builds only: a plain-http loopback speech origin is accepted
  * @param overlayBridge optional React bottom-sheet bridge; falls back to {@link AlphaBottomSheet}
  */
 public AlphaReviewedReading(
     android.app.Activity activity,
     Consumer<String> cancelSpeech,
     boolean allowLoopback,
     OverlayBridge overlayBridge) {
  this.activity = activity;
  this.cancelSpeech = cancelSpeech;
  this.allowLoopback = allowLoopback;
  this.overlayBridge = overlayBridge;
 }

 /** The speech route, owner and session a reading is bound to, or an exception when invalid. */
 String binding(PluginCall call) throws Exception {
  String origin = call.getString("origin"), owner = call.getString("ownerId"), session = call.getString("sessionId");
  Long expires = call.getLong("expiresAt");
  if ("device".equals(call.getString("execution"))) {
   if (origin != null || owner == null || owner.isBlank() || owner.length() > 256 || session == null || session.isBlank() || session.length() > 256 || expires == null || expires <= System.currentTimeMillis() || expires > System.currentTimeMillis() + 120000) throw new IllegalArgumentException();
   return new JSONObject().put("execution", "device").put("owner", owner).put("session", session).put("expires", expires).toString();
  }
  if (origin == null || origin.length() > 2048 || owner == null || owner.isBlank() || owner.length() > 256 || session == null || session.isBlank() || session.length() > 256 || expires == null || expires <= System.currentTimeMillis()) throw new IllegalArgumentException();
  java.net.URI uri = new java.net.URI(origin);
  boolean local = allowLoopback && "http".equals(uri.getScheme()) && java.util.Set.of("127.0.0.1", "10.0.2.2").contains(uri.getHost());
  if (uri.getHost() == null || (!"https".equals(uri.getScheme()) && !local) || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null || !"".equals(uri.getRawPath())) throw new IllegalArgumentException();
  return new JSONObject().put("origin", origin).put("owner", owner).put("session", session).put("expires", expires).toString();
 }

 public void review(PluginCall call, String tab, WebView web, BrowserReadingWorld world, BooleanSupplier stillCurrent) {
  review(call, tab, web, world, stillCurrent, false);
 }

 public void reviewQuestion(PluginCall call, String tab, WebView web, BrowserReadingWorld world, BooleanSupplier stillCurrent) {
  review(call, tab, web, world, stillCurrent, true);
 }

 /**
  * Stable reject codes, so the renderer never parses message text (J05). A missing isolated world
  * may fall back to a pasted excerpt; a sensitive page never may.
  */
 private static final String ISOLATED_MESSAGE = "Isolated page reading is unavailable. Update Android System WebView, then reload this page.";
 public static final String READING_CANCELLED = "reading-cancelled";

 private void review(PluginCall call, String tab, WebView web, BrowserReadingWorld world, BooleanSupplier stillCurrent, boolean question) {
  cancel();
  final long expected = generation;
  tabId = tab;
  boolean isolated = world != null && world.available();
  if (!isolated && web == null) { call.reject(BrowserPageReading.UNSUPPORTED_MESSAGE, BrowserPageReading.READING_UNSUPPORTED); return; }
  try { if (!question) binding = binding(call); } catch (Exception error) { call.reject("Select an available speech route before reading"); return; }
  if (BrowserPageReading.sensitiveUrl(web.getUrl())) { call.reject("Reading unavailable on a sensitive or unverified page", BrowserPageReading.SENSITIVE_PAGE); return; }
  if (isolated && !world.ready()) { call.reject("This page is not ready for private reading. Reload this page, then try again.", BrowserPageReading.READING_NOT_READY); return; }
  current = stillCurrent;
  pending = call;
  expires = System.currentTimeMillis() + 120000;
  scheduleTimeout(expected, 120000);
  Consumer<String> onEncoded = encoded -> {
   if (expected != generation) return;
   try {
    if (!current.getAsBoolean()) throw new IllegalStateException();
    Object decoded = new JSONTokener(encoded).nextValue();
    if (!(decoded instanceof JSONObject)) throw new IllegalStateException();
    JSONObject result = (JSONObject) decoded;
    if (result.optBoolean("blocked")) {
     PluginCall rejected = pending;
     pending = null;
     cancel();
     rejected.reject("Reading unavailable on a sensitive or ambiguous page", BrowserPageReading.SENSITIVE_PAGE);
     return;
    }
    String extracted = result.getString("text");
    if (extracted.isBlank() || extracted.length() > BrowserPageReading.MAX_EXCERPT) throw new IllegalStateException();
    text = extracted;
    token = UUID.randomUUID().toString();
    String source = android.net.Uri.parse(web.getUrl()).getHost();
    if (!question && "device".equals(call.getString("execution"))) {
     if (!valid()) throw new IllegalStateException();
     approved = true;
     PluginCall accepted = pending;
     pending = null;
     JSObject response = new JSObject();
     response.put("readingToken", token);
     accepted.resolve(response);
     return;
    }
    String promptId = UUID.randomUUID().toString();
    overlayRequestId = promptId;
    reviewGeneration = expected;
    reviewQuestion = question;
    boolean truncated = result.optBoolean("truncated");
    String voiceOrigin = question ? null : call.getString("origin");
    if (overlayBridge != null && overlayBridge.available()) {
     overlayBridge.showReview(promptId, question, source == null ? "" : source, voiceOrigin, text, truncated);
     return;
    }
    TextView preview = new TextView(activity);
    preview.setText(question
        ? "Source: " + source + "\n\nReview question puts this excerpt in your question. Nothing is sent until you tap Send.\n\n" + text
        : "Source: " + source + "\nVoice service: " + voiceOrigin + "\n\nRead aloud sends exactly the text below to this voice service to be spoken.\n" + text.length() + " characters" + (truncated ? " (shortened; nothing more will be sent)" : "") + "\n\n" + text);
    preview.setTextIsSelectable(true);
    int padding = (int) (12 * activity.getResources().getDisplayMetrics().density);
    preview.setPadding(padding, padding, padding, padding);
    ScrollView scroll = new ScrollView(activity);
    scroll.addView(preview);
    dialog = new AlphaBottomSheet.Builder(activity)
        .setTitle(question ? "Ask about this page?" : "Read this page aloud?")
        .setView(scroll)
        .setNegativeButton("Cancel", (d, w) -> cancelWithCode("Reading cancelled", READING_CANCELLED))
        .setPositiveButton(question ? "Review question" : "Read aloud", (d, w) -> approveReview(promptId))
        .setOnCancelListener(d -> cancelWithCode("Reading cancelled", READING_CANCELLED))
        .create();
    dialog.show();
   } catch (Exception error) {
    cancel();
   }
  };
  if (isolated) {
   world.evaluate(BrowserPageReading.EXTRACT, onEncoded, () -> {
    if (expected != generation) return;
    PluginCall rejected = pending;
    pending = null;
    cancel();
    if (rejected != null) rejected.reject(ISOLATED_MESSAGE, BrowserPageReading.ISOLATED_WORLD_UNAVAILABLE);
   });
  } else {
   web.evaluateJavascript(BrowserPageReading.EXTRACT, value -> {
    if (expected != generation) return;
    if (value == null || "null".equals(value)) { cancel(); return; }
    onEncoded.accept(value);
   });
  }
 }

 /** Handles an owner Approve/Cancel or Stop reading response from Alpha's React bottom sheet. */
 public void respondOverlay(String promptId, boolean approvedResponse) {
  if (promptId == null || !Objects.equals(overlayRequestId, promptId)) return;
  if (pending != null) {
   if (approvedResponse) approveReview(promptId);
   else cancelWithCode("Reading cancelled", READING_CANCELLED);
   return;
  }
  if (requestId != null && !approvedResponse) {
   cancel();
  }
 }

 private void approveReview(String promptId) {
  if (!Objects.equals(overlayRequestId, promptId) || reviewGeneration != generation || !valid()) {
   cancel();
   return;
  }
  overlayRequestId = null;
  if (overlayBridge != null) overlayBridge.hide(promptId);
  if (reviewQuestion) {
   PluginCall accepted = pending;
   pending = null;
   JSObject response = new JSObject();
   response.put("text", text);
   cancel();
   if (accepted != null) accepted.resolve(response);
   return;
  }
  approved = true;
  PluginCall accepted = pending;
  pending = null;
  dialog = null;
  JSObject response = new JSObject();
  response.put("readingToken", token);
  if (accepted != null) accepted.resolve(response);
 }

 private void scheduleTimeout(long expected, long delay) {
  if (pendingTimeout != null) { timeoutHandler.removeCallbacks(pendingTimeout); pendingTimeout = null; }
  Runnable timeout = () -> { pendingTimeout = null; if (expected == generation) cancel(); };
  pendingTimeout = timeout;
  timeoutHandler.postDelayed(timeout, delay);
 }

 private boolean valid() { return current != null && current.getAsBoolean() && System.currentTimeMillis() < expires; }

 /** Releases the approved text once to the bound speech request; later calls fail. */
 public String consume(PluginCall call) throws Exception {
  if (!approved || !valid() || !Objects.equals(token, call.getString("readingToken")) || !Objects.equals(binding, binding(call))) {
   throw new IllegalStateException("Reading approval expired");
  }
  requestId = call.getString("requestId");
  if (requestId == null || requestId.isBlank() || requestId.length() > 256) throw new IllegalArgumentException();
  approved = false;
  token = null;
  String result = text;
  text = null;
  expires = System.currentTimeMillis() + 20 * 60 * 1000;
  scheduleTimeout(++generation, 20 * 60 * 1000);
  boolean onDevice = "device".equals(call.getString("execution"));
  String speakingId = UUID.randomUUID().toString();
  overlayRequestId = speakingId;
  if (overlayBridge != null && overlayBridge.available()) {
   overlayBridge.showSpeaking(speakingId, onDevice);
   return result;
  }
  dialog = new AlphaBottomSheet.Builder(activity)
      .setTitle(onDevice ? "Reading aloud on this phone" : "Reading aloud with your voice service")
      .setNegativeButton("Stop reading", (d, w) -> cancel())
      .setOnCancelListener(d -> cancel())
      .create();
  dialog.show();
  return result;
 }

 public void check() { if (current != null && !valid()) cancel(); }

 /** Cancels only a reading of the given tab: another tab's load, close or crash leaves it alone. */
 public void cancelFor(String tab) { if (Objects.equals(tabId, tab)) cancel(); }

 public void cancel() { cancelWithCode("Reading cancelled or page unavailable", null); }

 private void cancelWithCode(String message, String code) {
  generation++;
  if (pendingTimeout != null) { timeoutHandler.removeCallbacks(pendingTimeout); pendingTimeout = null; }
  tabId = null;
  PluginCall rejected = pending;
  pending = null;
  AlphaBottomSheet old = dialog;
  dialog = null;
  String activeOverlay = overlayRequestId;
  overlayRequestId = null;
  String active = requestId;
  requestId = null;
  current = null;
  binding = null;
  token = null;
  text = null;
  approved = false;
  if (old != null) old.dismiss();
  if (activeOverlay != null && overlayBridge != null) overlayBridge.hide(activeOverlay);
  if (rejected != null) {
   if (code != null) rejected.reject(message, code);
   else rejected.reject(message);
  }
  if (active != null) cancelSpeech.accept(active);
 }
}

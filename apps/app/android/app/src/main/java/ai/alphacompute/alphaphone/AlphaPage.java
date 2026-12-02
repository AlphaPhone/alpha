// spec/app/shell/index.md, "Story: Open each app in its own task"
package ai.alphacompute.alphaphone;

import android.content.MutableContextWrapper;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import com.getcapacitor.Bridge;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * The launcher's one page and the windows that take turns holding it: Home, and each app's own task. The page goes to
 * the window in front, so Ask Alpha, voice and every app's state are the same in every task, and a window the page
 * leaves keeps a still of what it last showed for Android's Recents and for its next return.
 *
 * The page's lifecycle follows all its windows at once: it starts when the first starts and stops when the last stops,
 * and a move the page asked for does not pause it. A front is the app a window holds, or null for Home. Everything here
 * runs on the main thread.
 */
final class AlphaPage {
 private static final String TAG = "AlphaPage";
 private static final Handler MAIN = new Handler(Looper.getMainLooper());
 private static final Set<MainActivity> STARTED = Collections.newSetFromMap(new IdentityHashMap<>());
 private static final Set<MainActivity> RESUMED = Collections.newSetFromMap(new IdentityHashMap<>());
 private static final long SETTLED_MS = 400;
 private static final String MOVING = "document.documentElement.dataset.alphaPageMoving = ''";
 private static final String MOVED = "(() => { const page = document.documentElement;"
   + " if (page.dataset.alphaPageMoving === undefined) return; delete page.dataset.alphaPageMoving;"
   + " if ((page.dataset.alphaPageHeard ?? 'visible') !== document.visibilityState) document.dispatchEvent(new Event('visibilitychange')); })()";
 private static final Runnable SETTLE = () -> {
  WebView page = web();
  if (page != null) page.evaluateJavascript(MOVED, null);
 };

 private static MainActivity holder;
 private static boolean active;
 private static boolean asking;
 private static String asked;
 private static int ticket;
 private static Move move;
 private static String wanted;
 private static Boolean dark;

 /** What the page has been told to draw, under its ticket, and where the page goes once it has drawn it. */
 private record Move(int ticket, String front, MainActivity to, boolean launch) {}

 private AlphaPage() {}

 private static MainActivity owner() { return MainActivity.live(); }

 private static Bridge bridge() {
  MainActivity owner = owner();
  return owner == null ? null : owner.ownBridge();
 }

 private static WebView web() {
  Bridge bridge = bridge();
  return bridge == null ? null : bridge.getWebView();
 }

 private static boolean alive(MainActivity host) { return host != null && !host.isFinishing() && !host.isDestroyed(); }

 /** The window holding the page now, when it is an app's. */
 static MainActivity holder() { return alive(holder) ? holder : null; }

 /** The window holding the page: an app's, or Home's. Plugins start activities from it. */
 static MainActivity launcher() {
  MainActivity shown = holder();
  return shown != null ? shown : owner();
 }

 /** The front Alpha's page is drawn for: an app, or null for Home. */
 static String front() {
  MainActivity shown = launcher();
  return shown == null ? null : shown.front();
 }

 /** Home built a new page: it starts in Home's window, as far along as the windows that are open now. */
 static void pageBuilt(Bridge bridge) {
  holder = null;
  active = false;
  asking = false;
  move = null;
  STARTED.removeIf(host -> !alive(host));
  RESUMED.removeIf(host -> !alive(host));
  if (!STARTED.isEmpty()) bridge.onStart();
  if (RESUMED.isEmpty()) return;
  active = true;
  bridge.getApp().fireStatusChange(true);
  bridge.onResume();
 }

 /** Home's page ended: no window holds it any more. */
 static void pageEnded() {
  holder = null;
  active = false;
  asking = false;
  move = null;
 }

 static void hostStarted(MainActivity host) {
  boolean first = STARTED.isEmpty();
  STARTED.add(host);
  Bridge bridge = bridge();
  if (bridge == null || !first) return;
  if (host.restarted()) bridge.onRestart();
  bridge.onStart();
 }

 static void hostResumed(MainActivity host) {
  RESUMED.add(host);
  Bridge bridge = bridge();
  if (bridge == null) return;
  if (!active) {
   active = true;
   bridge.getApp().fireStatusChange(true);
   bridge.onResume();
  }
  claim(host);
 }

 static void hostPaused(MainActivity host) {
  RESUMED.remove(host);
  Bridge bridge = bridge();
  if (bridge == null) return;
  if (host == launcher() && !asking) capture(host, null);
  if (RESUMED.isEmpty() && !asking && active) {
   active = false;
   bridge.onPause();
  }
 }

 static void hostStopped(MainActivity host) {
  STARTED.remove(host);
  Bridge bridge = bridge();
  if (bridge == null || !STARTED.isEmpty()) return;
  asking = false;
  if (active) {
   active = false;
   bridge.onPause();
  }
  bridge.getApp().fireStatusChange(false);
  bridge.onStop();
 }

 static void hostDestroyed(MainActivity host) {
  STARTED.remove(host);
  RESUMED.remove(host);
  if (move != null && move.to() == host) move = null;
  if (holder != host) return;
  holder = null;
  WebView page = web();
  MainActivity owner = owner();
  if (page != null && owner != null && owner != host) put(page, owner);
 }

 /**
  * The page asks for `front`'s window. The window it leaves keeps a still of what it shows, the page is told to draw
  * `front` there, and once drawn the front's window opens over it and takes the page. A window Android brought forward
  * meanwhile wins: the ask is dropped, and the page asks again if it still wants `front`.
  */
 static void showFront(String front) {
  MainActivity shown = launcher();
  if (shown == null) return;
  if (Objects.equals(shown.front(), front) && shown.isResumedActive()) {
   tell(front, shown, false);
   return;
  }
  int at = ticket;
  capture(shown, () -> {
   if (ticket != at || !alive(shown) || launcher() != shown) return;
   shown.showStill(true);
   tell(front, null, true);
  });
 }

 /** The page has drawn the front its ticket named. */
 static void frontDrawn(int drawn) {
  Move pending = move;
  if (pending == null || pending.ticket() != drawn) return;
  move = null;
  if (pending.launch()) {
   launch(pending.front());
   return;
  }
  if (alive(pending.to()) && launcher() == pending.to()) pending.to().showStill(false);
 }

 /** What the page should draw now, under a ticket its draw answers: where a cold app's task asked for the page first. */
 static void currentFront(BiConsumer<String, Integer> answer) {
  String front = wanted != null ? wanted : front();
  int next = ++ticket;
  if (wanted != null) {
   move = new Move(next, wanted, null, true);
   wanted = null;
  }
  answer.accept(front, next);
 }

 /** The page's drawn theme, light or dark, which every window it is in gives its status and navigation icons. */
 static void barsDark(boolean drawnDark) { dark = drawnDark; }

 static void applyBars(android.app.Activity window) {
  if (dark == null || window.getWindow() == null) return;
  var bars = androidx.core.view.WindowCompat.getInsetsController(window.getWindow(), window.getWindow().getDecorView());
  bars.setAppearanceLightStatusBars(!dark);
  bars.setAppearanceLightNavigationBars(!dark);
 }

 /** An app's task is in front with no page alive: Home builds the page, which then brings this task back. */
 static void wantedBy(String front) { wanted = front; }

 private static void claim(MainActivity host) {
  WebView page = web();
  if (page == null) return;
  boolean holds = host == launcher();
  if (asking && Objects.equals(asked, host.front())) {
   asking = false;
   if (!holds) put(page, host);
   host.showStill(false);
   return;
  }
  if (holds) {
   tell(host.front(), host, false);
   return;
  }
  host.showStill(host.hasStill());
  put(page, host);
  tell(host.front(), host, false);
 }

 private static void tell(String front, MainActivity to, boolean launch) {
  int next = ++ticket;
  move = new Move(next, front, to, launch);
  AlphaDevicePlugin device = AlphaDevicePlugin.of(bridge());
  if (device != null) device.frontChanged(front, next);
 }

 private static void launch(String front) {
  MainActivity from = launcher();
  if (from == null) return;
  asking = true;
  asked = front;
  boolean opened = front == null ? from.openHome() : AlphaViewTaskActivity.open(from, front);
  if (opened) return;
  asking = false;
  from.showStill(false);
  tell(from.front(), from, false);
 }

 private static void put(WebView page, MainActivity host) {
  ViewGroup to = host.pageSlot();
  MainActivity leaving = launcher();
  holder = host == owner() ? null : host;
  if (to == null || page.getParent() == to) return;
  page.evaluateJavascript(MOVING, null);
  MAIN.removeCallbacks(SETTLE);
  if (page.getContext() instanceof MutableContextWrapper borrowed) borrowed.setBaseContext(host);
  if (page.getParent() instanceof ViewGroup from) from.removeView(page);
  to.addView(page, 0, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
  MAIN.postDelayed(SETTLE, SETTLED_MS);
  if (leaving != host && alive(leaving)) leaving.showStill(true);
  applyBars(host);
  page.requestFocus(View.FOCUS_DOWN);
  host.publishInsets();
 }

 private static void capture(MainActivity host, Runnable then) {
  View window = host.getWindow() == null ? null : host.getWindow().getDecorView();
  if (!host.keepsStills() || window == null || window.getWidth() == 0 || window.getHeight() == 0 || !window.isAttachedToWindow()) {
   if (then != null) then.run();
   return;
  }
  Bitmap still = Bitmap.createBitmap(window.getWidth(), window.getHeight(), Bitmap.Config.ARGB_8888);
  try {
   PixelCopy.request(host.getWindow(), still, result -> {
    if (result == PixelCopy.SUCCESS && alive(host)) {
     host.keepStill(still);
     WebView page = web();
     if (page == null || page.getParent() != host.pageSlot()) host.showStill(true);
    } else {
     still.recycle();
    }
    if (then != null) then.run();
   }, MAIN);
  } catch (IllegalArgumentException noSurface) {
   Log.w(TAG, "The window could not be kept as a still", noSurface);
   still.recycle();
   if (then != null) then.run();
  }
 }
}

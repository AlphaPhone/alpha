// spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"; spec/app/platform/index.md, "The phone shows only agent notices whose links the installed build can open"
package ai.alphacompute.alphaphone;

import ai.eliza.plugins.notifications.NativeNotificationRoute;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/** Brings the shade to the agent's notices of one account: what another account left comes down first, and a step that failed is tried again at the next settle. */
final class AlphaAgentNoticeMount {
 /** The apps that open agent notices on the legacy WebView launcher. */
 static final Set<String> LAUNCHER_APPS = Set.of("slack", "telegram", "chat");
 /** The native Alpha apps that open agent notices end-to-end on Headless Core. */
 static final Set<String> HEADLESS_APPS = Set.of("slack", "telegram", "chat", "reminders", "calendar");
 /** The apps here that open what a tap on the agent's notice is about. */
 static final Set<String> APPS = BuildConfig.ALPHA_CORE_HEADLESS ? HEADLESS_APPS : LAUNCHER_APPS;

 interface Mounted {
  void resume() throws Exception;
  CompletionStage<Void> retire() throws Exception;
 }

 interface Host {
  String presentation();
  Mounted mount(String owner) throws Exception;
  void retire(String owner) throws Exception;
  String shown();
  String pendingExpiry();
  void shown(String owner) throws Exception;
 }

 record Visit(String owner, long retirement, boolean known) {}

 private final Host host;
 private final Consumer<Exception> failed;
 private volatile Visit requested = new Visit(null, 0, false);
 private volatile long retired;
 private volatile String recorded;
 private String mountedFor;
 private Mounted mounted;

 AlphaAgentNoticeMount(Host host, Consumer<Exception> failed) {
  this.host = Objects.requireNonNull(host);
  this.failed = Objects.requireNonNull(failed);
  try {
   String previous = host.shown();
   if (previous != null && previous.equals(host.pendingExpiry())) requested = new Visit(null, 1, false);
   recorded = previous;
  }
  catch (RuntimeException unreadable) { failed.accept(unreadable); }
 }

 /** Whether the shade shows a notice with this link: only one that names a view of an app here. */
 static boolean shows(String deepLink) {
  return shows(deepLink, BuildConfig.ALPHA_CORE_HEADLESS);
 }

 /** Pure overload checking whether the shade shows a notice in launcher or Headless Core mode. */
 static boolean shows(String deepLink, boolean headless) {
  String view = NativeNotificationRoute.view(deepLink);
  if (view == null) return false;
  int app = view.indexOf('/');
  Set<String> allowed = headless ? HEADLESS_APPS : LAUNCHER_APPS;
  return app != 0 && allowed.contains(app < 0 ? view : view.substring(0, app));
 }

 // spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"
 boolean refresh(String expired) {
  try {
   String next = host.presentation();
   boolean coldEnd = next == null && recorded != null && requested.owner() == null && requested.retirement() == retired;
   return follow(next, coldEnd || expired != null && expired.equals(next));
  } catch (RuntimeException unavailable) {
   boolean revoke = expired != null && expired.equals(requested.owner() == null ? recorded : requested.owner());
   if (revoke) follow(null, true);
   suspend(unavailable);
   return revoke;
  }
 }

 void suspend(RuntimeException unavailable) {
  Visit before = requested;
  requested = new Visit(before.owner(), before.retirement(), false);
  failed.accept(unavailable);
 }

 boolean follow(String owner, boolean ended) {
  Visit before = requested;
  if (!ended && Objects.equals(owner, before.owner())) {
   if (!before.known()) requested = new Visit(owner, before.retirement(), true);
   return false;
  }
  long retirement = before.retirement() + (ended || before.owner() != null ? 1 : 0);
  requested = new Visit(owner, retirement, true);
  return true;
 }

 boolean signedOut() {
  Visit visit = requested;
  return visit.known() && visit.owner() == null && visit.retirement() == retired;
 }

 Visit admitted() {
  Visit visit = requested;
  return visit.known() && visit.owner() != null && visit.owner().equals(recorded) && visit.retirement() == retired ? visit : null;
 }

 private void leave() throws Exception {
  Mounted leaving = mounted;
  mounted = null;
  mountedFor = null;
  leaving.retire().toCompletableFuture().get();
 }

 boolean settle() {
  Visit visit = requested;
  boolean retiring = retired != visit.retirement();
  if (!visit.known() && !retiring) return false;
  String wanted = visit.known() ? visit.owner() : null;
  try {
   if (mounted != null && (retiring || !mountedFor.equals(wanted))) leave();
   String shown = host.shown();
   String pending = host.pendingExpiry();
   boolean expired = shown != null && shown.equals(pending);
   if (expired || !Objects.equals(shown, recorded)) recorded = null;
   if (mounted != null && (expired || !mountedFor.equals(shown))) leave();
   if (pending != null && !pending.equals(shown) && !pending.equals(wanted)) host.retire(pending);
   if (shown != null && (retiring || expired || !shown.equals(wanted))) {
    host.retire(shown);
    host.shown(null);
    recorded = null;
   }
   if (visit != requested) return false;
   if (wanted != null && mounted == null) {
    if (!wanted.equals(shown)) host.retire(wanted);
    host.shown(wanted);
    recorded = wanted;
   }
   retired = visit.retirement();
   if (visit != requested) return false;
   if (wanted != null && mounted == null) {
    mounted = host.mount(wanted);
    mountedFor = wanted;
   } else if (mounted != null) {
    mounted.resume();
   }
   return visit == requested && visit.known();
  } catch (InterruptedException interrupted) {
   Thread.currentThread().interrupt();
   failed.accept(interrupted);
  } catch (Exception failure) {
   failed.accept(failure);
  }
  return false;
 }
}

// spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"; spec/app/platform/index.md, "The phone shows only the agent's notices that an app here opens from a tap: Slack's, Telegram's and Ask Alpha's"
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
  Mounted mount(String owner) throws Exception;
  void retire(String owner) throws Exception;
  String shown();
  void shown(String owner) throws Exception;
 }

 record Visit(String owner, long retirement) {}

 private final Host host;
 private final Consumer<Exception> failed;
 private volatile Visit requested = new Visit(null, 0);
 private volatile long retired;
 private String mountedFor;
 private Mounted mounted;

 AlphaAgentNoticeMount(Host host, Consumer<Exception> failed) {
  this.host = Objects.requireNonNull(host);
  this.failed = Objects.requireNonNull(failed);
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
 boolean follow(String owner, boolean ended) {
  Visit before = requested;
  if (!ended && Objects.equals(owner, before.owner())) return false;
  long retirement = before.retirement() + (ended || before.owner() != null ? 1 : 0);
  requested = new Visit(owner, retirement);
  return true;
 }

 Visit admitted() {
  Visit visit = requested;
  return visit.owner() != null && visit.retirement() == retired ? visit : null;
 }

 void settle() {
  Visit visit = requested;
  String wanted = visit.owner();
  boolean retiring = retired != visit.retirement();
  try {
   if (mounted != null && (retiring || !mountedFor.equals(wanted))) {
    Mounted leaving = mounted;
    mounted = null;
    mountedFor = null;
    leaving.retire().toCompletableFuture().get();
   }
   String shown = host.shown();
   if (shown != null && (retiring || !shown.equals(wanted))) {
    host.retire(shown);
    host.shown(null);
   }
   retired = visit.retirement();
   if (visit != requested) return;
   if (wanted != null && mounted == null) {
    host.shown(wanted);
    mounted = host.mount(wanted);
    mountedFor = wanted;
   } else if (mounted != null) {
    mounted.resume();
   }
  } catch (InterruptedException interrupted) {
   Thread.currentThread().interrupt();
   failed.accept(interrupted);
  } catch (Exception failure) {
   failed.accept(failure);
  }
 }
}

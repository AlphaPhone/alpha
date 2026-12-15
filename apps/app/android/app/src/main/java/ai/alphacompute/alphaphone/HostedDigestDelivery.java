// spec/app/digests/index.md
package ai.alphacompute.alphaphone;

import ai.eliza.os.agent.AgentService;
import ai.eliza.plugins.signin.DeviceCredentialStore;
import ai.eliza.plugins.signin.CredentialPolicy.Notice;
import ai.eliza.plugins.signin.CredentialReader;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import java.io.IOException;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Owns the sole Android digest inbox writer for both WorkManager and Workflows. */
final class HostedDigestDelivery {
 private static final String TAG = "AlphaHostedDigests";
 private static volatile HostedDigestDelivery process;
 private static final CopyOnWriteArrayList<Runnable> changed = new CopyOnWriteArrayList<>();

 static HostedDigestDelivery start(Context context, CredentialReader credentials) {
  if (process != null) return process;
  HostedDigestDelivery delivery = new HostedDigestDelivery(context, credentials);
  delivery.refresh(false);
  process = delivery;
  delivery.execute(delivery::publishChange);
  delivery.readiness = AlphaAgentService.onReady(delivery::onReady);
  return delivery;
 }

 static HostedDigestDelivery running() { return process; }

 private final Context context;
 private AutoCloseable readiness;
 private final AtomicInteger pendingChanges = new AtomicInteger();
 private final AtomicLong ownerGeneration = new AtomicLong();
 private final ResidentDigestChannel channel;
 private final HostedDigestStore store;
 private final HostedDigestNotices notices;
 private final HostedInbox inbox;
 private final ExecutorService io = Executors.newSingleThreadExecutor();
 private final ExecutorService reads = Executors.newSingleThreadExecutor();
 private record View(ResidentDigestChannel.Session session, String lease) {}

 private View verified;
 private final CredentialReader credentials;
 private final AlphaAgentNoticesPlugin.Retry retries = new AlphaAgentNoticesPlugin.Retry();
 private volatile String observedVisit;
 private volatile boolean custodySettled;
 private boolean inspected;
 private volatile boolean retirementPending;
 private boolean readyAfterChange;

 private HostedDigestDelivery(Context context, CredentialReader credentials) {
  this.context = context.getApplicationContext();
  this.credentials = credentials;
  channel = new ResidentDigestChannel(credentials, ownerGeneration::get);
  store = HostedDigestStore.of(this.context);
  notices = new HostedDigestNotices(this.context, store);
  inbox = new HostedInbox(store, notices::publish);
 }

 // spec/app/digests/index.md, "Android supplies one verified view of retained results and background checks"
 final class Visit implements HostedInbox.Fence {
  private final long generation = ownerGeneration.get();
  private final long epoch = AgentService.channel().policy().servingEpoch();
  private final boolean admitted = current();

  private boolean current() {
   return pendingChanges.get() == 0 && custodySettled && !retirementPending && generation == ownerGeneration.get()
     && epoch == AgentService.channel().policy().servingEpoch() && AlphaAssistActivity.unlocked(context);
  }

  @Override public void check() {
   if (!admitted || !current()) throw new SecurityException("Digest visit changed");
  }
 }

 Visit visit() { return new Visit(); }

 static AutoCloseable subscribe(Runnable observer) {
  changed.add(observer);
  return () -> changed.remove(observer);
 }

 private void publishChange() {
  for (Runnable observer : changed) {
   if (running() != this) return;
   try { observer.run(); }
   catch (RuntimeException unavailable) { Log.w(TAG, "A digest observer is unavailable"); }
  }
 }

 // spec/app/digests/index.md, "Android supplies one verified view of retained results and background checks"
 void custodyChanged(Notice notice) {
  if (notice instanceof Notice.Announce || notice instanceof Notice.SignedOutNotice || notice instanceof Notice.ExpiredNotice) {
   refresh(true);
  }
 }

 private void refresh(boolean notify) {
  pendingChanges.incrementAndGet();
  ownerGeneration.incrementAndGet();
  if (notify) reads.execute(this::publishChange);
  io.execute(() -> {
   try {
    reconcile();
   } finally {
    if (pendingChanges.decrementAndGet() == 0 && custodySettled) {
     boolean resume = readyAfterChange;
     readyAfterChange = false;
     if (observedVisit != null) {
      if (resume) onReady();
      else if (notify) reads.execute(this::publishChange);
     }
    }
   }
  });
 }

 private String currentVisit() throws IOException {
  if (!(credentials instanceof DeviceCredentialStore device)) throw new SecurityException("Digest owner unavailable");
  try { return AlphaAgentNoticesPlugin.presentation(device); }
  catch (IllegalStateException unavailable) { throw new IOException("Digest owner unavailable", unavailable); }
 }

 private void reconcile() {
  custodySettled = false;
  try {
   var expiry = AlphaAgentNoticesPlugin.PendingExpiry.DIGEST;
   String expiring = expiry.stored(context);
   String current = currentVisit();
   String saved = store.presentation();
   boolean changed = saved != null && !saved.equals(current);
   boolean expired = expiring != null && (current == null || expiring.equals(current));
   boolean orphaned = !inspected && current == null && saved == null &&
     (store.activation() != null || store.readNotice("hosted-notices:v1") != null);
   if (retirementPending || changed || expired || orphaned) {
    ownerGeneration.incrementAndGet();
    retire();
    if (retirementPending) throw new IOException("Digest retirement incomplete");
   }
   if (!Objects.equals(current, saved)) store.setPresentation(current);
   if (expiring != null) expiry.withdrawn(context, expiring);
   if (expiry.stored(context) != null) throw new IOException("Digest expiry changed");
   observedVisit = current;
   inspected = true;
   custodySettled = true;
   retries.recovered();
  } catch (Exception unavailable) {
   Log.w(TAG, "Digest owner reconciliation will retry");
   retries.schedule(() -> refresh(true));
  }
 }

 private void retire() {
  retirementPending = true;
  boolean cleared = true;
  try { store.setActivation(null); }
  catch (Exception unavailable) { cleared = false; }
  try { notices.authorise(null); }
  catch (Exception unavailable) { cleared = false; }
  try { HostedDigestWorker.cancel(context); }
  catch (RuntimeException unavailable) { Log.w(TAG, "Digest work cancellation unavailable"); }
  retirementPending = !cleared;
  if (!cleared) Log.w(TAG, "Digest retirement needs reconciliation");
 }

 private void onReady() {
  if (running() != this) return;
  io.execute(() -> {
   try {
    if (pendingChanges.get() == 0) reconcile();
    if (!custodySettled || pendingChanges.get() != 0) {
     readyAfterChange = true;
     return;
    }
    var session = view().session();
    notices.authorise(session.scope());
    activate(session, store.enabled(session.scope()));
   } catch (Exception unavailable) {
    if (pendingChanges.get() != 0) readyAfterChange = true;
    else Log.w(TAG, "Digest delivery is waiting for a verified resident");
   } finally { publishChange(); }
  });
 }

 <T> Future<T> submit(Callable<T> task) { return io.submit(task); }

 void execute(Runnable task) { io.execute(task); }

 void executeRead(Runnable task) { reads.execute(task); }

 static void refreshNotices() {
  var delivery = running();
  if (delivery != null) delivery.reads.execute(delivery::publishChange);
 }

 private synchronized View view() throws Exception {
  long generation = ownerGeneration.get();
  if (pendingChanges.get() != 0 || !custodySettled || retirementPending || !Objects.equals(observedVisit, currentVisit()))
   throw new IOException("Digest owner changing");
  if (verified != null) {
   try {
    verified.session().check();
    return verified;
   } catch (IOException | SecurityException retired) {
    verified = null;
   }
  }
  var opened = channel.open();
  if (generation != ownerGeneration.get()) throw new IOException("Digest owner changed");
  verified = new View(opened, UUID.randomUUID().toString());
  return verified;
 }

 JSONObject read() throws Exception {
  View shown;
  try { shown = view(); }
  catch (IOException | SecurityException unavailable) { return null; }
  var session = shown.session();
  var scope = session.scope();
  var rows = inbox.history(scope, session::check);
  boolean enabled = store.enabled(scope);
  boolean noticesAllowed = notices.allowed();
  session.check();
  return new JSONObject().put("rows", rows).put("backgroundEnabled", enabled)
   .put("support", "nativeScheduled").put("lease", shown.lease()).put("noticesAllowed", noticesAllowed);
 }

 ResidentDigestChannel.Session admitted(String expectedView) throws Exception {
  View current = view();
  if (!Objects.equals(expectedView, current.lease())) throw new SecurityException("Digest view changed");
  return current.session();
 }

 void syncManual(String expectedView, Visit visit) throws Exception {
  var session = admitted(expectedView);
  session.check();
  visit.check();
  notices.authorise(session.scope());
  try { inbox.sync(session, visit); }
  finally { publishChange(); }
 }

 void setBackground(boolean enabled, String expectedView, Visit visit) throws Exception {
  var session = admitted(expectedView);
  session.check();
  visit.check();
  store.setEnabled(session.scope(), enabled);
  try { activate(session, enabled); }
  finally { publishChange(); }
 }

 private void activate(ResidentDigestChannel.Session session, boolean enabled) throws Exception {
  session.check();
  if (!enabled) {
   store.setActivation(null);
   HostedDigestWorker.cancel(context);
   return;
  }
  var current = store.activation();
  if (current == null || !current.scopeDigest().equals(session.scope().digest())) {
   current = new HostedDigestStore.Activation(UUID.randomUUID().toString(), session.scope().digest());
   store.setActivation(current);
  }
  session.check();
  HostedDigestWorker.schedule(context, current.id());
 }

 void syncScheduled(String activation) throws Exception {
  var active = store.activation();
  if (active == null || !active.id().equals(activation)) return;
  var session = view().session();
  var scope = session.scope();
  if (!active.scopeDigest().equals(scope.digest()) || !store.enabled(scope)) return;
  session.check();
  notices.authorise(scope);
  try { inbox.sync(session, session::check); }
  finally { publishChange(); }
 }

 static void capture(Intent intent) {
  var delivery = running();
  if (delivery == null || !HostedDigestNotices.accepts(intent)) return;
  Intent exact = intent.cloneFilter();
  delivery.execute(() -> {
   try {
    if (delivery.notices.capture(exact)) delivery.publishChange();
   } catch (Exception unavailable) {
    Log.w(TAG, "Digest notice tap could not be retained");
   }
  });
 }

 void captureQuestion(Intent intent, Consumer<Boolean> complete) {
  Intent exact = new Intent(intent);
  execute(() -> {
   boolean captured = false;
   try {
    captured = notices.captureQuestion(exact);
    if (captured) publishChange();
   } catch (Exception unavailable) {
    Log.w(TAG, "Digest question tap could not be retained");
   }
   complete.accept(captured);
  });
 }

 JSONObject peekNotice() throws Exception {
  ResidentDigestChannel.Session session;
  try { session = view().session(); }
  catch (IOException | SecurityException unavailable) { return null; }
  session.check();
  JSONObject notice = notices.peek(session.scope(), inbox, session::check);
  session.check();
  return notice;
 }

 // spec/app/digests/index.md, "Android supplies one verified view of retained results and background checks"
 record Settlement(String token, String lease, boolean ask) {
  static Settlement parse(JSONObject input) {
   boolean ask = input.has("questionLease");
   if (ask == input.has("lease") || !(input.opt("token") instanceof String token)
     || !(input.opt(ask ? "questionLease" : "lease") instanceof String lease)
     || !token.matches("[a-f0-9-]{36}") || !lease.matches("[a-f0-9-]{36}")) return null;
   return new Settlement(token, lease, ask);
  }
 }

 void settleNotice(Settlement receipt, Visit visit) throws Exception {
  var session = admitted(receipt.lease());
  HostedInbox.Fence current = () -> { session.check(); visit.check(); };
  if (!notices.consume(session.scope(), receipt.token(), receipt.ask(), inbox, current)) {
   throw new SecurityException("Digest notice changed");
  }
  publishChange();
 }
}

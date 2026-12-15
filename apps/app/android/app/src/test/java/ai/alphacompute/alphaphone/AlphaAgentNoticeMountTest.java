// spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"; spec/app/platform/index.md, "The phone shows only agent notices whose links the installed build can open"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import ai.eliza.os.agent.ChannelPolicy;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.Test;

/** Drives the shade's mount through changes of account, failures and restarts, as the phone's host steps would see them. */
public class AlphaAgentNoticeMountTest {
 private static final String A = "a".repeat(64), B = "b".repeat(64);

 private static final class Phone implements AlphaAgentNoticeMount.Host {
  final List<String> steps = new ArrayList<>();
  final List<Exception> failures = new ArrayList<>();
  String shown, current, pending;
  final java.util.Set<String> surviving = new java.util.HashSet<>();
  boolean unreadable;

  @Override public String presentation() {
   if (unreadable) throw new IllegalStateException("credential storage unavailable");
   return current;
  }
  int failRetirements, failMounts, failProjectionRetirements, failWrites;
  boolean reconnect;

  @Override public AlphaAgentNoticeMount.Mounted mount(String owner) throws IOException {
   if (failMounts > 0) { failMounts--; throw new IOException("no_backup unreadable"); }
   steps.add("mount " + owner);
   return new AlphaAgentNoticeMount.Mounted() {
    @Override public void resume() {
     if (reconnect) steps.add("retry connection " + owner);
     reconnect = false;
    }

    @Override public CompletableFuture<Void> retire() {
     steps.add("retire mount " + owner);
     return failProjectionRetirements-- > 0 ? CompletableFuture.failedFuture(new IOException("receipts not saved")) : CompletableFuture.completedFuture(null);
    }
   };
  }

  @Override public void retire(String owner) throws IOException {
   if (shown == null && !surviving.contains(owner)) return;
   if (failRetirements > 0) { failRetirements--; throw new IOException("receipts not saved"); }
   surviving.remove(owner);
   if (owner.equals(pending)) pending = null;
   steps.add("retire " + owner);
  }

  @Override public String shown() { return shown; }
  @Override public String pendingExpiry() { return pending; }

  @Override public void shown(String owner) throws IOException {
   shown = owner;
   if (failWrites-- > 0) throw new IOException("marker unavailable");
  }
 }

 private static AlphaAgentNoticeMount mounted(Phone phone) { return new AlphaAgentNoticeMount(phone, phone.failures::add); }

 private static void show(AlphaAgentNoticeMount shade, String owner) {
  shade.follow(owner, false);
  shade.settle();
 }

 @Test public void returningBeforeTheWorkerRunsStillRetiresEarlierTapReceipts() {
  for (String away : new String[] { null, B }) {
   Phone phone = new Phone();
   var shade = mounted(phone);
   show(shade, A);
   var old = shade.admitted();
   assertEquals(A, old.owner());
   assertFalse(shade.follow(A, false));
   assertSame(old, shade.admitted());
   shade.follow(away, away == null);
   shade.follow(A, false);
   assertEquals(null, shade.admitted());
   shade.settle();
   assertEquals(List.of("mount " + A, "retire mount " + A, "retire " + A, "mount " + A), phone.steps);
   assertEquals(A, shade.admitted().owner());
   assertFalse(old.equals(shade.admitted()));
  }
 }

 @Test public void anExpiryStillRevokesOldTapsIfTheSameAccountHasAlreadyRenewed() {
  Phone phone = new Phone();
  var shade = mounted(phone);
  show(shade, A);
  phone.failRetirements = 1;
  assertTrue(shade.follow(A, true));
  shade.settle();
  assertEquals(null, shade.admitted());
  assertEquals(List.of("mount " + A, "retire mount " + A), phone.steps);
  assertEquals(1, phone.failures.size());
  shade.settle();
  assertEquals(List.of("mount " + A, "retire mount " + A, "retire " + A, "mount " + A), phone.steps);
  assertEquals(A, shade.admitted().owner());
 }

 @Test public void anotherAccountIsShownOnlyAfterEveryNoticeOfTheFirstIsDown() {
  Phone phone = new Phone();
  AlphaAgentNoticeMount shade = mounted(phone);
  show(shade, A);
  show(shade, A);
  show(shade, B);
  assertEquals(List.of("mount " + A, "retire mount " + A, "retire " + A, "mount " + B), phone.steps);
  assertEquals(B, phone.shown);
  show(shade, null);
  assertEquals(List.of("mount " + A, "retire mount " + A, "retire " + A, "mount " + B, "retire mount " + B, "retire " + B), phone.steps);
  assertEquals(null, phone.shown);
 }

 @Test public void aFailedRetirementKeepsTheNextAccountWaitingUntilItIsTriedAgain() {
  Phone phone = new Phone();
  AlphaAgentNoticeMount shade = mounted(phone);
  show(shade, A);
  phone.failProjectionRetirements = 1;
  phone.failRetirements = 1;
  show(shade, B);
  assertEquals(List.of("mount " + A, "retire mount " + A), phone.steps);
  assertEquals(A, phone.shown);
  show(shade, B);
  assertEquals(List.of("mount " + A, "retire mount " + A), phone.steps);
  show(shade, B);
  assertEquals(List.of("mount " + A, "retire mount " + A, "retire " + A, "mount " + B), phone.steps);
  assertEquals(2, phone.failures.size());
 }

 @Test public void aFailedMountIsTriedAgainAtTheNextSettle() {
  Phone phone = new Phone();
  AlphaAgentNoticeMount shade = mounted(phone);
  phone.failMounts = 1;
  show(shade, A);
  assertEquals(List.of(), phone.steps);
  show(shade, A);
  assertEquals(List.of("mount " + A), phone.steps);
  assertEquals(1, phone.failures.size());
  phone.reconnect = true;
  show(shade, A);
  show(shade, A);
  assertEquals(List.of("mount " + A, "retry connection " + A), phone.steps);
  assertEquals(A, phone.shown);
 }

 @Test public void aColdTapRequiresTheExactSignInEvenBeforeSettlement() {
  Phone phone = new Phone();
  phone.shown = A;
  var visit = mounted(phone);
  visit.follow(A, false);
  assertEquals(A, visit.admitted().owner());
  visit.follow(null, true);
  var restart = mounted(phone);
  restart.follow(B, false);
  assertEquals(null, restart.admitted());
  phone.failRetirements = 1;
  restart.settle();
  assertEquals(null, restart.admitted());
  assertEquals(A, phone.shown);
  restart.settle();
  assertEquals(List.of("retire " + A, "mount " + B), phone.steps);
  assertEquals(B, restart.admitted().owner());
 }

 @Test public void aFailedPresentationWriteCannotAdmitTapsOrPublish() {
  Phone phone = new Phone();
  phone.failWrites = 1;
  var shade = mounted(phone);
  shade.follow(A, false);
  assertEquals(null, shade.admitted());
  shade.settle();
  assertEquals(null, shade.admitted());
  assertEquals(List.of(), phone.steps);
  assertEquals(1, phone.failures.size());
  shade.settle();
  assertEquals(List.of("mount " + A), phone.steps);
  assertEquals(A, shade.admitted().owner());
 }

 @Test public void unreadableCustodySuspendsAdmissionButKeepsThePendingVisitForAFreshRead() {
  Phone phone = new Phone();
  phone.current = A;
  var shade = mounted(phone);
  assertTrue(shade.refresh(null));
  assertTrue(shade.settle());
  phone.unreadable = true;
  assertFalse(shade.refresh(null));
  assertEquals(null, shade.admitted());
  assertFalse(shade.settle());
  assertEquals(A, phone.shown);
  phone.unreadable = false;
  assertFalse(shade.refresh(null));
  assertTrue(shade.settle());
  assertEquals(A, shade.admitted().owner());
  assertEquals(List.of("mount " + A), phone.steps);
  phone.unreadable = true;
  assertFalse(shade.refresh(null));
  phone.current = B;
  phone.unreadable = false;
  assertTrue(shade.refresh(null));
  assertEquals(null, shade.admitted());
  assertTrue(shade.settle());
  assertEquals(B, shade.admitted().owner());
  assertFalse(shade.refresh(A));
  assertTrue(shade.settle());
  assertEquals(List.of("mount " + A, "retire mount " + A, "retire " + A, "mount " + B), phone.steps);
  assertTrue(shade.refresh(B));
  assertEquals(null, shade.admitted());
  assertTrue(shade.settle());
  assertEquals(B, shade.admitted().owner());
  phone.current = null;
  assertTrue(shade.refresh(null));
  assertTrue(shade.settle());
  assertEquals(null, phone.shown);
 }

 @Test public void coldReadFailureCannotClearAnExistingReceiptOrTrustOneWithNoMarker() {
  for (String marker : new String[] {A, null}) {
   Phone phone = new Phone();
   phone.shown = marker;
   phone.current = A;
   phone.surviving.add(A);
   phone.unreadable = true;
   var shade = mounted(phone);
   assertFalse(shade.refresh(null));
   assertFalse(shade.settle());
   assertEquals(marker, phone.shown);
   assertTrue(phone.surviving.contains(A));
   assertEquals(null, shade.admitted());
   phone.unreadable = false;
   assertTrue(shade.refresh(null));
   if (marker == null) {
    phone.failRetirements = 1;
    assertFalse(shade.settle());
    assertEquals(null, shade.admitted());
    assertEquals(null, phone.shown);
    assertTrue(phone.surviving.contains(A));
   }
   assertTrue(shade.settle());
   assertEquals(marker != null, phone.surviving.contains(A));
   assertEquals(A, phone.shown);
   assertEquals(A, shade.admitted().owner());
  }
 }

 @Test public void aColdExpiryCannotBeUndoneByRenewalBeforeTheWorkerRuns() {
  Phone phone = new Phone();
  phone.shown = A;
  phone.surviving.add(A);
  var shade = mounted(phone);
  shade.refresh(null);
  shade.refresh(A);
  phone.current = A;
  assertTrue(shade.refresh(null));
  assertEquals(null, shade.admitted());
  assertTrue(shade.settle());
  assertFalse(phone.surviving.contains(A));
  assertEquals(A, shade.admitted().owner());
 }

 @Test public void aRestartFinishesAnObservedExpiryEvenAfterRenewalAndAnInterruptedWithdrawal() {
  Phone phone = new Phone();
  phone.shown = phone.current = A;
  phone.surviving.add(A);
  var first = mounted(phone);
  first.refresh(null);
  assertEquals(A, first.admitted().owner());
  phone.pending = A;
  assertTrue(first.refresh(A));
  phone.failRetirements = 1;
  var resumed = mounted(phone);
  resumed.refresh(null);
  assertEquals(null, resumed.admitted());
  assertFalse(resumed.settle());
  assertEquals(A, phone.pending);
  assertTrue(phone.surviving.contains(A));
  var last = mounted(phone);
  last.refresh(null);
  assertEquals(null, last.admitted());
  assertTrue(last.settle());
  assertEquals(null, phone.pending);
  assertFalse(phone.surviving.contains(A));
  assertEquals(A, last.admitted().owner());
  var fresh = mounted(phone);
  fresh.refresh(null);
  assertEquals(A, fresh.admitted().owner());
 }

 @Test public void losingTheMarkerWhileMountedRequiresAnotherWithdrawalBeforeTapsResume() {
  Phone phone = new Phone();
  var shade = mounted(phone);
  show(shade, A);
  phone.shown = null;
  phone.surviving.add(A);
  phone.failRetirements = 1;
  assertFalse(shade.settle());
  assertEquals(null, shade.admitted());
  assertTrue(phone.surviving.contains(A));
  assertTrue(shade.settle());
  assertFalse(phone.surviving.contains(A));
  assertEquals(A, shade.admitted().owner());
 }

 @Test public void failedWatchAndPageReconnectWithoutAReadinessChangeAndStopOnRetirement() {
  var delays = new ArrayList<Integer>();
  var tasks = new java.util.ArrayDeque<Runnable>();
  var wakes = new ArrayList<String>();
  var retry = new AlphaAgentNoticesPlugin.Retry((seconds, task) -> {
   delays.add(seconds);
   tasks.add(task);
  });
  var feed = new AlphaAgentNoticesPlugin.FeedRetry(retry, () -> wakes.add("settle"));
  assertTrue(feed.start(false));
  feed.completed();
  assertFalse(feed.start(true));
  feed.failed();
  feed.failed();
  assertEquals(1, tasks.size());
  tasks.remove().run();
  assertTrue(feed.start(true));
  assertFalse(feed.start(false));
  feed.failed();
  feed.completed();
  tasks.remove().run();
  assertEquals(List.of("settle", "settle"), wakes);
  assertTrue(feed.start(true));
  feed.completed();
  assertFalse(feed.start(true));
  feed.failed();
  assertEquals(List.of(30, 60, 30), delays);
  feed.close();
  tasks.remove().run();
  feed.failed();
  assertTrue(tasks.isEmpty());
  assertFalse(feed.start(false));
  assertEquals(List.of("settle", "settle"), wakes);
 }

 @Test public void closingThePreviousWatchCannotReconnectTheReplacement() {
  var policy = new ChannelPolicy();
  policy.open(1L, "token");
  var tasks = new java.util.ArrayDeque<Runnable>();
  var retry = new AlphaAgentNoticesPlugin.Retry((seconds, task) -> tasks.add(task));
  var feed = new AlphaAgentNoticesPlugin.FeedRetry(retry, () -> {});
  assertTrue(feed.start(false));
  long first = feed.attempt();
  policy.subscribe("resident", "first", ChannelPolicy.Topic.NOTICES);
  feed.failed();
  feed.completed();
  tasks.remove().run();
  assertTrue(feed.start(true));
  var closed = (ChannelPolicy.Settled) policy.abort("resident", "first").out().get(0);
  feed.failed(first);
  long next = feed.attempt();
  policy.subscribe("resident", "next", ChannelPolicy.Topic.NOTICES);
  feed.completed();
  assertTrue(tasks.isEmpty());
  assertFalse(feed.start(true));
  var dropped = (ChannelPolicy.Settled) policy.lost(policy.pending().get(0).seq()).out().get(0);
  assertEquals(closed.outcome().kind(), dropped.outcome().kind());
  feed.failed(next);
  assertEquals(1, tasks.size());
 }

 @Test public void repeatedFailuresQueueOneRetryWithBoundedBackoffUntilRecovery() {
  var delays = new ArrayList<Integer>();
  var tasks = new java.util.ArrayDeque<Runnable>();
  var retry = new AlphaAgentNoticesPlugin.Retry((seconds, task) -> {
   delays.add(seconds);
   tasks.add(task);
  });
  Runnable fail = new Runnable() {
   @Override public void run() { retry.schedule(this); }
  };
  retry.schedule(fail);
  retry.schedule(fail);
  for (int round = 0; round < 7; round++) {
   assertEquals(1, tasks.size());
   tasks.remove().run();
  }
  assertEquals(List.of(30, 60, 120, 240, 480, 900, 900, 900), delays);
  retry.recovered();
  tasks.remove().run();
  assertTrue(tasks.isEmpty());
  retry.schedule(fail);
  assertEquals(Integer.valueOf(30), delays.get(delays.size() - 1));
 }

 @Test public void aStartTakesDownWhatAnAccountNoLongerSignedInLeft() {
  Phone phone = new Phone();
  phone.shown = A;
  show(mounted(phone), null);
  assertEquals(List.of("retire " + A), phone.steps);
  assertEquals(null, phone.shown);
  phone.shown = A;
  show(mounted(phone), B);
  assertEquals(List.of("retire " + A, "retire " + A, "mount " + B), phone.steps);
 }

 @Test public void onlyNoticesWithRoutesSupportedByTheCurrentBuildReachTheShade() {
  for (String shown : List.of("/slack/conversations/T1/C1", "/slack/conversations/T1/C1/1700000002.000100",
    "/slack/drafts/slack-draft-00000000-0000-4000-8000-000000000001", "/telegram/chats/user:2", "/telegram/proposals/2", "/chat")) {
   assertTrue(shown, AlphaAgentNoticeMount.shows(shown));
   assertTrue(shown, AlphaAgentNoticeMount.shows(shown, false));
   assertTrue(shown, AlphaAgentNoticeMount.shows(shown, true));
  }
  for (String headlessOnly : List.of("/reminders", "/calendar")) {
   assertEquals(headlessOnly, BuildConfig.ALPHA_CORE_HEADLESS, AlphaAgentNoticeMount.shows(headlessOnly));
   assertFalse(headlessOnly, AlphaAgentNoticeMount.shows(headlessOnly, false));
   assertTrue(headlessOnly, AlphaAgentNoticeMount.shows(headlessOnly, true));
  }
  for (String hidden : List.of("", "/chat/1", "/reminders/item", "/calendar/event", "/automations", "/tasks", "/clock", "/workflows/runs/1", "eliza://workflows/runs/1", "/slack", "/telegram/chats/user:0")) {
   assertFalse(hidden, AlphaAgentNoticeMount.shows(hidden));
   assertFalse(hidden, AlphaAgentNoticeMount.shows(hidden, false));
   assertFalse(hidden, AlphaAgentNoticeMount.shows(hidden, true));
  }
 }
}

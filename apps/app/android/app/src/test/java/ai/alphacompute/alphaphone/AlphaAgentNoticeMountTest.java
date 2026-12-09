// spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"; spec/app/platform/index.md, "The phone shows only the agent's notices that an app here opens from a tap: Slack's, Telegram's and Ask Alpha's"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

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
  String shown;
  int failRetirements, failMounts, failProjectionRetirements;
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
   if (failRetirements > 0) { failRetirements--; throw new IOException("receipts not saved"); }
   steps.add("retire " + owner);
  }

  @Override public String shown() { return shown; }

  @Override public void shown(String owner) { shown = owner; }
 }

 private static AlphaAgentNoticeMount mounted(Phone phone) { return new AlphaAgentNoticeMount(phone, phone.failures::add); }

 @Test public void anotherAccountIsShownOnlyAfterEveryNoticeOfTheFirstIsDown() {
  Phone phone = new Phone();
  AlphaAgentNoticeMount shade = mounted(phone);
  shade.settle(A);
  shade.settle(A);
  shade.settle(B);
  assertEquals(List.of("mount " + A, "retire mount " + A, "retire " + A, "mount " + B), phone.steps);
  assertEquals(B, phone.shown);
  shade.settle(null);
  assertEquals(List.of("mount " + A, "retire mount " + A, "retire " + A, "mount " + B, "retire mount " + B, "retire " + B), phone.steps);
  assertEquals(null, phone.shown);
 }

 @Test public void aFailedRetirementKeepsTheNextAccountWaitingUntilItIsTriedAgain() {
  Phone phone = new Phone();
  AlphaAgentNoticeMount shade = mounted(phone);
  shade.settle(A);
  phone.failProjectionRetirements = 1;
  phone.failRetirements = 1;
  shade.settle(B);
  assertEquals(List.of("mount " + A, "retire mount " + A), phone.steps);
  assertEquals(A, phone.shown);
  shade.settle(B);
  assertEquals(List.of("mount " + A, "retire mount " + A), phone.steps);
  shade.settle(B);
  assertEquals(List.of("mount " + A, "retire mount " + A, "retire " + A, "mount " + B), phone.steps);
  assertEquals(2, phone.failures.size());
 }

 @Test public void aFailedMountIsTriedAgainAtTheNextSettle() {
  Phone phone = new Phone();
  AlphaAgentNoticeMount shade = mounted(phone);
  phone.failMounts = 1;
  shade.settle(A);
  assertEquals(List.of(), phone.steps);
  shade.settle(A);
  assertEquals(List.of("mount " + A), phone.steps);
  assertEquals(1, phone.failures.size());
  phone.reconnect = true;
  shade.settle(A);
  shade.settle(A);
  assertEquals(List.of("mount " + A, "retry connection " + A), phone.steps);
  assertEquals(A, phone.shown);
 }

 @Test public void aStartTakesDownWhatAnAccountNoLongerSignedInLeft() {
  Phone phone = new Phone();
  phone.shown = A;
  mounted(phone).settle(null);
  assertEquals(List.of("retire " + A), phone.steps);
  assertEquals(null, phone.shown);
  phone.shown = A;
  mounted(phone).settle(B);
  assertEquals(List.of("retire " + A, "retire " + A, "mount " + B), phone.steps);
 }

 @Test public void onlySlackTelegramAndChatNoticesReachTheShade() {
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
  for (String hidden : List.of("", "/chat/1", "/automations", "/tasks", "/clock", "/workflows/runs/1", "eliza://workflows/runs/1", "/slack", "/telegram/chats/user:0")) {
   assertFalse(hidden, AlphaAgentNoticeMount.shows(hidden));
   assertFalse(hidden, AlphaAgentNoticeMount.shows(hidden, false));
   assertFalse(hidden, AlphaAgentNoticeMount.shows(hidden, true));
  }
 }
}

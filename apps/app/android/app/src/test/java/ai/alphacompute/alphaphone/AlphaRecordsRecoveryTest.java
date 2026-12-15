// spec/app/account/records.md, "Story: Restart after a failure that kept records"; spec/app/account/records.md, "Story: Reopen Alpha during a review"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.eliza.os.agent.AgentService;
import android.content.Context;
import android.provider.Settings;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaRecordsRecoveryTest {
  private static final AlphaRecordsRecovery.Failure FAILURE = new AlphaRecordsRecovery.Failure(
      new AlphaAgentCredentials.PreferenceVisit("scope", 3, "credential"), 7);

  private static final class Phone implements AlphaRecordsRecovery.Phone {
    AlphaRecordsRecovery.Failure current = FAILURE;
    int reads, archives, starts;
    int count = 3, archived = 3;
    boolean visible = true, pending, leaveOnRead, leaveOnWrite;
    String token;
    public boolean current(AlphaRecordsRecovery.Failure expected) { return visible && expected.equals(current); }
    public AgentService.Review read() {
      token = current.epoch() + ".read-" + (++reads);
      if (leaveOnRead) visible = false;
      return new AgentService.Review(token, count);
    }
    public boolean mark(AlphaRecordsRecovery.Failure failure) {
      if (pending) return false;
      pending = true;
      if (leaveOnWrite) visible = false;
      return true;
    }
    public int archive(String reviewed) {
      assertTrue(pending);
      assertEquals(token, reviewed);
      archives++;
      count -= archived;
      return archived;
    }
    public boolean settle(AlphaRecordsRecovery.Failure failure) { pending = false; return true; }
    public boolean restart(AlphaRecordsRecovery.Failure failure) { starts++; return true; }
  }

  @Test public void oneConfirmationUsesOnlyTheDisplayedTokenOnce() {
    var phone = new Phone();
    var review = new AlphaRecordsRecovery(FAILURE, phone);
    assertEquals(3, review.read());
    assertEquals(AlphaRecordsRecovery.Result.START_REQUESTED, review.approve());
    assertEquals(AlphaRecordsRecovery.Result.REFUSED, review.approve());
    assertEquals(1, phone.reads);
    assertEquals(1, phone.archives);
    assertEquals(1, phone.starts);
    assertFalse(phone.pending);
  }

  @Test public void ownerFailureOrFocusChangesRetireTheApproval() {
    for (var replacement : new AlphaRecordsRecovery.Failure[] {
        new AlphaRecordsRecovery.Failure(FAILURE.owner(), 8),
        new AlphaRecordsRecovery.Failure(new AlphaAgentCredentials.PreferenceVisit("scope", 4, "new"), 7),
        null }) {
      var phone = new Phone();
      var review = new AlphaRecordsRecovery(FAILURE, phone);
      assertEquals(3, review.read());
      if (replacement != null) phone.current = replacement;
      else phone.leaveOnWrite = true;
      assertEquals(AlphaRecordsRecovery.Result.REFUSED, review.approve());
      phone.visible = true;
      phone.current = FAILURE;
      assertEquals(AlphaRecordsRecovery.Result.REFUSED, review.approve());
      assertEquals(0, phone.archives);
      assertFalse(phone.pending);
    }
  }

  @Test public void appReviewWithholdsTheCountWhenTheVisitCannotBeConfirmed() throws Exception {
    var bridge = new AlphaRecordsRecovery.Bridge();
    var phone = new Phone();
    assertEquals("unavailable", bridge.review(null, phone).getString("kind"));
    assertEquals(0, phone.reads);
    phone.leaveOnRead = true;
    var reply = bridge.review(FAILURE, phone);
    assertEquals("unavailable", reply.getString("kind"));
    assertFalse(reply.has("retainedCount"));
    assertFalse(reply.has("reviewToken"));
    phone.visible = true;
    assertEquals("unavailable", bridge.archive(phone.token).getString("kind"));
    assertEquals(0, phone.archives);
  }

  @Test public void appConfirmationCannotFollowAChangedVisitOrReuseAnEarlierToken() throws Exception {
    var bridge = new AlphaRecordsRecovery.Bridge();
    var phone = new Phone();
    String stale = bridge.review(FAILURE, phone).getString("reviewToken");
    phone.current = new AlphaRecordsRecovery.Failure(new AlphaAgentCredentials.PreferenceVisit("scope", 4, "new"), 7);
    assertEquals("unavailable", bridge.archive(stale).getString("kind"));
    phone.current = FAILURE;
    assertEquals("unavailable", bridge.archive(stale).getString("kind"));
    String previous = bridge.review(FAILURE, phone).getString("reviewToken");
    var review = bridge.review(FAILURE, phone);
    assertEquals("reviewable", review.getString("kind"));
    assertEquals(3, review.getInt("retainedCount"));
    assertEquals("unavailable", bridge.archive(previous).getString("kind"));
    assertEquals(0, phone.archives);
    phone.pending = true; // The app journals this attempt before dispatch.
    String token = review.getString("reviewToken");
    var answer = bridge.archive(token);
    assertEquals("archived", answer.getString("kind"));
    assertEquals(3, answer.getInt("archivedCount"));
    assertEquals("unavailable", bridge.archive(token).getString("kind"));
    assertEquals(1, phone.archives);
    assertEquals(0, phone.starts);
  }

  @Test public void partialArchiveNeedsAnotherDisplayedReviewAndAnotherDecision() {
    var phone = new Phone();
    phone.archived = 1;
    var review = new AlphaRecordsRecovery(FAILURE, phone);
    assertEquals(3, review.read());
    assertEquals(AlphaRecordsRecovery.Result.RECHECK, review.approve());
    assertEquals(0, phone.starts);
    assertEquals(AlphaRecordsRecovery.Result.REFUSED, review.approve());
    assertEquals(2, review.read());
    phone.archived = 2;
    assertEquals(AlphaRecordsRecovery.Result.START_REQUESTED, review.approve());
    assertEquals(2, phone.archives);
    assertEquals(1, phone.starts);
  }

  @Test public void lostOrImpossibleReceiptNeverRestartsOrRedispatches() {
    for (int count : new int[] {-1, 4}) {
      var phone = new Phone();
      phone.archived = count;
      var review = new AlphaRecordsRecovery(FAILURE, phone);
      assertEquals(3, review.read());
      assertEquals(AlphaRecordsRecovery.Result.UNKNOWN, review.approve());
      assertTrue(phone.pending);
      assertEquals(AlphaRecordsRecovery.Result.REFUSED, review.approve());
      assertEquals(1, phone.archives);
      assertEquals(0, phone.starts);
    }
  }

  @Test public void unconfirmedAttemptSurvivesReopenAndAnUnreadableBootUntilARealReboot() {
    Context app = RuntimeEnvironment.getApplication();
    var resolver = app.getContentResolver();
    Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, 7);
    var failure = FAILURE;
    var phone = AlphaRecordsRecovery.phone(app, () -> true);
    assertTrue(phone.mark(failure));
    try {
      assertTrue(AlphaRecordsRecovery.pending(app, failure.owner().scope()));
      assertFalse(AlphaRecordsRecovery.pending(app, "other-account"));
      assertFalse(AlphaRecordsRecovery.phone(app, () -> true).mark(failure));
      Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, -1);
      assertTrue(AlphaRecordsRecovery.pending(app, failure.owner().scope()));
      Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, 8);
      assertFalse(AlphaRecordsRecovery.pending(app, failure.owner().scope()));
    } finally {
      phone.settle(failure);
    }
  }
}

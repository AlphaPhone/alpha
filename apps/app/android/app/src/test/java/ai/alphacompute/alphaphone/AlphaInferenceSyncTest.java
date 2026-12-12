// spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all"
package ai.alphacompute.alphaphone;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.eliza.os.agent.AgentChannel;
import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = android.app.Application.class)
public final class AlphaInferenceSyncTest {
  private final ArrayDeque<Runnable> work = new ArrayDeque<>();
  private final AtomicInteger updates = new AtomicInteger();
  private final AlphaInferenceSync sync = new AlphaInferenceSync(work::add, updates::incrementAndGet);

  private CompletableFuture<AgentChannel.Response> reply(byte[] request, String override, Object value) {
    try {
      JSONObject body = new JSONObject(new String(request, UTF_8));
      body.put("ok", true).put("activeModelId", body.get("modelId"));
      if (override != null) body.put(override, value);
      return CompletableFuture.completedFuture(new AgentChannel.Response(200, body.toString().getBytes(UTF_8)));
    } catch (JSONException invalid) {
      throw new AssertionError(invalid);
    }
  }

  private CompletableFuture<AgentChannel.Response> confirm(byte[] request) {
    return reply(request, null, null);
  }

  // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
  @Test public void aLocalTurnRequiresTheSameLaunchOrConfirmedModeRevision() {
    assertEquals(-1L, sync.localRevision(1));
    sync.confirmMode(1, "own-key");
    assertEquals(-1L, sync.localRevision(1));
    sync.confirmMode(2, "local");
    long first = sync.localRevision(2);
    assertTrue(first >= 0);
    assertEquals(-1L, sync.localRevision(3));
    sync.select(2, "cloud", "tiny", () -> true, this::confirm);
    assertEquals(-1L, sync.localRevision(2));
    work.remove().run();
    assertEquals(-1L, sync.localRevision(2));
    sync.select(2, "local", "tiny", () -> true, this::confirm);
    assertEquals(-1L, sync.localRevision(2));
    work.remove().run();
    assertTrue(sync.localRevision(2) > first);
    sync.select(2, "local", "tiny", () -> true, request -> reply(request, "mode", "cloud"));
    work.remove().run();
    assertEquals(-1L, sync.localRevision(2));
  }

  @Test public void failuresRemainClosedUntilRetryConfirmsWithoutReplayingAPrompt() {
    AtomicInteger attempts = new AtomicInteger();
    sync.select(5, "local", "tiny", () -> true, request -> {
      switch (attempts.incrementAndGet()) {
        case 1:
          var failed = new CompletableFuture<AgentChannel.Response>();
          failed.completeExceptionally(new IllegalStateException("NotReady"));
          return failed;
        case 2:
          return CompletableFuture.completedFuture(new AgentChannel.Response(503, null));
        default:
          return confirm(request);
      }
    });
    assertFalse(sync.admit(5));
    assertTrue(sync.admit(6));
    work.remove().run();
    assertEquals(2, attempts.get());
    assertFalse(sync.admit(5));
    assertFalse(sync.admit(5));
    assertEquals(1, work.size());
    work.remove().run();
    assertTrue(sync.admit(5));
    assertEquals(3, attempts.get());
    assertEquals(2, updates.get());
  }

  @Test public void aSilentModeSyncReleasesItsCallBeforeRetrying() {
    var silent = new CompletableFuture<AgentChannel.Response>() {
      @Override public AgentChannel.Response get(long timeout, TimeUnit unit) throws TimeoutException {
        throw new TimeoutException();
      }
    };
    AtomicInteger attempts = new AtomicInteger();
    sync.select(5, "local", "tiny", () -> true, request -> {
      if (attempts.incrementAndGet() == 1) return silent;
      assertTrue(silent.isCancelled());
      assertTrue(sync.pending(5));
      return confirm(request);
    });
    work.remove().run();
    assertEquals(2, attempts.get());
    assertTrue(sync.admit(5));
  }

  @Test public void malformedCrossedAndIncompleteReceiptsNeverReleaseTheHold() {
    for (Object[] wrong : new Object[][] {
        {"ok", "true"}, {"mode", "cloud"}, {"activeModelId", "other"},
        {"modeRevision", null}, {"modeRevision", 0}, {"modeRevision", "1"}}) {
      sync.select(5, "local", "tiny", () -> true, request -> reply(request, (String) wrong[0], wrong[1]));
      work.remove().run();
      assertTrue(sync.pending(5));
    }
    sync.select(5, "local", "tiny", () -> true,
        request -> CompletableFuture.completedFuture(new AgentChannel.Response(200, "{".getBytes(UTF_8))));
    work.remove().run();
    assertTrue(sync.pending(5));
  }

  @Test public void queuedStaleWorkIsSkippedAndAnInflightReceiptCannotOpenANewerSelection() {
    sync.select(5, "local", "old", () -> true, request -> { throw new AssertionError("retired request"); });
    sync.select(5, "cloud", "tiny", () -> true, request -> {
      sync.select(5, "local", "tiny", () -> true, this::confirm);
      return confirm(request);
    });
    work.remove().run();
    work.remove().run();
    assertFalse(sync.admit(5));
    work.remove().run();
    assertTrue(sync.admit(5));
    assertTrue(work.isEmpty());
  }

  @Test public void ownershipIsRecheckedBeforeAndAfterDispatchAndNewLaunchIsIndependent() {
    AtomicBoolean current = new AtomicBoolean(true);
    sync.select(5, "cloud", "tiny", current::get, request -> {
      current.set(false);
      return confirm(request);
    });
    work.remove().run();
    assertTrue(sync.pending(5));
    assertTrue(sync.admit(6));
    sync.select(5, "cloud", "tiny", current::get, request -> { throw new AssertionError("retired session"); });
    work.remove().run();
    assertFalse(sync.admit(5));
    sync.select(6, "local", "tiny", () -> true, this::confirm);
    while (!work.isEmpty()) work.remove().run();
    assertTrue(sync.admit(6));
  }

  @Test public void bothConversationAndFallbackTurnsAreGuardedWhileHistoryAndRecoveryRemainAvailable() {
    String messages = "/api/conversations/abc/messages";
    assertTrue(AlphaAgentService.isInferenceTurn("POST", messages));
    assertTrue(AlphaAgentService.isInferenceTurn("POST", messages + "/stream?client=assistant"));
    assertTrue(AlphaAgentService.isInferenceTurn("POST", "/api/chat"));
    assertTrue(AlphaAgentService.isInferenceTurn("POST", "/api/chat?stream=true"));
    for (String path : new String[] {"/api/turns/warm", "/api/triggers/weekly/execute",
        "/api/messages/reply-draft", "/api/workflow/phone/generate",
        "/api/client-devices/proposals/test-123/read-completion"}) {
      assertTrue(AlphaAgentService.isInferenceTurn("POST", path));
      assertTrue(AlphaAgentService.isInferenceTurn("POST", path + "?from=app"));
      assertFalse(AlphaAgentService.isInferenceTurn("POST", path + "/decision"));
      assertFalse(AlphaAgentService.isInferenceTurn("GET", path));
    }
    assertFalse(AlphaAgentService.isInferenceTurn("POST", "/api/triggers/a/b/execute"));
    assertFalse(AlphaAgentService.isInferenceTurn("POST", "/api/triggers//execute"));
    assertFalse(AlphaAgentService.isInferenceTurn("POST", "/api/client-devices/proposals/x/receipt"));
    assertFalse(AlphaAgentService.isInferenceTurn("POST", "/api/client-devices/proposals/x/y/read-completion"));
    assertFalse(AlphaAgentService.isInferenceTurn("GET", messages));
    assertFalse(AlphaAgentService.isInferenceTurn("POST", messages + "/abort"));
    assertFalse(AlphaAgentService.isInferenceTurn("GET", "/api/agent/status"));
    assertFalse(AlphaAgentService.isInferenceTurn("POST", "/api/alpha/local-llm/mode"));
  }
}

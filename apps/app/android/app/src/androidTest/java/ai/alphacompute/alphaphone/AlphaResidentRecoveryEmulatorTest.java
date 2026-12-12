package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import ai.eliza.os.agent.AgentService;
import android.content.Context;
import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Field;
import org.json.JSONObject;
import org.junit.Test;

public final class AlphaResidentRecoveryEmulatorTest {
  @Test public void dedicatedEmulatorRestartsAfterChildExitAndHonorsStop() throws Exception {
    assumeTrue(BuildConfig.DEBUG && BuildConfig.ALPHA_CORE_HEADLESS && AlphaVoiceEmulator.isEmulator());
    assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("residentRecovery")));
    Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(context);
    assertFalse(AlphaAgentService.hasCloudCredentials(context));
    assertFalse(AlphaAgentService.hasDirectLlmConfig(context));
    assertFalse(runner.isActive());
    try {
      AlphaAgentService.startLocalForSelfTest(context);
      long first = awaitServing(runner, 0L);
      AlphaAgentService.startLocalForSelfTest(context);
      assertEquals(first, AgentService.channel().policy().servingEpoch());
      Field child = AlphaLocalAgentRunner.class.getDeclaredField("childProcess");
      child.setAccessible(true);
      Process original = (Process) child.get(runner);
      assertNotNull(original);
      assertTrue(original.isAlive());
      original.destroyForcibly();
      long next = awaitServing(runner, first);
      assertTrue(next > first);
      assertFalse(original.isAlive());
      assertTrue(((Process) child.get(runner)).isAlive());
    } finally {
      runner.stop();
    }
    SystemClock.sleep(4_000L);
    assertFalse(runner.isActive());
    assertTrue(AgentService.channel().policy().servingEpoch() <= 0L);
  }

  private static long awaitServing(AlphaLocalAgentRunner runner, long after) {
    long end = SystemClock.elapsedRealtime() + 120_000L;
    do {
      JSONObject status = runner.statusJson();
      long epoch = status.optLong("epoch");
      if (epoch > after && runner.isRunning() && AgentService.channel().policy().servingEpoch() == epoch) return epoch;
      if ("failed".equals(status.optString("state"))) break;
      SystemClock.sleep(200L);
    } while (SystemClock.elapsedRealtime() < end);
    JSONObject status = runner.statusJson();
    throw new AssertionError("Resident did not become ready after epoch " + after + " ("
        + status.optString("state") + ", " + status.optString("failure") + ")");
  }
}

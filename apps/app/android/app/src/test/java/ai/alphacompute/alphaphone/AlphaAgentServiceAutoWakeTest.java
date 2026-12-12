package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Application;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaAgentServiceAutoWakeTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AlphaAgentService.resetAutoStartStateForTest();
        AlphaAgentService.clearOwnerStopped(app);
        RuntimeUpdatePause.configureStartAdmission(() -> true);
    }

    @After
    public void tearDown() {
        RuntimeUpdatePause.configureStartAdmission(() -> true);
        AlphaAgentService.resetAutoStartStateForTest();
        AlphaAgentService.clearOwnerStopped(app);
    }

    @Test
    public void shouldAutoStartOnEnsureEnforcesAllSafetyGates() {
        assertTrue(AlphaAgentService.shouldAutoStartOnEnsure("stopped", true, false, false, true, false));
        assertTrue(AlphaAgentService.shouldAutoStartOnEnsure("stopped", true, false, false, false, true));
        assertTrue(AlphaAgentService.shouldAutoStartOnEnsure("failed", true, false, false, false, true));
        assertTrue(AlphaAgentService.shouldAutoStartOnEnsure("", true, false, false, true, false));

        assertFalse(AlphaAgentService.shouldAutoStartOnEnsure("stopped", true, false, false, false, false));
        assertFalse(AlphaAgentService.shouldAutoStartOnEnsure("stopped", false, false, false, true, true));
        assertFalse(AlphaAgentService.shouldAutoStartOnEnsure("stopped", true, true, false, true, true));
        assertFalse(AlphaAgentService.shouldAutoStartOnEnsure("stopped", true, false, true, true, true));
        assertFalse(AlphaAgentService.shouldAutoStartOnEnsure("running", true, false, false, true, true));
        assertFalse(AlphaAgentService.shouldAutoStartOnEnsure("starting", true, false, false, true, true));
    }

    @Test
    public void ensureStartedIfEligibleRespectsUpdatePauseOwnerStopDebounceAndExceptions() {
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local");
        AtomicInteger starts = new AtomicInteger(0);
        AtomicBoolean paused = new AtomicBoolean(true);
        RuntimeUpdatePause.configureStartAdmission(() -> !paused.get());

        assertFalse(AlphaAgentService.ensureStartedIfEligibleAt(app, "test-paused", 10_000L, starts::incrementAndGet));
        assertEquals(0, starts.get());

        paused.set(false);
        AlphaAgentService.stopAgent(app);
        assertTrue(AlphaAgentService.isOwnerStopped(app));
        assertFalse(AlphaAgentService.ensureStartedIfEligibleAt(app, "test-owner-stopped", 10_000L, starts::incrementAndGet));
        assertEquals(0, starts.get());

        AlphaAgentService.clearOwnerStopped(app);
        assertFalse(AlphaAgentService.isOwnerStopped(app));
        assertTrue(AlphaAgentService.ensureStartedIfEligibleAt(app, "test-post-upgrade", 10_000L, starts::incrementAndGet));
        assertEquals(1, starts.get());

        assertFalse(AlphaAgentService.ensureStartedIfEligibleAt(app, "test-debounced", 11_000L, starts::incrementAndGet));
        assertEquals(1, starts.get());

        long afterDebounce = 10_000L + AlphaAgentService.AUTO_START_DEBOUNCE_MS;
        assertFalse(
            AlphaAgentService.ensureStartedIfEligibleAt(app, "test-fgs-blocked", afterDebounce, () -> {
                throw new IllegalStateException("ForegroundServiceStartNotAllowedException");
            })
        );

        long afterRetryWindow = afterDebounce + AlphaAgentService.AUTO_START_DEBOUNCE_MS;
        assertTrue(AlphaAgentService.ensureStartedIfEligibleAt(app, "test-retry", afterRetryWindow, starts::incrementAndGet));
        assertEquals(2, starts.get());
    }
}

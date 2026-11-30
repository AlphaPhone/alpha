package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaLocalAgentRunner;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * Verifies {@link AlphaPlatformBrokerService#keepGoogleConsent(boolean, boolean)} delegates to
 * {@link AlphaAgentService#keep} so consent persistence and zero-cloud local runner restarts stay unified.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaPlatformBrokerConsentTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AlphaAgentService.stopAgent(app);
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud");
        app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown() {
        AlphaAgentService.stopAgent(app);
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud");
        app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    public void brokerKeepGoogleConsentPersistsThroughAlphaAgentServiceInLocalMode() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        AlphaAgentService.startAgent(app);
        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.isActive());

        AlphaPlatformBrokerService broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        assertTrue(broker.keepGoogleConsent(true, false));

        SharedPreferences prefs = app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE);
        assertTrue(prefs.getBoolean("google-gmail-changes", false));
        assertFalse(prefs.getBoolean("google-calendar-edits", true));
        assertTrue("Broker consent update in local mode must keep local runner active", runner.isActive());
    }
}

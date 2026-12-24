// spec/app/account/index.md, "Story: Have the agent running"; spec/app/account/index.md, "A start takes the next number and launches the agent, or joins the one the phone already runs"; spec/app/account/index.md, "The agent is down once the phone confirms that it stopped, and a stop it did not confirm is shown and can be tried again"; spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.ipc.HostedInference;
import ai.alphacompute.alphaphone.overlay.AlphaBootReceiver;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import ai.alphacompute.alphaphone.contacts.AlphaContactsBridge;
import ai.alphacompute.alphaphone.signal.AlphaSignalBridge;
import ai.alphacompute.alphaphone.ipc.AlphaAgentBrokerService;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.IAlphaAgentBroker;
import ai.alphacompute.ipc.IAlphaEventCallback;
import ai.alphacompute.ipc.IAlphaRequestCallback;
import ai.alphacompute.localllm.AlphaLocalChatTemplate;
import ai.alphacompute.localllm.AlphaLocalInferenceHost;
import ai.alphacompute.localllm.AlphaLocalModelManager;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentConfig;
import ai.eliza.os.agent.AgentDirectories;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.HealthPolicy;
import ai.eliza.os.agent.inference.InferenceHost;
import ai.eliza.os.agent.inference.InferencePolicy;
import ai.eliza.voice.LocalInferenceHost;
import ai.eliza.voice.VoiceAssets;
import ai.eliza.plugins.securestore.nativeonly.JsonCredentialSlots;
import ai.eliza.plugins.securestore.nativeonly.NativeSecureStore;
import ai.eliza.plugins.signin.CredentialPolicy;
import ai.eliza.plugins.signin.DeviceCredentialStore;
import ai.eliza.plugins.signin.DeviceCustody;
import android.app.Application;
import android.app.KeyguardManager;
import android.app.Service;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.PowerManager;
import android.os.UserManager;
import androidx.work.Configuration;
import androidx.work.testing.SynchronousExecutor;
import androidx.work.testing.WorkManagerTestInitHelper;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BiConsumer;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.util.ReflectionHelpers;

/**
 * Verifies zero-cloud local runner handoff in {@link AlphaAgentService} and {@link AlphaLocalAgentRunner}:
 * handing off from {@link AgentService} returns {@code START_NOT_STICKY} without leaking the foreground
 * service, preserves the newly launched local runtime across {@code AlphaAgentService.onDestroy()}, and
 * still performs full teardown on explicit stop.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = AlphaAgentServiceLocalHandoffTest.TestSlots.class,
    instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
public final class AlphaAgentServiceLocalHandoffTest {
    @Implements(value = NativeSecureStore.class, isInAndroidSdk = false)
    public static final class TestSlots {
        private final Map<String, String> slots = new LinkedHashMap<>();

        @Implementation protected String get(String key) { return slots.get(key); }
        @Implementation protected void set(String key, String value) { slots.put(key, value); }
        @Implementation protected boolean remove(String key) { return slots.remove(key) != null; }
    }

    private Application app;

    static void resetRunnerForApplication(Application app) {
        var previous = AlphaLocalAgentRunner.shared(app);
        if (ReflectionHelpers.getField(previous, "appContext") != app) {
            assertTrue(previous.stopAndAwait(5_000L));
            ScheduledThreadPoolExecutor launches = ReflectionHelpers.getField(previous, "serial");
            launches.shutdown();
            ReflectionHelpers.setStaticField(AlphaLocalAgentRunner.class, "instance", null);
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        resetRunnerForApplication(app);
        RuntimeUpdatePause.configureStartAdmission(() -> true);
        setUserForeground(true);
        AlphaAgentService.stopRuntime(app);
        AlphaAgentService.clearOwnerStopped(app);
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud");
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_AI_MODE, "cloud");
        app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown() {
        RuntimeUpdatePause.configureStartAdmission(() -> true);
        setUserForeground(true);
        AlphaAgentService.stopRuntime(app);
        AlphaAgentService.clearOwnerStopped(app);
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud");
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_AI_MODE, "cloud");
        app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().clear().commit();
    }

    private void setUserForeground(boolean foreground) {
        UserManager users = app.getSystemService(UserManager.class);
        if (users != null) {
            Shadows.shadowOf(users).setUserForeground(foreground);
        }
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void localHandoffStartCommandReturnsNotStickyAndPreservesLocalRuntimeOnDestroy() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        assertTrue(AlphaAgentService.shouldUseLocalRunner(app));

        ServiceController<AlphaAgentService> controller = Robolectric.buildService(AlphaAgentService.class).create();
        Intent startIntent = new Intent(app, AlphaAgentService.class).setAction(AgentService.ACTION_START);
        int startMode = controller.get().onStartCommand(startIntent, 0, 7);

        assertEquals(Service.START_NOT_STICKY, startMode);
        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        assertTrue("Local runner must be immediately active after handoff", runner.isActive());
        assertNotEquals("stopped", AlphaAgentService.status(app).optString("state"));

        controller.destroy();

        assertTrue(
            "AlphaAgentService.onDestroy() during local handoff must not tear down the active local runner",
            runner.isActive()
        );

        AlphaAgentService.stopAgent(app);
        assertFalse(runner.isActive());
    }

    // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void ownerStopDuringServiceAdmissionCannotBeOvertakenByALocalLaunch() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        var controller = Robolectric.buildService(AlphaAgentService.class).create();
        var caller = Thread.currentThread();
        var checked = new AtomicBoolean();
        RuntimeUpdatePause.configureStartAdmission(() -> {
            if (Thread.currentThread() == caller && checked.compareAndSet(false, true)) {
                try {
                    CompletableFuture.runAsync(() -> AlphaAgentService.stopForOwner(app)).get(5, TimeUnit.SECONDS);
                } catch (Exception blocked) {
                    throw new AssertionError("Owner Stop blocked by service admission", blocked);
                }
            }
            return true;
        });
        try {
            var start = new Intent(app, AlphaAgentService.class).setAction(AgentService.ACTION_START);
            assertEquals(Service.START_NOT_STICKY, controller.get().onStartCommand(start, 0, 7));
            assertTrue(checked.get());
            assertTrue(AlphaAgentService.isOwnerStopped(app));
            assertFalse(runner.isActive());
            RuntimeUpdatePause.configureStartAdmission(() -> true);
            assertEquals(Service.START_NOT_STICKY, controller.get().onStartCommand(null, 0, 8));
            assertFalse(runner.isActive());
        } finally {
            RuntimeUpdatePause.configureStartAdmission(() -> true);
            controller.destroy();
        }
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void staleCloudRestartCannotResetTheLocalLaunchOrItsRetryBudget() throws Exception {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        var controller = Robolectric.buildService(AlphaAgentService.class).create();
        var restart = new Intent(app, AlphaAgentService.class).setAction(AgentService.ACTION_RESTART);
        try {
            RuntimeUpdatePause.configureStartAdmission(() -> false);
            assertEquals(Service.START_NOT_STICKY, controller.get().onStartCommand(restart, 0, 1));
            assertFalse(runner.isActive());
            RuntimeUpdatePause.configureStartAdmission(() -> true);
            ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(app));
            long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
                ReflectionHelpers.ClassParameter.from(boolean.class, true));
            assertEquals(Service.START_NOT_STICKY, controller.get().onStartCommand(restart, 0, 2));
            assertEquals(epoch, runner.statusJson().getLong("epoch"));

            ReflectionHelpers.setField(runner, "restartAttempt", 4);
            ReflectionHelpers.callInstanceMethod(runner, "failOrScheduleRestartLocked",
                ReflectionHelpers.ClassParameter.from(long.class, epoch),
                ReflectionHelpers.ClassParameter.from(String.class, "exit"),
                ReflectionHelpers.ClassParameter.from(String.class, "Exited"));
            assertTrue(runner.exhausted());
            assertEquals(Service.START_NOT_STICKY, controller.get().onStartCommand(null, 0, 3));
            runner.requestLaunch(Map.of(), null, null, AlphaLocalAgentRunner.LaunchReason.HANDOFF);
            assertTrue(runner.exhausted());
            assertEquals(epoch, runner.statusJson().getLong("epoch"));
        } finally {
            RuntimeUpdatePause.configureStartAdmission(() -> true);
            controller.destroy();
        }
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void explicitActionStopInLocalModeStopsLocalRunner() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        AlphaAgentService.startAgent(app);
        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.isActive());

        ServiceController<AlphaAgentService> controller = Robolectric.buildService(AlphaAgentService.class).create();
        Intent stopIntent = new Intent(app, AlphaAgentService.class).setAction(AgentService.ACTION_STOP);
        int startMode = controller.get().onStartCommand(stopIntent, 0, 11);

        assertEquals(Service.START_NOT_STICKY, startMode);
        assertFalse("Explicit ACTION_STOP must deactivate the local runner", runner.isActive());

        controller.destroy();
        assertFalse(runner.isActive());
    }

    @Test
    public void localRunnerLifecycleTransitionsAreSynchronousAndRaceFree() throws Exception {
        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        assertFalse(runner.isActive());

        runner.start(Map.of("ALPHA_LLM_MODE", "local"), null);
        assertTrue(runner.isActive());
        assertNotEquals("stopped", runner.statusJson().optString("state"));
        long firstEpoch = runner.statusJson().optLong("epoch", 0L);
        assertTrue("Local runner must report a positive epoch while starting", firstEpoch > 0L);

        runner.stop();
        assertFalse(runner.isActive());
        assertEquals("stopped", runner.statusJson().optString("state"));
        assertEquals(0L, runner.statusJson().optLong("epoch", -1L));

        runner.start(Map.of("ALPHA_LLM_MODE", "local"), null);
        assertTrue("start() immediately after stop() must remain active", runner.isActive());
        long secondEpoch = runner.statusJson().optLong("epoch", 0L);
        assertTrue("Each local launch must advance epoch monotonically", secondEpoch > firstEpoch);

        runner.stop();
        assertFalse(runner.isActive());
        assertEquals("stopped", runner.statusJson().optString("state"));
        assertStalePayloadCannotPublish(false);
        assertStalePayloadCannotPublish(true);
        assertRetryClaimsOnlyItsOriginalChannel(false);
        assertRetryClaimsOnlyItsOriginalChannel(true);
    }

    @Test
    public void localLaunchSurvivesProcessRestartAndClockRollbackWithoutReusingHandoffEpochs() {
        var store = app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE);
        long prior = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1);
        assertTrue(store.edit().putLong("last-local-epoch", prior).commit());
        var runner = ReflectionHelpers.callConstructor(AlphaLocalAgentRunner.class,
            ReflectionHelpers.ClassParameter.from(Context.class, app));
        ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(app));
        long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
            ReflectionHelpers.ClassParameter.from(boolean.class, true));
        assertTrue(epoch > prior);
        try {
            boolean ready = ReflectionHelpers.callInstanceMethod(runner, "publishReadyChannel",
                ReflectionHelpers.ClassParameter.from(long.class, epoch),
                ReflectionHelpers.ClassParameter.from(Path.class, app.getCacheDir().toPath().resolve("local.sock")),
                ReflectionHelpers.ClassParameter.from(String.class, "local"));
            assertTrue(ready);
            assertEquals(epoch, store.getLong("last-local-epoch", 0L));
        } finally {
            AgentService.channel().retire(epoch);
        }
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void signingOutInLocalModeRestoresTheRunnerUnlessAnUpdateHoldsIt() {
        var runner = AlphaLocalAgentRunner.shared(app);
        AlphaAgentService.onCloudSignInSettled(app, "signed-out");
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        assertTrue(runner.isActive());
        AlphaAgentService.stopRuntime(app);
        RuntimeUpdatePause.configureStartAdmission(() -> false);
        AlphaAgentService.onCloudSignInSettled(app, "signed-out");
        assertStoppedSnapshot(runner);
        RuntimeUpdatePause.configureStartAdmission(() -> true);
        AlphaAgentService.onCloudSignInSettled(app, "signed-out");
        assertTrue(runner.isActive());
        assertFalse(AlphaAgentService.suiteStatus(app).has("ownerScope"));
        setUserForeground(false);
        AlphaAgentService.onCloudCredentialNotice(app, false);
        assertStoppedSnapshot(runner);
    }

    private void signIn(DeviceCredentialStore store, String user, String org) {
        int attempt = store.beginSignIn();
        var account = new CredentialPolicy.Account(user, org);
        String id = "cred-" + attempt;
        long expires = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(30);
        var token = new DeviceCredentialStore.Token(id, "test-fixture-" + id, account, expires);
        assertEquals(DeviceCredentialStore.Kept.KEPT, store.tokenAnswered(attempt, token));
        assertEquals(DeviceCredentialStore.Outcome.ACCEPTED, store.acknowledged(attempt, id, expires));
    }

    // spec/app/account/provider.md, "The owner's own key is selected only while a text key is saved"
    @Test
    public void missingOwnKeyCannotBorrowTheSignedInCloudLaunchOrDispatchAfterAHotSwitch() throws Exception {
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        try {
            signIn(store, "alice", "first");
            assertTrue(AlphaAgentService.hasCloudCredentials(app));
            var credentials = new AlphaAgentCredentials(app);
            var channel = AgentService.channel();
            long epoch = channel.policy().firstOpenable(1L);
            String path = "/api/conversations/thread/messages/stream";
            try (var seal = credentials.storageKey(credentials.current().account(), epoch)) {
                assertTrue(channel.open(epoch, ai.eliza.os.agent.LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("fake.sock")));
                try {
                    var prior = AlphaAgentService.servingSession(app);
                    assertTrue(prior != null);
                    assertTrue(AlphaAgentService.admitsInference(epoch, "POST", path));
                    assertTrue(AlphaAgentService.admitsInference(epoch, "POST", "/api/turns/warm"));
                    assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "own-key"));
                    assertTrue(AlphaAgentService.hasCloudCredentials(app));
                    assertNull(AlphaAgentService.servingSession(app));
                    assertFalse(AlphaAgentService.admitsInference(epoch, "POST", path));
                    assertFalse(AlphaAgentService.admitsInference(epoch, "POST", "/api/turns/warm"));
                    assertTrue(AlphaAgentService.admitsInference(epoch, "GET", path));
                    AlphaAgentService.dispatchMode(app, prior, () -> org.junit.Assert.fail("stale Cloud session"));
                    AlphaAgentService.onCloudCredentialNotice(app, true);
                    assertFalse(AlphaAgentService.ensureStartedIfEligibleAt(app, "test", 15_000L,
                        () -> org.junit.Assert.fail("missing provider cannot auto-start Cloud")));
                    assertFalse(AlphaAgentService.isOwnerStopped(app));
                    assertFalse(AlphaLocalAgentRunner.shared(app).isActive());
                    JSONObject status = AlphaAgentService.suiteStatus(app);
                    assertEquals("failed", status.getString("state"));
                    assertEquals("config", status.getString("failure"));
                    assertTrue(status.getString("error").contains("Settings"));
                    assertFalse(status.has("ownerScope"));
                    assertFalse(status.has("inferenceProvider"));
                    assertNull(AlphaAgentService.inferenceDisclosure(app));
                } finally {
                    channel.retire(epoch);
                }
            }
        } finally {
            store.signOut();
        }
    }

    @Test
    public void missingOwnKeyBlocksExplicitAndSdkRestartsUntilTheOwnerChangesTheirChoice() throws Exception {
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        try {
            signIn(store, "alice", "first");
            AlphaAgentService.stopForOwner(app);
            assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "own-key"));
            AlphaAgentService.startAgent(app);
            AlphaAgentService.restartAgent(app);
            AlphaAgentService.ensureAgentStarted(app);
            assertFalse(AlphaAgentService.isOwnerStopped(app));
            assertEquals("config", AlphaAgentService.status(app).getString("failure"));
            assertFalse(AlphaLocalAgentRunner.shared(app).isActive());
            ServiceController<AlphaAgentService> controller = Robolectric.buildService(AlphaAgentService.class).create();
            try {
                var service = controller.get();
                var start = new Intent(app, AlphaAgentService.class).setAction(AgentService.ACTION_RESTART);
                assertEquals(Service.START_NOT_STICKY, service.onStartCommand(start, 0, 7));
                var env = new LinkedHashMap<String, String>();
                var refusal = assertThrows(AgentService.LaunchRefused.class, () -> service.configureLaunch(env));
                assertTrue(refusal.getMessage().contains("provider key"));
                assertTrue(env.isEmpty());
            } finally {
                controller.destroy();
            }
            AlphaAgentService.stopForOwner(app);
            assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud"));
            AlphaAgentService.onDirectConfigChanged(app);
            assertTrue(AlphaAgentService.isOwnerStopped(app));
            assertFalse(AlphaAgentService.shouldUseLocalRunner(app));
            assertTrue(AlphaAgentService.hasCloudCredentials(app));
            assertFalse(AlphaAgentService.status(app).has("failure"));
        } finally {
            store.signOut();
        }
    }

    private static final class Journal implements DeviceCredentialStore.Slots {
        final Map<String, String> values = new LinkedHashMap<>();
        boolean locked;
        boolean full;

        @Override public String read(String slot) {
            if (locked) throw new IllegalStateException("test-only private failure");
            return values.get(slot);
        }
        @Override public void write(String slot, String value) {
            if (full) throw new IllegalStateException("test-only private failure");
            values.put(slot, value);
        }
        @Override public void remove(String slot) { values.remove(slot); }

        DeviceCredentialStore open(java.util.function.LongSupplier now) {
            return new DeviceCredentialStore(this, DeviceCredentialStore.authorityDigest(BuildConfig.CLOUD_API_ORIGIN), now);
        }
    }

    // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
    @Test
    public void unreadableStopJournalRefusesReleaseAndKeepsTheResidentQuiet() {
        Context blocked = new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                if ("alpha_agent_lifecycle".equals(name)) throw new IllegalStateException("Storage unavailable");
                return super.getSharedPreferences(name, mode);
            }
        };
        assertFalse(AlphaAgentService.stopForOwner(blocked));
        assertTrue(AlphaAgentService.isOwnerStopped(app));
        assertTrue(AlphaAgentService.stopForOwner(app));
        assertFalse(AlphaAgentService.clearOwnerStopped(blocked));
        assertTrue(AlphaAgentService.isOwnerStopped(app));
        AlphaAgentService.resetAutoStartStateForTest();
        assertTrue(AlphaAgentService.isOwnerStopped(app));
        assertTrue(AlphaAgentService.clearOwnerStopped(app));
        AlphaAgentService.resetAutoStartStateForTest();
        assertFalse(AlphaAgentService.isOwnerStopped(app));
    }

    private static final class CloudStarts extends ContextWrapper {
        int starts;
        boolean restricted;

        CloudStarts(Context context) { super(context); }

        @Override public Context getApplicationContext() { return this; }

        @Override public android.content.ComponentName startForegroundService(Intent service) {
            assertEquals(AgentService.ACTION_START, service.getAction());
            assertEquals(AlphaAgentService.class.getName(), service.getComponent().getClassName());
            starts++;
            if (restricted) throw new IllegalStateException("Background start deferred");
            return service.getComponent();
        }
    }

    // spec/agent/index.md, "An unreadable credential store pauses startup and preserves the current account"
    @Test
    public void cloudRecoveryStartsOnceForTheForegroundOwnerAndHonorsAPersistedStop() {
        var context = new CloudStarts(app);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        try {
            var unavailable = new AtomicBoolean(true);
            var startup = new AlphaApplication.CredentialStartup(() -> {
                if (unavailable.getAndSet(false)) throw new IllegalStateException("Journal unavailable");
                return store;
            }, (reader, initial) -> assertEquals("alice", reader.current().account().userId()),
                () -> AlphaApplication.resumeAfterCredentialRecovery(context, true));
            startup.run();
            assertEquals(0, context.starts);
            startup.run();
            startup.run();
            assertEquals(1, context.starts);

            AlphaApplication.resumeAfterCredentialRecovery(context, false);
            setUserForeground(false);
            AlphaApplication.resumeAfterCredentialRecovery(context, true);
            setUserForeground(true);
            RuntimeUpdatePause.configureStartAdmission(() -> false);
            AlphaApplication.resumeAfterCredentialRecovery(context, true);
            RuntimeUpdatePause.configureStartAdmission(() -> true);
            assertEquals(1, context.starts);

            AlphaAgentService.stopForOwner(context);
            AlphaAgentService.resetAutoStartStateForTest();
            AlphaApplication.resumeAfterCredentialRecovery(context, true);
            assertTrue(AlphaAgentService.isOwnerStopped(context));
            assertEquals(1, context.starts);

            store.signOut();
            AlphaApplication.resumeAfterCredentialRecovery(context, true);
            assertEquals(1, context.starts);
            signIn(store, "bob", "second");
            AlphaApplication.resumeAfterCredentialRecovery(context, true);
            assertFalse(AlphaAgentService.isOwnerStopped(context));
            assertEquals(2, context.starts);
        } finally {
            store.signOut();
        }
    }

    // spec/agent/index.md, "An unreadable credential store pauses startup and preserves the current account"
    @Test
    public void aDeferredCloudWakeDoesNotRepeatOrFailTheCredentialNotification() {
        var context = new CloudStarts(app);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        try {
            context.restricted = true;
            AlphaAgentService.onCloudCredentialNotice(context, true);
            assertEquals(1, context.starts);
            assertEquals("alice", store.current().account().userId());
            context.restricted = false;
            AlphaAgentService.onCloudCredentialNotice(context, true);
            assertEquals(2, context.starts);
        } finally {
            store.signOut();
        }
    }

    // spec/app/account/session.md, "Confirming waits for a turn in flight, holds the agent, then asks the phone to remove the sign-in, and only the phone's answer signs out"
    @Test
    public void settingsDrainsRepliesWithoutWaitingForSubscriptionsOrStoppingAReplacement() throws Exception {
        var context = new CloudStarts(app);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        var runner = AlphaLocalAgentRunner.shared(app);
        var policy = AgentService.channel().policy();
        var renderer = ChannelPolicy.CallerKind.RENDERER;
        var original = policy.gate(renderer).served();
        long publishedEpoch = 0L;
        String path = "/api/conversations/thread/messages/stream";
        try {
            assertTrue(policy.loadRouteTable(renderer, new org.json.JSONArray()
                .put(new JSONObject().put("method", "POST")
                    .put("path", "/api/conversations/{id}/messages/stream").put("stream", true)).toString()));
            for (boolean renew : new boolean[] { false, true }) {
                assertTrue(runner.stopAndAwait(5_000L));
                signIn(store, "alice", "first");
                var credential = ((CredentialPolicy.Custody.Active) store.state().custody()).credentialId();
                ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(context));
                long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
                    ReflectionHelpers.ClassParameter.from(boolean.class, true));
                ReflectionHelpers.setField(runner, "childEpoch", epoch);
                boolean ready = ReflectionHelpers.callInstanceMethod(runner, "publishReadyChannel",
                    ReflectionHelpers.ClassParameter.from(long.class, epoch),
                    ReflectionHelpers.ClassParameter.from(Path.class, app.getCacheDir().toPath().resolve("local.sock")),
                    ReflectionHelpers.ClassParameter.from(String.class, "local"));
                assertTrue(ready);
                publishedEpoch = epoch;
                assertTrue(policy.subscribe("overlay", "watch", ChannelPolicy.Topic.VOICE).allowed());
                var replies = new LinkedHashMap<String, AgentChannel.Listener>();
                var delivered = new AtomicReference<String>();
                var listener = new AgentChannel.Listener() {
                    @Override public void head(String id, long index, int status, Map<String, String> headers) {}
                    @Override public void chunk(String id, long index, byte[] data) {}
                    @Override public void event(String id, long index, JSONObject event) {}
                    @Override public void eventData(String id, String data) { delivered.set(data); }
                    @Override public void settled(String id, ChannelPolicy.Outcome outcome, byte[] data) { delivered.set(id); }
                };
                for (String id : java.util.List.of("reply", "other")) {
                    assertTrue(AlphaAgentService.dispatchChecked(policy, epoch, "POST", path, false, listener, watched -> {
                        replies.put(id, watched);
                        return policy.ask(renderer, "overlay", id, "POST", path, true,
                            "{}".getBytes(StandardCharsets.UTF_8), java.util.List.of()).allowed();
                    }));
                }
                var interrupted = AlphaAgentService.beginSettingsSignOut(context, credential);
                try {
                    assertFalse(interrupted.drained().isDone());
                    Thread.currentThread().interrupt();
                    assertFalse(AlphaAgentService.awaitSettingsSignOut(context, interrupted));
                    assertTrue(Thread.currentThread().isInterrupted());
                } finally {
                    Thread.interrupted();
                    AlphaAgentService.finishSettingsSignOut(context, interrupted);
                }
                assertTrue(runner.isRunning());
                assertEquals(epoch, policy.servingEpoch());
                var hold = AlphaAgentService.beginSettingsSignOut(context, credential);
                try {
                    replies.get("reply").eventData("reply", "text");
                    assertEquals("text", delivered.get());
                    for (var entry : replies.entrySet()) {
                        assertFalse(hold.drained().isDone());
                        assertTrue(policy.abort("overlay", entry.getKey()).allowed());
                        entry.getValue().settled(entry.getKey(), ChannelPolicy.Outcome.ABORTED, null);
                        assertEquals(entry.getKey(), delivered.get());
                    }
                    assertTrue(hold.drained().isDone());
                    assertEquals(1, policy.pending().size());
                    assertFalse(AlphaAgentService.admitsInference(epoch, "POST", path));
                    assertTrue(AlphaAgentService.admitsInference(epoch, "GET", "/api/status"));
                    if (renew) {
                        store.signOut();
                        signIn(store, "alice", "first");
                        assertNotEquals(credential, ((CredentialPolicy.Custody.Active) store.state().custody()).credentialId());
                    }
                    assertEquals(!renew, AlphaAgentService.awaitSettingsSignOut(context, hold));
                    assertEquals(renew, runner.isRunning());
                    assertEquals(renew ? epoch : 0L, policy.servingEpoch());
                } finally {
                    AlphaAgentService.finishSettingsSignOut(context, hold);
                }
                store.signOut();
            }
        } finally {
            policy.loadRoutes(renderer, original);
            try {
                assertTrue(runner.stopAndAwait(5_000L));
            } finally {
                if (publishedEpoch != 0L) AgentService.channel().retire(publishedEpoch);
                store.signOut();
            }
        }
    }

    // spec/app/account/session.md, "Confirming waits for a turn in flight, holds the agent, then asks the phone to remove the sign-in, and only the phone's answer signs out"
    @Test
    public void settingsChecksBothSupervisorsEvenWhenProviderStatusHidesTheResident() throws Exception {
        var context = new CloudStarts(app);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var credential = ((CredentialPolicy.Custody.Active) store.state().custody()).credentialId();
        var runner = AlphaLocalAgentRunner.shared(app);
        try {
            refuseLocalPayload(runner);
            var failed = AlphaAgentService.beginSettingsSignOut(context, credential);
            assertTrue(failed != null && !failed.resume());
            try {
                assertTrue(AlphaAgentService.awaitSettingsSignOut(context, failed));
            } finally {
                AlphaAgentService.finishSettingsSignOut(context, failed);
            }
            assertTrue(runner.exhausted());
            assertTrue(runner.stopAndAwait(5_000L));
            assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "own-key"));
            ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(context));
            ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
                ReflectionHelpers.ClassParameter.from(boolean.class, true));
            assertEquals("config", AlphaAgentService.status(context).getString("failure"));
            var hidden = AlphaAgentService.beginSettingsSignOut(context, credential);
            assertTrue(hidden != null && hidden.resume());
            try {
                assertTrue(AlphaAgentService.awaitSettingsSignOut(context, hidden));
                assertFalse(runner.isActive());
                assertEquals("config", AlphaAgentService.status(context).getString("failure"));
                var channel = AgentService.channel();
                long epoch = channel.policy().firstOpenable(1L);
                assertTrue(channel.open(epoch, ai.eliza.os.agent.LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("fake.sock")));
                try {
                    assertFalse(AlphaAgentService.settingsSupervisorsStopped(context));
                } finally {
                    channel.retire(epoch);
                }
            } finally {
                AlphaAgentService.finishSettingsSignOut(context, hidden);
            }
            assertEquals(0, context.starts);
        } finally {
            store.signOut();
        }
    }

    // spec/app/account/session.md, "Confirming waits for a turn in flight, holds the agent, then asks the phone to remove the sign-in, and only the phone's answer signs out"
    @Test
    public void settingsDrainsALoneLauncherRequestWhenItsChannelRetires() throws Exception {
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        var channel = AgentService.channel();
        var policy = channel.policy();
        var renderer = ChannelPolicy.CallerKind.RENDERER;
        var routes = policy.gate(renderer).served();
        AgentSocketClient client = ReflectionHelpers.getField(channel, "client");
        var connecting = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        long epoch = policy.firstOpenable(1L);
        String path = "/api/chat";
        try {
            signIn(store, "alice", "first");
            assertTrue(policy.loadRouteTable(renderer, new org.json.JSONArray()
                .put(new JSONObject().put("method", "POST").put("path", path).put("stream", false)).toString()));
            ReflectionHelpers.setField(channel, "client", new AgentSocketClient(socket -> {
                connecting.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                throw new java.io.IOException("Closed before connecting");
            }, System::nanoTime));
            assertTrue(channel.open(epoch, ai.eliza.os.agent.LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("launcher.sock")));
            var failure = new AtomicReference<String>();
            var data = new JSObject().put("id", "turn").put("method", "POST").put("path", path).put("body", new JSObject());
            new AlphaAgentPlugin().request(new PluginCall(null, "ElizaAgent", "test", "request", data) {
                @Override public void reject(String message, String code, Exception cause, JSObject details) {
                    failure.set(code);
                }
            });
            assertTrue(connecting.await(5, TimeUnit.SECONDS));
            var hold = AlphaAgentService.beginSettingsSignOut(app, store.current().credentialId());
            assertTrue(hold != null);
            try {
                assertFalse(hold.drained().isDone());
                assertTrue(channel.retire(epoch));
                assertEquals("Restarted", failure.get());
                assertTrue(policy.pending().isEmpty());
                assertTrue(AlphaAgentService.awaitSettingsSignOut(app, hold));
                assertTrue(hold.drained().isDone());
            } finally {
                AlphaAgentService.finishSettingsSignOut(app, hold);
            }
        } finally {
            release.countDown();
            channel.retire(epoch);
            ReflectionHelpers.setField(channel, "client", client);
            policy.loadRoutes(renderer, routes);
            store.signOut();
        }
    }

    // spec/app/account/session.md, "Confirming waits for a turn in flight, holds the agent, then asks the phone to remove the sign-in, and only the phone's answer signs out"
    @Test
    public void aLauncherTurnAllowsItsReadCompletionAndNativeCancellationSealsFurtherTurns() throws Exception {
        var context = new CloudStarts(app);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        var policy = AgentService.channel().policy();
        var renderer = ChannelPolicy.CallerKind.RENDERER;
        var original = policy.gate(renderer).served();
        var connecting = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var channel = new AgentChannel(policy, new ai.eliza.os.agent.AgentSocketClient(socket -> {
            connecting.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            throw new java.io.IOException("Closed before connecting");
        }, System::nanoTime));
        long epoch = policy.firstOpenable(1L);
        String path = "/api/chat";
        String completion = "/api/client-devices/proposals/read/read-completion";
        try {
            signIn(store, "alice", "first");
            var credential = ((CredentialPolicy.Custody.Active) store.state().custody()).credentialId();
            assertTrue(policy.loadRouteTable(renderer, new org.json.JSONArray()
                .put(new JSONObject().put("method", "POST").put("path", path).put("stream", false))
                .put(new JSONObject().put("method", "POST").put("path", completion).put("stream", false)).toString()));
            assertTrue(channel.open(epoch, ai.eliza.os.agent.LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("blocked.sock")));
            assertTrue(AlphaAgentService.dispatchChecked(policy, epoch, "POST", path, false,
                () -> policy.ask(renderer, "launcher", "turn", "POST", path, false,
                    "{}".getBytes(StandardCharsets.UTF_8), java.util.List.of()).allowed()));
            var hold = AlphaAgentService.beginSettingsSignOut(context, credential);
            assertTrue(hold != null);
            try {
                assertFalse(hold.drained().isDone());
                assertFalse(AlphaAgentService.admitsInference(epoch, "POST", path));
                assertTrue(AlphaAgentService.admitsInference(epoch, "POST", completion + "?source=phone"));
                var read = AlphaAgentService.requestChecked(channel, epoch, renderer, "POST", completion,
                    "{}".getBytes(StandardCharsets.UTF_8), Map.of());
                assertTrue(connecting.await(5, TimeUnit.SECONDS));
                assertTrue(policy.abort("launcher", "turn").allowed());
                assertFalse(hold.drained().isDone());
                assertTrue(read.cancel(true));
                assertTrue(policy.pending().isEmpty());
                assertTrue(hold.drained().isDone());
                assertFalse(AlphaAgentService.admitsInference(epoch, "POST", completion));
                assertFalse(AlphaAgentService.dispatchChecked(policy, epoch, "POST", path, false,
                    () -> { throw new AssertionError("Launcher turn bypassed sign-out"); }));
                assertTrue(AlphaAgentService.dispatchChecked(policy, epoch, "GET", "/api/status", false, () -> true));
            } finally {
                AlphaAgentService.finishSettingsSignOut(context, hold);
            }
            assertTrue(AlphaAgentService.admitsInference(epoch, "POST", path));
        } finally {
            release.countDown();
            channel.retire(epoch);
            policy.loadRoutes(renderer, original);
            store.signOut();
        }
    }

    // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
    @Test
    public void splitAccountOwnerStartRequiresTheReviewedSignInAndAnUnheldPhone() {
        var context = new CloudStarts(app);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        String settings = "ai.alphacompute.os.settings";
        String field = "agentStartReview";
        var credential = ((CredentialPolicy.Custody.Active) store.state().custody()).credentialId();
        try {
            AlphaAgentService.stopForOwner(context);
            AlphaAgentService.resetAutoStartStateForTest();
            AlphaAgentService.ensureSettingsAgent(context, credential);
            assertFalse(AlphaAgentService.suiteStatus(context, "ai.alphacompute.os.overlay").has(field));
            String paused = AlphaAgentService.suiteStatus(context, settings).optString(field);
            assertFalse(paused.isBlank());
            RuntimeUpdatePause.configureStartAdmission(() -> false);
            assertFalse(AlphaAgentService.startSettingsAgent(context, paused, credential));
            RuntimeUpdatePause.configureStartAdmission(() -> true);
            assertTrue(AlphaAgentService.isOwnerStopped(context));
            String stale = AlphaAgentService.suiteStatus(context, settings).optString(field);
            assertFalse(stale.isBlank());
            store.signOut();
            signIn(store, "alice", "first");
            assertFalse(AlphaAgentService.startSettingsAgent(context, stale, credential));
            assertEquals(0, context.starts);

            var next = ((CredentialPolicy.Custody.Active) store.state().custody()).credentialId();
            assertNotEquals(credential, next);
            AlphaAgentService.stopForOwner(context);
            String current = AlphaAgentService.suiteStatus(context, settings).optString(field);
            assertFalse(AlphaAgentService.startSettingsAgent(context, current, credential));
            AlphaAgentService.ensureSettingsAgent(context, next);
            assertTrue(AlphaAgentService.isOwnerStopped(context));
            assertEquals(0, context.starts);
            assertTrue(AlphaAgentService.startSettingsAgent(context, current, next));
            assertFalse(AlphaAgentService.startSettingsAgent(context, current, next));
            assertFalse(AlphaAgentService.isOwnerStopped(context));
            assertEquals(1, context.starts);
        } finally {
            store.signOut();
        }
    }

    // spec/app/account/session.md, "Confirming waits for a turn in flight, holds the agent, then asks the phone to remove the sign-in, and only the phone's answer signs out"
    @Test
    public void settingsFailureLeavesAnExplicitStopAloneAndNeverResumesAReplacementOwner() throws Exception {
        var context = new CloudStarts(app);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var credential = ((CredentialPolicy.Custody.Active) store.state().custody()).credentialId();
        try {
            AlphaAgentService.stopForOwner(context);
            AlphaAgentService.resetAutoStartStateForTest();
            assertNull(AlphaAgentService.beginSettingsSignOut(context, "wrong"));
            var stopped = AlphaAgentService.beginSettingsSignOut(context, credential);
            assertTrue(stopped != null);
            try {
                assertTrue(AlphaAgentService.awaitSettingsSignOut(context, stopped));
                assertNull(AlphaAgentService.beginSettingsSignOut(context, credential));
                AlphaAgentService.ensureSettingsAgent(context, credential);
            } finally {
                AlphaAgentService.finishSettingsSignOut(context, stopped);
            }
            AlphaAgentService.ensureSettingsAgent(context, credential);
            assertTrue(AlphaAgentService.isOwnerStopped(context));
            assertEquals(0, context.starts);

            AlphaAgentService.clearOwnerStopped(context);
            var runner = AlphaLocalAgentRunner.shared(app);
            for (String ending : java.util.List.of("cancel", "stop", "switch")) {
                assertTrue(runner.stopAndAwait(5_000L));
                ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(context));
                ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
                    ReflectionHelpers.ClassParameter.from(boolean.class, true));
                var hold = AlphaAgentService.beginSettingsSignOut(context, credential);
                assertTrue(hold != null && hold.resume());
                try {
                    AlphaAgentService.finishSettingsSignOut(context, stopped);
                    AlphaAgentService.ensureSettingsAgent(context, credential);
                    assertTrue(AlphaAgentService.awaitSettingsSignOut(context, hold));
                    if ("stop".equals(ending)) AlphaAgentService.stopForOwner(context);
                    if ("switch".equals(ending)) {
                        store.signOut();
                        signIn(store, "bob", "second");
                        assertFalse(AlphaAgentService.awaitSettingsSignOut(context, hold));
                    }
                } finally {
                    AlphaAgentService.finishSettingsSignOut(context, hold);
                }
                assertEquals(1, context.starts);
                if ("stop".equals(ending)) {
                    assertTrue(AlphaAgentService.isOwnerStopped(context));
                    AlphaAgentService.clearOwnerStopped(context);
                }
            }
            AlphaAgentService.ensureSettingsAgent(context, credential);
            assertEquals(1, context.starts);
            AlphaAgentService.ensureSettingsAgent(context, ((CredentialPolicy.Custody.Active) store.state().custody()).credentialId());
            assertEquals(2, context.starts);
        } finally {
            store.signOut();
        }
    }

    // spec/app/account/index.md, "A start takes the next number and launches the agent, or joins the one the phone already runs"
    @Test
    public void launcherOnlyOwnerStartClearsStopAndOnlyTheHoldingPageEndsItsChange() {
        var context = new CloudStarts(app);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var automatic = AlphaAgentService.LauncherLifecycle.request(true, false);
        var explicit = AlphaAgentService.LauncherLifecycle.request(true, true);
        var transport = AlphaAgentService.LauncherLifecycle.request(false, true);
        try (var page = new AlphaAgentService.LauncherLifecycle();
             var overlay = new AlphaAgentService.LauncherLifecycle()) {
            assertTrue(page.stop(context, false));
            AlphaAgentService.resetAutoStartStateForTest();
            assertFalse(page.start(context, automatic));
            assertFalse(overlay.start(context, transport));
            assertFalse(overlay.start(context, AlphaAgentService.LauncherLifecycle.Start.RESTART));
            assertEquals("unavailable", AlphaAgentService.LauncherLifecycle.refused().optString("state"));
            assertTrue(AlphaAgentService.isOwnerStopped(context));
            assertEquals(0, context.starts);

            assertTrue(page.start(context, explicit));
            assertFalse(AlphaAgentService.isOwnerStopped(context));
            assertEquals(1, context.starts);

            assertTrue(page.stop(context, true));
            assertFalse(AlphaAgentService.isOwnerStopped(context));
            AlphaAgentService.ensureAgentStarted(context);
            assertFalse(page.start(context, transport));
            assertFalse(overlay.start(context, automatic));
            assertFalse(overlay.start(context, explicit));
            assertFalse(page.start(context, explicit));
            assertFalse(page.start(context, transport));
            assertEquals(1, context.starts);
            assertTrue(page.start(context, automatic));
            assertEquals(2, context.starts);

            assertTrue(page.stop(context, true));
            AlphaAgentService.stopForOwner(context);
            assertFalse(page.start(context, automatic));
            assertTrue(AlphaAgentService.isOwnerStopped(context));
            assertEquals(2, context.starts);
            assertTrue(page.stop(context, true));
            page.close();
            assertFalse(page.start(context, explicit));
            assertFalse(overlay.start(context, automatic));
            assertTrue(overlay.start(context, explicit));
            assertEquals(3, context.starts);
        } finally {
            store.signOut();
        }
    }

    // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
    @Test
    public void launcherOwnerReviewEndsAtReauthenticationOrANewerStop() {
        var context = new CloudStarts(app);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var automatic = AlphaAgentService.LauncherLifecycle.Start.AUTOMATIC;
        var explicit = AlphaAgentService.LauncherLifecycle.Start.OWNER;
        try (var page = new AlphaAgentService.LauncherLifecycle()) {
            AlphaAgentService.stopForOwner(context);
            assertFalse(page.start(context, automatic));
            store.signOut();
            signIn(store, "alice", "first");
            assertFalse(page.start(context, explicit));
            assertEquals(0, context.starts);
            AlphaAgentService.stopForOwner(context);
            assertFalse(page.start(context, automatic));
            AlphaAgentService.stopForOwner(context);
            assertFalse(page.start(context, explicit));
            assertTrue(AlphaAgentService.isOwnerStopped(context));
            assertEquals(0, context.starts);
            assertTrue(page.start(context, explicit));
            assertEquals(1, context.starts);
        } finally {
            store.signOut();
        }
    }

    // spec/app/account/index.md, "Story: Reopen Alpha"
    @Test
    public void interruptedJoinChangeRequiresItsOwnConfirmedRetryAndReviewedOwnerStart() throws Exception {
        var context = new CloudStarts(app);
        android.provider.Settings.Global.putInt(app.getContentResolver(), android.provider.Settings.Global.BOOT_COUNT, 11);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var ordinary = new JSONObject().put("resident", true).put("temporary", true);
        var joined = new JSONObject(ordinary.toString()).put("cancelledJoin", true);
        var automatic = AlphaAgentService.LauncherLifecycle.Start.AUTOMATIC;
        var owner = AlphaAgentService.LauncherLifecycle.Start.OWNER;
        try (var restored = new AlphaAgentService.LauncherLifecycle();
             var other = new AlphaAgentService.LauncherLifecycle()) {
            try (var original = new AlphaAgentService.LauncherLifecycle()) {
                assertFalse(original.stop(context, new JSONObject().put("resident", true).put("cancelledJoin", true)));
                assertTrue(original.stop(context, joined));
            }
            AlphaAgentService.resetAutoStartStateForTest();
            assertEquals("JoinedChange", restored.checkStop(context, false));
            assertEquals("JoinedChange", other.checkStop(context, false));
            assertFalse(restored.stop(context, ordinary));
            assertTrue(restored.stop(context, joined));
            assertFalse(restored.start(context, automatic));
            assertFalse(restored.start(context, owner));
            assertTrue(AlphaLocalAgentRunner.shared(context).settledForSignOut().get(5, TimeUnit.SECONDS));
            assertEquals("", restored.checkStop(context, true));
            assertEquals("retired", other.checkStop(context, false, true));
            assertFalse(other.start(context, owner));
            assertFalse(other.start(context, automatic));
            assertFalse(restored.start(context, automatic));
            assertFalse(AlphaAgentService.isOwnerStopped(context));
            AlphaAgentService.stopForOwner(context);
            assertFalse(restored.start(context, owner));
            assertTrue(AlphaAgentService.isOwnerStopped(context));
            assertFalse(restored.start(context, automatic));
            assertEquals(0, context.starts);
            assertTrue(restored.start(context, owner));
            assertEquals(1, context.starts);
        } finally {
            store.signOut();
        }
    }

    // spec/app/account/index.md, "Story: Reopen Alpha"
    @Test
    public void pendingLauncherStopBlocksRecoveryUntilTheReviewingPageConfirmsItsOwnRetry() throws Exception {
        var context = new CloudStarts(app);
        android.provider.Settings.Global.putInt(app.getContentResolver(), android.provider.Settings.Global.BOOT_COUNT, 11);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var temporary = new JSONObject().put("resident", true).put("temporary", true);
        try (var restored = new AlphaAgentService.LauncherLifecycle();
             var other = new AlphaAgentService.LauncherLifecycle()) {
            try (var original = new AlphaAgentService.LauncherLifecycle()) {
                assertTrue(original.stop(context, temporary));
            }
            AlphaAgentService.resetAutoStartStateForTest();
            AlphaAgentService.ensureAgentStarted(context);
            assertEquals(0, context.starts);
            assertFalse(AlphaAgentService.isOwnerStopped(context));
            assertEquals("ForChange", restored.checkStop(context, false));
            assertEquals("ForChange", other.checkStop(context, false));
            assertFalse(other.start(context, AlphaAgentService.LauncherLifecycle.Start.OWNER));
            assertEquals("unavailable", other.checkStop(context, true));
            assertTrue(restored.stop(context, temporary));
            assertEquals("unavailable", other.checkStop(context, true));
            assertFalse(other.stop(context, temporary));
            assertTrue(AlphaLocalAgentRunner.shared(context).settledForSignOut().get(5, TimeUnit.SECONDS));
            assertEquals("", restored.checkStop(context, true));
            assertEquals("retired", other.checkStop(context, false, true));
            assertFalse(other.stop(context, temporary));
            assertEquals("", other.checkStop(context, false));
            assertFalse(other.start(context, AlphaAgentService.LauncherLifecycle.Start.AUTOMATIC));
            assertTrue(restored.start(context, AlphaAgentService.LauncherLifecycle.Start.AUTOMATIC));
            assertEquals(1, context.starts);
        } finally {
            store.signOut();
        }
    }

    // spec/app/account/index.md, "Rechecking the phone keeps the current stop and retires a superseded retry"
    @Test
    public void launcherConfirmsBothSupervisorsEvenWhenTheProviderHidesTheirStatus() throws Exception {
        android.provider.Settings.Global.putInt(app.getContentResolver(), android.provider.Settings.Global.BOOT_COUNT, 11);
        var channel = AgentService.channel();
        var runner = AlphaLocalAgentRunner.shared(app);
        try (var page = new AlphaAgentService.LauncherLifecycle()) {
            assertTrue(page.stop(app, new JSONObject().put("resident", true).put("temporary", true)));
            assertTrue(runner.settledForSignOut().get(5, TimeUnit.SECONDS));
            assertEquals("stopped", AlphaAgentService.status(app).getString("state"));
            long epoch = channel.policy().firstOpenable(1L);
            assertTrue(channel.open(epoch, ai.eliza.os.agent.LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("held.sock")));
            try {
                assertEquals("settling", page.checkStop(app, true));
                assertEquals("ForChange", page.checkStop(app, false));
            } finally {
                channel.retire(epoch);
            }
            assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "own-key"));
            assertEquals("config", AlphaAgentService.status(app).getString("failure"));
            assertEquals("", page.checkStop(app, true));
            assertEquals("", page.checkStop(app, false));
        }
    }

    // spec/app/account/index.md, "Story: Reopen Alpha"
    @Test
    public void rebootRetiresTheRetryButOnlyANewVisitRetiresAnOwnerStop() throws Exception {
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        var boot = android.provider.Settings.Global.BOOT_COUNT;
        android.provider.Settings.Global.putInt(app.getContentResolver(), boot, 11);
        var cancel = new JSONObject().put("resident", true);
        signIn(store, "alice", "first");
        try (var original = new AlphaAgentService.LauncherLifecycle();
             var reopened = new AlphaAgentService.LauncherLifecycle()) {
            assertTrue(original.stop(app, cancel));
            AlphaAgentService.resetAutoStartStateForTest();
            assertEquals("Cancelled", reopened.checkStop(app, false));
            android.provider.Settings.Global.putInt(app.getContentResolver(), boot, 12);
            assertEquals("", reopened.checkStop(app, false));
            assertTrue(AlphaAgentService.isOwnerStopped(app));
            assertFalse(original.stop(app, cancel));
            assertTrue(reopened.stop(app, cancel));
            store.signOut();
            signIn(store, "alice", "first");
            assertEquals("retired", reopened.checkStop(app, false, true));
            assertFalse(reopened.stop(app, cancel));
            assertFalse(AlphaAgentService.isOwnerStopped(app));
            assertEquals("", reopened.checkStop(app, false));

            store.signOut();
            assertTrue(reopened.stop(app, new JSONObject().put("resident", true).put("erasing", true)));
            assertEquals("Erased", original.checkStop(app, false));
            signIn(store, "bob", "second");
            store.signOut();
            assertFalse(original.stop(app, cancel));
            assertEquals("", original.checkStop(app, false));
        } finally {
            store.signOut();
        }
    }

    @Test
    public void corruptJournalAndMissingKeyNeverBecomeASignedOutDeviceBeforeRecovery() {
        Journal journal = new Journal();
        var store = journal.open(System::currentTimeMillis);
        signIn(store, "alice", "first");
        String record = journal.values.keySet().stream().filter(key -> key.endsWith(":credential")).findFirst().orElseThrow();
        String key = journal.values.keySet().stream().filter(name -> name.endsWith(":key:1")).findFirst().orElseThrow();
        String saved = journal.values.put(record, "{broken");
        var installed = new AtomicLong();
        var resumed = new AtomicLong();
        var startup = new AlphaApplication.CredentialStartup(() -> journal.open(System::currentTimeMillis), (reader, initial) -> {
            assertEquals("alice", reader.current().account().userId());
            assertEquals(reader.current().keyExpiresAt(), initial.at());
            assertEquals(AlphaAgentNoticesPlugin.presentationOf(reader.current().account(), reader.current().ownerGeneration()), initial.visit());
            installed.incrementAndGet();
        }, resumed::incrementAndGet);
        startup.run();
        assertEquals(0L, installed.get());
        assertEquals("{broken", journal.values.get(record));
        journal.values.put(record, saved);
        String secret = journal.values.remove(key);
        startup.run();
        assertEquals(0L, installed.get());
        journal.values.put(key, "{broken");
        startup.run();
        assertEquals(0L, installed.get());
        assertEquals(0L, resumed.get());
        journal.values.put(key, secret);
        startup.run();
        startup.run();
        assertEquals(1L, installed.get());
        assertEquals(1L, resumed.get());
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void unreadableStorageBlocksOwnerAndSignOutAndBacksOffUntilWritesSucceed() {
        Journal journal = new Journal();
        journal.locked = true;
        var reads = new AtomicLong();
        var installed = new AtomicLong();
        var resumed = new AtomicLong();
        var startup = new AlphaApplication.CredentialStartup(() -> {
            reads.incrementAndGet();
            return journal.open(System::currentTimeMillis);
        }, (reader, initial) -> {
            assertNull(initial);
            assertEquals(null, reader.current());
            installed.incrementAndGet();
        }, resumed::incrementAndGet);
        AlphaApplication alpha = new AlphaApplication();
        alpha.attachBaseContext(new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return alpha; }
        });
        ReflectionHelpers.setField(alpha, "credentialStartup", startup);
        startup.run();
        JSONObject state = AlphaAgentService.suiteStatus(alpha);
        assertEquals("failed", state.optString("state"));
        assertEquals("credential", state.optString("failure"));
        assertFalse(state.has("ownerScope") || state.has("alertOwnerScope"));
        assertFalse(state.toString().contains("private failure"));
        assertEquals(null, AlphaAgentCredentials.owner(alpha));
        // Changing the configured mode triggers its own wake-up using the supplied application.
        assertTrue(AlphaPreferencesProvider.writeForCore(alpha, AlphaIpcContract.KEY_LLM_MODE, "local"));
        AlphaAgentService.ensureAgentStarted(alpha);
        AlphaAgentService.startAgent(alpha);
        AlphaAgentService.restartAgent(alpha);
        assertFalse(AlphaLocalAgentRunner.shared(app).isActive());
        var refusal = new AtomicReference<String>();
        new AlphaCoreSignInHost(alpha).dispatch("settings", "signOut", new JSONObject(),
            result -> org.junit.Assert.fail("unavailable storage cannot confirm sign-out"), (code, detail) -> refusal.set(code));
        assertEquals("unavailable", refusal.get());
        AlphaAgentService.stopForOwner(alpha);
        var main = Shadows.shadowOf(android.os.Looper.getMainLooper());
        main.idleFor(java.time.Duration.ofSeconds(1));
        assertEquals(1L, reads.get());
        journal.locked = false;
        journal.full = true;
        main.idleFor(java.time.Duration.ofSeconds(1));
        assertEquals(2L, reads.get());
        assertEquals(0L, installed.get());
        journal.full = false;
        main.idleFor(java.time.Duration.ofSeconds(5));
        assertEquals(2L, reads.get());
        main.idleFor(java.time.Duration.ofSeconds(1));
        assertEquals(3L, reads.get());
        assertEquals(1L, installed.get());
        assertEquals(1L, resumed.get());
        assertTrue(AlphaApplication.credentialsReady(alpha));
        AlphaAgentService.ensureAgentStarted(alpha);
        assertFalse(AlphaLocalAgentRunner.shared(app).isActive());
        AlphaAgentService.startAgent(app);
        assertTrue(AlphaLocalAgentRunner.shared(app).isActive());
    }

    // Robolectric can reuse the process across different Application and credential journals.
    private void resetNoticeFixture() throws Exception {
        ExecutorService settling = ReflectionHelpers.getStaticField(AlphaAgentNoticesPlugin.class, "SETTLING");
        settling.submit(() -> {
            synchronized (ReflectionHelpers.getStaticField(AlphaAgentNoticesPlugin.class, "LOCK")) {
                AlphaAgentNoticesPlugin.Retry retries = ReflectionHelpers.getStaticField(AlphaAgentNoticesPlugin.class, "retries");
                retries.recovered();
                ReflectionHelpers.setStaticField(AlphaAgentNoticesPlugin.class, "shade", null);
                ReflectionHelpers.setStaticField(AlphaAgentNoticesPlugin.class, "tapped", null);
            }
        }).get(5, TimeUnit.SECONDS);
    }

    private void observeNotices(DeviceCredentialStore store) throws Exception {
        AlphaAgentNoticesPlugin.observe(app, store, null, null);
        ExecutorService settling = ReflectionHelpers.getStaticField(AlphaAgentNoticesPlugin.class, "SETTLING");
        settling.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    // spec/app/platform/index.md, "A tap opens what its notice is about only when the phone showed that notice for the account signed in now"
    @Test
    @Config(application = Application.class, manifest = Config.NONE)
    public void pendingAgentTapChecksTheLiveAccountEvenBeforeTheSignOutCallbackRuns() throws Exception {
        resetNoticeFixture();
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        String owner = AlphaAgentNoticesPlugin.presentation(store);
        var tap = new AlphaAgentNoticesPlugin.Tap("token", "alpha://chat", owner);
        ReflectionHelpers.setStaticField(AlphaAgentNoticesPlugin.class, "tapped", tap);
        assertNull(AlphaAgentNoticesPlugin.waiting(app));
        observeNotices(store);
        ReflectionHelpers.setStaticField(AlphaAgentNoticesPlugin.class, "tapped", tap);
        try {
            assertEquals(tap, AlphaAgentNoticesPlugin.waiting(app));
            assertFalse(AlphaAgentNoticesPlugin.consume(app, "other"));
            store.signOut();
            assertNull(AlphaAgentNoticesPlugin.waiting(app));
            signIn(store, "alice", "first");
            assertFalse(owner.equals(AlphaAgentNoticesPlugin.presentation(store)));
            assertFalse(owner.equals(AlphaAgentNoticesPlugin.ownerOf(store.current().account())));
            assertNull(AlphaAgentNoticesPlugin.waiting(app));
            assertFalse(AlphaAgentNoticesPlugin.consume(app, tap.token()));
            store.signOut();
            signIn(store, "bob", "second");
            assertNull(AlphaAgentNoticesPlugin.waiting(app));
            assertFalse(AlphaAgentNoticesPlugin.consume(app, tap.token()));
            var next = new AlphaAgentNoticesPlugin.Tap("next", "alpha://chat", AlphaAgentNoticesPlugin.presentation(store));
            ReflectionHelpers.setStaticField(AlphaAgentNoticesPlugin.class, "tapped", next);
            assertFalse(AlphaAgentNoticesPlugin.consume(app, next.token()));
            observeNotices(store);
            ReflectionHelpers.setStaticField(AlphaAgentNoticesPlugin.class, "tapped", next);
            assertTrue(AlphaAgentNoticesPlugin.consume(app, next.token()));
            assertFalse(AlphaAgentNoticesPlugin.consume(app, next.token()));
        } finally {
            store.signOut();
            observeNotices(store);
            resetNoticeFixture();
        }
    }

    // spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"
    @Test
    @Config(application = Application.class, manifest = Config.NONE)
    public void aLapsedCredentialDutyCannotTurnAStorageFaultIntoSignOut() throws Exception {
        resetNoticeFixture();
        var now = new AtomicLong(System.currentTimeMillis());
        var journal = new Journal();
        var store = journal.open(now::get);
        int attempt = store.beginSignIn();
        var old = new DeviceCredentialStore.Token("old", "fixture", new CredentialPolicy.Account("bob", "second"), now.get() + 1000);
        assertEquals(DeviceCredentialStore.Kept.KEPT, store.tokenAnswered(attempt, old));
        assertEquals(DeviceCredentialStore.Outcome.ACCEPTED, store.acknowledged(attempt, "old", old.keyExpiresAt()));
        signIn(store, "alice", "first");
        String owner = AlphaAgentNoticesPlugin.presentation(store);
        var shown = app.getSharedPreferences("alpha-agent-notices", Context.MODE_PRIVATE);
        assertTrue(shown.edit().putString("owner", owner).commit());
        ExecutorService settling = ReflectionHelpers.getStaticField(AlphaAgentNoticesPlugin.class, "SETTLING");
        AlphaAgentNoticesPlugin.observe(app, store, null, null);
        settling.submit(() -> {}).get(5, TimeUnit.SECONDS);
        var tap = new AlphaAgentNoticesPlugin.Tap("waiting", "alpha://chat", owner);
        ReflectionHelpers.setStaticField(AlphaAgentNoticesPlugin.class, "tapped", tap);
        journal.full = true;
        now.addAndGet(1000);
        assertThrows(DeviceCredentialStore.StorageFailure.class, () -> AlphaAgentNoticesPlugin.presentation(store));
        try {
            AlphaAgentNoticesPlugin.observe(app, store, null, null);
            settling.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(owner, shown.getString("owner", null));
            assertNull(AlphaAgentNoticesPlugin.waiting(app));
            assertEquals(tap, ReflectionHelpers.getStaticField(AlphaAgentNoticesPlugin.class, "tapped"));
            journal.full = false;
            assertEquals(owner, AlphaAgentNoticesPlugin.presentation(store));
            ReflectionHelpers.callStaticMethod(AlphaLocalAgentRunner.class, "notifyReadyObservers");
            ExecutorService ready = ReflectionHelpers.getStaticField(AlphaLocalAgentRunner.class, "NOTICES");
            ready.submit(() -> {}).get(5, TimeUnit.SECONDS);
            settling.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(owner, shown.getString("owner", null));
            AlphaAgentNoticeMount shade = ReflectionHelpers.getStaticField(AlphaAgentNoticesPlugin.class, "shade");
            org.junit.Assert.assertNotNull(shade.admitted());
            assertEquals(owner, shade.admitted().owner());
            assertEquals(tap, ReflectionHelpers.getStaticField(AlphaAgentNoticesPlugin.class, "tapped"));
            AlphaAgentNoticesPlugin.observe(app, store, new CredentialPolicy.Notice.SignedOutNotice(), null);
            settling.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(owner, shown.getString("owner", null));
        } finally {
            journal.full = false;
            store.signOut();
            AlphaAgentNoticesPlugin.observe(app, store, new CredentialPolicy.Notice.SignedOutNotice(), null);
            settling.submit(() -> {}).get(5, TimeUnit.SECONDS);
            ReflectionHelpers.setStaticField(AlphaAgentNoticesPlugin.class, "tapped", null);
        }
    }

    // spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"
    @Test
    @Config(application = Application.class, manifest = Config.NONE)
    public void anExpiryWaitsForEachNoticeSurfaceAndAStaleWithdrawalCannotClearAnotherVisit() throws Exception {
        var agent = AlphaAgentNoticesPlugin.PendingExpiry.AGENT;
        var workflow = AlphaAgentNoticesPlugin.PendingExpiry.WORKFLOW;
        var digest = AlphaAgentNoticesPlugin.PendingExpiry.DIGEST;
        String old = "a".repeat(64), current = "b".repeat(64);
        var writes = new java.util.ArrayDeque<Runnable>();
        AlphaAgentNoticesPlugin.PendingExpiry.remember(app, old, writes::add);
        assertEquals(old, agent.stored(app));
        assertEquals(old, digest.stored(app));
        assertFalse(app.getSharedPreferences("alpha-agent-notices", Context.MODE_PRIVATE).contains("DIGEST"));
        writes.remove().run();
        assertEquals(old, app.getSharedPreferences("alpha-agent-notices", Context.MODE_PRIVATE).getString("DIGEST", null));
        var unavailable = new ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                throw new IllegalStateException("Preferences unavailable");
            }
        };
        AlphaAgentNoticesPlugin.PendingExpiry.remember(unavailable, current);
        assertEquals(current, agent.stored(app));
        assertEquals(old, app.getSharedPreferences("alpha-agent-notices", Context.MODE_PRIVATE).getString("AGENT", null));
        AlphaAgentNoticesPlugin.PendingExpiry.persist(app);
        assertEquals(current, app.getSharedPreferences("alpha-agent-notices", Context.MODE_PRIVATE).getString("AGENT", null));
        agent.withdrawn(app, old);
        workflow.withdrawn(app, old);
        digest.withdrawn(app, old);
        assertEquals(current, agent.stored(app));
        agent.withdrawn(app, current);
        assertNull(agent.stored(app));
        assertEquals(BuildConfig.ALPHA_CORE_HEADLESS ? current : null, workflow.stored(app));
        workflow.withdrawn(app, current);
        assertNull(workflow.stored(app));
        assertEquals(current, digest.stored(app));
        digest.withdrawn(app, current);
        assertNull(digest.stored(app));
    }

    // spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"
    @Test
    @Config(application = Application.class, manifest = Config.NONE)
    public void delayedSignOutCannotEraseTheNewOwnersNotificationConsent() {
        var store = new Journal().open(System::currentTimeMillis);
        signIn(store, "alice", "first");
        store.signOut();
        signIn(store, "bob", "second");
        AlphaNotificationOwner.observe(app, store, null, null);
        String owner = AlphaNotificationOwner.admitted(app);
        assertTrue(owner != null && !owner.isEmpty());
        var prefs = AlphaNotificationsPlugin.MIRROR.prefs(app);
        String policy = prefs.getString("policy", null);
        assertTrue(policy != null && !policy.isEmpty());
        AlphaNotificationOwner.observe(app, store, new CredentialPolicy.Notice.SignedOutNotice(), null);
        assertEquals(owner, AlphaNotificationOwner.admitted(app));
        assertEquals(policy, prefs.getString("policy", null));
        store.signOut();
        AlphaNotificationOwner.observe(app, store, new CredentialPolicy.Notice.SignedOutNotice(), null);
        assertNull(AlphaNotificationOwner.admitted(app));
        assertNotEquals(policy, prefs.getString("policy", null));
    }

    // spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"
    @Test
    public void expiryRetriesTheSameFailedJournalReadWithBoundedBackoff() {
        var main = Shadows.shadowOf(android.os.Looper.getMainLooper());
        var reads = new AtomicLong();
        var now = new AtomicLong(System.currentTimeMillis());
        var journal = new Journal();
        var store = journal.open(() -> { reads.incrementAndGet(); return now.get(); });
        int attempt = store.beginSignIn();
        var old = new DeviceCredentialStore.Token("old", "fixture", new CredentialPolicy.Account("bob", "second"), now.get() + 1000);
        assertEquals(DeviceCredentialStore.Kept.KEPT, store.tokenAnswered(attempt, old));
        assertEquals(DeviceCredentialStore.Outcome.ACCEPTED, store.acknowledged(attempt, "old", old.keyExpiresAt()));
        signIn(store, "alice", "first");
        String owner = AlphaAgentNoticesPlugin.presentation(store);
        var expired = new AtomicReference<String>();
        var expiry = new AlphaApplication.Expiry(store, null, (notice, visit) -> expired.set(visit), now::get, Runnable::run);
        journal.full = true;
        now.addAndGet(1000);
        assertThrows(DeviceCredentialStore.StorageFailure.class, store::state);
        expiry.run();
        long first = reads.get();
        main.idleFor(java.time.Duration.ofSeconds(29));
        assertEquals(first, reads.get());
        main.idleFor(java.time.Duration.ofSeconds(1));
        long second = reads.get();
        assertTrue(second > first);
        journal.full = false;
        main.idleFor(java.time.Duration.ofSeconds(59));
        assertEquals(second, reads.get());
        main.idleFor(java.time.Duration.ofSeconds(1));
        assertTrue(reads.get() > second);
        assertNull(expired.get());
        now.addAndGet(TimeUnit.DAYS.toMillis(31));
        expiry.refresh();
        main.idle();
        assertEquals(owner, expired.get());
    }

    // spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"
    @Test
    @Config(application = Application.class, manifest = Config.NONE)
    public void aTimelyAnnouncementSurvivesADelayedTimerAndOldCallbacksCannotDisarmTheReplacement() throws Exception {
        var now = new AtomicLong(System.currentTimeMillis());
        var journal = new Journal();
        var store = journal.open(now::get);
        var account = new CredentialPolicy.Account("alice", "first");
        long deadline = now.get() + 1000;
        int attempt = store.beginSignIn();
        var initial = new DeviceCredentialStore.Token("initial", "fixture-key", account, deadline,
            new DeviceCredentialStore.LeaseSecret("fixture-lease", deadline + 60000));
        assertEquals(DeviceCredentialStore.Kept.KEPT, store.tokenAnswered(attempt, initial));
        assertEquals(DeviceCredentialStore.Outcome.ACCEPTED, store.acknowledged(attempt, "initial", deadline));
        var first = store.current();
        String visit = AlphaAgentNoticesPlugin.presentation(store);
        var worker = new java.util.ArrayDeque<Runnable>();
        var ended = new java.util.ArrayList<String>();
        BiConsumer<CredentialPolicy.Notice, String> observe = (notice, owner) -> {
            if (owner != null) ended.add(owner);
        };
        var timer = new AlphaApplication.Expiry(store, AlphaApplication.Expiry.Deadline.from(first),
            observe, now::get, worker::add);
        var main = Shadows.shadowOf(android.os.Looper.getMainLooper());
        timer.refresh();
        try (var listener = store.listen(notice -> observe.accept(notice, timer.notice(notice)))) {
            var renewal = store.beginRenewal();
            org.junit.Assert.assertNotNull(renewal);
            now.set(deadline - 1);
            long replacementDeadline = deadline + 5000;
            var token = new DeviceCredentialStore.Token("next", "fixture-renewed", account, replacementDeadline);
            assertEquals(DeviceCredentialStore.Kept.KEPT, store.tokenAnswered(renewal.attempt(), token));
            assertEquals(DeviceCredentialStore.Outcome.ACCEPTED,
                store.acknowledged(renewal.attempt(), "next", replacementDeadline));
            now.set(deadline + 1);
            main.idle();
            worker.remove().run();
            assertTrue(ended.isEmpty());
            assertEquals(visit, AlphaAgentNoticesPlugin.presentation(store));
            var next = store.current();
            now.set(replacementDeadline + 1);
            assertNull(timer.notice(new CredentialPolicy.Notice.Announce(first.version(), account)));
            assertNull(timer.notice(new CredentialPolicy.Notice.Announce(next.version(), account)));
            signIn(store, "bob", "second");
            assertEquals(java.util.List.of(visit), ended);
            assertNotEquals(visit, AlphaAgentNoticesPlugin.presentation(store));
            main.idle();
            worker.remove().run();
            assertTrue(worker.isEmpty());
            assertEquals(java.util.List.of(visit), ended);
        }
    }

    // spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"
    @Test
    public void expiryFollowsTheLatestCredentialWithoutRepeatingRetirementOnWake() {
        AtomicLong now = new AtomicLong(System.currentTimeMillis());
        var store = new Journal().open(now::get);
        var retired = new AtomicLong();
        var expired = new AtomicReference<String>();
        var expiry = new AlphaApplication.Expiry(store, null, (notice, owner) -> {
            expired.set(owner);
            retired.incrementAndGet();
        }, now::get, Runnable::run);
        signIn(store, "alice", "first");
        expiry.run();
        assertEquals(0L, retired.get());
        store.signOut();
        now.addAndGet(TimeUnit.DAYS.toMillis(31));
        expiry.run();
        assertEquals(0L, retired.get());
        now.addAndGet(1L);
        int attempt = store.beginSignIn();
        var token = new DeviceCredentialStore.Token("second", "fixture", new CredentialPolicy.Account("bob", "second"), now.get() + 1000L);
        assertEquals(DeviceCredentialStore.Kept.KEPT, store.tokenAnswered(attempt, token));
        assertEquals(DeviceCredentialStore.Outcome.ACCEPTED, store.acknowledged(attempt, "second", token.keyExpiresAt()));
        String signedIn = AlphaAgentNoticesPlugin.presentation(store);
        expiry.run();
        assertEquals(0L, retired.get());
        now.addAndGet(1000L);
        var receiver = AlphaApplication.userTransitions(() -> {}, expiry::refresh, () -> {});
        receiver.onReceive(app, new Intent(Intent.ACTION_USER_PRESENT));
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(1L, retired.get());
        assertEquals(signedIn, expired.get());
        receiver.onReceive(app, new Intent(Intent.ACTION_TIME_CHANGED));
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(1L, retired.get());
    }

    @Test
    public void storedLocalStateStaysWithAProvenDeviceOwnerButMixedStateIsNeverAutoAdopted() throws Exception {
        Path stored = Files.createDirectories(app.getFilesDir().toPath().resolve("local-state/device"));
        Path history = Files.write(stored.resolve("history"), new byte[] { 11, 22, 33 });
        var local = AlphaAgentCredentials.deviceOwner(app, 0);
        assertEquals("device", local.localDirectory());
        assertEquals(local, AlphaAgentCredentials.deviceOwner(app, 3));
        assertTrue(app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().clear().commit());
        var mixed = AlphaAgentCredentials.deviceOwner(app, 3);
        assertEquals(mixed.scope(), mixed.localDirectory());
        assertNotEquals("device", mixed.localDirectory());
        org.junit.Assert.assertArrayEquals(new byte[] { 11, 22, 33 }, Files.readAllBytes(history));
    }

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test
    public void offlinePrivacyChoiceRefusesReplaysAndDoesNotFollowAnotherOwner() {
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var owner = AlphaAgentCredentials.owner(app);
        AlphaAgentService.stopForOwner(app);
        var original = AlphaLocalPiiChoice.offline(app, false, null);
        assertTrue(original != null && !original.getBoolean("pending"));
        var request = new android.os.Bundle();
        request.putString("token", original.getString("token"));
        assertNull(AlphaLocalPiiChoice.offline(app, true, request));
        request.putBoolean("enabled", false);
        var saved = AlphaLocalPiiChoice.offline(app, true, request);
        assertTrue(saved != null && saved.getBoolean("pending") && !saved.getBoolean("enabled"));
        assertNull(AlphaLocalPiiChoice.offline(app, true, request));
        request.putString("token", saved.getString("token"));
        request.putBoolean("enabled", true);
        setUserForeground(false);
        assertNull(AlphaLocalPiiChoice.offline(app, true, request));
        setUserForeground(true);
        var env = new java.util.HashMap<String, String>();
        AlphaLocalPiiChoice.launch(app, env, owner.scope());
        assertEquals("false", env.get(AlphaLocalPiiChoice.STARTUP));
        store.signOut();
        signIn(store, "bob", "second");
        assertNull(AlphaLocalPiiChoice.offline(app, true, request));
        AlphaLocalPiiChoice.launch(app, env, AlphaAgentCredentials.owner(app).scope());
        assertFalse(env.containsKey(AlphaLocalPiiChoice.STARTUP));
        store.signOut();
    }

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test
    public void pendingPrivacyChangesSupersedeOlderReceiptsAndStaySelectedAfterRunnerChanges() {
        var prefs = app.getSharedPreferences("alpha-local-pii", Context.MODE_PRIVATE);
        String scope = "a".repeat(64);
        var old = AlphaLocalPiiChoice.Choice.read(prefs, scope).save(prefs, scope, true, true);
        var next = old.save(prefs, scope, false, true);
        assertNull(old.save(prefs, scope, true, false));
        assertEquals(next, AlphaLocalPiiChoice.Choice.read(prefs, scope));
        var confirmed = next.save(prefs, scope, false, false);
        assertFalse(confirmed.pending());
        var env = new java.util.HashMap<String, String>();
        AlphaLocalPiiChoice.launch(app, env, scope);
        assertEquals("false", env.get(AlphaLocalPiiChoice.STARTUP));
        AlphaLocalPiiChoice.launch(app, env, "b".repeat(64));
        assertFalse(env.containsKey(AlphaLocalPiiChoice.STARTUP));
    }

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test
    public void signInStartingWhileOpeningPrivacyStorageCannotPersistARejectedChoice() {
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        try {
            signIn(store, "alice", "first");
            AlphaAgentService.stopForOwner(app);
            var scope = AlphaAgentCredentials.owner(app).scope();
            var prefs = app.getSharedPreferences("alpha-local-pii", Context.MODE_PRIVATE);
            var before = AlphaLocalPiiChoice.Choice.read(prefs, scope);
            var reviewed = AlphaLocalPiiChoice.offline(app, false, null);
            var request = new android.os.Bundle();
            request.putString("token", reviewed.getString("token"));
            request.putBoolean("enabled", !before.enabled());
            var changed = new AtomicBoolean();
            var switching = new ContextWrapper(app) {
                @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                    if ("alpha-local-pii".equals(name) && changed.compareAndSet(false, true)) store.beginSignIn();
                    return super.getSharedPreferences(name, mode);
                }
            };
            assertNull(AlphaLocalPiiChoice.offline(switching, true, request));
            assertTrue(changed.get());
            assertEquals(before, AlphaLocalPiiChoice.Choice.read(prefs, scope));
        } finally {
            store.signOut();
        }
    }

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test
    public void supersededPrivacyWriteCannotDispatchBehindItsReplacementAndMatchingReadsCanBothConfirm() throws Exception {
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        try {
            signIn(store, "alice", "first");
            var credentials = new AlphaAgentCredentials(app);
            var channel = AgentService.channel();
            long epoch = channel.policy().firstOpenable(1L);
            try (var seal = credentials.storageKey(credentials.current().account(), epoch)) {
                assertTrue(channel.open(epoch, ai.eliza.os.agent.LaunchFrame.newToken(), app.getCacheDir().toPath().resolve("fake.sock")));
                try {
                    var session = AlphaAgentService.servingSession(app);
                    var on = AlphaLocalPiiChoice.begin(app, session, "POST", "{\"enabled\":true}".getBytes());
                    var off = AlphaLocalPiiChoice.begin(app, session, "POST", "{\"enabled\":false}".getBytes());
                    var check = AlphaLocalPiiChoice.begin(app, session, "GET", null);
                    synchronized (channel.policy()) {
                        assertTrue(on.superseded());
                        assertFalse(off.superseded());
                    }
                    byte[] disabled = "{\"enabled\":false,\"loaded\":false,\"available\":true}".getBytes();
                    assertNull(on.reconcile(200, disabled));
                    org.junit.Assert.assertArrayEquals(disabled, check.reconcile(200, disabled));
                    assertFalse(off.superseded());
                    org.junit.Assert.assertArrayEquals(disabled, off.reconcile(200, disabled));
                } finally {
                    channel.retire(epoch);
                }
            }
        } finally {
            store.signOut();
        }
    }

    @Test
    public void typedDriveConsentRejectsStaleCredentialsMalformedChoicesAndOtherAndroidUsers() throws Exception {
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var credential = ((CredentialPolicy.Custody.Active) store.state().custody()).credentialId();
        var consent = new AgentConfig.GoogleConsent(false, true, true);
        var request = new JSONObject().put("gmailChanges", false).put("calendarEdits", true).put("driveChanges", true);
        assertFalse(AlphaAgentService.keepGoogleChoices(app, request));
        assertFalse(AlphaAgentService.keepForAccount(app, "wrong", consent));
        assertEquals(null, AlphaAgentService.kept(app));
        request.put("expectedCredentialId", credential);
        assertTrue(AlphaAgentService.keepGoogleChoices(app, request));
        assertEquals(consent, AlphaAgentService.kept(app));
        assertTrue(app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).getBoolean("google-drive-changes", false));
        request.put("driveChanges", "false");
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> AlphaAgentService.keepGoogleChoices(app, request));
        assertEquals(consent, AlphaAgentService.kept(app));
        setUserForeground(false);
        assertFalse(AlphaAgentService.keepForAccount(app, credential, new AgentConfig.GoogleConsent(false, false)));
        setUserForeground(true);
        assertEquals(consent, AlphaAgentService.kept(app));
        assertTrue(AlphaAgentService.keepForAccount(app, credential, new AgentConfig.GoogleConsent(false, true, false)));
        assertFalse(AlphaAgentService.kept(app).driveChanges());
        assertTrue(AlphaAgentService.keepForAccount(app, credential, consent));
        store.signOut();
        assertFalse(AlphaAgentService.keepForAccount(app, credential, consent));
        signIn(store, "bob", "second");
        assertFalse(AlphaAgentService.keepForAccount(app, credential, consent));
        assertEquals(null, AlphaAgentService.kept(app));
        store.signOut();
    }

    @Test
    public void deviceGoogleConsentOnlyUpdatesAnUnlockedDeviceAndCannotOverwriteAnAccount() throws Exception {
        var choices = new JSONObject().put("gmailChanges", true).put("calendarEdits", false);
        var previous = new AgentConfig.GoogleConsent(false, true);
        assertTrue(AlphaAgentService.keep(app, previous));
        var lock = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        try {
            lock.setKeyguardLocked(true);
            assertFalse(AlphaAgentService.keepGoogleChoices(app, choices));
            assertFalse(AlphaAgentService.keep(app, new AgentConfig.GoogleConsent(true, false)));
            lock.setKeyguardLocked(false);
            setUserForeground(false);
            assertFalse(AlphaAgentService.keepGoogleChoices(app, choices));
        } finally {
            setUserForeground(true);
            lock.setKeyguardLocked(false);
        }
        assertEquals(previous, AlphaAgentService.kept(app));
        assertFalse(AlphaAgentService.keep(app, new AgentConfig.GoogleConsent(false, true, true)));
        assertTrue(AlphaAgentService.keepGoogleChoices(app, choices));
        assertEquals(new AgentConfig.GoogleConsent(true, false), AlphaAgentService.kept(app));

        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var credential = ((CredentialPolicy.Custody.Active) store.state().custody()).credentialId();
        var account = new AgentConfig.GoogleConsent(false, true, true);
        assertEquals(null, AlphaAgentService.kept(app));
        assertTrue(AlphaAgentService.keepForAccount(app, credential, account));
        var owner = AlphaAgentCredentials.owner(app);
        assertFalse(AlphaAgentService.keepGoogleChoices(app, choices));
        assertFalse(AlphaAgentService.keep(app, new AgentConfig.GoogleConsent(false, false)));
        assertEquals(account, AlphaAgentService.kept(app));
        store.signOut();
        assertFalse(AlphaAgentService.keepGoogleChoices(app, choices));
        assertEquals(account, AlphaAgentService.kept(app, owner));
        assertEquals(null, AlphaAgentService.kept(app));
    }

    @Test
    public void signOutAndOrganizationChangesRetireConsentButOwnerHistorySurvivesReauthentication() {
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        var device = AlphaAgentCredentials.owner(app);
        assertTrue(device.device());
        signIn(store, "alice", "first");
        var first = AlphaAgentCredentials.owner(app);
        assertFalse(first.device());
        assertNotEquals(first.scope(), device.scope());
        assertEquals("alice", AlphaAgentCredentials.localAccount(app, first).userId());
        var consent = new AgentConfig.GoogleConsent(true, true, true);
        var credential = ((CredentialPolicy.Custody.Active) store.state().custody()).credentialId();
        assertTrue(AlphaAgentService.keepForAccount(app, credential, consent));
        assertEquals(consent, AlphaAgentService.kept(app));
        store.signOut();
        assertEquals(device.scope(), AlphaAgentCredentials.owner(app).scope());
        assertEquals(null, AlphaAgentService.kept(app));
        signIn(store, "alice", "second");
        assertNotEquals(first.scope(), AlphaAgentCredentials.owner(app).scope());
        org.junit.Assert.assertThrows(IllegalStateException.class, () -> AlphaAgentCredentials.localAccount(app, first));
        assertEquals(null, AlphaAgentService.kept(app));
        store.signOut();
        signIn(store, "alice", "first");
        var restored = AlphaAgentCredentials.owner(app);
        assertEquals(first.scope(), restored.scope());
        assertNotEquals(first.generation(), restored.generation());
        assertEquals(null, AlphaAgentService.kept(app));
        store.signOut();
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void switchingAndroidUsersRetiresTheResidentAndOnlyRestartsForAnUnlockedForegroundUser() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        var runner = AlphaLocalAgentRunner.shared(app);
        AlphaAgentService.startAgent(app);
        assertTrue(runner.isActive());
        var retired = new AtomicBoolean();
        var checked = new AtomicBoolean();
        var timeChanges = new AtomicLong();
        var actions = AlphaApplication.userTransitionActions();
        assertTrue(actions.hasAction(Intent.ACTION_USER_BACKGROUND));
        assertTrue(actions.hasAction(Intent.ACTION_USER_FOREGROUND));
        assertTrue(actions.hasAction(Intent.ACTION_TIME_CHANGED));
        assertEquals(BuildConfig.ALPHA_CORE_HEADLESS, actions.hasAction(Intent.ACTION_TIMEZONE_CHANGED));
        assertEquals(BuildConfig.ALPHA_CORE_HEADLESS, actions.hasAction(Intent.ACTION_DATE_CHANGED));
        var receiver = AlphaApplication.userTransitions(() -> retired.set(true), () -> checked.set(true), timeChanges::incrementAndGet);
        receiver.onReceive(app, new Intent(Intent.ACTION_TIME_CHANGED));
        assertTrue(checked.get());
        receiver.onReceive(app, new Intent(Intent.ACTION_TIMEZONE_CHANGED));
        receiver.onReceive(app, new Intent(Intent.ACTION_DATE_CHANGED));
        receiver.onReceive(app, new Intent(Intent.ACTION_USER_PRESENT));
        assertEquals(3, timeChanges.get());
        assertFalse(retired.get());
        setUserForeground(false);
        receiver.onReceive(app, new Intent(Intent.ACTION_USER_BACKGROUND));
        assertTrue(retired.get());
        assertFalse(runner.isActive());
        receiver.onReceive(app, new Intent(Intent.ACTION_USER_FOREGROUND));
        assertFalse(runner.isActive());
        setUserForeground(true);
        var users = Shadows.shadowOf(app.getSystemService(UserManager.class));
        users.setUserUnlocked(false);
        receiver.onReceive(app, new Intent(Intent.ACTION_USER_FOREGROUND));
        assertFalse(runner.isActive());
        users.setUserUnlocked(true);
        receiver.onReceive(app, new Intent(Intent.ACTION_USER_FOREGROUND));
        assertEquals(BuildConfig.ALPHA_CORE_HEADLESS, runner.isActive());
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void anExplicitStopBlocksBrokerWakeupsUntilStartOrOwnerChange() {
        var runner = AlphaLocalAgentRunner.shared(app);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        AlphaAgentService.startAgent(app);
        assertTrue(runner.isActive());
        AlphaAgentService.stopForOwner(app);
        AlphaAgentService.ensureAgentStarted(app);
        AlphaAgentService.onAiPreferenceChanged(app);
        AlphaAgentService.onCloudSignInSettled(app, "signed-out");
        assertFalse(runner.isActive());
        AlphaAgentService.startAgent(app);
        assertTrue(runner.isActive());
        signIn(store, "alice", "first");
        AlphaAgentService.stopForOwner(app);
        AlphaAgentService.resetAutoStartStateForTest();
        AlphaAgentService.ensureAgentStarted(app);
        assertTrue(AlphaAgentService.isOwnerStopped(app));
        assertFalse(runner.isActive());
        AlphaAgentService.resetAutoStartStateForTest();
        store.signOut();
        AlphaAgentService.onCloudSignInSettled(app, "signed-out");
        assertFalse(AlphaAgentService.isOwnerStopped(app));
        assertTrue(runner.isActive());
        assertTrue(runner.matchesOwner(AlphaAgentCredentials.owner(app)));
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void persistedStopFollowsItsOwnerAndCloudSignOutDoesNotBlockLocalMode() {
        var runner = AlphaLocalAgentRunner.shared(app);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        AlphaAgentService.stopForOwner(app);
        AlphaAgentService.resetAutoStartStateForTest();
        assertTrue(AlphaAgentService.isOwnerStopped(app));
        AlphaAgentService.resetAutoStartStateForTest();
        store.signOut();
        AlphaAgentService.onCloudSignInSettled(app, "signed-out");
        assertFalse(AlphaAgentService.isOwnerStopped(app));
        assertFalse(runner.isActive());
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        assertTrue(runner.isActive());
        AlphaAgentService.stopForOwner(app);
        AlphaAgentService.resetAutoStartStateForTest();
        AlphaAgentService.onCloudSignInSettled(app, "signed-in-as");
        AlphaAgentService.ensureAgentStarted(app);
        assertTrue(AlphaAgentService.isOwnerStopped(app));
        assertFalse(runner.isActive());
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    public void delayedSignInSettlementCannotUndoANewerStopWithLiveCredentials() {
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var stopped = AlphaAgentCredentials.owner(app);
        assertTrue(AlphaAgentService.hasCloudCredentials(app));
        AlphaAgentService.stopForOwner(app);
        AlphaAgentService.resetAutoStartStateForTest();

        AlphaAgentService.onCloudSignInSettled(app, "signed-in-as");
        assertTrue(AlphaAgentService.isOwnerStopped(app));
        AlphaAgentService.onCloudSignInSettled(app, null);
        assertTrue(AlphaAgentService.isOwnerStopped(app));

        store.signOut();
        signIn(store, "alice", "first");
        assertNotEquals(stopped.generation(), AlphaAgentCredentials.owner(app).generation());
        AlphaAgentService.onCloudSignInSettled(app, "signed-in-as");
        assertFalse(AlphaAgentService.isOwnerStopped(app));
        store.signOut();
    }

    private String storageReview(long epoch) throws Exception {
        var status = new JSONObject().put("state", "failed").put("failure", "storage").put("epoch", epoch);
        return ReflectionHelpers.callStaticMethod(AlphaAgentService.class, "settingsStartReview",
            ReflectionHelpers.ClassParameter.from(Context.class, app),
            ReflectionHelpers.ClassParameter.from(JSONObject.class, status));
    }

    // spec/app/account/records.md, "Story: Restart after a failure that kept records"
    @Test
    public void storageFailureBeforeSpawnBelongsOnlyToItsLaunchAndSignIn() throws Exception {
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        try {
            signIn(store, "alice", "first");
            var credentials = new AlphaAgentCredentials(app);
            long epoch = AgentService.channel().policy().firstOpenable(1L);
            // Directory checks can fail after the storage key was requested but before the channel opens.
            try (var seal = credentials.storageKey(credentials.current().account(), epoch)) {
                assertNull(storageReview(epoch + 1));
                var original = AlphaAgentCredentials.owner(app);
                var visit = AlphaAgentCredentials.preferenceVisit(app);
                assertEquals(original, AlphaAgentCredentials.cloudOwner(epoch));
                String ticket = storageReview(epoch);
                assertTrue(ticket.startsWith(AlphaIpcContract.RECORDS_REVIEW_PREFIX));
                assertEquals(new AlphaRecordsRecovery.Failure(visit, epoch), AlphaAgentService.takeSettingsFailure(app, ticket));
                assertNull(AlphaAgentService.takeSettingsFailure(app, ticket));

                String stale = storageReview(epoch);
                store.signOut();
                signIn(store, "alice", "first");
                var replacement = AlphaAgentCredentials.owner(app);
                assertEquals(original.scope(), replacement.scope());
                assertNotEquals(original.generation(), replacement.generation());
                assertNull(AlphaAgentService.takeSettingsFailure(app, stale));
                assertNull(storageReview(epoch));

                store.signOut();
                assertNull(storageReview(epoch));
                signIn(store, "bob", "second");
                assertNull(storageReview(epoch));
            }
        } finally {
            store.signOut();
        }
    }

    // spec/app/account/records.md, "Story: Restart after a failure that kept records"
    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void localEpochWriteFailureNeverOffersToArchiveCloudRecords() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        long epoch = refuseLocalPayload(runner);
        try {
            ReflectionHelpers.callInstanceMethod(runner, "failLocked",
                ReflectionHelpers.ClassParameter.from(long.class, epoch),
                ReflectionHelpers.ClassParameter.from(String.class, "storage"),
                ReflectionHelpers.ClassParameter.from(String.class, "Could not reserve local agent epoch"));
            var status = AlphaAgentService.suiteStatus(app, "ai.alphacompute.os.settings");
            assertEquals("storage", status.getString("failure"));
            assertFalse(status.optString("agentStartReview").startsWith(AlphaIpcContract.RECORDS_REVIEW_PREFIX));
            assertNull(AlphaAgentService.failedLaunch(app));
        } finally {
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    private long refuseLocalPayload(AlphaLocalAgentRunner runner) throws Exception {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        assertTrue(runner.stopAndAwait(5_000L));
        ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(app));
        long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
            ReflectionHelpers.ClassParameter.from(boolean.class, true));
        ReflectionHelpers.callInstanceMethod(runner, "failLocked",
            ReflectionHelpers.ClassParameter.from(long.class, epoch),
            ReflectionHelpers.ClassParameter.from(String.class, "payload"),
            ReflectionHelpers.ClassParameter.from(String.class, "Payload digest mismatch"));
        return epoch;
    }

    // spec/app/account/index.md, "A start refused for a reason another start cannot fix asks the owner at once"
    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void automaticWakesLeaveARejectedPayloadForAnExplicitRestart() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        long epoch = refuseLocalPayload(runner);
        try {
            for (int wake = 0; wake < 6; wake++) AlphaAgentService.ensureAgentStarted(app);
            var status = AlphaAgentService.status(app);
            assertEquals(epoch, status.getLong("epoch"));
            assertEquals("failed", status.getString("state"));
            assertEquals("payload", status.getString("failure"));
            assertEquals(0, (int) ReflectionHelpers.getField(runner, "restartAttempt"));
            AlphaAgentService.restartAgent(app);
            assertTrue(runner.statusJson().getLong("epoch") > epoch);
        } finally {
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void returningToTheSameAndroidUserRequiresFreshReviewOfARefusedLocalLaunch() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        var receiver = AlphaApplication.userTransitions(() -> {}, () -> {}, () -> {});
        var service = Robolectric.buildService(AlphaAgentService.class).create();
        var settings = "ai.alphacompute.os.settings";
        try {
            long epoch = refuseLocalPayload(runner);
            var stale = AlphaAgentService.suiteStatus(app, settings).getString("agentStartReview");
            setUserForeground(false);
            receiver.onReceive(app, new Intent(Intent.ACTION_USER_BACKGROUND));
            AlphaAgentService.onAiPreferenceChanged(app);
            AlphaAgentService.onCloudCredentialNotice(app, false);
            assertEquals(Service.START_NOT_STICKY, service.get().onStartCommand(null, 0, 1));
            setUserForeground(true);
            receiver.onReceive(app, new Intent(Intent.ACTION_USER_FOREGROUND));
            assertFalse(AlphaAgentService.ensureStartedIfEligible(app, "reconnect"));
            assertFalse(AlphaAgentService.startSettingsAgent(app, stale, ""));
            var review = AlphaAgentService.suiteStatus(app, settings);
            assertEquals(epoch, review.getLong("epoch"));
            assertEquals("payload", review.getString("failure"));
            var ticket = review.getString("agentStartReview");
            assertNotEquals(stale, ticket);
            assertTrue(AlphaAgentService.startSettingsAgent(app, ticket, ""));
            assertTrue(runner.statusJson().getLong("epoch") > epoch);
        } finally {
            setUserForeground(true);
            service.destroy();
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    // spec/agent/index.md, "Retired overlay bindings cannot reconnect or complete work for a later visit"
    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void aFallbackPreferenceNoticeCannotRetryARefusedPayloadForTheSameOwner() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        long epoch = refuseLocalPayload(runner);
        try {
            assertTrue(AlphaPreferencesProvider.removeForCore(app, AlphaIpcContract.KEY_AI_MODE));
            assertTrue(AlphaPreferencesProvider.removeForCore(app, AlphaIpcContract.KEY_AI_MODE));
            assertEquals("local", AlphaAgentService.resolvedLlmMode(app));
            assertTrue(runner.exhausted());
            assertEquals(epoch, runner.statusJson().getLong("epoch"));
            assertEquals("payload", runner.statusJson().getString("failure"));

            assertTrue(app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().remove("device-owner").commit());
            AlphaAgentService.onAiPreferenceChanged(app);
            assertTrue(runner.matchesOwner(AlphaAgentCredentials.owner(app)));
            assertTrue(runner.statusJson().getLong("epoch") > epoch);
        } finally {
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    // spec/app/account/index.md, "Story: Change what the agent runs on"
    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void exhaustedRetriesSurvivePreferenceNoiseButNotAReplacementProviderKey() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        var key = new AlphaDirectConfigStore.LlmConfig(true, "cerebras", "https://api.cerebras.ai/v1/",
            "model", "test-only-old", 1, 1);
        var next = new AlphaDirectConfigStore.LlmConfig(true, key.provider(), key.baseUrl(),
            key.model(), "test-only-new", 2, 2);
        try {
            ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(app));
            ReflectionHelpers.setField(runner, "requested", new AlphaLocalAgentRunner.LaunchInputs(Map.of(), null, key));
            long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
                ReflectionHelpers.ClassParameter.from(boolean.class, true));
            ReflectionHelpers.setField(runner, "restartAttempt", 4);
            ReflectionHelpers.callInstanceMethod(runner, "failOrScheduleRestartLocked",
                ReflectionHelpers.ClassParameter.from(long.class, epoch),
                ReflectionHelpers.ClassParameter.from(String.class, "exit"),
                ReflectionHelpers.ClassParameter.from(String.class, "Exited"));
            runner.requestLaunch(Map.of("ALPHA_LOCAL_MODEL", "changed"), null, key,
                AlphaLocalAgentRunner.LaunchReason.PREFERENCES);
            assertTrue(runner.exhausted());
            assertEquals(epoch, runner.statusJson().getLong("epoch"));
            assertEquals(4, (int) ReflectionHelpers.getField(runner, "restartAttempt"));

            runner.requestLaunch(Map.of(), null, next, AlphaLocalAgentRunner.LaunchReason.HANDOFF);
            assertTrue(runner.exhausted());
            assertEquals(epoch, runner.statusJson().getLong("epoch"));
            runner.requestLaunch(Map.of(), null, next, AlphaLocalAgentRunner.LaunchReason.PREFERENCES);
            assertTrue(runner.statusJson().getLong("epoch") > epoch);
            assertTrue(runner.matchesDirect(next));
        } finally {
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void splitAccountRestartsOnlyTheReviewedSignedOutLocalVisit() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        long epoch = refuseLocalPayload(runner);
        try {
            String ticket = AlphaAgentService.suiteStatus(app, "ai.alphacompute.os.settings").getString("agentStartReview");
            AlphaAgentService.ensureAgentStarted(app);
            assertEquals(epoch, runner.statusJson().getLong("epoch"));
            assertFalse(AlphaAgentService.startSettingsAgent(app, ticket, "not-signed-in"));
            assertTrue(AlphaAgentService.startSettingsAgent(app, ticket, ""));
            assertTrue(runner.statusJson().getLong("epoch") > epoch);
        } finally {
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    // spec/app/account/index.md, "A start refused for a reason another start cannot fix asks the owner at once"
    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void launcherRequiresOwnerStartAfterARejectedLocalPayload() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        long epoch = refuseLocalPayload(runner);
        try (var page = new AlphaAgentService.LauncherLifecycle()) {
            assertFalse(page.start(app, AlphaAgentService.LauncherLifecycle.request(true, false)));
            assertFalse(page.start(app, AlphaAgentService.LauncherLifecycle.request(false, true)));
            assertFalse(page.start(app, AlphaAgentService.LauncherLifecycle.Start.RESTART));
            assertEquals(epoch, runner.statusJson().getLong("epoch"));
            assertEquals("payload", runner.statusJson().getString("failure"));
            assertTrue(page.start(app, AlphaAgentService.LauncherLifecycle.request(true, true)));
            assertTrue(runner.statusJson().getLong("epoch") > epoch);
        } finally {
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    // spec/app/account/index.md, "Story: Change what the agent runs on"
    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void aRejectedPayloadDoesNotHoldTheReplacementRuntime() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        long epoch = refuseLocalPayload(runner);
        try {
            RuntimeUpdatePause.configureStartAdmission(() -> false);
            assertTrue(AlphaLocalAgentRunner.stopIfCreatedAndAwait(5_000L));
            assertFalse(AlphaAgentService.ensureStartedIfEligible(app, "update-held"));
            assertStoppedSnapshot(runner);
            RuntimeUpdatePause.configureStartAdmission(() -> true);
            AlphaAgentService.ensureAgentStarted(app);
            assertTrue(runner.statusJson().getLong("epoch") > epoch);
        } finally {
            RuntimeUpdatePause.configureStartAdmission(() -> true);
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void retryExhaustionDoesNotPreventTheNextOwnerFromStarting() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        assertTrue(runner.stopAndAwait(5_000L));
        ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(app));
        long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
            ReflectionHelpers.ClassParameter.from(boolean.class, true));
        ReflectionHelpers.setField(runner, "restartAttempt", 4);
        ReflectionHelpers.callInstanceMethod(runner, "failOrScheduleRestartLocked",
            ReflectionHelpers.ClassParameter.from(long.class, epoch),
            ReflectionHelpers.ClassParameter.from(String.class, "exit"),
            ReflectionHelpers.ClassParameter.from(String.class, "Exited"));
        AlphaAgentService.ensureAgentStarted(app);
        assertTrue(runner.exhausted());
        assertEquals(epoch, runner.statusJson().getLong("epoch"));
        try (var page = new AlphaAgentService.LauncherLifecycle()) {
            assertFalse(page.start(app, AlphaAgentService.LauncherLifecycle.Start.AUTOMATIC));
            assertEquals(epoch, runner.statusJson().getLong("epoch"));
        }
        assertTrue(app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().remove("device-owner").commit());
        AlphaAgentService.ensureAgentStarted(app);
        assertTrue(runner.matchesOwner(AlphaAgentCredentials.owner(app)));
        assertTrue(runner.statusJson().getLong("epoch") > epoch);
        assertTrue(runner.stopAndAwait(5_000L));
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void retryRefreshesCurrentModelWithoutChangingTheLaunchBackend() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        var original = Map.of("ALPHA_LLM_MODE", "own-key", "ALPHA_LOCAL_MODEL", "gemma-4-e2b-it-q4",
            "ALPHA_VOICE_MODE", "local", AlphaSignalBridge.ENV_BRIDGE_TOKEN, "retired",
            AlphaSignalBridge.ENV_BRIDGE_URL, "retired", AlphaContactsBridge.ENV_BRIDGE_TOKEN, "retired",
            AlphaContactsBridge.ENV_BRIDGE_URL, "retired", "ALPHA_LOCAL_SPEECH_SOCKET", "retired");
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "cloud"));
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LOCAL_MODEL, "qwen3.5-4b-q4"));
        assertTrue(runner.stopAndAwait(5_000L));
        var owner = AlphaAgentCredentials.owner(app);
        ReflectionHelpers.setField(runner, "activeOwner", owner);
        long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
            ReflectionHelpers.ClassParameter.from(boolean.class, false));
        try {
            var process = AlphaAgentService.localProcessEnvironment(app, original, owner, () -> true);
            var replay = runner.providerEnvironment(epoch, owner, process);
            assertEquals(Map.of("ALPHA_LLM_MODE", "own-key", "ALPHA_LOCAL_MODEL", "qwen3.5-4b-q4",
                "ALPHA_VOICE_MODE", "cloud"), process);
            assertTrue(replay.entrySet().containsAll(process.entrySet()));
            assertFalse(replay.containsValue("retired"));
            assertEquals("gemma-4-e2b-it-q4", original.get("ALPHA_LOCAL_MODEL"));
        } finally {
            assertTrue(runner.stopAndAwait(5_000L));
            assertTrue(AlphaPreferencesProvider.removeForCore(app, AlphaIpcContract.KEY_LOCAL_MODEL));
            assertTrue(AlphaPreferencesProvider.removeForCore(app, AlphaIpcContract.KEY_VOICE_MODE));
        }
    }

    @Implements(value = JsonCredentialSlots.class, isInAndroidSdk = false)
    public static final class DigestSlots {
        private final SharedPreferences values = RuntimeEnvironment.getApplication()
            .getSharedPreferences("digest-test-slots", Context.MODE_PRIVATE);

        boolean failActivationRetirement;
        boolean failTapRetirement;
        boolean failDigestVisitRead;

        @Implementation protected String read(String key) {
            if (failDigestVisitRead && key.equals("hosted-digests:v2:presentation")) {
                throw new IllegalStateException("Test visit unavailable");
            }
            return values.getString(key, null);
        }
        @Implementation protected void write(String key, String value) {
            if (failTapRetirement && key.equals("hosted-notices:pending:v1")) {
                throw new IllegalStateException("Test notice storage unavailable");
            }
            assertTrue(values.edit().putString(key, value).commit());
        }
        @Implementation protected void remove(String key) {
            if (failActivationRetirement && key.equals("hosted-digests:v2:activation")) {
                throw new IllegalStateException("Test storage unavailable");
            }
            assertTrue(values.edit().remove(key).commit());
        }
    }

    // spec/agent/index.md, "An unreadable credential store pauses startup and preserves the current account"; spec/app/digests/index.md, "Android supplies one verified view of retained results and background checks"
    @Test
    @Config(application = Application.class, manifest = Config.NONE, shadows = DigestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void digestBridgeLoadsWhileCredentialsAreUnavailableAndRecoversWithoutRecreatingTheActivity() throws Exception {
        try (var process = new DigestProcess(); var isolation = process.isolate()) {
            var journal = new Journal();
            var unavailable = new AtomicBoolean(true);
            var startup = new AlphaApplication.CredentialStartup(() -> {
                if (unavailable.getAndSet(false)) throw new IllegalStateException("Journal unavailable");
                return journal.open(System::currentTimeMillis);
            }, (reader, initial) -> HostedDigestDelivery.start(app, reader), () -> {});
            startup.run();
            assertNull(HostedDigestDelivery.running());
            HostedDigestDelivery.capture(new Intent(Intent.ACTION_MAIN));
            HostedDigestDelivery.refreshNotices();
            var bridge = new AlphaHostedDigestDeliveryPlugin();
            bridge.load();
            var changed = new CountDownLatch(1);
            try (var observer = HostedDigestDelivery.subscribe(changed::countDown)) {
                for (boolean ready : new boolean[] {false, true}) {
                    if (ready) {
                        Shadows.shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(true);
                        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
                        var lock = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
                        lock.setIsDeviceLocked(false);
                        lock.setKeyguardLocked(false);
                        startup.run();
                        assertTrue(changed.await(5, TimeUnit.SECONDS));
                    }
                    var response = new CompletableFuture<JSObject>();
                    bridge.read(new PluginCall(null, "AlphaHostedDigestDelivery", "test", "read", new JSObject()) {
                        @Override public void reject(String message, String code, Exception cause, JSObject details) {
                            response.complete(null);
                        }
                        @Override public void resolve(JSObject data) { response.complete(data); }
                    });
                    var reply = response.get(5, TimeUnit.SECONDS);
                    if (ready) assertTrue(reply != null && reply.has("snapshot") && reply.isNull("snapshot"));
                    else assertNull(reply);
                }
            } finally {
                bridge.handleOnDestroy();
            }
        }
    }

    // spec/app/digests/index.md, "Android supplies one verified view of retained results and background checks"
    @Test
    @Config(application = Application.class, manifest = Config.NONE, shadows = DigestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void immediateReturnAfterSignOutRetiresDigestActivationAndTapButKeepsPreference() throws Exception {
        WorkManagerTestInitHelper.initializeTestWorkManager(app,
            new Configuration.Builder().setExecutor(new SynchronousExecutor()).build());
        var credentials = new Journal().open(System::currentTimeMillis);
        signIn(credentials, "alice", "first");
        var delivery = HostedDigestDelivery.start(app, credentials);
        delivery.submit(() -> null).get(5, TimeUnit.SECONDS);
        HostedDigestStore store = ReflectionHelpers.getField(delivery, "store");
        HostedDigestNotices notices = ReflectionHelpers.getField(delivery, "notices");
        String digest = ResidentDigestChannel.scopeDigest("alice", "agent");
        var scope = new ResidentDigestChannel.Scope("alice", "agent", digest);
        var activation = new HostedDigestStore.Activation("d7babf55-dcee-4691-a1b3-07d87575b415", digest);
        store.setEnabled(scope, true);
        store.setActivation(activation);
        notices.authorise(scope);
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        var manager = app.getSystemService(android.app.NotificationManager.class);
        assertTrue(notices.publish(scope, new JSONObject().put("runId", "run").put("workflowId", "workflow")
            .put("workflowVersionId", "version").put("cursor", 1).put("status", "finished")));
        var posted = java.util.Arrays.stream(manager.getActiveNotifications())
            .filter(row -> HostedDigestNotices.CHANNEL.equals(row.getNotification().getChannelId())).findFirst().orElseThrow();
        var notice = posted.getNotification();
        assertEquals(0, notice.flags & android.app.Notification.FLAG_AUTO_CANCEL);
        var tap = Shadows.shadowOf(notice.contentIntent).getSavedIntent();
        assertTrue(notices.capture(tap));
        String key = posted.getTag();
        String ledger = "hosted-notices:v1";
        String pending = "hosted-notices:pending:v1";
        var entry = new JSONObject(store.readNotice(ledger)).getJSONObject(key);
        var current = credentials.current();
        String firstVisit = AlphaAgentNoticesPlugin.presentation(credentials);
        delivery.custodyChanged(new CredentialPolicy.Notice.Announce(current.version(), current.account()));
        delivery.submit(() -> null).get(5, TimeUnit.SECONDS);
        assertEquals(activation, store.activation());
        assertEquals(key, new JSONObject(store.readNotice(pending)).getString("key"));

        Shadows.shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(true);
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var lock = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        lock.setIsDeviceLocked(false);
        lock.setKeyguardLocked(false);
        for (String caller : new String[] {AlphaIpcContract.CORE_PACKAGE, "ai.alphacompute.workflows", "ai.alphacompute.native.workflows"}) {
            JSONObject reply = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(
                app, AlphaSuitePolicy.defaults(), caller, "AlphaHostedDigestDelivery", "setBackground", "{}"
            ));
            assertEquals("INVALID", reply.getString("error"));
        }
        String token = new JSONObject(store.readNotice(pending)).getString("token");
        String lease = "a2f96063-9bbd-4468-bed1-81d16c2e8ad3";
        var input = new JSONObject().put("token", token);
        var unbound = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(
            app, AlphaSuitePolicy.defaults(), "ai.alphacompute.workflows", "AlphaHostedDigestDelivery", "settleNotice", input.toString()
        ));
        assertEquals("INVALID", unbound.getString("error"));
        assertTrue(java.util.Arrays.stream(manager.getActiveNotifications()).anyMatch(row -> key.equals(row.getTag())));
        assertTrue(notices.capture(tap));
        assertEquals(token, new JSONObject(store.readNotice(pending)).getString("token"));
        assertEquals(new HostedDigestDelivery.Settlement(token, lease, false),
            HostedDigestDelivery.Settlement.parse(input.put("lease", lease)));
        assertNull(HostedDigestDelivery.Settlement.parse(input.put("questionLease", lease)));
        input.remove("lease");
        assertEquals(new HostedDigestDelivery.Settlement(token, lease, true), HostedDigestDelivery.Settlement.parse(input));
        assertNull(HostedDigestDelivery.Settlement.parse(input.put("questionLease", JSONObject.NULL)));
        assertEquals(key, new JSONObject(store.readNotice(pending)).getString("key"));
        var unlocked = delivery.visit();
        unlocked.check();
        lock.setKeyguardLocked(true);
        assertThrows(SecurityException.class, unlocked::check);
        var locked = delivery.visit();
        lock.setKeyguardLocked(false);
        assertThrows(SecurityException.class, locked::check);
        var queued = delivery.visit();
        queued.check();
        var resume = new CountDownLatch(1);
        var blocked = delivery.submit(() -> resume.await(5, TimeUnit.SECONDS));
        try (var subscription = credentials.listen(delivery::custodyChanged)) {
            credentials.signOut();
            signIn(credentials, "alice", "first");
            assertEquals(current.account(), credentials.current().account());
        } finally {
            resume.countDown();
        }
        assertTrue(blocked.get(5, TimeUnit.SECONDS));
        delivery.submit(() -> null).get(5, TimeUnit.SECONDS);
        assertThrows(SecurityException.class, queued::check);
        delivery.visit().check();
        assertNull(store.activation());
        assertTrue(store.enabled(scope));
        assertEquals(0, new JSONObject(store.readNotice(pending)).length());
        assertEquals("owner-withdrawn", new JSONObject(store.readNotice(ledger)).getJSONObject(key).getString("phase"));
        assertFalse(java.util.Arrays.stream(manager.getActiveNotifications()).anyMatch(row -> key.equals(row.getTag())));
        assertFalse(notices.capture(tap));

        notices.authorise(scope);
        store.setActivation(activation);
        store.writeNotice(pending, new JSONObject().put("key", key).toString());
        JsonCredentialSlots raw = ReflectionHelpers.getField(store, "slots");
        DigestSlots slots = org.robolectric.shadow.api.Shadow.extract(raw);
        store.writeNotice(ledger, new JSONObject().put(key, entry).toString());
        String secondVisit = AlphaAgentNoticesPlugin.presentation(credentials);
        assertNotEquals(firstVisit, secondVisit);
        assertEquals(secondVisit, store.presentation());
        slots.failDigestVisitRead = true;
        delivery.custodyChanged(new CredentialPolicy.Notice.SignedOutNotice());
        delivery.submit(() -> null).get(5, TimeUnit.SECONDS);
        assertThrows(SecurityException.class, delivery.visit()::check);
        assertEquals(activation, store.activation());
        assertEquals(key, new JSONObject(store.readNotice(pending)).getString("key"));
        slots.failDigestVisitRead = false;
        delivery.custodyChanged(new CredentialPolicy.Notice.SignedOutNotice());
        AlphaAgentNoticesPlugin.PendingExpiry.remember(app, firstVisit);
        delivery.custodyChanged(new CredentialPolicy.Notice.ExpiredNotice());
        delivery.custodyChanged(new CredentialPolicy.Notice.Announce(current.version(),
            new CredentialPolicy.Account("previous", "elsewhere")));
        delivery.submit(() -> null).get(5, TimeUnit.SECONDS);
        delivery.visit().check();
        assertEquals(activation, store.activation());
        assertEquals(secondVisit, store.presentation());
        assertEquals(key, new JSONObject(store.readNotice(pending)).getString("key"));
        assertEquals("posted", new JSONObject(store.readNotice(ledger)).getJSONObject(key).getString("phase"));
        slots.failActivationRetirement = true;
        AlphaAgentNoticesPlugin.PendingExpiry.remember(app, secondVisit);
        delivery.custodyChanged(new CredentialPolicy.Notice.ExpiredNotice());
        delivery.submit(() -> null).get(5, TimeUnit.SECONDS);
        assertEquals(activation, store.activation());
        assertEquals(0, new JSONObject(store.readNotice(pending)).length());
        slots.failActivationRetirement = false;
        var renewed = credentials.current();
        delivery.custodyChanged(new CredentialPolicy.Notice.Announce(renewed.version(), renewed.account()));
        delivery.submit(() -> null).get(5, TimeUnit.SECONDS);
        assertNull(store.activation());
        assertTrue(store.enabled(scope));

        store.setActivation(activation);
        store.writeNotice(ledger, new JSONObject().put(key, entry).toString());
        store.writeNotice(pending, new JSONObject().put("key", key).toString());
        signIn(credentials, "alice", "another");
        var replacement = credentials.current();
        delivery.custodyChanged(new CredentialPolicy.Notice.Announce(replacement.version(), replacement.account()));
        delivery.submit(() -> null).get(5, TimeUnit.SECONDS);
        assertNull(store.activation());
        assertEquals(0, new JSONObject(store.readNotice(pending)).length());
        assertEquals(AlphaAgentNoticesPlugin.presentation(credentials), store.presentation());
    }

    // spec/app/digests/index.md, "Android supplies one verified view of retained results and background checks"
    @Test
    @Config(application = Application.class, manifest = Config.NONE, shadows = DigestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void aDigestExpirySurvivesFailedWithdrawalAndRestartButCannotRetireTheNextOwner() throws Exception {
        WorkManagerTestInitHelper.initializeTestWorkManager(app,
            new Configuration.Builder().setExecutor(new SynchronousExecutor()).build());
        var journal = new Journal();
        var now = new AtomicLong(System.currentTimeMillis());
        var credentials = journal.open(now::get);
        var account = new CredentialPolicy.Account("alice", "first");
        long until = now.get() + TimeUnit.DAYS.toMillis(30);
        var initial = new DeviceCredentialStore.Token("initial", "fixture-key", account, now.get() + 1000,
            new DeviceCredentialStore.LeaseSecret("fixture-lease", until));
        int attempt = credentials.beginSignIn();
        assertEquals(DeviceCredentialStore.Kept.KEPT, credentials.tokenAnswered(attempt, initial));
        assertEquals(DeviceCredentialStore.Outcome.ACCEPTED,
            credentials.acknowledged(attempt, initial.credentialId(), initial.keyExpiresAt()));
        String visit = AlphaAgentNoticesPlugin.presentation(credentials);
        var expiry = AlphaAgentNoticesPlugin.PendingExpiry.DIGEST;
        Shadows.shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(true);
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var lock = Shadows.shadowOf(app.getSystemService(KeyguardManager.class));
        lock.setIsDeviceLocked(false);
        lock.setKeyguardLocked(false);
        try (var process = new DigestProcess()) {
            var running = process.open(credentials);
            running.visit().check();
            HostedDigestStore store = ReflectionHelpers.getField(running, "store");
            assertEquals(visit, store.presentation());
            String digest = ResidentDigestChannel.scopeDigest("alice", "agent");
            var scope = new ResidentDigestChannel.Scope("alice", "agent", digest);
            var activation = new HostedDigestStore.Activation("d7babf55-dcee-4691-a1b3-07d87575b415", digest);
            String pending = "hosted-notices:pending:v1";
            String key = "a".repeat(64);
            String ledger = "hosted-notices:v1";
            var entry = new JSONObject().put("origin", ResidentDigestChannel.ORIGIN).put("ownerId", "alice")
                .put("agentId", "agent").put("scope", digest).put("key", key).put("opaqueVersion", 2)
                .put("createdAt", System.currentTimeMillis()).put("phase", "posted")
                .put("dispatchId", "b76db9b0-57a3-44d3-8718-40a5ecb043e5");
            String tap = new JSONObject().put("key", key).toString();
            store.writeNotice(ledger, new JSONObject().put(key, entry).toString());
            store.setEnabled(scope, true);
            store.setActivation(activation);
            store.writeNotice(pending, tap);
            JsonCredentialSlots raw = ReflectionHelpers.getField(store, "slots");
            DigestSlots slots = org.robolectric.shadow.api.Shadow.extract(raw);
            slots.failActivationRetirement = slots.failTapRetirement = true;
            BiConsumer<CredentialPolicy.Notice, String> observe = (notice, ended) -> {
                if (ended != null) AlphaAgentNoticesPlugin.PendingExpiry.remember(app, ended);
                running.custodyChanged(notice);
            };
            var timer = new AlphaApplication.Expiry(credentials, null, observe, now::get, Runnable::run);
            timer.run();
            try (var listener = credentials.listen(notice -> observe.accept(notice, timer.notice(notice)))) {
                var renewal = credentials.beginRenewal();
                org.junit.Assert.assertNotNull(renewal);
                now.set(initial.keyExpiresAt());
                var renewed = new DeviceCredentialStore.Token("renewed", "fixture-renewed", account, until);
                assertEquals(DeviceCredentialStore.Kept.KEPT, credentials.tokenAnswered(renewal.attempt(), renewed));
                assertEquals(DeviceCredentialStore.Outcome.ACCEPTED,
                    credentials.acknowledged(renewal.attempt(), renewed.credentialId(), until));
                assertEquals(visit, AlphaAgentNoticesPlugin.presentation(credentials));
            }
            running.submit(() -> null).get(5, TimeUnit.SECONDS);
            assertThrows(SecurityException.class, running.visit()::check);
            assertEquals(activation, store.activation());
            assertEquals(tap, store.readNotice(pending));
            assertEquals(visit, app.getSharedPreferences("alpha-agent-notices", Context.MODE_PRIVATE).getString("DIGEST", null));

            var restored = journal.open(now::get);
            assertEquals(visit, AlphaAgentNoticesPlugin.presentation(restored));
            var resumed = process.open(restored);
            resumed.visit().check();
            store = ReflectionHelpers.getField(resumed, "store");
            assertEquals(visit, store.presentation());
            assertNull(store.activation());
            assertEquals(0, new JSONObject(store.readNotice(pending)).length());
            assertEquals("owner-withdrawn", new JSONObject(store.readNotice(ledger)).getJSONObject(key).getString("phase"));
            assertTrue(store.enabled(scope));
            assertNull(expiry.stored(app));

            signIn(restored, "bob", "second");
            var replacement = restored.current();
            resumed.custodyChanged(new CredentialPolicy.Notice.Announce(replacement.version(), replacement.account()));
            resumed.submit(() -> null).get(5, TimeUnit.SECONDS);
            String next = AlphaAgentNoticesPlugin.presentation(restored);
            assertNotEquals(visit, next);
            assertEquals(next, store.presentation());
            var fresh = new HostedDigestStore.Activation("6253c8f0-da60-40b9-b864-6ff0acfcd13f",
                ResidentDigestChannel.scopeDigest("bob", "agent"));
            String nextKey = "b".repeat(64);
            String waiting = new JSONObject().put("key", nextKey).toString();
            var freshRow = new JSONObject(entry.toString()).put("key", nextKey).put("ownerId", "bob")
                .put("scope", fresh.scopeDigest()).put("dispatchId", "03ec5167-2c7a-4e72-9519-990566df7a7a");
            store.writeNotice(ledger, new JSONObject().put(nextKey, freshRow).toString());
            store.setActivation(fresh);
            store.writeNotice(pending, waiting);
            AlphaAgentNoticesPlugin.PendingExpiry.remember(app, visit);
            var nextProcess = process.open(journal.open(now::get));
            nextProcess.visit().check();
            store = ReflectionHelpers.getField(nextProcess, "store");
            assertEquals(next, store.presentation());
            assertEquals(fresh, store.activation());
            assertEquals(waiting, store.readNotice(pending));
            assertEquals("posted", new JSONObject(store.readNotice(ledger)).getJSONObject(nextKey).getString("phase"));
            assertNull(expiry.stored(app));
        }
    }

    private final class DigestProcess implements AutoCloseable {
        private HostedDigestDelivery delivery;

        AutoCloseable isolate() {
            var previous = HostedDigestDelivery.running();
            ReflectionHelpers.setStaticField(HostedDigestDelivery.class, "process", null);
            return () -> {
                delivery = HostedDigestDelivery.running();
                ReflectionHelpers.setStaticField(HostedDigestDelivery.class, "process", previous);
                if (delivery != null) {
                    AutoCloseable readiness = ReflectionHelpers.getField(delivery, "readiness");
                    if (readiness != null) readiness.close();
                }
            };
        }

        HostedDigestDelivery open(DeviceCredentialStore credentials) throws Exception {
            close();
            delivery = ReflectionHelpers.callConstructor(HostedDigestDelivery.class,
                ReflectionHelpers.ClassParameter.from(Context.class, app),
                ReflectionHelpers.ClassParameter.from(ai.eliza.plugins.signin.CredentialReader.class, credentials));
            ReflectionHelpers.callInstanceMethod(delivery, "refresh", ReflectionHelpers.ClassParameter.from(boolean.class, false));
            delivery.submit(() -> null).get(5, TimeUnit.SECONDS);
            return delivery;
        }

        @Override public void close() {
            if (delivery == null) return;
            AlphaAgentNoticesPlugin.Retry retries = ReflectionHelpers.getField(delivery, "retries");
            retries.recovered();
            for (String field : new String[] {"io", "reads"}) {
                ExecutorService executor = ReflectionHelpers.getField(delivery, field);
                executor.shutdownNow();
            }
            delivery = null;
        }
    }

    @Test
    @Config(application = Application.class, manifest = Config.NONE)
    public void localReadinessAndRestartReconcileTheShadeAndInvalidateUnavailableDigests() throws Exception {
        resetNoticeFixture();
        var credentials = new Journal().open(System::currentTimeMillis);
        var delivery = HostedDigestDelivery.start(app, credentials);
        delivery.submit(() -> null).get(5, TimeUnit.SECONDS);
        AlphaAgentNoticesPlugin.observe(app, credentials, null, null);
        ExecutorService settling = ReflectionHelpers.getStaticField(AlphaAgentNoticesPlugin.class, "SETTLING");
        ExecutorService ready = ReflectionHelpers.getStaticField(AlphaLocalAgentRunner.class, "NOTICES");
        settling.submit(() -> {}).get(5, TimeUnit.SECONDS);
        var shown = app.getSharedPreferences("alpha-agent-notices", Context.MODE_PRIVATE);
        var refreshed = new AtomicLong();
        try (var subscription = HostedDigestDelivery.subscribe(refreshed::incrementAndGet)) {
            for (int launch = 1; launch <= 2; launch++) {
                assertTrue(shown.edit().putString("owner", "a".repeat(64)).commit());
                ReflectionHelpers.callStaticMethod(AlphaLocalAgentRunner.class, "notifyReadyObservers");
                ready.submit(() -> {}).get(5, TimeUnit.SECONDS);
                settling.submit(() -> {}).get(5, TimeUnit.SECONDS);
                delivery.submit(() -> null).get(5, TimeUnit.SECONDS);
                assertFalse(shown.contains("owner"));
                assertEquals(launch, refreshed.get());
                assertEquals(null, delivery.read());
            }
        }
    }

    @Test
    public void staleCloudReadyCallbackCannotCancelItsReplacement() {
        Set<Runnable> callbacks = ReflectionHelpers.getStaticField(AgentService.class, "readyObservers");
        var before = Set.copyOf(callbacks);
        try {
            ReflectionHelpers.callStaticMethod(AlphaAgentService.class, "scheduleStartModeSyncLocked",
                ReflectionHelpers.ClassParameter.from(Context.class, app),
                ReflectionHelpers.ClassParameter.from(long.class, 17L));
            Runnable stale = callbacks.stream().filter(item -> !before.contains(item)).findFirst().orElseThrow();
            String path = "/api/conversations/thread/messages/stream";
            assertFalse(AlphaAgentService.admitsInference(17L, "POST", path));
            assertTrue(AlphaAgentService.admitsInference(17L, "GET", path));
            assertTrue(AlphaAgentService.admitsInference(17L, "POST", "/api/alpha/local-llm/mode"));
            ReflectionHelpers.callStaticMethod(AlphaAgentService.class, "scheduleStartModeSyncLocked",
                ReflectionHelpers.ClassParameter.from(Context.class, app),
                ReflectionHelpers.ClassParameter.from(long.class, 18L));
            assertFalse(callbacks.contains(stale));
            Runnable current = callbacks.stream().filter(item -> !before.contains(item)).findFirst().orElseThrow();
            assertTrue(AlphaAgentService.admitsInference(17L, "POST", path));
            assertFalse(AlphaAgentService.admitsInference(18L, "POST", path));
            stale.run();
            assertTrue(callbacks.contains(current));
            assertFalse(AlphaAgentService.admitsInference(18L, "POST", path));
            current.run();
            assertFalse(callbacks.contains(current));
            assertFalse(AlphaAgentService.admitsInference(18L, "POST", path));
            assertTrue(AlphaAgentService.admitsInference(19L, "POST", path));
        } finally {
            ReflectionHelpers.callStaticMethod(AlphaAgentService.class, "cancelPendingStartModeSyncLocked");
        }
    }

    @Test
    public void retryAndExhaustionRevokeTheChildsProvidersBeforeAnotherLaunch() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        var owner = AlphaAgentCredentials.owner(app);
        ReflectionHelpers.setField(runner, "activeOwner", owner);
        String retired = "retired";
        try {
            for (int attempt : new int[] {0, 4}) {
                long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
                    ReflectionHelpers.ClassParameter.from(boolean.class, true));
                var environment = runner.providerEnvironment(epoch, owner, Map.of(
                    AlphaContactsBridge.ENV_BRIDGE_TOKEN, retired,
                    AlphaContactsBridge.ENV_BRIDGE_URL, "retired"));
                assertTrue(environment.containsKey(AlphaContactsBridge.ENV_BRIDGE_TOKEN));
                assertNotEquals(retired, environment.get(AlphaContactsBridge.ENV_BRIDGE_TOKEN));
                retired = environment.get(AlphaContactsBridge.ENV_BRIDGE_TOKEN);
                AlphaContactsBridge contacts = ReflectionHelpers.getStaticField(AlphaContactsBridge.class, "sharedInstance");
                assertTrue(contacts.isRunning());
                ReflectionHelpers.setField(runner, "restartAttempt", attempt);
                ReflectionHelpers.callInstanceMethod(runner, "failOrScheduleRestartLocked",
                    ReflectionHelpers.ClassParameter.from(long.class, epoch),
                    ReflectionHelpers.ClassParameter.from(String.class, "exit"),
                    ReflectionHelpers.ClassParameter.from(String.class, "Child exited"));
                assertFalse(contacts.isRunning());
                assertEquals(null, contacts.bearerToken());
                assertEquals(attempt == 0 ? "starting" : "failed", runner.statusJson().getString("state"));
            }
        } finally {
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    private JSONObject publishResident(AlphaLocalAgentRunner runner, IAlphaAgentBroker broker) throws Exception {
        var owner = AlphaAgentCredentials.owner(app);
        ReflectionHelpers.setField(runner, "activeOwner", owner);
        long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
            ReflectionHelpers.ClassParameter.from(boolean.class, true));
        assertFalse(new JSONObject(broker.getStatusJson()).has("ownerScope"));
        boolean ready = ReflectionHelpers.callInstanceMethod(runner, "publishReadyChannel",
            ReflectionHelpers.ClassParameter.from(long.class, epoch),
            ReflectionHelpers.ClassParameter.from(Path.class, app.getCacheDir().toPath().resolve("local.sock")),
            ReflectionHelpers.ClassParameter.from(String.class, "local"));
        assertTrue(ready);
        var state = new JSONObject(broker.getStatusJson());
        assertEquals(epoch, state.getLong("epoch"));
        assertEquals(owner.scope(), state.getString("ownerScope"));
        return state;
    }

    private void installBrokerPackage(String name) {
        var installed = new PackageInfo();
        installed.packageName = name;
        installed.applicationInfo = new ApplicationInfo(app.getApplicationInfo());
        installed.applicationInfo.packageName = installed.packageName;
        installed.applicationInfo.uid = android.os.Binder.getCallingUid();
        installed.signatures = new Signature[] {new Signature(new byte[] {0x12, 0x34})};
        installed.signingInfo = new SigningInfo();
        Shadows.shadowOf(installed.signingInfo).setSignatures(installed.signatures);
        Shadows.shadowOf(app.getPackageManager()).installPackage(installed);
    }

    // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"; spec/app/account/index.md, "Story: Change what the agent runs on"
    @Test
    public void onlyTheOwnerStartOfASuitePageLiftsAStopAndItsTemporaryStopEndsWithIt() throws Exception {
        installBrokerPackage(AlphaIpcContract.CORE_PACKAGE);
        Shadows.shadowOf(app.getPackageManager()).setPackagesForUid(android.os.Binder.getCallingUid(), AlphaIpcContract.CORE_PACKAGE);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        var broker = IAlphaAgentBroker.Stub.asInterface(service.onBind(new Intent(AlphaIpcContract.ACTION_AGENT_BROKER)));
        boolean retired = false;
        try {
            broker.lifecycleCommand("stop");
            for (String command : new String[] {"startAutomatic", "startTransport"}) {
                assertEquals(command, "unavailable", new JSONObject(broker.lifecycleCommand(command)).getString("state"));
                assertTrue(command, AlphaAgentService.isOwnerStopped(app));
            }
            RuntimeUpdatePause.configureStartAdmission(() -> false);
            assertEquals("unavailable", new JSONObject(broker.lifecycleCommand("start")).getString("state"));
            assertTrue(AlphaAgentService.isOwnerStopped(app));
            RuntimeUpdatePause.configureStartAdmission(() -> true);
            broker.lifecycleCommand("start");
            assertFalse(AlphaAgentService.isOwnerStopped(app));

            broker.lifecycleCommand("stopTemporary");
            assertFalse(AlphaAgentService.isOwnerStopped(app));
            assertFalse(AlphaAgentService.startAgent(app));
            int page = android.os.Binder.getCallingPid();
            org.robolectric.shadows.ShadowBinder.setCallingPid(page + 1);
            for (String command : new String[] {"startAutomatic", "startTransport", "start", "stopTemporary"}) {
                assertEquals(command, "unavailable", new JSONObject(broker.lifecycleCommand(command)).getString("state"));
            }
            org.robolectric.shadows.ShadowBinder.setCallingPid(page);
            assertFalse(AlphaAgentService.startAgent(app));
            broker.lifecycleCommand("startAutomatic");
            assertTrue(AlphaAgentService.startAgent(app));

            broker.lifecycleCommand("stopTemporary");
            assertFalse(AlphaAgentService.startAgent(app));
            service.onDestroy();
            retired = true;
            assertTrue(AlphaAgentService.startAgent(app));
        } finally {
            RuntimeUpdatePause.configureStartAdmission(() -> true);
            if (!retired) service.onDestroy();
            store.signOut();
        }
    }

    // spec/agent/index.md, "Only the phone's native channel can verify that a reviewed recording was erased"
    @Test
    public void onlyTheNotesAppReachesTheResidentRecordingCleanup() throws Exception {
        String receipt = new JSONObject().put("audioId", "a2f96063-9bbd-4468-bed1-81d16c2e8ad3")
            .put("noteId", "d7babf55-dcee-4691-a1b3-07d87575b415").put("operationId", "b76db9b0-57a3-44d3-8718-40a5ecb043e5")
            .put("deletedAt", "2026-12-22T00:00:00.000Z").toString();
        for (String phase : new String[] {"prepareRecordingCleanup", "confirmRecordingCleanup"}) {
            for (var caller : Map.of("ai.alphacompute.notes", "UNAVAILABLE", "ai.alphacompute.phone", "UNAUTHORIZED").entrySet()) {
                var reply = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(
                    app, AlphaSuitePolicy.defaults(), caller.getKey(), "AlphaNotes", phase, receipt));
                assertEquals(caller.getKey(), caller.getValue(), reply.getString("error"));
            }
        }
    }

    // spec/agent/index.md, "Retired overlay bindings cannot reconnect or complete work for a later visit"
    @Test
    public void aRetainedBrokerCannotUndoStopOrRetireItsSuccessor() throws Exception {
        installBrokerPackage(AlphaIpcContract.CORE_PACKAGE);
        Shadows.shadowOf(app.getPackageManager()).setPackagesForUid(android.os.Binder.getCallingUid(), AlphaIpcContract.CORE_PACKAGE);
        var intent = new Intent(AlphaIpcContract.ACTION_AGENT_BROKER);
        var first = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        var retained = IAlphaAgentBroker.Stub.asInterface(first.onBind(intent));
        var next = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        var current = IAlphaAgentBroker.Stub.asInterface(next.onBind(intent));
        try {
            assertTrue(new JSONObject(retained.lifecycleCommand("stop")).has("state"));
        } finally {
            first.onDestroy();
        }
        try {
            assertTrue(AlphaAgentService.isOwnerStopped(app));
            var stale = new JSONObject(retained.getStatusJson());
            assertFalse(stale.getBoolean("available"));
            assertEquals("unavailable", stale.getString("state"));
            assertFalse(stale.has("alertOwnerScope"));
            assertFalse(stale.has("ownerScope"));
            assertThrows(SecurityException.class, () -> retained.lifecycleCommand("start"));
            assertThrows(SecurityException.class, () -> retained.lifecycleCommand("restart"));
            assertThrows(SecurityException.class, () -> AlphaAgentService.restartAgent(first));
            assertTrue(AlphaAgentService.isOwnerStopped(app));
            AlphaAgentService.clearOwnerStopped(app);
            assertThrows(SecurityException.class, () -> retained.lifecycleCommand("stop"));
            assertThrows(SecurityException.class, () -> AlphaAgentService.stopForOwner(first));
            assertFalse(AlphaAgentService.isOwnerStopped(app));
            assertTrue(new JSONObject(current.lifecycleCommand("stop")).has("state"));
            assertTrue(AlphaAgentService.isOwnerStopped(app));
            assertEquals(AlphaAgentCredentials.owner(app).scope(),
                new JSONObject(current.getStatusJson()).getString("alertOwnerScope"));
        } finally {
            next.onDestroy();
        }
    }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    @Test
    public void draftVisitSurvivesOnlyTheSameAgentAndVisitAndOnlyReachesTheTwoSignedComposers() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        var credentials = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        String assistant = "ai.alphacompute.native.assistant";
        String field = "assistantDraftVisit";
        String agent = "11111111-1111-4111-8111-111111111111";
        for (String name : new String[] { AlphaIpcContract.CORE_PACKAGE, assistant, AlphaIpcContract.OS_OVERLAY_PACKAGE }) {
            installBrokerPackage(name);
        }
        var packages = Shadows.shadowOf(app.getPackageManager());
        int uid = android.os.Binder.getCallingUid();
        packages.setPackagesForUid(uid, assistant);
        var service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        var broker = IAlphaAgentBroker.Stub.asInterface(service.onBind(new Intent(AlphaIpcContract.ACTION_AGENT_BROKER)));
        try {
            credentials.signOut();
            assertFalse(publishResident(runner, broker).has(field));
            Path local = Files.createDirectories(AlphaAgentCredentials.owner(app).localStateDirectory(app)).resolve("agent-id");
            Files.write(local, ("invalid").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertFalse(new JSONObject(broker.getStatusJson()).has(field));
            Files.write(local, (agent + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var first = new JSONObject(broker.getStatusJson());
            String stamp = first.getString(field);
            assertTrue(stamp.matches("[0-9a-f]{64}"));
            assertFalse(first.toString().contains(agent));
            assertFalse(AlphaAgentService.suiteStatus(app).has(field));
            packages.setPackagesForUid(uid, AlphaIpcContract.CORE_PACKAGE);
            assertFalse(new JSONObject(broker.getStatusJson()).has(field));
            packages.setPackagesForUid(uid, AlphaIpcContract.OS_OVERLAY_PACKAGE);
            var pushed = new CompletableFuture<String>();
            broker.subscribeEvents("visit", "status", "", new IAlphaEventCallback.Stub() {
                @Override public void onEvent(String id, long seq, String json) { pushed.complete(json); }
                @Override public void onEnd(String id, String kind, String code) {}
            });
            assertEquals(stamp, new JSONObject(pushed.get(3, TimeUnit.SECONDS)).getString(field));
            broker.unsubscribeEvents("visit");
            packages.setPackagesForUid(uid, assistant);
            var recovered = publishResident(runner, broker);
            assertNotEquals(first.getLong("epoch"), recovered.getLong("epoch"));
            assertEquals(stamp, recovered.getString(field));
            Files.write(local, ("22222222-2222-4222-8222-222222222222\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertNotEquals(stamp, publishResident(runner, broker).getString(field));
            Files.write(local, (agent).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            signIn(credentials, "alice", "first");
            assertFalse(new JSONObject(broker.getStatusJson()).has(field));
            Path account = Files.createDirectories(AlphaAgentCredentials.owner(app).localStateDirectory(app)).resolve("agent-id");
            Files.write(account, (agent).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            String signed = publishResident(runner, broker).getString(field);
            assertNotEquals(stamp, signed);
            assertEquals(signed, publishResident(runner, broker).getString(field));
            credentials.signOut();
            assertFalse(new JSONObject(broker.getStatusJson()).has(field));
            assertNotEquals(stamp, publishResident(runner, broker).getString(field));
            signIn(credentials, "alice", "first");
            assertNotEquals(signed, publishResident(runner, broker).getString(field));
        } finally {
            service.onDestroy();
            credentials.signOut();
            var channel = AgentService.channel();
            channel.retire(channel.policy().servingEpoch());
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    @Test
    public void aBoundClientCannotCarryAQueuedTurnAcrossSignOutOwnerChangesOrRecovery() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        var credentials = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        installBrokerPackage(AlphaIpcContract.CORE_PACKAGE);

        var service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        var broker = IAlphaAgentBroker.Stub.asInterface(service.onBind(new Intent(AlphaIpcContract.ACTION_AGENT_BROKER)));
        ThreadPoolExecutor io = ReflectionHelpers.getField(service, "ioWorkers");
        io.setCorePoolSize(1);
        io.setMaximumPoolSize(1);
        var release = new CountDownLatch(1);
        io.submit(() -> release.await(30, TimeUnit.SECONDS));
        try {
            signIn(credentials, "alice", "first");
            var first = publishResident(runner, broker);
            var headers = new JSONObject().put("X-Alpha-Owner-Scope", first.getString("ownerScope"))
                .put("X-Alpha-Owner-Epoch", Long.toString(first.getLong("epoch")));
            var outcome = new CompletableFuture<String>();
            broker.request("queued-turn", "POST", "/api/conversations/11111111-2222-4333-8444-555555555555/messages",
                new byte[0], null, headers.toString(), new IAlphaRequestCallback.Stub() {
                    @Override public void onResponse(String id, int status, byte[] body, android.os.ParcelFileDescriptor fd) {
                        outcome.complete("response");
                    }
                    @Override public void onError(String id, String code, String detail) {
                        outcome.complete(code);
                    }
                });
            assertFalse(outcome.isDone());
            credentials.signOut();
            assertFalse(new JSONObject(broker.getStatusJson()).has("ownerScope"));
            var local = publishResident(runner, broker);
            assertNotEquals(first.getString("ownerScope"), local.getString("ownerScope"));
            signIn(credentials, "alice", "second");
            assertFalse(new JSONObject(broker.getStatusJson()).has("ownerScope"));
            var other = publishResident(runner, broker);
            assertNotEquals(first.getString("ownerScope"), other.getString("ownerScope"));
            credentials.signOut();
            signIn(credentials, "alice", "first");
            var restored = publishResident(runner, broker);
            assertEquals(first.getString("ownerScope"), restored.getString("ownerScope"));
            assertTrue(restored.getLong("epoch") > other.getLong("epoch"));
            release.countDown();
            assertEquals("NotReady", outcome.get(5, TimeUnit.SECONDS));
            assertFalse(broker.abort("queued-turn"));
        } finally {
            release.countDown();
            service.onDestroy();
            credentials.signOut();
            var channel = AgentService.channel();
            channel.retire(channel.policy().servingEpoch());
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    @Test
    public void calendarUpdatesExposeOnlyARevisionToTheOriginatingPackageAndSession() throws Exception {
        var session = new AlphaAgentService.Session(17L, "a".repeat(64));
        String assistant = "ai.alphacompute.native.assistant";
        var status = new JSONObject();
        AlphaAgentService.calendarReplyReady(assistant, session);
        AlphaAgentService.describeCalendarChange(status, session, assistant);
        long first = status.getLong("calendarCompletionRevision");
        assertTrue(first > 0);
        assertEquals(1, status.length());
        AlphaAgentService.calendarReplyReady(assistant, session);
        AlphaAgentService.describeCalendarChange(status, session, assistant);
        assertEquals(first + 1, status.getLong("calendarCompletionRevision"));
        AlphaAgentService.describeCalendarChange(status, session, "ai.alphacompute.os.overlay");
        assertEquals(0, status.length());
        AlphaAgentService.describeCalendarChange(status, new AlphaAgentService.Session(17L, "b".repeat(64)), assistant);
        assertEquals(0, status.length());
        AlphaAgentService.describeCalendarChange(status, new AlphaAgentService.Session(18L, session.ownerScope()), assistant);
        assertEquals(0, status.length());
        AlphaAgentService.describeCalendarChange(status, null, assistant);
        assertEquals(0, status.length());
    }

    @Test
    public void signalCapabilityRequiresTheExactServingOwnerAndLaunch() throws Exception {
        var active = new AlphaAgentService.Session(7, "a".repeat(64));
        var status = new JSONObject().put("state", "running").put("epoch", 7);
        AlphaAgentService.describeSuiteSession(status, active, active, HostedInference.CLOUD);
        assertEquals("android-loopback", status.getString("signalBackend"));
        assertEquals("cloud", status.getString("inferenceProvider"));
        assertEquals(5, status.length());
        AlphaAgentService.describeSuiteSession(status, active, new AlphaAgentService.Session(7, "b".repeat(64)), HostedInference.CLOUD);
        assertFalse(status.has("signalBackend"));
        AlphaAgentService.describeSuiteSession(status, active, new AlphaAgentService.Session(6, active.ownerScope()), HostedInference.CLOUD);
        assertFalse(status.has("signalBackend"));
        AlphaAgentService.describeSuiteSession(status, active, null, HostedInference.CLOUD);
        assertFalse(status.has("signalBackend"));
        assertEquals(active.ownerScope(), status.getString("ownerScope"));
        status.put("inferenceProvider", "cloud");
        AlphaAgentService.describeSuiteSession(status, null, active, HostedInference.CLOUD);
        assertFalse(status.has("inferenceProvider"));
        assertFalse(status.has("ownerScope"));
        assertFalse(status.has("signalBackend"));
        AlphaAgentService.describeSuiteSession(status.put("state", "starting"), active, active, HostedInference.CLOUD);
        assertFalse(status.has("signalBackend"));
        assertFalse(status.has("inferenceProvider"));
        status.put("state", "running").put("epoch", 8);
        AlphaAgentService.describeSuiteSession(status, active, active, HostedInference.CLOUD);
        assertFalse(status.has("inferenceProvider"));
        assertFalse(status.has("signalBackend"));
        assertFalse(status.has("ownerScope"));
    }

    // spec/app/assistant/context.md, "Story: Know when my words leave the phone"
    @Test
    public void disclosureRequiresACurrentProviderAndNamesOnlyVerifiedDestinations() {
        var served = new AlphaDirectConfigStore.LlmConfig(true, "user-entered", "https://api.cerebras.ai/v1/",
            "sensitive-model", "test-only-private-key", 9, 1);
        assertEquals("Cerebras",
            AlphaAgentService.directProvider(served, 9).label);
        assertNull(AlphaAgentService.directProvider(served, 8));
        assertNull(AlphaAgentService.directProvider(null, 9));
        var custom = new AlphaDirectConfigStore.LlmConfig(true, "openai", "https://api.openai.com.example/v1/private",
            "sensitive-model", "test-only-private-key", 10, 1);
        assertEquals(HostedInference.CUSTOM, AlphaAgentService.directProvider(custom, 10));
        assertEquals("Custom provider",
            AlphaAgentService.directProvider(custom, 10).label);
        assertEquals("Alpha Cloud", HostedInference.CLOUD.label);
        assertNull(AlphaAgentService.inferenceDisclosure(null));
    }

    @Test
    public void lostCustodyOrForegroundDuringStartupCannotDisplaceTheServingChannel() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        var channel = AgentService.channel();
        long cloud = channel.policy().firstOpenable(1L);
        Path socket = app.getCacheDir().toPath().resolve("handoff.sock");
        assertTrue(channel.open(cloud, "cloud", socket));
        try {
            for (boolean background : new boolean[] {true, false}) {
                ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(app));
                long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
                    ReflectionHelpers.ClassParameter.from(boolean.class, true));
                if (background) setUserForeground(false);
                else assertTrue(app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().remove("device-owner").commit());
                boolean ready = ReflectionHelpers.callInstanceMethod(runner, "publishReadyChannel",
                    ReflectionHelpers.ClassParameter.from(long.class, epoch),
                    ReflectionHelpers.ClassParameter.from(Path.class, socket),
                    ReflectionHelpers.ClassParameter.from(String.class, "local"));
                assertFalse(ready);
                assertEquals("owner", runner.statusJson().getString("failure"));
                assertEquals(cloud, channel.policy().servingEpoch());
                setUserForeground(true);
            }
        } finally {
            setUserForeground(true);
            channel.retire(channel.policy().servingEpoch());
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    @Test
    public void localAdviceNeedsTheSameResidentOwnerAndTextRoute() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        var channel = AgentService.channel();
        ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(app));
        long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
            ReflectionHelpers.ClassParameter.from(boolean.class, true));
        try {
            boolean ready = ReflectionHelpers.callInstanceMethod(runner, "publishReadyChannel",
                ReflectionHelpers.ClassParameter.from(long.class, epoch),
                ReflectionHelpers.ClassParameter.from(Path.class, app.getCacheDir().toPath().resolve("local.sock")),
                ReflectionHelpers.ClassParameter.from(String.class, "local"));
            assertTrue(ready);
            var prefs = app.getSharedPreferences("alpha-shared-preferences", Context.MODE_PRIVATE);
            assertNull(AlphaAgentService.localInferenceForTurn(app, channel, epoch));
            assertTrue(prefs.edit().putString(AlphaIpcContract.KEY_LLM_MODE, "local").commit());
            assertNull(AlphaAgentService.localInferenceForTurn(app, channel, epoch + 1));
            var local = AlphaAgentService.localInferenceForTurn(app, channel, epoch);
            assertTrue(local != null && local.getAsBoolean());
            assertTrue(prefs.edit().putString(AlphaIpcContract.KEY_LLM_MODE, "cloud").commit());
            assertFalse(local.getAsBoolean());
            assertTrue(prefs.edit().putString(AlphaIpcContract.KEY_LLM_MODE, "local").commit());
            var owner = AlphaAgentService.localInferenceForTurn(app, channel, epoch);
            assertTrue(owner != null && owner.getAsBoolean());
            assertTrue(app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().remove("device-owner").commit());
            assertFalse(owner.getAsBoolean());
            assertNull(AlphaAgentService.localInferenceForTurn(app, channel, epoch));
        } finally {
            channel.retire(epoch);
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    @Test
    public void deviceScopeSurvivesRelaunchAndDisappearsWhenCustodyOrUserChanges() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        var owner = AlphaAgentCredentials.owner(app);
        assertTrue(owner != null && owner.device() && owner.scope().matches("[a-f0-9]{64}"));
        AlphaAgentService.Session previous = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            ReflectionHelpers.setField(runner, "activeOwner", owner);
            long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
                ReflectionHelpers.ClassParameter.from(boolean.class, true));
            try {
                assertFalse(AlphaAgentService.suiteStatus(app).has("ownerScope"));
                boolean ready = ReflectionHelpers.callInstanceMethod(runner, "publishReadyChannel",
                    ReflectionHelpers.ClassParameter.from(long.class, epoch),
                    ReflectionHelpers.ClassParameter.from(Path.class, app.getCacheDir().toPath().resolve("local.sock")),
                    ReflectionHelpers.ClassParameter.from(String.class, "local"));
                assertTrue(ready);
                JSONObject result = AlphaAgentService.suiteStatus(app);
                assertEquals(epoch, result.getLong("epoch"));
                assertEquals(owner.scope(), result.getString("ownerScope"));
                var current = AlphaAgentService.servingSession(app);
                AtomicLong sends = new AtomicLong();
                AlphaAgentService.dispatchMode(app, previous, sends::incrementAndGet);
                assertEquals(0L, sends.get());
                AlphaAgentService.dispatchMode(app, current, () -> {
                    assertTrue(Thread.holdsLock(AgentService.channel().policy()));
                    sends.incrementAndGet();
                });
                assertEquals(1L, sends.get());
                previous = current;
                var users = Shadows.shadowOf(app.getSystemService(UserManager.class));
                users.setUserUnlocked(false);
                try {
                    assertEquals(null, AlphaAgentService.servingSession(app));
                    var unavailable = AlphaAgentService.suiteStatus(app);
                    assertFalse(unavailable.has("ownerScope"));
                    assertFalse(unavailable.has("alertOwnerScope"));
                } finally {
                    users.setUserUnlocked(true);
                }
                setUserForeground(false);
                assertFalse(AlphaAgentService.suiteStatus(app).has("ownerScope"));
                AlphaAgentService.dispatchMode(app, current, sends::incrementAndGet);
                assertEquals(1L, sends.get());
                setUserForeground(true);
                if (attempt == 1) {
                    app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().remove("device-owner").commit();
                    assertFalse(AlphaAgentService.suiteStatus(app).has("ownerScope"));
                    AlphaAgentService.dispatchMode(app, current, sends::incrementAndGet);
                    assertEquals(1L, sends.get());
                }
            } finally {
                AgentService.channel().retire(epoch);
                assertTrue(runner.stopAndAwait(5_000L));
            }
        }
    }

    private void observe(AlphaLocalAgentRunner runner, long epoch, HealthPolicy.ProbeReply probe, long uptimeMs) {
        ReflectionHelpers.callInstanceMethod(runner, "observeProbe",
            ReflectionHelpers.ClassParameter.from(long.class, epoch),
            ReflectionHelpers.ClassParameter.from(HealthPolicy.Probed.class, new HealthPolicy.Probed(probe)),
            ReflectionHelpers.ClassParameter.from(long.class, TimeUnit.MILLISECONDS.toNanos(uptimeMs)));
    }

    private static HealthPolicy.Answered localHealth(String ready, String epoch) {
        String reply = "{\"ready\":" + ready + ",\"runtime\":\"ok\",\"agentState\":\"running\",\"epoch\":" + epoch + "}";
        return new HealthPolicy.Answered(200, AlphaLocalAgentRunner.healthBody(reply.getBytes(StandardCharsets.UTF_8)));
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    public void onlyTheTypedLocalHealthReplyForThisLaunchCanConfirmReadiness() {
        long epoch = 4_294_967_297L;
        String current = Long.toString(epoch);
        assertEquals(HealthPolicy.Probe.OK, HealthPolicy.classify(localHealth("true", "7"), 7L));
        assertEquals(HealthPolicy.Probe.OK, HealthPolicy.classify(localHealth("true", current), epoch));
        assertEquals(HealthPolicy.Probe.DEAD, HealthPolicy.classify(localHealth("true", current), epoch + 1L));
        assertEquals(HealthPolicy.Probe.DEAD, HealthPolicy.classify(localHealth("false", current), epoch));
        assertEquals(HealthPolicy.Probe.DEAD, HealthPolicy.classify(localHealth("\"true\"", current), epoch));
        assertEquals(HealthPolicy.Probe.DEAD, HealthPolicy.classify(localHealth("true", "\"" + current + "\""), epoch));
        assertEquals(HealthPolicy.Probe.DEAD, HealthPolicy.classify(localHealth("true", current + ".5"), epoch));
    }

    @Test
    public void onlyStableHealthRestoresTheRetryBudgetAndThreeBusyProbesRetireTheChannel() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(app));
        long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
            ReflectionHelpers.ClassParameter.from(boolean.class, true));
        ReflectionHelpers.setField(runner, "childEpoch", epoch);
        boolean ready = ReflectionHelpers.callInstanceMethod(runner, "publishReadyChannel",
            ReflectionHelpers.ClassParameter.from(long.class, epoch),
            ReflectionHelpers.ClassParameter.from(Path.class, app.getCacheDir().toPath().resolve("local.sock")),
            ReflectionHelpers.ClassParameter.from(String.class, "local"));
        assertTrue(ready);
        try {
            var ok = localHealth("true", Long.toString(epoch));
            var busy = new HealthPolicy.Unanswered(true, true);
            ReflectionHelpers.setField(runner, "restartAttempt", 4);
            observe(runner, epoch, ok, 1_000L);
            assertEquals(4, (int) ReflectionHelpers.getField(runner, "restartAttempt"));
            observe(runner, epoch, localHealth("true", epoch + ".5"), HealthPolicy.STABLE_RUN_MS);
            assertEquals(4, (int) ReflectionHelpers.getField(runner, "restartAttempt"));
            observe(runner, epoch, ok, HealthPolicy.STABLE_RUN_MS);
            assertEquals(0, (int) ReflectionHelpers.getField(runner, "restartAttempt"));
            ReflectionHelpers.setField(runner, "restartAttempt", 4);
            observe(runner, epoch - 1L, busy, 1_000L);
            for (int i = 1; i < HealthPolicy.BUSY_RESTART_TICKS; i++) observe(runner, epoch, busy, 1_000L);
            assertTrue(runner.isRunning());
            observe(runner, epoch, busy, 1_000L);
            assertTrue(runner.exhausted());
            assertEquals(0L, AgentService.channel().policy().servingEpoch());
            assertEquals("unhealthy", runner.statusJson().getString("failure"));
        } finally {
            AgentService.channel().retire(epoch);
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    @Test
    public void joiningARetryDoesNotReopenTheRetiredLaunchOrResetItsBudget() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        var owner = AlphaAgentCredentials.owner(app);
        ReflectionHelpers.setField(runner, "activeOwner", owner);
        long epoch = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
            ReflectionHelpers.ClassParameter.from(boolean.class, true));
        ReflectionHelpers.setField(runner, "restartAttempt", 3);
        ReflectionHelpers.callInstanceMethod(runner, "failOrScheduleRestartLocked",
            ReflectionHelpers.ClassParameter.from(long.class, epoch),
            ReflectionHelpers.ClassParameter.from(String.class, "exit"),
            ReflectionHelpers.ClassParameter.from(String.class, "Exited"));
        try {
            Future<?> retry = ReflectionHelpers.getField(runner, "restartTask");
            runner.start(Map.of(), null);
            ScheduledThreadPoolExecutor launches = ReflectionHelpers.getField(runner, "serial");
            launches.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertFalse(retry.isCancelled());
            assertEquals("starting", runner.statusJson().getString("state"));
            assertEquals(epoch, runner.statusJson().getLong("epoch"));
            assertEquals(4, (int) ReflectionHelpers.getField(runner, "restartAttempt"));
        } finally {
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    private void assertRetryClaimsOnlyItsOriginalChannel(boolean interveningCloudLaunch) throws Exception {
        AlphaLocalAgentRunner runner = ReflectionHelpers.callConstructor(AlphaLocalAgentRunner.class,
            ReflectionHelpers.ClassParameter.from(Context.class, app));
        ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(app));
        AgentChannel channel = AgentService.channel();
        Path socket = app.getCacheDir().toPath().resolve("handoff.sock");
        long cloud = channel.policy().firstOpenable(1L);
        assertTrue(channel.open(cloud, "cloud", socket));
        long serving = cloud;
        try {
            long first = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
                ReflectionHelpers.ClassParameter.from(boolean.class, true));
            long retry = ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
                ReflectionHelpers.ClassParameter.from(boolean.class, false));
            assertTrue(retry > first);
            if (interveningCloudLaunch) {
                assertTrue(channel.retire(cloud));
                serving = retry + 1L;
                assertTrue(channel.open(serving, "replacement", socket));
            }
            boolean ready = ReflectionHelpers.callInstanceMethod(runner, "publishReadyChannel",
                ReflectionHelpers.ClassParameter.from(long.class, retry),
                ReflectionHelpers.ClassParameter.from(Path.class, socket),
                ReflectionHelpers.ClassParameter.from(String.class, "local"));
            assertEquals(!interveningCloudLaunch, ready);
            if (ready) serving = retry;
            assertEquals(serving, channel.policy().servingEpoch());
            assertEquals(ready ? "running" : "failed", runner.statusJson().getString("state"));
        } finally {
            channel.retire(serving);
        }
    }

    private void assertStalePayloadCannotPublish(boolean startAgain) throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch unavailable = new CountDownLatch(1);
        Path files = Files.createTempDirectory(app.getCacheDir().toPath(), "local-agent-race");
        Files.createDirectory(files.resolve("agent-runtime"));
        Context packages = new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getFilesDir() { return files.toFile(); }
            @Override public ApplicationInfo getApplicationInfo() {
                ApplicationInfo info = new ApplicationInfo(super.getApplicationInfo());
                info.nativeLibraryDir = files.toString();
                return info;
            }
            @Override public AssetManager getAssets() {
                reading.countDown();
                try {
                    if (!unavailable.await(10, TimeUnit.SECONDS)) throw new AssertionError("The asset read was not released");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                return Resources.getSystem().getAssets();
            }
        };
        AlphaLocalAgentRunner runner = ReflectionHelpers.callConstructor(AlphaLocalAgentRunner.class,
            ReflectionHelpers.ClassParameter.from(Context.class, packages));
        ScheduledThreadPoolExecutor launches = ReflectionHelpers.getField(runner, "serial");
        try {
            runner.start(Map.of(), null);
            assertTrue("Local launch reached Android assets", reading.await(10, TimeUnit.SECONDS));
            Future<JSONObject> afterRead = launches.submit(runner::statusJson);
            runner.stop();
            if (startAgain) runner.start(Map.of(), null);
            JSONObject afterCommand = runner.statusJson();
            unavailable.countDown();
            JSONObject afterOldLaunch = afterRead.get(10, TimeUnit.SECONDS);
            assertEquals(startAgain ? "starting" : "stopped", afterOldLaunch.getString("state"));
            assertEquals(afterCommand.getLong("epoch"), afterOldLaunch.getLong("epoch"));
            assertFalse(afterOldLaunch.has("failure"));
        } finally {
            unavailable.countDown();
            runner.stop();
            launches.shutdown();
            assertTrue(launches.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    public void stopDuringAsyncLaunchFailureNeverRevertsStatusFromStopped() throws Exception {
        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        AtomicBoolean stopped = new AtomicBoolean(false);
        AtomicReference<String> violation = new AtomicReference<>();
        CountDownLatch launchNotified = new CountDownLatch(1);
        CountDownLatch stopNotified = new CountDownLatch(1);

        try (AutoCloseable ignored = AlphaLocalAgentRunner.observe(() -> {
            if (!runner.isActive()) {
                JSONObject status = runner.statusJson();
                String state = status.optString("state");
                long epoch = status.optLong("epoch", -1L);
                if (!"stopped".equals(state) || epoch != 0L || status.has("failure") || status.has("error")) {
                    violation.compareAndSet(null, "Observed non-stopped snapshot while inactive: " + status);
                }
                if (stopped.get()) {
                    stopNotified.countDown();
                }
            } else {
                launchNotified.countDown();
            }
        })) {
            runner.start(Map.of("ALPHA_LLM_MODE", "local"), null);
            assertTrue("Expected async launch notification", launchNotified.await(5, TimeUnit.SECONDS));

            stopped.set(true);
            runner.stop();
            assertStoppedSnapshot(runner);

            assertTrue("Expected stop status notification", stopNotified.await(5, TimeUnit.SECONDS));
        }

        CountDownLatch notified = new CountDownLatch(1);
        try (AutoCloseable ignored = AlphaLocalAgentRunner.observe(() -> {
            if (!runner.isActive()) {
                JSONObject status = runner.statusJson();
                String state = status.optString("state");
                long epoch = status.optLong("epoch", -1L);
                if (!"stopped".equals(state) || epoch != 0L || status.has("failure") || status.has("error")) {
                    violation.compareAndSet(null, "Observed non-stopped snapshot while draining: " + status);
                }
                notified.countDown();
            }
        })) {
            runner.stop();
            assertTrue("Expected stop status notification", notified.await(5, TimeUnit.SECONDS));
            assertStoppedAfterLaunches(runner);
        }

        assertEquals(null, violation.get());
        assertStoppedSnapshot(runner);
    }

    @Test
    public void repeatedStartRestartStopCyclesKeepStoppedStateAndMonotonicEpochs() throws Exception {
        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        AtomicReference<String> violation = new AtomicReference<>();
        // Even sequence means stop() has returned and no start()/restart() has begun yet.
        AtomicLong testPhaseSeq = new AtomicLong(0L);

        try (AutoCloseable ignored = AlphaLocalAgentRunner.observe(() -> {
            long seqBefore = testPhaseSeq.get();
            JSONObject status = runner.statusJson();
            long seqAfter = testPhaseSeq.get();
            String state = status.optString("state");
            long epoch = status.optLong("epoch", -1L);
            if ("stopped".equals(state)) {
                if (epoch != 0L || status.has("failure") || status.has("error")) {
                    violation.compareAndSet(null, "Inconsistent stopped snapshot: " + status);
                }
            } else if (epoch <= 0L) {
                violation.compareAndSet(null, "Non-stopped snapshot missing positive epoch: " + status);
            }
            if (seqBefore == seqAfter && (seqBefore & 1L) == 0L) {
                if (!"stopped".equals(state) || epoch != 0L || status.has("failure") || status.has("error")) {
                    violation.compareAndSet(null, "Observed non-stopped snapshot while stopped: " + status);
                }
            }
        })) {
            long previousEpoch = 0L;
            for (int i = 0; i < 60; i++) {
                testPhaseSeq.incrementAndGet();
                runner.start(Map.of("ALPHA_LLM_MODE", "local"), null);
                assertTrue(runner.isActive());
                JSONObject started = runner.statusJson();
                assertNotEquals("stopped", started.optString("state"));
                long startEpoch = started.optLong("epoch", 0L);
                assertTrue("Epoch must advance monotonically across cycles", startEpoch > previousEpoch);
                previousEpoch = startEpoch;

                if ((i % 4) == 1) {
                    Thread.yield();
                } else if ((i % 4) == 2) {
                    LockSupport.parkNanos(TimeUnit.MICROSECONDS.toNanos(150L));
                } else if ((i % 4) == 3) {
                    runner.restart(Map.of("ALPHA_LLM_MODE", "local"), null);
                    assertTrue(runner.isActive());
                    JSONObject restarted = runner.statusJson();
                    assertNotEquals("stopped", restarted.optString("state"));
                    long restartEpoch = restarted.optLong("epoch", 0L);
                    assertTrue("restart() must advance epoch monotonically", restartEpoch > previousEpoch);
                    previousEpoch = restartEpoch;
                    LockSupport.parkNanos(TimeUnit.MICROSECONDS.toNanos(100L));
                }

                runner.stop();
                testPhaseSeq.incrementAndGet();
                assertStoppedSnapshot(runner);
                if ((i % 3) == 0) {
                    LockSupport.parkNanos(TimeUnit.MICROSECONDS.toNanos(150L));
                    assertStoppedSnapshot(runner);
                }
            }
        }

        CountDownLatch notified = new CountDownLatch(1);
        try (AutoCloseable ignored = AlphaLocalAgentRunner.observe(() -> {
            if (!runner.isActive()) {
                JSONObject status = runner.statusJson();
                if (!"stopped".equals(status.optString("state"))
                        || status.optLong("epoch", -1L) != 0L
                        || status.has("failure")
                        || status.has("error")) {
                    violation.compareAndSet(null, "Observed stale state after final drain: " + status);
                }
                notified.countDown();
            }
        })) {
            runner.stop();
            assertTrue("Expected stop status notification", notified.await(5, TimeUnit.SECONDS));
            assertStoppedAfterLaunches(runner);
        }

        assertEquals(null, violation.get());
        assertStoppedSnapshot(runner);
    }

    private static void assertStoppedAfterLaunches(AlphaLocalAgentRunner runner) throws Exception {
        ScheduledThreadPoolExecutor launches = ReflectionHelpers.getField(runner, "serial");
        launches.submit(() -> assertStoppedSnapshot(runner)).get(5, TimeUnit.SECONDS);
    }

    private static void assertStoppedSnapshot(AlphaLocalAgentRunner runner) {
        assertFalse(runner.isActive());
        assertFalse(runner.isRunning());
        JSONObject status = runner.statusJson();
        assertEquals("stopped", status.optString("state"));
        assertEquals(0L, status.optLong("epoch", -1L));
        assertFalse("Stopped status must not expose a failure reason", status.has("failure"));
        assertFalse("Stopped status must not expose an error detail", status.has("error"));
    }

    @Implements(value = VoiceAssets.class, isInAndroidSdk = false)
    public static final class TestVoiceAssets {
        static volatile Thread installer;

        @Implementation protected static VoiceAssets.Bundle install(Context context) {
            installer = Thread.currentThread();
            return null;
        }
    }

    @Implements(value = LocalInferenceHost.class, isInAndroidSdk = false)
    public static final class DelayedSpeech {
        static CountDownLatch starting;
        static CountDownLatch release;
        static volatile AtomicBoolean running;
        static volatile File storage;

        @Implementation protected static InferenceHost start(Context context, String socket, VoiceAssets.Bundle bundle, File models) {
            storage = models;
            InferenceHost host = new InferenceHost(socket, "", models, null, 0L);
            running = ReflectionHelpers.getField(host, "running");
            running.set(true);
            starting.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Speech setup blocked the caller");
            } catch (InterruptedException interrupted) {
                throw new AssertionError(interrupted);
            }
            return host;
        }
    }

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test
    @Config(shadows = {TestVoiceAssets.class, DelayedSpeech.class}, instrumentedPackages = "ai.eliza.voice")
    public void residentSpeechFollowsTheRunnerAndOwnerEvenWhenNoModelsAreInstalled() throws Exception {
        DelayedSpeech.starting = new CountDownLatch(0);
        DelayedSpeech.release = new CountDownLatch(0);
        var store = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        signIn(store, "alice", "first");
        var first = AlphaAgentCredentials.owner(app);
        var cloud = AlphaAgentService.ensureSpeechHost(app, first, false, () -> true);
        assertTrue(cloud != null && cloud.startsWith("alpha-talk-"));
        var files = app.getFilesDir().toPath();
        Path state = new AgentDirectories(files, directory -> {}).state("alice", "first");
        var cloudModels = state.resolve("local-inference/models");
        assertEquals(cloudModels.toFile(), DelayedSpeech.storage);
        assertFalse(Files.exists(cloudModels));
        var cloudRunning = DelayedSpeech.running;

        var voice = Map.of("ALPHA_VOICE_MODE", "cloud");
        var local = AlphaAgentService.localProcessEnvironment(app, voice, first, () -> true).get("ALPHA_LOCAL_SPEECH_SOCKET");
        assertTrue(local != null && !local.equals(cloud));
        assertFalse(cloudRunning.get());
        var localModels = files.resolve("local-state").resolve(first.localDirectory()).resolve("local-inference/models");
        assertEquals(localModels.toFile(), DelayedSpeech.storage);
        assertTrue(InferencePolicy.confined(DelayedSpeech.storage, Set.of(localModels.resolve("detector.gguf").toString())));
        assertFalse(InferencePolicy.confined(DelayedSpeech.storage, Set.of(cloudModels.resolve("detector.gguf").toString())));
        assertEquals(local, AlphaAgentService.ensureSpeechHost(app, first, true, () -> true));
        var localRunning = DelayedSpeech.running;
        store.signOut();
        signIn(store, "alice", "first");
        var returned = AlphaAgentCredentials.owner(app);
        assertNotEquals(first.generation(), returned.generation());
        var next = AlphaAgentService.ensureSpeechHost(app, returned, true, () -> true);
        assertTrue(next != null && !next.equals(local));
        assertFalse(localRunning.get());
        assertNull(AlphaAgentService.ensureSpeechHost(app, first, true, () -> true));
        assertEquals(next, AlphaAgentService.ensureSpeechHost(app, returned, true, () -> true));
        store.signOut();
    }

    @Test
    @Config(shadows = {TestVoiceAssets.class, DelayedSpeech.class}, instrumentedPackages = "ai.eliza.voice")
    public void adoptedDeviceModelsCannotRedirectTheHostToAnotherOwner() throws Exception {
        DelayedSpeech.starting = new CountDownLatch(0);
        DelayedSpeech.release = new CountDownLatch(0);
        var files = app.getFilesDir().toPath();
        Path state = Files.createDirectories(files.resolve("local-state/device"));
        var device = AlphaAgentCredentials.owner(app);
        assertEquals("device", device.localDirectory());
        assertTrue(AlphaAgentService.ensureSpeechHost(app, device, true, () -> true) != null);
        assertEquals(state.resolve("local-inference/models").toFile(), DelayedSpeech.storage);
        var previous = DelayedSpeech.running;
        Path other = Files.createDirectories(files.resolve("local-state/another/local-inference"));
        Files.createSymbolicLink(state.resolve("local-inference"), other);
        assertNull(AlphaAgentService.ensureSpeechHost(app, device, true, () -> true));
        assertFalse(previous.get());
        assertFalse(AlphaAgentService.localSpeechHostReady());
    }

    @Test
    @Config(shadows = {TestVoiceAssets.class, DelayedSpeech.class}, instrumentedPackages = "ai.eliza.voice")
    public void speechInstallationOnTheRunnerCannotPublishAfterTheOwnerStops() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.stopAndAwait(5_000L));
        DelayedSpeech.starting = new CountDownLatch(1);
        DelayedSpeech.release = new CountDownLatch(1);
        try {
            assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
            assertTrue(DelayedSpeech.starting.await(5, TimeUnit.SECONDS));
            assertNotEquals(Thread.currentThread(), TestVoiceAssets.installer);
            assertTrue(DelayedSpeech.running.get());
            assertFalse(AlphaAgentService.localSpeechHostReady());
            AlphaAgentService.stopForOwner(app);
            assertStoppedSnapshot(runner);
        } finally {
            DelayedSpeech.release.countDown();
            assertTrue(runner.stopAndAwait(5_000L));
        }
        assertFalse(DelayedSpeech.running.get());
        assertFalse(AlphaAgentService.localSpeechHostReady());
        AlphaAgentService.ensureAgentStarted(app);
        assertStoppedSnapshot(runner);
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void keepGoogleConsentPersistsAndPreservesActiveLocalRunner() throws Exception {
        UnavailableVoiceBundle.requested.set(false);
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        AlphaAgentService.startAgent(app);
        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        ScheduledThreadPoolExecutor launches = ReflectionHelpers.getField(runner, "serial");
        launches.submit(() -> {}).get(5, TimeUnit.SECONDS);
        assertTrue(UnavailableVoiceBundle.requested.get());
        assertTrue(runner.isActive());

        assertTrue(AlphaAgentService.keep(app, new AgentConfig.GoogleConsent(true, false)));
        SharedPreferences prefs = app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE);
        assertTrue(prefs.getBoolean("google-gmail-changes", false));
        assertFalse(prefs.getBoolean("google-calendar-edits", true));
        assertTrue("Updating Google consent in local mode must keep local runner active", runner.isActive());

        assertTrue(AlphaAgentService.keep(app, new AgentConfig.GoogleConsent(false, true)));
        assertFalse(prefs.getBoolean("google-gmail-changes", true));
        assertTrue(prefs.getBoolean("google-calendar-edits", false));
        assertTrue(runner.isActive());
        assertEquals(new AgentConfig.GoogleConsent(false, true), AlphaAgentService.kept(app));
        assertTrue(prefs.edit().remove("google-drive-changes").commit());
        assertEquals(new AgentConfig.GoogleConsent(false, true, false), AlphaAgentService.kept(app));
        assertTrue(prefs.edit().remove("google-consent-owner").commit());
        assertEquals(null, AlphaAgentService.kept(app));
        assertTrue(AlphaAgentService.keep(app, new AgentConfig.GoogleConsent(false, true)));
        assertTrue(prefs.edit().remove("device-owner").commit());
        assertEquals(null, AlphaAgentService.kept(app));
    }

    @Test
    public void evictLocalMemoryReportsNoResidentModelAndOnlyMemoryPressureTrimsIt() throws Exception {
        AlphaLocalModelManager manager = AlphaLocalModelManager.shared(app);
        assertFalse(AlphaAgentService.evictLocalMemory(app, "avf_terminal_launch"));
        assertEquals("avf_terminal_launch", manager.lastEvictionReason());
        assertTrue(manager.lastEvictionAtMs() > 0L);

        AlphaApplication alphaApp = new AlphaApplication();
        alphaApp.attachBaseContext(app);
        alphaApp.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
        awaitModelTrim();
        assertEquals("avf_terminal_launch", manager.lastEvictionReason());

        Lock busyModel = ReflectionHelpers.getField(AlphaLocalInferenceHost.shared(app), "embeddingLock");
        var busy = new CountDownLatch(1);
        var trimReturned = new CountDownLatch(1);
        var returnedWhileBusy = CompletableFuture.supplyAsync(() -> {
            busyModel.lock();
            try {
                busy.countDown();
                return trimReturned.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                return false;
            } finally {
                busyModel.unlock();
            }
        });
        assertTrue(busy.await(5, TimeUnit.SECONDS));
        alphaApp.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
        trimReturned.countDown();
        assertTrue(returnedWhileBusy.get(10, TimeUnit.SECONDS));
        awaitModelTrim();
        assertEquals("trim_background", manager.lastEvictionReason());
    }

    private static void awaitModelTrim() throws InterruptedException {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().equals("AlphaLocalModelTrim")) thread.join(5_000L);
        }
    }

    // spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all"
    @Test
    public void aGemmaToolCallReachesTheAgentWithoutItsQuoteMarkers() throws Exception {
        for (String raw : new String[] {
            "<|call:VIEWS{view:<|\"|>notes<|\"|>,limit:2}|>",
            "<|tool_call>call:VIEWS{\"view\":\"notes\",\"limit\":2}<tool_call|>"}) {
            var arguments = AlphaLocalChatTemplate.parseOutput("gemma4", raw, 1, 1).toolCalls().get(0).arguments();
            assertEquals(raw, Map.of("view", "notes", "limit", 2),
                Map.of("view", arguments.get("view"), "limit", arguments.get("limit")));
        }
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void nonForegroundSecondaryUserRefusesResidentAgentAutostart() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        assertTrue(AlphaAgentService.isUnlockedForegroundUser(app));

        setUserForeground(false);
        assertFalse(AlphaAgentService.isUnlockedForegroundUser(app));

        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        AlphaAgentService.startAgent(app);
        assertFalse(runner.isActive());
        assertEquals("stopped", AlphaAgentService.status(app).optString("state"));

        AlphaAgentService.restartAgent(app);
        assertFalse(runner.isActive());

        AlphaAgentService.onAiPreferenceChanged(app);
        assertFalse(runner.isActive());

        ServiceController<AlphaAgentService> controller = Robolectric.buildService(AlphaAgentService.class).create();
        Intent startIntent = new Intent(app, AlphaAgentService.class).setAction(AgentService.ACTION_START);
        int startMode = controller.get().onStartCommand(startIntent, 0, 19);
        assertEquals(Service.START_NOT_STICKY, startMode);
        assertFalse(runner.isActive());

        boolean refused = false;
        try {
            controller.get().configureLaunch(new LinkedHashMap<>());
        } catch (Exception expected) {
            refused = "LaunchRefused".equals(expected.getClass().getSimpleName())
                && expected.getMessage() != null
                && expected.getMessage().contains("foreground user");
        }
        assertTrue(refused);
        controller.destroy();

        setUserForeground(true);
        assertTrue(AlphaAgentService.isUnlockedForegroundUser(app));
        AlphaAgentService.startAgent(app);
        assertTrue(runner.isActive());
        AlphaAgentService.stopAgent(app);
        assertFalse(runner.isActive());
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void stopIfCreatedAndAwaitDrainsLocalChildAndHonorsUpdatePause() throws Exception {
        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        AtomicBoolean destroyed = new AtomicBoolean();
        AtomicBoolean waited = new AtomicBoolean();
        AtomicBoolean forciblyDestroyed = new AtomicBoolean();
        Process fakeChild = new Process() {
            @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
            @Override public InputStream getInputStream() { return new ByteArrayInputStream(new byte[0]); }
            @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
            @Override public int waitFor() { waited.set(true); return 0; }
            @Override public boolean waitFor(long timeout, TimeUnit unit) {
                waited.set(true);
                return true;
            }
            @Override public int exitValue() { return 0; }
            @Override public void destroy() { destroyed.set(true); }
            @Override public Process destroyForcibly() {
                forciblyDestroyed.set(true);
                return this;
            }
        };

        ScheduledThreadPoolExecutor serial = ReflectionHelpers.getField(runner, "serial");
        serial.submit(() -> {
            ReflectionHelpers.setField(runner, "childProcess", fakeChild);
            ReflectionHelpers.setField(runner, "childEpoch", 77L);
        }).get(5, TimeUnit.SECONDS);

        assertTrue(AlphaLocalAgentRunner.stopIfCreatedAndAwait(5_000L));
        assertTrue("Pre-OTA stop must send graceful destroy() before returning", destroyed.get());
        assertTrue("Pre-OTA stop must wait for child teardown before returning", waited.get());
        assertFalse("Gracefully exiting child should not be forcibly killed", forciblyDestroyed.get());
        assertEquals(null, ReflectionHelpers.getField(runner, "childProcess"));
        assertStoppedSnapshot(runner);

        RuntimeUpdatePause.configureStartAdmission(() -> false);
        runner.start(Map.of(), null);
        assertStoppedAfterLaunches(runner);
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void bootReceiverRestartsZeroCloudLocalAgentOnPackageReplacedAndBoot() {
        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        AlphaBootReceiver receiver = new AlphaBootReceiver();

        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud"));
        receiver.onReceive(app, new Intent(Intent.ACTION_MY_PACKAGE_REPLACED));
        assertFalse("Cloud mode launcher must not start zero-cloud local runner on MY_PACKAGE_REPLACED", runner.isActive());

        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        AlphaAgentService.stopRuntime(app);
        assertFalse(runner.isActive());
        RuntimeUpdatePause.configureStartAdmission(() -> false);
        receiver.onReceive(app, new Intent(Intent.ACTION_MY_PACKAGE_REPLACED));
        assertFalse("Update pause must defer local runner restart cleanly without throwing", runner.isActive());

        RuntimeUpdatePause.configureStartAdmission(() -> true);
        receiver.onReceive(app, new Intent(Intent.ACTION_MY_PACKAGE_REPLACED));
        assertTrue("MY_PACKAGE_REPLACED must restart zero-cloud local runner on launcher flavor", runner.isActive());
        AlphaAgentService.stopRuntime(app);
        assertFalse(runner.isActive());

        receiver.onReceive(app, new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertTrue("BOOT_COMPLETED must restart zero-cloud local runner on launcher flavor", runner.isActive());
        AlphaAgentService.stopRuntime(app);
        assertFalse(runner.isActive());

        receiver.onReceive(app, new Intent(Intent.ACTION_USER_UNLOCKED));
        assertTrue("USER_UNLOCKED must restart zero-cloud local runner on launcher flavor", runner.isActive());
        AlphaAgentService.stopAgent(app);
        assertFalse(runner.isActive());
        AlphaAgentService.resetAutoStartStateForTest();
        receiver.onReceive(app, new Intent(Intent.ACTION_USER_UNLOCKED));
        AlphaBootReceiver.bootstrapHeadlessCore(app, Intent.ACTION_USER_FOREGROUND);
        AlphaBootReceiver.bootstrapHeadlessCore(app, "voice_interaction_ready");
        assertTrue(AlphaAgentService.isOwnerStopped(app));
        assertFalse(runner.isActive());
        receiver.onReceive(app, new Intent(Intent.ACTION_MY_PACKAGE_REPLACED));
        assertTrue(AlphaAgentService.isOwnerStopped(app));
        assertFalse(runner.isActive());
        AlphaAgentService.resetAutoStartStateForTest();
        receiver.onReceive(app, new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertTrue(AlphaAgentService.isOwnerStopped(app));
        assertFalse(runner.isActive());
        AlphaAgentService.startAgent(app);
        assertFalse(AlphaAgentService.isOwnerStopped(app));
        assertTrue(runner.isActive());
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void aPreferenceChangeCannotStartTheRunnerWhenAnUpdateIntervenes() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        var admitted = new AtomicBoolean(true);
        RuntimeUpdatePause.configureStartAdmission(() -> admitted.getAndSet(false));
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        assertThrows(IllegalStateException.class, RuntimeUpdatePause::beforeStart);
        assertStoppedAfterLaunches(runner);
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void deferredUpdateReleasesPauseAndRestartsZeroCloudLocalAgent() throws Exception {
        assertDeferredUpdateResumesOnlyWithoutOwnerHold(false);
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void deferredUpdateCannotReleaseTheOwnersSignOutHold() throws Exception {
        assertDeferredUpdateResumesOnlyWithoutOwnerHold(true);
    }

    private void assertDeferredUpdateResumesOnlyWithoutOwnerHold(boolean ownerStop) throws Exception {
        LauncherUpdateCoordinator.resetForTest();
        try {
            PackageInfo installed = new PackageInfo();
            installed.packageName = app.getPackageName();
            installed.setLongVersionCode(BuildConfig.VERSION_CODE);
            installed.applicationInfo = new ApplicationInfo(app.getApplicationInfo());
            installed.signingInfo = new SigningInfo();
            Shadows.shadowOf(installed.signingInfo).setSignatures(new Signature[] {new Signature(new byte[] {0x12, 0x34})});
            Shadows.shadowOf(app.getPackageManager()).installPackage(installed);
            assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_AI_MODE, "local"));
            assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
            LauncherUpdateCoordinator coordinator = LauncherUpdateCoordinator.get(app);
            AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
            AlphaAgentService.startAgent(app);
            assertTrue(runner.isActive());

            PackageInstaller installer = app.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(app.getPackageName());
            int sessionId = installer.createSession(params);
            var preparation = new LauncherUpdatePolicy.UpdateBarrier.Preparation<>(null, true, Set.of());
            long target = BuildConfig.VERSION_CODE + 1L;
            String sha = "3".repeat(64);
            LauncherUpdateCoordinator.UpdatePause.acquire(preparation.id, sessionId, target, sha, 4);
            try {
                LauncherUpdateCoordinator.UpdatePause.stop(target, sha);
            } catch (Exception unconfirmedHold) {
            }
            assertFalse("The update pause drains the local agent before commit", runner.isActive());

            if (ownerStop) AlphaAgentService.stopForOwner(app);
            assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud"));
            assertTrue(AlphaPreferencesProvider.removeForCore(app, AlphaIpcContract.KEY_LLM_MODE));
            assertEquals("local", AlphaAgentService.resolvedLlmMode(app));
            assertFalse("Saving preferences must not restart the paused agent", runner.isActive());
            assertEquals(preparation.id, LauncherUpdateCoordinator.UpdatePause.store().read().id);
            assertThrows(IllegalStateException.class, RuntimeUpdatePause::beforeStart);
            installer.abandonSession(sessionId);
            ReflectionHelpers.callInstanceMethod(coordinator, "finishPreparation",
                ReflectionHelpers.ClassParameter.from(LauncherUpdatePolicy.UpdateBarrier.Preparation.class, preparation),
                ReflectionHelpers.ClassParameter.from(boolean.class, true));

            assertEquals(null, LauncherUpdateCoordinator.UpdatePause.store().read());
            assertEquals("Only the update hold was released", !ownerStop, runner.isActive());
            if (ownerStop) {
                AlphaAgentService.ensureAgentStarted(app);
                assertFalse(runner.isActive());
                AlphaAgentService.startAgent(app);
                assertTrue(runner.isActive());
            }
        } finally {
            LauncherUpdateCoordinator.resetForTest();
        }
    }
}
